package com.openautolink.app.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Rule
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class)
class AudioSettingsProtocolScopeTest {
    @get:Rule val compose = createOalComposeRule()

    @Test fun diagnosticsRetainsRepairWithoutDuplicatingProductionCallPreferences() {
        compose.setContent { MaterialTheme { ManagedTelecomPanel() } }
        compose.onNodeWithTag("telecomEnabled").assertDoesNotExist()
        compose.onNodeWithTag("telecomControlsEnabled").assertDoesNotExist()
        compose.onNodeWithTag("telecomRingtoneOnly").assertDoesNotExist()
        compose.onNodeWithTag("telecomInspect").assertExists()
        compose.onNodeWithTag("telecomCleanup").assertExists()
    }

    @Test fun failedAudioWriteIsVisibleInsteadOfReportedSaved() {
        val real = com.openautolink.app.data.AppPreferences.getInstance(RuntimeEnvironment.getApplication())
        kotlinx.coroutines.runBlocking { real.setMicSource("car") }
        val failing = io.mockk.spyk(real)
        io.mockk.coEvery { failing.setMicSource(any()) } throws java.io.IOException("private storage path")
        io.mockk.mockkObject(com.openautolink.app.data.AppPreferences.Companion)
        io.mockk.every { com.openautolink.app.data.AppPreferences.getInstance(any()) } returns failing
        try {
            val vm = SettingsViewModel(RuntimeEnvironment.getApplication())
            compose.setContent { MaterialTheme { SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm) } }
            compose.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); vm.settingsState.value.micSource == "car" }
            compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
            compose.onNodeWithTag("micSource_phone").performScrollTo().performClick()
            compose.onNodeWithText("Audio settings could not be saved. Try again.").assertExists()
            compose.onNodeWithTag("micSource_car").assertIsSelected()
            compose.onNodeWithText("private storage path", substring = true).assertDoesNotExist()
        } finally { io.mockk.unmockkObject(com.openautolink.app.data.AppPreferences.Companion) }
    }

    @Test fun audioSaveNeverCommitsOrDiscardsAnInvalidVideoDraft() {
        val prefs = com.openautolink.app.data.AppPreferences.getInstance(RuntimeEnvironment.getApplication())
        kotlinx.coroutines.runBlocking { prefs.setMicSource("car") }
        val vm = SettingsViewModel(RuntimeEnvironment.getApplication())
        compose.setContent { MaterialTheme { SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm) } }
        compose.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); vm.carPlaySettingsLoaded.value && vm.settingsState.value.micSource == "car" }
        val stored = kotlinx.coroutines.runBlocking { prefs.carPlaySettings.first() }
        compose.runOnIdle { vm.updateCarPlayDraft { it.copy(widthDraft = "invalid") } }
        compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("micSource_phone").performScrollTo().performClick()
        // DataStore's edit transform resumes on its caller's Main dispatcher after IO.
        // Drain that actual paused Robolectric looper on each observation, not just before IO.
        compose.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            kotlinx.coroutines.runBlocking { prefs.micSource.first() } == "phone" && vm.settingsState.value.micSource == "phone"
        }
        compose.waitForIdle()
        compose.onNodeWithTag("micSource_phone").assertIsSelected()
        org.junit.Assert.assertEquals("invalid", vm.carPlaySettings.value.widthDraft)
        org.junit.Assert.assertEquals(stored, kotlinx.coroutines.runBlocking { prefs.carPlaySettings.first() })
        compose.onNodeWithTag("settingsTab_VIDEO").performClick()
        compose.onNodeWithTag("saveAndConnectButton").assertExists()
        org.junit.Assert.assertEquals("invalid", vm.carPlaySettings.value.widthDraft)
        kotlinx.coroutines.runBlocking { prefs.setMicSource("car") }
    }

    @Test fun hotspotAudioAutosavesOnlyTheRouteAndStaysScopedToCarHotspot() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = com.openautolink.app.data.AppPreferences.getInstance(app)
        val stored = com.openautolink.app.data.CarPlaySettings(enabled = true, connectionMode = "wireless",
            hotspotBluetoothAudio = false, phoneAddress = "02:11:22:33:44:55")
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(stored) }
        val vm = SettingsViewModel(app)
        var reconnects = 0
        compose.setContent { MaterialTheme { SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm,
            onSaveAndConnect = { reconnects++ }) } }
        compose.waitUntil(5000) { vm.carPlaySettingsLoaded.value && vm.carPlaySettings.value.connectionMode == "wireless" }
        compose.runOnIdle { vm.updateCarPlayDraft { it.copy(widthDraft = "invalid") } }
        compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("saveAndConnectButton").assertIsDisplayed()
        compose.onNodeWithTag("hotspotCarPlayAudio").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("hotspotBluetoothAudio").performScrollTo().performClick()
        fun waitFor(predicate: () -> Boolean) = compose.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            predicate()
        }
        waitFor { vm.carPlaySettings.value.hotspotBluetoothAudio }
        compose.onNodeWithTag("hotspotBluetoothAudio").assertIsSelected()
        compose.onNodeWithText("CarPlay audio and microphone are off", substring = true).performScrollTo().assertIsDisplayed()
        org.junit.Assert.assertEquals(stored.copy(hotspotBluetoothAudio = true), kotlinx.coroutines.runBlocking { prefs.carPlaySettings.first() })
        org.junit.Assert.assertEquals("invalid", vm.carPlaySettings.value.widthDraft)
        compose.runOnIdle { org.junit.Assert.assertEquals(0, reconnects) }
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(stored.copy(sharedWifiOverride = true)) }
        waitFor { vm.carPlaySettings.value.sharedWifiOverride }
        compose.onNodeWithTag("hotspotBluetoothAudio").assertDoesNotExist()
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(stored.copy(connectionMode = "usb")) }
        waitFor { vm.carPlaySettings.value.connectionMode == "usb" }
        compose.onNodeWithTag("hotspotBluetoothAudio").assertDoesNotExist()
    }

    @Test fun retiredPlayingStatusControlIsAbsentButAudioSaveAndHotspotRoutingRemain() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = com.openautolink.app.data.AppPreferences.getInstance(app)
        val saved = com.openautolink.app.data.CarPlaySettings(enabled = true, connectionMode = "usb")
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(saved) }
        val vm = SettingsViewModel(app)
        compose.setContent { MaterialTheme { SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm) } }
        fun waitFor(predicate: () -> Boolean) = compose.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            predicate()
        }
        waitFor { vm.carPlaySettingsLoaded.value && vm.carPlaySettings.value.connectionMode == "usb" }
        compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("hideCarPlayPlayingStatus").assertDoesNotExist()
        compose.onNodeWithText("Hide CarPlay playing status").assertDoesNotExist()
        compose.onNodeWithTag("saveAndConnectButton").assertIsDisplayed()
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(saved.copy(connectionMode = "wireless")) }
        waitFor { vm.carPlaySettings.value.connectionMode == "wireless" }
        compose.onNodeWithTag("hotspotCarPlayAudio").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("hotspotBluetoothAudio").assertExists()
        compose.onNodeWithTag("hideCarPlayPlayingStatus").assertDoesNotExist()
    }

    @Test fun bufferedAudioChoiceAutosavesWithoutDraftCommitAndHidesUnderBluetoothFallback() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = com.openautolink.app.data.AppPreferences.getInstance(app)
        val stored = com.openautolink.app.data.CarPlaySettings(enabled = true, connectionMode = "wireless",
            hotspotBluetoothAudio = false, phoneAddress = "02:11:22:33:44:55")
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(stored) }
        val vm = SettingsViewModel(app)
        var reconnects = 0
        compose.setContent { MaterialTheme { SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm,
            onSaveAndConnect = { reconnects++ }) } }
        fun waitFor(predicate: () -> Boolean) = compose.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            predicate()
        }
        waitFor { vm.carPlaySettingsLoaded.value && vm.carPlaySettings.value.connectionMode == "wireless" }
        compose.runOnIdle { vm.updateCarPlayDraft { it.copy(widthDraft = "invalid") } }
        compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("carPlayBufferedAudioOn").assertDoesNotExist()
        compose.onNodeWithTag("advancedCarPlayAudio").performScrollTo().performClick()
        compose.onNodeWithTag("carPlayBufferedAudioOn").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("carPlayBufferedAudioOff").performScrollTo().performClick()
        waitFor { !kotlinx.coroutines.runBlocking { prefs.carPlaySettings.first().bufferedAudio } }
        compose.onNodeWithTag("carPlayBufferedAudioOff").assertIsSelected()
        org.junit.Assert.assertEquals("invalid", vm.carPlaySettings.value.widthDraft)
        compose.runOnIdle { org.junit.Assert.assertEquals(0, reconnects) }
        // Bluetooth fallback, shared Wi-Fi, and wired-only sessions do not expose this control.
        compose.onNodeWithTag("hotspotBluetoothAudio").performScrollTo().performClick()
        waitFor { vm.carPlaySettings.value.hotspotBluetoothAudio }
        compose.onNodeWithTag("advancedCarPlayAudio").assertDoesNotExist()
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(stored.copy(sharedWifiOverride = true)) }
        waitFor { vm.carPlaySettings.value.sharedWifiOverride }
        compose.onNodeWithTag("advancedCarPlayAudio").assertDoesNotExist()
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(stored.copy(connectionMode = "usb")) }
        waitFor { vm.carPlaySettings.value.connectionMode == "usb" }
        compose.onNodeWithTag("advancedCarPlayAudio").assertDoesNotExist()
    }

    @Test fun audioOffersTheSameExplicitSaveActionAsOtherTabs() {
        val vm = SettingsViewModel(RuntimeEnvironment.getApplication())
        var saves = 0
        compose.setContent { MaterialTheme { SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm,
            onSaveAndConnect = { saves++ }) } }
        compose.waitUntil(5000) { vm.carPlaySettingsLoaded.value && vm.clusterLoaded.value }
        compose.onNodeWithTag("saveAndConnectButton").assertExists()
        compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("saveAndConnectButton").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, saves) }
        compose.onNodeWithText("Android Auto", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Assistant microphone").assertExists()
        compose.onAllNodesWithText("CarPlay", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("CarPlay calls").performScrollTo().assertExists()
        compose.onNodeWithTag("callHandler_CARPLAY").assertExists()
        compose.onNodeWithTag("settingsTab_VIDEO").performClick()
        compose.onNodeWithTag("saveAndConnectButton").assertExists()
    }
}
