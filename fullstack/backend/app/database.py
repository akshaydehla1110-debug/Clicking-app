import json
import math
import sqlite3
import uuid
from datetime import datetime
from pathlib import Path
from typing import Optional

from .models import (
    PrivacyDiagnosticReport,
    ProxyConnectionStatus,
    ProxyEntry,
    ProxyHealthLog,
    ProxyStatus,
    QaCredentialView,
    SessionProxyRecord,
)

# Strict allowlist mapping for ORDER BY clauses — never interpolate user strings into SQL
SORT_CLAUSES = {
    "status": """
        CASE status
            WHEN 'WORKING' THEN 0
            WHEN 'UNTESTED' THEN 1
            WHEN 'CHECKING' THEN 2
            ELSE 3
        END ASC,
        COALESCE(latency_ms, 999999) ASC,
        created_at DESC
    """,
    "latency_asc": "COALESCE(latency_ms, 999999) ASC, success_count DESC, created_at DESC",
    "latency_desc": "COALESCE(latency_ms, -1) DESC, created_at DESC",
    "success_rate": """
        CASE WHEN (success_count + failure_count) > 0
             THEN CAST(success_count AS REAL) / (success_count + failure_count)
             ELSE -1.0 END DESC,
        COALESCE(latency_ms, 999999) ASC
    """,
    "country": "country ASC, COALESCE(latency_ms, 999999) ASC",
    "recent": "created_at DESC",
    "protocol": "protocol ASC, host ASC, port ASC",
}


class ProxyDatabase:
    """Thread-safe local SQLite storage for authorized QA proxies & health logs.

    Uses parameterized SQL queries exclusively and never persists plaintext
    proxy passwords inside this database.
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
                CREATE TABLE IF NOT EXISTS proxies (
                    id TEXT PRIMARY KEY,
                    label TEXT NOT NULL DEFAULT '',
                    endpoint TEXT NOT NULL,
                    host TEXT NOT NULL,
                    port INTEGER NOT NULL,
                    protocol TEXT NOT NULL,
                    country TEXT NOT NULL DEFAULT 'UNKNOWN',
                    anonymity TEXT NOT NULL DEFAULT '',
                    has_auth INTEGER NOT NULL DEFAULT 0,
                    source TEXT NOT NULL DEFAULT 'Manual',
                    status TEXT NOT NULL DEFAULT 'UNTESTED',
                    latency_ms INTEGER,
                    avg_latency_ms INTEGER,
                    success_count INTEGER NOT NULL DEFAULT 0,
                    failure_count INTEGER NOT NULL DEFAULT 0,
                    last_checked_at TEXT,
                    error_detail TEXT,
                    created_at TEXT NOT NULL,
                    last_used_at TEXT,
                    UNIQUE(protocol, host, port)
                )
                """
            )
            # Lightweight forward-compatible column migrations for existing DB files
            existing_cols = {
                r["name"] for r in conn.execute("PRAGMA table_info(proxies)").fetchall()
            }
            migrations = [
                ("country", "ALTER TABLE proxies ADD COLUMN country TEXT NOT NULL DEFAULT 'UNKNOWN'"),
                ("anonymity", "ALTER TABLE proxies ADD COLUMN anonymity TEXT NOT NULL DEFAULT ''"),
                ("avg_latency_ms", "ALTER TABLE proxies ADD COLUMN avg_latency_ms INTEGER"),
                ("success_count", "ALTER TABLE proxies ADD COLUMN success_count INTEGER NOT NULL DEFAULT 0"),
                ("failure_count", "ALTER TABLE proxies ADD COLUMN failure_count INTEGER NOT NULL DEFAULT 0"),
                ("protocol_ok", "ALTER TABLE proxies ADD COLUMN protocol_ok INTEGER"),
                ("auth_required", "ALTER TABLE proxies ADD COLUMN auth_required INTEGER NOT NULL DEFAULT 0"),
                ("lt_compat_status", "ALTER TABLE proxies ADD COLUMN lt_compat_status TEXT NOT NULL DEFAULT 'UNTESTED'"),
                ("lt_compat_note", "ALTER TABLE proxies ADD COLUMN lt_compat_note TEXT"),
                ("lt_checked_at", "ALTER TABLE proxies ADD COLUMN lt_checked_at TEXT"),
                ("cred_encrypted", "ALTER TABLE proxies ADD COLUMN cred_encrypted TEXT NOT NULL DEFAULT ''"),
                ("connection_status", "ALTER TABLE proxies ADD COLUMN connection_status TEXT NOT NULL DEFAULT 'UNVERIFIED'"),
                ("verified_exit_ip", "ALTER TABLE proxies ADD COLUMN verified_exit_ip TEXT"),
                ("last_ip_checked_at", "ALTER TABLE proxies ADD COLUMN last_ip_checked_at TEXT"),
            ]
            for col_name, ddl in migrations:
                if col_name not in existing_cols:
                    conn.execute(ddl)

            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS proxy_health_logs (
                    id TEXT PRIMARY KEY,
                    proxy_id TEXT NOT NULL,
                    endpoint TEXT NOT NULL,
                    status TEXT NOT NULL,
                    latency_ms INTEGER,
                    error_detail TEXT,
                    check_mode TEXT NOT NULL DEFAULT 'TCP',
                    checked_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS qa_session_proxy_records (
                    id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL,
                    source TEXT NOT NULL DEFAULT 'playwright_browser',
                    target_url TEXT NOT NULL DEFAULT '',
                    proxy_id TEXT,
                    proxy_endpoint TEXT NOT NULL,
                    connection_status TEXT NOT NULL DEFAULT 'UNVERIFIED',
                    verified_exit_ip TEXT,
                    reassigned_from_proxy_id TEXT,
                    error_detail TEXT,
                    started_at TEXT NOT NULL,
                    ended_at TEXT
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS qa_credential_vault (
                    id TEXT PRIMARY KEY,
                    label TEXT NOT NULL,
                    origin_url TEXT NOT NULL,
                    username_selector TEXT NOT NULL DEFAULT '',
                    password_selector TEXT NOT NULL DEFAULT '',
                    cred_encrypted TEXT NOT NULL,
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS qa_privacy_diagnostics (
                    id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL,
                    isolation_id TEXT NOT NULL,
                    target_url TEXT NOT NULL,
                    device_profile TEXT NOT NULL,
                    geolocation_label TEXT NOT NULL,
                    proxy_endpoint TEXT NOT NULL,
                    verified_exit_ip TEXT,
                    cookies_isolated INTEGER NOT NULL DEFAULT 1,
                    cookies_detected INTEGER NOT NULL DEFAULT 0,
                    cookies_cleared INTEGER NOT NULL DEFAULT 1,
                    permissions_json TEXT NOT NULL DEFAULT '[]',
                    permission_states_json TEXT NOT NULL DEFAULT '{}',
                    webrtc_status TEXT NOT NULL DEFAULT 'UNKNOWN',
                    dns_privacy_status TEXT NOT NULL DEFAULT 'UNKNOWN',
                    responsive_overflow INTEGER NOT NULL DEFAULT 0,
                    ivt_guard_status TEXT NOT NULL DEFAULT 'COMPLIANT',
                    ivt_protected_count INTEGER NOT NULL DEFAULT 34,
                    cleanup_verified INTEGER NOT NULL DEFAULT 1,
                    notes TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute("CREATE INDEX IF NOT EXISTS idx_proxies_status ON proxies(status)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_proxies_country ON proxies(country)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_proxies_protocol ON proxies(protocol)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_health_checked ON proxy_health_logs(checked_at DESC)")
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_qa_session_proxy_started ON qa_session_proxy_records(started_at DESC)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_qa_privacy_diag_created ON qa_privacy_diagnostics(created_at DESC)"
            )

    def _row_to_entry(self, row: sqlite3.Row) -> ProxyEntry:
        keys = set(row.keys())
        succ = int(row["success_count"] or 0)
        fail = int(row["failure_count"] or 0)
        total = succ + fail
        rate = round((succ / total) * 100.0, 1) if total > 0 else 0.0
        raw_conn_status = (row["connection_status"] if "connection_status" in keys else None) or "UNVERIFIED"
        try:
            conn_status = ProxyConnectionStatus(raw_conn_status)
        except ValueError:
            conn_status = ProxyConnectionStatus.UNVERIFIED
        return ProxyEntry(
            id=row["id"],
            label=row["label"],
            endpoint=row["endpoint"],
            host=row["host"],
            port=row["port"],
            protocol=row["protocol"],
            country=row["country"] or "UNKNOWN",
            anonymity=row["anonymity"] or "",
            has_auth=bool(row["has_auth"]),
            source=row["source"],
            status=ProxyStatus(row["status"]),
            connection_status=conn_status,
            verified_exit_ip=row["verified_exit_ip"] if "verified_exit_ip" in keys else None,
            last_ip_checked_at=row["last_ip_checked_at"] if "last_ip_checked_at" in keys else None,
            latency_ms=row["latency_ms"],
            avg_latency_ms=row["avg_latency_ms"],
            success_count=succ,
            failure_count=fail,
            success_rate=rate,
            last_checked_at=row["last_checked_at"],
            error_detail=row["error_detail"],
            created_at=row["created_at"],
            last_used_at=row["last_used_at"],
            protocol_ok=None if row["protocol_ok"] is None else bool(row["protocol_ok"]),
            auth_required=bool(row["auth_required"]),
            lt_compat_status=row["lt_compat_status"] or "UNTESTED",
            lt_compat_note=row["lt_compat_note"],
            lt_checked_at=row["lt_checked_at"],
        )

    def _row_to_health_log(self, row: sqlite3.Row) -> ProxyHealthLog:
        return ProxyHealthLog(
            id=row["id"],
            proxy_id=row["proxy_id"],
            endpoint=row["endpoint"],
            status=ProxyStatus(row["status"]),
            latency_ms=row["latency_ms"],
            error_detail=row["error_detail"],
            check_mode=row["check_mode"],
            checked_at=row["checked_at"],
        )

    def _row_to_session_proxy_record(self, row: sqlite3.Row) -> SessionProxyRecord:
        return SessionProxyRecord(
            id=row["id"],
            session_id=row["session_id"],
            source=row["source"],
            target_url=row["target_url"],
            proxy_id=row["proxy_id"],
            proxy_endpoint=row["proxy_endpoint"],
            connection_status=row["connection_status"],
            verified_exit_ip=row["verified_exit_ip"],
            reassigned_from_proxy_id=row["reassigned_from_proxy_id"],
            error_detail=row["error_detail"],
            started_at=row["started_at"],
            ended_at=row["ended_at"],
        )

    def list_all(self) -> list[ProxyEntry]:
        with self._connect() as conn:
            rows = conn.execute(
                f"SELECT * FROM proxies ORDER BY {SORT_CLAUSES['status']}"
            ).fetchall()
            return [self._row_to_entry(r) for r in rows]

    def query_page(
        self,
        search: str = "",
        protocol: Optional[str] = None,
        country: Optional[str] = None,
        status: Optional[str] = None,
        sort_by: str = "status",
        page: int = 1,
        page_size: int = 20,
    ) -> dict:
        page = max(1, page)
        page_size = max(1, min(100, page_size))

        where_parts: list[str] = []
        params: list = []

        if search and search.strip():
            like = f"%{search.strip().lower()}%"
            where_parts.append(
                "(LOWER(host) LIKE ? OR LOWER(label) LIKE ? OR LOWER(country) LIKE ? OR LOWER(source) LIKE ? OR LOWER(protocol) LIKE ?)"
            )
            params.extend([like, like, like, like, like])

        if protocol and protocol.strip().upper() != "ALL":
            where_parts.append("LOWER(protocol) = ?")
            params.append(protocol.strip().lower())

        if country and country.strip().upper() != "ALL":
            where_parts.append("UPPER(country) = ?")
            params.append(country.strip().upper())

        if status and status.strip().upper() != "ALL":
            where_parts.append("UPPER(status) = ?")
            params.append(status.strip().upper())

        where_sql = f"WHERE {' AND '.join(where_parts)}" if where_parts else ""
        order_sql = SORT_CLAUSES.get(sort_by, SORT_CLAUSES["status"])
        offset = (page - 1) * page_size

        with self._connect() as conn:
            total = int(
                conn.execute(f"SELECT COUNT(*) FROM proxies {where_sql}", params).fetchone()[0]
            )
            rows = conn.execute(
                f"SELECT * FROM proxies {where_sql} ORDER BY {order_sql} LIMIT ? OFFSET ?",
                [*params, page_size, offset],
            ).fetchall()

            count_rows = conn.execute(
                "SELECT status, COUNT(*) AS cnt FROM proxies GROUP BY status"
            ).fetchall()
            counts = {"WORKING": 0, "FAILED": 0, "UNTESTED": 0, "CHECKING": 0, "TOTAL": 0}
            for r in count_rows:
                counts[r["status"]] = int(r["cnt"])
                counts["TOTAL"] += int(r["cnt"])

            avg_row = conn.execute(
                "SELECT AVG(latency_ms) FROM proxies WHERE status = 'WORKING' AND latency_ms IS NOT NULL"
            ).fetchone()
            overall_avg_latency = int(round(avg_row[0])) if avg_row and avg_row[0] is not None else None

            lt_compat_row = conn.execute(
                "SELECT COUNT(*) FROM proxies WHERE lt_compat_status = 'COMPATIBLE'"
            ).fetchone()
            lt_compatible_count = int(lt_compat_row[0]) if lt_compat_row else 0

            countries = [
                r["country"]
                for r in conn.execute(
                    "SELECT DISTINCT country FROM proxies WHERE country IS NOT NULL AND country != '' ORDER BY country ASC"
                ).fetchall()
            ]
            protocols = [
                r["protocol"]
                for r in conn.execute(
                    "SELECT DISTINCT protocol FROM proxies ORDER BY protocol ASC"
                ).fetchall()
            ]

        total_pages = max(1, math.ceil(total / page_size))
        return {
            "proxies": [self._row_to_entry(r) for r in rows],
            "total": total,
            "page": min(page, total_pages),
            "page_size": page_size,
            "total_pages": total_pages,
            "counts": counts,
            "avg_latency_ms": overall_avg_latency,
            "lt_compatible_count": lt_compatible_count,
            "countries": countries,
            "protocols": protocols,
        }

    def get(self, proxy_id: str) -> Optional[ProxyEntry]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            return self._row_to_entry(row) if row else None

    def insert_ignore(self, entry: ProxyEntry, cred_encrypted: str = "") -> bool:
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT OR IGNORE INTO proxies (
                    id, label, endpoint, host, port, protocol, country, anonymity,
                    has_auth, cred_encrypted, source, status, connection_status,
                    verified_exit_ip, last_ip_checked_at, latency_ms, avg_latency_ms,
                    success_count, failure_count, last_checked_at, error_detail,
                    created_at, last_used_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    entry.id,
                    entry.label,
                    entry.endpoint,
                    entry.host.lower(),
                    entry.port,
                    entry.protocol.lower(),
                    (entry.country or "UNKNOWN").upper()[:16],
                    entry.anonymity[:32],
                    1 if (entry.has_auth or bool(cred_encrypted)) else 0,
                    cred_encrypted,
                    entry.source[:60],
                    entry.status.value,
                    entry.connection_status.value,
                    entry.verified_exit_ip,
                    entry.last_ip_checked_at,
                    entry.latency_ms,
                    entry.avg_latency_ms,
                    entry.success_count,
                    entry.failure_count,
                    entry.last_checked_at,
                    entry.error_detail,
                    entry.created_at,
                    entry.last_used_at,
                ),
            )
            return cur.rowcount > 0

    def upsert_credentials(
        self, protocol: str, host: str, port: int, cred_encrypted: str, label: str = "", country: str = ""
    ) -> Optional[ProxyEntry]:
        with self._connect() as conn:
            if cred_encrypted:
                conn.execute(
                    """
                    UPDATE proxies
                    SET cred_encrypted = ?, has_auth = 1,
                        label = CASE WHEN ? != '' THEN ? ELSE label END,
                        country = CASE WHEN ? != '' AND ? != 'UNKNOWN' THEN ? ELSE country END
                    WHERE protocol = ? AND host = ? AND port = ?
                    """,
                    (
                        cred_encrypted,
                        label.strip()[:80],
                        label.strip()[:80],
                        country.strip().upper()[:16],
                        country.strip().upper()[:16],
                        country.strip().upper()[:16],
                        protocol.lower(),
                        host.lower(),
                        port,
                    ),
                )
            row = conn.execute(
                "SELECT * FROM proxies WHERE protocol = ? AND host = ? AND port = ?",
                (protocol.lower(), host.lower(), port),
            ).fetchone()
            return self._row_to_entry(row) if row else None

    def get_encrypted_credentials(self, proxy_id: str) -> str:
        """Server-side internal helper. Never serialize or log return value."""
        with self._connect() as conn:
            row = conn.execute("SELECT cred_encrypted FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            return str(row["cred_encrypted"] or "") if row else ""

    def mark_checking(self, proxy_id: str) -> None:
        with self._connect() as conn:
            conn.execute(
                "UPDATE proxies SET status = ?, connection_status = ?, error_detail = NULL WHERE id = ?",
                (ProxyStatus.CHECKING.value, ProxyConnectionStatus.VALIDATING.value, proxy_id),
            )

    def record_check_result(
        self,
        proxy_id: str,
        status: ProxyStatus,
        latency_ms: Optional[int],
        last_checked_at: str,
        error_detail: Optional[str],
        check_mode: str = "TCP",
        protocol_ok: Optional[bool] = None,
        auth_required: Optional[bool] = None,
    ) -> Optional[ProxyEntry]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            if not row:
                return None

            succ = int(row["success_count"] or 0)
            fail = int(row["failure_count"] or 0)
            prev_avg = row["avg_latency_ms"]

            if status == ProxyStatus.WORKING:
                succ += 1
                conn_status = ProxyConnectionStatus.CONNECTED.value
                if latency_ms is not None:
                    if prev_avg is None or succ <= 1:
                        new_avg = latency_ms
                    else:
                        new_avg = int(round(((prev_avg * (succ - 1)) + latency_ms) / succ))
                else:
                    new_avg = prev_avg
            elif status == ProxyStatus.FAILED:
                fail += 1
                new_avg = prev_avg
                conn_status = ProxyConnectionStatus.FAILED.value
            else:
                new_avg = prev_avg
                conn_status = ProxyConnectionStatus.UNVERIFIED.value

            new_proto_ok = row["protocol_ok"] if protocol_ok is None else (1 if protocol_ok else 0)
            new_auth_req = row["auth_required"] if auth_required is None else (1 if auth_required else 0)

            conn.execute(
                """
                UPDATE proxies
                SET status = ?, connection_status = ?, latency_ms = ?, avg_latency_ms = ?,
                    success_count = ?, failure_count = ?,
                    last_checked_at = ?, error_detail = ?,
                    protocol_ok = ?, auth_required = ?
                WHERE id = ?
                """,
                (
                    status.value,
                    conn_status,
                    latency_ms,
                    new_avg,
                    succ,
                    fail,
                    last_checked_at,
                    error_detail,
                    new_proto_ok,
                    new_auth_req,
                    proxy_id,
                ),
            )
            conn.execute(
                """
                INSERT INTO proxy_health_logs (
                    id, proxy_id, endpoint, status, latency_ms, error_detail, check_mode, checked_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    str(uuid.uuid4()),
                    proxy_id,
                    row["endpoint"],
                    status.value,
                    latency_ms,
                    error_detail,
                    check_mode,
                    datetime.now().isoformat(timespec="seconds"),
                ),
            )
            updated = conn.execute("SELECT * FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            return self._row_to_entry(updated) if updated else None

    def record_exit_ip(
        self,
        proxy_id: str,
        exit_ip: Optional[str],
        checked_at: str,
        error_detail: Optional[str] = None,
        connected: bool = True,
    ) -> Optional[ProxyEntry]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            if not row:
                return None
            if connected and exit_ip:
                conn.execute(
                    """
                    UPDATE proxies
                    SET verified_exit_ip = ?, last_ip_checked_at = ?,
                        connection_status = ?, status = ?, error_detail = NULL
                    WHERE id = ?
                    """,
                    (
                        exit_ip[:64],
                        checked_at,
                        ProxyConnectionStatus.CONNECTED.value,
                        ProxyStatus.WORKING.value,
                        proxy_id,
                    ),
                )
            else:
                fail = int(row["failure_count"] or 0) + 1
                conn.execute(
                    """
                    UPDATE proxies
                    SET last_ip_checked_at = ?, connection_status = ?, status = ?,
                        failure_count = ?, error_detail = ?
                    WHERE id = ?
                    """,
                    (
                        checked_at,
                        ProxyConnectionStatus.FAILED.value,
                        ProxyStatus.FAILED.value,
                        fail,
                        (error_detail or "Exit IP verification failed.")[:140],
                        proxy_id,
                    ),
                )
                conn.execute(
                    """
                    INSERT INTO proxy_health_logs (
                        id, proxy_id, endpoint, status, latency_ms, error_detail, check_mode, checked_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        str(uuid.uuid4()),
                        proxy_id,
                        row["endpoint"],
                        ProxyStatus.FAILED.value,
                        None,
                        (error_detail or "Exit IP verification failed.")[:140],
                        "EXIT_IP",
                        datetime.now().isoformat(timespec="seconds"),
                    ),
                )
            updated = conn.execute("SELECT * FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            return self._row_to_entry(updated) if updated else None

    def upsert_session_proxy_record(self, record: SessionProxyRecord) -> SessionProxyRecord:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO qa_session_proxy_records (
                    id, session_id, source, target_url, proxy_id, proxy_endpoint,
                    connection_status, verified_exit_ip, reassigned_from_proxy_id,
                    error_detail, started_at, ended_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    target_url = excluded.target_url,
                    proxy_id = excluded.proxy_id,
                    proxy_endpoint = excluded.proxy_endpoint,
                    connection_status = excluded.connection_status,
                    verified_exit_ip = COALESCE(excluded.verified_exit_ip, qa_session_proxy_records.verified_exit_ip),
                    reassigned_from_proxy_id = COALESCE(excluded.reassigned_from_proxy_id, qa_session_proxy_records.reassigned_from_proxy_id),
                    error_detail = excluded.error_detail,
                    ended_at = COALESCE(excluded.ended_at, qa_session_proxy_records.ended_at)
                """,
                (
                    record.id,
                    record.session_id,
                    record.source[:40],
                    record.target_url[:400],
                    record.proxy_id,
                    record.proxy_endpoint[:160],
                    record.connection_status[:24],
                    record.verified_exit_ip,
                    record.reassigned_from_proxy_id,
                    (record.error_detail[:240] if record.error_detail else None),
                    record.started_at,
                    record.ended_at,
                ),
            )
            row = conn.execute("SELECT * FROM qa_session_proxy_records WHERE id = ?", (record.id,)).fetchone()
            return self._row_to_session_proxy_record(row) if row else record

    def list_session_proxy_records(
        self, limit: int = 50, session_id: Optional[str] = None
    ) -> list[SessionProxyRecord]:
        limit = max(1, min(300, limit))
        with self._connect() as conn:
            if session_id:
                rows = conn.execute(
                    "SELECT * FROM qa_session_proxy_records WHERE session_id = ? ORDER BY started_at DESC LIMIT ?",
                    (session_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM qa_session_proxy_records ORDER BY started_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [self._row_to_session_proxy_record(r) for r in rows]

    def clear_session_proxy_records(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM qa_session_proxy_records")

    def record_lt_compatibility(
        self,
        proxy_id: str,
        lt_compat_status: str,
        note: str,
        checked_at: str,
    ) -> Optional[ProxyEntry]:
        with self._connect() as conn:
            conn.execute(
                """
                UPDATE proxies
                SET lt_compat_status = ?, lt_compat_note = ?, lt_checked_at = ?
                WHERE id = ?
                """,
                (lt_compat_status[:24], note[:200], checked_at, proxy_id),
            )
            updated = conn.execute("SELECT * FROM proxies WHERE id = ?", (proxy_id,)).fetchone()
            return self._row_to_entry(updated) if updated else None

    def list_health_logs(self, limit: int = 100, failures_only: bool = False) -> list[ProxyHealthLog]:
        limit = max(1, min(500, limit))
        with self._connect() as conn:
            if failures_only:
                rows = conn.execute(
                    "SELECT * FROM proxy_health_logs WHERE status = 'FAILED' ORDER BY checked_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM proxy_health_logs ORDER BY checked_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [self._row_to_health_log(r) for r in rows]

    def clear_health_logs(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM proxy_health_logs")

    def mark_used(self, proxy_id: str, timestamp: str) -> None:
        with self._connect() as conn:
            conn.execute(
                "UPDATE proxies SET last_used_at = ? WHERE id = ?",
                (timestamp, proxy_id),
            )

    def delete(self, proxy_id: str) -> bool:
        with self._connect() as conn:
            conn.execute("DELETE FROM proxy_health_logs WHERE proxy_id = ?", (proxy_id,))
            cur = conn.execute("DELETE FROM proxies WHERE id = ?", (proxy_id,))
            return cur.rowcount > 0

    def clear(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM proxy_health_logs")
            conn.execute("DELETE FROM proxies")

    # ---- Encrypted QA Login Credential Vault & Privacy Diagnostics ----

    def save_qa_credential(
        self,
        *,
        cred_id: str,
        label: str,
        origin_url: str,
        username_selector: str,
        password_selector: str,
        cred_encrypted: str,
        created_at: str,
    ) -> QaCredentialView:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO qa_credential_vault (
                    id, label, origin_url, username_selector, password_selector, cred_encrypted, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    cred_id,
                    label[:80],
                    origin_url[:300],
                    username_selector[:160],
                    password_selector[:160],
                    cred_encrypted,
                    created_at,
                ),
            )
            return QaCredentialView(
                id=cred_id,
                label=label[:80],
                origin_url=origin_url[:300],
                username_selector=username_selector[:160],
                password_selector=password_selector[:160],
                has_secret=True,
                created_at=created_at,
            )

    def list_qa_credentials(self) -> list[QaCredentialView]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT id, label, origin_url, username_selector, password_selector, created_at FROM qa_credential_vault ORDER BY created_at DESC"
            ).fetchall()
            return [
                QaCredentialView(
                    id=r["id"],
                    label=r["label"],
                    origin_url=r["origin_url"],
                    username_selector=r["username_selector"],
                    password_selector=r["password_selector"],
                    has_secret=True,
                    created_at=r["created_at"],
                )
                for r in rows
            ]

    def get_qa_credential_secret(self, cred_id: str) -> Optional[dict]:
        """Internal server-side only; never serialize or return in API payloads."""
        with self._connect() as conn:
            row = conn.execute(
                "SELECT origin_url, username_selector, password_selector, cred_encrypted FROM qa_credential_vault WHERE id = ?",
                (cred_id,),
            ).fetchone()
            return dict(row) if row else None

    def delete_qa_credential(self, cred_id: str) -> bool:
        with self._connect() as conn:
            cur = conn.execute("DELETE FROM qa_credential_vault WHERE id = ?", (cred_id,))
            return cur.rowcount > 0

    def save_privacy_diagnostic(self, report: PrivacyDiagnosticReport) -> PrivacyDiagnosticReport:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO qa_privacy_diagnostics (
                    id, session_id, isolation_id, target_url, device_profile, geolocation_label,
                    proxy_endpoint, verified_exit_ip, cookies_isolated, cookies_detected, cookies_cleared,
                    permissions_json, permission_states_json, webrtc_status, dns_privacy_status,
                    responsive_overflow, ivt_guard_status, ivt_protected_count, cleanup_verified, notes, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    report.id,
                    report.session_id[:64],
                    report.isolation_id[:64],
                    report.target_url[:400],
                    report.device_profile[:80],
                    report.geolocation_label[:80],
                    report.proxy_endpoint[:180],
                    report.verified_exit_ip,
                    1 if report.cookies_isolated else 0,
                    int(report.cookies_detected),
                    1 if report.cookies_cleared else 0,
                    json.dumps(report.permissions_enforced),
                    json.dumps(report.permission_states),
                    report.webrtc_status[:80],
                    report.dns_privacy_status[:80],
                    1 if report.responsive_overflow else 0,
                    report.ivt_guard_status[:32],
                    int(report.ivt_protected_count),
                    1 if report.cleanup_verified else 0,
                    report.notes[:320],
                    report.created_at,
                ),
            )
        return report

    def list_privacy_diagnostics(self, limit: int = 40) -> list[PrivacyDiagnosticReport]:
        limit = max(1, min(200, limit))
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM qa_privacy_diagnostics ORDER BY created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            out: list[PrivacyDiagnosticReport] = []
            for r in rows:
                try:
                    perms = json.loads(r["permissions_json"] or "[]")
                except Exception:
                    perms = []
                try:
                    perm_states = json.loads(r["permission_states_json"] or "{}")
                except Exception:
                    perm_states = {}
                out.append(
                    PrivacyDiagnosticReport(
                        id=r["id"],
                        session_id=r["session_id"],
                        isolation_id=r["isolation_id"],
                        target_url=r["target_url"],
                        device_profile=r["device_profile"],
                        geolocation_label=r["geolocation_label"],
                        proxy_endpoint=r["proxy_endpoint"],
                        verified_exit_ip=r["verified_exit_ip"],
                        cookies_isolated=bool(r["cookies_isolated"]),
                        cookies_detected=int(r["cookies_detected"] or 0),
                        cookies_cleared=bool(r["cookies_cleared"]),
                        permissions_enforced=perms if isinstance(perms, list) else [],
                        permission_states=perm_states if isinstance(perm_states, dict) else {},
                        webrtc_status=r["webrtc_status"],
                        dns_privacy_status=r["dns_privacy_status"],
                        responsive_overflow=bool(r["responsive_overflow"]),
                        ivt_guard_status=r["ivt_guard_status"],
                        ivt_protected_count=int(r["ivt_protected_count"] or 34),
                        cleanup_verified=bool(r["cleanup_verified"]),
                        notes=r["notes"] or "",
                        created_at=r["created_at"],
                    )
                )
            return out

    def clear_privacy_diagnostics(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM qa_privacy_diagnostics")

