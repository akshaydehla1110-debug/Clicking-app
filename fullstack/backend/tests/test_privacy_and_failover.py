import asyncio
import json
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

# Ensure test runs cleanly even if optional pydantic/playwright/httpx packages aren't installed
try:
    import playwright  # noqa: F401
except ModuleNotFoundError:  # pragma: no cover
    import types

    pw_pkg = types.ModuleType("playwright")
    pw_async = types.ModuleType("playwright.async_api")
    pw_async.Browser = object
    pw_async.Playwright = object
    pw_async.Route = object
    pw_async.async_playwright = lambda: None
    sys.modules["playwright"] = pw_pkg
    sys.modules["playwright.async_api"] = pw_async

import importlib
import app.automation as _auto_mod  # noqa: E402
if _auto_mod.QaAutomationController is object:
    _auto_mod = importlib.reload(_auto_mod)
QaAutomationController = _auto_mod.QaAutomationController

from app.agent_planner import plan_with_rules  # noqa: E402
from app.browser_session import PersistentBrowserEngine  # noqa: E402
from app.database import ProxyDatabase  # noqa: E402
from app.models import (  # noqa: E402
    AddProxyRequest,
    EditableQaAction,
    PrivacyProfileConfig,
    QaActionType,
    QaCredentialCreate,
    StartSessionRequest,
)
from app.privacy_isolation import (  # noqa: E402
    IVT_34_CHECKLIST,
    IvtSafetyDefense,
    PrivacyIsolationService,
    clear_context_state,
    parse_editable_action_script,
    prepare_isolated_context_kwargs,
    run_webrtc_dns_privacy_check,
)
from app.proxy_manager import ProxyManager  # noqa: E402
from tests.test_proxy_browser_integration import (  # noqa: E402
    _AuthHttpProxyServer,
    _FakePlaywright,
    _FakePlaywrightBrowser,
)


class _DummyPageWithPrivacy:
    def __init__(self) -> None:
        self.url = "https://example.com"
        self.eval_calls = 0

    async def evaluate(self, script: str, *_args):
        self.eval_calls += 1
        if "RTCPeerConnection" in script:
            return {
                "webdriver": True,
                "cookie_enabled": True,
                "languages": ["en-US"],
                "timezone": "America/New_York",
                "local_storage_keys": 2,
                "session_storage_keys": 1,
                "webrtc_supported": True,
                "webrtc_local_ips": [],
                "webrtc_srflx_ips": [],
                "webrtc_candidate_count": 0,
                "viewport_width": 412,
                "viewport_height": 915,
                "responsive_overflow": False,
                "permission_states": {"geolocation": "granted", "notifications": "denied"},
            }
        return {"cleared_local_keys": 2, "cleared_session_keys": 1}


class _DummyContextWithCookies:
    def __init__(self) -> None:
        self._cookies = [
            {"name": "sid", "value": "secret-cookie", "domain": ".example.com", "secure": True, "httpOnly": True}
        ]
        self.cleared_perms = False

    async def cookies(self):
        return list(self._cookies)

    async def clear_cookies(self):
        self._cookies.clear()

    async def clear_permissions(self):
        self.cleared_perms = True


class PrivacyAndFailoverTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = str(Path(self.tmp.name) / "privacy_failover_test.db")
        self.db = ProxyDatabase(db_path=self.db_path)
        self.manager = ProxyManager(db_path=self.db_path)
        self.privacy = PrivacyIsolationService(db=self.db)

    async def asyncTearDown(self) -> None:
        self.tmp.cleanup()

    def test_isolated_context_geolocation_device_and_permissions(self) -> None:
        cfg = PrivacyProfileConfig(
            device_profile="android_pixel7",
            geolocation_preset="US_NY",
            granted_permissions=["clipboard-read"],
            isolate_context=True,
            clear_session_on_exit=True,
        )
        ctx_kwargs, meta = prepare_isolated_context_kwargs(cfg)
        self.assertEqual(ctx_kwargs["viewport"], {"width": 412, "height": 915})
        self.assertTrue(ctx_kwargs["is_mobile"])
        self.assertEqual(ctx_kwargs["timezone_id"], "America/New_York")
        self.assertIn("geolocation", ctx_kwargs["permissions"])
        self.assertIn("clipboard-read", ctx_kwargs["permissions"])
        self.assertTrue(meta["isolation_id"].startswith("iso-"))

        # Disallowed permission fails closed
        bad_cfg = PrivacyProfileConfig(granted_permissions=["payment-handler"])
        with self.assertRaises(ValueError):
            IvtSafetyDefense.validate_privacy_config(bad_cfg)

    def test_encrypted_credential_vault_and_origin_binding(self) -> None:
        view = self.privacy.save_credential(
            QaCredentialCreate(
                label="QA Staging User",
                origin_url="https://staging.example.com/login",
                username="qa_tester_01",
                password="UltraSecretPassword#2026",
                username_selector="#email",
                password_selector="#password",
            )
        )
        dumped = json.dumps(view.model_dump())
        self.assertNotIn("qa_tester_01", dumped)
        self.assertNotIn("UltraSecretPassword#2026", dumped)

        with sqlite3.connect(self.db_path) as conn:
            row = conn.execute(
                "SELECT cred_encrypted FROM qa_credential_vault WHERE id = ?",
                (view.id,),
            ).fetchone()
            self.assertNotIn("UltraSecretPassword#2026", row[0])
            self.assertNotIn("qa_tester_01", row[0])

        # Matching origin decrypts for server-side Playwright fill
        dec = self.privacy.get_decrypted_credential_for_origin(view.id, "https://staging.example.com/dashboard")
        self.assertEqual(dec["username"], "qa_tester_01")
        self.assertEqual(dec["password"], "UltraSecretPassword#2026")

        # Mismatched origin refuses credential injection
        with self.assertRaises(ValueError):
            self.privacy.get_decrypted_credential_for_origin(view.id, "https://untrusted-site.org/login")

    async def test_webrtc_dns_probe_and_verified_session_cleanup(self) -> None:
        ctx = _DummyContextWithCookies()
        page = _DummyPageWithPrivacy()
        probe = await run_webrtc_dns_privacy_check(page, proxy_active=True)
        self.assertEqual(probe["webrtc_status"], "NO_PUBLIC_LEAK_DETECTED")
        self.assertEqual(probe["dns_privacy_status"], "PROXY_TUNNEL_DNS")
        self.assertTrue(probe["webdriver_transparent"])

        cleanup = await clear_context_state(ctx, page)
        self.assertEqual(cleanup["cookies_before"], 1)
        self.assertEqual(cleanup["cookies_after"], 0)
        self.assertEqual(cleanup["cleared_local_keys"], 2)
        self.assertTrue(cleanup["cleanup_verified"])
        self.assertTrue(ctx.cleared_perms)

    def test_34_point_ivt_checklist_and_misuse_blocking(self) -> None:
        self.assertEqual(len(IVT_34_CHECKLIST), 34)
        ok_audit = IvtSafetyDefense.audit_session_compliance(
            target_url="https://example.com",
            block_third_party_ads=True,
            safe_test_mode=False,
            action_script="scroll down 400\nclick \"More information\"\nback",
        )
        self.assertEqual(ok_audit.overall_status, "COMPLIANT")
        self.assertEqual(ok_audit.total_indicators, 34)
        self.assertEqual(ok_audit.protected_count, 34)

        # Adsterra target or click-ad / spoof-fingerprint misuse must be strictly blocked
        for bad_target, bad_script in [
            ("https://adsterra.com/banner", ""),
            ("https://example.com", "click every ad"),
            ("https://example.com", "spoof fingerprint canvas"),
            ("https://example.com", "bypass captcha"),
        ]:
            blocked = IvtSafetyDefense.audit_session_compliance(
                target_url=bad_target,
                block_third_party_ads=True,
                safe_test_mode=False,
                action_script=bad_script,
            )
            self.assertEqual(blocked.overall_status, "BLOCKED")
            self.assertGreater(len(blocked.blocked_reasons), 0)

        # Excessive identical click loops (>4) blocked by IVT #23
        spam = [EditableQaAction(action_type=QaActionType.CLICK, selector="#btn") for _ in range(5)]
        with self.assertRaises(ValueError):
            IvtSafetyDefense.validate_actions(spam)

    def test_editable_action_script_parsing_and_planner(self) -> None:
        actions = parse_editable_action_script(
            'scroll down 650\nclick "About"\nwait 2\nfill #search with playwright\nback\nscreenshot'
        )
        self.assertEqual(
            [a.action_type for a in actions],
            [
                QaActionType.SCROLL_DOWN,
                QaActionType.CLICK,
                QaActionType.WAIT,
                QaActionType.FILL_INPUT,
                QaActionType.GO_BACK,
                QaActionType.SCREENSHOT,
            ],
        )
        self.assertEqual(actions[0].amount, 650)
        self.assertEqual(actions[1].selector, "About")
        self.assertEqual(actions[3].selector, "#search")
        self.assertEqual(actions[3].value, "playwright")

        plan_priv = plan_with_rules("Run WebRTC privacy check on https://example.com")
        self.assertEqual(plan_priv.steps[0].tool_name, "run_privacy_diagnostics")

        plan_ivt = plan_with_rules("Audit 34 IVT traffic quality rules")
        self.assertEqual(plan_ivt.steps[0].tool_name, "audit_ivt_compliance")

    async def test_automatic_proxy_failover_continues_work_when_proxy_fails(self) -> None:
        srv_good_1 = _AuthHttpProxyServer("okuser", "okpass#12")
        srv_good_2 = _AuthHttpProxyServer("okuser2", "okpass#34")
        good_port_1 = await srv_good_1.start()
        good_port_2 = await srv_good_2.start()
        try:
            dead_p, _ = self.manager.add_manual(
                AddProxyRequest(label="Dead1", protocol="http", host="127.0.0.1", port=1, country="US", test_immediately=False)
            )
            good_p1, _ = self.manager.add_manual(
                AddProxyRequest(
                    label="Good1",
                    protocol="http",
                    host="127.0.0.1",
                    port=good_port_1,
                    country="DE",
                    username="okuser",
                    password="okpass#12",
                    test_immediately=False,
                )
            )
            good_p2, _ = self.manager.add_manual(
                AddProxyRequest(
                    label="Good2",
                    protocol="http",
                    host="127.0.0.1",
                    port=good_port_2,
                    country="US",
                    username="okuser2",
                    password="okpass#34",
                    test_immediately=False,
                )
            )

            seen_proxies: list[str | None] = []
            attempts = {"n": 0}

            async def _factory(proxy_cfg):
                seen_proxies.append(proxy_cfg.get("server") if proxy_cfg else None)
                attempts["n"] += 1
                pw = _FakePlaywright()
                fail_msg = "Page.goto: net::ERR_PROXY_CONNECTION_FAILED" if attempts["n"] == 1 else None
                browser = _FakePlaywrightBrowser(fail_with=fail_msg)
                ctx = await browser.new_context(proxy=proxy_cfg)
                page = await ctx.new_page()
                return pw, browser, ctx, page

            engine = PersistentBrowserEngine(
                proxy_manager=self.manager,
                driver_factory=_factory,
                strict_proxy_fail_stop=False,
            )

            # 1. Pre-start failure on dead_p -> switches to good_p1/good_p2
            # 2. First mid-session proxy error -> switches to remaining working proxy and completes open_url!
            res = await engine.open_url(
                "https://example.com",
                proxy_id=dead_p.id,
                auto_failover=True,
            )
            self.assertTrue(res["ok"])
            self.assertTrue(engine.is_alive)
            self.assertIn(res["proxy_id"], {good_p1.id, good_p2.id})
            self.assertGreaterEqual(res["failover_count"], 2)
            self.assertEqual(self.manager.get(dead_p.id).status.value, "FAILED")
        finally:
            await srv_good_1.stop()
            await srv_good_2.stop()

    async def test_controller_fails_over_initial_bad_proxy_without_stopping(self) -> None:
        srv_good = _AuthHttpProxyServer("qa", "pass#99")
        good_port = await srv_good.start()
        try:
            dead_p, _ = self.manager.add_manual(
                AddProxyRequest(label="DeadA", protocol="http", host="127.0.0.1", port=1, country="US", test_immediately=False)
            )
            good_p, _ = self.manager.add_manual(
                AddProxyRequest(
                    label="GoodB",
                    protocol="http",
                    host="127.0.0.1",
                    port=good_port,
                    country="US",
                    username="qa",
                    password="pass#99",
                    test_immediately=False,
                )
            )

            async def _noop_broadcast(_snap):
                return None

            from unittest.mock import patch

            class _FakePwCtxMgr:
                async def start(self):
                    return _FakePlaywright()

            ctrl = QaAutomationController(proxy_manager=self.manager, on_update=_noop_broadcast)
            with patch.object(_auto_mod, "async_playwright", return_value=_FakePwCtxMgr()):
                # Launch with bad selected proxy -> auto_failover=True should switch to good_p seamlessly
                await ctrl.start(
                    StartSessionRequest(
                        target_url="https://example.com",
                        safe_test_mode=False,
                        selected_proxy_id=dead_p.id,
                        auto_failover=True,
                        stop_on_proxy_failure=False,
                        dwell_seconds=5,
                        max_cycles=1,
                    )
                )
                await ctrl.stop()
            self.assertEqual(ctrl.selected_proxy_id, good_p.id)
            self.assertGreaterEqual(ctrl.failover_count, 1)
            self.assertEqual(self.manager.get(dead_p.id).status.value, "FAILED")
        finally:
            await srv_good.stop()


if __name__ == "__main__":
    unittest.main()
