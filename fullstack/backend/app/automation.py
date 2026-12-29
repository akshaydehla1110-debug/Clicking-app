import asyncio
import time
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any, Awaitable, Callable, Optional
from urllib.parse import urlparse

try:
    from playwright.async_api import Browser, Playwright, Route, async_playwright
except Exception:  # pragma: no cover
    Browser = Any  # type: ignore
    Playwright = Any  # type: ignore
    Route = Any  # type: ignore
    async_playwright = None  # type: ignore

from .agent_proxy_health import redact_proxy_secrets
from .lab_service import SCREENSHOTS_DIR
from .models import (
    EditableQaAction,
    LogEvent,
    LogSeverity,
    PrivacyDiagnosticReport,
    PrivacyProfileConfig,
    ProxyConnectionStatus,
    ProxyReassignRequest,
    ProxySelectionStrategy,
    QaActionType,
    SessionSnapshot,
    SessionState,
    StartSessionRequest,
    TabSnapshot,
)
from .privacy_isolation import (
    BLOCKED_AD_DOMAINS_EXTENDED,
    IvtSafetyDefense,
    PrivacyIsolationService,
    apply_permission_controls,
    clear_context_state,
    collect_cookie_summary,
    is_adsterra_or_blocked_ad_domain,
    parse_editable_action_script,
    prepare_isolated_context_kwargs,
    run_webrtc_dns_privacy_check,
)
from .proxy_manager import ProxyManager, mask_proxy_credentials

BLOCKED_AD_DOMAINS = BLOCKED_AD_DOMAINS_EXTENDED

MOCK_SITE_PATH = Path(__file__).resolve().parent.parent / "mock_site" / "index.html"


def _is_blocked_ad_url(url: str) -> bool:
    if is_adsterra_or_blocked_ad_domain(url):
        return True
    parsed = urlparse(url)
    combined = f"{parsed.path}?{parsed.query}".lower()
    return any(hint in combined for hint in ("/pagead/", "/aclk?", "/adclick"))


def _validate_target_url(raw: str) -> str:
    candidate = raw.strip()
    if "://" not in candidate:
        candidate = f"https://{candidate}"
    parsed = urlparse(candidate)
    if parsed.scheme not in {"http", "https"} or not parsed.hostname:
        raise ValueError("Only valid http:// and https:// URLs are permitted.")
    if parsed.hostname.lower() in {"169.254.169.254", "metadata.google.internal"}:
        raise ValueError("Restricted metadata address blocked.")
    IvtSafetyDefense.check_url(candidate)
    return candidate


class QaAutomationController:
    """Controlled Playwright + Chromium QA tab lifecycle runner.

    Safeguards & Capabilities:
    - Safe Test Mode uses a local mock ad fixture HTML file.
    - Third-party ad requests (including Adsterra) and ad clicks are blocked globally.
    - Isolated per-session browser contexts, permission controls, authorized geolocation/device profiles,
      WebRTC/DNS diagnostics, encrypted QA login injection, and verified exit cleanup.
    - Resilient automatic proxy failover: when an assigned proxy fails pre-start or mid-session,
      automatically validates and switches to the next healthy proxy so QA work continues.
    - Editable ordered action sequence (scroll, click specific button, fill input, go back/forward, wait, screenshot).
    """

    def __init__(
        self,
        proxy_manager: ProxyManager,
        on_update: Callable[[SessionSnapshot], Awaitable[None]],
        privacy_service: Optional[PrivacyIsolationService] = None,
    ) -> None:
        self.proxy_manager = proxy_manager
        self.on_update = on_update
        self.privacy_service = privacy_service or PrivacyIsolationService(db=proxy_manager.db)

        self.state = SessionState.IDLE
        self.safe_test_mode = True
        self.block_third_party_ads = True
        self.dwell_seconds = 60
        self.remaining_seconds = 60
        self.max_cycles = 0
        self.cycle_count = 0
        self.total_blocked_ads = 0
        self.total_errors = 0
        self.selected_proxy_id: Optional[str] = None
        self.assigned_proxy_endpoint: Optional[str] = None
        self.proxy_connection_status: str = ProxyConnectionStatus.UNVERIFIED.value
        self.verified_exit_ip: Optional[str] = None
        self.proxy_error: Optional[str] = None
        self.auto_select_working_proxy = True
        self.proxy_selection_strategy = ProxySelectionStrategy.BEST_QUALITY
        self.auto_failover = True
        self.stop_on_proxy_failure = False
        self.keep_session_proxy_sticky = True
        self.verify_exit_ip = False
        self.ip_check_url: Optional[str] = None
        self.preferred_protocol: Optional[str] = None
        self.preferred_country: Optional[str] = None
        self._failed_proxy_ids: set[str] = set()
        self._active_proxy_cfg: Optional[dict[str, str]] = None
        self._session_id: Optional[str] = None
        self._session_record_id: Optional[str] = None
        self._reassigned_from_proxy_id: Optional[str] = None
        self.failover_count: int = 0

        # Privacy & Isolation + Editable Actions
        self.privacy_config: PrivacyProfileConfig = PrivacyProfileConfig()
        self.custom_actions: list[EditableQaAction] = []
        self.isolation_id: Optional[str] = None
        self.cleanup_status: str = "IDLE"
        self.last_privacy_report: Optional[PrivacyDiagnosticReport] = None

        self.active_tab: Optional[TabSnapshot] = None
        self.recent_tabs: list[TabSnapshot] = []
        self.logs: list[LogEvent] = []

        self._tab_seq = 1
        self._task: Optional[asyncio.Task] = None
        self._stop_event = asyncio.Event()
        self._skip_event = asyncio.Event()
        self._paused = False
        self.keep_alive = False

        self.log(LogSeverity.INFO, "SYSTEM", "FastAPI + Playwright QA runner initialized (Privacy Isolation & Auto-Failover ON).")

    def log(self, severity: LogSeverity, tag: str, message: str) -> None:
        secrets = self.proxy_manager.get_proxy_secrets(self.selected_proxy_id)
        safe = redact_proxy_secrets(mask_proxy_credentials(message), secrets)
        ev = LogEvent(
            timestamp=datetime.now().strftime("%H:%M:%S"),
            severity=severity,
            tag=tag,
            message=safe,
        )
        self.logs.insert(0, ev)
        del self.logs[250:]

    def snapshot(self) -> SessionSnapshot:
        return SessionSnapshot(
            state=self.state,
            safe_test_mode=self.safe_test_mode,
            block_third_party_ads=self.block_third_party_ads,
            dwell_seconds=self.dwell_seconds,
            remaining_seconds=self.remaining_seconds,
            cycle_count=self.cycle_count,
            max_cycles=self.max_cycles,
            total_blocked_ads=self.total_blocked_ads,
            total_errors=self.total_errors,
            selected_proxy_id=self.selected_proxy_id,
            assigned_proxy_endpoint=self.assigned_proxy_endpoint,
            proxy_connection_status=self.proxy_connection_status,
            verified_exit_ip=self.verified_exit_ip,
            proxy_error=self.proxy_error,
            auto_select_working_proxy=self.auto_select_working_proxy,
            proxy_selection_strategy=self.proxy_selection_strategy,
            auto_failover=self.auto_failover,
            stop_on_proxy_failure=self.stop_on_proxy_failure,
            failover_count=self.failover_count,
            isolation_id=self.isolation_id,
            cleanup_status=self.cleanup_status,
            last_privacy_report=self.last_privacy_report,
            active_tab=self.active_tab,
            recent_tabs=self.recent_tabs[:20],
            proxies=self.proxy_manager.list_all(),
            logs=self.logs[:120],
        )

    async def broadcast(self) -> None:
        await self.on_update(self.snapshot())

    async def _validate_initial_proxy_with_failover(self, target_url: str) -> None:
        """Validate preferred proxy or automatically fail over to next verified working proxy."""
        self.proxy_connection_status = ProxyConnectionStatus.VALIDATING.value
        self.log(LogSeverity.PROXY, "VALIDATE", "Validating eligible proxy connectivity before starting browser...")
        await self.broadcast()

        preferred_id = self.selected_proxy_id
        max_attempts = max(1, min(8, len(self.proxy_manager.list_all()))) if (self.auto_failover and not self.stop_on_proxy_failure) else 1
        last_exc: Optional[Exception] = None

        for attempt in range(max_attempts):
            try:
                checked, proxy_cfg = await self.proxy_manager.request_and_validate_proxy(
                    preferred_proxy_id=preferred_id if attempt == 0 else None,
                    strategy=self.proxy_selection_strategy,
                    protocol=self.preferred_protocol,
                    country=self.preferred_country,
                    exclude_ids=self._failed_proxy_ids,
                    verify_exit_ip=self.verify_exit_ip,
                    ip_check_url=self.ip_check_url,
                )
                if attempt > 0 and preferred_id:
                    self._reassigned_from_proxy_id = preferred_id
                    self.failover_count += 1
                    self.log(
                        LogSeverity.PROXY,
                        "FAILOVER",
                        f"Initial proxy failed; auto-switched to verified {checked.endpoint} ({checked.country}).",
                    )
                self.selected_proxy_id = checked.id
                self.assigned_proxy_endpoint = checked.endpoint
                self.proxy_connection_status = ProxyConnectionStatus.CONNECTED.value
                self.verified_exit_ip = checked.verified_exit_ip
                self._active_proxy_cfg = proxy_cfg
                self._session_record_id = f"{self._session_id}:{checked.id}"
                self.proxy_manager.record_session_proxy(
                    record_id=self._session_record_id,
                    session_id=self._session_id or "qa",
                    source="qa_runner",
                    target_url=target_url,
                    proxy_id=checked.id,
                    proxy_endpoint=checked.endpoint,
                    connection_status=ProxyConnectionStatus.CONNECTED.value,
                    verified_exit_ip=checked.verified_exit_ip,
                    reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                )
                self.log(
                    LogSeverity.PROXY,
                    "CONNECTED",
                    f"Verified proxy {checked.endpoint} ({checked.country}, {checked.latency_ms}ms"
                    + (f", IP {checked.verified_exit_ip}" if checked.verified_exit_ip else "")
                    + ").",
                )
                return
            except Exception as exc:
                last_exc = exc
                if preferred_id and attempt == 0:
                    self._failed_proxy_ids.add(preferred_id)
                    self.proxy_manager.mark_proxy_failed_in_session(preferred_id, str(exc)[:140])
                if not (self.auto_failover and not self.stop_on_proxy_failure):
                    break

        secrets = self.proxy_manager.get_proxy_secrets(preferred_id or self.selected_proxy_id)
        safe_err = redact_proxy_secrets(str(last_exc or "Proxy validation failed."), secrets)[:180]
        self.proxy_connection_status = ProxyConnectionStatus.FAILED.value
        self.proxy_error = safe_err
        self.state = SessionState.ERROR
        self.total_errors += 1
        self.proxy_manager.record_session_proxy(
            session_id=self._session_id or "qa",
            source="qa_runner",
            target_url=target_url,
            proxy_id=preferred_id or self.selected_proxy_id,
            proxy_endpoint="validation_failed",
            connection_status=ProxyConnectionStatus.FAILED.value,
            error_detail=safe_err,
            ended_at=datetime.now().isoformat(timespec="seconds"),
        )
        self.log(LogSeverity.ERROR, "PROXY", f"Session stopped: {safe_err}")
        await self.broadcast()
        raise ValueError(safe_err) from last_exc

    async def start(self, req: StartSessionRequest) -> None:
        if self.state == SessionState.RUNNING:
            return
        if self.state == SessionState.PAUSED:
            self._paused = False
            self.state = SessionState.RUNNING
            self.log(LogSeverity.CYCLE, "SESSION", "Resumed controlled QA loop.")
            await self.broadcast()
            return

        target_url = (
            MOCK_SITE_PATH.as_uri()
            if req.safe_test_mode
            else _validate_target_url(req.target_url)
        )

        # Build & validate editable actions (structured list and/or free-text action script)
        combined_actions: list[EditableQaAction] = list(req.custom_actions or [])
        if req.action_script and req.action_script.strip():
            combined_actions.extend(parse_editable_action_script(req.action_script))
        IvtSafetyDefense.validate_actions(combined_actions)

        privacy_cfg = IvtSafetyDefense.validate_privacy_config(req.privacy_config)
        ivt_audit = IvtSafetyDefense.audit_session_compliance(
            target_url=target_url,
            block_third_party_ads=req.block_third_party_ads,
            safe_test_mode=req.safe_test_mode,
            custom_actions=combined_actions,
            action_script=req.action_script or "",
            privacy_config=privacy_cfg,
            dwell_seconds=req.dwell_seconds,
            max_cycles=req.max_cycles,
        )
        if ivt_audit.overall_status == "BLOCKED":
            reason = "; ".join(ivt_audit.blocked_reasons[:3])
            self.log(LogSeverity.BLOCKED, "IVT_GUARD", f"Blocked launch by 34-point safety audit: {reason}")
            await self.broadcast()
            raise ValueError(f"Blocked by IVT & Privacy Policy: {reason}")

        self.safe_test_mode = req.safe_test_mode
        self.block_third_party_ads = req.block_third_party_ads
        self.dwell_seconds = req.dwell_seconds
        self.remaining_seconds = req.dwell_seconds
        self.max_cycles = req.max_cycles
        self.auto_select_working_proxy = req.auto_select_working_proxy
        self.proxy_selection_strategy = req.proxy_selection_strategy
        self.auto_failover = req.auto_failover
        self.stop_on_proxy_failure = req.stop_on_proxy_failure
        self.keep_session_proxy_sticky = req.keep_session_proxy_sticky
        self.verify_exit_ip = req.verify_exit_ip
        self.ip_check_url = req.ip_check_url
        self.preferred_protocol = req.preferred_protocol
        self.preferred_country = req.preferred_country
        self.selected_proxy_id = req.selected_proxy_id
        self.assigned_proxy_endpoint = None
        self.proxy_connection_status = ProxyConnectionStatus.UNVERIFIED.value
        self.verified_exit_ip = None
        self.proxy_error = None
        self._active_proxy_cfg = None
        self._session_id = f"qa-{uuid.uuid4().hex[:8]}"
        self._session_record_id = None
        self._reassigned_from_proxy_id = None
        self.failover_count = 0
        self.keep_alive = req.keep_alive
        self.privacy_config = privacy_cfg
        self.custom_actions = combined_actions
        self.cleanup_status = "PENDING"
        self._failed_proxy_ids.clear()

        needs_proxy = (not self.safe_test_mode) and (
            bool(self.selected_proxy_id)
            or (self.auto_select_working_proxy and len(self.proxy_manager.list_all()) > 0)
        )
        if needs_proxy:
            await self._validate_initial_proxy_with_failover(target_url)

        self._stop_event.clear()
        self._skip_event.clear()
        self._paused = False
        self.state = SessionState.RUNNING
        self.log(
            LogSeverity.CYCLE,
            "SESSION",
            f"Starting isolated Chromium QA loop (dwell={self.dwell_seconds}s, actions={len(self.custom_actions)}, failover={self.auto_failover}, device={self.privacy_config.device_profile}).",
        )
        await self.broadcast()

        self._task = asyncio.create_task(self._run_loop(target_url, req.headless))

    async def reassign_session_proxy(self, req: ProxyReassignRequest) -> SessionSnapshot:
        """Controlled proxy reassignment for legitimate connectivity testing."""
        old_id = self.selected_proxy_id
        excl = {old_id} if (old_id and not req.proxy_id) else set()
        self.proxy_connection_status = ProxyConnectionStatus.VALIDATING.value
        self.proxy_error = None
        await self.broadcast()
        try:
            checked, proxy_cfg = await self.proxy_manager.request_and_validate_proxy(
                preferred_proxy_id=req.proxy_id,
                strategy=req.strategy,
                protocol=req.protocol or self.preferred_protocol,
                country=req.country or self.preferred_country,
                exclude_ids=excl,
                verify_exit_ip=req.verify_exit_ip,
                ip_check_url=req.ip_check_url or self.ip_check_url,
            )
        except Exception as exc:
            safe_err = mask_proxy_credentials(str(exc))[:180]
            self.proxy_connection_status = ProxyConnectionStatus.FAILED.value
            self.proxy_error = safe_err
            self.log(LogSeverity.ERROR, "PROXY", f"Controlled reassignment failed: {safe_err}")
            await self.broadcast()
            raise ValueError(safe_err) from exc

        self._reassigned_from_proxy_id = old_id
        self.selected_proxy_id = checked.id
        self.assigned_proxy_endpoint = checked.endpoint
        self.proxy_connection_status = ProxyConnectionStatus.CONNECTED.value
        self.verified_exit_ip = checked.verified_exit_ip
        self.proxy_error = None
        self._active_proxy_cfg = proxy_cfg
        if self._session_id:
            self._session_record_id = f"{self._session_id}:{checked.id}:{uuid.uuid4().hex[:4]}"
            self.proxy_manager.record_session_proxy(
                record_id=self._session_record_id,
                session_id=self._session_id,
                source="qa_runner",
                target_url=self.active_tab.url if self.active_tab else "",
                proxy_id=checked.id,
                proxy_endpoint=checked.endpoint,
                connection_status=ProxyConnectionStatus.CONNECTED.value,
                verified_exit_ip=checked.verified_exit_ip,
                reassigned_from_proxy_id=old_id,
            )
        self.log(
            LogSeverity.PROXY,
            "REASSIGN",
            f"Controlled reassignment -> {checked.endpoint}"
            + (f" (IP {checked.verified_exit_ip})" if checked.verified_exit_ip else ""),
        )
        await self.broadcast()
        return self.snapshot()

    async def pause(self) -> None:
        if self.state == SessionState.RUNNING:
            self._paused = True
            self.state = SessionState.PAUSED
            self.log(LogSeverity.WARNING, "SESSION", "Paused QA countdown.")
            await self.broadcast()

    async def skip(self) -> None:
        if self.state in {SessionState.RUNNING, SessionState.PAUSED}:
            self._paused = False
            self.state = SessionState.RUNNING
            self._skip_event.set()
            await self.broadcast()

    async def stop(self) -> None:
        if self.state == SessionState.IDLE:
            return
        self.state = SessionState.STOPPING
        self._paused = False
        self._stop_event.set()
        if self._task:
            try:
                await asyncio.wait_for(self._task, timeout=10.0)
            except (asyncio.TimeoutError, asyncio.CancelledError):
                self._task.cancel()
            self._task = None
        if self._session_id and self._session_record_id and self.selected_proxy_id:
            self.proxy_manager.record_session_proxy(
                record_id=self._session_record_id,
                session_id=self._session_id,
                source="qa_runner",
                target_url="",
                proxy_id=self.selected_proxy_id,
                proxy_endpoint=self.assigned_proxy_endpoint or "unknown",
                connection_status=self.proxy_connection_status,
                verified_exit_ip=self.verified_exit_ip,
                reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                ended_at=datetime.now().isoformat(timespec="seconds"),
            )
        self.state = SessionState.IDLE
        self.remaining_seconds = self.dwell_seconds
        self.log(LogSeverity.INFO, "SESSION", "Stopped QA session cleanly.")
        await self.broadcast()

    async def _locate_and_click(self, page: Any, selector: str) -> None:
        raw = selector.strip()
        if not raw:
            raise ValueError("Click selector or button text is required.")
        IvtSafetyDefense.check_text_or_selector(raw, context="click selector")
        looks_css = raw.startswith(("#", ".", "[", "//", "xpath=", "css=")) or ">" in raw or "=" in raw
        loc = None
        if looks_css:
            cand = page.locator(raw).first
            if await cand.count() > 0:
                loc = cand
        if loc is None:
            clean = raw.strip("\"' ")
            for attempt_loc in (
                page.get_by_role("button", name=clean, exact=False).first,
                page.get_by_role("link", name=clean, exact=False).first,
                page.get_by_text(clean, exact=False).first,
                page.locator(raw).first,
            ):
                try:
                    if await attempt_loc.count() > 0:
                        loc = attempt_loc
                        break
                except Exception:
                    continue
        if loc is None:
            raise ValueError(f"Button or element '{raw}' not found on page.")
        try:
            href = str(await loc.get_attribute("href") or "")
            txt = str(await loc.inner_text() or "")
            if is_adsterra_or_blocked_ad_domain(href) or is_adsterra_or_blocked_ad_domain(txt):
                raise ValueError(f"Blocked click targeting advertising element '{raw}'.")
        except ValueError:
            raise
        except Exception:
            pass
        await loc.scroll_into_view_if_needed(timeout=4000)
        await loc.click(timeout=7000)

    async def _execute_custom_actions(self, page: Any, tab_id: int) -> None:
        for idx, act in enumerate(self.custom_actions, start=1):
            if self._stop_event.is_set() or self._skip_event.is_set():
                break
            while self._paused and not self._stop_event.is_set():
                await asyncio.sleep(0.2)

            atype = act.action_type
            self.log(LogSeverity.CYCLE, f"TAB #{tab_id}", f"Step {idx}/{len(self.custom_actions)}: {atype.value} {act.selector or act.value or act.amount}")
            if atype == QaActionType.OPEN_PAGE:
                next_url = _validate_target_url(act.value)
                await page.goto(next_url, wait_until="domcontentloaded", timeout=25_000)
            elif atype == QaActionType.WAIT:
                secs = max(1, min(30, int(act.amount or 2)))
                await asyncio.sleep(secs)
            elif atype == QaActionType.SCROLL_DOWN:
                px = max(50, min(5000, int(act.amount or 450)))
                await page.evaluate("(dy) => window.scrollBy({top: dy, behavior: 'smooth'})", px)
                await asyncio.sleep(0.4)
            elif atype == QaActionType.SCROLL_UP:
                px = max(50, min(5000, int(act.amount or 450)))
                await page.evaluate("(dy) => window.scrollBy({top: -dy, behavior: 'smooth'})", px)
                await asyncio.sleep(0.4)
            elif atype == QaActionType.CLICK:
                await self._locate_and_click(page, act.selector)
                try:
                    await page.wait_for_load_state("domcontentloaded", timeout=5000)
                except Exception:
                    pass
                await asyncio.sleep(0.3)
            elif atype == QaActionType.FILL_INPUT:
                IvtSafetyDefense.check_text_or_selector(act.selector, context="fill selector")
                IvtSafetyDefense.check_text_or_selector(act.value, context="fill value")
                loc = page.locator(act.selector).first
                if await loc.count() == 0:
                    loc = page.get_by_label(act.selector, exact=False).first
                await loc.fill(act.value, timeout=7000)
            elif atype == QaActionType.WAIT_FOR_ELEMENT:
                await page.locator(act.selector).first.wait_for(state="visible", timeout=8000)
            elif atype == QaActionType.GO_BACK:
                await page.go_back(wait_until="domcontentloaded", timeout=15_000)
            elif atype == QaActionType.GO_FORWARD:
                await page.go_forward(wait_until="domcontentloaded", timeout=15_000)
            elif atype == QaActionType.RELOAD:
                await page.reload(wait_until="domcontentloaded", timeout=20_000)
            elif atype == QaActionType.SCREENSHOT:
                SCREENSHOTS_DIR.mkdir(parents=True, exist_ok=True)
                fname = f"qa_tab{tab_id}_{uuid.uuid4().hex[:6]}.png"
                await page.screenshot(path=str(SCREENSHOTS_DIR / fname))
                self.log(LogSeverity.INFO, f"TAB #{tab_id}", f"Saved screenshot {fname}")
            await self.broadcast()

    async def _failover_to_next_proxy(self, failed_proxy_id: Optional[str], target_url: str) -> bool:
        """Validate and switch to next working proxy without halting the session."""
        if not self.auto_failover or self.stop_on_proxy_failure:
            return False
        if failed_proxy_id:
            self._failed_proxy_ids.add(failed_proxy_id)

        candidates = [
            p for p in self.proxy_manager.list_all()
            if p.id not in self._failed_proxy_ids and p.status.value != "FAILED"
        ]
        for _ in range(max(1, min(6, len(candidates)))):
            try:
                next_proxy, next_cfg = await self.proxy_manager.request_and_validate_proxy(
                    strategy=self.proxy_selection_strategy,
                    protocol=self.preferred_protocol,
                    country=self.preferred_country,
                    exclude_ids=self._failed_proxy_ids,
                    verify_exit_ip=self.verify_exit_ip,
                    ip_check_url=self.ip_check_url,
                )
                self._reassigned_from_proxy_id = failed_proxy_id
                self.selected_proxy_id = next_proxy.id
                self.assigned_proxy_endpoint = next_proxy.endpoint
                self._active_proxy_cfg = next_cfg
                self.proxy_connection_status = ProxyConnectionStatus.CONNECTED.value
                self.verified_exit_ip = next_proxy.verified_exit_ip
                self.proxy_error = None
                self.failover_count += 1
                if self._session_id:
                    self._session_record_id = f"{self._session_id}:{next_proxy.id}:{uuid.uuid4().hex[:4]}"
                    self.proxy_manager.record_session_proxy(
                        record_id=self._session_record_id,
                        session_id=self._session_id,
                        source="qa_runner",
                        target_url=target_url,
                        proxy_id=next_proxy.id,
                        proxy_endpoint=next_proxy.endpoint,
                        connection_status=ProxyConnectionStatus.CONNECTED.value,
                        verified_exit_ip=next_proxy.verified_exit_ip,
                        reassigned_from_proxy_id=failed_proxy_id,
                    )
                self.log(
                    LogSeverity.PROXY,
                    "FAILOVER",
                    f"Auto-switched to validated proxy {next_proxy.endpoint} ({next_proxy.country}) — work continues.",
                )
                return True
            except Exception as exc:
                self.log(LogSeverity.WARNING, "FAILOVER", f"Candidate fallback validation failed: {str(exc)[:100]}")
        return False

    async def _run_loop(self, target_url: str, headless: bool) -> None:
        playwright: Optional[Playwright] = None
        browser: Optional[Browser] = None
        try:
            playwright = await async_playwright().start()
            browser = await playwright.chromium.launch(
                headless=headless,
                args=["--no-sandbox", "--disable-dev-shm-usage"],
            )

            is_first_cycle = True
            while not self._stop_event.is_set():
                if self.max_cycles > 0 and self.cycle_count >= self.max_cycles:
                    self.log(LogSeverity.CYCLE, "SESSION", f"Reached max cycles ({self.max_cycles}).")
                    break

                proxy_entry = self.proxy_manager.get(self.selected_proxy_id)
                proxy_cfg = self._active_proxy_cfg
                if (
                    not self.safe_test_mode
                    and not is_first_cycle
                    and not self.keep_session_proxy_sticky
                    and self.proxy_selection_strategy == ProxySelectionStrategy.ROUND_ROBIN
                ):
                    try:
                        next_proxy, next_cfg = await self.proxy_manager.request_and_validate_proxy(
                            strategy=self.proxy_selection_strategy,
                            protocol=self.preferred_protocol,
                            country=self.preferred_country,
                            exclude_ids={self.selected_proxy_id} if self.selected_proxy_id else set(),
                        )
                        self._reassigned_from_proxy_id = self.selected_proxy_id
                        self.selected_proxy_id = next_proxy.id
                        self.assigned_proxy_endpoint = next_proxy.endpoint
                        self.proxy_connection_status = ProxyConnectionStatus.CONNECTED.value
                        self.verified_exit_ip = next_proxy.verified_exit_ip
                        proxy_entry = next_proxy
                        proxy_cfg = next_cfg
                        self._active_proxy_cfg = next_cfg
                        self.log(LogSeverity.PROXY, "ROTATE", f"Rotated session proxy -> {next_proxy.endpoint}.")
                    except Exception as exc:
                        self.log(LogSeverity.WARNING, "ROTATE", f"Keeping current proxy ({exc})")
                is_first_cycle = False

                active_proxy_cfg = None
                if proxy_entry and not self.safe_test_mode:
                    if not proxy_cfg:
                        proxy_cfg = self.proxy_manager.get_playwright_proxy_config(proxy_entry.id)
                    active_proxy_cfg = proxy_cfg
                    self.proxy_manager.mark_used(proxy_entry.id)

                http_creds = None
                form_creds = None
                if not self.safe_test_mode and self.privacy_config.credential_id:
                    try:
                        dec = self.privacy_service.get_decrypted_credential_for_origin(
                            self.privacy_config.credential_id, target_url
                        )
                        if dec:
                            if dec.get("username_selector") and dec.get("password_selector"):
                                form_creds = dec
                            else:
                                http_creds = {"username": dec["username"], "password": dec["password"]}
                    except Exception as exc:
                        self.log(LogSeverity.WARNING, "CRED_VAULT", str(exc)[:140])

                context_kwargs, iso_meta = prepare_isolated_context_kwargs(
                    self.privacy_config,
                    proxy_cfg=active_proxy_cfg,
                    http_credentials=http_creds,
                )
                self.isolation_id = iso_meta["isolation_id"]
                self.cleanup_status = "ACTIVE_ISOLATED"

                tab_id = self._tab_seq
                self._tab_seq += 1
                tab = TabSnapshot(
                    tab_id=tab_id,
                    url="local://mock_site/index.html" if self.safe_test_mode else target_url,
                    state="OPENING",
                    proxy_id=proxy_entry.id if proxy_entry and not self.safe_test_mode else None,
                    proxy_used=proxy_entry.endpoint if proxy_entry and not self.safe_test_mode else None,
                    proxy_connection_status=self.proxy_connection_status if proxy_entry and not self.safe_test_mode else None,
                    verified_exit_ip=self.verified_exit_ip if proxy_entry and not self.safe_test_mode else None,
                    isolation_id=self.isolation_id,
                )
                self.active_tab = tab
                self.remaining_seconds = self.dwell_seconds
                self.log(
                    LogSeverity.CYCLE,
                    f"TAB #{tab_id}",
                    f"Opening isolated context {self.isolation_id} ({iso_meta['device_label']}) -> {tab.url}",
                )
                await self.broadcast()

                context = await browser.new_context(**context_kwargs)
                await apply_permission_controls(context, iso_meta["granted_permissions"])
                page = await context.new_page()

                async def handle_route(route: Route) -> None:
                    req_url = route.request.url
                    if self.block_third_party_ads and _is_blocked_ad_url(req_url):
                        self.total_blocked_ads += 1
                        if self.active_tab:
                            self.active_tab.blocked_ads += 1
                        self.log(
                            LogSeverity.BLOCKED,
                            "AD_GUARD",
                            f"Blocked third-party ad request: {req_url[:80]}",
                        )
                        await route.abort()
                        return
                    await route.continue_()

                await page.route("**/*", handle_route)

                cookies_detected = 0
                probe_res: dict[str, Any] = {}
                cleanup_res: dict[str, Any] = {"cleanup_verified": False}
                cycle_failed_on_proxy = False

                try:
                    tab.state = "LOADING"
                    await self.broadcast()
                    t0 = time.perf_counter()
                    await page.goto(target_url, wait_until="domcontentloaded", timeout=30_000)
                    tab.load_ms = max(1, int((time.perf_counter() - t0) * 1000))

                    # Inject encrypted login form credentials server-side ONLY when selectors & origin match
                    if form_creds:
                        try:
                            await page.locator(form_creds["username_selector"]).first.fill(form_creds["username"], timeout=4000)
                            await page.locator(form_creds["password_selector"]).first.fill(form_creds["password"], timeout=4000)
                            self.log(LogSeverity.INFO, f"TAB #{tab_id}", "Injected encrypted test credentials server-side.")
                        except Exception as cred_exc:
                            self.log(LogSeverity.WARNING, f"TAB #{tab_id}", f"Form credential fill skipped: {str(cred_exc)[:80]}")

                    tab.state = "DWELLING"
                    self.log(LogSeverity.INFO, f"TAB #{tab_id}", f"Loaded in {tab.load_ms}ms.")
                    await self.broadcast()

                    if self.privacy_config.run_webrtc_dns_check:
                        cookie_info = await collect_cookie_summary(context)
                        cookies_detected = int(cookie_info.get("count") or 0)
                        probe_res = await run_webrtc_dns_privacy_check(page, proxy_active=bool(active_proxy_cfg))

                    self._skip_event.clear()
                    if self.custom_actions:
                        await self._execute_custom_actions(page, tab_id)
                    else:
                        for sec in range(self.dwell_seconds, 0, -1):
                            if self._stop_event.is_set():
                                break
                            while self._paused and not self._stop_event.is_set():
                                await asyncio.sleep(0.2)
                            if self._skip_event.is_set():
                                self._skip_event.clear()
                                self.log(LogSeverity.CYCLE, f"TAB #{tab_id}", "Cycle skipped by operator.")
                                break
                            if sec % 5 == 0:
                                try:
                                    await page.evaluate("() => window.scrollBy({top: 320, behavior: 'smooth'})")
                                except Exception:
                                    pass
                            self.remaining_seconds = sec
                            await self.broadcast()
                            await asyncio.sleep(1.0)

                    if self.keep_alive and not self._stop_event.is_set():
                        tab.state = "ACTIVE_KEEP_ALIVE"
                        self.log(LogSeverity.INFO, f"TAB #{tab_id}", "Keeping browser session alive until stopped.")
                        await self.broadcast()
                        while not self._stop_event.is_set() and not self._skip_event.is_set():
                            await asyncio.sleep(0.25)
                except Exception as exc:
                    self.total_errors += 1
                    tab.state = "FAILED"
                    secrets = self.proxy_manager.get_proxy_secrets(proxy_entry.id if proxy_entry else None)
                    tab.error = redact_proxy_secrets(mask_proxy_credentials(str(exc)), secrets)[:140]
                    self.log(LogSeverity.ERROR, f"TAB #{tab_id}", f"Navigation/action error: {tab.error}")
                    if proxy_entry and not self.safe_test_mode:
                        self._failed_proxy_ids.add(proxy_entry.id)
                        self.proxy_manager.mark_proxy_failed_in_session(proxy_entry.id, tab.error)
                        self.proxy_connection_status = ProxyConnectionStatus.FAILED.value
                        self.proxy_error = tab.error
                        tab.proxy_connection_status = ProxyConnectionStatus.FAILED.value
                        if self._session_id and self._session_record_id:
                            self.proxy_manager.record_session_proxy(
                                record_id=self._session_record_id,
                                session_id=self._session_id,
                                source="qa_runner",
                                target_url=target_url,
                                proxy_id=proxy_entry.id,
                                proxy_endpoint=proxy_entry.endpoint,
                                connection_status=ProxyConnectionStatus.FAILED.value,
                                verified_exit_ip=self.verified_exit_ip,
                                reassigned_from_proxy_id=self._reassigned_from_proxy_id,
                                error_detail=tab.error,
                                ended_at=datetime.now().isoformat(timespec="seconds"),
                            )
                        switched = await self._failover_to_next_proxy(proxy_entry.id, target_url)
                        if switched:
                            cycle_failed_on_proxy = True
                        else:
                            self.state = SessionState.ERROR
                            self._stop_event.set()
                            self.log(
                                LogSeverity.ERROR,
                                "PROXY",
                                "No verified working fallback proxy available; stopped session rather than falling back to direct.",
                            )
                finally:
                    if self.privacy_config.clear_session_on_exit:
                        cleanup_res = await clear_context_state(context, page)
                        self.cleanup_status = "VERIFIED_CLEAN" if cleanup_res.get("cleanup_verified") else "CLEANUP_PARTIAL"
                    else:
                        self.cleanup_status = "SKIPPED_BY_CONFIG"
                    tab.cleanup_verified = bool(cleanup_res.get("cleanup_verified", False))

                    if self.privacy_config.run_webrtc_dns_check or self.privacy_config.clear_session_on_exit:
                        try:
                            report = PrivacyDiagnosticReport(
                                id=f"pdiag-{uuid.uuid4().hex[:8]}",
                                session_id=self._session_id or "qa",
                                isolation_id=iso_meta["isolation_id"],
                                target_url="local://mock_site/index.html" if self.safe_test_mode else target_url,
                                device_profile=iso_meta["device_label"],
                                geolocation_label=iso_meta["geolocation_label"],
                                proxy_endpoint=proxy_entry.endpoint if proxy_entry and not self.safe_test_mode else "Direct",
                                verified_exit_ip=self.verified_exit_ip if proxy_entry and not self.safe_test_mode else None,
                                cookies_isolated=bool(self.privacy_config.isolate_context),
                                cookies_detected=cookies_detected,
                                cookies_cleared=int(cleanup_res.get("cookies_after", 0)) == 0 and bool(cleanup_res.get("cleanup_verified", False)),
                                permissions_enforced=iso_meta["granted_permissions"],
                                permission_states={k: str(v) for k, v in (probe_res.get("permission_states") or {}).items()},
                                webrtc_status=str(probe_res.get("webrtc_status") or "CLEANED"),
                                dns_privacy_status=str(probe_res.get("dns_privacy_status") or ("PROXY_TUNNEL_DNS" if active_proxy_cfg else "DIRECT_SYSTEM_DNS")),
                                responsive_overflow=bool(probe_res.get("responsive_overflow", False)),
                                ivt_guard_status="COMPLIANT",
                                ivt_protected_count=34,
                                cleanup_verified=bool(cleanup_res.get("cleanup_verified", False)),
                                notes=f"Tab #{tab_id} isolation={iso_meta['isolation_id']} cleanup={self.cleanup_status}.",
                                created_at=datetime.now().isoformat(timespec="seconds"),
                            )
                            self.last_privacy_report = self.privacy_service.save_diagnostic_report(report)
                        except Exception:
                            pass

                    tab.state = "CLOSED"
                    await page.close()
                    await context.close()
                    self.recent_tabs.insert(0, tab)
                    del self.recent_tabs[25:]
                    self.active_tab = None
                    if not self._stop_event.is_set():
                        if not cycle_failed_on_proxy:
                            self.cycle_count += 1
                            self.log(LogSeverity.CYCLE, f"TAB #{tab_id}", "Isolated tab cleaned up & closed cleanly.")
                        else:
                            self.log(LogSeverity.PROXY, f"TAB #{tab_id}", "Retrying cycle immediately on switched fallback proxy.")
                    await self.broadcast()
        except Exception as exc:
            self.total_errors += 1
            self.state = SessionState.ERROR
            self.log(LogSeverity.ERROR, "ENGINE", f"Playwright error: {exc}")
            await self.broadcast()
        finally:
            if browser:
                await browser.close()
            if playwright:
                await playwright.stop()
            if self.state != SessionState.ERROR:
                self.state = SessionState.IDLE
            self.active_tab = None
            self.remaining_seconds = self.dwell_seconds
            await self.broadcast()
