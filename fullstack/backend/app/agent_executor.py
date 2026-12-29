import asyncio
import json
import time
from datetime import datetime
from typing import Any, Awaitable, Callable, Optional

from .agent_memory import AgentMemoryStore
from .agent_planner import (
    PlannedStep,
    build_tool_declarations,
    classify_ai_error,
    extract_first_url,
    is_destructive_tool,
    plan_with_rules,
    redact_ai_secrets,
)
from .agent_tools import AgentToolRegistry
from .ai_agent import AiProvider, AiProviderError


SYSTEM_PROMPT = """You are the Central AI Brain of TabPulse QA, an authorized website QA and real-device testing platform.
Understand natural-language commands in English, Hindi, or Hinglish.
Always use the provided tools to inspect state and execute real operations across:
- Persistent Playwright Browser Engine (22 real tools: open_url, wait, wait_for_element, scroll_down, scroll_up, scroll_to_element, click, double_click, type_text, fill_input, press_key, go_back, go_forward, refresh_page, take_screenshot, inspect_page, get_current_url, get_page_title, extract_page_content, find_links, find_buttons, close_browser)
- QA Session Controller (Playwright loop)
- Autonomous Agent (Multi-tab / Real Device QA)
- Proxy Manager (Check, auto-select best working proxy, list, bulk import)
- LambdaTest Real Cloud Devices (Test connection, list/refresh devices, run/control sessions, reports)
- QA Lab & Website Inspection (Staging checks, bot eval)

Continuous Observe-Act Browser Rules:
1. For any website interaction task, follow an Observe -> Decide -> Act -> Verify loop:
   open_url(url) -> wait/wait_for_element -> scroll_down -> inspect_page() / find_links() / find_buttons() -> choose best visible target -> click/type/fill -> wait -> inspect_page() -> go_back() if needed -> repeat until all requested checks finish.
2. NEVER call close_browser() unless the user explicitly asks to close/stop the browser session. Keep the session and cookies alive across steps!
3. Never claim an action succeeded unless a tool actually returned success. Never invent findings—use actual inspect_page / extract_page_content outputs.
4. Never attempt real ad clicks (AdSense/Adsterra), fake ad impressions, or SSRF/private metadata targets.
5. For destructive deletion tools or sensitive purchase/checkout submits, call the tool normally — the orchestrator pauses for user confirmation automatically.
6. Keep your final summary structured, factual, and in the user's language (English or Hindi/Hinglish), listing visited pages, observed sections/links/buttons/forms, any JS/network errors, and recoveries performed."""


class CentralAiOrchestrator:
    """Goal -> Context/Memory -> Gemini/Observe-Act Plan -> Tool Execution -> Recovery -> Report."""

    MAX_GEMINI_TURNS = 28
    MAX_TOOL_RETRIES = 1

    def __init__(
        self,
        *,
        provider: AiProvider,
        tools: AgentToolRegistry,
        memory: AgentMemoryStore,
        on_event: Optional[Callable[[dict[str, Any]], Awaitable[None]]] = None,
        extra_secrets: Optional[list[str]] = None,
    ) -> None:
        self.provider = provider
        self.tools = tools
        self.memory = memory
        self.on_event = on_event
        self._secrets = extra_secrets or []

        self.active_task_id: Optional[str] = None
        self._running_jobs: dict[str, asyncio.Task] = {}
        self._cancel_flags: set[str] = set()
        self.last_integrations_check: Optional[dict[str, Any]] = None

    def _safe(self, text: str) -> str:
        return redact_ai_secrets(text, self._secrets)

    async def _broadcast(self, event_name: str, task: Optional[dict[str, Any]] = None, detail: str = "") -> None:
        if not self.on_event:
            return
        payload = {
            "type": "ai_event",
            "event": event_name,
            "timestamp": datetime.now().isoformat(timespec="seconds"),
            "detail": self._safe(detail)[:240],
            "task": task,
            "status": self.status_snapshot(),
        }
        try:
            await self.on_event(payload)
        except Exception:
            pass

    def status_snapshot(self) -> dict[str, Any]:
        active_task = self.memory.get_task(self.active_task_id) if self.active_task_id else None
        recent = self.memory.list_tasks(limit=5)
        if not active_task and recent:
            active_task = recent[0]
        return {
            "provider": self.provider.name,
            "model": self.provider.model_name,
            "gemini_configured": self.provider.is_configured,
            "active_task_id": self.active_task_id,
            "is_busy": bool(self.active_task_id and self.active_task_id in self._running_jobs),
            "active_task": active_task,
            "preferences": self.memory.get_preferences(),
            "overview": self.tools.get_context_summary(),
            "browser": self.tools.browser.status_snapshot(),
        }

    def integrations_snapshot(self) -> dict[str, Any]:
        lt = self.tools.lambdatest_service.snapshot()
        proxies = self.tools.proxy_manager.list_all()
        working_proxies = sum(1 for p in proxies if p.status.value == "WORKING")
        return {
            "ai": {
                "provider": self.provider.name,
                "model": self.provider.model_name,
                "configured": self.provider.is_configured,
                "connected": getattr(self.provider, "last_probe_status", "UNCHECKED") == "CONNECTED",
                "status": getattr(self.provider, "last_probe_status", "UNCHECKED"),
                "message": getattr(self.provider, "last_probe_message", "Not tested yet."),
                "latency_ms": getattr(self.provider, "last_probe_latency_ms", None),
            },
            "lambdatest": {
                "configured": lt.configured,
                "connected": lt.connected,
                "region": lt.region,
                "state": lt.state.value,
                "quota_running": lt.quota_running,
                "quota_max": lt.quota_max,
                "last_error": lt.last_error,
            },
            "proxy_pool": {
                "total": len(proxies),
                "working": working_proxies,
                "agent_counts": self.tools.autonomous_agent.proxy_manager.summary_counts(),
            },
            "qa_lab": self.tools.lab_service.summary(),
            "last_checked_at": (self.last_integrations_check or {}).get("checked_at"),
        }

    async def test_integrations(self) -> dict[str, Any]:
        """Run genuine network probes against Gemini AI and LambdaTest."""
        ai_probe = await self.provider.test_connection()
        lt_probe = await self.tools.lambdatest_service.test_connection()
        proxies = self.tools.proxy_manager.list_all()
        res = {
            "checked_at": datetime.now().isoformat(timespec="seconds"),
            "ai": ai_probe,
            "lambdatest": lt_probe,
            "proxy_pool": {
                "total": len(proxies),
                "working": sum(1 for p in proxies if p.status.value == "WORKING"),
            },
            "qa_lab": {"ready": True, "summary": self.tools.lab_service.summary()},
        }
        self.last_integrations_check = res
        await self._broadcast("integrations_tested", detail=f"AI={ai_probe.get('status')}, LT={lt_probe.get('connected')}")
        return res

    async def submit_command(
        self,
        command: str,
        *,
        confirm: bool = False,
        task_id: Optional[str] = None,
        use_gemini: bool = True,
        wait_for_completion: bool = True,
    ) -> dict[str, Any]:
        clean_cmd = (command or "").strip()
        if not clean_cmd and not task_id:
            raise ValueError("Command cannot be empty.")

        # Confirming / resuming an existing awaiting-confirmation task
        if task_id:
            return await self.resume_task(task_id, confirm=confirm, use_gemini=use_gemini)

        # Save last tested URL preference if command includes a URL
        url_in_cmd = extract_first_url(clean_cmd)
        if url_in_cmd:
            self.memory.set_preference("last_target_url", url_in_cmd)

        task = self.memory.create_task(
            command=clean_cmd,
            planner_mode="gemini" if (use_gemini and self.provider.is_configured) else "rule_fallback",
        )
        tid = task["id"]
        self.active_task_id = tid
        self._cancel_flags.discard(tid)

        await self._broadcast("task_created", task=task, detail=f"Queued: {clean_cmd[:80]}")

        coro = self._run_task(tid, confirm=confirm, use_gemini=use_gemini)
        if wait_for_completion:
            await coro
            return self.memory.get_task(tid) or task

        job = asyncio.create_task(coro)
        self._running_jobs[tid] = job
        return task

    async def cancel_task(self, task_id: str) -> dict[str, Any]:
        task = self.memory.get_task(task_id)
        if not task:
            raise ValueError(f"Task '{task_id}' not found.")
        self._cancel_flags.add(task_id)
        job = self._running_jobs.get(task_id)
        if job and not job.done():
            job.cancel()
            try:
                await asyncio.wait_for(job, timeout=3.0)
            except (asyncio.CancelledError, asyncio.TimeoutError):
                pass
        updated = self.memory.update_task(
            task_id,
            status="CANCELLED",
            summary="Task cancelled by user.",
            clear_pending_confirmation=True,
            completed_at=datetime.now().isoformat(timespec="seconds"),
        )
        if self.active_task_id == task_id:
            self.active_task_id = None
        await self._broadcast("task_cancelled", task=updated, detail="Cancelled by user.")
        return updated or task

    async def resume_task(
        self,
        task_id: str,
        *,
        confirm: bool = True,
        use_gemini: bool = True,
    ) -> dict[str, Any]:
        task = self.memory.get_task(task_id)
        if not task:
            raise ValueError(f"Task '{task_id}' not found.")
        if task["status"] in ("COMPLETED", "CANCELLED"):
            return task

        self._cancel_flags.discard(task_id)
        self.active_task_id = task_id
        pending = task.get("pending_confirmation")
        plan_dicts = task.get("plan") or []

        if pending and not confirm:
            return self.cancel_task_sync(task_id, "Confirmation declined by user.")

        # If paused mid-plan (rule plan or interrupted Gemini step), continue remaining steps safely
        self.memory.update_task(
            task_id,
            status="RUNNING",
            clear_pending_confirmation=True,
            error_message=None,
        )
        if plan_dicts:
            start_idx = sum(1 for s in plan_dicts if s.get("status") == "COMPLETED")
            await self._execute_plan_steps(
                task_id=task_id,
                steps=[PlannedStep(**{k: v for k, v in s.items() if k in PlannedStep.__dataclass_fields__}) for s in plan_dicts],
                start_index=start_idx,
                confirm=confirm,
                fallback_reason="",
            )
            return self.memory.get_task(task_id) or task

        await self._run_task(task_id, confirm=confirm, use_gemini=use_gemini)
        return self.memory.get_task(task_id) or task

    def cancel_task_sync(self, task_id: str, reason: str) -> dict[str, Any]:
        updated = self.memory.update_task(
            task_id,
            status="CANCELLED",
            summary=reason,
            clear_pending_confirmation=True,
            completed_at=datetime.now().isoformat(timespec="seconds"),
        )
        if self.active_task_id == task_id:
            self.active_task_id = None
        return updated or {"id": task_id, "status": "CANCELLED"}

    async def _run_task(self, task_id: str, *, confirm: bool, use_gemini: bool) -> None:
        task = self.memory.get_task(task_id)
        if not task:
            return
        command = task["command"]
        fallback_reason = ""

        try:
            self.memory.update_task(task_id, status="PLANNING", progress_pct=5)
            await self._broadcast("task_planning", task=self.memory.get_task(task_id), detail="Analyzing intent & live system context")

            if use_gemini and self.provider.is_configured:
                try:
                    await self._run_gemini_loop(task_id, command, confirm=confirm)
                    return
                except AiProviderError as exc:
                    fallback_reason = f"Gemini unavailable ({exc.classification.category}): {exc}"
                    self.memory.update_task(
                        task_id,
                        planner_mode="rule_fallback",
                        recovery_note=self._safe(fallback_reason),
                    )
                except asyncio.CancelledError:
                    raise
                except Exception as exc:
                    fallback_reason = f"Gemini call error: {self._safe(str(exc))}"
                    self.memory.update_task(
                        task_id,
                        planner_mode="rule_fallback",
                        recovery_note=self._safe(fallback_reason),
                    )
            elif not self.provider.is_configured:
                fallback_reason = "GEMINI_API_KEY not configured on backend; executed deterministic bilingual QA planner."

            prefs = self.memory.get_preferences()
            plan = plan_with_rules(command, default_url=prefs.get("last_target_url", ""))
            self.memory.update_task(
                task_id,
                normalized_intent=plan.normalized_intent,
                planner_mode=plan.planner_mode or "rule_fallback",
                total_steps=len(plan.steps),
                plan_steps=plan.to_dicts(),
                status="RUNNING",
                progress_pct=15,
            )
            await self._broadcast("plan_ready", task=self.memory.get_task(task_id), detail=f"Planned {len(plan.steps)} step(s)")
            await self._execute_plan_steps(
                task_id=task_id,
                steps=plan.steps,
                start_index=0,
                confirm=confirm,
                fallback_reason=fallback_reason,
            )
        except asyncio.CancelledError:
            self.memory.update_task(
                task_id,
                status="CANCELLED",
                summary="Task cancelled during execution.",
                completed_at=datetime.now().isoformat(timespec="seconds"),
            )
        finally:
            self._running_jobs.pop(task_id, None)
            if self.active_task_id == task_id:
                t = self.memory.get_task(task_id)
                if t and t.get("status") in ("COMPLETED", "FAILED", "CANCELLED"):
                    self.active_task_id = None

    async def _run_gemini_loop(self, task_id: str, command: str, *, confirm: bool) -> None:
        overview = self.tools.get_context_summary()
        memories = self.memory.list_memories(limit=6)
        prefs = self.memory.get_preferences()
        context_block = json.dumps(
            {
                "live_overview": overview,
                "user_preferences": prefs,
                "recent_memories": [{"category": m["category"], "summary": m["summary"]} for m in memories],
            },
            default=str,
        )
        contents: list[dict[str, Any]] = [
            {
                "role": "user",
                "parts": [{"text": f"Current TabPulse QA Context:\n{context_block}\n\nUser Command:\n{command}"}],
            }
        ]
        declarations = build_tool_declarations()
        executed_steps: list[PlannedStep] = []
        client_actions: list[dict[str, Any]] = []
        final_text = ""

        self.memory.update_task(task_id, status="RUNNING", planner_mode="gemini", progress_pct=15)

        for turn in range(self.MAX_GEMINI_TURNS):
            if task_id in self._cancel_flags:
                raise asyncio.CancelledError()

            turn_resp = await self.provider.generate_with_tools(
                contents=contents,
                system_instruction=SYSTEM_PROMPT,
                tool_declarations=declarations,
            )
            if turn_resp.raw_model_content:
                contents.append(turn_resp.raw_model_content)

            if not turn_resp.function_calls:
                final_text = turn_resp.text or "Completed requested operation."
                break

            fn_response_parts: list[dict[str, Any]] = []
            for call in turn_resp.function_calls:
                if task_id in self._cancel_flags:
                    raise asyncio.CancelledError()
                tool_name = call.get("name", "")
                args = call.get("args") or {}
                step_num = len(executed_steps) + 1
                needs_confirm, reason = is_destructive_tool(tool_name, args)
                step = PlannedStep(
                    step_index=step_num,
                    tool_name=tool_name,
                    args=args,
                    rationale=f"Gemini tool call (turn {turn + 1})",
                    requires_confirmation=needs_confirm,
                    status="RUNNING",
                )
                executed_steps.append(step)

                if needs_confirm and not confirm:
                    step.status = "AWAITING_CONFIRMATION"
                    updated = self.memory.update_task(
                        task_id,
                        status="AWAITING_CONFIRMATION",
                        current_step_index=step_num,
                        total_steps=len(executed_steps),
                        current_tool=tool_name,
                        plan_steps=[s.to_dict() for s in executed_steps],
                        pending_confirmation={
                            "tool_name": tool_name,
                            "args": args,
                            "reason": reason,
                        },
                        summary=f"Confirmation required before running '{tool_name}': {reason}",
                    )
                    await self._broadcast("awaiting_confirmation", task=updated, detail=reason)
                    return

                self.memory.update_task(
                    task_id,
                    current_step_index=step_num,
                    total_steps=len(executed_steps),
                    current_tool=tool_name,
                    progress_pct=min(90, 20 + step_num * 15),
                    plan_steps=[s.to_dict() for s in executed_steps],
                )
                await self._broadcast("step_started", task=self.memory.get_task(task_id), detail=f"Running {tool_name}")

                result_obj, err_msg, err_cat = await self._execute_single_tool_with_retry(
                    task_id=task_id,
                    step_index=step_num,
                    tool_name=tool_name,
                    args=args,
                    confirmed=confirm,
                )
                if err_msg:
                    step.status = "FAILED"
                    step.error_message = err_msg
                    fn_response_parts.append(
                        {
                            "functionResponse": {
                                "name": tool_name,
                                "response": {"ok": False, "error": err_msg, "category": err_cat},
                            }
                        }
                    )
                else:
                    step.status = "COMPLETED"
                    step.result_summary = self._safe(json.dumps(result_obj, default=str)[:260])
                    if isinstance(result_obj, dict) and result_obj.get("client_browser_action"):
                        client_actions.append(result_obj["client_browser_action"])
                    fn_response_parts.append(
                        {
                            "functionResponse": {
                                "name": tool_name,
                                "response": result_obj,
                            }
                        }
                    )

            contents.append({"role": "user", "parts": fn_response_parts})

        report = {
            "planner_mode": "gemini",
            "model": self.provider.model_name,
            "steps_executed": len(executed_steps),
            "steps_failed": sum(1 for s in executed_steps if s.status == "FAILED"),
            "client_browser_actions": client_actions,
            "browser": self.tools.browser.status_snapshot(),
            "overview_after": self.tools.get_context_summary(),
        }
        status = "COMPLETED" if report["steps_failed"] < max(1, len(executed_steps)) else "FAILED"
        summary = self._safe(final_text or f"Executed {len(executed_steps)} Gemini-planned step(s).")
        updated = self.memory.update_task(
            task_id,
            normalized_intent=executed_steps[0].tool_name if executed_steps else "qa_assistant",
            status=status,
            progress_pct=100,
            current_tool="",
            total_steps=len(executed_steps),
            plan_steps=[s.to_dict() for s in executed_steps],
            summary=summary,
            report=report,
            completed_at=datetime.now().isoformat(timespec="seconds"),
        )
        self.memory.add_memory(
            category="task_outcome",
            summary=f"[{status}] {command[:100]} -> {summary[:180]}",
            context={"steps": [s.tool_name for s in executed_steps]},
            source_task_id=task_id,
        )
        await self._broadcast("task_completed", task=updated, detail=summary[:120])

    @staticmethod
    def _find_matching_dom_selector(target: str, dom: dict[str, Any]) -> Optional[str]:
        needle = (target or "").strip().lower()
        if not needle or not isinstance(dom, dict):
            return None
        for link in dom.get("links") or []:
            txt = str(link.get("text") or "").strip().lower()
            href = str(link.get("href") or "").strip().lower()
            if txt == needle or needle in txt or (href and f"/{needle}" in href):
                if link.get("selector"):
                    return str(link["selector"])
        for btn in dom.get("buttons") or []:
            txt = str(btn.get("text") or "").strip().lower()
            aria = str(btn.get("aria_label") or "").strip().lower()
            if txt == needle or aria == needle or needle in txt or needle in aria:
                if btn.get("selector"):
                    return str(btn["selector"])
        return None

    async def _execute_plan_steps(
        self,
        *,
        task_id: str,
        steps: list[PlannedStep],
        start_index: int,
        confirm: bool,
        fallback_reason: str,
    ) -> None:
        total = max(1, len(steps))
        client_actions: list[dict[str, Any]] = []
        failed_notes: list[str] = []
        recovery_notes: list[str] = []
        last_err_cat: Optional[str] = None
        findings_by_url: dict[str, dict[str, Any]] = {}
        latest_dom: dict[str, Any] = {}
        screenshots: list[str] = []

        for idx in range(start_index, len(steps)):
            if task_id in self._cancel_flags:
                raise asyncio.CancelledError()
            step = steps[idx]

            # Dynamic Observe-Act target refinement if prior DOM observation matched a link/button
            if step.tool_name in ("click", "double_click"):
                raw_sel = str(step.args.get("selector") or "")
                is_raw_css = raw_sel.startswith(("#", ".", "/", "[")) or "=" in raw_sel
                if raw_sel and not is_raw_css and latest_dom:
                    matched_sel = self._find_matching_dom_selector(raw_sel, latest_dom)
                    if matched_sel:
                        step.args = {**step.args, "selector": matched_sel, "label_hint": raw_sel}

            needs_confirm, reason = is_destructive_tool(step.tool_name, step.args)
            if needs_confirm and not confirm:
                step.status = "AWAITING_CONFIRMATION"
                updated = self.memory.update_task(
                    task_id,
                    status="AWAITING_CONFIRMATION",
                    current_step_index=step.step_index,
                    total_steps=len(steps),
                    current_tool=step.tool_name,
                    plan_steps=[s.to_dict() for s in steps],
                    pending_confirmation={
                        "tool_name": step.tool_name,
                        "args": step.args,
                        "reason": reason,
                    },
                    summary=f"Confirmation required before '{step.tool_name}': {reason}",
                )
                await self._broadcast("awaiting_confirmation", task=updated, detail=reason)
                return

            step.status = "RUNNING"
            pct = min(95, int(((idx) / total) * 80) + 15)
            self.memory.update_task(
                task_id,
                current_step_index=step.step_index,
                current_tool=step.tool_name,
                progress_pct=pct,
                plan_steps=[s.to_dict() for s in steps],
            )
            await self._broadcast("step_started", task=self.memory.get_task(task_id), detail=f"Step {step.step_index}/{len(steps)}: {step.tool_name}")

            res_obj, err_msg, err_cat = await self._execute_single_tool_with_retry(
                task_id=task_id,
                step_index=step.step_index,
                tool_name=step.tool_name,
                args=step.args,
                confirmed=confirm,
            )

            # Dynamic Observe-Act recovery if a click/wait failed due to missing selector on stale/unscrolled page
            if err_msg and step.tool_name == "click":
                try:
                    await self.tools.execute("scroll_down", {"amount": 450}, confirmed=confirm)
                    fresh_dom = await self.tools.execute("inspect_page", {}, confirmed=confirm)
                    latest_dom = fresh_dom
                    hint = str(step.args.get("label_hint") or step.args.get("selector") or "")
                    alt_sel = self._find_matching_dom_selector(hint, fresh_dom)
                    if alt_sel:
                        retry_args = {**step.args, "selector": alt_sel}
                        res_obj, err_msg, err_cat = await self._execute_single_tool_with_retry(
                            task_id=task_id,
                            step_index=step.step_index,
                            tool_name="click",
                            args=retry_args,
                            confirmed=confirm,
                        )
                        if not err_msg:
                            recovery_notes.append(f"Recovered click on '{hint}' via re-inspection ({alt_sel}).")
                except Exception:
                    pass

            if err_msg:
                step.status = "FAILED"
                step.error_message = err_msg
                last_err_cat = err_cat
                failed_notes.append(f"{step.tool_name}: {err_msg}")
            else:
                step.status = "COMPLETED"
                step.result_summary = self._safe(json.dumps(res_obj, default=str)[:260])
                if isinstance(res_obj, dict):
                    if res_obj.get("client_browser_action"):
                        client_actions.append(res_obj["client_browser_action"])
                    if res_obj.get("screenshot_file"):
                        screenshots.append(str(res_obj["screenshot_file"]))
                    if step.tool_name in ("inspect_page", "extract_page_content", "find_links", "find_buttons"):
                        if step.tool_name == "inspect_page":
                            latest_dom = res_obj
                        page_url = str(res_obj.get("url") or self.tools.browser.last_url or "unknown")
                        entry = findings_by_url.setdefault(page_url, {"url": page_url})
                        if res_obj.get("title"):
                            entry["title"] = res_obj["title"]
                        if "sections_count" in res_obj:
                            entry["sections_count"] = res_obj.get("sections_count", 0)
                        if "forms_count" in res_obj:
                            entry["forms_count"] = res_obj.get("forms_count", 0)
                        if res_obj.get("headings"):
                            entry["headings"] = [h.get("text") if isinstance(h, dict) else str(h) for h in res_obj["headings"][:8]]
                        if res_obj.get("links") is not None:
                            entry["links_count"] = len(res_obj["links"])
                        if res_obj.get("buttons") is not None:
                            entry["buttons_count"] = len(res_obj["buttons"])
                        if res_obj.get("text_preview") or res_obj.get("text"):
                            entry["content_excerpt"] = str(res_obj.get("text_preview") or res_obj.get("text") or "")[:350]
                        if res_obj.get("js_errors"):
                            entry["js_errors"] = res_obj["js_errors"]
                        if res_obj.get("network_errors"):
                            entry["network_errors"] = res_obj["network_errors"]

        failed_count = sum(1 for s in steps if s.status == "FAILED")
        completed_count = sum(1 for s in steps if s.status == "COMPLETED")
        final_status = "COMPLETED" if completed_count > 0 or failed_count == 0 else "FAILED"
        browser_snap = self.tools.browser.status_snapshot()
        findings_list = list(findings_by_url.values())

        parts: list[str] = []
        if fallback_reason and not findings_list:
            parts.append(fallback_reason)
        if completed_count:
            parts.append(f"Completed {completed_count}/{len(steps)} step(s). Browser alive={browser_snap['alive']}.")
        if findings_list:
            parts.append("Browser QA Findings:")
            for f in findings_list:
                parts.append(
                    f"• {f.get('url')} ({f.get('title', 'No title')}): "
                    f"sections={f.get('sections_count', '?')}, links={f.get('links_count', '?')}, "
                    f"buttons={f.get('buttons_count', '?')}, forms={f.get('forms_count', '?')}"
                    + (f" | preview: {f.get('content_excerpt', '')[:120]}" if f.get("content_excerpt") else "")
                )
        else:
            for s in steps:
                if s.status == "COMPLETED" and s.result_summary:
                    parts.append(f"- {s.tool_name}: {s.result_summary[:180]}")
        if screenshots:
            parts.append(f"Screenshots captured: {', '.join(screenshots)}")
        if recovery_notes:
            parts.append("Recoveries: " + "; ".join(recovery_notes))
        if failed_notes:
            parts.append("Errors: " + "; ".join(failed_notes))

        task_row = self.memory.get_task(task_id) or {}
        summary = self._safe("\n".join(parts))
        report = {
            "planner_mode": task_row.get("planner_mode", "rule_fallback"),
            "fallback_reason": self._safe(fallback_reason),
            "steps_executed": len(steps),
            "steps_completed": completed_count,
            "steps_failed": failed_count,
            "client_browser_actions": client_actions,
            "findings": findings_list,
            "screenshots": screenshots,
            "browser": browser_snap,
            "overview_after": self.tools.get_context_summary(),
        }
        updated = self.memory.update_task(
            task_id,
            status=final_status,
            progress_pct=100,
            current_tool="",
            plan_steps=[s.to_dict() for s in steps],
            summary=summary,
            error_message="; ".join(failed_notes)[:500] if failed_notes else None,
            error_category=last_err_cat,
            recovery_note="; ".join(recovery_notes)[:500] if recovery_notes else self._safe(fallback_reason)[:500] or None,
            report=report,
            completed_at=datetime.now().isoformat(timespec="seconds"),
        )
        self.memory.add_memory(
            category="task_outcome",
            summary=f"[{final_status}] {task_row.get('command', '')[:90]} -> {completed_count}/{len(steps)} ok",
            context={"tools": [s.tool_name for s in steps], "failed": failed_count, "pages": len(findings_list)},
            source_task_id=task_id,
        )
        await self._broadcast("task_completed", task=updated, detail=summary[:140])

    async def _execute_single_tool_with_retry(
        self,
        *,
        task_id: str,
        step_index: int,
        tool_name: str,
        args: dict[str, Any],
        confirmed: bool,
    ) -> tuple[dict[str, Any], Optional[str], Optional[str]]:
        for attempt in range(1, self.MAX_TOOL_RETRIES + 2):
            t0 = time.perf_counter()
            try:
                res = await self.tools.execute(tool_name, args, confirmed=confirmed)
                dur_ms = int(round((time.perf_counter() - t0) * 1000))
                self.memory.record_tool_execution(
                    task_id=task_id,
                    step_index=step_index,
                    tool_name=tool_name,
                    args=args,
                    status="COMPLETED",
                    attempt=attempt,
                    duration_ms=dur_ms,
                    result=res,
                )
                return res, None, None
            except Exception as exc:
                dur_ms = int(round((time.perf_counter() - t0) * 1000))
                safe_msg = self._safe(str(exc))
                cls = classify_ai_error(safe_msg)
                self.memory.record_tool_execution(
                    task_id=task_id,
                    step_index=step_index,
                    tool_name=tool_name,
                    args=args,
                    status="RETRYING" if (cls.recoverable and attempt <= self.MAX_TOOL_RETRIES) else "FAILED",
                    attempt=attempt,
                    duration_ms=dur_ms,
                    error_message=safe_msg,
                )
                if cls.recoverable and attempt <= self.MAX_TOOL_RETRIES:
                    await asyncio.sleep(0.8 * attempt)
                    continue
                return {}, f"{safe_msg} ({cls.suggested_fix})", cls.category
        return {}, "Unexpected execution failure.", "UNKNOWN"
