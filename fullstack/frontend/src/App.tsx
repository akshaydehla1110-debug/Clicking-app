import { useEffect, useState } from "react";
import { ActionSequenceEditor } from "./ActionSequenceEditor";
import { AdTestingDashboard } from "./AdTestingDashboard";
import { AutonomousAgentPanel } from "./AutonomousAgentPanel";
import { LambdaTestPanel } from "./LambdaTestPanel";
import { PrivacyDiagnosticsPanel } from "./PrivacyDiagnosticsPanel";
import { ProxyManagerPanel } from "./ProxyManagerPanel";
import type { EditableQaAction, PrivacyProfileConfig, SessionSnapshot } from "./types";

const DEFAULT_SNAPSHOT: SessionSnapshot = {
  state: "IDLE",
  safe_test_mode: true,
  block_third_party_ads: true,
  dwell_seconds: 60,
  remaining_seconds: 60,
  cycle_count: 0,
  max_cycles: 0,
  total_blocked_ads: 0,
  total_errors: 0,
  selected_proxy_id: null,
  active_tab: null,
  recent_tabs: [],
  proxies: [],
  logs: [],
};

export default function App() {
  const [snap, setSnap] = useState<SessionSnapshot>(DEFAULT_SNAPSHOT);
  const [targetUrl, setTargetUrl] = useState("https://example.com");
  const [dwellSeconds, setDwellSeconds] = useState(60);
  const [maxCycles, setMaxCycles] = useState(0); // 0 = unlimited
  const [safeMode, setSafeMode] = useState(true);
  const [blockAds, setBlockAds] = useState(true);
  const [autoSelectProxy, setAutoSelectProxy] = useState(true);
  const [proxyStrategy, setProxyStrategy] = useState<"BEST_QUALITY" | "LOWEST_LATENCY" | "ROUND_ROBIN">("BEST_QUALITY");
  const [autoFailover, setAutoFailover] = useState(true);
  const [stopOnProxyFailure, setStopOnProxyFailure] = useState(false);
  const [verifyExitIp, setVerifyExitIp] = useState(true);

  const [customActions, setCustomActions] = useState<EditableQaAction[]>([
    { action_type: "SCROLL_DOWN", selector: "", value: "", amount: 500, note: "Scroll down smoothly" },
    { action_type: "WAIT", selector: "", value: "", amount: 2, note: "Inspect content" },
    { action_type: "GO_BACK", selector: "", value: "", amount: 0, note: "Return if navigated" },
  ]);
  const [actionScript, setActionScript] = useState("");
  const [privacyConfig, setPrivacyConfig] = useState<PrivacyProfileConfig>({
    isolate_context: true,
    clear_session_on_exit: true,
    device_profile: "desktop_chromium",
    geolocation_preset: "NONE",
    granted_permissions: [],
    run_webrtc_dns_check: true,
    credential_id: null,
  });

  // Manual Proxy Form State (credentials cleared immediately after encrypted upload)
  const [proxyLabel, setProxyLabel] = useState("");
  const [proxyProtocol, setProxyProtocol] = useState<"http" | "https" | "socks5">("http");
  const [proxyHost, setProxyHost] = useState("");
  const [proxyPort, setProxyPort] = useState("8080");
  const [proxyCountry, setProxyCountry] = useState("US");
  const [proxyHasAuth, setProxyHasAuth] = useState(false);
  const [proxyUsername, setProxyUsername] = useState("");
  const [proxyPassword, setProxyPassword] = useState("");

  const [selectedProxyId, setSelectedProxyId] = useState<string | null>(null);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const [proxyRefreshSignal, setProxyRefreshSignal] = useState(0);
  const [apkVariants, setApkVariants] = useState<
    Array<{ variant: string; filename: string; size_bytes: number; sha256: string; download_url: string }>
  >([]);

  useEffect(() => {
    fetch("/api/apk/info")
      .then((r) => (r.ok ? r.json() : null))
      .then((d) => {
        if (d && Array.isArray(d.variants)) setApkVariants(d.variants);
      })
      .catch(() => {});

    fetch("/api/state")
      .then((r) => r.json())
      .then((d: SessionSnapshot) => setSnap(d))
      .catch(() => setStatusMsg("Waiting for FastAPI backend on port 8000..."));

    const proto = window.location.protocol === "https:" ? "wss" : "ws";
    const ws = new WebSocket(`${proto}://${window.location.host}/ws/events`);
    ws.onmessage = (event) => {
      try {
        const parsed = JSON.parse(event.data);
        if (parsed && (parsed.type === "ai_event" || parsed.type === "browser_action" || parsed.type === "browser_status")) {
          window.dispatchEvent(new CustomEvent("tabpulse-ai-event", { detail: parsed }));
          return;
        }
        const next: SessionSnapshot = parsed;
        setSnap(next);
        if (next.selected_proxy_id) setSelectedProxyId(next.selected_proxy_id);
        setStatusMsg(null);
      } catch {
        // ignore malformed event
      }
    };
    return () => ws.close();
  }, []);

  async function postJson(path: string, body?: unknown) {
    const res = await fetch(path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: body ? JSON.stringify(body) : undefined,
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({ detail: `HTTP ${res.status}` }));
      setStatusMsg(err.detail || "Request failed");
      return null;
    }
    setStatusMsg(null);
    return res.json();
  }

  const handleStart = () =>
    postJson("/api/session/start", {
      target_url: targetUrl,
      dwell_seconds: dwellSeconds,
      max_cycles: maxCycles,
      safe_test_mode: safeMode,
      block_third_party_ads: blockAds,
      auto_select_working_proxy: autoSelectProxy,
      proxy_selection_strategy: proxyStrategy,
      auto_failover: autoFailover,
      stop_on_proxy_failure: stopOnProxyFailure,
      keep_session_proxy_sticky: true,
      verify_exit_ip: verifyExitIp,
      selected_proxy_id: selectedProxyId,
      headless: true,
      custom_actions: customActions,
      action_script: actionScript,
      privacy_config: privacyConfig,
    });

  const handleControlledReassign = async () => {
    const data = await postJson("/api/session/reassign-proxy", {
      strategy: proxyStrategy,
      verify_exit_ip: verifyExitIp,
    });
    if (data) {
      setSnap(data);
      setProxyRefreshSignal((s) => s + 1);
      setStatusMsg(
        `Controlled reassignment -> ${data.assigned_proxy_endpoint || "Direct"}${
          data.verified_exit_ip ? ` (Exit IP: ${data.verified_exit_ip})` : ""
        }`
      );
    }
  };

  const handleAddManualProxy = async (testImmediately: boolean) => {
    const portNum = Number(proxyPort);
    if (!proxyHost.trim() || !Number.isInteger(portNum) || portNum < 1 || portNum > 65535) {
      setStatusMsg("Enter a valid host/IP and port (1–65535).");
      return;
    }
    const uname = proxyUsername.trim();
    const pword = proxyPassword;
    setProxyUsername("");
    setProxyPassword("");
    const data = await postJson("/api/proxies", {
      label: proxyLabel.trim(),
      protocol: proxyProtocol,
      host: proxyHost.trim(),
      port: portNum,
      country: proxyCountry.trim() || "UNKNOWN",
      has_auth: proxyHasAuth || Boolean(uname || pword),
      username: uname,
      password: pword,
      test_immediately: testImmediately,
    });
    if (data) {
      setProxyRefreshSignal((s) => s + 1);
      if (data.inserted) {
        setProxyLabel("");
        setProxyHost("");
        setProxyPort("8080");
        setProxyHasAuth(false);
        setStatusMsg(
          `Saved ${data.proxy.endpoint} (${data.proxy.country}) to SQLite DB (${data.proxy.status}${
            data.proxy.latency_ms ? ` · ${data.proxy.latency_ms}ms` : ""
          }).`
        );
      } else {
        setStatusMsg(`${data.proxy.endpoint} already exists in local DB.`);
      }
    }
  };

  const workingCount = snap.proxies.filter((p) => p.status === "WORKING").length;
  const failedCount = snap.proxies.filter((p) => p.status === "FAILED").length;
  const selectedProxy = snap.proxies.find((p) => p.id === (selectedProxyId ?? snap.selected_proxy_id)) ?? null;

  const pillClass =
    snap.state === "RUNNING"
      ? "pill running"
      : snap.state === "PAUSED"
      ? "pill paused"
      : snap.state === "ERROR"
      ? "pill error"
      : "pill";

  return (
    <main className="shell">
      <header className="header">
        <div>
          <h1 style={{ margin: 0 }}>TabPulse QA Dashboard</h1>
          <p className="muted" style={{ margin: "4px 0 0" }}>
            Authorized Website QA & SQLite Proxy Manager · Playwright + Chromium
          </p>
        </div>
        <div className="row">
          {apkVariants.map((apk) => (
            <a
              key={apk.variant}
              href={apk.download_url}
              download={apk.filename}
              className="pill"
              style={{
                color: "#04121b",
                background: "#38bdf8",
                fontWeight: 700,
                textDecoration: "none",
              }}
              title={`SHA-256: ${apk.sha256}`}
            >
              Download {apk.variant.toUpperCase()} APK ({(apk.size_bytes / (1024 * 1024)).toFixed(1)} MB)
            </a>
          ))}
          <span className="pill" style={{ color: "#a7f3d0", background: "#0a2e24" }}>
            SQLite DB · {snap.proxies.length} Saved
          </span>
          <span className={pillClass}>{snap.state}</span>
        </div>
      </header>

      {statusMsg && <div className="notice">{statusMsg}</div>}

      <section className="grid-4">
        <div className="card">
          <div className="muted">DWELL COUNTDOWN</div>
          <div className="kpi">{snap.remaining_seconds}s</div>
        </div>
        <div className="card">
          <div className="muted">CYCLES COMPLETED</div>
          <div className="kpi">{snap.cycle_count}</div>
        </div>
        <div className="card">
          <div className="muted">WORKING / FAILED</div>
          <div className="kpi">
            {workingCount} <span className="muted" style={{ fontSize: 16 }}>/ {failedCount}</span>
          </div>
        </div>
        <div className="card">
          <div className="row" style={{ justifyContent: "space-between", alignItems: "center" }}>
            <div className="muted">SESSION PROXY</div>
            <span
              className="pill"
              style={{
                fontSize: 10,
                padding: "2px 7px",
                background:
                  snap.proxy_connection_status === "CONNECTED"
                    ? "#0a2e24"
                    : snap.proxy_connection_status === "FAILED"
                    ? "#2f1518"
                    : snap.proxy_connection_status === "VALIDATING"
                    ? "#2e2105"
                    : "#1e293b",
                color:
                  snap.proxy_connection_status === "CONNECTED"
                    ? "#a7f3d0"
                    : snap.proxy_connection_status === "FAILED"
                    ? "#fca5a5"
                    : snap.proxy_connection_status === "VALIDATING"
                    ? "#fde68a"
                    : "#94a3b8",
              }}
            >
              {snap.proxy_connection_status || "UNVERIFIED"}
            </span>
          </div>
          <div className="mono" style={{ fontSize: 13, marginTop: 6, wordBreak: "break-all" }}>
            {snap.assigned_proxy_endpoint || (selectedProxy ? selectedProxy.endpoint : "Direct (None)")}
          </div>
          {snap.verified_exit_ip && (
            <div className="mono" style={{ fontSize: 11, color: "#22d3ee", marginTop: 4 }}>
              Exit IP: {snap.verified_exit_ip}
            </div>
          )}
          {snap.proxy_error && (
            <div style={{ fontSize: 11, color: "#fca5a5", marginTop: 4 }}>
              {snap.proxy_error}
            </div>
          )}
        </div>
      </section>

      <section className="grid-2">
        {/* Session & Timer Controls */}
        <div className="card" style={{ display: "flex", flexDirection: "column", gap: 12 }}>
          <h2 style={{ margin: 0, fontSize: 16 }}>QA Session & Tab Lifecycle</h2>
          <label className="muted">
            Target Website URL (used when Safe Test Mode is OFF)
            <input
              value={targetUrl}
              onChange={(e) => setTargetUrl(e.target.value)}
              disabled={safeMode || snap.state === "RUNNING"}
              placeholder="https://example.com"
            />
          </label>
          <div className="row">
            <label className="muted" style={{ flex: 1 }}>
              Dwell Timer (seconds)
              <input
                type="number"
                min={5}
                max={300}
                value={dwellSeconds}
                onChange={(e) => setDwellSeconds(Number(e.target.value))}
              />
            </label>
            <label className="muted" style={{ flex: 1 }}>
              Max Cycles (0 = Unlimited)
              <input
                type="number"
                min={0}
                max={999}
                value={maxCycles}
                onChange={(e) => setMaxCycles(Number(e.target.value))}
              />
            </label>
          </div>
          <div className="row">
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={safeMode}
                onChange={(e) => setSafeMode(e.target.checked)}
              />
              Safe Test Mode (local fixture)
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={blockAds}
                onChange={(e) => setBlockAds(e.target.checked)}
              />
              Block third-party ads
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={autoSelectProxy}
                onChange={(e) => setAutoSelectProxy(e.target.checked)}
              />
              Auto-select working proxy
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={autoFailover}
                onChange={(e) => {
                  const checked = e.target.checked;
                  setAutoFailover(checked);
                  if (checked) setStopOnProxyFailure(false);
                }}
              />
              Auto-switch to next working proxy on failure
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={stopOnProxyFailure}
                onChange={(e) => {
                  const checked = e.target.checked;
                  setStopOnProxyFailure(checked);
                  if (checked) setAutoFailover(false);
                }}
              />
              Strict fail-stop (halt on error)
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={verifyExitIp}
                onChange={(e) => setVerifyExitIp(e.target.checked)}
              />
              Verify exit IP
            </label>
          </div>
          <label className="muted">
            Proxy Selection Strategy (Sticky per session unless reassigned)
            <select
              value={proxyStrategy}
              onChange={(e) => setProxyStrategy(e.target.value as "BEST_QUALITY" | "LOWEST_LATENCY" | "ROUND_ROBIN")}
              disabled={!autoSelectProxy}
            >
              <option value="BEST_QUALITY">Best Quality (highest success %, then lowest latency)</option>
              <option value="LOWEST_LATENCY">Lowest Latency (fastest working proxy)</option>
              <option value="ROUND_ROBIN">Next Eligible (sticky within active session)</option>
            </select>
          </label>
          <div className="row" style={{ flexWrap: "wrap" }}>
            <button className="primary" onClick={handleStart} disabled={snap.state === "RUNNING"}>
              {snap.state === "PAUSED" ? "Resume" : "Start QA Loop"}
            </button>
            <button onClick={() => postJson("/api/session/pause")} disabled={snap.state !== "RUNNING"}>
              Pause
            </button>
            <button
              onClick={() => postJson("/api/session/skip")}
              disabled={snap.state !== "RUNNING" && snap.state !== "PAUSED"}
            >
              Next Tab
            </button>
            <button
              onClick={handleControlledReassign}
              disabled={snap.state !== "RUNNING" && snap.state !== "PAUSED"}
              title="Validate a replacement proxy and switch cleanly for connectivity testing"
            >
              Reassign Proxy
            </button>
            <button className="danger" onClick={() => postJson("/api/session/stop")} disabled={snap.state === "IDLE"}>
              Stop
            </button>
          </div>
          <div className="muted mono">
            Active Tab:{" "}
            {snap.active_tab
              ? `#${snap.active_tab.tab_id} (${snap.active_tab.state}) — ${snap.active_tab.url}`
              : "None"}
          </div>
        </div>

        {/* Manual HTTP / HTTPS / SOCKS5 Proxy Form */}
        <div className="card" style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          <h2 style={{ margin: 0, fontSize: 16 }}>Add Authorized Proxy (Saved in SQLite)</h2>
          <div className="row">
            {(["http", "https", "socks5"] as const).map((proto) => (
              <button
                key={proto}
                className={proxyProtocol === proto ? "primary" : ""}
                onClick={() => setProxyProtocol(proto)}
              >
                {proto.toUpperCase()}
              </button>
            ))}
          </div>
          <label className="muted">
            Label (optional)
            <input
              value={proxyLabel}
              onChange={(e) => setProxyLabel(e.target.value)}
              placeholder="Staging Gateway EU"
            />
          </label>
          <div className="row">
            <label className="muted" style={{ flex: 2 }}>
              Host / IP
              <input
                value={proxyHost}
                onChange={(e) => setProxyHost(e.target.value)}
                placeholder="proxy.example.com"
              />
            </label>
            <label className="muted" style={{ flex: 1 }}>
              Port
              <input
                type="number"
                min={1}
                max={65535}
                value={proxyPort}
                onChange={(e) => setProxyPort(e.target.value)}
                placeholder="8080"
              />
            </label>
            <label className="muted" style={{ flex: 1 }}>
              Country
              <input
                value={proxyCountry}
                onChange={(e) => setProxyCountry(e.target.value.toUpperCase().slice(0, 8))}
                placeholder="US"
              />
            </label>
          </div>
          <label className="row muted">
            <input
              type="checkbox"
              style={{ width: "auto" }}
              checked={proxyHasAuth}
              onChange={(e) => setProxyHasAuth(e.target.checked)}
            />
            Requires auth (credentials encrypted server-side; never logged or returned)
          </label>
          <div className="row">
            <label className="muted" style={{ flex: 1 }}>
              Username (optional, encrypted)
              <input
                value={proxyUsername}
                onChange={(e) => setProxyUsername(e.target.value)}
                placeholder="proxy-user"
                autoComplete="off"
              />
            </label>
            <label className="muted" style={{ flex: 1 }}>
              Password (optional, encrypted)
              <input
                type="password"
                value={proxyPassword}
                onChange={(e) => setProxyPassword(e.target.value)}
                placeholder="••••••••"
                autoComplete="new-password"
              />
            </label>
          </div>
          <div className="row">
            <button className="primary" onClick={() => handleAddManualProxy(true)}>
              Save &amp; Test Proxy
            </button>
            <button onClick={() => handleAddManualProxy(false)}>Save Only</button>
          </div>
        </div>
      </section>

      {/* Editable Auto-Scroll, Back & Custom Button-Click Workflow */}
      <ActionSequenceEditor
        actions={customActions}
        onChange={setCustomActions}
        actionScript={actionScript}
        onScriptChange={setActionScript}
        disabled={snap.state === "RUNNING"}
      />

      {/* Secure Browser Privacy, Isolation & 34-Point IVT Guardrails */}
      <PrivacyDiagnosticsPanel
        targetUrl={targetUrl}
        selectedProxyId={selectedProxyId ?? snap.selected_proxy_id}
        privacyConfig={privacyConfig}
        onPrivacyConfigChange={setPrivacyConfig}
        onStatus={setStatusMsg}
        isolationId={snap.isolation_id}
        cleanupStatus={snap.cleanup_status}
        failoverCount={snap.failover_count}
      />

      {/* Automatic Proxy Manager Dashboard */}
      <ProxyManagerPanel
        selectedProxyId={selectedProxyId ?? snap.selected_proxy_id}
        strategy={proxyStrategy}
        onSelectProxy={setSelectedProxyId}
        onStatus={setStatusMsg}
        refreshSignal={proxyRefreshSignal + snap.proxies.length}
      />

      {/* Browser Tab View */}
      <section className="card">
        <div className="header" style={{ marginBottom: 10 }}>
          <h2 style={{ margin: 0, fontSize: 16 }}>Browser Tab View</h2>
          <span className="muted mono">
            {snap.active_tab ? "1 active" : "0 active"} · {snap.recent_tabs.length} closed
          </span>
        </div>
        <div className="grid-4">
          {snap.active_tab && (
            <div className="card" style={{ borderColor: "#22d3ee", background: "#0d2e3b33" }}>
              <div className="muted mono">
                TAB #{snap.active_tab.tab_id} · {snap.active_tab.state}
              </div>
              <div className="mono" style={{ fontSize: 12, marginTop: 6, wordBreak: "break-all" }}>
                {snap.active_tab.url}
              </div>
              <div className="muted" style={{ marginTop: 6, fontSize: 11 }}>
                {snap.active_tab.load_ms ? `Load: ${snap.active_tab.load_ms}ms · ` : ""}
                Blocked: {snap.active_tab.blocked_ads}
                {snap.active_tab.proxy_used ? ` · Proxy: ${snap.active_tab.proxy_used}` : ""}
                {snap.active_tab.proxy_connection_status ? ` (${snap.active_tab.proxy_connection_status})` : ""}
                {snap.active_tab.verified_exit_ip ? ` · IP: ${snap.active_tab.verified_exit_ip}` : ""}
              </div>
            </div>
          )}
          {snap.recent_tabs.map((tab) => (
            <div key={`${tab.tab_id}-${tab.url}`} className="card" style={{ background: "#0a0f16" }}>
              <div className="muted mono">
                TAB #{tab.tab_id} · {tab.state}
              </div>
              <div className="mono" style={{ fontSize: 12, marginTop: 6, wordBreak: "break-all" }}>
                {tab.url}
              </div>
              <div className="muted" style={{ marginTop: 6, fontSize: 11 }}>
                {tab.load_ms ? `Load: ${tab.load_ms}ms · ` : ""}
                Blocked: {tab.blocked_ads}
                {tab.proxy_used ? ` · Proxy: ${tab.proxy_used}` : ""}
                {tab.verified_exit_ip ? ` · IP: ${tab.verified_exit_ip}` : ""}
                {tab.error ? ` · ${tab.error}` : ""}
              </div>
            </div>
          ))}
          {!snap.active_tab && snap.recent_tabs.length === 0 && (
            <div className="muted">No tabs opened yet. Start a QA loop to inspect tab lifecycle cards.</div>
          )}
        </div>
      </section>

      {/* AI-Powered Website Ad Testing Automation System (Playwright) */}
      <AdTestingDashboard
        selectedProxyId={selectedProxyId ?? snap.selected_proxy_id}
        onStatus={setStatusMsg}
      />

      {/* Staging Ad QA & Bot Detection Evaluation Lab */}
      <StagingLabPanel
        selectedProxyId={selectedProxyId ?? snap.selected_proxy_id}
        onStatus={setStatusMsg}
      />

      {/* LambdaTest Real Device Automation — Ad Testing Mode */}
      <LambdaTestPanel onStatus={setStatusMsg} />
      <AutonomousAgentPanel onStatus={setStatusMsg} />

      {/* Real-Time Activity & Error Logs */}
      <section className="card">
        <div className="header" style={{ marginBottom: 10 }}>
          <h2 style={{ margin: 0, fontSize: 16 }}>Real-Time Activity &amp; Error Logs</h2>
          <button onClick={() => fetch("/api/logs", { method: "DELETE" })}>Clear Logs</button>
        </div>
        <div className="log-list">
          {snap.logs.map((entry, idx) => (
            <div key={`${entry.timestamp}-${idx}`} className="log-row">
              <span className="muted">[{entry.timestamp}]</span> <strong>[{entry.severity}]</strong>{" "}
              <span style={{ color: "#22d3ee" }}>[{entry.tag}]</span> {entry.message}
            </div>
          ))}
        </div>
      </section>
    </main>
  );
}

interface LabSummary {
  reconciliation: {
    expected_impressions: number;
    received_impressions: number;
    expected_clicks: number;
    received_clicks: number;
  };
  bot_detection: {
    total_samples: number;
    tp: number;
    tn: number;
    fp: number;
    fn: number;
    accuracy_pct: number;
    precision_pct: number;
    recall_pct: number;
  };
  test_ledger: Array<{
    id: string;
    event_type: string;
    creative_id: string;
    device_profile: string;
    billable: number;
    ground_truth: string | null;
    predicted_label: string | null;
    screenshot_file: string | null;
    notes: string;
    created_at: string;
  }>;
  production_ledger: Array<{
    id: string;
    event_type: string;
    creative_id: string;
    amount_cents: number;
    created_at: string;
  }>;
}

function StagingLabPanel({
  selectedProxyId,
  onStatus,
}: {
  selectedProxyId: string | null;
  onStatus: (msg: string | null) => void;
}) {
  const [device, setDevice] = useState<"android" | "ios" | "tablet" | "desktop">("android");
  const [stagingUrl, setStagingUrl] = useState("http://127.0.0.1:8000/staging-ads/creative");
  const [creativeId, setCreativeId] = useState("staging-banner-01");
  const [ledgerView, setLedgerView] = useState<"TEST" | "PROD">("TEST");
  const [lab, setLab] = useState<LabSummary | null>(null);

  const refreshLab = () => {
    fetch("/api/lab/summary")
      .then((r) => r.json())
      .then((d: LabSummary) => setLab(d))
      .catch(() => {});
  };

  useEffect(() => {
    refreshLab();
  }, []);

  const runStagingCheck = async () => {
    const res = await fetch("/api/lab/run-staging-check", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        staging_url: stagingUrl,
        allowlisted_origin: new URL(stagingUrl).origin,
        creative_id: creativeId,
        device_profile: device,
        proxy_id: selectedProxyId,
      }),
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({ detail: "Staging check failed" }));
      onStatus(err.detail);
      return;
    }
    onStatus("Completed isolated Playwright staging check (non-billable TEST ledger).");
    refreshLab();
  };

  const emitEvent = async (kind: "impression" | "click") => {
    const res = await fetch(`/api/lab/events/${kind}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        creative_id: creativeId,
        device_profile: device,
        staging_origin: stagingUrl,
      }),
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({ detail: "Event blocked" }));
      onStatus(err.detail);
      return;
    }
    onStatus(`Recorded non-billable TEST_${kind.toUpperCase()} in isolated TEST ledger.`);
    refreshLab();
  };

  const runBotEval = async () => {
    await fetch(`/api/lab/bot-eval?device_profile=${device}`, { method: "POST" });
    onStatus("Completed labelled synthetic bot-detection evaluation.");
    refreshLab();
  };

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 12 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 16 }}>Staging Ad QA &amp; Fraud Detection Lab</h2>
          <p className="muted" style={{ margin: "2px 0 0" }}>
            Third-party ad blocker remains ON globally; only your allowlisted staging server is exempted.
          </p>
        </div>
        <a
          href="/api/lab/report.csv"
          download="tabpulse_lab_report.csv"
          style={{
            color: "#a5f3fc",
            border: "1px solid #22d3ee",
            borderRadius: 10,
            padding: "8px 12px",
            textDecoration: "none",
            fontSize: 13,
            fontWeight: 600,
          }}
        >
          Download CSV
        </a>
      </div>

      <div className="row">
        {(["android", "ios", "tablet", "desktop"] as const).map((p) => (
          <button
            key={p}
            className={device === p ? "primary" : ""}
            onClick={() => setDevice(p)}
          >
            {p.toUpperCase()}
          </button>
        ))}
      </div>

      <div className="grid-2">
        <label className="muted">
          Allowlisted Staging Ad Server URL
          <input value={stagingUrl} onChange={(e) => setStagingUrl(e.target.value)} />
        </label>
        <label className="muted">
          Creative ID
          <input value={creativeId} onChange={(e) => setCreativeId(e.target.value)} />
        </label>
      </div>

      <div className="row">
        <button className="primary" onClick={runStagingCheck}>
          Run Playwright Staging Check + Screenshot
        </button>
        <button onClick={() => emitEvent("impression")}>TEST_IMPRESSION</button>
        <button onClick={() => emitEvent("click")}>TEST_CLICK</button>
        <button onClick={runBotEval}>Run Bot-Detection Eval</button>
      </div>

      {lab && (
        <>
          <div className="grid-4">
            <div className="card" style={{ background: "#0a0f16" }}>
              <div className="muted">TEST IMPRESSIONS</div>
              <div className="kpi">
                {lab.reconciliation.received_impressions}/{lab.reconciliation.expected_impressions}
              </div>
            </div>
            <div className="card" style={{ background: "#0a0f16" }}>
              <div className="muted">TEST CLICKS</div>
              <div className="kpi">
                {lab.reconciliation.received_clicks}/{lab.reconciliation.expected_clicks}
              </div>
            </div>
            <div className="card" style={{ background: "#0a0f16" }}>
              <div className="muted">DETECTION ACCURACY</div>
              <div className="kpi">{lab.bot_detection.accuracy_pct}%</div>
            </div>
            <div className="card" style={{ background: "#0a0f16" }}>
              <div className="muted">TP / FP / FN / TN</div>
              <div className="mono" style={{ fontSize: 16, marginTop: 8 }}>
                {lab.bot_detection.tp} / {lab.bot_detection.fp} / {lab.bot_detection.fn} / {lab.bot_detection.tn}
              </div>
            </div>
          </div>

          <div className="row">
            <button
              className={ledgerView === "TEST" ? "primary" : ""}
              onClick={() => setLedgerView("TEST")}
            >
              TEST Ledger ({lab.test_ledger.length}) — Non-Billable
            </button>
            <button
              className={ledgerView === "PROD" ? "primary" : ""}
              onClick={() => setLedgerView("PROD")}
            >
              PROD Ledger ({lab.production_ledger.length}) — Isolated
            </button>
            {ledgerView === "TEST" && (
              <button
                className="danger"
                onClick={async () => {
                  await fetch("/api/lab/test-ledger", { method: "DELETE" });
                  refreshLab();
                }}
              >
                Clear TEST Ledger
              </button>
            )}
          </div>

          <div className="log-list">
            {ledgerView === "TEST" ? (
              lab.test_ledger.map((row) => (
                <div key={row.id} className="log-row">
                  <strong style={{ color: "#fde68a" }}>[NON-BILLABLE]</strong>{" "}
                  <strong>[{row.event_type}]</strong> {row.creative_id} · {row.device_profile}
                  {row.ground_truth ? ` · truth=${row.ground_truth} pred=${row.predicted_label}` : ""}
                  {row.screenshot_file ? (
                    <>
                      {" · "}
                      <a
                        href={`/api/lab/screenshots/${row.screenshot_file}`}
                        target="_blank"
                        rel="noreferrer"
                        style={{ color: "#22d3ee" }}
                      >
                        screenshot
                      </a>
                    </>
                  ) : null}
                  <div className="muted" style={{ fontSize: 11 }}>{row.notes}</div>
                </div>
              ))
            ) : lab.production_ledger.length === 0 ? (
              <div className="muted">Production ledger is clean — zero test events mixed in.</div>
            ) : (
              lab.production_ledger.map((row) => (
                <div key={row.id} className="log-row">
                  [PROD] {row.event_type} · {row.creative_id} · {row.amount_cents}c
                </div>
              ))
            )}
          </div>
        </>
      )}
    </section>
  );
}
