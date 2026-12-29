import asyncio
import sys
import tempfile
import threading
import types
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BACKEND_DIR = Path(__file__).resolve().parent.parent
APP_DIR = BACKEND_DIR / "app"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))


def _ensure_optional_stubs() -> None:
    if "app" not in sys.modules:
        pkg = types.ModuleType("app")
        pkg.__path__ = [str(APP_DIR)]
        sys.modules["app"] = pkg

    if "pydantic" not in sys.modules:
        try:
            import pydantic  # noqa: F401
        except ImportError:
            pyd = types.ModuleType("pydantic")

            class BaseModel:
                def __init__(self, **kwargs):
                    annotations = {}
                    for cls in reversed(type(self).__mro__):
                        annotations.update(getattr(cls, "__annotations__", {}))
                    for k in annotations:
                        if k in kwargs:
                            val = kwargs[k]
                        elif hasattr(type(self), k):
                            val = getattr(type(self), k)
                            if isinstance(val, (list, dict, set)):
                                val = val.copy()
                        else:
                            val = None
                        setattr(self, k, val)
                    for k, v in kwargs.items():
                        setattr(self, k, v)

                def model_dump(self):
                    return dict(self.__dict__)

            def Field(default=..., **_kwargs):
                return None if default is ... else default

            pyd.BaseModel = BaseModel
            pyd.Field = Field
            sys.modules["pydantic"] = pyd

    if "httpx" not in sys.modules:
        try:
            import httpx  # noqa: F401
        except ImportError:
            hx = types.ModuleType("httpx")
            hx.AsyncClient = object
            sys.modules["httpx"] = hx

    if "cryptography" not in sys.modules:
        try:
            import cryptography.fernet  # noqa: F401
        except ImportError:
            crypto = types.ModuleType("cryptography")
            fernet_mod = types.ModuleType("cryptography.fernet")

            class _Fernet:
                def __init__(self, key):
                    self.key = key

                @staticmethod
                def generate_key():
                    return b"test-ephemeral-key-32-bytes-0000"

                def encrypt(self, data: bytes) -> bytes:
                    return data

                def decrypt(self, token: bytes) -> bytes:
                    return token

            class InvalidToken(Exception):
                pass

            fernet_mod.Fernet = _Fernet
            fernet_mod.InvalidToken = InvalidToken
            crypto.fernet = fernet_mod
            sys.modules["cryptography"] = crypto
            sys.modules["cryptography.fernet"] = fernet_mod


    if "playwright.async_api" not in sys.modules:
        try:
            import playwright.async_api  # noqa: F401
        except ImportError:
            pw_root = types.ModuleType("playwright")
            pw_async = types.ModuleType("playwright.async_api")

            class Dummy:
                pass

            pw_async.Browser = Dummy
            pw_async.BrowserContext = Dummy
            pw_async.Page = Dummy
            pw_async.Playwright = Dummy
            pw_async.Route = Dummy

            async def _not_installed():
                raise RuntimeError("playwright package not installed")

            pw_async.async_playwright = _not_installed
            pw_root.async_playwright = pw_async
            sys.modules["playwright"] = pw_root
            sys.modules["playwright.async_api"] = pw_async

    if "app.automation" not in sys.modules:
        try:
            import app.automation  # noqa: F401
        except ImportError:
            from urllib.parse import urlparse

            m = types.ModuleType("app.automation")
            m.BLOCKED_AD_DOMAINS = ("doubleclick.net", "googlesyndication.com", "adsterra")
            m._is_blocked_ad_url = lambda url: any(
                d in (urlparse(url).hostname or "").lower() for d in ("doubleclick.net", "googlesyndication.com", "adsterra")
            )

            def _validate_target_url(raw: str) -> str:
                c = raw.strip()
                if "://" not in c:
                    c = f"https://{c}"
                p = urlparse(c)
                if p.scheme not in {"http", "https"} or not p.hostname:
                    raise ValueError("Invalid URL")
                if p.hostname.lower() in {"169.254.169.254", "metadata.google.internal"}:
                    raise ValueError("Restricted metadata address blocked.")
                return c

            m._validate_target_url = _validate_target_url
            m.QaAutomationController = object
            sys.modules["app.automation"] = m

    if "app.proxy_manager" not in sys.modules:
        try:
            import app.proxy_manager  # noqa: F401
        except ImportError:
            pm = types.ModuleType("app.proxy_manager")
            pm.ProxyManager = object
            pm.is_private_or_restricted_host = lambda host: host in {"169.254.169.254", "metadata.google.internal"}
            sys.modules["app.proxy_manager"] = pm


_ensure_optional_stubs()

if getattr(sys.modules.get("app.autonomous_agent"), "__file__", None) is None:
    sys.modules.pop("app.autonomous_agent", None)

from app.agent_proxy_health import redact_proxy_secrets  # noqa: E402
from app.autonomous_agent import (  # noqa: E402
    AgentStartRequest,
    AgentState,
    AutonomousAgentService,
    ErrorCategory,
    build_agent_android_capabilities,
    classify_error,
    decide_recovery_action,
    filter_free_eligible_android_devices,
)
from app.browser_session import PersistentBrowserEngine  # noqa: E402
from tests.test_browser_interaction import _live_http_driver_factory  # noqa: E402


class _AgentTestHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        return

    def do_HEAD(self):
        self.send_response(200 if self.path in ("/", "/about", "/contact") else 404)
        self.end_headers()

    def do_GET(self):
        if self.path == "/about":
            body = """<!DOCTYPE html><html><head><title>About QA</title></head><body>
            <header><nav><a href="/">Home</a> <a href="/contact">Contact</a></nav></header>
            <main><section><h1>About Autonomous QA</h1></section></main></body></html>"""
        elif self.path == "/contact":
            body = """<!DOCTYPE html><html><head><title>Contact QA</title></head><body>
            <main><section><form><input name="email" placeholder="Email"><button id="send">Send</button></form></section></main></body></html>"""
        else:
            body = """<!DOCTYPE html><html><head><title>Home QA</title></head><body>
            <header><nav><a href="/">Home</a> <a href="/about">About</a> <a href="/contact">Contact</a></nav></header>
            <main>
              <section id="s1"><h1>Autonomous Agent Target</h1><button id="cta">Run Check</button></section>
              <section id="s2"><form><input id="q" name="q" placeholder="Search"></form></section>
            </main></body></html>"""
        enc = body.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(enc)))
        self.end_headers()
        self.wfile.write(enc)


class AutonomousAgentTests(unittest.TestCase):
    def test_state_machine_contains_all_required_states(self) -> None:
        expected = {
            "IDLE",
            "VALIDATING",
            "SELECTING_DEVICE",
            "CHECKING_CONNECTION",
            "STARTING_BROWSER",
            "LOADING_WEBSITE",
            "INSPECTING_PAGE",
            "RECOVERING_ERROR",
            "ENDING_SESSION",
            "SELECTING_NEXT_DEVICE",
            "COMPLETED",
            "FAILED",
        }
        self.assertEqual({s.value for s in AgentState}, expected)

    def test_filter_excludes_paid_and_busy_devices(self) -> None:
        payload = {
            "android": [
                {"deviceName": "Pixel 7", "os_version": ["13"], "isAvailable": True, "plan": "free"},
                {"deviceName": "Galaxy Paid", "os_version": ["14"], "isPaid": True},
                {"deviceName": "Enterprise Pro", "os_version": ["14"], "plan": "enterprise"},
                {"deviceName": "Busy Phone", "os_version": ["12"], "status": "busy"},
                {"deviceName": "Pixel 8", "os_version": ["14"], "isAvailable": True},
            ]
        }
        eligible = filter_free_eligible_android_devices(payload, preferred_os_version="14")
        names = [d["deviceName"] for d in eligible]
        self.assertEqual(names, ["Pixel 8", "Pixel 7"])

    def test_capabilities_disable_screenshots_and_video(self) -> None:
        caps = build_agent_android_capabilities("Pixel 7", "13", "QA Tab #1")
        lt_opts = caps["capabilities"]["alwaysMatch"]["lt:options"]
        self.assertFalse(lt_opts["visual"])
        self.assertFalse(lt_opts["video"])
        self.assertFalse(lt_opts["network"])
        self.assertTrue(lt_opts["isRealMobile"])

    def test_error_classification_and_bounded_recovery(self) -> None:
        self.assertEqual(classify_error("HTTP 401 unauthorized", 401), ErrorCategory.AUTH_ERROR)
        self.assertEqual(classify_error("Quota exceeded", 429), ErrorCategory.QUOTA_EXCEEDED)
        self.assertEqual(classify_error("407 Proxy Auth Required", 407), ErrorCategory.PROXY_AUTH_EXPIRED)
        self.assertEqual(classify_error("Device busy right now"), ErrorCategory.DEVICE_UNAVAILABLE)
        self.assertEqual(classify_error("Connection timed out"), ErrorCategory.TIMEOUT)

        # Auth and quota errors must NOT retry
        self.assertEqual(decide_recovery_action(ErrorCategory.AUTH_ERROR, 0, 3), (False, "abort_credentials_rejected"))
        self.assertEqual(decide_recovery_action(ErrorCategory.QUOTA_EXCEEDED, 0, 3), (False, "stop_respect_quota"))
        # Device unavailable switches device within retry cap
        self.assertEqual(decide_recovery_action(ErrorCategory.DEVICE_UNAVAILABLE, 0, 2), (True, "switch_eligible_device"))
        # Retry limit stops cleanly
        self.assertEqual(decide_recovery_action(ErrorCategory.TIMEOUT, 2, 2), (False, "stop_retry_limit_reached"))

    def test_redact_proxy_secrets(self) -> None:
        raw = "Proxy http://alice:supersecret@203.0.113.10:8080 failed Proxy-Authorization: Basic abc123=="
        masked = redact_proxy_secrets(raw, ["supersecret"])
        self.assertNotIn("supersecret", masked)
        self.assertNotIn("abc123==", masked)
        self.assertIn("[REDACTED]", masked)


class AutonomousAgentPlaywrightIntegrationTests(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _AgentTestHandler)
        cls.base_url = f"http://127.0.0.1:{cls.server.server_address[1]}"
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()

    async def test_autonomous_agent_uses_persistent_playwright_and_keeps_session_alive(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            browser = PersistentBrowserEngine(headless=True, driver_factory=_live_http_driver_factory)
            agent = AutonomousAgentService(
                db_path=str(Path(tmp) / "agent.db"),
                browser_engine=browser,
            )

            # Lambdatest explicit mode still requires credentials
            with self.assertRaises(ValueError):
                await agent.start(
                    AgentStartRequest(
                        website_url=f"{self.base_url}/",
                        execution_mode="lambdatest",
                    )
                )

            # Auto mode automatically executes with PersistentBrowserEngine (Playwright Chromium)
            await agent.start(
                AgentStartRequest(
                    website_url=f"{self.base_url}/",
                    loop_count=1,
                    dwell_seconds=3,
                    execution_mode="auto",
                    keep_browser_alive=True,
                )
            )
            assert agent._task is not None
            await agent._task

            snap = agent.snapshot()
            self.assertEqual(snap.state, AgentState.COMPLETED)
            self.assertEqual(snap.execution_mode, "playwright")
            self.assertTrue(snap.browser_alive)
            self.assertEqual(snap.completed_loops, 1)

            sessions = agent.list_sessions(limit=5)
            self.assertEqual(len(sessions), 1)
            rep = sessions[0]
            self.assertEqual(rep.status, "passed")
            self.assertGreaterEqual(rep.sections_inspected, 2)
            self.assertEqual(rep.forms_found, 1)
            self.assertGreaterEqual(rep.buttons_found, 1)
            self.assertGreaterEqual(rep.internal_links_checked, 2)
            self.assertEqual(rep.broken_links_found, 0)
            self.assertGreaterEqual(rep.tabs_tested, 2)

            # Same persistent browser session remains alive for follow-up actions
            sid = browser.session_id
            self.assertIsNotNone(sid)
            scroll_res = await browser.scroll_down(300)
            self.assertTrue(scroll_res["ok"])
            self.assertEqual(browser.session_id, sid)

            # Emergency stop releases persistent Playwright browser cleanly
            await agent.emergency_stop()
            self.assertFalse(browser.is_alive)


if __name__ == "__main__":
    unittest.main()
