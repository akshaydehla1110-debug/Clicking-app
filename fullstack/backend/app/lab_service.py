import csv
import io
import sqlite3
import uuid
from datetime import datetime
from pathlib import Path
from typing import Optional
from urllib.parse import urlparse

from playwright.async_api import async_playwright

DEVICE_PROFILE_MAP = {
    "android": ("Pixel 7", "412x915"),
    "ios": ("iPhone 14", "390x844"),
    "tablet": ("iPad (gen 7)", "768x1024"),
    "desktop": ("Desktop Chrome", "1440x900"),
}

SCREENSHOTS_DIR = Path(__file__).resolve().parent.parent / "screenshots"
SCREENSHOTS_DIR.mkdir(parents=True, exist_ok=True)

from .automation import BLOCKED_AD_DOMAINS  # noqa: E402


def is_third_party_ad_domain(url: str) -> bool:
    host = (urlparse(url).hostname or "").lower()
    return any(host == d or host.endswith(f".{d}") for d in BLOCKED_AD_DOMAINS)


def is_allowed_staging_url(url: str, staging_origin: str) -> bool:
    if is_third_party_ad_domain(url):
        return False
    parsed = urlparse(url.strip())
    allowed = urlparse(staging_origin.strip())
    if parsed.scheme not in {"http", "https"} or not parsed.hostname:
        return False
    if allowed.hostname and parsed.hostname.lower() == allowed.hostname.lower():
        return True
    return parsed.hostname.lower() in {"127.0.0.1", "localhost"}


class StagingLabService:
    """Isolated Staging Ad QA & Bot-Detection Evaluation Service.

    Hard invariants:
    - TEST events are stored ONLY in `test_ledger` with CHECK(billable = 0).
    - `production_ledger` is strictly separate and never receives test traffic.
    - Real third-party ad networks remain blocked even when testing a staging server.
    """

    def __init__(self, db_path: str = "tabpulse_qa.db") -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._init_tables()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path), timeout=10.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        return conn

    def _init_tables(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS test_ledger (
                    id TEXT PRIMARY KEY,
                    event_type TEXT NOT NULL,
                    creative_id TEXT NOT NULL,
                    device_profile TEXT NOT NULL,
                    staging_origin TEXT NOT NULL,
                    expected INTEGER NOT NULL DEFAULT 1,
                    received INTEGER NOT NULL DEFAULT 1,
                    billable INTEGER NOT NULL DEFAULT 0 CHECK (billable = 0),
                    ground_truth TEXT,
                    predicted_label TEXT,
                    screenshot_file TEXT,
                    notes TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS production_ledger (
                    id TEXT PRIMARY KEY,
                    event_type TEXT NOT NULL,
                    creative_id TEXT NOT NULL,
                    amount_cents INTEGER NOT NULL DEFAULT 0,
                    created_at TEXT NOT NULL
                )
                """
            )

    def record_test_event(
        self,
        event_type: str,
        creative_id: str,
        device_profile: str,
        staging_origin: str,
        expected: bool = True,
        received: bool = True,
        ground_truth: Optional[str] = None,
        predicted_label: Optional[str] = None,
        screenshot_file: Optional[str] = None,
        notes: str = "",
    ) -> dict:
        if staging_origin.startswith("http") and is_third_party_ad_domain(staging_origin):
            raise ValueError("Third-party ad network domains are strictly blocked from lab events.")

        event_id = str(uuid.uuid4())
        created_at = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO test_ledger (
                    id, event_type, creative_id, device_profile, staging_origin,
                    expected, received, billable, ground_truth, predicted_label,
                    screenshot_file, notes, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)
                """,
                (
                    event_id,
                    event_type,
                    creative_id,
                    device_profile,
                    staging_origin,
                    1 if expected else 0,
                    1 if received else 0,
                    ground_truth,
                    predicted_label,
                    screenshot_file,
                    notes,
                    created_at,
                ),
            )
        return {
            "id": event_id,
            "ledger": "TEST",
            "billable": False,
            "event_type": event_type,
            "creative_id": creative_id,
            "device_profile": device_profile,
            "created_at": created_at,
            "screenshot_file": screenshot_file,
        }

    def run_synthetic_bot_eval(self, device_key: str = "desktop") -> dict:
        device_name, _ = DEVICE_PROFILE_MAP.get(device_key, DEVICE_PROFILE_MAP["desktop"])
        samples = [
            ("BOT", "BOT", "Burst rate > 10 req/s flagged"),
            ("BOT", "BOT", "Missing QA session token flagged"),
            ("BOT", "BOT", "Zero dwell variance flagged"),
            ("BOT", "BOT", "Exact repeating interval flagged"),
            ("BOT", "HUMAN", "Slow synthetic burst missed (FN)"),
            ("HUMAN", "HUMAN", "Normal dwell + interaction variance"),
            ("HUMAN", "HUMAN", "Organic scroll timing passed"),
            ("HUMAN", "HUMAN", "Single creative render passed"),
            ("HUMAN", "HUMAN", "Expected staging user session passed"),
            ("HUMAN", "BOT", "Rapid reload triggered false alert (FP)"),
        ]
        for idx, (truth, pred, note) in enumerate(samples, start=1):
            self.record_test_event(
                event_type="BOT_EVAL",
                creative_id=f"synthetic-{idx}",
                device_profile=device_name,
                staging_origin="internal://synthetic-evaluator",
                expected=True,
                received=True,
                ground_truth=truth,
                predicted_label=pred,
                notes=note,
            )
        return self.summary()

    async def run_staging_playwright_check(
        self,
        staging_url: str,
        creative_id: str,
        device_key: str = "android",
        proxy_server: Optional[str] = None,
        allowlisted_origin: str = "http://127.0.0.1:8000",
    ) -> dict:
        if not is_allowed_staging_url(staging_url, allowlisted_origin):
            raise ValueError(
                "Staging check only permits local built-in staging endpoints or your explicitly allowlisted staging origin (never third-party ad networks)."
            )

        preset_name, viewport = DEVICE_PROFILE_MAP.get(device_key, DEVICE_PROFILE_MAP["android"])
        screenshot_name = f"lab_{uuid.uuid4().hex[:10]}.png"
        screenshot_path = (SCREENSHOTS_DIR / screenshot_name).resolve()
        if not str(screenshot_path).startswith(str(SCREENSHOTS_DIR.resolve()) + "/"):
            raise ValueError("Invalid screenshot path.")

        async with async_playwright() as p:
            browser = await p.chromium.launch(
                headless=True,
                args=["--no-sandbox", "--disable-dev-shm-usage"],
            )
            device_cfg = dict(p.devices.get(preset_name, {}))
            if proxy_server:
                device_cfg["proxy"] = {"server": proxy_server}
            device_cfg["extra_http_headers"] = {"X-TabPulse-Test-Event": "true"}

            context = await browser.new_context(**device_cfg)
            page = await context.new_page()

            async def route_guard(route):
                url = route.request.url
                if is_third_party_ad_domain(url):
                    await route.abort()
                    return
                await route.continue_()

            await page.route("**/*", route_guard)
            await page.goto(staging_url, wait_until="domcontentloaded", timeout=20_000)
            await page.screenshot(path=str(screenshot_path), full_page=False)
            creative_visible = await page.locator("[data-staging-creative='true']").count() > 0
            await context.close()
            await browser.close()

        return self.record_test_event(
            event_type="TEST_IMPRESSION",
            creative_id=creative_id,
            device_profile=f"{preset_name} ({viewport})",
            staging_origin=staging_url,
            expected=True,
            received=creative_visible,
            screenshot_file=screenshot_name,
            notes="Verified staging creative render via isolated Playwright context.",
        )

    def summary(self) -> dict:
        with self._connect() as conn:
            test_rows = [dict(r) for r in conn.execute("SELECT * FROM test_ledger ORDER BY created_at DESC LIMIT 200").fetchall()]
            prod_rows = [dict(r) for r in conn.execute("SELECT * FROM production_ledger ORDER BY created_at DESC LIMIT 200").fetchall()]

        exp_imp = sum(1 for r in test_rows if r["event_type"] == "TEST_IMPRESSION" and r["expected"])
        rec_imp = sum(1 for r in test_rows if r["event_type"] == "TEST_IMPRESSION" and r["received"])
        exp_clk = sum(1 for r in test_rows if r["event_type"] == "TEST_CLICK" and r["expected"])
        rec_clk = sum(1 for r in test_rows if r["event_type"] == "TEST_CLICK" and r["received"])

        eval_rows = [r for r in test_rows if r["event_type"] == "BOT_EVAL" and r["ground_truth"] and r["predicted_label"]]
        tp = sum(1 for r in eval_rows if r["ground_truth"] == "BOT" and r["predicted_label"] == "BOT")
        tn = sum(1 for r in eval_rows if r["ground_truth"] == "HUMAN" and r["predicted_label"] == "HUMAN")
        fp = sum(1 for r in eval_rows if r["ground_truth"] == "HUMAN" and r["predicted_label"] == "BOT")
        fn = sum(1 for r in eval_rows if r["ground_truth"] == "BOT" and r["predicted_label"] == "HUMAN")
        total = len(eval_rows)

        return {
            "reconciliation": {
                "expected_impressions": exp_imp,
                "received_impressions": rec_imp,
                "expected_clicks": exp_clk,
                "received_clicks": rec_clk,
            },
            "bot_detection": {
                "total_samples": total,
                "tp": tp,
                "tn": tn,
                "fp": fp,
                "fn": fn,
                "accuracy_pct": round(((tp + tn) / total) * 100.0, 1) if total else 0.0,
                "precision_pct": round((tp / (tp + fp)) * 100.0, 1) if (tp + fp) else 0.0,
                "recall_pct": round((tp / (tp + fn)) * 100.0, 1) if (tp + fn) else 0.0,
            },
            "test_ledger": test_rows,
            "production_ledger": prod_rows,
        }

    def clear_test_ledger(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM test_ledger")

    def export_csv(self) -> str:
        data = self.summary()
        buf = io.StringIO()
        writer = csv.writer(buf)
        writer.writerow([
            "id", "ledger", "event_type", "creative_id", "device_profile",
            "staging_origin", "expected", "received", "billable",
            "ground_truth", "predicted_label", "screenshot_file", "notes", "created_at"
        ])
        for r in data["test_ledger"]:
            writer.writerow([
                r["id"], "TEST", r["event_type"], r["creative_id"], r["device_profile"],
                r["staging_origin"], r["expected"], r["received"], 0,
                r["ground_truth"] or "", r["predicted_label"] or "",
                r["screenshot_file"] or "", r["notes"], r["created_at"]
            ])
        return buf.getvalue()
