package com.openautolink.app.chargeprep

import android.app.Application
import android.app.Notification
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.testTag
import androidx.test.core.app.ApplicationProvider
import com.openautolink.app.ui.testing.createOalComposeRule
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
class PrepStatusTest {
    @get:Rule val compose = createOalComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun reset() = PrepStatus.setEnabled(app, false)

    private fun sbn(pkg: String, id: Int, channel: String, title: String) = StatusBarNotification(
        pkg, pkg, id, "tag", 1000, 1, 0,
        Notification.Builder(app, channel).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).build(),
        Process.myUserHandle(), id.toLong())

    private val prep = sbn(PrepStatus.CHARGE_ASSIST, 123456, "ea_notification_high_priority", "Akku wird vorbereitet")
    private val monitoring = sbn(PrepStatus.CHARGE_ASSIST, 123456, "ea_notification", "Monitoring Your Route")
    private val arriving = sbn(PrepStatus.CHARGE_ASSIST, 123457, "ea_notification_high_priority", "Arriving to CS")

    @Test
    fun onlyThePrepNotificationCounts() {
        assertTrue(PrepStatus.isPrep(prep))
        assertFalse(PrepStatus.isPrep(monitoring))
        assertFalse(PrepStatus.isPrep(arriving))
        assertTrue(PrepStatus.isPrep(sbn("com.gm.hmi.energy", 7, "x", "Preparing Battery for Fast Charging")))
        assertFalse(PrepStatus.isPrep(sbn("com.other", 123456, "ea_notification_high_priority",
            "Preparing Battery for Fast Charging")))
    }

    @Test
    fun otherAppsNotificationsAreNeverKept() {
        PrepStatus.update(listOf(sbn("com.chat", 1, "x", "Private message")))
        assertEquals(false, PrepStatus.running.value)
        assertNull(PrepStatus.lastTitle.value)
        PrepStatus.update(listOf(monitoring))
        assertEquals("Monitoring Your Route", PrepStatus.lastTitle.value)
    }

    @Test
    fun banner_showsPrepThenBrieflyThatItStopped() {
        compose.setContent { PrepStatusBanner() }
        compose.onNodeWithTag("prepStatusBanner").assertDoesNotExist()
        PrepStatus.update(emptyList())
        compose.onNodeWithTag("prepStatusBanner").assertDoesNotExist()
        PrepStatus.update(listOf(prep))
        compose.onNodeWithTag("prepStatusBanner").assertTextContains("Battery prep on")
        compose.mainClock.autoAdvance = false
        PrepStatus.update(emptyList())
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag("prepStatusBanner").assertTextContains("Battery prep stopped")
        compose.mainClock.advanceTimeBy(11_000)
        compose.onNodeWithTag("prepStatusBanner").assertDoesNotExist()
    }

    @Test
    fun tappingTheBanner_doesNotReachThePhoneScreen() {
        var taps = 0
        compose.setContent {
            androidx.compose.foundation.layout.Box {
                androidx.compose.ui.viewinterop.AndroidView({ android.view.View(it).apply {
                    setOnTouchListener { _, _ -> taps++; true } } },
                    androidx.compose.ui.Modifier.fillMaxSize().testTag("phone"))
                PrepStatusBanner()
            }
        }
        compose.onNodeWithTag("phone").performTouchInput { click(topLeft + androidx.compose.ui.geometry.Offset(5f, 5f)) }
        assertTrue(taps > 0)
        taps = 0
        PrepStatus.update(listOf(prep))
        compose.onNodeWithTag("prepStatusBanner").assertHasNoClickAction().performTouchInput { click() }
        assertEquals(0, taps)
    }

    @Test
    fun losingAccess_isNotReportedAsStopped() {
        compose.setContent { PrepStatusBanner() }
        PrepStatus.update(listOf(prep))
        compose.onNodeWithTag("prepStatusBanner").assertIsDisplayed()
        PrepStatus.disconnected()
        compose.onNodeWithTag("prepStatusBanner").assertDoesNotExist()
    }

    @Test
    fun setting_enablesTheListenerAndOpensNotificationAccess() {
        assertFalse(PrepStatus.isEnabled(app))
        compose.setContent { androidx.compose.foundation.layout.Column { PrepStatusSetting() } }
        compose.onNodeWithTag("prepStatusAccess").assertDoesNotExist()
        compose.onNodeWithTag("prepStatusSetting").performClick()
        assertTrue(PrepStatus.isEnabled(app))
        compose.onNodeWithTag("prepStatusState").assertTextContains("Notification access is off.")
        compose.onNodeWithTag("prepStatusAccess").performClick()
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, shadowOf(app).nextStartedActivity.action)
        shadowOf(app).checkActivities(true)
        compose.onNodeWithTag("prepStatusAccess").performClick()
        shadowOf(app).checkActivities(false)
        compose.onNodeWithTag("prepStatusUnavailable").assertIsDisplayed()
        compose.onNodeWithTag("prepStatusSetting").performClick()
        assertFalse(PrepStatus.isEnabled(app))
    }
}
