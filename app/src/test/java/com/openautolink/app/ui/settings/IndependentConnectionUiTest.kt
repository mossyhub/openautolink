package com.openautolink.app.ui.settings

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Source wiring contracts only, not rendered Compose or phone admission proof. */
class IndependentConnectionUiTest {
    @Test fun phoneModeAndStartupStageRealChoicesWithoutEditingProtocolTransportDirectly() {
        val screen = source("settings/SettingsScreen.kt")
        val connection = function(screen, "ConnectionTab")
        val choices = function(screen, "ConnectionChoices")
        assertTrue(connection.contains("PhoneProjectionMode.fromSaved(uiState.androidAutoEnabled, carPlaySettings.enabled)"))
        assertTrue(connection.contains("uiState.askAtStartup"))
        assertFalse(connection.contains("rememberSaveable"))
        assertTrue(choices.contains("PhoneProjectionMode.ANDROID_AUTO, \"Android Auto\""))
        assertTrue(choices.contains("PhoneProjectionMode.CARPLAY, \"CarPlay\""))
        assertTrue(choices.contains("PhoneProjectionMode.BOTH, \"Both\""))
        assertTrue(choices.contains("viewModel::updatePhoneProjectionMode"))
        assertTrue(choices.contains("viewModel::updateWiredOnly"))
        assertTrue(choices.contains("repeatSelection = savedUsbPath"))
        assertTrue(choices.contains("protocol == PhoneProjectionMode.BOTH && !wiredOnly"))
        assertTrue(choices.contains("viewModel::updateAskAtStartup"))
        for (forbidden in listOf("updateDirectTransport(", "updateCarPlayDraft(", "saveCarPlaySettings", "DIRECT_TRANSPORT_HOTSPOT", "Phone Hotspot")) {
            assertFalse(forbidden, (connection + choices).contains(forbidden))
        }
        val carPlay = function(source("settings/CarPlaySettings.kt"), "CarPlaySettingsSection")
        assertTrue(carPlay.contains("listOf(\"usb\" to \"USB\", \"wireless\" to \"Wireless\")"))
        assertTrue(carPlay.contains("selected = wiredMode == mode"))
        assertTrue(carPlay.contains("viewModel.updateCarPlayDraft { it.copy(connectionMode = mode) }"))
        assertTrue(carPlay.indexOf("Text(\"CarPlay connection\"") in 0 until carPlay.indexOf("if (!settings.enabled) return"))
        assertFalse(carPlay.contains("copy(enabled ="))
        assertFalse(carPlay.contains("updateDirectTransport"))
        assertFalse(carPlay.contains("saveCarPlaySettings"))
    }

    @Test fun wiredOnlyPreservesWirelessSetupAndHidesWirelessEssentials() {
        val screen = source("settings/SettingsScreen.kt")
        val connection = function(screen, "ConnectionTab")
        val choices = function(screen, "ConnectionChoices")
        val essentials = function(screen, "ConnectionEssentials")
        val advanced = function(screen, "AdvancedConnectionSettings")
        assertTrue(choices.contains("Only USB connections are allowed. Wireless setup is kept."))
        assertTrue(choices.contains("Tap Wireless & USB, then save"))
        assertTrue(connection.contains("val aaWireless = !wiredOnly && protocol.androidAuto"))
        assertTrue(connection.contains("val carPlayWireless = !wiredOnly && protocol.carPlay"))
        assertTrue(essentials.contains("if (aaWireless || carPlayWireless)"))
        assertTrue(essentials.contains("CommonWirelessNetworkSettings("))
        assertTrue(essentials.contains("if (carPlayWireless && loaded)"))
        assertTrue(essentials.contains("CarPlayConnectionEssentials("))
        assertTrue(advanced.contains("CarPlayConnectionAdvanced("))
        assertFalse(advanced.contains("CommonWirelessNetworkSettings("))
        val carPlay = source("settings/CarPlaySettings.kt")
        val wireless = function(carPlay, "CarPlayConnectionEssentials")
        assertTrue(wireless.indexOf("if (!wireless) return") in 0 until wireless.indexOf("Text(\"Paired iPhones\""))
        assertTrue(function(carPlay, "CarPlayConnectionAdvanced").contains("if (!wireless) CarPlayReceiverAddress("))
    }

    @Test fun commonPromptPassesExactGenerationBeforeEitherProtocolBranchAndKeepsParentEditor() {
        val projection = function(source("projection/ProjectionScreen.kt"), "ProjectionScreen")
        assertTrue(projection.contains("viewModel.usbHotPlugPrompt.collectAsStateWithLifecycle()"))
        assertTrue(projection.contains("if (!showSettings && !showDiagnostics && !showCarPlaySafeEditor)"))
        assertEquals(1, Regex("UsbHotPlugSwitchDialog\\(").findAll(projection).count())
        assertTrue(projection.indexOf("UsbHotPlugSwitchDialog(") in 0 until projection.indexOf("if (carPlayState.selected)"))
        assertTrue(projection.contains("viewModel.acceptUsbHotPlug(prompt.generation)"))
        assertTrue(projection.contains("viewModel.stayOnCurrentProjection(prompt.generation)"))
        assertTrue(projection.contains("key(prompt.generation)"))
        assertEquals(2, Regex("if \\(showCarPlaySafeEditor\\) carPlaySafeEditorOverlay").findAll(projection).count())
        assertTrue(projection.contains("ProjectionViewport(uiState.displayMode)"))
        assertTrue(Regex("ProjectionViewport\\(\\s*uiState\\.displayMode,\\s*Modifier\\.testTag\\(\"projectionScreen\"\\),\\s*androidAutoFullWidth = true").containsMatchIn(projection))
    }

    @Test fun switchDialogOnlyConfirmsAndDismissesAsStayWithoutSettingsOrPermissionMutation() {
        val screen = source("projection/ProjectionScreen.kt")
        val dialog = function(screen, "UsbHotPlugSwitchDialog")
        assertTrue(dialog.contains("prompt: com.openautolink.app.carplay.UsbHotPlugPrompt"))
        assertTrue(dialog.contains("onDismissRequest = onStay"))
        assertTrue(dialog.contains("onClick = onSwitch"))
        assertTrue(dialog.contains("onClick = onStay"))
        assertTrue(dialog.contains("Text(\"Switch\")"))
        assertTrue(dialog.contains("Text(\"Stay here\")"))
        assertTrue(dialog.contains("\${prompt.protocolLabel} for this connection?"))
        listOf("updateDirectTransport", "updateCarPlay", "setDirectTransport", ".launch(", "UsbConnectionManager", "returnToAndroidAuto")
            .forEach { assertFalse(it, dialog.contains(it)) }
        val failure = screen.substringBefore("Modifier.testTag(\"carPlayFailure\")").substringAfterLast("if (!showSettings")
        assertTrue(failure.contains("!showCarPlaySafeEditor && usbHotPlugPrompt == null && usbSwitchFailure == null"))
        assertTrue("A failed CarPlay attempt must not cover an active Android Auto session",
            failure.contains("uiState.sessionState !in setOf(SessionState.CONNECTED, SessionState.STREAMING)"))
        assertTrue(screen.contains("val showUsbPicker = carPlayState.failure == null && usbHotPlugPrompt == null && !showCarPlaySafeEditor &&"))
        assertTrue(screen.contains("UsbPickerVisibility.shouldShow("))
    }

    private fun function(text: String, name: String): String {
        val start = text.indexOf("fun $name(")
        assertTrue("Missing $name", start >= 0)
        val end = Regex("(?m)^(?:@Composable|private fun |internal fun |fun )").find(text, start + 4)?.range?.first ?: text.length
        return text.substring(start, end)
    }

    private fun source(path: String): String {
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, "app/src/main/java/com/openautolink/app/ui/$path").readText()
    }
}
