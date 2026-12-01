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
        compose.onNodeWithTag("saveAndConnectButton").assertIsDisplayed()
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

    @Test fun captureBluetoothFallbackWalkthroughFromRealAudioUi() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = com.openautolink.app.data.AppPreferences.getInstance(app)
        val wireless = com.openautolink.app.data.CarPlaySettings(enabled = true, connectionMode = "wireless")
        kotlinx.coroutines.runBlocking { prefs.setCarPlaySettings(wireless) }
        val vm = SettingsViewModel(app)
        val calls = androidx.compose.runtime.mutableStateOf(CarPlayCallUiState(preferencesLoaded = true))
        var saves = 0
        val dir = File("build/settings-audio")
        dir.mkdirs()
        val hits = File(dir, "fallback-guide-hits.csv")
        hits.writeText("scene,left,top,right,bottom\n")
        compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) {
            root = LocalView.current.rootView
            SettingsScreen(clusterBindings = clusterSettingsFixture(), viewModel = vm,
                onSaveAndConnect = { saves++ }, audioBindings = AudioSettingsBindings(
                    calls = calls.value,
                    onCallHandlerChange = { calls.value = calls.value.copy(handler = it) },
                    onExtraCarRingtoneChange = {}, onSetUpCalls = {}, onOpenCallSettings = {},
                    onOpenSoundSettings = {}, onOpenVehicleAudio = {}))
        } }
        compose.waitUntil(5000) { vm.carPlaySettingsLoaded.value && vm.carPlaySettings.value.connectionMode == "wireless" }
        fun step(scene: String, tag: String): SemanticsNodeInteraction {
            val node = compose.onNodeWithTag(tag)
            if (tag != "saveAndConnectButton") node.performScrollTo()
            node.assertIsDisplayed()
            val box = node.fetchSemanticsNode().boundsInRoot
            hits.appendText("$scene,${box.left},${box.top},${box.right},${box.bottom}\n")
            capture("fallback-guide-$scene")
            return node
        }
        step("01-audio", "settingsTab_AUDIO").performClick()
        step("02-media", "hotspotBluetoothAudio").performClick()
        compose.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.carPlaySettings.value.hotspotBluetoothAudio
        }
        step("03-media-selected", "hotspotBluetoothAudio").assertIsSelected()
        step("04-calls", "callHandler_CAR_BLUETOOTH").performClick()
        step("05-calls-selected", "callHandler_CAR_BLUETOOTH").assertIsSelected()
        compose.onNodeWithTag("hideCarPlayPlayingStatus").assertDoesNotExist()
        step("06-save", "saveAndConnectButton").assertIsEnabled().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, saves) }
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
