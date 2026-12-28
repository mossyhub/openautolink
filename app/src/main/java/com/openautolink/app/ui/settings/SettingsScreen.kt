package com.openautolink.app.ui.settings

import com.openautolink.app.ui.components.OalAlertDialog

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DisplaySettings
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.VideoSettings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.IconButton
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

import com.openautolink.app.session.SessionState
import com.openautolink.app.cluster.ClusterProjectionProtocol
import kotlin.math.roundToInt
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.data.PhoneProjectionMode
import com.openautolink.app.transport.aasdk.GalProtocolPolicy
import com.openautolink.app.ui.components.LocalEchoTextField
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.openautolink.app.ui.theme.OalUiScale
import com.openautolink.app.ui.theme.ConnectionVisuals

// Match the BSSID format required by AaWirelessBtControl.startFromPreferences.
private val BSSID_PATTERN = Regex("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$")

internal enum class SettingsTab(
    val title: String,
    val icon: ImageVector,
) {
    CONNECTION("Connection", Icons.Default.Router),
    DISPLAY("Display", Icons.Default.DisplaySettings),
    INSTRUMENT_CLUSTER("Secondary displays", Icons.Default.DisplaySettings),
    VIDEO("Video", Icons.Default.VideoSettings),
    AUDIO("Audio", Icons.Default.Mic),
    INPUT("Input", Icons.Default.Keyboard),
    EV("EV & routing", Icons.Default.BatteryChargingFull),
    DIAGNOSTICS("Diagnostics", Icons.Default.BugReport),
}

private data class DisplayModeOption(
    val key: String,
    val label: String,
    val description: String,
)

/** An editor-open snapshot, not a last-session preference or a live geometry owner. */
private data class SecondaryDirectionsEditorEntry(
    val display: com.openautolink.app.secondary.SecondaryDisplayDescriptor,
    val context: DirectionsPreviewContext,
)

private val displayModes = listOf(
    DisplayModeOption(
        "system_ui_visible",
        "System UI visible",
        "Video stays inside the app area, clear of system bars. Recommended."
    ),
    DisplayModeOption(
        "fullscreen_immersive",
        "Fullscreen",
        "Requests hidden system bars. The vehicle decides the available app area."
    ),
)

@Composable
fun SettingsScreen(
    clusterBindings: ClusterSettingsBindings?,
    viewModel: SettingsViewModel = viewModel(),
    sessionState: SessionState = SessionState.IDLE,
    onSaveAndConnect: () -> Unit = {},
    onBack: () -> Unit = {},
    onNavigateToDiagnostics: () -> Unit = {},
    onNavigateToCarPlaySafeAreaEditor: () -> Unit = {},
    activeProtocolStatus: String? = null,
    audioBindings: AudioSettingsBindings? = null,
    clusterInitializationError: String? = null,
    secondarySource: SecondaryDisplaysSource? = null,
    initialSecondaryDisplays: Boolean = false,
    initialControlAreaEditor: Boolean = false,
    activeDirectionsProtocol: ClusterProjectionProtocol? = null,
    directionsPreviewIdle: Boolean = false,
) {
    OalUiScale {
        SettingsScreenContent(viewModel, sessionState, onSaveAndConnect, onBack,
            onNavigateToDiagnostics,
            onNavigateToCarPlaySafeAreaEditor, activeProtocolStatus, audioBindings, clusterBindings,
            clusterInitializationError, secondarySource, initialSecondaryDisplays,
            initialControlAreaEditor,
            activeDirectionsProtocol, directionsPreviewIdle)
    }
}

@Composable
private fun SettingsScreenContent(
    viewModel: SettingsViewModel,
    sessionState: SessionState,
    onSaveAndConnect: () -> Unit,
    onBack: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToCarPlaySafeAreaEditor: () -> Unit,
    activeProtocolStatus: String?,
    audioBindings: AudioSettingsBindings?,
    clusterBindings: ClusterSettingsBindings?,
    clusterInitializationError: String?,
    secondarySource: SecondaryDisplaysSource?,
    initialSecondaryDisplays: Boolean,
    initialControlAreaEditor: Boolean,
    activeDirectionsProtocol: ClusterProjectionProtocol?,
    directionsPreviewIdle: Boolean,
) {
    val uiState by viewModel.settingsState.collectAsStateWithLifecycle()
    val carPlaySaving by viewModel.carPlaySettingsSaving.collectAsStateWithLifecycle()
    val clusterLoaded by viewModel.clusterLoaded.collectAsStateWithLifecycle()
    val clusterSelection by viewModel.clusterSelection.collectAsStateWithLifecycle()
    val secondaryPreferences = if (secondarySource != null) viewModel.secondaryPreferences.collectAsStateWithLifecycle().value else null
    val carPlayLoaded by viewModel.carPlaySettingsLoaded.collectAsStateWithLifecycle()
    val carPlayDraft by viewModel.carPlaySettings.collectAsStateWithLifecycle()
    val applyError by viewModel.carPlayApplyError.collectAsStateWithLifecycle()
    val audioError by viewModel.audioSaveError.collectAsStateWithLifecycle()
    var selectedTab by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(if (initialControlAreaEditor) SettingsTab.DISPLAY else if (initialSecondaryDisplays) SettingsTab.INSTRUMENT_CLUSTER else SettingsTab.CONNECTION)
    }
    var connectionAdvanced by rememberSaveable { mutableStateOf(false) }
    var secondaryTargetId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var showControlAreaEditor by remember { mutableStateOf(initialControlAreaEditor) }
    if (showControlAreaEditor) {
        AndroidAutoControlAreaEditor(viewModel) { showControlAreaEditor = false }
        return
    }
    var secondaryEditor by remember { mutableStateOf<SecondaryDirectionsEditorEntry?>(null) }
    var driveCardEditor by remember { mutableStateOf<com.openautolink.app.secondary.SecondaryDisplayDescriptor?>(null) }
    val secondaryInventory = secondarySource?.inventory?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(secondaryInventory) { viewModel.observeSecondaryPresentationInventory(secondaryInventory) }
    LaunchedEffect(selectedTab, secondarySource) {
        if (selectedTab == SettingsTab.INSTRUMENT_CLUSTER && secondarySource == null)
            viewModel.observeSecondaryPresentationTarget(null)
    }
    val directGridIdle by androidx.compose.runtime.rememberUpdatedState(directionsPreviewIdle)
    driveCardEditor?.let { target ->
        DriveCardEditor(target, secondaryInventory?.displays?.singleOrNull { it.id == target.id },
            secondaryPreferences?.outputs?.get(target.id)?.driveCardLayout, !carPlaySaving,
            { layout -> viewModel.updateSecondaryOutput(target.id) { it.copy(driveCardLayout = layout) } },
            { driveCardEditor = null })
        return
    }
    secondaryEditor?.let { entry ->
        val target = entry.display
        SecondaryOutputLayoutEditor(target, secondaryInventory?.displays?.singleOrNull { it.id == target.id },
            secondaryPreferences?.outputs?.get(target.id)?.layout, !carPlaySaving,
            { layout -> viewModel.updateSecondaryOutput(target.id) { it.copy(layout = layout) } },
            { secondaryEditor = null }, projectionIdle = { directGridIdle }, safeOnly = true,
            previewContext = entry.context)
        return
    }
    val onConnectionTab = selectedTab == SettingsTab.CONNECTION
    val onSettingsBack = { if (connectionAdvanced && onConnectionTab) connectionAdvanced = false else onBack() }
    BackHandler(enabled = connectionAdvanced && onConnectionTab, onBack = onSettingsBack)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .testTag("settingsScreen"),
        ) {
            SettingsTabRail(
                selectedTab = selectedTab,
                onSelectTab = {
                    if (it != selectedTab) connectionAdvanced = false
                    selectedTab = it
                },
                onBack = onSettingsBack,
                backEnabled = !carPlaySaving,
            )

            // Content pane — fills remaining width
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(1f, fill = false)
                    .widthIn(max = if (onConnectionTab) 1040.dp else 784.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                // Status and transaction guidance stay outside the scrolling tab content.
                ConnectionStatusBar(
                    sessionState = sessionState,
                    activeProtocolStatus = activeProtocolStatus,
                    onSaveAndConnect = onSaveAndConnect,
                    saving = carPlaySaving,
                    ready = carPlayLoaded && (clusterBindings == null || clusterLoaded),
                    useConnectionColors = onConnectionTab,
                )
                SettingsUtilityLinks()
                if (selectedTab == SettingsTab.AUDIO && audioError.isNotEmpty()) {
                    Text(audioError, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("audioSaveError"))
                }
                if (applyError.isNotEmpty()) {
                    Text(applyError, color = if (onConnectionTab) ConnectionVisuals.Attention else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("settingsApplyError"))
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Tab content
                Box(modifier = Modifier.weight(1f)) {
                    when (selectedTab) {
                        SettingsTab.CONNECTION -> ConnectionTab(
                            viewModel, uiState, carPlayDraft, carPlayLoaded, carPlaySaving,
                            advanced = connectionAdvanced,
                            onOpenAdvanced = { connectionAdvanced = true },
                            onCloseAdvanced = { connectionAdvanced = false },
                        )
                        SettingsTab.DISPLAY -> DisplayTab(
                            viewModel, uiState,
                            { showControlAreaEditor = true },
                            !carPlaySaving && carPlayLoaded,
                            onNavigateToCarPlaySafeAreaEditor,
                        )
                        SettingsTab.INSTRUMENT_CLUSTER -> {
                            val legacy: @Composable () -> Unit = {
                                if (clusterBindings == null) {
                                    Text(clusterInitializationError?.let { "Cluster settings unavailable: $it" }
                                        ?: "Cluster settings unavailable — loading…",
                                        modifier = Modifier.testTag("clusterSettingsUnavailable"))
                                } else InstrumentClusterSettings(
                                    clusterSelection, uiState.distanceUnits, clusterBindings, clusterLoaded && !carPlaySaving,
                                    viewModel::setClusterEnabled, viewModel::chooseClusterDisplay,
                                    viewModel::updateClusterSelection, viewModel::updateDistanceUnits,
                                    {}, embedded = secondarySource != null,
                                )
                            }
                            if (secondarySource != null) SecondaryDisplaysSettings(
                                secondarySource, secondaryPreferences, !carPlaySaving,
                                viewModel::updateSecondaryOutput, { display ->
                                    // Freeze only on entry; disconnect/status/draft observations do
                                    // not reset an in-progress rectangle or write coordinates.
                                    if (activeDirectionsProtocol != null || carPlayLoaded) {
                                        secondaryEditor = SecondaryDirectionsEditorEntry(display,
                                            DirectionsPreviewContext(activeDirectionsProtocol ?: if (carPlayDraft.enabled)
                                                ClusterProjectionProtocol.CARPLAY else ClusterProjectionProtocol.ANDROID_AUTO,
                                                currentConnection = activeDirectionsProtocol != null))
                                    }
                                },
                                selection = clusterSelection,
                                onVideoChange = { viewModel.chooseClusterDisplay(if (it)
                                    com.openautolink.app.cluster.ClusterDisplayMode.MAP_VIDEO else
                                    com.openautolink.app.cluster.ClusterDisplayMode.NATIVE_ICONS) },
                                onTargetSelected = { target ->
                                    if (target != null) secondaryTargetId = target.id.value
                                    viewModel.observeSecondaryPresentationTarget(target)
                                },
                                initialTargetId = secondaryTargetId,
                                onAdjustDriveCard = { driveCardEditor = it },
                            ) else {
                                Column(if (clusterBindings == null) Modifier.verticalScroll(rememberScrollState()) else Modifier) {
                                    if (clusterBindings == null) SecondaryGmSetupHelp()
                                    Text("Secondary display inventory unavailable", modifier = Modifier.testTag("secondaryInventoryUnavailable"))
                                    legacy()
                                }
                            }
                        }
                        SettingsTab.VIDEO -> VideoTab(viewModel, uiState)
                        SettingsTab.AUDIO -> AudioTab(viewModel, uiState, audioBindings)
                        SettingsTab.INPUT -> InputTab(viewModel, uiState)
                        SettingsTab.EV -> EvEnergyModelTab(carPlaySettingsViewModel = viewModel)
                        SettingsTab.DIAGNOSTICS -> DiagnosticsSettingsTab(
                            viewModel, uiState, onNavigateToDiagnostics
                        )
                    }
                }
            }
        }
    }
}

/** Independent scrolling keeps every tab reachable without moving the back button. */
@Composable
internal fun SettingsTabRail(
    selectedTab: SettingsTab,
    onSelectTab: (SettingsTab) -> Unit,
    onBack: () -> Unit,
    backEnabled: Boolean = true,
) {
    Column(Modifier.fillMaxHeight().width(112.dp)) {
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 12.dp), contentAlignment = Alignment.Center) {
            FilledTonalIconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.size(56.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(24.dp))
            }
        }
        NavigationRail(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("settingsTabRail"),
            containerColor = MaterialTheme.colorScheme.background,
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {
            SettingsTab.entries.forEach { tab ->
                NavigationRailItem(
                    selected = selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    icon = { Icon(tab.icon, contentDescription = null) },
                    label = { Text(tab.title, modifier = Modifier.widthIn(max = 96.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = if (tab == SettingsTab.INSTRUMENT_CLUSTER) 96.dp else 80.dp)
                        .padding(vertical = 4.dp).testTag("settingsTab_${tab.name}"),
                )
            }
        }
    }
}

/** Small effective widths stack labels instead of squeezing out the input. */
@Composable
internal fun SettingsLabeledControl(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionStatusBar(
    sessionState: SessionState,
    activeProtocolStatus: String?,
    onSaveAndConnect: () -> Unit,
    saving: Boolean,
    ready: Boolean,
    useConnectionColors: Boolean = false,
) {
    val statusColor = if (activeProtocolStatus != null) MaterialTheme.colorScheme.primary else when (sessionState) {
        SessionState.STREAMING -> Color(0xFF4CAF50) // Green
        SessionState.CONNECTED -> Color(0xFFFF9800) // Orange
        SessionState.CONNECTING -> Color(0xFFFFC107) // Amber
        SessionState.IDLE -> Color(0xFF9E9E9E) // Grey
        SessionState.ERROR -> Color(0xFFF44336) // Red
    }
    val statusText = activeProtocolStatus ?: when (sessionState) {
        SessionState.STREAMING -> "Streaming"
        SessionState.CONNECTED -> "Connected"
        SessionState.CONNECTING -> "Connecting..."
        SessionState.IDLE -> "Disconnected"
        SessionState.ERROR -> "Error"
    }

    Column(Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Button(
                onClick = onSaveAndConnect,
                enabled = ready && !saving,
                modifier = Modifier.heightIn(min = 48.dp).testTag("saveAndConnectButton"),
                colors = if (useConnectionColors) ButtonDefaults.buttonColors(
                    containerColor = ConnectionVisuals.Action, contentColor = ConnectionVisuals.OnAction,
                ) else ButtonDefaults.buttonColors(),
            ) {
                Icon(
                    imageVector = Icons.Default.Save,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (saving) "Saving…" else "Save changes")
            }

            // Status indicator dot + text
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!useConnectionColors) Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(statusColor, shape = MaterialTheme.shapes.small),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (useConnectionColors && sessionState == SessionState.ERROR && activeProtocolStatus == null)
                        ConnectionVisuals.Attention else MaterialTheme.colorScheme.onSurface,
                )
                if (sessionState == SessionState.CONNECTING) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                }
            }
        }
        Text(
            "Wireless: reconnects automatically. USB: unplug and reconnect.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConnectionTab(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    carPlaySettings: CarPlaySettings,
    carPlayLoaded: Boolean,
    saving: Boolean,
    advanced: Boolean,
    onOpenAdvanced: () -> Unit,
    onCloseAdvanced: () -> Unit,
) {
    val wiredOnly by viewModel.wiredOnly.collectAsStateWithLifecycle()
    val protocol = PhoneProjectionMode.fromSaved(uiState.androidAutoEnabled, carPlaySettings.enabled)
    val aaWireless = !wiredOnly && protocol.androidAuto && uiState.directTransport == AppPreferences.DIRECT_TRANSPORT_WPP
    val carPlayWireless = !wiredOnly && protocol.carPlay && carPlaySettings.connectionMode == "wireless"
    val savedUsbPath = !wiredOnly && ((protocol.androidAuto && !aaWireless) || (protocol.carPlay && !carPlayWireless))

    val mainScroll = rememberScrollState()
    val scroll = if (advanced) rememberScrollState() else mainScroll
    // Never use saveable state or load a stored secret into a text field. Retain only the
    // user's current echo across the in-tab Advanced route and width/font changes.
    var wifiPassword by remember { mutableStateOf("") }

    MaterialTheme(colorScheme = ConnectionVisuals.Scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        Surface(Modifier.fillMaxSize(), color = ConnectionVisuals.Surface, contentColor = ConnectionVisuals.Text) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val split = maxWidth >= 568.dp && LocalDensity.current.fontScale <= 1.2f
                val sidePadding = if (maxWidth >= 400.dp) 24.dp else 12.dp
                Column(
                    Modifier.fillMaxSize().testTag("connectionPanelScroll").verticalScroll(scroll)
                        .padding(horizontal = sidePadding, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (advanced) {
                        TextButton(onClick = onCloseAdvanced, modifier = Modifier.heightIn(min = 48.dp).testTag("connectionAdvancedBack")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Connection setup")
                        }
                        AdvancedConnectionSettings(viewModel, uiState, carPlaySettings, carPlayLoaded,
                            aaWireless, carPlayWireless, protocol, saving)
                    } else {
                        Text("Connection setup", style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() })
                        val advancedEntry: @Composable () -> Unit = {
                            OutlinedButton(onClick = onOpenAdvanced, enabled = !saving && carPlayLoaded,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("advancedConnection")) {
                                Text("Advanced connection settings")
                            }
                        }
                        val choices: @Composable (Modifier) -> Unit = { modifier ->
                            Column(modifier.testTag("connectionChoices"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                ConnectionChoices(viewModel, protocol, wiredOnly, savedUsbPath, uiState.askAtStartup,
                                    !saving && carPlayLoaded, split)
                                if (split) advancedEntry()
                            }
                        }
                        val essentials: @Composable (Modifier) -> Unit = { modifier ->
                            Column(modifier.testTag("connectionEssentials"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ConnectionEssentials(viewModel, uiState, carPlaySettings, protocol, carPlayLoaded,
                                    aaWireless, carPlayWireless, saving, wifiPassword) { value ->
                                    wifiPassword = value
                                    viewModel.updateCommonWifiPassword(value)
                                }
                            }
                        }
                        if (split) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                                choices(Modifier.weight(1f))
                                essentials(Modifier.weight(1.12f))
                            }
                        } else {
                            choices(Modifier.fillMaxWidth())
                            HorizontalDivider()
                            essentials(Modifier.fillMaxWidth())
                            advancedEntry()
                        }
                        HorizontalDivider()
                        SettingsVersionInfo(showLegalNoticesButton = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionChoices(
    viewModel: SettingsViewModel,
    protocol: PhoneProjectionMode,
    wiredOnly: Boolean,
    savedUsbPath: Boolean,
    askAtStartup: Boolean,
    enabled: Boolean,
    compactChoices: Boolean,
) {
    ConnectionChoiceGroup("Phones", protocol, enabled, compactChoices, viewModel::updatePhoneProjectionMode,
        listOf(Triple(PhoneProjectionMode.ANDROID_AUTO, "Android Auto", "phoneMode_${PhoneProjectionMode.ANDROID_AUTO.tag}"),
            Triple(PhoneProjectionMode.CARPLAY, "CarPlay", "phoneMode_${PhoneProjectionMode.CARPLAY.tag}"),
            Triple(PhoneProjectionMode.BOTH, "Both", "phoneMode_${PhoneProjectionMode.BOTH.tag}")))
    ConnectionChoiceGroup("How to connect", wiredOnly, enabled, compactChoices, viewModel::updateWiredOnly,
        listOf(Triple(false, "Wireless & USB", "transport_wirelessUsb"), Triple(true, "USB only", "transport_usbOnly")),
        // Wireless & USB may already be highlighted while one saved route is USB.
        repeatSelection = savedUsbPath)
    if (wiredOnly) {
        SettingsHelp("Only USB connections are allowed. Wireless setup is kept.")
    } else if (savedUsbPath) {
        SettingsHelp("One or more saved phone types use USB. Tap Wireless & USB, then save, to enable wireless for them.")
    }
    if (protocol == PhoneProjectionMode.BOTH && !wiredOnly) {
        ConnectionChoiceGroup("At startup", askAtStartup, enabled, compact = false, onSelect = viewModel::updateAskAtStartup,
            options = listOf(Triple(false, "Connect automatically", "startup_connectAutomatically"),
                Triple(true, "Ask which phone to use", "startup_askWhichPhone")))
    }
}

@Composable
private fun <T> ConnectionChoiceGroup(
    label: String,
    selected: T,
    enabled: Boolean,
    compact: Boolean,
    onSelect: (T) -> Unit,
    options: List<Triple<T, String, String>>,
    repeatSelection: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (compact) {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { (value, text, tag) ->
                    ConnectionChoice(text, tag, value == selected, enabled, true, Modifier.weight(1f)) {
                        if (value != selected || repeatSelection) onSelect(value)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                options.forEach { (value, text, tag) ->
                    ConnectionChoice(text, tag, value == selected, enabled, false, Modifier.fillMaxWidth()) {
                        if (value != selected || repeatSelection) onSelect(value)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionChoice(
    text: String,
    tag: String,
    selected: Boolean,
    enabled: Boolean,
    compact: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.heightIn(min = 48.dp).clip(shape)
            .background(if (selected) ConnectionVisuals.Selection else Color.Transparent)
            .then(if (compact) Modifier.border(1.dp,
                if (selected && enabled) ConnectionVisuals.Action else ConnectionVisuals.Outline, shape) else Modifier)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .testTag(tag).padding(horizontal = if (compact) 6.dp else 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(12.dp),
    ) {
        if (!compact) RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = if (compact) TextAlign.Center else TextAlign.Start,
            color = when {
                !enabled -> ConnectionVisuals.Muted.copy(alpha = 0.65f)
                selected -> ConnectionVisuals.Action
                else -> ConnectionVisuals.Text
            })
    }
}

@Composable
private fun ConnectionEssentials(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    carPlay: CarPlaySettings,
    protocol: PhoneProjectionMode,
    loaded: Boolean,
    aaWireless: Boolean,
    carPlayWireless: Boolean,
    saving: Boolean,
    wifiPassword: String,
    onWifiPasswordChange: (String) -> Unit,
) {
    Text("What you need", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    if (protocol.androidAuto && !aaWireless) SettingsHelp("Android Auto: plug in your Android phone with a data cable.")
    if (protocol.carPlay && loaded && !carPlayWireless) {
        SettingsHelp("CarPlay: plug in your iPhone. Allow USB/VPN access and tap Trust if asked.",
            modifier = Modifier.testTag("carPlayNetworkRequirements"))
    }
    if (aaWireless || carPlayWireless) {
        SettingsHelp("Pair the phone with the car in Bluetooth settings, then join the car’s Wi-Fi on the phone.",
            modifier = if (carPlayWireless) Modifier.testTag("carPlayNetworkRequirements") else Modifier)
        ConnectionBluetoothSettings(enabled = !saving,
            tag = if (carPlayWireless) "carPlayBluetoothSettings" else "connectionBluetoothSettings")
        CommonWirelessNetworkSettings(viewModel, uiState, saving,
            needsBssid = aaWireless,
            wifiPassword = wifiPassword, onWifiPasswordChange = onWifiPasswordChange)
        if (aaWireless) SettingsHelp("Android Auto connects directly. Uninstall OpenAutoLink Companion from your Android phone if you still have it. No phone IP is needed.")
    }
    if (protocol.carPlay && !loaded) SettingsHelp("Loading CarPlay settings…")
    if (carPlayWireless && loaded) {
        CarPlayConnectionEssentials(viewModel, carPlay, wireless = true, enabled = !saving)
    }
}

@Composable
private fun CommonWirelessNetworkSettings(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    saving: Boolean,
    needsBssid: Boolean,
    wifiPassword: String,
    onWifiPasswordChange: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uiWifiSsid by viewModel.commonWifiSsidDraft.collectAsStateWithLifecycle()
    val commonWifiDraftReady by viewModel.commonWifiDraftReady.collectAsStateWithLifecycle()
    val enabled = commonWifiDraftReady && !saving
    var wifiSettingsUnavailable by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("commonWifiSettings"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Wireless network", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (!commonWifiDraftReady) SettingsHelp("Loading saved Wi-Fi settings…")
        val missingSsid = commonWifiDraftReady && uiWifiSsid.isBlank()
        LocalEchoTextField(value = uiWifiSsid, onValueChange = viewModel::updateCommonWifiSsid,
            enabled = enabled, label = { Text("Network name (SSID)") }, singleLine = true,
            isError = missingSsid,
            supportingText = if (missingSsid) ({ Text("Enter the car’s Wi-Fi network name.") }) else null,
            modifier = Modifier.fillMaxWidth().testTag("commonWifiSsid"))
        LocalEchoTextField(value = wifiPassword, onValueChange = onWifiPasswordChange,
            enabled = enabled, label = { Text("Wi-Fi passphrase") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation(),
            supportingText = { Text("Leave blank to keep the saved passphrase.") },
            modifier = Modifier.fillMaxWidth().testTag("commonWifiPassphrase"))
        if (needsBssid) {
            val bssid = uiState.wppBssid.trim() // AppPreferences trims before the advertiser reads it.
            val bssidError = when {
                !commonWifiDraftReady -> null
                bssid.isBlank() -> "Enter the car hotspot’s Wi-Fi MAC. It’s required for wireless Android Auto."
                !BSSID_PATTERN.matches(bssid) -> "Use six pairs of hex digits separated by colons, like 02:11:22:33:44:55."
                bssid == "00:00:00:00:00:00" || bssid.equals("ff:ff:ff:ff:ff:ff", ignoreCase = true) ->
                    "All-zero and broadcast addresses are invalid. Use the car hotspot’s Wi-Fi MAC."
                else -> null
            }
            LocalEchoTextField(value = uiState.wppBssid, onValueChange = viewModel::updateWppBssid,
                enabled = enabled, label = { Text("Car Wi-Fi BSSID") }, singleLine = true, isError = bssidError != null,
                supportingText = { Text(bssidError ?: "Required for wireless Android Auto.") },
                modifier = Modifier.fillMaxWidth().testTag("aaWifiBssid"))
            SettingsHelp("Use the access point’s Wi-Fi MAC, not the Bluetooth address. Check the car’s Wi-Fi details or the Android phone’s network details after joining it.")
            TextButton(onClick = {
                wifiSettingsUnavailable = runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure
            }, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp).testTag("openWifiSettings")) { Text("Open Wi-Fi settings") }
            if (wifiSettingsUnavailable) SettingsHelp("Open Wi-Fi from the car’s Settings app instead.", color = ConnectionVisuals.Attention)
        }
    }
}

@Composable
private fun AdvancedConnectionSettings(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    carPlay: CarPlaySettings,
    loaded: Boolean,
    aaWireless: Boolean,
    carPlayWireless: Boolean,
    protocol: PhoneProjectionMode,
    saving: Boolean,
) {
    Text("Advanced connection settings", style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.testTag("connectionAdvancedPage").semantics { heading() })
    SettingsHelp("Use these settings for recovery or a custom network. Save changes to apply connection edits.")
    if (protocol.androidAuto) AndroidAutoAdvancedSettings(viewModel, uiState, aaWireless, saving)
    if (protocol.carPlay && loaded) {
        if (protocol.androidAuto) HorizontalDivider()
        Text("CarPlay", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        CarPlayConnectionAdvanced(viewModel, carPlay, carPlayWireless, enabled = !saving, showScopedNetworkCredentials = false)
    }
}

@Composable
private fun AndroidAutoAdvancedSettings(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    wireless: Boolean,
    saving: Boolean,
) {
    Text("Android Auto", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    if (wireless) {
        SettingsHelp("Use the car Wi-Fi BSSID on Connection setup. No phone IP is needed.")
        LocalEchoTextField(value = uiState.wppChannelMhz, onValueChange = viewModel::updateWppChannelMhz,
            enabled = !saving, label = { Text("Hotspot frequency in MHz (optional)") }, singleLine = true,
            supportingText = { Text("Leave blank unless the phone rejects the advertised channels.") },
            modifier = Modifier.fillMaxWidth().testTag("aaWifiFrequency"))
        AndroidAutoInterfaceSetting(viewModel, uiState, saving)
    }
    LocalEchoTextField(value = uiState.btMacOverride, onValueChange = viewModel::updateBtMacOverride,
        enabled = !saving, label = { Text("Bluetooth MAC override (optional)") },
        filter = { it.filter { c -> c.isLetterOrDigit() || c == ':' || c == '-' }.take(17).uppercase() },
        placeholder = { Text("AA:BB:CC:DD:EE:FF") }, singleLine = true,
        supportingText = { Text("Leave blank for automatic detection. If detection fails, copy the car’s address from Settings → About. This doesn’t affect call audio.") },
        modifier = Modifier.fillMaxWidth().testTag("btMacOverride"))
}

@Composable
private fun AndroidAutoInterfaceSetting(viewModel: SettingsViewModel, uiState: SettingsUiState, saving: Boolean) {
    var menuOpen by remember { mutableStateOf(false) }
    var interfaces by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    SettingsGroup(Modifier.testTag("aaWifiInterface")) {
        Text("Android Auto network interface", style = MaterialTheme.typography.titleMedium)
        Text(uiState.wppApInterface.ifBlank { AppPreferences.DEFAULT_WPP_AP_INTERFACE })
        SettingsHelp("Use the interface serving the network above. GM EVs normally use ${AppPreferences.DEFAULT_WPP_AP_INTERFACE}.")
        Box {
            FilledTonalButton(
                onClick = {
                    interfaces = viewModel.listCarHotspotInterfaces()
                    menuOpen = true
                },
                enabled = !saving,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Choose network interface") }
            androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (interfaces.isEmpty()) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("No active IPv4 interfaces") }, onClick = {}, enabled = false,
                    )
                } else {
                    interfaces.forEach { (name, ip) ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("$name ($ip)") },
                            onClick = {
                                viewModel.updateWppApInterface(name)
                                menuOpen = false
                            },
                            enabled = !saving,
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayButtonToggle(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    SettingsToggleRow(
        label = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        controlModifier = Modifier.testTag(testTag),
    ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
}

/** Stateless production control: no projection ViewModel or reconnect dependency. */
@Composable
internal fun OalInterfaceSizeSetting(percent: Int, onPercentChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        SectionHeader("OAL interface size")
        Text(
            "Sizes OpenAutoLink's own controls and text. Applies immediately, without reconnecting. " +
                "This is NOT Android Auto or CarPlay DPI and does not resize the projected video. " +
                "Your Android font-size preference is preserved.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        listOf(100 to "Normal · 100%", 125 to "Large · 125% (recommended)",
            150 to "Extra Large · 150%").forEach { (size, label) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = percent == size, role = Role.RadioButton,
                        onClick = { onPercentChange(size) })
                    .testTag("oalUiScale_$size").padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = percent == size, onClick = null)
                Spacer(Modifier.width(12.dp))
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("oalUiScalePreview")) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Preview · OAL controls and text", style = MaterialTheme.typography.bodyLarge)
                Text("This preview uses your current interface size.", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DisplayTab(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    onNavigateToSafeAreaEditor: () -> Unit,
    canEditControlArea: Boolean,
    onNavigateToCarPlaySafeAreaEditor: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        OalInterfaceSizeSetting(uiState.oalUiScalePercent, viewModel::updateOalUiScalePercent)
        Spacer(Modifier.height(16.dp))
        LauncherIconSetting()
        Spacer(Modifier.height(16.dp))
        FloatingOalButtonSetting(uiState.overlayButtonShape, viewModel::updateOverlayButtonShape)
        Spacer(Modifier.height(16.dp))
        SectionHeader("Shared")
        SectionHeader("Display coverage")

        Spacer(modifier = Modifier.height(4.dp))

        SettingsHelp(
            text = "Shared by Android Auto and CarPlay. Changes system-bar visibility immediately, not video resolution or control placement. " +
                    "OpenAutoLink cannot draw outside the app window allowed by the vehicle.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        displayModes.forEach { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateDisplayMode(mode.key) }
                    .padding(vertical = 10.dp)
                    .testTag("displayMode_${mode.key}"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = uiState.displayMode == mode.key,
                    onClick = { viewModel.updateDisplayMode(mode.key) }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (uiState.displayMode == mode.key) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        text = mode.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (mode.key == "fullscreen_immersive") {
                        Text("In Fullscreen, swipe down from the top of the screen to show the GM bar again.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // Main-screen content area is independent of video fit.
        SectionHeader("Keep controls visible")

        Spacer(modifier = Modifier.height(4.dp))

        SettingsHelp(
            text = "Android Auto · Main screen. Keeps important controls away from curved or hidden edges. " +
                    "The phone and app decide placement; map backgrounds may extend beyond this area.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
        )

        Text(
            "Applied in both System UI visible and Fullscreen. Try the editor if the default area doesn’t fit your screen. " +
                "Done keeps your edits as a draft; tap Save changes to apply them and reconnect.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 8.dp).testTag("controlAreaApplyScope"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = onNavigateToSafeAreaEditor,
                enabled = canEditControlArea,
                modifier = Modifier.testTag("editSafeAreaButton"),
            ) {
                Text("Edit control area")
            }

            Text(
                text = formatInsetLabel(
                    uiState.safeAreaTop, uiState.safeAreaBottom,
                    uiState.safeAreaLeft, uiState.safeAreaRight
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (uiState.safeAreaTop > 0 || uiState.safeAreaBottom > 0 ||
                    uiState.safeAreaLeft > 0 || uiState.safeAreaRight > 0)
                    MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))


        // --- Video Scaling Mode ---
        SectionHeader("Video fit")

        Spacer(modifier = Modifier.height(4.dp))

        SettingsHelp(
            text = "Android Auto · Fits the video inside the available app area. Letterbox keeps the full frame; " +
                    "Fill crops part of the frame. This does not set the control-safe area.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        listOf(
            "letterbox" to "Letterbox · show full frame",
            "crop" to "Fill · crop to fit",
        ).forEach { (key, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateVideoScalingMode(key) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = uiState.videoScalingMode == key,
                    onClick = { viewModel.updateVideoScalingMode(key) }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (uiState.videoScalingMode == key) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        SectionHeader("Trim Android Auto border")

        Spacer(modifier = Modifier.height(4.dp))

        SettingsHelp(
            text = "Android Auto · Android Auto leaves a thin dark gap around its cards. This moves the gap at the top, " +
                    "bottom and outer side off the screen. Too much cuts into content. Tap Save changes to reconnect " +
                    "with the matching layout.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        val trimEnabled = uiState.videoScalingMode == "crop"
        var sliderTrim by remember(uiState.aaBorderTrimPx) { mutableIntStateOf(uiState.aaBorderTrimPx) }
        Text(
            text = when {
                !trimEnabled -> "Available with Video fit set to Fill"
                sliderTrim == 0 -> "Off"
                else -> "$sliderTrim px"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Slider(
            value = sliderTrim.toFloat(),
            onValueChange = { sliderTrim = it.roundToInt() },
            onValueChangeFinished = { viewModel.updateAaBorderTrimPx(sliderTrim) },
            valueRange = 0f..AppPreferences.MAX_AA_BORDER_TRIM_PX.toFloat(),
            enabled = trimEnabled,
            modifier = Modifier.fillMaxWidth().testTag("aaBorderTrim")
        )

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        CarPlayDisplaySettingsSection(viewModel, onNavigateToCarPlaySafeAreaEditor)

        SectionHeader("Android Auto")

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- DPI ---
        SectionHeader("AA Display Density (DPI)")

        Spacer(modifier = Modifier.height(4.dp))

        // --- Layout Width Target (auto-negotiate only) ---
        if (uiState.videoAutoNegotiate) {
            SettingsHelp(
                text = "Layout Width Target — scales DPI per resolution tier so AA always " +
                        "sees the same dp width regardless of which tier the phone picks. " +
                        "Controls card/search results sizing. 0 = off (use DPI slider below).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                data class LayoutPreset(val dp: Int, val label: String)
                listOf(
                    LayoutPreset(0, "Off"),
                    LayoutPreset(960, "Compact"),
                    LayoutPreset(1280, "Normal"),
                    LayoutPreset(1920, "Wide"),
                ).forEach { preset ->
                    val isSelected = uiState.aaTargetLayoutWidthDp == preset.dp
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable {
                            viewModel.updateAaTargetLayoutWidthDp(preset.dp)
                        }
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (preset.dp > 0) {
                                Text(
                                    text = "${preset.dp}dp",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
                                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }
                }
            }

            if (uiState.aaTargetLayoutWidthDp > 0) {
                // Show the computed DPI per tier when layout width is active
                val tierInfo = listOf(
                    "480p" to 800, "720p" to 1280, "1080p" to 1920,
                    "1440p" to 2560, "4K" to 3840
                ).joinToString(" · ") { (name, width) ->
                    val dpi = (width * 160) / uiState.aaTargetLayoutWidthDp
                    "$name→${maxOf(dpi, 80)}"
                }
                Text(
                    text = "Per-tier DPI: $tierInfo",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }

        // DPI description — show different text depending on whether layout width target is active
        if (uiState.aaTargetLayoutWidthDp > 0 && uiState.videoAutoNegotiate) {
            SettingsHelp(
                text = "Layout Width Target is active — DPI is computed automatically per tier. " +
                        "The slider below is ignored in auto-negotiate mode when a target is set.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.padding(bottom = 12.dp)
            )
        } else {
            val recommendedDpi = when (uiState.aaResolution) {
                "480p" -> 80
                "720p" -> 107
                "1440p" -> 213
                "4k" -> 320
                else -> 160
            }

            SettingsHelp(
                text = "Controls how Android Auto sizes its UI elements. " +
                        "Lower = more content, smaller text/icons. Higher = bigger text/icons, less content.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            // Expandable "How DPI works" info panel
            var dpiInfoExpanded by remember { mutableStateOf(false) }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clickable { dpiInfoExpanded = !dpiInfoExpanded }
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.DisplaySettings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (dpiInfoExpanded) "How DPI works ▲" else "How DPI works ▼",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (dpiInfoExpanded) {
                        Spacer(modifier = Modifier.height(8.dp))

                        // What it affects
                        val currentWidthDp = if (!uiState.videoAutoNegotiate) {
                            val (w, _) = when (uiState.aaResolution) {
                                "480p" -> 800 to 480; "720p" -> 1280 to 720
                                "1440p" -> 2560 to 1440; "4k" -> 3840 to 2160
                                else -> 1920 to 1080
                            }
                            (w * 160) / uiState.aaDpi
                        } else null

                        Text(
                            text = "DPI tells Android Auto how physically dense your display is. " +
                                    "AA converts your pixel resolution into 'dp' (density-independent pixels) " +
                                    "using the formula:\n\n" +
                                    "    screenWidthDp = pixelWidth × 160 ÷ DPI\n\n" +
                                    "This dp width determines how AA lays out its UI — card widths, " +
                                    "search results panels, navigation rail, status bar height, and text size " +
                                    "are all sized in dp.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "AA layout breakpoints (from phone-side Phenotype flags):",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "  • < 880dp → Canonical (phone-like, narrow cards)\n" +
                                    "  • 880–1240dp → Semi-widescreen (medium cards)\n" +
                                    "  • > 1240dp → Full widescreen (wide cards, CoolWalk)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (currentWidthDp != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            val layoutMode = when {
                                currentWidthDp < 880 -> "Canonical"
                                currentWidthDp < 1240 -> "Semi-widescreen"
                                else -> "Full widescreen"
                            }
                            Text(
                                text = "Your current setting: ${uiState.aaResolution} at DPI ${uiState.aaDpi} " +
                                        "→ ${currentWidthDp}dp → $layoutMode",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Practical tips:\n" +
                                    "• 160 DPI at 1080p = 1920dp (full widescreen, wide search results)\n" +
                                    "• 320 DPI at 1080p = 960dp (semi-wide, narrower search results)\n" +
                                    "• Higher DPI = smaller dp width = more compact AA layout\n" +
                                    "• Text and icons also get physically smaller at higher DPI\n" +
                                    "• Match DPI to resolution to keep consistent sizing:\n" +
                                    "    480p→80  720p→107  1080p→160  1440p→213  4K→320",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (!uiState.videoAutoNegotiate && uiState.aaResolution != "1080p" && uiState.aaDpi != recommendedDpi) {
                Text(
                    text = "Recommended for ${uiState.aaResolution}: $recommendedDpi DPI (tap to apply)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF64B5F6),
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .clickable { viewModel.updateAaDpi(recommendedDpi) }
                )
            }
        }

        // Slider for custom DPI (80-640 range)
        var sliderDpi by remember(uiState.aaDpi) { mutableIntStateOf(uiState.aaDpi) }
        // Slider is disabled either when:
        //  - target-dp mode is active in auto-negotiate (existing behaviour), or
        //  - aaAutoDpi is on (auto-DPI overrides whatever the slider says).
        val dpiSliderEnabled =
            !(uiState.aaTargetLayoutWidthDp > 0 && uiState.videoAutoNegotiate) &&
            !uiState.aaAutoDpi

        // Auto-DPI toggle. When ON, density is computed at session start
        // from panel DPI + render rect + codec margins so AA UI lands at
        // native physical sizes regardless of display mode. When OFF, the
        // manual slider value is sent literally.
        SettingsToggleRow(
            label = "Auto DPI",
            checked = uiState.aaAutoDpi,
            onCheckedChange = { viewModel.updateAaAutoDpi(it) },
            controlModifier = Modifier.testTag("aaAutoDpi"),
        ) {
                Text(
                    text = "Auto DPI",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                SettingsHelp(
                    text = "Compute density from panel DPI, render rect, and codec margins. " +
                        "Tracks display mode (fullscreen vs system UI visible) automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }

        Text(
            text = "DPI: $sliderDpi",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (dpiSliderEnabled) Color.Unspecified
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Slider(
            value = sliderDpi.toFloat(),
            onValueChange = { sliderDpi = it.toInt() },
            onValueChangeFinished = { viewModel.updateAaDpi(sliderDpi) },
            valueRange = 80f..640f,
            steps = 0,
            enabled = dpiSliderEnabled,
            modifier = Modifier.fillMaxWidth()
        )

        // Quick presets — laid out as chips, not aligned to slider
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(96, 132, 160, 200, 240, 320, 480).forEach { preset ->
                val isSelected = uiState.aaDpi == preset
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable {
                        sliderDpi = preset
                        viewModel.updateAaDpi(preset)
                    }
                ) {
                    Text(
                        text = "$preset",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- Drive Side ---
        Column {
        SectionHeader("Android Auto Drive Side")

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Select your driving side. Affects Android Auto UI layout.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        listOf("left" to "Left-Hand Drive (LHD)", "right" to "Right-Hand Drive (RHD)").forEach { (key, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateDriveSide(key) }
                    .padding(vertical = 10.dp)
                    .testTag("driveSide_$key"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = uiState.driveSide == key,
                    onClick = { viewModel.updateDriveSide(key) }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (uiState.driveSide == key) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        } // Column (Drive Side)

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- Features ---
        SectionHeader("Android Auto Features")

        Spacer(modifier = Modifier.height(8.dp))

        // GPS Forwarding
        SettingsToggleRow(
            label = "GPS Forwarding",
            checked = uiState.gpsForwarding,
            onCheckedChange = { viewModel.updateGpsForwarding(it) },
            controlModifier = Modifier.testTag("gpsForwardingToggle"),
        ) {
                Text(
                    text = "GPS Forwarding",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Forward vehicle GPS to Android Auto for navigation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }

        // IMU Sensors
        SettingsToggleRow(
            label = "Send IMU Sensors",
            checked = uiState.sendImuSensors,
            onCheckedChange = { viewModel.updateSendImuSensors(it) },
            controlModifier = Modifier.testTag("sendImuSensorsToggle"),
        ) {
                Text(
                    text = "Send IMU Sensors",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Send accelerometer, gyroscope, and compass data to the bridge.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- OAL controls menu ---
        SectionHeader("OAL controls menu")
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Tap the OAL logo during projection for Settings, phone switching, reconnect and diagnostics. " +
                "Long-press and drag the logo to move it. Its preferred position returns when screen space is available again.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- AA UI Customization ---
        SectionHeader("Android Auto UI")

        Spacer(modifier = Modifier.height(8.dp))

        SettingsToggleRow(
            label = "Sync AA Theme",
            checked = uiState.syncAaTheme,
            onCheckedChange = { viewModel.updateSyncAaTheme(it) },
            controlModifier = Modifier.testTag("syncAaThemeToggle"),
        ) {
                Text(
                    text = "Sync AA Theme",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Sync Android Auto day/night theme with the car.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }

        // Hide flags
        Column {
        SettingsToggleRow(
            label = "Hide AA Clock",
            checked = uiState.hideAaClock,
            onCheckedChange = { viewModel.updateHideAaClock(it) },
            controlModifier = Modifier.testTag("hideAaClockToggle"),
        ) {
                Text(
                    text = "Hide AA Clock",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Hide Android Auto's clock (AAOS has its own).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }

        SettingsToggleRow(
            label = "Hide Phone Signal",
            checked = uiState.hidePhoneSignal,
            onCheckedChange = { viewModel.updateHidePhoneSignal(it) },
            controlModifier = Modifier.testTag("hidePhoneSignalToggle"),
        ) {
                Text(
                    text = "Hide Phone Signal",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Hide the phone signal strength indicator from AA status bar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }

        SettingsToggleRow(
            label = "Hide Battery Level",
            checked = uiState.hideBatteryLevel,
            onCheckedChange = { viewModel.updateHideBatteryLevel(it) },
            controlModifier = Modifier.testTag("hideBatteryLevelToggle"),
        ) {
                Text(
                    text = "Hide Battery Level",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Hide the phone battery indicator from AA status bar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

        }
        } // Column (hide flags)

        Spacer(modifier = Modifier.height(16.dp))


        AdvancedSettingsSection("Advanced video geometry", "advancedVideoGeometry") {
            // --- AA Video Margins ---
            SectionHeader("AA Video Margins")

            Spacer(modifier = Modifier.height(4.dp))

            SettingsHelp(
                text = "Tells the phone to letterbox its UI inside the encoded video. " +
                        "Crop mode renders only the inner (non-margin) rect onto the panel " +
                        "with uniform square-pixel scaling. Auto computes margins per-tier " +
                        "from panel aspect ratio so any AA codec resolution lands correctly. " +
                        "Disable Auto to send the literal values below " +
                        "(0/0 = no margins, decoder stretches the full codec frame).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            SettingsToggleRow("Auto-compute margins", uiState.aaAutoMargins,
                { viewModel.updateAaAutoMargins(it) }, controlModifier = Modifier.testTag("aaAutoMargins")) {
                Text("Auto-compute margins", style = MaterialTheme.typography.bodyLarge)
            }

            // Width Margin
            SettingsLabeledControl(label = "Width Margin") {
                LocalEchoTextField(
                    value = if (uiState.aaWidthMargin == 0) "" else uiState.aaWidthMargin.toString(),
                    onValueChange = { filtered ->
                        val margin = filtered.toIntOrNull() ?: 0
                        viewModel.updateAaWidthMargin(margin.coerceIn(0, 1000))
                    },
                    filter = { it.filter { c -> c.isDigit() } },
                    placeholder = { Text("0 (auto)") },
                    singleLine = true,
                    modifier = Modifier.width(120.dp).testTag("aaWidthMargin"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("px", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Height Margin
            SettingsLabeledControl(label = "Height Margin") {
                LocalEchoTextField(
                    value = if (uiState.aaHeightMargin == 0) "" else uiState.aaHeightMargin.toString(),
                    onValueChange = { filtered ->
                        val margin = filtered.toIntOrNull() ?: 0
                        viewModel.updateAaHeightMargin(margin.coerceIn(0, 1000))
                    },
                    filter = { it.filter { c -> c.isDigit() } },
                    placeholder = { Text("0 (auto)") },
                    singleLine = true,
                    modifier = Modifier.width(120.dp).testTag("aaHeightMargin"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("px", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(modifier = Modifier.height(16.dp))

            // --- Viewing Distance / Decoder Depth (GM SDR fields) ---
            // GM puts viewing_distance + decoder_additional_depth in every
            // VideoConfiguration. The phone uses viewing_distance (mm from driver
            // eye to screen) to pick text/icon sizes that look right at the
            // actual seating distance. decoder_additional_depth tells the phone
            // how many extra reordered frames the car can buffer (GM uses 1).
            Text(
                text = "Viewing distance & decoder depth (advanced)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
            SettingsHelp(
                text = "Sent in VideoConfiguration. Viewing distance = mm from driver eye " +
                        "to display (GM uses ~700 for centre IP screens; tune per vehicle). " +
                        "Decoder depth = extra reordered frames the head unit can buffer " +
                        "(GM uses 1; raise only if you see B-frame stalls). 0 = omit field.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            SettingsLabeledControl(label = "Viewing Distance") {
                LocalEchoTextField(
                    value = if (uiState.aaViewingDistanceMm == 0) "" else uiState.aaViewingDistanceMm.toString(),
                    onValueChange = { filtered ->
                        val mm = filtered.toIntOrNull() ?: 0
                        viewModel.updateAaViewingDistanceMm(mm.coerceIn(0, 5000))
                    },
                    filter = { it.filter { c -> c.isDigit() } },
                    placeholder = { Text("0 (omit)") },
                    singleLine = true,
                    modifier = Modifier.width(120.dp).testTag("aaViewingDistanceMm"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("mm", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            SettingsLabeledControl(label = "Decoder Add'l Depth") {
                LocalEchoTextField(
                    value = if (uiState.aaDecoderAdditionalDepth == 0) "" else uiState.aaDecoderAdditionalDepth.toString(),
                    onValueChange = { filtered ->
                        val depth = filtered.toIntOrNull() ?: 0
                        viewModel.updateAaDecoderAdditionalDepth(depth.coerceIn(0, 8))
                    },
                    filter = { it.filter { c -> c.isDigit() } },
                    placeholder = { Text("0 (omit)") },
                    singleLine = true,
                    modifier = Modifier.width(120.dp).testTag("aaDecoderAdditionalDepth"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("frames", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(modifier = Modifier.height(24.dp))

            HorizontalDivider(modifier = Modifier.fillMaxWidth())

            Spacer(modifier = Modifier.height(24.dp))

            // --- Pixel Aspect Ratio ---
            SectionHeader("Pixel Aspect Ratio")

            Spacer(modifier = Modifier.height(4.dp))

            SettingsHelp(
                text = "Compensates for wide displays in Crop mode. Off = square pixels (no compensation). " +
                        "Auto = computed from your display's aspect ratio vs video aspect ratio. " +
                        "Manual = enter a specific value. " +
                        "Only matters in Crop mode — Letterbox constrains to 16:9 so no stretching occurs.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            // Pixel aspect mode: -1=auto, 0=off, >0=manual
            val pixelAspectMode = when {
                uiState.aaPixelAspect == -1 -> "auto"
                uiState.aaPixelAspect == 0 -> "off"
                else -> "manual"
            }
            val pixelAspectModes = mapOf(
                "off" to "Off (square pixels — no compensation)",
                "auto" to "Auto (compute from display size, crop mode only)",
                "manual" to "Manual (enter value)"
            )

            pixelAspectModes.forEach { (key, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            when (key) {
                                "off" -> viewModel.updateAaPixelAspect(0)
                                "auto" -> viewModel.updateAaPixelAspect(-1)
                                "manual" -> viewModel.updateAaPixelAspect(10000)
                            }
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = pixelAspectMode == key,
                        onClick = {
                            when (key) {
                                "off" -> viewModel.updateAaPixelAspect(0)
                                "auto" -> viewModel.updateAaPixelAspect(-1)
                                "manual" -> viewModel.updateAaPixelAspect(10000)
                            }
                        },
                    )
                    Text(text = label, style = MaterialTheme.typography.bodyLarge)
                }
            }

            // Show manual input only when manual mode selected
            if (pixelAspectMode == "manual") {
                SettingsLabeledControl(label = "Value (×10⁴)") {
                    LocalEchoTextField(
                        value = uiState.aaPixelAspect.toString(),
                        onValueChange = { filtered ->
                            val pa = filtered.toIntOrNull() ?: 10000
                            viewModel.updateAaPixelAspect(pa.coerceIn(1, 30000))
                        },
                        filter = { it.filter { c -> c.isDigit() } },
                        placeholder = { Text("10000") },
                        singleLine = true,
                        modifier = Modifier.width(140.dp).testTag("aaPixelAspect"),
                    )
                }
                SettingsHelp(
                    text = "10000 = 1:1 (no compensation). " +
                            "Blazer EV 2914×1134 at 1080p ≈ 14454. " +
                            "Higher = wider pixel compensation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "For Android Auto video changes, save changes, then reconnect your phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

        }
    }
}

@Composable
private fun VideoTab(viewModel: SettingsViewModel, uiState: SettingsUiState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        CarPlayVideoSettingsSection(viewModel)

        SectionHeader("Android Auto")
        SectionHeader("Video Negotiation")

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "GAL / PDK protocol version",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
        SettingsHelp(
            text = "The requested version activates cumulative phone behavior. Use 1.7 as the " +
                    "compatibility fallback; 6.0 enables modern video envelopes and the short HEVC keyframe policy.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        GalProtocolPolicy.supportedVersions.forEach { version ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateGalVersion(version) }
                    .padding(vertical = 6.dp)
                    .testTag("galVersion_$version"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = uiState.galVersion == version,
                    onClick = { viewModel.updateGalVersion(version) },
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = when (version) {
                        "1.7" -> "1.7 — legacy compatibility"
                        "4.3" -> "4.3 — modern display metadata"
                        "5.0" -> "5.0 — ackless audio, one codec family"
                        "5.1" -> "5.1 — media options and EV forecast"
                        else -> "6.0 — default; modern video and short HEVC keyframes"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        SettingsHelp(
            text = "Save changes, then reconnect your phone to use the selected raw HU-requested version. " +
                    "GAL 6.0 is verified over USB and wireless with H.265 at 1440p.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 20.dp),
        )

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(20.dp))

        SettingsGroup {
            SettingsHelp(
                text = "When enabled, the phone picks the best codec and resolution it supports. " +
                        "Disable to manually choose a specific codec and resolution.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            SettingsToggleRow("Video negotiation", uiState.videoAutoNegotiate,
                { viewModel.updateVideoAutoNegotiate(it) }, toggleOnRow = true) {
                Text(if (uiState.videoAutoNegotiate) "Auto (Recommended)" else "Manual",
                    style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
        }

        if (!uiState.videoAutoNegotiate) {

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        SectionHeader("Video Codec")

        Spacer(modifier = Modifier.height(4.dp))

        SettingsHelp(
            text = "Video codec the phone uses to encode the AA stream. " +
                    "H.264 supports resolutions through 1080p. H.265 / HEVC supports " +
                    "1440p and 4K. With GAL 6.0, H.265 startup is verified over USB and wireless " +
                    "with one IDR every 120 frames.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        val isHighRes = uiState.aaResolution in listOf("1440p", "4k", "1440p_p", "4k_p")
        listOf(
            Triple("h264", "H.264", " — through 1080p"),
            Triple("h265", "H.265 / HEVC", if (isHighRes) " — selected for 1440p/4K" else " — supports 1440p/4K"),
            Triple("vp9", "VP9", ""),
        ).forEach { (key, label, suffix) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateVideoCodec(key) }
                    .padding(vertical = 10.dp)
                    .testTag("videoCodec_$key"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = uiState.videoCodec == key,
                    onClick = { viewModel.updateVideoCodec(key) }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = label + suffix,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (uiState.videoCodec == key) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- Frame Rate ---
        SectionHeader("Frame Rate")

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Video frame rate the phone encodes at. Most phones support 60 FPS at 1080p.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        listOf(30 to "30 FPS", 60 to "60 FPS").forEach { (fps, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateVideoFps(fps) }
                    .padding(vertical = 10.dp)
                    .testTag("videoFps_$fps"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = uiState.videoFps == fps,
                    onClick = { viewModel.updateVideoFps(fps) }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (uiState.videoFps == fps) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        // --- Resolution Tier ---
        SectionHeader("AA Resolution")

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Resolution tier the phone encodes at. Higher = better quality, more bandwidth. " +
                    "H.265 or VP9 recommended for 1440p/4K.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        listOf(
            "480p" to "480p (800×480)",
            "720p" to "720p (1280×720)",
            "1080p" to "1080p (1920×1080)",
            "1440p" to "1440p (2560×1440)",
            "4k" to "4K (3840×2160)",
            // Portrait variants — AA enum has 9:16 mirrors of 720p+ for tall
            // panels. No 480p portrait in the spec.
            "720p_p" to "720p portrait (720×1280)",
            "1080p_p" to "1080p portrait (1080×1920)",
            "1440p_p" to "1440p portrait (1440×2560)",
            "4k_p" to "4K portrait (2160×3840)",
        ).forEach { (key, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateAaResolution(key) }
                    .padding(vertical = 10.dp)
                    .testTag("aaResolution_$key"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = uiState.aaResolution == key,
                    onClick = { viewModel.updateAaResolution(key) }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (uiState.aaResolution == key) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }

        } // end if (!videoAutoNegotiate)

        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(modifier = Modifier.fillMaxWidth())

        Spacer(modifier = Modifier.height(24.dp))

        SectionHeader("Seed keyframe thresholds")

        Spacer(modifier = Modifier.height(4.dp))

        SettingsHelp(
            text = "Keyframes smaller than the selected codec's threshold are treated as " +
                "startup placeholders and decoded silently for 2.5 seconds. Set 0 to disable " +
                "the guard for that codec. Defaults come from uploaded vehicle logs: H.264 " +
                "10,000 bytes, H.265 4,096 bytes, VP9 disabled. Save changes, then reconnect your phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        )

        data class SeedThresholdOption(
            val testTag: String,
            val label: String,
            val value: Int,
            val onChange: (Int) -> Unit,
        )

        listOf(
            SeedThresholdOption(
                "seedThreshold_h264",
                "H.264 seed cutoff (bytes)",
                uiState.videoSeedThresholdH264,
                viewModel::updateVideoSeedThresholdH264,
            ),
            SeedThresholdOption(
                "seedThreshold_h265",
                "H.265 / HEVC seed cutoff (bytes)",
                uiState.videoSeedThresholdH265,
                viewModel::updateVideoSeedThresholdH265,
            ),
            SeedThresholdOption(
                "seedThreshold_vp9",
                "VP9 seed cutoff (bytes)",
                uiState.videoSeedThresholdVp9,
                viewModel::updateVideoSeedThresholdVp9,
            ),
        ).forEach { option ->
            LocalEchoTextField(
                value = option.value.toString(),
                onValueChange = { raw ->
                    option.onChange(raw.filter(Char::isDigit).take(7).toIntOrNull() ?: 0)
                },
                label = { Text(option.label) },
                supportingText = { Text("0 disables this codec's seed filter") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .testTag(option.testTag),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text("For Android Auto video changes, save changes, then reconnect your phone.", style = MaterialTheme.typography.bodyMedium)
    }
}

// --- Input Tab: Key Remapping ---

/** AA actions that can be mapped to physical keys. */
private data class MappableAction(
    val aaKeycode: Int,
    val label: String,
    val description: String,
)

private val mappableActions = listOf(
    MappableAction(85, "Play / Pause", "Toggle media playback"),
    MappableAction(87, "Next Track", "Skip to next track"),
    MappableAction(88, "Previous Track", "Go to previous track"),
    MappableAction(86, "Stop", "Stop media playback"),
    MappableAction(126, "Play", "Start media playback"),
    MappableAction(127, "Pause", "Pause media playback"),
    MappableAction(84, "Voice Assistant", "Activate Google Assistant"),
    MappableAction(19, "DPAD Up", "Navigate up"),
    MappableAction(20, "DPAD Down", "Navigate down"),
    MappableAction(21, "DPAD Left", "Navigate left"),
    MappableAction(22, "DPAD Right", "Navigate right"),
    MappableAction(23, "DPAD Center", "Select / Confirm"),
    MappableAction(5, "Call", "Answer phone call"),
    MappableAction(6, "End Call", "Hang up phone call"),
)

@Composable
private fun DialogKeyCaptureWindowHook() {
    val dialogView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(dialogView) {
        val provider = com.openautolink.app.input.findDialogWindowProvider(dialogView)
        val window = provider?.window
        val original = window?.callback
        val callback = if (original != null) {
            object : android.view.Window.Callback by original {
                override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                    com.openautolink.app.diagnostics.OalLog.i(
                        "KeyRemapDialog",
                        "Dialog window dispatchKeyEvent: keycode=${event.keyCode} " +
                            "(${android.view.KeyEvent.keyCodeToString(event.keyCode)}) " +
                            "action=${event.action} source=0x${Integer.toHexString(event.source)}",
                    )
                    if (com.openautolink.app.input.KeyCaptureBus.handle(event)) return true
                    return original.dispatchKeyEvent(event)
                }
            }
        } else {
            null
        }
        com.openautolink.app.diagnostics.OalLog.i(
            "KeyRemapDialog",
            "Window hook setup: providerFound=${provider != null} " +
                "windowFound=${window != null} originalCallbackPresent=${original != null} " +
                "installed=${callback != null}",
        )
        if (window != null && callback != null) {
            window.callback = callback
        }
        onDispose {
            if (window != null && callback != null && window.callback === callback) {
                window.callback = original
            }
        }
    }
}

@Composable
private fun InputTab(viewModel: SettingsViewModel, uiState: SettingsUiState) {
    // Parse current key map from JSON
    val currentMap = remember(uiState.keyRemap) {
        if (uiState.keyRemap.isBlank()) emptyMap()
        else try {
            val json = org.json.JSONObject(uiState.keyRemap)
            buildMap { for (key in json.keys()) put(key.toInt(), json.getInt(key)) }
        } catch (_: Exception) { emptyMap() }
    }

    // Reverse map: AA keycode → list of hardware keycodes mapped to it
    val reverseMap = remember(currentMap) {
        val rev = mutableMapOf<Int, MutableList<Int>>()
        for ((hwKey, aaKey) in currentMap) {
            rev.getOrPut(aaKey) { mutableListOf() }.add(hwKey)
        }
        rev
    }

    // Key capture dialog state
    var captureTarget by remember { mutableStateOf<MappableAction?>(null) }
    var lastDetectedKey by remember { mutableStateOf<Pair<Int, String>?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        SectionHeader("Driving restrictions")
        SettingsToggleRow(
            label = "Always in Park",
            checked = uiState.alwaysInPark,
            onCheckedChange = { viewModel.updateAlwaysInPark(it) },
            controlModifier = Modifier.testTag("alwaysInParkToggle"),
        ) {
            Text("Always in Park", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = "Tell Android Auto and CarPlay that the vehicle is parked. When off, both use real vehicle state; " +
                    "missing or invalid gear keeps driving restrictions in place. Enable only while safely parked. " +
                    "OAL phone switching, wireless phone choices and parked phone-settings actions follow this choice. " +
                    "Android Auto applies changes immediately; CarPlay applies them after the next phone connection. " +
                    "Actual vehicle data, secondary displays and video permissions are unchanged.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
        SectionHeader("Key Remapping")

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Map physical buttons (steering wheel, remote) to Android Auto actions. " +
                    "Next Track and Previous Track also work in CarPlay. " +
                    "Tap an action, then press the physical button you want to assign. " +
                    "Key assignments apply immediately and persist across reconnects.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        // Last detected key (diagnostic)
        if (lastDetectedKey != null) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            ) {
                Text(
                    "Last key: ${lastDetectedKey!!.second} (${lastDetectedKey!!.first})",
                    modifier = Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // List of mappable actions
        mappableActions.forEach { action ->
            val boundKeys = reverseMap[action.aaKeycode] ?: emptyList()
            val boundLabel = if (boundKeys.isNotEmpty()) {
                boundKeys.joinToString(", ") { code ->
                    android.view.KeyEvent.keyCodeToString(code)
                        .removePrefix("KEYCODE_")
                }
            } else "Not mapped"

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { captureTarget = action }
                    .testTag("keyMap_${action.aaKeycode}")
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        action.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        boundLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (boundKeys.isNotEmpty()) MaterialTheme.colorScheme.primary
                               else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    "Tap to assign",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            HorizontalDivider(modifier = Modifier.fillMaxWidth())
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Reset all mappings button
        if (currentMap.isNotEmpty()) {
            FilledTonalButton(
                onClick = { viewModel.updateKeyRemap("") },
                modifier = Modifier.testTag("resetKeyMap"),
            ) {
                Text("Reset All Mappings")
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }

    // Key capture dialog
    if (captureTarget != null) {
        val target = captureTarget!!

        // Subscribe to the global key bus while the dialog is open. Compose
        // `onKeyEvent` does NOT receive steering-wheel / remote keys, and an
        // AlertDialog runs in its own Window so `Activity.dispatchKeyEvent`
        // is also bypassed — we have to hook the dialog window's callback.
        DisposableEffect(target) {
            com.openautolink.app.diagnostics.OalLog.i(
                "KeyRemapDialog",
                "Capture dialog opened for target=${target.label} (aaKeycode=${target.aaKeycode}) — installing listener",
            )
            com.openautolink.app.input.KeyCaptureBus.listener = { code ->
                val name = android.view.KeyEvent.keyCodeToString(code)
                    .removePrefix("KEYCODE_")
                com.openautolink.app.diagnostics.OalLog.i(
                    "KeyRemapDialog",
                    "Listener fired: keycode=$code name=$name",
                )
                lastDetectedKey = code to name
            }
            onDispose {
                com.openautolink.app.diagnostics.OalLog.i(
                    "KeyRemapDialog",
                    "Capture dialog closing — clearing listener",
                )
                com.openautolink.app.input.KeyCaptureBus.listener = null
            }
        }

        OalAlertDialog(
            onDismissRequest = { captureTarget = null; lastDetectedKey = null },
            title = { Text("Assign key to: ${target.label}") },
            text = {
                Column {
                    DialogKeyCaptureWindowHook()
                    Text("Press any physical button (steering wheel, remote, keyboard) now.")
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "The next key press will be mapped to ${target.label} (AA keycode ${target.aaKeycode}).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (lastDetectedKey != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "Detected: ${lastDetectedKey!!.second} (${lastDetectedKey!!.first})",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            },
            confirmButton = {
                if (lastDetectedKey != null) {
                    Button(onClick = {
                        val hwKey = lastDetectedKey!!.first
                        val newMap = currentMap.toMutableMap()
                        // Remove any existing mapping for this hardware key
                        newMap.keys.removeAll { it == hwKey }
                        newMap[hwKey] = target.aaKeycode
                        val json = org.json.JSONObject(newMap.mapKeys { it.key.toString() }).toString()
                        viewModel.updateKeyRemap(json)
                        captureTarget = null
                        lastDetectedKey = null
                    }) {
                        Text("Assign ${lastDetectedKey!!.second}")
                    }
                }
            },
            dismissButton = {
                Button(onClick = { captureTarget = null; lastDetectedKey = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
internal fun AudioTab(viewModel: SettingsViewModel, uiState: SettingsUiState, bindings: AudioSettingsBindings? = null) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = maxWidth >= 568.dp && LocalDensity.current.fontScale <= 1.2f
        val sidePadding = if (maxWidth >= 400.dp) 24.dp else 12.dp
        Column(Modifier.fillMaxSize().testTag("audioPanelScroll").verticalScroll(rememberScrollState())
            .padding(horizontal = sidePadding, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Audio setup", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            SettingsHelp("Changes save automatically. Some apply on the next call or connection.")
            val androidAuto: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.testTag("audioAndroidAutoPane"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Android Auto", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    AndroidAutoMicrophoneSettings(uiState.micSource, viewModel::updateMicSource)
                    SettingsGroup {
                        Text("Volume offsets", style = MaterialTheme.typography.titleMedium)
                        SettingsHelp("Applies on the next Android Auto connection. 0 is the default.")
                        VolumeOffsetSlider("Media", uiState.volumeOffsetMedia, viewModel::updateVolumeOffsetMedia)
                        VolumeOffsetSlider("Navigation", uiState.volumeOffsetNavigation, viewModel::updateVolumeOffsetNavigation)
                        VolumeOffsetSlider("Assistant / Speech", uiState.volumeOffsetAssistant, viewModel::updateVolumeOffsetAssistant)
                    }
                }
            }
            val carPlay: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.testTag("audioCarPlayPane"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("CarPlay", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    CarPlayMicrophoneSettings(bindings)
                    CarPlayHotspotAudioSettings(viewModel)
                    CarPlayCallSettings(bindings)
                }
            }
            if (split) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    androidAuto(Modifier.weight(1f))
                    carPlay(Modifier.weight(1.12f))
                }
            } else {
                androidAuto(Modifier.fillMaxWidth())
                HorizontalDivider()
                carPlay(Modifier.fillMaxWidth())
            }
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().testTag("audioSharedPane"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Shared", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                SettingsHelp("The vehicle Audio shortcut works with either projection type.")
                OutlinedButton(onClick = { bindings?.onOpenVehicleAudio?.invoke() }, enabled = bindings != null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("openVehicleAudio")) {
                    Text("Open OpenAutoLink in vehicle Audio")
                }
                if (bindings?.actionMessage?.isNotBlank() == true)
                    Text(bindings.actionMessage, modifier = Modifier.testTag("audioActionMessage"))
            }
        }
    }
}

@Composable
private fun VolumeOffsetSlider(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            val display = if (value >= 0) "+$value%" else "$value%"
            Text(
                display,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (value == 0) MaterialTheme.colorScheme.onSurfaceVariant
                       else MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = -100f..100f,
            steps = 19, // 10% increments
            modifier = Modifier.testTag("volumeOffset_$label"),
        )
    }
}

@Composable
private fun SettingRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Essential explanations stay visible with the control, including disabled controls. */
@Composable
internal fun SettingsHelp(
    text: String,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
) {
    Text(text, style = style, color = color, modifier = modifier)
}

@Composable
internal fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp)
    )
}

/**
 * Format inset values as readable text, showing only non-zero sides.
 */
private fun formatInsetLabel(top: Int, bottom: Int, left: Int, right: Int): String {
    val parts = mutableListOf<String>()
    if (top > 0) parts += "Top: ${top}px"
    if (bottom > 0) parts += "Bottom: ${bottom}px"
    if (left > 0) parts += "Left: ${left}px"
    if (right > 0) parts += "Right: ${right}px"
    return parts.joinToString(", ").ifEmpty { "No custom edges" }
}

/** Rare tuning only; prerequisites and ordinary setup stay outside this section. */
@Composable
internal fun AdvancedSettingsSection(
    title: String,
    tag: String,
    buttonModifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { expanded = !expanded }, modifier = buttonModifier.testTag(tag).then(Modifier.semantics { contentDescription = tag })) {
        Text(if (expanded) "Hide $title" else title)
    }
    if (expanded) content()
}

private val logLevelOptions = listOf("DEBUG", "INFO", "WARN", "ERROR")

@Composable
private fun DiagnosticsSettingsTab(
    viewModel: SettingsViewModel,
    uiState: SettingsUiState,
    onNavigateToDiagnostics: () -> Unit,
) {
    val contributionStatus by com.openautolink.app.diagnostics.EvContributionService.status.collectAsStateWithLifecycle()
    val contributionScope = rememberCoroutineScope()
    var reviewContribution by remember(viewModel) { mutableStateOf(false) }
    var contributionCheck by remember(viewModel) { mutableStateOf<Job?>(null) }
    var contributionMessage by remember(viewModel) { mutableStateOf<String?>(null) }
    DisposableEffect(viewModel) {
        onDispose { contributionCheck?.cancel() }
    }
    if (reviewContribution) {
        OalAlertDialog(
            onDismissRequest = { reviewContribution = false },
            title = { Text("Share expanded EV observations?") },
            text = {
                Text(
                    "Shares vehicle-reported battery energy and capacity (including how capacity was determined), " +
                        "temperatures when available, driving speed, distance and sample coverage, parked charging observations, " +
                        "and Android Auto forecasts that are not matched to trips or arrivals. Compact records use relative timing " +
                        "and hour buckets with a hashed vehicle-class label. No locations, destinations, VIN, device identifiers or general logs. " +
                        "After you agree in Park, the app checks your configured HTTPS upload address with your current upload token, " +
                        "without sending EV data. Your current choice stays in place if the receiver cannot be verified. " +
                        "Expanded sharing is bound to that address and token. Uploads require fresh vehicle Park, validated internet " +
                        "and idle projection. Turning contribution off deletes retained contribution files but keeps learned calibration.",
                )
            },
            dismissButton = { OutlinedButton(onClick = { reviewContribution = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    if (!reviewContribution || contributionCheck != null) return@Button
                    reviewContribution = false
                    contributionMessage = null
                    val check = contributionScope.launch(start = CoroutineStart.LAZY) {
                        try {
                            contributionMessage = viewModel.updateEvContributionConsent().message
                        } finally {
                            if (contributionCheck === coroutineContext[Job]) contributionCheck = null
                        }
                    }
                    contributionCheck = check
                    check.start()
                }) { Text("Agree and check receiver") }
            },
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        SectionHeader("Diagnostics")
        com.openautolink.app.diagnostics.live.LiveDiagnosticsSettings()

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "View structured logs and telemetry in the diagnostics dashboard.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Link to full diagnostics screen
        FilledTonalButton(
            onClick = onNavigateToDiagnostics,
            modifier = Modifier.testTag("openDiagnosticsButton"),
        ) {
            Icon(
                imageVector = Icons.Default.BugReport,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Open Diagnostics Dashboard")
        }

        Spacer(modifier = Modifier.height(24.dp))

        SectionHeader("File Logging")

        SettingsToggleRow(
            label = "Log to File",
            checked = uiState.fileLoggingEnabled,
            onCheckedChange = { viewModel.updateFileLoggingEnabled(it) },
            controlModifier = Modifier.testTag("fileLoggingToggle"),
        ) {
                Text("Log to File", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Write OAL diagnostic logs (transport, video, audio, sensors, " +
                        "navigation) to a file in openautolink/logs/. Recommended " +
                        "only for troubleshooting — turn off for best performance.",
                    style = MaterialTheme.typography.bodyMedium,
                )

        }

        SettingsToggleRow(
            label = "Always Log (maintainer)",
            checked = uiState.logPersistEnabled,
            onCheckedChange = { viewModel.updateLogPersistEnabled(it) },
            controlModifier = Modifier.testTag("logPersistToggle"),
        ) {
                Text("Always Log (maintainer)", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Automatically start file logging whenever the projection " +
                        "screen comes up, so a whole drive is captured without " +
                        "remembering to toggle it on. Persisted — stays on across " +
                        "drives and reconnects until turned off. Uses internal " +
                        "storage (no USB required). Recommended only for the " +
                        "maintainer capturing intermittent issues.",
                    style = MaterialTheme.typography.bodyMedium,
                )

        }

        SettingsToggleRow(
            label = "Always Log to USB",
            checked = uiState.fileLoggingAutoStartUsb,
            onCheckedChange = { viewModel.updateFileLoggingAutoStartUsb(it) },
            controlModifier = Modifier.testTag("fileLoggingAutoUsbToggle"),
        ) {
                Text("Always Log to USB", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Automatically start file logging whenever the app is running, " +
                        "but ONLY if a USB drive is mounted. No fallback to internal " +
                        "storage. Logging starts as soon as a stick is attached and " +
                        "stops when it's removed. Independent of the overlay record " +
                        "button \u2014 it can still be used to stop a session early.",
                    style = MaterialTheme.typography.bodyMedium,
                )

        }

        SettingsToggleRow(
            label = "Include Full Logcat",
            checked = uiState.logcatCaptureEnabled,
            onCheckedChange = { viewModel.updateLogcatCaptureEnabled(it) },
            controlModifier = Modifier.testTag("logcatCaptureToggle"),
        ) {
                Text("Include Full Logcat", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "On by default. Captures the full Android logcat for this " +
                        "app's process (native C++/JNI, AOSP framework, MediaCodec, " +
                        "AudioTrack, Binder, Surface) alongside the normal log, so " +
                        "every log upload includes it. This is the only way to see " +
                        "native and framework messages on a head unit, where adb is " +
                        "not available — app-freeze diagnoses come entirely from " +
                        "here.\n\n" +
                        "AAOS will not let apps read system-wide logs without root, " +
                        "so other apps and PowerManager events are still not " +
                        "included. Makes uploads noticeably larger; turn it off if " +
                        "you are not troubleshooting.",
                    style = MaterialTheme.typography.bodyMedium,
                )

        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Automatic compact EV contribution", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Off by default and separate from manual diagnostic uploads. Previous opt-ins do not authorize expanded sharing. " +
                        "Changing the receiver address or token may require a new opt-in. You can turn sharing off at any time.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (contributionCheck != null) {
                    Text("Checking your configured receiver…", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = {
                        contributionCheck?.cancel()
                        contributionCheck = null
                    }) { Text("Cancel receiver check") }
                } else if (uiState.evContributionConsent) {
                    OutlinedButton(onClick = { reviewContribution = true }) { Text("Review expanded sharing") }
                }
                contributionMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Text(
                    "Consent: ${if (contributionStatus.consentValid) "valid" else contributionStatus.consentInvalidReason}; " +
                        "retained=${contributionStatus.retainedCount}; last upload=${contributionStatus.lastUploadOutcome}; " +
                        "evicted=${contributionStatus.evictedCount}; quarantined=${contributionStatus.quarantinedCount}; " +
                        "upload stalled=${contributionStatus.uploadStalled}; delete=${contributionStatus.lastDeleteResult}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("evContributionStatus"),
                )
                Button(onClick = viewModel::deletePendingEvContributions) {
                    Text("Delete pending compact contributions")
                }
            }
            Switch(
                checked = uiState.evContributionConsent,
                enabled = uiState.evContributionConsent || contributionCheck == null,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        reviewContribution = true
                    } else {
                        contributionCheck?.cancel()
                        contributionCheck = null
                        contributionMessage = null
                        viewModel.disableEvContributionConsent()
                    }
                },
                modifier = Modifier.testTag("evContributionConsentToggle").semantics { contentDescription = "Automatic compact EV contribution" },
            )
        }

        // ── Log Upload (maintainer) ────────────────────────────────────
        // OFF by default. Uploads recent diagnostic logs to the maintainer's
        // own server. Only meant for the maintainer's own car + phones.
        SettingsToggleRow(
            label = "Upload Logs (maintainer)",
            checked = uiState.logUploadEnabled,
            onCheckedChange = { viewModel.updateLogUploadEnabled(it) },
            controlModifier = Modifier.testTag("logUploadToggle"),
        ) {
                Text("Upload Logs (maintainer)", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Off by default. When on, Upload Logs is available in the OAL " +
                        "controls menu; selecting it zips recent logs and POSTs " +
                        "them to your own server for analysis. Only enable on your own " +
                        "devices — it never affects other users.",
                    style = MaterialTheme.typography.bodyMedium,
                )

        }

        SettingsToggleRow(
            label = "Simulate Ignition Cycle (maintainer)",
            checked = uiState.simulateIgnitionButton,
            onCheckedChange = { viewModel.updateSimulateIgnitionButton(it) },
            controlModifier = Modifier.testTag("simulateIgnitionToggle"),
        ) {
                Text("Simulate Ignition Cycle (maintainer)", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Off by default. When on, Simulate ignition cycle is available " +
                        "in the OAL controls menu. Selecting it disconnects, drops the " +
                        "Bluetooth advertisement, waits 45 seconds, then brings it " +
                        "back.\n\n" +
                        "It cannot switch off the head unit's Bluetooth radio, so " +
                        "your phone's connection is never broken and it will not " +
                        "re-dial on its own the way it does after a real ignition " +
                        "cycle. Use it to test teardown and reconnection on the car " +
                        "side; a real ignition cycle is still the only full test.",
                    style = MaterialTheme.typography.bodyMedium,
                )

        }

        if (uiState.logUploadEnabled) {
            LocalEchoTextField(
                value = uiState.logUploadUrl,
                onValueChange = { viewModel.updateLogUploadUrl(it) },
                label = { Text("Upload URL") },
                placeholder = { Text("https://oal-logs.example.com/upload") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            // Disclosure is local to this field's composition, never saved or persisted.
            var uploadTokenVisible by remember { mutableStateOf(false) }
            LocalEchoTextField(
                value = uiState.logUploadToken,
                onValueChange = { viewModel.updateLogUploadToken(it) },
                label = { Text("Upload token") },
                singleLine = true,
                visualTransformation = if (uploadTokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { uploadTokenVisible = !uploadTokenVisible }) {
                        Icon(
                            imageVector = if (uploadTokenVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (uploadTokenVisible) "Hide upload token" else "Show upload token",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            LocalEchoTextField(
                value = uiState.logUploadDeviceLabel,
                onValueChange = { viewModel.updateLogUploadDeviceLabel(it) },
                label = { Text("Device label") },
                placeholder = { Text("Blazer Car") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        }
    }
}

/** Validate IPv4 address: 4 octets, each 0–255. */
private fun isValidIpv4(ip: String): Boolean {
    val parts = ip.split(".")
    if (parts.size != 4) return false
    return parts.all { part ->
        val n = part.toIntOrNull() ?: return false
        n in 0..255 && part == n.toString() // rejects leading zeros like "01"
    }
}
