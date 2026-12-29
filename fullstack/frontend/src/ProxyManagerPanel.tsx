import { ChangeEvent, useCallback, useEffect, useState } from "react";
import type { ProxyHealthLog, ProxyPageResponse, ProxySelectionStrategy, ProxyStatus, SessionProxyRecord } from "./types";

interface Props {
  selectedProxyId: string | null;
  strategy: ProxySelectionStrategy;
  onSelectProxy: (id: string | null) => void;
  onStatus: (msg: string | null) => void;
  refreshSignal: number;
}

export function ProxyManagerPanel({
  selectedProxyId,
  strategy,
  onSelectProxy,
  onStatus,
  refreshSignal,
}: Props) {
  const [search, setSearch] = useState("");
  const [protocolFilter, setProtocolFilter] = useState("ALL");
  const [countryFilter, setCountryFilter] = useState("ALL");
  const [statusFilter, setStatusFilter] = useState<"ALL" | ProxyStatus>("ALL");
  const [sortBy, setSortBy] = useState("status");
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(10);

  const [pageData, setPageData] = useState<ProxyPageResponse>({
    proxies: [],
    total: 0,
    page: 1,
    page_size: 10,
    total_pages: 1,
    counts: { WORKING: 0, FAILED: 0, UNTESTED: 0, TOTAL: 0 },
    countries: [],
    protocols: [],
    avg_latency_ms: null,
    lt_compatible_count: 0,
  });

  // Auto-refresh state
  const [autoRefreshEnabled, setAutoRefreshEnabled] = useState(false);
  const [autoRefreshInterval, setAutoRefreshInterval] = useState(900);
  const [lastRefreshAt, setLastRefreshAt] = useState<string | null>(null);
  const [cooldownSeconds, setCooldownSeconds] = useState(30);

  // Health / Failure logs & Session proxy history
  const [healthLogs, setHealthLogs] = useState<ProxyHealthLog[]>([]);
  const [failuresOnly, setFailuresOnly] = useState(true);
  const [sessionHistory, setSessionHistory] = useState<SessionProxyRecord[]>([]);

  // Import state
  const [proxyDbUrl, setProxyDbUrl] = useState("https://proxydb.net/");
  const [proxyDbRaw, setProxyDbRaw] = useState("");
  const [importProtocol, setImportProtocol] = useState<"http" | "https" | "socks5">("http");
  const [bulkText, setBulkText] = useState("");
  const [feedUrl, setFeedUrl] = useState("");
  const [busy, setBusy] = useState(false);

  const fetchPage = useCallback(async () => {
    const params = new URLSearchParams({
      search,
      protocol: protocolFilter,
      country: countryFilter,
      status: statusFilter,
      sort_by: sortBy,
      page: String(page),
      page_size: String(pageSize),
    });
    const res = await fetch(`/api/proxies?${params.toString()}`);
    if (res.ok) {
      const data: ProxyPageResponse = await res.json();
      setPageData(data);
    }
  }, [search, protocolFilter, countryFilter, statusFilter, sortBy, page, pageSize]);

  const fetchHealthLogs = useCallback(async () => {
    const res = await fetch(`/api/proxies/health-logs?limit=60&failures_only=${failuresOnly}`);
    if (res.ok) {
      const data = await res.json();
      setHealthLogs(data.logs || []);
    }
  }, [failuresOnly]);

  const fetchSessionHistory = useCallback(async () => {
    const res = await fetch("/api/sessions/proxy-history?limit=40");
    if (res.ok) {
      const data = await res.json();
      setSessionHistory(data.records || []);
    }
  }, []);

  const fetchAutoRefreshStatus = useCallback(async () => {
    const res = await fetch("/api/proxies/auto-refresh");
    if (res.ok) {
      const data = await res.json();
      setAutoRefreshEnabled(Boolean(data.enabled));
      if (data.interval_seconds) setAutoRefreshInterval(Number(data.interval_seconds));
      setLastRefreshAt(data.last_refresh_at || null);
      if (data.cooldown_seconds) setCooldownSeconds(Number(data.cooldown_seconds));
    }
  }, []);

  useEffect(() => {
    fetchPage().catch(() => {});
  }, [fetchPage, refreshSignal]);

  useEffect(() => {
    fetchHealthLogs().catch(() => {});
  }, [fetchHealthLogs, refreshSignal]);

  useEffect(() => {
    fetchSessionHistory().catch(() => {});
  }, [fetchSessionHistory, refreshSignal]);

  useEffect(() => {
    fetchAutoRefreshStatus().catch(() => {});
  }, [fetchAutoRefreshStatus, refreshSignal]);

  const postAction = async (path: string, body?: unknown, successMsg?: string) => {
    setBusy(true);
    try {
      const res = await fetch(path, {
        method: "POST",
        headers: body ? { "Content-Type": "application/json" } : undefined,
        body: body ? JSON.stringify(body) : undefined,
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || `Request failed (HTTP ${res.status})`);
        return null;
      }
      if (successMsg) onStatus(successMsg);
      await fetchPage();
      await fetchHealthLogs();
      await fetchSessionHistory();
      return data;
    } finally {
      setBusy(false);
    }
  };

  const handleFileUpload = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    setBusy(true);
    try {
      const form = new FormData();
      form.append("file", file);
      form.append("default_protocol", importProtocol);
      const res = await fetch("/api/proxies/import-file", { method: "POST", body: form });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || "File import failed.");
        return;
      }
      onStatus(`Imported ${data.added} proxies from ${data.format} file (${data.skipped} skipped).`);
      setPage(1);
      await fetchPage();
    } finally {
      setBusy(false);
    }
  };

  const handleProxyDbPasteImport = async () => {
    if (!proxyDbRaw.trim()) return;
    const data = await postAction("/api/proxies/import-proxydb", {
      raw_listing_data: proxyDbRaw,
      default_protocol: importProtocol,
    });
    if (data) {
      setProxyDbRaw("");
      onStatus(data.message);
      setPage(1);
    }
  };

  const handleProxyDbFetch = async () => {
    const data = await postAction("/api/proxies/import-proxydb", {
      listing_url: proxyDbUrl,
      default_protocol: importProtocol,
    });
    if (data) {
      onStatus(data.message);
      setPage(1);
    }
  };

  const handleAutoAssign = async () => {
    const data = await postAction("/api/proxies/auto-select", {
      protocol: protocolFilter === "ALL" ? null : protocolFilter,
      country: countryFilter === "ALL" ? null : countryFilter,
      strategy,
      current_proxy_id: selectedProxyId,
    });
    if (data?.selected) {
      onSelectProxy(data.selected.id);
      onStatus(
        `Auto-assigned ${data.selected.endpoint} (${data.selected.country}, ${data.selected.success_rate}% success, ${data.selected.latency_ms}ms · ${strategy}).`
      );
    }
  };

  const handleRefreshProxies = async () => {
    const params = new URLSearchParams({
      listing_url: proxyDbUrl,
      default_protocol: importProtocol,
      validate_after: "true",
    });
    const data = await postAction(`/api/proxies/refresh-proxydb?${params.toString()}`);
    if (data) {
      setLastRefreshAt(data.last_refresh_at || null);
      onStatus(data.message);
      setPage(1);
    }
  };

  const handleToggleAutoRefresh = async (nextEnabled: boolean, nextInterval = autoRefreshInterval) => {
    const data = await postAction("/api/proxies/auto-refresh", {
      enabled: nextEnabled,
      interval_seconds: nextInterval,
      listing_url: proxyDbUrl,
      default_protocol: importProtocol,
    });
    if (data) {
      setAutoRefreshEnabled(Boolean(data.enabled));
      setAutoRefreshInterval(Number(data.interval_seconds || nextInterval));
      setLastRefreshAt(data.last_refresh_at || null);
      onStatus(
        data.enabled
          ? `Auto-refresh & validation enabled (every ${Math.round(Number(data.interval_seconds) / 60)} min).`
          : "Auto-refresh paused."
      );
    }
  };

  const handleVerifyLambdaTest = async (proxyId: string) => {
    const data = await postAction(`/api/proxies/${proxyId}/verify-lambdatest`);
    if (data) {
      onStatus(`LambdaTest check -> ${data.status}: ${data.reason}`);
    }
  };

  const handleVerifyExitIp = async (proxyId: string) => {
    const data = await postAction(`/api/proxies/${proxyId}/verify-ip`, {});
    if (data) {
      onStatus(
        data.ok
          ? `Exit IP verified for ${data.endpoint}: ${data.verified_exit_ip} (${data.ip_check_url})`
          : `Exit IP check failed for ${data.endpoint}: ${data.error}`
      );
    }
  };

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 16 }}>
            Automatic Proxy Manager ({pageData.total} matching / {pageData.counts.TOTAL || 0} saved)
          </h2>
          <p className="muted" style={{ margin: "2px 0 0", fontSize: 12 }}>
            Real HTTP/HTTPS CONNECT &amp; SOCKS5 handshake validation. Credentials strictly server-side.
            {lastRefreshAt ? ` · Last ProxyDB refresh: ${lastRefreshAt}` : ""}
          </p>
        </div>
        <div className="row" style={{ flexWrap: "wrap" }}>
          <button onClick={handleRefreshProxies} disabled={busy} title={`Fetch permitted ProxyDB public listing (${cooldownSeconds}s cooldown) and validate`}>
            Refresh Proxies
          </button>
          <button onClick={handleAutoAssign} disabled={busy || (pageData.counts.WORKING || 0) === 0}>
            Auto-Assign Best
          </button>
          <button
            onClick={() => postAction("/api/proxies/check-all", undefined, "Connectivity & protocol sweep completed.")}
            disabled={busy || (pageData.counts.TOTAL || 0) === 0}
          >
            Test All Proxies
          </button>
          <button onClick={() => onSelectProxy(null)}>Direct</button>
          <button
            className="danger"
            onClick={async () => {
              await fetch("/api/proxies", { method: "DELETE" });
              onSelectProxy(null);
              await fetchPage();
              await fetchHealthLogs();
              onStatus("Cleared SQLite proxy pool and health logs.");
            }}
            disabled={busy || (pageData.counts.TOTAL || 0) === 0}
          >
            Clear DB
          </button>
        </div>
      </div>

      {/* Dashboard KPI Strip */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(110px, 1fr))", gap: 8 }}>
        {[
          { label: "TOTAL IMPORTED", val: String(pageData.counts.TOTAL || 0), color: "#e2e8f0" },
          { label: "HEALTHY", val: String(pageData.counts.WORKING || 0), color: "#10b981" },
          { label: "FAILED", val: String(pageData.counts.FAILED || 0), color: "#f43f5e" },
          { label: "UNTESTED", val: String(pageData.counts.UNTESTED || 0), color: "#94a3b8" },
          {
            label: "AVG RESPONSE",
            val: pageData.avg_latency_ms != null ? `${pageData.avg_latency_ms}ms` : "—",
            color: "#22d3ee",
          },
          {
            label: "LT COMPATIBLE",
            val: String(pageData.lt_compatible_count || 0),
            color: "#a78bfa",
          },
        ].map((kpi) => (
          <div
            key={kpi.label}
            style={{
              background: "#0a0f16",
              border: "1px solid #1e293b",
              borderRadius: 10,
              padding: "8px 10px",
            }}
          >
            <div className="muted" style={{ fontSize: 10, letterSpacing: 0.6 }}>
              {kpi.label}
            </div>
            <div className="mono" style={{ fontSize: 16, fontWeight: 700, color: kpi.color }}>
              {kpi.val}
            </div>
          </div>
        ))}
      </div>

      {/* Auto-Refresh & Validation Controls */}
      <div
        className="row"
        style={{
          justifyContent: "space-between",
          flexWrap: "wrap",
          background: "#0a0f16",
          border: "1px solid #1e293b",
          borderRadius: 10,
          padding: "8px 12px",
        }}
      >
        <div className="muted" style={{ fontSize: 12 }}>
          Auto-refresh &amp; validation:{" "}
          <strong style={{ color: autoRefreshEnabled ? "#10b981" : "#94a3b8" }}>
            {autoRefreshEnabled ? `ACTIVE (${Math.round(autoRefreshInterval / 60)} min)` : "OFF"}
          </strong>{" "}
          · Respects {cooldownSeconds}s ProxyDB cooldown &amp; falls back to revalidating saved proxies if blocked.
        </div>
        <div className="row">
          <select
            value={autoRefreshInterval}
            onChange={(e) => {
              const sec = Number(e.target.value);
              setAutoRefreshInterval(sec);
              if (autoRefreshEnabled) {
                void handleToggleAutoRefresh(true, sec);
              }
            }}
            style={{ width: "auto" }}
          >
            <option value={300}>Every 5 min</option>
            <option value={900}>Every 15 min</option>
            <option value={1800}>Every 30 min</option>
            <option value={3600}>Every 60 min</option>
          </select>
          <button
            className={autoRefreshEnabled ? "danger" : "primary"}
            disabled={busy}
            onClick={() => handleToggleAutoRefresh(!autoRefreshEnabled)}
          >
            {autoRefreshEnabled ? "Stop Auto-Refresh" : "Enable Auto-Refresh"}
          </button>
        </div>
      </div>

      {/* Search, Country, Protocol, Status & Sort Controls */}
      <div className="grid-4">
        <input
          value={search}
          onChange={(e) => {
            setSearch(e.target.value);
            setPage(1);
          }}
          placeholder="Search host, label, country, source..."
        />
        <select
          value={protocolFilter}
          onChange={(e) => {
            setProtocolFilter(e.target.value);
            setPage(1);
          }}
        >
          <option value="ALL">All Protocols</option>
          <option value="http">HTTP</option>
          <option value="https">HTTPS</option>
          <option value="socks5">SOCKS5</option>
        </select>
        <select
          value={countryFilter}
          onChange={(e) => {
            setCountryFilter(e.target.value);
            setPage(1);
          }}
        >
          <option value="ALL">All Countries</option>
          {pageData.countries.map((cc) => (
            <option key={cc} value={cc}>
              {cc}
            </option>
          ))}
        </select>
        <select
          value={sortBy}
          onChange={(e) => {
            setSortBy(e.target.value);
            setPage(1);
          }}
        >
          <option value="status">Sort: Status</option>
          <option value="latency_asc">Sort: Fastest Latency</option>
          <option value="latency_desc">Sort: Highest Latency</option>
          <option value="success_rate">Sort: Best Success Rate</option>
          <option value="country">Sort: Country</option>
          <option value="protocol">Sort: Protocol</option>
          <option value="recent">Sort: Recently Added</option>
        </select>
      </div>

      <div className="row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
        <div className="row">
          {(["ALL", "WORKING", "FAILED", "UNTESTED"] as const).map((st) => (
            <button
              key={st}
              className={statusFilter === st ? "primary" : ""}
              onClick={() => {
                setStatusFilter(st);
                setPage(1);
              }}
            >
              {st}
            </button>
          ))}
        </div>
        <div className="row">
          <span className="muted" style={{ fontSize: 12 }}>
            Page {pageData.page} / {pageData.total_pages}
          </span>
          <select
            value={pageSize}
            onChange={(e) => {
              setPageSize(Number(e.target.value));
              setPage(1);
            }}
            style={{ width: "auto" }}
          >
            <option value={10}>10 / page</option>
            <option value={20}>20 / page</option>
            <option value={50}>50 / page</option>
          </select>
          <button disabled={pageData.page <= 1} onClick={() => setPage((p) => Math.max(1, p - 1))}>
            Prev
          </button>
          <button
            disabled={pageData.page >= pageData.total_pages}
            onClick={() => setPage((p) => Math.min(pageData.total_pages, p + 1))}
          >
            Next
          </button>
        </div>
      </div>

      {/* Paginated Proxy Rows */}
      <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 340, overflowY: "auto" }}>
        {pageData.proxies.map((p) => {
          const totalChecks = p.success_count + p.failure_count;
          return (
            <div key={p.id} className="proxy-row">
              <div>
                <div className="mono" style={{ fontSize: 12 }}>
                  {p.label ? <strong style={{ color: "#22d3ee" }}>{p.label} · </strong> : null}
                  <strong>{p.protocol.toUpperCase()}</strong> {p.host}:{p.port} ·{" "}
                  <span style={{ color: "#cbd5e1" }}>[{p.country}]</span> ·{" "}
                  <span
                    style={{
                      color:
                        p.status === "WORKING"
                          ? "#10b981"
                          : p.status === "FAILED"
                          ? "#f43f5e"
                          : "#94a3b8",
                    }}
                  >
                    {p.status}
                  </span>
                  {p.latency_ms != null ? ` (${p.latency_ms}ms)` : ""}
                  {totalChecks > 0 ? ` · ${p.success_rate}% (${p.success_count}/${totalChecks})` : ""}
                  {p.has_auth ? " · [auth encrypted]" : ""}
                  {" · "}
                  <span
                    style={{
                      color:
                        p.connection_status === "CONNECTED"
                          ? "#34d399"
                          : p.connection_status === "FAILED"
                          ? "#fca5a5"
                          : p.connection_status === "VALIDATING"
                          ? "#fde68a"
                          : "#94a3b8",
                    }}
                  >
                    [{p.connection_status || "UNVERIFIED"}]
                  </span>
                </div>
                <div className="muted" style={{ fontSize: 11 }}>
                  Source: {p.source}
                  {p.verified_exit_ip ? ` · Exit IP: ${p.verified_exit_ip}` : ""}
                  {p.last_ip_checked_at ? ` (${p.last_ip_checked_at})` : ""}
                  {p.avg_latency_ms != null ? ` · Avg: ${p.avg_latency_ms}ms` : ""}
                  {p.protocol_ok === true ? " · Proto OK" : p.protocol_ok === false ? " · Proto ERR" : ""}
                  {p.auth_required ? " · Auth Required (407/401/SOCKS)" : ""}
                  {p.last_checked_at ? ` · Last Tested: ${p.last_checked_at}` : ""}
                  {p.error_detail ? ` · Err: ${p.error_detail}` : ""}
                </div>
                <div className="muted" style={{ fontSize: 11 }}>
                  LambdaTest:{" "}
                  <strong
                    style={{
                      color:
                        p.lt_compat_status === "COMPATIBLE"
                          ? "#10b981"
                          : p.lt_compat_status === "INCOMPATIBLE" || p.lt_compat_status === "UNSUPPORTED"
                          ? "#f59e0b"
                          : "#94a3b8",
                    }}
                  >
                    {p.lt_compat_status || "UNTESTED"}
                  </strong>
                  {p.lt_checked_at ? ` (${p.lt_checked_at})` : ""}
                  {p.lt_compat_note ? ` — ${p.lt_compat_note}` : " — Requires active LambdaTest Tunnel + real session probe"}
                </div>
              </div>
              <div className="row" style={{ flexWrap: "wrap" }}>
                <button
                  className={selectedProxyId === p.id ? "primary" : ""}
                  onClick={() => onSelectProxy(p.id)}
                >
                  {selectedProxyId === p.id ? "Assigned" : "Assign"}
                </button>
                <button disabled={busy} onClick={() => postAction(`/api/proxies/${p.id}/check`)} title="Real TCP + HTTP/HTTPS CONNECT or SOCKS5 RFC 1928 check">
                  Validate
                </button>
                <button
                  disabled={busy}
                  onClick={() => postAction(`/api/proxies/${p.id}/check-playwright`)}
                  title="Verify end-to-end via Playwright Chromium against https://example.com"
                >
                  PW
                </button>
                <button
                  disabled={busy}
                  onClick={() => handleVerifyExitIp(p.id)}
                  title="Verify outgoing public IP using an approved HTTPS IP-check endpoint"
                >
                  Verify IP
                </button>
                <button
                  disabled={busy}
                  onClick={() => handleVerifyLambdaTest(p.id)}
                  title="Check real LambdaTest Tunnel & Android Chrome session compatibility (zero screenshots)"
                >
                  Verify LT
                </button>
                <button
                  className="danger"
                  onClick={async () => {
                    await fetch(`/api/proxies/${p.id}`, { method: "DELETE" });
                    await fetchPage();
                    await fetchHealthLogs();
                  }}
                >
                  Delete
                </button>
              </div>
            </div>
          );
        })}
        {pageData.proxies.length === 0 && (
          <div className="muted">No saved proxies match the current search and filters.</div>
        )}
      </div>

      {/* ProxyDB Permitted Import Workflow */}
      <div className="card" style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 10 }}>
        <div className="header">
          <div>
            <h3 style={{ margin: 0, fontSize: 14 }}>ProxyDB.net Integration (Permitted Listing &amp; Export Import)</h3>
            <p className="muted" style={{ margin: "2px 0 0", fontSize: 12 }}>
              ProxyDB.net has no documented open JSON/CSV REST API and uses browser-rendered paginated tables with rate limits.
              Use the rate-limited URL refresh below (no CAPTCHA/login bypass) or paste/upload TXT, CSV, or JSON data directly.
            </p>
          </div>
          <a
            href="https://proxydb.net/"
            target="_blank"
            rel="noreferrer"
            style={{
              color: "#a5f3fc",
              border: "1px solid #22d3ee",
              borderRadius: 10,
              padding: "7px 12px",
              textDecoration: "none",
              fontSize: 12,
              fontWeight: 600,
            }}
          >
            Open ProxyDB
          </a>
        </div>

        <div className="row" style={{ flexWrap: "wrap" }}>
          <select
            value={importProtocol}
            onChange={(e) => setImportProtocol(e.target.value as "http" | "https" | "socks5")}
            style={{ width: "auto" }}
          >
            <option value="http">Default: HTTP</option>
            <option value="https">Default: HTTPS</option>
            <option value="socks5">Default: SOCKS5</option>
          </select>
          <input
            value={proxyDbUrl}
            onChange={(e) => setProxyDbUrl(e.target.value)}
            placeholder="https://proxydb.net/?protocol=http"
            style={{ flex: 1, minWidth: 220 }}
          />
          <button disabled={busy} onClick={handleProxyDbFetch}>
            Fetch Public Listing
          </button>
          <label
            style={{
              border: "1px solid #334155",
              borderRadius: 10,
              padding: "8px 12px",
              cursor: "pointer",
              fontSize: 12,
              color: "#e2e8f0",
            }}
          >
            Upload TXT / CSV / JSON
            <input
              type="file"
              accept=".txt,.csv,.json"
              onChange={handleFileUpload}
              style={{ display: "none" }}
            />
          </label>
        </div>

        <textarea
          rows={3}
          value={proxyDbRaw}
          onChange={(e) => setProxyDbRaw(e.target.value)}
          placeholder="Paste ProxyDB table rows, CSV (ip,port,protocol,country), JSON export, or host:port lines here..."
        />
        <div className="row">
          <button className="primary" disabled={busy || !proxyDbRaw.trim()} onClick={handleProxyDbPasteImport}>
            Parse &amp; Save Listing to SQLite
          </button>
        </div>
      </div>

      {/* Bulk Paste & Authorized Feed */}
      <div className="grid-2">
        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
          <label className="muted">
            Quick Bulk Paste (one per line; credentials automatically redacted)
            <textarea
              rows={2}
              value={bulkText}
              onChange={(e) => setBulkText(e.target.value)}
              placeholder="http://proxy.example.com:8080&#10;socks5://198.51.100.12:1080"
            />
          </label>
          <button
            disabled={busy || !bulkText.trim()}
            onClick={async () => {
              const data = await postAction("/api/proxies/bulk", {
                raw_text: bulkText,
                default_protocol: importProtocol,
              });
              if (data) {
                setBulkText("");
                onStatus(`Saved ${data.added} proxies (${data.skipped} skipped).`);
                setPage(1);
              }
            }}
          >
            Save Bulk List
          </button>
        </div>
        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
          <label className="muted">
            Authorized HTTPS Feed URL (optional)
            <input
              value={feedUrl}
              onChange={(e) => setFeedUrl(e.target.value)}
              placeholder="https://your-authorized-feed.example/proxies.csv"
            />
          </label>
          <button
            disabled={busy || !feedUrl.trim()}
            onClick={async () => {
              const data = await postAction("/api/proxies/import-feed", {
                feed_url: feedUrl,
                default_protocol: importProtocol,
              });
              if (data) {
                onStatus(`Imported ${data.added} proxies from feed (${data.skipped} skipped).`);
                setPage(1);
              }
            }}
          >
            Import Feed to SQLite
          </button>
        </div>
      </div>

      {/* Health Monitoring & Failure Logs */}
      <div className="card" style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 8 }}>
        <div className="header">
          <h3 style={{ margin: 0, fontSize: 14 }}>Proxy Health &amp; Failure Logs ({healthLogs.length})</h3>
          <div className="row">
            <button
              className={failuresOnly ? "primary" : ""}
              onClick={() => setFailuresOnly((v) => !v)}
            >
              {failuresOnly ? "Failures Only" : "All Checks"}
            </button>
            <button
              onClick={async () => {
                await fetch("/api/proxies/health-logs", { method: "DELETE" });
                await fetchHealthLogs();
              }}
            >
              Clear
            </button>
          </div>
        </div>
        <div className="log-list" style={{ maxHeight: 160 }}>
          {healthLogs.map((log) => (
            <div key={log.id} className="log-row">
              <span className="muted">[{log.checked_at}]</span>{" "}
              <strong style={{ color: log.status === "WORKING" ? "#10b981" : "#f43f5e" }}>
                [{log.status}]
              </strong>{" "}
              <span>[{log.check_mode}]</span> {log.endpoint}
              {log.latency_ms != null ? ` (${log.latency_ms}ms)` : ""}
              {log.error_detail ? ` — ${log.error_detail}` : ""}
            </div>
          ))}
          {healthLogs.length === 0 && (
            <div className="muted">No matching health check logs yet. Run a TCP or Playwright check above.</div>
          )}
        </div>
      </div>

      {/* Session Proxy Assignment Audit History */}
      <div className="card" style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 8 }}>
        <div className="header">
          <h3 style={{ margin: 0, fontSize: 14 }}>QA Session Proxy Assignments ({sessionHistory.length})</h3>
          <button
            disabled={busy || sessionHistory.length === 0}
            onClick={async () => {
              await fetch("/api/sessions/proxy-history", { method: "DELETE" });
              await fetchSessionHistory();
            }}
          >
            Clear
          </button>
        </div>
        <div className="log-list" style={{ maxHeight: 160 }}>
          {sessionHistory.map((rec) => (
            <div key={rec.id} className="log-row">
              <span className="muted">[{rec.started_at}]</span>{" "}
              <strong
                style={{
                  color:
                    rec.connection_status === "CONNECTED"
                      ? "#10b981"
                      : rec.connection_status === "FAILED"
                      ? "#f43f5e"
                      : "#fde68a",
                }}
              >
                [{rec.connection_status}]
              </strong>{" "}
              <span>[{rec.source}]</span> {rec.session_id} → {rec.proxy_endpoint}
              {rec.verified_exit_ip ? ` · IP ${rec.verified_exit_ip}` : ""}
              {rec.reassigned_from_proxy_id ? ` · reassigned` : ""}
              {rec.target_url ? ` · ${rec.target_url}` : ""}
              {rec.error_detail ? ` — ${rec.error_detail}` : ""}
            </div>
          ))}
          {sessionHistory.length === 0 && (
            <div className="muted">No session proxy assignments recorded yet.</div>
          )}
        </div>
      </div>
    </section>
  );
}
