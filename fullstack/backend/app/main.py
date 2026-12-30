import asyncio
from contextlib import asynccontextmanager
import hashlib
from pathlib import Path
from typing import Optional, Set

from fastapi import FastAPI, File, Form, HTTPException, Query, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, PlainTextResponse
from pydantic import BaseModel, Field

from .ad_testing_service import (
    AdScanRequest,
    AdTestingService,
    AdTestRunRequest,
    render_ad_destination_html,
    render_ad_sandbox_html,
)
from .agent_executor import CentralAiOrchestrator
from .agent_memory import AgentMemoryStore
from .agent_proxy_health import AgentProxyAddRequest, CredentialCipher
from .agent_tools import AgentToolRegistry
from .ai_agent import build_ai_provider
from .automation import QaAutomationController
from .autonomous_agent import AgentStartRequest, AutonomousAgentService
from .browser_session import PersistentBrowserEngine
from .config import get_settings
from .lab_service import SCREENSHOTS_DIR, StagingLabService
from .lambdatest_service import (
    CloudAutomationAssignRequest,
    CloudAutomationReleaseRequest,
    CloudAutomationRunRequest,
    LambdaTestService,
    LtStartRequest,
)
from .models import (
    AddProxyRequest,
    AutoAssignRequest,
    BulkProxyInput,
    FeedImportInput,
    IvtAuditRequest,
    LogSeverity,
    PrivacyDiagnosticRunRequest,
    ProxyDbImportInput,
    ProxyPageResponse,
    ProxyReassignRequest,
    QaCredentialCreate,
    SessionSnapshot,
    StartSessionRequest,
    VerifyExitIpRequest,
)
from .privacy_isolation import IvtSafetyDefense, PrivacyIsolationService, get_privacy_presets
from .proxy_manager import MAX_IMPORT_BYTES, ProxyManager, mask_proxy_credentials

settings = get_settings()
proxy_manager = ProxyManager(
    db_path=settings.proxy_db_path,
    initial_list=settings.authorized_proxy_list,
    credential_key=settings.proxy_credential_key,
    approved_ip_check_endpoints=[
        u.strip() for u in settings.approved_ip_check_endpoints.split(",") if u.strip()
    ],
)
lab_service = StagingLabService(db_path=settings.proxy_db_path)
lambdatest_service = LambdaTestService(
    db_path=settings.proxy_db_path,
    username=settings.lt_username,
    access_key=settings.lt_access_key,
    region=settings.lt_region,
)
connected_clients: Set[WebSocket] = set()


async def _broadcast_json(payload: dict) -> None:
    dead: list[WebSocket] = []
    for ws in list(connected_clients):
        try:
            await ws.send_json(payload)
        except Exception:
            dead.append(ws)
    for ws in dead:
        connected_clients.discard(ws)


async def broadcast_snapshot(snap: SessionSnapshot) -> None:
    await _broadcast_json(snap.model_dump())


privacy_service = PrivacyIsolationService(
    db=proxy_manager.db,
    cipher=CredentialCipher(settings.proxy_credential_key),
)
controller = QaAutomationController(
    proxy_manager=proxy_manager,
    on_update=broadcast_snapshot,
    privacy_service=privacy_service,
)

browser_engine = PersistentBrowserEngine(
    headless=settings.headless_browser,
    on_action=_broadcast_json,
    proxy_manager=proxy_manager,
    default_ip_check_url=settings.default_ip_check_url,
    strict_proxy_fail_stop=settings.strict_proxy_fail_stop,
)

autonomous_agent = AutonomousAgentService(
    db_path=settings.proxy_db_path,
    username=settings.lt_username,
    access_key=settings.lt_access_key,
    region=settings.lt_region,
    proxy_credential_key=settings.proxy_credential_key,
    browser_engine=browser_engine,
    main_proxy_manager=proxy_manager,
)

ai_memory_store = AgentMemoryStore(db_path=settings.proxy_db_path)
ai_provider = build_ai_provider(
    provider_name=settings.ai_provider,
    gemini_api_key=settings.gemini_api_key,
    gemini_model=settings.gemini_model,
    gemini_base_url=settings.gemini_base_url,
    timeout_seconds=settings.ai_request_timeout_seconds,
    max_retries=settings.ai_max_retries,
)
ai_tool_registry = AgentToolRegistry(
    controller=controller,
    autonomous_agent=autonomous_agent,
    proxy_manager=proxy_manager,
    lambdatest_service=lambdatest_service,
    lab_service=lab_service,
    memory_store=ai_memory_store,
    browser_engine=browser_engine,
    privacy_service=privacy_service,
    lt_username=settings.lt_username,
    lt_access_key=settings.lt_access_key,
)
ai_orchestrator = CentralAiOrchestrator(
    provider=ai_provider,
    tools=ai_tool_registry,
    memory=ai_memory_store,
    on_event=_broadcast_json,
    extra_secrets=[settings.gemini_api_key, settings.lt_username, settings.lt_access_key],
)
ad_testing_service = AdTestingService(db_path=settings.proxy_db_path, ai_provider=ai_provider)


@asynccontextmanager
async def lifespan(_: FastAPI):
    yield
    await proxy_manager.stop_auto_refresh()
    await controller.stop()
    await lambdatest_service.stop()
    await autonomous_agent.emergency_stop()
    await browser_engine.close_browser()
    if ai_orchestrator.active_task_id:
        try:
            await ai_orchestrator.cancel_task(ai_orchestrator.active_task_id)
        except Exception:
            pass


app = FastAPI(
    title="TabPulse QA API",
    version="1.0.0",
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=settings.cors_origin_list,
    allow_credentials=False,
    allow_methods=["GET", "POST", "DELETE"],
    allow_headers=["Content-Type", "Authorization"],
)


@app.get("/api/health")
async def health():
    return {"status": "ok", "proxydb_configured": bool(settings.proxydb_base_url)}


def _repo_root() -> Path:
    return Path(__file__).resolve().parents[3]


def _resolve_apk_paths() -> dict[str, Path]:
    root = _repo_root()
    candidates = {
        "release": [
            root / "tabpulse-release.apk",
            root / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk",
            root / "public" / "tabpulse-release.apk",
        ],
        "debug": [
            root / "tabpulse-debug.apk",
            root / "public" / "tabpulse-debug.apk",
            root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk",
            root / ".build-outputs" / "app-debug.apk",
        ],
    }
    found: dict[str, Path] = {}
    for variant, paths in candidates.items():
        for candidate in paths:
            if candidate.is_file():
                found[variant] = candidate
                break
    return found


@app.get("/api/apk/info")
async def apk_info():
    apks = _resolve_apk_paths()
    variants = []
    for variant, path in apks.items():
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        variants.append(
            {
                "variant": variant,
                "filename": f"tabpulse-{variant}.apk",
                "size_bytes": path.stat().st_size,
                "sha256": digest,
                "download_url": f"/api/apk/download?variant={variant}",
            }
        )
    return {"available": bool(variants), "variants": variants}


@app.get("/api/apk/download")
async def download_apk(variant: str = Query(default="debug", pattern="^(debug|release)$")):
    apks = _resolve_apk_paths()
    target = apks.get(variant) or (apks.get("debug") if variant == "release" else None)
    if target is None or not target.is_file():
        raise HTTPException(
            status_code=404,
            detail=f"{variant} APK not built yet. Run ./gradlew :app:assembleDebug or :app:assembleRelease.",
        )
    return FileResponse(
        path=target,
        media_type="application/vnd.android.package-archive",
        filename=f"tabpulse-{variant}.apk",
    )


@app.get("/api/state", response_model=SessionSnapshot)
async def get_state():
    return controller.snapshot()


@app.post("/api/session/start")
async def start_session(req: StartSessionRequest):
    try:
        await controller.start(req)
        return controller.snapshot()
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/session/pause")
async def pause_session():
    await controller.pause()
    return controller.snapshot()


@app.post("/api/session/skip")
async def skip_cycle():
    await controller.skip()
    return controller.snapshot()


@app.post("/api/session/stop")
async def stop_session():
    await controller.stop()
    return controller.snapshot()


@app.post("/api/session/reassign-proxy", response_model=SessionSnapshot)
async def reassign_session_proxy(payload: ProxyReassignRequest):
    try:
        return await controller.reassign_session_proxy(payload)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


@app.get("/api/sessions/proxy-history")
async def get_session_proxy_history(limit: int = Query(default=100, ge=1, le=500)):
    return {"records": proxy_manager.list_session_proxy_records(limit=limit)}


@app.delete("/api/sessions/proxy-history")
async def clear_session_proxy_history():
    proxy_manager.clear_session_proxy_records()
    return {"cleared": True}


@app.get("/api/proxies", response_model=ProxyPageResponse)
async def list_proxies(
    search: str = Query(default="", max_length=120),
    protocol: Optional[str] = Query(default=None, max_length=12),
    country: Optional[str] = Query(default=None, max_length=16),
    status: Optional[str] = Query(default=None, max_length=16),
    sort_by: str = Query(default="status", max_length=24),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
):
    return proxy_manager.query_page(
        search=search,
        protocol=protocol,
        country=country,
        status=status,
        sort_by=sort_by,
        page=page,
        page_size=page_size,
    )


@app.get("/api/proxies/health-logs")
async def get_proxy_health_logs(
    limit: int = Query(default=100, ge=1, le=500),
    failures_only: bool = Query(default=False),
):
    return {"logs": proxy_manager.list_health_logs(limit=limit, failures_only=failures_only)}


@app.delete("/api/proxies/health-logs")
async def clear_proxy_health_logs():
    proxy_manager.clear_health_logs()
    controller.log(LogSeverity.INFO, "HEALTH", "Cleared proxy health & failure logs.")
    await controller.broadcast()
    return {"cleared": True}


@app.post("/api/proxies")
async def add_manual_proxy(payload: AddProxyRequest):
    try:
        entry, inserted = proxy_manager.add_manual(payload)
        if not inserted:
            return {"inserted": False, "proxy": entry, "proxies": proxy_manager.list_all()}
        controller.log(LogSeverity.PROXY, "DB", f"Saved {entry.endpoint} ({entry.country}) to SQLite DB.")
        if payload.test_immediately:
            checked = await proxy_manager.check_one(entry.id)
            if checked:
                entry = checked
                controller.log(
                    LogSeverity.PROXY if checked.status.value == "WORKING" else LogSeverity.ERROR,
                    "CHECK",
                    f"{checked.endpoint} -> {checked.status.value}"
                    + (f" ({checked.latency_ms}ms)" if checked.latency_ms else f" ({checked.error_detail})"),
                )
        await controller.broadcast()
        return {"inserted": True, "proxy": entry, "proxies": proxy_manager.list_all()}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


@app.post("/api/proxies/auto-select")
async def auto_select_proxy(payload: Optional[AutoAssignRequest] = None):
    strategy = payload.strategy if payload else controller.proxy_selection_strategy
    selected = proxy_manager.select_proxy(
        strategy=strategy,
        protocol=payload.protocol if payload else None,
        country=payload.country if payload else None,
        current_proxy_id=(payload.current_proxy_id if payload else None) or controller.selected_proxy_id,
        exclude_ids=set(payload.exclude_ids) if payload and payload.exclude_ids else None,
    )
    if not selected:
        raise HTTPException(
            status_code=404,
            detail="No verified working proxies match the selected protocol/country filter. Run Check All first.",
        )
    controller.selected_proxy_id = selected.id
    controller.proxy_selection_strategy = strategy
    proxy_manager.mark_used(selected.id)
    controller.log(
        LogSeverity.PROXY,
        "AUTO",
        f"Auto-assigned {selected.endpoint} ({selected.country}, {selected.success_rate}% ok, {selected.latency_ms}ms, {strategy.value}).",
    )
    await controller.broadcast()
    return {"selected": selected, "strategy": strategy.value}


@app.post("/api/proxies/bulk")
async def add_bulk_proxies(payload: BulkProxyInput):
    added, skipped = proxy_manager.add_bulk(
        payload.raw_text,
        source=payload.source,
        default_protocol=payload.default_protocol,
        default_country=payload.default_country,
    )
    controller.log(LogSeverity.PROXY, "DB", f"Saved {added} proxies to SQLite DB ({skipped} skipped).")
    await controller.broadcast()
    return {"added": added, "skipped": skipped, "proxies": proxy_manager.list_all()}


@app.post("/api/proxies/import-file")
async def import_proxy_file(
    file: UploadFile = File(...),
    default_protocol: str = Form(default="http"),
):
    filename = (file.filename or "upload.txt").strip()
    if not filename.lower().endswith((".txt", ".csv", ".json")):
        raise HTTPException(status_code=400, detail="Only .txt, .csv, or .json files are supported.")
    raw_bytes = await file.read(MAX_IMPORT_BYTES + 1)
    if len(raw_bytes) > MAX_IMPORT_BYTES:
        raise HTTPException(status_code=400, detail=f"File exceeds {MAX_IMPORT_BYTES // 1000} KB limit.")
    try:
        text = raw_bytes.decode("utf-8", errors="ignore")
        added, skipped, fmt = proxy_manager.import_file_content(
            filename=filename,
            content=text,
            default_protocol=default_protocol,
        )
        controller.log(LogSeverity.PROXY, f"{fmt}_IMPORT", f"Imported {added} proxies from {fmt} file ({skipped} skipped).")
        await controller.broadcast()
        return {"added": added, "skipped": skipped, "format": fmt}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


@app.post("/api/proxies/import-proxydb")
async def import_from_proxydb(payload: ProxyDbImportInput):
    try:
        if payload.raw_listing_data and payload.raw_listing_data.strip():
            added, skipped = proxy_manager.import_proxydb_listing_text(
                payload.raw_listing_data, default_protocol=payload.default_protocol
            )
            msg = f"Imported {added} proxies from pasted ProxyDB listing ({skipped} skipped)."
        elif payload.listing_url and payload.listing_url.strip():
            added, skipped, msg = await proxy_manager.fetch_proxydb_public_page(
                payload.listing_url, default_protocol=payload.default_protocol
            )
        else:
            raise ValueError("Provide either pasted ProxyDB public listing data or a https://proxydb.net/ listing URL.")

        controller.log(LogSeverity.PROXY, "PROXYDB", msg)
        await controller.broadcast()
        return {"added": added, "skipped": skipped, "message": msg}
    except Exception as exc:
        safe_msg = mask_proxy_credentials(str(exc))
        controller.log(LogSeverity.ERROR, "PROXYDB", f"ProxyDB import failed: {safe_msg}")
        await controller.broadcast()
        raise HTTPException(status_code=400, detail=safe_msg) from exc


@app.post("/api/proxies/import-feed")
async def import_proxy_feed(payload: FeedImportInput):
    try:
        added, skipped = await proxy_manager.import_from_authorized_feed(
            payload.feed_url,
            settings.authorized_proxy_feed_bearer_token,
            default_protocol=payload.default_protocol,
        )
        controller.log(LogSeverity.PROXY, "FEED", f"Imported & saved {added} proxies ({skipped} skipped).")
        await controller.broadcast()
        return {"added": added, "skipped": skipped, "proxies": proxy_manager.list_all()}
    except Exception as exc:
        safe_msg = mask_proxy_credentials(str(exc))
        controller.log(LogSeverity.ERROR, "FEED", f"Feed import failed: {safe_msg}")
        await controller.broadcast()
        raise HTTPException(status_code=400, detail=safe_msg) from exc


@app.post("/api/proxies/check-all")
async def check_all_proxies():
    working, failed = await proxy_manager.check_all()
    controller.log(LogSeverity.PROXY, "CHECK", f"Sweep finished: {working} working, {failed} failed.")
    await controller.broadcast()
    return {"working": working, "failed": failed}


@app.post("/api/proxies/{proxy_id}/check")
async def check_single_proxy(proxy_id: str):
    result = await proxy_manager.check_one(proxy_id)
    if not result:
        raise HTTPException(status_code=404, detail="Proxy not found")
    await controller.broadcast()
    return result


@app.post("/api/proxies/{proxy_id}/check-playwright")
async def check_single_proxy_playwright(
    proxy_id: str,
    probe_url: str = Query(default="https://example.com", max_length=300),
):
    try:
        result = await proxy_manager.check_with_playwright(proxy_id, probe_url=probe_url)
        if not result:
            raise HTTPException(status_code=404, detail="Proxy not found")
        controller.log(
            LogSeverity.PROXY if result.status.value == "WORKING" else LogSeverity.ERROR,
            "PW_CHECK",
            f"{result.endpoint} Playwright probe -> {result.status.value}"
            + (f" ({result.latency_ms}ms)" if result.latency_ms else f" ({result.error_detail})"),
        )
        await controller.broadcast()
        return result
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


@app.post("/api/proxies/{proxy_id}/verify-ip")
async def verify_proxy_exit_ip(proxy_id: str, payload: Optional[VerifyExitIpRequest] = None):
    if not proxy_manager.get(proxy_id):
        raise HTTPException(status_code=404, detail="Proxy not found")
    try:
        res = await proxy_manager.verify_exit_ip(
            proxy_id=proxy_id,
            ip_check_url=payload.ip_check_url if payload else None,
            use_playwright=bool(payload.use_playwright) if payload else False,
        )
        if res.get("ok"):
            controller.log(
                LogSeverity.PROXY,
                "IP_CHECK",
                f"{res.get('endpoint')} verified exit IP {res.get('verified_exit_ip')} via {res.get('ip_check_url')}.",
            )
        else:
            controller.log(
                LogSeverity.ERROR,
                "IP_CHECK",
                f"{res.get('endpoint')} exit IP verification failed: {res.get('error')}",
            )
        await controller.broadcast()
        return res
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


class ProxyAutoRefreshPayload(BaseModel):
    enabled: bool = False
    interval_seconds: int = Field(default=900, ge=300, le=86400)
    listing_url: str = Field(default="https://proxydb.net/", max_length=300)
    default_protocol: str = Field(default="http", max_length=10)


@app.post("/api/proxies/refresh-proxydb")
async def refresh_proxydb_proxies(
    listing_url: str = Query(default="https://proxydb.net/", max_length=300),
    default_protocol: str = Query(default="http", max_length=10),
    validate_after: bool = Query(default=True),
):
    try:
        result = await proxy_manager.refresh_and_validate_proxydb(
            listing_url=listing_url,
            default_protocol=default_protocol,
            validate_after=validate_after,
        )
        controller.log(LogSeverity.PROXY, "PROXYDB", result["message"])
        await controller.broadcast()
        return result
    except ValueError as exc:
        safe_msg = mask_proxy_credentials(str(exc))
        controller.log(LogSeverity.WARN, "PROXYDB", safe_msg)
        await controller.broadcast()
        raise HTTPException(status_code=400, detail=safe_msg) from exc
    except Exception as exc:
        safe_msg = mask_proxy_credentials(str(exc))
        controller.log(LogSeverity.ERROR, "PROXYDB", f"Refresh failed: {safe_msg}")
        await controller.broadcast()
        raise HTTPException(status_code=502, detail=safe_msg) from exc


@app.get("/api/proxies/auto-refresh")
async def get_proxy_auto_refresh_status():
    return proxy_manager.auto_refresh_status()


@app.post("/api/proxies/auto-refresh")
async def configure_proxy_auto_refresh(payload: ProxyAutoRefreshPayload):
    if payload.enabled:
        status = await proxy_manager.start_auto_refresh(
            interval_seconds=payload.interval_seconds,
            listing_url=payload.listing_url,
            default_protocol=payload.default_protocol,
        )
        controller.log(
            LogSeverity.PROXY,
            "AUTO_REFRESH",
            f"Enabled ProxyDB auto-refresh & validation every {status['interval_seconds']}s.",
        )
    else:
        status = await proxy_manager.stop_auto_refresh()
        controller.log(LogSeverity.PROXY, "AUTO_REFRESH", "Disabled ProxyDB auto-refresh.")
    await controller.broadcast()
    return status


@app.post("/api/proxies/{proxy_id}/verify-lambdatest")
async def verify_proxy_lambdatest_compat(proxy_id: str):
    try:
        result = await proxy_manager.verify_lambdatest_compatibility(
            proxy_id=proxy_id,
            lt_username=settings.lt_username,
            lt_access_key=settings.lt_access_key,
            lt_region=settings.lt_region,
        )
        severity = LogSeverity.PROXY if result["compatible"] else LogSeverity.WARN
        controller.log(
            severity,
            "LT_COMPAT",
            f"Proxy {result['proxy'].endpoint if result.get('proxy') else proxy_id} -> {result['status']}: {result['reason']}",
        )
        await controller.broadcast()
        return result
    except ValueError as exc:
        raise HTTPException(status_code=404, detail=mask_proxy_credentials(str(exc))) from exc


@app.delete("/api/proxies/{proxy_id}")
async def delete_proxy(proxy_id: str):
    if not proxy_manager.remove(proxy_id):
        raise HTTPException(status_code=404, detail="Proxy not found")
    if controller.selected_proxy_id == proxy_id:
        controller.selected_proxy_id = None
    await controller.broadcast()
    return {"deleted": True}


@app.delete("/api/proxies")
async def clear_all_proxies():
    proxy_manager.clear()
    controller.selected_proxy_id = None
    controller.log(LogSeverity.PROXY, "DB", "Cleared all saved proxies from local SQLite DB.")
    await controller.broadcast()
    return {"cleared": True}


@app.delete("/api/logs")
async def clear_logs():
    controller.logs.clear()
    controller.log(LogSeverity.INFO, "SYSTEM", "Log buffer cleared.")
    await controller.broadcast()
    return {"cleared": True}


# ---- Staging Ad QA & Bot Detection Evaluation Lab ----


class LabEventPayload(BaseModel):
    creative_id: str = Field(default="staging-banner-01", max_length=80)
    device_profile: str = Field(default="desktop", max_length=40)
    staging_origin: str = Field(default="http://127.0.0.1:8000", max_length=500)


class StagingCheckPayload(BaseModel):
    staging_url: str = Field(default="http://127.0.0.1:8000/staging-ads/creative", max_length=500)
    allowlisted_origin: str = Field(default="http://127.0.0.1:8000", max_length=500)
    creative_id: str = Field(default="staging-banner-01", max_length=80)
    device_profile: str = Field(default="android", max_length=20)
    proxy_id: Optional[str] = None


@app.get("/staging-ads/creative", response_class=HTMLResponse)
async def serve_staging_creative():
    return """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>TabPulse Staging Ad Creative (Non-Billable)</title>
  <style>
    body { font-family: system-ui, sans-serif; background: #0a0f16; color: #f1f5f9; padding: 20px; }
    .banner { border: 2px dashed #22d3ee; border-radius: 14px; padding: 18px; background: #111b28; max-width: 600px; margin: 0 auto; }
    .tag { font-size: 11px; font-weight: 700; color: #a7f3d0; background: #0a2e24; padding: 3px 8px; border-radius: 6px; display: inline-block; }
    button { margin-top: 12px; padding: 10px 14px; border-radius: 8px; border: 1px solid #22d3ee; background: #0d2e3b; color: #a5f3fc; cursor: pointer; font-weight: 600; }
  </style>
</head>
<body>
  <div class="banner" data-staging-creative="true" data-creative-id="staging-banner-01">
    <span class="tag">STAGING ONLY · NON-BILLABLE · TEST LEDGER</span>
    <h2>Authorized Staging Ad Slot #01</h2>
    <p>Triggers clearly labelled TEST_IMPRESSION and authorized TEST_CLICK events only in the isolated TEST ledger.</p>
    <button type="button" onclick="fetch('/api/lab/events/click', {method:'POST', headers:{'Content-Type':'application/json'}, body: JSON.stringify({creative_id:'staging-banner-01', device_profile:'browser', staging_origin: location.origin})})">
      Trigger Authorized TEST_CLICK
    </button>
  </div>
</body>
</html>"""


@app.get("/api/lab/summary")
async def get_lab_summary():
    return lab_service.summary()


@app.post("/api/lab/events/impression")
async def record_test_impression(payload: LabEventPayload):
    try:
        ev = lab_service.record_test_event(
            event_type="TEST_IMPRESSION",
            creative_id=payload.creative_id,
            device_profile=payload.device_profile,
            staging_origin=payload.staging_origin,
            notes="Non-billable TEST_IMPRESSION recorded.",
        )
        return ev
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/lab/events/click")
async def record_test_click(payload: LabEventPayload):
    try:
        ev = lab_service.record_test_event(
            event_type="TEST_CLICK",
            creative_id=payload.creative_id,
            device_profile=payload.device_profile,
            staging_origin=payload.staging_origin,
            notes="Authorized staging TEST_CLICK recorded (excluded from billing).",
        )
        return ev
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/lab/run-staging-check")
async def run_staging_check(payload: StagingCheckPayload):
    proxy = proxy_manager.get(payload.proxy_id) if payload.proxy_id else None
    try:
        result = await lab_service.run_staging_playwright_check(
            staging_url=payload.staging_url,
            creative_id=payload.creative_id,
            device_key=payload.device_profile,
            proxy_server=proxy.endpoint if proxy else None,
            allowlisted_origin=payload.allowlisted_origin,
        )
        if proxy:
            proxy_manager.mark_used(proxy.id)
        controller.log(LogSeverity.CYCLE, "LAB", f"Staging check finished ({payload.device_profile}, non-billable).")
        await controller.broadcast()
        return result
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/lab/bot-eval")
async def run_bot_eval(device_profile: str = "desktop"):
    summary = lab_service.run_synthetic_bot_eval(device_profile)
    controller.log(LogSeverity.INFO, "BOT_EVAL", "Completed synthetic bot-detection evaluation.")
    await controller.broadcast()
    return summary


@app.get("/api/lab/screenshots/{filename}")
async def get_lab_screenshot(filename: str):
    if "/" in filename or "\\" in filename or ".." in filename or not filename.endswith(".png"):
        raise HTTPException(status_code=400, detail="Invalid filename")
    target = (SCREENSHOTS_DIR / filename).resolve()
    if not str(target).startswith(str(SCREENSHOTS_DIR.resolve()) + "/") or not target.exists():
        raise HTTPException(status_code=404, detail="Screenshot not found")
    return FileResponse(str(target), media_type="image/png")


@app.get("/api/lab/report.csv", response_class=PlainTextResponse)
async def download_lab_csv():
    return PlainTextResponse(
        content=lab_service.export_csv(),
        media_type="text/csv",
        headers={"Content-Disposition": "attachment; filename=tabpulse_lab_report.csv"},
    )


@app.delete("/api/lab/test-ledger")
async def clear_lab_test_ledger():
    lab_service.clear_test_ledger()
    return {"cleared": True}


# ---- AI-Powered Website Ad Testing Automation System (Playwright) ----


@app.get("/ad-testing/sandbox", response_class=HTMLResponse)
async def serve_ad_testing_sandbox():
    return render_ad_sandbox_html()


@app.get("/ad-testing/destination", response_class=HTMLResponse)
async def serve_ad_testing_destination(slot: str = "sandbox"):
    return render_ad_destination_html(slot)


@app.post("/api/ad-testing/scan")
async def scan_website_ads(payload: AdScanRequest):
    proxy = proxy_manager.get(payload.proxy_id) if payload.proxy_id else None
    proxy_cfg = {"server": proxy.endpoint} if proxy else None
    try:
        report = await ad_testing_service.scan_website(
            url=payload.url,
            viewport=payload.viewport,
            proxy_config=proxy_cfg,
            authorized_owner=payload.authorized_owner,
        )
        if proxy:
            proxy_manager.mark_used(proxy.id)
        controller.log(
            LogSeverity.INFO,
            "AD_QA",
            f"Scanned {report.url} ({report.viewport}): detected {report.total_detected} ad element(s).",
        )
        await controller.broadcast()
        return report
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Playwright ad scan error: {str(exc)[:180]}") from exc


@app.post("/api/ad-testing/test")
async def test_website_ads(payload: AdTestRunRequest):
    proxy = proxy_manager.get(payload.proxy_id) if payload.proxy_id else None
    proxy_cfg = {"server": proxy.endpoint} if proxy else None
    try:
        report = await ad_testing_service.test_ads(
            url=payload.url,
            viewport=payload.viewport,
            ad_ids=payload.ad_ids,
            proxy_config=proxy_cfg,
            authorized_owner=payload.authorized_owner,
            allow_sandbox_clicks=payload.allow_sandbox_clicks,
        )
        if proxy:
            proxy_manager.mark_used(proxy.id)
        controller.log(
            LogSeverity.CYCLE,
            "AD_QA",
            f"Ad Test [{report.viewport}] -> Passed={report.passed_count}, Failed={report.failed_count}, Pending={report.pending_count}.",
        )
        await controller.broadcast()
        return report
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Playwright ad test error: {str(exc)[:180]}") from exc


@app.get("/api/ad-testing/history")
async def list_ad_testing_history(limit: int = Query(default=25, ge=1, le=100)):
    return {"reports": ad_testing_service.list_history(limit=limit)}


@app.delete("/api/ad-testing/history")
async def clear_ad_testing_history():
    ad_testing_service.clear_history()
    return {"cleared": True}


@app.get("/api/ad-testing/screenshots/{filename}")
async def get_ad_testing_screenshot(filename: str):
    if "/" in filename or "\\" in filename or ".." in filename or not filename.endswith(".png"):
        raise HTTPException(status_code=400, detail="Invalid filename")
    target = (SCREENSHOTS_DIR / filename).resolve()
    if not str(target).startswith(str(SCREENSHOTS_DIR.resolve()) + "/") or not target.exists():
        raise HTTPException(status_code=404, detail="Screenshot not found")
    return FileResponse(str(target), media_type="image/png")


# ---- LambdaTest Real Device Automation – Ad Testing Mode ----


@app.get("/api/lambdatest/status")
async def get_lambdatest_status():
    return lambdatest_service.snapshot()


@app.post("/api/lambdatest/test-connection")
async def test_lambdatest_connection():
    return await lambdatest_service.test_connection()


@app.post("/api/lambdatest/start")
async def start_lambdatest(payload: LtStartRequest):
    try:
        await lambdatest_service.start(payload)
        return lambdatest_service.snapshot()
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/lambdatest/pause")
async def pause_lambdatest():
    await lambdatest_service.pause()
    return lambdatest_service.snapshot()


@app.post("/api/lambdatest/resume")
async def resume_lambdatest():
    await lambdatest_service.resume()
    return lambdatest_service.snapshot()


@app.post("/api/lambdatest/stop")
async def stop_lambdatest():
    await lambdatest_service.stop()
    return lambdatest_service.snapshot()


@app.get("/api/lambdatest/reports")
async def list_lambdatest_reports(limit: int = Query(default=100, ge=1, le=300)):
    return {"reports": lambdatest_service.list_reports(limit=limit)}


@app.delete("/api/lambdatest/reports")
async def clear_lambdatest_reports():
    lambdatest_service.clear_reports()
    return {"cleared": True}


# ---- LambdaTest Automatic Device Assignment Engine & Cloud Workflow Runner ----


@app.get("/api/lambdatest/devices/inventory")
async def list_lambdatest_device_inventory():
    devices = lambdatest_service.device_engine.list_inventory()
    return {
        "configured": lambdatest_service.is_configured,
        "provider": "LambdaTest Real Cloud",
        "devices": [d.to_dict() for d in devices],
    }


@app.post("/api/lambdatest/devices/refresh")
async def refresh_lambdatest_device_inventory():
    return await lambdatest_service.refresh_device_inventory()


@app.post("/api/lambdatest/devices/assign")
async def assign_lambdatest_device(payload: CloudAutomationAssignRequest):
    return await lambdatest_service.assign_device_for_automation(payload)


@app.post("/api/lambdatest/devices/release")
async def release_lambdatest_device(payload: CloudAutomationReleaseRequest):
    return lambdatest_service.release_device_for_automation(payload)


@app.get("/api/lambdatest/devices/assignments")
async def list_lambdatest_device_assignments(limit: int = Query(default=100, ge=1, le=300)):
    records = lambdatest_service.device_engine.list_assignments(limit=limit)
    return {"assignments": [r.to_dict() for r in records]}


@app.get("/api/lambdatest/automations/status")
async def get_cloud_automation_status():
    return lambdatest_service.automation_status_snapshot()


@app.post("/api/lambdatest/automations/run")
async def start_cloud_automation_workflow(payload: CloudAutomationRunRequest):
    try:
        return await lambdatest_service.start_automation_workflow(payload)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/lambdatest/automations/pause")
async def pause_cloud_automation_workflow():
    return await lambdatest_service.pause_automation()


@app.post("/api/lambdatest/automations/resume")
async def resume_cloud_automation_workflow():
    return await lambdatest_service.resume_automation()


@app.post("/api/lambdatest/automations/stop")
async def stop_cloud_automation_workflow():
    return await lambdatest_service.stop_automation()


# ---- Autonomous AI Agent Mode + Multi-Tab Website QA Mode ----


class AgentTogglePayload(BaseModel):
    enabled: bool


class AgentSingleTestPayload(BaseModel):
    website_url: str = Field(..., min_length=4, max_length=1000)
    execution_mode: str = Field(default="auto", max_length=24)


@app.get("/api/agent/status")
async def get_agent_status():
    return autonomous_agent.snapshot()


@app.post("/api/agent/toggle")
async def toggle_agent_mode(payload: AgentTogglePayload):
    return autonomous_agent.set_enabled(payload.enabled)


@app.post("/api/agent/start")
async def start_agent_mode(payload: AgentStartRequest):
    try:
        await autonomous_agent.start(payload)
        return autonomous_agent.snapshot()
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc


@app.post("/api/agent/pause")
async def pause_agent_mode():
    await autonomous_agent.pause()
    return autonomous_agent.snapshot()


@app.post("/api/agent/resume")
async def resume_agent_mode():
    await autonomous_agent.resume()
    return autonomous_agent.snapshot()


@app.post("/api/agent/emergency-stop")
async def emergency_stop_agent():
    await autonomous_agent.emergency_stop()
    return autonomous_agent.snapshot()


@app.post("/api/agent/test-single-device")
async def test_agent_single_device(payload: AgentSingleTestPayload):
    try:
        return await autonomous_agent.test_single_device(
            payload.website_url,
            execution_mode=payload.execution_mode,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc


@app.get("/api/agent/sessions")
async def list_agent_sessions(limit: int = Query(default=80, ge=1, le=250)):
    return {"sessions": autonomous_agent.list_sessions(limit=limit)}


@app.get("/api/agent/decisions")
async def list_agent_decisions(limit: int = Query(default=120, ge=1, le=300)):
    return {"decisions": autonomous_agent.list_decisions(limit=limit)}


@app.get("/api/agent/recoveries")
async def list_agent_recoveries(limit: int = Query(default=100, ge=1, le=250)):
    return {"recoveries": autonomous_agent.list_recoveries(limit=limit)}


@app.delete("/api/agent/history")
async def clear_agent_history():
    autonomous_agent.clear_history()
    return {"cleared": True}


@app.get("/api/agent/proxies")
async def list_agent_proxies():
    return {
        "proxies": autonomous_agent.proxy_manager.list_proxies(),
        "counts": autonomous_agent.proxy_manager.summary_counts(),
    }


@app.post("/api/agent/proxies")
async def add_agent_proxy(payload: AgentProxyAddRequest):
    try:
        proxy = autonomous_agent.proxy_manager.add_approved_proxy(payload)
        if payload.check_now:
            checked = await autonomous_agent.proxy_manager.check_proxy_health(proxy.id)
            proxy = checked or proxy
        return {"proxy": proxy, "counts": autonomous_agent.proxy_manager.summary_counts()}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc


@app.post("/api/agent/proxies/{proxy_id}/check")
async def check_agent_proxy(proxy_id: str):
    res = await autonomous_agent.proxy_manager.check_proxy_health(proxy_id)
    if not res:
        raise HTTPException(status_code=404, detail="Approved proxy not found.")
    return {"proxy": res, "counts": autonomous_agent.proxy_manager.summary_counts()}


@app.post("/api/agent/proxies/check-all")
async def check_all_agent_proxies():
    proxies = await autonomous_agent.proxy_manager.check_all_health()
    return {"proxies": proxies, "counts": autonomous_agent.proxy_manager.summary_counts()}


@app.delete("/api/agent/proxies/{proxy_id}")
async def delete_agent_proxy(proxy_id: str):
    autonomous_agent.proxy_manager.remove_proxy(proxy_id)
    return {"deleted": True, "counts": autonomous_agent.proxy_manager.summary_counts()}


# ---- Central AI Brain Orchestrator Endpoints ----


class AiCommandRequest(BaseModel):
    command: str = Field(default="", max_length=1200)
    confirm: bool = False
    task_id: Optional[str] = Field(default=None, max_length=64)
    use_gemini: bool = True
    async_mode: bool = False


class AiResumeRequest(BaseModel):
    confirm: bool = True
    use_gemini: bool = True


@app.post("/api/ai/command")
async def run_ai_command(payload: AiCommandRequest):
    try:
        task = await ai_orchestrator.submit_command(
            payload.command,
            confirm=payload.confirm,
            task_id=payload.task_id,
            use_gemini=payload.use_gemini,
            wait_for_completion=not payload.async_mode,
        )
        return {"task": task, "status": ai_orchestrator.status_snapshot()}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=ai_orchestrator._safe(str(exc))) from exc


@app.get("/api/ai/status")
async def get_ai_status():
    return ai_orchestrator.status_snapshot()


@app.get("/api/ai/tasks")
async def list_ai_tasks(
    limit: int = Query(default=30, ge=1, le=200),
    status: Optional[str] = Query(default=None, max_length=32),
):
    return {"tasks": ai_memory_store.list_tasks(limit=limit, status=status)}


@app.get("/api/ai/history")
async def get_ai_history(
    task_id: Optional[str] = Query(default=None, max_length=64),
    limit: int = Query(default=60, ge=1, le=200),
):
    return {
        "tasks": ai_memory_store.list_tasks(limit=min(limit, 50)),
        "tool_executions": ai_memory_store.list_tool_executions(task_id=task_id, limit=limit),
        "memories": ai_memory_store.list_memories(limit=30),
        "preferences": ai_memory_store.get_preferences(),
    }


@app.post("/api/ai/tasks/{task_id}/cancel")
async def cancel_ai_task(task_id: str):
    try:
        task = await ai_orchestrator.cancel_task(task_id)
        return {"task": task, "status": ai_orchestrator.status_snapshot()}
    except ValueError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@app.post("/api/ai/tasks/{task_id}/resume")
async def resume_ai_task(task_id: str, payload: Optional[AiResumeRequest] = None):
    try:
        confirm = payload.confirm if payload else True
        use_gemini = payload.use_gemini if payload else True
        task = await ai_orchestrator.resume_task(task_id, confirm=confirm, use_gemini=use_gemini)
        return {"task": task, "status": ai_orchestrator.status_snapshot()}
    except ValueError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@app.get("/api/ai/integrations")
async def get_ai_integrations():
    return ai_orchestrator.integrations_snapshot()


@app.post("/api/ai/integrations/test")
async def test_ai_integrations():
    return await ai_orchestrator.test_integrations()


@app.get("/api/ai/memory")
async def get_ai_memory(limit: int = Query(default=40, ge=1, le=200)):
    return {
        "memories": ai_memory_store.list_memories(limit=limit),
        "preferences": ai_memory_store.get_preferences(),
    }


@app.delete("/api/ai/memory")
async def clear_ai_memory():
    ai_memory_store.clear_memories()
    return {"cleared": True}


@app.get("/api/ai/browser/status")
async def get_ai_browser_status():
    return browser_engine.status_snapshot()


@app.post("/api/ai/browser/pause")
async def pause_ai_browser():
    return await browser_engine.pause()


@app.post("/api/ai/browser/resume")
async def resume_ai_browser():
    return await browser_engine.resume()


@app.post("/api/ai/browser/close")
async def close_ai_browser():
    return await browser_engine.close_browser()


@app.get("/api/ai/browser/proxy/status")
async def get_ai_browser_proxy_status():
    return browser_engine.status_snapshot()


@app.post("/api/ai/browser/proxy/reassign")
async def reassign_ai_browser_proxy(payload: Optional[ProxyReassignRequest] = None):
    req = payload or ProxyReassignRequest()
    try:
        snap = await browser_engine.reassign_proxy(
            proxy_id=req.proxy_id,
            strategy=req.strategy.value,
            protocol=req.protocol,
            country=req.country,
            verify_exit_ip=req.verify_exit_ip,
            ip_check_url=req.ip_check_url,
        )
        await _broadcast_json({"type": "browser_status", **snap})
        return snap
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


@app.post("/api/ai/browser/proxy/verify-ip")
async def verify_ai_browser_proxy_ip(payload: Optional[VerifyExitIpRequest] = None):
    try:
        res = await browser_engine.verify_active_proxy_ip(
            ip_check_url=payload.ip_check_url if payload else None,
        )
        await _broadcast_json({"type": "browser_status", **browser_engine.status_snapshot()})
        return res
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=400, detail=mask_proxy_credentials(str(exc))) from exc


# ---- Secure Browser Privacy, Isolation & 34-Point IVT Safety Guardrails ----


@app.get("/api/privacy/presets")
async def list_privacy_presets():
    return get_privacy_presets()


@app.get("/api/privacy/credentials")
async def list_qa_credentials():
    return {"credentials": privacy_service.list_credentials()}


@app.post("/api/privacy/credentials")
async def save_qa_credential(payload: QaCredentialCreate):
    try:
        saved = privacy_service.save_credential(payload)
        controller.log(LogSeverity.INFO, "VAULT", f"Saved encrypted QA credentials for {saved.origin_url} ({saved.label}).")
        await controller.broadcast()
        return {"credential": saved}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.delete("/api/privacy/credentials/{cred_id}")
async def delete_qa_credential(cred_id: str):
    if not privacy_service.delete_credential(cred_id):
        raise HTTPException(status_code=404, detail="Credential not found")
    return {"deleted": True}


@app.get("/api/privacy/diagnostics")
async def list_privacy_diagnostics(limit: int = Query(default=40, ge=1, le=200)):
    return {"reports": privacy_service.list_diagnostic_reports(limit=limit)}


@app.delete("/api/privacy/diagnostics")
async def clear_privacy_diagnostics():
    privacy_service.clear_privacy_diagnostics()
    return {"cleared": True}


@app.post("/api/privacy/diagnostics/run")
async def run_privacy_diagnostic(payload: PrivacyDiagnosticRunRequest):
    try:
        report = await privacy_service.run_live_privacy_diagnostic(
            target_url=payload.target_url,
            privacy_config=payload.privacy_config,
            proxy_manager=proxy_manager,
            proxy_id=payload.proxy_id,
            verify_exit_ip=payload.verify_exit_ip,
            ip_check_url=payload.ip_check_url or settings.default_ip_check_url,
        )
        controller.last_privacy_report = report
        controller.log(
            LogSeverity.INFO,
            "PRIVACY",
            f"Diagnostics {report.isolation_id}: WebRTC={report.webrtc_status}, Cleanup={report.cleanup_verified}, IVT={report.ivt_guard_status}.",
        )
        await controller.broadcast()
        return {"report": report}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/privacy/ivt-audit")
async def run_ivt_safety_audit(payload: IvtAuditRequest):
    return IvtSafetyDefense.audit_session_compliance(
        target_url=payload.target_url,
        block_third_party_ads=payload.block_third_party_ads,
        safe_test_mode=payload.safe_test_mode,
        custom_actions=payload.custom_actions,
        action_script=payload.action_script,
        privacy_config=payload.privacy_config,
        dwell_seconds=payload.dwell_seconds,
        max_cycles=payload.max_cycles,
    )


@app.websocket("/ws/events")
async def websocket_events(ws: WebSocket):
    await ws.accept()
    connected_clients.add(ws)
    try:
        await ws.send_json(controller.snapshot().model_dump())
        while True:
            await asyncio.sleep(15)
            await ws.send_json(controller.snapshot().model_dump())
    except WebSocketDisconnect:
        connected_clients.discard(ws)
    except Exception:
        connected_clients.discard(ws)
