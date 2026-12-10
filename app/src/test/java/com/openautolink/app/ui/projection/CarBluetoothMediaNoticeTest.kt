package com.openautolink.app.ui.projection

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.openautolink.app.ui.settings.VehiclePhoneSettingsLauncher
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class, qualifiers = "w960dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CarBluetoothMediaNoticeTest {
    @get:Rule val compose = createOalComposeRule()

    // Stands in for ProjectionViewModel's hoisted expanded state.
    private var expanded by mutableStateOf(true)

    @Composable private fun Notice(alwaysInPark: Boolean) =
        CarBluetoothMediaNotice(alwaysInPark = alwaysInPark, expanded = expanded, onExpandedChange = { expanded = it })

    @Test fun noticeExplainsTheFixCollapsesAndNeverOpensSettingsWithoutPark() {
        compose.setContent { MaterialTheme { Notice(alwaysInPark = false) } }
        compose.onNodeWithText(CAR_BLUETOOTH_MEDIA_MESSAGE).assertIsDisplayed()

        // No fresh VHAL Park evidence and Always in Park off: the launcher must refuse.
        compose.onNodeWithTag("carBluetoothMediaSettings").performClick()
        compose.onNode(hasText(VehiclePhoneSettingsLauncher.Result.PARK_REQUIRED.message!!) or
            hasText(VehiclePhoneSettingsLauncher.Result.FOREGROUND_REQUIRED.message!!)).assertIsDisplayed()
        assertNull("no settings screen opens until Park is confirmed",
            shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)

        compose.onNodeWithTag("carBluetoothMediaHide").performClick()
        compose.onNodeWithText(CAR_BLUETOOTH_MEDIA_MESSAGE).assertDoesNotExist()
        compose.onNodeWithTag("carBluetoothMediaShow").performClick()
        compose.onNodeWithText(CAR_BLUETOOTH_MEDIA_MESSAGE).assertIsDisplayed()
    }

    @Test fun hideSurvivesTheNoticeLeavingTheScreen() {
        var shown by mutableStateOf(true)
        compose.setContent { MaterialTheme { if (shown) Notice(alwaysInPark = false) } }
        compose.onNodeWithTag("carBluetoothMediaHide").performClick()
        // Settings opening, a video drop or a census flip all remove the notice for a while.
        shown = false
        compose.waitForIdle()
        shown = true
        compose.waitForIdle()
        compose.onNodeWithText(CAR_BLUETOOTH_MEDIA_MESSAGE).assertDoesNotExist()
        compose.onNodeWithTag("carBluetoothMediaShow").assertIsDisplayed()
    }

    @Test fun alwaysInParkBypassesTheParkGateWithoutFabricatingParkToStartAnActivity() {
        compose.setContent { MaterialTheme { Notice(alwaysInPark = true) } }
        compose.onNodeWithTag("carBluetoothMediaSettings").performClick()
        // With the override on, Park can no longer be the blocker, so PARK_REQUIRED must not appear.
        compose.onNodeWithText(VehiclePhoneSettingsLauncher.Result.PARK_REQUIRED.message!!).assertDoesNotExist()
        // And since the test harness has no real vehicle phone-settings activity, nothing launches —
        // the override lets the action through, it does not invent a destination.
        assertNull("no real settings activity exists to start in the harness",
            shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }
}
