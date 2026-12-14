package com.openautolink.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.openautolink.app.ui.diagnostics.DiagnosticsScreen
import com.openautolink.app.ui.projection.ProjectionScreen
import com.openautolink.app.ui.projection.ProjectionViewModel
import com.openautolink.app.ui.projection.ProjectionViewport
import com.openautolink.app.ui.settings.SettingsScreen
import com.openautolink.app.ui.settings.SettingsViewModel
import com.openautolink.app.ui.settings.CarPlaySafeEditor
import com.openautolink.app.ui.settings.applySettingsAndRestart
import com.openautolink.app.cluster.ClusterProjectionProtocol
import com.openautolink.app.session.SessionState
import kotlinx.coroutines.launch

object AppDestinations {
    const val PROJECTION = "projection"
    const val SETTINGS = "settings"
    const val DIAGNOSTICS = "diagnostics"
}

/** The exact callback shared by overlay and destination; persistence precedes every runtime action. */
@Composable
internal fun rememberProductionSettingsSaveAction(
    settingsViewModel: SettingsViewModel,
    projectionViewModel: ProjectionViewModel,
    commitClusterLayout: (suspend () -> Boolean)?,
    onBack: () -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        val receipt = com.openautolink.app.ui.settings.SettingsSaveTransaction.next()
        receipt.event("click", "received", "adapter=${commitClusterLayout != null}")
        // Navigation completion must return to Android Main even when persistence resumes on IO.
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate + receipt) {
            applySettingsAndRestart(
                {
                    // A missing adapter has never accepted a cluster edit: its entire pane is
                    // unavailable. Do not invent a successful layout acknowledgement or require
                    // the optional store for an ordinary-settings-only transaction. Once installed,
                    // the owner retains the adapter and every Save awaits its real commit.
                    settingsViewModel.commitSettings(commitClusterLayout)
                },
                {
                    receipt.event("reconnect_dispatch", "requested", "source=save kind=${if (projectionViewModel.carPlayState.value.selected) "CarPlay" else "AndroidAuto"}")
                    if (settingsViewModel.consumeWiredOnlySaveChange()) projectionViewModel.applySavedWiredOnlyPolicy()
                    else projectionViewModel.reconnectAfterSettingsSave(settingsViewModel::saveAndReconnect)
                },
                { onBack(); receipt.event("close", "completed") },
            )
        }
    }
}

/** Exact callback used by the rendered projection Reconnect menu, separate from committed Save. */
@Composable
internal fun rememberProductionProjectionReconnectAction(
    settingsViewModel: SettingsViewModel,
    projectionViewModel: ProjectionViewModel,
): () -> Unit = {
    com.openautolink.app.ui.settings.SettingsSaveTransaction.next().event("reconnect_dispatch", "requested", "source=menu commitsDraft=false")
    projectionViewModel.reconnectCurrentProjection(settingsViewModel::saveAndReconnect)
}

/** Production route: initialize the real binding only after the retained projection VM exists.
 * The host supplies preview admission explicitly; there is no disconnected/no-op default. */
@Composable
fun AppNavHost(
    clusterPreviewFactory: (android.content.Context, () -> Boolean) -> com.openautolink.app.cluster.ClusterCalibrationPreview,
    navController: NavHostController = rememberNavController(),
    secondaryOutputStatuses: kotlinx.coroutines.flow.StateFlow<Map<com.openautolink.app.secondary.SecondaryOutputId,
        com.openautolink.app.secondary.SecondaryOutputStatus>>? = null,
    announcementStore: com.openautolink.app.announcements.ReleaseAnnouncementStore? = null,
    announcementVersionCode: Int = com.openautolink.app.BuildConfig.VERSION_CODE,
    /** Only an established installation-lifecycle owner may authorize the wizard. */
    explicitFreshInstallAdmission: Boolean = false,
) {
    val projectionViewModel: ProjectionViewModel = viewModel()
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    // ProjectionViewModel initializes the actual process SessionManager before this lookup.
    val manager = remember(projectionViewModel) {
        requireNotNull(com.openautolink.app.session.SessionManager.instanceOrNull())
    }
    val preferences = remember(context) { com.openautolink.app.data.AppPreferences.getInstance(context) }
    val preview = remember(context, projectionViewModel, manager) {
        clusterPreviewFactory(context) {
            manager.sessionState.value == com.openautolink.app.session.SessionState.IDLE &&
                !projectionViewModel.carPlayState.value.selected && !projectionViewModel.carPlayState.value.busy
        }
    }
    var initializationError by remember { mutableStateOf<String?>(null) }
    val bindings = com.openautolink.app.ui.settings.rememberProductionClusterSettingsBinding(
        context, preferences, manager.sessionState, manager.clusterVideoStatus,
        projectionViewModel.carPlayState, preview,
        onInitializationError = { initializationError = it },
    )
    val secondarySource = com.openautolink.app.ui.settings.rememberProductionSecondaryDisplaysSource(context, secondaryOutputStatuses ?: manager.secondaryOutputStatuses)
    // Optional cluster loading must never replace the real projection/navigation tree.
    AppNavHost(clusterBindings = bindings, navController = navController,
        clusterInitializationError = initializationError, secondarySource = secondarySource,
        announcementStore = announcementStore, announcementVersionCode = announcementVersionCode,
        explicitFreshInstallAdmission = explicitFreshInstallAdmission)
}

@Composable
fun AppNavHost(
    clusterBindings: com.openautolink.app.ui.settings.ClusterSettingsBindings?,
    navController: NavHostController = rememberNavController(),
    clusterInitializationError: String? = null,
    secondarySource: com.openautolink.app.ui.settings.SecondaryDisplaysSource? = null,
    announcementStore: com.openautolink.app.announcements.ReleaseAnnouncementStore? = null,
    announcementVersionCode: Int = com.openautolink.app.BuildConfig.VERSION_CODE,
    /** Must be supplied only by the explicit install-age/migration owner; never infer from a missing preference. */
    explicitFreshInstallAdmission: Boolean = false,
) {
    // Share ViewModels across screens
    val settingsViewModel: SettingsViewModel = viewModel()
    val projectionViewModel: ProjectionViewModel = viewModel()
    val audioBindings = com.openautolink.app.ui.settings.rememberProductionAudioBindings(projectionViewModel::reconnectCarPlay)
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val onboardingPrefs = remember(appContext) { appContext.getSharedPreferences("oobe_state", android.content.Context.MODE_PRIVATE) }
    var showOnboarding by remember {
        mutableStateOf(OnboardingInstallPolicy.shouldShow(explicitFreshInstallAdmission, onboardingPrefs.getBoolean("complete", false)))
    }
    var onboardingEditor by remember { mutableStateOf<String?>(null) }
    val inventory = secondarySource?.inventory?.collectAsStateWithLifecycle()?.value
    val secondaryPrefs = settingsViewModel.secondaryPreferences.collectAsStateWithLifecycle().value
    val onboardingProjectionState by projectionViewModel.uiState.collectAsStateWithLifecycle()
    val onboardingCarPlayState by projectionViewModel.carPlayState.collectAsStateWithLifecycle()
    val onboardingIdle = onboardingProjectionState.sessionState == SessionState.IDLE && !onboardingCarPlayState.selected && !onboardingCarPlayState.busy
    val onboardingDisplay = inventory?.displays?.firstOrNull { it.reason == com.openautolink.app.secondary.SecondaryReason.NONE }
    val completeOnboarding = rememberProductionSettingsSaveAction(
        settingsViewModel, projectionViewModel, clusterBindings?.commitLayoutDraft,
        onBack = {
            onboardingPrefs.edit().putBoolean("complete", true).apply()
            showOnboarding = false
        },
    )
    val mediaActivity = androidx.compose.ui.platform.LocalContext.current as androidx.activity.ComponentActivity
    val mediaDiagnosticsViewModel = remember(mediaActivity) {
        androidx.lifecycle.ViewModelProvider(mediaActivity)[com.openautolink.app.ui.diagnostics.MediaDiagnosticsViewModel::class.java]
    }
    val microphoneBinding = remember(projectionViewModel, appContext) {
        com.openautolink.app.ui.diagnostics.MicrophoneDiagnosticBinding(
            appContext, projectionViewModel::microphoneDiagnosticEligible,
            appContext.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE),
            projectionViewModel::parkedMicrophoneDiagnosticEligible,
            projectionViewModel::stopProjectionForMicrophoneDiagnostic,
            projectionViewModel::returnFromMicrophoneDiagnostic,
            { projectionViewModel.diagnosticProjectionStatus },
        )
    }
    androidx.compose.runtime.DisposableEffect(microphoneBinding) {
        onDispose { microphoneBinding.close() }
    }

    // Both Settings roots observe the same typed owner/admission facts. Display prose is not
    // protocol intent, and a busy/selected CarPlay owner must never admit a physical grid.
    val projectionUiState by projectionViewModel.uiState.collectAsStateWithLifecycle()
    val carPlayState by projectionViewModel.carPlayState.collectAsStateWithLifecycle()
    val directionsProtocol = when {
        carPlayState.selected -> ClusterProjectionProtocol.CARPLAY
        projectionUiState.sessionState in setOf(SessionState.CONNECTING, SessionState.CONNECTED, SessionState.STREAMING) ->
            ClusterProjectionProtocol.ANDROID_AUTO
        else -> null
    }
    val directionsPreviewIdle = projectionUiState.sessionState == SessionState.IDLE &&
        !carPlayState.selected && !carPlayState.busy
    val activeProtocolStatus = if (carPlayState.selected) when {
        carPlayState.evidence.videoRendered && carPlayState.evidence.runtimeAuthenticated -> "CarPlay · video active"
        carPlayState.busy -> "CarPlay · connecting"
        else -> "CarPlay · stopped"
    } else null

    NavHost(
        navController = navController,
        startDestination = AppDestinations.PROJECTION
    ) {
            composable(AppDestinations.PROJECTION) {
            if (showOnboarding) {
                val showScreen = onboardingEditor == null
                Box(Modifier.fillMaxSize()) {
                    if (showScreen) {
                        OnboardingWizard(
                            viewModel = settingsViewModel,
                            onDone = completeOnboarding,
                            onOpenDirectionsEditor = { onboardingEditor = "directions" },
                            onOpenMainControlEditor = { onboardingEditor = "main" },
                        )
                    } else if (onboardingEditor == "main") {
                        com.openautolink.app.ui.settings.AndroidAutoControlAreaEditor(settingsViewModel) { onboardingEditor = null }
                    } else {
                        val display = onboardingDisplay
                        val pref = display?.let { secondaryPrefs?.outputs?.get(it.id)?.layout }
                        if (display != null && secondarySource != null) {
                            com.openautolink.app.ui.settings.SecondaryOutputLayoutEditor(
                                display, display, pref, enabled = onboardingIdle,
                                onStage = { layout -> settingsViewModel.updateSecondaryOutput(display.id) { it.copy(layout = layout) } },
                                onBack = { onboardingEditor = null }, projectionIdle = { onboardingIdle }, safeOnly = true,
                                previewContext = com.openautolink.app.ui.settings.DirectionsPreviewContext(
                                    if (onboardingCarPlayState.selected) ClusterProjectionProtocol.CARPLAY else ClusterProjectionProtocol.ANDROID_AUTO,
                                    currentConnection = !onboardingIdle),
                            )
                        } else {
                            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                                Text("Connect a driver display before editing its Directions area.")
                                TextButton(onClick = { onboardingEditor = null }) { Text("Back to setup") }
                            }
                        }
                    }
                }
                return@composable
            }
            val reconnectProjection = rememberProductionProjectionReconnectAction(settingsViewModel, projectionViewModel)

            var announcementSettings by remember { mutableStateOf(false) }
            var announcementControlAreaEditor by remember { mutableStateOf(false) }
            ProjectionScreen(
                viewModel = projectionViewModel,
                announcementStore = announcementStore,
                announcementVersionCode = announcementVersionCode,
                onAnnouncementOpenSettings = {
                    val action = com.openautolink.app.announcements.ReleaseAnnouncements
                        .forVersion(announcementVersionCode)?.action
                    announcementSettings = action ==
                        com.openautolink.app.announcements.ReleaseAnnouncementAction.SETTINGS
                    announcementControlAreaEditor = action ==
                        com.openautolink.app.announcements.ReleaseAnnouncementAction.CONTROL_AREA_EDITOR
                },
                onNavigateToSettings = {
                    // Legacy — no longer used, settings are an overlay now
                },
                onReconnect = reconnectProjection,
                settingsOverlay = { onBack, onShowDiagnostics, onCarPlaySafeEditor ->
                    androidx.compose.runtime.DisposableEffect(Unit) {
                        onDispose {
                            announcementSettings = false
                            announcementControlAreaEditor = false
                        }
                    }
                    SettingsScreen(
                        initialSecondaryDisplays = announcementSettings,
                        initialControlAreaEditor = announcementControlAreaEditor,
                        clusterBindings = clusterBindings,
                        clusterInitializationError = clusterInitializationError,
                        secondarySource = secondarySource,
                        viewModel = settingsViewModel,
                        audioBindings = audioBindings,
                        sessionState = projectionUiState.sessionState,
                        activeProtocolStatus = activeProtocolStatus,
                        activeDirectionsProtocol = directionsProtocol,
                        directionsPreviewIdle = directionsPreviewIdle,
                        onSaveAndConnect = rememberProductionSettingsSaveAction(settingsViewModel, projectionViewModel, clusterBindings?.commitLayoutDraft, onBack),
                        onBack = onBack,
                        onNavigateToDiagnostics = onShowDiagnostics,
                        onNavigateToCarPlaySafeAreaEditor = onCarPlaySafeEditor,
                    )
                },
                diagnosticsOverlay = { onBack ->
                    DiagnosticsScreen(onBack = onBack, microphoneController = microphoneBinding.controller, mediaViewModel = mediaDiagnosticsViewModel)
                },
                carPlaySafeEditorOverlay = { onBack ->
                    CarPlaySafeEditor(settingsViewModel, onBack)
                },
            )
        }
        // Ordinary settings destination has no projection Surface to borrow. Its owning
        // Activity/NavHost rectangle uses the identical viewport policy, outside SettingsScreen.
        composable(AppDestinations.SETTINGS) {
            val uiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
            var showCarPlaySafeEditor by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxSize()) {
                SettingsScreen(
                    clusterBindings = clusterBindings,
                    clusterInitializationError = clusterInitializationError,
                        secondarySource = secondarySource,
                        viewModel = settingsViewModel,
                    audioBindings = audioBindings,
                    sessionState = projectionUiState.sessionState,
                    activeProtocolStatus = activeProtocolStatus,
                    activeDirectionsProtocol = directionsProtocol,
                    directionsPreviewIdle = directionsPreviewIdle,
                    onBack = { navController.popBackStack() },
                    onSaveAndConnect = rememberProductionSettingsSaveAction(settingsViewModel, projectionViewModel, clusterBindings?.commitLayoutDraft) {
                        navController.popBackStack()
                    },
                    onNavigateToDiagnostics = { navController.navigate(AppDestinations.DIAGNOSTICS) },
                    onNavigateToCarPlaySafeAreaEditor = { showCarPlaySafeEditor = true },
                )
                if (showCarPlaySafeEditor) ProjectionViewport(uiState.displayMode) {
                    CarPlaySafeEditor(settingsViewModel) { showCarPlaySafeEditor = false }
                }
            }
        }
        composable(AppDestinations.DIAGNOSTICS) {
            DiagnosticsScreen(onBack = { navController.popBackStack() }, microphoneController = microphoneBinding.controller, mediaViewModel = mediaDiagnosticsViewModel)
        }
    }
}
