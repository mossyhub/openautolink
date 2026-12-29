package com.openautolink.app.chargeprep

import android.app.Application
import android.content.Intent
import android.location.Address
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.openautolink.app.MainActivity
import com.openautolink.app.cluster.ClusterNavigationState
import com.openautolink.app.navigation.ChargingStationDetails
import com.openautolink.app.navigation.VehicleEnergyForecast
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class)
class ChargePrepHandoffTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun reset() {
        ChargePrepMute.endRoute()
        CarNavigationFocus.setManagerForTest(null)
    }

    @Test
    fun route_searchesForAChargerRatherThanTheBareAddress() {
        assertEquals("google.navigation:q=Tesla+Supercharger+near+1+A%26B+St%2C+Town",
            ChargePrepHandoff.chargerSearchUri("1 A&B St, Town", ChargerNetwork.TESLA))
        assertEquals("google.navigation:q=EV+charging+station+near+1+Main+St",
            ChargePrepHandoff.chargerSearchUri("1 Main St", ChargerNetwork.ANY))
    }

    @Test
    fun charger_marksTheDestinationItself() {
        assertEquals("google.navigation:q=36.5,-76.25&q_type=1&q_name=Tesla+Supercharger&q_power_output_kw=250",
            ChargePrepHandoff.chargingStationUri(ChargerNetwork.TESLA, 36.5, -76.25, 250))
        assertFalse(ChargePrepHandoff.chargingStationUri(ChargerNetwork.ANY, 36.5, -76.25, null).contains("power"))
    }

    @Test
    fun network_isRememberedOnlyForItsAddress() {
        ChargerNetwork.remember(app, "1 Main St", ChargerNetwork.TESLA)
        assertEquals(ChargerNetwork.TESLA, ChargerNetwork.forAddress(app, "1 Main St"))
        assertEquals(ChargerNetwork.ANY, ChargerNetwork.forAddress(app, "2 Main St"))
    }

    @Test
    fun ratedPower_isAbsentUnlessThePhoneReportedIt() {
        fun forecast(watts: Int) = VehicleEnergyForecast(
            nextChargingStop = ChargingStationDetails(0, watts, 0), receivedAtElapsedMs = 0)
        assertEquals(150, ChargePrepHandoff.ratedPowerKw(forecast(150_000)))
        assertNull(ChargePrepHandoff.ratedPowerKw(forecast(-1)))
        assertNull(ChargePrepHandoff.ratedPowerKw(null))
    }

    @Test
    fun directRoute_opensMapsThenReturnsToOal() {
        launch()
        val maps = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, maps.action)
        assertEquals(ChargePrepHandoff.MAPS_PACKAGE, maps.`package`)
        assertEquals(Uri.parse("google.navigation:q=x"), maps.data)
        assertNull(shadowOf(app).nextStartedActivity)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ChargePrepHandoff.RETURN_DELAY_MS))
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun locatedCharger_isSentWithItsCoordinates() = runBlocking {
        val sent = ChargePrepHandoff.sendAsCharger(app, "1 Main St", ChargerNetwork.TESLA, 150, mute = false) {
            Address(Locale.US).apply { latitude = 36.5; longitude = -76.25 }
        }
        assertTrue(sent)
        val started = shadowOf(app).nextStartedActivity
        assertEquals(ChargePrepHandoff.chargingStationUri(ChargerNetwork.TESLA, 36.5, -76.25, 150), started.getStringExtra("uri"))
        assertTrue(started.getBooleanExtra("start_prompt", false))
    }

    @Test
    fun stalledLookup_givesUpWithoutLaunching() = runTest {
        val release = CountDownLatch(1)
        assertFalse(ChargePrepHandoff.sendAsCharger(app, "1 Main St", ChargerNetwork.TESLA, null, mute = true) { release.await(); null })
        release.countDown()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun mute_coversOnlyTheSentDestinationAndEndsWithTheRoute() {
        launch()
        idle(ChargePrepHandoff.RETURN_DELAY_MS)
        assertTrue(ChargePrepMute.covers("1 Main St"))
        assertFalse(ChargePrepMute.covers("2 Main St"))
        assertFalse(ChargePrepMute.covers(null))
        ClusterNavigationState.clearHost()
        assertFalse(ChargePrepMute.covers("1 Main St"))
    }

    @Test
    fun confirmedNavigation_mutesAndReturnsEarly() {
        val focus = FakeFocus(emptyList())
        CarNavigationFocus.setManagerForTest(focus)
        launch()
        shadowOf(app).nextStartedActivity
        idle(500)
        // OAL's own cluster guidance taking over is not the car's Maps.
        CarNavigationFocus.onChanged(1, true)
        idle(2_000)
        assertNull(shadowOf(app).nextStartedActivity)
        focus.owners = listOf(ChargePrepHandoff.MAPS_PACKAGE)
        CarNavigationFocus.onChanged(1, true)
        assertFalse(ChargePrepMute.covers("1 Main St"))
        idle(ChargePrepHandoff.CONFIRMED_SETTLE_MS)
        assertTrue(ChargePrepMute.covers("1 Main St"))
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun unconfirmedNavigation_returnsButKeepsThePhoneAudible() {
        CarNavigationFocus.setManagerForTest(FakeFocus(emptyList()))
        launch()
        shadowOf(app).nextStartedActivity
        idle(ChargePrepHandoff.RETURN_DELAY_MS)
        assertFalse(ChargePrepMute.covers("1 Main St"))
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun carThatSharesNothing_stillMutesAndReturns() {
        launch()
        shadowOf(app).nextStartedActivity
        idle(ChargePrepHandoff.RETURN_DELAY_MS)
        assertTrue(ChargePrepMute.covers("1 Main St"))
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun carNavigationEnding_restoresThePhone() {
        ChargePrepMute.mute("1 Main St")
        CarNavigationFocus.onChanged(2, false)
        assertTrue(ChargePrepMute.covers("1 Main St"))
        CarNavigationFocus.onChanged(1, false)
        assertFalse(ChargePrepMute.covers("1 Main St"))
    }

    @Test
    fun browsing_waitsForTheDriverInsteadOfReturningOnATimer() {
        assertEquals("geo:0,0?c=electric_vehicle_charging_station",
            ChargePrepHandoff.browseChargersUri(ChargerNetwork.ANY))
        CarNavigationFocus.setManagerForTest(FakeFocus(listOf(ChargePrepHandoff.MAPS_PACKAGE)))
        Robolectric.buildActivity(ChargePrepLaunchActivity::class.java,
            ChargePrepLaunchActivity.browseIntent(app, "geo:0,0?q=x")).create()
        assertEquals(Uri.parse("geo:0,0?q=x"), shadowOf(app).nextStartedActivity.data)
        idle(60_000)
        assertNull(shadowOf(app).nextStartedActivity)
        CarNavigationFocus.onChanged(1, true)
        idle(ChargePrepHandoff.CONFIRMED_SETTLE_MS)
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun launch() {
        val intent = ChargePrepLaunchActivity.intent(app, "google.navigation:q=x", "1 Main St", startPrompt = true)
        val activity = Robolectric.buildActivity(ChargePrepLaunchActivity::class.java, intent).create().get()
        assertTrue(activity.isFinishing)
    }
}
