package com.openautolink.app.ui.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.data.PhoneProjectionMode
import com.openautolink.app.data.WirelessPortSettings
import com.openautolink.app.ui.testing.createOalComposeRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Exercises the production Compose screen; mocks the ViewModel boundary, not layouts or controls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class, qualifiers = "w1200dp-h640dp-land-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class ConnectionSetupUiTest {
    @get:Rule val compose = createOalComposeRule()

    private val aa = MutableStateFlow(SettingsUiState(directTransport = AppPreferences.DIRECT_TRANSPORT_WPP, wppBssid = "aa:bb:cc:dd:ee:ff"))
    private val carPlay = MutableStateFlow(CarPlaySettings(enabled = true, connectionMode = "usb"))

    private val wiredOnly = MutableStateFlow(false)
    private val commonWifiSsid = MutableStateFlow("saved-network")
    private val commonWifiReady = MutableStateFlow(true)
    private val carPlaySaving = MutableStateFlow(false)
    private var saves = 0
    private var root: View? = null
    private val vm = mockk<SettingsViewModel>(relaxed = true).also {
        every { it.settingsState } returns aa
        every { it.wirelessPorts } returns MutableStateFlow(WirelessPortSettings())
        every { it.carPlaySettings } returns carPlay
        every { it.carPlaySettingsSaving } returns carPlaySaving
        every { it.carPlaySettingsLoaded } returns MutableStateFlow(true)
        every { it.carPlayDisplayOffer } returns MutableStateFlow<com.openautolink.app.carplay.CarPlayDisplayOfferStore.Offer?>(null)
        every { it.clusterLoaded } returns MutableStateFlow(true)
        every { it.clusterSelection } returns MutableStateFlow(com.openautolink.app.cluster.ClusterOutputSelection())
        every { it.carPlayApplyError } returns MutableStateFlow("")
        every { it.audioSaveError } returns MutableStateFlow("")

        every { it.wiredOnly } returns wiredOnly
        every { it.commonWifiSsidDraft } returns commonWifiSsid
        every { it.commonWifiDraftReady } returns commonWifiReady
        every { it.updateCommonWifiSsid(any()) } answers { commonWifiSsid.value = firstArg() }
        every { it.updateCommonWifiPassword(any()) } returns Unit
        every { it.updateWiredOnly(any()) } answers {
            wiredOnly.value = firstArg()
            if (!wiredOnly.value) {
                aa.value = aa.value.copy(directTransport = AppPreferences.DIRECT_TRANSPORT_WPP)
                carPlay.value = carPlay.value.copy(connectionMode = "wireless")
            }
        }

        every { it.updateWppBssid(any()) } answers { aa.value = aa.value.copy(wppBssid = firstArg()) }
        every { it.carPlayPhones } returns MutableStateFlow(emptyList())
        every { it.carPlayIdentityReady } returns MutableStateFlow(false)
        every { it.carPlayPasswordSaved } returns MutableStateFlow(false)
        every { it.carPlaySettingsStatus } returns MutableStateFlow("")
        every { it.carPlayCredentialImportBusy } returns MutableStateFlow(false)
        every { it.carPlayCredentialImportStatus } returns MutableStateFlow("")
        every { it.pendingCarPlayPassword() } returns null
        every { it.updatePhoneProjectionMode(any()) } answers {
            val mode = firstArg<PhoneProjectionMode>()
            aa.value = aa.value.copy(androidAutoEnabled = mode.androidAuto)
            carPlay.value = carPlay.value.copy(enabled = mode.carPlay)
        }
        every { it.updateAskAtStartup(any()) } answers { aa.value = aa.value.copy(askAtStartup = firstArg()) }
        every { it.updateCarPlayDraft(any()) } answers {
            carPlay.value = firstArg<(CarPlaySettings) -> CarPlaySettings>()(carPlay.value)
        }
    }

    private fun showSettings() {
        compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) {
            root = LocalView.current.rootView
            SettingsScreen(clusterBindings = null, viewModel = vm, onSaveAndConnect = { saves++ })
        } }
    }

    private fun capture(name: String) {
        val directory = File(System.getProperty("settings.connection.render.dir", "build/settings-connection"))
        directory.mkdirs()
        compose.runOnIdle {
            val view = requireNotNull(root)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                File(directory, "$name-sdk${RuntimeEnvironment.getApiLevel()}.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscapePlacesEssentialsBesideChoicesWithOneContentScroller() {
        carPlay.value = carPlay.value.copy(connectionMode = "wireless")
        showSettings()
        val choices = compose.onNodeWithTag("connectionChoices").fetchSemanticsNode().boundsInRoot
        val essentials = compose.onNodeWithTag("connectionEssentials").fetchSemanticsNode().boundsInRoot
        assertTrue("Zones must share a top and not overlap: $choices, $essentials", choices.top == essentials.top && choices.right < essentials.left)
        val mode = compose.onNodeWithTag("phoneMode_both").assertIsSelected().fetchSemanticsNode().boundsInRoot
        assertTrue("Choice must meet the 48dp target with OAL's default 125% scale: $mode", mode.width >= 60f && mode.height >= 60f)
        val scroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.onNodeWithTag("connectionPanelScroll").assert(scroll)
        compose.onAllNodes(scroll and hasAnyAncestor(hasTestTag("connectionPanelScroll"))).assertCountEquals(0)
        compose.onNodeWithText("What you need").assertIsDisplayed()
        compose.onNodeWithTag("commonWifiSsid").assertIsDisplayed()
        capture("connection-landscape")
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w440dp-h800dp-port-mdpi")
    fun narrowLargeTextStacksEssentialsAndKeepsRequiredCarPlayAddressReachable() {
        RuntimeEnvironment.setFontScale(1.45f)
        try {
            carPlay.value = carPlay.value.copy(connectionMode = "wireless")
            showSettings()
            val phones = compose.onNodeWithText("Phones").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            capture("connection-narrow-large-text")
            val essentials = compose.onNodeWithText("What you need").performScrollTo().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(phones.left, essentials.left, 1f)
            compose.onNodeWithTag("carPlayReceiverAddressField").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("carPlayReceiverAddressError").performScrollTo().assertIsDisplayed()
            capture("connection-narrow-carplay-required")
            compose.onNodeWithTag("advancedConnection").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("saveAndConnectButton").assertIsDisplayed()
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun startupChoiceIsDraftOnlyAndRestoredAfterUnhiding() {
        showSettings()
        compose.onNodeWithTag("startup_connectAutomatically").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("startup_askWhichPhone").performScrollTo().performClick().assertIsSelected()
        verify(exactly = 1) { vm.updateAskAtStartup(true) }
        compose.onNodeWithTag("transport_usbOnly").performScrollTo().performClick()
        compose.onNodeWithTag("startup_askWhichPhone").assertDoesNotExist()
        compose.onNodeWithTag("transport_wirelessUsb").performScrollTo().performClick()
        compose.onNodeWithTag("startup_askWhichPhone").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("phoneMode_carPlay").performScrollTo().performClick()
        compose.onNodeWithTag("startup_askWhichPhone").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun oneAdvancedDestinationHostsBothProtocolsAndReturnsToEssentials() {
        carPlay.value = carPlay.value.copy(connectionMode = "wireless")
        showSettings()
        compose.onNodeWithTag("aaWifiInterface").assertDoesNotExist()
        compose.onNodeWithTag("carPlayAuthentication").assertDoesNotExist()
        compose.onAllNodesWithTag("advancedConnection").assertCountEquals(1)
        compose.onNodeWithTag("advancedConnection").performScrollTo().performClick()
        compose.onNodeWithTag("connectionAdvancedPage").assertIsDisplayed()
        compose.onAllNodesWithTag("wirelessPortProfile").assertCountEquals(1)
        compose.onNodeWithTag("commonWifiSsid").assertDoesNotExist()
        compose.onNodeWithTag("carPlayReceiverAddressField").assertDoesNotExist()
        compose.onNodeWithTag("aaWifiInterface").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("carPlayAuthentication").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("carPlayPhoneIp").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("carPlaySharedWifiOverride").performScrollTo().performClick()
        compose.onNodeWithTag("carPlayPhoneIp").assertDoesNotExist()
        compose.onNodeWithTag("carPlayNetworkInterface").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("connectionAdvancedPage").assertDoesNotExist()
        compose.onAllNodesWithTag("carPlayReceiverAddressField").assertCountEquals(1)
        compose.onNodeWithTag("carPlayPhoneIp").performScrollTo().assertIsDisplayed().assertTextContains("Phone numeric IP (required)")
        compose.onNodeWithTag("saveAndConnectButton").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun sharedFieldsAreDisabledUntilLoadedAndWhileSaving() {
        commonWifiReady.value = false
        showSettings()
        compose.onNodeWithTag("commonWifiSsid").assertIsNotEnabled()
        compose.onNodeWithTag("commonWifiPassphrase").assertIsNotEnabled()
        compose.runOnIdle { commonWifiReady.value = true }
        compose.onNodeWithTag("commonWifiSsid").assertIsEnabled()
        compose.onNodeWithTag("commonWifiPassphrase").assertIsEnabled()
        compose.runOnIdle { carPlaySaving.value = true }
        compose.onNodeWithTag("commonWifiSsid").assertIsNotEnabled()
        compose.onNodeWithTag("commonWifiPassphrase").assertIsNotEnabled()
    }

    @Test fun fullscreenSelectorShowsGmBarSwipeGuidanceBeforeSelection() {
        showSettings()
        compose.onNodeWithTag("settingsTab_DISPLAY").performClick()
        val fullscreen = "displayMode_fullscreen_immersive"
        compose.onNodeWithTag(fullscreen).performScrollTo().assertIsDisplayed()
        compose.onNode(
            hasText("In Fullscreen, swipe down from the top of the screen to show the GM bar again.") and
                hasAnyAncestor(hasTestTag(fullscreen)), useUnmergedTree = true,
        ).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(fullscreen).performScrollTo().performClick()
        verify(exactly = 1) { vm.updateDisplayMode("fullscreen_immersive") }
    }

    @Test fun connectionRootOffersModesTransportAndOneSharedWirelessNetwork() {
        showSettings()
        compose.onNodeWithTag("phoneMode_androidAuto").assertIsDisplayed()
        compose.onNodeWithTag("phoneMode_carPlay").assertIsDisplayed()
        compose.onNodeWithTag("phoneMode_both").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("transport_wirelessUsb").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("transport_usbOnly").assertIsDisplayed()
        compose.onAllNodesWithTag("commonWifiSsid").assertCountEquals(1)
        compose.onAllNodesWithTag("commonWifiPassphrase").assertCountEquals(1)
        compose.onNodeWithTag("aaWifiBssid").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("openWifiSettings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("phoneMode_androidAuto").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("advancedConnection").performScrollTo().performClick()
        compose.onNodeWithTag("aaWifiFrequency").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("aaWifiInterface").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("aaWifiSsid").assertDoesNotExist()
        compose.onNodeWithTag("carPlayPassphrase").assertDoesNotExist()
        compose.onNodeWithTag("carPlayAdvancedNetwork").assertDoesNotExist()
    }

    @Test fun directWirelessSetupRequiresBssidAndDoesNotOfferCompanion() {
        aa.value = SettingsUiState(directTransport = AppPreferences.DIRECT_TRANSPORT_WPP)
        carPlay.value = carPlay.value.copy(enabled = false)

        showSettings()

        compose.onNodeWithTag("transport_wirelessUsb").assertIsSelected()
        val bssid = compose.onNodeWithTag("aaWifiBssid")
        bssid.performScrollTo().assertIsDisplayed().assertIsEnabled()
        fun assertHint(hint: String) {
            compose.onNodeWithText(hint, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        assertHint("Enter the car hotspot’s Wi-Fi MAC. It’s required for wireless Android Auto.")
        bssid.performTextReplacement("02-11-22-33-44-55")
        assertHint("Use six pairs of hex digits separated by colons, like 02:11:22:33:44:55.")
        for (reserved in listOf("00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF")) {
            bssid.performTextReplacement(reserved)
            assertHint("All-zero and broadcast addresses are invalid. Use the car hotspot’s Wi-Fi MAC.")
        }
        val hotspotBssid = "02:11:22:33:44:aF"
        bssid.performTextReplacement(hotspotBssid)
        bssid.assertTextContains(hotspotBssid)
        assertHint("Required for wireless Android Auto.")
        verify(exactly = 1) { vm.updateWppBssid(hotspotBssid) }


        compose.onNodeWithTag("transport_usbOnly").performScrollTo().performClick().assertIsSelected()
        bssid.assertDoesNotExist()
        compose.onNodeWithTag("transport_wirelessUsb").performScrollTo().performClick().assertIsSelected()
        bssid.performScrollTo().assertIsDisplayed().assertTextContains(hotspotBssid)
        compose.onNodeWithTag("advancedConnection").performScrollTo().performClick()
        compose.onNodeWithTag("aaWifiInterface").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("aaWithCompanion").assertDoesNotExist()
        compose.onNodeWithTag("aaWithoutCompanion").assertDoesNotExist()
        compose.onNodeWithText("Saved Companion network handoff").assertDoesNotExist()
    }

    @Test fun switchingToWirelessCarPlayShowsOneNetworkAndOneRequiredHeadUnitAddress() {
        showSettings()
        compose.onNodeWithTag("phoneMode_carPlay").performClick().assertIsSelected()
        verify(exactly = 1) { vm.updatePhoneProjectionMode(PhoneProjectionMode.CARPLAY) }
        compose.onNodeWithTag("carPlayEnabled").assertDoesNotExist()
        assertEquals(0, saves)
        compose.onNodeWithTag("carPlayConnection_wireless").assertDoesNotExist()
        compose.onNodeWithTag("aaConnection_wpp").assertDoesNotExist()
        compose.onNodeWithTag("transport_wirelessUsb").performScrollTo().performClick().assertIsSelected()
        verify(exactly = 1) { vm.updateWiredOnly(false) }
        assertEquals("wireless", carPlay.value.connectionMode)
        compose.onAllNodesWithTag("commonWifiSsid").assertCountEquals(1)
        compose.onAllNodesWithTag("commonWifiPassphrase").assertCountEquals(1)
        compose.onNodeWithTag("carPlayReceiverAddress").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("carPlayReceiverAddressError").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithTag("carPlayReceiverAddressField").assertCountEquals(1)
        compose.onNodeWithTag("aaWifiBssid").assertDoesNotExist()
        compose.onNodeWithTag("carPlayAdvancedNetwork").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun sharedEditsStayDraftOnlyAndUsbOnlyDoesNotRewriteProtocolChoices() {
        showSettings()
        compose.onNodeWithTag("commonWifiSsid").performScrollTo().performTextClearance()
        compose.onNodeWithTag("commonWifiSsid").performTextInput("new-network")
        compose.onNodeWithTag("commonWifiPassphrase").performScrollTo().performTextInput("replacement-passphrase")
        compose.onNodeWithTag("transport_usbOnly").performScrollTo().performClick()
        compose.waitUntil(5_000) { wiredOnly.value }
        compose.onNodeWithTag("transport_usbOnly").assertIsSelected()
        verify(exactly = 1) { vm.updateWiredOnly(true) }
        compose.runOnIdle {
            assertEquals("new-network", commonWifiSsid.value)
            assertEquals(AppPreferences.DIRECT_TRANSPORT_WPP, aa.value.directTransport)
            assertEquals("usb", carPlay.value.connectionMode)
            assertEquals(0, saves)
        }
        verify(atLeast = 1) { vm.updateCommonWifiSsid(any()) }
        verify(exactly = 1) { vm.updateCommonWifiPassword("replacement-passphrase") }
        verify(exactly = 0) { vm.updateDirectTransport(any()) }
        verify(exactly = 0) { vm.updateCarPlayDraft(any()) }
    }
}