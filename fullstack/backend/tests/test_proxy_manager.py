import asyncio
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.database import ProxyDatabase  # noqa: E402
from app.models import AddProxyRequest, ProxySelectionStrategy, ProxyStatus  # noqa: E402
from app.proxy_manager import (  # noqa: E402
    ProxyManager,
    mask_proxy_credentials,
    parse_csv_proxies,
    parse_json_proxies,
    parse_proxy_line,
    parse_proxydb_public_listing,
)


class ProxyManagerTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = str(Path(self.tmp.name) / "test_proxies.db")
        self.manager = ProxyManager(db_path=self.db_path)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_mask_credentials(self) -> None:
        self.assertEqual(
            mask_proxy_credentials("http://alice:s3cr3t@198.51.100.10:8080 failed"),
            "http://***:***@198.51.100.10:8080 failed",
        )
        self.assertEqual(
            mask_proxy_credentials("bad line 198.51.100.11:3128:bob:hunter2"),
            "bad line 198.51.100.11:3128:***",
        )

    def test_parse_protocols_and_strip_auth(self) -> None:
        http_p = parse_proxy_line("http://user:pass@198.51.100.1:8080")
        self.assertIsNotNone(http_p)
        self.assertEqual(http_p.protocol, "http")
        self.assertTrue(http_p.has_auth)
        self.assertNotIn("pass", http_p.endpoint)

        https_p = parse_proxy_line("https://198.51.100.2:8443")
        self.assertEqual(https_p.protocol, "https")

        socks_p = parse_proxy_line("socks5://198.51.100.3:1080")
        self.assertEqual(socks_p.protocol, "socks5")

        blocked = parse_proxy_line("http://169.254.169.254:80")
        self.assertIsNone(blocked)

    def test_parse_csv_json_and_proxydb_html(self) -> None:
        csv_data = (
            "ip,port,protocol,country,anonymity\n"
            "198.51.100.10,8080,http,US,Elite\n"
            "198.51.100.11,1080,socks5,DE,Anonymous\n"
        )
        csv_entries, csv_skip = parse_csv_proxies(csv_data)
        self.assertEqual(len(csv_entries), 2)
        self.assertEqual(csv_skip, 0)
        self.assertEqual(csv_entries[1].country, "DE")
        self.assertEqual(csv_entries[1].protocol, "socks5")

        json_data = '[{"ip":"203.0.113.5","port":443,"protocol":"https","country":"GB"}]'
        json_entries, json_skip = parse_json_proxies(json_data)
        self.assertEqual(len(json_entries), 1)
        self.assertEqual(json_skip, 0)
        self.assertEqual(json_entries[0].country, "GB")

        html_data = (
            "<table>"
            "<tr><td>203.0.113.20:8080</td><td>HTTP</td><td>SG</td></tr>"
            "<tr><td>203.0.113.21:1080</td><td>SOCKS5</td><td>IN</td></tr>"
            "</table>"
        )
        html_entries, _ = parse_proxydb_public_listing(html_data)
        self.assertEqual(len(html_entries), 2)
        self.assertEqual(html_entries[0].country, "SG")
        self.assertEqual(html_entries[1].protocol, "socks5")

    def test_sqlite_filter_sort_pagination_and_health_logs(self) -> None:
        # Insert 12 proxies across countries & protocols
        for i in range(1, 13):
            proto = "socks5" if i % 3 == 0 else ("https" if i % 2 == 0 else "http")
            country = "US" if i <= 6 else "DE"
            entry, inserted = self.manager.add_manual(
                AddProxyRequest(
                    label=f"Node {i}",
                    protocol=proto,
                    host=f"198.51.100.{i}",
                    port=8000 + i,
                    country=country,
                    test_immediately=False,
                )
            )
            self.assertTrue(inserted)
            if i == 1:
                self.manager.db.record_check_result(entry.id, ProxyStatus.WORKING, 120, "12:00:00", None)
                self.manager.db.record_check_result(entry.id, ProxyStatus.WORKING, 80, "12:01:00", None)
            elif i == 2:
                self.manager.db.record_check_result(entry.id, ProxyStatus.WORKING, 45, "12:00:00", None)
                self.manager.db.record_check_result(entry.id, ProxyStatus.FAILED, None, "12:01:00", "timeout")
            elif i == 3:
                self.manager.db.record_check_result(entry.id, ProxyStatus.FAILED, None, "12:00:00", "refused")

        page1 = self.manager.query_page(page=1, page_size=5)
        self.assertEqual(page1["total"], 12)
        self.assertEqual(page1["total_pages"], 3)
        self.assertEqual(len(page1["proxies"]), 5)
        self.assertEqual(page1["counts"]["TOTAL"], 12)
        self.assertEqual(page1["counts"]["WORKING"], 1)
        self.assertEqual(page1["counts"]["FAILED"], 2)
        self.assertEqual(page1["counts"]["UNTESTED"], 9)

        de_only = self.manager.query_page(country="DE", protocol="socks5")
        self.assertTrue(all(p.country == "DE" and p.protocol == "socks5" for p in de_only["proxies"]))

        # Best proxy prefers 100% success rate (Node 1) over 50% (Node 2)
        best = self.manager.pick_fastest_working(country="US")
        self.assertIsNotNone(best)
        self.assertEqual(best.label, "Node 1")
        self.assertEqual(best.success_rate, 100.0)
        self.assertEqual(best.avg_latency_ms, 100)

        failures = self.manager.list_health_logs(failures_only=True)
        self.assertEqual(len(failures), 2)

        # Safe fallback: invalid sort_by uses allowlisted default
        safe_page = self.manager.query_page(sort_by="DROP TABLE proxies;--")
        self.assertEqual(safe_page["total"], 12)

    def test_reject_non_proxydb_fetch_url(self) -> None:
        with self.assertRaises(ValueError):
            asyncio.run(self.manager.fetch_proxydb_public_page("http://127.0.0.1:8080/proxies"))

    def test_select_proxy_strategies_and_failover(self) -> None:
        a, _ = self.manager.add_manual(
            AddProxyRequest(label="A", protocol="http", host="198.51.100.21", port=8080, country="US", test_immediately=False)
        )
        b, _ = self.manager.add_manual(
            AddProxyRequest(label="B", protocol="http", host="198.51.100.22", port=8080, country="US", test_immediately=False)
        )
        c, _ = self.manager.add_manual(
            AddProxyRequest(label="C", protocol="socks5", host="198.51.100.23", port=1080, country="DE", test_immediately=False)
        )
        # A: 100% ok, 120ms; B: 50% ok, 40ms; C: 100% ok, 90ms
        self.manager.db.record_check_result(a.id, ProxyStatus.WORKING, 120, "12:00:00", None)
        self.manager.db.record_check_result(b.id, ProxyStatus.FAILED, None, "12:00:00", "timeout")
        self.manager.db.record_check_result(b.id, ProxyStatus.WORKING, 40, "12:01:00", None)
        self.manager.db.record_check_result(c.id, ProxyStatus.WORKING, 90, "12:00:00", None)

        best = self.manager.select_proxy(ProxySelectionStrategy.BEST_QUALITY)
        self.assertEqual(best.id, c.id)

        fastest = self.manager.select_proxy(ProxySelectionStrategy.LOWEST_LATENCY)
        self.assertEqual(fastest.id, b.id)

        first = self.manager.select_proxy(ProxySelectionStrategy.ROUND_ROBIN)
        second = self.manager.select_proxy(ProxySelectionStrategy.ROUND_ROBIN, current_proxy_id=first.id)
        third = self.manager.select_proxy(ProxySelectionStrategy.ROUND_ROBIN, current_proxy_id=second.id)
        wrap = self.manager.select_proxy(ProxySelectionStrategy.ROUND_ROBIN, current_proxy_id=third.id)
        self.assertEqual([first.id, second.id, third.id, wrap.id], [a.id, b.id, c.id, a.id])

        failover = self.manager.select_proxy(
            ProxySelectionStrategy.BEST_QUALITY,
            exclude_ids={c.id},
        )
        self.assertEqual(failover.id, a.id)

    def test_protocol_auth_lt_compat_and_avg_latency(self) -> None:
        p1, _ = self.manager.add_manual(
            AddProxyRequest(label="P1", protocol="http", host="198.51.100.31", port=8080, country="US", test_immediately=False)
        )
        p2, _ = self.manager.add_manual(
            AddProxyRequest(label="P2", protocol="socks5", host="198.51.100.32", port=1080, country="GB", test_immediately=False)
        )
        self.manager.db.record_check_result(
            p1.id, ProxyStatus.WORKING, 100, "12:00:00", None,
            check_mode="HTTP_PROTO", protocol_ok=True, auth_required=False,
        )
        self.manager.db.record_check_result(
            p2.id, ProxyStatus.FAILED, 60, "12:01:00", "SOCKS5 auth required",
            check_mode="SOCKS5", protocol_ok=True, auth_required=True,
        )
        page = self.manager.query_page()
        self.assertEqual(page["avg_latency_ms"], 100)
        self.assertEqual(page["lt_compatible_count"], 0)

        by_id = {p.id: p for p in page["proxies"]}
        self.assertTrue(by_id[p1.id].protocol_ok)
        self.assertFalse(by_id[p1.id].auth_required)
        self.assertTrue(by_id[p2.id].auth_required)
        self.assertEqual(by_id[p1.id].lt_compat_status, "UNTESTED")

        updated = self.manager.db.record_lt_compatibility(p1.id, "COMPATIBLE", "Tunnel confirmed", "12:05:00")
        self.assertEqual(updated.lt_compat_status, "COMPATIBLE")
        self.assertEqual(updated.lt_checked_at, "12:05:00")
        page2 = self.manager.query_page()
        self.assertEqual(page2["lt_compatible_count"], 1)

    def test_proxydb_cooldown(self) -> None:
        import time

        self.manager._last_proxydb_fetch_monotonic = time.monotonic()
        with self.assertRaises(ValueError) as ctx:
            asyncio.run(self.manager.fetch_proxydb_public_page("https://proxydb.net/"))
        self.assertIn("cooldown", str(ctx.exception).lower())


if __name__ == "__main__":
    unittest.main()
