package com.openautolink.app.ui.settings

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Source contracts only: these do not render Compose or prove tablet behavior. */
class CarPlaySettingsPlacementTest {
    @Test fun videoEditorBelongsOnlyToExistingVideoTabAndIsGated() {
        val screen = source("SettingsScreen.kt")
        val editor = source("CarPlaySettings.kt")
        assertPlacement(screen, editor)
    }

    @Test fun placementContractRejectsConnectionAndDisplayVideoEditors() {
        val screen = source("SettingsScreen.kt")
        val editor = source("CarPlaySettings.kt")
        for (tab in listOf("ConnectionTab", "DisplayTab")) {
            val start = screen.indexOf("private fun $tab(")
            val body = screen.indexOf('{', start)
            val mutated = screen.substring(0, body + 1) + "\nCarPlayVideoSettingsSection(viewModel)\n" + screen.substring(body + 1)
            assertRejected { assertPlacement(mutated, editor) }
        }
        assertRejected { assertPlacement(screen, editor.replace("if (!settings.enabled) return", "")) }
    }

    @Test fun sharedDisplayKeepsAppModeAndLabelsAndroidAutoOnlyLayout() {
        val display = function(source("SettingsScreen.kt"), "DisplayTab")
        assertTrue(display.contains("SectionHeader(\"Display coverage\")"))
        assertTrue(display.contains("viewModel.updateDisplayMode(mode.key)"))
        assertTrue("Drive side is not a CarPlay layout control", display.contains("SectionHeader(\"Android Auto Drive Side\")"))
        assertTrue("Protocol-only features must be labelled", display.contains("SectionHeader(\"Android Auto Features\")"))
    }

    @Test fun videoDraftCopiesOnlyVideoFieldsAndNeverWritesPassword() {
        val editor = function(source("CarPlaySettings.kt"), "CarPlayVideoSettingsSection")
        assertVideoSave(editor)
        assertRejected { assertVideoSave(editor + "\nviewModel.updateCarPlayPassword(\"\")") }
        assertRejected { assertVideoSave(editor + "\ncopy(phoneAddress = \"\")") }
    }

    @Test fun existingTabsUseProtocolGroupsAndAlwaysVisibleHelp() {
        val screen = source("SettingsScreen.kt")
        val editor = source("CarPlaySettings.kt")
        val connection = function(screen, "ConnectionTab")
        val display = function(screen, "DisplayTab")
        val video = function(screen, "VideoTab")
        assertTrue(function(screen, "ConnectionEssentials").contains("Android Auto: plug in your Android phone with a data cable."))
        assertTrue(function(screen, "AndroidAutoAdvancedSettings").contains("Text(\"Android Auto\""))
        assertTrue(video.contains("SectionHeader(\"Android Auto\")"))
        assertTrue(display.indexOf("SectionHeader(\"Shared\")") in 0 until display.indexOf("SectionHeader(\"Display coverage\")"))
        assertTrue(display.indexOf("SectionHeader(\"Keep controls visible\")") in 0 until display.indexOf("SectionHeader(\"AA Display Density (DPI)\")"))
        assertTrue(display.contains("SectionHeader(\"AA Display Density (DPI)\")"))
        assertFalse(video.contains("SectionHeader(\"AA Display Density (DPI)\")"))
        assertTrue(display.contains("SectionHeader(\"Video fit\")"))
        assertFalse(video.contains("SectionHeader(\"Video fit\")"))
        assertTrue(editor.contains("Text(\"CarPlay\""))
        assertTrue(editor.contains("SectionHeader(\"CarPlay\")"))
        assertTrue(function(screen, "ConnectionEssentials").contains("SettingsHelp("))
        assertTrue(video.contains("SettingsHelp("))
        assertTrue(editor.contains("SettingsHelp("))
        val help = function(screen, "SettingsHelp")
        assertTrue(help.contains("Text("))
        assertFalse("Supporting help is intentionally always visible", help.contains("if (expanded)"))
        assertFalse(help.contains("mutableStateOf(false)"))
        val advanced = function(editor, "CarPlayConnectionAdvanced")
        val manual = function(editor, "CarPlayManualNetwork")
        val essentials = function(editor, "CarPlayConnectionEssentials")
        assertTrue(advanced.indexOf("if (wireless)") in 0 until advanced.indexOf("CarPlayManualNetwork("))
        for (field in listOf("interfaceName", "networkFamily", "localAddress", "apFrequencyMhz", "apSecurity")) {
            assertTrue("$field must remain in Advanced", manual.contains("draft.$field"))
            assertFalse(essentials.contains("draft.$field"))
        }
        assertTrue("A required phone IP must be reachable outside Advanced",
            essentials.contains("if (draft.sharedWifiOverride) CarPlayPhoneIp("))
        assertTrue(manual.contains("if (!draft.sharedWifiOverride) {\n        CarPlayPhoneIp("))
        assertTrue(manual.contains("viewModel.updateCarPlayDraft"))
        val credentials = function(editor, "CarPlayScopedNetworkCredentials")
        assertTrue(credentials.contains("viewModel.updateCarPlayPassword"))
        assertFalse(credentials.contains("rememberSaveable"))
    }

    @Test fun carPlayUiScaleBelongsOnlyToDisplayAndKeepsVideoAndPassword() {
        val screen = source("SettingsScreen.kt")
        val editor = source("CarPlaySettings.kt")
        assertTrue(function(screen, "DisplayTab").contains("CarPlayDisplaySettingsSection(viewModel, onNavigateToCarPlaySafeAreaEditor)"))
        assertFalse(function(screen, "ConnectionTab").contains("CarPlayDisplaySettingsSection("))
        assertFalse(function(screen, "VideoTab").contains("CarPlayDisplaySettingsSection("))
        val display = function(editor, "CarPlayDisplaySettingsSection")
        assertTrue(display.indexOf("if (!settings.enabled) return") in 0 until display.indexOf("SectionHeader("))
        assertTrue(display.contains("valueRange = 100f..400f"))
        assertTrue(display.contains("steps = 0"))
        assertTrue(display.contains("viewModel.updateCarPlayDraft { it.copy(widthPhysicalMm = sliderWidthMm).copy(physicalWidthDraft = null) }"))
        assertFalse(display.contains("copy(resolution"))
        assertFalse(display.contains("copy(fps"))
        assertTrue(display.contains("CarPlay UI scale"))
        assertTrue(display.contains("SettingsHelp("))
    }

    @Test fun autoScaleUsesSharedDraftAndDisablesOnlyManualWidth() {
        val display = function(source("CarPlaySettings.kt"), "CarPlayDisplaySettingsSection")
        assertTrue(display.contains("it.copy(autoScale = automatic)"))
        assertTrue(display.contains("enabled = !saving && !settings.autoScale"))
        assertTrue(display.contains("Auto sizing"))
        assertFalse(display.contains("saveCarPlaySettings"))
    }

    @Test fun statusOverrideIsOptionalAndReplacesOnlyLegacyStatus() {
        val screen = source("SettingsScreen.kt")
        val settings = function(screen, "SettingsScreen")
        val status = function(screen, "ConnectionStatusBar")
        assertTrue(settings.contains("activeProtocolStatus: String? = null"))
        val content = function(screen, "SettingsScreenContent")
        assertTrue(settings.contains("SettingsScreenContent(viewModel, sessionState, onSaveAndConnect, onBack,"))
        assertTrue(settings.contains("onNavigateToCarPlaySafeAreaEditor, activeProtocolStatus, audioBindings, clusterBindings,"))
        assertTrue(settings.contains("clusterInitializationError, secondarySource, initialSecondaryDisplays,"))
        assertTrue(settings.contains("activeDirectionsProtocol, directionsPreviewIdle)"))
        assertTrue(settings.contains("directionsPreviewIdle: Boolean = false"))
        assertTrue(settings.contains("secondarySource: SecondaryDisplaysSource? = null"))
        assertTrue(content.contains("clusterInitializationError: String?"))
        assertTrue(content.contains("secondarySource: SecondaryDisplaysSource?"))
        assertTrue(content.contains("activeProtocolStatus = activeProtocolStatus"))
        assertTrue(status.contains("val statusText = activeProtocolStatus ?: when (sessionState)"))
        assertTrue(status.contains("if (activeProtocolStatus != null)"))
        assertTrue(status.contains("onClick = onSaveAndConnect"))
        assertTrue(status.contains("SessionState.IDLE -> \"Disconnected\""))
    }

    @Test fun everyPresetAndCustomVideoCandidateRequiresExactLocalDecoderReceipt() {
        val video = function(source("CarPlaySettings.kt"), "CarPlayVideoSettingsSection")
        assertTrue(video.contains("CarPlayDisplayPolicy.availableDisplays("))
        assertTrue(video.contains("CarPlayResolution.PRESETS.filter"))
        assertTrue(video.contains("availableDisplays.any { profile -> profile.resolution == resolution }"))
        assertTrue(video.contains("draft.displayRequest()"))
        assertTrue(video.contains("CarPlayDisplayPolicy.isQualified(request, probe)"))
        assertTrue(video.contains("if (!draft.usesWindowGeometry && !supportedProfile)"))
        assertTrue(video.contains("Local decoder support does not verify iPhone acceptance."))
        assertTrue(video.contains("CarPlayDisplayPolicy.isQualified(request.copy(fps = fps), probe)"))
        assertFalse(video.contains("experimental"))
    }

    private fun assertVideoSave(editor: String) {
        assertTrue("Video edits belong to the shared draft", editor.contains("viewModel.updateCarPlayDraft"))
        assertTrue(editor.contains("CarPlaySettingsUiPolicy.selectResolution(current, resolution.id, availableDisplays)"))
        assertTrue(editor.contains("it.copy(fps = fps, fpsDraft = null)"))
        assertFalse(editor.contains("phoneAddress ="))
        assertFalse(editor.contains("updateCarPlayPassword"))
        assertFalse(editor.contains("saveCarPlaySettings"))
        assertFalse(editor.contains("updateCarPlayEnabled"))
        assertFalse(editor.contains("PasswordVisualTransformation"))
        assertFalse(editor.contains("rememberSaveable"))
    }

    @Test fun oneGlobalCommitNoPerSectionButtonsAndNoSecretStateRestoration() {
        val editor = source("CarPlaySettings.kt")
        assertFalse(editor.contains("carPlayApply"))
        assertFalse(editor.contains("carPlayVideoApply"))
        assertFalse(editor.contains("carPlayDisplayApply"))
        assertFalse(editor.contains("viewModel.saveCarPlaySettings"))
        assertFalse(editor.contains("rememberSaveable"))
        assertFalse(editor.contains("Experimental CarPlay"))
        val vm = source("SettingsViewModel.kt")
        assertFalse(vm.contains("SavedStateHandle"))
        assertTrue(vm.contains("suspend fun commitCarPlaySettings(): Boolean"))
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        val nav = File(root, "app/src/main/java/com/openautolink/app/ui/navigation/AppNavHost.kt").readText()
        val save = function(nav, "rememberProductionSettingsSaveAction")
        assertEquals("Only the shared action owns the global transaction", 1,
            Regex("applySettingsAndRestart\\(").findAll(nav).count())
        assertTrue(save.contains("applySettingsAndRestart("))
        SettingsSaveSourceContract.assertContract(nav, vm)
        assertTrue(save.contains("projectionViewModel.reconnectAfterSettingsSave(settingsViewModel::saveAndReconnect)"))
        assertTrue(save.indexOf("settingsViewModel.commitSettings(commitClusterLayout)") <
            save.indexOf("projectionViewModel.reconnectAfterSettingsSave"))
        assertTrue(nav.contains("onSaveAndConnect = rememberProductionSettingsSaveAction(settingsViewModel, projectionViewModel, clusterBindings?.commitLayoutDraft, onBack)"))
        assertTrue(nav.contains("onSaveAndConnect = rememberProductionSettingsSaveAction(settingsViewModel, projectionViewModel, clusterBindings?.commitLayoutDraft) {"))
        assertTrue(nav.contains("CarPlay · video active"))
        val screen = function(source("SettingsScreen.kt"), "SettingsScreenContent")
        assertTrue(screen.contains("carPlaySettingsSaving"))
        assertTrue(screen.contains("carPlayApplyError"))
    }

    private fun assertPlacement(screen: String, editor: String) {
        val connection = function(screen, "ConnectionTab")
        val display = function(screen, "DisplayTab")
        val video = function(screen, "VideoTab")
        assertTrue("Connection retains setup", connection.contains("ConnectionEssentials("))
        assertTrue(function(screen, "ConnectionEssentials").contains("CarPlayConnectionEssentials("))
        assertTrue(function(screen, "AdvancedConnectionSettings").contains("CarPlayConnectionAdvanced("))
        assertTrue("Video tab must own CarPlay video editor", video.contains("CarPlayVideoSettingsSection(viewModel)"))
        assertFalse("Connection must not own video editor", connection.contains("CarPlayVideoSettingsSection("))
        assertFalse("Display must not own video editor", display.contains("CarPlayVideoSettingsSection("))
        val setup = function(editor, "CarPlayConnectionEssentials") + function(editor, "CarPlayConnectionAdvanced")
        assertFalse("Setup must not edit resolution", setup.contains("copy(resolution ="))
        assertFalse("Setup must not edit FPS", setup.contains("copy(fps ="))
        val carPlayVideo = function(editor, "CarPlayVideoSettingsSection")
        val gate = carPlayVideo.indexOf("if (!settings.enabled) return")
        assertTrue("Disabled CarPlay hides all video controls", gate >= 0 && gate < carPlayVideo.indexOf("SectionHeader("))
    }

    private fun assertRejected(block: () -> Unit) {
        try { block() } catch (_: AssertionError) { return }
        fail("Unsafe source mutation passed placement contract")
    }

    private fun function(source: String, name: String): String {
        val start = source.indexOf("fun $name(")
        assertTrue("Missing function $name", start >= 0)
        // Settings functions are top-level and end at the next top-level declaration.
        val end = Regex("(?m)^(?:@Composable|private fun |internal fun |fun )").find(source, start + 4)?.range?.first ?: source.length
        return source.substring(start, end)
    }

    private fun source(name: String): String {
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, "app/src/main/java/com/openautolink/app/ui/settings/$name").readText()
    }
}
