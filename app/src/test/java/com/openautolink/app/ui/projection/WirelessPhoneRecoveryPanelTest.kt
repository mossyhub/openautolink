package com.openautolink.app.ui.projection

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import java.io.File
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1024dp-h400dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WirelessPhoneRecoveryPanelTest {
    @get:Rule val compose = createOalComposeRule()

    @Test fun waitingPanelLabelsAndRoutesBothActionsWithoutCallingEitherAutomatically() {
        val actions = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                WirelessPhoneRecoveryPanel(true, { actions += "aa" }, { actions += "iphone" }, { actions += "settings" })
            }
        }
        compose.onNodeWithTag("wirelessPhoneRecovery").assertExists()
        compose.onNodeWithText("Waiting for a wireless phone").assertExists()
        compose.onNodeWithText("Retry CarPlay").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), actions) }
        compose.onNodeWithText("Connect Android Auto").performClick()
        compose.onNodeWithText("Connect CarPlay").performClick()
        compose.onNodeWithText("Connection settings").performClick()
        compose.runOnIdle { assertEquals(listOf("aa", "iphone", "settings"), actions) }
    }

    @Test fun startupChoiceDoesNotStartEitherPhoneUntilTapped() {
        var starts = 0
        var view: android.view.View? = null
        compose.setContent { MaterialTheme {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF080D16)) {
                view = LocalView.current.rootView
                Box(contentAlignment = Alignment.Center) {
                    WirelessPhoneRecoveryPanel(true, { starts++ }, { starts++ }, {}, chooseAtStartup = true)
                }
            }
        } }
        compose.onNodeWithText("Choose a phone for this drive").assertIsDisplayed()
        compose.onNodeWithText("Connect Android Auto").assertIsDisplayed()
        compose.onNodeWithText("Connect CarPlay").assertIsDisplayed()
        System.getenv("OAL_CONNECTION_PREVIEW_DIR")?.let { dir -> compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(dir).mkdirs()
            File(dir, "sdk${android.os.Build.VERSION.SDK_INT}-startup-choice.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        } }
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNodeWithText("Connect CarPlay").performClick()
        compose.runOnIdle { assertEquals(1, starts) }
    }

    @Test fun noSavedWirelessIphoneDoesNotOfferAnIphoneAction() {
        compose.setContent { MaterialTheme { WirelessPhoneRecoveryPanel(false, {}, {}, {}) } }
        compose.onNodeWithText("Connect Android Auto").assertExists()
        compose.onNodeWithText("Connect CarPlay").assertDoesNotExist()
    }
}
