import { useCallback, useEffect, useState } from "react";

interface AiStep {
  step_index: number;
  tool_name: string;
  args: Record<string, unknown>;
  rationale: string;
  requires_confirmation: boolean;
  status: string;
  result_summary: string;
  error_message: string | null;
}

interface AiTask {
  id: string;
  command: string;
  normalized_intent: string;
  planner_mode: string;
  status: string;
  current_step_index: number;
  total_steps: number;
  current_tool: string;
  progress_pct: number;
  plan: AiStep[];
  pending_confirmation: { tool_name: string; reason: string } | null;
  summary: string;
  error_message: string | null;
  error_category: string | null;
  recovery_note: string | null;
  report: Record<string, unknown>;
  created_at: string;
  updated_at: string;
}

interface AiIntegrations {
  ai: {
    provider: string;
    model: string;
    configured: boolean;
    connected: boolean;
    status: string;
    message: string;
    latency_ms: number | null;
  };
  lambdatest: {
    configured: boolean;
    connected: boolean;
    region: string;
    state: string;
    quota_running?: number | null;
    quota_max?: number | null;
    last_error?: string | null;
  };
  proxy_pool: {
    total: number;
    working: number;
  };
  qa_lab?: Record<string, unknown>;
  last_checked_at?: string | null;
}

interface AiMemoryEntry {
  id: string;
  category: string;
  summary: string;
  created_at: string;
}

interface BrowserStatusSnapshot {
  alive: boolean;
  paused: boolean;
  session_id: string | null;
  current_url: string;
  title: string;
  last_screenshot_file: string | null;
  total_actions?: number;
  proxy_id?: string | null;
  proxy_endpoint?: string | null;
  proxy_connection_status?: string;
  verified_exit_ip?: string | null;
  last_ip_checked_at?: string | null;
  proxy_error?: string | null;
}

interface BrowserActionEvent {
  timestamp: string;
  action: string;
  status: string;
  detail: string;
  url: string;
  title?: string;
}

const EXAMPLE_COMMANDS = [
  "Open https://example.com, scroll down, inspect all sections, find links, and report all findings.",
  "Start my QA agent",
  "Check all saved proxies",
  "Test my website on available devices",
  "Check all website links and forms on https://example.com",
  "Show me the last failed sessions",
  "Run the QA lab",
  "Pause the current task",
  "Stop everything",
  "Best proxy pick kro",
];

export function CentralAiConsole({
  onStatus,
  onAfterAction,
}: {
  onStatus: (msg: string | null) => void;
  onAfterAction?: () => void;
}) {
  const [command, setCommand] = useState("");
  const [useGemini, setUseGemini] = useState(true);
  const [busy, setBusy] = useState(false);
  const [activeTask, setActiveTask] = useState<AiTask | null>(null);
  const [tasks, setTasks] = useState<AiTask[]>([]);
  const [memories, setMemories] = useState<AiMemoryEntry[]>([]);
  const [integrations, setIntegrations] = useState<AiIntegrations | null>(null);
  const [browserState, setBrowserState] = useState<BrowserStatusSnapshot | null>(null);
  const [browserFeed, setBrowserFeed] = useState<BrowserActionEvent[]>([]);
  const [liveFeed, setLiveFeed] = useState<string[]>([]);

  const refreshAi = useCallback(async () => {
    try {
      const [sRes, hRes, iRes, bRes] = await Promise.all([
        fetch("/api/ai/status"),
        fetch("/api/ai/history?limit=20"),
        fetch("/api/ai/integrations"),
        fetch("/api/ai/browser/status"),
      ]);
      if (sRes.ok) {
        const sData = await sRes.json();
        if (sData.active_task) setActiveTask(sData.active_task);
        if (sData.browser) setBrowserState(sData.browser);
      }
      if (hRes.ok) {
        const hData = await hRes.json();
        setTasks(hData.tasks || []);
        setMemories(hData.memories || []);
      }
      if (iRes.ok) {
        setIntegrations(await iRes.json());
      }
      if (bRes.ok) {
        setBrowserState(await bRes.json());
      }
    } catch {
      // backend offline
    }
  }, []);

  useEffect(() => {
    refreshAi();
    const onWsAi = (ev: Event) => {
      const detail = (ev as CustomEvent).detail;
      if (!detail) return;
      if (detail.type === "browser_status") {
        setBrowserState(detail);
        return;
      }
      if (detail.type === "browser_action") {
        setBrowserFeed((prev) => [
          {
            timestamp: detail.timestamp || "",
            action: detail.action || "Action",
            status: detail.status || "INFO",
            detail: detail.detail || "",
            url: detail.url || "",
            title: detail.title || "",
          },
          ...prev,
        ].slice(0, 20));
        setBrowserState((prev) => ({
          alive: Boolean(detail.browser_alive),
          paused: Boolean(detail.paused),
          session_id: detail.session_id || prev?.session_id || null,
          current_url: detail.url || prev?.current_url || "",
          title: detail.title || prev?.title || "",
          last_screenshot_file: detail.screenshot_file || prev?.last_screenshot_file || null,
          total_actions: (prev?.total_actions || 0) + 1,
          proxy_id: prev?.proxy_id ?? null,
          proxy_endpoint: prev?.proxy_endpoint ?? null,
          proxy_connection_status: prev?.proxy_connection_status ?? "UNVERIFIED",
          verified_exit_ip: prev?.verified_exit_ip ?? null,
          last_ip_checked_at: prev?.last_ip_checked_at ?? null,
          proxy_error: prev?.proxy_error ?? null,
        }));
        const line = `[${detail.timestamp || ""}] ${detail.action}: ${detail.detail || detail.url || ""}`;
        setLiveFeed((prev) => [line, ...prev].slice(0, 25));
        return;
      }
      if (detail.task) setActiveTask(detail.task);
      if (detail.status?.browser) setBrowserState(detail.status.browser);
      const line = `[${detail.timestamp || ""}] ${detail.event || "ai"}: ${detail.detail || ""}`;
      setLiveFeed((prev) => [line, ...prev].slice(0, 25));
      refreshAi();
      onAfterAction?.();
    };
    window.addEventListener("tabpulse-ai-event", onWsAi);
    const timer = window.setInterval(refreshAi, 5000);
    return () => {
      window.removeEventListener("tabpulse-ai-event", onWsAi);
      window.clearInterval(timer);
    };
  }, [refreshAi, onAfterAction]);

  const sendCommand = async (cmdText?: string, confirm = false, confirmTaskId?: string) => {
    const finalCmd = (cmdText ?? command).trim();
    if (!finalCmd && !confirmTaskId) {
      onStatus("Enter a natural-language command in English or Hindi.");
      return;
    }
    setBusy(true);
    try {
      const res = await fetch("/api/ai/command", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          command: finalCmd,
          confirm,
          task_id: confirmTaskId ?? null,
          use_gemini: useGemini,
          async_mode: false,
        }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || `AI Command failed (HTTP ${res.status})`);
        return;
      }
      if (data.task) setActiveTask(data.task);
      if (!cmdText && !confirmTaskId) setCommand("");
      onStatus(null);
      await refreshAi();
      onAfterAction?.();
    } finally {
      setBusy(false);
    }
  };

  const testIntegrations = async () => {
    setBusy(true);
    try {
      const res = await fetch("/api/ai/integrations/test", { method: "POST" });
      const data = await res.json().catch(() => ({}));
      if (res.ok) {
        setIntegrations(data);
        onStatus(
          `Integration Check — Gemini: ${data.ai?.status || "UNKNOWN"}, LambdaTest: ${
            data.lambdatest?.connected ? "CONNECTED" : "DISCONNECTED"
          }`
        );
      } else {
        onStatus(data.detail || "Integration test failed.");
      }
    } finally {
      setBusy(false);
    }
  };

  const cancelTask = async (taskId: string) => {
    setBusy(true);
    try {
      const res = await fetch(`/api/ai/tasks/${taskId}/cancel`, { method: "POST" });
      if (res.ok) {
        const data = await res.json();
        setActiveTask(data.task);
        await refreshAi();
      }
    } finally {
      setBusy(false);
    }
  };

  const resumeTask = async (taskId: string, confirm = true) => {
    setBusy(true);
    try {
      const res = await fetch(`/api/ai/tasks/${taskId}/resume`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ confirm, use_gemini: useGemini }),
      });
      if (res.ok) {
        const data = await res.json();
        setActiveTask(data.task);
        await refreshAi();
        onAfterAction?.();
      }
    } finally {
      setBusy(false);
    }
  };

  const clearMemory = async () => {
    setBusy(true);
    try {
      await fetch("/api/ai/memory", { method: "DELETE" });
      await refreshAi();
    } finally {
      setBusy(false);
    }
  };

  const controlBrowser = async (endpoint: "pause" | "resume" | "close") => {
    setBusy(true);
    try {
      const res = await fetch(`/api/ai/browser/${endpoint}`, { method: "POST" });
      if (res.ok) {
        await refreshAi();
      }
    } finally {
      setBusy(false);
    }
  };

  const verifyBrowserIp = async () => {
    setBusy(true);
    try {
      const res = await fetch("/api/ai/browser/proxy/verify-ip", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({}),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || "Browser exit IP check failed.");
      } else if (data.ok) {
        onStatus(`Verified active browser exit IP: ${data.verified_exit_ip} (${data.endpoint})`);
      } else {
        onStatus(data.error || "Exit IP check failed.");
      }
      await refreshAi();
      onAfterAction?.();
    } finally {
      setBusy(false);
    }
  };

  const reassignBrowserProxy = async () => {
    setBusy(true);
    try {
      const res = await fetch("/api/ai/browser/proxy/reassign", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ verify_exit_ip: true }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        onStatus(data.detail || "Controlled browser proxy reassignment failed.");
      } else {
        onStatus(
          `Switched browser proxy to ${data.proxy_endpoint || "proxy"}${
            data.verified_exit_ip ? ` (IP: ${data.verified_exit_ip})` : ""
          }`
        );
      }
      await refreshAi();
      onAfterAction?.();
    } finally {
      setBusy(false);
    }
  };

  const aiBadge = integrations?.ai;
  const ltBadge = integrations?.lambdatest;

  return (
    <div
      className="card"
      style={{
        display: "flex",
        flexDirection: "column",
        gap: 12,
        background: "linear-gradient(135deg, rgba(16,32,48,0.95), rgba(14,21,34,0.95))",
        border: "1px solid rgba(56,189,248,0.35)",
      }}
    >
      <div className="header">
        <div>
          <h3 style={{ margin: 0, fontSize: 15 }}>Central AI Brain · Natural-Language Controller (EN / HI)</h3>
          <div className="muted" style={{ fontSize: 12, marginTop: 2 }}>
            Controls QA Sessions, Autonomous Agent, Proxies, LambdaTest & QA Lab via Gemini Tool Calling
          </div>
        </div>
        <div className="row" style={{ flexWrap: "wrap" }}>
          <span
            className="pill"
            style={{
              background: aiBadge?.connected ? "#0a2e24" : aiBadge?.configured ? "#2e2105" : "#2f1518",
              color: aiBadge?.connected ? "#a7f3d0" : aiBadge?.configured ? "#fde68a" : "#fca5a5",
            }}
          >
            Gemini ({aiBadge?.model || "2.5-flash"}): {aiBadge?.connected ? "CONNECTED" : aiBadge?.status || "UNCHECKED"}
          </span>
          <span
            className="pill"
            style={{
              background: ltBadge?.connected ? "#0a2e24" : "#1e293b",
              color: ltBadge?.connected ? "#a7f3d0" : "#cbd5e1",
            }}
          >
            LambdaTest: {ltBadge?.connected ? "CONNECTED" : ltBadge?.configured ? "CONFIGURED" : "NOT SET"}
          </span>
          <button disabled={busy} onClick={testIntegrations}>
            Test AI & Integrations
          </button>
        </div>
      </div>

      {/* Command Input Row */}
      <div className="row" style={{ gap: 8, flexWrap: "wrap" }}>
        <input
          value={command}
          onChange={(e) => setCommand(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter" && !busy) sendCommand();
          }}
          placeholder="Command TabPulse AI in English or Hindi (e.g. 'Check all saved proxies', 'website kholo or scroll kro')..."
          style={{ flex: 1, minWidth: 260 }}
        />
        <label className="row muted" style={{ fontSize: 12 }}>
          <input
            type="checkbox"
            style={{ width: "auto" }}
            checked={useGemini}
            onChange={(e) => setUseGemini(e.target.checked)}
          />
          Use Gemini AI
        </label>
        <button className="primary" disabled={busy} onClick={() => sendCommand()}>
          {busy ? "Executing..." : "Run AI Command"}
        </button>
        {activeTask && ["PLANNING", "RUNNING", "PENDING"].includes(activeTask.status) && (
          <button className="danger" disabled={busy} onClick={() => cancelTask(activeTask.id)}>
            Cancel Task
          </button>
        )}
      </div>

      {/* Example Command Chips */}
      <div className="row" style={{ flexWrap: "wrap", gap: 6 }}>
        {EXAMPLE_COMMANDS.map((ex) => (
          <button
            key={ex}
            disabled={busy}
            onClick={() => setCommand(ex)}
            style={{ fontSize: 11, padding: "4px 8px", opacity: 0.9 }}
          >
            {ex}
          </button>
        ))}
      </div>

      {/* Confirmation Gate Banner */}
      {activeTask?.status === "AWAITING_CONFIRMATION" && activeTask.pending_confirmation && (
        <div
          className="notice"
          style={{
            background: "rgba(180,83,9,0.22)",
            borderColor: "#f59e0b",
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            gap: 10,
          }}
        >
          <div>
            <strong>Confirmation Required ({activeTask.pending_confirmation.tool_name}):</strong>{" "}
            {activeTask.pending_confirmation.reason}
          </div>
          <div className="row">
            <button className="danger" disabled={busy} onClick={() => resumeTask(activeTask.id, true)}>
              Confirm & Execute
            </button>
            <button disabled={busy} onClick={() => cancelTask(activeTask.id)}>
              Cancel
            </button>
          </div>
        </div>
      )}

      {/* Active Task Live Console */}
      {activeTask && (
        <div className="card" style={{ padding: 10, background: "rgba(10,15,24,0.75)" }}>
          <div className="header">
            <div className="mono" style={{ fontSize: 12 }}>
              <strong>{activeTask.id}</strong> · {activeTask.status} · {activeTask.progress_pct}% · mode={activeTask.planner_mode}
              {activeTask.current_tool ? ` · running=${activeTask.current_tool}` : ""}
            </div>
            <div className="row">
              {["FAILED", "PAUSED", "AWAITING_CONFIRMATION"].includes(activeTask.status) && (
                <button disabled={busy} onClick={() => resumeTask(activeTask.id, true)}>
                  Resume
                </button>
              )}
            </div>
          </div>
          <div style={{ marginTop: 6, fontSize: 12 }}>
            <strong>Command:</strong> {activeTask.command}
          </div>
          {activeTask.summary && (
            <pre className="mono" style={{ whiteSpace: "pre-wrap", fontSize: 11, marginTop: 6, color: "#cbd5e1" }}>
              {activeTask.summary}
            </pre>
          )}
          {activeTask.plan.length > 0 && (
            <div style={{ marginTop: 6, display: "flex", flexDirection: "column", gap: 4 }}>
              {activeTask.plan.map((s) => (
                <div key={s.step_index} className="mono" style={{ fontSize: 11 }}>
                  #{s.step_index} [{s.status}] <strong>{s.tool_name}</strong>
                  {s.error_message ? ` — ERR: ${s.error_message}` : s.result_summary ? ` — ${s.result_summary.slice(0, 120)}` : ""}
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Persistent Live Browser Session & Action Monitor */}
      <div className="card" style={{ padding: 10, background: "rgba(8,19,31,0.88)", borderColor: browserState?.alive ? "#22d3ee55" : undefined }}>
        <div className="header">
          <div className="row" style={{ gap: 8, flexWrap: "wrap" }}>
            <strong style={{ fontSize: 12 }}>Persistent Playwright Browser</strong>
            <span
              className="pill"
              style={{
                background: browserState?.paused ? "#2e2105" : browserState?.alive ? "#0a2e24" : "#1e293b",
                color: browserState?.paused ? "#fde68a" : browserState?.alive ? "#a7f3d0" : "#94a3b8",
              }}
            >
              {browserState?.paused ? "PAUSED" : browserState?.alive ? "ALIVE" : "CLOSED"}
            </span>
            <span
              className="pill"
              style={{
                background:
                  browserState?.proxy_connection_status === "CONNECTED"
                    ? "#0a2e24"
                    : browserState?.proxy_connection_status === "FAILED"
                    ? "#2f1518"
                    : browserState?.proxy_connection_status === "VALIDATING"
                    ? "#2e2105"
                    : "#1e293b",
                color:
                  browserState?.proxy_connection_status === "CONNECTED"
                    ? "#a7f3d0"
                    : browserState?.proxy_connection_status === "FAILED"
                    ? "#fca5a5"
                    : browserState?.proxy_connection_status === "VALIDATING"
                    ? "#fde68a"
                    : "#94a3b8",
              }}
            >
              Proxy: {browserState?.proxy_connection_status || "UNVERIFIED"}
              {browserState?.proxy_endpoint ? ` · ${browserState.proxy_endpoint}` : ""}
              {browserState?.verified_exit_ip ? ` · IP ${browserState.verified_exit_ip}` : ""}
            </span>
            {browserState?.current_url && (
              <span className="mono muted" style={{ fontSize: 11 }}>
                {browserState.current_url} {browserState.title ? `(${browserState.title})` : ""}
              </span>
            )}
          </div>
          <div className="row" style={{ gap: 6, flexWrap: "wrap" }}>
            {browserState?.last_screenshot_file && (
              <a
                href={`/api/lab/screenshots/${browserState.last_screenshot_file}`}
                target="_blank"
                rel="noreferrer"
                style={{ fontSize: 11, color: "#38bdf8", textDecoration: "none", padding: "4px 8px", border: "1px solid #38bdf844", borderRadius: 8 }}
              >
                Latest Screenshot
              </a>
            )}
            {browserState?.proxy_id && (
              <button disabled={busy} onClick={verifyBrowserIp} style={{ fontSize: 11, padding: "4px 8px" }}>
                Verify Exit IP
              </button>
            )}
            <button disabled={busy} onClick={reassignBrowserProxy} style={{ fontSize: 11, padding: "4px 8px" }}>
              Reassign Proxy
            </button>
            {browserState?.alive && !browserState?.paused && (
              <button disabled={busy} onClick={() => controlBrowser("pause")} style={{ fontSize: 11, padding: "4px 8px" }}>
                Pause Browser
              </button>
            )}
            {browserState?.alive && browserState?.paused && (
              <button disabled={busy} onClick={() => controlBrowser("resume")} style={{ fontSize: 11, padding: "4px 8px" }}>
                Resume Browser
              </button>
            )}
            {browserState?.alive && (
              <button className="danger" disabled={busy} onClick={() => controlBrowser("close")} style={{ fontSize: 11, padding: "4px 8px" }}>
                Close Browser
              </button>
            )}
          </div>
        </div>
        {browserState?.proxy_error && (
          <div className="mono" style={{ fontSize: 11, color: "#fca5a5", marginTop: 4 }}>
            Proxy Error: {browserState.proxy_error}
          </div>
        )}
        {browserFeed.length > 0 && (
          <div style={{ marginTop: 6, display: "flex", flexWrap: "wrap", gap: 6 }}>
            {browserFeed.slice(0, 6).map((b, i) => (
              <span
                key={`${b.timestamp}-${i}`}
                className="mono"
                style={{
                  fontSize: 10,
                  padding: "3px 7px",
                  borderRadius: 6,
                  background: b.status === "SUCCESS" ? "rgba(16,185,129,0.16)" : b.status === "FAILED" ? "rgba(239,68,68,0.18)" : "rgba(56,189,248,0.14)",
                  color: b.status === "SUCCESS" ? "#a7f3d0" : b.status === "FAILED" ? "#fca5a5" : "#bae6fd",
                }}
                title={b.detail}
              >
                {b.action}{b.detail ? `: ${b.detail.slice(0, 36)}` : ""}
              </span>
            ))}
          </div>
        )}
      </div>

      {/* History + Memory + Live Stream */}
      <div className="grid-2">
        <div className="card" style={{ padding: 10, maxHeight: 165, overflowY: "auto" }}>
          <strong style={{ fontSize: 12 }}>AI Task History ({tasks.length})</strong>
          {tasks.slice(0, 8).map((t) => (
            <div key={t.id} className="mono" style={{ fontSize: 11, marginTop: 4 }}>
              <strong>[{t.status}]</strong> {t.command.slice(0, 56)} ({t.progress_pct}%)
            </div>
          ))}
          {liveFeed.length > 0 && (
            <div style={{ marginTop: 6, borderTop: "1px solid rgba(255,255,255,0.08)", paddingTop: 4 }}>
              {liveFeed.slice(0, 5).map((l, i) => (
                <div key={i} className="muted mono" style={{ fontSize: 10 }}>{l}</div>
              ))}
            </div>
          )}
        </div>
        <div className="card" style={{ padding: 10, maxHeight: 165, overflowY: "auto" }}>
          <div className="header">
            <strong style={{ fontSize: 12 }}>Persistent AI Memory ({memories.length})</strong>
            <button disabled={busy || memories.length === 0} onClick={clearMemory} style={{ fontSize: 11, padding: "2px 8px" }}>
              Clear Memory
            </button>
          </div>
          {memories.length === 0 && <div className="muted" style={{ fontSize: 11, marginTop: 4 }}>No episodic memories saved yet.</div>}
          {memories.slice(0, 8).map((m) => (
            <div key={m.id} className="mono" style={{ fontSize: 11, marginTop: 4 }}>
              [{m.category}] {m.summary}
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
