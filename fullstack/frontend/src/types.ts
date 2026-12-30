export type SessionState = "IDLE" | "RUNNING" | "PAUSED" | "STOPPING" | "ERROR";
export type ProxyStatus = "UNTESTED" | "CHECKING" | "WORKING" | "FAILED";
export type ProxyConnectionStatus = "UNVERIFIED" | "VALIDATING" | "CONNECTED" | "FAILED";
export type ProxySelectionStrategy = "BEST_QUALITY" | "LOWEST_LATENCY" | "ROUND_ROBIN";
export type LogSeverity = "INFO" | "CYCLE" | "PROXY" | "BLOCKED" | "WARN" | "ERROR";

export interface ProxyEntry {
  id: string;
  label: string;
  endpoint: string;
  host: string;
  port: number;
  protocol: string;
  country: string;
  anonymity: string;
  has_auth: boolean;
  source: string;
  status: ProxyStatus;
  connection_status?: ProxyConnectionStatus;
  verified_exit_ip?: string | null;
  last_ip_checked_at?: string | null;
  latency_ms: number | null;
  avg_latency_ms: number | null;
  success_count: number;
  failure_count: number;
  success_rate: number;
  last_checked_at: string | null;
  error_detail: string | null;
  protocol_ok?: boolean | null;
  auth_required?: boolean;
  lt_compat_status?: string;
  lt_compat_note?: string | null;
  lt_checked_at?: string | null;
  created_at: string;
  last_used_at: string | null;
}

export interface SessionProxyRecord {
  id: string;
  session_id: string;
  source: string;
  target_url: string;
  proxy_id: string | null;
  proxy_endpoint: string;
  connection_status: ProxyConnectionStatus | string;
  verified_exit_ip: string | null;
  reassigned_from_proxy_id: string | null;
  error_detail: string | null;
  started_at: string;
  ended_at: string | null;
}

export interface ProxyHealthLog {
  id: string;
  proxy_id: string;
  endpoint: string;
  status: ProxyStatus;
  latency_ms: number | null;
  error_detail: string | null;
  check_mode: string;
  checked_at: string;
}

export interface ProxyPageResponse {
  proxies: ProxyEntry[];
  total: number;
  page: number;
  page_size: number;
  total_pages: number;
  counts: Record<string, number>;
  countries: string[];
  protocols: string[];
  avg_latency_ms?: number | null;
  lt_compatible_count?: number;
}

export type QaActionType =
  | "OPEN_PAGE"
  | "WAIT"
  | "SCROLL_DOWN"
  | "SCROLL_UP"
  | "CLICK"
  | "FILL_INPUT"
  | "WAIT_FOR_ELEMENT"
  | "GO_BACK"
  | "GO_FORWARD"
  | "RELOAD"
  | "SCREENSHOT";

export interface EditableQaAction {
  action_type: QaActionType;
  selector: string;
  value: string;
  amount: number;
  note: string;
}

export interface PrivacyProfileConfig {
  isolate_context: boolean;
  clear_session_on_exit: boolean;
  device_profile: string;
  geolocation_preset: string;
  custom_latitude?: number | null;
  custom_longitude?: number | null;
  custom_timezone?: string | null;
  granted_permissions: string[];
  run_webrtc_dns_check: boolean;
  credential_id?: string | null;
}

export interface QaCredentialView {
  id: string;
  label: string;
  origin_url: string;
  username_selector: string;
  password_selector: string;
  has_secret: boolean;
  created_at: string;
}

export interface PrivacyDiagnosticReport {
  id: string;
  session_id: string;
  isolation_id: string;
  target_url: string;
  device_profile: string;
  geolocation_label: string;
  proxy_endpoint: string;
  verified_exit_ip: string | null;
  cookies_isolated: boolean;
  cookies_detected: number;
  cookies_cleared: boolean;
  permissions_enforced: string[];
  permission_states: Record<string, string>;
  webrtc_status: string;
  dns_privacy_status: string;
  responsive_overflow: boolean;
  ivt_guard_status: string;
  ivt_protected_count: number;
  cleanup_verified: boolean;
  notes: string;
  created_at: string;
}

export interface IvtAuditIndicator {
  index: number;
  name: string;
  category: string;
  status: string;
  safeguard: string;
}

export interface IvtAuditResponse {
  overall_status: string;
  total_indicators: number;
  protected_count: number;
  blocked_count: number;
  blocked_reasons: string[];
  indicators: IvtAuditIndicator[];
}

export interface TabSnapshot {
  tab_id: number;
  url: string;
  state: string;
  proxy_id?: string | null;
  proxy_used: string | null;
  proxy_connection_status?: ProxyConnectionStatus | string | null;
  verified_exit_ip?: string | null;
  isolation_id?: string | null;
  cleanup_verified?: boolean | null;
  load_ms: number | null;
  blocked_ads: number;
  error: string | null;
}

export interface LogEvent {
  timestamp: string;
  severity: LogSeverity;
  tag: string;
  message: string;
}

export interface SessionSnapshot {
  state: SessionState;
  safe_test_mode: boolean;
  block_third_party_ads: boolean;
  dwell_seconds: number;
  remaining_seconds: number;
  cycle_count: number;
  max_cycles: number;
  total_blocked_ads: number;
  total_errors: number;
  selected_proxy_id: string | null;
  assigned_proxy_endpoint?: string | null;
  proxy_connection_status?: ProxyConnectionStatus | string;
  verified_exit_ip?: string | null;
  proxy_error?: string | null;
  auto_select_working_proxy?: boolean;
  proxy_selection_strategy?: ProxySelectionStrategy;
  auto_failover?: boolean;
  stop_on_proxy_failure?: boolean;
  failover_count?: number;
  isolation_id?: string | null;
  cleanup_status?: string;
  last_privacy_report?: PrivacyDiagnosticReport | null;
  active_tab: TabSnapshot | null;
  recent_tabs: TabSnapshot[];
  proxies: ProxyEntry[];
  logs: LogEvent[];
}

export type AdViewportMode = "desktop" | "mobile";
export type AdTestStatus = "PENDING" | "PASSED" | "FAILED";

export interface DetectedAdItem {
  id: string;
  slot_id: string;
  title: string;
  image_url: string;
  destination_url: string;
  clickable_selector: string;
  x: number;
  y: number;
  width: number;
  height: number;
  is_visible: boolean;
  is_clickable: boolean;
  is_sandbox_or_mock: boolean;
  is_third_party_ad_network: boolean;
  image_loaded: boolean;
  screenshot_file: string | null;
  screenshot_url: string | null;
  thumbnail_data_url?: string | null;
  status: AdTestStatus;
  http_status?: number | null;
  resolved_url?: string | null;
  safety_mode: string;
  notes: string;
}

export interface AdTestReport {
  run_id: string;
  url: string;
  viewport: AdViewportMode;
  mode: string;
  authorized_owner: boolean;
  page_title: string;
  full_screenshot_file: string | null;
  full_screenshot_url: string | null;
  total_detected: number;
  passed_count: number;
  failed_count: number;
  pending_count: number;
  ai_summary: string;
  items: DetectedAdItem[];
  created_at: string;
}


