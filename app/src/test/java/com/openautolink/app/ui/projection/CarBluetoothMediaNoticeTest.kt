package com.openautolink.app.ui.projection

import android.app.Application
import androidx.compose.material3.MaterialTheme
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

    @Test fun noticeExplainsTheFixCollapsesAndNeverOpensSettingsWithoutPark() {
        compose.setContent { MaterialTheme { CarBluetoothMediaNotice(alwaysInPark = false) } }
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

    @Test fun alwaysInParkBypassesTheParkGateWithoutFabricatingParkToStartAnActivity() {
        compose.setContent { MaterialTheme { CarBluetoothMediaNotice(alwaysInPark = true) } }
        compose.onNodeWithTag("carBluetoothMediaSettings").performClick()
        // With the override on, Park can no longer be the blocker, so PARK_REQUIRED must not appear.
        compose.onNodeWithText(VehiclePhoneSettingsLauncher.Result.PARK_REQUIRED.message!!).assertDoesNotExist()
        // And since the test harness has no real vehicle phone-settings activity, nothing launches —
        // the override lets the action through, it does not invent a destination.
        assertNull("no real settings activity exists to start in the harness",
            shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }
}
