package com.openautolink.app.ui.components

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.ui.settings.FloatingOalButtonSetting
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], qualifiers = "w960dp-h480dp-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class FloatingOalButtonStyleTest {
    @get:Rule val compose = createOalComposeRule()

    @Test fun `missing and invalid shape values preserve round default`() {
        assertEquals(AppPreferences.OVERLAY_BUTTON_SHAPE_ROUND,
            AppPreferences.normalizeOverlayButtonShape(null))
        assertEquals(AppPreferences.OVERLAY_BUTTON_SHAPE_ROUND,
            AppPreferences.normalizeOverlayButtonShape("corrupt"))
        assertEquals(AppPreferences.OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE,
            AppPreferences.normalizeOverlayButtonShape(AppPreferences.OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE))
    }

    @Test fun `display setting selects rounded square immediately`() {
        var selected = AppPreferences.OVERLAY_BUTTON_SHAPE_ROUND
        compose.setContent {
            MaterialTheme {
                FloatingOalButtonSetting(selected) { selected = it }
            }
        }

        compose.onNodeWithTag("overlayButtonShape_${AppPreferences.OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE}")
            .performClick()
        compose.runOnIdle {
            assertEquals(AppPreferences.OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE, selected)
        }
    }

    @Test fun `floating logo source is full color and does not hardcode a grey glyph`() {
        val controls = File("src/main/java/com/openautolink/app/ui/components/ProjectionOverlayControls.kt").readText()
        val button = File("src/main/java/com/openautolink/app/ui/components/DraggableOverlayButton.kt").readText()
        assertEquals(1, Regex("R\\.mipmap\\.ic_launcher_foreground").findAll(controls).count())
        assertFalse("the floating menu must use the real logo colors", controls.contains("R.drawable.ic_oal_glyph"))
        assertFalse("the full-color logo must not be tinted", button.contains("contentColor ="))
    }
}
