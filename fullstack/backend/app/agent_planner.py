import re
from dataclasses import dataclass, field
from typing import Any, Optional


DESTRUCTIVE_TOOLS = {
    "clear_all_proxies",
    "clear_proxy_health_logs",
    "clear_agent_history",
    "clear_lambdatest_reports",
    "clear_lab_test_ledger",
    "clear_ai_memory",
}

SENSITIVE_ACTION_KEYWORDS = (
    "checkout",
    "pay now",
    "place order",
    "complete purchase",
    "buy now",
    "confirm payment",
    "delete account",
)

RECOVERABLE_TOOL_CATEGORIES = {"TIMEOUT", "NETWORK", "TRANSIENT", "PROXY_FAILURE", "DEVICE_UNAVAILABLE"}


def redact_ai_secrets(text: str, extra_secrets: Optional[list[str]] = None) -> str:
    """Scrub Gemini API keys, LambdaTest credentials, and proxy passwords from output."""
    if not text:
        return text
    cleaned = text
    for sec in extra_secrets or []:
        if sec and len(sec) >= 4:
            cleaned = cleaned.replace(sec, "***")
    cleaned = re.sub(r"AIza[0-9A-Za-z\-_]{16,}", "AIza***REDACTED***", cleaned)
    cleaned = re.sub(r"(?i)(key=|api_key=|authorization:\s*bearer\s+)[^\s&\"']+", r"\1***", cleaned)
    cleaned = re.sub(r"([a-zA-Z0-9+._-]+://)([^:@/\s]+):([^@/\s]+)@", r"\1***:***@", cleaned)
    return cleaned


def extract_first_url(text: str) -> Optional[str]:
    match = re.search(r"https?://[^\s\"'<>]+", text, flags=re.IGNORECASE)
    if match:
        return match.group(0).rstrip(".,;)")
    domain_match = re.search(
        r"\b([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+(?:/[^\s\"'<>]*)?)\b",
        text,
        flags=re.IGNORECASE,
    )
    if domain_match:
        cand = domain_match.group(1)
        if not cand.replace(".", "").isdigit():
            return f"https://{cand}"
    return None


@dataclass
class PlannedStep:
    step_index: int
    tool_name: str
    args: dict[str, Any] = field(default_factory=dict)
    rationale: str = ""
    requires_confirmation: bool = False
    status: str = "PENDING"
    result_summary: str = ""
    error_message: Optional[str] = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "step_index": self.step_index,
            "tool_name": self.tool_name,
            "args": self.args,
            "rationale": self.rationale,
            "requires_confirmation": self.requires_confirmation,
            "status": self.status,
            "result_summary": self.result_summary,
            "error_message": self.error_message,
        }


@dataclass
class ExecutionPlan:
    normalized_intent: str
    steps: list[PlannedStep]
    planner_mode: str = "rule_fallback"
    assistant_note: str = ""
    is_observe_act_workflow: bool = False

    def to_dicts(self) -> list[dict[str, Any]]:
        return [s.to_dict() for s in self.steps]


@dataclass
class AiErrorClassification:
    category: str
    recoverable: bool
    explanation: str
    suggested_fix: str


def is_destructive_tool(tool_name: str, args: Optional[dict[str, Any]] = None) -> tuple[bool, str]:
    if tool_name in DESTRUCTIVE_TOOLS:
        return True, f"Tool '{tool_name}' permanently clears stored records and requires explicit confirmation."
    if tool_name in ("click", "double_click") and args:
        sel = str(args.get("selector") or "").lower()
        if any(tok in sel for tok in SENSITIVE_ACTION_KEYWORDS):
            return True, f"Clicking '{args.get('selector')}' may submit a purchase or irreversible action."
    return False, ""


def classify_ai_error(message: str, status_code: Optional[int] = None) -> AiErrorClassification:
    msg = (message or "").lower()
    if status_code in (401, 403) or any(k in msg for k in ("api key not valid", "invalid api key", "unauthorized", "permission_denied", "auth rejected")):
        return AiErrorClassification(
            category="AUTH",
            recoverable=False,
            explanation="Authentication or API key was rejected by the upstream service.",
            suggested_fix="Verify GEMINI_API_KEY (or LT_USERNAME/LT_ACCESS_KEY) in the backend Secrets / .env configuration.",
        )
    if status_code == 429 or any(k in msg for k in ("quota", "rate limit", "resource_exhausted", "concurrency")):
        return AiErrorClassification(
            category="QUOTA",
            recoverable=True,
            explanation="Upstream rate limit or session concurrency quota was reached.",
            suggested_fix="Pause briefly or reduce parallel sessions before retrying.",
        )
    if any(k in msg for k in ("timeout", "timed out", "deadline_exceeded")):
        return AiErrorClassification(
            category="TIMEOUT",
            recoverable=True,
            explanation="Operation timed out waiting for the network or browser response.",
            suggested_fix="Retry once or wait for dynamic content.",
        )
    if any(k in msg for k in ("policy", "prohibited", "adsterra", "third-party ad", "restricted metadata", "ssrf")):
        return AiErrorClassification(
            category="POLICY_BLOCKED",
            recoverable=False,
            explanation="Action was blocked by TabPulse QA safety guardrails (ad-click / SSRF / credential protection).",
            suggested_fix="Target an authorized QA URL or non-advertising page element.",
        )
    if status_code == 400 or any(k in msg for k in ("must be", "invalid", "not found", "configure", "required", "validation")):
        return AiErrorClassification(
            category="VALIDATION",
            recoverable=False,
            explanation="Input validation or missing element prevented the step from completing.",
            suggested_fix="Verify target URL, selector, or backend configuration.",
        )
    if any(k in msg for k in ("connect", "dns", "network", "unreachable", "502", "503", "504")):
        return AiErrorClassification(
            category="NETWORK",
            recoverable=True,
            explanation="Transient network or upstream connectivity failure occurred.",
            suggested_fix="Check connectivity and retry.",
        )
    return AiErrorClassification(
        category="UNKNOWN",
        recoverable=False,
        explanation=message[:220] or "Unexpected execution error.",
        suggested_fix="Inspect the execution log before retrying.",
    )


def build_tool_declarations() -> list[dict[str, Any]]:
    """Gemini-compatible JSON-schema function declarations including all 22 real browser tools."""
    return [
        # ---- Real Persistent Browser Tools ----
        {
            "name": "open_url",
            "description": "Open an authorized http/https URL in the persistent Playwright browser session and wait until ready. Keeps session alive across calls.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "url": {"type": "STRING", "description": "Authorized http/https URL."},
                    "wait_until": {"type": "STRING", "description": "domcontentloaded, load, or networkidle"},
                },
                "required": ["url"],
            },
        },
        {
            "name": "wait",
            "description": "Pause execution cleanly for N seconds while keeping the active browser session alive.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"seconds": {"type": "NUMBER"}},
                "required": ["seconds"],
            },
        },
        {
            "name": "wait_for_element",
            "description": "Wait until an element matching CSS selector, ID, role, label, or visible text becomes visible.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "selector": {"type": "STRING"},
                    "timeout_ms": {"type": "INTEGER"},
                },
                "required": ["selector"],
            },
        },
        {
            "name": "scroll_down",
            "description": "Scroll the active browser page downward by pixels (default 600) to trigger lazy-loaded sections.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"amount": {"type": "INTEGER"}},
            },
        },
        {
            "name": "scroll_up",
            "description": "Scroll the active browser page upward by pixels (default 600).",
            "parameters": {
                "type": "OBJECT",
                "properties": {"amount": {"type": "INTEGER"}},
            },
        },
        {
            "name": "scroll_to_element",
            "description": "Scroll a specific element (selector or accessible text) into view.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"selector": {"type": "STRING"}},
                "required": ["selector"],
            },
        },
        {
            "name": "click",
            "description": "Click a button, link, or element by CSS selector, XPath, aria-label, or visible text (e.g. 'About', 'Contact', '#submit'). Waits for navigation.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "selector": {"type": "STRING"},
                    "wait_for_nav": {"type": "BOOLEAN"},
                },
                "required": ["selector"],
            },
        },
        {
            "name": "double_click",
            "description": "Double-click an element by selector or accessible text.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"selector": {"type": "STRING"}},
                "required": ["selector"],
            },
        },
        {
            "name": "type_text",
            "description": "Focus an input field by selector/label/placeholder and type text key-by-key.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "selector": {"type": "STRING"},
                    "text": {"type": "STRING"},
                },
                "required": ["selector", "text"],
            },
        },
        {
            "name": "fill_input",
            "description": "Clear and fill a form input/textarea identified by selector, label, or placeholder.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "selector": {"type": "STRING"},
                    "text": {"type": "STRING"},
                },
                "required": ["selector", "text"],
            },
        },
        {
            "name": "press_key",
            "description": "Press a keyboard key in the active browser page (e.g., 'Enter', 'Tab', 'Escape').",
            "parameters": {
                "type": "OBJECT",
                "properties": {"key": {"type": "STRING"}},
                "required": ["key"],
            },
        },
        {
            "name": "go_back",
            "description": "Navigate backward in the active browser history and wait for page load.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "go_forward",
            "description": "Navigate forward in the active browser history.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "refresh_page",
            "description": "Reload the current active browser page.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "take_screenshot",
            "description": "Capture a real PNG screenshot of the active browser page.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "name": {"type": "STRING"},
                    "full_page": {"type": "BOOLEAN"},
                },
            },
        },
        {
            "name": "inspect_page",
            "description": "Inspect the live DOM: headings, sections, visible buttons, links, form inputs, JS/network errors, and text preview.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "get_current_url",
            "description": "Return the active browser page URL.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "get_page_title",
            "description": "Return the active browser page title.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "extract_page_content",
            "description": "Extract visible headings and readable body text from the active browser page.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"max_chars": {"type": "INTEGER"}},
            },
        },
        {
            "name": "find_links",
            "description": "Find all links on the active page with visible text, href, same_origin, and CSS selector hints.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "find_buttons",
            "description": "Find all buttons and interactive controls with text, aria-label, type, and CSS selector hints.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "close_browser",
            "description": "Explicitly close the persistent Playwright browser session. Only call when asked to close browser.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        # ---- System Overview & Existing TabPulse QA Modules ----
        {
            "name": "get_system_overview",
            "description": "Inspect live snapshot across QA Session Controller, Autonomous Agent, Proxy Pool, LambdaTest, QA Lab, and Browser.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "start_qa_session",
            "description": "Start the Playwright/Chromium QA Session Controller loop on a target URL or Safe Test Mode.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "target_url": {"type": "STRING"},
                    "dwell_seconds": {"type": "INTEGER"},
                    "max_cycles": {"type": "INTEGER"},
                    "safe_test_mode": {"type": "BOOLEAN"},
                    "block_third_party_ads": {"type": "BOOLEAN"},
                    "auto_select_working_proxy": {"type": "BOOLEAN"},
                    "selected_proxy_id": {"type": "STRING"},
                    "verify_exit_ip": {"type": "BOOLEAN"},
                },
            },
        },
        {
            "name": "pause_qa_session",
            "description": "Pause the active Playwright QA Session Controller.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "resume_qa_session",
            "description": "Resume a paused Playwright QA Session Controller.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "skip_qa_cycle",
            "description": "Skip remaining wait time in the current QA Session Controller cycle.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "stop_qa_session",
            "description": "Stop the Playwright QA Session Controller cleanly.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "toggle_autonomous_agent",
            "description": "Enable or disable Autonomous AI Agent Mode.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"enabled": {"type": "BOOLEAN"}},
                "required": ["enabled"],
            },
        },
        {
            "name": "start_autonomous_agent",
            "description": "Start Autonomous AI Agent QA workflow using persistent Playwright Chromium or LambdaTest cloud Android devices.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "website_url": {"type": "STRING"},
                    "loop_count": {"type": "INTEGER"},
                    "dwell_seconds": {"type": "INTEGER"},
                    "parallel_tabs": {"type": "INTEGER"},
                    "use_approved_proxies": {"type": "BOOLEAN"},
                    "selected_proxy_id": {"type": "STRING"},
                    "verify_exit_ip": {"type": "BOOLEAN"},
                    "execution_mode": {"type": "STRING", "description": "'auto', 'playwright', or 'lambdatest'"},
                    "keep_browser_alive": {"type": "BOOLEAN"},
                },
                "required": ["website_url"],
            },
        },
        {
            "name": "test_single_device_agent",
            "description": "Run a fast single-device Autonomous Agent QA verification on an authorized website URL.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"website_url": {"type": "STRING"}},
                "required": ["website_url"],
            },
        },
        {
            "name": "pause_autonomous_agent",
            "description": "Pause the running Autonomous AI Agent and Browser Engine.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "resume_autonomous_agent",
            "description": "Resume the paused Autonomous AI Agent and Browser Engine.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "emergency_stop_all",
            "description": "Immediately stop Autonomous Agent, QA Session Controller, LambdaTest sessions, and close browser.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "get_agent_sessions",
            "description": "Fetch recent Autonomous Agent QA session reports, optionally filtering for failed sessions.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"limit": {"type": "INTEGER"}, "failed_only": {"type": "BOOLEAN"}},
            },
        },
        {
            "name": "get_agent_decisions_and_recoveries",
            "description": "Inspect Autonomous Agent state transitions, decisions, and error recovery history.",
            "parameters": {"type": "OBJECT", "properties": {"limit": {"type": "INTEGER"}}},
        },
        {
            "name": "clear_agent_history",
            "description": "DESTRUCTIVE: Clear stored autonomous agent history.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "list_proxies",
            "description": "List saved proxies from Proxy Manager and approved agent proxy pool.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"status": {"type": "STRING"}, "limit": {"type": "INTEGER"}},
            },
        },
        {
            "name": "check_all_proxies",
            "description": "Run health validation across all saved proxies and approved agent proxies.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "check_single_proxy",
            "description": "Validate a single proxy by proxy_id.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"proxy_id": {"type": "STRING"}},
                "required": ["proxy_id"],
            },
        },
        {
            "name": "auto_select_working_proxy",
            "description": "Automatically pick the fastest/best verified working proxy.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "strategy": {"type": "STRING"},
                    "country": {"type": "STRING"},
                    "protocol": {"type": "STRING"},
                },
            },
        },
        {
            "name": "import_bulk_proxies",
            "description": "Import authorized proxy lines into Proxy Manager.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "raw_text": {"type": "STRING"},
                    "default_protocol": {"type": "STRING"},
                    "default_country": {"type": "STRING"},
                },
                "required": ["raw_text"],
            },
        },
        {
            "name": "inspect_proxy_health_logs",
            "description": "Inspect recent proxy check logs and failures.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"limit": {"type": "INTEGER"}, "failures_only": {"type": "BOOLEAN"}},
            },
        },
        {
            "name": "clear_all_proxies",
            "description": "DESTRUCTIVE: Delete all saved proxies from the SQLite Proxy Manager.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "verify_proxy_exit_ip",
            "description": "Verify the outgoing public IP of an assigned or selected proxy using an approved HTTPS IP-check endpoint.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "proxy_id": {"type": "STRING"},
                    "ip_check_url": {"type": "STRING"},
                    "use_playwright": {"type": "BOOLEAN"},
                },
            },
        },
        {
            "name": "reassign_session_proxy",
            "description": "Controlled proxy reassignment for the active browser or QA session: validates replacement proxy before switching.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "target": {"type": "STRING", "description": "'auto', 'browser', or 'qa_session'"},
                    "proxy_id": {"type": "STRING"},
                    "strategy": {"type": "STRING"},
                    "protocol": {"type": "STRING"},
                    "country": {"type": "STRING"},
                    "verify_exit_ip": {"type": "BOOLEAN"},
                },
            },
        },
        {
            "name": "test_lambdatest_connection",
            "description": "Run a real API connection and quota check against LambdaTest.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "list_lambdatest_devices",
            "description": "Refresh/list real cloud Android devices from LambdaTest.",
            "parameters": {"type": "OBJECT", "properties": {"refresh": {"type": "BOOLEAN"}}},
        },
        {
            "name": "start_lambdatest_session",
            "description": "Start a LambdaTest real-device QA session on an authorized URL.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "target_url": {"type": "STRING"},
                    "dwell_seconds": {"type": "INTEGER"},
                    "max_cycles": {"type": "INTEGER"},
                },
                "required": ["target_url"],
            },
        },
        {
            "name": "control_lambdatest_session",
            "description": "Pause, resume, or stop active LambdaTest sessions.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"action": {"type": "STRING"}},
                "required": ["action"],
            },
        },
        {
            "name": "get_lambdatest_reports",
            "description": "Retrieve recent LambdaTest real-device execution reports.",
            "parameters": {"type": "OBJECT", "properties": {"limit": {"type": "INTEGER"}}},
        },
        {
            "name": "clear_lambdatest_reports",
            "description": "DESTRUCTIVE: Delete stored LambdaTest execution reports.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "run_qa_lab_staging",
            "description": "Run the Staging Ad QA & Bot Detection Evaluation Lab check.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"device_profile": {"type": "STRING"}, "run_bot_eval": {"type": "BOOLEAN"}},
            },
        },
        {
            "name": "get_qa_lab_summary",
            "description": "Inspect Staging QA Lab summary and test events.",
            "parameters": {"type": "OBJECT", "properties": {"include_csv_preview": {"type": "BOOLEAN"}}},
        },
        {
            "name": "inspect_website_links_and_forms",
            "description": "Audit internal links, forms, and layout sections on an authorized QA website URL.",
            "parameters": {
                "type": "OBJECT",
                "properties": {"url": {"type": "STRING"}, "check_links": {"type": "BOOLEAN"}},
                "required": ["url"],
            },
        },
        {
            "name": "analyze_errors_and_recover",
            "description": "Inspect failed sessions, agent recoveries, and proxy failures and attempt safe recoverable fixes.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "clear_lab_test_ledger",
            "description": "DESTRUCTIVE: Clear the Staging QA Lab test ledger.",
            "parameters": {"type": "OBJECT", "properties": {}},
        },
        {
            "name": "run_privacy_diagnostics",
            "description": "Run isolated Playwright privacy & cleanup diagnostics (cookies, permissions, WebRTC/DNS, geolocation, device profile).",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "target_url": {"type": "STRING"},
                    "device_profile": {"type": "STRING"},
                    "geolocation_preset": {"type": "STRING"},
                    "verify_exit_ip": {"type": "BOOLEAN"},
                },
            },
        },
        {
            "name": "audit_ivt_compliance",
            "description": "Evaluate target configuration against all 34 Adsterra/Invalid Traffic safety guardrails.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "target_url": {"type": "STRING"},
                    "action_script": {"type": "STRING"},
                },
            },
        },
    ]


def _extract_click_target_phrase(clause: str) -> str:
    """Extract readable click/open target like 'About', 'Contact', '#btn' from natural language clause."""
    cleaned = clause.strip()
    # Strip leading verbs and trailing fluff words ('page', 'button', 'link', 'tab', 'section')
    cleaned = re.sub(
        r"^(?:and\s+|then\s+|phir\s+|or\s+)?(?:click|tap|open|press|select|visit|go\s+to|kholo)\s+(?:the\s+|on\s+|on\s+the\s+)?",
        "",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(r"\s+(?:page|button|link|tab|section|menu|item)$", "", cleaned, flags=re.IGNORECASE).strip(" \"'.,")
    return cleaned


def _parse_browser_clause_sequence(command: str, default_url: str = "") -> list[PlannedStep]:
    """Parse multi-clause interactive browser instructions into an ordered Observe-Act step sequence."""
    raw = (command or "").strip()
    detected_url = extract_first_url(raw) or default_url
    clauses = [
        c.strip()
        for c in re.split(r"\s*(?:,|;|\n|\bthen\b|\band\b|\bphir\b|\bor\b)\s*", raw, flags=re.IGNORECASE)
        if c.strip()
    ]
    steps: list[PlannedStep] = []

    def add(tool_name: str, args: Optional[dict[str, Any]] = None, rationale: str = "") -> None:
        destructive, _ = is_destructive_tool(tool_name, args)
        steps.append(
            PlannedStep(
                step_index=len(steps) + 1,
                tool_name=tool_name,
                args=args or {},
                rationale=rationale,
                requires_confirmation=destructive,
            )
        )

    opened_explicit = False
    for clause in clauses:
        low = clause.lower().strip()
        clause_url = extract_first_url(clause)

        if any(k in low for k in ("close browser", "browser band", "close session")):
            add("close_browser", {}, "Explicitly close persistent browser session.")
            continue

        if any(k in low for k in ("go back", "navigate back", "previous page", "back")):
            add("go_back", {}, "Navigate backward in active browser history.")
            continue

        if any(k in low for k in ("go forward", "forward")):
            add("go_forward", {}, "Navigate forward in active browser history.")
            continue

        if any(k in low for k in ("refresh", "reload")):
            add("refresh_page", {}, "Reload active browser page.")
            continue

        if any(k in low for k in ("screenshot", "capture")):
            add("take_screenshot", {"name": "qa_step"}, "Capture live browser screenshot.")
            continue

        if re.match(r"^(?:wait\s+for|wait_for_element)\b", low):
            target = re.sub(r"^(?:wait\s+for|wait_for_element)\s+(?:element\s+)?", "", clause, flags=re.IGNORECASE).strip(" \"'.,")
            if target:
                add("wait_for_element", {"selector": target}, f"Wait for '{target}' to become visible.")
            continue

        if re.match(r"^(?:wait|sleep)\b", low):
            m = re.search(r"(\d+(?:\.\d+)?)", low)
            secs = float(m.group(1)) if m else 1.5
            add("wait", {"seconds": min(30.0, max(0.3, secs))}, "Wait while keeping browser alive.")
            continue

        if re.match(r"^scroll\s+to\b", low):
            target = re.sub(r"^scroll\s+to\s+(?:element\s+)?", "", clause, flags=re.IGNORECASE).strip(" \"'.,")
            if target:
                add("scroll_to_element", {"selector": target}, f"Scroll to '{target}'.")
            continue

        if any(k in low for k in ("scroll down", "scroll", "neeche")) and "scroll up" not in low and "upar" not in low:
            m = re.search(r"(\d+)", low)
            amt = int(m.group(1)) if m else 600
            add("scroll_down", {"amount": amt}, "Scroll down active page.")
            continue

        if "scroll up" in low or "upar" in low:
            m = re.search(r"(\d+)", low)
            amt = int(m.group(1)) if m else 600
            add("scroll_up", {"amount": amt}, "Scroll up active page.")
            continue

        if any(k in low for k in ("current url", "get url", "get_current_url")):
            add("get_current_url", {}, "Read active browser URL.")
            continue

        if any(k in low for k in ("page title", "get title", "get_page_title")):
            add("get_page_title", {}, "Read active browser page title.")
            continue

        if any(k in low for k in ("inspect", "extract", "sections", "content", "audit", "find links", "find buttons", "report")):
            if "report" in low and steps:
                # Final report aggregates everything; inspect current page if last step wasn't inspect
                if steps[-1].tool_name not in ("inspect_page", "extract_page_content"):
                    add("extract_page_content", {"max_chars": 3000}, "Extract current page content for final report.")
            else:
                add("inspect_page", {}, "Inspect live DOM structure, links, buttons, and content.")
                if "content" in low:
                    add("extract_page_content", {"max_chars": 3500}, "Extract readable text content.")
            continue

        press_m = re.match(r"^(?:press|hit)\s+(?:key\s+)?([a-zA-Z0-9_-]+)$", low)
        if press_m:
            add("press_key", {"key": press_m.group(1).capitalize()}, f"Press key {press_m.group(1)}.")
            continue

        # Double click
        if "double click" in low or "double-click" in low:
            target = re.sub(r"^.*?double[\s-]+click\s+(?:on\s+|the\s+)?", "", clause, flags=re.IGNORECASE).strip(" \"'.,")
            if target:
                add("double_click", {"selector": target}, f"Double-click '{target}'.")
            continue

        # Type / Fill input: e.g. "type hello in #search" or "fill email with test@example.com"
        fill_m = re.search(
            r"(?:fill|type|enter)\s+['\"]?([^'\"]+?)['\"]?\s+(?:into|in|on)\s+(.+)$",
            clause,
            flags=re.IGNORECASE,
        )
        if fill_m:
            txt, target = fill_m.group(1).strip(), fill_m.group(2).strip()
            tool_name = "type_text" if low.startswith("type ") else "fill_input"
            add(tool_name, {"selector": target, "text": txt}, f"Enter text in '{target}'.")
            continue

        # Open URL
        if clause_url and any(k in low for k in ("open", "visit", "load", "kholo", "browse", "go to")):
            add("open_url", {"url": clause_url}, f"Open {clause_url} and keep session alive.")
            opened_explicit = True
            continue
        if any(k in low for k in ("open my website", "open website", "open the website", "website kholo")):
            if detected_url:
                add("open_url", {"url": detected_url}, f"Open website {detected_url} and keep session alive.")
                opened_explicit = True
            continue

        # Click or Open named page/button/link ("click the About page", "open Contact", "click #btn")
        if any(k in low for k in ("click", "tap", "press", "open ", "visit ", "go to ")):
            target = _extract_click_target_phrase(clause)
            if target and not target.lower().startswith(("http://", "https://", "my website", "website")):
                # Observe first so Observe-Act loop picks matching accessible link/button
                add("find_links", {}, f"Observe links before selecting '{target}'.")
                add("find_buttons", {}, f"Observe buttons before selecting '{target}'.")
                add("click", {"selector": target, "wait_for_nav": True}, f"Click '{target}' via accessible locator.")
                continue

    if not opened_explicit and detected_url and steps and steps[0].tool_name != "open_url":
        steps.insert(0, PlannedStep(step_index=1, tool_name="open_url", args={"url": detected_url}, rationale=f"Open {detected_url}"))
        for i, st in enumerate(steps, start=1):
            st.step_index = i

    return steps


def plan_with_rules(command: str, default_url: str = "") -> ExecutionPlan:
    """Deterministic bilingual (English + Hindi/Hinglish) planner with full multi-clause Observe-Act support."""
    raw = (command or "").strip()
    low = raw.lower()
    detected_url = extract_first_url(raw) or default_url
    steps: list[PlannedStep] = []

    def add(tool_name: str, args: Optional[dict[str, Any]] = None, rationale: str = "") -> None:
        destructive, _ = is_destructive_tool(tool_name, args)
        steps.append(
            PlannedStep(
                step_index=len(steps) + 1,
                tool_name=tool_name,
                args=args or {},
                rationale=rationale,
                requires_confirmation=destructive,
            )
        )

    # Emergency / Stop all
    if any(k in low for k in ("stop everything", "emergency stop", "sab band", "sab roko", "band kar", "stop all")):
        add("emergency_stop_all", {}, "Immediately halt QA session, autonomous agent, LambdaTest runs, and close browser.")
        return ExecutionPlan(normalized_intent="emergency_stop_all", steps=steps, planner_mode="rule_fallback")

    # Destructive clear commands
    if any(k in low for k in ("clear all prox", "delete all prox", "sab proxy delete", "proxy saaf")):
        add("clear_all_proxies", {}, "Clear all stored proxies (requires user confirmation).")
        return ExecutionPlan(normalized_intent="clear_proxies", steps=steps, planner_mode="rule_fallback")
    if any(k in low for k in ("clear history", "clear agent history", "delete history")):
        add("clear_agent_history", {}, "Clear autonomous agent execution history (requires confirmation).")
        return ExecutionPlan(normalized_intent="clear_agent_history", steps=steps, planner_mode="rule_fallback")

    # Pause / Resume
    if low.strip() in ("pause", "pause the current task", "pause task", "roko"):
        add("pause_qa_session", {}, "Pause Playwright QA session controller if active.")
        add("pause_autonomous_agent", {}, "Pause Autonomous Agent & persistent browser engine.")
        add("control_lambdatest_session", {"action": "pause"}, "Pause LambdaTest automation if active.")
        return ExecutionPlan(normalized_intent="pause_active_tasks", steps=steps, planner_mode="rule_fallback")

    if low.strip() in ("resume", "resume task", "resume the current task", "continue"):
        add("resume_qa_session", {}, "Resume Playwright QA session controller if paused.")
        add("resume_autonomous_agent", {}, "Resume Autonomous Agent & persistent browser engine.")
        add("control_lambdatest_session", {"action": "resume"}, "Resume LambdaTest automation if paused.")
        return ExecutionPlan(normalized_intent="resume_paused_tasks", steps=steps, planner_mode="rule_fallback")

    # Interactive multi-step Browser Observe-Act commands
    is_interactive_browser = any(
        k in low
        for k in (
            "scroll",
            "click ",
            "double click",
            "type ",
            "fill ",
            "go back",
            "go forward",
            "screenshot",
            "inspect",
            "extract",
            "open ",
            "kholo",
            "find links",
            "find buttons",
            "close browser",
            "refresh",
            "press ",
            "wait for",
            "current url",
            "page title",
        )
    ) and "lambdatest" not in low and "qa lab" not in low

    if is_interactive_browser:
        browser_steps = _parse_browser_clause_sequence(raw, default_url=detected_url)
        if browser_steps:
            return ExecutionPlan(
                normalized_intent="autonomous_browser_observe_act",
                steps=browser_steps,
                planner_mode="observe_act",
                is_observe_act_workflow=True,
            )

    # Explain errors & fix recoverable problems
    if any(k in low for k in ("explain", "fix", "error", "recover", "galti", "theek")):
        add("analyze_errors_and_recover", {}, "Collect recent failed sessions, proxy errors, and run recoverable fixes.")

    # Failed sessions / reports
    if any(k in low for k in ("failed session", "last failed", "failed report", "fail hua", "history")):
        add("get_agent_sessions", {"limit": 20, "failed_only": "fail" in low}, "Fetch recent autonomous agent sessions.")
        add("get_agent_decisions_and_recoveries", {"limit": 25}, "Fetch decision transitions and recovery history.")

    # Proxy commands
    if any(k in low for k in ("verify ip", "verify exit ip", "check public ip", "outgoing ip", "exit ip", "ip check")):
        add("verify_proxy_exit_ip", {}, "Verify outgoing public IP through an approved HTTPS IP-check endpoint.")
    elif any(k in low for k in ("reassign proxy", "switch proxy", "change proxy", "proxy badlo", "proxy change")):
        add("reassign_session_proxy", {"verify_exit_ip": True}, "Validate and switch session proxy under controlled testing.")
    elif any(k in low for k in ("check all prox", "saved prox", "proxy check", "sabhi proxy", "proxies check")):
        add("check_all_proxies", {}, "Run live health check across saved & approved proxies.")
        add("list_proxies", {"status": "ALL", "limit": 50}, "Return updated proxy list and health counts.")
    elif any(k in low for k in ("pick a proxy", "best proxy", "select proxy", "working proxy", "proxy select", "proxy chuno")):
        add("auto_select_working_proxy", {"strategy": "BEST_QUALITY"}, "Select best working proxy.")
    elif any(k in low for k in ("list prox", "show prox", "proxy dikhao", "proxy status")):
        add("list_proxies", {"status": "ALL", "limit": 50}, "List saved proxies and health summary.")

    # LambdaTest & devices
    if any(k in low for k in ("available device", "test my website on", "lambdatest", "cloud device", "real device")):
        add("test_lambdatest_connection", {}, "Verify LambdaTest API credentials and concurrency quota.")
        add("list_lambdatest_devices", {"refresh": True}, "Refresh available real cloud Android devices.")
        if detected_url and any(k in low for k in ("test", "run", "chalao", "start")):
            add(
                "start_autonomous_agent",
                {"website_url": detected_url, "loop_count": 2, "use_approved_proxies": True},
                "Start real-device QA across available devices.",
            )

    # Links and forms audit
    if any(k in low for k in ("link", "form", "broken")) and not steps:
        if detected_url:
            add("inspect_website_links_and_forms", {"url": detected_url, "check_links": True}, "Inspect links, forms, and layout.")
        else:
            add("get_system_overview", {}, "Check current active URL and QA status.")

    # QA Lab
    if any(k in low for k in ("qa lab", "staging", "bot eval", "bot-eval", "lab chalao")):
        add("run_qa_lab_staging", {"device_profile": "android", "run_bot_eval": True}, "Execute Staging QA Lab check & bot eval.")
        add("get_qa_lab_summary", {"include_csv_preview": False}, "Retrieve updated Staging QA Lab report.")

    # Privacy diagnostics & 34-point IVT safety audit
    if any(k in low for k in ("privacy", "webrtc", "cookie", "isolation", "cleanup check")):
        add(
            "run_privacy_diagnostics",
            {"target_url": detected_url or "https://example.com"},
            "Run isolated context privacy, cookie cleanup, permission & WebRTC/DNS diagnostics.",
        )
    if any(k in low for k in ("ivt", "34 ", "traffic quality", "adsterra")):
        add(
            "audit_ivt_compliance",
            {"target_url": detected_url or "https://example.com", "action_script": raw},
            "Audit command against 34-point IVT safety & policy guardrails.",
        )

    # Start QA agent / QA session
    if any(k in low for k in ("start my qa", "start qa", "start agent", "agent chalu", "agent start", "qa start")) and not steps:
        if detected_url:
            add("toggle_autonomous_agent", {"enabled": True}, "Ensure Autonomous Agent Mode is enabled.")
            add("start_autonomous_agent", {"website_url": detected_url, "loop_count": 2}, "Start Autonomous Agent QA workflow.")
        else:
            add("start_qa_session", {"safe_test_mode": True, "dwell_seconds": 30, "max_cycles": 2}, "Start Playwright QA loop in Safe Test Mode.")

    if not steps:
        add("get_system_overview", {}, "Inspect overall TabPulse QA status across all modules.")

    return ExecutionPlan(
        normalized_intent=steps[0].tool_name if len(steps) == 1 else "multi_step_qa_workflow",
        steps=steps,
        planner_mode="rule_fallback",
    )
