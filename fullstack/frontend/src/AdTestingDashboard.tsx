import { useEffect, useState } from "react";
import type { AdTestReport, AdViewportMode } from "./types";

interface Props {
  selectedProxyId: string | null;
  onStatus: (msg: string | null) => void;
}

const STATUS_BADGE_STYLE: Record<string, { bg: string; color: string; border: string }> = {
  PASSED: { bg: "#064e3b", color: "#6ee7b7", border: "#10b981" },
  FAILED: { bg: "#4c0519", color: "#fda4af", border: "#f43f5e" },
  PENDING: { bg: "#451a03", color: "#fde68a", border: "#f59e0b" },
};

export function AdTestingDashboard({ selectedProxyId, onStatus }: Props) {
  const defaultSandboxUrl =
    typeof window !== "undefined"
      ? `${window.location.origin}/ad-testing/sandbox`
      : "http://127.0.0.1:8000/ad-testing/sandbox";

  const [websiteUrl, setWebsiteUrl] = useState(defaultSandboxUrl);
  const [viewport, setViewport] = useState<AdViewportMode>("desktop");
  const [authorizedOwner, setAuthorizedOwner] = useState(true);
  const [autoAdTest, setAutoAdTest] = useState(false);
  const [busy, setBusy] = useState<"scan" | "test" | null>(null);
  const [report, setReport] = useState<AdTestReport | null>(null);
  const [history, setHistory] = useState<AdTestReport[]>([]);

  const loadHistory = async () => {
    try {
      const res = await fetch("/api/ad-testing/history?limit=15");
      if (!res.ok) return;
      const data = await res.json();
      if (Array.isArray(data.reports)) {
        setHistory(data.reports);
        if (!report && data.reports.length > 0) {
          setReport(data.reports[0]);
        }
      }
    } catch {
      // ignore initial offline backend poll
    }
  };

  useEffect(() => {
    loadHistory();
  }, []);

  const runScan = async (runTestsRightAfter = autoAdTest) => {
    if (!authorizedOwner) {
      onStatus("Please confirm you own or have authorization to test this website.");
      return;
    }
    setBusy(runTestsRightAfter ? "test" : "scan");
    try {
      const endpoint = runTestsRightAfter ? "/api/ad-testing/test" : "/api/ad-testing/scan";
      const res = await fetch(endpoint, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          url: websiteUrl.trim(),
          viewport,
          proxy_id: selectedProxyId,
          authorized_owner: authorizedOwner,
          allow_sandbox_clicks: true,
        }),
      });
      const body = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(body.detail || "Playwright ad scan failed.");
        return;
      }
      const nextReport = body as AdTestReport;
      setReport(nextReport);
      onStatus(
        runTestsRightAfter
          ? `Tested ${nextReport.total_detected} ad(s) on ${viewport}: ${nextReport.passed_count} Passed, ${nextReport.failed_count} Failed.`
          : `Scanned ${nextReport.url}: detected ${nextReport.total_detected} visible ad(s). Click "Test Ads" to verify destinations.`
      );
      await loadHistory();
    } catch (err) {
      onStatus(`Ad testing error: ${String(err)}`);
    } finally {
      setBusy(null);
    }
  };

  const runTestAds = async () => {
    await runScan(true);
  };

  const clearHistory = async () => {
    await fetch("/api/ad-testing/history", { method: "DELETE" });
    setHistory([]);
    onStatus("Cleared Website Ad Testing history.");
  };

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 17 }}>
            AI Website Ad Testing Automation (Playwright)
          </h2>
          <p className="muted" style={{ margin: "3px 0 0", fontSize: 12 }}>
            Scan authorized pages, capture per-ad screenshots, verify clickable areas &amp; destination URLs across Desktop and Mobile without invalid traffic.
          </p>
        </div>
        <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 12, cursor: "pointer" }}>
          <input
            type="checkbox"
            checked={autoAdTest}
            onChange={(e) => setAutoAdTest(e.target.checked)}
          />
          <span>Auto Ad Test</span>
        </label>
      </div>

      <div className="grid-2">
        <label className="muted">
          Authorized Website URL
          <input
            value={websiteUrl}
            onChange={(e) => setWebsiteUrl(e.target.value)}
            placeholder="https://your-authorized-site.example"
          />
        </label>
        <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
          <span className="muted" style={{ fontSize: 12 }}>Screen Testing Profile</span>
          <div className="row">
            <button
              className={viewport === "desktop" ? "primary" : ""}
              onClick={() => setViewport("desktop")}
            >
              Desktop (1440x900)
            </button>
            <button
              className={viewport === "mobile" ? "primary" : ""}
              onClick={() => setViewport("mobile")}
            >
              Mobile (Pixel 7)
            </button>
            <button
              onClick={() => setWebsiteUrl("/ad-testing/sandbox".startsWith("http") ? "/ad-testing/sandbox" : defaultSandboxUrl)}
              title="Load built-in non-billable sandbox test page with healthy & broken test ad placements"
            >
              Load Safe Ad Sandbox
            </button>
          </div>
        </div>
      </div>

      <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 12 }}>
        <input
          type="checkbox"
          checked={authorizedOwner}
          onChange={(e) => setAuthorizedOwner(e.target.checked)}
        />
        <span>
          I own or am explicitly authorized to test this website. Live third-party ad campaigns use non-destructive verification (zero spoofed clicks).
        </span>
      </label>

      <div className="row">
        <button
          className="primary"
          disabled={busy !== null || !websiteUrl.trim()}
          onClick={() => runScan(false)}
        >
          {busy === "scan" ? "Scanning Ads..." : "Scan Website Ads"}
        </button>
        <button
          className="primary"
          disabled={busy !== null || !websiteUrl.trim()}
          style={{ background: "#059669", borderColor: "#10b981", color: "#fff" }}
          onClick={runTestAds}
        >
          {busy === "test" ? "Testing Ads..." : "Test Ads"}
        </button>
        {report?.full_screenshot_url && (
          <a
            href={report.full_screenshot_url}
            target="_blank"
            rel="noreferrer"
            style={{ color: "#22d3ee", fontSize: 13, alignSelf: "center" }}
          >
            View Full Page Screenshot
          </a>
        )}
      </div>

      {report && (
        <>
          <div className="grid-4">
            <div className="card" style={{ background: "#0a0f16" }}>
              <div className="muted">DETECTED ADS</div>
              <div className="kpi">{report.total_detected}</div>
            </div>
            <div className="card" style={{ background: "#0a0f16", borderColor: "#10b98155" }}>
              <div className="muted">PASSED</div>
              <div className="kpi" style={{ color: "#34d399" }}>{report.passed_count}</div>
            </div>
            <div className="card" style={{ background: "#0a0f16", borderColor: "#f43f5e55" }}>
              <div className="muted">FAILED</div>
              <div className="kpi" style={{ color: "#fb7185" }}>{report.failed_count}</div>
            </div>
            <div className="card" style={{ background: "#0a0f16", borderColor: "#f59e0b55" }}>
              <div className="muted">PENDING</div>
              <div className="kpi" style={{ color: "#fbbf24" }}>{report.pending_count}</div>
            </div>
          </div>

          {report.ai_summary && (
            <div className="card" style={{ background: "#081221", borderColor: "#0ea5e955", fontSize: 13 }}>
              <strong style={{ color: "#38bdf8" }}>AI QA Diagnostic Report: </strong>
              {report.ai_summary}
            </div>
          )}

          {report.items.length === 0 ? (
            <div className="muted">No visible ad slots were matched on this page.</div>
          ) : (
            <div className="grid-2">
              {report.items.map((ad) => {
                const badge = STATUS_BADGE_STYLE[ad.status] || STATUS_BADGE_STYLE.PENDING;
                const imgSrc = ad.thumbnail_data_url || ad.screenshot_url || "";
                return (
                  <div
                    key={ad.id}
                    className="card"
                    style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 8 }}
                  >
                    <div className="header">
                      <strong style={{ fontSize: 13 }}>{ad.title || ad.slot_id}</strong>
                      <span
                        style={{
                          fontSize: 11,
                          fontWeight: 700,
                          padding: "3px 8px",
                          borderRadius: 999,
                          background: badge.bg,
                          color: badge.color,
                          border: `1px solid ${badge.border}`,
                        }}
                      >
                        {ad.status}
                      </span>
                    </div>

                    {imgSrc && (
                      <img
                        src={imgSrc}
                        alt={ad.title}
                        style={{
                          width: "100%",
                          maxHeight: 140,
                          objectFit: "contain",
                          borderRadius: 10,
                          background: "#020617",
                          border: "1px solid #1e293b",
                        }}
                      />
                    )}

                    <div className="mono" style={{ fontSize: 11, color: "#94a3b8" }}>
                      Pos: ({ad.x}, {ad.y}) · Size: {ad.width}x{ad.height}px · Mode: {ad.safety_mode}
                    </div>
                    <div className="mono" style={{ fontSize: 11, wordBreak: "break-all" }}>
                      Dest: {ad.destination_url || "(none)"}
                      {ad.http_status ? ` · HTTP ${ad.http_status}` : ""}
                    </div>
                    <div className="mono" style={{ fontSize: 11, color: "#38bdf8", wordBreak: "break-all" }}>
                      Selector: {ad.clickable_selector || "N/A"}
                    </div>
                    <div style={{ fontSize: 12, color: ad.status === "FAILED" ? "#fda4af" : "#cbd5e1" }}>
                      {ad.notes}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </>
      )}

      <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
        <div className="header">
          <h3 style={{ margin: 0, fontSize: 14 }}>Ad Testing History ({history.length})</h3>
          {history.length > 0 && (
            <button onClick={clearHistory} className="danger">Clear History</button>
          )}
        </div>
        {history.length === 0 ? (
          <div className="muted" style={{ fontSize: 12 }}>No ad scans or click-test reports recorded yet.</div>
        ) : (
          <div className="log-list">
            {history.map((run) => (
              <div
                key={run.run_id}
                className="log-row"
                style={{ cursor: "pointer" }}
                onClick={() => setReport(run)}
              >
                <span className="muted">[{run.created_at}]</span>{" "}
                <strong>[{run.mode} · {run.viewport.toUpperCase()}]</strong>{" "}
                <span style={{ color: "#22d3ee" }}>{run.url}</span> —{" "}
                <span style={{ color: "#34d399" }}>{run.passed_count} Passed</span> ·{" "}
                <span style={{ color: "#fb7185" }}>{run.failed_count} Failed</span> ·{" "}
                <span style={{ color: "#fbbf24" }}>{run.pending_count} Pending</span>
              </div>
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
