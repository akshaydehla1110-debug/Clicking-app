import sqlite3
import uuid
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any, Optional

PROVIDER_NAME = "LambdaTest Real Cloud"
ACTIVE_ASSIGNMENT_STATUSES = ("ASSIGNED", "RUNNING", "PAUSED")


def extract_manufacturer(device_name: str) -> str:
    """Normalize real mobile OEM / manufacturer from a LambdaTest device model name."""
    raw = (device_name or "").strip()
    lower = raw.lower()
    if not lower:
        return "Unknown"

    if any(tok in lower for tok in ("redmi", "xiaomi", "poco")) or lower.startswith("mi "):
        return "Xiaomi/Redmi"
    if any(tok in lower for tok in ("samsung", "galaxy", "sm-")):
        return "Samsung"
    if any(tok in lower for tok in ("pixel", "google")):
        return "Google"
    if any(tok in lower for tok in ("vivo", "iqoo")) or lower.startswith("v2"):
        return "Vivo"
    if any(tok in lower for tok in ("oppo", "reno", "find x", "find n", "cph")):
        return "Oppo"
    if "oneplus" in lower or "one plus" in lower:
        return "OnePlus"
    if "realme" in lower or lower.startswith("rmx"):
        return "Realme"
    if any(tok in lower for tok in ("moto", "motorola", "razr")):
        return "Motorola"
    if "nothing" in lower:
        return "Nothing"
    if any(tok in lower for tok in ("asus", "rog phone", "zenfone")):
        return "Asus"
    if any(tok in lower for tok in ("sony", "xperia")):
        return "Sony"
    if any(tok in lower for tok in ("nokia", "hmd")):
        return "Nokia/HMD"
    if "honor" in lower:
        return "Honor"
    if "huawei" in lower:
        return "Huawei"
    if lower.startswith("lg ") or "lg-" in lower:
        return "LG"

    first = raw.split()[0] if raw.split() else "Android"
    return first[:24]


@dataclass
class CloudDeviceRecord:
    device_name: str
    manufacturer: str
    platform_version: str
    provider: str
    is_available: bool
    api_status: str
    is_busy: bool
    in_cycle_used: bool
    usage_count: int
    cycle_round: int
    last_assigned_at: Optional[str]
    last_synced_at: str
    assigned_automation_id: Optional[str] = None
    assigned_automation_name: Optional[str] = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "device_name": self.device_name,
            "manufacturer": self.manufacturer,
            "platform_version": self.platform_version,
            "provider": self.provider,
            "is_available": self.is_available,
            "api_status": self.api_status,
            "is_busy": self.is_busy,
            "in_cycle_used": self.in_cycle_used,
            "usage_count": self.usage_count,
            "cycle_round": self.cycle_round,
            "last_assigned_at": self.last_assigned_at,
            "last_synced_at": self.last_synced_at,
            "assigned_automation_id": self.assigned_automation_id,
            "assigned_automation_name": self.assigned_automation_name,
        }


@dataclass
class DeviceAssignmentRecord:
    id: str
    automation_id: str
    automation_name: str
    device_name: str
    manufacturer: str
    os_version: str
    provider: str
    status: str
    session_id: Optional[str]
    cycle_number: int
    notes: str
    assigned_at: str
    ended_at: Optional[str]

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "automation_id": self.automation_id,
            "automation_name": self.automation_name,
            "device_name": self.device_name,
            "manufacturer": self.manufacturer,
            "os_version": self.os_version,
            "provider": self.provider,
            "status": self.status,
            "session_id": self.session_id,
            "cycle_number": self.cycle_number,
            "notes": self.notes,
            "assigned_at": self.assigned_at,
            "ended_at": self.ended_at,
        }


class DeviceAssignmentEngine:
    """Persistent real-device inventory and automatic OEM-diverse assignment engine.

    Enforces:
    1. Real devices only (populated strictly from official LambdaTest API responses).
    2. Unused-first selection in each rotation cycle.
    3. Distinct manufacturer preference across automations (Redmi -> Samsung -> Pixel -> Vivo -> Oppo ...).
    4. Strict busy exclusion (never assigns a device holding an active session/lease or marked busy by API).
    5. Cycle rollover only for devices whose previous sessions have ended.
    6. Graceful failover to another eligible real device on session disconnect or unavailability.
    """

    def __init__(self, db_path: str = "tabpulse_qa.db") -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        return conn

    def _init_schema(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS cloud_device_inventory (
                    device_name TEXT PRIMARY KEY,
                    manufacturer TEXT NOT NULL,
                    platform_version TEXT NOT NULL,
                    provider TEXT NOT NULL DEFAULT 'LambdaTest Real Cloud',
                    is_available INTEGER NOT NULL DEFAULT 1,
                    api_status TEXT NOT NULL DEFAULT 'available',
                    in_cycle_used INTEGER NOT NULL DEFAULT 0,
                    usage_count INTEGER NOT NULL DEFAULT 0,
                    cycle_round INTEGER NOT NULL DEFAULT 1,
                    last_assigned_at TEXT,
                    last_synced_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS automation_device_assignments (
                    id TEXT PRIMARY KEY,
                    automation_id TEXT NOT NULL,
                    automation_name TEXT NOT NULL,
                    device_name TEXT NOT NULL,
                    manufacturer TEXT NOT NULL,
                    os_version TEXT NOT NULL,
                    provider TEXT NOT NULL DEFAULT 'LambdaTest Real Cloud',
                    status TEXT NOT NULL,
                    session_id TEXT,
                    cycle_number INTEGER NOT NULL DEFAULT 1,
                    notes TEXT NOT NULL DEFAULT '',
                    assigned_at TEXT NOT NULL,
                    ended_at TEXT
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_assign_automation ON automation_device_assignments(automation_id, assigned_at DESC)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_assign_status ON automation_device_assignments(status)"
            )

    def sync_inventory_from_api(self, api_devices: list[dict[str, Any]]) -> list[CloudDeviceRecord]:
        """Synchronize real LambdaTest Android devices while preserving local usage/cycle state."""
        now = datetime.now().isoformat(timespec="seconds")
        deduped: dict[str, dict[str, Any]] = {}
        for item in api_devices:
            name = str(item.get("deviceName") or item.get("device_name") or "").strip()
            ver = str(item.get("platformVersion") or item.get("platform_version") or "13").strip() or "13"
            if not name:
                continue
            raw_avail = item.get("isAvailable", True)
            api_status = str(item.get("status") or ("available" if raw_avail else "busy")).strip().lower()
            is_avail = bool(raw_avail) and api_status != "busy" and api_status != "offline"
            if name not in deduped:
                deduped[name] = {
                    "device_name": name,
                    "manufacturer": extract_manufacturer(name),
                    "platform_version": ver,
                    "is_available": 1 if is_avail else 0,
                    "api_status": api_status or ("available" if is_avail else "busy"),
                }

        with self._connect() as conn:
            existing_names = {
                r["device_name"]
                for r in conn.execute("SELECT device_name FROM cloud_device_inventory").fetchall()
            }
            for name, dev in deduped.items():
                conn.execute(
                    """
                    INSERT INTO cloud_device_inventory (
                        device_name, manufacturer, platform_version, provider,
                        is_available, api_status, in_cycle_used, usage_count,
                        cycle_round, last_assigned_at, last_synced_at
                    ) VALUES (?, ?, ?, ?, ?, ?, 0, 0, 1, NULL, ?)
                    ON CONFLICT(device_name) DO UPDATE SET
                        manufacturer = excluded.manufacturer,
                        platform_version = excluded.platform_version,
                        is_available = excluded.is_available,
                        api_status = excluded.api_status,
                        last_synced_at = excluded.last_synced_at
                    """,
                    (
                        dev["device_name"],
                        dev["manufacturer"],
                        dev["platform_version"],
                        PROVIDER_NAME,
                        dev["is_available"],
                        dev["api_status"],
                        now,
                    ),
                )

            # Mark devices no longer returned by live API as unavailable rather than silently keeping stale availability
            removed = existing_names - set(deduped.keys())
            for old_name in removed:
                conn.execute(
                    "UPDATE cloud_device_inventory SET is_available = 0, api_status = 'offline', last_synced_at = ? WHERE device_name = ?",
                    (now, old_name),
                )

        return self.list_inventory()

    def _active_locks(self, conn: sqlite3.Connection) -> dict[str, sqlite3.Row]:
        placeholders = ",".join("?" for _ in ACTIVE_ASSIGNMENT_STATUSES)
        rows = conn.execute(
            f"""
            SELECT * FROM automation_device_assignments
            WHERE status IN ({placeholders}) AND ended_at IS NULL
            ORDER BY assigned_at DESC
            """,
            ACTIVE_ASSIGNMENT_STATUSES,
        ).fetchall()
        locks: dict[str, sqlite3.Row] = {}
        for r in rows:
            dname = r["device_name"]
            if dname not in locks:
                locks[dname] = r
        return locks

    def list_inventory(self) -> list[CloudDeviceRecord]:
        with self._connect() as conn:
            locks = self._active_locks(conn)
            rows = conn.execute(
                """
                SELECT * FROM cloud_device_inventory
                ORDER BY is_available DESC, in_cycle_used ASC, usage_count ASC, manufacturer ASC, device_name ASC
                """
            ).fetchall()
        results: list[CloudDeviceRecord] = []
        for r in rows:
            lock = locks.get(r["device_name"])
            api_busy = (int(r["is_available"]) == 0) or (str(r["api_status"]).lower() == "busy")
            results.append(
                CloudDeviceRecord(
                    device_name=r["device_name"],
                    manufacturer=r["manufacturer"],
                    platform_version=r["platform_version"],
                    provider=r["provider"],
                    is_available=bool(r["is_available"]),
                    api_status=r["api_status"],
                    is_busy=(lock is not None) or api_busy,
                    in_cycle_used=bool(r["in_cycle_used"]),
                    usage_count=int(r["usage_count"]),
                    cycle_round=int(r["cycle_round"]),
                    last_assigned_at=r["last_assigned_at"],
                    last_synced_at=r["last_synced_at"],
                    assigned_automation_id=lock["automation_id"] if lock else None,
                    assigned_automation_name=lock["automation_name"] if lock else None,
                )
            )
        return results

    def list_assignments(self, limit: int = 120) -> list[DeviceAssignmentRecord]:
        limit = max(1, min(300, limit))
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM automation_device_assignments ORDER BY assigned_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
        return [self._row_to_assignment(r) for r in rows]

    def get_active_assignment(self, automation_id: str) -> Optional[DeviceAssignmentRecord]:
        placeholders = ",".join("?" for _ in ACTIVE_ASSIGNMENT_STATUSES)
        with self._connect() as conn:
            row = conn.execute(
                f"""
                SELECT * FROM automation_device_assignments
                WHERE automation_id = ? AND status IN ({placeholders}) AND ended_at IS NULL
                ORDER BY assigned_at DESC LIMIT 1
                """,
                (automation_id, *ACTIVE_ASSIGNMENT_STATUSES),
            ).fetchone()
        return self._row_to_assignment(row) if row else None

    def assign_next_device(
        self,
        automation_id: str,
        automation_name: str,
        exclude_devices: Optional[set[str]] = None,
        reason: str = "Auto-assigned next eligible cloud Android device.",
    ) -> tuple[Optional[DeviceAssignmentRecord], str]:
        """Assign the next available, non-busy, manufacturer-diverse real cloud device."""
        excluded = {d.strip() for d in (exclude_devices or set()) if d and d.strip()}
        now = datetime.now().isoformat(timespec="seconds")

        with self._connect() as conn:
            all_rows = conn.execute("SELECT * FROM cloud_device_inventory").fetchall()
            if not all_rows:
                return None, "No real LambdaTest Android devices synced yet. Configure LT_USERNAME/LT_ACCESS_KEY and refresh inventory."

            # Release any stale/prior active lock held by THIS automation before assigning its new slot
            conn.execute(
                """
                UPDATE automation_device_assignments
                SET status = 'RELEASED', ended_at = ?, notes = COALESCE(notes, '') || ' [Reassigned]'
                WHERE automation_id = ? AND status IN ('ASSIGNED', 'RUNNING', 'PAUSED') AND ended_at IS NULL
                """,
                (now, automation_id),
            )

            locks = self._active_locks(conn)
            active_manufacturers = {lock["manufacturer"] for lock in locks.values()}

            eligible: list[sqlite3.Row] = []
            for r in all_rows:
                dname = r["device_name"]
                if int(r["is_available"]) == 0 or str(r["api_status"]).lower() in ("busy", "offline"):
                    continue
                if dname in locks:
                    continue
                if dname in excluded:
                    continue
                eligible.append(r)

            if not eligible:
                return None, "All synced real cloud Android devices are currently busy or unavailable."

            unused_eligible = [r for r in eligible if int(r["in_cycle_used"]) == 0]
            cycled_new_round = False

            if unused_eligible:
                candidate_pool = unused_eligible
            else:
                # Cycle only through available devices whose previous sessions have ended (not in locks)
                cycled_new_round = True
                ended_names = [r["device_name"] for r in eligible]
                placeholders = ",".join("?" for _ in ended_names)
                conn.execute(
                    f"""
                    UPDATE cloud_device_inventory
                    SET in_cycle_used = 0, cycle_round = cycle_round + 1
                    WHERE device_name IN ({placeholders})
                    """,
                    ended_names,
                )
                eligible = conn.execute(
                    f"SELECT * FROM cloud_device_inventory WHERE device_name IN ({placeholders})",
                    ended_names,
                ).fetchall()
                candidate_pool = eligible

            # Identify manufacturers used in the current round (active or already used in cycle)
            used_cycle_manufacturers = {
                r["manufacturer"] for r in all_rows if int(r["in_cycle_used"]) == 1
            }
            if cycled_new_round:
                # On fresh round rollover, still avoid immediately repeating the most recent assignment's OEM
                latest_row = conn.execute(
                    "SELECT manufacturer FROM automation_device_assignments ORDER BY assigned_at DESC LIMIT 1"
                ).fetchone()
                used_cycle_manufacturers = {latest_row["manufacturer"]} if latest_row else set()

            def score(row: sqlite3.Row) -> tuple[int, int, int, str, str]:
                oem = row["manufacturer"]
                oem_active_penalty = 1 if oem in active_manufacturers else 0
                oem_cycle_penalty = 1 if oem in used_cycle_manufacturers else 0
                usage = int(row["usage_count"])
                last_at = row["last_assigned_at"] or ""
                return (
                    oem_active_penalty,
                    oem_cycle_penalty,
                    usage,
                    last_at,
                    row["device_name"].lower(),
                )

            chosen = min(candidate_pool, key=score)
            new_round = int(chosen["cycle_round"])
            assignment = DeviceAssignmentRecord(
                id=str(uuid.uuid4()),
                automation_id=automation_id,
                automation_name=automation_name.strip() or "QA Automation",
                device_name=chosen["device_name"],
                manufacturer=chosen["manufacturer"],
                os_version=chosen["platform_version"],
                provider=chosen["provider"],
                status="ASSIGNED",
                session_id=None,
                cycle_number=new_round,
                notes=(
                    f"{reason} (New rotation cycle #{new_round})"
                    if cycled_new_round
                    else reason
                ),
                assigned_at=now,
                ended_at=None,
            )

            conn.execute(
                """
                UPDATE cloud_device_inventory
                SET in_cycle_used = 1, usage_count = usage_count + 1, last_assigned_at = ?
                WHERE device_name = ?
                """,
                (now, chosen["device_name"]),
            )
            conn.execute(
                """
                INSERT INTO automation_device_assignments (
                    id, automation_id, automation_name, device_name, manufacturer,
                    os_version, provider, status, session_id, cycle_number,
                    notes, assigned_at, ended_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    assignment.id,
                    assignment.automation_id,
                    assignment.automation_name,
                    assignment.device_name,
                    assignment.manufacturer,
                    assignment.os_version,
                    assignment.provider,
                    assignment.status,
                    assignment.session_id,
                    assignment.cycle_number,
                    assignment.notes,
                    assignment.assigned_at,
                    assignment.ended_at,
                ),
            )
            msg = (
                f"Assigned {assignment.device_name} [{assignment.manufacturer} · Android {assignment.os_version}] "
                f"via {assignment.provider}."
            )
            return assignment, msg

    def mark_assignment_status(
        self,
        assignment_id: str,
        status: str,
        session_id: Optional[str] = None,
        notes: Optional[str] = None,
        end_session: bool = False,
    ) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        ended = now if end_session else None
        with self._connect() as conn:
            if session_id is not None and notes is not None:
                conn.execute(
                    """
                    UPDATE automation_device_assignments
                    SET status = ?, session_id = ?, notes = ?, ended_at = COALESCE(?, ended_at)
                    WHERE id = ?
                    """,
                    (status, session_id, notes[:260], ended, assignment_id),
                )
            elif notes is not None:
                conn.execute(
                    """
                    UPDATE automation_device_assignments
                    SET status = ?, notes = ?, ended_at = COALESCE(?, ended_at)
                    WHERE id = ?
                    """,
                    (status, notes[:260], ended, assignment_id),
                )
            elif session_id is not None:
                conn.execute(
                    """
                    UPDATE automation_device_assignments
                    SET status = ?, session_id = ?, ended_at = COALESCE(?, ended_at)
                    WHERE id = ?
                    """,
                    (status, session_id, ended, assignment_id),
                )
            else:
                conn.execute(
                    """
                    UPDATE automation_device_assignments
                    SET status = ?, ended_at = COALESCE(?, ended_at)
                    WHERE id = ?
                    """,
                    (status, ended, assignment_id),
                )

    def release_automation(
        self,
        automation_id: str,
        final_status: str = "COMPLETED",
        notes: str = "Session ended cleanly.",
    ) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        placeholders = ",".join("?" for _ in ACTIVE_ASSIGNMENT_STATUSES)
        with self._connect() as conn:
            conn.execute(
                f"""
                UPDATE automation_device_assignments
                SET status = ?, ended_at = ?, notes = ?
                WHERE automation_id = ? AND status IN ({placeholders}) AND ended_at IS NULL
                """,
                (final_status, now, notes[:260], automation_id, *ACTIVE_ASSIGNMENT_STATUSES),
            )

    def failover_device(
        self,
        automation_id: str,
        automation_name: str,
        failed_device_name: str,
        error_reason: str,
        exclude_devices: Optional[set[str]] = None,
    ) -> tuple[Optional[DeviceAssignmentRecord], str]:
        """Gracefully recover from disconnected/unavailable device by marking old lock DISCONNECTED and assigning a replacement."""
        now = datetime.now().isoformat(timespec="seconds")
        placeholders = ",".join("?" for _ in ACTIVE_ASSIGNMENT_STATUSES)
        with self._connect() as conn:
            conn.execute(
                f"""
                UPDATE automation_device_assignments
                SET status = 'DISCONNECTED', ended_at = ?, notes = ?
                WHERE automation_id = ? AND device_name = ? AND status IN ({placeholders}) AND ended_at IS NULL
                """,
                (now, f"Disconnected: {error_reason[:180]}", automation_id, failed_device_name, *ACTIVE_ASSIGNMENT_STATUSES),
            )
        combined_exclude = set(exclude_devices or set())
        combined_exclude.add(failed_device_name)
        return self.assign_next_device(
            automation_id=automation_id,
            automation_name=automation_name,
            exclude_devices=combined_exclude,
            reason=f"Recovered from {failed_device_name} ({error_reason[:80]}).",
        )

    def _row_to_assignment(self, row: sqlite3.Row) -> DeviceAssignmentRecord:
        return DeviceAssignmentRecord(
            id=row["id"],
            automation_id=row["automation_id"],
            automation_name=row["automation_name"],
            device_name=row["device_name"],
            manufacturer=row["manufacturer"],
            os_version=row["os_version"],
            provider=row["provider"],
            status=row["status"],
            session_id=row["session_id"],
            cycle_number=int(row["cycle_number"]),
            notes=row["notes"] or "",
            assigned_at=row["assigned_at"],
            ended_at=row["ended_at"],
        )
