import sys
import tempfile
import types
import unittest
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
                        else:
                            default = getattr(type(self), k, None)
                            val = default() if callable(default) and not isinstance(default, type) else default
                        setattr(self, k, val)

                def model_dump(self):
                    return dict(self.__dict__)

            pyd.BaseModel = BaseModel
            pyd.Field = lambda default=None, **_kwargs: default
            sys.modules["pydantic"] = pyd
    if "httpx" not in sys.modules:
        try:
            import httpx  # noqa: F401
        except ImportError:
            hx = types.ModuleType("httpx")
            hx.AsyncClient = object
            sys.modules["httpx"] = hx
    if "playwright" not in sys.modules:
        try:
            import playwright  # noqa: F401
        except ImportError:
            pw_pkg = types.ModuleType("playwright")
            pw_async = types.ModuleType("playwright.async_api")
            pw_async.Browser = object
            pw_async.Playwright = object
            pw_async.Route = object
            pw_async.async_playwright = lambda: None
            sys.modules["playwright"] = pw_pkg
            sys.modules["playwright.async_api"] = pw_async


_ensure_optional_stubs()

from app.ad_testing_service import (  # noqa: E402
    AdTestReport,
    AdTestingService,
    DetectedAdItem,
    _is_safe_http_url,
    render_ad_sandbox_html,
)
from app.lab_service import is_third_party_ad_domain  # noqa: E402

try:
    from fastapi.testclient import TestClient
    from app.main import app

    HAS_FASTAPI = True
except ImportError:
    TestClient = None  # type: ignore[assignment]
    app = None  # type: ignore[assignment]
    HAS_FASTAPI = False


class AdTestingUnitTests(unittest.TestCase):
    def test_sandbox_html_has_three_slots_and_safe_markers(self):
        html = render_ad_sandbox_html()
        self.assertIn('data-mock-ad="true"', html)
        self.assertIn("header-banner-01", html)
        self.assertIn("promo-card-02", html)
        self.assertIn("broken-link-03", html)

    def test_url_safety_and_ad_network_detection(self):
        self.assertTrue(_is_safe_http_url("https://example.com/ads"))
        self.assertTrue(_is_safe_http_url("http://127.0.0.1:8000/ad-testing/sandbox"))
        self.assertFalse(_is_safe_http_url("file:///etc/passwd"))
        self.assertFalse(_is_safe_http_url("javascript:alert(1)"))
        self.assertTrue(is_third_party_ad_domain("https://googleads.g.doubleclick.net/pagead/aclk"))
        self.assertFalse(is_third_party_ad_domain("http://127.0.0.1:8000/ad-testing/destination"))

    def test_history_endpoint_and_sandbox_routes(self):
        if not HAS_FASTAPI:
            self.skipTest("fastapi not installed in minimal container Python")
        client = TestClient(app)
        sandbox = client.get("/ad-testing/sandbox")
        self.assertEqual(sandbox.status_code, 200)
        self.assertIn("TabPulse Authorized Ad QA Sandbox", sandbox.text)

        dest = client.get("/ad-testing/destination?slot=header-banner-01")
        self.assertEqual(dest.status_code, 200)
        self.assertIn("Destination URL Verified", dest.text)

        hist = client.get("/api/ad-testing/history")
        self.assertEqual(hist.status_code, 200)
        self.assertIn("reports", hist.json())

        bad_scan = client.post(
            "/api/ad-testing/scan",
            json={"url": "https://example.com", "viewport": "desktop", "authorized_owner": False},
        )
        self.assertEqual(bad_scan.status_code, 400)

    def test_service_history_persistence_roundtrip(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = Path(tmp) / "adqa.db"
            svc = AdTestingService(db_path=str(db_path))
            self.assertEqual(svc.list_history(), [])
            report = AdTestReport(
                run_id="run-test-1",
                url="http://127.0.0.1:8000/ad-testing/sandbox",
                viewport="desktop",
                mode="TEST_ADS",
                page_title="Sandbox",
                total_detected=1,
                passed_count=1,
                failed_count=0,
                pending_count=0,
                ai_summary="All good",
                created_at="2026-12-29T00:00:00Z",
                items=[
                    DetectedAdItem(
                        id="ad-1",
                        slot_id="header-banner-01",
                        title="Header Banner",
                        destination_url="http://127.0.0.1:8000/ad-testing/destination",
                        clickable_selector="#header-banner-01 a",
                        status="PASSED",
                        http_status=200,
                        safety_mode="SANDBOX_CLICK_VERIFIED",
                    )
                ],
            )
            svc._save_report(report)
            listed = svc.list_history(limit=10)
            self.assertEqual(len(listed), 1)
            self.assertEqual(listed[0].run_id, "run-test-1")
            self.assertEqual(listed[0].items[0].slot_id, "header-banner-01")
            svc.clear_history()
            self.assertEqual(svc.list_history(), [])


if __name__ == "__main__":
    unittest.main()
