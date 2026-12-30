package com.openautolink.app.chargeprep

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.openautolink.app.navigation.ChargingStationDetails
import com.openautolink.app.navigation.EnergyAtDistance
import com.openautolink.app.navigation.VehicleEnergyForecast
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class, qualifiers = "w1200dp-h800dp-land-mdpi")
class ChargePrepAutoTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun reset() {
        ChargePrepAuto.reset()
        ChargePrepMute.endRoute()
        CarNavigationFocus.setManagerForTest(null)
    }

    private fun forecast(watts: Int, meters: Int? = 20_000, at: Long = 1_000) = VehicleEnergyForecast(
        energyAtNextStop = meters?.let { EnergyAtDistance(it, 20_000, 900) },
        nextChargingStop = ChargingStationDetails(0, watts, 0),
        receivedAtElapsedMs = at)

    @Test
    fun onlyAFreshFastChargerQualifies() {
        fun check(f: VehicleEnergyForecast?, now: Long = 2_000) = ChargePrepAuto.isFastCharger(f, 20_000, 0, now)
        assertTrue(check(forecast(150_000)))
        assertTrue(check(forecast(40_000)))
        assertFalse(check(forecast(19_200)))
        assertFalse(check(forecast(-1)))
        assertFalse(check(null))
        assertFalse(check(forecast(150_000), now = 200_000))
    }

    @Test
    fun chargerMustBeTheStopTheAddressBelongsTo() {
        assertFalse(ChargePrepAuto.isFastCharger(forecast(150_000, 20_000), 90_000, 0, 2_000))
        assertTrue(ChargePrepAuto.isFastCharger(forecast(150_000, 20_000), 20_400, 0, 2_000))
        // Without distances, a forecast older than the destination may describe the previous route.
        assertFalse(ChargePrepAuto.isFastCharger(forecast(150_000, null, at = 1_000), 20_000, 1_500, 2_000))
        assertTrue(ChargePrepAuto.isFastCharger(forecast(150_000, null, at = 1_500), null, 1_500, 2_000))
    }

    @Test
    fun aDestinationIsClaimedOnceUntilItChangesOrAges() {
        assertTrue(ChargePrepAuto.claim("a", 1_000))
        assertFalse(ChargePrepAuto.claim("a", 60_000))
        assertTrue(ChargePrepAuto.claim("a", 1_000 + ChargePrepAuto.REPEAT_MS))
        assertTrue(ChargePrepAuto.claim("b", 1_001 + ChargePrepAuto.REPEAT_MS))
    }

    @Test
    fun sendsOnceAfterTheCarIsParked() {
        var parked = false
        compose.setContent {
            ChargePrepAutoSend("1 Main St", 20_000, forecast(150_000), now = { 2_000 }, parked = { parked })
        }
        compose.mainClock.advanceTimeBy(10_000)
        assertNull(shadowOf(app).nextStartedActivity)
        parked = true
        compose.mainClock.advanceTimeBy(3_000)
        val sent = shadowOf(app).nextStartedActivity
        assertEquals("google.navigation:q=EV+charging+station+near+1+Main+St", sent.getStringExtra("uri"))
        assertFalse(sent.getBooleanExtra("start_prompt", true))
        assertEquals("1 Main St", sent.getStringExtra("mute"))
        ChargePrepMute.endRoute()
        compose.mainClock.advanceTimeBy(30_000)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun clearAheadScalesWithSpeedAndNeedsAKnownTurn() {
        assertFalse(ChargePrepAuto.isClearAhead(null, 0f))
        assertFalse(ChargePrepAuto.isClearAhead(499, 0f))
        assertTrue(ChargePrepAuto.isClearAhead(500, 50f))
        assertFalse(ChargePrepAuto.isClearAhead(600, 120f))
        assertTrue(ChargePrepAuto.isClearAhead(700, 120f))
        assertFalse("unknown speed is treated as fast", ChargePrepAuto.isClearAhead(700, null))
        assertTrue(ChargePrepAuto.isClearAhead(730, Float.NaN))
    }

    @Test
    fun drivingSendIsOptInAndWaitsForAClearStretch() {
        var allowed by mutableStateOf(false)
        var turn by mutableStateOf<Int?>(5_000)
        compose.setContent {
            ChargePrepAutoSend("1 Main St", 20_000, forecast(150_000), now = { 2_000 }, parked = { false },
                whileDriving = allowed, nextTurnMeters = turn, speedKmh = { 100f })
        }
        compose.mainClock.advanceTimeBy(10_000)
        assertNull("off by default", shadowOf(app).nextStartedActivity)
        compose.runOnIdle { turn = 200; allowed = true }
        compose.mainClock.advanceTimeBy(10_000)
        assertNull("turn is close", shadowOf(app).nextStartedActivity)
        compose.runOnIdle { turn = 5_000 }
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals("1 Main St", shadowOf(app).nextStartedActivity.getStringExtra("mute"))
        compose.mainClock.advanceTimeBy(30_000)
        assertNull("sent once", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun automaticSendUsesTheNetworkRememberedForTheAddress() {
        ChargerNetwork.remember(app, "1 Main St", ChargerNetwork.TESLA)
        compose.setContent {
            ChargePrepAutoSend("1 Main St", 20_000, forecast(250_000), now = { 2_000 }, parked = { true })
        }
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("google.navigation:q=Tesla+Supercharger+near+1+Main+St",
            shadowOf(app).nextStartedActivity.getStringExtra("uri"))
    }

    @Test
    fun leavesAnExistingCarMapsRouteAlone() {
        CarNavigationFocus.setManagerForTest(FakeFocus(listOf(ChargePrepHandoff.MAPS_PACKAGE)))
        compose.setContent {
            ChargePrepAutoSend("1 Main St", 20_000, forecast(150_000), now = { 2_000 }, parked = { true })
        }
        compose.mainClock.advanceTimeBy(10_000)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun openDialogOrHiddenRouteSuppressesAutomaticSend() {
        var running by mutableStateOf(false)
        compose.setContent {
            ChargePrepControls("1 Main St", 150, autoSend = {
                androidx.compose.runtime.DisposableEffect(Unit) { running = true; onDispose { running = false } }
            })
        }
        compose.runOnIdle { assertTrue(running) }
        compose.onNodeWithTag("chargePrepButton").performClick()
        compose.runOnIdle { assertFalse(running) }
        compose.onNodeWithTag("chargePrepHide").performClick()
        compose.runOnIdle { assertFalse(running) }
    }
}

/** Matches the car focus manager's reflected owner lookup. */
class FakeFocus(var owners: List<String>) {
    fun getAppTypeOwner(@Suppress("UNUSED_PARAMETER") type: Int): List<String> = owners
}
