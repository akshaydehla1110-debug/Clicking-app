import json
import sqlite3
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any, Optional


class AgentMemoryStore:
    """Thread-safe SQLite store for Central AI Brain tasks, tool runs, memory, and preferences.

    Uses parameterized SQL queries exclusively and never persists API keys or credentials.
    """

    def __init__(self, db_path: str = "tabpulse_qa.db") -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA foreign_keys=ON;")
        return conn

    def _init_schema(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS ai_tasks (
                    id TEXT PRIMARY KEY,
                    command TEXT NOT NULL,
                    normalized_intent TEXT NOT NULL DEFAULT '',
                    planner_mode TEXT NOT NULL DEFAULT 'gemini',
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    current_step_index INTEGER NOT NULL DEFAULT 0,
                    total_steps INTEGER NOT NULL DEFAULT 0,
                    current_tool TEXT NOT NULL DEFAULT '',
                    progress_pct INTEGER NOT NULL DEFAULT 0,
                    plan_json TEXT NOT NULL DEFAULT '[]',
                    pending_confirmation_json TEXT,
                    summary TEXT NOT NULL DEFAULT '',
                    error_message TEXT,
                    error_category TEXT,
                    recovery_note TEXT,
                    report_json TEXT NOT NULL DEFAULT '{}',
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL,
                    completed_at TEXT
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS ai_tool_executions (
                    id TEXT PRIMARY KEY,
                    task_id TEXT NOT NULL,
                    step_index INTEGER NOT NULL,
                    tool_name TEXT NOT NULL,
                    args_json TEXT NOT NULL DEFAULT '{}',
                    status TEXT NOT NULL,
                    attempt INTEGER NOT NULL DEFAULT 1,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    result_json TEXT NOT NULL DEFAULT '{}',
                    error_message TEXT,
                    created_at TEXT NOT NULL,
                    FOREIGN KEY (task_id) REFERENCES ai_tasks(id) ON DELETE CASCADE
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS ai_memory_entries (
                    id TEXT PRIMARY KEY,
                    category TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    context_json TEXT NOT NULL DEFAULT '{}',
                    source_task_id TEXT,
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS ai_user_preferences (
                    pref_key TEXT PRIMARY KEY,
                    pref_value TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """
            )
            conn.execute("CREATE INDEX IF NOT EXISTS idx_ai_tasks_updated ON ai_tasks(updated_at DESC)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_ai_tools_task ON ai_tool_executions(task_id, step_index)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_ai_memory_created ON ai_memory_entries(created_at DESC)")

    def _now(self) -> str:
        return datetime.now().isoformat(timespec="seconds")

    def create_task(
        self,
        command: str,
        normalized_intent: str = "",
        planner_mode: str = "gemini",
        plan_steps: Optional[list[dict[str, Any]]] = None,
        task_id: Optional[str] = None,
    ) -> dict[str, Any]:
        tid = task_id or f"ai-{uuid.uuid4().hex[:10]}"
        now = self._now()
        steps = plan_steps or []
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO ai_tasks (
                    id, command, normalized_intent, planner_mode, status,
                    current_step_index, total_steps, current_tool, progress_pct,
                    plan_json, summary, report_json, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    tid,
                    command[:1000],
                    normalized_intent[:200],
                    planner_mode[:32],
                    "PENDING",
                    0,
                    len(steps),
                    "",
                    0,
                    json.dumps(steps),
                    "",
                    "{}",
                    now,
                    now,
                ),
            )
        return self.get_task(tid) or {"id": tid}

    def update_task(
        self,
        task_id: str,
        *,
        status: Optional[str] = None,
        normalized_intent: Optional[str] = None,
        planner_mode: Optional[str] = None,
        current_step_index: Optional[int] = None,
        total_steps: Optional[int] = None,
        current_tool: Optional[str] = None,
        progress_pct: Optional[int] = None,
        plan_steps: Optional[list[dict[str, Any]]] = None,
        pending_confirmation: Optional[dict[str, Any]] = None,
        clear_pending_confirmation: bool = False,
        summary: Optional[str] = None,
        error_message: Optional[str] = None,
        error_category: Optional[str] = None,
        recovery_note: Optional[str] = None,
        report: Optional[dict[str, Any]] = None,
        completed_at: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        updates: list[str] = ["updated_at = ?"]
        params: list[Any] = [self._now()]

        if status is not None:
            updates.append("status = ?")
            params.append(status[:32])
        if normalized_intent is not None:
            updates.append("normalized_intent = ?")
            params.append(normalized_intent[:200])
        if planner_mode is not None:
            updates.append("planner_mode = ?")
            params.append(planner_mode[:32])
        if current_step_index is not None:
            updates.append("current_step_index = ?")
            params.append(max(0, int(current_step_index)))
        if total_steps is not None:
            updates.append("total_steps = ?")
            params.append(max(0, int(total_steps)))
        if current_tool is not None:
            updates.append("current_tool = ?")
            params.append(current_tool[:80])
        if progress_pct is not None:
            updates.append("progress_pct = ?")
            params.append(max(0, min(100, int(progress_pct))))
        if plan_steps is not None:
            updates.append("plan_json = ?")
            params.append(json.dumps(plan_steps))
        if clear_pending_confirmation:
            updates.append("pending_confirmation_json = NULL")
        elif pending_confirmation is not None:
            updates.append("pending_confirmation_json = ?")
            params.append(json.dumps(pending_confirmation))
        if summary is not None:
            updates.append("summary = ?")
            params.append(summary[:2000])
        if error_message is not None:
            updates.append("error_message = ?")
            params.append(error_message[:600])
        if error_category is not None:
            updates.append("error_category = ?")
            params.append(error_category[:48])
        if recovery_note is not None:
            updates.append("recovery_note = ?")
            params.append(recovery_note[:600])
        if report is not None:
            updates.append("report_json = ?")
            params.append(json.dumps(report))
        if completed_at is not None:
            updates.append("completed_at = ?")
            params.append(completed_at)

        params.append(task_id)
        with self._connect() as conn:
            conn.execute(f"UPDATE ai_tasks SET {', '.join(updates)} WHERE id = ?", params)
        return self.get_task(task_id)

    def _row_to_task(self, row: sqlite3.Row) -> dict[str, Any]:
        def _loads(raw: Optional[str], fallback: Any) -> Any:
            if not raw:
                return fallback
            try:
                return json.loads(raw)
            except Exception:
                return fallback

        return {
            "id": row["id"],
            "command": row["command"],
            "normalized_intent": row["normalized_intent"],
            "planner_mode": row["planner_mode"],
            "status": row["status"],
            "current_step_index": int(row["current_step_index"] or 0),
            "total_steps": int(row["total_steps"] or 0),
            "current_tool": row["current_tool"] or "",
            "progress_pct": int(row["progress_pct"] or 0),
            "plan": _loads(row["plan_json"], []),
            "pending_confirmation": _loads(row["pending_confirmation_json"], None),
            "summary": row["summary"] or "",
            "error_message": row["error_message"],
            "error_category": row["error_category"],
            "recovery_note": row["recovery_note"],
            "report": _loads(row["report_json"], {}),
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
            "completed_at": row["completed_at"],
        }

    def get_task(self, task_id: str) -> Optional[dict[str, Any]]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM ai_tasks WHERE id = ?", (task_id,)).fetchone()
            return self._row_to_task(row) if row else None

    def list_tasks(self, limit: int = 40, status: Optional[str] = None) -> list[dict[str, Any]]:
        limit = max(1, min(200, limit))
        with self._connect() as conn:
            if status:
                rows = conn.execute(
                    "SELECT * FROM ai_tasks WHERE status = ? ORDER BY created_at DESC LIMIT ?",
                    (status.upper(), limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM ai_tasks ORDER BY created_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [self._row_to_task(r) for r in rows]

    def record_tool_execution(
        self,
        task_id: str,
        step_index: int,
        tool_name: str,
        args: dict[str, Any],
        status: str,
        attempt: int = 1,
        duration_ms: int = 0,
        result: Optional[dict[str, Any]] = None,
        error_message: Optional[str] = None,
    ) -> dict[str, Any]:
        eid = f"exec-{uuid.uuid4().hex[:10]}"
        now = self._now()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO ai_tool_executions (
                    id, task_id, step_index, tool_name, args_json, status,
                    attempt, duration_ms, result_json, error_message, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    eid,
                    task_id,
                    int(step_index),
                    tool_name[:80],
                    json.dumps(args or {}),
                    status[:32],
                    int(attempt),
                    int(duration_ms),
                    json.dumps(result or {}),
                    error_message[:500] if error_message else None,
                    now,
                ),
            )
        return {
            "id": eid,
            "task_id": task_id,
            "step_index": step_index,
            "tool_name": tool_name,
            "status": status,
            "attempt": attempt,
            "duration_ms": duration_ms,
            "error_message": error_message,
            "created_at": now,
        }

    def list_tool_executions(
        self,
        task_id: Optional[str] = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        limit = max(1, min(300, limit))
        with self._connect() as conn:
            if task_id:
                rows = conn.execute(
                    "SELECT * FROM ai_tool_executions WHERE task_id = ? ORDER BY created_at ASC LIMIT ?",
                    (task_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM ai_tool_executions ORDER BY created_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
        out: list[dict[str, Any]] = []
        for r in rows:
            try:
                args = json.loads(r["args_json"] or "{}")
            except Exception:
                args = {}
            try:
                res = json.loads(r["result_json"] or "{}")
            except Exception:
                res = {}
            out.append(
                {
                    "id": r["id"],
                    "task_id": r["task_id"],
                    "step_index": int(r["step_index"]),
                    "tool_name": r["tool_name"],
                    "args": args,
                    "status": r["status"],
                    "attempt": int(r["attempt"]),
                    "duration_ms": int(r["duration_ms"]),
                    "result": res,
                    "error_message": r["error_message"],
                    "created_at": r["created_at"],
                }
            )
        return out

    def add_memory(
        self,
        category: str,
        summary: str,
        context: Optional[dict[str, Any]] = None,
        source_task_id: Optional[str] = None,
    ) -> dict[str, Any]:
        mid = f"mem-{uuid.uuid4().hex[:10]}"
        now = self._now()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO ai_memory_entries (id, category, summary, context_json, source_task_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (
                    mid,
                    category[:48],
                    summary[:600],
                    json.dumps(context or {}),
                    source_task_id,
                    now,
                ),
            )
        return {
            "id": mid,
            "category": category,
            "summary": summary,
            "context": context or {},
            "source_task_id": source_task_id,
            "created_at": now,
        }

    def list_memories(self, limit: int = 30, category: Optional[str] = None) -> list[dict[str, Any]]:
        limit = max(1, min(200, limit))
        with self._connect() as conn:
            if category:
                rows = conn.execute(
                    "SELECT * FROM ai_memory_entries WHERE category = ? ORDER BY created_at DESC LIMIT ?",
                    (category, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM ai_memory_entries ORDER BY created_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
        out: list[dict[str, Any]] = []
        for r in rows:
            try:
                ctx = json.loads(r["context_json"] or "{}")
            except Exception:
                ctx = {}
            out.append(
                {
                    "id": r["id"],
                    "category": r["category"],
                    "summary": r["summary"],
                    "context": ctx,
                    "source_task_id": r["source_task_id"],
                    "created_at": r["created_at"],
                }
            )
        return out

    def set_preference(self, key: str, value: str) -> None:
        now = self._now()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO ai_user_preferences (pref_key, pref_value, updated_at)
                VALUES (?, ?, ?)
                ON CONFLICT(pref_key) DO UPDATE SET pref_value = excluded.pref_value, updated_at = excluded.updated_at
                """,
                (key[:80], value[:500], now),
            )

    def get_preferences(self) -> dict[str, str]:
        with self._connect() as conn:
            rows = conn.execute("SELECT pref_key, pref_value FROM ai_user_preferences").fetchall()
        return {r["pref_key"]: r["pref_value"] for r in rows}

    def clear_memories(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM ai_memory_entries")

    def clear_tasks(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM ai_tool_executions")
            conn.execute("DELETE FROM ai_tasks")
