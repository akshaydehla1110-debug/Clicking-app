import type { EditableQaAction, QaActionType } from "./types";

const ACTION_OPTIONS: Array<{ value: QaActionType; label: string }> = [
  { value: "SCROLL_DOWN", label: "Scroll Down (px)" },
  { value: "SCROLL_UP", label: "Scroll Up (px)" },
  { value: "CLICK", label: "Click Button / Link (Text or Selector)" },
  { value: "FILL_INPUT", label: "Fill Input Field" },
  { value: "WAIT", label: "Wait (seconds)" },
  { value: "WAIT_FOR_ELEMENT", label: "Wait For Element" },
  { value: "GO_BACK", label: "Go Back" },
  { value: "GO_FORWARD", label: "Go Forward" },
  { value: "RELOAD", label: "Reload Page" },
  { value: "OPEN_PAGE", label: "Open Sub-Page URL" },
  { value: "SCREENSHOT", label: "Capture Screenshot" },
];

export function ActionSequenceEditor({
  actions,
  onChange,
  actionScript,
  onScriptChange,
  disabled,
}: {
  actions: EditableQaAction[];
  onChange: (next: EditableQaAction[]) => void;
  actionScript: string;
  onScriptChange: (next: string) => void;
  disabled?: boolean;
}) {
  const addAction = (presetType: QaActionType = "SCROLL_DOWN") => {
    const newStep: EditableQaAction = {
      action_type: presetType,
      selector: presetType === "CLICK" ? "About" : presetType === "FILL_INPUT" ? "#search" : "",
      value: presetType === "FILL_INPUT" ? "test query" : "",
      amount: presetType === "WAIT" ? 2 : 500,
      note: "",
    };
    onChange([...actions, newStep]);
  };

  const updateStep = (index: number, patch: Partial<EditableQaAction>) => {
    onChange(actions.map((item, idx) => (idx === index ? { ...item, ...patch } : item)));
  };

  const moveStep = (index: number, delta: -1 | 1) => {
    const target = index + delta;
    if (target < 0 || target >= actions.length) return;
    const copy = [...actions];
    const [item] = copy.splice(index, 1);
    copy.splice(target, 0, item);
    onChange(copy);
  };

  const removeStep = (index: number) => {
    onChange(actions.filter((_, idx) => idx !== index));
  };

  return (
    <section className="card" style={{ display: "flex", flexDirection: "column", gap: 12 }}>
      <div className="header">
        <div>
          <h2 style={{ margin: 0, fontSize: 16 }}>
            Editable Auto-Scroll, Back &amp; Custom Button-Click Workflow
          </h2>
          <p className="muted" style={{ margin: "2px 0 0" }}>
            Edit exact scroll distances, specific buttons/selectors to press, form fills, waits, and back navigation. Ad selectors are blocked automatically.
          </p>
        </div>
        <div className="row">
          <button type="button" onClick={() => addAction("SCROLL_DOWN")} disabled={disabled}>
            + Scroll
          </button>
          <button type="button" onClick={() => addAction("CLICK")} disabled={disabled}>
            + Click Button
          </button>
          <button type="button" onClick={() => addAction("GO_BACK")} disabled={disabled}>
            + Back
          </button>
          <button type="button" onClick={() => addAction("WAIT")} disabled={disabled}>
            + Wait
          </button>
          {actions.length > 0 && (
            <button type="button" className="danger" onClick={() => onChange([])} disabled={disabled}>
              Clear Steps
            </button>
          )}
        </div>
      </div>

      {actions.length === 0 ? (
        <div className="muted" style={{ fontSize: 12 }}>
          No custom steps added — default dwell scroll runs unless you add ordered steps below or enter script commands.
        </div>
      ) : (
        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
          {actions.map((step, idx) => (
            <div
              key={`${step.action_type}-${idx}`}
              className="card"
              style={{ background: "#0a0f16", padding: 10, display: "flex", flexWrap: "wrap", gap: 8, alignItems: "center" }}
            >
              <span className="pill" style={{ minWidth: 34, textAlign: "center" }}>
                #{idx + 1}
              </span>
              <select
                value={step.action_type}
                disabled={disabled}
                style={{ width: 220 }}
                onChange={(e) => updateStep(idx, { action_type: e.target.value as QaActionType })}
              >
                {ACTION_OPTIONS.map((opt) => (
                  <option key={opt.value} value={opt.value}>
                    {opt.label}
                  </option>
                ))}
              </select>

              {(step.action_type === "CLICK" ||
                step.action_type === "FILL_INPUT" ||
                step.action_type === "WAIT_FOR_ELEMENT") && (
                <input
                  value={step.selector}
                  disabled={disabled}
                  style={{ flex: 1, minWidth: 180 }}
                  placeholder={
                    step.action_type === "CLICK"
                      ? 'Button text or CSS (e.g. "Submit", #nav-about)'
                      : "Selector / label / placeholder"
                  }
                  onChange={(e) => updateStep(idx, { selector: e.target.value })}
                />
              )}

              {(step.action_type === "FILL_INPUT" || step.action_type === "OPEN_PAGE") && (
                <input
                  value={step.value}
                  disabled={disabled}
                  style={{ flex: 1, minWidth: 160 }}
                  placeholder={step.action_type === "OPEN_PAGE" ? "https://example.com/about" : "Text to fill"}
                  onChange={(e) => updateStep(idx, { value: e.target.value })}
                />
              )}

              {(step.action_type === "SCROLL_DOWN" ||
                step.action_type === "SCROLL_UP" ||
                step.action_type === "WAIT") && (
                <input
                  type="number"
                  min={1}
                  max={step.action_type === "WAIT" ? 30 : 5000}
                  value={step.amount}
                  disabled={disabled}
                  style={{ width: 110 }}
                  onChange={(e) => updateStep(idx, { amount: Number(e.target.value) || 0 })}
                />
              )}

              <div className="row" style={{ marginLeft: "auto" }}>
                <button type="button" onClick={() => moveStep(idx, -1)} disabled={disabled || idx === 0}>
                  Up
                </button>
                <button type="button" onClick={() => moveStep(idx, 1)} disabled={disabled || idx === actions.length - 1}>
                  Down
                </button>
                <button type="button" className="danger" onClick={() => removeStep(idx)} disabled={disabled}>
                  Delete
                </button>
              </div>
            </div>
          ))}
        </div>
      )}

      <label className="muted">
        Editable Action Script Box (optional — appended after steps above, one command per line)
        <textarea
          rows={3}
          value={actionScript}
          disabled={disabled}
          onChange={(e) => onScriptChange(e.target.value)}
          placeholder={"scroll down 600\nclick \"Learn More\"\nwait 2\nback\nscreenshot"}
          style={{ fontFamily: "monospace", fontSize: 12 }}
        />
      </label>
    </section>
  );
}
