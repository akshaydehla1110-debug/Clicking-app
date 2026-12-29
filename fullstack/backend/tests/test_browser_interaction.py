import asyncio
import base64
import importlib.util
import re
import sys
import tempfile
import threading
import types
import unittest
import urllib.request
from html.parser import HTMLParser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urljoin

BACKEND_DIR = Path(__file__).resolve().parent.parent
APP_DIR = BACKEND_DIR / "app"


def _ensure_package_with_stubs() -> None:
    """Allow running full async browser orchestrator tests cleanly even without optional pip wheels."""
    if "app" not in sys.modules:
        pkg = types.ModuleType("app")
        pkg.__path__ = [str(APP_DIR)]
        sys.modules["app"] = pkg

    # Stub pydantic if absent
    if "pydantic" not in sys.modules:
        try:
            import pydantic  # noqa: F401
        except ImportError:
            pyd = types.ModuleType("pydantic")

            class BaseModel:
                def __init__(self, **kwargs):
                    for k, v in kwargs.items():
                        setattr(self, k, v)

                def model_dump(self):
                    return dict(self.__dict__)

            def Field(default=None, **_kwargs):
                return default

            pyd.BaseModel = BaseModel
            pyd.Field = Field
            sys.modules["pydantic"] = pyd

    # Stub httpx if absent
    if "httpx" not in sys.modules:
        try:
            import httpx  # noqa: F401
        except ImportError:
            sys.modules["httpx"] = types.ModuleType("httpx")

    # Stub playwright.async_api if absent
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

    # Stub heavy sibling app modules so agent_tools/executor/browser_session load cleanly
    for mod_short, stub_attrs in (
        ("automation", {}),
        ("autonomous_agent", {"AgentStartRequest": object, "AutonomousAgentService": object}),
        ("lambdatest_service", {"LambdaTestService": object, "LtStartRequest": object}),
        ("models", {"LogSeverity": object, "ProxySelectionStrategy": object, "StartSessionRequest": object}),
        ("proxy_manager", {"ProxyManager": object}),
    ):
        full_name = f"app.{mod_short}"
        if full_name not in sys.modules:
            if mod_short == "automation":
                m = types.ModuleType(full_name)
                from urllib.parse import urlparse

                def _is_blocked_ad_url(url: str) -> bool:
                    host = (urlparse(url).hostname or "").lower()
                    return any(d in host for d in ("doubleclick.net", "googlesyndication.com", "adsterra"))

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

                m.BLOCKED_AD_DOMAINS = ("doubleclick.net", "googlesyndication.com", "adsterra")
                m._is_blocked_ad_url = _is_blocked_ad_url
                m._validate_target_url = _validate_target_url
                m.QaAutomationController = object
                sys.modules[full_name] = m
            elif mod_short == "proxy_manager":
                m = types.ModuleType(full_name)
                m.ProxyManager = object

                def is_private_or_restricted_host(host: str) -> bool:
                    return host in {"169.254.169.254", "metadata.google.internal"}

                m.is_private_or_restricted_host = is_private_or_restricted_host
                sys.modules[full_name] = m
            else:
                m = types.ModuleType(full_name)
                for k, v in stub_attrs.items():
                    setattr(m, k, v)
                sys.modules[full_name] = m


_ensure_package_with_stubs()

from app.agent_executor import CentralAiOrchestrator  # noqa: E402
from app.agent_memory import AgentMemoryStore  # noqa: E402
from app.agent_tools import AgentToolRegistry  # noqa: E402
from app.ai_agent import AiProvider  # noqa: E402
from app.browser_session import PersistentBrowserEngine  # noqa: E402
from app.lab_service import SCREENSHOTS_DIR  # noqa: E402

# 1x1 transparent PNG bytes for screenshot verification
PNG_1X1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="
)


class _DomHtmlParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__()
        self.title = ""
        self._in_title = False
        self._in_body = False
        self._tag_stack: list[tuple[str, dict[str, str], list[str]]] = []
        self.sections: list[dict] = []
        self.headings: list[dict] = []
        self.buttons: list[dict] = []
        self.links: list[dict] = []
        self.inputs: list[dict] = []
        self.forms_count = 0
        self.body_chunks: list[str] = []

    def handle_starttag(self, tag, attrs):
        t = tag.lower()
        amap = {k.lower(): (v or "") for k, v in attrs}
        if t == "title":
            self._in_title = True
        elif t == "body":
            self._in_body = True
        elif t == "form":
            self.forms_count += 1
        elif t == "input" or t == "textarea":
            sel = f"#{amap['id']}" if amap.get("id") else (
                f"{t}[name=\"{amap['name']}\"]" if amap.get("name") else t
            )
            self.inputs.append({
                "tag": t,
                "type": amap.get("type", "text"),
                "name": amap.get("name", ""),
                "id": amap.get("id", ""),
                "label": amap.get("aria-label") or amap.get("placeholder") or "",
                "placeholder": amap.get("placeholder", ""),
                "visible": True,
                "selector": sel,
                "value": "",
            })
        if t in ("section", "article", "main", "header", "nav", "footer", "h1", "h2", "h3", "button", "a"):
            self._tag_stack.append((t, amap, []))

    def handle_endtag(self, tag):
        t = tag.lower()
        if t == "title":
            self._in_title = False
        elif t == "body":
            self._in_body = False
        for i in range(len(self._tag_stack) - 1, -1, -1):
            st_tag, amap, buf = self._tag_stack[i]
            if st_tag == t:
                self._tag_stack.pop(i)
                text = " ".join(" ".join(buf).split()).strip()
                if t in ("section", "article", "main", "header", "nav", "footer"):
                    self.sections.append({
                        "index": len(self.sections) + 1,
                        "tag": t,
                        "id": amap.get("id", ""),
                        "text_preview": text[:160],
                        "visible": True,
                    })
                elif t in ("h1", "h2", "h3"):
                    self.headings.append({"tag": t, "text": text, "visible": True})
                elif t == "button":
                    sel = f"#{amap['id']}" if amap.get("id") else "button"
                    self.buttons.append({
                        "tag": "button",
                        "text": text,
                        "aria_label": amap.get("aria-label", ""),
                        "id": amap.get("id", ""),
                        "type": amap.get("type", ""),
                        "disabled": False,
                        "visible": True,
                        "selector": sel,
                    })
                elif t == "a":
                    href = amap.get("href", "")
                    sel = f"a[href=\"{href}\"]" if href else "a"
                    self.links.append({
                        "text": text,
                        "href": href,
                        "resolved_href": href,
                        "same_origin": not href.startswith("http"),
                        "visible": True,
                        "selector": sel,
                    })
                break

    def handle_data(self, data):
        if self._in_title:
            self.title += data
        if self._in_body:
            self.body_chunks.append(data)
        for _, _, buf in self._tag_stack:
            buf.append(data)


class _LiveHttpLocator:
    def __init__(self, page: "_LiveHttpPage", kind: str, query: str) -> None:
        self.page = page
        self.kind = kind
        self.query = query

    @property
    def first(self):
        return self

    def _resolve_target(self):
        dom = self.page._dom
        raw_q = self.query
        if isinstance(raw_q, re.Pattern):
            q = raw_q.pattern.replace("\\", "")
            ql = q.lower().strip()
        else:
            q = str(raw_q).strip()
            ql = q.lower()
        if self.kind == "css":
            if q.startswith("#"):
                eid = q[1:]
                for lst in (dom.buttons, dom.links, dom.inputs):
                    for item in lst:
                        if item.get("id") == eid:
                            return item
            href_m = re.match(r'^a\[href="([^"]+)"\]$', q)
            if href_m:
                href_v = href_m.group(1)
                for link in dom.links:
                    if link.get("href") == href_v:
                        return link
            name_m = re.match(r'^(?:input|textarea)\[name="([^"]+)"\]$', q)
            if name_m:
                nv = name_m.group(1)
                for inp in dom.inputs:
                    if inp.get("name") == nv:
                        return inp
            if q.startswith("xpath=") or q.startswith("//"):
                txt_m = re.search(r"contains\([^,]+,\s*'([^']+)'\)", q)
                if txt_m:
                    ql = txt_m.group(1).lower()
                    for lst in (dom.buttons, dom.links):
                        for item in lst:
                            if ql in item.get("text", "").lower():
                                return item
            return None

        # Role / text / label / placeholder matching
        if self.kind in ("link", "text"):
            for item in dom.links:
                if ql == item.get("text", "").lower() or ql in item.get("text", "").lower():
                    return item
        if self.kind in ("button", "text"):
            for item in dom.buttons:
                if ql == item.get("text", "").lower() or ql in item.get("text", "").lower():
                    return item
        if self.kind in ("label", "placeholder", "text"):
            for item in dom.inputs:
                if ql in (item.get("label", "").lower() + " " + item.get("placeholder", "").lower() + " " + item.get("name", "").lower()):
                    return item
        return None

    async def count(self) -> int:
        return 1 if self._resolve_target() is not None else 0

    async def wait_for(self, state: str = "visible", timeout: int = 4000):
        item = self._resolve_target()
        if item is None:
            raise TimeoutError(f"Element not found: {self.query}")
        return item

    async def scroll_into_view_if_needed(self, timeout: int = 4000):
        self._resolve_target()

    async def get_attribute(self, attr: str):
        item = self._resolve_target()
        return item.get(attr, "") if item else ""

    async def inner_text(self):
        item = self._resolve_target()
        return item.get("text", "") if item else ""

    async def click(self, timeout: int = 7000):
        item = await self.wait_for(timeout=timeout)
        self.page.clicked_items.append(item.get("text") or item.get("id") or self.query)
        href = item.get("href")
        if href:
            next_url = urljoin(self.page.url, href)
            await self.page.goto(next_url)

    async def dblclick(self, timeout: int = 7000):
        await self.click(timeout=timeout)

    async def fill(self, text: str, timeout: int = 7000):
        item = await self.wait_for(timeout=timeout)
        item["value"] = text

    async def type(self, text: str, delay: int = 20):
        item = await self.wait_for()
        item["value"] = item.get("value", "") + text


class _LiveKeyboard:
    def __init__(self, page: "_LiveHttpPage"):
        self.page = page

    async def press(self, key: str):
        self.page.pressed_keys.append(key)


class _LiveHttpPage:
    def __init__(self, context: "_LiveHttpContext"):
        self.context = context
        self.url = "about:blank"
        self._dom = _DomHtmlParser()
        self.history: list[str] = []
        self.history_idx = -1
        self.scroll_y = 0
        self.clicked_items: list[str] = []
        self.pressed_keys: list[str] = []
        self.keyboard = _LiveKeyboard(self)
        self._closed = False
        self._listeners: dict[str, list] = {}

    def on(self, event: str, cb):
        self._listeners.setdefault(event, []).append(cb)

    async def route(self, pattern: str, handler):
        self._route_handler = handler

    def is_closed(self) -> bool:
        return self._closed

    async def close(self):
        self._closed = True

    def _fetch(self, target_url: str) -> None:
        with urllib.request.urlopen(target_url, timeout=5) as resp:
            html = resp.read().decode("utf-8", errors="replace")
        parser = _DomHtmlParser()
        parser.feed(html)
        parser.title = parser.title.strip()
        self._dom = parser
        self.url = target_url
        self.scroll_y = 0

    async def goto(self, target_url: str, wait_until: str = "domcontentloaded", timeout: int = 30000):
        self._fetch(target_url)
        self.history = self.history[: self.history_idx + 1]
        self.history.append(target_url)
        self.history_idx = len(self.history) - 1

    async def go_back(self, wait_until: str = "domcontentloaded", timeout: int = 15000):
        if self.history_idx > 0:
            self.history_idx -= 1
            self._fetch(self.history[self.history_idx])

    async def go_forward(self, wait_until: str = "domcontentloaded", timeout: int = 15000):
        if self.history_idx + 1 < len(self.history):
            self.history_idx += 1
            self._fetch(self.history[self.history_idx])

    async def reload(self, wait_until: str = "domcontentloaded", timeout: int = 20000):
        if self.url and self.url != "about:blank":
            self._fetch(self.url)

    async def wait_for_load_state(self, state: str = "domcontentloaded", timeout: int = 5000):
        return None

    async def title(self) -> str:
        return self._dom.title

    async def screenshot(self, path: str, full_page: bool = False):
        Path(path).write_bytes(PNG_1X1)

    async def evaluate(self, script: str, arg=None):
        if "scrollBy" in script:
            delta = int(arg) if arg is not None else 0
            if "top: -dy" in script:
                delta = -delta
            self.scroll_y = max(0, self.scroll_y + delta)
            return {
                "y": self.scroll_y,
                "height": 1800,
                "innerHeight": 800,
            }
        if "sections_count" in script:
            body_txt = " ".join(" ".join(self._dom.body_chunks).split()).strip()
            return {
                "url": self.url,
                "title": self._dom.title,
                "ready_state": "complete",
                "viewport": {"width": 1280, "height": 800},
                "scroll": {"y": self.scroll_y, "height": 1800},
                "headings": self._dom.headings,
                "sections_count": len(self._dom.sections),
                "sections": self._dom.sections,
                "buttons": self._dom.buttons,
                "links": self._dom.links,
                "inputs": self._dom.inputs,
                "forms_count": self._dom.forms_count,
                "text_preview": body_txt[:1800],
            }
        body_txt = " ".join(" ".join(self._dom.body_chunks).split()).strip()
        return {
            "title": self._dom.title,
            "url": self.url,
            "headings": [h["text"] for h in self._dom.headings],
            "text": body_txt[: (arg or 4000)],
        }

    def locator(self, selector: str):
        return _LiveHttpLocator(self, "css", selector)

    def get_by_role(self, role: str, name: str = ""):
        return _LiveHttpLocator(self, role, name)

    def get_by_label(self, name: str):
        return _LiveHttpLocator(self, "label", name)

    def get_by_placeholder(self, name: str):
        return _LiveHttpLocator(self, "placeholder", name)

    def get_by_text(self, name: str, exact: bool = False):
        return _LiveHttpLocator(self, "text", name)


class _LiveHttpContext:
    def __init__(self, browser: "_LiveHttpBrowser"):
        self.browser = browser
        self.pages: list[_LiveHttpPage] = []
        self._closed = False

    async def new_page(self):
        p = _LiveHttpPage(self)
        self.pages.append(p)
        return p

    async def close(self):
        self._closed = True


class _LiveHttpBrowser:
    def __init__(self):
        self._connected = True

    def is_connected(self) -> bool:
        return self._connected

    async def new_context(self, **_kwargs):
        return _LiveHttpContext(self)

    async def close(self):
        self._connected = False


class _LiveHttpChromium:
    async def launch(self, **_kwargs):
        return _LiveHttpBrowser()


class _LiveHttpPlaywright:
    def __init__(self):
        self.chromium = _LiveHttpChromium()

    async def stop(self):
        return None


async def _live_http_driver_factory():
    pw = _LiveHttpPlaywright()
    browser = await pw.chromium.launch(headless=True)
    context = await browser.new_context()
    page = await context.new_page()
    return pw, browser, context, page


class _MockWebsiteHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        return

    def do_GET(self):
        if self.path == "/about":
            body = """<!DOCTYPE html><html><head><title>About QA Site</title></head><body>
            <header><nav><a href="/">Home</a> <a href="/contact">Contact</a></nav></header>
            <main><section id="about-sec"><h1>About TabPulse QA</h1><p>Real multi-page browser QA verification platform.</p></section></main>
            </body></html>"""
        elif self.path == "/contact":
            body = """<!DOCTYPE html><html><head><title>Contact QA Site</title></head><body>
            <header><nav><a href="/">Home</a> <a href="/about">About</a></nav></header>
            <main><section id="contact-sec"><h1>Contact Us</h1>
            <form><input id="contact-email" name="email" placeholder="Your Email"><button id="send-btn">Send Inquiry</button></form>
            </section></main></body></html>"""
        else:
            body = """<!DOCTYPE html><html><head><title>Home QA Site</title></head><body>
            <header><nav><a href="/">Home</a> <a href="/about">About</a> <a href="/contact">Contact</a></nav></header>
            <main>
              <section id="hero"><h1>TabPulse Test Home</h1><button id="inspect-cta">Inspect Details</button></section>
              <section id="features"><h2>Capabilities</h2><p>Scrollable QA sections and forms.</p>
                <form><input id="search-box" name="q" placeholder="Search QA"></form>
              </section>
            </main>
            <footer><p>Authorized Test Fixture</p></footer></body></html>"""
        encoded = body.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)


class _DummyStub:
    def snapshot(self):
        return types.SimpleNamespace(
            state=types.SimpleNamespace(value="IDLE"),
            active_tab=None,
            selected_proxy_id=None,
            enabled=False,
            website_url="",
            proxy_health_counts={},
            configured=False,
            region="us",
            quota_running=0,
            quota_max=5,
            last_error=None,
        )

    def list_all(self):
        return []

    def summary(self):
        return {}


class _NoKeyProvider(AiProvider):
    name = "offline_test"
    model_name = "none"

    @property
    def is_configured(self) -> bool:
        return False

    async def generate_with_tools(self, *, contents, system_instruction, tool_declarations):
        raise RuntimeError("No key")

    async def test_connection(self):
        return {"connected": False, "status": "UNCONFIGURED", "message": "Off"}


class BrowserInteractionTests(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _MockWebsiteHandler)
        cls.port = cls.server.server_address[1]
        cls.base_url = f"http://127.0.0.1:{cls.port}"
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    async def asyncSetUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.events: list[dict] = []

        async def _collect_event(payload: dict):
            self.events.append(payload)

        self.browser = PersistentBrowserEngine(
            headless=True,
            on_action=_collect_event,
            driver_factory=_live_http_driver_factory,
        )
        self.memory = AgentMemoryStore(str(Path(self._tmp.name) / "ai.db"))
        dummy = _DummyStub()
        self.registry = AgentToolRegistry(
            controller=dummy,
            autonomous_agent=dummy,
            proxy_manager=dummy,
            lambdatest_service=dummy,
            lab_service=dummy,
            memory_store=self.memory,
            browser_engine=self.browser,
        )
        self.orchestrator = CentralAiOrchestrator(
            provider=_NoKeyProvider(),
            tools=self.registry,
            memory=self.memory,
            on_event=_collect_event,
        )
        self._created_screenshots: list[Path] = []

    async def asyncTearDown(self):
        await self.browser.close_browser()
        for p in self._created_screenshots:
            p.unlink(missing_ok=True)
        self._tmp.cleanup()

    async def test_all_9_browser_requirements_and_keep_alive(self):
        # 1. Website opens
        open_res = await self.registry.execute("open_url", {"url": f"{self.base_url}/"})
        self.assertTrue(open_res["ok"])
        self.assertEqual(open_res["title"], "Home QA Site")
        initial_sid = open_res["session_id"]

        # 2. Browser remains active
        self.assertTrue(self.browser.status_snapshot()["alive"])

        # 3. Wait for element, scroll to element, scroll down and up
        waited_el = await self.registry.execute("wait_for_element", {"selector": "Inspect Details"})
        self.assertTrue(waited_el["ok"])
        scrolled_el = await self.registry.execute("scroll_to_element", {"selector": "Search QA"})
        self.assertTrue(scrolled_el["ok"])
        down = await self.registry.execute("scroll_down", {"amount": 500})
        self.assertGreater(down["scroll_y"], 0)
        up = await self.registry.execute("scroll_up", {"amount": 200})
        self.assertLess(up["scroll_y"], down["scroll_y"])

        # 4. Visible button is clicked/double-clicked & form input filled/typed + press_key
        fill = await self.registry.execute("fill_input", {"selector": "Search QA", "text": "tabpulse"})
        self.assertTrue(fill["ok"])
        typed = await self.registry.execute("type_text", {"selector": "Search QA", "text": "_qa"})
        self.assertTrue(typed["ok"])
        key_res = await self.registry.execute("press_key", {"key": "Enter"})
        self.assertTrue(key_res["ok"])
        btn_click = await self.registry.execute("click", {"selector": "Inspect Details"})
        self.assertTrue(btn_click["ok"])
        self.assertIn("Inspect Details", btn_click["clicked_text"])
        dbl = await self.registry.execute("double_click", {"selector": "Inspect Details"})
        self.assertTrue(dbl["ok"])

        # 5. Page navigation works (About link) & refresh_page works on same session
        nav_about = await self.registry.execute("click", {"selector": "About"})
        self.assertTrue(nav_about["ok"])
        self.assertTrue(nav_about["navigated"])
        self.assertEqual(nav_about["title"], "About QA Site")
        ref = await self.registry.execute("refresh_page", {})
        self.assertEqual(ref["title"], "About QA Site")

        # 6. Back & Forward navigation work
        back = await self.registry.execute("go_back", {})
        self.assertEqual(back["title"], "Home QA Site")
        fwd = await self.registry.execute("go_forward", {})
        self.assertEqual(fwd["title"], "About QA Site")

        # 7. Page content, title, links & buttons inspected on same session
        title_res = await self.registry.execute("get_page_title", {})
        self.assertEqual(title_res["title"], "About QA Site")
        content_res = await self.registry.execute("extract_page_content", {"max_chars": 2000})
        self.assertIn("About TabPulse QA", content_res["text"])
        dom = await self.registry.execute("inspect_page", {})
        self.assertGreaterEqual(dom["sections_count"], 3)
        links = await self.registry.execute("find_links", {})
        self.assertGreaterEqual(links["count"], 2)
        buttons = await self.registry.execute("find_buttons", {})
        self.assertTrue(buttons["ok"])

        # 8. Screenshot captured on disk
        shot = await self.registry.execute("take_screenshot", {"name": "qa_test_shot"})
        shot_path = SCREENSHOTS_DIR / shot["screenshot_file"]
        self._created_screenshots.append(shot_path)
        self.assertTrue(shot_path.exists())

        # 9. Session remains alive with same session_id until close_browser() is explicitly called
        snap = self.browser.status_snapshot()
        self.assertTrue(snap["alive"])
        self.assertEqual(snap["session_id"], initial_sid)
        closed = await self.registry.execute("close_browser", {})
        self.assertTrue(closed["closed"])
        self.assertFalse(self.browser.status_snapshot()["alive"])

        # Verify granular real-time WebSocket browser_action events streamed
        actions = {e["action"] for e in self.events if e.get("type") == "browser_action"}
        self.assertTrue({"Opening website", "Scrolling", "Clicking button", "Typing text", "Pressing key", "Inspecting page", "Navigating back", "Taking screenshot"}.issubset(actions))

    async def test_multi_page_observe_act_workflow_stays_alive(self):
        cmd = (
            f"Open {self.base_url}/, scroll down, inspect all sections, "
            "click the About page, wait, inspect its content, go back, open Contact, and report all findings."
        )
        task = await self.orchestrator.submit_command(cmd, use_gemini=False, wait_for_completion=True)
        self.assertEqual(task["status"], "COMPLETED")
        self.assertEqual(task["planner_mode"], "observe_act")
        # Browser remains alive after completing task because user didn't request close_browser
        self.assertTrue(task["report"]["browser"]["alive"])
        findings = task["report"].get("findings", [])
        visited_urls = {f["url"] for f in findings}
        self.assertIn(f"{self.base_url}/", visited_urls)
        self.assertIn(f"{self.base_url}/about", visited_urls)
        self.assertIn("Browser QA Findings", task["summary"])
        # Confirm final active page ended on Contact
        cur = await self.registry.execute("get_current_url", {})
        self.assertEqual(cur["url"], f"{self.base_url}/contact")


if __name__ == "__main__":
    unittest.main()
