package com.openautolink.app.chargeprep

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openautolink.app.ui.components.OalAlertDialog
import com.openautolink.app.ui.settings.SettingsToggleRow
import kotlinx.coroutines.launch

/** Button and confirmation for one phone route. Stays available for a resend until hidden for that destination. */
@Composable
internal fun ChargePrepControls(
    destination: String?,
    powerKw: Int?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val address = destination?.takeIf { it.isNotBlank() }
    var handled by rememberSaveable { mutableStateOf<String?>(null) }
    var open by remember(address) { mutableStateOf(false) }
    var locating by remember(address) { mutableStateOf(false) }
    var notFound by remember(address) { mutableStateOf(false) }
    val key = address.orEmpty()
    val mutedDestination by ChargePrepMute.destination.collectAsStateWithLifecycle()
    val muted = address != null && address == mutedDestination
    var muteOnSend by rememberSaveable { mutableStateOf(true) }
    if (handled == key && !muted) return

    FilledTonalButton(onClick = { open = true }, modifier = modifier.testTag("chargePrepButton")) {
        Text(if (muted) "Directions muted" else "Charge prep")
    }
    if (!open) return

    OalAlertDialog(
        modifier = Modifier.testTag("chargePrepDialog"),
        onDismissRequest = { open = false },
        title = { Text("Send route to car Maps?") },
        text = {
            Column {
                if (address == null) {
                    Text("Android Auto hasn't shared a destination address for this route.")
                } else {
                    Text(address, style = MaterialTheme.typography.titleMedium)
                    powerKw?.let { Text("Next charging stop: up to $it kW", Modifier.padding(top = 4.dp)) }
                    Text("Send route returns here after a few seconds. With Send as charger, tap Start in Maps, " +
                        "then reopen OpenAutoLink.", Modifier.padding(top = 12.dp))
                    SettingsToggleRow(
                        label = "Mute Android Auto directions",
                        checked = if (muted) true else muteOnSend,
                        onCheckedChange = { muteOnSend = it; if (!it) ChargePrepMute.clear() },
                        controlModifier = Modifier.testTag("chargePrepMute"),
                    ) { Text("Mute Android Auto directions") }
                    if (notFound) Text("The car couldn't find this address. Try Send route.",
                        Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (address != null) {
                TextButton(
                    enabled = !locating,
                    modifier = Modifier.testTag("chargePrepSendCharger"),
                    onClick = {
                        locating = true
                        notFound = false
                        scope.launch {
                            val sent = ChargePrepHandoff.sendChargingStop(context, address, powerKw, muteOnSend)
                            locating = false
                            if (sent) open = false else notFound = true
                        }
                    },
                ) { Text(if (locating) "Finding…" else "Send as charger") }
                TextButton(
                    enabled = !locating,
                    modifier = Modifier.testTag("chargePrepSendRoute"),
                    onClick = {
                        ChargePrepHandoff.sendDirectRoute(context, address, muteOnSend)
                        open = false
                    },
                ) { Text("Send route") }
            }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.testTag("chargePrepHide"),
                onClick = { handled = key },
            ) { Text("Hide for this route") }
        },
    )
}
