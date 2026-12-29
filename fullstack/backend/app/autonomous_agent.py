import asyncio
import json
import sqlite3
import time
import uuid
from datetime import datetime
from enum import Enum
from pathlib import Path
from typing import Any, Awaitable, Callable, Optional
from urllib.parse import urlparse

import httpx
from pydantic import BaseModel, Field

from .agent_proxy_health import AgentProxyHealth, AgentProxyHealthManager, AgentProxyView, redact_proxy_secrets
from .browser_session import PersistentBrowserEngine
from .lambdatest_service import (
    AUTOMATION_API_EU,
    AUTOMATION_API_US,
    MOBILE_API_BASE,
    MOBILE_HUB_BASE,
    _extract_int,
    redact_lt_secrets,
    validate_authorized_url,
)


class AgentState(str, Enum):
    IDLE = "IDLE"
    VALIDATING = "VALIDATING"
    SELECTING_DEVICE = "SELECTING_DEVICE"
    CHECKING_CONNECTION = "CHECKING_CONNECTION"
    STARTING_BROWSER = "STARTING_BROWSER"
    LOADING_WEBSITE = "LOADING_WEBSITE"
    INSPECTING_PAGE = "INSPECTING_PAGE"
    RECOVERING_ERROR = "RECOVERING_ERROR"
    ENDING_SESSION = "ENDING_SESSION"
    SELECTING_NEXT_DEVICE = "SELECTING_NEXT_DEVICE"
    COMPLETED = "COMPLETED"
    FAILED = "FAILED"


class ErrorCategory(str, Enum):
    AUTH_ERROR = "AUTH_ERROR"
    QUOTA_EXCEEDED = "QUOTA_EXCEEDED"
    DEVICE_UNAVAILABLE = "DEVICE_UNAVAILABLE"
    PROXY_AUTH_EXPIRED = "PROXY_AUTH_EXPIRED"
    PROXY_FAILURE = "PROXY_FAILURE"
    TIMEOUT = "TIMEOUT"
    BROWSER_CRASH = "BROWSER_CRASH"
    NAVIGATION_ERROR = "NAVIGATION_ERROR"
    UNKNOWN_ERROR = "UNKNOWN_ERROR"


class AgentStartRequest(BaseModel):
    website_url: str = Field(..., min_length=4, max_length=1000)
    loop_count: int = Field(default=2, ge=1, le=20)
    max_sessions: int = Field(default=5, ge=1, le=50)
    max_retries_per_session: int = Field(default=2, ge=0, le=3)
    dwell_seconds: int = Field(default=35, ge=3, le=120)
    parallel_tabs: int = Field(default=1, ge=1, le=5)
    preferred_android_version: str = Field(default="", max_length=16)
    preferred_country: str = Field(default="", max_length=16)
    use_approved_proxies: bool = True
    selected_proxy_id: Optional[str] = None
    verify_exit_ip: bool = False
    ip_check_url: Optional[str] = None
    check_internal_links: bool = True
    inspect_forms_and_buttons: bool = True
    inspect_responsive_layout: bool = True
    inspect_ad_placements: bool = True
    test_authorized_tabs: bool = True
    execution_mode: str = Field(default="auto", max_length=24)
    keep_browser_alive: bool = True


class AgentDecisionRecord(BaseModel):
    id: str
    run_id: str
    from_state: str
    to_state: str
    action: str
    reason: str
    device: str = ""
    proxy: str = ""
    created_at: str


class AgentRecoveryRecord(BaseModel):
    id: str
    run_id: str
    loop_index: int
    error_category: str
    cause: str
    recovery_action: str
    retry_attempt: int
    outcome: str
    created_at: str


class AgentSessionReport(BaseModel):
    id: str
    run_id: str
    loop_index: int
    session_id: str
    website_url: str
    device_model: str
    os_version: str
    browser_version: str
    proxy_label: str
    duration_seconds: float
    status: str
    sections_inspected: int = 0
    internal_links_checked: int = 0
    broken_links_found: int = 0
    tabs_tested: int = 0
    forms_found: int = 0
    buttons_found: int = 0
    responsive_overflow: bool = False
    viewport_summary: str = ""
    ad_placements_detected: int = 0
    ad_visible_count: int = 0
    ad_blocker_disabled: bool = True
    screenshots_enabled: bool = False
    js_errors: int = 0
    network_errors: int = 0
    notes: str = ""
    created_at: str


class AgentStatusSnapshot(BaseModel):
    enabled: bool = True
    state: AgentState = AgentState.IDLE
    paused: bool = False
    run_id: Optional[str] = None
    configured: bool = False
    execution_mode: str = "playwright"
    browser_alive: bool = False
    region: str = "us"
    website_url: Optional[str] = None
    browser_status: str = "IDLE"
    current_device: Optional[str] = None
    current_proxy: Optional[str] = None
    proxy_connection_status: str = "UNVERIFIED"
    verified_exit_ip: Optional[str] = None
    active_tabs: list[dict[str, Any]] = []
    completed_loops: int = 0
    target_loops: int = 0
    sessions_used: int = 0
    max_sessions: int = 5
    remaining_session_budget: int = 5
    eligible_device_count: int = 0
    quota_running: Optional[int] = None
    quota_max: Optional[int] = None
    proxy_health_counts: dict[str, int] = {}
    credential_key_source: str = "ephemeral"
    ad_blocker_disabled: bool = True
    screenshots_disabled: bool = True
    last_error: Optional[str] = None
    logs: list[dict[str, str]] = []


def filter_free_eligible_android_devices(payload: Any, preferred_os_version: str = "") -> list[dict[str, str]]:
    """Select ONLY eligible free-plan available real Android devices; never paid devices."""
    candidates: list[dict[str, Any]] = []
    if isinstance(payload, dict):
        for key in ("android", "devices", "data", "list"):
            val = payload.get(key)
            if isinstance(val, list):
                candidates.extend(val)
            elif isinstance(val, dict):
                for sub_val in val.values():
                    if isinstance(sub_val, list):
                        candidates.extend(sub_val)
    elif isinstance(payload, list):
        candidates = payload

    out: list[dict[str, str]] = []
    seen: set[tuple[str, str]] = set()
    pref = preferred_os_version.strip()

    for item in candidates:
        if not isinstance(item, dict):
            continue
        os_name = str(item.get("os") or item.get("platformName") or item.get("platform") or "android").lower()
        if "android" not in os_name and os_name != "":
            continue
        # Strictly exclude paid/enterprise/unavailable devices
        if item.get("isPaid") is True or item.get("paidOnly") is True or item.get("requiresPaidPlan") is True:
            continue
        plan_tag = str(item.get("plan") or item.get("tier") or item.get("pricing") or "").lower()
        if any(tok in plan_tag for tok in ("paid", "enterprise", "premium", "pro_only")):
            continue
        if item.get("isAvailable") is False or str(item.get("status", "")).lower() in ("busy", "unavailable", "offline"):
            continue

        name = str(item.get("deviceName") or item.get("model") or item.get("name") or "").strip()
        if not name:
            continue
        versions = item.get("os_version") or item.get("osVersion") or item.get("platformVersion") or item.get("versions") or []
        if isinstance(versions, list):
            ver_list = [str(v.get("version") if isinstance(v, dict) else v).strip() for v in versions if v]
        else:
            ver_list = [str(versions).strip()] if versions else ["13"]

        chosen_ver = pref if pref and pref in ver_list else (ver_list[0] if ver_list else "13")
        key = (name, chosen_ver)
        if key not in seen:
            seen.add(key)
            out.append({"deviceName": name, "platformVersion": chosen_ver})

    if pref:
        out.sort(key=lambda d: 0 if d["platformVersion"] == pref else 1)
    return out


def classify_error(error_message: str, status_code: Optional[int] = None) -> ErrorCategory:
    """Rule-based AI error classifier for intelligent bounded recovery."""
    msg = (error_message or "").lower()
    if status_code in (401, 403) and "proxy" not in msg:
        return ErrorCategory.AUTH_ERROR
    if status_code in (402, 429) or any(k in msg for k in ("quota", "concurrency", "plan limit", "rate limit", "upgrade")):
        return ErrorCategory.QUOTA_EXCEEDED
    if status_code == 407 or any(k in msg for k in ("407", "proxy auth", "credentials expired", "proxy authentication")):
        return ErrorCategory.PROXY_AUTH_EXPIRED
    if any(k in msg for k in ("proxy", "err_proxy", "tunnel", "socks")):
        return ErrorCategory.PROXY_FAILURE
    if any(k in msg for k in ("device unavailable", "device busy", "no available device", "already in use", "allocation failed")):
        return ErrorCategory.DEVICE_UNAVAILABLE
    if any(k in msg for k in ("timeout", "timed out", "err_timed_out")):
        return ErrorCategory.TIMEOUT
    if any(k in msg for k in ("session deleted", "no such session", "browser closed", "crashed", "disconnected")):
        return ErrorCategory.BROWSER_CRASH
    if any(k in msg for k in ("err_name_not_resolved", "navigation", "err_connection", "http ")):
        return ErrorCategory.NAVIGATION_ERROR
    return ErrorCategory.UNKNOWN_ERROR


def decide_recovery_action(
    category: ErrorCategory,
    retry_attempt: int,
    max_retries: int,
) -> tuple[bool, str]:
    """Return (should_retry, recovery_action_label)."""
    if category == ErrorCategory.AUTH_ERROR:
        return False, "abort_credentials_rejected"
    if category == ErrorCategory.QUOTA_EXCEEDED:
        return False, "stop_respect_quota"
    if retry_attempt >= max_retries:
        return False, "stop_retry_limit_reached"
    if category == ErrorCategory.DEVICE_UNAVAILABLE:
        return True, "switch_eligible_device"
    if category in (ErrorCategory.PROXY_AUTH_EXPIRED, ErrorCategory.PROXY_FAILURE):
        return True, "check_and_rotate_approved_proxy"
    if category == ErrorCategory.BROWSER_CRASH:
        return True, "restart_browser_session"
    if category == ErrorCategory.TIMEOUT:
        return True, "retry_with_fresh_session"
    if category == ErrorCategory.NAVIGATION_ERROR:
        return True, "retry_navigation"
    return True, "retry_bounded"


def build_agent_android_capabilities(
    device_name: str,
    platform_version: str,
    run_name: str,
    build_name: str = "TabPulse Autonomous AI Agent QA",
) -> dict[str, Any]:
    """W3C capabilities with screenshots & video hard-disabled and no ad blocker added."""
    return {
        "capabilities": {
            "alwaysMatch": {
                "platformName": "Android",
                "browserName": "Chrome",
                "appium:deviceName": device_name,
                "appium:platformVersion": platform_version,
                "goog:chromeOptions": {
                    # Keep clean default Chrome with no ad-blocking extension installed
                    "args": ["--disable-popup-blocking"]
                },
                "lt:options": {
                    "w3c": True,
                    "isRealMobile": True,
                    "platformName": "Android",
                    "deviceName": device_name,
                    "platformVersion": platform_version,
                    "browserName": "Chrome",
                    "build": build_name,
                    "name": run_name,
                    # Hard-disable screenshots & video capture for strict privacy
                    "visual": False,
                    "video": False,
                    "console": True,
                    "network": False,
                    "idleTimeout": 120,
                    "autoAcceptAlerts": True,
                },
            }
        }
    }


# Read-only autonomous inspection script — NEVER clicks real advertisements or submits payment forms!
JS_AUTONOMOUS_INSPECT = """
const cfg = arguments[0] || {};
window.__tpAgentErrors = window.__tpAgentErrors || [];
if (!window.__tpAgentHooked) {
  window.__tpAgentHooked = true;
  window.addEventListener('error', (e) => window.__tpAgentErrors.push(String(e.message || 'error').slice(0, 120)));
  window.addEventListener('unhandledrejection', (e) => window.__tpAgentErrors.push(String(e.reason || 'rejection').slice(0, 120)));
}

const vw = window.innerWidth || document.documentElement.clientWidth || 0;
const vh = window.innerHeight || document.documentElement.clientHeight || 0;
const sw = document.documentElement.scrollWidth || 0;
const hasViewportMeta = !!document.querySelector('meta[name="viewport"]');
const responsiveOverflow = sw > vw + 2;

let formsFound = 0;
let buttonsFound = 0;
if (cfg.inspect_forms_and_buttons !== false) {
  formsFound = document.querySelectorAll('form').length;
  buttonsFound = document.querySelectorAll('button, [role="button"], input[type="submit"], input[type="button"]').length;
}

// Read-only ad placement detection (NO clicks, NO artificial impressions)
let adPlacements = 0;
let adVisible = 0;
if (cfg.inspect_ad_placements !== false) {
  const adSelectors = [
    '[data-ad-slot]', '[data-test-ad]', '[data-staging-creative]',
    'ins.adsbygoogle', '.adsbygoogle', '[id*="google_ads"]',
    '[id*="ad-slot"]', '[class*="ad-slot"]', '[class*="ad-container"]',
    'iframe[src*="ad"]', 'iframe[id*="ad"]'
  ];
  const seen = new Set();
  for (const sel of adSelectors) {
    try {
      document.querySelectorAll(sel).forEach(el => {
        if (!seen.has(el)) {
          seen.add(el);
          adPlacements++;
          const r = el.getBoundingClientRect();
          const cs = window.getComputedStyle(el);
          if (cs.display !== 'none' && cs.visibility !== 'hidden' && r.width > 0 && r.height > 0) {
            adVisible++;
          }
        }
      });
    } catch (_) {}
  }
}

// Same-origin internal links (max 10) for safe broken-link check
const origin = window.location.origin;
const internalLinks = [];
const linkSet = new Set();
if (cfg.check_internal_links !== false) {
  Array.from(document.querySelectorAll('a[href]')).forEach(a => {
    try {
      const u = new URL(a.href, origin);
      if (u.origin === origin && !u.hash && (u.protocol === 'http:' || u.protocol === 'https:')) {
        if (!linkSet.has(u.href) && internalLinks.length < 10) {
          linkSet.add(u.href);
          internalLinks.push(u.href);
        }
      }
    } catch (_) {}
  });
}

// Same-origin network resource errors
let networkErrors = 0;
try {
  const res = performance.getEntriesByType('resource') || [];
  for (const r of res) {
    if (typeof r.responseStatus === 'number' && r.responseStatus >= 400) {
      networkErrors++;
    }
  }
} catch (_) {}

return {
  readyState: document.readyState,
  title: (document.title || '').slice(0, 100),
  viewport_summary: `${vw}x${vh} meta=${hasViewportMeta ? 'yes' : 'no'}`,
  responsive_overflow: responsiveOverflow,
  scrollHeight: Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement.scrollHeight || 0),
  innerHeight: vh || 700,
  forms_found: formsFound,
  buttons_found: buttonsFound,
  ad_placements: adPlacements,
  ad_visible: adVisible,
  internal_links: internalLinks,
  js_errors: (window.__tpAgentErrors || []).slice(0, 30).length,
  network_errors: networkErrors
};
"""


class AutonomousAgentService:
    """Autonomous AI Agent Mode + Multi-Tab Website QA Mode integrated with Playwright & LambdaTest."""

    MAX_CONSECUTIVE_FAILURES = 4

    def __init__(
        self,
        db_path: str = "tabpulse_qa.db",
        username: str = "",
        access_key: str = "",
        region: str = "us",
        proxy_credential_key: str = "",
        browser_engine: Optional[PersistentBrowserEngine] = None,
        main_proxy_manager: Optional[Any] = None,
        on_update: Optional[Callable[[AgentStatusSnapshot], Awaitable[None]]] = None,
    ) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._username = username.strip()
        self._access_key = access_key.strip()
        self.region = (region or "us").strip().lower()
        self.browser_engine = browser_engine or PersistentBrowserEngine(
            headless=True,
            proxy_manager=main_proxy_manager,
        )
        if main_proxy_manager is not None and getattr(self.browser_engine, "proxy_manager", None) is None:
            self.browser_engine.proxy_manager = main_proxy_manager
        self.main_proxy_manager = main_proxy_manager
        self.on_update = on_update

        self.proxy_manager = AgentProxyHealthManager(
            db_path=str(self.db_path),
            credential_key=proxy_credential_key,
        )

        self.enabled = True
        self.state = AgentState.IDLE
        self._paused = False
        self.run_id: Optional[str] = None
        self.execution_mode = "lambdatest" if (self._username and self._access_key) else "playwright"
        self.website_url: Optional[str] = None
        self.browser_status = "IDLE"
        self.current_device: Optional[str] = None
        self.current_proxy: Optional[str] = None
        self.proxy_connection_status: str = "UNVERIFIED"
        self.verified_exit_ip: Optional[str] = None
        self.active_tabs: dict[int, dict[str, Any]] = {}
        self.completed_loops = 0
        self.target_loops = 0
        self.sessions_used = 0
        self.max_sessions = 5
        self.eligible_device_count = 0
        self.quota_running: Optional[int] = None
        self.quota_max: Optional[int] = None
        self.last_error: Optional[str] = None
        self.logs: list[dict[str, str]] = []

        self._task: Optional[asyncio.Task] = None
        self._stop_event = asyncio.Event()
        self._active_remote_sessions: set[str] = set()
        self._unavailable_devices: set[str] = set()
        self._consecutive_failures = 0

        self._init_schema()
        self._log("INFO", "Autonomous AI Agent Mode ready (Playwright Chromium + LambdaTest integrated).")

    @property
    def is_configured(self) -> bool:
        return bool(self._username and self._access_key)

    @property
    def _automation_api_base(self) -> str:
        return AUTOMATION_API_EU if self.region == "eu" else AUTOMATION_API_US

    def _auth_header(self) -> dict[str, str]:
        import base64

        encoded = base64.b64encode(f"{self._username}:{self._access_key}".encode("utf-8")).decode("ascii")
        return {"Authorization": f"Basic {encoded}"}

    def _safe(self, msg: str) -> str:
        return redact_proxy_secrets(redact_lt_secrets(msg, self._username, self._access_key))

    def _log(self, level: str, message: str) -> None:
        self.logs.insert(
            0,
            {
                "timestamp": datetime.now().strftime("%H:%M:%S"),
                "level": level,
                "message": self._safe(message)[:240],
            },
        )
        del self.logs[250:]

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        return conn

    def _init_schema(self) -> None:
        # Deliberately ZERO screenshot/video columns across all agent tables
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS agent_sessions (
                    id TEXT PRIMARY KEY,
                    run_id TEXT NOT NULL,
                    loop_index INTEGER NOT NULL,
                    session_id TEXT NOT NULL,
                    website_url TEXT NOT NULL,
                    device_model TEXT NOT NULL,
                    os_version TEXT NOT NULL,
                    browser_version TEXT NOT NULL,
                    proxy_label TEXT NOT NULL,
                    duration_seconds REAL NOT NULL DEFAULT 0,
                    status TEXT NOT NULL,
                    sections_inspected INTEGER NOT NULL DEFAULT 0,
                    internal_links_checked INTEGER NOT NULL DEFAULT 0,
                    broken_links_found INTEGER NOT NULL DEFAULT 0,
                    tabs_tested INTEGER NOT NULL DEFAULT 0,
                    forms_found INTEGER NOT NULL DEFAULT 0,
                    buttons_found INTEGER NOT NULL DEFAULT 0,
                    responsive_overflow INTEGER NOT NULL DEFAULT 0,
                    viewport_summary TEXT NOT NULL DEFAULT '',
                    ad_placements_detected INTEGER NOT NULL DEFAULT 0,
                    ad_visible_count INTEGER NOT NULL DEFAULT 0,
                    ad_blocker_disabled INTEGER NOT NULL DEFAULT 1,
                    js_errors INTEGER NOT NULL DEFAULT 0,
                    network_errors INTEGER NOT NULL DEFAULT 0,
                    notes TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS agent_decisions (
                    id TEXT PRIMARY KEY,
                    run_id TEXT NOT NULL,
                    from_state TEXT NOT NULL,
                    to_state TEXT NOT NULL,
                    action TEXT NOT NULL,
                    reason TEXT NOT NULL,
                    device TEXT NOT NULL DEFAULT '',
                    proxy TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS agent_recoveries (
                    id TEXT PRIMARY KEY,
                    run_id TEXT NOT NULL,
                    loop_index INTEGER NOT NULL,
                    error_category TEXT NOT NULL,
                    cause TEXT NOT NULL,
                    recovery_action TEXT NOT NULL,
                    retry_attempt INTEGER NOT NULL,
                    outcome TEXT NOT NULL,
                    created_at TEXT NOT NULL
                )
                """
            )

    def _transition(self, to_state: AgentState, action: str, reason: str, device: str = "", proxy: str = "") -> None:
        prev = self.state
        self.state = to_state
        now = datetime.now().isoformat(timespec="seconds")
        safe_reason = self._safe(reason)[:240]
        if self.run_id:
            with self._connect() as conn:
                conn.execute(
                    """
                    INSERT INTO agent_decisions (id, run_id, from_state, to_state, action, reason, device, proxy, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        str(uuid.uuid4()),
                        self.run_id,
                        prev.value,
                        to_state.value,
                        action[:80],
                        safe_reason,
                        device[:80],
                        self._safe(proxy)[:80],
                        now,
                    ),
                )
        self._log("STATE", f"{prev.value} -> {to_state.value}: {action} ({safe_reason})")

    def _record_recovery(
        self,
        loop_index: int,
        category: ErrorCategory,
        cause: str,
        recovery_action: str,
        retry_attempt: int,
        outcome: str,
    ) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO agent_recoveries (
                    id, run_id, loop_index, error_category, cause,
                    recovery_action, retry_attempt, outcome, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    str(uuid.uuid4()),
                    self.run_id or "manual",
                    loop_index,
                    category.value,
                    self._safe(cause)[:220],
                    recovery_action[:80],
                    retry_attempt,
                    outcome[:120],
                    now,
                ),
            )

    def _save_session(self, report: AgentSessionReport) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO agent_sessions (
                    id, run_id, loop_index, session_id, website_url, device_model, os_version,
                    browser_version, proxy_label, duration_seconds, status, sections_inspected,
                    internal_links_checked, broken_links_found, tabs_tested, forms_found,
                    buttons_found, responsive_overflow, viewport_summary, ad_placements_detected,
                    ad_visible_count, ad_blocker_disabled, js_errors, network_errors, notes, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    report.id,
                    report.run_id,
                    report.loop_index,
                    report.session_id,
                    report.website_url,
                    report.device_model,
                    report.os_version,
                    report.browser_version,
                    self._safe(report.proxy_label)[:100],
                    report.duration_seconds,
                    report.status,
                    report.sections_inspected,
                    report.internal_links_checked,
                    report.broken_links_found,
                    report.tabs_tested,
                    report.forms_found,
                    report.buttons_found,
                    1 if report.responsive_overflow else 0,
                    report.viewport_summary[:64],
                    report.ad_placements_detected,
                    report.ad_visible_count,
                    1 if report.ad_blocker_disabled else 0,
                    report.js_errors,
                    report.network_errors,
                    self._safe(report.notes)[:260],
                    report.created_at,
                ),
            )

    def list_sessions(self, limit: int = 80) -> list[AgentSessionReport]:
        limit = max(1, min(250, limit))
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM agent_sessions ORDER BY created_at DESC LIMIT ?", (limit,)
            ).fetchall()
        return [
            AgentSessionReport(
                id=r["id"],
                run_id=r["run_id"],
                loop_index=int(r["loop_index"]),
                session_id=r["session_id"],
                website_url=r["website_url"],
                device_model=r["device_model"],
                os_version=r["os_version"],
                browser_version=r["browser_version"],
                proxy_label=r["proxy_label"],
                duration_seconds=float(r["duration_seconds"]),
                status=r["status"],
                sections_inspected=int(r["sections_inspected"]),
                internal_links_checked=int(r["internal_links_checked"]),
                broken_links_found=int(r["broken_links_found"]),
                tabs_tested=int(r["tabs_tested"]),
                forms_found=int(r["forms_found"]),
                buttons_found=int(r["buttons_found"]),
                responsive_overflow=bool(r["responsive_overflow"]),
                viewport_summary=r["viewport_summary"],
                ad_placements_detected=int(r["ad_placements_detected"]),
                ad_visible_count=int(r["ad_visible_count"]),
                ad_blocker_disabled=bool(r["ad_blocker_disabled"]),
                screenshots_enabled=False,
                js_errors=int(r["js_errors"]),
                network_errors=int(r["network_errors"]),
                notes=r["notes"],
                created_at=r["created_at"],
            )
            for r in rows
        ]

    def list_decisions(self, limit: int = 120) -> list[AgentDecisionRecord]:
        limit = max(1, min(300, limit))
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM agent_decisions ORDER BY created_at DESC LIMIT ?", (limit,)
            ).fetchall()
        return [AgentDecisionRecord(**dict(r)) for r in rows]

    def list_recoveries(self, limit: int = 100) -> list[AgentRecoveryRecord]:
        limit = max(1, min(250, limit))
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM agent_recoveries ORDER BY created_at DESC LIMIT ?", (limit,)
            ).fetchall()
        return [AgentRecoveryRecord(**dict(r)) for r in rows]

    def clear_history(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM agent_sessions")
            conn.execute("DELETE FROM agent_decisions")
            conn.execute("DELETE FROM agent_recoveries")

    def snapshot(self) -> AgentStatusSnapshot:
        bw = self.browser_engine.status_snapshot()
        return AgentStatusSnapshot(
            enabled=self.enabled,
            state=self.state,
            paused=self._paused,
            run_id=self.run_id,
            configured=self.is_configured,
            execution_mode=self.execution_mode,
            browser_alive=self.browser_engine.is_alive,
            region=self.region,
            website_url=self.website_url,
            browser_status=self.browser_status,
            current_device=self.current_device,
            current_proxy=self.current_proxy or bw.get("proxy_endpoint"),
            proxy_connection_status=bw.get("proxy_connection_status") or self.proxy_connection_status,
            verified_exit_ip=bw.get("verified_exit_ip") or self.verified_exit_ip,
            active_tabs=list(self.active_tabs.values()),
            completed_loops=self.completed_loops,
            target_loops=self.target_loops,
            sessions_used=self.sessions_used,
            max_sessions=self.max_sessions,
            remaining_session_budget=max(0, self.max_sessions - self.sessions_used),
            eligible_device_count=self.eligible_device_count,
            quota_running=self.quota_running,
            quota_max=self.quota_max,
            proxy_health_counts=self.proxy_manager.summary_counts(),
            credential_key_source=self.proxy_manager.cipher.key_source,
            ad_blocker_disabled=True,
            screenshots_disabled=True,
            last_error=self.last_error,
            logs=self.logs[:80],
        )

    async def _emit(self) -> None:
        if self.on_update:
            await self.on_update(self.snapshot())

    def set_enabled(self, enabled: bool) -> AgentStatusSnapshot:
        self.enabled = enabled
        self._log("INFO", f"Autonomous AI Agent Mode {'ENABLED' if enabled else 'DISABLED'}.")
        return self.snapshot()

    def is_running(self) -> bool:
        return self._task is not None and not self._task.done()

    def _resolve_execution_mode(self, requested_mode: str = "auto") -> str:
        mode = (requested_mode or "auto").strip().lower()
        if mode not in ("auto", "playwright", "lambdatest"):
            raise ValueError("execution_mode must be 'auto', 'playwright', or 'lambdatest'.")
        if mode == "auto":
            return "lambdatest" if self.is_configured else "playwright"
        if mode == "lambdatest" and not self.is_configured:
            raise ValueError(
                "LT_USERNAME and LT_ACCESS_KEY must be configured in the backend environment before starting LambdaTest real-device QA."
            )
        return mode

    async def start(self, req: AgentStartRequest) -> None:
        if not self.enabled:
            raise ValueError("Enable Autonomous AI Agent Mode before starting a workflow.")
        if self.is_running():
            raise RuntimeError("An Autonomous AI Agent run is already active. Wait or trigger Emergency Stop.")

        resolved_mode = self._resolve_execution_mode(req.execution_mode)
        website_url = validate_authorized_url(req.website_url)
        self._stop_event.clear()
        self._paused = False
        self._consecutive_failures = 0
        self._unavailable_devices.clear()
        self.active_tabs.clear()
        self.execution_mode = resolved_mode
        self.run_id = f"agent-{uuid.uuid4().hex[:10]}"
        self.website_url = website_url
        self.completed_loops = 0
        self.target_loops = min(req.loop_count, req.max_sessions)
        self.sessions_used = 0
        self.max_sessions = req.max_sessions
        self.last_error = None
        self.browser_status = "INITIALIZING"
        self._transition(
            AgentState.VALIDATING,
            "start_run",
            f"Validating {website_url} ({self.target_loops} loops, mode={resolved_mode})",
        )
        await self._emit()
        if resolved_mode == "playwright":
            self._task = asyncio.create_task(self._run_playwright_workflow(req, website_url))
        else:
            self._task = asyncio.create_task(self._run_workflow(req, website_url))

    async def pause(self) -> None:
        if self.is_running():
            self._paused = True
            self.browser_status = "PAUSED"
            self._log("INFO", "Autonomous agent paused safely.")
            await self._emit()

    async def resume(self) -> None:
        if self.is_running():
            self._paused = False
            self.browser_status = "RUNNING"
            self._log("INFO", "Autonomous agent resumed.")
            await self._emit()

    async def emergency_stop(self) -> None:
        """Immediately halt all loops and release active Playwright & LambdaTest sessions."""
        self._stop_event.set()
        self._paused = False
        self.browser_status = "EMERGENCY_STOPPING"
        self._log("WARN", "EMERGENCY STOP triggered — cancelling agent tasks and releasing sessions.")
        if self._task and not self._task.done():
            self._task.cancel()
            try:
                await asyncio.wait_for(self._task, timeout=10.0)
            except (asyncio.CancelledError, asyncio.TimeoutError):
                pass
        self._task = None

        if self._active_remote_sessions and hasattr(httpx, "AsyncClient"):
            async with httpx.AsyncClient(timeout=15.0) as client:
                for sid in list(self._active_remote_sessions):
                    await self._release_remote_session(client, sid, "failed")
                    self._active_remote_sessions.discard(sid)

        if self.browser_engine.is_alive:
            try:
                await self.browser_engine.close_browser()
            except Exception:
                pass

        self.active_tabs.clear()
        self.current_device = None
        self.current_proxy = None
        self.browser_status = "STOPPED"
        self._transition(AgentState.IDLE, "emergency_stop", "Emergency stop completed; all active sessions released.")
        await self._emit()

    async def _fetch_quota(self, client: httpx.AsyncClient) -> None:
        resp = await client.get(
            f"{MOBILE_API_BASE}/org/concurrency",
            headers={**self._auth_header(), "Accept": "application/json"},
            timeout=12.0,
        )
        if resp.status_code in (401, 403):
            raise RuntimeError(f"LambdaTest authentication rejected (HTTP {resp.status_code}).")
        if resp.status_code == 200:
            data = resp.json().get("data", resp.json()) if isinstance(resp.json(), dict) else {}
            self.quota_running = _extract_int(data, "running", "active_sessions", "used")
            self.quota_max = _extract_int(data, "max_concurrency", "maxConcurrency", "total", "limit")

    async def _fetch_free_devices(self, client: httpx.AsyncClient, preferred_os: str) -> list[dict[str, str]]:
        resp = await client.get(
            f"{MOBILE_API_BASE}/list",
            params={"os": "android", "region": self.region},
            headers={**self._auth_header(), "Accept": "application/json"},
            timeout=15.0,
        )
        if resp.status_code in (401, 403):
            raise RuntimeError(f"LambdaTest device API rejected credentials (HTTP {resp.status_code}).")
        resp.raise_for_status()
        devices = filter_free_eligible_android_devices(resp.json(), preferred_os)
        self.eligible_device_count = len(devices)
        return devices

    async def _wd_exec(self, client: httpx.AsyncClient, session_id: str, script: str, args: Optional[list[Any]] = None) -> Any:
        resp = await client.post(
            f"{MOBILE_HUB_BASE}/session/{session_id}/execute/sync",
            headers={**self._auth_header(), "Content-Type": "application/json"},
            json={"script": script, "args": args or []},
            timeout=20.0,
        )
        if resp.status_code >= 400:
            raise RuntimeError(f"WebDriver script failed (HTTP {resp.status_code}).")
        return resp.json().get("value")

    async def _release_remote_session(self, client: httpx.AsyncClient, session_id: str, status: str) -> None:
        try:
            await client.patch(
                f"{self._automation_api_base}/sessions/{session_id}",
                headers={**self._auth_header(), "Content-Type": "application/json"},
                json={"status_ind": status},
                timeout=8.0,
            )
        except Exception:
            pass
        try:
            await client.delete(
                f"{MOBILE_HUB_BASE}/session/{session_id}",
                headers=self._auth_header(),
                timeout=12.0,
            )
        except Exception:
            pass

    async def _wait_if_paused(self) -> None:
        while self._paused and not self._stop_event.is_set():
            await asyncio.sleep(0.25)

    async def _run_workflow(self, req: AgentStartRequest, website_url: str) -> None:
        used_devices: set[str] = set()
        used_proxies: set[str] = set()

        try:
            async with httpx.AsyncClient(timeout=35.0) as client:
                await self._fetch_quota(client)
                self._transition(AgentState.SELECTING_DEVICE, "fetch_devices", "Fetching free-plan eligible Android devices")
                devices = await self._fetch_free_devices(client, req.preferred_android_version)
                if not devices:
                    raise RuntimeError("No eligible free-plan Android devices returned by LambdaTest.")

                # Determine safe concurrency respecting LambdaTest plan quota
                available_quota = 1
                if self.quota_max is not None:
                    running = self.quota_running or 0
                    available_quota = max(1, self.quota_max - running)
                effective_parallel = max(1, min(req.parallel_tabs, available_quota, len(devices)))

                if req.use_approved_proxies and self.proxy_manager.list_proxies():
                    self._transition(AgentState.CHECKING_CONNECTION, "proxy_health_sweep", "Checking approved proxy pool health")
                    await self.proxy_manager.check_all_health()

                sem = asyncio.Semaphore(effective_parallel)
                target = self.target_loops

                async def _run_loop_slot(loop_idx: int) -> None:
                    async with sem:
                        if self._stop_event.is_set():
                            return
                        if self.sessions_used >= self.max_sessions:
                            return
                        if self._consecutive_failures >= self.MAX_CONSECUTIVE_FAILURES:
                            return
                        await self._execute_loop_with_recovery(
                            client=client,
                            req=req,
                            website_url=website_url,
                            loop_index=loop_idx,
                            devices=devices,
                            used_devices=used_devices,
                            used_proxies=used_proxies,
                        )

                await asyncio.gather(*[_run_loop_slot(i) for i in range(1, target + 1)])

            if self._stop_event.is_set():
                return
            if self._consecutive_failures >= self.MAX_CONSECUTIVE_FAILURES:
                self.browser_status = "FAILED"
                self._transition(AgentState.FAILED, "consecutive_failure_guard", "Stopped safely after repeated recovery failures.")
            else:
                self.browser_status = "COMPLETED"
                self._transition(
                    AgentState.COMPLETED,
                    "workflow_done",
                    f"Completed {self.completed_loops}/{self.target_loops} autonomous QA loops.",
                )
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            safe_err = self._safe(str(exc))[:180]
            self.last_error = safe_err
            self.browser_status = "FAILED"
            self._transition(AgentState.FAILED, "fatal_error", safe_err)
        finally:
            self.current_device = None
            self.current_proxy = None
            self.active_tabs.clear()
            await self._emit()

    async def _execute_loop_with_recovery(
        self,
        client: httpx.AsyncClient,
        req: AgentStartRequest,
        website_url: str,
        loop_index: int,
        devices: list[dict[str, str]],
        used_devices: set[str],
        used_proxies: set[str],
    ) -> None:
        retries = 0
        local_excluded_devices: set[str] = set()
        local_excluded_proxies: set[str] = set()

        while not self._stop_event.is_set():
            await self._wait_if_paused()
            if self.sessions_used >= self.max_sessions:
                return

            # Pick a different eligible free device for each tab/session
            avail = [
                d for d in devices
                if d["deviceName"] not in self._unavailable_devices
                and d["deviceName"] not in local_excluded_devices
            ]
            distinct_avail = [d for d in avail if d["deviceName"] not in used_devices]
            pool = distinct_avail if distinct_avail else avail
            if not pool:
                self._log("ERROR", f"Loop #{loop_index}: no eligible free devices left.")
                return
            device = pool[(loop_index - 1) % len(pool)]
            device_label = f"{device['deviceName']} (Android {device['platformVersion']})"
            used_devices.add(device["deviceName"])

            # Select a different healthy pre-approved proxy for each session
            chosen_proxy: Optional[AgentProxyView] = None
            if req.use_approved_proxies:
                chosen_proxy = self.proxy_manager.select_healthy_proxy(
                    exclude_ids=used_proxies | local_excluded_proxies,
                    preferred_country=req.preferred_country,
                )
                if chosen_proxy:
                    used_proxies.add(chosen_proxy.id)
                    self.proxy_manager.mark_used(chosen_proxy.id)
            proxy_label = chosen_proxy.endpoint if chosen_proxy else "Direct (No approved healthy proxy)"

            self.current_device = device_label
            self.current_proxy = proxy_label
            self.active_tabs[loop_index] = {
                "loop_index": loop_index,
                "url": website_url,
                "device": device_label,
                "proxy": proxy_label,
                "status": "STARTING_BROWSER",
            }

            session_id: Optional[str] = None
            t0 = time.perf_counter()
            browser_version = "Chrome (Android)"
            sections_inspected = 0
            links_checked = 0
            broken_links = 0
            tabs_tested = 1
            forms_found = 0
            buttons_found = 0
            responsive_overflow = False
            viewport_summary = ""
            ad_placements = 0
            ad_visible = 0
            js_errors = 0
            network_errors = 0
            final_status = "passed"
            notes = "Autonomous QA inspection completed (no screenshots saved)."

            try:
                self._transition(AgentState.STARTING_BROWSER, f"loop_{loop_index}_launch", "Creating real Android Chrome session", device_label, proxy_label)
                self.browser_status = "STARTING"
                await self._emit()

                caps = build_agent_android_capabilities(
                    device_name=device["deviceName"],
                    platform_version=device["platformVersion"],
                    run_name=f"Autonomous QA Tab #{loop_index}",
                )
                create_resp = await client.post(
                    f"{MOBILE_HUB_BASE}/session",
                    headers={**self._auth_header(), "Content-Type": "application/json"},
                    json=caps,
                    timeout=60.0,
                )
                if create_resp.status_code >= 400:
                    raise _HttpClassifiedError(
                        f"LambdaTest session creation failed (HTTP {create_resp.status_code})",
                        create_resp.status_code,
                    )
                val = create_resp.json().get("value", {})
                session_id = val.get("sessionId") or create_resp.json().get("sessionId")
                if not session_id:
                    raise RuntimeError("LambdaTest did not return a sessionId.")

                self._active_remote_sessions.add(session_id)
                self.sessions_used += 1
                ret_caps = val.get("capabilities", {}) if isinstance(val, dict) else {}
                browser_version = str(ret_caps.get("browserVersion") or ret_caps.get("version") or "Chrome (Android)")

                # LOADING_WEBSITE
                self.active_tabs[loop_index]["status"] = "LOADING_WEBSITE"
                self.browser_status = "LOADING"
                self._transition(AgentState.LOADING_WEBSITE, f"loop_{loop_index}_navigate", f"Opening {website_url}", device_label, proxy_label)
                await self._emit()

                nav = await client.post(
                    f"{MOBILE_HUB_BASE}/session/{session_id}/url",
                    headers={**self._auth_header(), "Content-Type": "application/json"},
                    json={"url": website_url},
                    timeout=30.0,
                )
                if nav.status_code >= 400:
                    raise _HttpClassifiedError(f"Navigation failed (HTTP {nav.status_code})", nav.status_code)

                # INSPECTING_PAGE
                self.active_tabs[loop_index]["status"] = "INSPECTING_PAGE"
                self.browser_status = "INSPECTING"
                self._transition(AgentState.INSPECTING_PAGE, f"loop_{loop_index}_inspect", "Running autonomous layout, link, tab & ad inspection", device_label, proxy_label)
                await self._emit()

                inspect_cfg = {
                    "check_internal_links": req.check_internal_links,
                    "inspect_forms_and_buttons": req.inspect_forms_and_buttons,
                    "inspect_responsive_layout": req.inspect_responsive_layout,
                    "inspect_ad_placements": req.inspect_ad_placements,
                }
                first = await self._wd_exec(client, session_id, JS_AUTONOMOUS_INSPECT, [inspect_cfg]) or {}
                scroll_height = int(first.get("scrollHeight") or 1200)
                step_px = max(350, int(first.get("innerHeight") or 700))

                # Progressive scroll across page sections
                pos = 0
                while pos < scroll_height and sections_inspected < 10 and not self._stop_event.is_set():
                    await self._wait_if_paused()
                    pos = min(scroll_height, pos + step_px)
                    await self._wd_exec(
                        client,
                        session_id,
                        "window.scrollTo({top: arguments[0], behavior: 'instant'}); return 1;",
                        [pos],
                    )
                    sections_inspected += 1
                    await asyncio.sleep(1.0)

                # Safe post-scroll inspection
                info = await self._wd_exec(client, session_id, JS_AUTONOMOUS_INSPECT, [inspect_cfg]) or first
                viewport_summary = str(info.get("viewport_summary") or "")
                responsive_overflow = bool(info.get("responsive_overflow"))
                forms_found = int(info.get("forms_found") or 0)
                buttons_found = int(info.get("buttons_found") or 0)
                ad_placements = int(info.get("ad_placements") or 0)
                ad_visible = int(info.get("ad_visible") or 0)
                js_errors = int(info.get("js_errors") or 0)
                network_errors = int(info.get("network_errors") or 0)

                # Safe same-origin broken link check (server HEAD request capped to 6 public links)
                if req.check_internal_links:
                    from .proxy_manager import is_private_or_restricted_host

                    target_parsed = urlparse(website_url)
                    target_origin = f"{target_parsed.scheme}://{target_parsed.netloc}"
                    target_host = target_parsed.hostname or ""
                    if target_host and not is_private_or_restricted_host(target_host):
                        links = [
                            u for u in (info.get("internal_links") or [])[:6]
                            if isinstance(u, str)
                            and u.startswith(target_origin)
                            and not is_private_or_restricted_host(urlparse(u).hostname or "")
                        ]
                        for link in links:
                            if self._stop_event.is_set():
                                break
                            links_checked += 1
                            try:
                                lresp = await client.head(link, timeout=5.0, follow_redirects=False)
                                if lresp.status_code >= 400:
                                    broken_links += 1
                            except Exception:
                                broken_links += 1

                # Safe authorized tab open/close check
                if req.test_authorized_tabs and not self._stop_event.is_set():
                    try:
                        orig_h = (await client.get(f"{MOBILE_HUB_BASE}/session/{session_id}/window", headers=self._auth_header())).json().get("value")
                        new_tab = await client.post(
                            f"{MOBILE_HUB_BASE}/session/{session_id}/window/new",
                            headers={**self._auth_header(), "Content-Type": "application/json"},
                            json={"type": "tab"},
                        )
                        if new_tab.status_code == 200:
                            new_h = (new_tab.json().get("value") or {}).get("handle")
                            if new_h:
                                tabs_tested += 1
                                await client.post(
                                    f"{MOBILE_HUB_BASE}/session/{session_id}/window",
                                    headers={**self._auth_header(), "Content-Type": "application/json"},
                                    json={"handle": new_h},
                                )
                                await client.delete(f"{MOBILE_HUB_BASE}/session/{session_id}/window", headers=self._auth_header())
                            if orig_h:
                                await client.post(
                                    f"{MOBILE_HUB_BASE}/session/{session_id}/window",
                                    headers={**self._auth_header(), "Content-Type": "application/json"},
                                    json={"handle": orig_h},
                                )
                    except Exception:
                        pass

                # Dwell up to configured duration safely
                while not self._stop_event.is_set():
                    await self._wait_if_paused()
                    if (time.perf_counter() - t0) >= req.dwell_seconds:
                        break
                    await asyncio.sleep(1.0)

                self._consecutive_failures = 0
                self.completed_loops += 1
                self._transition(AgentState.ENDING_SESSION, f"loop_{loop_index}_end", "Releasing real device session cleanly", device_label, proxy_label)
                if loop_index < self.target_loops:
                    self._transition(AgentState.SELECTING_NEXT_DEVICE, f"loop_{loop_index}_next", "Advancing to next eligible device")
                return

            except asyncio.CancelledError:
                final_status = "cancelled"
                notes = "Cancelled by emergency stop."
                raise
            except Exception as exc:
                final_status = "failed"
                sc = exc.status_code if isinstance(exc, _HttpClassifiedError) else None
                safe_err = self._safe(str(exc))[:180]
                notes = f"Session error: {safe_err}"
                self.last_error = safe_err
                category = classify_error(safe_err, sc)
                should_retry, action = decide_recovery_action(category, retries, req.max_retries_per_session)
                self._transition(AgentState.RECOVERING_ERROR, action, f"{category.value}: {safe_err}", device_label, proxy_label)

                if category == ErrorCategory.DEVICE_UNAVAILABLE:
                    self._unavailable_devices.add(device["deviceName"])
                    local_excluded_devices.add(device["deviceName"])
                if category in (ErrorCategory.PROXY_AUTH_EXPIRED, ErrorCategory.PROXY_FAILURE) and chosen_proxy:
                    local_excluded_proxies.add(chosen_proxy.id)
                    self.proxy_manager.mark_failure(
                        chosen_proxy.id,
                        AgentProxyHealth.AUTH_EXPIRED if category == ErrorCategory.PROXY_AUTH_EXPIRED else AgentProxyHealth.UNAVAILABLE,
                        safe_err,
                    )

                self._consecutive_failures += 1
                self._record_recovery(
                    loop_index=loop_index,
                    category=category,
                    cause=safe_err,
                    recovery_action=action,
                    retry_attempt=retries + 1,
                    outcome="retrying" if should_retry else "stopped_safely",
                )
                if not should_retry or self._stop_event.is_set() or self._consecutive_failures >= self.MAX_CONSECUTIVE_FAILURES:
                    return
                retries += 1
                await asyncio.sleep(1.5)
            finally:
                duration_s = round(time.perf_counter() - t0, 1)
                if session_id:
                    await self._release_remote_session(client, session_id, "passed" if final_status == "passed" else "failed")
                    self._active_remote_sessions.discard(session_id)
                self.active_tabs.pop(loop_index, None)
                self._save_session(
                    AgentSessionReport(
                        id=str(uuid.uuid4()),
                        run_id=self.run_id or "manual",
                        loop_index=loop_index,
                        session_id=session_id or f"err-{uuid.uuid4().hex[:8]}",
                        website_url=website_url,
                        device_model=device["deviceName"],
                        os_version=device["platformVersion"],
                        browser_version=browser_version,
                        proxy_label=proxy_label,
                        duration_seconds=duration_s,
                        status=final_status,
                        sections_inspected=sections_inspected,
                        internal_links_checked=links_checked,
                        broken_links_found=broken_links,
                        tabs_tested=tabs_tested,
                        forms_found=forms_found,
                        buttons_found=buttons_found,
                        responsive_overflow=responsive_overflow,
                        viewport_summary=viewport_summary,
                        ad_placements_detected=ad_placements,
                        ad_visible_count=ad_visible,
                        ad_blocker_disabled=True,
                        screenshots_enabled=False,
                        js_errors=js_errors,
                        network_errors=network_errors,
                        notes=notes,
                        created_at=datetime.now().isoformat(timespec="seconds"),
                    )
                )
                await self._emit()

    async def _check_link_status(self, url: str) -> int:
        if getattr(httpx, "__file__", None) is not None and hasattr(httpx, "AsyncClient"):
            async with httpx.AsyncClient(timeout=5.0, follow_redirects=False) as hc:
                resp = await hc.head(url)
                return int(resp.status_code)
        import urllib.request

        def _sync_get() -> int:
            req_obj = urllib.request.Request(url, method="HEAD")
            with urllib.request.urlopen(req_obj, timeout=5) as r:
                return int(r.status)

        return await asyncio.to_thread(_sync_get)

    async def _run_playwright_workflow(self, req: AgentStartRequest, website_url: str) -> None:
        """Run multi-step autonomous QA loops in the shared persistent Playwright Chromium engine."""
        used_proxies: set[str] = set()
        try:
            self._transition(
                AgentState.SELECTING_DEVICE,
                "select_playwright_browser",
                "Using Persistent Microsoft Playwright Chromium Engine",
            )
            self.eligible_device_count = 1
            if req.use_approved_proxies and self.proxy_manager.list_proxies():
                self._transition(
                    AgentState.CHECKING_CONNECTION,
                    "proxy_health_sweep",
                    "Checking approved proxy pool health",
                )
                await self.proxy_manager.check_all_health()

            for loop_idx in range(1, self.target_loops + 1):
                if self._stop_event.is_set():
                    break
                if self.sessions_used >= self.max_sessions:
                    break
                if self._consecutive_failures >= self.MAX_CONSECUTIVE_FAILURES:
                    break
                await self._execute_playwright_loop(
                    req=req,
                    website_url=website_url,
                    loop_index=loop_idx,
                    used_proxies=used_proxies,
                )

            if self._stop_event.is_set():
                return
            if self._consecutive_failures >= self.MAX_CONSECUTIVE_FAILURES:
                self.browser_status = "FAILED"
                self._transition(
                    AgentState.FAILED,
                    "consecutive_failure_guard",
                    "Stopped safely after repeated Playwright recovery failures.",
                )
            else:
                self.browser_status = "ALIVE" if (req.keep_browser_alive and self.browser_engine.is_alive) else "COMPLETED"
                self._transition(
                    AgentState.COMPLETED,
                    "workflow_done",
                    f"Completed {self.completed_loops}/{self.target_loops} persistent Playwright QA loops (browser_alive={self.browser_engine.is_alive}).",
                )
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            safe_err = self._safe(str(exc))[:180]
            self.last_error = safe_err
            self.browser_status = "FAILED"
            self._transition(AgentState.FAILED, "fatal_error", safe_err)
        finally:
            if not req.keep_browser_alive and self.browser_engine.is_alive:
                try:
                    await self.browser_engine.close_browser()
                except Exception:
                    pass
            self.current_device = None
            self.current_proxy = None
            self.active_tabs.clear()
            await self._emit()

    async def _execute_playwright_loop(
        self,
        *,
        req: AgentStartRequest,
        website_url: str,
        loop_index: int,
        used_proxies: set[str],
    ) -> None:
        retries = 0
        local_excluded_proxies: set[str] = set()
        device_label = f"Chromium (Playwright{' Headless' if self.browser_engine.headless else ''})"

        while not self._stop_event.is_set():
            await self._wait_if_paused()
            if self.sessions_used >= self.max_sessions:
                return

            chosen_proxy: Optional[AgentProxyView] = None
            has_agent_pool = bool(self.proxy_manager.list_proxies())
            has_main_pool = bool(
                self.main_proxy_manager is not None
                and hasattr(self.main_proxy_manager, "list_all")
                and self.main_proxy_manager.list_all()
            )
            proxy_label = "Direct (No proxy configured)"
            if req.use_approved_proxies and (has_main_pool or req.selected_proxy_id):
                proxy_label = f"Pending pre-start check ({req.selected_proxy_id or 'Proxy Manager'})"
                self.proxy_connection_status = "VALIDATING"
            elif req.use_approved_proxies and has_agent_pool:
                chosen_proxy = self.proxy_manager.select_healthy_proxy(
                    exclude_ids=used_proxies | local_excluded_proxies,
                    preferred_country=req.preferred_country,
                )
                if not chosen_proxy:
                    err_msg = "No healthy approved proxy passed connectivity validation; stopping session."
                    self.proxy_connection_status = "FAILED"
                    self.last_error = err_msg
                    raise RuntimeError(err_msg)
                used_proxies.add(chosen_proxy.id)
                self.proxy_manager.mark_used(chosen_proxy.id)
                proxy_label = chosen_proxy.endpoint
                self.proxy_connection_status = "CONNECTED"
                self.browser_engine.assigned_proxy_id = chosen_proxy.id
                self.browser_engine.assigned_proxy_endpoint = chosen_proxy.endpoint
                self.browser_engine.proxy_connection_status = "CONNECTED"
                self.browser_engine._active_proxy_cfg = self.proxy_manager.get_playwright_proxy_config(chosen_proxy.id)

            self.current_device = device_label
            self.current_proxy = proxy_label
            self.active_tabs[loop_index] = {
                "loop_index": loop_index,
                "url": website_url,
                "device": device_label,
                "proxy": proxy_label,
                "status": "STARTING_BROWSER",
            }

            t0 = time.perf_counter()
            session_id: Optional[str] = None
            sections_inspected = 0
            links_checked = 0
            broken_links = 0
            tabs_tested = 1
            forms_found = 0
            buttons_found = 0
            responsive_overflow = False
            viewport_summary = ""
            ad_placements = 0
            ad_visible = 0
            js_errors = 0
            network_errors = 0
            final_status = "passed"
            notes = "Persistent Playwright QA inspection completed (browser kept alive)."

            try:
                self._transition(
                    AgentState.STARTING_BROWSER,
                    f"loop_{loop_index}_launch",
                    "Validating proxy & starting Playwright Chromium session",
                    device_label,
                    proxy_label,
                )
                self.browser_status = "STARTING"
                await self._emit()

                await self.browser_engine.ensure_started(
                    proxy_id=req.selected_proxy_id,
                    auto_assign_proxy=req.use_approved_proxies,
                    verify_exit_ip=req.verify_exit_ip,
                    ip_check_url=req.ip_check_url,
                    target_url=website_url,
                )
                bw_snap = self.browser_engine.status_snapshot()
                if bw_snap.get("proxy_endpoint"):
                    proxy_label = str(bw_snap["proxy_endpoint"])
                    self.current_proxy = proxy_label
                    self.proxy_connection_status = str(bw_snap.get("proxy_connection_status") or "CONNECTED")
                    self.verified_exit_ip = bw_snap.get("verified_exit_ip")
                    self.active_tabs[loop_index]["proxy"] = proxy_label
                session_id = self.browser_engine.session_id or f"pw-{uuid.uuid4().hex[:8]}"
                self.sessions_used += 1

                self.active_tabs[loop_index]["status"] = "LOADING_WEBSITE"
                self.browser_status = "LOADING"
                self._transition(
                    AgentState.LOADING_WEBSITE,
                    f"loop_{loop_index}_navigate",
                    f"Opening {website_url} in persistent Chromium",
                    device_label,
                    proxy_label,
                )
                await self._emit()
                await self.browser_engine.open_url(
                    website_url,
                    proxy_id=req.selected_proxy_id,
                    auto_assign_proxy=req.use_approved_proxies,
                    verify_exit_ip=req.verify_exit_ip,
                    ip_check_url=req.ip_check_url,
                )

                self.active_tabs[loop_index]["status"] = "INSPECTING_PAGE"
                self.browser_status = "INSPECTING"
                self._transition(
                    AgentState.INSPECTING_PAGE,
                    f"loop_{loop_index}_inspect",
                    "Scrolling, inspecting live DOM, links, forms, and layout",
                    device_label,
                    proxy_label,
                )
                await self._emit()

                first_dom = await self.browser_engine.inspect_page()
                scroll_info = first_dom.get("scroll") or {}
                viewport_info = first_dom.get("viewport") or {}
                scroll_height = int(scroll_info.get("height") or 1200)
                step_px = max(350, int(viewport_info.get("height") or 700))

                pos = 0
                scrolls_done = 0
                while pos < scroll_height and scrolls_done < 6 and not self._stop_event.is_set():
                    await self._wait_if_paused()
                    await self.browser_engine.scroll_down(step_px)
                    pos += step_px
                    scrolls_done += 1

                info = await self.browser_engine.inspect_page()
                sections_inspected = max(scrolls_done, int(info.get("sections_count") or 0))
                viewport_summary = str(info.get("viewport_summary") or "")
                responsive_overflow = bool(info.get("responsive_overflow"))
                forms_found = int(info.get("forms_count") or 0) if req.inspect_forms_and_buttons else 0
                buttons_found = len(info.get("buttons") or []) if req.inspect_forms_and_buttons else 0
                ad_placements = int(info.get("ad_placements_detected") or 0) if req.inspect_ad_placements else 0
                ad_visible = int(info.get("ad_visible_count") or 0) if req.inspect_ad_placements else 0
                js_errors = len(info.get("js_errors") or [])
                network_errors = len(info.get("network_errors") or [])

                if req.check_internal_links:
                    from .proxy_manager import is_private_or_restricted_host

                    target_parsed = urlparse(website_url)
                    target_origin = f"{target_parsed.scheme}://{target_parsed.netloc}"
                    target_host = (target_parsed.hostname or "").lower()
                    is_local = target_host in {"127.0.0.1", "localhost"}
                    if target_host and (is_local or not is_private_or_restricted_host(target_host)):
                        candidate_links: list[tuple[str, str]] = []
                        seen_urls: set[str] = set()
                        for link_obj in (info.get("links") or [])[:12]:
                            raw_href = str(link_obj.get("resolved_href") or link_obj.get("href") or "").strip()
                            if not raw_href or raw_href.startswith("#"):
                                continue
                            full = raw_href if raw_href.startswith("http") else f"{target_origin.rstrip('/')}/{raw_href.lstrip('/')}"
                            parsed_l = urlparse(full)
                            lhost = (parsed_l.hostname or "").lower()
                            if full.startswith(target_origin) and full not in seen_urls and (lhost in {"127.0.0.1", "localhost"} or not is_private_or_restricted_host(lhost)):
                                seen_urls.add(full)
                                sel_or_txt = str(link_obj.get("selector") or link_obj.get("text") or "").strip()
                                candidate_links.append((full, sel_or_txt))
                        for link_url, _ in candidate_links[:6]:
                            if self._stop_event.is_set():
                                break
                            links_checked += 1
                            try:
                                status_code = await self._check_link_status(link_url)
                                if status_code >= 400:
                                    broken_links += 1
                            except Exception:
                                broken_links += 1

                        # Exercise live multi-page click & back navigation on first sub-page link if present
                        if req.test_authorized_tabs and candidate_links and not self._stop_event.is_set():
                            sub_pair = next(((u, s) for u, s in candidate_links if u.rstrip("/") != website_url.rstrip("/") and s), None)
                            if sub_pair:
                                try:
                                    await self.browser_engine.click(sub_pair[1])
                                    tabs_tested += 1
                                    await self.browser_engine.go_back()
                                except Exception:
                                    pass

                # Dwell up to configured duration cleanly (keeping session alive)
                while not self._stop_event.is_set():
                    await self._wait_if_paused()
                    if (time.perf_counter() - t0) >= req.dwell_seconds:
                        break
                    await asyncio.sleep(min(0.5, max(0.1, req.dwell_seconds - (time.perf_counter() - t0))))

                self._consecutive_failures = 0
                self.completed_loops += 1
                self._transition(
                    AgentState.ENDING_SESSION,
                    f"loop_{loop_index}_end",
                    "Completed Playwright loop; keeping persistent browser session alive"
                    if req.keep_browser_alive
                    else "Closing Playwright browser session cleanly",
                    device_label,
                    proxy_label,
                )
                if loop_index < self.target_loops:
                    self._transition(AgentState.SELECTING_NEXT_DEVICE, f"loop_{loop_index}_next", "Preparing next Playwright QA loop")
                return

            except asyncio.CancelledError:
                final_status = "cancelled"
                notes = "Cancelled by emergency stop."
                raise
            except Exception as exc:
                final_status = "failed"
                safe_err = self._safe(str(exc))[:180]
                notes = f"Playwright session error: {safe_err}"
                self.last_error = safe_err
                category = classify_error(safe_err, None)
                should_retry, action = decide_recovery_action(category, retries, req.max_retries_per_session)
                self._transition(AgentState.RECOVERING_ERROR, action, f"{category.value}: {safe_err}", device_label, proxy_label)
                if category in (ErrorCategory.PROXY_AUTH_EXPIRED, ErrorCategory.PROXY_FAILURE) and chosen_proxy:
                    local_excluded_proxies.add(chosen_proxy.id)
                self._consecutive_failures += 1
                self._record_recovery(
                    loop_index=loop_index,
                    category=category,
                    cause=safe_err,
                    recovery_action=action,
                    retry_attempt=retries + 1,
                    outcome="retrying" if should_retry else "stopped_safely",
                )
                if not should_retry or self._stop_event.is_set() or self._consecutive_failures >= self.MAX_CONSECUTIVE_FAILURES:
                    return
                retries += 1
                await asyncio.sleep(0.5)
            finally:
                duration_s = round(time.perf_counter() - t0, 1)
                self.active_tabs.pop(loop_index, None)
                self._save_session(
                    AgentSessionReport(
                        id=str(uuid.uuid4()),
                        run_id=self.run_id or "manual",
                        loop_index=loop_index,
                        session_id=session_id or f"pw-err-{uuid.uuid4().hex[:8]}",
                        website_url=website_url,
                        device_model=device_label,
                        os_version="Chromium",
                        browser_version="Playwright Persistent",
                        proxy_label=proxy_label,
                        duration_seconds=duration_s,
                        status=final_status,
                        sections_inspected=sections_inspected,
                        internal_links_checked=links_checked,
                        broken_links_found=broken_links,
                        tabs_tested=tabs_tested,
                        forms_found=forms_found,
                        buttons_found=buttons_found,
                        responsive_overflow=responsive_overflow,
                        viewport_summary=viewport_summary,
                        ad_placements_detected=ad_placements,
                        ad_visible_count=ad_visible,
                        ad_blocker_disabled=False if self.browser_engine.block_third_party_ads else True,
                        screenshots_enabled=False,
                        js_errors=js_errors,
                        network_errors=network_errors,
                        notes=notes,
                        created_at=datetime.now().isoformat(timespec="seconds"),
                    )
                )
                await self._emit()

    async def test_single_device(self, website_url: str, execution_mode: str = "auto") -> dict[str, Any]:
        """Run one authorized verification session (LambdaTest free device or Playwright Chromium)."""
        if self.is_running():
            raise RuntimeError("Stop the active agent run before running a single-device test.")

        resolved_mode = self._resolve_execution_mode(execution_mode)
        url = validate_authorized_url(website_url)
        req = AgentStartRequest(
            website_url=url,
            loop_count=1,
            max_sessions=1,
            max_retries_per_session=0,
            dwell_seconds=5 if resolved_mode == "playwright" else 15,
            parallel_tabs=1,
            use_approved_proxies=True,
            execution_mode=resolved_mode,
            keep_browser_alive=True,
        )
        await self.start(req)
        return {"started": True, "run_id": self.run_id, "website_url": url, "execution_mode": resolved_mode}


class _HttpClassifiedError(RuntimeError):
    def __init__(self, message: str, status_code: int) -> None:
        super().__init__(message)
        self.status_code = status_code
