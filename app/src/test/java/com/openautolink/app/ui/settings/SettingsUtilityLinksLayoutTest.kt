package com.openautolink.app.ui.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.openautolink.app.ui.testing.createOalComposeRule
import com.openautolink.app.ui.theme.OalUiScale
import com.openautolink.app.ui.theme.OpenAutoLinkTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [32], qualifiers = "w800dp-h400dp-mdpi")
class SettingsUtilityLinksLayoutTest {
    @get:Rule val compose = createOalComposeRule()

    @Test fun wideControlsStayOnOneLine() = render("wide", 700, 125, oneLine = true)

    @Test @Config(qualifiers = "w400dp-h400dp-mdpi")
    fun narrowControlsWrapWithoutClippingAtLargeScale() = render("narrow", 300, 150, oneLine = false)

    private fun render(name: String, width: Int, scale: Int, oneLine: Boolean) {
        var root: View? = null
        compose.setContent {
            OpenAutoLinkTheme(oalUiScalePercent = scale) {
                Surface(Modifier.fillMaxSize()) {
                    root = LocalView.current.rootView
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.width(width.dp).testTag("utilityPane")) {
                            OalUiScale {
                                Column {
                                    Text("Wireless: reconnects automatically. USB: unplug and reconnect.",
                                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("utilityGuidance"))
                                    SettingsUtilityLinks()
                                }
                            }
                        }
                    }
                }
            }
        }
        val pane = compose.onNodeWithTag("utilityPane").fetchSemanticsNode().boundsInRoot
        val guidance = compose.onNodeWithTag("utilityGuidance").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val legal = compose.onNodeWithTag("settingsLegalNotices").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val support = compose.onNodeWithTag("supportOpenAutoLink").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("controls follow guidance: $guidance / $legal / $support", legal.top >= guidance.bottom && support.top >= guidance.bottom)
        assertTrue("legal target: $legal", legal.height >= 48f * scale / 100 - 1f)
        assertTrue("support target: $support", support.height >= 48f * scale / 100 - 1f)
        for (bounds in listOf(legal, support)) assertTrue("inside pane: $bounds / $pane", bounds.left >= pane.left - 1f && bounds.right <= pane.right + 1f)
        if (oneLine) assertTrue("controls share one line: $legal / $support", kotlin.math.abs(legal.top - support.top) < 1f && legal.right <= support.left)
        else assertTrue("controls wrap in order: $legal / $support", support.top >= legal.bottom && kotlin.math.abs(legal.left - support.left) < 1f)
        compose.runOnIdle {
            val view = requireNotNull(root)
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            val dir = File("build/settings-utility-renders"); dir.mkdirs()
            File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
}
