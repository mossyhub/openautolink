// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.app.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.openautolink.app.data.title
import com.openautolink.carplaylab.network.ReceiverPortRole
import com.openautolink.app.data.WirelessPortProfile
import com.openautolink.app.data.WirelessPortSettings
import com.openautolink.app.ui.components.LocalEchoTextField

@Composable
internal fun WirelessPortSettingsGroup(
    draft: WirelessPortSettings,
    enabled: Boolean,
    update: ((WirelessPortSettings) -> WirelessPortSettings) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(0L) }
    SettingsGroup {
        Text("Wireless port profile", style = MaterialTheme.typography.titleMedium)
        Box {
            FilledTonalButton(
                onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("wirelessPortProfile"),
            ) { Text(draft.profile.label + " ▾") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                WirelessPortProfile.entries.forEach { profile ->
                    DropdownMenuItem(text = { Text(profile.label) }, enabled = enabled, onClick = {
                        expanded = false
                        update { it.copy(profile = profile) }
                    })
                }
            }
        }
        when (draft.profile) {
            WirelessPortProfile.GM_EV_AAOS ->
                SettingsHelp("CarPlay requires TCP 7000 for control. Other connections use the original GM EV hotspot defaults.")
            WirelessPortProfile.GM_AAOS_3_7_IPV4 ->
                SettingsHelp("Uses TCP 5000 for CarPlay control. Select IPv4 and the vehicle hotspot interface in Connection settings. For Bluetooth media fallback, use Audio settings.")
            WirelessPortProfile.CUSTOM -> {
                SettingsHelp("OAL does not scan for ports. Run your own port scan from a laptop connected to your vehicle's hotspot to check which TCP and UDP ports are reachable.")
                SettingsHelp("Enter one port for a fixed assignment, a list such as 7011, 8000-8010, 9000 to try in order, or 0 alone for automatic assignment. Ports can overlap across fields.")
                for (transport in listOf("tcp", "udp")) {
                    Text("CarPlay — ${transport.uppercase()}", style = MaterialTheme.typography.titleSmall)
                    ReceiverPortRole.entries.filter { it.transport == transport }.forEach { role ->
                        PortListField(role.title, role.name, draft.carPlay.getValue(role),
                            WirelessPortSettings.defaults.getValue(role), reset, enabled) { text ->
                            update { it.copy(carPlay = it.carPlay + (role to text)) }
                        }
                    }
                }
                Text("Android Auto — TCP", style = MaterialTheme.typography.titleSmall)
                PortListField("Wireless (WPP)", "WPP", draft.wpp, WirelessPortSettings.DEFAULT_WPP, reset, enabled) { text ->
                    update { it.copy(wpp = text) }
                }
                TextButton(enabled = enabled, onClick = {
                    reset++
                    update { WirelessPortSettings(WirelessPortProfile.CUSTOM) }
                }) { Text("Restore GM EV AAOS defaults") }
                SettingsHelp("If a function needs multiple simultaneous sockets, give it multiple ports or use 0.")
            }
        }
    }
}

@Composable
private fun PortListField(
    title: String, id: String, value: String, default: String, reset: Long, enabled: Boolean, edit: (String) -> Unit,
) {
    val invalid = !WirelessPortSettings.valid(value)
    LocalEchoTextField(
        value = value, onValueChange = edit, enabled = enabled,
        externalValue = default, externalValueVersion = reset,
        label = { Text(title) }, isError = invalid,
        supportingText = if (invalid) {
            { Text("Use 0 alone or unique ports from 1024 to 65535. Limit: ${WirelessPortSettings.MAX_INPUT_LENGTH} characters and ${WirelessPortSettings.MAX_CANDIDATES} ports including ranges.") }
        } else null,
        modifier = Modifier.fillMaxWidth().testTag("wirelessPorts$id"),
    )
}
