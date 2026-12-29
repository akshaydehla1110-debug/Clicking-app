import { useCallback, useEffect, useState } from "react";
import { CentralAiConsole } from "./CentralAiConsole";

interface AgentStatus {
  enabled: boolean;
  state: string;
  paused: boolean;
  run_id: string | null;
  configured: boolean;
  execution_mode?: string;
  browser_alive?: boolean;
  region: string;
  website_url: string | null;
  browser_status: string;
  current_device: string | null;
  current_proxy: string | null;
  proxy_connection_status?: string;
  verified_exit_ip?: string | null;
  active_tabs: Array<{
    loop_index: number;
    url: string;
    device: string;
    proxy: string;
    status: string;
  }>;
  completed_loops: number;
  target_loops: number;
  sessions_used: number;
  max_sessions: number;
  remaining_session_budget: number;
  eligible_device_count: number;
  quota_running: number | null;
  quota_max: number | null;
  proxy_health_counts: Record<string, number>;
  credential_key_source: string;
  ad_blocker_disabled: boolean;
  screenshots_disabled: boolean;
  last_error: string | null;
  logs: Array<{ timestamp: string; level: string; message: string }>;
}

interface AgentProxy {
  id: string;
  label: string;
  endpoint: string;
  country: string;
  has_credentials: boolean;
  approved: boolean;
  health_status: string;
  latency_ms: number | null;
  failure_count: number;
  consecutive_failures: number;
  last_error: string | null;
}

interface AgentSession {
  id: string;
  loop_index: number;
  website_url: string;
  device_model: string;
  os_version: string;
  browser_version: string;
  proxy_label: string;
  duration_seconds: number;
  status: string;
  sections_inspected: number;
  internal_links_checked: number;
  broken_links_found: number;
  tabs_tested: number;
  forms_found: number;
  buttons_found: number;
  responsive_overflow: boolean;
  viewport_summary: string;
  ad_placements_detected: number;
  ad_visible_count: number;
  js_errors: number;
  network_errors: number;
  created_at: string;
}

interface AgentDecision {
  id: string;
  from_state: string;
  to_state: string;
  action: string;
  reason: string;
  device: string;
  proxy: string;
  created_at: string;
}

interface AgentRecovery {
  id: string;
  loop_index: number;
  error_category: string;
  cause: string;
  recovery_action: string;
  retry_attempt: number;
  outcome: string;
  created_at: string;
}

export function AutonomousAgentPanel({ onStatus }: { onStatus: (msg: string | null) => void }) {
  const [status, setStatus] = useState<AgentStatus | null>(null);
  const [proxies, setProxies] = useState<AgentProxy[]>([]);
  const [sessions, setSessions] = useState<AgentSession[]>([]);
  const [decisions, setDecisions] = useState<AgentDecision[]>([]);
  const [recoveries, setRecoveries] = useState<AgentRecovery[]>([]);
  const [busy, setBusy] = useState(false);

  // Agent QA configuration
  const [websiteUrl, setWebsiteUrl] = useState("https://example.com");
  const [loopCount, setLoopCount] = useState(2);
  const [maxSessions, setMaxSessions] = useState(5);
  const [dwellSeconds, setDwellSeconds] = useState(35);
  const [parallelTabs, setParallelTabs] = useState(1);
  const [maxRetries, setMaxRetries] = useState(2);
  const [preferredOs, setPreferredOs] = useState("");
  const [preferredCountry, setPreferredCountry] = useState("");
  const [useApprovedProxies, setUseApprovedProxies] = useState(true);
  const [verifyExitIp, setVerifyExitIp] = useState(false);
  const [executionMode, setExecutionMode] = useState("auto");

  // Encrypted approved proxy input (sent directly to backend, cleared immediately)
  const [pLabel, setPLabel] = useState("");
  const [pProto, setPProto] = useState("http");
  const [pHost, setPHost] = useState("");
  const [pPort, setPPort] = useState("8080");
  const [pCountry, setPCountry] = useState("US");
  const [pUser, setPUser] = useState("");
  const [pPass, setPPass] = useState("");

  const refreshAll = useCallback(async () => {
    try {
      const [sRes, pRes, rRes, dRes, recRes] = await Promise.all([
        fetch("/api/agent/status"),
        fetch("/api/agent/proxies"),
        fetch("/api/agent/sessions?limit=30"),
        fetch("/api/agent/decisions?limit=30"),
        fetch("/api/agent/recoveries?limit=25"),
      ]);
      if (sRes.ok) setStatus(await sRes.json());
      if (pRes.ok) setProxies((await pRes.json()).proxies || []);
      if (rRes.ok) setSessions((await rRes.json()).sessions || []);
      if (dRes.ok) setDecisions((await dRes.json()).decisions || []);
      if (recRes.ok) setRecoveries((await recRes.json()).recoveries || []);
    } catch {
      // ignore offline backend polling error
    }
  }, []);

  useEffect(() => {
    refreshAll();
    const timer = window.setInterval(refreshAll, 4000);
    return () => window.clearInterval(timer);
  }, [refreshAll]);

  async function callApi(path: string, method = "POST", body?: unknown) {
    setBusy(true);
    try {
      const res = await fetch(path, {
        method,
        headers: body ? { "Content-Type": "application/json" } : undefined,
        body: body ? JSON.stringify(body) : undefined,
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || `Agent API HTTP ${res.status}`);
        return null;
      }
      await refreshAll();
      return data;
    } finally {
      setBusy(false);
    }
  }

  const handleAddProxy = async () => {
    const portNum = Number(pPort);
    if (!pHost.trim() || !Number.isInteger(portNum) || portNum < 1 || portNum > 65535) {
      onStatus("Enter a valid approved proxy host and port (1–65535).");
      return;
    }
    const res = await callApi("/api/agent/proxies", "POST", {
      label: pLabel.trim(),
      protocol: pProto,
      host: pHost.trim(),
      port: portNum,
      country: pCountry.trim() || "UNKNOWN",
      username: pUser,
      password: pPass,
      approved: true,
      check_now: true,
    });
    if (res) {
      setPLabel("");
      setPHost("");
      setPPort("8080");
      setPUser("");
      setPPass("");
      onStatus(`Saved approved proxy ${res.proxy.endpoint} (${res.proxy.health_status}). Credentials encrypted server-side.`);
    }
  };

  const activeRunning =
    status &&
    !["IDLE", "COMPLETED", "FAILED"].includes(status.state);

  const counts = status?.proxy_health_counts || {};

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 16 }}>Autonomous AI Agent Mode · Multi-Tab Website QA</h2>
          <p className="muted" style={{ margin: "2px 0 0" }}>
            Free-plan LambdaTest devices · Encrypted approved proxies · Explicit 12-state recovery engine · Zero real ad clicks
          </p>
        </div>
        <div className="row">
          <span className="pill" style={{ color: status?.browser_alive ? "#34d399" : "#94a3b8", background: "#0f172a" }}>
            Playwright: {status?.browser_alive ? "ALIVE" : "IDLE"}
          </span>
          <span className="pill" style={{ color: "#a7f3d0", background: "#0a2e24" }}>
            Ad Blocker: OFF (Inspect)
          </span>
          <span className="pill" style={{ color: "#fcd34d", background: "#2e2105" }}>
            Screenshots: OFF
          </span>
          <span className={activeRunning ? "pill running" : status?.state === "FAILED" ? "pill error" : "pill"}>
            {status?.state || "IDLE"}
          </span>
        </div>
      </div>

      <CentralAiConsole onStatus={onStatus} onAfterAction={refreshAll} />

      {/* Live KPIs */}
      <div className="grid-4">
        <div className="card" style={{ padding: 12 }}>
          <div className="muted">BROWSER / DEVICE</div>
          <div className="mono" style={{ fontSize: 12, marginTop: 4 }}>
            {status?.browser_status || "IDLE"} · {status?.current_device || "None"}
          </div>
        </div>
        <div className="card" style={{ padding: 12 }}>
          <div className="muted">MULTI-TAB LOOPS</div>
          <div className="kpi" style={{ fontSize: 22 }}>
            {status?.completed_loops ?? 0} / {status?.target_loops ?? 0}
          </div>
        </div>
        <div className="card" style={{ padding: 12 }}>
          <div className="muted">SESSION BUDGET LEFT</div>
          <div className="kpi" style={{ fontSize: 22 }}>
            {status?.remaining_session_budget ?? 0}
          </div>
        </div>
        <div className="card" style={{ padding: 12 }}>
          <div className="muted">PROXY CONNECTION</div>
          <div className="mono" style={{ fontSize: 12, marginTop: 4 }}>
            <strong
              style={{
                color:
                  status?.proxy_connection_status === "CONNECTED"
                    ? "#10b981"
                    : status?.proxy_connection_status === "FAILED"
                    ? "#f43f5e"
                    : "#94a3b8",
              }}
            >
              {status?.proxy_connection_status || "UNVERIFIED"}
            </strong>
            {status?.current_proxy ? ` · ${status.current_proxy}` : ""}
            {status?.verified_exit_ip ? ` · IP ${status.verified_exit_ip}` : ""}
          </div>
          <div className="muted mono" style={{ fontSize: 11, marginTop: 2 }}>
            Pool OK {counts.healthy ?? 0} · Expired {counts.auth_expired ?? 0} · Down {(counts.unhealthy ?? 0) + (counts.unavailable ?? 0) + (counts.timeout ?? 0)}
          </div>
        </div>
      </div>

      {/* Controls */}
      <div className="grid-2">
        <div className="card" style={{ display: "flex", flexDirection: "column", gap: 8, padding: 12 }}>
          <label className="muted">
            Authorized Website URL
            <input value={websiteUrl} onChange={(e) => setWebsiteUrl(e.target.value)} placeholder="https://example.com" />
          </label>
          <div className="grid-4">
            <label className="muted">
              Loops (Tabs)
              <input type="number" min={1} max={20} value={loopCount} onChange={(e) => setLoopCount(Number(e.target.value))} />
            </label>
            <label className="muted">
              Max Sessions
              <input type="number" min={1} max={50} value={maxSessions} onChange={(e) => setMaxSessions(Number(e.target.value))} />
            </label>
            <label className="muted">
              Dwell (s)
              <input type="number" min={10} max={120} value={dwellSeconds} onChange={(e) => setDwellSeconds(Number(e.target.value))} />
            </label>
            <label className="muted">
              Parallel Tabs
              <input type="number" min={1} max={5} value={parallelTabs} onChange={(e) => setParallelTabs(Number(e.target.value))} />
            </label>
          </div>
          <div className="row">
            <label className="muted" style={{ flex: 1 }}>
              Android Ver (optional)
              <input value={preferredOs} onChange={(e) => setPreferredOs(e.target.value)} placeholder="e.g. 13" />
            </label>
            <label className="muted" style={{ flex: 1 }}>
              Proxy Country
              <input value={preferredCountry} onChange={(e) => setPreferredCountry(e.target.value)} placeholder="US / DE" />
            </label>
            <label className="muted" style={{ width: 90 }}>
              Max Retries
              <input type="number" min={0} max={3} value={maxRetries} onChange={(e) => setMaxRetries(Number(e.target.value))} />
            </label>
          </div>
          <div className="row">
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={status?.enabled ?? true}
                onChange={(e) => callApi("/api/agent/toggle", "POST", { enabled: e.target.checked })}
              />
              Enable Agent Mode
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={useApprovedProxies}
                onChange={(e) => setUseApprovedProxies(e.target.checked)}
              />
              Use Approved Proxies
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={verifyExitIp}
                onChange={(e) => setVerifyExitIp(e.target.checked)}
              />
              Verify Exit IP
            </label>
            <label className="muted" style={{ width: 130 }}>
              Engine Mode
              <select value={executionMode} onChange={(e) => setExecutionMode(e.target.value)}>
                <option value="auto">Auto (Playwright / LT)</option>
                <option value="playwright">Playwright Chromium</option>
                <option value="lambdatest">LambdaTest Cloud</option>
              </select>
            </label>
          </div>
          <div className="row" style={{ flexWrap: "wrap" }}>
            <button
              className="primary"
              disabled={busy || !status?.enabled || Boolean(activeRunning)}
              onClick={() =>
                callApi("/api/agent/start", "POST", {
                  website_url: websiteUrl,
                  loop_count: loopCount,
                  max_sessions: maxSessions,
                  max_retries_per_session: maxRetries,
                  dwell_seconds: dwellSeconds,
                  parallel_tabs: parallelTabs,
                  preferred_android_version: preferredOs,
                  preferred_country: preferredCountry,
                  use_approved_proxies: useApprovedProxies,
                  verify_exit_ip: verifyExitIp,
                  execution_mode: executionMode,
                  keep_browser_alive: true,
                })
              }
            >
              Start Agent
            </button>
            <button
              disabled={busy || Boolean(activeRunning)}
              onClick={() =>
                callApi("/api/agent/test-single-device", "POST", {
                  website_url: websiteUrl,
                  execution_mode: executionMode,
                })
              }
            >
              Test 1 Session
            </button>
            <button disabled={busy || !activeRunning || status?.paused} onClick={() => callApi("/api/agent/pause")}>
              Pause
            </button>
            <button disabled={busy || !status?.paused} onClick={() => callApi("/api/agent/resume")}>
              Resume
            </button>
            <button className="danger" disabled={busy || !activeRunning} onClick={() => callApi("/api/agent/emergency-stop")}>
              Emergency Stop
            </button>
          </div>
          <div className="muted mono" style={{ fontSize: 11 }}>
            Engine: {(status?.execution_mode || executionMode).toUpperCase()} · LT Configured: {status?.configured ? "YES" : "NO"} · Eligible Devices: {status?.eligible_device_count ?? 0} · Quota:{" "}
            {status?.quota_running ?? "?"}/{status?.quota_max ?? "?"} · Cred Key: {status?.credential_key_source || "ephemeral"}
          </div>
        </div>

        {/* Encrypted Approved Proxy Health Manager */}
        <div className="card" style={{ display: "flex", flexDirection: "column", gap: 8, padding: 12 }}>
          <div className="header">
            <strong style={{ fontSize: 13 }}>Approved Proxy Health Pool ({proxies.length})</strong>
            <button disabled={busy || proxies.length === 0} onClick={() => callApi("/api/agent/proxies/check-all")}>
              Check All Health
            </button>
          </div>
          <div className="grid-4">
            <input value={pLabel} onChange={(e) => setPLabel(e.target.value)} placeholder="Label" />
            <select value={pProto} onChange={(e) => setPProto(e.target.value)}>
              <option value="http">HTTP</option>
              <option value="https">HTTPS</option>
              <option value="socks5">SOCKS5</option>
            </select>
            <input value={pHost} onChange={(e) => setPHost(e.target.value)} placeholder="Host / IP" />
            <input value={pPort} onChange={(e) => setPPort(e.target.value)} placeholder="Port" />
          </div>
          <div className="row">
            <input value={pCountry} onChange={(e) => setPCountry(e.target.value)} placeholder="Country" style={{ width: 80 }} />
            <input value={pUser} onChange={(e) => setPUser(e.target.value)} placeholder="User (encrypted)" autoComplete="off" />
            <input
              type="password"
              value={pPass}
              onChange={(e) => setPPass(e.target.value)}
              placeholder="Pass (encrypted)"
              autoComplete="new-password"
            />
            <button disabled={busy} onClick={handleAddProxy}>Add</button>
          </div>
          <div style={{ maxHeight: 150, overflowY: "auto", display: "flex", flexDirection: "column", gap: 6 }}>
            {proxies.length === 0 && <div className="muted" style={{ fontSize: 12 }}>No approved proxies configured. Agent will use direct authorized access.</div>}
            {proxies.map((px) => (
              <div key={px.id} className="row" style={{ justifyContent: "space-between", fontSize: 12 }}>
                <span className="mono">
                  {px.endpoint} [{px.country}] · <strong>{px.health_status}</strong>
                  {px.latency_ms ? ` · ${px.latency_ms}ms` : ""}
                  {px.has_credentials ? " · 🔐" : ""}
                </span>
                <span className="row">
                  <button onClick={() => callApi(`/api/agent/proxies/${px.id}/check`)}>Check</button>
                  <button className="danger" onClick={() => callApi(`/api/agent/proxies/${px.id}`, "DELETE")}>Del</button>
                </span>
              </div>
            ))}
          </div>
        </div>
      </div>

      {/* Active Tabs */}
      {(status?.active_tabs?.length ?? 0) > 0 && (
        <div className="card" style={{ padding: 12 }}>
          <strong style={{ fontSize: 13 }}>Active Multi-Tab Sessions</strong>
          <div className="grid-4" style={{ marginTop: 8 }}>
            {status?.active_tabs.map((tab) => (
              <div key={tab.loop_index} className="card" style={{ padding: 8, fontSize: 12 }}>
                <div><strong>Tab #{tab.loop_index}</strong> · {tab.status}</div>
                <div className="muted mono">{tab.device}</div>
                <div className="muted mono">{tab.proxy}</div>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Activity Log, State Decisions & Error Recovery */}
      <div className="grid-2">
        <div className="card" style={{ padding: 12, maxHeight: 200, overflowY: "auto" }}>
          <strong style={{ fontSize: 13 }}>Live Agent Log & Decisions ({decisions.length})</strong>
          {(status?.logs || []).slice(0, 20).map((l, i) => (
            <div key={i} className="mono" style={{ fontSize: 11, marginTop: 4 }}>
              <span className="muted">{l.timestamp}</span> [{l.level}] {l.message}
            </div>
          ))}
        </div>
        <div className="card" style={{ padding: 12, maxHeight: 200, overflowY: "auto" }}>
          <strong style={{ fontSize: 13 }}>Error Recovery History ({recoveries.length})</strong>
          {recoveries.length === 0 && <div className="muted" style={{ fontSize: 12, marginTop: 4 }}>No recovery events recorded yet.</div>}
          {recoveries.map((r) => (
            <div key={r.id} className="mono" style={{ fontSize: 11, marginTop: 4 }}>
              Loop #{r.loop_index} [{r.error_category}] → {r.recovery_action} (try {r.retry_attempt}: {r.outcome})
            </div>
          ))}
        </div>
      </div>

      {/* Completed Sessions (Zero Screenshots) */}
      <div className="card" style={{ padding: 12 }}>
        <div className="header">
          <strong style={{ fontSize: 13 }}>Completed Autonomous QA Sessions ({sessions.length})</strong>
          <button className="danger" disabled={busy || sessions.length === 0} onClick={() => callApi("/api/agent/history", "DELETE")}>
            Clear History
          </button>
        </div>
        <div style={{ maxHeight: 220, overflowY: "auto", marginTop: 8 }}>
          {sessions.length === 0 && <div className="muted" style={{ fontSize: 12 }}>No autonomous sessions recorded yet.</div>}
          {sessions.map((s) => (
            <div key={s.id} className="mono" style={{ fontSize: 11, padding: "6px 0", borderBottom: "1px solid rgba(255,255,255,0.08)" }}>
              <strong>#{s.loop_index} [{s.status.toUpperCase()}]</strong> {s.device_model} (Android {s.os_version}, {s.browser_version}) ·{" "}
              {s.duration_seconds}s · proxy={s.proxy_label} · sections={s.sections_inspected} · links={s.internal_links_checked} (broken {s.broken_links_found}) ·{" "}
              tabs={s.tabs_tested} · forms={s.forms_found}/btns={s.buttons_found} · ads={s.ad_placements_detected} (vis {s.ad_visible_count}) ·{" "}
              overflow={s.responsive_overflow ? "YES" : "NO"} · jsErr={s.js_errors}/netErr={s.network_errors}
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}
