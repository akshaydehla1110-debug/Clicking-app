import asyncio
import json
import time
from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import Any, Optional

import httpx

from .agent_planner import (
    AiErrorClassification,
    build_tool_declarations,
    classify_ai_error,
    redact_ai_secrets,
)


@dataclass
class AiTurnResponse:
    text: str = ""
    function_calls: list[dict[str, Any]] = field(default_factory=list)
    raw_model_content: Optional[dict[str, Any]] = None
    finish_reason: str = ""
    latency_ms: int = 0
    provider: str = "gemini"
    model: str = ""


class AiProviderError(RuntimeError):
    def __init__(
        self,
        message: str,
        classification: AiErrorClassification,
        status_code: Optional[int] = None,
    ) -> None:
        super().__init__(message)
        self.classification = classification
        self.status_code = status_code


class AiProvider(ABC):
    """Provider abstraction allowing future AI backends alongside Gemini."""

    name: str = "base"

    @property
    @abstractmethod
    def is_configured(self) -> bool:
        ...

    @property
    @abstractmethod
    def model_name(self) -> str:
        ...

    @abstractmethod
    async def test_connection(self) -> dict[str, Any]:
        ...

    @abstractmethod
    async def generate_with_tools(
        self,
        contents: list[dict[str, Any]],
        system_instruction: str,
        tool_declarations: Optional[list[dict[str, Any]]] = None,
    ) -> AiTurnResponse:
        ...


class GeminiAiProvider(AiProvider):
    """Official Gemini REST API provider with Function Calling, bounded retries, and timeout handling."""

    name = "gemini"

    def __init__(
        self,
        api_key: str = "",
        model: str = "gemini-2.5-flash",
        base_url: str = "https://generativelanguage.googleapis.com/v1beta",
        timeout_seconds: float = 25.0,
        max_retries: int = 2,
    ) -> None:
        self._api_key = (api_key or "").strip()
        self._model = (model or "gemini-2.5-flash").strip()
        self._base_url = (base_url or "https://generativelanguage.googleapis.com/v1beta").rstrip("/")
        self.timeout_seconds = max(5.0, float(timeout_seconds))
        self.max_retries = max(0, min(4, int(max_retries)))
        self.last_probe_status: str = "UNCHECKED"
        self.last_probe_message: str = "Not tested yet."
        self.last_probe_latency_ms: Optional[int] = None

    @property
    def is_configured(self) -> bool:
        return bool(self._api_key)

    @property
    def model_name(self) -> str:
        return self._model

    def _safe(self, text: str) -> str:
        return redact_ai_secrets(text, [self._api_key] if self._api_key else None)

    def _endpoint(self, action: str = "generateContent") -> str:
        return f"{self._base_url}/models/{self._model}:{action}"

    async def test_connection(self) -> dict[str, Any]:
        """Perform a real Gemini API request; never returns connected unless verified."""
        if not self.is_configured:
            self.last_probe_status = "NOT_CONFIGURED"
            self.last_probe_message = "GEMINI_API_KEY is not set in backend environment / Secrets."
            self.last_probe_latency_ms = None
            return {
                "provider": self.name,
                "model": self._model,
                "configured": False,
                "connected": False,
                "status": self.last_probe_status,
                "message": self.last_probe_message,
                "latency_ms": None,
            }

        t0 = time.perf_counter()
        payload = {
            "contents": [{"role": "user", "parts": [{"text": "Reply with OK"}]}],
            "generationConfig": {"maxOutputTokens": 8, "temperature": 0.0},
        }
        try:
            async with httpx.AsyncClient(timeout=min(15.0, self.timeout_seconds)) as client:
                resp = await client.post(
                    self._endpoint("generateContent"),
                    headers={
                        "Content-Type": "application/json",
                        "x-goog-api-key": self._api_key,
                    },
                    json=payload,
                )
            latency = int(round((time.perf_counter() - t0) * 1000))
            if resp.status_code == 200:
                data = resp.json()
                candidates = data.get("candidates") or []
                reply_text = ""
                if candidates:
                    parts = (candidates[0].get("content") or {}).get("parts") or []
                    reply_text = " ".join(str(p.get("text", "")).strip() for p in parts if "text" in p).strip()
                self.last_probe_status = "CONNECTED"
                self.last_probe_message = f"Gemini {self._model} responded ({latency}ms): {reply_text[:40] or 'OK'}"
                self.last_probe_latency_ms = latency
                return {
                    "provider": self.name,
                    "model": self._model,
                    "configured": True,
                    "connected": True,
                    "status": "CONNECTED",
                    "message": self.last_probe_message,
                    "latency_ms": latency,
                }

            err_body = self._safe(resp.text[:300])
            classification = classify_ai_error(err_body, resp.status_code)
            self.last_probe_status = f"ERROR_{classification.category}"
            self.last_probe_message = f"HTTP {resp.status_code}: {classification.explanation}"
            self.last_probe_latency_ms = latency
            return {
                "provider": self.name,
                "model": self._model,
                "configured": True,
                "connected": False,
                "status": self.last_probe_status,
                "error_category": classification.category,
                "message": self.last_probe_message,
                "suggested_fix": classification.suggested_fix,
                "latency_ms": latency,
            }
        except Exception as exc:
            latency = int(round((time.perf_counter() - t0) * 1000))
            safe_msg = self._safe(str(exc))
            classification = classify_ai_error(safe_msg)
            self.last_probe_status = f"ERROR_{classification.category}"
            self.last_probe_message = f"{classification.explanation} ({safe_msg[:120]})"
            self.last_probe_latency_ms = latency
            return {
                "provider": self.name,
                "model": self._model,
                "configured": True,
                "connected": False,
                "status": self.last_probe_status,
                "error_category": classification.category,
                "message": self.last_probe_message,
                "suggested_fix": classification.suggested_fix,
                "latency_ms": latency,
            }

    async def generate_with_tools(
        self,
        contents: list[dict[str, Any]],
        system_instruction: str,
        tool_declarations: Optional[list[dict[str, Any]]] = None,
    ) -> AiTurnResponse:
        if not self.is_configured:
            cls = classify_ai_error("GEMINI_API_KEY missing", 401)
            raise AiProviderError("GEMINI_API_KEY is not configured on backend.", cls, 401)

        declarations = tool_declarations if tool_declarations is not None else build_tool_declarations()
        body: dict[str, Any] = {
            "systemInstruction": {"parts": [{"text": system_instruction}]},
            "contents": contents,
            "tools": [{"functionDeclarations": declarations}],
            "toolConfig": {"functionCallingConfig": {"mode": "AUTO"}},
            "generationConfig": {"temperature": 0.15},
        }

        last_err: Optional[AiProviderError] = None
        for attempt in range(self.max_retries + 1):
            t0 = time.perf_counter()
            try:
                async with httpx.AsyncClient(timeout=self.timeout_seconds) as client:
                    resp = await client.post(
                        self._endpoint("generateContent"),
                        headers={
                            "Content-Type": "application/json",
                            "x-goog-api-key": self._api_key,
                        },
                        json=body,
                    )
                latency = int(round((time.perf_counter() - t0) * 1000))
                if resp.status_code == 200:
                    parsed = self._parse_generate_response(resp.json(), latency)
                    self.last_probe_status = "CONNECTED"
                    self.last_probe_latency_ms = latency
                    return parsed

                err_detail = self._safe(resp.text[:350])
                cls = classify_ai_error(err_detail, resp.status_code)
                last_err = AiProviderError(
                    f"Gemini HTTP {resp.status_code}: {cls.explanation}",
                    cls,
                    resp.status_code,
                )
                if resp.status_code in (429, 500, 502, 503, 504) and attempt < self.max_retries:
                    await asyncio.sleep(1.2 * (attempt + 1))
                    continue
                raise last_err
            except httpx.TimeoutException as exc:
                cls = classify_ai_error(f"timeout: {exc}")
                last_err = AiProviderError(cls.explanation, cls, None)
                if attempt < self.max_retries:
                    await asyncio.sleep(1.0 * (attempt + 1))
                    continue
                raise last_err
            except AiProviderError:
                raise
            except Exception as exc:
                safe_msg = self._safe(str(exc))
                cls = classify_ai_error(safe_msg)
                last_err = AiProviderError(f"{cls.explanation}: {safe_msg[:120]}", cls, None)
                if cls.recoverable and attempt < self.max_retries:
                    await asyncio.sleep(1.0 * (attempt + 1))
                    continue
                raise last_err

        assert last_err is not None
        raise last_err

    def _parse_generate_response(self, data: dict[str, Any], latency_ms: int) -> AiTurnResponse:
        candidates = data.get("candidates") or []
        if not candidates:
            block_reason = str((data.get("promptFeedback") or {}).get("blockReason") or "EMPTY_RESPONSE")
            return AiTurnResponse(
                text=f"Gemini returned no candidates ({block_reason}).",
                finish_reason=block_reason,
                latency_ms=latency_ms,
                provider=self.name,
                model=self._model,
            )

        cand = candidates[0]
        content = cand.get("content") or {}
        parts = content.get("parts") or []
        texts: list[str] = []
        calls: list[dict[str, Any]] = []
        for p in parts:
            if not isinstance(p, dict):
                continue
            if "text" in p and p["text"]:
                texts.append(str(p["text"]))
            if "functionCall" in p and isinstance(p["functionCall"], dict):
                fc = p["functionCall"]
                args = fc.get("args") or {}
                if isinstance(args, str):
                    try:
                        args = json.loads(args)
                    except Exception:
                        args = {}
                calls.append({"name": str(fc.get("name", "")), "args": args if isinstance(args, dict) else {}})

        return AiTurnResponse(
            text="\n".join(texts).strip(),
            function_calls=calls,
            raw_model_content=content if content else {"role": "model", "parts": parts},
            finish_reason=str(cand.get("finishReason") or ""),
            latency_ms=latency_ms,
            provider=self.name,
            model=self._model,
        )


def build_ai_provider(
    provider_name: str = "gemini",
    gemini_api_key: str = "",
    gemini_model: str = "gemini-2.5-flash",
    gemini_base_url: str = "https://generativelanguage.googleapis.com/v1beta",
    timeout_seconds: float = 25.0,
    max_retries: int = 2,
) -> AiProvider:
    key = (provider_name or "gemini").strip().lower()
    if key != "gemini":
        # Currently Gemini is the primary implemented provider; fall back cleanly rather than mocking another provider.
        return GeminiAiProvider(
            api_key=gemini_api_key,
            model=gemini_model,
            base_url=gemini_base_url,
            timeout_seconds=timeout_seconds,
            max_retries=max_retries,
        )
    return GeminiAiProvider(
        api_key=gemini_api_key,
        model=gemini_model,
        base_url=gemini_base_url,
        timeout_seconds=timeout_seconds,
        max_retries=max_retries,
    )
