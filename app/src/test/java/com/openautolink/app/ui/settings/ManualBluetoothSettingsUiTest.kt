package com.openautolink.app.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.ui.testing.createOalComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import io.mockk.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], qualifiers = "w1000dp-h1000dp-mdpi")
class ManualBluetoothSettingsUiTest {
    @get:Rule val compose = createOalComposeRule()
    @Test fun singleSharedFieldRendersForUsbAndWirelessWithoutOpeningAdvanced() {
        val vm = mockk<SettingsViewModel>(relaxed = true)
        val settings = MutableStateFlow(CarPlaySettings(receiverAddress = "AA:BB:CC:DD:EE:10"))
        every { vm.wiredOnly } returns MutableStateFlow(false)
        every { vm.carPlaySettings } returns settings
        every { vm.carPlayPhones } returns MutableStateFlow(emptyList())
        every { vm.carPlayIdentityReady } returns MutableStateFlow(false)
        every { vm.carPlayPasswordSaved } returns MutableStateFlow(false)
        every { vm.carPlaySettingsStatus } returns MutableStateFlow("")
        every { vm.carPlaySettingsSaving } returns MutableStateFlow(false)
        every { vm.carPlaySettingsLoaded } returns MutableStateFlow(true)
        every { vm.carPlayCredentialImportBusy } returns MutableStateFlow(false)
        every { vm.carPlayCredentialImportStatus } returns MutableStateFlow("")
        every { vm.pendingCarPlayPassword() } returns null
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { CarPlaySettingsSection(vm) } } }
        for (mode in listOf("usb", "wireless", "usb")) {
            compose.runOnIdle { settings.value = settings.value.copy(connectionMode = mode) }
            val requirement = if (mode == "wireless") "required" else "optional"
            compose.onAllNodesWithTag("carPlayReceiverAddressField").assertCountEquals(1)
            compose.onNodeWithText("Head unit Bluetooth MAC ($requirement)").performScrollTo().assertIsDisplayed()
            compose.onNode(hasSetTextAction() and hasText("AA:BB:CC:DD:EE:10")).performScrollTo().assertIsDisplayed()
        }
        verify(exactly = 0) { vm.updateBtMacOverride(any()) }
    }
    @Test fun wirelessConnectionSettingsDoNotContainTheCarPlayAudioRoute() {
        val vm = mockk<SettingsViewModel>(relaxed = true)
        val settings = MutableStateFlow(CarPlaySettings(connectionMode = "wireless"))
        every { vm.wiredOnly } returns MutableStateFlow(false)
        every { vm.carPlaySettings } returns settings
        every { vm.carPlayPhones } returns MutableStateFlow(emptyList())
        every { vm.carPlayIdentityReady } returns MutableStateFlow(false)
        every { vm.carPlayPasswordSaved } returns MutableStateFlow(false)
        every { vm.carPlaySettingsStatus } returns MutableStateFlow("")
        every { vm.carPlaySettingsSaving } returns MutableStateFlow(false)
        every { vm.carPlaySettingsLoaded } returns MutableStateFlow(true)
        every { vm.carPlayCredentialImportBusy } returns MutableStateFlow(false)
        every { vm.carPlayCredentialImportStatus } returns MutableStateFlow("")
        every { vm.pendingCarPlayPassword() } returns null
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { CarPlaySettingsSection(vm) } } }
        compose.onNodeWithTag("carPlayBluetoothSettings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("carPlayPhone").assertDoesNotExist()
        compose.onNodeWithTag("hideCarPlayPlayingStatus").assertDoesNotExist()
        compose.onNodeWithTag("hotspotBluetoothAudio").assertDoesNotExist()
        compose.onNodeWithTag("hotspotCarPlayAudio").assertDoesNotExist()
        verify(exactly = 0) { vm.updateCarPlayDraft(any()) }
    }

    @Test fun oneFieldDefinitionIsUsedByWirelessEssentialsAndWiredAdvanced() {
        val root = generateSequence(File(System.getProperty("user.dir")!!)) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        val source = File(root, "app/src/main/java/com/openautolink/app/ui/settings/CarPlaySettings.kt").readText()
        assertEquals(1, Regex("testTag\\(\"carPlayReceiverAddressField\"\\)").findAll(source).count())
        val essentials = source.substringAfter("internal fun CarPlayConnectionEssentials(").substringBefore("internal fun ConnectionBluetoothSettings(")
        val advanced = source.substringAfter("internal fun CarPlayConnectionAdvanced(").substringBefore("private fun CarPlayReceiverAddress(")
        assertTrue(essentials.contains("CarPlayReceiverAddress(viewModel, draft, wireless = true"))
        assertTrue(advanced.contains("if (!wireless) CarPlayReceiverAddress(viewModel, draft, wireless = false"))
        assertTrue(source.contains("Settings app → System → About"))
        assertTrue(source.contains("not the phone address or Wi-Fi BSSID"))
    }
}
