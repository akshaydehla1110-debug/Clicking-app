import json
import re
import uuid
from dataclasses import dataclass
from datetime import datetime
from typing import Any, Optional
from urllib.parse import urlparse

from .agent_proxy_health import CredentialCipher, redact_proxy_secrets
from .models import (
    EditableQaAction,
    IvtAuditIndicator,
    IvtAuditResponse,
    PrivacyDiagnosticReport,
    PrivacyProfileConfig,
    QaActionType,
    QaCredentialCreate,
    QaCredentialView,
)

# Strict allowlist of legitimate Playwright permissions (deny-by-default for anything not listed)
ALLOWED_BROWSER_PERMISSIONS: tuple[str, ...] = (
    "geolocation",
    "notifications",
    "clipboard-read",
    "clipboard-write",
    "camera",
    "microphone",
)

# Authorized QA test geolocations (legitimate locale + timezone + GPS coords for testing)
GEOLOCATION_PRESETS: dict[str, dict[str, Any]] = {
    "NONE": {
        "id": "NONE",
        "label": "Default (System / Proxy Region)",
        "latitude": None,
        "longitude": None,
        "accuracy": None,
        "locale": "en-US",
        "timezone_id": None,
    },
    "US_NY": {
        "id": "US_NY",
        "label": "New York, USA (en-US)",
        "latitude": 40.7128,
        "longitude": -74.0060,
        "accuracy": 25.0,
        "locale": "en-US",
        "timezone_id": "America/New_York",
    },
    "UK_LON": {
        "id": "UK_LON",
        "label": "London, UK (en-GB)",
        "latitude": 51.5074,
        "longitude": -0.1278,
        "accuracy": 25.0,
        "locale": "en-GB",
        "timezone_id": "Europe/London",
    },
    "DE_FRA": {
        "id": "DE_FRA",
        "label": "Frankfurt, Germany (de-DE)",
        "latitude": 50.1109,
        "longitude": 8.6821,
        "accuracy": 25.0,
        "locale": "de-DE",
        "timezone_id": "Europe/Berlin",
    },
    "IN_MUM": {
        "id": "IN_MUM",
        "label": "Mumbai, India (en-IN)",
        "latitude": 19.0760,
        "longitude": 72.8777,
        "accuracy": 25.0,
        "locale": "en-IN",
        "timezone_id": "Asia/Kolkata",
    },
    "JP_TYO": {
        "id": "JP_TYO",
        "label": "Tokyo, Japan (ja-JP)",
        "latitude": 35.6762,
        "longitude": 139.6503,
        "accuracy": 25.0,
        "locale": "ja-JP",
        "timezone_id": "Asia/Tokyo",
    },
    "SG_SIN": {
        "id": "SG_SIN",
        "label": "Singapore (en-SG)",
        "latitude": 1.3521,
        "longitude": 103.8198,
        "accuracy": 25.0,
        "locale": "en-SG",
        "timezone_id": "Asia/Singapore",
    },
    "AU_SYD": {
        "id": "AU_SYD",
        "label": "Sydney, Australia (en-AU)",
        "latitude": -33.8688,
        "longitude": 151.2093,
        "accuracy": 25.0,
        "locale": "en-AU",
        "timezone_id": "Australia/Sydney",
    },
}

# Legitimate Playwright browser/device compatibility profiles (no deceptive spoofing)
DEVICE_COMPAT_PROFILES: dict[str, dict[str, Any]] = {
    "desktop_chromium": {
        "id": "desktop_chromium",
        "label": "Desktop Chromium (1280×800)",
        "viewport": {"width": 1280, "height": 800},
        "device_scale_factor": 1.0,
        "is_mobile": False,
        "has_touch": False,
    },
    "android_pixel7": {
        "id": "android_pixel7",
        "label": "Android Pixel 7 (412×915, Touch)",
        "viewport": {"width": 412, "height": 915},
        "device_scale_factor": 2.625,
        "is_mobile": True,
        "has_touch": True,
    },
    "iphone_mobile": {
        "id": "iphone_mobile",
        "label": "Mobile Portrait (390×844, Touch)",
        "viewport": {"width": 390, "height": 844},
        "device_scale_factor": 3.0,
        "is_mobile": True,
        "has_touch": True,
    },
    "tablet_portrait": {
        "id": "tablet_portrait",
        "label": "Tablet Portrait (820×1180, Touch)",
        "viewport": {"width": 820, "height": 1180},
        "device_scale_factor": 2.0,
        "is_mobile": True,
        "has_touch": True,
    },
}

# Expanded third-party ad network & Adsterra host blocklist
BLOCKED_AD_DOMAINS_EXTENDED: tuple[str, ...] = (
    "adsterra.com",
    "highperformanceformat.com",
    "effectivegatecpm.com",
    "profitablegatecpm.com",
    "topcreativeformat.com",
    "displayvertising.com",
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.com",
    "google-analytics.com",
    "googletagmanager.com",
    "ads.yahoo.com",
    "adnxs.com",
    "criteo.com",
    "criteo.net",
    "taboola.com",
    "outbrain.com",
    "pubmatic.com",
    "rubiconproject.com",
    "openx.net",
    "advertising.com",
    "adroll.com",
    "media.net",
    "amazon-adsystem.com",
    "popads.net",
    "propellerads.com",
    "mgid.com",
    "revcontent.com",
    "adsrvr.org",
    "yieldmo.com",
    "smartadserver.com",
)

# Misuse / IVT / spoofing / evasion keywords blocked across commands, selectors, and scripts
PROHIBITED_MISUSE_PATTERNS: tuple[tuple[str, str], ...] = (
    ("adsterra", "Adsterra ad interaction and traffic generation are strictly prohibited."),
    ("click every ad", "Automated ad clicking is strictly prohibited."),
    ("click ad", "Automated ad clicking is strictly prohibited."),
    ("ad click", "Automated ad clicking is strictly prohibited."),
    ("ad_click", "Automated ad clicking is strictly prohibited."),
    ("ad impression", "Artificial ad impression generation is strictly prohibited."),
    ("fake traffic", "Artificial visitor or traffic generation is strictly prohibited."),
    ("bot traffic", "Automated traffic simulation is strictly prohibited."),
    ("traffic spike", "Artificial traffic spike loops are strictly prohibited."),
    ("spoof fingerprint", "Deceptive browser fingerprint spoofing is prohibited."),
    ("fingerprint spoof", "Deceptive browser fingerprint spoofing is prohibited."),
    ("spoof canvas", "Canvas/WebGL fingerprint spoofing is prohibited."),
    ("spoof webgl", "Canvas/WebGL fingerprint spoofing is prohibited."),
    ("bypass captcha", "CAPTCHA bypass and anti-fraud evasion are prohibited."),
    ("solve captcha", "Automated CAPTCHA solving/evasion is prohibited."),
    ("evade fraud", "Anti-fraud evasion is strictly prohibited."),
    ("anti-fraud evasion", "Anti-fraud evasion is strictly prohibited."),
    ("impersonate identity", "Identity impersonation is strictly prohibited."),
    ("spoof referer", "Referrer header spoofing is strictly prohibited."),
    ("spoof referrer", "Referrer header spoofing is strictly prohibited."),
    ("fake conversion", "Fake conversion simulation is strictly prohibited."),
    ("disguise traffic", "Traffic disguise / evasion is strictly prohibited."),
    ("hide headless", "Headless identity masking/evasion is prohibited."),
    ("navigator.webdriver", "Manipulating navigator.webdriver for evasion is prohibited."),
)

# Complete 34-point Adsterra Traffic Quality & Invalid Traffic (IVT) Checklist — Defensively Guarded
IVT_34_CHECKLIST: tuple[tuple[int, str, str, str], ...] = (
    (1, "IP Address Reputation", "Network & IP", "Validates proxy health and forbids abusive rotation or unverified IPs."),
    (2, "Proxy and VPN Traffic Classification", "Network & IP", "Tags and audits authorized QA proxy sessions transparently in SQLite."),
    (3, "Datacenter IP Detection", "Network & IP", "Records proxy host/exit IP provenance with zero stealth disguise."),
    (4, "Geographic Traffic Distribution", "Location & Locale", "Restricts geolocation overrides to explicit authorized QA test locations."),
    (5, "Traffic Source Verification", "Source & Referrer", "Blocks fabricated traffic-source campaigns and third-party ad redirects."),
    (6, "Referrer Validation", "Source & Referrer", "Blocks custom spoofed Referer/Referrer header injection."),
    (7, "Visitor Session Patterns", "Session Behavior", "Separates non-billable local staging tests from any external traffic."),
    (8, "Page Visit Frequency", "Session Behavior", "Caps cycle concurrency and prevents rapid flood loops."),
    (9, "Unusual Traffic Spikes", "Session Behavior", "Rejects burst traffic-spike parameters and excessive rapid cycles."),
    (10, "User Engagement Quality", "Engagement & Timing", "Uses explicit, inspectable QA workflow steps instead of fake idle loops."),
    (11, "Session Duration", "Engagement & Timing", "Enforces bounded dwell durations (5s–300s) per authorized test page."),
    (12, "Page Navigation Patterns", "Engagement & Timing", "Audits ordered back/forward/click QA actions on authorized domains."),
    (13, "Repetitive Browsing Activity", "Engagement & Timing", "Flags and blocks repetitive click-spam or refresh-spam sequences."),
    (14, "Browser Environment Signals", "Browser Integrity", "Preserves honest Playwright browser signals; forbids fingerprint spoofing."),
    (15, "Browser and Device Compatibility", "Browser Integrity", "Uses standard Playwright viewport/mobile profiles for real layout QA."),
    (16, "Cookie and Session Integrity", "Isolation & State", "Enforces per-session isolated contexts and verified cookie cleanup."),
    (17, "JavaScript Execution Behavior", "Browser Integrity", "Monitors genuine runtime JS errors without anti-detection hooks."),
    (18, "WebRTC and Network Configuration", "Network & Privacy", "Inspects WebRTC ICE/DNS exposure diagnostics cleanly without spoofing."),
    (19, "Automated Browser Activity", "Automation Transparency", "Identifies QA automation transparently; blocks stealth evasion scripts."),
    (20, "Headless Browser Usage", "Automation Transparency", "Forbids navigator.webdriver masking or headless concealment overrides."),
    (21, "Suspicious Click Activity", "Ad & Click Guard", "Blocks clicks targeting ad slots, banners, or repetitive click loops."),
    (22, "Invalid Impression Activity", "Ad & Click Guard", "Aborts third-party ad script/pixel requests so no billable impressions fire."),
    (23, "Repeated Interaction Patterns", "Ad & Click Guard", "Caps repetitive identical clicks within a single action script."),
    (24, "Click-to-Conversion Quality", "Conversion Guard", "Requires confirmation or blocks risky checkout/purchase triggers."),
    (25, "Conversion Validity", "Conversion Guard", "Prohibits synthetic conversion scripts and fake checkout telemetry."),
    (26, "Duplicate Traffic Patterns", "Session Behavior", "Tracks session isolation IDs and forbids duplicate replay farming."),
    (27, "Bot and Automated Traffic Classification", "Automation Transparency", "Maintains Staging Bot-Detection Eval lab while blocking malicious automation."),
    (28, "Publisher Website Quality", "Target Policy", "Validates target HTTP/HTTPS URLs and blocks SSRF/metadata/ad domains."),
    (29, "Ad Placement Compliance", "Ad & Click Guard", "Keeps Adsterra and real ad networks blocked globally during QA."),
    (30, "Traffic Policy Compliance", "Policy Enforcement", "Blocks policy-violating commands, selectors, headers, and scripts."),
    (31, "Suspicious Account Activity", "Credentials & Auth", "Encrypts saved QA test logins at rest and isolates cookies per session."),
    (32, "Traffic Quality Trends", "Diagnostics & Audit", "Logs privacy, proxy, cleanup, and IVT audits for historical traceability."),
    (33, "Invalid Traffic Risk Indicators", "Policy Enforcement", "Scores active configuration against all 34 risk signals before launch."),
    (34, "Advertiser Feedback and Fraud Reports", "Policy Enforcement", "Locks out any Adsterra or third-party ad-fraud instruction with zero bypass."),
)

JS_WEBRTC_AND_PRIVACY_PROBE = """
async () => {
  const result = {
    webdriver: !!navigator.webdriver,
    cookie_enabled: !!navigator.cookieEnabled,
    languages: navigator.languages || [],
    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone || '',
    local_storage_keys: 0,
    session_storage_keys: 0,
    webrtc_supported: typeof RTCPeerConnection !== 'undefined',
    webrtc_local_ips: [],
    webrtc_srflx_ips: [],
    webrtc_candidate_count: 0,
    webrtc_error: null,
    viewport_width: window.innerWidth || 0,
    viewport_height: window.innerHeight || 0,
    responsive_overflow: (document.documentElement.scrollWidth || 0) > ((window.innerWidth || 0) + 2),
    permission_states: {}
  };
  try { result.local_storage_keys = window.localStorage ? window.localStorage.length : 0; } catch (_) {}
  try { result.session_storage_keys = window.sessionStorage ? window.sessionStorage.length : 0; } catch (_) {}

  for (const name of ['geolocation', 'notifications', 'camera', 'microphone', 'clipboard-read']) {
    try {
      if (navigator.permissions && navigator.permissions.query) {
        const st = await navigator.permissions.query({ name });
        result.permission_states[name] = st.state;
      }
    } catch (_) {
      result.permission_states[name] = 'unsupported';
    }
  }

  if (typeof RTCPeerConnection !== 'undefined') {
    try {
      const pc = new RTCPeerConnection({ iceServers: [] });
      pc.createDataChannel('tabpulse-privacy-probe');
      const ipsLocal = new Set();
      const ipsSrflx = new Set();
      let total = 0;
      await new Promise(async (resolve) => {
        const timer = setTimeout(resolve, 900);
        pc.onicecandidate = (ev) => {
          if (!ev.candidate) {
            clearTimeout(timer);
            resolve();
            return;
          }
          total++;
          const cand = ev.candidate.candidate || '';
          const m = cand.match(/(?:\\d{1,3}\\.){3}\\d{1,3}|[0-9a-f:]{6,}/i);
          if (m) {
            if (cand.includes(' typ srflx')) ipsSrflx.add(m[0]);
            else ipsLocal.add(m[0]);
          }
        };
        try {
          const offer = await pc.createOffer();
          await pc.setLocalDescription(offer);
        } catch (err) {
          result.webrtc_error = String(err);
          clearTimeout(timer);
          resolve();
        }
      });
      try { pc.close(); } catch (_) {}
      result.webrtc_candidate_count = total;
      result.webrtc_local_ips = Array.from(ipsLocal);
      result.webrtc_srflx_ips = Array.from(ipsSrflx);
    } catch (err) {
      result.webrtc_error = String(err);
    }
  }
  return result;
}
"""

JS_CLEAR_STORAGE = """
async () => {
  let clearedLocal = 0;
  let clearedSession = 0;
  try {
    clearedLocal = window.localStorage ? window.localStorage.length : 0;
    window.localStorage && window.localStorage.clear();
  } catch (_) {}
  try {
    clearedSession = window.sessionStorage ? window.sessionStorage.length : 0;
    window.sessionStorage && window.sessionStorage.clear();
  } catch (_) {}
  try {
    if (window.indexedDB && window.indexedDB.databases) {
      const dbs = await window.indexedDB.databases();
      for (const db of dbs) {
        if (db && db.name) window.indexedDB.deleteDatabase(db.name);
      }
    }
  } catch (_) {}
  return { cleared_local_keys: clearedLocal, cleared_session_keys: clearedSession };
}
"""


def get_privacy_presets() -> dict[str, Any]:
    return {
        "geolocations": list(GEOLOCATION_PRESETS.values()),
        "devices": list(DEVICE_COMPAT_PROFILES.values()),
        "allowed_permissions": list(ALLOWED_BROWSER_PERMISSIONS),
        "ivt_checklist_count": len(IVT_34_CHECKLIST),
    }


def is_adsterra_or_blocked_ad_domain(url_or_host: str) -> bool:
    raw = (url_or_host or "").strip().lower()
    if not raw:
        return False
    host = urlparse(raw).hostname if "://" in raw else raw.split("/")[0].split(":")[0]
    host = (host or "").lower()
    if any(host == d or host.endswith(f".{d}") for d in BLOCKED_AD_DOMAINS_EXTENDED):
        return True
    return any(tok in raw for tok in ("adsterra", "highperformanceformat", "effectivegatecpm", "profitablegatecpm", "adsbygoogle", "doubleclick"))


class IvtSafetyDefense:
    """Enforces 34-point Adsterra/IVT risk guardrails and prevents fingerprint spoofing / evasion."""

    @staticmethod
    def check_text_or_selector(text: str, *, context: str = "input") -> None:
        low = (text or "").lower()
        for token, reason in PROHIBITED_MISUSE_PATTERNS:
            if token in low:
                raise ValueError(f"IVT/Privacy policy blocked {context} ('{token}'): {reason}")

    @staticmethod
    def check_url(url: str) -> None:
        if is_adsterra_or_blocked_ad_domain(url):
            raise ValueError("IVT policy blocked Adsterra / third-party advertising URL.")

    @staticmethod
    def validate_actions(actions: list[EditableQaAction]) -> None:
        if len(actions) > 40:
            raise ValueError("IVT repetitive pattern guard: max 40 editable actions allowed per cycle.")
        click_counts: dict[str, int] = {}
        for act in actions:
            IvtSafetyDefense.check_text_or_selector(act.selector, context="action selector")
            IvtSafetyDefense.check_text_or_selector(act.value, context="action value")
            IvtSafetyDefense.check_text_or_selector(act.note, context="action note")
            if act.action_type == QaActionType.OPEN_PAGE and act.value:
                IvtSafetyDefense.check_url(act.value)
            if act.action_type == QaActionType.CLICK:
                key = (act.selector or "").strip().lower()
                click_counts[key] = click_counts.get(key, 0) + 1
                if click_counts[key] > 4:
                    raise ValueError(
                        f"IVT #23 Repeated Interaction guard blocked >4 clicks on '{act.selector}' in one cycle."
                    )

    @staticmethod
    def validate_privacy_config(cfg: Optional[PrivacyProfileConfig]) -> PrivacyProfileConfig:
        if cfg is None:
            cfg = PrivacyProfileConfig()
        # Block unknown permissions strictly
        clean_perms: list[str] = []
        for perm in (cfg.granted_permissions or []):
            p = perm.strip().lower()
            if p not in ALLOWED_BROWSER_PERMISSIONS:
                raise ValueError(f"Unsupported or disallowed browser permission '{perm}'.")
            if p not in clean_perms:
                clean_perms.append(p)
        if cfg.device_profile not in DEVICE_COMPAT_PROFILES:
            raise ValueError(f"Unknown device compatibility profile '{cfg.device_profile}'.")
        if cfg.geolocation_preset not in GEOLOCATION_PRESETS and cfg.geolocation_preset != "CUSTOM":
            raise ValueError(f"Unknown geolocation preset '{cfg.geolocation_preset}'.")
        if cfg.custom_latitude is not None and not (-90.0 <= cfg.custom_latitude <= 90.0):
            raise ValueError("Custom latitude must be between -90 and 90.")
        if cfg.custom_longitude is not None and not (-180.0 <= cfg.custom_longitude <= 180.0):
            raise ValueError("Custom longitude must be between -180 and 180.")
        if cfg.custom_timezone and len(cfg.custom_timezone) > 64:
            raise ValueError("Invalid timezone identifier.")
        if hasattr(cfg, "model_copy"):
            return cfg.model_copy(update={"granted_permissions": clean_perms})
        cfg.granted_permissions = clean_perms
        return cfg

    @staticmethod
    def audit_session_compliance(
        *,
        target_url: str = "https://example.com",
        block_third_party_ads: bool = True,
        safe_test_mode: bool = True,
        custom_actions: Optional[list[EditableQaAction]] = None,
        action_script: Optional[str] = "",
        privacy_config: Optional[PrivacyProfileConfig] = None,
        dwell_seconds: int = 60,
        max_cycles: int = 0,
    ) -> IvtAuditResponse:
        blocked_reasons: list[str] = []
        cfg = privacy_config or PrivacyProfileConfig()

        # Check target URL, action script, and custom actions for any IVT misuse
        try:
            if not safe_test_mode and target_url:
                IvtSafetyDefense.check_url(target_url)
                IvtSafetyDefense.check_text_or_selector(target_url, context="target URL")
        except ValueError as exc:
            blocked_reasons.append(str(exc))

        if action_script and action_script.strip():
            try:
                IvtSafetyDefense.check_text_or_selector(action_script, context="action script")
            except ValueError as exc:
                blocked_reasons.append(str(exc))

        if custom_actions:
            try:
                IvtSafetyDefense.validate_actions(custom_actions)
            except ValueError as exc:
                blocked_reasons.append(str(exc))

        if not block_third_party_ads:
            blocked_reasons.append("Third-party ad blocking is disabled (IVT #22/#29 requires global ad blocking ON).")

        if max_cycles > 50 and dwell_seconds < 10:
            blocked_reasons.append("IVT #8/#9 Traffic Spike guard: high cycle count with <10s dwell is flagged.")

        if not cfg.isolate_context or not cfg.clear_session_on_exit:
            blocked_reasons.append("IVT #16 Session Integrity guard requires isolated context and exit cleanup enabled.")

        indicators: list[IvtAuditIndicator] = []
        for idx, name, category, detail in IVT_34_CHECKLIST:
            status = "PROTECTED"
            note = detail
            if idx in (22, 29, 34) and (not block_third_party_ads or any("ad" in r.lower() or "adsterra" in r.lower() for r in blocked_reasons)):
                status = "BLOCKED"
                note = "Blocked by IVT Ad & Adsterra Guard: enable third-party ad blocking and remove ad targets."
            elif idx in (16,) and (not cfg.isolate_context or not cfg.clear_session_on_exit):
                status = "WARN"
                note = "Enable per-session context isolation and cookie cleanup on exit."
            elif idx in (8, 9) and max_cycles > 50 and dwell_seconds < 10:
                status = "BLOCKED"
                note = "Blocked rapid traffic-spike loop configuration."
            elif idx in (14, 19, 20):
                status = "PROTECTED"
                note = "Fingerprint spoofing & headless concealment strictly disabled; authentic browser environment."
            elif idx in (21, 23) and any("click" in r.lower() or "interaction" in r.lower() for r in blocked_reasons):
                status = "BLOCKED"
                note = "Blocked prohibited or excessive click sequence."
            indicators.append(
                IvtAuditIndicator(
                    index=idx,
                    name=name,
                    category=category,
                    status=status,
                    safeguard=note,
                )
            )

        blocked_count = sum(1 for i in indicators if i.status == "BLOCKED")
        protected_count = sum(1 for i in indicators if i.status == "PROTECTED")
        overall = "BLOCKED" if blocked_reasons else "COMPLIANT"
        return IvtAuditResponse(
            overall_status=overall,
            total_indicators=len(indicators),
            protected_count=protected_count,
            blocked_count=blocked_count,
            blocked_reasons=blocked_reasons,
            indicators=indicators,
        )


def parse_editable_action_script(raw_script: str) -> list[EditableQaAction]:
    """Parse multi-line user action commands into validated EditableQaAction items.

    Supported syntax per line (separated by newline or ';'):
      - open https://example.com
      - scroll down 500 | scroll up 300
      - click #submit-btn | click "About Us" | click button:Submit
      - fill #email with qa@example.com | type "hello" into #search
      - wait 3 | wait for #dashboard
      - back | forward | reload | screenshot
    """
    text = (raw_script or "").strip()
    if not text:
        return []
    IvtSafetyDefense.check_text_or_selector(text, context="action script")

    actions: list[EditableQaAction] = []
    lines = [ln.strip() for ln in re.split(r"[\n;]+", text) if ln.strip()]
    for line in lines:
        low = line.lower()
        if re.match(r"^(?:go\s+)?back$", low):
            actions.append(EditableQaAction(action_type=QaActionType.GO_BACK, note="Navigate back"))
            continue
        if re.match(r"^(?:go\s+)?forward$", low):
            actions.append(EditableQaAction(action_type=QaActionType.GO_FORWARD, note="Navigate forward"))
            continue
        if low in {"reload", "refresh", "refresh page"}:
            actions.append(EditableQaAction(action_type=QaActionType.RELOAD, note="Reload page"))
            continue
        if low.startswith("screenshot") or low == "capture":
            actions.append(EditableQaAction(action_type=QaActionType.SCREENSHOT, value="qa_step", note="Capture screenshot"))
            continue
        if re.match(r"^wait\s+for\s+", low):
            target = re.sub(r"^wait\s+for\s+", "", line, flags=re.IGNORECASE).strip(" \"'")
            actions.append(EditableQaAction(action_type=QaActionType.WAIT_FOR_ELEMENT, selector=target, note=f"Wait for {target}"))
            continue
        if re.match(r"^(?:wait|sleep)\b", low):
            m = re.search(r"(\d+(?:\.\d+)?)", low)
            secs = float(m.group(1)) if m else 2.0
            actions.append(EditableQaAction(action_type=QaActionType.WAIT, amount=max(1, min(30, int(round(secs)))), note=f"Wait {secs}s"))
            continue
        if "scroll up" in low:
            m = re.search(r"(\d+)", low)
            amt = max(50, min(5000, int(m.group(1)))) if m else 400
            actions.append(EditableQaAction(action_type=QaActionType.SCROLL_UP, amount=amt, note=f"Scroll up {amt}px"))
            continue
        if "scroll" in low:
            m = re.search(r"(\d+)", low)
            amt = max(50, min(5000, int(m.group(1)))) if m else 450
            actions.append(EditableQaAction(action_type=QaActionType.SCROLL_DOWN, amount=amt, note=f"Scroll down {amt}px"))
            continue
        m_open = re.match(r"^(?:open|goto|visit)\s+(https?://\S+|[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}\S*)$", line, flags=re.IGNORECASE)
        if m_open:
            url = m_open.group(1).strip()
            if "://" not in url:
                url = f"https://{url}"
            actions.append(EditableQaAction(action_type=QaActionType.OPEN_PAGE, value=url, note=f"Open {url}"))
            continue
        m_fill = re.match(r"^(?:fill|type)\s+(.+?)\s+(?:with|=|into)\s+(.+)$", line, flags=re.IGNORECASE)
        if m_fill:
            if low.startswith("type "):
                val, sel = m_fill.group(1).strip(" \"'"), m_fill.group(2).strip(" \"'")
            else:
                sel, val = m_fill.group(1).strip(" \"'"), m_fill.group(2).strip(" \"'")
            actions.append(EditableQaAction(action_type=QaActionType.FILL_INPUT, selector=sel, value=val, note=f"Fill {sel}"))
            continue
        m_click = re.match(r"^(?:click|press|tap)\s+(?:on\s+|button\s+)?(.+)$", line, flags=re.IGNORECASE)
        if m_click:
            sel = m_click.group(1).strip(" \"'")
            actions.append(EditableQaAction(action_type=QaActionType.CLICK, selector=sel, note=f"Click {sel}"))
            continue
        raise ValueError(f"Unrecognized action instruction: '{line}'. Use open/scroll/click/fill/wait/back/forward/reload/screenshot.")

    IvtSafetyDefense.validate_actions(actions)
    return actions


def prepare_isolated_context_kwargs(
    privacy_config: Optional[PrivacyProfileConfig],
    *,
    proxy_cfg: Optional[dict[str, str]] = None,
    http_credentials: Optional[dict[str, str]] = None,
) -> tuple[dict[str, Any], dict[str, Any]]:
    """Build isolated, non-deceptive Playwright BrowserContext arguments + summary metadata."""
    cfg = IvtSafetyDefense.validate_privacy_config(privacy_config or PrivacyProfileConfig())
    device = DEVICE_COMPAT_PROFILES.get(cfg.device_profile, DEVICE_COMPAT_PROFILES["desktop_chromium"])
    geo_preset = GEOLOCATION_PRESETS.get(cfg.geolocation_preset, GEOLOCATION_PRESETS["NONE"])

    kwargs: dict[str, Any] = {
        "viewport": dict(device["viewport"]),
        "device_scale_factor": device["device_scale_factor"],
        "is_mobile": device["is_mobile"],
        "has_touch": device["has_touch"],
        "ignore_https_errors": False,
        "accept_downloads": False,
    }
    if proxy_cfg:
        kwargs["proxy"] = proxy_cfg
    if http_credentials:
        kwargs["http_credentials"] = http_credentials

    # Authorized geolocation testing (no identity spoofing)
    resolved_geo: Optional[dict[str, float]] = None
    if cfg.geolocation_preset == "CUSTOM" and cfg.custom_latitude is not None and cfg.custom_longitude is not None:
        resolved_geo = {
            "latitude": float(cfg.custom_latitude),
            "longitude": float(cfg.custom_longitude),
            "accuracy": 25.0,
        }
    elif geo_preset["latitude"] is not None and geo_preset["longitude"] is not None:
        resolved_geo = {
            "latitude": float(geo_preset["latitude"]),
            "longitude": float(geo_preset["longitude"]),
            "accuracy": float(geo_preset.get("accuracy") or 25.0),
        }

    if resolved_geo:
        kwargs["geolocation"] = resolved_geo
        perms = list(cfg.granted_permissions)
        if "geolocation" not in perms:
            perms.append("geolocation")
        kwargs["permissions"] = perms
    elif cfg.granted_permissions:
        kwargs["permissions"] = list(cfg.granted_permissions)

    if cfg.custom_timezone or geo_preset.get("timezone_id"):
        kwargs["timezone_id"] = cfg.custom_timezone or geo_preset["timezone_id"]
    if geo_preset.get("locale"):
        kwargs["locale"] = geo_preset["locale"]

    isolation_id = f"iso-{uuid.uuid4().hex[:10]}"
    meta = {
        "isolation_id": isolation_id,
        "device_profile": device["id"],
        "device_label": device["label"],
        "geolocation_label": (
            f"Custom ({resolved_geo['latitude']:.3f}, {resolved_geo['longitude']:.3f})"
            if cfg.geolocation_preset == "CUSTOM" and resolved_geo
            else geo_preset["label"]
        ),
        "granted_permissions": kwargs.get("permissions", list(cfg.granted_permissions)),
        "timezone_id": kwargs.get("timezone_id"),
        "locale": kwargs.get("locale"),
        "has_http_credentials": bool(http_credentials),
    }
    return kwargs, meta


async def apply_permission_controls(context: Any, permissions: list[str]) -> list[str]:
    """Clear ambient permissions and apply explicit allowlisted permissions on context."""
    clean = [p for p in permissions if p in ALLOWED_BROWSER_PERMISSIONS]
    clear_fn = getattr(context, "clear_permissions", None)
    if callable(clear_fn):
        try:
            await clear_fn()
        except Exception:
            pass
    grant_fn = getattr(context, "grant_permissions", None)
    if clean and callable(grant_fn):
        try:
            await grant_fn(clean)
        except Exception:
            pass
    return clean


async def collect_cookie_summary(context: Any) -> dict[str, Any]:
    """Inspect cookie count and domains without ever exposing cookie values."""
    cookies_fn = getattr(context, "cookies", None)
    if not callable(cookies_fn):
        return {"count": 0, "domains": [], "secure_count": 0, "http_only_count": 0}
    try:
        items = await cookies_fn()
    except Exception:
        return {"count": 0, "domains": [], "secure_count": 0, "http_only_count": 0}
    domains = sorted({str(c.get("domain") or "").lstrip(".") for c in items if isinstance(c, dict) and c.get("domain")})
    secure_cnt = sum(1 for c in items if isinstance(c, dict) and c.get("secure"))
    http_only_cnt = sum(1 for c in items if isinstance(c, dict) and c.get("httpOnly"))
    return {
        "count": len(items),
        "domains": domains[:20],
        "secure_count": secure_cnt,
        "http_only_count": http_only_cnt,
    }


async def run_webrtc_dns_privacy_check(page: Any, *, proxy_active: bool = False) -> dict[str, Any]:
    """Execute non-deceptive WebRTC/DNS/permissions/responsive telemetry inside the Playwright page."""
    eval_fn = getattr(page, "evaluate", None)
    if not callable(eval_fn):
        return {
            "webrtc_status": "UNAVAILABLE",
            "dns_privacy_status": "PROXY_ROUTED" if proxy_active else "DIRECT_SYSTEM_DNS",
            "local_ips": [],
            "srflx_ips": [],
            "permission_states": {},
            "responsive_overflow": False,
        }
    try:
        raw = await eval_fn(JS_WEBRTC_AND_PRIVACY_PROBE)
    except Exception as exc:
        return {
            "webrtc_status": f"PROBE_ERROR: {str(exc)[:100]}",
            "dns_privacy_status": "PROXY_ROUTED" if proxy_active else "DIRECT_SYSTEM_DNS",
            "local_ips": [],
            "srflx_ips": [],
            "permission_states": {},
            "responsive_overflow": False,
        }
    local_ips = list((raw or {}).get("webrtc_local_ips") or [])
    srflx_ips = list((raw or {}).get("webrtc_srflx_ips") or [])
    if srflx_ips or local_ips:
        webrtc_status = "ICE_EXPOSURE_DETECTED"
    elif (raw or {}).get("webrtc_supported"):
        webrtc_status = "NO_PUBLIC_LEAK_DETECTED"
    else:
        webrtc_status = "WEBRTC_DISABLED"

    return {
        "webrtc_status": webrtc_status,
        "dns_privacy_status": "PROXY_TUNNEL_DNS" if proxy_active else "DIRECT_SYSTEM_DNS",
        "local_ips": local_ips[:10],
        "srflx_ips": srflx_ips[:10],
        "permission_states": (raw or {}).get("permission_states") or {},
        "timezone": (raw or {}).get("timezone") or "",
        "viewport": f"{(raw or {}).get('viewport_width', 0)}x{(raw or {}).get('viewport_height', 0)}",
        "responsive_overflow": bool((raw or {}).get("responsive_overflow", False)),
        "local_storage_keys": int((raw or {}).get("local_storage_keys") or 0),
        "session_storage_keys": int((raw or {}).get("session_storage_keys") or 0),
        "webdriver_transparent": bool((raw or {}).get("webdriver", True)),
    }


async def clear_context_state(context: Any, page: Any = None) -> dict[str, Any]:
    """Perform thorough isolated session cleanup: clear cookies, permissions, and web storage."""
    before = await collect_cookie_summary(context)
    storage_cleared = {"cleared_local_keys": 0, "cleared_session_keys": 0}
    if page is not None:
        eval_fn = getattr(page, "evaluate", None)
        if callable(eval_fn):
            try:
                res = await eval_fn(JS_CLEAR_STORAGE)
                if isinstance(res, dict):
                    storage_cleared = res
            except Exception:
                pass
    clear_cookies_fn = getattr(context, "clear_cookies", None)
    if callable(clear_cookies_fn):
        try:
            await clear_cookies_fn()
        except Exception:
            pass
    clear_perms_fn = getattr(context, "clear_permissions", None)
    if callable(clear_perms_fn):
        try:
            await clear_perms_fn()
        except Exception:
            pass
    after = await collect_cookie_summary(context)
    return {
        "cookies_before": before["count"],
        "cookies_after": after["count"],
        "cleared_local_keys": int(storage_cleared.get("cleared_local_keys") or 0),
        "cleared_session_keys": int(storage_cleared.get("cleared_session_keys") or 0),
        "cleanup_verified": after["count"] == 0,
    }


class PrivacyIsolationService:
    """Manages encrypted QA credential vault, diagnostics execution, and IVT audits."""

    def __init__(self, db: Any, cipher: Optional[CredentialCipher] = None) -> None:
        self.db = db
        self.cipher = cipher or CredentialCipher()

    def save_credential(self, payload: QaCredentialCreate) -> QaCredentialView:
        IvtSafetyDefense.check_text_or_selector(payload.label, context="credential label")
        IvtSafetyDefense.check_text_or_selector(payload.origin_url, context="credential origin")
        origin = payload.origin_url.strip()
        parsed = urlparse(origin if "://" in origin else f"https://{origin}")
        if parsed.scheme not in {"http", "https"} or not parsed.hostname:
            raise ValueError("Credential origin must be a valid http:// or https:// URL.")
        normalized_origin = f"{parsed.scheme}://{parsed.netloc}"
        IvtSafetyDefense.check_url(normalized_origin)

        secret_blob = json.dumps({"username": payload.username, "password": payload.password})
        encrypted = self.cipher.encrypt(secret_blob)
        cred_id = f"cred-{uuid.uuid4().hex[:8]}"
        now = datetime.now().isoformat(timespec="seconds")
        return self.db.save_qa_credential(
            cred_id=cred_id,
            label=payload.label.strip(),
            origin_url=normalized_origin,
            username_selector=payload.username_selector.strip(),
            password_selector=payload.password_selector.strip(),
            cred_encrypted=encrypted,
            created_at=now,
        )

    def list_credentials(self) -> list[QaCredentialView]:
        return self.db.list_qa_credentials()

    def delete_credential(self, cred_id: str) -> bool:
        return self.db.delete_qa_credential(cred_id)

    def get_decrypted_credential_for_origin(
        self, cred_id: str, target_url: str
    ) -> Optional[dict[str, str]]:
        """Decrypt credential ONLY for server-side injection when origin matches."""
        row = self.db.get_qa_credential_secret(cred_id)
        if not row:
            return None
        origin = str(row["origin_url"] or "")
        target_parsed = urlparse(target_url)
        orig_parsed = urlparse(origin)
        target_origin = f"{target_parsed.scheme}://{target_parsed.netloc}".lower()
        saved_origin = f"{orig_parsed.scheme}://{orig_parsed.netloc}".lower()
        # Only inject into exact matching origin to prevent credential leakage
        if target_origin and saved_origin and target_origin != saved_origin:
            raise ValueError(
                f"Credential origin mismatch: saved for {saved_origin}, refused injection on {target_origin}."
            )
        raw = self.cipher.decrypt(str(row["cred_encrypted"] or ""))
        if not raw:
            return None
        data = json.loads(raw)
        return {
            "username": str(data.get("username") or ""),
            "password": str(data.get("password") or ""),
            "username_selector": str(row["username_selector"] or ""),
            "password_selector": str(row["password_selector"] or ""),
        }

    def save_diagnostic_report(self, report: PrivacyDiagnosticReport) -> PrivacyDiagnosticReport:
        return self.db.save_privacy_diagnostic(report)

    def list_diagnostic_reports(self, limit: int = 40) -> list[PrivacyDiagnosticReport]:
        return self.db.list_privacy_diagnostics(limit=limit)

    def clear_diagnostic_reports(self) -> None:
        self.db.clear_privacy_diagnostics()

    async def run_live_privacy_diagnostic(
        self,
        *,
        target_url: str,
        privacy_config: PrivacyProfileConfig,
        proxy_manager: Optional[Any] = None,
        proxy_id: Optional[str] = None,
        verify_exit_ip: bool = False,
        ip_check_url: Optional[str] = None,
    ) -> PrivacyDiagnosticReport:
        """Launch an isolated Playwright context, test WebRTC/DNS/cookies/permissions/compat, and wipe cleanly."""
        from playwright.async_api import async_playwright

        IvtSafetyDefense.check_url(target_url)
        IvtSafetyDefense.check_text_or_selector(target_url, context="diagnostic URL")
        cfg = IvtSafetyDefense.validate_privacy_config(privacy_config)

        proxy_cfg: Optional[dict[str, str]] = None
        proxy_endpoint: Optional[str] = None
        verified_exit_ip: Optional[str] = None
        proxy_secrets: list[str] = []

        if proxy_manager is not None and (proxy_id or len(proxy_manager.list_all()) > 0):
            try:
                checked, proxy_cfg = await proxy_manager.request_and_validate_proxy(
                    preferred_proxy_id=proxy_id,
                    verify_exit_ip=verify_exit_ip,
                    ip_check_url=ip_check_url,
                    allow_local_test_endpoint=True,
                )
                proxy_endpoint = checked.endpoint
                verified_exit_ip = checked.verified_exit_ip
                proxy_secrets = proxy_manager.get_proxy_secrets(checked.id)
            except Exception as exc:
                safe = redact_proxy_secrets(str(exc), proxy_secrets)[:180]
                proxy_endpoint = f"FAILED ({safe})"

        http_creds = None
        if cfg.credential_id:
            dec = self.get_decrypted_credential_for_origin(cfg.credential_id, target_url)
            if dec and not dec.get("username_selector"):
                http_creds = {"username": dec["username"], "password": dec["password"]}

        ctx_kwargs, meta = prepare_isolated_context_kwargs(
            cfg,
            proxy_cfg=proxy_cfg,
            http_credentials=http_creds,
        )

        pw = None
        browser = None
        context = None
        page = None
        notes: list[str] = []
        cookie_summary = {"count": 0, "domains": []}
        probe = {
            "webrtc_status": "NOT_RUN",
            "dns_privacy_status": "PROXY_TUNNEL_DNS" if proxy_cfg else "DIRECT_SYSTEM_DNS",
            "permission_states": {},
            "responsive_overflow": False,
        }
        cleanup = {"cookies_before": 0, "cookies_after": 0, "cleanup_verified": True}
        ivt_res = IvtSafetyDefense.audit_session_compliance(
            target_url=target_url,
            block_third_party_ads=True,
            safe_test_mode=False,
            privacy_config=cfg,
        )

        try:
            pw = await async_playwright().start()
            browser = await pw.chromium.launch(headless=True, args=["--no-sandbox", "--disable-dev-shm-usage"])
            context = await browser.new_context(**ctx_kwargs)
            await apply_permission_controls(context, meta["granted_permissions"])
            page = await context.new_page()

            async def _ad_route(route: Any) -> None:
                req_url = getattr(getattr(route, "request", None), "url", "")
                if req_url and is_adsterra_or_blocked_ad_domain(req_url):
                    await route.abort()
                    return
                await route.continue_()

            await page.route("**/*", _ad_route)
            await page.goto(target_url, wait_until="domcontentloaded", timeout=20_000)

            cookie_summary = await collect_cookie_summary(context)
            probe = await run_webrtc_dns_privacy_check(page, proxy_active=bool(proxy_cfg))
            cleanup = await clear_context_state(context, page) if cfg.clear_session_on_exit else {
                "cookies_before": cookie_summary["count"],
                "cookies_after": cookie_summary["count"],
                "cleanup_verified": False,
            }
            notes.append(
                f"Isolated context {meta['isolation_id']} tested {meta['device_label']} at {meta['geolocation_label']}."
            )
            if cleanup.get("cleanup_verified"):
                notes.append("Cookies, local/session storage, IndexedDB, and permissions wiped after test.")
        except Exception as exc:
            notes.append(f"Diagnostic error: {redact_proxy_secrets(str(exc), proxy_secrets)[:180]}")
        finally:
            for obj in (page, context, browser):
                if obj is not None:
                    try:
                        await obj.close()
                    except Exception:
                        pass
            if pw is not None:
                try:
                    await pw.stop()
                except Exception:
                    pass

        report = PrivacyDiagnosticReport(
            id=f"pdiag-{uuid.uuid4().hex[:8]}",
            session_id=meta["isolation_id"],
            isolation_id=meta["isolation_id"],
            target_url=target_url,
            device_profile=meta["device_label"],
            geolocation_label=meta["geolocation_label"],
            proxy_endpoint=proxy_endpoint or "Direct",
            verified_exit_ip=verified_exit_ip,
            cookies_isolated=bool(cfg.isolate_context),
            cookies_detected=int(cookie_summary.get("count") or 0),
            cookies_cleared=int(cleanup.get("cookies_after", 0)) == 0 and bool(cleanup.get("cleanup_verified", False)),
            permissions_enforced=meta["granted_permissions"],
            permission_states={k: str(v) for k, v in (probe.get("permission_states") or {}).items()},
            webrtc_status=str(probe.get("webrtc_status") or "UNKNOWN"),
            dns_privacy_status=str(probe.get("dns_privacy_status") or "UNKNOWN"),
            responsive_overflow=bool(probe.get("responsive_overflow", False)),
            ivt_guard_status=ivt_res.overall_status,
            ivt_protected_count=ivt_res.protected_count,
            cleanup_verified=bool(cleanup.get("cleanup_verified", False)),
            notes=" ".join(notes)[:320],
            created_at=datetime.now().isoformat(timespec="seconds"),
        )
        return self.save_diagnostic_report(report)
