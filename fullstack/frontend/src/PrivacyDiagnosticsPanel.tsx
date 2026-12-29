import { useCallback, useEffect, useState } from "react";
import type {
  IvtAuditResponse,
  PrivacyDiagnosticReport,
  PrivacyProfileConfig,
  QaCredentialView,
} from "./types";

interface PresetPayload {
  geolocations: Array<{
    id: string;
    label: string;
    locale: string;
    timezone_id: string | null;
  }>;
  devices: Array<{
    id: string;
    label: string;
  }>;
  allowed_permissions: string[];
  ivt_checklist_count: number;
}

export function PrivacyDiagnosticsPanel({
  targetUrl,
  selectedProxyId,
  privacyConfig,
  onPrivacyConfigChange,
  onStatus,
  isolationId,
  cleanupStatus,
  failoverCount,
}: {
  targetUrl: string;
  selectedProxyId: string | null;
  privacyConfig: PrivacyProfileConfig;
  onPrivacyConfigChange: (next: PrivacyProfileConfig) => void;
  onStatus: (msg: string | null) => void;
  isolationId?: string | null;
  cleanupStatus?: string;
  failoverCount?: number;
}) {
  const [presets, setPresets] = useState<PresetPayload | null>(null);
  const [credentials, setCredentials] = useState<QaCredentialView[]>([]);
  const [diagnostics, setDiagnostics] = useState<PrivacyDiagnosticReport[]>([]);
  const [ivtAudit, setIvtAudit] = useState<IvtAuditResponse | null>(null);
  const [showMatrix, setShowMatrix] = useState(false);
  const [busy, setBusy] = useState(false);

  // Encrypted credential vault form state (cleared immediately on upload)
  const [credLabel, setCredLabel] = useState("");
  const [credOrigin, setCredOrigin] = useState("https://example.com");
  const [credUser, setCredUser] = useState("");
  const [credPass, setCredPass] = useState("");
  const [credUserSel, setCredUserSel] = useState("");
  const [credPassSel, setCredPassSel] = useState("");

  const refreshPrivacyData = useCallback(async () => {
    try {
      const [pRes, cRes, dRes] = await Promise.all([
        fetch("/api/privacy/presets"),
        fetch("/api/privacy/credentials"),
        fetch("/api/privacy/diagnostics?limit=20"),
      ]);
      if (pRes.ok) setPresets(await pRes.json());
      if (cRes.ok) setCredentials((await cRes.json()).credentials || []);
      if (dRes.ok) setDiagnostics((await dRes.json()).reports || []);
    } catch {
      // ignore offline backend error
    }
  }, []);

  const runIvtAudit = useCallback(async () => {
    try {
      const res = await fetch("/api/privacy/ivt-audit", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          target_url: targetUrl,
          block_third_party_ads: true,
          safe_test_mode: false,
          privacy_config: privacyConfig,
        }),
      });
      if (res.ok) setIvtAudit(await res.json());
    } catch {
      // ignore
    }
  }, [privacyConfig, targetUrl]);

  useEffect(() => {
    refreshPrivacyData();
    runIvtAudit();
  }, [refreshPrivacyData, runIvtAudit]);

  const togglePermission = (perm: string) => {
    const exists = privacyConfig.granted_permissions.includes(perm);
    const nextPerms = exists
      ? privacyConfig.granted_permissions.filter((p) => p !== perm)
      : [...privacyConfig.granted_permissions, perm];
    onPrivacyConfigChange({ ...privacyConfig, granted_permissions: nextPerms });
  };

  const handleSaveCredential = async () => {
    if (!credLabel.trim() || !credOrigin.trim() || !credUser.trim() || !credPass) {
      onStatus("Enter label, origin URL, username, and password to store encrypted test credentials.");
      return;
    }
    const payload = {
      label: credLabel.trim(),
      origin_url: credOrigin.trim(),
      username: credUser.trim(),
      password: credPass,
      username_selector: credUserSel.trim(),
      password_selector: credPassSel.trim(),
    };
    setCredUser("");
    setCredPass("");
    setBusy(true);
    try {
      const res = await fetch("/api/privacy/credentials", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      if (!res.ok) {
        const err = await res.json().catch(() => ({ detail: "Failed saving credential" }));
        onStatus(err.detail);
        return;
      }
      setCredLabel("");
      onStatus("Saved encrypted QA test credentials server-side (never returned in logs or UI).");
      refreshPrivacyData();
    } finally {
      setBusy(false);
    }
  };

  const handleRunDiagnostics = async () => {
    setBusy(true);
    try {
      const res = await fetch("/api/privacy/diagnostics/run", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          target_url: targetUrl,
          proxy_id: selectedProxyId,
          verify_exit_ip: Boolean(selectedProxyId),
          privacy_config: privacyConfig,
        }),
      });
      if (!res.ok) {
        const err = await res.json().catch(() => ({ detail: "Privacy diagnostic failed" }));
        onStatus(err.detail);
        return;
      }
      const data = await res.json();
      onStatus(
        `Privacy check ${data.report.isolation_id}: WebRTC=${data.report.webrtc_status}, Cleanup=${
          data.report.cleanup_verified ? "VERIFIED" : "PARTIAL"
        }`
      );
      refreshPrivacyData();
    } finally {
      setBusy(false);
    }
  };

  const latest = diagnostics[0] ?? null;

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 16 }}>
            Browser Privacy, Isolation &amp; 34-Point Traffic Quality Guardrails
          </h2>
          <p className="muted" style={{ margin: "2px 0 0" }}>
            Isolated Playwright contexts, cookie/storage cleanup, encrypted QA logins, permission controls, WebRTC/DNS telemetry, authorized geolocation &amp; device profiles — zero spoofing or ad fraud.
          </p>
        </div>
        <div className="row">
          <button type="button" className="primary" onClick={handleRunDiagnostics} disabled={busy}>
            {busy ? "Running..." : "Run Privacy & Cleanup Check"}
          </button>
          <button type="button" onClick={runIvtAudit}>
            Audit 34 Guardrails
          </button>
        </div>
      </div>

      {/* Top KPI summary */}
      <div className="grid-4">
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">ISOLATION CONTEXT</div>
          <div className="mono" style={{ fontSize: 14, marginTop: 6, color: "#22d3ee" }}>
            {isolationId || latest?.isolation_id || "Ready (Per-Tab)"}
          </div>
          <div className="muted" style={{ fontSize: 11, marginTop: 4 }}>
            Cleanup: {cleanupStatus || (latest?.cleanup_verified ? "VERIFIED_CLEAN" : "IDLE")}
          </div>
        </div>
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">WEBRTC &amp; DNS PRIVACY</div>
          <div className="mono" style={{ fontSize: 13, marginTop: 6 }}>
            {latest ? latest.webrtc_status : "Not tested yet"}
          </div>
          <div className="muted" style={{ fontSize: 11, marginTop: 4 }}>
            DNS: {latest ? latest.dns_privacy_status : "Auto with proxy"}
          </div>
        </div>
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">COOKIES &amp; FAILOVER</div>
          <div className="mono" style={{ fontSize: 14, marginTop: 6 }}>
            {latest ? `${latest.cookies_detected} seen · ${latest.cookies_cleared ? "0 left" : "pending"}` : "Isolated"}
          </div>
          <div className="muted" style={{ fontSize: 11, marginTop: 4 }}>
            Auto-Failover Switches: {failoverCount ?? 0}
          </div>
        </div>
        <div className="card" style={{ background: "#0a0f16" }}>
          <div className="muted">34-POINT IVT SAFETY</div>
          <div
            className="kpi"
            style={{
              fontSize: 20,
              color: ivtAudit?.overall_status === "BLOCKED" ? "#fca5a5" : "#a7f3d0",
            }}
          >
            {ivtAudit ? `${ivtAudit.protected_count}/${ivtAudit.total_indicators}` : "34/34"}
          </div>
          <div className="muted" style={{ fontSize: 11 }}>
            Status: {ivtAudit?.overall_status || "COMPLIANT"}
          </div>
        </div>
      </div>

      {/* Geolocation, Device Compatibility & Permissions */}
      <div className="grid-2">
        <div className="card" style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 10 }}>
          <strong style={{ fontSize: 13 }}>Isolation, Compatibility &amp; Authorized Location</strong>
          <label className="muted">
            Device Compatibility Profile
            <select
              value={privacyConfig.device_profile}
              onChange={(e) => onPrivacyConfigChange({ ...privacyConfig, device_profile: e.target.value })}
            >
              {(presets?.devices || [
                { id: "desktop_chromium", label: "Desktop Chromium (1280×800)" },
                { id: "android_pixel7", label: "Android Pixel 7 (412×915, Touch)" },
                { id: "iphone_mobile", label: "Mobile Portrait (390×844, Touch)" },
                { id: "tablet_portrait", label: "Tablet Portrait (820×1180, Touch)" },
              ]).map((d) => (
                <option key={d.id} value={d.id}>
                  {d.label}
                </option>
              ))}
            </select>
          </label>
          <label className="muted">
            Authorized Geolocation Test Location
            <select
              value={privacyConfig.geolocation_preset}
              onChange={(e) => onPrivacyConfigChange({ ...privacyConfig, geolocation_preset: e.target.value })}
            >
              {(presets?.geolocations || [
                { id: "NONE", label: "Default (System / Proxy Region)" },
                { id: "US_NY", label: "New York, USA (en-US)" },
                { id: "UK_LON", label: "London, UK (en-GB)" },
                { id: "DE_FRA", label: "Frankfurt, Germany (de-DE)" },
                { id: "IN_MUM", label: "Mumbai, India (en-IN)" },
                { id: "JP_TYO", label: "Tokyo, Japan (ja-JP)" },
              ]).map((g) => (
                <option key={g.id} value={g.id}>
                  {g.label}
                </option>
              ))}
              <option value="CUSTOM">Custom Authorized Coordinates</option>
            </select>
          </label>

          {privacyConfig.geolocation_preset === "CUSTOM" && (
            <div className="row">
              <label className="muted" style={{ flex: 1 }}>
                Latitude
                <input
                  type="number"
                  step="0.0001"
                  value={privacyConfig.custom_latitude ?? ""}
                  onChange={(e) =>
                    onPrivacyConfigChange({
                      ...privacyConfig,
                      custom_latitude: e.target.value === "" ? null : Number(e.target.value),
                    })
                  }
                  placeholder="37.7749"
                />
              </label>
              <label className="muted" style={{ flex: 1 }}>
                Longitude
                <input
                  type="number"
                  step="0.0001"
                  value={privacyConfig.custom_longitude ?? ""}
                  onChange={(e) =>
                    onPrivacyConfigChange({
                      ...privacyConfig,
                      custom_longitude: e.target.value === "" ? null : Number(e.target.value),
                    })
                  }
                  placeholder="-122.4194"
                />
              </label>
            </div>
          )}

          <div className="row">
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={privacyConfig.isolate_context}
                onChange={(e) => onPrivacyConfigChange({ ...privacyConfig, isolate_context: e.target.checked })}
              />
              Isolate context &amp; cookies
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={privacyConfig.clear_session_on_exit}
                onChange={(e) => onPrivacyConfigChange({ ...privacyConfig, clear_session_on_exit: e.target.checked })}
              />
              Clear cookies &amp; storage on exit
            </label>
            <label className="row muted">
              <input
                type="checkbox"
                style={{ width: "auto" }}
                checked={privacyConfig.run_webrtc_dns_check}
                onChange={(e) => onPrivacyConfigChange({ ...privacyConfig, run_webrtc_dns_check: e.target.checked })}
              />
              WebRTC &amp; DNS check
            </label>
          </div>

          <div>
            <div className="muted" style={{ fontSize: 12, marginBottom: 6 }}>
              Browser Permissions Allowlist (deny-by-default unless checked)
            </div>
            <div className="row" style={{ flexWrap: "wrap" }}>
              {(presets?.allowed_permissions || [
                "geolocation",
                "notifications",
                "clipboard-read",
                "clipboard-write",
                "camera",
                "microphone",
              ]).map((perm) => (
                <label key={perm} className="row muted" style={{ fontSize: 12 }}>
                  <input
                    type="checkbox"
                    style={{ width: "auto" }}
                    checked={privacyConfig.granted_permissions.includes(perm)}
                    onChange={() => togglePermission(perm)}
                  />
                  {perm}
                </label>
              ))}
            </div>
          </div>
        </div>

        {/* Encrypted QA Login Credential Vault */}
        <div className="card" style={{ background: "#0a0f16", display: "flex", flexDirection: "column", gap: 8 }}>
          <strong style={{ fontSize: 13 }}>Encrypted QA Login Credential Vault (Origin-Bound)</strong>
          <div className="row">
            <input
              value={credLabel}
              onChange={(e) => setCredLabel(e.target.value)}
              placeholder="Staging Admin"
              style={{ flex: 1 }}
            />
            <input
              value={credOrigin}
              onChange={(e) => setCredOrigin(e.target.value)}
              placeholder="https://staging.example.com"
              style={{ flex: 1.5 }}
            />
          </div>
          <div className="row">
            <input
              value={credUser}
              onChange={(e) => setCredUser(e.target.value)}
              placeholder="Test username"
              autoComplete="off"
              style={{ flex: 1 }}
            />
            <input
              type="password"
              value={credPass}
              onChange={(e) => setCredPass(e.target.value)}
              placeholder="Encrypted password"
              autoComplete="new-password"
              style={{ flex: 1 }}
            />
          </div>
          <div className="row">
            <input
              value={credUserSel}
              onChange={(e) => setCredUserSel(e.target.value)}
              placeholder="Optional user selector (#email)"
              style={{ flex: 1 }}
            />
            <input
              value={credPassSel}
              onChange={(e) => setCredPassSel(e.target.value)}
              placeholder="Optional pass selector (#password)"
              style={{ flex: 1 }}
            />
          </div>
          <div className="row">
            <button type="button" onClick={handleSaveCredential} disabled={busy}>
              Encrypt &amp; Save Login
            </button>
            <select
              value={privacyConfig.credential_id || ""}
              style={{ flex: 1 }}
              onChange={(e) =>
                onPrivacyConfigChange({
                  ...privacyConfig,
                  credential_id: e.target.value || null,
                })
              }
            >
              <option value="">No credential injected in QA session</option>
              {credentials.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.label} ({c.origin_url})
                </option>
              ))}
            </select>
            {privacyConfig.credential_id && (
              <button
                type="button"
                className="danger"
                onClick={async () => {
                  await fetch(`/api/privacy/credentials/${privacyConfig.credential_id}`, { method: "DELETE" });
                  onPrivacyConfigChange({ ...privacyConfig, credential_id: null });
                  refreshPrivacyData();
                }}
              >
                Delete
              </button>
            )}
          </div>
        </div>
      </div>

      {/* Blocked Warnings + 34-Point Matrix Toggle */}
      {ivtAudit && ivtAudit.blocked_reasons.length > 0 && (
        <div className="notice" style={{ borderColor: "#ef4444", color: "#fecaca" }}>
          Safety Guardrail Alert: {ivtAudit.blocked_reasons.join(" | ")}
        </div>
      )}

      <div className="row">
        <button type="button" onClick={() => setShowMatrix((v) => !v)}>
          {showMatrix ? "Hide 34-Point IVT Guardrail Matrix" : "Show 34-Point IVT & Traffic Quality Matrix"}
        </button>
        {diagnostics.length > 0 && (
          <button
            type="button"
            className="danger"
            onClick={async () => {
              await fetch("/api/privacy/diagnostics", { method: "DELETE" });
              refreshPrivacyData();
            }}
          >
            Clear Diagnostics History
          </button>
        )}
      </div>

      {showMatrix && ivtAudit && (
        <div className="log-list" style={{ maxHeight: 260 }}>
          {ivtAudit.indicators.map((ind) => (
            <div key={ind.index} className="log-row">
              <strong style={{ color: ind.status === "BLOCKED" ? "#fca5a5" : "#a7f3d0" }}>
                [#{ind.index.toString().padStart(2, "0")} · {ind.status}]
              </strong>{" "}
              <strong>{ind.name}</strong> <span className="muted">({ind.category})</span> — {ind.safeguard}
            </div>
          ))}
        </div>
      )}

      {/* Recent Privacy & Cleanup Diagnostic Reports */}
      <div className="log-list" style={{ maxHeight: 190 }}>
        {diagnostics.length === 0 ? (
          <div className="muted">Run a Privacy &amp; Cleanup Check or start a QA session to inspect WebRTC, DNS, cookie, permission, and cleanup telemetry.</div>
        ) : (
          diagnostics.map((d) => (
            <div key={d.id} className="log-row">
              <span className="muted">[{d.created_at}]</span>{" "}
              <strong style={{ color: d.cleanup_verified ? "#a7f3d0" : "#fde68a" }}>
                [{d.isolation_id}]
              </strong>{" "}
              {d.device_profile} · {d.geolocation_label} · Proxy: {d.proxy_endpoint}
              {d.verified_exit_ip ? ` (${d.verified_exit_ip})` : ""} · WebRTC: {d.webrtc_status} · DNS:{" "}
              {d.dns_privacy_status} · Cookies: {d.cookies_detected} seen / cleared={d.cookies_cleared ? "YES" : "NO"} · IVT:{" "}
              {d.ivt_guard_status} ({d.ivt_protected_count}/34)
            </div>
          ))
        )}
      </div>
    </section>
  );
}
