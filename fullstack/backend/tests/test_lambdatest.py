import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.lambdatest_service import (  # noqa: E402
    build_real_android_capabilities,
    extract_eligible_android_devices,
    redact_lt_secrets,
    validate_authorized_url,
    validate_test_ad_url,
)


class LambdaTestServiceTests(unittest.TestCase):
    def test_capabilities_disable_screenshots_and_video(self) -> None:
        caps = build_real_android_capabilities("Galaxy S24", "14", "Ad QA Cycle 1")
        lt = caps["capabilities"]["alwaysMatch"]["lt:options"]
        self.assertTrue(lt["isRealMobile"])
        self.assertEqual(lt["browserName"], "Chrome")
        self.assertEqual(lt["platformName"], "Android")
        self.assertFalse(lt["visual"])
        self.assertFalse(lt["video"])

    def test_redact_credentials(self) -> None:
        raw = "Error using alice_lt:super_secret_key and Basic YWxpY2U6c2VjcmV0 on https://alice_lt:super_secret_key@mobile-hub.lambdatest.com"
        safe = redact_lt_secrets(raw, username="alice_lt", access_key="super_secret_key")
        self.assertNotIn("super_secret_key", safe)
        self.assertNotIn("alice_lt", safe)
        self.assertNotIn("YWxpY2U6c2VjcmV0", safe)

    def test_extract_android_devices_filters_busy_and_ios(self) -> None:
        sample = {
            "android": [
                {"deviceName": "Pixel 7", "os": "android", "os_version": ["13", "14"], "isAvailable": True},
                {"deviceName": "Galaxy S23", "os": "android", "os_version": ["14"], "status": "busy"},
                {"deviceName": "iPhone 14", "os": "ios", "os_version": ["16"]},
            ]
        }
        devices = extract_eligible_android_devices(sample, preferred_os_version="14")
        self.assertEqual(len(devices), 1)
        self.assertEqual(devices[0]["deviceName"], "Pixel 7")
        self.assertEqual(devices[0]["platformVersion"], "14")

    def test_validate_urls_and_block_third_party_test_ad_url(self) -> None:
        self.assertEqual(validate_authorized_url("example.com"), "https://example.com")
        with self.assertRaises(ValueError):
            validate_authorized_url("http://169.254.169.254/latest/meta-data")
        with self.assertRaises(ValueError):
            validate_test_ad_url("https://securepubads.g.doubleclick.net/tag/js/gpt.js")
        self.assertEqual(
            validate_test_ad_url("https://staging.example.com/test-ad.html"),
            "https://staging.example.com/test-ad.html",
        )


if __name__ == "__main__":
    unittest.main()
