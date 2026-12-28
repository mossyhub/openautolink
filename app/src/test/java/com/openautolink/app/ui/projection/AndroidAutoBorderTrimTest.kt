package com.openautolink.app.ui.projection

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w1200dp-h900dp-mdpi")
class AndroidAutoBorderTrimTest {
    @get:Rule val compose = createOalComposeRule()

    @Test fun offAndLetterboxLeaveTheLayoutUntouched() {
        val none = AndroidAutoBorderTrim()
        assertEquals(none, AndroidAutoBorderTrim.resolve(0, "crop", "left"))
        assertEquals(none, AndroidAutoBorderTrim.resolve(12, "letterbox", "left"))
        assertSame(Modifier, Modifier.overhang(none))
    }

    @Test fun trimsTheSideAwayFromTheRailAndIsBounded() {
        assertEquals(AndroidAutoBorderTrim(0, 12, 12), AndroidAutoBorderTrim.resolve(12, "crop", "left"))
        assertEquals(AndroidAutoBorderTrim(12, 12, 0), AndroidAutoBorderTrim.resolve(12, "crop", "right"))
        assertEquals(AppPreferences.MAX_AA_BORDER_TRIM_PX, AndroidAutoBorderTrim.resolve(999, "crop", "left").right)
    }

    @Test fun leftHandDriveMeasuresLargerAndMapsTouchIntoTheOverhang() =
        verify("left", expectedTouch = Offset(100f, 62f))

    @Test fun rightHandDriveMeasuresLargerAndMapsTouchIntoTheOverhang() =
        verify("right", expectedTouch = Offset(112f, 62f))

    private fun verify(driveSide: String, expectedTouch: Offset) {
        var measured = 0 to 0
        var touched: Offset? = null
        compose.setContent {
            Box(Modifier.size(1000.dp, 500.dp).testTag("panel")) {
                BoxWithConstraints(
                    Modifier.fillMaxSize().clipToBounds()
                        .overhang(AndroidAutoBorderTrim.resolve(12, "crop", driveSide)),
                ) {
                    measured = constraints.maxWidth to constraints.maxHeight
                    Box(Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitPointerEventScope { touched = awaitPointerEvent().changes.first().position }
                    })
                }
            }
        }
        compose.onNodeWithTag("panel").performTouchInput { click(Offset(100f, 50f)) }
        compose.runOnIdle {
            assertEquals(1012 to 524, measured)
            assertEquals(expectedTouch, touched)
        }
    }
}
