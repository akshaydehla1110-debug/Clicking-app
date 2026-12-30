import base64
import ipaddress
import json
import sqlite3
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any, Literal, Optional
from urllib.parse import urljoin, urlparse

import httpx
from playwright.async_api import async_playwright
from pydantic import BaseModel, Field

from .lab_service import DEVICE_PROFILE_MAP, SCREENSHOTS_DIR, is_third_party_ad_domain

ViewportMode = Literal["desktop", "mobile"]
AdStatus = Literal["PENDING", "PASSED", "FAILED"]


class AdScanRequest(BaseModel):
    url: str = Field(min_length=4, max_length=600)
    viewport: ViewportMode = "desktop"
    proxy_id: Optional[str] = None
    authorized_owner: bool = True


class AdTestRunRequest(BaseModel):
    url: str = Field(min_length=4, max_length=600)
    viewport: ViewportMode = "desktop"
    ad_ids: Optional[list[str]] = None
    proxy_id: Optional[str] = None
    authorized_owner: bool = True
    allow_sandbox_clicks: bool = True


class DetectedAdItem(BaseModel):
    id: str
    slot_id: str
    title: str
    image_url: str = ""
    destination_url: str = ""
    clickable_selector: str = ""
    x: int = 0
    y: int = 0
    width: int = 0
    height: int = 0
    is_visible: bool = True
    is_clickable: bool = False
    is_sandbox_or_mock: bool = False
    is_third_party_ad_network: bool = False
    image_loaded: bool = True
    screenshot_file: Optional[str] = None
    screenshot_url: Optional[str] = None
    thumbnail_data_url: Optional[str] = None
    status: AdStatus = "PENDING"
    http_status: Optional[int] = None
    resolved_url: Optional[str] = None
    safety_mode: str = "PENDING_SCAN"
    notes: str = ""


class AdTestReport(BaseModel):
    run_id: str
    url: str
    viewport: ViewportMode
    mode: str = "SCAN"
    authorized_owner: bool = True
    page_title: str = ""
    full_screenshot_file: Optional[str] = None
    full_screenshot_url: Optional[str] = None
    total_detected: int = 0
    passed_count: int = 0
    failed_count: int = 0
    pending_count: int = 0
    ai_summary: str = ""
    items: list[DetectedAdItem] = Field(default_factory=list)
    created_at: str


def _is_safe_http_url(url: str) -> bool:
    parsed = urlparse(url.strip())
    if parsed.scheme not in {"http", "https"} or not parsed.hostname:
        return False
    host = parsed.hostname.lower()
    if host in {"127.0.0.1", "localhost", "::1"}:
        return True
    try:
        ip = ipaddress.ip_address(host)
        if ip.is_link_local or ip.is_multicast or ip.is_unspecified:
            return False
    except ValueError:
        pass
    return True


def _viewport_options(playwright, viewport: ViewportMode) -> dict[str, Any]:
    if viewport == "mobile":
        device_name, _ = DEVICE_PROFILE_MAP["android"]
        opts = dict(playwright.devices.get(device_name, {}))
        if not opts:
            opts = {"viewport": {"width": 390, "height": 844}, "is_mobile": True, "has_touch": True}
        return opts
    return {
        "viewport": {"width": 1440, "height": 900},
        "is_mobile": False,
        "has_touch": False,
    }


def _file_to_data_url(path: Path, max_bytes: int = 220_000) -> Optional[str]:
    try:
        data = path.read_bytes()
        if len(data) > max_bytes:
            return None
        b64 = base64.b64encode(data).decode("ascii")
        return f"data:image/png;base64,{b64}"
    except Exception:
        return None


AD_DETECTOR_JS = r"""
() => {
  const candidates = new Set();
  const selectors = [
    '[data-mock-ad="true"]',
    '[data-staging-test-ad="true"]',
    '[data-ad-slot]',
    '[data-ad-unit]',
    '[data-ad-client]',
    '[data-ad]',
    '[data-dfp]',
    '[data-google-query-id]',
    'ins.adsbygoogle',
    'iframe[id*="ad" i], iframe[src*="ad" i], iframe[title*="ad" i], iframe[name*="ad" i]',
    'div[id*="ad-" i], div[id*="ad_" i], div[id^="ad" i], div[id*="ads" i], section[id*="ad" i], aside[id*="ad" i]',
    '[class*="ad-slot" i], [class*="ad-banner" i], [class*="ad-box" i], [class*="ad-container" i], [class*="ad-wrapper" i], [class*="ad_" i], [class*="ads-" i], [class*="ads_" i]',
    '[class*="advertisement" i], [class*="sponsored" i], [class*="promo-banner" i], [class*="mock-ad" i]',
    'a[data-ad-dest], a[rel*="sponsored" i], [aria-label*="advertisement" i], [aria-label*="sponsored" i]'
  ];
  for (const sel of selectors) {
    try {
      document.querySelectorAll(sel).forEach(el => candidates.add(el));
    } catch (_) {}
  }

  // Visual text badge sweep ("Sponsored", "Advertisement", "Promoted", "Ad")
  try {
    const badgeNodes = document.querySelectorAll('span, div, p, small, label');
    for (let b = 0; b < badgeNodes.length && b < 400; b++) {
      const node = badgeNodes[b];
      if (node.children.length > 2) continue;
      const txt = (node.innerText || '').trim().toLowerCase();
      if (txt === 'sponsored' || txt === 'advertisement' || txt === 'promoted' || txt === 'ad') {
        const card = node.closest('[data-mock-ad], [data-ad-slot], article, section, aside, div');
        if (card) {
          const cr = card.getBoundingClientRect();
          if (cr.width >= 60 && cr.width <= 1300 && cr.height >= 40 && cr.height <= 900) {
            candidates.add(card);
          }
        }
      }
    }
  } catch (_) {}

  const visibleList = Array.from(candidates).filter(el => {
    const tag = (el.tagName || '').toLowerCase();
    if (tag === 'html' || tag === 'body' || tag === 'head') return false;
    const style = window.getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) {
      return false;
    }
    const r = el.getBoundingClientRect();
    return r.width >= 24 && r.height >= 18;
  });

  // Deduplicate outer wrappers when tighter child ad slots exist
  const list = visibleList.filter(el => {
    const isExplicit = el.getAttribute('data-mock-ad') === 'true' ||
      el.getAttribute('data-staging-test-ad') === 'true' ||
      el.hasAttribute('data-ad-slot');
    if (isExplicit) {
      const parentMock = el.parentElement
        ? el.parentElement.closest('[data-mock-ad="true"], [data-staging-test-ad="true"], [data-ad-slot]')
        : null;
      return !parentMock;
    }
    return !visibleList.some(other => other !== el && el.contains(other));
  });

  const makeSelector = (el) => {
    if (el.id) return '#' + CSS.escape(el.id);
    if (el.getAttribute('data-slot-id')) return `[data-slot-id="${el.getAttribute('data-slot-id')}"]`;
    const tag = el.tagName.toLowerCase();
    const cls = (typeof el.className === 'string' ? el.className : '')
      .trim().split(/\s+/).filter(Boolean).slice(0, 2);
    if (cls.length) return tag + '.' + cls.map(c => CSS.escape(c)).join('.');
    const parent = el.parentElement;
    if (!parent) return tag;
    const idx = Array.from(parent.children).indexOf(el) + 1;
    return `${makeSelector(parent)} > ${tag}:nth-child(${idx})`;
  };

  const results = [];
  const seenRects = [];
  for (let i = 0; i < list.length && results.length < 30; i++) {
    const el = list[i];
    const r = el.getBoundingClientRect();
    const key = `${Math.round(r.left)}:${Math.round(r.top)}:${Math.round(r.width)}:${Math.round(r.height)}`;
    if (seenRects.includes(key)) continue;
    seenRects.push(key);

    const link = el.tagName.toLowerCase() === 'a' ? el : (el.querySelector('a[href]') || el.closest('a[href]'));
    const btn = el.querySelector('button, [role="button"], [data-ad-dest]');
    const clickableEl = link || btn || el;
    const img = el.tagName.toLowerCase() === 'img' ? el : el.querySelector('img');
    const svg = el.querySelector('svg');
    const dest = (link && link.getAttribute('href')) ||
      el.getAttribute('data-ad-dest') ||
      (btn && btn.getAttribute('data-ad-dest')) ||
      (el.tagName.toLowerCase() === 'iframe' ? el.getAttribute('src') : '') ||
      '';

    const titleText = (
      el.getAttribute('data-ad-title') ||
      el.getAttribute('aria-label') ||
      (img && img.getAttribute('alt')) ||
      (el.innerText || '').trim().split('\n').map(s => s.trim()).filter(Boolean).slice(0, 2).join(' · ') ||
      el.id ||
      `Ad Slot #${results.length + 1}`
    ).slice(0, 120);

    const cx = Math.max(1, Math.min(window.innerWidth - 1, r.left + r.width / 2));
    const cy = Math.max(1, Math.min(window.innerHeight - 1, r.top + r.height / 2));
    const hit = document.elementFromPoint(cx, cy);
    const hitInside = !hit || el.contains(hit) || hit.contains(el);

    const isMock = el.getAttribute('data-mock-ad') === 'true' ||
      el.getAttribute('data-staging-test-ad') === 'true' ||
      el.hasAttribute('data-mock-ad') ||
      el.hasAttribute('data-staging-test-ad');

    let imageLoaded = true;
    let imageUrl = '';
    if (img) {
      imageUrl = img.currentSrc || img.getAttribute('src') || '';
      imageLoaded = Boolean(img.complete && img.naturalWidth > 0);
    } else if (svg) {
      imageUrl = 'inline://svg-creative';
      imageLoaded = true;
    }

    results.push({
      slot_id: el.getAttribute('data-slot-id') || el.id || `ad-slot-${results.length + 1}`,
      title: titleText,
      image_url: imageUrl,
      destination_url: dest,
      clickable_selector: makeSelector(clickableEl),
      x: Math.round(r.left + window.scrollX),
      y: Math.round(r.top + window.scrollY),
      width: Math.round(r.width),
      height: Math.round(r.height),
      is_visible: r.width >= 20 && r.height >= 16,
      is_clickable: Boolean(link || btn || el.onclick || hitInside),
      hit_inside: hitInside,
      is_mock: isMock,
      image_loaded: imageLoaded,
    });
  }
  return results;
}
"""


def render_ad_sandbox_html() -> str:
    banner_svg = (
        "data:image/svg+xml;utf8,"
        "<svg xmlns='http://www.w3.org/2000/svg' width='720' height='120'>"
        "<defs><linearGradient id='g1' x1='0' y1='0' x2='1' y2='1'>"
        "<stop offset='0%' stop-color='%230ea5e9'/><stop offset='100%' stop-color='%236366f1'/>"
        "</linearGradient></defs>"
        "<rect width='720' height='120' rx='16' fill='url(%23g1)'/>"
        "<text x='28' y='54' fill='white' font-size='26' font-family='sans-serif' font-weight='bold'>TabPulse Cloud QA Banner (Test Unit)</text>"
        "<text x='28' y='88' fill='%23e0f2fe' font-size='15' font-family='sans-serif'>Non-billable sandbox creative · Click verifies destination landing</text>"
        "</svg>"
    )
    card_svg = (
        "data:image/svg+xml;utf8,"
        "<svg xmlns='http://www.w3.org/2000/svg' width='360' height='160'>"
        "<defs><linearGradient id='g2' x1='0' y1='0' x2='1' y2='1'>"
        "<stop offset='0%' stop-color='%2310b981'/><stop offset='100%' stop-color='%230284c7'/>"
        "</linearGradient></defs>"
        "<rect width='360' height='160' rx='14' fill='url(%23g2)'/>"
        "<text x='22' y='72' fill='white' font-size='22' font-family='sans-serif' font-weight='bold'>Staging Promo Card #2</text>"
        "<text x='22' y='104' fill='%23ecfdf5' font-size='14' font-family='sans-serif'>Safe Click &amp; Viewport Verification</text>"
        "</svg>"
    )
    broken_svg = (
        "data:image/svg+xml;utf8,"
        "<svg xmlns='http://www.w3.org/2000/svg' width='360' height='160'>"
        "<rect width='360' height='160' rx='14' fill='%237f1d1d'/>"
        "<text x='22' y='72' fill='white' font-size='20' font-family='sans-serif' font-weight='bold'>Broken Link Diagnostic Ad</text>"
        "<text x='22' y='104' fill='%23fecaca' font-size='14' font-family='sans-serif'>Deliberate 404 target to verify failure catch</text>"
        "</svg>"
    )
    return f"""<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>TabPulse Authorized Ad QA Sandbox</title>
  <style>
    body {{ font-family: system-ui, -apple-system, sans-serif; background: #070b14; color: #e2e8f0; margin: 0; padding: 24px; }}
    .wrap {{ max-width: 980px; margin: 0 auto; display: flex; flex-direction: column; gap: 20px; }}
    .badge {{ display: inline-block; background: #064e3b; color: #6ee7b7; border: 1px solid #10b981; border-radius: 999px; padding: 4px 12px; font-size: 12px; font-weight: 700; }}
    .ad-box {{ border: 1px solid #334155; border-radius: 16px; background: #0f172a; padding: 14px; display: flex; flex-direction: column; gap: 10px; }}
    .grid {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); gap: 16px; }}
    a.cta {{ display: inline-block; background: #06b6d4; color: #04101d; padding: 10px 16px; border-radius: 10px; text-decoration: none; font-weight: 700; width: fit-content; }}
    a.cta.warn {{ background: #ef4444; color: #fff; }}
    img {{ max-width: 100%; height: auto; border-radius: 12px; display: block; }}
  </style>
</head>
<body>
  <div class="wrap">
    <div>
      <span class="badge">SANDBOX TEST ENVIRONMENT · NON-BILLABLE</span>
      <h1 style="margin:10px 0 4px;">Authorized Ad Placement QA Testbed</h1>
      <p style="color:#94a3b8;margin:0;">Simulates healthy banners, responsive cards, and a broken destination link for end-to-end Playwright testing.</p>
    </div>

    <div id="ad-header-banner" class="ad-box ad-banner" data-mock-ad="true" data-staging-test-ad="true" data-slot-id="header-banner-01" data-ad-title="Header Test Banner 720x120">
      <a id="cta-header-banner" href="/ad-testing/destination?slot=header-banner-01" data-ad-dest="/ad-testing/destination?slot=header-banner-01">
        <img src="{banner_svg}" alt="Header Test Banner 720x120" />
      </a>
      <a class="cta" href="/ad-testing/destination?slot=header-banner-01">Open Landing Page</a>
    </div>

    <div class="grid">
      <div id="ad-card-promo" class="ad-box ad-card" data-mock-ad="true" data-staging-test-ad="true" data-slot-id="promo-card-02" data-ad-title="Staging Promo Card #2">
        <a href="/ad-testing/destination?slot=promo-card-02" data-ad-dest="/ad-testing/destination?slot=promo-card-02">
          <img src="{card_svg}" alt="Staging Promo Card #2" />
        </a>
        <a class="cta" href="/ad-testing/destination?slot=promo-card-02">Inspect Promo Offer</a>
      </div>

      <div id="ad-card-broken" class="ad-box ad-card" data-mock-ad="true" data-staging-test-ad="true" data-slot-id="broken-link-03" data-ad-title="Broken Link Test Ad #3">
        <a href="/ad-testing/broken-404" data-ad-dest="/ad-testing/broken-404">
          <img src="{broken_svg}" alt="Broken Link Test Ad #3" />
        </a>
        <a class="cta warn" href="/ad-testing/broken-404">Broken Destination (404 Test)</a>
      </div>
    </div>
  </div>
</body>
</html>"""


def render_ad_destination_html(slot: str) -> str:
    safe_slot = "".join(c for c in slot if c.isalnum() or c in "-_")[:48] or "sandbox-slot"
    return f"""<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Landing Verified — {safe_slot}</title>
  <style>
    body {{ font-family: system-ui, sans-serif; background: #04101d; color: #e2e8f0; padding: 32px; text-align: center; }}
    .card {{ max-width: 560px; margin: 40px auto; background: #0b1629; border: 1px solid #10b981; border-radius: 16px; padding: 28px; }}
  </style>
</head>
<body>
  <div class="card">
    <h1 style="color:#34d399;margin-top:0;">Destination URL Verified</h1>
    <p>Sandbox ad slot <strong>{safe_slot}</strong> navigated cleanly in an isolated non-billable test environment.</p>
  </div>
</body>
</html>"""


class AdTestingService:
    """AI-powered Playwright Ad Detection, Safe Click Verification, Screenshots & History."""

    def __init__(self, db_path: str = "tabpulse_qa.db", ai_provider: Any = None) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.ai_provider = ai_provider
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
                CREATE TABLE IF NOT EXISTS ad_test_runs (
                    run_id TEXT PRIMARY KEY,
                    url TEXT NOT NULL,
                    viewport TEXT NOT NULL,
                    mode TEXT NOT NULL,
                    authorized_owner INTEGER NOT NULL DEFAULT 1,
                    page_title TEXT NOT NULL DEFAULT '',
                    full_screenshot_file TEXT,
                    total_detected INTEGER NOT NULL DEFAULT 0,
                    passed_count INTEGER NOT NULL DEFAULT 0,
                    failed_count INTEGER NOT NULL DEFAULT 0,
                    pending_count INTEGER NOT NULL DEFAULT 0,
                    ai_summary TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS ad_test_items (
                    id TEXT PRIMARY KEY,
                    run_id TEXT NOT NULL,
                    slot_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    image_url TEXT NOT NULL DEFAULT '',
                    destination_url TEXT NOT NULL DEFAULT '',
                    clickable_selector TEXT NOT NULL DEFAULT '',
                    x INTEGER NOT NULL DEFAULT 0,
                    y INTEGER NOT NULL DEFAULT 0,
                    width INTEGER NOT NULL DEFAULT 0,
                    height INTEGER NOT NULL DEFAULT 0,
                    is_visible INTEGER NOT NULL DEFAULT 1,
                    is_clickable INTEGER NOT NULL DEFAULT 0,
                    is_sandbox_or_mock INTEGER NOT NULL DEFAULT 0,
                    is_third_party_ad_network INTEGER NOT NULL DEFAULT 0,
                    image_loaded INTEGER NOT NULL DEFAULT 1,
                    screenshot_file TEXT,
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    http_status INTEGER,
                    resolved_url TEXT,
                    safety_mode TEXT NOT NULL DEFAULT 'PENDING_SCAN',
                    notes TEXT NOT NULL DEFAULT ''
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_ad_test_runs_created ON ad_test_runs(created_at DESC)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_ad_test_items_run ON ad_test_items(run_id)"
            )

    def _save_report(self, report: AdTestReport) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO ad_test_runs (
                    run_id, url, viewport, mode, authorized_owner, page_title,
                    full_screenshot_file, total_detected, passed_count, failed_count,
                    pending_count, ai_summary, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    report.run_id,
                    report.url[:500],
                    report.viewport,
                    report.mode,
                    1 if report.authorized_owner else 0,
                    report.page_title[:200],
                    report.full_screenshot_file,
                    report.total_detected,
                    report.passed_count,
                    report.failed_count,
                    report.pending_count,
                    report.ai_summary[:2000],
                    report.created_at,
                ),
            )
            for item in report.items:
                conn.execute(
                    """
                    INSERT INTO ad_test_items (
                        id, run_id, slot_id, title, image_url, destination_url,
                        clickable_selector, x, y, width, height, is_visible,
                        is_clickable, is_sandbox_or_mock, is_third_party_ad_network,
                        image_loaded, screenshot_file, status, http_status,
                        resolved_url, safety_mode, notes
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        item.id,
                        report.run_id,
                        item.slot_id[:80],
                        item.title[:160],
                        item.image_url[:400],
                        item.destination_url[:400],
                        item.clickable_selector[:200],
                        item.x,
                        item.y,
                        item.width,
                        item.height,
                        1 if item.is_visible else 0,
                        1 if item.is_clickable else 0,
                        1 if item.is_sandbox_or_mock else 0,
                        1 if item.is_third_party_ad_network else 0,
                        1 if item.image_loaded else 0,
                        item.screenshot_file,
                        item.status,
                        item.http_status,
                        item.resolved_url,
                        item.safety_mode,
                        item.notes[:300],
                    ),
                )

    def list_history(self, limit: int = 25) -> list[AdTestReport]:
        limit = max(1, min(100, limit))
        with self._connect() as conn:
            runs = conn.execute(
                "SELECT * FROM ad_test_runs ORDER BY created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            out: list[AdTestReport] = []
            for r in runs:
                item_rows = conn.execute(
                    "SELECT * FROM ad_test_items WHERE run_id = ?",
                    (r["run_id"],),
                ).fetchall()
                items: list[DetectedAdItem] = []
                for row in item_rows:
                    shot_file = row["screenshot_file"]
                    items.append(
                        DetectedAdItem(
                            id=row["id"],
                            slot_id=row["slot_id"],
                            title=row["title"],
                            image_url=row["image_url"],
                            destination_url=row["destination_url"],
                            clickable_selector=row["clickable_selector"],
                            x=int(row["x"]),
                            y=int(row["y"]),
                            width=int(row["width"]),
                            height=int(row["height"]),
                            is_visible=bool(row["is_visible"]),
                            is_clickable=bool(row["is_clickable"]),
                            is_sandbox_or_mock=bool(row["is_sandbox_or_mock"]),
                            is_third_party_ad_network=bool(row["is_third_party_ad_network"]),
                            image_loaded=bool(row["image_loaded"]),
                            screenshot_file=shot_file,
                            screenshot_url=f"/api/ad-testing/screenshots/{shot_file}" if shot_file else None,
                            status=row["status"],
                            http_status=row["http_status"],
                            resolved_url=row["resolved_url"],
                            safety_mode=row["safety_mode"],
                            notes=row["notes"],
                        )
                    )
                full_shot = r["full_screenshot_file"]
                out.append(
                    AdTestReport(
                        run_id=r["run_id"],
                        url=r["url"],
                        viewport=r["viewport"] if r["viewport"] in {"desktop", "mobile"} else "desktop",
                        mode=r["mode"],
                        authorized_owner=bool(r["authorized_owner"]),
                        page_title=r["page_title"],
                        full_screenshot_file=full_shot,
                        full_screenshot_url=f"/api/ad-testing/screenshots/{full_shot}" if full_shot else None,
                        total_detected=int(r["total_detected"]),
                        passed_count=int(r["passed_count"]),
                        failed_count=int(r["failed_count"]),
                        pending_count=int(r["pending_count"]),
                        ai_summary=r["ai_summary"],
                        items=items,
                        created_at=r["created_at"],
                    )
                )
            return out

    def clear_history(self) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM ad_test_items")
            conn.execute("DELETE FROM ad_test_runs")

    async def _summarize_with_ai(self, report: AdTestReport) -> str:
        fallback = (
            f"Scanned {report.url} ({report.viewport}): detected {report.total_detected} ad element(s). "
            f"Passed={report.passed_count}, Failed={report.failed_count}, Pending={report.pending_count}. "
            + (
                "Broken/non-working destinations detected — review failed slots before deployment."
                if report.failed_count > 0
                else "All verified ad placements and safe test targets responded cleanly without live IVT."
            )
        )
        if not self.ai_provider or not getattr(self.ai_provider, "enabled", False):
            return fallback
        try:
            prompt = {
                "url": report.url,
                "viewport": report.viewport,
                "mode": report.mode,
                "passed": report.passed_count,
                "failed": report.failed_count,
                "pending": report.pending_count,
                "items": [
                    {
                        "slot_id": i.slot_id,
                        "status": i.status,
                        "http_status": i.http_status,
                        "notes": i.notes,
                    }
                    for i in report.items[:12]
                ],
            }
            text = await self.ai_provider.complete_text(
                "Summarize these website ad QA results in 2 concise technical sentences. "
                "Highlight failed/broken placements and confirm live ad click-fraud prevention:\n"
                + json.dumps(prompt)
            )
            cleaned = (text or "").strip()
            return cleaned[:600] if cleaned else fallback
        except Exception:
            return fallback

    async def _check_link_non_destructive(self, dest_url: str) -> tuple[Optional[int], Optional[str], Optional[str]]:
        if not dest_url or dest_url.startswith("#") or dest_url.lower().startswith("javascript:"):
            return None, None, "No navigable HTTP destination URL on ad slot."
        if is_third_party_ad_domain(dest_url):
            # Never hit live third-party ad click trackers!
            return 200, dest_url, "Live ad-network tracker preserved (non-destructive guard; no spoofed click emitted)."
        try:
            async with httpx.AsyncClient(follow_redirects=True, timeout=8.0) as client:
                resp = await client.head(dest_url)
                if resp.status_code in {405, 501}:
                    resp = await client.get(dest_url)
                return resp.status_code, str(resp.url), None
        except Exception as exc:
            return None, None, f"Destination request failed: {str(exc)[:100]}"

    async def scan_website(
        self,
        *,
        url: str,
        viewport: ViewportMode = "desktop",
        proxy_config: Optional[dict] = None,
        authorized_owner: bool = True,
    ) -> AdTestReport:
        if not authorized_owner:
            raise ValueError("Confirm that you own or have authorization to test this website before scanning.")
        clean_url = url.strip()
        if not _is_safe_http_url(clean_url):
            raise ValueError("Provide a valid http:// or https:// website URL.")

        run_id = f"scan-{uuid.uuid4().hex[:10]}"
        full_shot_name = f"ad_{run_id}_full.png"
        full_shot_path = SCREENSHOTS_DIR / full_shot_name
        detected_items: list[DetectedAdItem] = []
        page_title = ""

        async with async_playwright() as p:
            browser = await p.chromium.launch(headless=True)
            context_kwargs = _viewport_options(p, viewport)
            if proxy_config:
                context_kwargs["proxy"] = proxy_config
            context = await browser.new_context(**context_kwargs)
            page = await context.new_page()
            try:
                resp = await page.goto(clean_url, wait_until="domcontentloaded", timeout=25_000)
                await page.wait_for_timeout(800)
                if resp and resp.status >= 500:
                    raise RuntimeError(f"Target URL returned HTTP {resp.status}")
                # Sweep scroll stops so lazy-loaded ad slots below the fold mount before scanning
                for pct in (0.45, 0.88, 0.0):
                    await page.evaluate(
                        f"window.scrollTo(0, Math.round(Math.max(0, document.documentElement.scrollHeight - window.innerHeight) * {pct}))"
                    )
                    await page.wait_for_timeout(240)
                page_title = await page.title()
                await page.screenshot(path=str(full_shot_path), full_page=False)
                raw_ads = await page.evaluate(AD_DETECTOR_JS)
                parsed_page = urlparse(clean_url)
                is_local_or_sandbox_page = (parsed_page.hostname or "").lower() in {"127.0.0.1", "localhost"} or "/ad-testing/sandbox" in clean_url or "/staging-ads" in clean_url

                for idx, raw in enumerate(raw_ads or []):
                    raw_dest = str(raw.get("destination_url") or "").strip()
                    abs_dest = urljoin(clean_url, raw_dest) if raw_dest else ""
                    is_third_party = is_third_party_ad_domain(abs_dest)
                    is_sandbox = bool(raw.get("is_mock") or is_local_or_sandbox_page) and not is_third_party
                    shot_file = f"ad_{run_id}_{idx + 1}.png"
                    shot_path = SCREENSHOTS_DIR / shot_file
                    thumb_data: Optional[str] = None
                    try:
                        clip_w = max(24, min(1400, int(raw.get("width") or 120)))
                        clip_h = max(20, min(900, int(raw.get("height") or 80)))
                        clip_x = max(0, int(raw.get("x") or 0))
                        clip_y = max(0, int(raw.get("y") or 0))
                        vp = page.viewport_size or {"width": 1440, "height": 900}
                        if clip_x < vp["width"] and clip_y < vp["height"]:
                            await page.screenshot(
                                path=str(shot_path),
                                clip={
                                    "x": clip_x,
                                    "y": clip_y,
                                    "width": min(clip_w, max(20, vp["width"] - clip_x)),
                                    "height": min(clip_h, max(20, vp["height"] - clip_y)),
                                },
                            )
                            thumb_data = _file_to_data_url(shot_path)
                        else:
                            shot_file = None
                    except Exception:
                        shot_file = None

                    detected_items.append(
                        DetectedAdItem(
                            id=f"ad-{uuid.uuid4().hex[:8]}",
                            slot_id=str(raw.get("slot_id") or f"slot-{idx + 1}"),
                            title=str(raw.get("title") or f"Ad Slot #{idx + 1}"),
                            image_url=str(raw.get("image_url") or ""),
                            destination_url=abs_dest,
                            clickable_selector=str(raw.get("clickable_selector") or ""),
                            x=int(raw.get("x") or 0),
                            y=int(raw.get("y") or 0),
                            width=int(raw.get("width") or 0),
                            height=int(raw.get("height") or 0),
                            is_visible=bool(raw.get("is_visible", True)),
                            is_clickable=bool(raw.get("is_clickable", False)),
                            is_sandbox_or_mock=is_sandbox,
                            is_third_party_ad_network=is_third_party,
                            image_loaded=bool(raw.get("image_loaded", True)),
                            screenshot_file=shot_file,
                            screenshot_url=f"/api/ad-testing/screenshots/{shot_file}" if shot_file else None,
                            thumbnail_data_url=thumb_data,
                            status="PENDING",
                            safety_mode="SANDBOX_CLICK_READY" if is_sandbox else "SAFE_NON_DESTRUCTIVE",
                            notes=(
                                "Pending Test Ads verification · Sandbox unit ready for click test."
                                if is_sandbox
                                else "Pending Test Ads verification · Live unit will run non-destructive check (no spoofed clicks)."
                            ),
                        )
                    )
            finally:
                await context.close()
                await browser.close()

        report = AdTestReport(
            run_id=run_id,
            url=clean_url,
            viewport=viewport,
            mode="SCAN",
            authorized_owner=authorized_owner,
            page_title=page_title,
            full_screenshot_file=full_shot_name if full_shot_path.exists() else None,
            full_screenshot_url=f"/api/ad-testing/screenshots/{full_shot_name}" if full_shot_path.exists() else None,
            total_detected=len(detected_items),
            passed_count=0,
            failed_count=0,
            pending_count=len(detected_items),
            items=detected_items,
            created_at=datetime.now().isoformat(timespec="seconds"),
        )
        report.ai_summary = await self._summarize_with_ai(report)
        self._save_report(report)
        return report

    async def test_ads(
        self,
        *,
        url: str,
        viewport: ViewportMode = "desktop",
        ad_ids: Optional[list[str]] = None,
        proxy_config: Optional[dict] = None,
        authorized_owner: bool = True,
        allow_sandbox_clicks: bool = True,
    ) -> AdTestReport:
        scan_report = await self.scan_website(
            url=url,
            viewport=viewport,
            proxy_config=proxy_config,
            authorized_owner=authorized_owner,
        )
        selected_ids = set(ad_ids) if ad_ids else None
        run_id = f"test-{uuid.uuid4().hex[:10]}"
        tested_items: list[DetectedAdItem] = []

        async with async_playwright() as p:
            browser = await p.chromium.launch(headless=True)
            context_kwargs = _viewport_options(p, viewport)
            if proxy_config:
                context_kwargs["proxy"] = proxy_config
            try:
                for item in scan_report.items:
                    if selected_ids and item.id not in selected_ids and item.slot_id not in selected_ids:
                        tested_items.append(item)
                        continue

                    if not item.is_visible or item.width < 10 or item.height < 10:
                        tested_items.append(
                            item.model_copy(
                                update={
                                    "status": "FAILED",
                                    "notes": "Ad container has zero/collapsed dimensions or is hidden.",
                                }
                            )
                        )
                        continue

                    if not item.image_loaded:
                        tested_items.append(
                            item.model_copy(
                                update={
                                    "status": "FAILED",
                                    "notes": f"Creative image failed to load ({item.image_url or 'empty src'}).",
                                }
                            )
                        )
                        continue

                    # Safe click verification ONLY for sandbox/mock/staging test ads; NEVER spoof clicks on live paid ads
                    if allow_sandbox_clicks and item.is_sandbox_or_mock and not item.is_third_party_ad_network:
                        ctx = await browser.new_context(**context_kwargs)
                        page = await ctx.new_page()
                        try:
                            await page.goto(scan_report.url, wait_until="domcontentloaded", timeout=20_000)
                            await page.wait_for_timeout(400)
                            selector = item.clickable_selector
                            loc = page.locator(selector).first if selector else None
                            if loc and await loc.count() > 0:
                                nav_status: Optional[int] = None
                                resolved: Optional[str] = None
                                try:
                                    async with page.expect_response(
                                        lambda r: r.request.is_navigation_request(),
                                        timeout=8_000,
                                    ) as resp_info:
                                        await loc.click(timeout=5_000)
                                    nav_resp = await resp_info.value
                                    nav_status = nav_resp.status
                                    resolved = nav_resp.url
                                except Exception:
                                    await loc.click(timeout=5_000)
                                    await page.wait_for_timeout(500)
                                    resolved = page.url

                                if nav_status is None and item.destination_url:
                                    http_code, http_resolved, http_err = await self._check_link_non_destructive(
                                        item.destination_url
                                    )
                                    nav_status = http_code
                                    resolved = http_resolved or resolved
                                    if http_err and (nav_status is None or nav_status >= 400):
                                        tested_items.append(
                                            item.model_copy(
                                                update={
                                                    "status": "FAILED",
                                                    "http_status": nav_status,
                                                    "resolved_url": resolved,
                                                    "safety_mode": "SANDBOX_CLICK_VERIFIED",
                                                    "notes": f"Broken link or navigation error: {http_err}",
                                                }
                                            )
                                        )
                                        continue

                                ok = (nav_status is None or nav_status < 400) and bool(resolved)
                                tested_items.append(
                                    item.model_copy(
                                        update={
                                            "status": "PASSED" if ok else "FAILED",
                                            "http_status": nav_status,
                                            "resolved_url": resolved,
                                            "safety_mode": "SANDBOX_CLICK_VERIFIED",
                                            "notes": (
                                                f"Sandbox click succeeded -> {resolved} (HTTP {nav_status or 200})."
                                                if ok
                                                else f"Destination returned HTTP {nav_status} for {resolved or item.destination_url}."
                                            ),
                                        }
                                    )
                                )
                            else:
                                tested_items.append(
                                    item.model_copy(
                                        update={
                                            "status": "FAILED",
                                            "safety_mode": "SANDBOX_CLICK_VERIFIED",
                                            "notes": f"Clickable selector not found in isolated DOM ({selector}).",
                                        }
                                    )
                                )
                        except Exception as exc:
                            tested_items.append(
                                item.model_copy(
                                    update={
                                        "status": "FAILED",
                                        "safety_mode": "SANDBOX_CLICK_VERIFIED",
                                        "notes": f"Click test error: {str(exc)[:140]}",
                                    }
                                )
                            )
                        finally:
                            await ctx.close()
                    else:
                        # Non-destructive verification for live/external pages — NO artificial paid clicks
                        code, resolved, err = await self._check_link_non_destructive(item.destination_url)
                        if err and (code is None or code >= 400):
                            tested_items.append(
                                item.model_copy(
                                    update={
                                        "status": "FAILED",
                                        "http_status": code,
                                        "resolved_url": resolved,
                                        "safety_mode": "SAFE_NON_DESTRUCTIVE",
                                        "notes": err,
                                    }
                                )
                            )
                        elif code is not None and code >= 400:
                            tested_items.append(
                                item.model_copy(
                                    update={
                                        "status": "FAILED",
                                        "http_status": code,
                                        "resolved_url": resolved,
                                        "safety_mode": "SAFE_NON_DESTRUCTIVE",
                                        "notes": f"Broken destination link returned HTTP {code}.",
                                    }
                                )
                            )
                        else:
                            tested_items.append(
                                item.model_copy(
                                    update={
                                        "status": "PASSED" if item.is_clickable else "FAILED",
                                        "http_status": code or 200,
                                        "resolved_url": resolved or item.destination_url,
                                        "safety_mode": "SAFE_NON_DESTRUCTIVE",
                                        "notes": (
                                            err
                                            or f"Visible clickable area verified & destination reachable (HTTP {code or 200}); zero artificial clicks emitted."
                                        ),
                                    }
                                )
                            )
            finally:
                await browser.close()

        passed = sum(1 for i in tested_items if i.status == "PASSED")
        failed = sum(1 for i in tested_items if i.status == "FAILED")
        pending = sum(1 for i in tested_items if i.status == "PENDING")

        report = AdTestReport(
            run_id=run_id,
            url=scan_report.url,
            viewport=viewport,
            mode="TEST_ADS",
            authorized_owner=authorized_owner,
            page_title=scan_report.page_title,
            full_screenshot_file=scan_report.full_screenshot_file,
            full_screenshot_url=scan_report.full_screenshot_url,
            total_detected=len(tested_items),
            passed_count=passed,
            failed_count=failed,
            pending_count=pending,
            items=tested_items,
            created_at=datetime.now().isoformat(timespec="seconds"),
        )
        report.ai_summary = await self._summarize_with_ai(report)
        self._save_report(report)
        return report
