import asyncio
import base64
import json
import re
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

from .device_assignment import DeviceAssignmentEngine, PROVIDER_NAME, extract_manufacturer

MOBILE_API_BASE = "https://mobile-api.lambdatest.com/mobile-automation/api/v1"
MOBILE_HUB_BASE = "https://mobile-hub.lambdatest.com/wd/hub"
AUTOMATION_API_US = "https://api.lambdatest.com/automation/api/v1"
AUTOMATION_API_EU = "https://eu-api.lambdatest.com/automation/api/v1"

METADATA_HOSTS = {"169.254.169.254", "metadata.google.internal"}
THIRD_PARTY_REAL_AD_HOSTS = (
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.com",
    "criteo.com",
    "taboola.com",
    "outbrain.com",
    "pubmatic.com",
    "rubiconproject.com",
    "openx.net",
    "advertising.com",
)


class LtRunState(str, Enum):
    IDLE = "IDLE"
    RUNNING = "RUNNING"
    PAUSED = "PAUSED"
    STOPPING = "STOPPING"
    ERROR = "ERROR"


class LtStartRequest(BaseModel):
    website_url: str = Field(..., min_length=4, max_length=1000)
    test_ad_script_url: str = Field(default="", max_length=1000)
    test_ad_container_selector: str = Field(default="[data-test-ad], [data-staging-creative]", max_length=180)
    duration_per_device_seconds: int = Field(default=40, ge=15, le=120)
    rotate_devices: bool = True
    max_cycles: int = Field(default=3, ge=0, le=50)
    session_limit: int = Field(default=5, ge=1, le=50)
    preferred_android_version: str = Field(default="", max_length=16)


class LtLogEntry(BaseModel):
    timestamp: str
    level: str
    message: str


class LtReport(BaseModel):
    id: str
    session_id: str
    website_url: str
    device_model: str
    os_version: str
    browser_version: str
    ad_placements_detected: int
    lazy_ads_detected: int
    test_ad_loads: int
    test_impression_events: int
    ad_loading_failures: int
    ad_refresh_verified: bool
    page_sections_inspected: int
    js_errors: int
    session_duration_seconds: float
    status: str
    screenshots_enabled: bool = False
    placements: list[dict[str, Any]] = []
    notes: str = ""
    created_at: str


class LtStatusSnapshot(BaseModel):
    state: LtRunState
    configured: bool
    region: str
    screenshots_disabled: bool = True
    video_disabled: bool = True
    current_device: Optional[str] = None
    current_session_id: Optional[str] = None
    current_url: Optional[str] = None
    cycle_count: int = 0
    max_cycles: int = 3
    sessions_used: int = 0
    session_limit: int = 5
    remaining_seconds: int = 0
    rotate_devices: bool = True
    eligible_device_count: int = 0
    quota_running: Optional[int] = None
    quota_max: Optional[int] = None
    last_error: Optional[str] = None
    logs: list[LtLogEntry] = []


class CloudAutomationStepPayload(BaseModel):
    id: str = ""
    action_type: str = Field(..., min_length=2, max_length=32)
    label: str = ""
    url: str = ""
    timeout_seconds: int = Field(default=15, ge=2, le=120)
    wait_until_loaded: bool = True
    delay_ms: int = Field(default=800, ge=0, le=60000)
    scroll_distance_px: int = Field(default=520, ge=50, le=5000)
    scroll_speed_ms: int = Field(default=450, ge=100, le=3000)
    selector_type: str = Field(default="CSS", max_length=16)
    selector_value: str = Field(default="", max_length=500)


class CloudAutomationAssignRequest(BaseModel):
    automation_id: str = Field(..., min_length=1, max_length=120)
    automation_name: str = Field(default="QA Automation", min_length=1, max_length=120)
    exclude_devices: list[str] = []


class CloudAutomationReleaseRequest(BaseModel):
    automation_id: str = Field(..., min_length=1, max_length=120)
    status: str = Field(default="RELEASED", max_length=32)
    notes: str = Field(default="Released by operator.", max_length=240)


class CloudAutomationRunRequest(BaseModel):
    automation_id: str = Field(..., min_length=1, max_length=120)
    automation_name: str = Field(default="QA Automation", min_length=1, max_length=120)
    website_url: str = Field(..., min_length=4, max_length=1000)
    repeat_mode: str = Field(default="ONCE", max_length=24)  # ONCE | COUNT | CONTINUOUS
    repeat_count: int = Field(default=1, ge=1, le=99)
    cooldown_seconds: int = Field(default=4, ge=0, le=120)
    max_session_duration_seconds: int = Field(default=90, ge=15, le=600)
    block_third_party_ads: bool = True
    preferred_device_name: str = Field(default="", max_length=120)
    steps: list[CloudAutomationStepPayload] = []


class CloudAutomationStatusSnapshot(BaseModel):
    state: LtRunState = LtRunState.IDLE
    configured: bool = False
    automation_id: Optional[str] = None
    automation_name: Optional[str] = None
    assigned_device: Optional[str] = None
    assigned_manufacturer: Optional[str] = None
    assigned_os_version: Optional[str] = None
    provider: str = PROVIDER_NAME
    session_id: Optional[str] = None
    current_session_number: int = 0
    completed_sessions: int = 0
    failed_sessions: int = 0
    current_step_index: int = 0
    total_steps: int = 0
    current_action: str = "Idle"
    current_url: Optional[str] = None
    recovery_count: int = 0
    last_error: Optional[str] = None
    logs: list[LtLogEntry] = []


def validate_authorized_url(raw_url: str) -> str:
    candidate = raw_url.strip()
    if not candidate:
        raise ValueError("Enter a valid authorized http:// or https:// website URL.")
    if "://" not in candidate:
        candidate = f"https://{candidate}"
    parsed = urlparse(candidate)
    if parsed.scheme not in {"http", "https"} or not parsed.hostname:
        raise ValueError("Only valid http:// and https:// URLs are permitted.")
    host = parsed.hostname.lower()
    if host in METADATA_HOSTS:
        raise ValueError("Restricted metadata host blocked.")
    return candidate


def validate_test_ad_url(raw_url: str) -> str:
    """Optional test advertisement URL must not point to real third-party ad networks."""
    trimmed = raw_url.strip()
    if not trimmed:
        return ""
    normalized = validate_authorized_url(trimmed)
    host = (urlparse(normalized).hostname or "").lower()
    if any(host == d or host.endswith(f".{d}") for d in THIRD_PARTY_REAL_AD_HOSTS):
        raise ValueError(
            "Test ad inventory URL cannot point to real third-party ad networks. Use your own approved staging/test ad URL."
        )
    return normalized


def redact_lt_secrets(text: str, username: str = "", access_key: str = "") -> str:
    """Scrub LambdaTest credentials, Basic Auth headers, and embedded URL auth."""
    safe = text or ""
    if access_key and access_key.strip():
        safe = safe.replace(access_key.strip(), "[REDACTED_KEY]")
    if username and username.strip():
        safe = safe.replace(username.strip(), "[REDACTED_USER]")
    safe = re.sub(r"Basic\s+[A-Za-z0-9+/=]+", "Basic [REDACTED]", safe, flags=re.IGNORECASE)
    safe = re.sub(r"://[^:@/\s]+:[^@/\s]+@", "://***:***@", safe)
    return safe


def build_real_android_capabilities(
    device_name: str,
    platform_version: str,
    run_name: str,
    build_name: str = "TabPulse QA - Ad Testing Mode",
) -> dict[str, Any]:
    """Build W3C capabilities for real Android Chrome with screenshots & video disabled."""
    return {
        "capabilities": {
            "alwaysMatch": {
                "platformName": "Android",
                "browserName": "Chrome",
                "appium:deviceName": device_name,
                "appium:platformVersion": platform_version,
                "lt:options": {
                    "w3c": True,
                    "isRealMobile": True,
                    "platformName": "Android",
                    "deviceName": device_name,
                    "platformVersion": platform_version,
                    "browserName": "Chrome",
                    "build": build_name,
                    "name": run_name,
                    # Hard-disable screenshots and video per requirements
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


def extract_all_android_devices(payload: Any, preferred_os_version: str = "") -> list[dict[str, Any]]:
    """Normalize LambdaTest /mobile-automation/api/v1/list payload preserving live availability flags."""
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

    normalized: list[dict[str, Any]] = []
    seen: set[str] = set()
    pref = preferred_os_version.strip()

    for item in candidates:
        if not isinstance(item, dict):
            continue
        os_name = str(item.get("os") or item.get("platformName") or item.get("platform") or "android").lower()
        if "android" not in os_name and os_name != "":
            continue
        name = str(item.get("deviceName") or item.get("model") or item.get("name") or "").strip()
        if not name or name in seen:
            continue
        seen.add(name)

        versions = item.get("os_version") or item.get("osVersion") or item.get("platformVersion") or item.get("versions") or []
        if isinstance(versions, list):
            ver_list = [str(v.get("version") if isinstance(v, dict) else v).strip() for v in versions if v]
        else:
            ver_list = [str(versions).strip()] if versions else ["13"]

        chosen_ver = pref if pref and pref in ver_list else (ver_list[0] if ver_list else "13")
        raw_avail = item.get("isAvailable", True)
        status_str = str(item.get("status") or ("available" if raw_avail else "busy")).strip().lower()
        is_avail = bool(raw_avail) and status_str not in ("busy", "offline")

        normalized.append(
            {
                "deviceName": name,
                "manufacturer": extract_manufacturer(name),
                "platformVersion": chosen_ver,
                "isAvailable": is_avail,
                "status": status_str,
            }
        )

    if pref:
        normalized.sort(key=lambda d: 0 if d["platformVersion"] == pref else 1)
    return normalized


def extract_eligible_android_devices(payload: Any, preferred_os_version: str = "") -> list[dict[str, str]]:
    """Normalize LambdaTest /mobile-automation/api/v1/list payload into eligible free Android device descriptors."""
    return [
        {"deviceName": d["deviceName"], "platformVersion": d["platformVersion"]}
        for d in extract_all_android_devices(payload, preferred_os_version)
        if d["isAvailable"]
    ]


# Read-only DOM/Performance ad audit script — NEVER clicks any real ad element!
JS_INIT_OBSERVERS = """
window.__tpErrors = window.__tpErrors || [];
if (!window.__tpHooked) {
  window.__tpHooked = true;
  window.addEventListener('error', function(e) {
    window.__tpErrors.push(String(e.message || 'JS error').slice(0, 120));
  });
  window.addEventListener('unhandledrejection', function(e) {
    window.__tpErrors.push(String(e.reason || 'Unhandled rejection').slice(0, 120));
  });
}
return {
  readyState: document.readyState,
  scrollHeight: Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement ? document.documentElement.scrollHeight : 0),
  innerHeight: window.innerHeight || 700,
  userAgent: navigator.userAgent || ''
};
"""

JS_INSPECT_ADS = """
const selector = arguments[0] || '[data-test-ad], [data-staging-creative]';
const stdSelectors = [
  '[data-ad-slot]', '[data-test-ad]', '[data-staging-creative]',
  'ins.adsbygoogle', '.adsbygoogle', '[id*="google_ads"]',
  '[id*="ad-slot"]', '[class*="ad-slot"]', '[class*="ad-container"]',
  'iframe[src*="ad"]', 'iframe[id*="ad"]'
];
const seen = new Set();
const nodes = [];
for (const sel of stdSelectors) {
  try {
    document.querySelectorAll(sel).forEach(el => {
      if (!seen.has(el)) { seen.add(el); nodes.push(el); }
    });
  } catch (_) {}
}
try {
  document.querySelectorAll(selector).forEach(el => {
    if (!seen.has(el)) { seen.add(el); nodes.push(el); }
  });
} catch (_) {}

const placements = [];
let testAdLoads = 0;
let visibleCount = 0;
let loadingFailures = 0;

nodes.slice(0, 80).forEach((el, idx) => {
  const rect = el.getBoundingClientRect();
  const cs = window.getComputedStyle(el);
  const visible = cs.display !== 'none' && cs.visibility !== 'hidden' && parseFloat(cs.opacity || '1') > 0 && rect.width > 0 && rect.height > 0;
  if (visible) visibleCount++;
  const isTest = el.hasAttribute('data-test-ad') || el.hasAttribute('data-staging-creative') || el.getAttribute('data-ad-env') === 'staging';
  if (isTest && visible) testAdLoads++;
  const imgs = el.querySelectorAll ? Array.from(el.querySelectorAll('img')) : [];
  const brokenImg = imgs.some(img => img.complete && img.naturalWidth === 0);
  if (brokenImg) loadingFailures++;
  placements.push({
    index: idx + 1,
    tag: el.tagName.toLowerCase(),
    id: (el.id || '').slice(0, 40),
    width: Math.round(rect.width),
    height: Math.round(rect.height),
    visible: visible,
    is_test_ad: isTest,
    broken_asset: brokenImg,
    refresh_token: el.getAttribute('data-refresh-token') || ''
  });
});

// Inspect performance resource entries for ad-related network failures (read-only)
const adHints = ['/pagead', '/ads/', 'adserver', 'staging-ads', 'doubleclick', 'googlesyndication', 'gpt.js'];
let networkFailures = 0;
try {
  const resEntries = performance.getEntriesByType('resource') || [];
  for (const r of resEntries) {
    const nm = String(r.name || '').toLowerCase();
    if (adHints.some(h => nm.includes(h))) {
      const status = typeof r.responseStatus === 'number' ? r.responseStatus : null;
      if (status !== null && status >= 400) {
        networkFailures++;
      } else if (status === null && r.transferSize === 0 && r.duration === 0) {
        networkFailures++;
      }
    }
  }
} catch (_) {}

return {
  total_detected: nodes.length,
  visible_count: visibleCount,
  test_ad_loads: testAdLoads,
  loading_failures: loadingFailures + networkFailures,
  placements: placements,
  js_errors: (window.__tpErrors || []).slice(0, 30)
};
"""

JS_INJECT_TEST_AD = """
const testAdUrl = arguments[0];
const containerSel = arguments[1] || '[data-test-ad], [data-staging-creative]';
let injected = 0;
let nodes = [];
try { nodes = Array.from(document.querySelectorAll(containerSel)); } catch (_) {}
if (nodes.length > 0 && testAdUrl) {
  nodes.slice(0, 3).forEach((el) => {
    const token = String(Date.now()) + '-' + Math.floor(Math.random() * 10000);
    el.setAttribute('data-test-ad', 'true');
    el.setAttribute('data-refresh-token', token);
    let badge = el.querySelector('[data-tp-test-frame]');
    if (!badge) {
      badge = document.createElement('iframe');
      badge.setAttribute('data-tp-test-frame', 'true');
      badge.setAttribute('sandbox', 'allow-scripts');
      badge.style.width = '100%';
      badge.style.minHeight = '90px';
      badge.style.border = '1px dashed #22d3ee';
      el.appendChild(badge);
    }
    badge.src = testAdUrl + (testAdUrl.includes('?') ? '&' : '?') + 'tp_refresh=' + encodeURIComponent(token);
    injected++;
  });
}
return { injected: injected };
"""


class LambdaTestService:
    """Real LambdaTest Real Device Automation – Ad Testing Mode backend service.

    Guarantees:
    - Reads LT_USERNAME / LT_ACCESS_KEY strictly on server side.
    - Never logs, stores, or returns credentials in frontend responses.
    - Hard-disables screenshot capture and video recording (zero files saved).
    - Never clicks real advertisements or generates artificial billable traffic.
    """

    def __init__(
        self,
        db_path: str = "tabpulse_qa.db",
        username: str = "",
        access_key: str = "",
        region: str = "us",
        on_update: Optional[Callable[[LtStatusSnapshot], Awaitable[None]]] = None,
    ) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._username = username.strip()
        self._access_key = access_key.strip()
        self.region = (region or "us").strip().lower()
        self.on_update = on_update

        self.state = LtRunState.IDLE
        self.current_device: Optional[str] = None
        self.current_session_id: Optional[str] = None
        self.current_url: Optional[str] = None
        self.cycle_count = 0
        self.max_cycles = 3
        self.sessions_used = 0
        self.session_limit = 5
        self.remaining_seconds = 0
        self.rotate_devices = True
        self.eligible_device_count = 0
        self.quota_running: Optional[int] = None
        self.quota_max: Optional[int] = None
        self.last_error: Optional[str] = None
        self.logs: list[LtLogEntry] = []

        self._task: Optional[asyncio.Task] = None
        self._stop_event = asyncio.Event()
        self._paused = False

        # Automatic Device Assignment Engine + Cloud Workflow Runner state
        self.device_engine = DeviceAssignmentEngine(db_path=str(self.db_path))
        self._wf_task: Optional[asyncio.Task] = None
        self._wf_stop_event = asyncio.Event()
        self._wf_paused = False
        self._wf_state = LtRunState.IDLE
        self._wf_automation_id: Optional[str] = None
        self._wf_automation_name: Optional[str] = None
        self._wf_assigned_device: Optional[str] = None
        self._wf_assigned_manufacturer: Optional[str] = None
        self._wf_assigned_os: Optional[str] = None
        self._wf_session_id: Optional[str] = None
        self._wf_session_number = 0
        self._wf_completed_sessions = 0
        self._wf_failed_sessions = 0
        self._wf_step_index = 0
        self._wf_total_steps = 0
        self._wf_current_action = "Idle"
        self._wf_current_url: Optional[str] = None
        self._wf_recovery_count = 0
        self._wf_last_error: Optional[str] = None
        self._wf_logs: list[LtLogEntry] = []

        self._init_schema()
        self._log("INFO", "LambdaTest Ad Testing Mode + Device Assignment Engine ready.")

    @property
    def is_configured(self) -> bool:
        return bool(self._username and self._access_key)

    @property
    def _automation_api_base(self) -> str:
        return AUTOMATION_API_EU if self.region == "eu" else AUTOMATION_API_US

    def _auth_header(self) -> dict[str, str]:
        raw = f"{self._username}:{self._access_key}".encode("utf-8")
        encoded = base64.b64encode(raw).decode("ascii")
        return {"Authorization": f"Basic {encoded}"}

    def _safe_str(self, msg: str) -> str:
        return redact_lt_secrets(msg, self._username, self._access_key)

    def _log(self, level: str, message: str) -> None:
        entry = LtLogEntry(
            timestamp=datetime.now().strftime("%H:%M:%S"),
            level=level,
            message=self._safe_str(message)[:240],
        )
        self.logs.insert(0, entry)
        del self.logs[200:]

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        return conn

    def _init_schema(self) -> None:
        # Note: deliberately NO screenshot columns in this schema
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS lambdatest_reports (
                    id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL,
                    website_url TEXT NOT NULL,
                    device_model TEXT NOT NULL,
                    os_version TEXT NOT NULL,
                    browser_version TEXT NOT NULL,
                    ad_placements_detected INTEGER NOT NULL DEFAULT 0,
                    lazy_ads_detected INTEGER NOT NULL DEFAULT 0,
                    test_ad_loads INTEGER NOT NULL DEFAULT 0,
                    test_impression_events INTEGER NOT NULL DEFAULT 0,
                    ad_loading_failures INTEGER NOT NULL DEFAULT 0,
                    ad_refresh_verified INTEGER NOT NULL DEFAULT 0,
                    page_sections_inspected INTEGER NOT NULL DEFAULT 0,
                    js_errors INTEGER NOT NULL DEFAULT 0,
                    session_duration_seconds REAL NOT NULL DEFAULT 0,
                    status TEXT NOT NULL,
                    placements_json TEXT NOT NULL DEFAULT '[]',
                    notes TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                )
                """
            )

    def snapshot(self) -> LtStatusSnapshot:
        return LtStatusSnapshot(
            state=self.state,
            configured=self.is_configured,
            region=self.region,
            screenshots_disabled=True,
            video_disabled=True,
            current_device=self.current_device,
            current_session_id=self.current_session_id,
            current_url=self.current_url,
            cycle_count=self.cycle_count,
            max_cycles=self.max_cycles,
            sessions_used=self.sessions_used,
            session_limit=self.session_limit,
            remaining_seconds=self.remaining_seconds,
            rotate_devices=self.rotate_devices,
            eligible_device_count=self.eligible_device_count,
            quota_running=self.quota_running,
            quota_max=self.quota_max,
            last_error=self.last_error,
            logs=self.logs[:80],
        )

    async def _emit(self) -> None:
        if self.on_update:
            await self.on_update(self.snapshot())

    def list_reports(self, limit: int = 100) -> list[LtReport]:
        limit = max(1, min(300, limit))
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM lambdatest_reports ORDER BY created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
        results: list[LtReport] = []
        for r in rows:
            try:
                placements = json.loads(r["placements_json"] or "[]")
            except json.JSONDecodeError:
                placements = []
            results.append(
                LtReport(
                    id=r["id"],
                    session_id=r["session_id"],
                    website_url=r["website_url"],
                    device_model=r["device_model"],
                    os_version=r["os_version"],
                    browser_version=r["browser_version"],
                    ad_placements_detected=int(r["ad_placements_detected"]),
                    lazy_ads_detected=int(r["lazy_ads_detected"]),
                    test_ad_loads=int(r["test_ad_loads"]),
                    test_impression_events=int(r["test_impression_events"]),
                    ad_loading_failures=int(r["ad_loading_failures"]),
                    ad_refresh_verified=bool(r["ad_refresh_verified"]),
                    page_sections_inspected=int(r["page_sections_inspected"]),
                    js_errors=int(r["js_errors"]),
                    session_duration_seconds=float(r["session_duration_seconds"]),
                    status=r["status"],
                    screenshots_enabled=False,
                    placements=placements,
                    notes=r["notes"],
                    created_at=r["created_at"],
                )
            )
        return results

    def clear_reports(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM lambdatest_reports")

    def _save_report(self, report: LtReport) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO lambdatest_reports (
                    id, session_id, website_url, device_model, os_version, browser_version,
                    ad_placements_detected, lazy_ads_detected, test_ad_loads,
                    test_impression_events, ad_loading_failures, ad_refresh_verified,
                    page_sections_inspected, js_errors, session_duration_seconds,
                    status, placements_json, notes, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    report.id,
                    report.session_id,
                    report.website_url,
                    report.device_model,
                    report.os_version,
                    report.browser_version,
                    report.ad_placements_detected,
                    report.lazy_ads_detected,
                    report.test_ad_loads,
                    report.test_impression_events,
                    report.ad_loading_failures,
                    1 if report.ad_refresh_verified else 0,
                    report.page_sections_inspected,
                    report.js_errors,
                    report.session_duration_seconds,
                    report.status,
                    json.dumps(report.placements[:60]),
                    self._safe_str(report.notes)[:300],
                    report.created_at,
                ),
            )

    async def test_connection(self) -> dict[str, Any]:
        """Verify server-side LT_USERNAME / LT_ACCESS_KEY against official LambdaTest APIs."""
        if not self.is_configured:
            msg = "LT_USERNAME and LT_ACCESS_KEY are not configured in the backend environment."
            self._log("WARN", msg)
            return {
                "configured": False,
                "authenticated": False,
                "region": self.region,
                "message": msg,
                "eligible_android_devices": 0,
                "quota": None,
            }

        headers = {**self._auth_header(), "Accept": "application/json"}
        quota_info: dict[str, Any] = {}
        device_count = 0

        try:
            async with httpx.AsyncClient(timeout=12.0) as client:
                conc_resp = await client.get(f"{MOBILE_API_BASE}/org/concurrency", headers=headers)
                if conc_resp.status_code in (401, 403):
                    msg = f"LambdaTest authentication rejected (HTTP {conc_resp.status_code}). Check LT_USERNAME and LT_ACCESS_KEY."
                    self._log("ERROR", msg)
                    return {
                        "configured": True,
                        "authenticated": False,
                        "region": self.region,
                        "message": msg,
                        "eligible_android_devices": 0,
                        "quota": None,
                    }
                if conc_resp.status_code == 200:
                    conc_json = conc_resp.json()
                    data = conc_json.get("data", conc_json) if isinstance(conc_json, dict) else {}
                    self.quota_running = _extract_int(data, "running", "active_sessions", "used")
                    self.quota_max = _extract_int(data, "max_concurrency", "maxConcurrency", "total", "limit")
                    quota_info = {
                        "running": self.quota_running,
                        "max_concurrency": self.quota_max,
                    }

                list_resp = await client.get(
                    f"{MOBILE_API_BASE}/list",
                    params={"os": "android", "region": self.region},
                    headers=headers,
                )
                if list_resp.status_code == 200:
                    payload_json = list_resp.json()
                    all_devices = extract_all_android_devices(payload_json)
                    self.device_engine.sync_inventory_from_api(all_devices)
                    devices = extract_eligible_android_devices(payload_json)
                    device_count = len(devices)
                    self.eligible_device_count = device_count
                elif list_resp.status_code in (401, 403):
                    msg = f"LambdaTest device API rejected credentials (HTTP {list_resp.status_code})."
                    self._log("ERROR", msg)
                    return {
                        "configured": True,
                        "authenticated": False,
                        "region": self.region,
                        "message": msg,
                        "eligible_android_devices": 0,
                        "quota": quota_info or None,
                    }

            msg = f"LambdaTest authenticated ({self.region.upper()}). Found {device_count} eligible Android devices."
            self.last_error = None
            self._log("INFO", msg)
            await self._emit()
            return {
                "configured": True,
                "authenticated": True,
                "region": self.region,
                "message": msg,
                "eligible_android_devices": device_count,
                "quota": quota_info or None,
            }
        except Exception as exc:
            safe_err = self._safe_str(str(exc))[:140]
            self.last_error = safe_err
            self._log("ERROR", f"LambdaTest connection test failed: {safe_err}")
            return {
                "configured": True,
                "authenticated": False,
                "region": self.region,
                "message": f"Connection failed: {safe_err}",
                "eligible_android_devices": 0,
                "quota": None,
            }

    async def start(self, req: LtStartRequest) -> None:
        if self.state == LtRunState.RUNNING:
            return
        if self.state == LtRunState.PAUSED:
            self._paused = False
            self.state = LtRunState.RUNNING
            self._log("INFO", "Resumed LambdaTest Ad Testing rotation.")
            await self._emit()
            return

        if not self.is_configured:
            raise ValueError(
                "LT_USERNAME and LT_ACCESS_KEY are not set in the backend environment. Configure them in .env before starting real-device sessions."
            )

        website_url = validate_authorized_url(req.website_url)
        test_ad_url = validate_test_ad_url(req.test_ad_script_url)

        self._stop_event.clear()
        self._paused = False
        self.state = LtRunState.RUNNING
        self.current_url = website_url
        self.max_cycles = req.max_cycles
        self.session_limit = req.session_limit
        self.rotate_devices = req.rotate_devices
        self.cycle_count = 0
        self.sessions_used = 0
        self.last_error = None

        self._log(
            "INFO",
            f"Starting LambdaTest Ad Testing Mode (url={website_url}, dwell={req.duration_per_device_seconds}s, rotate={req.rotate_devices}, screenshots=OFF).",
        )
        await self._emit()
        self._task = asyncio.create_task(self._run_rotation_loop(req, website_url, test_ad_url))

    async def pause(self) -> None:
        if self.state == LtRunState.RUNNING:
            self._paused = True
            self.state = LtRunState.PAUSED
            self._log("INFO", "Paused LambdaTest Ad Testing loop.")
            await self._emit()

    async def resume(self) -> None:
        if self.state == LtRunState.PAUSED:
            self._paused = False
            self.state = LtRunState.RUNNING
            self._log("INFO", "Resumed LambdaTest Ad Testing loop.")
            await self._emit()

    async def stop(self) -> None:
        if self.state == LtRunState.IDLE:
            return
        self.state = LtRunState.STOPPING
        self._paused = False
        self._stop_event.set()
        if self._task:
            try:
                await asyncio.wait_for(self._task, timeout=15.0)
            except (asyncio.TimeoutError, asyncio.CancelledError):
                self._task.cancel()
            self._task = None
        self.state = LtRunState.IDLE
        self.current_device = None
        self.current_session_id = None
        self.remaining_seconds = 0
        self._log("INFO", "Stopped LambdaTest automation and released active device.")
        await self._emit()

    async def _fetch_devices(self, client: httpx.AsyncClient, preferred_os: str) -> list[dict[str, str]]:
        resp = await client.get(
            f"{MOBILE_API_BASE}/list",
            params={"os": "android", "region": self.region},
            headers={**self._auth_header(), "Accept": "application/json"},
        )
        if resp.status_code in (401, 403):
            raise RuntimeError(f"LambdaTest authentication failed (HTTP {resp.status_code}).")
        resp.raise_for_status()
        devices = extract_eligible_android_devices(resp.json(), preferred_os)
        self.eligible_device_count = len(devices)
        return devices

    async def _wd_exec(
        self, client: httpx.AsyncClient, session_id: str, script: str, args: Optional[list[Any]] = None
    ) -> Any:
        resp = await client.post(
            f"{MOBILE_HUB_BASE}/session/{session_id}/execute/sync",
            headers={**self._auth_header(), "Content-Type": "application/json"},
            json={"script": script, "args": args or []},
            timeout=20.0,
        )
        if resp.status_code >= 400:
            raise RuntimeError(f"WebDriver script failed (HTTP {resp.status_code})")
        return resp.json().get("value")

    async def _close_remote_session(self, client: httpx.AsyncClient, session_id: str, status: str) -> None:
        # Best-effort metadata status update + guaranteed DELETE session to release real device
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
            try:
                await client.put(
                    f"{self._automation_api_base}/sessions/{session_id}/stop",
                    headers=self._auth_header(),
                    timeout=8.0,
                )
            except Exception:
                pass

    async def _run_rotation_loop(
        self, req: LtStartRequest, website_url: str, test_ad_url: str
    ) -> None:
        try:
            async with httpx.AsyncClient(timeout=35.0) as client:
                devices = await self._fetch_devices(client, req.preferred_android_version)
                if not devices:
                    raise RuntimeError("No eligible free real Android devices returned by LambdaTest API.")

                device_idx = 0
                while not self._stop_event.is_set():
                    if self.sessions_used >= self.session_limit:
                        self._log("INFO", f"Reached configured session limit ({self.session_limit}).")
                        break
                    if self.max_cycles > 0 and self.cycle_count >= self.max_cycles:
                        self._log("INFO", f"Completed configured max cycles ({self.max_cycles}).")
                        break

                    while self._paused and not self._stop_event.is_set():
                        await asyncio.sleep(0.25)
                    if self._stop_event.is_set():
                        break

                    device = devices[device_idx % len(devices)]
                    if req.rotate_devices:
                        device_idx += 1

                    device_label = f"{device['deviceName']} (Android {device['platformVersion']})"
                    self.current_device = device_label
                    self.remaining_seconds = req.duration_per_device_seconds
                    self._log("INFO", f"Starting cycle #{self.cycle_count + 1} on {device_label}...")
                    await self._emit()

                    session_id: Optional[str] = None
                    t_start = time.perf_counter()
                    final_status = "passed"
                    report_notes = "Completed ad-testing cycle with screenshots disabled."

                    browser_version = "Chrome (Mobile)"
                    pre_audit: dict[str, Any] = {}
                    post_audit: dict[str, Any] = {}
                    sections_inspected = 0
                    refresh_verified = False
                    test_impressions = 0

                    try:
                        caps = build_real_android_capabilities(
                            device_name=device["deviceName"],
                            platform_version=device["platformVersion"],
                            run_name=f"TabPulse Ad QA Cycle {self.cycle_count + 1}",
                        )
                        create_resp = await client.post(
                            f"{MOBILE_HUB_BASE}/session",
                            headers={**self._auth_header(), "Content-Type": "application/json"},
                            json=caps,
                            timeout=60.0,
                        )
                        if create_resp.status_code in (401, 402, 403, 429):
                            raise RuntimeError(
                                f"LambdaTest session blocked (HTTP {create_resp.status_code} — verify credentials or quota)."
                            )
                        create_resp.raise_for_status()
                        val = create_resp.json().get("value", {})
                        session_id = val.get("sessionId") or create_resp.json().get("sessionId")
                        if not session_id:
                            raise RuntimeError("LambdaTest did not return a WebDriver sessionId.")

                        ret_caps = val.get("capabilities", {}) if isinstance(val, dict) else {}
                        browser_version = str(
                            ret_caps.get("browserVersion")
                            or ret_caps.get("version")
                            or "Chrome (Android)"
                        )
                        self.current_session_id = session_id
                        self.sessions_used += 1
                        self._log("INFO", f"Opened real-device session {session_id[:10]}… ({browser_version}).")
                        await self._emit()

                        # Navigate to authorized website URL
                        nav_resp = await client.post(
                            f"{MOBILE_HUB_BASE}/session/{session_id}/url",
                            headers={**self._auth_header(), "Content-Type": "application/json"},
                            json={"url": website_url},
                            timeout=30.0,
                        )
                        nav_resp.raise_for_status()

                        # Initialize read-only JS error observers & measure scroll height
                        meta = await self._wd_exec(client, session_id, JS_INIT_OBSERVERS) or {}
                        scroll_height = int(meta.get("scrollHeight") or 1200)
                        step_px = max(350, int(meta.get("innerHeight") or 700))

                        # Pre-scroll container detection
                        pre_audit = await self._wd_exec(
                            client, session_id, JS_INSPECT_ADS, [req.test_ad_container_selector]
                        ) or {}

                        # Optional approved test advertisement injection (never real third-party ads)
                        if test_ad_url:
                            inj = await self._wd_exec(
                                client, session_id, JS_INJECT_TEST_AD, [test_ad_url, req.test_ad_container_selector]
                            ) or {}
                            if int(inj.get("injected") or 0) > 0:
                                test_impressions += int(inj["injected"])

                        # Progressive scroll through all reachable sections
                        pos = 0
                        max_steps = 12
                        while pos < scroll_height and sections_inspected < max_steps and not self._stop_event.is_set():
                            while self._paused and not self._stop_event.is_set():
                                await asyncio.sleep(0.25)
                            pos = min(scroll_height, pos + step_px)
                            await self._wd_exec(
                                client,
                                session_id,
                                "window.scrollTo({top: arguments[0], behavior: 'instant'}); return document.documentElement.scrollHeight;",
                                [pos],
                            )
                            sections_inspected += 1
                            await asyncio.sleep(1.2)

                        # Post-scroll inspection (captures lazy-loaded ad containers & network failures)
                        post_audit = await self._wd_exec(
                            client, session_id, JS_INSPECT_ADS, [req.test_ad_container_selector]
                        ) or {}

                        # Verify approved test-ad refresh token update when test inventory is configured
                        if test_ad_url:
                            prev_tokens = [p.get("refresh_token") for p in post_audit.get("placements", []) if p.get("is_test_ad")]
                            await self._wd_exec(
                                client, session_id, JS_INJECT_TEST_AD, [test_ad_url, req.test_ad_container_selector]
                            )
                            await asyncio.sleep(1.0)
                            ref_audit = await self._wd_exec(
                                client, session_id, JS_INSPECT_ADS, [req.test_ad_container_selector]
                            ) or {}
                            new_tokens = [p.get("refresh_token") for p in ref_audit.get("placements", []) if p.get("is_test_ad")]
                            refresh_verified = bool(new_tokens and new_tokens != prev_tokens)
                            if refresh_verified:
                                test_impressions += len(new_tokens)

                        # Dwell remaining time up to ~duration_per_device_seconds (default 40s)
                        while not self._stop_event.is_set():
                            elapsed = time.perf_counter() - t_start
                            rem = int(max(0, req.duration_per_device_seconds - elapsed))
                            self.remaining_seconds = rem
                            await self._emit()
                            if rem <= 0:
                                break
                            while self._paused and not self._stop_event.is_set():
                                await asyncio.sleep(0.25)
                            await asyncio.sleep(1.0)

                    except Exception as exc:
                        final_status = "failed"
                        safe_err = self._safe_str(str(exc))[:160]
                        report_notes = f"Session error: {safe_err}"
                        self.last_error = safe_err
                        self._log("ERROR", f"Cycle error on {device_label}: {safe_err}")
                    finally:
                        duration_s = round(time.perf_counter() - t_start, 1)
                        if session_id:
                            await self._close_remote_session(client, session_id, final_status)
                            self._log("INFO", f"Released real device {device_label} ({duration_s}s).")
                        self.current_session_id = None

                        pre_total = int(pre_audit.get("total_detected") or 0)
                        post_total = int(post_audit.get("total_detected") or 0)
                        lazy_delta = max(0, post_total - pre_total)
                        test_loads = int(post_audit.get("test_ad_loads") or 0)
                        total_impressions = max(test_impressions, test_loads)

                        report = LtReport(
                            id=str(uuid.uuid4()),
                            session_id=session_id or f"failed-{uuid.uuid4().hex[:8]}",
                            website_url=website_url,
                            device_model=device["deviceName"],
                            os_version=device["platformVersion"],
                            browser_version=browser_version,
                            ad_placements_detected=post_total,
                            lazy_ads_detected=lazy_delta,
                            test_ad_loads=test_loads,
                            test_impression_events=total_impressions,
                            ad_loading_failures=int(post_audit.get("loading_failures") or 0),
                            ad_refresh_verified=refresh_verified,
                            page_sections_inspected=sections_inspected,
                            js_errors=len(post_audit.get("js_errors") or []),
                            session_duration_seconds=duration_s,
                            status=final_status,
                            screenshots_enabled=False,
                            placements=post_audit.get("placements") or [],
                            notes=report_notes,
                            created_at=datetime.now().isoformat(timespec="seconds"),
                        )
                        self._save_report(report)
                        if not self._stop_event.is_set():
                            self.cycle_count += 1
                        await self._emit()
        except Exception as exc:
            safe_err = self._safe_str(str(exc))[:180]
            self.state = LtRunState.ERROR
            self.last_error = safe_err
            self._log("ERROR", f"LambdaTest runner stopped: {safe_err}")
            await self._emit()
        finally:
            if self.state != LtRunState.ERROR:
                self.state = LtRunState.IDLE
            self.current_device = None
            self.current_session_id = None
            self.remaining_seconds = 0
            await self._emit()

    # ---- Automatic Device Assignment Engine & Sequential Cloud Workflow Runner ----

    def _wf_log(self, level: str, message: str) -> None:
        safe = self._safe_str(message)[:240]
        entry = LtLogEntry(
            timestamp=datetime.now().strftime("%H:%M:%S"),
            level=level,
            message=safe,
        )
        self._wf_logs.insert(0, entry)
        del self._wf_logs[150:]
        self._log(level, f"[WF] {safe}")

    def automation_status_snapshot(self) -> CloudAutomationStatusSnapshot:
        return CloudAutomationStatusSnapshot(
            state=self._wf_state,
            configured=self.is_configured,
            automation_id=self._wf_automation_id,
            automation_name=self._wf_automation_name,
            assigned_device=self._wf_assigned_device,
            assigned_manufacturer=self._wf_assigned_manufacturer,
            assigned_os_version=self._wf_assigned_os,
            provider=PROVIDER_NAME,
            session_id=self._wf_session_id,
            current_session_number=self._wf_session_number,
            completed_sessions=self._wf_completed_sessions,
            failed_sessions=self._wf_failed_sessions,
            current_step_index=self._wf_step_index,
            total_steps=self._wf_total_steps,
            current_action=self._wf_current_action,
            current_url=self._wf_current_url,
            recovery_count=self._wf_recovery_count,
            last_error=self._wf_last_error,
            logs=self._wf_logs[:60],
        )

    async def refresh_device_inventory(self) -> dict[str, Any]:
        """Fetch live real Android devices from LambdaTest and persist unified inventory."""
        if not self.is_configured:
            return {
                "ok": False,
                "configured": False,
                "message": "LT_USERNAME and LT_ACCESS_KEY are not configured on the backend.",
                "devices": [d.to_dict() for d in self.device_engine.list_inventory()],
            }
        try:
            async with httpx.AsyncClient(timeout=15.0) as client:
                resp = await client.get(
                    f"{MOBILE_API_BASE}/list",
                    params={"os": "android", "region": self.region},
                    headers={**self._auth_header(), "Accept": "application/json"},
                )
                if resp.status_code in (401, 403):
                    return {
                        "ok": False,
                        "configured": True,
                        "message": f"LambdaTest auth rejected (HTTP {resp.status_code}).",
                        "devices": [d.to_dict() for d in self.device_engine.list_inventory()],
                    }
                resp.raise_for_status()
                all_devices = extract_all_android_devices(resp.json())
                synced = self.device_engine.sync_inventory_from_api(all_devices)
                avail_cnt = sum(1 for d in synced if d.is_available and not d.is_busy)
                self.eligible_device_count = avail_cnt
                self._log("INFO", f"Synced {len(synced)} real LambdaTest Android devices ({avail_cnt} free).")
                return {
                    "ok": True,
                    "configured": True,
                    "message": f"Synced {len(synced)} real cloud Android devices ({avail_cnt} available).",
                    "devices": [d.to_dict() for d in synced],
                }
        except Exception as exc:
            safe_err = self._safe_str(str(exc))[:140]
            self._log("ERROR", f"Device inventory refresh failed: {safe_err}")
            return {
                "ok": False,
                "configured": self.is_configured,
                "message": f"Failed to fetch LambdaTest devices: {safe_err}",
                "devices": [d.to_dict() for d in self.device_engine.list_inventory()],
            }

    async def assign_device_for_automation(
        self,
        req: CloudAutomationAssignRequest,
    ) -> dict[str, Any]:
        """Automatically pick the next non-busy, different-manufacturer real LambdaTest device."""
        if not self.device_engine.list_inventory():
            if not self.is_configured:
                return {
                    "ok": False,
                    "configured": False,
                    "assignment": None,
                    "message": "LT_USERNAME and LT_ACCESS_KEY are not set on the backend. Connect real LambdaTest credentials to assign cloud devices.",
                }
            refresh_res = await self.refresh_device_inventory()
            if not refresh_res.get("ok"):
                return {
                    "ok": False,
                    "configured": self.is_configured,
                    "assignment": None,
                    "message": refresh_res.get("message", "Unable to sync real LambdaTest devices."),
                }

        assignment, message = self.device_engine.assign_next_device(
            automation_id=req.automation_id,
            automation_name=req.automation_name,
            exclude_devices=set(req.exclude_devices),
        )
        if not assignment:
            return {
                "ok": False,
                "configured": self.is_configured,
                "assignment": None,
                "message": message,
            }
        self._log("INFO", message)
        return {
            "ok": True,
            "configured": self.is_configured,
            "assignment": assignment.to_dict(),
            "message": message,
        }

    def release_device_for_automation(self, req: CloudAutomationReleaseRequest) -> dict[str, Any]:
        self.device_engine.release_automation(
            automation_id=req.automation_id,
            final_status=req.status,
            notes=req.notes,
        )
        return {"ok": True, "message": f"Released device lock for automation {req.automation_id}."}

    async def start_automation_workflow(self, req: CloudAutomationRunRequest) -> CloudAutomationStatusSnapshot:
        if self._wf_state == LtRunState.RUNNING:
            raise ValueError("A cloud QA automation session is already running. Pause or stop it first.")
        if not self.is_configured:
            raise ValueError("LT_USERNAME and LT_ACCESS_KEY must be set in the backend environment to run real cloud devices.")

        website_url = validate_authorized_url(req.website_url)

        # Ensure live inventory exists and assign/retain a non-busy device
        if not self.device_engine.list_inventory():
            refresh_res = await self.refresh_device_inventory()
            if not refresh_res.get("ok"):
                raise ValueError(refresh_res.get("message", "Unable to fetch LambdaTest real devices."))

        existing = self.device_engine.get_active_assignment(req.automation_id)
        if req.preferred_device_name.strip() and existing and existing.device_name == req.preferred_device_name.strip():
            assignment = existing
            assign_msg = f"Using assigned device {assignment.device_name} ({assignment.manufacturer})."
        else:
            assignment, assign_msg = self.device_engine.assign_next_device(
                automation_id=req.automation_id,
                automation_name=req.automation_name,
            )
            if not assignment:
                raise ValueError(assign_msg)

        self._wf_stop_event.clear()
        self._wf_paused = False
        self._wf_state = LtRunState.RUNNING
        self._wf_automation_id = req.automation_id
        self._wf_automation_name = req.automation_name
        self._wf_assigned_device = assignment.device_name
        self._wf_assigned_manufacturer = assignment.manufacturer
        self._wf_assigned_os = assignment.os_version
        self._wf_session_id = None
        self._wf_session_number = 0
        self._wf_completed_sessions = 0
        self._wf_failed_sessions = 0
        self._wf_step_index = 0
        self._wf_total_steps = len(req.steps)
        self._wf_current_action = "Starting"
        self._wf_current_url = website_url
        self._wf_recovery_count = 0
        self._wf_last_error = None

        self._wf_log("INFO", assign_msg)
        self._wf_task = asyncio.create_task(self._run_automation_workflow_loop(req, website_url, assignment))
        return self.automation_status_snapshot()

    async def pause_automation(self) -> CloudAutomationStatusSnapshot:
        if self._wf_state == LtRunState.RUNNING:
            self._wf_paused = True
            self._wf_state = LtRunState.PAUSED
            if self._wf_automation_id:
                active = self.device_engine.get_active_assignment(self._wf_automation_id)
                if active:
                    self.device_engine.mark_assignment_status(active.id, "PAUSED", notes="Paused by operator.")
            self._wf_log("INFO", "Paused cloud QA workflow.")
        return self.automation_status_snapshot()

    async def resume_automation(self) -> CloudAutomationStatusSnapshot:
        if self._wf_state == LtRunState.PAUSED:
            self._wf_paused = False
            self._wf_state = LtRunState.RUNNING
            if self._wf_automation_id:
                active = self.device_engine.get_active_assignment(self._wf_automation_id)
                if active:
                    self.device_engine.mark_assignment_status(active.id, "RUNNING", notes="Resumed by operator.")
            self._wf_log("INFO", "Resumed cloud QA workflow.")
        return self.automation_status_snapshot()

    async def stop_automation(self) -> CloudAutomationStatusSnapshot:
        if self._wf_state == LtRunState.IDLE:
            return self.automation_status_snapshot()
        self._wf_state = LtRunState.STOPPING
        self._wf_paused = False
        self._wf_stop_event.set()
        if self._wf_task:
            try:
                await asyncio.wait_for(self._wf_task, timeout=15.0)
            except (asyncio.TimeoutError, asyncio.CancelledError):
                self._wf_task.cancel()
            self._wf_task = None
        if self._wf_automation_id:
            self.device_engine.release_automation(self._wf_automation_id, "STOPPED", "Stopped by operator.")
        self._wf_state = LtRunState.IDLE
        self._wf_session_id = None
        self._wf_current_action = "Stopped"
        self._wf_log("INFO", "Stopped cloud QA workflow and released assigned device.")
        return self.automation_status_snapshot()

    async def _sleep_interruptible(self, seconds: float) -> bool:
        remaining = max(0.0, seconds)
        while remaining > 0 and not self._wf_stop_event.is_set():
            while self._wf_paused and not self._wf_stop_event.is_set():
                await asyncio.sleep(0.25)
            chunk = min(0.25, remaining)
            await asyncio.sleep(chunk)
            remaining -= chunk
        return not self._wf_stop_event.is_set()

    async def _wd_execute_step(
        self,
        client: httpx.AsyncClient,
        session_id: str,
        step: CloudAutomationStepPayload,
        default_url: str,
        block_third_party_ads: bool,
    ) -> None:
        action = step.action_type.upper()
        if action == "OPEN_PAGE":
            target = validate_authorized_url(step.url.strip() or default_url)
            self._wf_current_url = target
            nav = await client.post(
                f"{MOBILE_HUB_BASE}/session/{session_id}/url",
                headers={**self._auth_header(), "Content-Type": "application/json"},
                json={"url": target},
                timeout=float(step.timeout_seconds + 10),
            )
            nav.raise_for_status()
            if block_third_party_ads:
                # Inject safe third-party ad click blocker inside remote browser DOM
                await self._wd_exec(
                    client,
                    session_id,
                    """
                    if (!window.__tpAdGuard) {
                      window.__tpAdGuard = true;
                      document.addEventListener('click', function(ev) {
                        var el = ev.target && ev.target.closest ? ev.target.closest('a, ins.adsbygoogle, [id*="google_ads"], iframe[src*="ad"]') : null;
                        if (el) {
                          var href = (el.getAttribute && (el.getAttribute('href') || el.getAttribute('src'))) || '';
                          if (/doubleclick|googlesyndication|googleadservices|taboola|outbrain|criteo|pubmatic/i.test(href)) {
                            ev.preventDefault();
                            ev.stopPropagation();
                          }
                        }
                      }, true);
                    }
                    return true;
                    """,
                )
        elif action == "WAIT":
            await self._sleep_interruptible(step.delay_ms / 1000.0)
            return
        elif action in ("SCROLL_DOWN", "SCROLL_UP"):
            delta = step.scroll_distance_px if action == "SCROLL_DOWN" else -step.scroll_distance_px
            await self._wd_exec(
                client,
                session_id,
                "window.scrollBy({top: arguments[0], behavior: 'smooth'}); return window.scrollY;",
                [delta],
            )
        elif action == "WAIT_FOR_ELEMENT":
            sel = step.selector_value.strip()
            sel_type = step.selector_type.upper()
            deadline = time.monotonic() + step.timeout_seconds
            found = False
            while time.monotonic() < deadline and not self._wf_stop_event.is_set():
                found = bool(
                    await self._wd_exec(
                        client,
                        session_id,
                        """
                        var st = arguments[0], sv = arguments[1], el = null;
                        if (st === 'ID') el = document.getElementById(sv);
                        else if (st === 'XPATH') el = document.evaluate(sv, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
                        else el = document.querySelector(sv);
                        if (!el) return false;
                        var r = el.getBoundingClientRect();
                        return r.width > 0 && r.height > 0;
                        """,
                        [sel_type, sel],
                    )
                )
                if found:
                    break
                await asyncio.sleep(0.4)
            if not found:
                raise RuntimeError(f"Timeout waiting for element ({sel_type}: {sel})")
        elif action == "CLICK_ELEMENT":
            sel = step.selector_value.strip()
            sel_type = step.selector_type.upper()
            clicked = await self._wd_exec(
                client,
                session_id,
                """
                var st = arguments[0], sv = arguments[1], blockAds = arguments[2], el = null;
                if (st === 'ID') el = document.getElementById(sv);
                else if (st === 'XPATH') el = document.evaluate(sv, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
                else el = document.querySelector(sv);
                if (!el) return 'NOT_FOUND';
                if (blockAds) {
                  var href = (el.getAttribute && (el.getAttribute('href') || el.getAttribute('src'))) || '';
                  if (/doubleclick|googlesyndication|googleadservices|taboola|outbrain|criteo|pubmatic/i.test(href) || el.closest && el.closest('ins.adsbygoogle,[id*="google_ads"]')) {
                    return 'BLOCKED_AD';
                  }
                }
                el.scrollIntoView({block: 'center'});
                el.click();
                return 'OK';
                """,
                [sel_type, sel, block_third_party_ads],
            )
            if clicked == "NOT_FOUND":
                raise RuntimeError(f"Element not found ({sel_type}: {sel})")
            if clicked == "BLOCKED_AD":
                raise RuntimeError(f"Ad Guard blocked click on third-party ad selector ({sel})")
        elif action == "GO_BACK":
            resp = await client.post(
                f"{MOBILE_HUB_BASE}/session/{session_id}/back",
                headers={**self._auth_header(), "Content-Type": "application/json"},
                json={},
                timeout=15.0,
            )
            resp.raise_for_status()
        elif action == "RELOAD_PAGE":
            resp = await client.post(
                f"{MOBILE_HUB_BASE}/session/{session_id}/refresh",
                headers={**self._auth_header(), "Content-Type": "application/json"},
                json={},
                timeout=20.0,
            )
            resp.raise_for_status()
        elif action == "CLOSE_SESSION":
            pass

        if step.delay_ms > 0:
            await self._sleep_interruptible(step.delay_ms / 1000.0)

    async def _run_automation_workflow_loop(
        self,
        req: CloudAutomationRunRequest,
        website_url: str,
        initial_assignment: Any,
    ) -> None:
        assignment = initial_assignment
        failed_devices_in_run: set[str] = set()
        repeat_mode = req.repeat_mode.upper()
        max_sessions = 1 if repeat_mode == "ONCE" else (req.repeat_count if repeat_mode == "COUNT" else 0)
        steps = req.steps or [
            CloudAutomationStepPayload(action_type="OPEN_PAGE", label="Open Target URL", url=website_url, delay_ms=1000),
            CloudAutomationStepPayload(action_type="SCROLL_DOWN", label="Scroll Page", scroll_distance_px=480, delay_ms=1000),
        ]
        self._wf_total_steps = len(steps)

        try:
            async with httpx.AsyncClient(timeout=45.0) as client:
                while not self._wf_stop_event.is_set():
                    if max_sessions > 0 and self._wf_completed_sessions >= max_sessions:
                        break
                    while self._wf_paused and not self._wf_stop_event.is_set():
                        await asyncio.sleep(0.25)
                    if self._wf_stop_event.is_set():
                        break

                    self._wf_session_number += 1
                    session_id: Optional[str] = None
                    session_ok = False
                    attempt = 0

                    while not self._wf_stop_event.is_set() and attempt < 4:
                        attempt += 1
                        self._wf_assigned_device = assignment.device_name
                        self._wf_assigned_manufacturer = assignment.manufacturer
                        self._wf_assigned_os = assignment.os_version
                        self._wf_current_action = f"Booting {assignment.device_name}"
                        self.device_engine.mark_assignment_status(
                            assignment.id,
                            "RUNNING",
                            notes=f"Running session #{self._wf_session_number}",
                        )
                        try:
                            caps = build_real_android_capabilities(
                                device_name=assignment.device_name,
                                platform_version=assignment.os_version,
                                run_name=f"{req.automation_name} #S{self._wf_session_number}",
                                build_name=f"TabPulse QA - {req.automation_name}",
                            )
                            create_resp = await client.post(
                                f"{MOBILE_HUB_BASE}/session",
                                headers={**self._auth_header(), "Content-Type": "application/json"},
                                json=caps,
                                timeout=60.0,
                            )
                            if create_resp.status_code in (401, 403):
                                raise RuntimeError(f"LambdaTest auth rejected (HTTP {create_resp.status_code}).")
                            create_resp.raise_for_status()
                            val = create_resp.json().get("value", {})
                            session_id = val.get("sessionId") or create_resp.json().get("sessionId")
                            if not session_id:
                                raise RuntimeError("LambdaTest did not return a sessionId.")

                            self._wf_session_id = session_id
                            self.device_engine.mark_assignment_status(
                                assignment.id,
                                "RUNNING",
                                session_id=session_id,
                                notes=f"Live WebDriver {session_id[:10]} on {assignment.device_name}",
                            )
                            self._wf_log(
                                "INFO",
                                f"Session #{self._wf_session_number} live on {assignment.device_name} [{assignment.manufacturer}].",
                            )

                            t0 = time.monotonic()
                            for idx, step in enumerate(steps, start=1):
                                if self._wf_stop_event.is_set():
                                    break
                                while self._wf_paused and not self._wf_stop_event.is_set():
                                    await asyncio.sleep(0.25)
                                if time.monotonic() - t0 > req.max_session_duration_seconds:
                                    raise RuntimeError("Exceeded max session duration.")
                                self._wf_step_index = idx
                                self._wf_current_action = step.label or step.action_type
                                await self._wd_execute_step(
                                    client, session_id, step, website_url, req.block_third_party_ads
                                )
                                if step.action_type.upper() == "CLOSE_SESSION":
                                    break

                            session_ok = not self._wf_stop_event.is_set()
                            if session_ok:
                                self._wf_completed_sessions += 1
                            break

                        except Exception as exc:
                            safe_err = self._safe_str(str(exc))[:140]
                            self._wf_last_error = safe_err
                            self._wf_failed_sessions += 1
                            self._wf_log("WARN", f"Session disconnected/failed on {assignment.device_name}: {safe_err}")
                            if session_id:
                                await self._close_remote_session(client, session_id, "failed")
                                session_id = None
                                self._wf_session_id = None

                            if self._wf_stop_event.is_set() or "auth rejected" in safe_err.lower():
                                break

                            # Graceful failover recovery: release broken device & pick next eligible non-busy device
                            failed_devices_in_run.add(assignment.device_name)
                            next_assignment, fail_msg = self.device_engine.failover_device(
                                automation_id=req.automation_id,
                                automation_name=req.automation_name,
                                failed_device_name=assignment.device_name,
                                error_reason=safe_err,
                                exclude_devices=failed_devices_in_run,
                            )
                            if not next_assignment:
                                self._wf_log("ERROR", f"Failover halted: {fail_msg}")
                                break
                            assignment = next_assignment
                            self._wf_recovery_count += 1
                            self._wf_log("INFO", f"Recovered via failover -> {assignment.device_name} [{assignment.manufacturer}].")
                        finally:
                            if session_id:
                                await self._close_remote_session(
                                    client, session_id, "passed" if session_ok else "failed"
                                )
                                session_id = None
                                self._wf_session_id = None

                    if self._wf_stop_event.is_set():
                        break
                    if not session_ok and attempt >= 4:
                        break
                    if req.cooldown_seconds > 0 and (max_sessions == 0 or self._wf_completed_sessions < max_sessions):
                        self._wf_current_action = f"Cooldown {req.cooldown_seconds}s"
                        await self._sleep_interruptible(float(req.cooldown_seconds))

            if self._wf_automation_id:
                final_status = "STOPPED" if self._wf_stop_event.is_set() else "COMPLETED"
                self.device_engine.release_automation(
                    self._wf_automation_id,
                    final_status=final_status,
                    notes=f"Finished {self._wf_completed_sessions} session(s) on {assignment.device_name}.",
                )
            self._wf_state = LtRunState.IDLE
            self._wf_current_action = "Completed" if not self._wf_stop_event.is_set() else "Stopped"
        except Exception as exc:
            safe_err = self._safe_str(str(exc))[:160]
            self._wf_state = LtRunState.ERROR
            self._wf_last_error = safe_err
            self._wf_log("ERROR", f"Workflow runner stopped: {safe_err}")
            if self._wf_automation_id:
                self.device_engine.release_automation(self._wf_automation_id, "FAILED", safe_err)
        finally:
            self._wf_session_id = None


def _extract_int(obj: Any, *keys: str) -> Optional[int]:
    if not isinstance(obj, dict):
        return None
    for k in keys:
        if k in obj and obj[k] is not None:
            try:
                return int(obj[k])
            except (TypeError, ValueError):
                pass
    return None
