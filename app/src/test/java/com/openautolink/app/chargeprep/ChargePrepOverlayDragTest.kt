package com.openautolink.app.chargeprep

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.ui.components.DraggableOverlay
import com.openautolink.app.ui.components.OverlayButtonPositionStore
import com.openautolink.app.ui.testing.createOalComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class, qualifiers = "w1200dp-h800dp-land-mdpi")
class ChargePrepOverlayDragTest {
    @get:Rule val compose = createOalComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = app.getSharedPreferences("overlay_positions", Context.MODE_PRIVATE)

    @Before fun clear() { prefs.edit().clear().commit() }
    @After fun reset() = runBlocking {
        AppPreferences.getInstance(app).setChargePrepCarScreen(false)
        PrepStatus.setEnabled(app, false)
        prefs.edit().clear().commit()
        Unit
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** Settings load asynchronously. */
    private fun awaitShown(tag: String) = compose.waitUntil(5000) {
        compose.onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun drag(tag: String, by: Offset) {
        val start = bounds(tag).center
        compose.onNodeWithTag("screen").performTouchInput {
            down(start)
            advanceEventTime(700)
            moveTo(start + by / 2f, delayMillis = 100)
            moveTo(start + by, delayMillis = 100)
            up()
        }
        compose.waitForIdle()
    }

    /** Each real overlay, one at a time because three of them start in the same area. */
    private fun movesAndStays(tag: String, by: Offset, content: @androidx.compose.runtime.Composable () -> Unit) {
        var visit by mutableIntStateOf(0)
        compose.setContent {
            Box(Modifier.fillMaxSize().testTag("screen")) { key(visit) { content() } }
        }
        awaitShown(tag)
        val before = bounds(tag)
        drag(tag, by)
        val after = bounds(tag)
        assertEquals(before.left + by.x, after.left, 1.5f)
        assertEquals(before.top + by.y, after.top, 1.5f)
        visit++
        compose.waitForIdle()
        awaitShown(tag)
        assertEquals("position is remembered", after, bounds(tag))
        OverlayButtonPositionStore.resetAll(prefs)
        compose.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertEquals("Restore button positions resets it", before, bounds(tag))
        assertNull("dragging never opens anything", shadowOf(app).nextStartedActivity)
    }

    @Test fun chargePrepButton() = movesAndStays("chargePrepButton", Offset(-200f, 300f)) {
        ChargePrepControls("1 Main St", 150)
    }.also { compose.onNodeWithTag("chargePrepDialog").assertDoesNotExist() }

    @Test fun carPlayChargerButton() = movesAndStays("carPlayFindCharger", Offset(200f, 300f)) {
        CarPlayChargerControls(navigating = true, visible = true)
    }.also { compose.onNodeWithTag("carPlayFindChargerDialog").assertDoesNotExist() }

    @Test fun manualPrepButton() {
        runBlocking { AppPreferences.getInstance(app).setChargePrepCarScreen(true) }
        movesAndStays("carChargingScreen", Offset(-500f, 400f)) { CarChargingButton(visible = true) }
    }

    @Test fun prepStatusBanner() {
        PrepStatus.update(listOf(android.service.notification.StatusBarNotification(
            PrepStatus.CHARGE_ASSIST, PrepStatus.CHARGE_ASSIST, 123456, "tag", 1000, 1, 0,
            android.app.Notification.Builder(app, "ea_notification_high_priority")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Preparing").build(),
            android.os.Process.myUserHandle(), 1L)))
        movesAndStays("prepStatusBanner", Offset(150f, 250f)) { PrepStatusBanner() }
    }

    @Test
    fun tapsStillWork_longPressDoesNotTap_andOffScreenDragsStayVisible() {
        var taps = 0
        compose.setContent {
            Box(Modifier.fillMaxSize().testTag("screen")) {
                DraggableOverlay("overlay_manual_prep", Alignment.TopEnd) {
                    Button({ taps++ }, Modifier.testTag("button")) { Text("Go") }
                }
            }
        }
        compose.onNodeWithTag("button").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, taps) }
        drag("button", Offset.Zero)
        compose.runOnIdle { assertEquals(1, taps); assertTrue(prefs.all.isEmpty()) }
        drag("button", Offset(-5000f, 5000f))
        val screen = bounds("screen")
        val button = bounds("button")
        assertTrue("$button", button.left >= screen.left && button.bottom <= screen.bottom)
        compose.onNodeWithTag("button").performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, taps) }
    }

    @Test
    fun textChangeDuringADragKeepsDragging() {
        var label by mutableStateOf("Battery prep on")
        compose.setContent {
            Box(Modifier.fillMaxSize().testTag("screen")) {
                DraggableOverlay("overlay_prep_status", Alignment.TopCenter) { Text(label, Modifier.testTag("text")) }
            }
        }
        val start = bounds("text").center
        val top = bounds("text").top
        compose.onNodeWithTag("screen").performTouchInput {
            down(start); advanceEventTime(700); moveTo(start + Offset(0f, 100f), delayMillis = 100)
        }
        compose.runOnIdle { label = "Prep status ended. Check the car." }
        compose.onNodeWithTag("screen").performTouchInput {
            moveTo(start + Offset(0f, 200f), delayMillis = 100); up()
        }
        assertEquals(top + 200f, bounds("text").top, 1.5f)
    }
}
