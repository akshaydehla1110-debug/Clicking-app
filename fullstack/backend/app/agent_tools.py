import re
from typing import Any, Optional
from urllib.parse import urlparse

import httpx

from .agent_memory import AgentMemoryStore
from .agent_planner import is_destructive_tool, redact_ai_secrets
from .automation import QaAutomationController, _is_blocked_ad_url, _validate_target_url
from .autonomous_agent import AgentStartRequest, AutonomousAgentService
from .browser_session import PersistentBrowserEngine, is_sensitive_submit_target
from .lab_service import StagingLabService
from .lambdatest_service import LambdaTestService, LtStartRequest
from .models import (
    LogSeverity,
    PrivacyProfileConfig,
    ProxyReassignRequest,
    ProxySelectionStrategy,
    StartSessionRequest,
)
from .privacy_isolation import IvtSafetyDefense, PrivacyIsolationService
from .proxy_manager import ProxyManager, is_private_or_restricted_host


AD_CLICK_BLOCK_SELECTORS = ("adsense", "adsbygoogle", "adsterra", "doubleclick", "google_ads")


class AgentToolRegistry:
    """Connects Central AI Brain directly to existing TabPulse QA services & PersistentBrowserEngine."""

    def __init__(
        self,
        *,
        controller: QaAutomationController,
        autonomous_agent: AutonomousAgentService,
        proxy_manager: ProxyManager,
        lambdatest_service: LambdaTestService,
        lab_service: StagingLabService,
        memory_store: AgentMemoryStore,
        browser_engine: Optional[PersistentBrowserEngine] = None,
        privacy_service: Optional[PrivacyIsolationService] = None,
        lt_username: str = "",
        lt_access_key: str = "",
    ) -> None:
        self.controller = controller
        self.autonomous_agent = autonomous_agent
        self.proxy_manager = proxy_manager
        self.lambdatest_service = lambdatest_service
        self.lab_service = lab_service
        self.memory_store = memory_store
        self.browser = browser_engine or PersistentBrowserEngine(proxy_manager=proxy_manager, strict_proxy_fail_stop=False)
        self.privacy_service = privacy_service or (
            PrivacyIsolationService(db=proxy_manager.db) if hasattr(proxy_manager, "db") else None
        )
        self._secrets = [lt_username, lt_access_key]

    def _safe(self, text: str) -> str:
        return redact_ai_secrets(text, self._secrets)

    def _sanitize_url(self, raw_url: str) -> str:
        url = _validate_target_url(raw_url)
        host = (urlparse(url).hostname or "").lower()
        is_local = host in {"127.0.0.1", "localhost"}
        if not is_local and is_private_or_restricted_host(host):
            raise ValueError(f"Policy blocked private/restricted host '{host}'.")
        if _is_blocked_ad_url(url):
            raise ValueError("Policy blocked third-party ad network target.")
        return url

    def get_context_summary(self) -> dict[str, Any]:
        qa_snap = self.controller.snapshot()
        agent_snap = self.autonomous_agent.snapshot()
        lt_snap = self.lambdatest_service.snapshot()
        proxies = self.proxy_manager.list_all()
        working_proxies = [p for p in proxies if p.status.value == "WORKING"]
        failed_proxies = [p for p in proxies if p.status.value == "FAILED"]
        browser_snap = self.browser.status_snapshot()
        return {
            "qa_session_state": qa_snap.state.value,
            "qa_active_url": qa_snap.active_tab.url if qa_snap.active_tab else None,
            "qa_selected_proxy_id": qa_snap.selected_proxy_id,
            "qa_proxy_status": getattr(qa_snap, "proxy_connection_status", "UNVERIFIED"),
            "qa_assigned_proxy_endpoint": getattr(qa_snap, "assigned_proxy_endpoint", None),
            "qa_verified_exit_ip": getattr(qa_snap, "verified_exit_ip", None),
            "autonomous_agent_enabled": agent_snap.enabled,
            "autonomous_agent_state": agent_snap.state.value,
            "autonomous_agent_execution_mode": getattr(agent_snap, "execution_mode", "playwright"),
            "autonomous_agent_url": agent_snap.website_url,
            "lambdatest_configured": lt_snap.configured,
            "lambdatest_state": lt_snap.state.value,
            "proxies_total": len(proxies),
            "proxies_working": len(working_proxies),
            "proxies_failed": len(failed_proxies),
            "agent_proxy_counts": agent_snap.proxy_health_counts,
            "lab_summary": self.lab_service.summary(),
            "browser_alive": browser_snap["alive"],
            "browser_paused": browser_snap["paused"],
            "browser_session_id": browser_snap.get("session_id"),
            "browser_url": browser_snap["current_url"] or None,
            "browser_title": browser_snap["title"] or None,
            "browser_proxy_id": browser_snap.get("proxy_id"),
            "browser_proxy_endpoint": browser_snap.get("proxy_endpoint"),
            "browser_proxy_status": browser_snap.get("proxy_connection_status"),
            "browser_verified_ip": browser_snap.get("verified_exit_ip"),
        }

    async def execute(
        self,
        tool_name: str,
        args: Optional[dict[str, Any]] = None,
        *,
        confirmed: bool = False,
    ) -> dict[str, Any]:
        params = args or {}
        needs_confirm, reason = is_destructive_tool(tool_name, params)
        if needs_confirm and not confirmed:
            return {
                "ok": False,
                "requires_confirmation": True,
                "confirmation_reason": reason,
                "tool": tool_name,
            }

        handler = getattr(self, f"_tool_{tool_name}", None)
        if not handler:
            raise ValueError(f"Unknown AI tool '{tool_name}'.")
        # Inject confirmation flag only for tools that handle sensitive submits
        if tool_name in ("click", "double_click"):
            params = {**params, "_confirmed": confirmed}
        return await handler(params)

    # ---- Real Persistent Playwright Browser Tools (22 Tools) ----
    async def _tool_open_url(self, args: dict[str, Any]) -> dict[str, Any]:
        url = str(args.get("url") or "").strip()
        if not url:
            raise ValueError("url is required.")
        open_kwargs: dict[str, Any] = {
            "wait_until": str(args.get("wait_until") or "domcontentloaded"),
            "timeout_ms": int(args.get("timeout_ms") or 30000),
        }
        if args.get("proxy_id"):
            open_kwargs["proxy_id"] = str(args.get("proxy_id"))
        if "verify_exit_ip" in args:
            open_kwargs["verify_exit_ip"] = bool(args.get("verify_exit_ip"))
        if args.get("ip_check_url"):
            open_kwargs["ip_check_url"] = str(args.get("ip_check_url"))
        res = await self.browser.open_url(url, **open_kwargs)
        res["client_browser_action"] = {"action": "open", "url": res.get("url", url)}
        return res

    async def _tool_wait(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.wait(float(args.get("seconds") or 1.5))

    async def _tool_wait_for_element(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.wait_for_element(
            str(args.get("selector") or ""),
            timeout_ms=int(args.get("timeout_ms") or 10000),
        )

    async def _tool_scroll_down(self, args: dict[str, Any]) -> dict[str, Any]:
        res = await self.browser.scroll_down(int(args.get("amount") or 600))
        res["client_browser_action"] = {"action": "scroll_down", "scroll_pct": 65, "url": res.get("url", "")}
        return res

    async def _tool_scroll_up(self, args: dict[str, Any]) -> dict[str, Any]:
        res = await self.browser.scroll_up(int(args.get("amount") or 600))
        res["client_browser_action"] = {"action": "scroll_up", "scroll_pct": 15, "url": res.get("url", "")}
        return res

    async def _tool_scroll_to_element(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.scroll_to_element(str(args.get("selector") or ""))

    async def _tool_click(self, args: dict[str, Any]) -> dict[str, Any]:
        sel = str(args.get("selector") or "")
        confirm_sensitive = bool(args.get("_confirmed", False))
        if is_sensitive_submit_target(sel) and not confirm_sensitive:
            return {
                "ok": False,
                "requires_confirmation": True,
                "confirmation_reason": f"Clicking '{sel}' may trigger a purchase/payment or irreversible action.",
                "tool": "click",
            }
        res = await self.browser.click(
            sel,
            wait_for_nav=bool(args.get("wait_for_nav", True)),
            confirm_sensitive=confirm_sensitive,
        )
        res["client_browser_action"] = {"action": "click_selector", "selector": sel, "url": res.get("url", "")}
        return res

    async def _tool_double_click(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.double_click(str(args.get("selector") or ""))

    async def _tool_type_text(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.type_text(
            str(args.get("selector") or ""),
            str(args.get("text") or ""),
            delay_ms=int(args.get("delay_ms") or 25),
        )

    async def _tool_fill_input(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.fill_input(
            str(args.get("selector") or ""),
            str(args.get("text") or ""),
        )

    async def _tool_press_key(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.press_key(str(args.get("key") or "Enter"))

    async def _tool_go_back(self, _: dict[str, Any]) -> dict[str, Any]:
        res = await self.browser.go_back()
        res["client_browser_action"] = {"action": "back", "url": res.get("url", "")}
        return res

    async def _tool_go_forward(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.go_forward()

    async def _tool_refresh_page(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.refresh_page()

    async def _tool_take_screenshot(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.take_screenshot(
            name=str(args.get("name") or "browser_qa"),
            full_page=bool(args.get("full_page", False)),
        )

    async def _tool_inspect_page(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.inspect_page()

    async def _tool_get_current_url(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.get_current_url()

    async def _tool_get_page_title(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.get_page_title()

    async def _tool_extract_page_content(self, args: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.extract_page_content(int(args.get("max_chars") or 4000))

    async def _tool_find_links(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.find_links()

    async def _tool_find_buttons(self, _: dict[str, Any]) -> dict[str, Any]:
        return await self.browser.find_buttons()

    async def _tool_close_browser(self, _: dict[str, Any]) -> dict[str, Any]:
        res = await self.browser.close_browser()
        res["client_browser_action"] = {"action": "close"}
        return res

    # ---- System Overview ----
    async def _tool_get_system_overview(self, _: dict[str, Any]) -> dict[str, Any]:
        return {"ok": True, "overview": self.get_context_summary()}

    # ---- A. QA Session Controller ----
    async def _tool_start_qa_session(self, args: dict[str, Any]) -> dict[str, Any]:
        raw_url = str(args.get("target_url") or "https://example.com").strip()
        safe_mode = bool(args.get("safe_test_mode", raw_url == "https://example.com" and "target_url" not in args))
        target_url = "https://example.com" if safe_mode else self._sanitize_url(raw_url)
        req = StartSessionRequest(
            target_url=target_url,
            dwell_seconds=max(5, min(300, int(args.get("dwell_seconds", 30)))),
            max_cycles=max(0, min(999, int(args.get("max_cycles", 2)))),
            safe_test_mode=safe_mode,
            block_third_party_ads=bool(args.get("block_third_party_ads", True)),
            auto_select_working_proxy=bool(args.get("auto_select_working_proxy", True)),
            selected_proxy_id=str(args.get("selected_proxy_id")) if args.get("selected_proxy_id") else None,
            auto_failover=bool(args.get("auto_failover", True)),
            stop_on_proxy_failure=bool(args.get("stop_on_proxy_failure", False)),
            keep_session_proxy_sticky=bool(args.get("keep_session_proxy_sticky", True)),
            verify_exit_ip=bool(args.get("verify_exit_ip", False)),
            ip_check_url=str(args.get("ip_check_url")) if args.get("ip_check_url") else None,
            action_script=str(args.get("action_script") or ""),
        )
        await self.controller.start(req)
        snap = self.controller.snapshot()
        return {
            "ok": True,
            "state": snap.state.value,
            "safe_test_mode": snap.safe_test_mode,
            "selected_proxy_id": snap.selected_proxy_id,
            "assigned_proxy_endpoint": snap.assigned_proxy_endpoint,
            "proxy_connection_status": snap.proxy_connection_status,
            "verified_exit_ip": snap.verified_exit_ip,
            "message": f"QA Session Controller started (state={snap.state.value}, safe_test_mode={snap.safe_test_mode}).",
        }

    async def _tool_pause_qa_session(self, _: dict[str, Any]) -> dict[str, Any]:
        await self.controller.pause()
        return {"ok": True, "state": self.controller.snapshot().state.value}

    async def _tool_resume_qa_session(self, _: dict[str, Any]) -> dict[str, Any]:
        snap = self.controller.snapshot()
        if snap.state.value == "PAUSED":
            await self.controller.start(StartSessionRequest(safe_test_mode=snap.safe_test_mode))
        return {"ok": True, "state": self.controller.snapshot().state.value}

    async def _tool_skip_qa_cycle(self, _: dict[str, Any]) -> dict[str, Any]:
        await self.controller.skip()
        return {"ok": True, "state": self.controller.snapshot().state.value}

    async def _tool_stop_qa_session(self, _: dict[str, Any]) -> dict[str, Any]:
        await self.controller.stop()
        return {"ok": True, "state": self.controller.snapshot().state.value}

    # ---- B. Autonomous Agent ----
    async def _tool_toggle_autonomous_agent(self, args: dict[str, Any]) -> dict[str, Any]:
        enabled = bool(args.get("enabled", True))
        snap = self.autonomous_agent.set_enabled(enabled)
        return {"ok": True, "enabled": snap.enabled, "state": snap.state.value}

    async def _tool_start_autonomous_agent(self, args: dict[str, Any]) -> dict[str, Any]:
        url = self._sanitize_url(str(args.get("website_url") or ""))
        if not self.autonomous_agent.enabled:
            self.autonomous_agent.set_enabled(True)
        req = AgentStartRequest(
            website_url=url,
            loop_count=max(1, min(20, int(args.get("loop_count", 2)))),
            dwell_seconds=max(3, min(120, int(args.get("dwell_seconds", 25)))),
            parallel_tabs=max(1, min(5, int(args.get("parallel_tabs", 1)))),
            check_internal_links=bool(args.get("check_internal_links", True)),
            inspect_forms_and_buttons=bool(args.get("inspect_forms_and_buttons", True)),
            use_approved_proxies=bool(args.get("use_approved_proxies", True)),
            selected_proxy_id=str(args.get("selected_proxy_id")) if args.get("selected_proxy_id") else None,
            verify_exit_ip=bool(args.get("verify_exit_ip", False)),
            ip_check_url=str(args.get("ip_check_url")) if args.get("ip_check_url") else None,
            execution_mode=str(args.get("execution_mode") or "auto"),
            keep_browser_alive=bool(args.get("keep_browser_alive", True)),
        )
        await self.autonomous_agent.start(req)
        snap = self.autonomous_agent.snapshot()
        return {
            "ok": True,
            "run_id": snap.run_id,
            "state": snap.state.value,
            "execution_mode": snap.execution_mode,
            "website_url": url,
            "target_loops": snap.target_loops,
            "proxy_connection_status": getattr(snap, "proxy_connection_status", "UNVERIFIED"),
            "verified_exit_ip": getattr(snap, "verified_exit_ip", None),
        }

    async def _tool_test_single_device_agent(self, args: dict[str, Any]) -> dict[str, Any]:
        url = self._sanitize_url(str(args.get("website_url") or ""))
        res = await self.autonomous_agent.test_single_device(
            url,
            execution_mode=str(args.get("execution_mode") or "auto"),
        )
        return {"ok": True, **res}

    async def _tool_pause_autonomous_agent(self, _: dict[str, Any]) -> dict[str, Any]:
        await self.autonomous_agent.pause()
        await self.browser.pause()
        snap = self.autonomous_agent.snapshot()
        return {"ok": True, "state": snap.state.value, "paused": snap.paused, "browser_paused": self.browser.paused}

    async def _tool_resume_autonomous_agent(self, _: dict[str, Any]) -> dict[str, Any]:
        await self.autonomous_agent.resume()
        await self.browser.resume()
        snap = self.autonomous_agent.snapshot()
        return {"ok": True, "state": snap.state.value, "paused": snap.paused, "browser_paused": self.browser.paused}

    async def _tool_emergency_stop_all(self, _: dict[str, Any]) -> dict[str, Any]:
        await self.controller.stop()
        await self.autonomous_agent.emergency_stop()
        await self.lambdatest_service.stop()
        await self.lambdatest_service.stop_automation()
        await self.browser.close_browser()
        return {
            "ok": True,
            "qa_state": self.controller.snapshot().state.value,
            "agent_state": self.autonomous_agent.snapshot().state.value,
            "lambdatest_state": self.lambdatest_service.snapshot().state.value,
            "browser_alive": self.browser.is_alive,
            "message": "Stopped QA Session Controller, Autonomous Agent, LambdaTest sessions, and closed browser.",
        }

    async def _tool_get_agent_sessions(self, args: dict[str, Any]) -> dict[str, Any]:
        limit = max(1, min(100, int(args.get("limit", 20))))
        failed_only = bool(args.get("failed_only", False))
        sessions = self.autonomous_agent.list_sessions(limit=limit)
        if failed_only:
            sessions = [s for s in sessions if s.status.lower() != "passed"]
        return {
            "ok": True,
            "count": len(sessions),
            "sessions": [s.model_dump() for s in sessions[:25]],
        }

    async def _tool_get_agent_decisions_and_recoveries(self, args: dict[str, Any]) -> dict[str, Any]:
        limit = max(1, min(100, int(args.get("limit", 25))))
        decisions = [d.model_dump() for d in self.autonomous_agent.list_decisions(limit=limit)]
        recoveries = [r.model_dump() for r in self.autonomous_agent.list_recoveries(limit=limit)]
        return {
            "ok": True,
            "decisions_count": len(decisions),
            "recoveries_count": len(recoveries),
            "decisions": decisions[:20],
            "recoveries": recoveries[:20],
        }

    async def _tool_clear_agent_history(self, _: dict[str, Any]) -> dict[str, Any]:
        self.autonomous_agent.clear_history()
        return {"ok": True, "cleared": True}

    # ---- C. Proxy Manager ----
    async def _tool_list_proxies(self, args: dict[str, Any]) -> dict[str, Any]:
        status = args.get("status")
        limit = max(1, min(100, int(args.get("limit", 40))))
        page = self.proxy_manager.query_page(status=status, page=1, page_size=limit)
        return {
            "ok": True,
            "total": page["total"],
            "counts": page["counts"],
            "avg_latency_ms": page["avg_latency_ms"],
            "proxies": [p.model_dump() for p in page["proxies"]],
            "agent_proxy_counts": self.autonomous_agent.proxy_manager.summary_counts(),
        }

    async def _tool_check_all_proxies(self, _: dict[str, Any]) -> dict[str, Any]:
        working, failed = await self.proxy_manager.check_all()
        agent_checked = await self.autonomous_agent.proxy_manager.check_all_health()
        self.controller.log(LogSeverity.PROXY, "AI_CHECK", f"AI proxy sweep: {working} working, {failed} failed.")
        await self.controller.broadcast()
        return {
            "ok": True,
            "working": working,
            "failed": failed,
            "agent_proxies_checked": len(agent_checked),
            "agent_counts": self.autonomous_agent.proxy_manager.summary_counts(),
        }

    async def _tool_check_single_proxy(self, args: dict[str, Any]) -> dict[str, Any]:
        pid = str(args.get("proxy_id") or "").strip()
        if not pid:
            raise ValueError("proxy_id is required.")
        entry = await self.proxy_manager.check_one(pid)
        if not entry:
            agent_entry = await self.autonomous_agent.proxy_manager.check_proxy_health(pid)
            if not agent_entry:
                raise ValueError(f"Proxy '{pid}' not found.")
            return {"ok": True, "proxy": agent_entry.model_dump()}
        await self.controller.broadcast()
        return {"ok": True, "proxy": entry.model_dump()}

    async def _tool_auto_select_working_proxy(self, args: dict[str, Any]) -> dict[str, Any]:
        raw_strat = str(args.get("strategy") or "BEST_QUALITY").upper()
        try:
            strategy = ProxySelectionStrategy(raw_strat)
        except Exception:
            strategy = ProxySelectionStrategy.BEST_QUALITY
        selected = self.proxy_manager.select_proxy(
            strategy=strategy,
            protocol=args.get("protocol"),
            country=args.get("country"),
            current_proxy_id=self.controller.selected_proxy_id,
        )
        if not selected:
            await self.proxy_manager.check_all()
            selected = self.proxy_manager.select_proxy(
                strategy=strategy,
                protocol=args.get("protocol"),
                country=args.get("country"),
                current_proxy_id=self.controller.selected_proxy_id,
            )
        if not selected:
            raise ValueError("No working proxies available in Proxy Manager after check.")
        self.controller.selected_proxy_id = selected.id
        self.controller.proxy_selection_strategy = strategy
        self.proxy_manager.mark_used(selected.id)
        self.controller.log(
            LogSeverity.PROXY,
            "AI_PROXY",
            f"AI selected best working proxy: {selected.endpoint} ({selected.latency_ms}ms, {selected.country}).",
        )
        await self.controller.broadcast()
        return {"ok": True, "selected": selected.model_dump(), "strategy": strategy.value}

    async def _tool_import_bulk_proxies(self, args: dict[str, Any]) -> dict[str, Any]:
        raw_text = str(args.get("raw_text") or "").strip()
        if not raw_text:
            raise ValueError("raw_text is required.")
        added, skipped = self.proxy_manager.add_bulk(
            raw_text,
            source="AI Command Import",
            default_protocol=str(args.get("default_protocol") or "http"),
            default_country=str(args.get("default_country") or "UNKNOWN"),
        )
        await self.controller.broadcast()
        return {"ok": True, "added": added, "skipped": skipped}

    async def _tool_inspect_proxy_health_logs(self, args: dict[str, Any]) -> dict[str, Any]:
        limit = max(1, min(150, int(args.get("limit", 40))))
        failures_only = bool(args.get("failures_only", False))
        logs = self.proxy_manager.list_health_logs(limit=limit, failures_only=failures_only)
        return {"ok": True, "count": len(logs), "logs": [l.model_dump() for l in logs]}

    async def _tool_clear_all_proxies(self, _: dict[str, Any]) -> dict[str, Any]:
        self.proxy_manager.clear()
        self.controller.selected_proxy_id = None
        await self.controller.broadcast()
        return {"ok": True, "cleared": True}

    async def _tool_verify_proxy_exit_ip(self, args: dict[str, Any]) -> dict[str, Any]:
        proxy_id = str(args.get("proxy_id") or "").strip() or None
        ip_check_url = str(args.get("ip_check_url") or "").strip() or None
        use_pw = bool(args.get("use_playwright", False))

        if not proxy_id and getattr(self.browser, "assigned_proxy_id", None) and hasattr(self.browser, "verify_active_proxy_ip"):
            res = await self.browser.verify_active_proxy_ip(ip_check_url=ip_check_url)
            return res

        target_proxy_id = proxy_id or self.controller.selected_proxy_id
        if not target_proxy_id:
            selected = self.proxy_manager.select_proxy(strategy=ProxySelectionStrategy.BEST_QUALITY)
            if not selected:
                await self.proxy_manager.check_all()
                selected = self.proxy_manager.select_proxy(strategy=ProxySelectionStrategy.BEST_QUALITY)
            if not selected:
                raise ValueError("No verified working proxy is available to check outgoing IP.")
            target_proxy_id = selected.id

        res = await self.proxy_manager.verify_exit_ip(
            proxy_id=target_proxy_id,
            ip_check_url=ip_check_url,
            use_playwright=use_pw,
        )
        await self.controller.broadcast()
        return res

    async def _tool_reassign_session_proxy(self, args: dict[str, Any]) -> dict[str, Any]:
        target = str(args.get("target") or "auto").lower().strip()
        proxy_id = str(args.get("proxy_id") or "").strip() or None
        raw_strat = str(args.get("strategy") or "BEST_QUALITY").upper()
        try:
            strategy = ProxySelectionStrategy(raw_strat)
        except Exception:
            strategy = ProxySelectionStrategy.BEST_QUALITY
        protocol = str(args.get("protocol") or "").strip() or None
        country = str(args.get("country") or "").strip() or None
        verify_ip = bool(args.get("verify_exit_ip", False))
        ip_check_url = str(args.get("ip_check_url") or "").strip() or None

        if target == "qa_session" or (target == "auto" and self.controller.snapshot().state.value in ("RUNNING", "PAUSED")):
            snap = await self.controller.reassign_session_proxy(
                ProxyReassignRequest(
                    proxy_id=proxy_id,
                    strategy=strategy,
                    protocol=protocol,
                    country=country,
                    verify_exit_ip=verify_ip,
                    ip_check_url=ip_check_url,
                )
            )
            return {
                "ok": True,
                "target": "qa_session",
                "selected_proxy_id": snap.selected_proxy_id,
                "assigned_proxy_endpoint": snap.assigned_proxy_endpoint,
                "proxy_connection_status": snap.proxy_connection_status,
                "verified_exit_ip": snap.verified_exit_ip,
            }

        snap_b = await self.browser.reassign_proxy(
            proxy_id=proxy_id,
            strategy=strategy.value,
            protocol=protocol,
            country=country,
            verify_exit_ip=verify_ip,
            ip_check_url=ip_check_url,
        )
        return {
            "ok": True,
            "target": "playwright_browser",
            "proxy_id": snap_b.get("proxy_id"),
            "proxy_endpoint": snap_b.get("proxy_endpoint"),
            "proxy_connection_status": snap_b.get("proxy_connection_status"),
            "verified_exit_ip": snap_b.get("verified_exit_ip"),
        }

    # ---- D. LambdaTest ----
    async def _tool_test_lambdatest_connection(self, _: dict[str, Any]) -> dict[str, Any]:
        res = await self.lambdatest_service.test_connection()
        return {"ok": bool(res.get("connected")), **res}

    async def _tool_list_lambdatest_devices(self, args: dict[str, Any]) -> dict[str, Any]:
        if args.get("refresh", True):
            res = await self.lambdatest_service.refresh_device_inventory()
            return {"ok": True, **res}
        devices = self.lambdatest_service.device_engine.list_inventory()
        return {
            "ok": True,
            "configured": self.lambdatest_service.is_configured,
            "count": len(devices),
            "devices": [d.to_dict() for d in devices],
        }

    async def _tool_start_lambdatest_session(self, args: dict[str, Any]) -> dict[str, Any]:
        url = self._sanitize_url(str(args.get("target_url") or ""))
        req = LtStartRequest(
            target_url=url,
            dwell_seconds=max(10, min(120, int(args.get("dwell_seconds", 30)))),
            max_cycles=max(1, min(20, int(args.get("max_cycles", 2)))),
        )
        await self.lambdatest_service.start(req)
        snap = self.lambdatest_service.snapshot()
        return {"ok": True, "state": snap.state.value, "target_url": url}

    async def _tool_control_lambdatest_session(self, args: dict[str, Any]) -> dict[str, Any]:
        action = str(args.get("action") or "").lower().strip()
        if action == "pause":
            await self.lambdatest_service.pause()
            await self.lambdatest_service.pause_automation()
        elif action == "resume":
            await self.lambdatest_service.resume()
            await self.lambdatest_service.resume_automation()
        elif action == "stop":
            await self.lambdatest_service.stop()
            await self.lambdatest_service.stop_automation()
        else:
            raise ValueError("action must be 'pause', 'resume', or 'stop'.")
        return {"ok": True, "action": action, "state": self.lambdatest_service.snapshot().state.value}

    async def _tool_get_lambdatest_reports(self, args: dict[str, Any]) -> dict[str, Any]:
        limit = max(1, min(100, int(args.get("limit", 25))))
        reports = self.lambdatest_service.list_reports(limit=limit)
        return {"ok": True, "count": len(reports), "reports": [r.model_dump() for r in reports]}

    async def _tool_clear_lambdatest_reports(self, _: dict[str, Any]) -> dict[str, Any]:
        self.lambdatest_service.clear_reports()
        return {"ok": True, "cleared": True}

    # ---- E. QA Lab + Safe Site/Browser Inspection ----
    async def _tool_run_qa_lab_staging(self, args: dict[str, Any]) -> dict[str, Any]:
        profile = str(args.get("device_profile") or "android").lower()
        if profile not in ("desktop", "android"):
            profile = "android"
        run_bot = bool(args.get("run_bot_eval", True))
        staging_res = await self.lab_service.run_staging_playwright_check(
            staging_url="http://127.0.0.1:8000/staging-ads/creative",
            creative_id="staging-banner-01",
            device_key=profile,
            allowlisted_origin="http://127.0.0.1:8000",
        )
        bot_res = self.lab_service.run_synthetic_bot_eval(profile) if run_bot else None
        return {
            "ok": True,
            "staging_check": staging_res,
            "bot_eval": bot_res,
            "summary": self.lab_service.summary(),
        }

    async def _tool_get_qa_lab_summary(self, args: dict[str, Any]) -> dict[str, Any]:
        res: dict[str, Any] = {"ok": True, "summary": self.lab_service.summary()}
        if args.get("include_csv_preview"):
            res["csv_preview"] = "\n".join(self.lab_service.export_csv().splitlines()[:15])
        return res

    async def _tool_clear_lab_test_ledger(self, _: dict[str, Any]) -> dict[str, Any]:
        self.lab_service.clear_test_ledger()
        return {"ok": True, "cleared": True}

    async def _tool_inspect_website_links_and_forms(self, args: dict[str, Any]) -> dict[str, Any]:
        url = self._sanitize_url(str(args.get("url") or ""))
        check_links = bool(args.get("check_links", True))
        # Prefer real live Playwright browser inspection when alive or open via Playwright
        try:
            await self.browser.open_url(url)
            dom = await self.browser.inspect_page()
            links = dom.get("links") or []
            return {
                "ok": True,
                "url": dom.get("url", url),
                "title": dom.get("title", ""),
                "forms_found": dom.get("forms_count", 0),
                "buttons_found": len(dom.get("buttons") or []),
                "internal_links_checked": sum(1 for l in links if l.get("same_origin")),
                "links": links[:15],
                "sections_count": dom.get("sections_count", 0),
                "browser_alive": True,
            }
        except Exception:
            pass

        async with httpx.AsyncClient(timeout=15.0, follow_redirects=True) as client:
            resp = await client.get(url, headers={"User-Agent": "TabPulse-QA-Inspector/1.0"})
            html = resp.text[:250_000]
            forms = len(re.findall(r"<form\b", html, flags=re.IGNORECASE))
            buttons = len(re.findall(r"<button\b|type=[\"']submit[\"']", html, flags=re.IGNORECASE))
            title_m = re.search(r"<title[^>]*>(.*?)</title>", html, flags=re.IGNORECASE | re.DOTALL)
            title = re.sub(r"\s+", " ", title_m.group(1)).strip()[:100] if title_m else ""
            has_viewport = bool(re.search(r"<meta[^>]+name=[\"']viewport[\"']", html, flags=re.IGNORECASE))

            parsed = urlparse(str(resp.url))
            origin = f"{parsed.scheme}://{parsed.netloc}"
            raw_hrefs = re.findall(r"href=[\"']([^\"'#]+)[\"']", html, flags=re.IGNORECASE)
            checked_links: list[dict[str, Any]] = []
            broken = 0
            if check_links:
                seen: set[str] = set()
                for href in raw_hrefs:
                    if href.startswith("/"):
                        full = f"{origin}{href}"
                    elif href.startswith(origin):
                        full = href
                    else:
                        continue
                    if full in seen or len(seen) >= 8:
                        continue
                    if is_private_or_restricted_host(urlparse(full).hostname or ""):
                        continue
                    seen.add(full)
                    try:
                        lresp = await client.head(full, timeout=5.0)
                        st = lresp.status_code
                        if st >= 400:
                            broken += 1
                        checked_links.append({"url": full, "status": st})
                    except Exception as exc:
                        broken += 1
                        checked_links.append({"url": full, "status": "error", "detail": str(exc)[:60]})

        return {
            "ok": resp.status_code < 400,
            "url": str(resp.url),
            "http_status": resp.status_code,
            "title": title,
            "has_viewport_meta": has_viewport,
            "forms_found": forms,
            "buttons_found": buttons,
            "internal_links_checked": len(checked_links),
            "broken_links": broken,
            "links": checked_links,
        }

    async def _tool_browser_qa_action(self, args: dict[str, Any]) -> dict[str, Any]:
        """Backwards-compatible wrapper routing directly into PersistentBrowserEngine."""
        action = str(args.get("action") or "").lower().strip()
        url = str(args.get("url") or "").strip()
        selector = str(args.get("selector") or "").strip()
        if action == "open":
            return await self._tool_open_url({"url": url})
        if action == "scroll_down":
            return await self._tool_scroll_down({"amount": int(args.get("amount") or 600)})
        if action == "scroll_up":
            return await self._tool_scroll_up({"amount": int(args.get("amount") or 600)})
        if action == "back":
            return await self._tool_go_back({})
        if action == "forward":
            return await self._tool_go_forward({})
        if action == "refresh":
            return await self._tool_refresh_page({})
        if action == "click_selector":
            return await self._tool_click({"selector": selector})
        if action == "inspect":
            if url and not self.browser.is_alive:
                await self.browser.open_url(url)
            return await self.browser.inspect_page()
        if action == "close":
            return await self._tool_close_browser({})
        raise ValueError(f"Unsupported browser QA action '{action}'.")

    async def _tool_analyze_errors_and_recover(self, _: dict[str, Any]) -> dict[str, Any]:
        failed_sessions = [
            s.model_dump()
            for s in self.autonomous_agent.list_sessions(limit=25)
            if s.status.lower() != "passed"
        ]
        recoveries = [r.model_dump() for r in self.autonomous_agent.list_recoveries(limit=20)]
        proxy_failures = [l.model_dump() for l in self.proxy_manager.list_health_logs(limit=20, failures_only=True)]
        recent_ai_failures = [
            t for t in self.memory_store.list_tasks(limit=15) if t.get("status") == "FAILED"
        ]

        fixes_applied: list[str] = []
        if proxy_failures and self.proxy_manager.list_all():
            working, failed = await self.proxy_manager.check_all()
            fixes_applied.append(f"Re-validated Proxy Pool: {working} working, {failed} failed.")
        if self.autonomous_agent.proxy_manager.list_proxies():
            checked = await self.autonomous_agent.proxy_manager.check_all_health()
            healthy = sum(1 for p in checked if p.health.value == "HEALTHY")
            fixes_applied.append(f"Checked approved agent proxies: {healthy}/{len(checked)} healthy.")
        if self.controller.snapshot().state.value == "ERROR":
            await self.controller.stop()
            fixes_applied.append("Reset QA Session Controller from ERROR back to IDLE.")

        diagnosis: list[str] = []
        if not self.lambdatest_service.is_configured:
            diagnosis.append("LambdaTest credentials (LT_USERNAME / LT_ACCESS_KEY) are not configured on backend.")
        if failed_sessions:
            diagnosis.append(f"Found {len(failed_sessions)} failed Autonomous Agent session(s); latest: {self._safe(failed_sessions[0].get('notes', ''))}")
        if proxy_failures:
            diagnosis.append(f"Detected {len(proxy_failures)} recent proxy failure log entries.")
        if recent_ai_failures:
            diagnosis.append(f"Latest AI task failure: {recent_ai_failures[0].get('error_message', 'unknown')}")
        if not diagnosis:
            diagnosis.append("No active critical errors detected across sessions or proxies.")

        return {
            "ok": True,
            "diagnosis": diagnosis,
            "fixes_applied": fixes_applied,
            "failed_sessions_count": len(failed_sessions),
            "recoveries_count": len(recoveries),
            "proxy_failures_count": len(proxy_failures),
            "recent_failed_sessions": failed_sessions[:5],
        }

    # ---- F. Browser Privacy Isolation & 34-Point IVT Compliance ----
    async def _tool_run_privacy_diagnostics(self, args: dict[str, Any]) -> dict[str, Any]:
        url = self._sanitize_url(str(args.get("target_url") or "https://example.com"))
        cfg = PrivacyProfileConfig(
            device_profile=str(args.get("device_profile") or "desktop_chromium"),
            geolocation_preset=str(args.get("geolocation_preset") or "NONE"),
            granted_permissions=list(args.get("granted_permissions") or []),
            clear_session_on_exit=True,
            run_webrtc_dns_check=True,
        )
        report = await self.privacy_service.run_live_privacy_diagnostic(
            target_url=url,
            privacy_config=cfg,
            proxy_manager=self.proxy_manager,
            proxy_id=str(args.get("proxy_id")) if args.get("proxy_id") else None,
            verify_exit_ip=bool(args.get("verify_exit_ip", False)),
        )
        return {"ok": True, "report": report.model_dump()}

    async def _tool_audit_ivt_compliance(self, args: dict[str, Any]) -> dict[str, Any]:
        audit = IvtSafetyDefense.audit_session_compliance(
            target_url=str(args.get("target_url") or "https://example.com"),
            block_third_party_ads=bool(args.get("block_third_party_ads", True)),
            safe_test_mode=bool(args.get("safe_test_mode", False)),
            action_script=str(args.get("action_script") or ""),
        )
        return {"ok": audit.overall_status == "COMPLIANT", "audit": audit.model_dump()}

