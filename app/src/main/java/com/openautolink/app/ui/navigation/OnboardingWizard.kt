package com.openautolink.app.ui.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.openautolink.app.R
import com.openautolink.app.ui.components.OverlaySafeArea
import com.openautolink.app.ui.components.LocalOverlaySafeAreaOrigin
import com.openautolink.app.ui.components.OverlayButtonGeometry
import com.openautolink.app.ui.components.OverlayButtonPoint
import com.openautolink.app.ui.components.DraggableOverlayButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.ui.settings.SettingsViewModel

enum class OnboardingPhoneMode { ANDROID_AUTO, CARPLAY, BOTH }
enum class OnboardingTransport { WIRELESS_AND_USB, USB_ONLY }
enum class OnboardingStep { PHONE_MODE, TRANSPORT, CONNECTION_INFO, DRIVER_DISPLAY, SCREEN_MODE, LOGO_PLACEMENT }

data class OnboardingPolicy(
    val step: OnboardingStep = OnboardingStep.PHONE_MODE,
    val phoneMode: OnboardingPhoneMode = OnboardingPhoneMode.ANDROID_AUTO,
    val transport: OnboardingTransport = OnboardingTransport.WIRELESS_AND_USB,
    val aaWireless: Boolean = true,
    val carPlayWireless: Boolean = false,
    val displayMode: String = "system_ui_visible",
    val logoMoved: Boolean = false,
) {
    val aaEnabled get() = phoneMode == OnboardingPhoneMode.ANDROID_AUTO || phoneMode == OnboardingPhoneMode.BOTH
    val carPlayEnabled get() = phoneMode == OnboardingPhoneMode.CARPLAY || phoneMode == OnboardingPhoneMode.BOTH
    val needsAndroidAutoHotspot get() = aaEnabled && transport == OnboardingTransport.WIRELESS_AND_USB && aaWireless
    val needsCarPlayHotspotBluetoothMac get() = carPlayEnabled && transport == OnboardingTransport.WIRELESS_AND_USB && carPlayWireless
    val doneClaimsConnectionVerified get() = false
    fun requiredFieldLabels(): Set<String> = buildSet {
        if (needsAndroidAutoHotspot) addAll(setOf("AA hotspot SSID", "AA hotspot password", "AA AP BSSID"))
        if (needsCarPlayHotspotBluetoothMac) addAll(setOf("CarPlay paired phone", "Head-unit Bluetooth MAC"))
    }
    companion object { fun initial() = OnboardingPolicy() }
}

object OnboardingInstallPolicy {
    fun shouldShow(explicitFreshInstallAdmission: Boolean, wizardCompletedKey: Boolean): Boolean =
        explicitFreshInstallAdmission && !wizardCompletedKey
}

@Composable
fun OnboardingWizard(
    viewModel: SettingsViewModel,
    onDone: () -> Unit,
    onOpenDirectionsEditor: () -> Unit,
    onOpenMainControlEditor: () -> Unit,
) {
    var policy by remember { mutableStateOf(OnboardingPolicy.initial()) }
    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
    val steps = OnboardingStep.entries
    val view = LocalView.current
    val activity = LocalContext.current as? androidx.activity.ComponentActivity
    androidx.compose.runtime.SideEffect {
        activity?.window?.let { window ->
            val controller = WindowCompat.getInsetsController(window, view)
            if (policy.displayMode == "system_ui_visible") controller.show(WindowInsetsCompat.Type.systemBars())
            else {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    fun updateDisplayMode(mode: String) {
        policy = policy.copy(displayMode = mode)
        viewModel.updateDisplayMode(mode)
    }

    fun advance() { if (stepIndex == steps.lastIndex) onDone() else stepIndex++ }
    fun back() { if (stepIndex > 0) stepIndex-- }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)) {
            LinearProgressIndicator(progress = { (stepIndex + 1) / steps.size.toFloat() }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("oobePage")) {
                when (steps[stepIndex]) {
                    OnboardingStep.PHONE_MODE -> {
                        Text("How will you connect a phone?", style = MaterialTheme.typography.headlineSmall)
                        Text("Choose once now. You can change this later in Settings.", style = MaterialTheme.typography.bodyMedium)
                        listOf(OnboardingPhoneMode.ANDROID_AUTO to "Android Auto", OnboardingPhoneMode.CARPLAY to "CarPlay", OnboardingPhoneMode.BOTH to "Both").forEach { (mode, label) ->
                            ChoiceRow(label, policy.phoneMode == mode, "oobePhoneMode_${mode.name}") { policy = policy.copy(phoneMode = mode) }
                        }
                    }
                    OnboardingStep.TRANSPORT -> {
                        Text("How should the phone connect?", style = MaterialTheme.typography.headlineSmall)
                                    val values = listOf(OnboardingTransport.WIRELESS_AND_USB to "Wireless & USB", OnboardingTransport.USB_ONLY to "USB-only")
                                    values.forEach { (value, label) -> ChoiceRow(label, policy.transport == value, "oobeTransport_${value.name}") {
                                        policy = policy.copy(transport = value)
                                        viewModel.updateWiredOnly(value == OnboardingTransport.USB_ONLY)
                                    } }
                        Text(if (policy.transport == OnboardingTransport.USB_ONLY) "Only USB fields are needed. Wireless setup is unchanged until you enable it later." else "Show only the fields required by the selected phone type.", style = MaterialTheme.typography.bodyMedium)
                    }
                    OnboardingStep.CONNECTION_INFO -> {
                        Text("Connection setup", style = MaterialTheme.typography.headlineSmall)
                        if (policy.transport == OnboardingTransport.USB_ONLY) {
                            Text("Nothing else is required here. Plug in the selected phone and approve its USB prompt.", modifier = Modifier.testTag("oobeUsbOnlyInfo"))
                        } else {
                            val ui by viewModel.settingsState.collectAsState()
                            val cp by viewModel.carPlaySettings.collectAsState()
                        val wirelessAvailable = policy.transport == OnboardingTransport.WIRELESS_AND_USB
                        if (wirelessAvailable && policy.aaEnabled) {
                                var aaWireless by rememberSaveable { mutableStateOf(policy.aaWireless) }
                                ChoiceRow("Android Auto wireless", aaWireless, "oobeAaWireless") {
                                    aaWireless = !aaWireless
                                    policy = policy.copy(aaWireless = aaWireless)
                                    viewModel.updateDirectTransport(if (aaWireless) AppPreferences.DIRECT_TRANSPORT_WPP else AppPreferences.DIRECT_TRANSPORT_USB)
                                }
                                if (aaWireless) {
                                    OutlinedTextField(ui.hotspotSsid, viewModel::updateHotspotSsid, label = { Text("Car hotspot SSID") }, modifier = Modifier.fillMaxWidth().testTag("oobeAaSsid"))
                                    OutlinedTextField(ui.hotspotPassword, viewModel::updateHotspotPassword, label = { Text("Car hotspot password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().testTag("oobeAaPassword"))
                                    OutlinedTextField(ui.wppBssid, viewModel::updateWppBssid, label = { Text("Access point BSSID") }, modifier = Modifier.fillMaxWidth().testTag("oobeAaBssid"))
                                }
                            }
                        if (wirelessAvailable && policy.carPlayEnabled) {
                var cpWireless by rememberSaveable { mutableStateOf(policy.carPlayWireless) }
                ChoiceRow("CarPlay wireless", cpWireless, "oobeCarPlayWireless") {
                                    cpWireless = !cpWireless
                                    policy = policy.copy(carPlayWireless = cpWireless)
                                    viewModel.updateCarPlayDraft { it.copy(
                                        connectionMode = if (cpWireless) "wireless" else "usb",
                                    ) }
                                }
                                if (cpWireless) {
                                    LaunchedEffect(cpWireless) { if (cpWireless) viewModel.refreshCarPlaySetup() }
                                    val phones by viewModel.carPlayPhones.collectAsState()
                                    val configuredPhone by remember(cp.phoneAddress) { mutableStateOf(cp.phoneAddress.isNotBlank()) }
                    if (phones.isEmpty() && !configuredPhone) Text("Pair the phone to this head unit in Bluetooth settings, then return here.")
                    phones.forEach { phone -> ChoiceRow(phone.name.ifBlank { phone.address }, cp.phoneAddress == phone.address, "oobeCpPhone_${phone.address}") {
                                        viewModel.updateCarPlayDraft { it.copy(phoneAddress = phone.address) }
                                    } }
                                    OutlinedTextField(cp.receiverAddress, { value -> viewModel.updateCarPlayDraft { it.copy(receiverAddress = value) } }, label = { Text("Head-unit Bluetooth MAC") }, modifier = Modifier.fillMaxWidth().testTag("oobeCpBtMac"))
                                }
                            }
                        }
                    }
                    OnboardingStep.DRIVER_DISPLAY -> {
                        val cluster by viewModel.clusterSelection.collectAsState()
                        Text("Driver display", style = MaterialTheme.typography.headlineSmall)
                        ChoiceRow("Cluster / directions video", cluster.mode == com.openautolink.app.cluster.ClusterDisplayMode.MAP_VIDEO, "oobeClusterVideo") { viewModel.chooseClusterDisplay(com.openautolink.app.cluster.ClusterDisplayMode.MAP_VIDEO) }
                        ChoiceRow("Native icons", cluster.mode == com.openautolink.app.cluster.ClusterDisplayMode.NATIVE_ICONS, "oobeClusterIcons") { viewModel.chooseClusterDisplay(com.openautolink.app.cluster.ClusterDisplayMode.NATIVE_ICONS) }
                        OutlinedButton(onClick = onOpenDirectionsEditor, modifier = Modifier.heightIn(min = 48.dp).testTag("oobeDirectionsEditor")) { Text("Directions area") }
                        Text("Video and native guidance are exclusive. The Directions area editor is optional.", style = MaterialTheme.typography.bodyMedium)
                    }
                    OnboardingStep.SCREEN_MODE -> {
                        Text("Screen mode", style = MaterialTheme.typography.headlineSmall)
                        ChoiceRow("Keep system UI visible", policy.displayMode == "system_ui_visible", "oobeSystemUiVisible") { updateDisplayMode("system_ui_visible") }
                        ChoiceRow("Fullscreen", policy.displayMode == "fullscreen_immersive", "oobeFullscreen") { updateDisplayMode("fullscreen_immersive") }
                        Text("Fullscreen works well for Android Auto; CarPlay may fit less well. Android Auto users can use the main control-area editor. In Fullscreen, swipe down from the top of the screen to show the GM bar again.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("fullscreenExitGuidance"))
                        OutlinedButton(onClick = onOpenMainControlEditor, modifier = Modifier.heightIn(min = 48.dp).testTag("oobeMainControlEditor")) { Text("Edit main control area") }
                    }
                    OnboardingStep.LOGO_PLACEMENT -> {
                        Text("Place the OAL logo", style = MaterialTheme.typography.headlineSmall)
                        Text("Drag the OAL logo to a comfortable spot on this screen. The drag saves its position.", style = MaterialTheme.typography.bodyMedium)
                        OnboardingLogoCanvas(onDragCompleted = {
                            policy = policy.copy(logoMoved = true)
                        })
                        Text("The logo is an OAL menu button. Dragging it here places the real control.", style = MaterialTheme.typography.bodySmall)
                        if (!policy.logoMoved) Text("Move the logo before finishing setup.", color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("oobeLogoRequired"))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (stepIndex > 0) OutlinedButton(onClick = ::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }
                Button(onClick = {
                    if (steps[stepIndex] == OnboardingStep.LOGO_PLACEMENT && !policy.logoMoved) return@Button
                    advance()
                }, modifier = Modifier.heightIn(min = 48.dp).testTag("oobeNext")) { Text(if (stepIndex == steps.lastIndex) "Done" else "Next") }
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun OnboardingLogoCanvas(onDragCompleted: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val prefs = remember(context) { context.getSharedPreferences("overlay_positions", android.content.Context.MODE_PRIVATE) }
    val geometry = androidx.compose.ui.platform.LocalConfiguration.current
    var moved by rememberSaveable { mutableStateOf(false) }
    OverlaySafeArea(Modifier.fillMaxWidth().heightIn(min = 180.dp).testTag("oobeLogoCanvas")) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = with(density) { maxWidth.toPx() }
            val height = with(density) { maxHeight.toPx() }
            val size = with(density) { 56.dp.toPx() }
            val bounds = OverlayButtonGeometry(width, height, (width - size).coerceAtLeast(0f) / 2f,
                (height - size).coerceAtLeast(0f) / 2f, size, size,
                view.resources.displayMetrics.density,
                LocalOverlaySafeAreaOrigin.current.x, LocalOverlaySafeAreaOrigin.current.y)
            DraggableOverlayButton(
                painter = painterResource(R.drawable.ic_oal_glyph), contentDescription = "OAL menu button",
                onClick = {}, positionKey = "overlay_menu", geometry = bounds,
                modifier = Modifier.testTag("oobeDraggableLogo"),
                onDragCompleted = { if (!moved) { moved = true; onDragCompleted() } },
                decoration = { topLeft ->
                    if (moved) Canvas(Modifier.fillMaxSize()) {
                        val center = Offset(topLeft.x + size / 2f, topLeft.y + size / 2f)
                        drawCircle(Color(0x6650D890), radius = size * .72f, center = center)
                    }
                },
            )
        }
    }
}
