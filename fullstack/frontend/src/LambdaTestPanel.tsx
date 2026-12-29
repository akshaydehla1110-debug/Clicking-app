import { useCallback, useEffect, useState } from "react";

interface LtLogEntry {
  timestamp: string;
  level: string;
  message: string;
}

interface LtStatusSnapshot {
  state: "IDLE" | "RUNNING" | "PAUSED" | "STOPPING" | "ERROR";
  configured: boolean;
  region: string;
  screenshots_disabled: boolean;
  video_disabled: boolean;
  current_device: string | null;
  current_session_id: string | null;
  current_url: string | null;
  cycle_count: number;
  max_cycles: number;
  sessions_used: number;
  session_limit: number;
  remaining_seconds: number;
  rotate_devices: boolean;
  eligible_device_count: number;
  quota_running: number | null;
  quota_max: number | null;
  last_error: string | null;
  logs: LtLogEntry[];
}

interface LtReport {
  id: string;
  session_id: string;
  website_url: string;
  device_model: string;
  os_version: string;
  browser_version: string;
  ad_placements_detected: number;
  lazy_ads_detected: number;
  test_ad_loads: number;
  test_impression_events: number;
  ad_loading_failures: number;
  ad_refresh_verified: boolean;
  page_sections_inspected: number;
  js_errors: number;
  session_duration_seconds: number;
  status: string;
  screenshots_enabled: boolean;
  placements: Array<{
    index: number;
    tag: string;
    id: string;
    width: number;
    height: number;
    visible: boolean;
    is_test_ad: boolean;
    broken_asset: boolean;
  }>;
  notes: string;
  created_at: string;
}

const DEFAULT_STATUS: LtStatusSnapshot = {
  state: "IDLE",
  configured: false,
  region: "us",
  screenshots_disabled: true,
  video_disabled: true,
  current_device: null,
  current_session_id: null,
  current_url: null,
  cycle_count: 0,
  max_cycles: 3,
  sessions_used: 0,
  session_limit: 5,
  remaining_seconds: 0,
  rotate_devices: true,
  eligible_device_count: 0,
  quota_running: null,
  quota_max: null,
  last_error: null,
  logs: [],
};

export function LambdaTestPanel({ onStatus }: { onStatus: (msg: string | null) => void }) {
  const [ltStatus, setLtStatus] = useState<LtStatusSnapshot>(DEFAULT_STATUS);
  const [reports, setReports] = useState<LtReport[]>([]);
  const [websiteUrl, setWebsiteUrl] = useState("https://example.com");
  const [testAdUrl, setTestAdUrl] = useState("");
  const [containerSelector, setContainerSelector] = useState("[data-test-ad], [data-staging-creative]");
  const [durationPerDevice, setDurationPerDevice] = useState(40);
  const [rotateDevices, setRotateDevices] = useState(true);
  const [maxCycles, setMaxCycles] = useState(3);
  const [sessionLimit, setSessionLimit] = useState(5);
  const [preferredAndroidVer, setPreferredAndroidVer] = useState("");
  const [authBanner, setAuthBanner] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const refresh = useCallback(async () => {
    try {
      const [sRes, rRes] = await Promise.all([
        fetch("/api/lambdatest/status"),
        fetch("/api/lambdatest/reports"),
      ]);
      if (sRes.ok) setLtStatus(await sRes.json());
      if (rRes.ok) {
        const d = await rRes.json();
        setReports(d.reports || []);
      }
    } catch {
      // Backend offline
    }
  }, []);

  useEffect(() => {
    refresh();
    const timer = window.setInterval(refresh, 3000);
    return () => window.clearInterval(timer);
  }, [refresh]);

  const postAction = async (path: string, body?: unknown) => {
    setBusy(true);
    try {
      const res = await fetch(path, {
        method: "POST",
        headers: body ? { "Content-Type": "application/json" } : undefined,
        body: body ? JSON.stringify(body) : undefined,
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || `LambdaTest request failed (HTTP ${res.status})`);
        return null;
      }
      await refresh();
      return data;
    } finally {
      setBusy(false);
    }
  };

  const handleTestConnection = async () => {
    const data = await postAction("/api/lambdatest/test-connection");
    if (data) {
      setAuthBanner(data.message);
      onStatus(data.message);
    }
  };

  const handleStart = async () => {
    const data = await postAction("/api/lambdatest/start", {
      website_url: websiteUrl,
      test_ad_script_url: testAdUrl,
      test_ad_container_selector: containerSelector,
      duration_per_device_seconds: durationPerDevice,
      rotate_devices: rotateDevices,
      max_cycles: maxCycles,
      session_limit: sessionLimit,
      preferred_android_version: preferredAndroidVer,
    });
    if (data) onStatus("Started LambdaTest Real Device Ad Testing Mode (screenshots disabled).");
  };

  const pillClass =
    ltStatus.state === "RUNNING"
      ? "pill running"
      : ltStatus.state === "PAUSED"
      ? "pill paused"
      : ltStatus.state === "ERROR"
      ? "pill error"
      : "pill";

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 16 }}>
            LambdaTest Automation — Ad Testing Mode (Real Android Chrome)
          </h2>
          <p className="muted" style={{ margin: "2px 0 0" }}>
            Server-side LT_USERNAME / LT_ACCESS_KEY auth · Progressive scroll &amp; test-ad audit · Zero real ad clicks
          </p>
        </div>
        <div className="row">
          <span className="pill" style={{ background: "#0a2e24", color: "#a7f3d0" }}>
            Screenshots: OFF
          </span>
          <span className="pill" style={{ background: ltStatus.configured ? "#0d2e3b" : "#3a1019", color: ltStatus.configured ? "#a5f3fc" : "#fecdd3" }}>
            {ltStatus.configured ? `Credentials Set (${ltStatus.region.toUpperCase()})` : "Backend Creds Missing"}
          </span>
          <span className={pillClass}>{ltStatus.state}</span>
        </div>
      </div>

      {authBanner && <div className="notice">{authBanner}</div>}
      {ltStatus.last_error && (
        <div className="notice" style={{ borderColor: "#f43f5e", color: "#fecdd3" }}>
          {ltStatus.last_error}
        </div>
      )}

      {/* Live QA Status KPIs */}
      <div className="grid-4">
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">ACTIVE DEVICE</div>
          <div className="mono" style={{ fontSize: 12, marginTop: 6 }}>
            {ltStatus.current_device || "Idle / Released"}
          </div>
        </div>
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">DEVICE TIMER</div>
          <div className="kpi">{ltStatus.remaining_seconds}s</div>
        </div>
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">CYCLES / SESSIONS</div>
          <div className="kpi" style={{ fontSize: 22 }}>
            {ltStatus.cycle_count}/{ltStatus.max_cycles || "∞"}{" "}
            <span className="muted" style={{ fontSize: 13 }}>
              ({ltStatus.sessions_used}/{ltStatus.session_limit} lim)
            </span>
          </div>
        </div>
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">QUOTA / ANDROID POOL</div>
          <div className="mono" style={{ fontSize: 14, marginTop: 8 }}>
            {ltStatus.quota_running ?? "-"}/{ltStatus.quota_max ?? "-"} slots · {ltStatus.eligible_device_count} dev
          </div>
        </div>
      </div>

      {/* Controls */}
      <div className="grid-2">
        <label className="muted">
          Authorized Website URL
          <input
            value={websiteUrl}
            onChange={(e) => setWebsiteUrl(e.target.value)}
            placeholder="https://example.com"
          />
        </label>
        <label className="muted">
          Approved Test Ad Creative / Staging URL (optional)
          <input
            value={testAdUrl}
            onChange={(e) => setTestAdUrl(e.target.value)}
            placeholder="https://staging.example.com/test-ad.html"
          />
        </label>
      </div>

      <div className="grid-4">
        <label className="muted">
          Ad Container Selector
          <input value={containerSelector} onChange={(e) => setContainerSelector(e.target.value)} />
        </label>
        <label className="muted">
          Seconds / Device (~40s)
          <input
            type="number"
            min={15}
            max={120}
            value={durationPerDevice}
            onChange={(e) => setDurationPerDevice(Number(e.target.value))}
          />
        </label>
        <label className="muted">
          Max Cycles (0 = Limit)
          <input
            type="number"
            min={0}
            max={50}
            value={maxCycles}
            onChange={(e) => setMaxCycles(Number(e.target.value))}
          />
        </label>
        <label className="muted">
          Session Limit (Hard Cap)
          <input
            type="number"
            min={1}
            max={50}
            value={sessionLimit}
            onChange={(e) => setSessionLimit(Number(e.target.value))}
          />
        </label>
      </div>

      <div className="row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
        <div className="row">
          <label className="row muted">
            <input
              type="checkbox"
              style={{ width: "auto" }}
              checked={rotateDevices}
              onChange={(e) => setRotateDevices(e.target.checked)}
            />
            Rotate eligible real Android devices
          </label>
          <input
            value={preferredAndroidVer}
            onChange={(e) => setPreferredAndroidVer(e.target.value)}
            placeholder="OS ver (opt, e.g. 14)"
            style={{ width: 170 }}
          />
        </div>
        <div className="row">
          <button disabled={busy} onClick={handleTestConnection}>
            Test LambdaTest Auth
          </button>
          <button className="primary" disabled={busy || ltStatus.state === "RUNNING"} onClick={handleStart}>
            Start
          </button>
          <button disabled={busy || ltStatus.state !== "RUNNING"} onClick={() => postAction("/api/lambdatest/pause")}>
            Pause
          </button>
          <button disabled={busy || ltStatus.state !== "PAUSED"} onClick={() => postAction("/api/lambdatest/resume")}>
            Resume
          </button>
          <button className="danger" disabled={busy || ltStatus.state === "IDLE"} onClick={() => postAction("/api/lambdatest/stop")}>
            Stop
          </button>
        </div>
      </div>

      {/* Live Sanitized Logs */}
      <div className="log-list" style={{ maxHeight: 140 }}>
        {ltStatus.logs.map((entry, idx) => (
          <div key={`${entry.timestamp}-${idx}`} className="log-row">
            <span className="muted">[{entry.timestamp}]</span> <strong>[{entry.level}]</strong> {entry.message}
          </div>
        ))}
      </div>

      {/* Ad Testing Reports (Zero Screenshot Columns) */}
      <div className="card" style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 10 }}>
        <div className="header">
          <h3 style={{ margin: 0, fontSize: 14 }}>Ad Testing Reports ({reports.length}) — Screenshots Disabled</h3>
          <button
            disabled={reports.length === 0}
            onClick={async () => {
              await fetch("/api/lambdatest/reports", { method: "DELETE" });
              await refresh();
            }}
          >
            Clear Reports
          </button>
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 320, overflowY: "auto" }}>
          {reports.map((r) => (
            <div key={r.id} className="proxy-row" style={{ flexDirection: "column", alignItems: "stretch" }}>
              <div className="row" style={{ justifyContent: "space-between" }}>
                <div className="mono" style={{ fontSize: 12 }}>
                  <strong style={{ color: r.status === "passed" ? "#10b981" : "#f43f5e" }}>
                    [{r.status.toUpperCase()}]
                  </strong>{" "}
                  <strong>{r.device_model}</strong> (Android {r.os_version}) · {r.browser_version}
                </div>
                <span className="muted mono" style={{ fontSize: 11 }}>
                  {r.session_duration_seconds}s · {r.created_at}
                </span>
              </div>
              <div className="mono muted" style={{ fontSize: 11, wordBreak: "break-all" }}>
                URL: {r.website_url}
              </div>
              <div className="row mono" style={{ fontSize: 11, gap: 12, marginTop: 4 }}>
                <span>Placements: <strong>{r.ad_placements_detected}</strong> (lazy: {r.lazy_ads_detected})</span>
                <span>Test Loads: <strong>{r.test_ad_loads}</strong></span>
                <span>Test Impr: <strong>{r.test_impression_events}</strong></span>
                <span style={{ color: r.ad_loading_failures > 0 ? "#f43f5e" : "#10b981" }}>
                  Failures: <strong>{r.ad_loading_failures}</strong>
                </span>
                <span>Sections: <strong>{r.page_sections_inspected}</strong></span>
                <span style={{ color: r.js_errors > 0 ? "#f59e0b" : "#94a3b8" }}>
                  JS Errors: <strong>{r.js_errors}</strong>
                </span>
                <span>Refresh: <strong>{r.ad_refresh_verified ? "OK" : "N/A"}</strong></span>
              </div>
              {r.placements.length > 0 && (
                <div className="muted mono" style={{ fontSize: 10, marginTop: 4 }}>
                  Dims: {r.placements.slice(0, 6).map((p) => `#${p.index} ${p.width}x${p.height}${p.visible ? "✓" : "×"}`).join(" · ")}
                </div>
              )}
            </div>
          ))}
          {reports.length === 0 && (
            <div className="muted">No real-device Ad Testing reports yet. Test backend auth and start a session above.</div>
          )}
        </div>
      </div>
    </section>
  );
}
