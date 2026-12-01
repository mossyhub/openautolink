"""Source UI contracts only; not rendered Compose or physical phone proof.

Run with python3 app/src/test/independent_connection_ui_contract.py -v.
These can run during backend development without replacing production APIs.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
UI = ROOT / "app/src/main/java/com/openautolink/app/ui"


def source(path):
    return (UI / path).read_text()


def function(text, name):
    start = text.index(f"fun {name}(")
    # Top-level Compose declarations delimit these UI functions.
    end = re.search(r"(?m)^(?:@Composable|private fun |internal fun |fun )", text[start + 4:])
    return text[start:start + 4 + end.start()] if end else text[start:]


class IndependentConnectionUiContract(unittest.TestCase):
    def test_adaptive_panel_keeps_draft_choices_and_one_content_scroll(self):
        screen = source("settings/SettingsScreen.kt")
        connection = function(screen, "ConnectionTab")
        self.assertEqual(1, connection.count('.verticalScroll('))
        self.assertIn('testTag("connectionChoices")', connection)
        self.assertIn('testTag("connectionEssentials")', connection)
        self.assertIn('LocalDensity.current.fontScale', connection)
        choices = function(screen, "ConnectionChoices")
        self.assertIn('PhoneProjectionMode.fromSaved(uiState.androidAutoEnabled, carPlaySettings.enabled)', connection)
        self.assertIn('viewModel::updatePhoneProjectionMode', choices)
        self.assertIn('viewModel::updateWiredOnly', choices)
        self.assertIn('protocol == PhoneProjectionMode.BOTH && !wiredOnly', choices)
        self.assertIn('viewModel::updateAskAtStartup', choices)
        self.assertNotIn('updateDirectTransport(', connection + choices)


    def test_required_wireless_fields_do_not_depend_on_advanced(self):
        screen = source("settings/SettingsScreen.kt")
        carplay = source("settings/CarPlaySettings.kt")
        self.assertIn('fun ConnectionEssentials(', screen)
        essentials = function(screen, "ConnectionEssentials")
        advanced = function(screen, "AdvancedConnectionSettings")
        self.assertIn('CommonWirelessNetworkSettings(', essentials)
        self.assertIn('CarPlayConnectionEssentials(', essentials)
        self.assertNotIn('CommonWirelessNetworkSettings(', advanced)
        self.assertIn('CarPlayConnectionAdvanced(', advanced)
        self.assertIn('CarPlayReceiverAddress(', function(carplay, 'CarPlayConnectionEssentials'))
        self.assertIn('if (!wireless) CarPlayReceiverAddress(', function(carplay, 'CarPlayConnectionAdvanced'))
        self.assertEqual(1, screen.count('testTag("advancedConnection")'))
        self.assertNotIn('testTag("carPlayAdvancedNetwork")', carplay)

    def test_usb_confirmation_has_priority_over_other_connection_modals(self):
        projection = function(source("projection/ProjectionScreen.kt"), "ProjectionScreen")
        failure = projection.split('carPlayState.failure?.let { failure', 1)[0].rsplit('if (!showSettings', 1)[1]
        guard = " ".join(failure.split())
        self.assertEqual(
            '&& !showDiagnostics && !showCarPlaySafeEditor && usbHotPlugPrompt == null && '
            'usbSwitchFailure == null && (carPlayState.selected || uiState.sessionState !in '
            'setOf(SessionState.CONNECTED, SessionState.STREAMING)))', guard,
            'CarPlay failure must not cover USB recovery or active Android Auto',
        )
        picker = projection.split('val showUsbPicker =', 1)[1].split('LaunchedEffect', 1)[0]
        self.assertIn('usbHotPlugPrompt == null &&', picker,
                      'Existing USB picker must not compete with the confirmation')
        self.assertIn('UsbPickerVisibility.shouldShow(', picker)
        self.assertIn('carPlayState.failure == null', picker,
                      'Picker must not mask the original failure guidance after automatic restoration')
        self.assertIn('!viewModel.isUsbCarPlayRecoveryBlocked(it)', picker,
                      'Acknowledging failure must not reopen a fenced attachment picker')

    def test_wired_timeout_does_not_offer_an_impossible_same_attachment_retry(self):
        projection = function(source("projection/ProjectionScreen.kt"), "ProjectionScreen")
        dialog = projection.split('testTag("carPlayFailure")', 1)[1].split('if (showWirelessSwitch', 1)[0]
        self.assertIn('val wiredFailure = failure.kind.name.startsWith("USB_")', projection)
        self.assertIn('val retry = !wiredFailure && savedWirelessIphoneAvailable', dialog)
        self.assertIn('if (retry) connectSavedIphone() else showSettings = true', dialog)

    def test_usb_confirmation_is_common_to_both_projection_branches(self):
        screen = source("projection/ProjectionScreen.kt")
        projection = function(screen, "ProjectionScreen")
        self.assertIn('viewModel.usbHotPlugPrompt.collectAsStateWithLifecycle()', projection)
        self.assertIn('if (!showSettings && !showDiagnostics && !showCarPlaySafeEditor)', projection)
        self.assertEqual(1, projection.count('UsbHotPlugSwitchDialog('))
        self.assertLess(projection.index('UsbHotPlugSwitchDialog('), projection.index('if (carPlayState.selected)'))
        self.assertIn('viewModel.acceptUsbHotPlug(prompt.generation)', projection)
        self.assertIn('viewModel.stayOnCurrentProjection(prompt.generation)', projection)
        dialog = function(screen, "UsbHotPlugSwitchDialog")
        self.assertIn('prompt: com.openautolink.app.carplay.UsbHotPlugPrompt', dialog)
        self.assertIn('onDismissRequest = onStay', dialog)
        self.assertIn('onClick = onSwitch', dialog)
        self.assertIn('onClick = onStay', dialog)
        self.assertIn('Text("Switch")', dialog)
        self.assertIn('Text("Stay here")', dialog)
        self.assertIn('${prompt.protocolLabel} for this connection?', dialog)
        for forbidden in ('updateDirectTransport', 'updateCarPlay', 'setDirectTransport', '.launch(', 'UsbConnectionManager', 'returnToAndroidAuto'):
            self.assertNotIn(forbidden, dialog)


if __name__ == "__main__":
    unittest.main()
