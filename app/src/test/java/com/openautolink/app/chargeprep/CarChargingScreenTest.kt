package com.openautolink.app.chargeprep

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.openautolink.app.MainActivity
import com.openautolink.app.carplay.CarPlayForegroundVisibility
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.ui.testing.createOalComposeRule
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class, qualifiers = "w1200dp-h800dp-land-mdpi")
class CarChargingScreenTest {
    @get:Rule val compose = createOalComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun reset() = runBlocking { AppPreferences.getInstance(app).setChargePrepCarScreen(false) }

    private fun installGmEnergy() = shadowOf(app.packageManager).installPackage(
        android.content.pm.PackageInfo().apply { packageName = "com.gm.hmi.energy" })

    @Test
    fun reopensTheLastPageThenReturns() {
        installGmEnergy()
        val activity = Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create().get()
        assertTrue(activity.isFinishing)
        val gm = shadowOf(app).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_MAIN, gm.action)
        assertNull(gm.extras)
        assertEquals("com.gm.hmi.energy/.ui.landingcard.BaseLandingCardActivity", gm.component!!.flattenToShortString())
        idle(ChargePrepHandoff.RETURN_DELAY_MS - 100)
        assertNull(shadowOf(app).nextStartedActivity)
        idle(200)
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    /** What Android does when GM's screen closes itself: OAL's own screen is resumed. */
    @Test
    fun screenThatClosesItself_opensTheMainMenuInstead() {
        installGmEnergy()
        val oal = android.app.Activity()
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
        assertEquals("com.gm.hmi.energy/.ui.landingcard.BaseLandingCardActivity",
            shadowOf(app).nextStartedActivity.component!!.flattenToShortString())
        idle(1_500)
        CarPlayForegroundVisibility.resumed(oal)
        idle(600)
        val again = shadowOf(app).nextStartedActivity
        assertEquals(CarChargingLaunchActivity::class.java.name, again.component?.className)
        CarPlayForegroundVisibility.paused(oal)
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java, again).create()
        assertEquals("com.gm.hmi.energy/.ui.main.MainLauncherActivity",
            shadowOf(app).nextStartedActivity.component!!.flattenToShortString())
        idle(CarChargingScreen.MAIN_MENU_RETURN_MS - 100)
        assertNull("time to find the page", shadowOf(app).nextStartedActivity)
        idle(200)
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun aPassingResumeOrALaterReturn_isNotMistakenForThat() {
        installGmEnergy()
        val oal = android.app.Activity()
        for (passing in listOf(true, false)) {
            Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
            shadowOf(app).nextStartedActivity
            if (!passing) idle(CarChargingScreen.CLOSED_ITSELF_MS + 500)
            CarPlayForegroundVisibility.resumed(oal)
            idle(200)
            if (passing) CarPlayForegroundVisibility.paused(oal)
            idle(ChargePrepHandoff.RETURN_DELAY_MS)
            assertEquals("passing=$passing", MainActivity::class.java.name,
                shadowOf(app).nextStartedActivity.component?.className)
            assertNull(shadowOf(app).nextStartedActivity)
            CarPlayForegroundVisibility.paused(oal)
        }
    }

    @Test
    fun missingApp_staysInOal() {
        shadowOf(app).checkActivities(true)
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
        shadowOf(app).checkActivities(false)
        idle(ChargePrepHandoff.RETURN_DELAY_MS * 2)
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("wasn't found"))
    }

    @Test
    fun missingLastPage_fallsBackToTheChargingTab() {
        installGmEnergy()
        val tab = android.content.ComponentName("com.gm.hmi.energy",
            "com.gm.hmi.energy.ui.main.MainLauncherActivity")
        shadowOf(app.packageManager).addOrUpdateActivity(android.content.pm.ActivityInfo().apply {
            packageName = tab.packageName; name = tab.className })
        shadowOf(app.packageManager).addIntentFilterForActivity(tab,
            android.content.IntentFilter("SHOW_CHARGING_TAB_INTENT_ACTION"))
        shadowOf(app).checkActivities(true)
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
        shadowOf(app).checkActivities(false)
        val started = shadowOf(app).nextStartedActivity
        assertEquals(tab, started.component)
        assertEquals("SHOW_CHARGING_TAB_INTENT_ACTION", started.action)
    }

    @Test
    fun missingScreen_staysInOal() {
        installGmEnergy()
        shadowOf(app).checkActivities(true)
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
        shadowOf(app).checkActivities(false)
        idle(ChargePrepHandoff.RETURN_DELAY_MS * 2)
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
            .contains("couldn't open: "))
    }

    @Test
    fun button_isOffByDefaultAndOpensTheScreenOnceEnabled() {
        var visible by mutableStateOf(true)
        compose.setContent { CarChargingButton(visible) }
        compose.onNodeWithTag("carChargingScreen").assertDoesNotExist()
        runBlocking { AppPreferences.getInstance(app).setChargePrepCarScreen(true) }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("carChargingScreen"))
            .fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("carChargingScreen").performClick()
        assertEquals(CarChargingLaunchActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        visible = false
        compose.onNodeWithTag("carChargingScreen").assertDoesNotExist()
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}
