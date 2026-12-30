"""Source contracts for Play orientation declarations and the startup request."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

MAIN = Path(__file__).resolve().parents[1] / "main"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class PortraitOrientationContractTest(unittest.TestCase):
    def test_manifest_leaves_main_activity_orientation_to_system(self):
        manifest = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        activity = next(
            node for node in manifest.findall("./application/activity")
            if node.get(ANDROID + "name") == ".MainActivity"
        )
        self.assertIn(activity.get(ANDROID + "screenOrientation"), (None, "unspecified"))

    def test_manifest_declares_neither_orientation_required_for_play(self):
        manifest = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        for orientation in ("landscape", "portrait"):
            with self.subTest(orientation=orientation):
                features = [
                    node.get(ANDROID + "required") for node in manifest.findall("uses-feature")
                    if node.get(ANDROID + "name") == f"android.hardware.screen.{orientation}"
                ]
                self.assertEqual(["false"], features)

    def test_startup_landscape_request_requires_reported_landscape_support(self):
        source = (MAIN / "java/com/openautolink/app/MainActivity.kt").read_text(encoding="utf-8")
        startup = source.split("override fun onCreate(", 1)[1].split("private fun handleUserExit(", 1)[0]
        self.assertEqual(1, len(re.findall(r"\brequestedOrientation\s*=", startup)))
        self.assertRegex(
            startup,
            r"if\s*\(\s*packageManager\.hasSystemFeature\(PackageManager\.FEATURE_SCREEN_LANDSCAPE\)\s*\)\s*"
            r"\{\s*requestedOrientation\s*=\s*ActivityInfo\.SCREEN_ORIENTATION_SENSOR_LANDSCAPE\s*\}",
        )


if __name__ == "__main__":
    unittest.main()
