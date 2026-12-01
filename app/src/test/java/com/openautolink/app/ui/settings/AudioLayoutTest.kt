package com.openautolink.app.ui.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w1200dp-h640dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AudioLayoutTest {
    @get:Rule val compose = createOalComposeRule()
    private var root: View? = null

    @Test fun landscapeGroupsAndroidAutoAndCarPlaySideBySideWithOneAudioScroller() {
        show()
        val aa = compose.onNodeWithTag("audioAndroidAutoPane").fetchSemanticsNode().boundsInRoot
        val cp = compose.onNodeWithTag("audioCarPlayPane").fetchSemanticsNode().boundsInRoot
        assertTrue("Protocol panes should be horizontal: $aa, $cp", aa.top == cp.top && aa.right < cp.left)
        val scroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.onNodeWithTag("audioPanelScroll").assert(scroll)
        compose.onAllNodes(scroll and hasAnyAncestor(hasTestTag("audioPanelScroll"))).assertCountEquals(0)
        capture("audio-grouped-landscape")
        assertScope("micSource_car", "audioAndroidAutoPane")
        assertScope("volumeOffset_Navigation", "audioAndroidAutoPane")
        assertScope("callHandler_CAR_BLUETOOTH", "audioCarPlayPane")
        assertScope("openVehicleAudio", "audioSharedPane")
        compose.onNodeWithTag("saveAndConnectButton").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w440dp-h800dp-port-mdpi")
    fun narrowLargeTextStacksProtocolGroupsAndKeepsTheSharedControlReachable() {
        RuntimeEnvironment.setFontScale(1.45f)
        try {
            show()
            val aa = compose.onNodeWithTag("audioAndroidAutoPane").fetchSemanticsNode()
            val cp = compose.onNodeWithTag("audioCarPlayPane").fetchSemanticsNode()
            assertTrue("The second protocol should be below the first: ${aa.positionInRoot}, ${cp.positionInRoot}",
                aa.positionInRoot.x == cp.positionInRoot.x && cp.positionInRoot.y >= aa.positionInRoot.y + aa.size.height)
            capture("audio-grouped-narrow-large-text")
            assertScope("micSource_car", "audioAndroidAutoPane")
            assertScope("callHandler_CAR_BLUETOOTH", "audioCarPlayPane")
            assertScope("openVehicleAudio", "audioSharedPane")
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    private fun show() {
        val vm = SettingsViewModel(RuntimeEnvironment.getApplication())
        compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) {
            root = LocalView.current.rootView
            SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm)
        } }
        compose.onNodeWithTag("settingsTab_AUDIO").performScrollTo().performClick()
    }

    private fun assertScope(control: String, pane: String) {
        compose.onNode(hasTestTag(control) and hasAnyAncestor(hasTestTag(pane)), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    private fun capture(name: String) {
        val dir = File("build/settings-audio")
        dir.mkdirs()
        compose.runOnIdle {
            val view = requireNotNull(root)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
    }
}
