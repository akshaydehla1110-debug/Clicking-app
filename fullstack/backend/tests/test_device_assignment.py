import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.device_assignment import (  # noqa: E402
    DeviceAssignmentEngine,
    extract_manufacturer,
)


class DeviceAssignmentEngineTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp_dir = tempfile.TemporaryDirectory()
        self.db_path = str(Path(self.tmp_dir.name) / "test_devices.db")
        self.engine = DeviceAssignmentEngine(db_path=self.db_path)

    def tearDown(self) -> None:
        self.tmp_dir.cleanup()

    def _seed_real_style_inventory(self) -> None:
        # Shaped identically to normalized LambdaTest /mobile-automation/api/v1/list output
        self.engine.sync_inventory_from_api(
            [
                {"deviceName": "Redmi Note 13", "platformVersion": "14", "isAvailable": True, "status": "available"},
                {"deviceName": "Galaxy S24", "platformVersion": "14", "isAvailable": True, "status": "available"},
                {"deviceName": "Pixel 8", "platformVersion": "14", "isAvailable": True, "status": "available"},
                {"deviceName": "Vivo V30", "platformVersion": "14", "isAvailable": True, "status": "available"},
                {"deviceName": "Oppo Reno 11", "platformVersion": "14", "isAvailable": True, "status": "available"},
            ]
        )

    def test_manufacturer_extraction(self) -> None:
        self.assertEqual(extract_manufacturer("Redmi Note 13"), "Xiaomi/Redmi")
        self.assertEqual(extract_manufacturer("Galaxy S24 Ultra"), "Samsung")
        self.assertEqual(extract_manufacturer("Pixel 8 Pro"), "Google")
        self.assertEqual(extract_manufacturer("Vivo V30"), "Vivo")
        self.assertEqual(extract_manufacturer("Oppo Reno 11"), "Oppo")
        self.assertEqual(extract_manufacturer("OnePlus 12"), "OnePlus")

    def test_distinct_manufacturers_across_five_automations(self) -> None:
        self._seed_real_style_inventory()
        # Add an extra Samsung device to verify OEM diversity skips it while other OEMs remain unused
        self.engine.sync_inventory_from_api(
            [
                {"deviceName": "Redmi Note 13", "platformVersion": "14", "isAvailable": True},
                {"deviceName": "Galaxy S24", "platformVersion": "14", "isAvailable": True},
                {"deviceName": "Galaxy A54", "platformVersion": "13", "isAvailable": True},
                {"deviceName": "Pixel 8", "platformVersion": "14", "isAvailable": True},
                {"deviceName": "Vivo V30", "platformVersion": "14", "isAvailable": True},
                {"deviceName": "Oppo Reno 11", "platformVersion": "14", "isAvailable": True},
            ]
        )

        assigned_oems = []
        assigned_devices = []
        for idx in range(1, 6):
            rec, _ = self.engine.assign_next_device(f"auto-{idx}", f"Automation {idx}")
            self.assertIsNotNone(rec)
            assigned_oems.append(rec.manufacturer)
            assigned_devices.append(rec.device_name)

        # All 5 assignments must use 5 distinct manufacturers and 5 distinct non-busy devices
        self.assertEqual(len(set(assigned_oems)), 5, f"Expected 5 distinct OEMs, got {assigned_oems}")
        self.assertEqual(len(set(assigned_devices)), 5)

    def test_never_assigns_busy_device_and_cycles_only_after_ended(self) -> None:
        self.engine.sync_inventory_from_api(
            [
                {"deviceName": "Redmi Note 13", "platformVersion": "14", "isAvailable": True},
                {"deviceName": "Galaxy S24", "platformVersion": "14", "isAvailable": True},
                {"deviceName": "Pixel 8", "platformVersion": "14", "isAvailable": False, "status": "busy"},
            ]
        )
        r1, _ = self.engine.assign_next_device("a1", "Auto 1")
        r2, _ = self.engine.assign_next_device("a2", "Auto 2")
        self.assertIsNotNone(r1)
        self.assertIsNotNone(r2)
        self.assertNotEqual(r1.device_name, r2.device_name)
        self.assertNotIn("Pixel 8", {r1.device_name, r2.device_name})

        # Both Redmi and Galaxy are currently busy; Pixel 8 is busy in API -> 3rd automation must NOT steal busy device
        r3, msg3 = self.engine.assign_next_device("a3", "Auto 3")
        self.assertIsNone(r3)
        self.assertIn("busy", msg3.lower())

        # End Auto 1's session -> Redmi becomes eligible again for cycling, while Galaxy stays untouched/busy
        self.engine.release_automation("a1", "COMPLETED", "Done")
        r3_after, _ = self.engine.assign_next_device("a3", "Auto 3")
        self.assertIsNotNone(r3_after)
        self.assertEqual(r3_after.device_name, r1.device_name)
        self.assertEqual(r3_after.cycle_number, 2)

    def test_failover_replaces_disconnected_device(self) -> None:
        self._seed_real_style_inventory()
        first, _ = self.engine.assign_next_device("a-flow", "Checkout Flow")
        self.assertIsNotNone(first)

        replacement, _ = self.engine.failover_device(
            automation_id="a-flow",
            automation_name="Checkout Flow",
            failed_device_name=first.device_name,
            error_reason="WebDriver session lost (404)",
        )
        self.assertIsNotNone(replacement)
        self.assertNotEqual(replacement.device_name, first.device_name)
        self.assertNotEqual(replacement.manufacturer, first.manufacturer)

        history = self.engine.list_assignments(limit=10)
        statuses = {h.device_name: h.status for h in history}
        self.assertEqual(statuses.get(first.device_name), "DISCONNECTED")
        self.assertEqual(statuses.get(replacement.device_name), "ASSIGNED")


if __name__ == "__main__":
    unittest.main()
