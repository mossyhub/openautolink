package com.openautolink.app.chargeprep

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.app.input.ProcessVehicleDataRuntime
import com.openautolink.app.navigation.VehicleEnergyForecast
import com.openautolink.app.ui.components.DraggableOverlay
import com.openautolink.app.ui.components.OalAlertDialog
import com.openautolink.app.ui.diagnostics.MicrophoneDiagnosticPark
import com.openautolink.app.ui.settings.SettingsToggleRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Button and confirmation for one phone route. Stays available for a resend until hidden for that destination. */
@Composable
internal fun ChargePrepControls(
    destination: String?,
    powerKw: Int?,
    modifier: Modifier = Modifier,
    includeOtherApps: Boolean = false,
    autoSend: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Google Maps shares an address; apps such as Waze and ABRP don't, and Android Auto never names the app.
    val address = destination?.takeIf { it.isNotBlank() }
    if (address == null && !includeOtherApps) return
    var handled by rememberSaveable { mutableStateOf<String?>(null) }
    var network by remember(address) {
        mutableStateOf(ChargerNetwork.forAddress(context, address.orEmpty()))
    }
    var open by remember(address) { mutableStateOf(false) }
    var locating by remember(address) { mutableStateOf(false) }
    var notFound by remember(address) { mutableStateOf(false) }
    val key = address.orEmpty()
    val mutedDestination by ChargePrepMute.destination.collectAsStateWithLifecycle()
    val muted = address != null && address == mutedDestination
    val sentDestination by ChargePrepMute.sent.collectAsStateWithLifecycle()
    val sent = address != null && address == sentDestination
    var muteOnSend by rememberSaveable { mutableStateOf(true) }
    if (handled == key && !muted) return

    DraggableOverlay("overlay_charge_prep", Alignment.TopCenter, modifier) {
        FilledTonalButton(onClick = { open = true }, modifier = Modifier.testTag("chargePrepButton")) {
            Text(if (muted) "Directions muted" else "Charge prep")
        }
    }
    if (!open) {
        autoSend()
        return
    }

    OalAlertDialog(
        modifier = Modifier.testTag("chargePrepDialog"),
        onDismissRequest = { open = false },
        title = { Text(if (address == null) "Find charger in car Maps?" else "Send route to car Maps?") },
        text = {
            Column {
                if (address == null) {
                    Text("This map app hasn't shared its destination, so OpenAutoLink can't send the route. Search the " +
                        "car's Maps for chargers, pick the same one, and tap Start.")
                    Text("Charging network", Modifier.padding(top = 12.dp))
                    ChargerNetworkChips(network) { network = it }
                    Text("The two apps may show different routes, arrival times and directions.",
                        Modifier.padding(top = 12.dp))
                } else {
                    Text(address, style = MaterialTheme.typography.titleMedium)
                    powerKw?.let { Text("Next charging stop: up to $it kW", Modifier.padding(top = 4.dp)) }
                    Text("Charging network at this stop", Modifier.padding(top = 12.dp))
                    ChargerNetworkChips(network) { network = it }
                    Text("OpenAutoLink opens the car's Maps, then returns within about 9 seconds. If Send route picks " +
                        "the wrong place, try Send as charger and tap Start in Maps if it asks.",
                        Modifier.padding(top = 12.dp))
                    SettingsToggleRow(
                        label = "Mute Android Auto directions",
                        checked = if (muted || sent) muted else muteOnSend,
                        onCheckedChange = {
                            muteOnSend = it
                            if (!it) ChargePrepMute.clear() else if (sent) ChargePrepMute.mute(address)
                        },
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
                        ChargerNetwork.remember(context, address, network)
                        locating = true
                        notFound = false
                        scope.launch {
                            val sent = ChargePrepHandoff.sendAsCharger(context, address, network, powerKw, muteOnSend)
                            locating = false
                            if (sent) open = false else notFound = true
                        }
                    },
                ) { Text(if (locating) "Finding…" else "Send as charger") }
                TextButton(
                    enabled = !locating,
                    modifier = Modifier.testTag("chargePrepSendRoute"),
                    onClick = {
                        ChargerNetwork.remember(context, address, network)
                        ChargePrepHandoff.sendRoute(context, address, network, muteOnSend)
                        open = false
                    },
                ) { Text("Send route") }
            } else {
                TextButton(
                    modifier = Modifier.testTag("chargePrepBrowse"),
                    onClick = {
                        ChargerNetwork.remember(context, "", network)
                        ChargePrepHandoff.browseChargers(context, network)
                        open = false
                    },
                ) { Text("Find charger") }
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

/** CarPlay shares neither the destination nor charger power, so the driver picks the charger in the car's Maps. */
@Composable
internal fun CarPlayChargerControls(navigating: Boolean, visible: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Hiding lasts for one CarPlay route, including while settings cover the screen.
    var hidden by remember(navigating) { mutableStateOf(false) }
    var open by remember(navigating) { mutableStateOf(false) }
    var network by remember { mutableStateOf(ChargerNetwork.forAddress(context, "")) }
    if (!navigating || !visible || hidden) return

    DraggableOverlay("overlay_carplay_charger", Alignment.TopCenter, modifier) {
        FilledTonalButton(onClick = { open = true }, modifier = Modifier.testTag("carPlayFindCharger")) {
            Text("Find fast charger")
        }
    }
    if (!open) return
    OalAlertDialog(
        modifier = Modifier.testTag("carPlayFindChargerDialog"),
        onDismissRequest = { open = false },
        title = { Text("Find charger in car Maps?") },
        text = {
            Column {
                Text("Pick the same fast charger in the car's Maps and tap Start.")
                Text("Charging network", Modifier.padding(top = 12.dp))
                ChargerNetworkChips(network) { network = it }
                Text("Routes and arrival times may differ from CarPlay.", Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("carPlayFindChargerOpen"),
                onClick = {
                    ChargerNetwork.remember(context, "", network)
                    ChargePrepHandoff.browseChargers(context, network)
                    open = false
                },
            ) { Text("Find charger") }
        },
        dismissButton = {
            TextButton(modifier = Modifier.testTag("carPlayFindChargerHide"), onClick = { hidden = true }) {
                Text("Hide for this route")
            }
        },
    )
}

@Composable
private fun ChargerNetworkChips(selected: ChargerNetwork, onSelect: (ChargerNetwork) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChargerNetwork.entries.forEach {
            FilterChip(selected = selected == it, onClick = { onSelect(it) },
                label = { Text(it.label) }, modifier = Modifier.testTag("chargePrepNetwork_${it.name}"))
        }
    }
}

/** Sends a fast-charger route once, while parked with projection in front. The button stays for everything else. */
@Composable
internal fun ChargePrepAutoSend(
    destination: String?,
    destinationDistanceMeters: Int?,
    forecast: VehicleEnergyForecast?,
    now: () -> Long = SystemClock::elapsedRealtime,
    parked: () -> Boolean = { MicrophoneDiagnosticPark.isFreshPark() },
    whileDriving: Boolean = false,
    nextTurnMeters: Int? = null,
    speedKmh: () -> Float? = { ProcessVehicleDataRuntime.latestVehicleData()?.value?.speedKmh },
) {
    val address = destination?.takeIf { it.isNotBlank() } ?: return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentForecast by rememberUpdatedState(forecast)
    val currentDistance by rememberUpdatedState(destinationDistanceMeters)
    val currentWhileDriving by rememberUpdatedState(whileDriving)
    val currentTurn by rememberUpdatedState(nextTurnMeters)
    val since = remember(address) { now() }
    LaunchedEffect(address, lifecycleOwner) {
        CarNavigationFocus.start(context)
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(ChargePrepAuto.SETTLE_MS)
            while (isActive) {
                if (ChargePrepMute.sent.value != address &&
                    (parked() || currentWhileDriving && ChargePrepAuto.isClearAhead(currentTurn, speedKmh())) &&
                    ChargePrepAuto.isFastCharger(currentForecast, currentDistance, since, now()) &&
                    CarNavigationFocus.mapsNavigating() != true && ChargePrepAuto.claim(address, now())) {
                    DiagnosticLog.i("chargeprep", "automatic handoff parked=${parked()}")
                    Toast.makeText(context, "Sending route to the car's Maps for charge prep", Toast.LENGTH_LONG).show()
                    ChargePrepHandoff.sendRoute(context, address,
                        ChargerNetwork.forAddress(context, address), mute = true)
                }
                delay(ChargePrepAuto.POLL_MS)
            }
        }
    }
}
