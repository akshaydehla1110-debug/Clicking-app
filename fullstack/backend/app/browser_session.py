import asyncio
import inspect
import re
import time
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any, Awaitable, Callable, Optional
from urllib.parse import urlparse

from .automation import _is_blocked_ad_url, _validate_target_url
from .lab_service import SCREENSHOTS_DIR
from .proxy_manager import is_private_or_restricted_host

try:
    from .privacy_isolation import (
        IvtSafetyDefense,
        apply_permission_controls,
        clear_context_state,
        prepare_isolated_context_kwargs,
        run_webrtc_dns_privacy_check,
    )
except Exception:  # pragma: no cover
    IvtSafetyDefense = None  # type: ignore
    apply_permission_controls = None  # type: ignore
    clear_context_state = None  # type: ignore
    prepare_isolated_context_kwargs = None  # type: ignore
    run_webrtc_dns_privacy_check = None  # type: ignore

try:
    from .agent_proxy_health import redact_proxy_secrets
except Exception:  # pragma: no cover - fallback when unit-testing with minimal stubs
    def redact_proxy_secrets(text: str, extra_secrets: Optional[list[str]] = None) -> str:
        safe = text or ""
        for secret in extra_secrets or []:
            if secret and len(secret) >= 3:
                safe = safe.replace(secret, "[REDACTED]")
        return re.sub(r"://[^:@/\s]+:[^@/\s]+@", "://***:***@", safe)

try:
    from .models import PrivacyProfileConfig, ProxySelectionStrategy
except Exception:  # pragma: no cover
    PrivacyProfileConfig = None  # type: ignore
    ProxySelectionStrategy = None  # type: ignore

CHROMIUM_LAUNCH_ARGS = ["--no-sandbox", "--disable-dev-shm-usage"]

AD_SELECTOR_TOKENS = (
    "adsbygoogle",
    "adsense",
    "adsterra",
    "highperformanceformat",
    "effectivegatecpm",
    "profitablegatecpm",
    "doubleclick",
    "googlesyndication",
    "google_ads",
    "adservice",
)

RISKY_FORM_OR_PAYMENT_TOKENS = (
    "place order",
    "pay now",
    "complete purchase",
    "checkout",
    "confirm payment",
    "buy now",
    "delete account",
)


def _is_safe_public_or_staging_url(raw_url: str) -> str:
    url = _validate_target_url(raw_url)
    parsed = urlparse(url)
    host = (parsed.hostname or "").lower()
    is_local_test = host in {"127.0.0.1", "localhost"}
    if not is_local_test and is_private_or_restricted_host(host):
        raise ValueError(f"Policy blocked private/restricted host '{host}'.")
    if _is_blocked_ad_url(url):
        raise ValueError("Policy blocked third-party ad network URL.")
    return url


def _is_blocked_ad_target(text_or_selector: str, href: str = "") -> bool:
    combined = f"{text_or_selector} {href}".lower()
    return any(tok in combined for tok in AD_SELECTOR_TOKENS)


def is_sensitive_submit_target(text_or_selector: str) -> bool:
    low = (text_or_selector or "").lower()
    return any(tok in low for tok in RISKY_FORM_OR_PAYMENT_TOKENS)


JS_INSPECT_DOM = """
() => {
  const title = document.title || '';
  const url = window.location.href || '';
  const readyState = document.readyState || '';
  const vw = window.innerWidth || document.documentElement.clientWidth || 0;
  const vh = window.innerHeight || document.documentElement.clientHeight || 0;
  const scrollY = window.scrollY || window.pageYOffset || 0;
  const scrollHeight = Math.max(
    document.body ? document.body.scrollHeight : 0,
    document.documentElement ? document.documentElement.scrollHeight : 0
  );

  const isVisible = (el) => {
    if (!el) return false;
    const cs = window.getComputedStyle(el);
    if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity || '1') === 0) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  };

  const cssHint = (el, fallbackTag) => {
    if (el.id) return '#' + CSS.escape(el.id);
    const nameAttr = el.getAttribute('name');
    if (nameAttr) return `${el.tagName.toLowerCase()}[name="${nameAttr.replace(/"/g, '\\"')}"]`;
    const aria = el.getAttribute('aria-label');
    if (aria) return `[aria-label="${aria.replace(/"/g, '\\"')}"]`;
    const href = el.getAttribute('href');
    if (href && el.tagName.toLowerCase() === 'a') return `a[href="${href.replace(/"/g, '\\"')}"]`;
    return fallbackTag || el.tagName.toLowerCase();
  };

  const headings = Array.from(document.querySelectorAll('h1, h2, h3')).slice(0, 15).map(h => ({
    tag: h.tagName.toLowerCase(),
    text: (h.innerText || h.textContent || '').trim().slice(0, 140),
    visible: isVisible(h)
  })).filter(h => h.text);

  const sections = Array.from(document.querySelectorAll('section, article, main, header, nav, footer')).slice(0, 20).map((s, idx) => ({
    index: idx + 1,
    tag: s.tagName.toLowerCase(),
    id: s.id || '',
    text_preview: (s.innerText || '').trim().replace(/\\s+/g, ' ').slice(0, 160),
    visible: isVisible(s)
  }));

  const buttons = Array.from(document.querySelectorAll('button, [role="button"], input[type="submit"], input[type="button"]'))
    .slice(0, 35)
    .map(b => ({
      tag: b.tagName.toLowerCase(),
      text: (b.innerText || b.value || b.getAttribute('aria-label') || '').trim().replace(/\\s+/g, ' ').slice(0, 100),
      aria_label: (b.getAttribute('aria-label') || '').trim(),
      id: b.id || '',
      type: b.getAttribute('type') || '',
      disabled: !!b.disabled,
      visible: isVisible(b),
      selector: cssHint(b, 'button')
    }));

  const links = Array.from(document.querySelectorAll('a[href]')).slice(0, 50).map(a => {
    let sameOrigin = false;
    try {
      sameOrigin = new URL(a.href, window.location.href).origin === window.location.origin;
    } catch (_) {}
    return {
      text: (a.innerText || a.getAttribute('aria-label') || a.getAttribute('title') || '').trim().replace(/\\s+/g, ' ').slice(0, 100),
      href: a.getAttribute('href') || '',
      resolved_href: a.href || '',
      same_origin: sameOrigin,
      visible: isVisible(a),
      selector: cssHint(a, 'a')
    };
  });

  const inputs = Array.from(document.querySelectorAll('input, textarea, select')).slice(0, 30).map(inp => {
    let labelText = inp.getAttribute('aria-label') || inp.getAttribute('placeholder') || '';
    if (!labelText && inp.id) {
      const lbl = document.querySelector(`label[for="${CSS.escape(inp.id)}"]`);
      if (lbl) labelText = (lbl.innerText || '').trim();
    }
    return {
      tag: inp.tagName.toLowerCase(),
      type: inp.getAttribute('type') || 'text',
      name: inp.getAttribute('name') || '',
      id: inp.id || '',
      label: labelText.slice(0, 100),
      placeholder: (inp.getAttribute('placeholder') || '').slice(0, 100),
      visible: isVisible(inp),
      selector: cssHint(inp, inp.tagName.toLowerCase())
    };
  });

  const sw = document.documentElement.scrollWidth || 0;
  const hasViewportMeta = !!document.querySelector('meta[name="viewport"]');
  const responsiveOverflow = vw > 0 && sw > vw + 2;

  const adSelectors = [
    '[data-ad-slot]', '[data-test-ad]', '[data-staging-creative]',
    'ins.adsbygoogle', '.adsbygoogle', '[id*="google_ads"]',
    '[id*="ad-slot"]', '[class*="ad-slot"]', '[class*="ad-container"]',
    'iframe[src*="ad"]', 'iframe[id*="ad"]'
  ];
  let adPlacements = 0;
  let adVisible = 0;
  const seenAds = new Set();
  for (const sel of adSelectors) {
    try {
      document.querySelectorAll(sel).forEach(el => {
        if (!seenAds.has(el)) {
          seenAds.add(el);
          adPlacements++;
          if (isVisible(el)) adVisible++;
        }
      });
    } catch (_) {}
  }

  const bodyText = (document.body ? (document.body.innerText || '') : '').replace(/\\s+/g, ' ').trim();

  return {
    url,
    title,
    ready_state: readyState,
    viewport: { width: vw, height: vh },
    viewport_summary: `${vw}x${vh} meta=${hasViewportMeta ? 'yes' : 'no'}`,
    responsive_overflow: responsiveOverflow,
    scroll: { y: scrollY, height: scrollHeight },
    headings,
    sections_count: document.querySelectorAll('section, article, main, header, nav, footer').length,
    sections,
    buttons,
    links,
    inputs,
    forms_count: document.querySelectorAll('form').length,
    ad_placements_detected: adPlacements,
    ad_visible_count: adVisible,
    text_preview: bodyText.slice(0, 1800)
  };
}
"""


class PersistentBrowserEngine:
    """Keeps ONE Playwright Browser/BrowserContext/Page session alive across AI tool calls.

    Fixes premature browser/tab closing, preserves cookies & authorized state, blocks real
    third-party ad clicks, validates & binds sticky proxies into Playwright contexts,
    resolves accessible locators with stale-selector recovery, and streams live actions.
    """

    def __init__(
        self,
        *,
        headless: bool = True,
        block_third_party_ads: bool = True,
        on_action: Optional[Callable[[dict[str, Any]], Awaitable[None]]] = None,
        driver_factory: Optional[Callable[..., Any]] = None,
        proxy_manager: Optional[Any] = None,
        default_ip_check_url: str = "https://api.ipify.org?format=json",
        strict_proxy_fail_stop: bool = True,
    ) -> None:
        self.headless = headless
        self.block_third_party_ads = block_third_party_ads
        self.on_action = on_action
        self._driver_factory = driver_factory
        self.proxy_manager = proxy_manager
        self.default_ip_check_url = default_ip_check_url
        self.strict_proxy_fail_stop = strict_proxy_fail_stop

        self._playwright: Any = None
        self._browser: Any = None
        self._context: Any = None
        self._page: Any = None

        self._lock = asyncio.Lock()
        self.paused = False
        self.session_id: Optional[str] = None
        self.last_url: str = ""
        self.last_title: str = ""
        self.last_screenshot_file: Optional[str] = None
        self.blocked_ads_count: int = 0
        self.js_errors: list[str] = []
        self.network_errors: list[str] = []
        self.dialogs: list[str] = []
        self.action_log: list[dict[str, Any]] = []

        # Sticky session proxy state (never includes plaintext passwords/usernames)
        self.assigned_proxy_id: Optional[str] = None
        self.assigned_proxy_endpoint: Optional[str] = None
        self.proxy_connection_status: str = "UNVERIFIED"
        self.verified_exit_ip: Optional[str] = None
        self.last_ip_checked_at: Optional[str] = None
        self.proxy_error: Optional[str] = None
        self._active_proxy_cfg: Optional[dict[str, str]] = None
        self._active_session_record_id: Optional[str] = None
        self._reassigned_from_proxy_id: Optional[str] = None
        self._proxy_secrets: list[str] = []
        self._failed_proxy_ids: set[str] = set()
        self.failover_count: int = 0
        self.isolation_id: Optional[str] = None
        self.privacy_config: Any = None
        self.last_cleanup_report: Optional[dict[str, Any]] = None

    def _has_real_proxy_manager(self) -> bool:
        return self.proxy_manager is not None and hasattr(self.proxy_manager, "request_and_validate_proxy")

    def _redact(self, text: str) -> str:
        return redact_proxy_secrets(text or "", self._proxy_secrets)

    @staticmethod
    def _is_proxy_error_text(msg: str) -> bool:
        low = (msg or "").lower()
        return any(
            tok in low
            for tok in (
                "err_proxy",
                "err_tunnel",
                "407",
                "proxy auth",
                "proxy connection",
                "proxy server",
                "socks",
                "tunnel connection failed",
            )
        )

    @property
    def is_alive(self) -> bool:
        if self._page is None:
            return False
        if self._browser is not None:
            connected_fn = getattr(self._browser, "is_connected", None)
            if callable(connected_fn):
                try:
                    if not bool(connected_fn()):
                        return False
                except Exception:
                    return False
        closed_fn = getattr(self._page, "is_closed", None)
        if callable(closed_fn):
            try:
                return not bool(closed_fn())
            except Exception:
                return False
        return True

    def status_snapshot(self) -> dict[str, Any]:
        return {
            "alive": self.is_alive,
            "paused": self.paused,
            "session_id": self.session_id,
            "current_url": self.last_url,
            "title": self.last_title,
            "blocked_ads_count": self.blocked_ads_count,
            "last_screenshot_file": self.last_screenshot_file,
            "js_errors_count": len(self.js_errors),
            "network_errors_count": len(self.network_errors),
            "dialogs": self.dialogs[-5:],
            "recent_actions": self.action_log[:20],
            "proxy_id": self.assigned_proxy_id,
            "proxy_endpoint": self.assigned_proxy_endpoint,
            "proxy_connection_status": self.proxy_connection_status,
            "verified_exit_ip": self.verified_exit_ip,
            "last_ip_checked_at": self.last_ip_checked_at,
            "proxy_error": self.proxy_error,
            "failover_count": self.failover_count,
            "isolation_id": self.isolation_id,
            "last_cleanup_report": self.last_cleanup_report,
        }

    async def _emit(self, action_label: str, status: str, detail: str = "", extra: Optional[dict[str, Any]] = None) -> None:
        entry = {
            "timestamp": datetime.now().strftime("%H:%M:%S"),
            "action": action_label,
            "status": status,
            "detail": detail[:220],
            "url": self.last_url,
            "title": self.last_title,
            **(extra or {}),
        }
        self.action_log.insert(0, entry)
        del self.action_log[80:]
        if self.on_action:
            try:
                await self.on_action({"type": "browser_action", **entry})
            except Exception:
                pass

    async def _wait_if_paused(self) -> None:
        while self.paused:
            await asyncio.sleep(0.2)

    async def pause(self) -> dict[str, Any]:
        self.paused = True
        await self._emit("Browser paused", "PAUSED", "Execution paused by operator.")
        return self.status_snapshot()

    async def resume(self) -> dict[str, Any]:
        self.paused = False
        await self._emit("Browser resumed", "RESUMED", "Execution resumed.")
        return self.status_snapshot()

    async def _invoke_driver_factory(self, proxy_cfg: Optional[dict[str, str]]) -> Any:
        assert self._driver_factory is not None
        sig = inspect.signature(self._driver_factory)
        if sig.parameters:
            return await self._driver_factory(proxy_cfg)
        return await self._driver_factory()

    async def _prepare_sticky_proxy(
        self,
        *,
        proxy_id: Optional[str] = None,
        auto_assign_proxy: bool = True,
        verify_exit_ip: bool = False,
        ip_check_url: Optional[str] = None,
        target_url: str = "",
        exclude_ids: Optional[set[str]] = None,
        allow_local_test_endpoint: bool = False,
        auto_failover: bool = False,
    ) -> Optional[dict[str, str]]:
        # Sticky rule: if this session already validated & bound a proxy, keep it!
        if self._active_proxy_cfg is not None and self.assigned_proxy_id is not None and not proxy_id:
            return self._active_proxy_cfg

        if not self._has_real_proxy_manager():
            return None

        has_pool = len(self.proxy_manager.list_all()) > 0
        if not proxy_id and not (auto_assign_proxy and has_pool):
            return None

        self.proxy_connection_status = "VALIDATING"
        self.proxy_error = None
        await self._emit(
            "Validating proxy",
            "RUNNING",
            f"Validating proxy connectivity before starting browser ({proxy_id or 'auto'})",
        )
        excl = set(exclude_ids or set()) | set(self._failed_proxy_ids)
        max_attempts = max(1, min(8, len(self.proxy_manager.list_all()))) if auto_failover else 1
        last_exc: Optional[Exception] = None
        checked = None
        proxy_cfg = None
        for attempt in range(max_attempts):
            try:
                checked, proxy_cfg = await self.proxy_manager.request_and_validate_proxy(
                    preferred_proxy_id=proxy_id if attempt == 0 else None,
                    exclude_ids=excl,
                    verify_exit_ip=verify_exit_ip,
                    ip_check_url=ip_check_url or self.default_ip_check_url,
                    allow_local_test_endpoint=allow_local_test_endpoint,
                )
                if attempt > 0 and proxy_id:
                    self._reassigned_from_proxy_id = proxy_id
                    self.failover_count += 1
                    await self._emit("Proxy failover", "RUNNING", f"Auto-switched from failed proxy to {checked.endpoint}")
                break
            except Exception as exc:
                last_exc = exc
                if proxy_id and attempt == 0:
                    excl.add(proxy_id)
                    self._failed_proxy_ids.add(proxy_id)
                if not auto_failover:
                    break

        if checked is None:
            exc = last_exc or RuntimeError("Proxy validation failed.")
            self.assigned_proxy_id = proxy_id
            self.assigned_proxy_endpoint = None
            self._active_proxy_cfg = None
            self.verified_exit_ip = None
            self.proxy_connection_status = "FAILED"
            safe_err = self._redact(str(exc))[:180] or "Proxy validation failed."
            self.proxy_error = safe_err
            self.proxy_manager.record_session_proxy(
                session_id=self.session_id or f"pw-pre-{uuid.uuid4().hex[:8]}",
                source="playwright_browser",
                target_url=target_url,
                proxy_id=proxy_id,
                proxy_endpoint="validation_failed",
                connection_status="FAILED",
                reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                error_detail=safe_err,
                ended_at=datetime.now().isoformat(timespec="seconds"),
            )
            await self._emit("Proxy failed", "FAILED", safe_err)
            raise RuntimeError(f"Proxy connectivity validation failed before browser launch: {safe_err}") from exc

        self.assigned_proxy_id = checked.id
        self.assigned_proxy_endpoint = checked.endpoint
        self.proxy_connection_status = "CONNECTED"
        self.verified_exit_ip = checked.verified_exit_ip
        self.last_ip_checked_at = checked.last_ip_checked_at
        self.proxy_error = None
        self._active_proxy_cfg = proxy_cfg
        self._proxy_secrets = self.proxy_manager.get_proxy_secrets(checked.id)
        await self._emit(
            "Proxy connected",
            "SUCCESS",
            f"Verified {checked.endpoint}" + (f" (IP {checked.verified_exit_ip})" if checked.verified_exit_ip else ""),
        )
        return proxy_cfg

    async def ensure_started(
        self,
        *,
        proxy_id: Optional[str] = None,
        auto_assign_proxy: bool = True,
        verify_exit_ip: bool = False,
        ip_check_url: Optional[str] = None,
        target_url: str = "",
        allow_local_test_endpoint: bool = False,
        auto_failover: Optional[bool] = None,
        privacy_config: Optional[Any] = None,
    ) -> Any:
        if self.is_alive:
            return self._page

        effective_failover = (not self.strict_proxy_fail_stop) if auto_failover is None else bool(auto_failover)
        if privacy_config is not None:
            self.privacy_config = privacy_config

        proxy_cfg = await self._prepare_sticky_proxy(
            proxy_id=proxy_id,
            auto_assign_proxy=auto_assign_proxy,
            verify_exit_ip=verify_exit_ip,
            ip_check_url=ip_check_url,
            target_url=target_url,
            allow_local_test_endpoint=allow_local_test_endpoint,
            auto_failover=effective_failover,
        )

        if self._driver_factory is not None:
            pw, browser, context, page = await self._invoke_driver_factory(proxy_cfg)
            self._playwright = pw
            self._browser = browser
            self._context = context
            self._page = page
            self.isolation_id = f"iso-{uuid.uuid4().hex[:8]}"
        else:
            from playwright.async_api import async_playwright

            self._playwright = await async_playwright().start()
            self._browser = await self._playwright.chromium.launch(
                headless=self.headless,
                args=CHROMIUM_LAUNCH_ARGS,
            )
            if prepare_isolated_context_kwargs is not None:
                ctx_kwargs, iso_meta = prepare_isolated_context_kwargs(
                    self.privacy_config,
                    proxy_cfg=proxy_cfg,
                )
                self.isolation_id = iso_meta["isolation_id"]
            else:
                ctx_kwargs = {"viewport": {"width": 1280, "height": 800}}
                if proxy_cfg:
                    ctx_kwargs["proxy"] = proxy_cfg
                self.isolation_id = f"iso-{uuid.uuid4().hex[:8]}"
            self._context = await self._browser.new_context(**ctx_kwargs)
            if apply_permission_controls is not None and self.privacy_config is not None:
                await apply_permission_controls(self._context, getattr(self.privacy_config, "granted_permissions", []))
            self._page = await self._context.new_page()

        self.session_id = f"pw-{uuid.uuid4().hex[:8]}"
        self.js_errors.clear()
        self.network_errors.clear()
        self.dialogs.clear()

        if self._has_real_proxy_manager() and self.assigned_proxy_id and self.assigned_proxy_endpoint:
            self._active_session_record_id = f"{self.session_id}:{self.assigned_proxy_id}"
            self.proxy_manager.record_session_proxy(
                record_id=self._active_session_record_id,
                session_id=self.session_id,
                source="playwright_browser",
                target_url=target_url or self.last_url,
                proxy_id=self.assigned_proxy_id,
                proxy_endpoint=self.assigned_proxy_endpoint,
                connection_status=self.proxy_connection_status,
                verified_exit_ip=self.verified_exit_ip,
                reassigned_from_proxy_id=self._reassigned_from_proxy_id,
            )

        # Attach page listeners if supported by Playwright Page
        on_fn = getattr(self._page, "on", None)
        if callable(on_fn):
            try:
                on_fn("pageerror", lambda err: self.js_errors.append(str(err)[:160]))
                on_fn(
                    "response",
                    lambda resp: self.network_errors.append(f"HTTP {resp.status} {resp.url[:100]}")
                    if getattr(resp, "status", 200) >= 400
                    else None,
                )

                async def _on_dialog(dialog: Any) -> None:
                    msg = f"{getattr(dialog, 'type', 'dialog')}: {getattr(dialog, 'message', '')[:120]}"
                    self.dialogs.append(msg)
                    dismiss = getattr(dialog, "dismiss", None)
                    if callable(dismiss):
                        await dismiss()

                on_fn("dialog", lambda d: asyncio.create_task(_on_dialog(d)))
            except Exception:
                pass

        route_fn = getattr(self._page, "route", None)
        if callable(route_fn):
            async def handle_route(route: Any) -> None:
                req_url = getattr(getattr(route, "request", None), "url", "")
                if self.block_third_party_ads and req_url and _is_blocked_ad_url(req_url):
                    self.blocked_ads_count += 1
                    await route.abort()
                    return
                await route.continue_()

            try:
                await route_fn("**/*", handle_route)
            except Exception:
                pass

        return self._page

    async def _sync_page_meta(self) -> None:
        if not self.is_alive:
            return
        try:
            url_val = self._page.url
            self.last_url = str(url_val() if callable(url_val) else url_val or "")
        except Exception:
            pass
        try:
            title_val = self._page.title
            self.last_title = str(await title_val() if callable(title_val) else title_val or "")
        except Exception:
            pass

    async def _handle_session_proxy_failure(self, err_msg: str, target_url: str) -> None:
        safe_err = self._redact(err_msg)[:180] or "Proxy connection failed during browser session."
        self.proxy_connection_status = "FAILED"
        self.proxy_error = safe_err
        if self._has_real_proxy_manager() and self.assigned_proxy_id:
            self.proxy_manager.mark_proxy_failed_in_session(self.assigned_proxy_id, safe_err)
            self.proxy_manager.record_session_proxy(
                record_id=self._active_session_record_id or f"{self.session_id}:{self.assigned_proxy_id}",
                session_id=self.session_id or "playwright",
                source="playwright_browser",
                target_url=target_url or self.last_url,
                proxy_id=self.assigned_proxy_id,
                proxy_endpoint=self.assigned_proxy_endpoint or "unknown",
                connection_status="FAILED",
                verified_exit_ip=self.verified_exit_ip,
                reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                error_detail=safe_err,
                ended_at=datetime.now().isoformat(timespec="seconds"),
            )
        await self._emit("Proxy failed", "FAILED", safe_err)
        if self.strict_proxy_fail_stop:
            await self._close_locked(preserve_proxy_error=True)

    async def open_url(
        self,
        url: str,
        wait_until: str = "domcontentloaded",
        timeout_ms: int = 30000,
        proxy_id: Optional[str] = None,
        auto_assign_proxy: bool = True,
        verify_exit_ip: bool = False,
        ip_check_url: Optional[str] = None,
        allow_local_test_endpoint: bool = False,
        auto_failover: Optional[bool] = None,
        privacy_config: Optional[Any] = None,
    ) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            safe_url = _is_safe_public_or_staging_url(url)
            effective_failover = (not self.strict_proxy_fail_stop) if auto_failover is None else bool(auto_failover)
            await self._emit("Opening website", "RUNNING", safe_url)
            page = await self.ensure_started(
                proxy_id=proxy_id,
                auto_assign_proxy=auto_assign_proxy,
                verify_exit_ip=verify_exit_ip,
                ip_check_url=ip_check_url,
                target_url=safe_url,
                allow_local_test_endpoint=allow_local_test_endpoint,
                auto_failover=effective_failover,
                privacy_config=privacy_config,
            )
            await self._emit("Waiting for page", "RUNNING", f"Loading {safe_url} ({wait_until})")
            try:
                await page.goto(safe_url, wait_until=wait_until, timeout=max(3000, int(timeout_ms)))
            except Exception as exc:
                safe_err = self._redact(str(exc))
                if self.assigned_proxy_id and self._is_proxy_error_text(safe_err):
                    failed_id = self.assigned_proxy_id
                    self._failed_proxy_ids.add(failed_id)
                    await self._handle_session_proxy_failure(safe_err, safe_url)
                    if effective_failover and self._has_real_proxy_manager():
                        # Automatic resilient proxy failover: close failed context, validate next proxy, retry once!
                        await self._close_locked(preserve_proxy_error=False)
                        self._reassigned_from_proxy_id = failed_id
                        page = await self.ensure_started(
                            proxy_id=None,
                            auto_assign_proxy=True,
                            verify_exit_ip=verify_exit_ip,
                            ip_check_url=ip_check_url,
                            target_url=safe_url,
                            allow_local_test_endpoint=allow_local_test_endpoint,
                            auto_failover=True,
                            privacy_config=privacy_config,
                        )
                        self.failover_count += 1
                        await self._emit("Proxy failover", "RUNNING", f"Retrying {safe_url} on {self.assigned_proxy_endpoint}")
                        await page.goto(safe_url, wait_until=wait_until, timeout=max(3000, int(timeout_ms)))
                    else:
                        raise RuntimeError(f"Proxy failure stopped browser session: {safe_err}") from exc
                else:
                    raise
            try:
                await page.wait_for_load_state("load", timeout=5000)
            except Exception:
                pass
            await self._sync_page_meta()
            if self._has_real_proxy_manager() and self.assigned_proxy_id and self._active_session_record_id:
                self.proxy_manager.record_session_proxy(
                    record_id=self._active_session_record_id,
                    session_id=self.session_id or "playwright",
                    source="playwright_browser",
                    target_url=self.last_url or safe_url,
                    proxy_id=self.assigned_proxy_id,
                    proxy_endpoint=self.assigned_proxy_endpoint or "unknown",
                    connection_status=self.proxy_connection_status,
                    verified_exit_ip=self.verified_exit_ip,
                    reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                )
            await self._emit("Action successful", "SUCCESS", f"Opened {self.last_url} ({self.last_title})")
            return {
                "ok": True,
                "url": self.last_url,
                "title": self.last_title,
                "browser_alive": self.is_alive,
                "session_id": self.session_id,
                "isolation_id": self.isolation_id,
                "proxy_id": self.assigned_proxy_id,
                "proxy_endpoint": self.assigned_proxy_endpoint,
                "proxy_connection_status": self.proxy_connection_status,
                "verified_exit_ip": self.verified_exit_ip,
                "failover_count": self.failover_count,
            }

    async def verify_active_proxy_ip(
        self,
        ip_check_url: Optional[str] = None,
        allow_local_test_endpoint: bool = False,
    ) -> dict[str, Any]:
        """Verify the outgoing public IP of the currently assigned session proxy."""
        if not self._has_real_proxy_manager():
            raise RuntimeError("Proxy Manager is not attached to this browser engine.")
        if not self.assigned_proxy_id:
            raise ValueError("No proxy is currently assigned to the active browser session.")

        async def _pw_fetch(url: str, _cfg: dict[str, str]) -> str:
            if not self.is_alive or self._context is None or self._driver_factory is not None:
                raise RuntimeError("fallback_to_proxy_socket")
            new_page_fn = getattr(self._context, "new_page", None)
            if not callable(new_page_fn):
                raise RuntimeError("fallback_to_proxy_socket")
            p = await new_page_fn()
            try:
                await p.goto(url, wait_until="domcontentloaded", timeout=8000)
                return str(await p.inner_text("body"))
            finally:
                try:
                    await p.close()
                except Exception:
                    pass

        fetcher = _pw_fetch if (self.is_alive and self._driver_factory is None) else None
        try:
            res = await self.proxy_manager.verify_exit_ip(
                proxy_id=self.assigned_proxy_id,
                ip_check_url=ip_check_url or self.default_ip_check_url,
                playwright_fetcher=fetcher,
                allow_local_test_endpoint=allow_local_test_endpoint,
            )
        except Exception as exc:
            if "fallback_to_proxy_socket" in str(exc):
                res = await self.proxy_manager.verify_exit_ip(
                    proxy_id=self.assigned_proxy_id,
                    ip_check_url=ip_check_url or self.default_ip_check_url,
                    allow_local_test_endpoint=allow_local_test_endpoint,
                )
            else:
                raise

        if res.get("ok"):
            self.verified_exit_ip = res.get("verified_exit_ip")
            self.last_ip_checked_at = res.get("checked_at")
            self.proxy_connection_status = "CONNECTED"
            self.proxy_error = None
            if self._active_session_record_id:
                self.proxy_manager.record_session_proxy(
                    record_id=self._active_session_record_id,
                    session_id=self.session_id or "playwright",
                    source="playwright_browser",
                    target_url=self.last_url,
                    proxy_id=self.assigned_proxy_id,
                    proxy_endpoint=self.assigned_proxy_endpoint or "unknown",
                    connection_status="CONNECTED",
                    verified_exit_ip=self.verified_exit_ip,
                    reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                )
            await self._emit("Verified exit IP", "SUCCESS", f"Outgoing IP {self.verified_exit_ip} via {self.assigned_proxy_endpoint}")
        else:
            err = str(res.get("error") or "Exit IP verification failed.")
            await self._handle_session_proxy_failure(err, self.last_url)
        return res

    async def reassign_proxy(
        self,
        *,
        proxy_id: Optional[str] = None,
        strategy: str = "BEST_QUALITY",
        protocol: Optional[str] = None,
        country: Optional[str] = None,
        verify_exit_ip: bool = False,
        ip_check_url: Optional[str] = None,
        allow_local_test_endpoint: bool = False,
    ) -> dict[str, Any]:
        """Controlled proxy reassignment: validates replacement proxy BEFORE switching context."""
        if not self._has_real_proxy_manager():
            raise RuntimeError("Proxy Manager is not attached to this browser engine.")

        async with self._lock:
            old_proxy_id = self.assigned_proxy_id
            old_url = self.last_url
            strat_enum = (
                ProxySelectionStrategy(strategy)
                if ProxySelectionStrategy is not None
                else strategy
            )
            excl = {old_proxy_id} if (old_proxy_id and not proxy_id) else set()
            await self._emit("Reassigning proxy", "RUNNING", f"Validating replacement proxy ({proxy_id or strategy})")
            checked, proxy_cfg = await self.proxy_manager.request_and_validate_proxy(
                preferred_proxy_id=proxy_id,
                strategy=strat_enum,
                protocol=protocol,
                country=country,
                exclude_ids=excl,
                verify_exit_ip=verify_exit_ip,
                ip_check_url=ip_check_url or self.default_ip_check_url,
                allow_local_test_endpoint=allow_local_test_endpoint,
            )

            await self._close_locked(preserve_proxy_error=False)
            self._reassigned_from_proxy_id = old_proxy_id
            self.assigned_proxy_id = checked.id
            self.assigned_proxy_endpoint = checked.endpoint
            self.proxy_connection_status = "CONNECTED"
            self.verified_exit_ip = checked.verified_exit_ip
            self.last_ip_checked_at = checked.last_ip_checked_at
            self.proxy_error = None
            self._active_proxy_cfg = proxy_cfg
            self._proxy_secrets = self.proxy_manager.get_proxy_secrets(checked.id)

            page = await self.ensure_started(
                proxy_id=checked.id,
                auto_assign_proxy=False,
                target_url=old_url,
            )
            if old_url:
                try:
                    await page.goto(old_url, wait_until="domcontentloaded", timeout=20000)
                    await self._sync_page_meta()
                except Exception as exc:
                    safe_err = self._redact(str(exc))
                    await self._handle_session_proxy_failure(safe_err, old_url)
                    raise RuntimeError(f"Reassigned proxy failed navigating to {old_url}: {safe_err}") from exc

            await self._emit(
                "Proxy reassigned",
                "SUCCESS",
                f"Switched session proxy to {checked.endpoint}"
                + (f" (IP {checked.verified_exit_ip})" if checked.verified_exit_ip else ""),
            )
            return self.status_snapshot()

    async def wait(self, seconds: float) -> dict[str, Any]:
        secs = max(0.1, min(30.0, float(seconds)))
        await self._emit("Waiting", "RUNNING", f"Waiting {secs:.1f}s")
        end_t = time.perf_counter() + secs
        while time.perf_counter() < end_t:
            await self._wait_if_paused()
            await asyncio.sleep(min(0.25, max(0.05, end_t - time.perf_counter())))
        await self._sync_page_meta()
        await self._emit("Action successful", "SUCCESS", f"Waited {secs:.1f}s")
        return {"ok": True, "waited_seconds": secs, "url": self.last_url}

    async def _find_best_locator(self, page: Any, selector: str, timeout_ms: int = 5000) -> tuple[Any, str]:
        """Prefer accessible locators, text & labels when raw CSS selector isn't matched."""
        raw = (selector or "").strip()
        if not raw:
            raise ValueError("Selector or accessible text is required.")

        candidates: list[tuple[str, Any]] = []
        looks_css_or_xpath = (
            raw.startswith(("#", ".", "[", "//", "xpath=", "css="))
            or ">" in raw
            or "=" in raw
        )

        if looks_css_or_xpath:
            candidates.append((f"locator({raw})", page.locator(raw).first))

        # Accessible locators (button, link, label, placeholder, text)
        clean_name = raw.strip("\"' ")
        if clean_name:
            rx = re.compile(re.escape(clean_name), re.IGNORECASE)
            if hasattr(page, "get_by_role"):
                candidates.append((f"role=button[name~={clean_name}]", page.get_by_role("button", name=rx).first))
                candidates.append((f"role=link[name~={clean_name}]", page.get_by_role("link", name=rx).first))
            if hasattr(page, "get_by_label"):
                candidates.append((f"label~={clean_name}", page.get_by_label(rx).first))
            if hasattr(page, "get_by_placeholder"):
                candidates.append((f"placeholder~={clean_name}", page.get_by_placeholder(rx).first))
            if hasattr(page, "get_by_text"):
                candidates.append((f"text~={clean_name}", page.get_by_text(rx).first))

        if not looks_css_or_xpath:
            candidates.append((f"locator({raw})", page.locator(raw).first))

        per_try = max(400, min(2000, int(timeout_ms // max(1, len(candidates)))))
        for strategy_label, loc in candidates:
            try:
                cnt = await loc.count()
                if cnt > 0:
                    try:
                        await loc.wait_for(state="visible", timeout=per_try)
                    except Exception:
                        pass
                    return loc, strategy_label
            except Exception:
                continue

        raise ValueError(f"Element not found for '{raw}' across accessible & CSS locators.")

    async def _run_with_selector_recovery(
        self,
        action_name: str,
        selector: str,
        timeout_ms: int,
        op: Callable[[Any, str], Awaitable[Any]],
    ) -> tuple[Any, str]:
        if not self.is_alive:
            raise RuntimeError("No active browser session. Call open_url first.")
        if _is_blocked_ad_target(selector):
            raise ValueError(f"Policy blocked interaction with third-party ad selector '{selector}'.")
        if IvtSafetyDefense is not None:
            IvtSafetyDefense.check_text_or_selector(selector, context="selector")

        last_err: Optional[Exception] = None
        for attempt in range(1, 3):
            try:
                loc, used_strategy = await self._find_best_locator(self._page, selector, timeout_ms=timeout_ms)
                res = await op(loc, used_strategy)
                return res, used_strategy
            except ValueError as exc:
                if "Policy blocked" in str(exc) or "policy blocked" in str(exc):
                    raise
                last_err = exc
            except Exception as exc:
                last_err = exc

            if attempt < 2:
                await self._emit("Retrying action", "RETRY", f"{action_name} retrying '{selector}' after DOM re-inspect")
                await asyncio.sleep(0.6)
                await self._sync_page_meta()

        await self._emit("Action failed", "FAILED", f"{action_name}({selector}): {last_err}")
        raise RuntimeError(f"{action_name} failed for '{selector}': {last_err}")

    async def wait_for_element(self, selector: str, timeout_ms: int = 10000) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            await self._emit("Waiting for element", "RUNNING", selector)

            async def _op(loc: Any, strategy: str) -> bool:
                await loc.wait_for(state="visible", timeout=max(500, int(timeout_ms)))
                return True

            _, used = await self._run_with_selector_recovery("wait_for_element", selector, timeout_ms, _op)
            await self._emit("Action successful", "SUCCESS", f"Visible: {selector} via {used}")
            return {"ok": True, "selector": selector, "matched_via": used, "url": self.last_url}

    async def scroll_down(self, amount: int = 600) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session. Call open_url first.")
            px = max(100, min(5000, int(amount)))
            await self._emit("Scrolling", "RUNNING", f"Scrolling down {px}px")
            metrics = await self._page.evaluate(
                """(dy) => {
                  window.scrollBy({ top: dy, behavior: 'smooth' });
                  const h = Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement ? document.documentElement.scrollHeight : 0);
                  return { y: window.scrollY || 0, height: h, innerHeight: window.innerHeight || 800 };
                }""",
                px,
            )
            await asyncio.sleep(0.35)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Scrolled down {px}px (y={metrics.get('y')})")
            return {
                "ok": True,
                "direction": "down",
                "amount_px": px,
                "scroll_y": (metrics or {}).get("y", 0),
                **(metrics or {}),
                "url": self.last_url,
            }

    async def scroll_up(self, amount: int = 600) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session. Call open_url first.")
            px = max(100, min(5000, int(amount)))
            await self._emit("Scrolling", "RUNNING", f"Scrolling up {px}px")
            metrics = await self._page.evaluate(
                """(dy) => {
                  window.scrollBy({ top: -dy, behavior: 'smooth' });
                  const h = Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement ? document.documentElement.scrollHeight : 0);
                  return { y: window.scrollY || 0, height: h, innerHeight: window.innerHeight || 800 };
                }""",
                px,
            )
            await asyncio.sleep(0.3)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Scrolled up {px}px (y={metrics.get('y')})")
            return {
                "ok": True,
                "direction": "up",
                "amount_px": px,
                "scroll_y": (metrics or {}).get("y", 0),
                **(metrics or {}),
                "url": self.last_url,
            }

    async def scroll_to_element(self, selector: str) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            await self._emit("Scrolling", "RUNNING", f"Scrolling to {selector}")

            async def _op(loc: Any, strategy: str) -> bool:
                await loc.scroll_into_view_if_needed(timeout=5000)
                return True

            _, used = await self._run_with_selector_recovery("scroll_to_element", selector, 6000, _op)
            await self._emit("Action successful", "SUCCESS", f"Scrolled to {selector}")
            return {"ok": True, "selector": selector, "matched_via": used, "url": self.last_url}

    async def click(self, selector: str, wait_for_nav: bool = True, confirm_sensitive: bool = False) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if is_sensitive_submit_target(selector) and not confirm_sensitive:
                raise ValueError(f"Confirmation required before clicking sensitive control '{selector}'.")

            prev_url = self.last_url
            await self._emit("Clicking button", "RUNNING", selector)

            async def _op(loc: Any, strategy: str) -> dict[str, str]:
                # Double-check element href/text before clicking to block ad links
                try:
                    href = str(await loc.get_attribute("href") or "")
                    txt = str(await loc.inner_text() or "")
                except Exception:
                    href, txt = "", ""
                if _is_blocked_ad_target(txt, href):
                    raise ValueError(f"Policy blocked clicking advertising element '{selector}'.")
                if is_sensitive_submit_target(txt) and not confirm_sensitive:
                    raise ValueError(f"Confirmation required before submitting purchase/payment button '{txt}'.")
                await loc.scroll_into_view_if_needed(timeout=4000)
                await loc.click(timeout=7000)
                return {"href": href, "text": txt[:100]}

            meta, used = await self._run_with_selector_recovery("click", selector, 8000, _op)
            if wait_for_nav:
                await self._emit("Waiting for navigation", "RUNNING", f"After click on {selector}")
                try:
                    await self._page.wait_for_load_state("domcontentloaded", timeout=5000)
                except Exception:
                    pass
                await asyncio.sleep(0.25)
            await self._sync_page_meta()
            navigated = self.last_url != prev_url
            await self._emit(
                "Action successful",
                "SUCCESS",
                f"Clicked '{selector}' -> {self.last_url}" + (" (navigated)" if navigated else ""),
            )
            return {
                "ok": True,
                "selector": selector,
                "matched_via": used,
                "clicked_text": meta.get("text", ""),
                "navigated": navigated,
                "url": self.last_url,
                "title": self.last_title,
            }

    async def double_click(self, selector: str) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            await self._emit("Clicking button", "RUNNING", f"Double-click {selector}")

            async def _op(loc: Any, strategy: str) -> bool:
                await loc.scroll_into_view_if_needed(timeout=4000)
                await loc.dblclick(timeout=7000)
                return True

            _, used = await self._run_with_selector_recovery("double_click", selector, 8000, _op)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Double-clicked '{selector}'")
            return {"ok": True, "selector": selector, "matched_via": used, "url": self.last_url}

    async def type_text(self, selector: str, text: str, delay_ms: int = 25) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if _is_blocked_ad_target(selector):
                raise ValueError(f"Policy blocked typing into third-party ad selector '{selector}'.")
            await self._emit("Typing text", "RUNNING", f"{selector} <- {len(text)} chars")

            async def _op(loc: Any, strategy: str) -> bool:
                await loc.scroll_into_view_if_needed(timeout=4000)
                await loc.click(timeout=5000)
                await loc.type(text, delay=max(0, min(200, int(delay_ms))))
                return True

            _, used = await self._run_with_selector_recovery("type_text", selector, 8000, _op)
            await self._emit("Action successful", "SUCCESS", f"Typed {len(text)} chars into {selector}")
            return {"ok": True, "selector": selector, "matched_via": used, "chars": len(text)}

    async def fill_input(self, selector: str, text: str) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if _is_blocked_ad_target(selector):
                raise ValueError(f"Policy blocked filling third-party ad selector '{selector}'.")
            await self._emit("Typing text", "RUNNING", f"Filling {selector}")

            async def _op(loc: Any, strategy: str) -> bool:
                await loc.scroll_into_view_if_needed(timeout=4000)
                await loc.fill(text, timeout=7000)
                return True

            _, used = await self._run_with_selector_recovery("fill_input", selector, 8000, _op)
            await self._emit("Action successful", "SUCCESS", f"Filled {selector}")
            return {"ok": True, "selector": selector, "matched_via": used, "chars": len(text)}

    async def press_key(self, key: str) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session. Call open_url first.")
            await self._emit("Pressing key", "RUNNING", key)
            await self._page.keyboard.press(key)
            await asyncio.sleep(0.2)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Pressed {key}")
            return {"ok": True, "key": key, "url": self.last_url, "title": self.last_title}

    async def go_back(self) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session.")
            await self._emit("Navigating back", "RUNNING", f"From {self.last_url}")
            await self._page.go_back(wait_until="domcontentloaded", timeout=15000)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Navigated back -> {self.last_url}")
            return {"ok": True, "url": self.last_url, "title": self.last_title}

    async def go_forward(self) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session.")
            await self._emit("Navigating forward", "RUNNING", f"From {self.last_url}")
            await self._page.go_forward(wait_until="domcontentloaded", timeout=15000)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Navigated forward -> {self.last_url}")
            return {"ok": True, "url": self.last_url, "title": self.last_title}

    async def refresh_page(self) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session.")
            await self._emit("Refreshing page", "RUNNING", self.last_url)
            await self._page.reload(wait_until="domcontentloaded", timeout=20000)
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Refreshed {self.last_url}")
            return {"ok": True, "url": self.last_url, "title": self.last_title}

    async def take_screenshot(self, name: str = "browser_qa", full_page: bool = False) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session.")
            await self._emit("Taking screenshot", "RUNNING", name)
            SCREENSHOTS_DIR.mkdir(parents=True, exist_ok=True)
            safe_prefix = re.sub(r"[^a-zA-Z0-9_-]+", "_", name).strip("_")[:32] or "browser"
            filename = f"{safe_prefix}_{uuid.uuid4().hex[:8]}.png"
            target = SCREENSHOTS_DIR / filename
            await self._page.screenshot(path=str(target), full_page=bool(full_page))
            self.last_screenshot_file = filename
            await self._emit("Action successful", "SUCCESS", f"Captured {filename}", {"screenshot_file": filename})
            return {
                "ok": True,
                "screenshot_file": filename,
                "screenshot_url": f"/api/lab/screenshots/{filename}",
                "url": self.last_url,
            }

    async def inspect_page(self) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session.")
            await self._emit("Inspecting page", "RUNNING", self.last_url)
            data = await self._page.evaluate(JS_INSPECT_DOM)
            await self._sync_page_meta()
            if isinstance(data, dict):
                data["js_errors"] = list(self.js_errors[-10:])
                data["network_errors"] = list(self.network_errors[-10:])
                data["dialogs"] = list(self.dialogs[-5:])
                data["browser_alive"] = True
            await self._emit(
                "Action successful",
                "SUCCESS",
                f"Inspected {self.last_url}: {data.get('sections_count', 0)} sections, "
                f"{len(data.get('links', []))} links, {len(data.get('buttons', []))} buttons",
            )
            return {"ok": True, **(data if isinstance(data, dict) else {})}

    async def get_current_url(self) -> dict[str, Any]:
        if not self.is_alive:
            raise RuntimeError("No active browser session.")
        await self._sync_page_meta()
        return {"ok": True, "url": self.last_url, "browser_alive": True}

    async def get_page_title(self) -> dict[str, Any]:
        if not self.is_alive:
            raise RuntimeError("No active browser session.")
        await self._sync_page_meta()
        return {"ok": True, "title": self.last_title, "url": self.last_url}

    async def extract_page_content(self, max_chars: int = 4000) -> dict[str, Any]:
        async with self._lock:
            await self._wait_if_paused()
            if not self.is_alive:
                raise RuntimeError("No active browser session.")
            await self._emit("Inspecting page", "RUNNING", f"Extracting content from {self.last_url}")
            cap = max(200, min(15000, int(max_chars)))
            res = await self._page.evaluate(
                """(cap) => {
                  const headings = Array.from(document.querySelectorAll('h1, h2, h3'))
                    .map(h => (h.innerText || '').trim())
                    .filter(Boolean)
                    .slice(0, 20);
                  const text = (document.body ? (document.body.innerText || '') : '').replace(/\\s+/g, ' ').trim().slice(0, cap);
                  return { title: document.title || '', url: window.location.href || '', headings, text };
                }""",
                cap,
            )
            await self._sync_page_meta()
            await self._emit("Action successful", "SUCCESS", f"Extracted {len((res or {}).get('text', ''))} chars")
            return {"ok": True, **(res or {})}

    async def find_links(self) -> dict[str, Any]:
        info = await self.inspect_page()
        links = info.get("links") or []
        return {"ok": True, "url": self.last_url, "count": len(links), "links": links}

    async def find_buttons(self) -> dict[str, Any]:
        info = await self.inspect_page()
        buttons = info.get("buttons") or []
        return {"ok": True, "url": self.last_url, "count": len(buttons), "buttons": buttons}

    async def _close_locked(self, preserve_proxy_error: bool = False) -> bool:
        self.paused = False
        closed_any = self.is_alive
        if self._context is not None and clear_context_state is not None:
            try:
                self.last_cleanup_report = await clear_context_state(self._context, self._page)
            except Exception:
                pass
        if self._has_real_proxy_manager() and self._active_session_record_id and self.assigned_proxy_id and not preserve_proxy_error:
            self.proxy_manager.record_session_proxy(
                record_id=self._active_session_record_id,
                session_id=self.session_id or "playwright",
                source="playwright_browser",
                target_url=self.last_url,
                proxy_id=self.assigned_proxy_id,
                proxy_endpoint=self.assigned_proxy_endpoint or "unknown",
                connection_status=self.proxy_connection_status,
                verified_exit_ip=self.verified_exit_ip,
                reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                ended_at=datetime.now().isoformat(timespec="seconds"),
            )
        for obj_name in ("_page", "_context", "_browser", "_playwright"):
            obj = getattr(self, obj_name, None)
            setattr(self, obj_name, None)
            if obj is not None:
                for m_name in ("close", "stop"):
                    fn = getattr(obj, m_name, None)
                    if callable(fn):
                        try:
                            await fn()
                        except Exception:
                            pass
                        break
        self.session_id = None
        self._active_proxy_cfg = None
        self._active_session_record_id = None
        self._reassigned_from_proxy_id = None
        if not preserve_proxy_error:
            self.assigned_proxy_id = None
            self.assigned_proxy_endpoint = None
            self.proxy_connection_status = "UNVERIFIED"
            self.verified_exit_ip = None
            self.last_ip_checked_at = None
            self.proxy_error = None
            self._proxy_secrets = []
        return closed_any

    async def close_browser(self, preserve_proxy_error: bool = False) -> dict[str, Any]:
        async with self._lock:
            closed_any = await self._close_locked(preserve_proxy_error=preserve_proxy_error)
            await self._emit("Browser closed", "CLOSED", "Playwright browser session closed cleanly.")
            return {
                "ok": True,
                "closed": closed_any,
                "browser_alive": False,
                "cleanup_report": self.last_cleanup_report,
            }
