import asyncio
import base64
import hashlib
import hmac
import os
import re
import sqlite3
import time
import uuid
from datetime import datetime
from enum import Enum
from pathlib import Path
from typing import Optional

from pydantic import BaseModel, Field

ALLOWED_PROXY_PROTOCOLS = {"http", "https", "socks5"}
METADATA_HOSTS = {"169.254.169.254", "metadata.google.internal"}


class AgentProxyHealth(str, Enum):
    UNTESTED = "UNTESTED"
    HEALTHY = "HEALTHY"
    TIMEOUT = "TIMEOUT"
    AUTH_EXPIRED = "AUTH_EXPIRED"
    UNAVAILABLE = "UNAVAILABLE"
    UNHEALTHY = "UNHEALTHY"


def redact_proxy_secrets(text: str, extra_secrets: Optional[list[str]] = None) -> str:
    """Scrub embedded URL credentials, user:pass pairs, and proxy auth headers."""
    safe = text or ""
    if extra_secrets:
        for secret in extra_secrets:
            if secret and len(secret) >= 3:
                safe = safe.replace(secret, "[REDACTED]")
    safe = re.sub(r"://[^:@/\s]+:[^@/\s]+@", "://***:***@", safe)
    safe = re.sub(r"Proxy-Authorization:\s*\S+(\s+\S+)?", "Proxy-Authorization: [REDACTED]", safe, flags=re.IGNORECASE)
    safe = re.sub(r"\b([a-zA-Z0-9.-]+:\d{2,5}):[^\s:,;]+:[^\s:,;]+\b", r"\1:***", safe)
    return safe


class CredentialCipher:
    """Encrypts approved proxy credentials at rest using Fernet (AES-128-CBC + HMAC-SHA256).

    Reads PROXY_CREDENTIAL_KEY from the backend environment. If unset, generates an
    ephemeral process-only key so plaintext credentials are never written to SQLite.
    When the optional cryptography wheel is unavailable, falls back to stdlib
    HMAC-SHA256 + SHA-256 CTR authenticated encryption (never plaintext).
    """

    def __init__(self, key: str = "") -> None:
        self.key_source = "env" if key.strip() else "ephemeral"
        self._fernet = None
        self._raw_key: Optional[bytes] = None
        try:
            from cryptography.fernet import Fernet

            raw = key.strip().encode("utf-8") if key.strip() else Fernet.generate_key()
            candidate = Fernet(raw)
            if (
                not getattr(Fernet, "__module__", "").startswith("cryptography.")
                or candidate.encrypt(b"probe") == b"probe"
            ):
                raise RuntimeError("Real cryptography.fernet unavailable")
            self._fernet = candidate
        except Exception:
            self._fernet = None
            seed = key.strip().encode("utf-8") if key.strip() else os.urandom(32)
            self._raw_key = hashlib.sha256(seed).digest()

    @property
    def fernet_ready(self) -> bool:
        return self._fernet is not None or self._raw_key is not None

    @staticmethod
    def _ctr_xor(key: bytes, nonce: bytes, data: bytes) -> bytes:
        out = bytearray(len(data))
        counter = 0
        offset = 0
        while offset < len(data):
            block = hashlib.sha256(key + nonce + counter.to_bytes(4, "big")).digest()
            take = min(len(block), len(data) - offset)
            for i in range(take):
                out[offset + i] = data[offset + i] ^ block[i]
            offset += take
            counter += 1
        return bytes(out)

    def encrypt(self, plaintext: str) -> str:
        if not plaintext:
            return ""
        if self._fernet is not None:
            return self._fernet.encrypt(plaintext.encode("utf-8")).decode("ascii")
        if self._raw_key is None:
            raise RuntimeError("No cipher key initialized; cannot encrypt proxy credentials.")
        nonce = os.urandom(16)
        enc_key = hashlib.sha256(b"enc:" + self._raw_key).digest()
        mac_key = hashlib.sha256(b"mac:" + self._raw_key).digest()
        ct = self._ctr_xor(enc_key, nonce, plaintext.encode("utf-8"))
        tag = hmac.new(mac_key, nonce + ct, hashlib.sha256).digest()
        token = base64.urlsafe_b64encode(nonce + ct + tag).decode("ascii")
        return f"s256:{token}"

    def decrypt(self, ciphertext: str) -> str:
        if not ciphertext:
            return ""
        if ciphertext.startswith("s256:"):
            if self._raw_key is None:
                raise RuntimeError("Cannot decrypt s256 token without matching key.")
            raw = base64.urlsafe_b64decode(ciphertext[5:].encode("ascii"))
            if len(raw) < 48:
                raise ValueError("Corrupted credential token.")
            nonce, ct, tag = raw[:16], raw[16:-32], raw[-32:]
            enc_key = hashlib.sha256(b"enc:" + self._raw_key).digest()
            mac_key = hashlib.sha256(b"mac:" + self._raw_key).digest()
            expected = hmac.new(mac_key, nonce + ct, hashlib.sha256).digest()
            if not hmac.compare_digest(tag, expected):
                raise ValueError("Credential authentication failed.")
            return self._ctr_xor(enc_key, nonce, ct).decode("utf-8")
        if self._fernet is None:
            raise RuntimeError("Fernet cipher unavailable; cannot decrypt stored proxy credentials.")
        return self._fernet.decrypt(ciphertext.encode("ascii")).decode("utf-8")


class AgentProxyAddRequest(BaseModel):
    label: str = Field(default="", max_length=80)
    protocol: str = Field(default="http", max_length=12)
    host: str = Field(..., min_length=1, max_length=255)
    port: int = Field(..., ge=1, le=65535)
    username: str = Field(default="", max_length=128)
    password: str = Field(default="", max_length=256)
    country: str = Field(default="UNKNOWN", max_length=16)
    approved: bool = True
    check_now: bool = True


class AgentProxyView(BaseModel):
    """Public API representation — NEVER contains username, password, or encrypted blob."""

    id: str
    label: str
    endpoint: str
    host: str
    port: int
    protocol: str
    country: str
    has_credentials: bool
    approved: bool
    health_status: AgentProxyHealth
    latency_ms: Optional[int] = None
    failure_count: int = 0
    consecutive_failures: int = 0
    last_error: Optional[str] = None
    last_checked_at: Optional[str] = None
    last_used_at: Optional[str] = None
    created_at: str


class AgentProxyHealthManager:
    """Secure, authorized proxy pool & health monitor for Autonomous AI Agent Mode."""

    UNHEALTHY_THRESHOLD = 2

    def __init__(self, db_path: str = "tabpulse_qa.db", credential_key: str = "") -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.cipher = CredentialCipher(credential_key)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        return conn

    def _init_schema(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS agent_proxies (
                    id TEXT PRIMARY KEY,
                    label TEXT NOT NULL DEFAULT '',
                    protocol TEXT NOT NULL,
                    host TEXT NOT NULL,
                    port INTEGER NOT NULL,
                    country TEXT NOT NULL DEFAULT 'UNKNOWN',
                    cred_encrypted TEXT NOT NULL DEFAULT '',
                    has_credentials INTEGER NOT NULL DEFAULT 0,
                    approved INTEGER NOT NULL DEFAULT 1,
                    health_status TEXT NOT NULL DEFAULT 'UNTESTED',
                    latency_ms INTEGER,
                    failure_count INTEGER NOT NULL DEFAULT 0,
                    consecutive_failures INTEGER NOT NULL DEFAULT 0,
                    last_error TEXT,
                    last_checked_at TEXT,
                    last_used_at TEXT,
                    created_at TEXT NOT NULL,
                    UNIQUE(protocol, host, port)
                )
                """
            )

    def _row_to_view(self, r: sqlite3.Row) -> AgentProxyView:
        return AgentProxyView(
            id=r["id"],
            label=r["label"],
            endpoint=f"{r['protocol']}://{r['host']}:{r['port']}",
            host=r["host"],
            port=int(r["port"]),
            protocol=r["protocol"],
            country=r["country"],
            has_credentials=bool(r["has_credentials"]),
            approved=bool(r["approved"]),
            health_status=AgentProxyHealth(r["health_status"]),
            latency_ms=r["latency_ms"],
            failure_count=int(r["failure_count"]),
            consecutive_failures=int(r["consecutive_failures"]),
            last_error=r["last_error"],
            last_checked_at=r["last_checked_at"],
            last_used_at=r["last_used_at"],
            created_at=r["created_at"],
        )

    def add_approved_proxy(self, req: AgentProxyAddRequest) -> AgentProxyView:
        proto = req.protocol.strip().lower()
        if proto == "socks":
            proto = "socks5"
        if proto not in ALLOWED_PROXY_PROTOCOLS:
            raise ValueError("Supported proxy protocols: http, https, socks5.")

        host = req.host.strip().lower()
        if not host or " " in host or len(host) > 253 or host in METADATA_HOSTS:
            raise ValueError("Invalid or restricted proxy host.")

        has_creds = bool(req.username.strip() or req.password)
        cred_blob = ""
        if has_creds:
            if not self.cipher.fernet_ready:
                raise RuntimeError(
                    "Encrypted credential storage requires 'cryptography' package and a valid PROXY_CREDENTIAL_KEY."
                )
            cred_payload = f"{req.username.strip()}\n{req.password}"
            cred_blob = self.cipher.encrypt(cred_payload)

        pid = str(uuid.uuid4())
        now = datetime.now().isoformat(timespec="seconds")
        country = (req.country.strip().upper() or "UNKNOWN")[:16]

        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO agent_proxies (
                    id, label, protocol, host, port, country,
                    cred_encrypted, has_credentials, approved, health_status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(protocol, host, port) DO UPDATE SET
                    label = excluded.label,
                    country = excluded.country,
                    cred_encrypted = CASE WHEN excluded.has_credentials = 1 THEN excluded.cred_encrypted ELSE agent_proxies.cred_encrypted END,
                    has_credentials = CASE WHEN excluded.has_credentials = 1 THEN 1 ELSE agent_proxies.has_credentials END,
                    approved = excluded.approved
                """,
                (
                    pid,
                    req.label.strip()[:80],
                    proto,
                    host,
                    req.port,
                    country,
                    cred_blob,
                    1 if has_creds else 0,
                    1 if req.approved else 0,
                    AgentProxyHealth.UNTESTED.value,
                    now,
                ),
            )
            row = conn.execute(
                "SELECT * FROM agent_proxies WHERE protocol = ? AND host = ? AND port = ?",
                (proto, host, req.port),
            ).fetchone()
        return self._row_to_view(row)

    def list_proxies(self) -> list[AgentProxyView]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM agent_proxies ORDER BY approved DESC, CASE health_status WHEN 'HEALTHY' THEN 0 WHEN 'UNTESTED' THEN 1 ELSE 2 END, COALESCE(latency_ms, 999999) ASC"
            ).fetchall()
        return [self._row_to_view(r) for r in rows]

    def get_proxy(self, proxy_id: str) -> Optional[AgentProxyView]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM agent_proxies WHERE id = ?", (proxy_id,)).fetchone()
        return self._row_to_view(row) if row else None

    def get_decrypted_credentials(self, proxy_id: str) -> tuple[str, str]:
        """Server-internal only. Never expose return value in HTTP responses or logs."""
        with self._connect() as conn:
            row = conn.execute("SELECT cred_encrypted FROM agent_proxies WHERE id = ?", (proxy_id,)).fetchone()
        if not row or not row["cred_encrypted"]:
            return "", ""
        plain = self.cipher.decrypt(row["cred_encrypted"])
        if "\n" not in plain:
            return plain, ""
        user, pwd = plain.split("\n", 1)
        return user, pwd

    def get_playwright_proxy_config(self, proxy_id: str) -> Optional[dict[str, str]]:
        """Build Playwright context proxy dict server-side (never serialize to frontend)."""
        view = self.get_proxy(proxy_id)
        if not view:
            return None
        cfg: dict[str, str] = {"server": view.endpoint}
        if view.has_credentials:
            user, pwd = self.get_decrypted_credentials(proxy_id)
            if user:
                cfg["username"] = user
            if pwd:
                cfg["password"] = pwd
        return cfg

    def remove_proxy(self, proxy_id: str) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM agent_proxies WHERE id = ?", (proxy_id,))

    def mark_used(self, proxy_id: str) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute("UPDATE agent_proxies SET last_used_at = ? WHERE id = ?", (now, proxy_id))

    def _record_health(
        self,
        proxy_id: str,
        status: AgentProxyHealth,
        latency_ms: Optional[int],
        error: Optional[str],
    ) -> AgentProxyView:
        now = datetime.now().strftime("%H:%M:%S")
        safe_err = redact_proxy_secrets(error or "")[:120] or None
        with self._connect() as conn:
            cur = conn.execute(
                "SELECT failure_count, consecutive_failures FROM agent_proxies WHERE id = ?",
                (proxy_id,),
            ).fetchone()
            fail_total = int(cur["failure_count"]) if cur else 0
            consec = int(cur["consecutive_failures"]) if cur else 0

            if status == AgentProxyHealth.HEALTHY:
                consec = 0
                final_status = AgentProxyHealth.HEALTHY
            else:
                fail_total += 1
                consec += 1
                if status == AgentProxyHealth.AUTH_EXPIRED:
                    final_status = AgentProxyHealth.AUTH_EXPIRED
                elif consec >= self.UNHEALTHY_THRESHOLD and status in (
                    AgentProxyHealth.TIMEOUT,
                    AgentProxyHealth.UNAVAILABLE,
                ):
                    final_status = AgentProxyHealth.UNHEALTHY
                else:
                    final_status = status

            conn.execute(
                """
                UPDATE agent_proxies
                SET health_status = ?, latency_ms = ?, failure_count = ?, consecutive_failures = ?,
                    last_error = ?, last_checked_at = ?
                WHERE id = ?
                """,
                (final_status.value, latency_ms, fail_total, consec, safe_err, now, proxy_id),
            )
            row = conn.execute("SELECT * FROM agent_proxies WHERE id = ?", (proxy_id,)).fetchone()
        return self._row_to_view(row)

    def mark_failure(self, proxy_id: str, status: AgentProxyHealth, error: str) -> Optional[AgentProxyView]:
        if not self.get_proxy(proxy_id):
            return None
        return self._record_health(proxy_id, status, None, error)

    async def check_proxy_health(self, proxy_id: str, timeout_s: float = 5.0) -> Optional[AgentProxyView]:
        """Real connectivity check detecting timeout, unavailable server, and expired 407 auth."""
        view = self.get_proxy(proxy_id)
        if not view:
            return None

        t0 = time.perf_counter()
        secrets_to_scrub: list[str] = []
        writer = None
        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection(view.host, view.port),
                timeout=timeout_s,
            )
            if view.protocol in ("http", "https"):
                auth_line = ""
                if view.has_credentials:
                    try:
                        user, pwd = self.get_decrypted_credentials(proxy_id)
                        secrets_to_scrub.extend([user, pwd])
                        if user or pwd:
                            tok = base64.b64encode(f"{user}:{pwd}".encode("utf-8")).decode("ascii")
                            auth_line = f"Proxy-Authorization: Basic {tok}\r\n"
                    except Exception as exc:
                        return self._record_health(
                            proxy_id,
                            AgentProxyHealth.AUTH_EXPIRED,
                            None,
                            f"Credential decrypt failed: {exc}",
                        )
                probe_req = (
                    f"CONNECT example.com:443 HTTP/1.1\r\n"
                    f"Host: example.com:443\r\n"
                    f"{auth_line}"
                    f"Proxy-Connection: close\r\n\r\n"
                ).encode("ascii")
                writer.write(probe_req)
                await asyncio.wait_for(writer.drain(), timeout=timeout_s)
                first_line = await asyncio.wait_for(reader.readline(), timeout=timeout_s)
                status_text = first_line.decode("latin-1", errors="ignore").strip()
                latency = max(1, int((time.perf_counter() - t0) * 1000))
                if " 407 " in status_text or "407 Proxy" in status_text:
                    return self._record_health(
                        proxy_id,
                        AgentProxyHealth.AUTH_EXPIRED,
                        latency,
                        "Proxy returned 407 (credentials expired or invalid).",
                    )
                if " 401 " in status_text or " 403 " in status_text:
                    return self._record_health(
                        proxy_id,
                        AgentProxyHealth.AUTH_EXPIRED,
                        latency,
                        f"Proxy auth rejected ({status_text[:40]}).",
                    )
                if status_text.startswith("HTTP/"):
                    return self._record_health(proxy_id, AgentProxyHealth.HEALTHY, latency, None)

            latency = max(1, int((time.perf_counter() - t0) * 1000))
            return self._record_health(proxy_id, AgentProxyHealth.HEALTHY, latency, None)
        except asyncio.TimeoutError:
            return self._record_health(
                proxy_id,
                AgentProxyHealth.TIMEOUT,
                None,
                f"Connection timed out after {timeout_s:.1f}s.",
            )
        except (ConnectionRefusedError, OSError) as exc:
            safe_err = redact_proxy_secrets(str(exc), secrets_to_scrub)
            return self._record_health(
                proxy_id,
                AgentProxyHealth.UNAVAILABLE,
                None,
                f"Proxy unavailable: {safe_err}",
            )
        except Exception as exc:
            safe_err = redact_proxy_secrets(str(exc), secrets_to_scrub)
            return self._record_health(
                proxy_id,
                AgentProxyHealth.UNHEALTHY,
                None,
                safe_err,
            )
        finally:
            if writer is not None:
                writer.close()
                try:
                    await writer.wait_closed()
                except Exception:
                    pass

    async def check_all_health(self, concurrency: int = 5) -> list[AgentProxyView]:
        proxies = self.list_proxies()
        sem = asyncio.Semaphore(max(1, min(10, concurrency)))

        async def _run(pid: str) -> None:
            async with sem:
                await self.check_proxy_health(pid)

        await asyncio.gather(*[_run(p.id) for p in proxies])
        return self.list_proxies()

    def select_healthy_proxy(
        self,
        exclude_ids: Optional[set[str]] = None,
        preferred_country: str = "",
    ) -> Optional[AgentProxyView]:
        """Select a pre-approved healthy proxy, preferring distinct unused nodes."""
        excl = exclude_ids or set()
        approved = [p for p in self.list_proxies() if p.approved and p.health_status == AgentProxyHealth.HEALTHY]
        if preferred_country.strip() and preferred_country.strip().upper() != "ALL":
            cc = preferred_country.strip().upper()
            matched = [p for p in approved if p.country.upper() == cc]
            if matched:
                approved = matched
        if not approved:
            return None
        distinct = [p for p in approved if p.id not in excl]
        pool = distinct if distinct else approved
        pool.sort(key=lambda p: (p.consecutive_failures, p.latency_ms or 999_999, p.last_used_at or ""))
        return pool[0]

    def summary_counts(self) -> dict[str, int]:
        counts = {
            "total": 0,
            "approved": 0,
            "healthy": 0,
            "unhealthy": 0,
            "auth_expired": 0,
            "timeout": 0,
            "unavailable": 0,
            "untested": 0,
        }
        for p in self.list_proxies():
            counts["total"] += 1
            if p.approved:
                counts["approved"] += 1
            key = p.health_status.value.lower()
            if key in counts:
                counts[key] += 1
        return counts
