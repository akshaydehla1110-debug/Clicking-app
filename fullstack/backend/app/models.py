from enum import Enum
from typing import Optional
from pydantic import BaseModel, Field


class SessionState(str, Enum):
    IDLE = "IDLE"
    RUNNING = "RUNNING"
    PAUSED = "PAUSED"
    STOPPING = "STOPPING"
    ERROR = "ERROR"


class ProxyStatus(str, Enum):
    UNTESTED = "UNTESTED"
    CHECKING = "CHECKING"
    WORKING = "WORKING"
    FAILED = "FAILED"


class ProxyConnectionStatus(str, Enum):
    UNVERIFIED = "UNVERIFIED"
    VALIDATING = "VALIDATING"
    CONNECTED = "CONNECTED"
    FAILED = "FAILED"


class ProxySelectionStrategy(str, Enum):
    BEST_QUALITY = "BEST_QUALITY"
    LOWEST_LATENCY = "LOWEST_LATENCY"
    ROUND_ROBIN = "ROUND_ROBIN"


class LogSeverity(str, Enum):
    INFO = "INFO"
    CYCLE = "CYCLE"
    PROXY = "PROXY"
    BLOCKED = "BLOCKED"
    WARNING = "WARN"
    ERROR = "ERROR"


class ProxyEntry(BaseModel):
    id: str
    label: str = ""
    endpoint: str
    host: str
    port: int
    protocol: str = "http"
    country: str = "UNKNOWN"
    anonymity: str = ""
    has_auth: bool = False
    source: str = "Manual"
    status: ProxyStatus = ProxyStatus.UNTESTED
    connection_status: ProxyConnectionStatus = ProxyConnectionStatus.UNVERIFIED
    verified_exit_ip: Optional[str] = None
    last_ip_checked_at: Optional[str] = None
    latency_ms: Optional[int] = None
    avg_latency_ms: Optional[int] = None
    success_count: int = 0
    failure_count: int = 0
    success_rate: float = 0.0
    last_checked_at: Optional[str] = None
    error_detail: Optional[str] = None
    created_at: str = ""
    last_used_at: Optional[str] = None
    protocol_ok: Optional[bool] = None
    auth_required: bool = False
    lt_compat_status: str = "UNTESTED"
    lt_compat_note: Optional[str] = None
    lt_checked_at: Optional[str] = None


class ProxyHealthLog(BaseModel):
    id: str
    proxy_id: str
    endpoint: str
    status: ProxyStatus
    latency_ms: Optional[int] = None
    error_detail: Optional[str] = None
    check_mode: str = "TCP"
    checked_at: str


class SessionProxyRecord(BaseModel):
    id: str
    session_id: str
    source: str = "playwright_browser"
    target_url: str = ""
    proxy_id: Optional[str] = None
    proxy_endpoint: str
    connection_status: str = "UNVERIFIED"
    verified_exit_ip: Optional[str] = None
    reassigned_from_proxy_id: Optional[str] = None
    error_detail: Optional[str] = None
    started_at: str = ""
    ended_at: Optional[str] = None


class ProxyPageResponse(BaseModel):
    proxies: list[ProxyEntry]
    total: int
    page: int
    page_size: int
    total_pages: int
    counts: dict[str, int]
    avg_latency_ms: Optional[int] = None
    lt_compatible_count: int = 0
    countries: list[str]
    protocols: list[str]


class AddProxyRequest(BaseModel):
    label: str = Field(default="", max_length=80)
    protocol: str = Field(default="http")
    host: str = Field(..., min_length=1, max_length=255)
    port: int = Field(..., ge=1, le=65535)
    country: str = Field(default="UNKNOWN", max_length=16)
    has_auth: bool = False
    username: str = Field(default="", max_length=128)
    password: str = Field(default="", max_length=256)
    test_immediately: bool = True


class BulkProxyInput(BaseModel):
    raw_text: str = Field(..., min_length=1, max_length=250_000)
    source: str = Field(default="User List", max_length=60)
    default_protocol: str = Field(default="http", max_length=12)
    default_country: str = Field(default="UNKNOWN", max_length=16)


class FeedImportInput(BaseModel):
    feed_url: str = Field(..., min_length=8, max_length=1000)
    default_protocol: str = Field(default="http", max_length=12)


class ProxyDbImportInput(BaseModel):
    listing_url: Optional[str] = Field(default=None, max_length=500)
    raw_listing_data: Optional[str] = Field(default=None, max_length=300_000)
    default_protocol: str = Field(default="http", max_length=12)


class AutoAssignRequest(BaseModel):
    protocol: Optional[str] = None
    country: Optional[str] = None
    strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY
    current_proxy_id: Optional[str] = None
    exclude_ids: list[str] = Field(default_factory=list)


class ProxyReassignRequest(BaseModel):
    proxy_id: Optional[str] = None
    strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY
    protocol: Optional[str] = None
    country: Optional[str] = None
    verify_exit_ip: bool = False
    ip_check_url: Optional[str] = Field(default=None, max_length=300)


class VerifyExitIpRequest(BaseModel):
    ip_check_url: Optional[str] = Field(default=None, max_length=300)
    use_playwright: bool = False


class QaActionType(str, Enum):
    OPEN_PAGE = "OPEN_PAGE"
    WAIT = "WAIT"
    SCROLL_DOWN = "SCROLL_DOWN"
    SCROLL_UP = "SCROLL_UP"
    CLICK = "CLICK"
    FILL_INPUT = "FILL_INPUT"
    WAIT_FOR_ELEMENT = "WAIT_FOR_ELEMENT"
    GO_BACK = "GO_BACK"
    GO_FORWARD = "GO_FORWARD"
    RELOAD = "RELOAD"
    SCREENSHOT = "SCREENSHOT"


class EditableQaAction(BaseModel):
    action_type: QaActionType
    selector: str = Field(default="", max_length=300)
    value: str = Field(default="", max_length=500)
    amount: int = Field(default=500, ge=0, le=5000)
    note: str = Field(default="", max_length=160)


class PrivacyProfileConfig(BaseModel):
    isolate_context: bool = True
    clear_session_on_exit: bool = True
    device_profile: str = Field(default="desktop_chromium", max_length=40)
    geolocation_preset: str = Field(default="NONE", max_length=24)
    custom_latitude: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    custom_longitude: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    custom_timezone: Optional[str] = Field(default=None, max_length=64)
    granted_permissions: list[str] = Field(default_factory=list)
    run_webrtc_dns_check: bool = True
    credential_id: Optional[str] = Field(default=None, max_length=64)


class QaCredentialCreate(BaseModel):
    label: str = Field(..., min_length=1, max_length=80)
    origin_url: str = Field(..., min_length=4, max_length=300)
    username: str = Field(..., min_length=1, max_length=128)
    password: str = Field(..., min_length=1, max_length=256)
    username_selector: str = Field(default="", max_length=160)
    password_selector: str = Field(default="", max_length=160)


class QaCredentialView(BaseModel):
    id: str
    label: str
    origin_url: str
    username_selector: str = ""
    password_selector: str = ""
    has_secret: bool = True
    created_at: str


class PrivacyDiagnosticReport(BaseModel):
    id: str
    session_id: str
    isolation_id: str
    target_url: str
    device_profile: str
    geolocation_label: str
    proxy_endpoint: str
    verified_exit_ip: Optional[str] = None
    cookies_isolated: bool = True
    cookies_detected: int = 0
    cookies_cleared: bool = True
    permissions_enforced: list[str] = Field(default_factory=list)
    permission_states: dict[str, str] = Field(default_factory=dict)
    webrtc_status: str = "UNKNOWN"
    dns_privacy_status: str = "UNKNOWN"
    responsive_overflow: bool = False
    ivt_guard_status: str = "COMPLIANT"
    ivt_protected_count: int = 34
    cleanup_verified: bool = True
    notes: str = ""
    created_at: str


class IvtAuditIndicator(BaseModel):
    index: int
    name: str
    category: str
    status: str
    safeguard: str


class IvtAuditResponse(BaseModel):
    overall_status: str
    total_indicators: int
    protected_count: int
    blocked_count: int
    blocked_reasons: list[str] = Field(default_factory=list)
    indicators: list[IvtAuditIndicator] = Field(default_factory=list)


class IvtAuditRequest(BaseModel):
    target_url: str = Field(default="https://example.com", max_length=1000)
    block_third_party_ads: bool = True
    safe_test_mode: bool = True
    dwell_seconds: int = Field(default=60, ge=5, le=300)
    max_cycles: int = Field(default=0, ge=0, le=999)
    action_script: str = Field(default="", max_length=4000)
    custom_actions: list[EditableQaAction] = Field(default_factory=list)
    privacy_config: PrivacyProfileConfig = Field(default_factory=PrivacyProfileConfig)


class PrivacyDiagnosticRunRequest(BaseModel):
    target_url: str = Field(default="https://example.com", max_length=1000)
    proxy_id: Optional[str] = None
    verify_exit_ip: bool = False
    ip_check_url: Optional[str] = Field(default=None, max_length=300)
    privacy_config: PrivacyProfileConfig = Field(default_factory=PrivacyProfileConfig)


class StartSessionRequest(BaseModel):
    target_url: str = "https://example.com"
    dwell_seconds: int = Field(default=60, ge=5, le=300)
    max_cycles: int = Field(default=0, ge=0, le=999)
    safe_test_mode: bool = True
    block_third_party_ads: bool = True
    auto_select_working_proxy: bool = True
    proxy_selection_strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY
    auto_failover: bool = True
    stop_on_proxy_failure: bool = False
    keep_session_proxy_sticky: bool = True
    verify_exit_ip: bool = False
    ip_check_url: Optional[str] = Field(default=None, max_length=300)
    preferred_protocol: Optional[str] = None
    preferred_country: Optional[str] = None
    selected_proxy_id: Optional[str] = None
    headless: bool = True
    keep_alive: bool = False
    custom_actions: list[EditableQaAction] = Field(default_factory=list)
    action_script: str = Field(default="", max_length=4000)
    privacy_config: PrivacyProfileConfig = Field(default_factory=PrivacyProfileConfig)


class LogEvent(BaseModel):
    timestamp: str
    severity: LogSeverity
    tag: str
    message: str


class TabSnapshot(BaseModel):
    tab_id: int
    url: str
    state: str
    proxy_id: Optional[str] = None
    proxy_used: Optional[str] = None
    proxy_connection_status: Optional[str] = None
    verified_exit_ip: Optional[str] = None
    isolation_id: Optional[str] = None
    cleanup_verified: Optional[bool] = None
    load_ms: Optional[int] = None
    blocked_ads: int = 0
    error: Optional[str] = None


class SessionSnapshot(BaseModel):
    state: SessionState
    safe_test_mode: bool
    block_third_party_ads: bool
    dwell_seconds: int
    remaining_seconds: int
    cycle_count: int
    max_cycles: int
    total_blocked_ads: int
    total_errors: int
    selected_proxy_id: Optional[str] = None
    assigned_proxy_endpoint: Optional[str] = None
    proxy_connection_status: str = "UNVERIFIED"
    verified_exit_ip: Optional[str] = None
    proxy_error: Optional[str] = None
    auto_select_working_proxy: bool = True
    proxy_selection_strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY
    auto_failover: bool = True
    stop_on_proxy_failure: bool = False
    failover_count: int = 0
    isolation_id: Optional[str] = None
    cleanup_status: str = "IDLE"
    last_privacy_report: Optional[PrivacyDiagnosticReport] = None
    active_tab: Optional[TabSnapshot] = None
    recent_tabs: list[TabSnapshot] = []
    proxies: list[ProxyEntry] = []
    logs: list[LogEvent] = []

