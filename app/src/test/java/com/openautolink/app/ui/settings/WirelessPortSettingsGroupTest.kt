// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.app.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.openautolink.carplaylab.network.ReceiverPortRole
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import com.openautolink.app.data.WirelessPortProfile
import com.openautolink.app.data.WirelessPortSettings
import com.openautolink.app.ui.testing.createOalComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1200dp-h800dp-land-mdpi")
class WirelessPortSettingsGroupTest {
    @get:Rule val compose = createOalComposeRule()

    @Test fun customFieldsAreIndependentAndResetTogether() {
        val draft = mutableStateOf(WirelessPortSettings())
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    WirelessPortSettingsGroup(draft.value, enabled = true) { edit ->
                        draft.value = edit(draft.value)
                    }
                }
            }
        }
        val menu = compose.onNodeWithTag("wirelessPortProfile")
        val control = compose.onNodeWithTag("wirelessPortsCONTROL")
        val video = compose.onNodeWithTag("wirelessPortsSCREEN")
        val wpp = compose.onNodeWithTag("wirelessPortsWPP")
        menu.assertTextContains("GM EV AAOS", substring = true)
        control.assertDoesNotExist()
        val scanHelp = compose.onNodeWithText("OAL does not scan", substring = true)
        scanHelp.assertDoesNotExist()
        menu.performClick()
        compose.onNodeWithText("Dynamic").assertDoesNotExist()
        compose.onNodeWithText("GM AAOS 3.7").performClick()
        compose.runOnIdle { assertEquals(WirelessPortProfile.GM_AAOS_3_7_IPV4, draft.value.profile) }
        control.assertDoesNotExist()
        wpp.assertDoesNotExist()
        menu.performClick()
        compose.onNodeWithText("Custom").performClick()
        scanHelp.assertExists().assertTextContains("laptop connected to your vehicle's hotspot", substring = true)
        ReceiverPortRole.entries.forEach { compose.onNodeWithTag("wirelessPorts${it.name}").assertExists() }
        control.performScrollTo().performTextReplacement("7011")
        video.performScrollTo().performTextReplacement("0")
        wpp.performScrollTo().performTextReplacement("0,7000")
        compose.runOnIdle {
            assertEquals("7011", draft.value.carPlay[ReceiverPortRole.CONTROL])
            assertEquals("0", draft.value.carPlay[ReceiverPortRole.SCREEN])
            assertNotNull(draft.value.validationError())
        }
        compose.onNodeWithText("Restore GM EV AAOS defaults").performScrollTo().performClick()
        control.assertTextContains("7000")
        video.assertTextContains(WirelessPortSettings.DEFAULT_TCP)
        wpp.assertTextContains(WirelessPortSettings.DEFAULT_WPP)
        menu.performScrollTo().performClick()
        compose.onNodeWithText("GM EV AAOS").performClick()
        compose.runOnIdle { assertEquals(WirelessPortProfile.GM_EV_AAOS, draft.value.profile) }
        wpp.assertDoesNotExist()
    }
}
