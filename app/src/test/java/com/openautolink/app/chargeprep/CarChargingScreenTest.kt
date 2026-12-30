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

    /** The exact screen, opened with nothing that could send GM's app to a particular page. */
    private fun assertPlain(screen: String, started: android.content.Intent) {
        assertEquals("com.gm.hmi.energy/$screen", started.component!!.flattenToShortString())
        assertEquals(android.content.Intent.ACTION_MAIN, started.action)
        assertNull(started.extras)
        assertNull(started.data)
        assertNull(started.categories)
    }

    @Test
    fun reopensTheLastPageThenReturns() {
        val activity = Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create().get()
        assertTrue(activity.isFinishing)
        assertPlain(".ui.landingcard.BaseLandingCardActivity", shadowOf(app).nextStartedActivity)
        idle(ChargePrepHandoff.RETURN_DELAY_MS - 100)
        assertNull(shadowOf(app).nextStartedActivity)
        idle(200)
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    /** What Android does when GM's screen closes itself: OAL's own screen is resumed. */
    @Test
    fun screenThatClosesItself_opensTheMainMenuInstead() {
        val oal = android.app.Activity()
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
        assertPlain(".ui.landingcard.BaseLandingCardActivity", shadowOf(app).nextStartedActivity)
        idle(1_500)
        CarPlayForegroundVisibility.resumed(oal)
        idle(600)
        val again = shadowOf(app).nextStartedActivity
        assertEquals(CarChargingLaunchActivity::class.java.name, again.component?.className)
        CarPlayForegroundVisibility.paused(oal)
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java, again).create()
        assertPlain(".ui.main.MainLauncherActivity", shadowOf(app).nextStartedActivity)
        idle(CarChargingScreen.MAIN_MENU_RETURN_MS - 100)
        assertNull("time to find the page", shadowOf(app).nextStartedActivity)
        idle(200)
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun aPassingResumeOrALaterReturn_isNotMistakenForThat() {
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
        assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("couldn't open"))
    }

    @Test
    fun missingLastPage_opensTheMainMenu() {
        val main = CarChargingScreen.mainMenuIntent().component!!
        shadowOf(app.packageManager).addOrUpdateActivity(android.content.pm.ActivityInfo().apply {
            packageName = main.packageName; name = main.className })
        shadowOf(app.packageManager).addIntentFilterForActivity(main,
            android.content.IntentFilter(android.content.Intent.ACTION_MAIN))
        shadowOf(app).checkActivities(true)
        Robolectric.buildActivity(CarChargingLaunchActivity::class.java).create()
        shadowOf(app).checkActivities(false)
        assertPlain(".ui.main.MainLauncherActivity", shadowOf(app).nextStartedActivity)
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
