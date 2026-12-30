package com.openautolink.app.chargeprep

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class, qualifiers = "w1200dp-h800dp-land-mdpi")
class ChargePrepControlsTest {
    @get:Rule val compose = createComposeRule()

    @After fun reset() = ChargePrepMute.endRoute()

    @Test
    fun sendRoute_launchesTheHandoffForTheShownAddress() {
        compose.setContent { ChargePrepControls("1 Main St", 150) }
        compose.onNodeWithTag("chargePrepButton").performClick()
        compose.onNodeWithText("1 Main St").assertIsDisplayed()
        compose.onNodeWithText("Next charging stop: up to 150 kW").assertIsDisplayed()
        compose.onNodeWithTag("chargePrepNetwork_TESLA").performClick()
        compose.onNodeWithTag("chargePrepSendRoute").assertIsDisplayed().performClick()
        compose.onNodeWithTag("chargePrepDialog").assertDoesNotExist()
        val started = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals(ChargePrepLaunchActivity::class.java.name, started.component?.className)
        assertEquals("google.navigation:q=Tesla+Supercharger+near+1+Main+St", started.getStringExtra("uri"))
        assertEquals("1 Main St", started.getStringExtra("mute"))
    }

    @Test
    fun unlocatableAddress_keepsTheDialogOpenWithAnError() {
        compose.setContent { ChargePrepControls("1 Main St", null) }
        compose.onNodeWithTag("chargePrepButton").performClick()
        compose.onNodeWithTag("chargePrepSendCharger").performClick()
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithText("The car couldn't find this address. Try Send route.")
                .assertIsDisplayed() }.isSuccess
        }
    }

    @Test
    fun appWithoutAnAddress_showsNoButtonUnlessIncluded() {
        var include by mutableStateOf(false)
        compose.setContent { ChargePrepControls(null, null, includeOtherApps = include) }
        compose.onNodeWithTag("chargePrepButton").assertDoesNotExist()
        include = true
        compose.onNodeWithTag("chargePrepButton").assertIsDisplayed()
    }

    @Test
    fun includedApp_searchesForTheChosenNetworkInsteadOfSendingARoute() {
        compose.setContent { ChargePrepControls(null, null, includeOtherApps = true) }
        compose.onNodeWithTag("chargePrepButton").performClick()
        compose.onNodeWithTag("chargePrepSendRoute").assertDoesNotExist()
        compose.onNodeWithTag("chargePrepSendCharger").assertDoesNotExist()
        compose.onNodeWithTag("chargePrepNetwork_EVGO").performClick()
        compose.onNodeWithTag("chargePrepBrowse").performClick()
        compose.onNodeWithTag("chargePrepDialog").assertDoesNotExist()
        val started = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals("geo:0,0?q=EVgo+Charging+Station", started.getStringExtra("uri"))
        assertTrue(started.getBooleanExtra("browse", false))
    }

    @Test
    fun carPlay_searchesForTheChosenNetworkOnlyWhileNavigating() {
        var navigating by mutableStateOf(false)
        compose.setContent { CarPlayChargerControls(navigating, visible = true) }
        compose.onNodeWithTag("carPlayFindCharger").assertDoesNotExist()
        navigating = true
        compose.onNodeWithTag("carPlayFindCharger").performClick()
        compose.onNodeWithTag("chargePrepNetwork_TESLA").performClick()
        compose.onNodeWithTag("carPlayFindChargerOpen").performClick()
        compose.onNodeWithTag("carPlayFindChargerDialog").assertDoesNotExist()
        val started = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals("geo:0,0?q=Tesla+Supercharger", started.getStringExtra("uri"))
        assertTrue(started.getBooleanExtra("browse", false))
    }

    @Test
    fun carPlayHide_survivesSettingsButNotTheNextRoute() {
        var navigating by mutableStateOf(true)
        var visible by mutableStateOf(true)
        compose.setContent { CarPlayChargerControls(navigating, visible) }
        compose.onNodeWithTag("carPlayFindCharger").performClick()
        compose.onNodeWithTag("carPlayFindChargerHide").performClick()
        visible = false
        compose.waitForIdle()
        visible = true
        compose.onNodeWithTag("carPlayFindCharger").assertDoesNotExist()
        navigating = false
        compose.waitForIdle()
        navigating = true
        compose.onNodeWithTag("carPlayFindCharger").assertIsDisplayed()
    }

    @Test
    fun mutedRoute_canBeUnmutedFromTheButton() {
        ChargePrepMute.mute("1 Main St")
        compose.setContent { ChargePrepControls("1 Main St", null) }
        compose.onNodeWithText("Directions muted").performClick()
        compose.onNodeWithTag("chargePrepMute").performClick()
        compose.waitForIdle()
        assertFalse(ChargePrepMute.covers("1 Main St"))
        compose.onNodeWithText("Charge prep").assertIsDisplayed()
    }

    @Test
    fun sentRouteLeftAudible_canStillBeMuted() {
        ChargePrepMute.markSent("1 Main St")
        compose.setContent { ChargePrepControls("1 Main St", null) }
        compose.onNodeWithText("Charge prep").performClick()
        compose.onNodeWithTag("chargePrepMute").performClick()
        compose.waitForIdle()
        assertTrue(ChargePrepMute.covers("1 Main St"))
    }

    @Test
    fun hide_lastsUntilTheDestinationChanges() {
        var destination by mutableStateOf("1 Main St")
        compose.setContent { ChargePrepControls(destination, null) }
        compose.onNodeWithTag("chargePrepButton").performClick()
        compose.onNodeWithTag("chargePrepHide").performClick()
        compose.onNodeWithTag("chargePrepButton").assertDoesNotExist()
        destination = "2 Main St"
        compose.onNodeWithTag("chargePrepButton").assertIsDisplayed()
    }
}
