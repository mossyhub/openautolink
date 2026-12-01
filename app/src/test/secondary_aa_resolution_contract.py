"""Source wiring only; runtime offers and rendered settings have separate Kotlin tests."""

from pathlib import Path
import unittest

APP = Path(__file__).resolve().parents[1] / "main/java/com/openautolink/app"


class SecondaryAaResolutionContract(unittest.TestCase):
    def test_runtime_and_settings_share_1080p_default(self):
        policy = (APP / "secondary/AaSecondaryResolution.kt").read_text()
        runtime = (APP / "secondary/SecondaryOutputRuntime.kt").read_text()
        settings = (APP / "ui/settings/SecondaryDisplaysSettings.kt").read_text()
        attach = runtime.split("fun attach(receipt: SecondaryHostReceipt)", 1)[1]
        offer = attach.split("val baseMapping", 1)[0]
        picker = settings.split('testTag("secondaryAaResolutionGroup")', 1)[1].split(
            'testTag("secondaryCarPlayContentGroup")', 1
        )[0]
        self.assertIn("saved ?: FULL_HD", policy)
        self.assertIn("AaSecondaryResolution.requested(savedAaResolution)", offer)
        self.assertIn("else requested.select(videoDecoderProbe())", offer)
        self.assertIn("AaSecondaryResolution.requested(row.preference.aaResolution)", picker)
        self.assertIn("resolution == choice", picker)

    def test_resolution_picker_keeps_video_opt_in_and_saves_explicit_choice(self):
        settings = (APP / "ui/settings/SecondaryDisplaysSettings.kt").read_text()
        model = (APP / "secondary/SecondaryDisplayContracts.kt").read_text()
        self.assertIn("val enabled: Boolean = false", model)
        self.assertIn("val aaResolution: AaSecondaryResolution? = null", model)
        self.assertIn('ClusterSwitch("Driver-display video", video, editable, onVideoChange,', settings)
        self.assertIn("val video = selection.mode == ClusterDisplayMode.MAP_VIDEO", settings)
        picker = settings.split("if (video) {", 1)[1].split('testTag("secondaryCarPlayContentGroup")', 1)[0]
        self.assertIn('testTag("secondaryAaResolutionGroup")', picker)
        self.assertIn("onOutputChange(id) { it.copy(aaResolution = choice) }", picker)


if __name__ == "__main__":
    unittest.main()
