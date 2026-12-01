"""Source wiring guard only; rendered behavior is in SettingsVersionInfoTest.

Run: python -m unittest discover -s app/src/test -p settings_version_info_contract.py
"""
from pathlib import Path
import re
import unittest

SETTINGS = Path(__file__).resolve().parents[2] / "src/main/java/com/openautolink/app/ui/settings"


def info_is_in_connection_footer(source):
    # Bound to the actual panel, not a similarly named preview/helper or fixed header.
    if source.count("SettingsVersionInfo()") != 1:
        return False
    connection = source.split("private fun ConnectionTab(", 1)[1].split("\n@Composable", 1)[0]
    return re.search(
        r'\.testTag\("connectionPanelScroll"\)\.verticalScroll\(\w+\)'
        r'.*?ConnectionEssentials\(.*?\n\s*HorizontalDivider\(\)\s*\n\s*SettingsVersionInfo\(\)'
        r'\s*\n\s*SupportOpenAutoLink\(\)',
        connection, re.S,
    ) is not None


class SettingsVersionInfoContract(unittest.TestCase):
    def test_initial_connection_page_keeps_version_info_in_scrollable_footer(self):
        source = (SETTINGS / "SettingsScreen.kt").read_text()
        self.assertIn("if (initialSecondaryDisplays) SettingsTab.INSTRUMENT_CLUSTER else SettingsTab.CONNECTION", source)
        self.assertIn("SettingsTab.CONNECTION -> ConnectionTab(", source)
        self.assertTrue(info_is_in_connection_footer(source), "Info belongs below setup inside the Connection viewport")

    def test_wiring_guard_rejects_missing_early_or_non_scroll_info(self):
        fixture = """private fun ConnectionTab() {
    Column(Modifier.testTag("connectionPanelScroll").verticalScroll(scroll)) {
        ConnectionEssentials()
        HorizontalDivider()
        SettingsVersionInfo()
        SupportOpenAutoLink()
    }
}"""
        self.assertTrue(info_is_in_connection_footer(fixture))
        for mutation in (
            fixture.replace("SettingsVersionInfo()", ""),
            fixture.replace(".verticalScroll(scroll)", ""),
            fixture.replace("SettingsVersionInfo()", "").replace("ConnectionEssentials()", "SettingsVersionInfo()\nConnectionEssentials()"),
            fixture.replace("SettingsVersionInfo()", "if (false) { SettingsVersionInfo() }"),
        ):
            self.assertFalse(info_is_in_connection_footer(mutation))


if __name__ == "__main__":
    unittest.main()
