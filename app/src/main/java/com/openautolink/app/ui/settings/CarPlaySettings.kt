@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.openautolink.app.ui.settings

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import com.openautolink.app.ui.components.OalAlertDialog

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.data.CarPlaySettingsPolicy
import com.openautolink.app.data.CarPlayReceiverAddressPolicy
import com.openautolink.carplaylab.media.CarPlayDisplayPolicy
import com.openautolink.carplaylab.media.CarPlayDisplayPreferences
import com.openautolink.carplaylab.media.CarPlayResolution

/** Pure draft policy: only exact locally qualified profiles are selectable. */
internal object CarPlaySettingsUiPolicy {
    fun selectResolution(current: CarPlaySettings, resolutionId: String,
        qualifiedProfiles: List<CarPlayDisplayPreferences>): CarPlaySettings {
        if (current.fitToWindow && resolutionId in setOf("720p", "1080p", "1440p", "4k"))
            return current.copy(resolution = resolutionId)
        val rates = qualifiedProfiles.filter { it.resolution.id == resolutionId }.map { it.fps }.distinct()
        val fps = current.fps.takeIf { it in rates }
            ?: 30.takeIf { it in rates }
            ?: rates.minWithOrNull(compareBy<Int> { kotlin.math.abs(it - current.fps) }.thenBy { it })
            ?: return current
        return current.copy(resolution = resolutionId, fps = fps, fpsDraft = null)
    }
}

/** Standalone form for callers that explicitly own protocol-scoped Wi-Fi drafts. */
@Composable
fun CarPlaySettingsSection(viewModel: SettingsViewModel) {
    val wiredOnly by viewModel.wiredOnly.collectAsStateWithLifecycle()
    val settings by viewModel.carPlaySettings.collectAsStateWithLifecycle()
    val saving by viewModel.carPlaySettingsSaving.collectAsStateWithLifecycle()
    val loaded by viewModel.carPlaySettingsLoaded.collectAsStateWithLifecycle()
    val enabled = loaded && !saving
    val wireless = !wiredOnly && settings.connectionMode == "wireless"
    SettingsToggleRow(label = "CarPlay", checked = settings.enabled,
        onCheckedChange = viewModel::updateCarPlayEnabled, enabled = enabled,
        controlModifier = Modifier.testTag("carPlayEnabled")) {
        Text("CarPlay", style = MaterialTheme.typography.titleLarge)
        Text("Enable iPhone projection", style = MaterialTheme.typography.bodyMedium)
    }
    Text("CarPlay connection", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val wiredMode = if (wiredOnly) "usb" else settings.connectionMode
        listOf("usb" to "USB", "wireless" to "Wireless").forEach { (mode, label) ->
            FilterChip(selected = wiredMode == mode, enabled = enabled && !wiredOnly,
                onClick = { viewModel.updateCarPlayDraft { it.copy(connectionMode = mode) } },
                label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp).testTag("carPlayConnection_$mode"))
        }
    }
    SettingsHelp("Selecting a connection does not enable CarPlay. Wireless CarPlay is unverified in the car.")
    if (!settings.enabled) return
    if (wireless) ConnectionBluetoothSettings(enabled, tag = "carPlayBluetoothSettings")
    CarPlayConnectionEssentials(viewModel, settings, wireless, enabled)
    CarPlayConnectionAdvanced(viewModel, settings, wireless, enabled, showScopedNetworkCredentials = true)
}

@Composable
internal fun CarPlayConnectionEssentials(
    viewModel: SettingsViewModel,
    draft: CarPlaySettings,
    wireless: Boolean,
    enabled: Boolean,
) {
    if (!wireless) return
    val phones by viewModel.carPlayPhones.collectAsStateWithLifecycle()
    val identityReady by viewModel.carPlayIdentityReady.collectAsStateWithLifecycle()
    val status by viewModel.carPlaySettingsStatus.collectAsStateWithLifecycle()
    val bundledIdentityAvailable = bundledCarPlayIdentityAvailable()
    val bluetoothPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshCarPlaySetup()
    }
    var phoneMenu by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel) { viewModel.refreshCarPlaySetup() }

    HorizontalDivider()
    Text("CarPlay", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    CarPlayReceiverAddress(viewModel, draft, wireless = true, enabled = enabled)
    if (draft.sharedWifiOverride) CarPlayPhoneIp(viewModel, draft, enabled)
    Text("Paired iPhone", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    SettingsHelp("Choose the iPhone you already paired. No extra OAL pairing is needed.")
    val selected = CarPlaySettingsPolicy.selectedPhone(draft.phoneAddress, phones)
    val duplicateNames = remember(phones) { phones.groupingBy { it.name }.eachCount() }
    Box {
        OutlinedButton(onClick = { phoneMenu = true }, enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("carPlayPhone")) {
            Text(selected?.let { it.name.ifBlank { it.address } } ?: "Select a paired iPhone")
        }
        DropdownMenu(expanded = phoneMenu, onDismissRequest = { phoneMenu = false }) {
            DropdownMenuItem(text = { Text("No phone selected") }, enabled = enabled, onClick = {
                viewModel.updateCarPlayDraft { it.copy(phoneAddress = "") }
                phoneMenu = false
            }, modifier = Modifier.heightIn(min = 48.dp))
            phones.forEach { phone ->
                val name = phone.name.ifBlank { phone.address }
                val label = if (phone.name.isNotBlank() && (duplicateNames[phone.name] ?: 0) > 1) "$name · ${phone.address}" else name
                DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = {
                    viewModel.updateCarPlayDraft { it.copy(phoneAddress = phone.address) }
                    phoneMenu = false
                }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }
    if (draft.phoneAddress.isNotBlank() && selected == null && status.isEmpty()) {
        SettingsHelp("The saved iPhone is unavailable. Pair it in Bluetooth settings, then refresh.", color = MaterialTheme.colorScheme.error)
    }
    if (status.isNotEmpty()) SettingsHelp(status, color = MaterialTheme.colorScheme.error)
    TextButton(onClick = { bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT) }, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("carPlayRefreshPhones")) { Text("Refresh paired phones") }
    if (!identityReady && !bundledIdentityAvailable && status.isEmpty()) {
        SettingsHelp("If authentication is missing, use Advanced connection settings to import a CarPlay identity.",
            modifier = Modifier.testTag("carPlayRequiredAction"))
    }
}

@Composable
internal fun ConnectionBluetoothSettings(enabled: Boolean, tag: String) {
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    TextButton(onClick = {
        unavailable = runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }.isFailure
    }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) { Text("Bluetooth settings") }
    if (unavailable) SettingsHelp("Open Bluetooth from the car’s Settings app instead.", color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun CarPlayConnectionAdvanced(
    viewModel: SettingsViewModel,
    draft: CarPlaySettings,
    wireless: Boolean,
    enabled: Boolean,
    showScopedNetworkCredentials: Boolean,
) {
    CarPlayAuthenticationRecovery(viewModel, enabled)
    AndroidBluetoothSettingsButton()
    if (!wireless) CarPlayReceiverAddress(viewModel, draft, wireless = false, enabled = enabled)
    if (wireless) {
        CarPlayManualNetwork(viewModel, draft, enabled)
        if (showScopedNetworkCredentials) CarPlayScopedNetworkCredentials(viewModel, draft, enabled)
    }
    HorizontalDivider()
    Text("CarPlay UI restrictions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    val forcedRestrictions = com.openautolink.app.BuildConfig.CARPLAY_DRIVING_RESTRICTIONS
    SettingsToggleRow(label = "Vehicle-based UI restrictions",
        checked = forcedRestrictions || draft.drivingRestrictionsEnabled,
        onCheckedChange = { value -> viewModel.updateCarPlayDraft { it.copy(drivingRestrictionsEnabled = value) } },
        enabled = enabled && !forcedRestrictions,
        controlModifier = Modifier.testTag("carPlayDrivingRestrictions"),
    ) {
        Text("Vehicle-based UI restrictions")
        SettingsHelp("When enabled, only fresh, valid vehicle Park unlocks the main-screen keyboard and lists. Missing or invalid gear stays restricted.")
        if (forcedRestrictions) SettingsHelp("This build keeps restriction control enabled.")
    }
    SettingsHelp("Always in Park is shared with Android Auto in Input. CarPlay applies it after reconnecting your phone.")
    SettingsHelp("Battery sharing and EV routing are managed in EV & routing.")
}

@Composable
private fun CarPlayReceiverAddress(viewModel: SettingsViewModel, draft: CarPlaySettings, wireless: Boolean, enabled: Boolean) {
    val invalid = CarPlayReceiverAddressPolicy.canonicalOrNull(draft.receiverAddress).let {
        it == null || (wireless && it.isEmpty())
    }
    Column(Modifier.fillMaxWidth().testTag("carPlayReceiverAddress"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(value = draft.receiverAddress,
            onValueChange = { value -> viewModel.updateCarPlayDraft { it.copy(receiverAddress = value) } },
            enabled = enabled, singleLine = true, isError = invalid,
            label = { Text(if (wireless) "Head unit Bluetooth MAC (required)" else "Head unit Bluetooth MAC (optional)") },
            modifier = Modifier.fillMaxWidth().testTag("carPlayReceiverAddressField"))
        if (invalid) SettingsHelp(
            if (wireless) "Wireless CarPlay needs the car’s real Bluetooth MAC before connecting."
            else "Enter the car’s real Bluetooth MAC or leave this blank.",
            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("carPlayReceiverAddressError"))
        if (!wireless) SettingsHelp("Leave blank for the existing USB behavior. Bluetooth association over USB is unverified.")
        SettingsHelp("On GM: Settings app → System → About → Bluetooth address. Use the car’s address, not the phone address or Wi-Fi BSSID. 02:00:00:00:00:00 is a placeholder.")
    }
}

@Composable
private fun CarPlayPhoneIp(viewModel: SettingsViewModel, draft: CarPlaySettings, enabled: Boolean) {
    val invalid = (draft.sharedWifiOverride || draft.peerAddress.isNotBlank()) &&
        !CarPlaySettingsPolicy.configuredEndpoint(draft.peerAddress, draft)
    OutlinedTextField(value = draft.peerAddress,
        onValueChange = { value -> viewModel.updateCarPlayDraft { it.copy(peerAddress = value) } }, enabled = enabled,
        label = { Text(if (draft.sharedWifiOverride) "Phone numeric IP (required)" else "Phone numeric IP (optional)") },
        isError = invalid, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("carPlayPhoneIp"),
        supportingText = if (invalid) ({ Text("Enter the iPhone’s numeric IP matching the network’s address family.") }) else null)
}

@Composable
private fun CarPlayManualNetwork(viewModel: SettingsViewModel, draft: CarPlaySettings, enabled: Boolean) {
    HorizontalDivider()
    Text("Manual network", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    SettingsHelp("Match the network your car is already using. OAL does not change the hotspot.")
    SettingsToggleRow(label = "Use shared Wi-Fi / LAN instead of car hotspot", checked = draft.sharedWifiOverride,
        onCheckedChange = { shared ->
            viewModel.updateCarPlayDraft { current -> current.copy(sharedWifiOverride = shared,
                interfaceName = if (current.interfaceName in listOf("wlan0", "ap_br_swlan0")) {
                    if (shared) "wlan0" else "ap_br_swlan0"
                } else current.interfaceName) }
        }, enabled = enabled, controlModifier = Modifier.testTag("carPlaySharedWifiOverride")) {
        Text("Use shared Wi-Fi / LAN instead of car hotspot")
        if (draft.sharedWifiOverride) SettingsHelp("Enter the iPhone’s numeric IP on Connection setup.")
    }
    if (!draft.sharedWifiOverride) {
        CarPlayPhoneIp(viewModel, draft, enabled)
        SettingsHelp("A previously trusted iPhone can use the car hotspot without a manual phone IP. Pair in system Bluetooth settings and accept CarPlay on the iPhone if asked. Use a trusted network.")
    }
    Text("Address family", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("auto" to "Auto", "ipv4" to "IPv4", "ipv6" to "IPv6").forEach { (family, label) ->
            FilterChip(selected = draft.networkFamily == family, enabled = enabled,
                onClick = { viewModel.updateCarPlayDraft { it.copy(networkFamily = family) } },
                label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp).testTag("carPlayFamily_$family"))
        }
    }
    SettingsHelp(if (draft.sharedWifiOverride) "Auto uses IPv4. Match both endpoints when overriding."
        else "Use IPv4 on the car hotspot. Replace saved IPv6 addresses with IPv4 or leave them blank.")
    CarPlayField("Network interface", draft.interfaceName, enabled, Modifier.testTag("carPlayNetworkInterface")) { value ->
        viewModel.updateCarPlayDraft { it.copy(interfaceName = value) }
    }
    if (draft.interfaceName.isBlank()) SettingsHelp("Enter the interface serving this network.", color = MaterialTheme.colorScheme.error)
    CarPlayField("Exact local address (optional)", draft.localAddress, enabled) { value ->
        viewModel.updateCarPlayDraft { it.copy(localAddress = value) }
    }
    if (draft.localAddress.isNotBlank() && !CarPlaySettingsPolicy.configuredEndpoint(draft.localAddress, draft)) {
        SettingsHelp("Enter a local address matching this family and interface, or leave it blank.", color = MaterialTheme.colorScheme.error)
    }
    SettingsHelp("Leave the local address blank to use the interface’s address. OAL checks IPv6 scope automatically.")
    if (!draft.sharedWifiOverride) {
        CarPlayField("Existing AP frequency (MHz)", draft.apFrequencyMhz.toString(), enabled) { value ->
            viewModel.updateCarPlayDraft { it.copy(apFrequencyMhz = value.toIntOrNull() ?: 0) }
        }
        Text("AP security", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("wpa2" to "WPA2", "wpa3" to "WPA3").forEach { (security, label) ->
                FilterChip(selected = draft.apSecurity == security, enabled = enabled,
                    onClick = { viewModel.updateCarPlayDraft { it.copy(apSecurity = security) } },
                    label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp).testTag("carPlayApSecurity_$security"))
            }
        }
        SettingsHelp("Use the car hotspot’s actual frequency and security. These overrides do not change Android Auto WPP.")
    } else SettingsHelp("Shared Wi-Fi uses the connected network’s frequency and security. Saved hotspot overrides are kept.")
}

@Composable
private fun CarPlayScopedNetworkCredentials(viewModel: SettingsViewModel, draft: CarPlaySettings, enabled: Boolean) {
    val passwordSaved by viewModel.carPlayPasswordSaved.collectAsStateWithLifecycle()
    // Never restore a saved secret, or keep a draft in a Bundle.
    var password: String? by remember { mutableStateOf(viewModel.pendingCarPlayPassword()) }
    CarPlayField("Actual Wi-Fi SSID", draft.ssid, enabled) { value -> viewModel.updateCarPlayDraft { it.copy(ssid = value) } }
    OutlinedTextField(value = password.orEmpty(), onValueChange = { password = it; viewModel.updateCarPlayPassword(it) }, enabled = enabled,
        label = { Text(if (passwordSaved) "New passphrase (unchanged keeps saved)" else "Wi-Fi passphrase") },
        supportingText = { Text("Stored encrypted and excluded from backups. Tap Save changes to store it.") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(), singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("carPlayPassphrase"))
    if (passwordSaved) TextButton(onClick = { password = ""; viewModel.updateCarPlayPassword("") }, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear saved passphrase on Save changes") }
}

@Composable
private fun bundledCarPlayIdentityAvailable(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching { context.assets.list("offline-mfi").orEmpty().toSet()
            .containsAll(listOf("identity.pk8", "certificate.p7b")) }.getOrDefault(false)
    }
}

@Composable
private fun CarPlayAuthenticationRecovery(viewModel: SettingsViewModel, enabled: Boolean) {
    val identityReady by viewModel.carPlayIdentityReady.collectAsStateWithLifecycle()
    val bundledIdentityAvailable = bundledCarPlayIdentityAvailable()
    val importing by viewModel.carPlayCredentialImportBusy.collectAsStateWithLifecycle()
    val importStatus by viewModel.carPlayCredentialImportStatus.collectAsStateWithLifecycle()
    var setupHelp by remember { mutableStateOf(false) }
    var selectedKey by remember { mutableStateOf<android.net.Uri?>(null) }
    var selectedCertificate by remember { mutableStateOf<android.net.Uri?>(null) }
    var pickerError by remember { mutableStateOf(false) }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedKey = uri // Temporary URI grant only; no raw key, filename or persisted grant.
    }
    val certificatePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedCertificate = uri
    }
    LaunchedEffect(viewModel) { viewModel.refreshCarPlaySetup() }
    Text("CarPlay authentication", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    SettingsHelp(when {
        identityReady -> "Authentication is configured on this head unit."
        bundledIdentityAvailable -> "Authentication is bundled and checked on first connect."
        else -> "If this head unit has no authentication identity, import one to connect."
    })
    OutlinedButton(onClick = { setupHelp = true }, enabled = enabled && !importing,
        modifier = Modifier.heightIn(min = 48.dp).testTag("carPlayAuthentication")) {
        Text(if (identityReady || bundledIdentityAvailable) "Replace authentication identity" else "Import authentication identity")
    }
    if (importStatus.isNotEmpty()) SettingsHelp(importStatus)
    if (setupHelp) {
        OalAlertDialog(onDismissRequest = {
            if (!importing) { setupHelp = false; selectedKey = null; selectedCertificate = null }
        }, title = { Text("Import authentication identity") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Import only while parked and disconnected. Choose a matching P-256 PKCS#8 key (identity.pk8) and one X.509 certificate (certificate.p7b, DER or PKCS#7), each at most 16 KiB. Failed import keeps the existing identity.")
                    SettingsHelp("Files need a system document provider, such as USB storage. Import replaces the pair in private, backup-excluded storage; it does not pair or trust an iPhone.")
                    OutlinedButton(enabled = !importing, onClick = {
                        pickerError = false
                        try { keyPicker.launch(arrayOf("*/*")) }
                        catch (_: android.content.ActivityNotFoundException) { pickerError = true }
                    }) { Text(if (selectedKey == null) "Choose private key" else "Private key selected") }
                    OutlinedButton(enabled = !importing, onClick = {
                        pickerError = false
                        try { certificatePicker.launch(arrayOf("*/*")) }
                        catch (_: android.content.ActivityNotFoundException) { pickerError = true }
                    }) { Text(if (selectedCertificate == null) "Choose certificate" else "Certificate selected") }
                    if (pickerError) Text("No system document picker is available on this car. A compatible file provider is required.")
                    if (importStatus.isNotEmpty()) Text(importStatus)
                }
            }, confirmButton = {
                TextButton(enabled = enabled && !importing && selectedKey != null && selectedCertificate != null,
                    onClick = {
                        viewModel.importCarPlayCredentials(requireNotNull(selectedKey), requireNotNull(selectedCertificate))
                        selectedKey = null; selectedCertificate = null
                    }) { Text(if (importing) "Importing…" else "Import selected pair") }
            }, dismissButton = {
                TextButton(enabled = !importing, onClick = {
                    setupHelp = false; selectedKey = null; selectedCertificate = null
                }) { Text("Close") }
            })
    }
}

/** Physical display width is CarPlay metadata, not Android Auto DPI or a live-stream change. */
@Composable
fun CarPlayDisplaySettingsSection(
    viewModel: SettingsViewModel,
    onNavigateToCarPlaySafeAreaEditor: () -> Unit,
) {
    val settings by viewModel.carPlaySettings.collectAsStateWithLifecycle()
    val offer by viewModel.carPlayDisplayOffer.collectAsStateWithLifecycle()
    val saving by viewModel.carPlaySettingsSaving.collectAsStateWithLifecycle()
    val loaded by viewModel.carPlaySettingsLoaded.collectAsStateWithLifecycle()
    val status by viewModel.carPlaySettingsStatus.collectAsStateWithLifecycle()
    if (!settings.enabled) return

    var sliderWidthMm by remember(settings.widthPhysicalMm) { mutableStateOf(settings.widthPhysicalMm) }
    var exactCalibrationExpanded by remember { mutableStateOf(false) }
    val calibrationError = settings.physicalWidthDraft?.let { it != settings.widthPhysicalMm.toString() } == true
    val showExactCalibration = exactCalibrationExpanded || calibrationError
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("CarPlay")
        SettingsGroup {
            Text("CarPlay safe area", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onNavigateToCarPlaySafeAreaEditor, enabled = !saving,
                modifier = Modifier.testTag("carPlaySafeAreaEditor")) { Text("Calibrate safe controls") }
            Text("Main screen. Set a control area for CarPlay; the background may extend beyond it. Use only if controls are hidden or cut off.",
                style = MaterialTheme.typography.bodyMedium)
            Text("Safe edges: T ${settings.safeTop / 100.0}% · B ${settings.safeBottom / 100.0}% · L ${settings.safeLeft / 100.0}% · R ${settings.safeRight / 100.0}%",
                style = MaterialTheme.typography.bodyMedium)
        }

        SettingsGroup {
            Text("CarPlay status bar", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("automatic" to "Automatic", "bottom" to "Bottom", "driver_side" to "Driver side").forEach { (id, label) ->
                    FilterChip(selected = settings.dockPosition == id, enabled = loaded && !saving,
                        onClick = { viewModel.updateCarPlayDraft { it.copy(dockPosition = id) } },
                        label = { Text(label) }, modifier = Modifier.testTag("carPlayDock_$id"))
                }
            }
            Text("Applies on the next CarPlay connection; does not change icon or text size.",
                style = MaterialTheme.typography.bodyMedium)
        }

        Text("CarPlay UI scale", style = MaterialTheme.typography.titleMedium)
        Text("Last frozen offer", style = MaterialTheme.typography.labelLarge)
        val lastOffer = offer
        Text(if (lastOffer == null) "Connect to see applied size" else {
            val phase = if (lastOffer.phase == com.openautolink.app.carplay.CarPlayDisplayOfferStore.Phase.ENDED) "Ended" else "Offered locally"
            val basis = when (lastOffer.reason) {
                com.openautolink.carplaylab.media.CarPlayScaleReceipt.Reason.MANUAL -> "Manual"
                com.openautolink.carplaylab.media.CarPlayScaleReceipt.Reason.HARDWARE_ESTIMATE -> "Auto · hardware estimate"
                else -> "Auto · calibration needed"
            }
            "$phase · $basis · reference ${lastOffer.referenceWidthMm} → offered ${lastOffer.effectiveWidthMm}×${lastOffer.effectiveHeightMm} mm"
        }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("carPlayLastOffer"))
        Text("Next session · ${if (settings.autoScale) "Auto" else "Manual"} · reference ${settings.widthPhysicalMm} mm (draft)",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("carPlayPendingScale"))
        SettingsHelp("Offers describe the local runtime, not confirmed phone-visible size. Hardware estimate is not a measured panel. When Auto metrics are unavailable or untrusted, Auto uses reference calibration and viewport fit, not a real-panel measurement. Draft changes do not change the last frozen offer.")
        SettingsGroup {
            SettingsToggleRow(label = "Auto sizing",
                checked = settings.autoScale,
                onCheckedChange = { automatic ->
                        viewModel.updateCarPlayDraft { it.copy(autoScale = automatic) }
                    },
                enabled = !saving && loaded,
                controlModifier = Modifier.testTag("carPlayAutoScale"),
            ) {
                Text("Auto sizing")
            }
            Text("Auto uses the next session's viewport. Turn off for manual UI size.", style = MaterialTheme.typography.bodyMedium)
        }

        SettingsGroup {
            Text("Manual UI size", style = MaterialTheme.typography.titleMedium)
            // Follow AA DPI's local drag + finished draft update; larger UI is to the right.
            Slider(
                value = (500 - sliderWidthMm).toFloat(),
                onValueChange = { sliderWidthMm = 500 - it.toInt() },
                onValueChangeFinished = {
                    viewModel.updateCarPlayDraft { it.copy(widthPhysicalMm = sliderWidthMm).copy(physicalWidthDraft = null) }
                },
                valueRange = 100f..400f,
                steps = 0,
                enabled = !saving && !settings.autoScale && loaded,
                modifier = Modifier.fillMaxWidth().testTag("carPlayUiScale"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Smaller UI", style = MaterialTheme.typography.bodyMedium)
                Text("Larger UI", style = MaterialTheme.typography.bodyMedium)
            }
            Text("Larger UI shows less content; smaller UI shows more.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { exactCalibrationExpanded = !showExactCalibration }, enabled = !calibrationError) {
                Text(if (showExactCalibration) "Hide exact calibration" else "Show exact calibration")
            }
            // Invalid text must stay visible while it blocks the existing global Save.
            if (showExactCalibration) {
                OutlinedTextField(
                    value = settings.physicalWidthDraft ?: settings.widthPhysicalMm.toString(),
                    onValueChange = { value -> viewModel.updateCarPlayDraft { current ->
                        val width = value.toIntOrNull()?.takeIf {
                            it in CarPlayDisplayPreferences.PHYSICAL_WIDTHS_MM && it.toString() == value
                        }
                        current.copy(widthPhysicalMm = width ?: current.widthPhysicalMm, physicalWidthDraft = value)
                    } },
                    enabled = !saving && !settings.autoScale && loaded,
                    label = { Text("UI calibration (mm)") },
                    supportingText = { Text(if (calibrationError) "Enter a whole number from 100 to 400."
                        else "100–400 · next connection") },
                    isError = calibrationError,
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("carPlayPhysicalWidth"),
                )
                Text("Calibration: physical width $sliderWidthMm mm. Smaller physical width makes the UI larger. Auto estimates width from the viewport; this is CarPlay metadata, not Android Auto DPI.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }

        Text("Save changes, then reconnect your phone.", style = MaterialTheme.typography.bodyMedium)
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        Text("Android Auto settings below apply only to Android phones.", style = MaterialTheme.typography.bodyMedium)
    }
}

/** Next-session video requests only; connection setup and encrypted passphrase stay untouched. */
@Composable
fun CarPlayVideoSettingsSection(viewModel: SettingsViewModel) {
    val settings by viewModel.carPlaySettings.collectAsStateWithLifecycle()
    val saving by viewModel.carPlaySettingsSaving.collectAsStateWithLifecycle()
    val status by viewModel.carPlaySettingsStatus.collectAsStateWithLifecycle()
    if (!settings.enabled) return

    val draft = settings
    var resolutionMenu by remember { mutableStateOf(false) }
    var fpsMenu by remember { mutableStateOf(false) }
    val probe = remember { CarPlayDisplayPolicy.androidProbe() }
    val availableDisplays = remember(settings.widthPhysicalMm, probe) {
        CarPlayDisplayPolicy.availableDisplays(
            CarPlayDisplayPreferences(widthPhysicalMm = settings.widthPhysicalMm), probe)
    }
    val videoError = draft.videoError()
    val request = if (videoError == null) runCatching { draft.displayRequest() }.getOrNull() else null
    val supportedProfile = remember(request, probe) {
        request != null && CarPlayDisplayPolicy.isQualified(request, probe)
    }
    val resolution = CarPlayResolution.entries.firstOrNull { it.id == draft.resolution }
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("CarPlay")
        Text("Resolution / detail", style = MaterialTheme.typography.titleMedium)
        SettingsGroup {
            SettingsToggleRow(label = "Fit to window (standard detail tiers)",
                checked = draft.windowDetail,
                onCheckedChange = { fit -> viewModel.updateCarPlayDraft { it.copy(fitToWindow = fit) } },
                enabled = !saving && !draft.autoResolution &&
                    draft.resolution in setOf("720p", "1080p", "1440p", "4k"),
                controlModifier = Modifier.testTag("carPlayFitToWindow"),
            ) {
                Text("Fit to window (standard detail tiers)")
            }
            SettingsHelp("With Fit to window, 720p/1080p/1440p/4K select encoded detail at the measured available window aspect in either display mode. Off preserves exact preset geometry and aspect-fits it. Custom and geometry-named presets always remain exact; saved values are never changed by this switch.")
        }

        SettingsGroup {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "Automatic", false to "Manual").forEach { (automatic, label) ->
                    OutlinedButton(enabled = !saving, onClick = {
                        viewModel.updateCarPlayDraft { it.copy(autoResolution = automatic) }
                    }, modifier = Modifier.testTag("carPlayResolutionPolicy_$automatic")) {
                        Text(if (draft.autoResolution == automatic) "$label ✓" else label)
                    }
                }
            }
            SettingsHelp("Automatic selects one exact decoder-qualified 1440p-class geometry at the measured display aspect, with bounded lower-detail and safe 720p30 fallback. It does not ask iPhone to choose a resolution or add another screen. Manual values are retained.")
        }

        Column {
            OutlinedButton(onClick = { resolutionMenu = true }, enabled = !saving && !draft.autoResolution,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("carPlayResolutionMenu")) {
                Text(if (draft.windowDetail) "${resolution?.id} detail · window aspect"
                    else resolution?.label ?: "Choose resolution")
            }
            DropdownMenu(expanded = resolutionMenu, onDismissRequest = { resolutionMenu = false }) {
                CarPlayResolution.PRESETS.filter { resolution ->
                    (draft.fitToWindow && resolution.id in setOf("720p", "1080p", "1440p", "4k")) ||
                    availableDisplays.any { profile -> profile.resolution == resolution }
                }.forEach { resolution ->
                    DropdownMenuItem(text = { Text(if (draft.fitToWindow && resolution.id in setOf("720p", "1080p", "1440p", "4k"))
                        "${resolution.id} detail · window aspect" else resolution.label) }, enabled = !saving,
                        modifier = Modifier.testTag("carPlayResolution_${resolution.id}"), onClick = {
                            viewModel.updateCarPlayDraft { current ->
                                CarPlaySettingsUiPolicy.selectResolution(current, resolution.id, availableDisplays)
                            }
                            resolutionMenu = false
                            fpsMenu = false
                        })
                }
                DropdownMenuItem(text = { Text("Custom") }, enabled = !saving, onClick = {
                    viewModel.updateCarPlayDraft { it.copy(resolution = "custom") }
                    resolutionMenu = false; fpsMenu = false
                }, modifier = Modifier.testTag("carPlayResolution_custom"))
            }
        }
        if (!draft.autoResolution && draft.resolution == "custom") {
            OutlinedTextField(value = draft.widthDraft ?: draft.widthPixels.toString(),
                onValueChange = { value -> viewModel.updateCarPlayDraft {
                    it.copy(widthPixels = value.toIntOrNull() ?: 0, widthDraft = value)
                } }, enabled = !saving, label = { Text("Width (pixels)") },
                isError = videoError != null, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("carPlayCustomWidth"))
            OutlinedTextField(value = draft.heightDraft ?: draft.heightPixels.toString(),
                onValueChange = { value -> viewModel.updateCarPlayDraft {
                    it.copy(heightPixels = value.toIntOrNull() ?: 0, heightDraft = value)
                } }, enabled = !saving, label = { Text("Height (pixels)") },
                isError = videoError != null, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("carPlayCustomHeight"))
            Text("Positive even dimensions; the exact size and rate must qualify on this decoder.",
                style = MaterialTheme.typography.bodyMedium)
        }
        SettingsGroup {
            Text("Maximum FPS", style = MaterialTheme.typography.titleMedium)
            Column {
                OutlinedButton(onClick = { fpsMenu = true }, enabled = !saving && request != null,
                    modifier = Modifier.testTag("carPlayFps")) { Text("Common / saved rates") }
                DropdownMenu(expanded = fpsMenu, onDismissRequest = { fpsMenu = false }) {
                    CarPlayDisplayPreferences.QUICK_FRAME_RATES.filter { fps ->
                        request != null && (draft.usesWindowGeometry || CarPlayDisplayPolicy.isQualified(request.copy(fps = fps), probe))
                    }.forEach { fps ->
                        DropdownMenuItem(text = { Text("$fps maximum FPS") }, onClick = {
                            viewModel.updateCarPlayDraft { it.copy(fps = fps, fpsDraft = null) }; fpsMenu = false
                        })
                    }
                }
            }
            OutlinedTextField(value = draft.fpsDraft ?: draft.fps.toString(),
                onValueChange = { value -> viewModel.updateCarPlayDraft {
                    it.copy(fps = value.toIntOrNull() ?: 0, fpsDraft = value)
                } }, enabled = !saving, label = { Text("Custom maximum FPS (1–60)") },
                isError = videoError != null, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("carPlayCustomFps"))
            SettingsHelp("Maximum FPS is a cap, not a constant achieved rate. 30 and 60 are common choices; 1–60 is the current product range, not a protocol limit. Local decoder support does not verify iPhone acceptance.")
        }

        SettingsGroup {
            Text("Codec", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("h264" to "H.264", "hevc" to "Automatic (H.264 + qualified HEVC)").forEach { (id, label) ->
                    OutlinedButton(enabled = !saving, onClick = {
                        viewModel.updateCarPlayDraft { it.copy(videoCodec = id) }
                    }, modifier = Modifier.testTag("carPlayCodec_$id")) {
                        Text(if (draft.videoCodec == id) "$label ✓" else label)
                    }
                }
            }
            SettingsHelp("Automatic prefers qualified HEVC on the main and driver displays and retains H.264 fallback. Saved H.264 choices are preserved. If connection fails, select H.264, save changes, then reconnect your phone.")
        }

        if (videoError != null) Text(videoError, color = MaterialTheme.colorScheme.error)
        else if (!draft.usesWindowGeometry && !supportedProfile) Text("This exact size and maximum FPS are not supported by the local decoder.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        Text("Save changes, then reconnect your phone.", style = MaterialTheme.typography.bodyMedium)
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        Text("Android Auto settings below apply only to Android phones.", style = MaterialTheme.typography.bodyMedium)
    }
}
@Composable
private fun CarPlayField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(value = value, onValueChange = onValueChange, enabled = enabled,
        label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth().then(modifier))
}
