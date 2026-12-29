import asyncio
import base64
import json
import sqlite3
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.agent_planner import plan_with_rules  # noqa: E402
from app.browser_session import PersistentBrowserEngine  # noqa: E402
from app.models import (  # noqa: E402
    AddProxyRequest,
    ProxyConnectionStatus,
    ProxyReassignRequest,
    ProxyStatus,
)
from app.proxy_manager import ProxyManager, validate_ip_check_url  # noqa: E402


class _TestWebAndIpHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        return

    def do_GET(self):
        if self.path.startswith("/ip"):
            payload = json.dumps({"ip": "203.0.113.77"}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return

        html = (
            "<!DOCTYPE html><html><head><title>Proxy Target OK</title></head>"
            "<body><h1>Authorized QA Page</h1><p>Loaded cleanly.</p></body></html>"
        ).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(html)))
        self.end_headers()
        self.wfile.write(html)


class _AuthHttpProxyServer:
    """Minimal asyncio HTTP proxy supporting CONNECT + GET with Basic Auth verification."""

    def __init__(self, expected_user: str, expected_pass: str, reject_all: bool = False) -> None:
        self.expected_user = expected_user
        self.expected_pass = expected_pass
        self.reject_all = reject_all
        self._loop: asyncio.AbstractEventLoop | None = None
        self._server: asyncio.AbstractServer | None = None
        self.port: int = 0
        self.requests_seen: int = 0

    def _auth_ok(self, headers_text: str) -> bool:
        if self.reject_all:
            return False
        if not self.expected_user and not self.expected_pass:
            return True
        expected_b64 = base64.b64encode(
            f"{self.expected_user}:{self.expected_pass}".encode("utf-8")
        ).decode("ascii")
        for line in headers_text.split("\r\n"):
            if line.lower().startswith("proxy-authorization:"):
                val = line.split(":", 1)[1].strip()
                if val.lower().startswith("basic "):
                    return val.split(" ", 1)[1].strip() == expected_b64
        return False

    async def _handle_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        try:
            raw = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=3.0)
            self.requests_seen += 1
            head = raw.decode("latin-1", errors="ignore")
            req_line = head.split("\r\n", 1)[0]
            if not self._auth_ok(head):
                writer.write(
                    b"HTTP/1.1 407 Proxy Authentication Required\r\n"
                    b"Proxy-Authenticate: Basic realm=\"TabPulse\"\r\n"
                    b"Connection: close\r\n\r\n"
                )
                await writer.drain()
                return

            parts = req_line.split(" ")
            method = parts[0].upper() if parts else ""
            target = parts[1] if len(parts) > 1 else ""
            if method == "CONNECT":
                writer.write(b"HTTP/1.1 200 Connection Established\r\n\r\n")
                await writer.drain()
                return

            if method == "GET" and target.startswith("http://"):
                parsed = urlparse(target)
                host = parsed.hostname or "127.0.0.1"
                port = parsed.port or 80
                path = parsed.path or "/"
                if parsed.query:
                    path = f"{path}?{parsed.query}"
                up_r, up_w = await asyncio.open_connection(host, port)
                try:
                    up_w.write(f"GET {path} HTTP/1.1\r\nHost: {host}:{port}\r\nConnection: close\r\n\r\n".encode("ascii"))
                    await up_w.drain()
                    body = await asyncio.wait_for(up_r.read(), timeout=3.0)
                    writer.write(body)
                    await writer.drain()
                finally:
                    up_w.close()
                return

            writer.write(b"HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n")
            await writer.drain()
        except Exception:
            pass
        finally:
            writer.close()

    async def start(self) -> int:
        self._server = await asyncio.start_server(self._handle_client, "127.0.0.1", 0)
        sock = self._server.sockets[0]
        self.port = sock.getsockname()[1]
        return self.port

    async def stop(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()


class _FakePlaywrightPage:
    def __init__(self, fail_with: str | None = None) -> None:
        self.url = "about:blank"
        self._title = "Proxy Target OK"
        self._closed = False
        self._fail_with = fail_with

    def on(self, *_args):
        return None

    async def route(self, *_args):
        return None

    def is_closed(self) -> bool:
        return self._closed

    async def close(self):
        self._closed = True

    async def goto(self, target_url: str, **_kwargs):
        if self._fail_with:
            raise RuntimeError(self._fail_with)
        self.url = target_url

    async def wait_for_load_state(self, *_args, **_kwargs):
        return None

    async def title(self) -> str:
        return self._title


class _FakePlaywrightContext:
    def __init__(self, proxy_cfg: dict[str, str] | None, fail_with: str | None = None) -> None:
        self.proxy_cfg = proxy_cfg
        self.fail_with = fail_with
        self._closed = False

    async def new_page(self):
        return _FakePlaywrightPage(fail_with=self.fail_with)

    async def close(self):
        self._closed = True


class _FakePlaywrightBrowser:
    def __init__(self, fail_with: str | None = None) -> None:
        self._connected = True
        self.fail_with = fail_with

    def is_connected(self) -> bool:
        return self._connected

    async def new_context(self, **kwargs):
        return _FakePlaywrightContext(kwargs.get("proxy"), fail_with=self.fail_with)

    async def close(self):
        self._connected = False


class _FakePlaywright:
    async def stop(self):
        return None


class ProxyBrowserIntegrationTests(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.web_server = ThreadingHTTPServer(("127.0.0.1", 0), _TestWebAndIpHandler)
        cls.web_port = cls.web_server.server_address[1]
        cls.web_url = f"http://127.0.0.1:{cls.web_port}/"
        cls.ip_check_url = f"http://127.0.0.1:{cls.web_port}/ip"
        cls.web_thread = threading.Thread(target=cls.web_server.serve_forever, daemon=True)
        cls.web_thread.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.web_server.shutdown()
        cls.web_server.server_close()

    async def asyncSetUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = str(Path(self.tmp.name) / "proxy_browser_test.db")
        self.manager = ProxyManager(db_path=self.db_path)

    async def asyncTearDown(self) -> None:
        self.tmp.cleanup()

    async def test_encrypted_credentials_never_exposed_and_auth_validation(self) -> None:
        proxy_srv = _AuthHttpProxyServer("alice", "s3cr3tPass!")
        port = await proxy_srv.start()
        try:
            # 1. Wrong password fails 407 and never reports CONNECTED
            bad_entry, _ = self.manager.add_manual(
                AddProxyRequest(
                    label="BadAuth",
                    protocol="http",
                    host="127.0.0.1",
                    port=port,
                    country="US",
                    username="alice",
                    password="wrongPassword",
                    test_immediately=False,
                )
            )
            # Confirm raw SQLite does NOT hold plaintext password
            with sqlite3.connect(self.db_path) as conn:
                row = conn.execute("SELECT cred_encrypted, endpoint FROM proxies WHERE id = ?", (bad_entry.id,)).fetchone()
                self.assertNotIn("wrongPassword", row[0])
                self.assertNotIn("alice", row[0])
                self.assertNotIn("wrongPassword", row[1])

            checked_bad = await self.manager.check_one(bad_entry.id)
            self.assertEqual(checked_bad.status, ProxyStatus.FAILED)
            self.assertEqual(checked_bad.connection_status, ProxyConnectionStatus.FAILED)
            self.assertTrue(checked_bad.auth_required)

            # 2. Correct password stored via upsert succeeds + verifies outgoing IP
            good_entry, _ = self.manager.add_manual(
                AddProxyRequest(
                    label="GoodAuth",
                    protocol="http",
                    host="127.0.0.1",
                    port=port,
                    country="US",
                    username="alice",
                    password="s3cr3tPass!",
                    test_immediately=False,
                )
            )
            checked_good = await self.manager.check_one(good_entry.id)
            self.assertEqual(checked_good.status, ProxyStatus.WORKING)
            self.assertEqual(checked_good.connection_status, ProxyConnectionStatus.CONNECTED)

            # Verify no secret in serialized ProxyEntry
            dumped = json.dumps(checked_good.model_dump())
            self.assertNotIn("s3cr3tPass!", dumped)
            self.assertNotIn("alice", dumped)

            # Verify Playwright proxy config decrypts server-side only
            pw_cfg = self.manager.get_playwright_proxy_config(good_entry.id)
            self.assertEqual(
                pw_cfg,
                {"server": f"http://127.0.0.1:{port}", "username": "alice", "password": "s3cr3tPass!"},
            )

            # Verify outgoing IP through authenticated HTTP proxy
            ip_res = await self.manager.verify_exit_ip(
                good_entry.id,
                ip_check_url=self.ip_check_url,
                allow_local_test_endpoint=True,
            )
            self.assertTrue(ip_res["ok"])
            self.assertEqual(ip_res["verified_exit_ip"], "203.0.113.77")
            self.assertEqual(self.manager.get(good_entry.id).verified_exit_ip, "203.0.113.77")
        finally:
            await proxy_srv.stop()

    def test_ip_check_url_allowlist_and_ssrf_guard(self) -> None:
        approved = ["https://api.ipify.org?format=json", "https://ifconfig.me/ip"]
        self.assertEqual(
            validate_ip_check_url("https://api.ipify.org?format=json", approved),
            "https://api.ipify.org?format=json",
        )
        for bad in (
            "http://api.ipify.org?format=json",
            "http://169.254.169.254/latest/meta-data",
            "https://evil-tracker.com/ip",
        ):
            with self.assertRaises(ValueError):
                validate_ip_check_url(bad, approved)

    async def test_browser_prestart_sticky_reassign_and_fail_stop(self) -> None:
        srv1 = _AuthHttpProxyServer("u1", "passOne#99")
        srv2 = _AuthHttpProxyServer("u2", "passTwo#88")
        p1_port = await srv1.start()
        p2_port = await srv2.start()

        try:
            # Dead port proxy
            dead, _ = self.manager.add_manual(
                AddProxyRequest(label="Dead", protocol="http", host="127.0.0.1", port=1, country="US", test_immediately=False)
            )
            p1, _ = self.manager.add_manual(
                AddProxyRequest(label="P1", protocol="http", host="127.0.0.1", port=p1_port, country="US", username="u1", password="passOne#99", test_immediately=False)
            )
            p2, _ = self.manager.add_manual(
                AddProxyRequest(label="P2", protocol="http", host="127.0.0.1", port=p2_port, country="DE", username="u2", password="passTwo#88", test_immediately=False)
            )

            captured_cfgs: list[dict | None] = []
            fail_next_goto = {"msg": None}

            async def _factory(proxy_cfg):
                captured_cfgs.append(proxy_cfg)
                pw = _FakePlaywright()
                browser = _FakePlaywrightBrowser(fail_with=fail_next_goto["msg"])
                ctx = await browser.new_context(proxy=proxy_cfg)
                page = await ctx.new_page()
                return pw, browser, ctx, page

            engine = PersistentBrowserEngine(
                proxy_manager=self.manager,
                driver_factory=_factory,
                strict_proxy_fail_stop=True,
            )

            # 1. Pre-start failure blocks browser launch cleanly
            with self.assertRaises(RuntimeError):
                await engine.open_url(self.web_url, proxy_id=dead.id)
            self.assertEqual(len(captured_cfgs), 0)
            self.assertEqual(engine.status_snapshot()["proxy_connection_status"], "FAILED")
            self.assertFalse(engine.is_alive)

            # 2. Valid proxy validates first, injects Playwright proxy config, verifies IP, and stays sticky
            res1 = await engine.open_url(
                self.web_url,
                proxy_id=p1.id,
                verify_exit_ip=True,
                ip_check_url=self.ip_check_url,
                allow_local_test_endpoint=True,
            )
            self.assertTrue(res1["ok"])
            self.assertEqual(res1["proxy_id"], p1.id)
            self.assertEqual(res1["proxy_connection_status"], "CONNECTED")
            self.assertEqual(res1["verified_exit_ip"], "203.0.113.77")
            self.assertEqual(
                captured_cfgs[-1],
                {"server": f"http://127.0.0.1:{p1_port}", "username": "u1", "password": "passOne#99"},
            )

            # Snapshot & logs must NEVER contain password
            snap_json = json.dumps(engine.status_snapshot())
            self.assertNotIn("passOne#99", snap_json)
            self.assertNotIn("u1", snap_json)

            # Second navigation keeps exact same sticky proxy
            res2 = await engine.open_url(self.web_url)
            self.assertEqual(res2["proxy_id"], p1.id)
            self.assertEqual(len(captured_cfgs), 1)

            # 3. Controlled reassignment switches context to p2 and records reassigned_from_proxy_id
            reassigned = await engine.reassign_proxy(
                proxy_id=p2.id,
                verify_exit_ip=True,
                ip_check_url=self.ip_check_url,
                allow_local_test_endpoint=True,
            )
            self.assertEqual(reassigned["proxy_id"], p2.id)
            self.assertEqual(reassigned["proxy_connection_status"], "CONNECTED")
            self.assertEqual(reassigned["verified_exit_ip"], "203.0.113.77")
            self.assertEqual(
                captured_cfgs[-1],
                {"server": f"http://127.0.0.1:{p2_port}", "username": "u2", "password": "passTwo#88"},
            )

            records = self.manager.list_session_proxy_records(limit=20)
            self.assertTrue(any(r.proxy_id == p2.id and r.reassigned_from_proxy_id == p1.id for r in records))

            # 4. Mid-session proxy failure stops affected session and redacts credentials
            await engine.close_browser()
            fail_next_goto["msg"] = "Page.goto: net::ERR_PROXY_CONNECTION_FAILED using http://u2:passTwo#88@127.0.0.1"
            with self.assertRaises(RuntimeError) as ctx_err:
                await engine.open_url(self.web_url, proxy_id=p2.id)
            self.assertNotIn("passTwo#88", str(ctx_err.exception))
            self.assertFalse(engine.is_alive)
            snap_after = engine.status_snapshot()
            self.assertEqual(snap_after["proxy_connection_status"], "FAILED")
            self.assertNotIn("passTwo#88", snap_after["proxy_error"] or "")
        finally:
            await srv1.stop()
            await srv2.stop()

    def test_planner_supports_verify_ip_and_reassign_proxy(self) -> None:
        p1 = plan_with_rules("Verify exit IP")
        self.assertEqual(p1.steps[0].tool_name, "verify_proxy_exit_ip")
        p2 = plan_with_rules("Reassign proxy for session")
        self.assertEqual(p2.steps[0].tool_name, "reassign_session_proxy")


if __name__ == "__main__":
    unittest.main()
