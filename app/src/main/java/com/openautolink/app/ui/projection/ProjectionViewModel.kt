package com.openautolink.app.ui.projection

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.openautolink.app.audio.AudioStats
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.data.KnownPhone
import com.openautolink.app.data.KnownPhonesStore
import com.openautolink.app.input.KeyRemapParser
import com.openautolink.app.input.SteeringWheelController
import com.openautolink.app.input.TouchForwarder
import com.openautolink.app.input.TouchForwarderImpl
import com.openautolink.app.input.TouchCoordinateSpace
import com.openautolink.app.navigation.ManeuverState
import com.openautolink.app.session.SessionManager
import com.openautolink.app.session.SessionState
import com.openautolink.app.video.VideoStats
import com.openautolink.app.diagnostics.OalLog
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.app.diagnostics.FileLogWriter
import com.openautolink.app.diagnostics.LogUploader
import com.openautolink.app.diagnostics.UploadFailureCode
import com.openautolink.app.diagnostics.UploadResult
import com.openautolink.app.diagnostics.LogcatCapture
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.openautolink.app.carplay.CARPLAY_IAP2_PHONE_UUID
import com.openautolink.app.transport.bluetooth.AaWirelessBtControl
import com.openautolink.app.transport.bluetooth.GmConnectedPhoneSource
import com.openautolink.app.transport.bluetooth.VehiclePhoneHandoffState
import com.openautolink.app.transport.bluetooth.VehiclePhoneWppGate

data class ProjectionUiState(
    val androidAutoEnabled: Boolean = true,
    val showWirelessStartupChoice: Boolean = false,
    val preparingWirelessCarPlay: Boolean = false,
    val sessionState: SessionState = SessionState.IDLE,
    val statusMessage: String = "Ready",
    val phoneName: String? = null,
    val videoStats: VideoStats = VideoStats(),
    val audioStats: AudioStats = AudioStats(),
    val showStats: Boolean = false,
    val maneuver: ManeuverState? = null,
    val phoneBatteryLevel: Int? = null,
    val phoneBatteryCritical: Boolean = false,
    val voiceSessionActive: Boolean = false,
    val phoneSignalStrength: Int? = null,
    val wifiFrequencyMhz: Int = 0,
    val displayMode: String = AppPreferences.DEFAULT_DISPLAY_MODE,
    val safeAreaTop: Int = AppPreferences.DEFAULT_SAFE_AREA_TOP,
    val safeAreaBottom: Int = AppPreferences.DEFAULT_SAFE_AREA_BOTTOM,
    val safeAreaLeft: Int = AppPreferences.DEFAULT_SAFE_AREA_LEFT,
    val safeAreaRight: Int = AppPreferences.DEFAULT_SAFE_AREA_RIGHT,
    val videoScalingMode: String = AppPreferences.DEFAULT_VIDEO_SCALING_MODE,
    val aaPixelAspect: Int = -1,
    val aaDpi: Int = 160,
    /** Base density calculated from the saved resolution.
     *  Native auto negotiation derives the actual density independently for
     *  every advertised tier. 0 until the first session is built. */
    val effectiveDpi: Int = 0,
    val aaWidthMargin: Int = 0,
    val aaHeightMargin: Int = 0,
    val aaAutoMargins: Boolean = AppPreferences.DEFAULT_AA_AUTO_MARGINS,
    val fileLoggingActive: Boolean = false,
    val fileLoggingPath: String? = null,
    val fileLoggingEnabled: Boolean = false,
    val uploadEnabled: Boolean = false,
    val uploadState: LogUploadState = LogUploadState.IDLE,
    val uploadStatusMessage: String? = null,
    /**
     * Non-zero while the session is retrying after a drop.
     *
     * The idle screen showed a bare "Disconnected", which reads as "gave up"
     * when the app is in fact retrying every few seconds — exactly the state the
     * car sits in after an ignition cycle while it waits for the phone.
     */
    val reconnectAttempt: Int = 0,
    val alwaysInPark: Boolean = AppPreferences.DEFAULT_ALWAYS_IN_PARK,
    /** Shows the floating "simulate ignition cycle" button. Maintainer tool. */
    val simulateIgnitionButton: Boolean = false,
    /** Visibility of the user-configurable floating controls. */
    val overlayStatsButton: Boolean = AppPreferences.DEFAULT_OVERLAY_STATS_BUTTON,
    val overlayPhoneSwitchButton: Boolean = AppPreferences.DEFAULT_OVERLAY_PHONE_SWITCH_BUTTON,
    val overlayReconnectButton: Boolean = AppPreferences.DEFAULT_OVERLAY_RECONNECT_BUTTON,
)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class ProjectionViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "ProjectionViewModel"
        private const val GM_PHONE_WAITING = "Waiting for a wireless phone"
    }

    private val preferences = AppPreferences.getInstance(application)
    private val alwaysInPark = preferences.alwaysInPark
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppPreferences.DEFAULT_ALWAYS_IN_PARK)
    private val knownPhonesStore = KnownPhonesStore(preferences)
    private val audioManager = application.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivityManager = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val sessionManager = SessionManager.getInstance(viewModelScope, application, audioManager)
    private val _carPlayState = MutableStateFlow(com.openautolink.app.carplay.CarPlayUiState())
    private val carPlayAttemptEpoch = java.util.concurrent.atomic.AtomicLong()
    val carPlayState = _carPlayState.asStateFlow()
    /** Actual optional output receipts; host/phone/decoded/presented remain separate. */
    val carPlayClusterStatus = carPlayState.map { it.cluster }
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.openautolink.app.carplay.CarPlayClusterStatus())
    val clusterStatus: StateFlow<com.openautolink.app.cluster.ClusterProjectionStatus> =
        combine(carPlayState, sessionManager.clusterVideoStatus) { carPlay, androidAuto ->
            if (carPlay.selected) carPlay.cluster.output else androidAuto
        }.stateIn(viewModelScope, SharingStarted.Eagerly, com.openautolink.app.cluster.ClusterProjectionStatus())
    val carPlayEnabled: StateFlow<Boolean> = preferences.effectiveCarPlaySettings.map { it.enabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    private val carPlaySurface = MutableStateFlow<Surface?>(null)
    private val _carPlayDisplay = MutableStateFlow(com.openautolink.carplaylab.media.CarPlayDisplayPreferences())
    val carPlayDisplay = _carPlayDisplay.asStateFlow()
    @Volatile private var usbCarPlayRuntime: com.openautolink.app.carplay.OalUsbCarPlayRuntime? = null
    private var unifiedUsbManager: com.openautolink.app.transport.usb.UsbConnectionManager? = null
    private val usbConsent = com.openautolink.app.carplay.UsbHotPlugConsent()
    private val usbHandoff = com.openautolink.app.carplay.UsbProjectionHandoff { stage ->
        OalLog.i(TAG, "USB handoff stage=${stage.name}")
        DiagnosticLog.i("usb_handoff", "stage=${stage.name}")
    }
    val usbSwitchFailure = usbHandoff.failure
    private val usbCaptureClaims = mutableListOf<com.shilapi.xcertplay.media.MicrophoneCaptureFence.Lease>()
    private fun releaseUsbCaptureClaims() { usbCaptureClaims.forEach { it.release() }; usbCaptureClaims.clear() }
    private val usbDispatchMutex = kotlinx.coroutines.sync.Mutex()
    private val usbDispatchEpoch = java.util.concurrent.atomic.AtomicLong()

    @Volatile private var carPlayRuntime: com.openautolink.app.carplay.OalCarPlayRuntime? = null
    private val carPlayCoordinator = com.openautolink.app.carplay.CarPlayCoordinator(
        sessionLeases = com.openautolink.app.carplay.CarPlaySessionLeases.forContext(application),
        mediaLeases = com.openautolink.app.carplay.CarPlayHostMediaLeaseSource.forContext(application),
        retireAndroidAuto = {
            kotlinx.coroutines.runBlocking {
                // Stop and await the advertiser BEFORE SessionManager clears its WPP owner.
                com.openautolink.app.transport.bluetooth.AaWirelessBtControl.retireForCarPlay()
                sessionManager.stop()
            }
            DiagnosticLog.i("carplay", "AA resource retirement acknowledged; CarPlay admission reserved")
        },
        cancelRetainedClusterHost = { com.openautolink.app.secondary.SecondaryOutputRuntime.get(application).cancelRetainedHost() },
        captureRetainedClusterHostCancellation = {
            com.openautolink.app.secondary.SecondaryOutputRuntime.get(application).captureRetainedHostCancellation()
        },
        retireAndroidAutoRetainingHost = {
            kotlinx.coroutines.runBlocking {
                com.openautolink.app.transport.bluetooth.AaWirelessBtControl.retireForCarPlay()
                sessionManager.stopForExplicitReconnect()
            }
        },
        retireAndroidAutoIfAdmitted = { admitted ->
            kotlinx.coroutines.runBlocking {
                var advertiser: com.openautolink.app.transport.bluetooth.AaWirelessBtServer? = null
                val stopped = sessionManager.stopForAutomaticCarPlay {
                    if (!admitted()) false else {
                        advertiser = AaWirelessBtControl.currentAdvertiserForAutomaticRetirement()
                        admitted()
                    }
                }
                // No side effect before the lifecycle-locked admission. After that
                // commit wait for the old advertiser outside the session mutex.
                if (stopped) {
                    advertiser?.stopAndAwait()
                    AaWirelessBtControl.retireForCarPlay()
                }
                stopped
            }
        },
        onState = { state ->
            val previous = _carPlayState.value
            if (state.busy && !previous.busy) carPlayAttemptEpoch.incrementAndGet()
            _carPlayState.value = state
            if (previous.status != state.status) DiagnosticLog.i("carplay", state.status)
        },
    )

    init {
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                carPlayCoordinator.refreshTelemetry()
            }
        }
    }

    private val projectionLaunchPolicy = ProjectionLaunchPolicy()
    private val driveChoice = WirelessDriveChoice.process
    private val startupChoice = MutableStateFlow<WirelessDriveChoice.Prompt?>(null)
    private val preparingWirelessCarPlay = MutableStateFlow(false)
    private val preparedCarPlayJob = java.util.concurrent.atomic.AtomicReference<Job?>()
    private val wirelessCommandEpoch = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var phoneSwitchInFlight = false // Main thread writer
    @Volatile private var phoneSwitchRetiring = false

    private fun permitsWireless(phone: WirelessDriveChoice.Phone): Boolean {
        val epoch = com.openautolink.app.input.IgnitionMonitor.gmProjectionEpoch().generation
        return !phoneSwitchRetiring &&
            (phone != WirelessDriveChoice.Phone.CARPLAY || !driveChoice.blocksCarPlayReclaim(epoch, SystemClock.elapsedRealtime())) &&
            driveChoice.permits(epoch, preferences.projectionConnectionPolicy.state.value.askForWirelessProtocol, phone)
    }

    private fun parkedForWirelessChoice(): Boolean =
        alwaysInPark.value ||
            !getApplication<Application>().packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE) ||
            com.openautolink.app.input.IgnitionMonitor.isConfirmedParked()

    private fun refreshWirelessStartupChoice() {
        val power = com.openautolink.app.input.IgnitionMonitor
        val idle = !power.isOffOrLocked() && parkedForWirelessChoice() && !gmPhoneHandoffBlocked() &&
            !_carPlayState.value.selected && sessionManager.sessionState.value == SessionState.IDLE
        val policy = preferences.projectionConnectionPolicy.state.value
        startupChoice.value = driveChoice.offer(power.gmProjectionEpoch().generation,
            policy.askForWirelessProtocol, idle && policy.wirelessAllowed)
    }

    private fun selectWirelessPhone(phone: WirelessDriveChoice.Phone) {
        driveChoice.selectExplicitly(com.openautolink.app.input.IgnitionMonitor.gmProjectionEpoch().generation, phone)
        startupChoice.value = null
        preparedCarPlayJob.getAndSet(null)?.cancel()
        preparingWirelessCarPlay.value = false
    }

    @Suppress("MissingPermission")
    private suspend fun automaticCarPlayPhoneCandidates(
        saved: com.openautolink.app.data.CarPlaySettings,
    ): List<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val app = getApplication<Application>()
        val adapter = app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            ?: return@withContext emptyList()
        val paired = runCatching {
            adapter.bondedDevices.orEmpty().map { device ->
                val cached = device.uuids?.takeIf { it.isNotEmpty() }
                com.openautolink.app.data.CarPlayPairedPhone(device.address, device.name.orEmpty(),
                    cached?.any { parcel ->
                        parcel.uuid.toString().equals(CARPLAY_IAP2_PHONE_UUID, ignoreCase = true)
                    })
            }
        }.getOrElse { emptyList() }
        com.openautolink.app.data.CarPlayPhoneSelectionPolicy.ordered(saved.phoneAddress, paired)
    }

    @Suppress("MissingPermission")
    private fun carPlayPeerBonded(address: String): Boolean = runCatching {
        getApplication<Application>().getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            ?.bondedDevices?.any { it.address.equals(address, ignoreCase = true) } == true
    }.getOrDefault(false)

    /** Independent exact-device preparation. Only one qualified bond is dialed at a time. */
    private fun queueWirelessCarPlay(
        saved: com.openautolink.app.data.CarPlaySettings,
        quietStartupFailure: Boolean = false,
        requiredPeer: String? = null,
        onPreparationComplete: (admitted: Boolean) -> Unit = {},
        stillRequested: () -> Boolean = { true },
    ): Boolean {
        val power = com.openautolink.app.input.IgnitionMonitor
        val epoch = power.gmProjectionEpoch().generation
        val usbEpoch = usbPolicyEpoch.get()
        val command = wirelessCommandEpoch.get()
        val previousCarPlay = carPlayAttemptEpoch.get()
        val policy = preferences.projectionConnectionPolicy
        val ticket = policy.wirelessTicket()
        fun live() = stillRequested() && power.gmProjectionEpoch().generation == epoch && !power.isOffOrLocked() &&
            usbPolicyEpoch.get() == usbEpoch && wirelessCommandEpoch.get() == command && policy.admits(ticket) &&
            permitsWireless(WirelessDriveChoice.Phone.CARPLAY) && !gmPhoneHandoffBlocked()
        fun matchesRequiredPeer(address: String) = requiredPeer == null || address.equals(requiredPeer, ignoreCase = true)
        fun peerAllowed(address: String) = matchesRequiredPeer(address) &&
            allowsSwitchPeer(WirelessDriveChoice.Phone.CARPLAY, address) && carPlayPeerBonded(address)
        if (_carPlayState.value.selected || carPlayWakeBlockedByAnotherOwner() ||
            !live() || preparedCarPlayJob.get() != null) return false
        var admitted = false
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var prepared: com.openautolink.app.carplay.CarPlayStartupLink? = null
            try {
                preparingWirelessCarPlay.value = true
                val candidates = requiredPeer?.let(::listOf) ?: automaticCarPlayPhoneCandidates(saved)
                if (candidates.isEmpty() || !live()) return@launch
                prepared = com.openautolink.app.carplay.CarPlayStartupLink.openFirst(
                    getApplication(), candidates, peerAllowed = ::peerAllowed, isCurrent = ::live)
                val link = prepared ?: return@launch
                val ordered = (listOf(link.peerAddress) + candidates).distinct()
                usbDispatchMutex.withLock {
                    if (live() && carPlayAttemptEpoch.get() == previousCarPlay && !_carPlayState.value.selected &&
                        preferences.effectiveCarPlaySettings.first() == saved && live() && peerAllowed(link.peerAddress) &&
                        connectSavedWirelessCarPlay(saved, stillRequested = ::live,
                            preparedStartupLink = link, phoneCandidates = ordered,
                            additionalPeerAdmission = ::matchesRequiredPeer,
                            quietStartupFailure = quietStartupFailure)) {
                        prepared = null
                        admitted = true
                    }
                }
            } finally { prepared?.close() }
        }
        if (!preparedCarPlayJob.compareAndSet(null, job)) { job.cancel(); return false }
        job.invokeOnCompletion {
            if (preparedCarPlayJob.compareAndSet(job, null)) preparingWirelessCarPlay.value = false
            onPreparationComplete(admitted)
        }
        job.start()
        return true
    }
    private val _carPlayStartupGuidance = MutableStateFlow<String?>(null)
    val carPlayStartupGuidance = _carPlayStartupGuidance.asStateFlow()
    internal fun isGmPhoneWaiting(guidance: String?): Boolean = guidance == GM_PHONE_WAITING
    private val savedIphoneAddress = preferences.effectiveCarPlaySettings
        .map { saved -> saved.phoneAddress.takeIf { saved.enabled && saved.connectionMode == "wireless" && it.isNotBlank() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val wirelessCarPlayConfigured = preferences.effectiveCarPlaySettings
        .map { it.enabled && it.connectionMode == "wireless" }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val carPlayIgnitionRestart = CarPlayIgnitionRestartPolicy()
    private val carPlayWakeJob = java.util.concurrent.atomic.AtomicReference<Job?>()
    private val _carPlayWakeReconnect = MutableStateFlow(false)
    val carPlayWakeReconnect = _carPlayWakeReconnect.asStateFlow()
    private val gmPhones = (application as? com.openautolink.app.OalApplication)?.gmConnectedPhoneSource
    val savedWirelessIphoneAvailable = combine(wirelessCarPlayConfigured,
        com.openautolink.app.input.IgnitionMonitor.ignitionState,
    ) { configured, raw ->
        configured && raw != 1 && raw != 2
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private val gmFollowOwner = Any()
    private val gmFollowEpoch = java.util.concurrent.atomic.AtomicLong()
    private var gmFollowJob: Job? = null
    @Volatile private var gmFollowBound = false
    @Volatile private var gmFollowPaused = false
    @Volatile private var gmForceAndroidAuto = false
    @Volatile private var gmReturnRequested = false
    private var gmRetry: VehiclePhoneHandoffState? = null
    private var gmLastCarPlayRevision: Long? = null
    private var gmNextWppAt = 0L
    private val gmUnavailableSnapshot = VehiclePhoneHandoffState()

    private fun shouldFollowGmPhone(aaTransport: String): Boolean {
        val aaEnabled = preferences.projectionConnectionPolicy.androidAutoAllowed
        return GmProjectionCommands.observesGmHandoff(
            gmPhonesAvailable = gmPhones != null,
            wppTransport = aaEnabled && aaTransport == AppPreferences.DIRECT_TRANSPORT_WPP,
        )
    }

    /** One automatic attempt per retained ViewModel, using disk-backed preferences, not UI seeds. */
    fun startProjectionOnce() {
        viewModelScope.launch {
            preferences.projectionConnectionPolicy.state.first { it.loaded }
            val saved = preferences.effectiveCarPlaySettings.first()
            val aaNormalTransport = preferences.effectiveDirectTransport.first()
            startUnifiedUsb()
            gmPhones?.let(::ensureGmPhoneHandoff)
            val ignition = com.openautolink.app.input.IgnitionMonitor
            val ignitionEpoch = ignition.gmProjectionEpoch().generation
            val wirelessCarPlay = usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode)
            _carPlayAutomaticResolution.value = saved.usesWindowGeometry
            val issue = if (wirelessCarPlay) saved.videoError() ?: carPlayStartupIssue(saved) else null
            if (wirelessCarPlay && issue == null) _carPlayDisplay.value = saved.displayRequest()
            val ignitionOff = ignition.isOffOrLocked()
            if (usbOverrideGeneration != null) return@launch
            if (preferences.projectionConnectionPolicy.state.value.askForWirelessProtocol) {
                refreshWirelessStartupChoice()
                return@launch
            }
            projectionLaunchPolicy.request(wirelessCarPlay, issue == null, ignitionOff,
                connectAndroidAuto = { if (aaNormalTransport != AppPreferences.DIRECT_TRANSPORT_USB) connect() },
                connectCarPlay = { launch ->
                    _carPlayStartupGuidance.value = null
                    if (preferences.projectionConnectionPolicy.androidAutoAllowed && aaNormalTransport != AppPreferences.DIRECT_TRANSPORT_USB) {
                        connect()
                        queueWirelessCarPlay(saved) { projectionLaunchPolicy.isCurrent(launch) }
                    } else startSavedCarPlayForLaunch(launch, saved, ignitionEpoch)
                },
                showSetup = {
                    _carPlayStartupGuidance.value = issue ?: "CarPlay is paused while ignition is off. Retry when the car is ready."
                    if (!ignitionOff && aaNormalTransport != AppPreferences.DIRECT_TRANSPORT_USB) connect()
                },
            )
        }
    }

    /** A cold CarPlay-only launch may have arrived in the middle of an OEM or projected call. */
    private fun startSavedCarPlayForLaunch(
        launch: ProjectionLaunchPolicy.CarPlayLaunch,
        saved: com.openautolink.app.data.CarPlaySettings,
        ignitionEpoch: Long,
    ) {
        val ignition = com.openautolink.app.input.IgnitionMonitor
        val previousAttempt = carPlayAttemptEpoch.get()
        val usbEpoch = usbPolicyEpoch.get()
        val connectionPolicy = preferences.projectionConnectionPolicy
        val wirelessTicket = connectionPolicy.wirelessTicket()
        val aaPolicy = connectionPolicy.state.value
        fun current() = projectionLaunchPolicy.isCurrent(launch) && !ignition.isOffOrLocked() &&
            ignition.gmProjectionEpoch().generation == ignitionEpoch && usbPolicyEpoch.get() == usbEpoch &&
            connectionPolicy.admits(wirelessTicket) && connectionPolicy.state.value.androidAutoRevision == aaPolicy.androidAutoRevision
        fun unclaimed() = current() && carPlayAttemptEpoch.get() == previousAttempt && !_carPlayState.value.selected
        suspend fun configured() = unclaimed() && preferences.effectiveCarPlaySettings.first() == saved && unclaimed()
        fun blocked() = gmPhoneHandoffBlocked() || sessionManager.sessionState.value != SessionState.IDLE ||
            sessionManager.admittedWppPeer() != null

        viewModelScope.launch {
            val deferred = !aaPolicy.androidAutoAllowed && blocked()
            suspend fun start(): Unit = usbDispatchMutex.withLock {
                fun eligible() = unclaimed() && !blocked() &&
                    (!deferred || ignition.gmProjectionEpoch().permits(ignitionEpoch))
                if (!eligible() || !configured()) return@withLock
                if (deferred && (!prepareCarPlayStart(saved) || !configured())) return@withLock
                currentCoroutineContext().ensureActive()
                if (eligible()) connectSavedWirelessCarPlay(saved, stillRequested = {
                    current() && (!deferred || ignition.gmProjectionEpoch().permits(ignitionEpoch))
                })
            }
            if (deferred) {
                projectionLaunchPolicy.awaitUnblocked(launch,
                    eligible = ::configured,
                    blocked = { blocked() || !ignition.gmProjectionEpoch().permits(ignitionEpoch) },
                    onReady = ::start)
            } else start()
        }
    }

    private fun ensureGmPhoneHandoff(source: GmConnectedPhoneSource) {
        if (gmFollowJob != null) return
        gmFollowJob = viewModelScope.launch {
            var waitingSince: Long? = null
            var lastWaitingSnapshot: VehiclePhoneHandoffState? = null
            while (true) {
                val saved = preferences.effectiveCarPlaySettings.first()
                val following = shouldFollowGmPhone(preferences.effectiveDirectTransport.first()) &&
                    preferences.projectionConnectionPolicy.wirelessAllowed
                if (following != gmFollowBound) {
                    gmFollowBound = following
                    gmFollowEpoch.incrementAndGet()
                    if (following) source.bindWppGate(VehiclePhoneWppGate.process, gmFollowOwner) { !gmFollowPaused }
                    else {
                        VehiclePhoneWppGate.process.clear(gmFollowOwner)
                        gmLastCarPlayRevision = null
                        gmReturnRequested = false
                        gmForceAndroidAuto = false
                        gmRetry = null
                        if (_carPlayStartupGuidance.value == GM_PHONE_WAITING) _carPlayStartupGuidance.value = null
                    }
                }
                if (!source.ignitionOn) {
                    gmLastCarPlayRevision = null; gmNextWppAt = 0L
                    gmRetry = null
                }
                if (following && !gmFollowPaused && source.ignitionOn && gmReturnRequested) {
                    try { applyGmReturnToAndroidAuto() }
                    catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                        OalLog.w(TAG, "GM Return: previous CarPlay retirement not acknowledged")
                    }
                }
                if (following && !gmFollowPaused && source.ignitionOn && !gmReturnRequested) {
                    val receipt = source.selectionForProjection() ?: gmUnavailableSnapshot
                    if (gmRetry !== receipt) gmRetry = null
                    val selected = receipt.single()
                    if (selected != null && source.canRead()) {
                        if (_carPlayStartupGuidance.value == GM_PHONE_WAITING) _carPlayStartupGuidance.value = null
                        try {
                            applyGmPhoneHandoff(source, receipt, selected, saved)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            // Failed retirement is an ownership barrier, never a successor start.
                            if (cancelled !is kotlinx.coroutines.TimeoutCancellationException) throw cancelled
                            OalLog.w(TAG, "GM phone handoff: previous projection retirement not acknowledged")
                        } catch (_: Exception) {
                            OalLog.w(TAG, "GM phone handoff: previous projection or new startup unavailable")
                        }
                        waitingSince = null
                    } else if (!_carPlayState.value.selected && sessionManager.sessionState.value == SessionState.IDLE) {
                        val now = SystemClock.elapsedRealtime()
                        if (receipt !== lastWaitingSnapshot) { waitingSince = now; lastWaitingSnapshot = receipt }
                        val beginning = waitingSince ?: now.also { waitingSince = it }
                        if (now - beginning >= 5_000L) _carPlayStartupGuidance.value = GM_PHONE_WAITING
                        if (now >= gmNextWppAt && permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO) && !gmPhoneHandoffBlocked() &&
                            preferences.projectionConnectionPolicy.wirelessAllowed && !sessionManager.hasCurrentWppOwner()) {
                            gmNextWppAt = now + 5_000L
                            OalLog.i(TAG, "GM phone handoff: no current HFP receipt; keeping bonded WPP listener available")
                            connectForWppRearm(source = "gm-handoff")
                        }
                    }
                } else {
                    waitingSince = null
                    lastWaitingSnapshot = null
                }
                kotlinx.coroutines.delay(750)
            }
        }
    }

    internal fun usbOwnsProjection(): Boolean = usbOverrideGeneration != null || usbCarPlayRuntime != null ||
        sessionManager.externalUsbTransport || (!_carPlayState.value.selected &&
            sessionManager.sessionState.value.let { it == SessionState.CONNECTING || it == SessionState.CONNECTED || it == SessionState.STREAMING } &&
            sessionManager.transportMode.value == AppPreferences.DIRECT_TRANSPORT_USB)

    internal fun canSwitchWirelessPhone(): Boolean = !usbOwnsProjection() && !gmPhoneHandoffBlocked() &&
        parkedForWirelessChoice() && !com.openautolink.app.input.IgnitionMonitor.isOffOrLocked() &&
        preferences.projectionConnectionPolicy.wirelessAllowed

    private fun allowsSwitchPeer(phone: WirelessDriveChoice.Phone, address: String): Boolean =
        driveChoice.permitsPeer(com.openautolink.app.input.IgnitionMonitor.gmProjectionEpoch().generation,
            phone, address, SystemClock.elapsedRealtime())

    /** Retire what the user saw at the tap, then open the OEM chooser without a second OAL picker. */
    fun switchViaVehiclePhones(stillParked: () -> Boolean, openPhoneSettings: () -> Boolean, onFailure: (String) -> Unit) {
        if (phoneSwitchInFlight) return
        if (!stillParked() || !canSwitchWirelessPhone()) {
            onFailure("Park and end any active call before switching phones.")
            return
        }
        val power = com.openautolink.app.input.IgnitionMonitor
        val drive = power.gmProjectionEpoch().generation
        val usbEpoch = usbPolicyEpoch.get()
        val policy = preferences.projectionConnectionPolicy
        val ticket = policy.wirelessTicket()
        val command = wirelessCommandEpoch.incrementAndGet()
        val aa = sessionManager.projectionOwnerReceipt()
        val carPlay = carPlayCoordinator.ownerReceipt()
        val outgoing = if (carPlay.selected) null // AirPlay trust does not identify a Bluetooth peer.
            else sessionManager.admittedWppPeer()?.address?.let { WirelessDriveChoice.Phone.ANDROID_AUTO to it }
        fun stillRequested() = command == wirelessCommandEpoch.get() && usbEpoch == usbPolicyEpoch.get() &&
            drive == power.gmProjectionEpoch().generation && policy.admits(ticket)
        fun current() = stillRequested() && canSwitchWirelessPhone()
        phoneSwitchInFlight = true
        viewModelScope.launch {
            val failure = "Projection couldn’t disconnect. Try Switch phone again."
            var launchForeground: Long? = null
            var reverseForeground: Long? = null
            var reverseHold: WirelessDriveChoice.CarPlayReclaimHold? = null
            try {
                val switched = usbDispatchMutex.withLock {
                    val saved = preferences.effectiveCarPlaySettings.first()
                    val transport = preferences.effectiveDirectTransport.first()
                    val wirelessEnabled = saved.enabled && saved.connectionMode == "wireless" ||
                        policy.androidAutoAllowed && transport != AppPreferences.DIRECT_TRANSPORT_USB
                    fun mayStop() = current() && aa.matches(sessionManager.projectionOwnerReceipt())
                    if (!wirelessEnabled || !stillParked() || !mayStop() || !carPlayCoordinator.isCurrent(carPlay)) return@withLock false
                    phoneSwitchRetiring = true
                    preparedCarPlayJob.getAndSet(null)?.cancel()
                    preparingWirelessCarPlay.value = false
                    projectionLaunchPolicy.suppress()
                    cancelCarPlayWakeRestart(suppressUntilRequested = false)
                    val retired = if (carPlay.selected) {
                        kotlinx.coroutines.withTimeout(15_000) {
                            kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { result ->
                                if (!carPlayCoordinator.returnFromOwnerReceipt(carPlay, ::mayStop) {
                                    if (result.isActive) result.resumeWith(Result.success(true))
                                }) result.resumeWith(Result.success(false))
                            }
                        }
                    } else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        sessionManager.stopIfAdmitted { mayStop() && carPlayCoordinator.isCurrent(carPlay) }
                    }
                    if (!retired) return@withLock false
                    carPlayRuntime = null
                    synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                    if (!current() || !stillParked()) return@withLock false
                    driveChoice.useCarPhoneSettings(drive, outgoing, SystemClock.elapsedRealtime())
                    startupChoice.value = null
                    _showPhoneChooser.value = false
                    _carPlayStartupGuidance.value = null
                    invalidateGmHandoffOffer()
                    gmFollowPaused = false; gmForceAndroidAuto = false; gmReturnRequested = false; gmRetry = null
                    gmLastCarPlayRevision = null; gmNextWppAt = 0L
                    OalLog.i(TAG, "Manual phone switch: old projection released; opening vehicle phone settings")
                    // This fallback is for a retired wireless AA peer, not an instruction to
                    // replace an existing CarPlay owner or infer which phone the OEM selected.
                    val foreground = com.openautolink.app.carplay.CarPlayForegroundVisibility.generation()
                    if (openPhoneSettings()) {
                        if (outgoing != null && saved.enabled && saved.connectionMode == "wireless") launchForeground = foreground
                        if (carPlay.selected && policy.androidAutoAllowed && transport == AppPreferences.DIRECT_TRANSPORT_WPP) {
                            reverseForeground = foreground
                            reverseHold = driveChoice.holdCarPlayForAndroidAuto(drive, SystemClock.elapsedRealtime())
                            OalLog.i(TAG, "Manual phone switch: keeping Android Auto available before CarPlay fallback")
                        }
                    }
                    true
                }
                phoneSwitchRetiring = false
                if (!switched) { onFailure(failure); return@launch }
                if (current()) restoreNormalProjection(prepareWirelessCarPlay = launchForeground == null && reverseHold == null)
                reverseHold?.let { hold -> reverseForeground?.let { foreground ->
                    viewModelScope.launch { restoreAfterParkedAndroidAutoOpportunity(hold, foreground, ::current) }
                } }
                launchForeground?.let { foreground ->
                    viewModelScope.launch { resumeParkedCarPlaySwitch(foreground, ::current) }
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                onFailure(failure)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onFailure(failure)
            } finally {
                phoneSwitchRetiring = false
                phoneSwitchInFlight = false
            }
        }
    }

    private suspend fun restoreAfterParkedAndroidAutoOpportunity(
        hold: WirelessDriveChoice.CarPlayReclaimHold, launchForeground: Long, current: () -> Boolean,
    ) {
        val visibility = com.openautolink.app.carplay.CarPlayForegroundVisibility
        var returnedForeground: Long? = null
        val released: Boolean
        try {
            kotlinx.coroutines.withTimeoutOrNull(WirelessDriveChoice.REVERSE_SWITCH_MAX_MS) {
                while (current()) {
                    val foreground = visibility.generation()
                    if (foreground != null && foreground != launchForeground) {
                        // AA has already been listening while the chooser was up. Do not
                        // rearm CarPlay on Activity resume before the Android has time to dial.
                        if (!hasAdmittedAndroidAuto()) kotlinx.coroutines.delay(WirelessDriveChoice.REVERSE_SWITCH_AFTER_RETURN_MS)
                        returnedForeground = foreground
                        break
                    }
                    kotlinx.coroutines.delay(250L)
                }
            }
        } finally {
            released = driveChoice.releaseCarPlayReclaim(hold)
        }
        val foreground = returnedForeground ?: return
        if (released && current() && visibility.isCurrent(foreground) && !_carPlayState.value.selected &&
            !hasAdmittedAndroidAuto() && !AaWirelessBtControl.handshakeInFlight &&
            gmPhones?.selectionForProjection()?.hasConnectedPeers != true) {
            // No Android or exact OEM selection arrived. Keep the existing iPhone switch path
            // reachable for a household with more than one paired iPhone.
            restoreNormalProjection()
        }
    }

    private suspend fun resumeParkedCarPlaySwitch(launchForeground: Long, stillRequested: () -> Boolean) {
        val visibility = com.openautolink.app.carplay.CarPlayForegroundVisibility
        fun waiting() = stillRequested() && canSwitchWirelessPhone() && !_carPlayState.value.selected &&
            !_carPlayState.value.busy && !hasAdmittedAndroidAuto() && permitsWireless(WirelessDriveChoice.Phone.CARPLAY)
        val returned = kotlinx.coroutines.withTimeoutOrNull(60_000L) {
            var result: Long? = null
            while (waiting()) {
                val foreground = visibility.generation()
                if (foreground != null && foreground != launchForeground) { result = foreground; break }
                kotlinx.coroutines.delay(250L)
            }
            result
        } ?: return
        val saved = preferences.effectiveCarPlaySettings.first()
        if (!usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode) ||
            !waiting() || !visibility.isCurrent(returned) || !prepareCarPlayStart(saved)) return
        // A live overlap is also meaningful OEM evidence. Do not treat it as no report.
        fun oemHasSelection() = gmPhones?.selectionForProjection()?.hasConnectedPeers == true

        // Briefly allow transient listener setup / a rejected old AA callback to settle.
        // The general candidate queue still checks the exact idle AA owner when adopting.
        kotlinx.coroutines.withTimeoutOrNull(6_000L) {
            while (waiting() && visibility.isCurrent(returned) && !oemHasSelection()) {
                if (sessionManager.sessionState.value == SessionState.IDLE && !AaWirelessBtControl.handshakeInFlight &&
                    queueWirelessCarPlay(saved, quietStartupFailure = true, stillRequested = stillRequested)) {
                    OalLog.i(TAG, "Manual phone switch: queued wireless CarPlay after returning from vehicle phone settings")
                    return@withTimeoutOrNull
                }
                kotlinx.coroutines.delay(250L)
            }
        }
    }

    private fun gmPhoneHandoffBlocked(): Boolean = usbOverrideGeneration != null || usbCarPlayRuntime != null ||
        sessionManager.externalUsbTransport || _usbHotPlugPrompt.value != null ||
        gmPhones?.hasActiveHfpAudio == true ||
        com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused() ||
        sessionManager.callState?.value?.let { it != com.openautolink.app.audio.CallState.IDLE } == true ||
        com.openautolink.carplaylab.telecom.ManagedTelecomExperiment.get(getApplication()).hasAdmittedCall

    private suspend fun applyGmPhoneHandoff(
        source: GmConnectedPhoneSource,
        receipt: VehiclePhoneHandoffState,
        peer: VehiclePhoneHandoffState.Peer,
        saved: com.openautolink.app.data.CarPlaySettings,
    ) {
        val epoch = gmFollowEpoch.get()
        val retry = gmRetry === receipt
        fun current() = gmFollowEpoch.get() == epoch && gmFollowBound && !gmFollowPaused && !gmReturnRequested &&
            source.selectionForProjection() === receipt && source.canRead() &&
            preferences.projectionConnectionPolicy.wirelessAllowed && !gmPhoneHandoffBlocked()
        if (!current()) return
        val route = GmProjectionCommands.route(peer.offersIap2,
            saved.enabled && saved.connectionMode == "wireless", gmForceAndroidAuto)
        if (route == GmProjectionCommands.Route.WAIT) {
            if (gmForceAndroidAuto) _carPlayStartupGuidance.value = GM_PHONE_WAITING
            return
        }
        val carPlay = route == GmProjectionCommands.Route.CARPLAY
        fun routeEnabled() = if (carPlay) permitsWireless(WirelessDriveChoice.Phone.CARPLAY) &&
            allowsSwitchPeer(WirelessDriveChoice.Phone.CARPLAY, peer.address)
            else permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO) && preferences.projectionConnectionPolicy.androidAutoAllowed
        if (!routeEnabled()) return
        fun mayReplace(address: String?) = GmProjectionCommands.canReplace(address, peer.address,
            departed = address?.let(receipt::replaces) == true, explicitRetry = retry)
        val cp = _carPlayState.value
        val aaState = sessionManager.sessionState.value
        val oldAa = sessionManager.admittedWppPeer()
        val aaLive = aaState == SessionState.CONNECTED || aaState == SessionState.STREAMING ||
            (aaState == SessionState.CONNECTING && oldAa != null)
        // A different peer alone is not a switch. Preserve active video unless GM reports
        // the exact old owner departed, or the driver explicitly retries that same peer.
        // A GM HFP/RFCOMM address cannot prove which authenticated AirPlay controller owns CP.
        if (cp.selected) return
        if (aaLive && !mayReplace(oldAa?.address)) return
        if (carPlay && gmLastCarPlayRevision == receipt.revision && !retry) return
        if (!carPlay && !cp.selected && !aaLive && sessionManager.hasCurrentWppOwner() && !retry) return
        if (!carPlay && SystemClock.elapsedRealtime() < gmNextWppAt && !retry) return

        val selectedSettings = if (carPlay) saved.copy(phoneAddress = peer.address) else null
        val issue = selectedSettings?.let { it.videoError() ?: carPlayStartupIssue(it) }
        if (issue != null) { _carPlayStartupGuidance.value = issue; return }
        if (carPlay && !_carPlayState.value.selected && !aaLive && !retry &&
            selectedSettings?.phoneAddress == saved.phoneAddress) {
            connectForWppRearm(source = "gm-handoff")
            if (queueWirelessCarPlay(saved, requiredPeer = peer.address) {
                    current() && routeEnabled() && source.stillBonded(peer.address)
                }) gmLastCarPlayRevision = receipt.revision
            return
        }
        usbDispatchMutex.withLock {
            if (!current() || !routeEnabled() || gmPhoneHandoffBlocked() || !source.stillBonded(peer.address) ||
                preferences.effectiveCarPlaySettings.first() != saved ||
                preferences.effectiveDirectTransport.first() != AppPreferences.DIRECT_TRANSPORT_WPP || !current() ||
                !routeEnabled() || gmPhoneHandoffBlocked()) return@withLock
            if (_carPlayState.value.selected) return@withLock
            val latestAa = sessionManager.sessionState.value
            val latestAaSession = sessionManager.currentWppSession()
            val latestAaOwner = sessionManager.admittedWppPeer()
            val latestAaLive = latestAa == SessionState.CONNECTED || latestAa == SessionState.STREAMING ||
                (latestAa == SessionState.CONNECTING && latestAaOwner != null)
            if (latestAaLive && !mayReplace(latestAaOwner?.address)) return@withLock
            if (preferences.effectiveCarPlaySettings.first() != saved ||
                preferences.effectiveDirectTransport.first() != AppPreferences.DIRECT_TRANSPORT_WPP || !current() ||
                _carPlayState.value.selected) return@withLock
            if (selectedSettings != null) {
                gmLastCarPlayRevision = receipt.revision
                _carPlayStartupGuidance.value = null
                _carPlayAutomaticResolution.value = selectedSettings.usesWindowGeometry
                _carPlayDisplay.value = selectedSettings.displayRequest()
                fun autoAdmission() = current() && routeEnabled() && !gmForceAndroidAuto && source.stillBonded(peer.address)
                fun retiringSameAa(): Boolean {
                    val active = sessionManager.admittedWppPeer()
                    val phase = sessionManager.sessionState.value
                    if (sessionManager.currentWppSession() !== latestAaSession || active !== latestAaOwner) return false
                    if (phase == SessionState.CONNECTED || phase == SessionState.STREAMING || active != null) {
                        return active != null && mayReplace(active.address)
                    }
                    return true
                }
                val admitted = carPlayCoordinator.connectWithContext(enabled = true, admission = ::autoAdmission,
                    retirementAdmission = ::retiringSameAa) { context, report ->
                    createProjectionCarPlayRuntime(context, report, null, gmPeer = peer.address,
                        gmPeerAdmission = ::autoAdmission)
                }
                if (admitted) {
                    if (gmRetry === receipt) gmRetry = null
                    OalLog.i(TAG, "GM phone handoff: starting wireless CarPlay for the connected phone")
                } else gmLastCarPlayRevision = null
            } else {
                if (latestAaLive || (retry && sessionManager.hasCurrentWppOwner())) {
                    val retired = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        sessionManager.stopIfAdmitted {
                            current() && sessionManager.currentWppSession() === latestAaSession &&
                                sessionManager.admittedWppPeer() === latestAaOwner &&
                                (latestAaOwner?.let { mayReplace(it.address) } ?: (retry &&
                                    sessionManager.sessionState.value !in setOf(SessionState.CONNECTED, SessionState.STREAMING)))
                        }
                    }
                    if (!retired) return@withLock
                    synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                }
                if (!current()) return@withLock
                if (gmRetry === receipt) gmRetry = null
                gmNextWppAt = SystemClock.elapsedRealtime() + 5_000L
                _carPlayStartupGuidance.value = null
                OalLog.i(TAG, "GM phone handoff: waiting for exact Android Auto WPP request")
                connectForWppRearm(source = "gm-handoff")
            }
        }
    }

    private suspend fun applyGmReturnToAndroidAuto() = usbDispatchMutex.withLock {
        if (!gmFollowBound || !gmReturnRequested || gmFollowPaused || gmPhones?.ignitionOn != true || gmPhoneHandoffBlocked()) return@withLock
        val command = gmFollowEpoch.get()
        releaseCarPlayUsbOwner()
        if (gmFollowEpoch.get() != command || !gmReturnRequested) return@withLock
        gmReturnRequested = false
        gmNextWppAt = 0L
        gmLastCarPlayRevision = null
        // Keep the GM WPP gate live. The main dispatcher starts Android Auto for
        // the exact selected Android, rather than re-entering legacy connect().
        _carPlayStartupGuidance.value = GM_PHONE_WAITING
    }

    private fun invalidateGmHandoffOffer() {
        gmFollowEpoch.incrementAndGet()
        VehiclePhoneWppGate.process.invalidate(gmFollowOwner)
    }

    private fun pauseGmHandoff() {
        if (!gmFollowBound) return
        gmFollowPaused = true
        gmReturnRequested = false
        gmRetry = null
        invalidateGmHandoffOffer()
    }

    /** Parked GM picker is the cold-attach recovery when no HFP event has been observed. */
    fun reconnectGmSelectedPhone(): Boolean {
        if (!gmFollowBound) return false
        invalidateGmHandoffOffer()
        gmFollowPaused = false
        gmReturnRequested = false
        gmRetry = gmPhones?.selectionForProjection()?.takeIf { it.single() != null }
        gmLastCarPlayRevision = null
        gmNextWppAt = 0L
        if (gmRetry == null) {
            // The regular dispatcher re-arms an idle listener without requiring a
            // GM receipt; do not retire a currently owned session just to retry.
            _carPlayStartupGuidance.value = GM_PHONE_WAITING
        }
        return true
    }

    /** Wait for exact CarPlay retirement before handing the cable to AA or a new attempt. */
    private suspend fun releaseCarPlayUsbOwner(preserveFailure: Boolean = false, preserveClusterHostForReconnect: Boolean = false) {
        if (!_carPlayState.value.selected) return
        kotlinx.coroutines.withTimeout(15_000) {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                carPlayCoordinator.returnToAndroidAuto(preserveFailure = preserveFailure, preserveClusterHostForReconnect = preserveClusterHostForReconnect) {
                    if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
                }
            }
        }
        carPlayRuntime = null
        usbCarPlayRuntime = null
        synchronized(connectLock) { hasConnected = false; connectInFlight = false }
    }

    private suspend fun stopUnifiedUsb() {
        usbDispatchEpoch.incrementAndGet()
        usbPolicyEpoch.incrementAndGet()
        _usbHotPlugPrompt.value = null
        unifiedUsbManager?.stop()
        unifiedUsbManager = null
        retireUsbProjection()
        sessionManager.externalUsbTransport = false
        usbHandoff.release()
        usbSwitchPolicy.clearRetired()
        releaseUsbCaptureClaims()
    }

    private suspend fun restartUnifiedUsb(admission: () -> Boolean = { true }) {
        usbDispatchMutex.lock()
        try {
            if (!admission()) return
            usbHandoff.dismissFailure()
            usbPolicyEpoch.incrementAndGet()
            _usbHotPlugPrompt.value = null
            retireUsbProjection()
            unifiedUsbManager?.failedAdmission()
            sessionManager.externalUsbTransport = false
            usbHandoff.release()
            usbSwitchPolicy.clearRetired()
            releaseUsbCaptureClaims()
            _usbHotPlugPrompt.value = null
            synchronized(connectLock) { hasConnected = false; connectInFlight = false }
            restoreNormalProjection()
            unifiedUsbManager?.retryCandidates()
        } catch (failure: Exception) {
            usbHandoff.failed()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
        } finally { usbDispatchMutex.unlock() }
        startUnifiedUsb()
    }

    private class UsbCarPlayAttachment(val generation: Long, val device: android.hardware.usb.UsbDevice) {
        fun matches(other: android.hardware.usb.UsbDevice): Boolean = device.deviceName == other.deviceName &&
            device.deviceId == other.deviceId && device.vendorId == other.vendorId && device.productId == other.productId
    }
    private val usbCarPlayAttachment = java.util.concurrent.atomic.AtomicReference<UsbCarPlayAttachment?>()
    // The exact synchronous offer from the USB manager, not a rescan of attached phones.
    private class UsbCarPlayReoffer(val dispatchEpoch: Long, val matches: (android.hardware.usb.UsbDevice) -> Boolean,
        val startAllowed: () -> Boolean) {
        val offered = java.util.concurrent.atomic.AtomicReference<Long?>()
    }
    @Volatile private var usbCarPlayReoffer: UsbCarPlayReoffer? = null

    /** Observe USB concurrently with normal AA/WPP; observation is not projection ownership. */
    private suspend fun startUnifiedUsb() {
        if (com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused()) return
        usbDispatchMutex.lock()
        try {
            if (unifiedUsbManager != null) return
            val dispatchEpoch = usbDispatchEpoch.incrementAndGet()
            val manager = com.openautolink.app.transport.usb.UsbConnectionManager(
                context = getApplication(), scope = viewModelScope,
                consent = usbConsent,
                onCandidate = { generation, device ->
                    val reoffer = usbCarPlayReoffer
                    if (reoffer != null && dispatchEpoch == reoffer.dispatchEpoch) {
                        if (reoffer.matches(device)) reoffer.offered.set(generation)
                        else unifiedUsbManager?.stay(generation)
                    } else viewModelScope.launch {
                        val saved = preferences.effectiveCarPlaySettings.first()
                        if (dispatchEpoch != usbDispatchEpoch.get()) return@launch
                        val enabled = if (device.vendorId == 0x05ac) saved.enabled && saved.videoError() == null
                            else preferences.projectionConnectionPolicy.androidAutoAllowed
                        if (!enabled) {
                            unifiedUsbManager?.stay(generation)
                            return@launch
                        }
                        if (unifiedUsbManager?.pendingDevice(generation) == null) return@launch
                        if (presentBlockedUsbCarPlayFailure(device)) {
                            unifiedUsbManager?.stay(generation)
                            return@launch
                        }
                        val busy = usbSwitchPolicy.shouldPrompt(
                            sessionManager.sessionState.value != SessionState.IDLE,
                            synchronized(connectLock) { connectInFlight }, _carPlayState.value.selected)
                        if (busy) _usbHotPlugPrompt.value = com.openautolink.app.carplay.UsbHotPlugPrompt(
                            generation, if (device.vendorId == 0x05ac) "CarPlay" else "Android Auto")
                        else acceptUsbHotPlug(generation, automatic = true)
                    }
                },
                onCandidateDetached = { generation ->
                    if (_usbHotPlugPrompt.value?.generation == generation) _usbHotPlugPrompt.value = null
                },
                onAdmissionEnded = { generation ->
                    usbCarPlayAttachment.updateAndGet { if (it?.generation == generation) null else it }
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        finishUsbOverride(dispatchEpoch, generation)
                    }
                },
                onTransportReady = { pipe ->
                    val generation = usbOverrideGeneration
                    val selectedManager = unifiedUsbManager
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        usbDispatchMutex.lock()
                        try {
                            if (dispatchEpoch != usbDispatchEpoch.get() || generation == null ||
                                usbOverrideGeneration != generation || selectedManager?.ownsTransport(pipe, generation) != true ||
                                !sessionManager.externalUsbTransport) {
                                pipe.close()
                                return@launch
                            }
                            doConnect(overrideIp = null, usbAdmission = true)
                            if (!sessionManager.acceptUsbTransport(pipe)) {
                                sessionManager.stop()
                                selectedManager.failedAdmission(generation)
                            } else usbAaStartedGeneration = generation
                        } catch (_: Exception) {
                            pipe.close()
                            sessionManager.stop()
                            if (generation != null) selectedManager?.failedAdmission(generation)
                        } finally { usbDispatchMutex.unlock() }
                    }
                },
                onTransportDetached = { pipe, retired -> sessionManager.detachUsbTransport(pipe, retired) },
                onIphoneSelected = { device ->
                    val selectedManager = unifiedUsbManager
                    val generation = usbOverrideGeneration
                    val transition = selectedManager?.iphoneReenumerationCallbacks(device)
                        ?: Pair({ false }, { _: android.hardware.usb.UsbDevice -> false })
                    val retired = selectedManager?.iphoneRetirementAcknowledgement(device) ?: {}
                    val permission = selectedManager?.iphonePermissionCallbacks(device) ?: Pair({ false }, { false })
                    val retry = usbCarPlayReoffer?.takeIf { it.offered.get() == generation }
                    fun retryAllowed() = retry?.startAllowed?.invoke() != false
                    val saved = kotlinx.coroutines.runBlocking { preferences.effectiveCarPlaySettings.first() }
                    if (!saved.enabled || generation == null || usbOverrideGeneration != generation || !retryAllowed()) false else {
                        val attachment = java.util.concurrent.atomic.AtomicReference(UsbCarPlayAttachment(generation, device))
                        usbCarPlayAttachment.set(attachment.get())
                        val acknowledgeRetired = {
                            usbCarPlayAttachment.compareAndSet(attachment.get(), null)
                            retired()
                        }
                        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            usbDispatchMutex.lock()
                            try {
                                if (dispatchEpoch != usbDispatchEpoch.get() || usbOverrideGeneration != generation ||
                                    !preferences.effectiveCarPlaySettings.first().enabled || !retryAllowed()) {
                                    acknowledgeRetired()
                                    return@launch
                                }
                                val accepted = carPlayCoordinator.connectWithContext(true) { attemptContext, report ->
                                    try {
                                        check(dispatchEpoch == usbDispatchEpoch.get() && usbOverrideGeneration == generation && retryAllowed())
                                        createProjectionCarPlayRuntime(attemptContext, report, device,
                                            { retryAllowed() && transition.first() }, { replacement ->
                                                (retryAllowed() && transition.second(replacement)).also { acceptedReplacement ->
                                                    if (acceptedReplacement) {
                                                        val updated = UsbCarPlayAttachment(generation, replacement)
                                                        usbCarPlayAttachment.compareAndSet(attachment.getAndSet(updated), updated)
                                                    }
                                                }
                                            }, acknowledgeRetired, { retryAllowed() && permission.first() }, permission.second)
                                    } catch (failure: Exception) { acknowledgeRetired(); throw failure }
                                }
                                if (!accepted) acknowledgeRetired()
                            } finally { usbDispatchMutex.unlock() }
                        }
                        true
                    }
                },
                onIphoneDetached = { _, retired ->
                    // This callback runs with the manager's exact token still installed.
                    // Re-enumeration may publish another device object for the same generation.
                    val generation = usbCarPlayAttachment.get()?.generation
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        usbDispatchMutex.lock()
                        try {
                            if (generation != null && dispatchEpoch == usbDispatchEpoch.get() &&
                                usbOverrideGeneration == generation && usbCarPlayAttachment.get()?.generation == generation) {
                                releaseCarPlayUsbOwner()
                            }
                            retired()
                        } finally { usbDispatchMutex.unlock() }
                    }
                },
            )
            unifiedUsbManager = manager
            manager.start()
        } finally { usbDispatchMutex.unlock() }
    }

    private val _usbHotPlugPrompt = MutableStateFlow<com.openautolink.app.carplay.UsbHotPlugPrompt?>(null)
    val usbHotPlugPrompt: StateFlow<com.openautolink.app.carplay.UsbHotPlugPrompt?> = _usbHotPlugPrompt.asStateFlow()
    private val usbSwitchPolicy = com.openautolink.app.carplay.UsbHotPlugSwitchPolicy()
    private val usbOverrideGeneration: Long? get() = usbSwitchPolicy.generation
    @Volatile private var usbAaStartedGeneration: Long? = null
    private val usbPolicyEpoch = java.util.concurrent.atomic.AtomicLong()

    fun stayOnCurrentProjection(generation: Long) {
        unifiedUsbManager?.stay(generation)
        if (_usbHotPlugPrompt.value?.generation == generation) _usbHotPlugPrompt.value = null
    }

    fun acceptUsbHotPlug(generation: Long) = acceptUsbHotPlug(generation, automatic = false)

    private fun acceptUsbHotPlug(generation: Long, automatic: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            usbDispatchMutex.withLock { acceptUsbHotPlugLocked(generation, automatic) }
        }
    }

    private suspend fun acceptUsbHotPlugLocked(generation: Long, automatic: Boolean,
        menuReconnectAdmission: (() -> Boolean)? = null) {
        try {
            val manager = unifiedUsbManager ?: return
            var promptInstead = false
            val previousGeneration = usbOverrideGeneration
            if (usbCaptureClaims.size >= 2) return // failed retirement: explicit Stop must clear exact debt
            val captureClaim = com.shilapi.xcertplay.media.MicrophoneCaptureFence.tryProjectionClaim() ?: return
            usbCaptureClaims.add(captureClaim) // before claimed/retire/admit; failed retirement retains it
            val accepted = usbSwitchPolicy.accept(generation,
                resolve = {
                    manager.pendingDevice(generation)?.let {
                        if (it.vendorId == 0x05ac) com.openautolink.app.carplay.UsbHotPlugSwitchPolicy.Protocol.CARPLAY
                        else com.openautolink.app.carplay.UsbHotPlugSwitchPolicy.Protocol.ANDROID_AUTO
                    }
                },
                eligible = { protocol ->
                    val saved = preferences.effectiveCarPlaySettings.first()
                    // Revalidate before claiming/retiring projection, including an old Switch dialog.
                    val enabled = when (protocol) {
                        com.openautolink.app.carplay.UsbHotPlugSwitchPolicy.Protocol.CARPLAY -> saved.enabled && saved.videoError() == null
                        com.openautolink.app.carplay.UsbHotPlugSwitchPolicy.Protocol.ANDROID_AUTO -> preferences.projectionConnectionPolicy.androidAutoAllowed
                    }
                    if (!enabled) return@accept false
                    if (menuReconnectAdmission?.invoke() == false) return@accept false
                    val blocked = menuReconnectAdmission == null &&
                        manager.pendingDevice(generation)?.let(::presentBlockedUsbCarPlayFailure) == true
                    if (!blocked && automatic && usbOverrideGeneration == null && manager.pendingDevice(generation) != null && usbSwitchPolicy.shouldPrompt(
                            sessionManager.sessionState.value != SessionState.IDLE,
                            synchronized(connectLock) { connectInFlight }, _carPlayState.value.selected)) {
                        promptInstead = true
                        _usbHotPlugPrompt.value = com.openautolink.app.carplay.UsbHotPlugPrompt(generation,
                            if (protocol == com.openautolink.app.carplay.UsbHotPlugSwitchPolicy.Protocol.CARPLAY) "CarPlay" else "Android Auto")
                    }
                    !com.openautolink.app.input.IgnitionMonitor.isOffOrLocked() &&
                        !promptInstead && !blocked
                },
                claimed = {
                    // Revoke queued wireless starts BEFORE awaited teardown; never write a preference.
                    usbHandoff.claim(generation)
                    carPlayCoordinator.dismissFailure()
                    _carPlayStartupGuidance.value = null
                    projectionLaunchPolicy.suppress()
                    usbPolicyEpoch.incrementAndGet()
                    usbAaStartedGeneration = null
                    _usbHotPlugPrompt.value = null
                },
                retire = {
                    retireUsbProjection()
                    // The new pending claim stays live through dispatch; retire only prior claims.
                    usbCaptureClaims.filter { it !== captureClaim }.forEach { it.release() }
                    usbCaptureClaims.retainAll { it === captureClaim }
                    if (previousGeneration != null) manager.failedAdmission(previousGeneration)
                    synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                },
                admit = {
                    sessionManager.externalUsbTransport = true
                    manager.accept(generation, explicitUserSelection = !automatic).also { if (it) usbHandoff.admitted() }
                },
                cleared = {
                    manager.failedAdmission(generation)
                    manager.stay(generation)
                    clearUsbOverrideState()
                },
                restore = { if (menuReconnectAdmission == null) restoreNormalProjection() },
                replaceCurrent = !automatic,
            )
            if (!accepted && usbOverrideGeneration == previousGeneration) {
                usbCaptureClaims.remove(captureClaim); captureClaim.release()
            }
            if (!accepted && !promptInstead && usbOverrideGeneration == null) stayOnCurrentProjection(generation)
        } catch (failure: Exception) {
            // Failed retirement retains the transient generation and blocks every successor.
            usbHandoff.failed()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
        }
    }

    private fun clearUsbOverrideState() {
        releaseUsbCaptureClaims()
        usbHandoff.release()
        _carPlayStartupGuidance.value = null
        usbAaStartedGeneration = null
        sessionManager.externalUsbTransport = false
        usbPolicyEpoch.incrementAndGet()
        synchronized(connectLock) { hasConnected = false; connectInFlight = false }
    }

    private suspend fun finishUsbOverride(dispatchEpoch: Long, generation: Long) {
        usbDispatchMutex.lock()
        try {
            if (dispatchEpoch != usbDispatchEpoch.get()) return
            usbSwitchPolicy.finish(generation,
                retire = { retireUsbProjection(preserveCarPlayFailure = true) },
                cleared = { clearUsbOverrideState() },
                restore = { restoreNormalProjection() })
        } catch (failure: Exception) {
            usbHandoff.failed()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
        } finally { usbDispatchMutex.unlock() }
    }

    private suspend fun retireUsbProjection(preserveCarPlayFailure: Boolean = false,
        preserveClusterHostForReconnect: Boolean = false) = usbHandoff.retire(
        releaseCarPlay = { if (_carPlayState.value.selected) releaseCarPlayUsbOwner(preserveCarPlayFailure, preserveClusterHostForReconnect) },
        stopAndroidAuto = { if (preserveClusterHostForReconnect) sessionManager.stopForExplicitReconnect() else sessionManager.stop() },
    )

    fun retryUsbSwitch() {
        projectionLaunchPolicy.suppress()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { restartUnifiedUsb() }
    }
    fun dismissUsbSwitchFailure() = usbHandoff.dismissFailure()

    private fun presentBlockedUsbCarPlayFailure(device: android.hardware.usb.UsbDevice): Boolean {
        if (device.vendorId != 0x05ac) return false
        val failure = com.openautolink.app.carplay.OalUsbCarPlayRuntime
            .blockedAttachmentFailure(getApplication(), device) ?: return false
        carPlayCoordinator.presentFailure(failure)
        return true
    }

    /** Visibility only; exact picker receipts and runtime permission consent still gate admission. */
    fun isUsbCarPlayRecoveryBlocked(candidate: com.openautolink.app.transport.usb.UsbDeviceCandidate): Boolean {
        if (candidate.vendorId != 0x05ac) return false
        val usb = getApplication<Application>().getSystemService(android.hardware.usb.UsbManager::class.java) ?: return false
        val device = usb.deviceList[candidate.deviceName] ?: return false
        if (device.deviceId != candidate.deviceId || device.vendorId != candidate.vendorId ||
            device.productId != candidate.productId) return false
        return com.openautolink.app.carplay.OalUsbCarPlayRuntime.blockedAttachmentFailure(getApplication(), device) != null
    }

    private suspend fun restoreNormalProjection(prepareWirelessCarPlay: Boolean = true) {
        if (!preferences.projectionConnectionPolicy.wirelessAllowed) return
        if (com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused()) return
        _carPlayStartupGuidance.value = null
        val saved = preferences.effectiveCarPlaySettings.first()
        if (com.openautolink.app.input.IgnitionMonitor.isOffOrLocked()) return
        gmPhones?.let(::ensureGmPhoneHandoff)
        val aa = preferences.projectionConnectionPolicy.androidAutoAllowed &&
            preferences.effectiveDirectTransport.first() != AppPreferences.DIRECT_TRANSPORT_USB
        if (aa) connect()
        if (prepareWirelessCarPlay && usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode) && prepareCarPlayStart(saved)) {
            if (aa) queueWirelessCarPlay(saved) else connectSavedWirelessCarPlay(saved)
        }
    }

    /** A configured iPhone needs its ordinary Bluetooth bootstrap, not a GM HFP receipt.
     * Only the exact idle AA owner observed here may be retired by an automatic attempt.
     */
    private fun connectSavedWirelessCarPlay(
        saved: com.openautolink.app.data.CarPlaySettings,
        stillRequested: () -> Boolean = { true },
        preparedStartupLink: com.openautolink.app.carplay.CarPlayStartupLink? = null,
        phoneCandidates: List<String>? = null,
        quietStartupFailure: Boolean = false,
        additionalPeerAdmission: (String) -> Boolean = { true },
    ): Boolean {
        if (!saved.enabled || saved.connectionMode != "wireless") return false
        val connectionPolicy = preferences.projectionConnectionPolicy
        val policyTicket = connectionPolicy.wirelessTicket()
        val aaTicket = connectionPolicy.aaWirelessTicket()
        val ignition = com.openautolink.app.input.IgnitionMonitor
        val ignitionEpoch = ignition.gmProjectionEpoch().generation
        val usbEpoch = usbPolicyEpoch.get()
        val aa = sessionManager.currentWppSession()
        fun eligible() = stillRequested() && permitsWireless(WirelessDriveChoice.Phone.CARPLAY) &&
            !gmFollowPaused && !gmForceAndroidAuto && !gmReturnRequested &&
            !ignition.isOffOrLocked() && ignition.gmProjectionEpoch().generation == ignitionEpoch &&
            usbPolicyEpoch.get() == usbEpoch && connectionPolicy.admits(policyTicket) && !gmPhoneHandoffBlocked()
        fun idleAa() = sessionManager.sessionState.value == SessionState.IDLE && sessionManager.admittedWppPeer() == null && !AaWirelessBtControl.handshakeInFlight
        if (!eligible() || !idleAa() || sessionManager.currentWppSession() !== aa) return false
        // The coordinator publishes busy synchronously on acceptance, before queuing its worker.
        // A successor (even one that also fails and releases) must not inherit this fallback.
        val attemptEpoch = carPlayAttemptEpoch.get() + 1
        fun stillEligible() = carPlayAttemptEpoch.get() == attemptEpoch && eligible()
        fun mayRetireIdleAa() = stillEligible() && idleAa() && sessionManager.currentWppSession() === aa
        return carPlayCoordinator.connectWithContext(enabled = true, admission = ::stillEligible,
            retirementAdmission = ::mayRetireIdleAa,
            disposePreparation = preparedStartupLink?.let { it::revoke },
            quietStartupFailure = quietStartupFailure,
            onUnestablishedEnd = { aaRetired ->
                viewModelScope.launch {
                    usbDispatchMutex.withLock {
                        fun mayRearmAa() = stillEligible() && connectionPolicy.admitsAndroidAuto(aaTicket) &&
                            !_carPlayState.value.selected && idleAa() && !sessionManager.hasCurrentWppOwner()
                        if (!mayRearmAa() || preferences.effectiveCarPlaySettings.first() != saved ||
                            preferences.effectiveDirectTransport.first() == AppPreferences.DIRECT_TRANSPORT_USB ||
                            !mayRearmAa()) return@withLock
                        if (aaRetired) synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                        connect()
                    }
                }
            }) { context, report ->
            try {
                createProjectionCarPlayRuntime(context, report, null, gmPeerAdmission = ::stillEligible,
                    expectedWirelessSettings = saved, preparedStartupLink = preparedStartupLink,
                    phoneCandidates = phoneCandidates, additionalPeerAdmission = additionalPeerAdmission)
            } catch (failure: Throwable) {
                preparedStartupLink?.close()
                throw failure
            }
        }
    }

    /** Retry is explicit; preference collection and recomposition never spin a retry loop. */
    fun connectCarPlay() = reconnectCarPlay()

    @Suppress("MissingPermission")
    private suspend fun carPlayStartupIssue(saved: com.openautolink.app.data.CarPlaySettings): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            val required = listOf(android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_SCAN)
            if (required.any { app.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED })
                return@withContext "Allow Bluetooth access to start CarPlay."
            try {
                val adapter = app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
                if (adapter?.isEnabled != true) return@withContext "Turn on Bluetooth, then retry CarPlay."
                val phones = adapter.bondedDevices.map { com.openautolink.app.data.CarPlayPairedPhone(it.address, "") }
                // Runtime installs/validates bundled identity and validates persisted trust. No probe starts it here.
                val action = com.openautolink.app.data.CarPlaySettingsPolicy.requiredAction(saved, phones,
                    identityReady = true,
                    passwordSaved = com.openautolink.carplaylab.SavedWifiPassword(app).load().isNotEmpty())
                if (action.startsWith("Ready for") || action.startsWith("AP connection requires")) null else action
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "Check CarPlay connection setup and Bluetooth access, then retry."
            }
        }
    private fun createCarPlayRuntime(attemptContext: com.openautolink.app.carplay.CarPlayAttemptContext, report: (String) -> Unit): com.openautolink.app.carplay.CarPlayRuntime =
        createProjectionCarPlayRuntime(attemptContext, report, null)

    private fun createProjectionCarPlayRuntime(
        attemptContext: com.openautolink.app.carplay.CarPlayAttemptContext,
        report: (String) -> Unit, usbDevice: android.hardware.usb.UsbDevice?,
        beginTransition: () -> Boolean = { false },
        acceptReplacement: (android.hardware.usb.UsbDevice) -> Boolean = { false },
        retired: () -> Unit = {},
        initialPermissionOwner: () -> Boolean = { true },
        consumeExplicitPermissionRetry: () -> Boolean = { false },
        gmPeer: String? = null,
        gmPeerAdmission: () -> Boolean = { true },
        expectedWirelessSettings: com.openautolink.app.data.CarPlaySettings? = null,
        preparedStartupLink: com.openautolink.app.carplay.CarPlayStartupLink? = null,
        phoneCandidates: List<String>? = null,
        additionalPeerAdmission: (String) -> Boolean = { true },
    ): com.openautolink.app.carplay.CarPlayRuntime =
        kotlinx.coroutines.runBlocking {
            // A late factory built from an older snapshot cannot dismiss a newer successful Save.
            val wirelessFactoryTicket = preferences.projectionConnectionPolicy.wirelessTicket()
            val noticeRevision = synchronized(settingsSaveNoticeLock) { settingsSaveNoticeRevision }
            val saved = preferences.effectiveCarPlaySettings.first()
            check(expectedWirelessSettings == null || saved == expectedWirelessSettings) { "CarPlay settings changed before bootstrap" }
            val policyInventory = com.openautolink.app.secondary.SecondaryDisplayPolicyInventory.get(getApplication())
            val gm = policyInventory.snapshots.value.displays.singleOrNull {
                it.route == com.openautolink.app.secondary.SecondaryRoute.GM_HOSTED
            }
            val secondaryPreferences = if (gm != null) preferences.migrateSecondaryClusterPreference(gm.id)
                else preferences.getSecondaryDisplayPreferences()
            check(saved.enabled) { "CarPlay disabled before bootstrap" }
            check(!com.openautolink.app.input.IgnitionMonitor.isOffOrLocked()) { "Ignition off before bootstrap" }
            val surface = kotlinx.coroutines.withTimeout(5_000) {
                carPlaySurface.first { it?.isValid == true }!!
            }
            val savedDisplayMode = preferences.displayMode.first()
            val viewport = if (saved.autoScale || saved.autoResolution || saved.windowDetail || saved.hasSafeCalibration) {
                // A display-mode switch can reuse the Surface while its measured bounds are pending.
                // Do not use a fullscreen receipt for a system-UI-visible receiver (or vice versa).
                kotlinx.coroutines.withTimeoutOrNull(1_500) {
                    carPlayViewport.first { it?.displayMode == savedDisplayMode }?.input
                }
            } else null
            val display = saved.qualifiedDisplay(viewport)
            val video = checkNotNull(display.qualifiedVideoSelection)
            report("CarPlay video · ${video.width} × ${video.height} · ${video.fps} maximum FPS · " +
                "${video.selectionReason} · H.264${if (video.hevcOffered) " + qualified HEVC" else ""}")
            val size = display.physicalSize
            val scaleBasis = when (size.basis) {
                com.openautolink.carplaylab.media.CarPlayAutoScalePolicy.Basis.MANUAL -> "manual"
                com.openautolink.carplaylab.media.CarPlayAutoScalePolicy.Basis.HARDWARE_ESTIMATE -> "hardware estimate"
                com.openautolink.carplaylab.media.CarPlayAutoScalePolicy.Basis.CALIBRATION_NEEDED -> "calibration needed"
            }
            DiagnosticLog.i("carplay", "CarPlay scale: $scaleBasis widthMm=${size.widthMm} heightMm=${size.heightMm}; next-session snapshot")
            report("CarPlay scale · $scaleBasis · ${size.widthMm} × ${size.heightMm} mm")
            val preparedOutput = com.openautolink.app.secondary.SecondaryOutputRuntime.get(getApplication())
                .prepareCarPlay(System.nanoTime().coerceAtLeast(0), secondaryPreferences,
                    experimentalHevc = saved.clusterHevcEnabled)
            val clusterSelection = preparedOutput.legacySelection // effective GM opt-outs from the same frozen snapshot
            val clusterOutput = com.openautolink.app.carplay.OalCarPlayClusterOutput.fromPrepared(preparedOutput)
            try {
                val nextRuntime = if (usbDevice != null) {
                    check(usbOverrideGeneration != null) { "Transient USB selection retired" }
                    val runtime = com.openautolink.app.carplay.OalUsbCarPlayRuntime(getApplication(), usbDevice, display, surface, report,
                        attemptContext = attemptContext,
                        clusterOutput = clusterOutput, clusterSelection = clusterSelection,
                        onDisplayQualified = { _carPlayDisplay.value = it },
                        onReenumerationStarted = beginTransition, onReplacementAccepted = acceptReplacement,
                        initialPermissionOwner = initialPermissionOwner,
                        consumeExplicitPermissionRetry = consumeExplicitPermissionRetry,
                        restrictionPolicy = com.openautolink.app.carplay.CarPlayRestrictionPolicy.from(saved),
                        receiverAddress = saved.receiverAddress)
                    // The captured valid surface qualified this session's geometry only. The
                    // coordinator installs the latest presentation after factory completion.
                    runtime.detachSurface(surface)
                    usbCarPlayRuntime = runtime
                    object : com.openautolink.app.carplay.CarPlayRuntime by runtime {
                        override fun close() { runtime.close(); retired() }
                    }
                } else {
                    if (gmPeer != null) check(!saved.sharedWifiOverride && saved.peerAddress.isBlank() && gmPeerAdmission()) {
                        "GM phone selection changed before CarPlay bootstrap"
                    }
                    val target = if (gmPeer == null) saved else saved.copy(phoneAddress = gmPeer)
                    val candidates = if (gmPeer != null) listOf(gmPeer)
                        else phoneCandidates ?: automaticCarPlayPhoneCandidates(saved)
                    check(candidates.isNotEmpty()) { "No eligible bonded CarPlay candidate" }
                    val config = com.openautolink.app.data.CarPlaySettingsPolicy.runtimeConfig(
                        target.copy(phoneAddress = candidates.first()), display, candidates)
                    check(preferences.projectionConnectionPolicy.admits(wirelessFactoryTicket) && saved.connectionMode == "wireless" && usbOverrideGeneration == null) { "Wireless CarPlay not opted in" }
                    com.openautolink.app.carplay.OalCarPlayRuntime(getApplication(), config, surface, report,
                        wirelessStartAdmission = { preferences.projectionConnectionPolicy.admits(wirelessFactoryTicket) && gmPeerAdmission() },
                        attemptContext = attemptContext,
                        clusterOutput = clusterOutput, clusterSelection = clusterSelection,
                        onDisplayQualified = { _carPlayDisplay.value = it }, preparedStartupLink = preparedStartupLink,
                        wirelessPeerStartAdmission = { address ->
                            (gmPeer == null || address.equals(gmPeer, ignoreCase = true)) &&
                                allowsSwitchPeer(WirelessDriveChoice.Phone.CARPLAY, address) &&
                                additionalPeerAdmission(address) && carPlayPeerBonded(address)
                        })
                        .also { runtime -> runtime.detachSurface(surface); carPlayRuntime = runtime }
                }
                nextRuntime.also { clearSettingsSaveMessage(noticeRevision) }
            } catch (failure: Exception) {
                clusterOutput.revoke(); clusterOutput.retire()
                throw failure
            }
        }
    internal fun reconnectCurrentProjection(reconnectAndroidAuto: () -> Unit) {
        val carPlay = carPlayCoordinator.ownerReceipt()
        val wired = usbCarPlayAttachment.get()?.takeIf { it.generation == usbOverrideGeneration }
        when {
            carPlay.selected && wired != null -> reconnectOwnedUsbCarPlay(carPlay, wired)
            hasAdmittedAndroidAuto() -> reconnectAndroidAutoWithLiveHost(reconnectAndroidAuto)
            carPlay.selected || _carPlayState.value.failure != null -> requestWirelessCarPlayReconnect(carPlay).invoke()
            else -> reconnectAndroidAutoWithLiveHost(reconnectAndroidAuto)
        }
    }

    private fun hasAdmittedAndroidAuto(): Boolean = when (sessionManager.sessionState.value) {
        SessionState.CONNECTED, SessionState.STREAMING -> true
        SessionState.CONNECTING -> sessionManager.transportMode.value != AppPreferences.DIRECT_TRANSPORT_WPP ||
            sessionManager.admittedWppPeer() != null
        else -> false
    }

    private fun reconnectBlocked(): Boolean = phoneSwitchInFlight ||
        com.openautolink.app.input.IgnitionMonitor.isOffOrLocked() || _usbHotPlugPrompt.value != null ||
        gmPhones?.hasActiveHfpAudio == true || com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused() ||
        sessionManager.callState?.value?.let { it != com.openautolink.app.audio.CallState.IDLE } == true ||
        com.openautolink.carplaylab.telecom.ManagedTelecomExperiment.get(getApplication()).hasAdmittedCall

    private fun aaOwnerIsCurrent(aa: AndroidAutoOwnerReceipt): Boolean {
        val current = sessionManager.projectionOwnerReceipt()
        return aa === current || aa.matches(current)
    }

    private fun reconnectOwnedUsbCarPlay(carPlay: com.openautolink.app.carplay.CarPlayCoordinator.OwnerReceipt,
        wired: UsbCarPlayAttachment) {
        val manager = unifiedUsbManager ?: return
        val attached = manager.iphonePermissionCallbacks(wired.device).first
        val ignition = com.openautolink.app.input.IgnitionMonitor
        val drive = ignition.gmProjectionEpoch().generation
        val dispatch = usbDispatchEpoch.get()
        val usb = usbPolicyEpoch.get()
        val command = wirelessCommandEpoch.incrementAndGet()
        val aa = sessionManager.projectionOwnerReceipt()
        fun current() = !reconnectBlocked() && ignition.gmProjectionEpoch().generation == drive &&
            usbDispatchEpoch.get() == dispatch && unifiedUsbManager === manager && wirelessCommandEpoch.get() == command
        fun mayRetire() = current() && usbPolicyEpoch.get() == usb && usbOverrideGeneration == wired.generation &&
            usbCarPlayAttachment.get() === wired && aaOwnerIsCurrent(aa) && attached()
        if (!mayRetire()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            usbDispatchMutex.withLock {
                val saved = preferences.effectiveCarPlaySettings.first()
                if (!saved.enabled || saved.videoError() != null || !mayRetire() || !carPlayCoordinator.isCurrent(carPlay)) return@withLock
                val usbDispatch = com.openautolink.app.transport.usb.UsbConnectionManager.Companion
                val pickerReceipt = usbDispatch.availableDevices.value.singleOrNull { candidate ->
                    candidate.deviceName == wired.device.deviceName && candidate.deviceId == wired.device.deviceId &&
                        candidate.vendorId == wired.device.vendorId && candidate.productId == wired.device.productId
                }
                // Re-enumeration can leave the picker without a fresh receipt. Then require the
                // private serial as well as the exact enumeration, never the USB bus path alone.
                val serial = if (pickerReceipt == null) exactUsbSerial(wired.device) ?: return@withLock else null
                fun sameAttachment(device: android.hardware.usb.UsbDevice) = wired.matches(device) &&
                    (serial == null || serial == exactUsbSerial(device))
                projectionLaunchPolicy.suppress()
                cancelCarPlayWakeRestart(suppressUntilRequested = false)
                val retry = UsbCarPlayReoffer(dispatch, ::sameAttachment) { current() && usbPolicyEpoch.get() == usb + 1 }
                usbCarPlayReoffer = retry
                try {
                    usbHandoff.retire(releaseCarPlay = {
                        kotlinx.coroutines.withTimeout(15_000) {
                            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { done ->
                                check(carPlayCoordinator.returnFromOwnerReceipt(carPlay, ::mayRetire) {
                                    if (done.isActive) done.resumeWith(Result.success(Unit))
                                }) { "USB CarPlay owner changed before Reconnect" }
                            }
                        }
                        usbCarPlayRuntime = null
                    }, stopAndroidAuto = { sessionManager.stop() })
                    manager.failedAdmission(wired.generation)
                    try {
                        // Keep the old override until the new generation claims it, so neither
                        // wireless protocol can race into the gap between USB owners.
                        if (!current() || usbPolicyEpoch.get() != usb) return@withLock
                        if (pickerReceipt != null) usbDispatch.selectDevice(pickerReceipt)
                        else usbDispatch.selectDevice(wired.device.deviceName)
                        val generation = retry.offered.get() ?: return@withLock
                        if (manager.pendingDevice(generation)?.let(::sameAttachment) != true) return@withLock
                        acceptUsbHotPlugLocked(generation, automatic = false) {
                            current() && when (usbOverrideGeneration) {
                                wired.generation -> usbPolicyEpoch.get() == usb
                                generation -> retry.startAllowed()
                                else -> false
                            }
                        }
                    } finally {
                        retry.offered.get()?.let(manager::stay)
                        if (usbOverrideGeneration == wired.generation) {
                            usbSwitchPolicy.clearRetired()
                            clearUsbOverrideState()
                        }
                    }
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    usbHandoff.failed()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    usbHandoff.failed()
                } finally { usbCarPlayReoffer = null }
            }
        }
    }

    @Suppress("MissingPermission")
    private fun exactUsbSerial(device: android.hardware.usb.UsbDevice): String? =
        runCatching { device.serialNumber?.takeIf { it.isNotBlank() } }.getOrNull()

    /** A permission result is a continuation of this exact reconnect, not a phone-selection tap. */
    internal fun captureWirelessCarPlayMenuReconnect(): (() -> Unit)? {
        val owner = carPlayCoordinator.ownerReceipt()
        if (!owner.selected || usbOwnsProjection() || reconnectBlocked()) return null
        return requestWirelessCarPlayReconnect(owner)
    }

    private fun requestWirelessCarPlayReconnect(
        carPlay: com.openautolink.app.carplay.CarPlayCoordinator.OwnerReceipt,
    ): () -> Unit {
        val aa = sessionManager.projectionOwnerReceipt()
        val ignition = com.openautolink.app.input.IgnitionMonitor
        val drive = ignition.gmProjectionEpoch().generation
        val usb = usbPolicyEpoch.get()
        val command = wirelessCommandEpoch.incrementAndGet()
        val policy = preferences.projectionConnectionPolicy
        val ticket = policy.wirelessTicket()
        fun sameCommand() = !phoneSwitchInFlight && !ignition.isOffOrLocked() &&
            ignition.gmProjectionEpoch().generation == drive && usbPolicyEpoch.get() == usb && wirelessCommandEpoch.get() == command
        fun current() = sameCommand() && !reconnectBlocked() && !usbOwnsProjection() && !hasAdmittedAndroidAuto()
        fun originalOwners() = carPlayCoordinator.isCurrent(carPlay) && aaOwnerIsCurrent(aa)
        fun mayStart() = current() && policy.admits(ticket) && permitsWireless(WirelessDriveChoice.Phone.CARPLAY)
        return {
            viewModelScope.launch {
                val saved = preferences.effectiveCarPlaySettings.first()
                if (!sameCommand() || !originalOwners() || !saved.enabled) return@launch
                if (!carPlay.selected && saved.connectionMode == "usb") {
                    // A generic retry cannot mint permission consent or displace AA to expose a
                    // known failure. Report the exact attachment's existing fence on its own.
                    val app = getApplication<Application>()
                    val usbManager = app.getSystemService(android.hardware.usb.UsbManager::class.java)
                    val device = usbManager?.deviceList?.values?.singleOrNull { it.vendorId == 0x05ac }
                    val blocked = device?.let { com.openautolink.app.carplay.OalUsbCarPlayRuntime
                        .blockedAttachmentFailure(app, it, explicitPermissionRetry = false) }
                    if (blocked != null) {
                        if (sameCommand() && originalOwners()) {
                            com.openautolink.app.diagnostics.DiagnosticLog.i("carplay-audio", "CarPlay USB stage=retry result=blocked")
                            carPlayCoordinator.presentFailure(blocked)
                        }
                        return@launch
                    }
                    restartUnifiedUsb { current() && originalOwners() }
                    return@launch
                }
                usbDispatchMutex.withLock {
                    if (saved.connectionMode != "wireless" || !mayStart() || !originalOwners() ||
                        !prepareCarPlayStart(saved) || preferences.effectiveCarPlaySettings.first() != saved ||
                        !mayStart() || !originalOwners()) return@withLock
                    cancelCarPlayWakeRestart(suppressUntilRequested = false)
                    projectionLaunchPolicy.suppress()
                    preparedCarPlayJob.getAndSet(null)?.cancel()
                    preparingWirelessCarPlay.value = false
                    com.openautolink.app.secondary.SecondaryOutputRuntime.get(getApplication()).retainForExplicitReconnect()
                    val factory: (com.openautolink.app.carplay.CarPlayAttemptContext, (String) -> Unit) ->
                        com.openautolink.app.carplay.CarPlayRuntime = { context, report ->
                        createProjectionCarPlayRuntime(context, report, null, gmPeerAdmission = ::mayStart,
                            expectedWirelessSettings = saved)
                    }
                    if (carPlay.selected) carPlayCoordinator.reconnectFromOwnerReceipt(carPlay, ::mayStart, { aaOwnerIsCurrent(aa) }, factory)
                    else carPlayCoordinator.connectFromIdleReceipt(carPlay, ::mayStart, { aaOwnerIsCurrent(aa) }, factory)
                }
            }
        }
    }

    fun reconnectCarPlay() {
        val carPlay = carPlayCoordinator.ownerReceipt()
        val wired = usbCarPlayAttachment.get()?.takeIf { it.generation == usbOverrideGeneration }
        if (carPlay.selected && wired != null) reconnectOwnedUsbCarPlay(carPlay, wired)
        else requestWirelessCarPlayReconnect(carPlay).invoke()
    }

    /** Capture the exact user command before the Bluetooth permission UI. No OEM receipt needed. */
    internal fun beginExplicitWirelessIphoneConnection(): SavedIphoneConnectionRequest? {
        val power = com.openautolink.app.input.IgnitionMonitor
        if (!wirelessCarPlayConfigured.value) return null
        val address = savedIphoneAddress.value.orEmpty()
        if (power.isOffOrLocked() || !parkedForWirelessChoice() || gmPhoneHandoffBlocked() ||
            !preferences.projectionConnectionPolicy.wirelessAllowed) return null
        return SavedIphoneConnectionRequest(address, power.gmProjectionEpoch().generation,
            wirelessCommandEpoch.incrementAndGet(), null, explicitWirelessChoice = true, startupPrompt = startupChoice.value,
            ownerReceipt = WirelessIphoneOwnerReceipt(sessionManager.projectionOwnerReceipt(),
                carPlayCoordinator.ownerReceipt(), usbPolicyEpoch.get()))
    }

    private fun completeExplicitWirelessIphoneConnection(request: SavedIphoneConnectionRequest) {
        val power = com.openautolink.app.input.IgnitionMonitor
        val owner = request.ownerReceipt ?: return
        fun current() = !power.isOffOrLocked() && !gmPhoneHandoffBlocked() && parkedForWirelessChoice() &&
            owner.usbEpoch == usbPolicyEpoch.get() && preferences.projectionConnectionPolicy.wirelessAllowed &&
            request.isCurrent(savedIphoneAddress.value.orEmpty(), power.gmProjectionEpoch().generation, wirelessCommandEpoch.get(), null)
        fun originalAaOwner() = owner.androidAuto.matches(sessionManager.projectionOwnerReceipt())
        fun originalOwners() = originalAaOwner() && carPlayCoordinator.isCurrent(owner.carPlay)
        if (!current() || !originalOwners() || !request.consume(savedIphoneAddress.value.orEmpty(),
                power.gmProjectionEpoch().generation, wirelessCommandEpoch.get(), null)) return
        viewModelScope.launch {
            usbDispatchMutex.withLock {
                val saved = preferences.effectiveCarPlaySettings.first()
                if (!current() || !originalOwners() || !saved.enabled || saved.connectionMode != "wireless" ||
                    !prepareCarPlayStart(saved) ||
                    !current() || !originalOwners()) return@withLock
                val prompt = request.startupPrompt
                if (prompt != null && !driveChoice.choose(prompt, power.gmProjectionEpoch().generation,
                        parkedForWirelessChoice() && current(), WirelessDriveChoice.Phone.CARPLAY)) return@withLock
                projectionLaunchPolicy.suppress()
                selectWirelessPhone(WirelessDriveChoice.Phone.CARPLAY)
                cancelCarPlayWakeRestart(suppressUntilRequested = false)
                invalidateGmHandoffOffer()
                gmFollowPaused = false; gmForceAndroidAuto = false; gmReturnRequested = false; gmRetry = null
                if (!current() || !originalAaOwner()) return@withLock
                val factory: (com.openautolink.app.carplay.CarPlayAttemptContext, (String) -> Unit) ->
                    com.openautolink.app.carplay.CarPlayRuntime = { context, report ->
                    createProjectionCarPlayRuntime(context, report, null,
                        gmPeerAdmission = ::current, expectedWirelessSettings = saved)
                }
                if (owner.carPlay.selected) {
                    carPlayCoordinator.reconnectFromOwnerReceipt(owner.carPlay, ::current, ::originalAaOwner, factory)
                } else {
                    carPlayCoordinator.connectFromIdleReceipt(owner.carPlay, ::current, ::originalAaOwner, factory)
                }
            }
        }
    }

    fun selectWirelessAndroidAuto() {
        val power = com.openautolink.app.input.IgnitionMonitor
        val epoch = power.gmProjectionEpoch().generation
        val command = wirelessCommandEpoch.incrementAndGet()
        val prompt = startupChoice.value
        fun current() = command == wirelessCommandEpoch.get() && !power.isOffOrLocked() &&
            power.gmProjectionEpoch().generation == epoch && !gmPhoneHandoffBlocked() &&
            preferences.projectionConnectionPolicy.permitsAndroidAuto("wpp")
        if (!parkedForWirelessChoice() || !current()) return
        viewModelScope.launch {
            try {
                usbDispatchMutex.withLock {
                    if (!current() || preferences.effectiveDirectTransport.first() == AppPreferences.DIRECT_TRANSPORT_USB) return@withLock
                    if (prompt != null && !driveChoice.choose(prompt, epoch,
                            parkedForWirelessChoice() && current(), WirelessDriveChoice.Phone.ANDROID_AUTO)) return@withLock
                    projectionLaunchPolicy.suppress()
                    selectWirelessPhone(WirelessDriveChoice.Phone.ANDROID_AUTO)
                    // The drive choice already denies CarPlay until the ignition generation changes.
                    // Do not turn a switch into a persistent explicit Stop or GM return preference.
                    carPlayIgnitionRestart.cancelForCurrentDrive()
                    carPlayWakeJob.getAndSet(null)?.cancel()
                    _carPlayWakeReconnect.value = false
                    invalidateGmHandoffOffer()
                    gmFollowPaused = false; gmForceAndroidAuto = false; gmReturnRequested = false; gmRetry = null
                    if (_carPlayState.value.selected) releaseCarPlayUsbOwner()
                    if (!current()) return@withLock
                    dismissCarPlayFailure()
                    _carPlayStartupGuidance.value = null
                    if (sessionManager.hasCurrentWppOwner()) AaWirelessBtControl.ensureAdvertising()
                    else connect()
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                _carPlayStartupGuidance.value = "CarPlay hasn’t finished disconnecting. Try the switch again."
            }
        }
    }

    /** A returned permission result can only continue the explicit automatic-candidate tap that produced it. */
    internal fun completeSavedIphoneConnection(request: SavedIphoneConnectionRequest) {
        if (request.explicitWirelessChoice) completeExplicitWirelessIphoneConnection(request)
    }

    private fun reconnectCarPlay(afterWake: Boolean) {
        cancelCarPlayWakeRestart(suppressUntilRequested = false)
        projectionLaunchPolicy.suppress()
        viewModelScope.launch {
            if (afterWake) {
                if (!preferences.projectionConnectionPolicy.wirelessAllowed || carPlayWakeBlockedByAnotherOwner()) return@launch
            } else if (!reconcileWiredOnly()) return@launch
            val saved = preferences.effectiveCarPlaySettings.first()
            if (!saved.enabled || (afterWake && !usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode))) return@launch
            if (saved.connectionMode == "usb") {
                val usb = getApplication<Application>().getSystemService(android.hardware.usb.UsbManager::class.java)
                val device = usb?.deviceList?.values?.singleOrNull { it.vendorId == 0x05ac }
                if (device != null && presentBlockedUsbCarPlayFailure(device)) return@launch
                restartUnifiedUsb()
                return@launch
            }
            usbDispatchMutex.lock()
            try {
                if (usbOverrideGeneration != null || !prepareCarPlayStart(saved)) return@launch
                if (afterWake && (preferences.effectiveCarPlaySettings.first() != saved ||
                    com.openautolink.app.input.IgnitionMonitor.isOffOrLocked() || carPlayWakeBlockedByAnotherOwner() ||
                    !_carPlayState.value.selected || _carPlayState.value.evidence.videoRendered)) return@launch
                com.openautolink.app.secondary.SecondaryOutputRuntime.get(getApplication()).retainForExplicitReconnect()
                if (_carPlayState.value.selected) carPlayCoordinator.reconnectWithContext(true, ::createCarPlayRuntime)
                else carPlayCoordinator.connectForExplicitReconnect(true, ::createCarPlayRuntime)
            } finally { usbDispatchMutex.unlock() }
        }
    }

    private suspend fun prepareCarPlayStart(saved: com.openautolink.app.data.CarPlaySettings): Boolean {
        if (!preferences.projectionConnectionPolicy.wirelessAllowed) return false
        _carPlayAutomaticResolution.value = saved.usesWindowGeometry
        val issue = saved.videoError() ?: carPlayStartupIssue(saved)
        if (issue == null) _carPlayDisplay.value = saved.displayRequest()
        val off = com.openautolink.app.input.IgnitionMonitor.isOffOrLocked()
        _carPlayStartupGuidance.value = issue ?: if (off) "CarPlay is paused while ignition is off. Retry when the car is ready." else null
        return issue == null && !off
    }

    private val _settingsSaveMessage = MutableStateFlow<String?>(null)
    val settingsSaveMessage = _settingsSaveMessage.asStateFlow()
    private val _settingsSaveNoticeExpanded = MutableStateFlow(true)
    val settingsSaveNoticeExpanded = _settingsSaveNoticeExpanded.asStateFlow()
    fun expandSettingsSaveNotice(expanded: Boolean) { _settingsSaveNoticeExpanded.value = expanded }
    // Hide must outlive the notice leaving the screen (Settings, video drops, census flips),
    // or it re-expands over CarPlay each time. The collapsed chip stays visible.
    private val _carBluetoothMediaNoticeExpanded = MutableStateFlow(true)
    val carBluetoothMediaNoticeExpanded = _carBluetoothMediaNoticeExpanded.asStateFlow()
    fun expandCarBluetoothMediaNotice(expanded: Boolean) { _carBluetoothMediaNoticeExpanded.value = expanded }
    private val settingsSaveNoticeLock = Any()
    private var settingsSaveNoticeRevision = 0L
    private var settingsSaveNoticeJob: Job? = null

    private fun clearSettingsSaveMessage(expectedRevision: Long? = null) {
        synchronized(settingsSaveNoticeLock) {
            if (expectedRevision != null && settingsSaveNoticeRevision != expectedRevision) return
            settingsSaveNoticeRevision++
            settingsSaveNoticeJob?.cancel()
            settingsSaveNoticeJob = null
            _settingsSaveMessage.value = null
        }
    }

    private fun showSettingsSaveMessage(message: String) {
        // Observe an owner-qualified receipt, not IDLE/STREAMING edges (StateFlow may conflate them).
        // Same-owner native retries still hold their old settings and must retain pending guidance.
        val epochs = sessionManager.settingsSessionEpoch
        synchronized(settingsSaveNoticeLock) {
            val revision = ++settingsSaveNoticeRevision
            val savedUnderEpoch = epochs.value
            settingsSaveNoticeJob?.cancel()
            _settingsSaveNoticeExpanded.value = true
            _settingsSaveMessage.value = message
            settingsSaveNoticeJob = viewModelScope.launch {
                epochs.first { it != savedUnderEpoch }
                clearSettingsSaveMessage(revision)
            }
        }
    }

    /** Explicit overlay AA Reconnect; keep its existing minimal transport/settings restart. */
    fun reconnectAndroidAutoWithLiveHost(reconnectAndroidAuto: () -> Unit) {
        val aa = sessionManager.projectionOwnerReceipt()
        val carPlay = carPlayCoordinator.ownerReceipt()
        val ignition = com.openautolink.app.input.IgnitionMonitor
        val drive = ignition.gmProjectionEpoch().generation
        val usb = usbPolicyEpoch.get()
        val command = wirelessCommandEpoch.get()
        fun current() = !reconnectBlocked() && ignition.gmProjectionEpoch().generation == drive &&
            usbPolicyEpoch.get() == usb && wirelessCommandEpoch.get() == command && aaOwnerIsCurrent(aa) &&
            carPlayCoordinator.isCurrent(carPlay) && !carPlay.selected
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!current()) return@launch
            if (preferences.wiredOnly.first()) {
                if (current() && reconcileWiredOnly()) restartUnifiedUsb(::current)
                return@launch
            }
            usbDispatchMutex.lock()
            try {
                val active = sessionManager.sessionState.value != SessionState.IDLE
                val wired = usbOverrideGeneration != null || sessionManager.externalUsbTransport ||
                    if (active) sessionManager.transportMode.value == AppPreferences.DIRECT_TRANSPORT_USB
                    else preferences.effectiveDirectTransport.first() == AppPreferences.DIRECT_TRANSPORT_USB
                if (!current()) return@launch
                if (!wired) com.openautolink.app.secondary.SecondaryOutputRuntime.get(getApplication()).retainForExplicitReconnect()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    if (current()) reconnectAndroidAuto()
                }
            } finally { usbDispatchMutex.unlock() }
        }
    }

    private var reconciledConnectionRevision = -1L
    private var normalRearmRevision = -1L
    @Volatile private var wiredOnlyWasApplied = false
    /** Policy retirement precedes USB/call Save deferrals. Failed close keeps admission closed. */
    private suspend fun reconcileWiredOnly(): Boolean {
        val policy = preferences.projectionConnectionPolicy.state.first { it.loaded }
        if (!policy.retirementRequired) return true
        usbDispatchMutex.lock()
        try {
            if (!preferences.projectionConnectionPolicy.state.value.retirementRequired) return true
            usbPolicyEpoch.incrementAndGet()
            phoneDiscovery.stop()
            sessionManager.stopWirelessPresence()
            com.openautolink.app.transport.bluetooth.AaWirelessBtControl.retireForWiredOnly()
            val wirelessAa = sessionManager.transportMode.value != AppPreferences.DIRECT_TRANSPORT_USB &&
                (sessionManager.sessionState.value != SessionState.IDLE || sessionManager.hasCurrentWppOwner())
            val wirelessCp = _carPlayState.value.selected && usbCarPlayRuntime == null
            if ((wirelessAa || wirelessCp || sessionManager.hasPendingWirelessRetirement()) &&
                (sessionManager.callState?.value?.let { it != com.openautolink.app.audio.CallState.IDLE } == true ||
                 com.openautolink.carplaylab.telecom.ManagedTelecomExperiment.get(getApplication()).hasAdmittedCall)) {
                showSettingsSaveMessage("Saved. Wireless starts are blocked. Reconnect after the call to finish wired-only mode.")
                return false
            }
            if (wirelessCp) releaseCarPlayUsbOwner()
            if (wirelessAa) {
                sessionManager.stop()
                synchronized(connectLock) { hasConnected = false; connectInFlight = false }
            }
            // IDLE and a cleared WPP token precede native stop acknowledgement.
            // Retry that exact retained wireless owner without stopping an admitted USB owner.
            sessionManager.retryPendingWirelessRetirement()
            if (usbOverrideGeneration == null && !sessionManager.externalUsbTransport && usbCarPlayRuntime == null) {
                synchronized(connectLock) { hasConnected = false; connectInFlight = false }
            }
            wiredOnlyWasApplied = true
            reconciledConnectionRevision = policy.revision
            preferences.projectionConnectionPolicy.retired(policy.revision)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            showSettingsSaveMessage("Saved. Wireless starts are blocked. Retry Save to finish wireless retirement.")
            return false
        } finally { usbDispatchMutex.unlock() }
        startUnifiedUsb()
        return true
    }

    private suspend fun rearmNormalConnectionOnce() {
        val policy = preferences.projectionConnectionPolicy.state.value
        if (!policy.wirelessAllowed || !wiredOnlyWasApplied) return
        usbDispatchMutex.lock()
        try {
            if (normalRearmRevision == policy.revision) return
            normalRearmRevision = policy.revision
            if (usbOverrideGeneration == null && !sessionManager.externalUsbTransport && usbCarPlayRuntime == null) {
                restoreNormalProjection()
            }
        } finally { usbDispatchMutex.unlock() }
    }

    /** The shared real Save callback uses this only when this transaction changed the override. */
    fun applySavedWiredOnlyPolicy() {
        projectionLaunchPolicy.suppress()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!reconcileWiredOnly()) return@launch
            rearmNormalConnectionOnce()
            showSettingsSaveMessage(if (preferences.projectionConnectionPolicy.state.value.wiredOnly)
                "Saved. Wired-only projection is USB-ready. Reconnect USB if already attached."
                else "Saved. Normal connections restored; an active USB connection is unchanged.")
        }
    }

    /** Called only AFTER awaited commit success. Read DataStore, never a captured selected/enabled UI seed. */
    fun reconnectAfterSettingsSave(reconnectAndroidAuto: () -> Unit) {
        wirelessCommandEpoch.incrementAndGet()
        projectionLaunchPolicy.suppress()
        val carPlayEpochAtSave = carPlayAttemptEpoch.get()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!reconcileWiredOnly()) return@launch
            usbDispatchMutex.lock()
            try {
                val saved = preferences.effectiveCarPlaySettings.first()
                val aaTransport = preferences.effectiveDirectTransport.first()
                // The cable can temporarily own either protocol while normal modes remain wireless.
                // Conversely, a newly saved USB preference does not turn an active wireless session wired.
                // A WPP listener owns resources but does not choose a phone. An actual
                // peer or a connection already in progress may still own the drive.
                val aaActive = !_carPlayState.value.selected && (sessionManager.sessionState.value.let {
                    it == SessionState.CONNECTING || it == SessionState.CONNECTED || it == SessionState.STREAMING
                } || sessionManager.admittedWppPeer() != null || AaWirelessBtControl.handshakeInFlight)
                val actualUsb = usbOverrideGeneration != null || sessionManager.externalUsbTransport || usbCarPlayRuntime != null ||
                    if (_carPlayState.value.selected) false
                    else if (aaActive) sessionManager.transportMode.value == AppPreferences.DIRECT_TRANSPORT_USB
                    else if (saved.enabled) saved.connectionMode == "usb"
                    else aaTransport == AppPreferences.DIRECT_TRANSPORT_USB
                if (actualUsb) {
                    showSettingsSaveMessage("Saved. Unplug and reconnect USB to apply.")
                    return@launch // Persisted intent is consumed at the next physical connection.
                }
                if (gmPhones?.hasActiveHfpAudio == true ||
                    sessionManager.callState?.value?.let { it != com.openautolink.app.audio.CallState.IDLE } == true ||
                    com.openautolink.carplaylab.telecom.ManagedTelecomExperiment.get(getApplication()).hasAdmittedCall) {
                    showSettingsSaveMessage("Saved. Reconnect after the call to apply.")
                    return@launch
                }
                clearSettingsSaveMessage()
                val retainedClusterHost = com.openautolink.app.secondary.SecondaryOutputRuntime.get(getApplication()).retainForExplicitReconnect()
                // Ordinary live AA Save must reach SessionManager.reconnect with its session/audio
                // intact. A saved/bonded iPhone does not authorize replacing it in Both mode.
                val connectionPolicy = preferences.projectionConnectionPolicy
                val mode = connectionPolicy.state.value
                val aaEnabled = mode.androidAutoAllowed
                fun currentCarPlaySave() = carPlayAttemptEpoch.get() == carPlayEpochAtSave &&
                    connectionPolicy.state.value.androidAutoRevision == mode.androidAutoRevision && !gmPhoneHandoffBlocked()
                val wirelessCarPlay = usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode)
                val bothWireless = aaEnabled && wirelessCarPlay
                val keepLiveAa = aaEnabled && aaActive
                if (mode.askForWirelessProtocol &&
                    !permitsWireless(WirelessDriveChoice.Phone.CARPLAY) && !permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO)) {
                    when {
                        keepLiveAa -> selectWirelessPhone(WirelessDriveChoice.Phone.ANDROID_AUTO)
                        _carPlayState.value.selected -> selectWirelessPhone(WirelessDriveChoice.Phone.CARPLAY)
                        else -> {
                            // A listener installed under automatic mode must not bypass Ask.
                            val idleOwner = sessionManager.projectionOwnerReceipt()
                            if (sessionManager.hasCurrentWppOwner() && sessionManager.stopIfAdmitted {
                                    idleOwner.matches(sessionManager.projectionOwnerReceipt()) &&
                                        sessionManager.sessionState.value == SessionState.IDLE &&
                                        sessionManager.admittedWppPeer() == null && !AaWirelessBtControl.handshakeInFlight &&
                                        !_carPlayState.value.selected && currentCarPlaySave()
                                }) synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                            refreshWirelessStartupChoice()
                            return@launch
                        }
                    }
                }
                fun rearmAndroidAuto() {
                    if (aaTransport != AppPreferences.DIRECT_TRANSPORT_USB &&
                        permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO)) reconnectAndroidAuto()
                }
                if (!wirelessCarPlay || carPlayAttemptEpoch.get() == carPlayEpochAtSave) {
                    cancelCarPlayWakeRestart(suppressUntilRequested = !wirelessCarPlay)
                }
                if (!keepLiveAa) {
                    usbPolicyEpoch.incrementAndGet()
                    invalidateGmHandoffOffer()
                    gmLastCarPlayRevision = null
                    gmNextWppAt = 0L
                }
                if (!keepLiveAa && !bothWireless) {
                    // A real mode switch, including disabling AA, still awaits retirement.
                    retireUsbProjection(preserveClusterHostForReconnect = retainedClusterHost)
                    unifiedUsbManager?.failedAdmission()
                    usbHandoff.release()
                    usbSwitchPolicy.clearRetired()
                    releaseUsbCaptureClaims()
                    sessionManager.externalUsbTransport = false
                    synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                }
                if (!wirelessCarPlay || carPlayAttemptEpoch.get() == carPlayEpochAtSave) gmFollowPaused = false
                gmPhones?.let(::ensureGmPhoneHandoff)
                if (keepLiveAa) {
                    _carPlayStartupGuidance.value = null
                    reconnectAndroidAuto()
                } else if (bothWireless) {
                    val carPlaySelected = _carPlayState.value.selected
                    if (!carPlaySelected) {
                        rearmAndroidAuto()
                        if (prepareCarPlayStart(saved) && currentCarPlaySave()) queueWirelessCarPlay(saved)
                    } else if (prepareCarPlayStart(saved) && preferences.effectiveCarPlaySettings.first() == saved && currentCarPlaySave()) {
                        if (carPlaySelected) releaseCarPlayUsbOwner(preserveClusterHostForReconnect = retainedClusterHost)
                        if (preferences.effectiveCarPlaySettings.first() == saved && currentCarPlaySave() && !connectSavedWirelessCarPlay(saved) &&
                            !gmPhoneHandoffBlocked() && !_carPlayState.value.selected &&
                            aaTransport != AppPreferences.DIRECT_TRANSPORT_USB) rearmAndroidAuto()
                    } else if (!carPlaySelected && !gmPhoneHandoffBlocked() &&
                        aaTransport != AppPreferences.DIRECT_TRANSPORT_USB) rearmAndroidAuto()
                } else if (wirelessCarPlay) {
                    if (prepareCarPlayStart(saved) && preferences.effectiveCarPlaySettings.first() == saved && currentCarPlaySave()) {
                        carPlayCoordinator.connectForExplicitReconnect(true, ::createCarPlayRuntime)
                    }
                } else {
                    _carPlayStartupGuidance.value = null
                    if (aaEnabled) rearmAndroidAuto()
                }
                unifiedUsbManager?.retryCandidates()
            } finally { usbDispatchMutex.unlock() }
            startUnifiedUsb()
        }
    }
    private fun cancelCarPlayWakeRestart(suppressUntilRequested: Boolean = true) {
        carPlayIgnitionRestart.cancel(suppressUntilRequested)
        carPlayWakeJob.getAndSet(null)?.cancel()
        _carPlayWakeReconnect.value = false
    }

    fun dismissCarPlayWakeReconnect() { _carPlayWakeReconnect.value = false }

    fun retryCarPlayAfterWake() {
        if (!_carPlayWakeReconnect.value) return
        dismissCarPlayWakeReconnect()
        if (!com.openautolink.app.input.IgnitionMonitor.isOffOrLocked() &&
            !carPlayWakeBlockedByAnotherOwner() && !_carPlayState.value.evidence.videoRendered) {
            reconnectCarPlay(afterWake = true)
        }
    }

    private fun carPlayWakeBlockedByAnotherOwner(): Boolean =
        usbOverrideGeneration != null || usbCarPlayRuntime != null || sessionManager.externalUsbTransport ||
            _usbHotPlugPrompt.value != null ||
            sessionManager.sessionState.value.let { it == SessionState.CONNECTED || it == SessionState.STREAMING } ||
            sessionManager.callState?.value?.let { it != com.openautolink.app.audio.CallState.IDLE } == true ||
            com.openautolink.carplaylab.telecom.ManagedTelecomExperiment.get(getApplication()).hasAdmittedCall

    private fun restoreMainActivityAfterIgnition(driveStillRunning: () -> Boolean) {
        val app = getApplication<Application>()
        val launch = android.content.Intent(app, com.openautolink.app.MainActivity::class.java).apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        if (!driveStillRunning()) return
        runCatching { app.startActivity(launch) }
            .onSuccess { OalLog.i(TAG, "Ignition foreground restore: MainActivity request accepted") }
            .onFailure { failure -> OalLog.w(TAG, "Ignition foreground restore unavailable: ${failure.javaClass.simpleName}") }
    }

    private suspend fun collectCarPlayIgnition() {
        val ignition = com.openautolink.app.input.IgnitionMonitor
        var previousRaw: Int? = null
        var offDrive: Long? = null
        ignition.ignitionState.collect { raw ->
            val previous = previousRaw
            previousRaw = raw
            val drive = offDrive
            offDrive = if (raw == 2) ignition.gmProjectionEpoch().generation else null
            if (previous == 2 && raw == 4 && drive != null) {
                fun driveStillRunning() = ignition.ignitionState.value.let { it == 4 || it == 5 } &&
                    ignition.gmProjectionEpoch().permits(drive)
                viewModelScope.launch {
                    CarPlayIgnitionForegroundPolicy.restoreAfterPreferences(previous, raw,
                        androidAutoEnabled = { preferences.projectionConnectionPolicy.state.value.androidAutoAllowed },
                        carPlayEnabled = { preferences.effectiveCarPlaySettings.first().enabled },
                        driveStillRunning = ::driveStillRunning,
                        launch = { restoreMainActivityAfterIgnition(::driveStillRunning) })
                }
            }
            // CarPlay can lose the socket before the VHAL OFF event. Release its
            // retained wireless selection as well as the runtime; a new drive has no incumbent.
            val wasWireless = _carPlayState.value.selected &&
                usbOverrideGeneration == null && usbCarPlayRuntime == null && !sessionManager.externalUsbTransport
            val configuredWireless = if (raw == 4 || raw == 5) {
                val saved = preferences.effectiveCarPlaySettings.first()
                usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode)
            } else false
            when (val action = carPlayIgnitionRestart.ignite(raw, wasWireless, configuredWireless)) {
                CarPlayIgnitionRestartPolicy.Action.None -> Unit
                CarPlayIgnitionRestartPolicy.Action.Stop -> {
                    carPlayWakeJob.getAndSet(null)?.cancel()
                    invalidateGmHandoffOffer()
                    gmLastCarPlayRevision = null
                    gmNextWppAt = 0L
                    _carPlayWakeReconnect.value = false
                    preparedCarPlayJob.getAndSet(null)?.cancel()
                    preparingWirelessCarPlay.value = false
                    _carPlayStartupGuidance.value = null
                    if (wasWireless) carPlayCoordinator.retireWirelessForIgnition(admission = { !usbOwnsProjection() })
                }
                is CarPlayIgnitionRestartPolicy.Action.Restart -> {
                    val ignitionEpoch = com.openautolink.app.input.IgnitionMonitor.gmProjectionEpoch().generation
                    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        restartCarPlayAfterIgnition(action, ignitionEpoch)
                    }
                    carPlayWakeJob.getAndSet(job)?.cancel()
                    job.invokeOnCompletion { carPlayWakeJob.compareAndSet(job, null) }
                    job.start()
                }
            }
        }
    }

    private suspend fun restartCarPlayAfterIgnition(ticket: CarPlayIgnitionRestartPolicy.Action.Restart, ignitionEpoch: Long) {
        val ignition = com.openautolink.app.input.IgnitionMonitor
        val aaTransport = preferences.effectiveDirectTransport.first()
        val enabledAa = preferences.projectionConnectionPolicy.androidAutoAllowed &&
            aaTransport != AppPreferences.DIRECT_TRANSPORT_USB
        fun startupRequested() = permitsWireless(WirelessDriveChoice.Phone.CARPLAY) && carPlayIgnitionRestart.isStartupCurrent(ticket) &&
            ignition.gmProjectionEpoch().permits(ignitionEpoch) &&
            preferences.projectionConnectionPolicy.wirelessAllowed &&
            !com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused() &&
            !carPlayWakeBlockedByAnotherOwner()
        fun mayTry() = carPlayIgnitionRestart.isCurrent(ticket) && startupRequested() && !_carPlayState.value.selected
        OalLog.i(TAG, "CarPlay wake: ignition-on, waiting for the previous owner and Bluetooth/radio readiness")
        // Warm GM boots can report ignition ON before Bluetooth becomes usable.
        // The receiver owns the separate bounded network/handover startup once admitted.
        var adopted = false
        var reportedPreparationMiss = false
        val readiness = kotlinx.coroutines.withTimeoutOrNull(185_000) {
            // Stop completion alone is not release. Await the coordinator's publication
            // after exact retirement before opening either wireless admission path.
            _carPlayState.first { !it.selected }
            if (!carPlayIgnitionRestart.isCurrent(ticket) || !ignition.gmProjectionEpoch().permits(ignitionEpoch) ||
                usbOwnsProjection()) return@withTimeoutOrNull false
            if (enabledAa) {
                if (aaTransport == AppPreferences.DIRECT_TRANSPORT_WPP) connectForWppRearm(source = "ignition")
                else connect()
            }
            if (!mayTry()) return@withTimeoutOrNull false
            while (mayTry()) {
                val saved = preferences.effectiveCarPlaySettings.first()
                if (!usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode)) return@withTimeoutOrNull false
                // Busy remains set until the coordinator acknowledges exact retirement. Never
                // wait under the USB/protocol handoff mutex or resurrect an older Surface.
                // A fresh automatic attempt selects the layer that creates the Surface.
                // The runtime factory awaits the actual Surface after claiming ownership.
                if (!_carPlayState.value.busy &&
                    saved.videoError() == null && carPlayStartupIssue(saved) == null) {
                    val preparation = if (enabledAa) kotlinx.coroutines.CompletableDeferred<Boolean>() else null
                    val accepted = usbDispatchMutex.withLock {
                        if (!mayTry() || _carPlayState.value.busy ||
                            preferences.effectiveCarPlaySettings.first() != saved || !mayTry()) false
                        else {
                            _carPlayAutomaticResolution.value = saved.usesWindowGeometry
                            _carPlayDisplay.value = saved.displayRequest()
                            _carPlayStartupGuidance.value = null
                            currentCoroutineContext().ensureActive()
                            if (preparation != null) queueWirelessCarPlay(saved, quietStartupFailure = true,
                                onPreparationComplete = { preparation.complete(it) }, stillRequested = ::startupRequested)
                                else connectSavedWirelessCarPlay(saved, stillRequested = ::startupRequested)
                        }
                    }
                    if (accepted) {
                        // Queue admission only starts Bluetooth preparation. Keep the wake ticket
                        // until a receiver takes ownership or the original readiness budget ends.
                        adopted = preparation?.await() ?: true
                        if (adopted) return@withTimeoutOrNull true
                        if (!reportedPreparationMiss && mayTry()) {
                            reportedPreparationMiss = true
                            OalLog.i(TAG, "CarPlay wake: preparation ended without admission; retrying while ready")
                        }
                    }
                }
                kotlinx.coroutines.delay(750)
            }
            false
        }
        val outcome = when {
            !adopted -> if (readiness == null) "readiness-timeout" else "canceled"
            else -> {
                OalLog.i(TAG, "CarPlay wake: fresh wireless attempt admitted; awaiting first frame")
                val state = kotlinx.coroutines.withTimeoutOrNull(155_000) {
                    _carPlayState.first { !it.selected || !it.busy || it.failure != null || it.evidence.videoRendered }
                }
                when {
                    state == null -> "video-timeout"
                    state.evidence.videoRendered -> "rendered"
                    !state.selected -> "canceled"
                    state.failure != null -> "reported-failure" // The existing typed failure dialog owns retry.
                    else -> "ended-without-video"
                }
            }
        }
        if (!carPlayIgnitionRestart.finish(ticket, keepStartup = adopted)) return
        OalLog.i(TAG, "CarPlay wake: outcome=$outcome")
        if (!enabledAa && (outcome == "readiness-timeout" || outcome == "video-timeout" || outcome == "ended-without-video")) {
            _carPlayWakeReconnect.value = !com.openautolink.app.input.IgnitionMonitor.isOffOrLocked() &&
                !carPlayWakeBlockedByAnotherOwner() && !_carPlayState.value.evidence.videoRendered
        }
    }

    fun stopCarPlay() {
        wirelessCommandEpoch.incrementAndGet()
        preparedCarPlayJob.getAndSet(null)?.cancel()
        preparingWirelessCarPlay.value = false
        pauseGmHandoff()
        projectionLaunchPolicy.suppress()
        carPlayAttemptEpoch.incrementAndGet()
        cancelCarPlayWakeRestart()
        carPlayCoordinator.stop()
    }
    fun dismissCarPlayFailure() { carPlayCoordinator.dismissFailure() }
    fun returnToAndroidAuto() {
        // A wired failure already restored AA after exact retirement. Do not reconnect it again.
        if (!_carPlayState.value.selected) { dismissCarPlayFailure(); return }
        if (preferences.projectionConnectionPolicy.wirelessAllowed && usbOverrideGeneration == null &&
            usbCarPlayRuntime == null && !sessionManager.externalUsbTransport) {
            selectWirelessAndroidAuto()
            return
        }
        if (!preferences.projectionConnectionPolicy.androidAutoAllowed) { dismissCarPlayFailure(); return }
        cancelCarPlayWakeRestart()
        if (gmFollowBound && usbOverrideGeneration == null && usbCarPlayRuntime == null && !sessionManager.externalUsbTransport) {
            invalidateGmHandoffOffer()
            gmFollowPaused = false
            gmForceAndroidAuto = true
            gmReturnRequested = true
            gmRetry = null
            return
        }
        carPlayCoordinator.returnToAndroidAuto {
            viewModelScope.launch {
                carPlayRuntime = null
                synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                connect()
            }
        }
    }
    // One atomic mode-qualified receipt; never pair a new mode with an old viewport input.
    private data class CarPlayViewportReceipt(
        val displayMode: String,
        val input: com.openautolink.carplaylab.media.CarPlayAutoScalePolicy.Input,
    )
    private val carPlayViewport = kotlinx.coroutines.flow.MutableStateFlow<CarPlayViewportReceipt?>(null)
    private val _carPlayAutomaticResolution = MutableStateFlow(false)
    val carPlayAutomaticResolution = _carPlayAutomaticResolution.asStateFlow()

    /** Parent SurfaceChanged callback supplies the measured viewport and its owning Display.
     * Resize only updates the NEXT receiver snapshot; no active protocol/decoder renegotiation.
     */
    @Suppress("DEPRECATION")
    fun onCarPlayViewportChanged(width: Int, height: Int, display: android.view.Display?, displayMode: String? = null) {
        if (displayMode == null || width <= 0 || height <= 0) {
            carPlayViewport.value = null
            return
        }
        val metrics = android.util.DisplayMetrics()
        val detected = runCatching {
            check(display != null && display.isValid)
            display.getRealMetrics(metrics)
        }.isSuccess
        carPlayViewport.value = CarPlayViewportReceipt(displayMode,
            com.openautolink.carplaylab.media.CarPlayAutoScalePolicy.Input(
                width, height, if (detected) metrics.widthPixels else 0,
                if (detected) metrics.heightPixels else 0,
                if (detected) metrics.xdpi.toDouble() else Double.NaN,
                if (detected) metrics.ydpi.toDouble() else Double.NaN,
                if (detected) metrics.densityDpi else 0,
            ),
        )
    }
    fun onCarPlaySurfaceAvailable(surface: Surface) {
        carPlaySurface.value = surface
        carPlayCoordinator.attachSurface(surface)
    }
    fun onCarPlaySurfaceDestroyed(surface: Surface) {
        if (carPlaySurface.value !== surface) return
        carPlaySurface.value = null
        carPlayViewport.value = null
        carPlayCoordinator.detachSurface(surface)
    }
    fun onCarPlayTouch(event: MotionEvent, width: Int, height: Int) {
        val pointers = (0 until event.pointerCount).map { index ->
            com.openautolink.app.carplay.CarPlayPointer(event.getPointerId(index), event.getX(index), event.getY(index))
        }
        carPlayRuntime?.touch(event.actionMasked, event.actionIndex, pointers, width, height)
        usbCarPlayRuntime?.touch(event.actionMasked, event.actionIndex, pointers, width, height)
    }
    @Volatile private var selectedNetworkInterfaceName: String = ""
    @Volatile private var lastTransportNetworkEventAt: Long = 0L
    private val trackedTransportNetworks = mutableSetOf<Long>()

    /** Suppress config_echo DataStore writes while Settings is open. */
    fun setSettingsOpen(open: Boolean) {
    }

    /**
     * Push the OS-reported safe-area insets (system bars ∪ display cutouts)
     * down to SessionManager so the next start()/reconnect() can use them
     * as fallback for AA `content_insets` when the user hasn't manually
     * overridden them in settings.
     */
    fun setSystemInsets(top: Int, bottom: Int, left: Int, right: Int) {
        sessionManager.setSystemInsets(top, bottom, left, right)
    }

    /**
     * Push the live render-rect dims (Compose Box content area after
     * displayMode padding) and the panel's reported DPI down to
     * SessionManager so auto-DPI math can pick a density that produces
     * native-AAOS-equivalent UI sizes regardless of displayMode.
     */
    fun setRenderRect(widthPx: Int, heightPx: Int, panelDpi: Int, displayMode: String? = null) {
        sessionManager.setRenderRect(widthPx, heightPx, panelDpi, displayMode)
    }


    private val steeringWheelController = SteeringWheelController(
        sendMessage = { buttonMessage ->
            viewModelScope.launch {
                sessionManager.sendControlMessage(buttonMessage)
            }
        },
        audioManager = audioManager
    )

    private val _phoneName = MutableStateFlow<String?>(null)
    private val _videoStats = MutableStateFlow(VideoStats())
    private val _audioStats = MutableStateFlow(AudioStats())
    private var videoStatsJob: Job? = null
    private var audioStatsJob: Job? = null
    private val _showStats = MutableStateFlow(false)
    private val _showPhoneChooser = MutableStateFlow(false)
    /**
     * Transient status surfaced inside the Car Hotspot chooser. Set when the
     * directed warm-cache loop has been trying without success long enough
     * that the user should verify their setup. Cleared on next select / dismiss.
     */
    /** Current AA transport; CarPlay preferences never alter this selection. */
    val directTransport = preferences.effectiveDirectTransport
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences.DEFAULT_DIRECT_TRANSPORT)

    /** Compatibility with the legacy LAN picker; a direct WPP peer is not a discovered host. */
    val bluetoothPhoneHost: StateFlow<String?> = MutableStateFlow<String?>(null).asStateFlow()

    private val _carHotspotChooserMessage = MutableStateFlow<String?>(null)
    val carHotspotChooserMessage: StateFlow<String?> = _carHotspotChooserMessage.asStateFlow()
    private val _fileLoggingActive = MutableStateFlow(false)
    private val _fileLoggingPath = MutableStateFlow<String?>(null)
    private var fileLogWriter: FileLogWriter? = null
    private var logcatCapture: LogcatCapture? = null

    // Upload feedback belongs to the ViewModel, not the disposable menu.
    private val logUploadAction = LogUploadAction()

    // Pending surface — stored when surfaceCreated fires before decoder exists.
    // Attached to decoder on session start or when decoder becomes available.
    /** Rate-limit for the "no codec dimensions, dropping touch" warning. */
    private var lastNoTouchSizeWarnAt = 0L
    /** Rate-limit the positive touch-space mapping marker in uploaded logs. */
    private var lastTouchMappingLogAt = 0L

    private var pendingSurface: Surface? = null
    private var pendingSurfaceWidth: Int = 0
    private var pendingSurfaceHeight: Int = 0
    private var surfaceDebounceJob: kotlinx.coroutines.Job? = null

    private val transportNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handleTransportNetworkUpdate(network, "available")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            handleTransportNetworkUpdate(network, "capabilities")
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            handleTransportNetworkUpdate(network, "link")
        }

        override fun onLost(network: Network) {
            val handle = network.networkHandle
            val wasTracked = synchronized(trackedTransportNetworks) {
                trackedTransportNetworks.remove(handle)
            }
            if (!wasTracked) return
            requestTransportReconnect("lost")
        }
    }

    val uiState: StateFlow<ProjectionUiState> = combine(
        sessionManager.sessionState,
        sessionManager.statusMessage,
        _phoneName,
        _videoStats,
        _audioStats,
        _showStats,
        sessionManager.currentManeuver,
        sessionManager.phoneBatteryLevel,
        sessionManager.phoneBatteryCritical,
        sessionManager.voiceSessionActive,
        preferences.displayMode,
        preferences.safeAreaTop,
        preferences.safeAreaBottom,
        preferences.safeAreaLeft,
        preferences.safeAreaRight,
        sessionManager.phoneSignalStrength,
        preferences.videoScalingMode,
        sessionManager.wifiFrequencyMhz,
        preferences.aaDpi,
        sessionManager.effectiveDpi,
        preferences.aaPixelAspect,
        preferences.aaWidthMargin,
        preferences.aaHeightMargin,
        preferences.aaAutoMargins,
        _fileLoggingActive,
        _fileLoggingPath,
        preferences.fileLoggingEnabled,
        preferences.logUploadEnabled,
        logUploadAction.feedback,
        preferences.simulateIgnitionButton,
        sessionManager.reconnectAttempt,
        preferences.overlayStatsButton,
        preferences.overlayPhoneSwitchButton,
        preferences.overlayReconnectButton,
        preferences.projectionConnectionPolicy.state,
        startupChoice.map { it != null }, preparingWirelessCarPlay, alwaysInPark,
    ) { values ->
        ProjectionUiState(
            sessionState = values[0] as SessionState,
            statusMessage = values[1] as String,
            phoneName = values[2] as? String,
            videoStats = values[3] as VideoStats,
            audioStats = values[4] as AudioStats,
            showStats = values[5] as Boolean,
            maneuver = values[6] as? ManeuverState,
            phoneBatteryLevel = values[7] as? Int,
            phoneBatteryCritical = values[8] as Boolean,
            voiceSessionActive = values[9] as Boolean,
            displayMode = values[10] as String,
            safeAreaTop = values[11] as Int,
            safeAreaBottom = values[12] as Int,
            safeAreaLeft = values[13] as Int,
            safeAreaRight = values[14] as Int,
            phoneSignalStrength = values[15] as? Int,
            videoScalingMode = values[16] as String,
            wifiFrequencyMhz = values[17] as Int,
            aaDpi = values[18] as Int,
            effectiveDpi = values[19] as Int,
            aaPixelAspect = values[20] as Int,
            aaWidthMargin = values[21] as Int,
            aaHeightMargin = values[22] as Int,
            aaAutoMargins = values[23] as Boolean,
            fileLoggingActive = values[24] as Boolean,
            fileLoggingPath = values[25] as? String,
            fileLoggingEnabled = values[26] as Boolean,
            uploadEnabled = values[27] as Boolean,
            uploadState = (values[28] as LogUploadFeedback).state,
            uploadStatusMessage = (values[28] as LogUploadFeedback).message,
            simulateIgnitionButton = values[29] as Boolean,
            reconnectAttempt = values[30] as Int,
            overlayStatsButton = values[31] as Boolean,
            overlayPhoneSwitchButton = values[32] as Boolean,
            overlayReconnectButton = values[33] as Boolean,
            androidAutoEnabled = (values[34] as com.openautolink.app.transport.ProjectionConnectionPolicy.Snapshot).androidAutoAllowed,
            showWirelessStartupChoice = values[35] as Boolean,
            preparingWirelessCarPlay = values[36] as Boolean,
            alwaysInPark = values[37] as Boolean,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        ProjectionUiState()
    )

    // Guards file-logging start/stop. Declared HERE (before the init blocks) and
    // eagerly initialized — NOT `by lazy` — because the always-log collector in
    // init { } can touch it synchronously during construction (DataStore emits
    // its cached value immediately), which raced the lazy delegate's own
    // initialization and NPE'd in the ViewModel constructor on the main thread
    // (launch-time crash, issue #44). Eager + early declaration removes the race.
    private val fileLogToggleLock = Any()

    init {
        registerTransportNetworkCallback()
        viewModelScope.launch { collectCarPlayIgnition() }
        viewModelScope.launch {
            val power = com.openautolink.app.input.IgnitionMonitor
            combine(power.ignitionState, power.gearSelection, preferences.projectionConnectionPolicy.state,
                sessionManager.sessionState, _carPlayState, alwaysInPark,
                sessionManager.callState ?: kotlinx.coroutines.flow.flowOf(com.openautolink.app.audio.CallState.IDLE)) { Unit }.collect {
                refreshWirelessStartupChoice()
            }
        }
        viewModelScope.launch {
            preferences.effectiveCarPlaySettings.map { it.enabled }.distinctUntilChanged().collect { enabled ->
                if (!enabled && _carPlayState.value.selected && usbOverrideGeneration == null && usbCarPlayRuntime == null &&
                    sessionManager.callState?.value?.let { it != com.openautolink.app.audio.CallState.IDLE } != true &&
                    !com.openautolink.carplaylab.telecom.ManagedTelecomExperiment.get(getApplication()).hasAdmittedCall) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        usbDispatchMutex.lock()
                        try {
                            releaseCarPlayUsbOwner()
                            if (usbOverrideGeneration == null) restoreNormalProjection()
                        } finally { usbDispatchMutex.unlock() }
                    }
                }
            }
        }

        // Key remaps belong to this process-scoped input controller, not to an
        // individual AA protocol session. Keep it bound to DataStore so an
        // assignment replaces the live map immediately; Save & Reconnect only
        // restarts the AA protocol session and does not recreate this ViewModel.
        viewModelScope.launch {
            preferences.keyRemap.distinctUntilChanged()
                .collect { serialized ->
                    val map = KeyRemapParser.parse(serialized)
                    steeringWheelController.customKeyMap = map
                    OalLog.i(
                        "input",
                        "Applied custom key map update: count=${map.size} mappings=$map",
                    )
                }
        }

        // Attach the surface as soon as a decoder exists, in addition to the
        // state-change path below. Either one alone can miss: the state observer
        // needs a transition it may not see, and onSurfaceAvailable silently does
        // nothing when the decoder has not been created yet.
        // Hop to the ViewModel scope: the decoder is created on whichever thread
        // starts the session, and surface attach must not run there.
        sessionManager.onDecoderCreated = {
            viewModelScope.launch {
                attachPendingSurface()
                bindCurrentStatsCollectors()
            }
        }

        // Collect video and audio stats when streaming
        viewModelScope.launch {
            sessionManager.sessionState.collect { state ->
                val usbGeneration = usbAaStartedGeneration
                if (state == SessionState.IDLE && usbGeneration != null) {
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        usbDispatchMutex.lock()
                        try {
                            if (usbOverrideGeneration == usbGeneration && usbAaStartedGeneration == usbGeneration) {
                                sessionManager.stop()
                                unifiedUsbManager?.failedAdmission(usbGeneration)
                            }
                        } finally { usbDispatchMutex.unlock() }
                    }
                }
                // Attach pending surface when decoder becomes available
                if (state == SessionState.CONNECTED ||
                    state == SessionState.STREAMING) {
                    attachPendingSurface()
                }
                if (state == SessionState.STREAMING) {
                    bindCurrentStatsCollectors()
                }
            }
        }
    }

    /** Bind the overlay to the current decoder/player, never a retired one. */
    private fun bindCurrentStatsCollectors() {
        videoStatsJob?.cancel()
        audioStatsJob?.cancel()
        _videoStats.value = VideoStats()
        _audioStats.value = AudioStats()
        sessionManager.videoStats?.let { statsFlow ->
            videoStatsJob = viewModelScope.launch {
                statsFlow.collect { stats -> _videoStats.value = stats }
            }
        }
        sessionManager.audioStats?.let { statsFlow ->
            audioStatsJob = viewModelScope.launch {
                statsFlow.collect { stats -> _audioStats.value = stats }
            }
        }
        DiagnosticLog.i(
            "video",
            "Stats collectors rebound: video=${sessionManager.videoStats != null} " +
                "audio=${sessionManager.audioStats != null}",
        )
    }

    @Volatile private var hasConnected = false
    /**
     * Set while a [connect] coroutine is between claiming the slot and
     * handing off to [SessionManager.start]. Prevents the parallel-connect
     * storm we saw in early logs (21 simultaneous connect() invocations
     * each running the full resolve pipeline).
     */
    @Volatile private var connectInFlight = false
    /** Throttle for the auto-reconnect collector (Car Hotspot mode). */
    @Volatile private var lastAutoReconnectAttemptMs: Long = 0L
    private val AUTO_RECONNECT_MIN_GAP_MS = 10_000L
    /**
     * mDNS-only grace window inside [resolveCarHotspotPhone]. mDNS is
     * passive and zero-cost, so we always give it a brief head-start
     * before kicking the active /24 sweep.
     */
    private val MDNS_GRACE_MS = 3_000L
    /**
     * "Head-start" grace given to the default phone when it isn't the
     * first one to surface in discovery. If a non-default known phone
     * shows up first, we wait this long for the default to also appear
     * before committing. Keeps the default winning in races where both
     * phones advertise within a small window of each other (common when
     * both companions are pre-warmed) without sacrificing fallback speed
     * when the default genuinely isn't going to arrive.
     */
    private val DEFAULT_HEAD_START_MS = 500L
    /**
     * Background sweep cadence while idle in Car Hotspot mode with a
     * default phone set. Covers two scenarios where mDNS alone wouldn't
     * surface the phone: (1) mid-drive session drops where mDNS is
     * filtered (e.g. AAOS 13 IPv6-only NSD), (2) car wake-from-sleep
     * before the WiFi callback fires. The sweep is fast (~400ms wall
     * time, 128-way parallel) and only runs while idle, so the cost is
     * negligible.
     */
    private val IDLE_SWEEP_INTERVAL_MS = 15_000L
    /**
     * Shorter sweep interval used briefly after a resolve failure (45s
     * give-up). Collapses the worst-case "phone joined the AP right after
     * we gave up" recovery time from ~15s to ~3s. Returns to the regular
     * cadence after [FAST_SWEEP_WINDOW_MS].
     */
    private val FAST_IDLE_SWEEP_INTERVAL_MS = 3_000L
    /** How long after a resolve failure we run the faster sweep cadence. */
    private val FAST_SWEEP_WINDOW_MS = 90_000L
    /** elapsedRealtime stamp of the last resolve failure, or 0 if none. */
    @Volatile private var lastResolveFailureMs: Long = 0L
    /**
     * Wake-gap threshold above which the in-memory active phone pick is
     * cleared so the persisted default phone re-wins. Anything past this is
     * presumed to be a "new visit to the car": mid-drive WiFi blips and brief
     * pauses are typically under 30s, while AAOS actually suspending the SoC
     * long enough to produce a >1 min gap means the user almost certainly
     * left the car (or the car genuinely powered down). Tunable from
     * always-USB-log captures once we have real wake-gap data.
     */
    private val LONG_WAKE_CLEAR_ACTIVE_PHONE_MS = 60_000L  // 1 minute
    /**
     * Consecutive auto-reconnect attempts after which we escalate to the
     * phone picker. Auto-reconnect with backoff is fine for short blips but
     * if we're this far in, the user needs to intervene (wrong phone,
     * companion not running, network change).
     *
     * Tuning: each TCP attempt is `CONNECT_TIMEOUT_MS` (5s) + `RETRY_DELAY_MS`
     * (3s) = 8s, so threshold=2 surfaces the picker ~16s after the user
     * gets in the car, vs ~24s at threshold=3. WiFi blips that come back
     * within 5-10s still ride out cleanly because the auto-reconnect
     * counter resets the moment a connection succeeds — even if the picker
     * has opened, the chooser-auto-close fix slams it shut on STREAMING.
     */
    private val PICKER_ESCALATION_THRESHOLD = 2
    /**
     * Minimum wake gap that should force an auto-reconnect re-arm. Short
     * pause/resume blips (sub-second) shouldn't trigger; anything that looks
     * like the head unit actually suspended should.
     */
    private val WAKE_AUTO_RECONNECT_MIN_GAP_MS = 3_000L

    /**
     * Cooldown held after a successful [doConnect] before [connectInFlight]
     * is released. sessionState transitions from IDLE → CONNECTING are not
     * always synchronous with start(); without this guard, the auto-reconnect
     * collector can fire a second [connect] mid-handshake and abort the
     * in-flight aasdk session with `AASDK Error 30` (OPERATION_ABORTED).
     */
    private val CONNECT_SETTLE_MS = 2_000L
    private val connectLock = Any()

    fun connect() {
        connect(overrideIp = null, wppRearmSource = null)
    }

    /**
     * Connect with an optional one-shot IP override (e.g. user picked a
     * specific phone in the Car Hotspot chooser). The override is captured
     * by-value here so a concurrent caller can't race on a shared field.
     */
    fun connect(overrideIp: String?) {
        connect(overrideIp = overrideIp, wppRearmSource = null)
    }

    private fun connectForWppRearm(source: String) {
        connect(overrideIp = null, wppRearmSource = source)
    }

    private fun connect(overrideIp: String?, wppRearmSource: String?) {
        if (!preferences.projectionConnectionPolicy.androidAutoAllowed || !permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO)) return
        if (com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused()) return
        if (usbOverrideGeneration != null) return
        if (preferences.projectionConnectionPolicy.state.value.wiredOnly) {
            viewModelScope.launch { startUnifiedUsb() }; return
        }
        val policyEpoch = usbPolicyEpoch.get()
        val connectionRevision = preferences.projectionConnectionPolicy.state.value.revision
        if (com.openautolink.app.carplay.CarPlayOwnership.process.blocksAndroidAuto) return
        fun logWppRearmRejected(reason: String) {
            wppRearmSource?.let { source ->
                OalLog.i(TAG, "WPP rearm rejected: source=$source reason=$reason")
            }
        }

        // Open the chooser instead of auto-connecting when:
        //   - "Always ask" is on (Behavior 2), OR
        //   - No default phone is set yet (first-run or after Forget — the
        //     user hasn't told us which phone to prefer, so don't guess).
        // Explicit picks pass overrideIp and bypass this gate entirely.
        //
        // IMPORTANT: read these prefs via `.first()` instead of `.value` on
        // the stateIn StateFlows — the StateFlows seed an INITIAL VALUE
        // (empty / DEFAULT_*) before DataStore has actually emitted, so a
        // connect() called immediately after Activity creation (e.g. from
        // the projection screen's DisposableEffect) saw stale "no default
        // phone" and popped the chooser even when the user had a saved
        // default. DataStore's Flow guarantees the first emission carries
        // the persisted value, so awaiting it here is correct and cheap.
        if (overrideIp == null) {
            // Suppress auto-connect when ignition is known to be OFF/LOCK.
            // AAOS dispatches a "ghost wake" (onCreate → onPause → onStop)
            // ~2 minutes after ignition off; without this gate we burn the
            // full 45s "no IPv4 interface — awaiting WiFi" timeout into a
            // dead AP. Null state == unknown == don't block (covers genuine
            // cold starts before the Car API has reported a value).
            if (com.openautolink.app.input.IgnitionMonitor.isOffOrLocked()) {
                OalLog.i(
                    TAG,
                    "Auto-connect suppressed — ignition state = ${com.openautolink.app.input.IgnitionMonitor.ignitionState.value} " +
                        "(off ${com.openautolink.app.input.IgnitionMonitor.msSinceIgnitionOff()}ms ago)",
                )
                logWppRearmRejected("ignition-off")
                return
            }
            // Acquire the in-flight slot synchronously before suspending so
            // concurrent connect() callers don't all race past the gate.
            synchronized(connectLock) {
                if (hasConnected && sessionManager.sessionState.value != SessionState.IDLE) {
                    sessionManager.ensureClusterAlive()
                    logWppRearmRejected("session-not-idle")
                    return
                }
                if (connectInFlight) {
                    OalLog.d(TAG, "connect() ignored — another connect coroutine is already in flight")
                    logWppRearmRejected("connect-in-flight")
                    return
                }
                connectInFlight = true
                hasConnected = true
            }
            // IO: this block reaches SessionManager.start(), which does a
            // runBlocking DataStore read and brings up the whole session. On
            // Dispatchers.Main that is a UI-thread stall waiting on disk.
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                var settle = false
                try {
                    val mode = preferences.connectionMode.first()
                    // Both USB and WPP own their own connection path — neither
                    // needs the phone chooser, because there is no discovery step
                    // to disambiguate.
                    val transport = preferences.effectiveDirectTransport.first()
                    if (wppRearmSource != null &&
                        transport != AppPreferences.DIRECT_TRANSPORT_WPP
                    ) {
                        OalLog.i(TAG, "WPP rearm rejected: source=$wppRearmSource " +
                            "reason=transport-changed current=$transport")
                        return@launch
                    }
                    if (transport == AppPreferences.DIRECT_TRANSPORT_USB) {
                        startUnifiedUsb()
                        return@launch
                    }
                    if (transport == AppPreferences.DIRECT_TRANSPORT_HOTSPOT &&
                        mode == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT) {
                        val defaultId = preferences.defaultPhoneId.first()
                        val askMode = preferences.alwaysAskPhone.first()
                        val noDefault = defaultId.isBlank()
                        if (noDefault || askMode) {
                            val reason = when {
                                askMode && noDefault -> "always-ask + no default"
                                askMode -> "always-ask is on"
                                else -> "no default phone set"
                            }
                            OalLog.i(TAG, "Opening chooser instead of auto-connecting: $reason")
                            _showPhoneChooser.value = true
                            phoneDiscovery.start()
                            return@launch
                        }
                    }
                    doConnect(overrideIp = null, wppRearmSource = wppRearmSource, policyEpoch = policyEpoch, connectionRevision = connectionRevision)
                    settle = true
                } catch (e: Exception) {
                    wppRearmSource?.let { source ->
                        OalLog.e(TAG, "WPP rearm outcome: source=$source " +
                            "ownerInstalled=false error=${e.message}")
                    }
                    OalLog.e(TAG, "connect() failed: ${e.message}")
                } finally {
                    // Hold the in-flight slot briefly so sessionState has
                    // time to transition out of IDLE — otherwise a second
                    // auto-reconnect edge (mDNS resolved + sweep result)
                    // can race past the state guard mid-handshake and tear
                    // down the in-flight session with AASDK Error 30.
                    if (settle) kotlinx.coroutines.delay(CONNECT_SETTLE_MS)
                    connectInFlight = false
                }
            }
            return
        }

        // Explicit override (chooser tap) — bypass the chooser-open gate and
        // run the connect pipeline directly.
        synchronized(connectLock) {
            if (hasConnected && sessionManager.sessionState.value != SessionState.IDLE) {
                sessionManager.ensureClusterAlive()
                return
            }
            if (connectInFlight) {
                OalLog.d(TAG, "connect() ignored — another connect coroutine is already in flight")
                return
            }
            connectInFlight = true
            hasConnected = true
        }
        viewModelScope.launch {
            var settle = false
            try {
                doConnect(overrideIp, policyEpoch = policyEpoch, connectionRevision = connectionRevision)
                settle = true
            } catch (e: Exception) {
                OalLog.e(TAG, "connect() failed: ${e.message}")
            } finally {
                if (settle) kotlinx.coroutines.delay(CONNECT_SETTLE_MS)
                connectInFlight = false
            }
        }
    }

    /**
     * Inner connect — assumes the in-flight slot is already claimed and the
     * chooser-open gate has been cleared. Reads all remaining settings and
     * hands off to SessionManager.start.
     */
    private suspend fun doConnect(
        overrideIp: String?,
        wppRearmSource: String? = null,
        usbAdmission: Boolean = false,
        policyEpoch: Long = usbPolicyEpoch.get(),
        connectionRevision: Long = preferences.projectionConnectionPolicy.state.value.revision,
    ) {
            if (policyEpoch != usbPolicyEpoch.get() || (!usbAdmission && usbOverrideGeneration != null)) return
            if (!preferences.projectionConnectionPolicy.androidAutoAllowed) return
            val codec = preferences.videoCodec.first()
            val seedIdrThresholds = preferences.seedIdrThresholds.first()
            val micSrc = preferences.micSource.first()
            val scalingMode = preferences.videoScalingMode.first()
            val hotspotSsid = preferences.hotspotSsid.first()
            val hotspotPassword = preferences.hotspotPassword.first()
            val directTransport = if (usbAdmission) AppPreferences.DIRECT_TRANSPORT_USB else preferences.effectiveDirectTransport.first()
            if (!usbAdmission && directTransport == AppPreferences.DIRECT_TRANSPORT_USB) {
                startUnifiedUsb(); return
            }
            val loadedPolicy = preferences.projectionConnectionPolicy.state.first { it.loaded }
            if (!usbAdmission && loadedPolicy.revision != (if (connectionRevision == 0L) 1L else connectionRevision)) return
            val wirelessTicket = preferences.projectionConnectionPolicy.aaWirelessTicket()
            val wppInterfaceName = preferences.wppApInterface.first()
            if (directTransport == AppPreferences.DIRECT_TRANSPORT_WPP) {
                phoneDiscovery.setInterfaceConstraint(wppInterfaceName)
            } else {
                phoneDiscovery.setInterfaceConstraint(null)
            }
            wppRearmSource?.let {
                val rejection = WppWakeReconnectPolicy.preStartRejection(
                    wppSelectedNow = directTransport == AppPreferences.DIRECT_TRANSPORT_WPP,
                    ignitionOff = com.openautolink.app.input.IgnitionMonitor.isOffOrLocked(),
                    sessionIdle = sessionManager.sessionState.value == SessionState.IDLE,
                    currentWppOwnerPresent = sessionManager.hasCurrentWppOwner(),
                )
                if (rejection != null) {
                    OalLog.i(TAG, "WPP rearm rejected: source=$wppRearmSource reason=$rejection")
                    return
                }
            }
            val videoAutoNeg = preferences.videoAutoNegotiate.first()
            val aaRes = preferences.aaResolution.first()
            val aaDpi = preferences.aaDpi.first()
            val aaAutoDpi = preferences.aaAutoDpi.first()
            OalLog.i(TAG, "Connect with aaDpi=$aaDpi (auto=$aaAutoDpi) aaRes=$aaRes codec=$codec autoNeg=$videoAutoNeg")
            val aaWM = preferences.aaWidthMargin.first()
            val aaHM = preferences.aaHeightMargin.first()
            val aaPA = preferences.aaPixelAspect.first()
            val aaTargetLayoutDp = preferences.aaTargetLayoutWidthDp.first()
            val aaViewDistMm = preferences.aaViewingDistanceMm.first()
            val aaDecAddDepth = preferences.aaDecoderAdditionalDepth.first()
            val aaAutoM = preferences.aaAutoMargins.first()
            val videoFps = preferences.videoFps.first()
            val galVersion = preferences.galVersion.first()
            val driveSide = preferences.driveSide.first()
            val hideClock = preferences.hideAaClock.first()
            val hideSignal = preferences.hidePhoneSignal.first()
            val hideBattery = preferences.hideBatteryLevel.first()
            val gpsForwarding = preferences.gpsForwarding.first()

            // Safe area insets
            val saTop = preferences.safeAreaTop.first()
            val saBottom = preferences.safeAreaBottom.first()
            val saLeft = preferences.safeAreaLeft.first()
            val saRight = preferences.safeAreaRight.first()

            // Load volume offsets
            val volMedia = preferences.volumeOffsetMedia.first()
            val volNav = preferences.volumeOffsetNavigation.first()
            val volAssistant = preferences.volumeOffsetAssistant.first()

            // Resolve the effective IP for this connect attempt:
            //   1. Explicit [overrideIp] from the Car Hotspot chooser wins.
            //   2. In Car Hotspot mode, look up the default (or first
            //      currently-discovered) phone via [phoneDiscovery] and use
            //      its IP. If discovery hasn't surfaced anything yet, wait
            //      briefly before giving up.
            //   3. Fall back to the persistent manual-IP setting.
            val mode = preferences.connectionMode.first()
            // USB and WPP both short-circuit wireless resolution entirely: no
            // mDNS grace, no UDP broadcast, no /24 sweep.
            //   USB — the phone is on the cable and UsbConnectionManager owns it.
            //   WPP — the phone connects INBOUND to our advertised {ip, port}
            //         after the Bluetooth handshake, so there is nothing to
            //         discover and sweeping would just burn 20s before the
            //         listener is even bound.
            val skipWirelessResolve = directTransport == AppPreferences.DIRECT_TRANSPORT_USB ||
                directTransport == AppPreferences.DIRECT_TRANSPORT_WPP
            val carHotspotPhone = if (!skipWirelessResolve &&
                overrideIp == null && mode == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT) {
                // Long budget: with directed probing (no /24 sweep) this is
                // cheap — just one TCP probe per known IP every
                // [WARM_CACHE_RETRY_GAP_MS]. The user's guidance is to set a
                // static IP on the phone for the car's WiFi; once that's done
                // we want to keep retrying the known IP rather than nag the
                // user with a chooser. If the AP genuinely re-leased a new
                // IP, the user can press Scan in the chooser.
                //
                // Budget shortened from 45s → 20s: auto-recovery (ignition-ON
                // edge + fast idle sweep) typically lands within ~5s of
                // giveup anyway, so a long initial wait only delays the
                // first successful retry. We still cover the common
                // "phone joins AP shortly after car-on" case.
                resolveCarHotspotPhone(timeoutMs = 20_000)
            } else null
            val carHotspotIp: String? = carHotspotPhone?.let { phone ->
                // Append the discovered port if it differs from the canonical
                // companion port. Production phones all use 5277 so this is
                // usually a no-op; the debug discovery-injection broadcast
                // can specify other ports for emulator-via-USB testing.
                val host = phone.host ?: return@let null
                if (phone.port != 0 && phone.port != com.openautolink.app.transport.hotspot.TcpConnector.COMPANION_PORT) {
                    "$host:${phone.port}"
                } else {
                    host
                }
            }
            val manualIp = if (skipWirelessResolve) null else {
                val manualIpFromPrefs = if (preferences.manualIpEnabled.first()) {
                    preferences.manualIpAddress.first().takeIf { it.isNotBlank() }
                } else null
                overrideIp ?: carHotspotIp ?: manualIpFromPrefs
            }
            // WPP never has an IP to dial — the phone connects to US — so the
            // Car-Hotspot "couldn't resolve a phone, give up" branch below must
            // not run, or the session returns before startWpp() can bind the
            // listener and the advertised port stays dead.
            if (mode == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT && !skipWirelessResolve) {
                OalLog.i(
                    TAG,
                    "Car Hotspot connect: overrideIp=$overrideIp resolved=$carHotspotIp final=$manualIp",
                )
                // Track which phone we're dialing so the chooser can show
                // the ACTIVE badge correctly. Explicit picks set this in
                // selectCarHotspotPhone; auto-connect sets it here.
                if (overrideIp == null && carHotspotPhone != null) {
                    val pickedId = carHotspotPhone.phoneId
                    if (!pickedId.isNullOrBlank()) {
                        _activePhoneId.value = pickedId
                    }
                }
                // Resolve failed. Don't open the chooser yet — the periodic
                // sweep + WiFi onAvailable callbacks + ignition-ON edge keep
                // retrying behind the scenes, and the user is most often
                // just "phone hasn't joined the AP yet" on a fresh car-on.
                // We leave the existing reconnect-attempt machinery to
                // escalate to the chooser via PICKER_ESCALATION_THRESHOLD
                // only if recovery genuinely fails to land. Set the message
                // for whenever the chooser does eventually open, and update
                // the status banner so the UI reflects the wait.
                if (carHotspotPhone == null && manualIp == null) {
                    val defaultName = try {
                        knownPhonesStore.phones.first()
                            .firstOrNull { it.phoneId == defaultPhoneId.value }
                            ?.friendlyName
                    } catch (_: Exception) { null }
                    val who = defaultName ?: "your phone"
                    val noIface = !phoneDiscovery.hasAnyIpv4Interface()
                    _carHotspotChooserMessage.value = if (noIface) {
                        "Waiting for the car's WiFi network. Make sure the car hotspot is on " +
                            "(or that this head unit is connected to your phone's hotspot). " +
                            "We'll reconnect automatically as soon as it's available."
                    } else {
                        "Couldn't reach $who. Verify it's connected to this car's WiFi. " +
                            "If the connection looks good, tap your phone again. If its IP changed, press Scan."
                    }
                    OalLog.w(
                        TAG,
                        if (noIface) "Car Hotspot resolve gave up after 20s \u2014 no IPv4 interface, retrying silently"
                        else "Car Hotspot resolve gave up after 20s \u2014 retrying silently (auto-recovery handles it)",
                    )
                    // Mark a recent failure so the idle sweep cadence
                    // tightens for the next ~90s. Helps the auto-recovery
                    // land in ~5s instead of waiting up to 15s.
                    lastResolveFailureMs = SystemClock.elapsedRealtime()
                    return
                }
            }

            // Load default phone name for auto-connect
            val defaultPhone = preferences.defaultPhoneName.first()
            sessionManager.setDefaultPhoneName(defaultPhone)

            // Auto-DPI needs the renderer's measured size. Starting before
            // Compose has measured ships the user's MANUAL dpi to the phone
            // instead, and the projected UI comes up at the wrong scale until
            // something forces a rebuild — measured 2026-08-11, dpi=175 on the
            // first two sessions after launch and 131 on every one after.
            if (aaAutoDpi && !sessionManager.awaitRenderRect()) {
                OalLog.w(TAG, "Renderer never reported a size — starting with " +
                        "manual DPI; scaling may be wrong until reconnect")
            }

            sessionManager.start(
                admissionCheck = { policyEpoch == usbPolicyEpoch.get() &&
                    (if (usbAdmission) preferences.projectionConnectionPolicy.androidAutoAllowed
                    else permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO) && preferences.projectionConnectionPolicy.admitsAndroidAuto(wirelessTicket)) &&
                    (if (usbAdmission) usbOverrideGeneration != null && sessionManager.externalUsbTransport
                     else usbOverrideGeneration == null) },
                codecPreference = codec,
                micSourcePreference = micSrc,
                scalingMode = scalingMode,
                directTransport = directTransport,
                wppInterfaceName = wppInterfaceName,
                hotspotSsid = hotspotSsid,
                hotspotPassword = hotspotPassword,
                videoAutoNegotiate = videoAutoNeg,
                aaResolution = aaRes,
                aaDpi = aaDpi,
                aaAutoDpi = aaAutoDpi,
                aaWidthMargin = aaWM,
                aaHeightMargin = aaHM,
                aaPixelAspect = aaPA,
                aaTargetLayoutWidthDp = aaTargetLayoutDp,
                aaViewingDistanceMm = aaViewDistMm,
                aaDecoderAdditionalDepth = aaDecAddDepth,
                aaAutoMargins = aaAutoM,
                videoFps = videoFps,
                driveSide = driveSide,
                hideClock = hideClock,
                hideSignal = hideSignal,
                hideBattery = hideBattery,
                volumeOffsetMedia = volMedia,
                volumeOffsetNavigation = volNav,
                volumeOffsetAssistant = volAssistant,
                manualIpAddress = manualIp,
                safeAreaTop = saTop,
                safeAreaBottom = saBottom,
                safeAreaLeft = saLeft,
                safeAreaRight = saRight,
                gpsForwarding = gpsForwarding,
                galVersion = galVersion,
                wppRearmSource = wppRearmSource,
                seedIdrThresholds = seedIdrThresholds,
            )
    }

    /**
     * Force reconnect — used by "Save & Connect" button in Settings and
     * other manual reconnect triggers.
     *
     * Stops cleanly and re-runs the full connect pipeline. In Car Hotspot
     * mode that pipeline already starts with a warm-cache probe (Phase 0
     * of [resolveCarHotspotPhone]) so reconnects are sub-second when the
     * AP re-leased the same IP, and fall through gracefully when it
     * didn't. **Don't** pass a cached IP as overrideIp here: if the IP
     * is stale, [TcpConnector] will retry forever on it because manualIp
     * mode has no fallback.
     */
    fun reconnect() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!reconcileWiredOnly()) return@launch
            if (usbOverrideGeneration != null || preferences.effectiveDirectTransport.first() == AppPreferences.DIRECT_TRANSPORT_USB) {
                restartUnifiedUsb()
                return@launch
            }
            OalLog.i(TAG, "reconnect(): tearing down current session")
            val retainedClusterHost = com.openautolink.app.secondary.SecondaryOutputRuntime.get(getApplication()).retainForExplicitReconnect()
            if (retainedClusterHost) sessionManager.stopForExplicitReconnect() else sessionManager.stop()
            hasConnected = false
            connect(overrideIp = null)
        }
    }

    @Volatile private var diagnosticProjectionStopped = false
    @Volatile var diagnosticProjectionStatus = "Stop projection before comparing"
        private set

    /** Explicit opt-in pause. Do not change saved protocol or Bluetooth state. */
    fun stopProjectionForMicrophoneDiagnostic() {
        com.shilapi.xcertplay.media.MicrophoneCaptureFence.pauseProjection()
        diagnosticProjectionStopped = false
        diagnosticProjectionStatus = "Stopping projection · awaiting exact retirement"
        projectionLaunchPolicy.suppress()
        usbPolicyEpoch.incrementAndGet()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            usbDispatchMutex.lock()
            try {
                com.openautolink.app.transport.bluetooth.AaWirelessBtControl.retireForMicrophoneDiagnostic()
                stopUnifiedUsb()
                releaseCarPlayUsbOwner()
                sessionManager.stop()
                synchronized(connectLock) { hasConnected = false; connectInFlight = false }
                diagnosticProjectionStopped = true
                diagnosticProjectionStatus = "Projection stopped · automatic starts paused until Return"
            } catch (_: Exception) {
                diagnosticProjectionStatus = "Projection retirement pending/failed · retry Stop; capture blocked"
            } finally { usbDispatchMutex.unlock() }
        }
    }
    fun returnFromMicrophoneDiagnostic() {
        if (!com.shilapi.xcertplay.media.MicrophoneCaptureFence.resumeProjection()) {
            diagnosticProjectionStatus = "Waiting for diagnostic close + join; restart required if close failed"
            return
        }
        diagnosticProjectionStopped = false
        diagnosticProjectionStatus = "Projection restored"
        viewModelScope.launch { startUnifiedUsb(); restoreNormalProjection() }
    }
    fun parkedMicrophoneDiagnosticEligible(): Boolean = diagnosticProjectionStopped &&
        com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused() && microphoneDiagnosticEligible()

    /** Fast policy only; real claims are independently atomic in MicrophoneCaptureFence. */
    fun microphoneDiagnosticEligible(): Boolean =
        usbOverrideGeneration == null && !connectInFlight && !_carPlayState.value.busy &&
            sessionManager.sessionState.value == SessionState.IDLE &&
            _usbHotPlugPrompt.value == null

    fun disconnect() {
        wirelessCommandEpoch.incrementAndGet()
        preparedCarPlayJob.getAndSet(null)?.cancel()
        preparingWirelessCarPlay.value = false
        pauseGmHandoff()
        // stop() closes the native transport, which blocks until the native side
        // releases its lock. viewModelScope is Dispatchers.Main, so this was the
        // UI thread sitting inside JNI teardown — five archived ANRs have
        // "JniTransport stopping" as their last main-thread line.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            usbDispatchMutex.lock()
            try {
                stopUnifiedUsb()
                sessionManager.stop()
            } finally { usbDispatchMutex.unlock() }
        }
    }

    // --- Multi-phone: Phone Chooser ---

    /**
     * Live phone discovery for Car Hotspot mode. Runs mDNS passively while
     * projection is visible; sweep is on-demand from the chooser UI. Results
     * carry source tags ([PhoneDiscovery.Source.MDNS] / SWEEP / BOTH) so the
     * UX can show which mechanism worked.
     */
    private val phoneDiscovery = com.openautolink.app.transport.PhoneDiscovery.getInstance(application)
    val carHotspotPhones: StateFlow<List<com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone>> =
        phoneDiscovery.phones
    val carHotspotSweepActive: StateFlow<Boolean> = phoneDiscovery.isSweeping
    val carHotspotSweepProgress: StateFlow<String> = phoneDiscovery.sweepProgress

    /**
     * Current connection mode: phone-hotspot (default) or car-hotspot.
     * Drives whether the multi-phone UX is exposed in the projection screen.
     */
    val connectionMode: StateFlow<String> = preferences.connectionMode.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_CONNECTION_MODE,
    )

    /**
     * True when the user has selected the USB (AOAv2) transport.
     *
     * `directTransport` and `connectionMode` are independent preferences, and
     * historically only `AasdkSession` branched on the former — every wireless
     * behaviour in this ViewModel gated on `connectionMode`, which stays
     * `car_hotspot` while USB is selected. The result (car app 0.1.371,
     * 2026-07-27): in USB mode the app still ran mDNS discovery, the UDP
     * broadcast, the /24 sweep, the "no default phone" chooser gate (20s of
     * dead time before the USB session even started) and, worst of all, fired
     * `src=SWEEP` wireless auto-connects on top of a live USB session.
     *
     * The Settings help text already promises the correct behaviour — "The
     * Wi-Fi connection mode below is ignored" — so every wireless trigger now
     * consults this flow first.
     */
    /**
     * True when the active transport owns its own connection path and needs no
     * wireless discovery — USB (cable) or WPP (phone dials in to us).
     *
     * Named for its original USB-only meaning; it now gates every "should we go
     * looking for a phone" code path, so WPP must be included or the app burns
     * UDP broadcasts and /24 sweeps while waiting for an inbound connection.
     */
    val usbTransportActive: StateFlow<Boolean> = preferences.effectiveDirectTransport
        .map {
            it == AppPreferences.DIRECT_TRANSPORT_USB ||
                it == AppPreferences.DIRECT_TRANSPORT_WPP
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            AppPreferences.DEFAULT_DIRECT_TRANSPORT == AppPreferences.DIRECT_TRANSPORT_USB,
        )

    /**
     * True when wireless phone discovery / auto-connect should run at all.
     * Car Hotspot mode drives the multi-phone UX, but USB overrides it.
     */
    private val wirelessDiscoveryEnabled: Boolean
        get() = preferences.projectionConnectionPolicy.wirelessAllowed && !usbTransportActive.value &&
            directTransport.value == AppPreferences.DIRECT_TRANSPORT_HOTSPOT &&
            connectionMode.value == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT

    /** Persistent known-phones list, surfaced for the chooser + settings. */
    val knownPhones: StateFlow<List<KnownPhone>> = knownPhonesStore.phones.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList(),
    )

    /** Currently-preferred phone_id (empty string = no default set). */
    val defaultPhoneId: StateFlow<String> = preferences.defaultPhoneId.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_DEFAULT_PHONE_ID,
    )

    /**
     * Whether the user has opted out of auto-connecting to the saved default
     * phone (Behavior 2). When true, the chooser is shown on connect even if
     * a default exists.
     */
    val alwaysAskPhone: StateFlow<Boolean> = preferences.alwaysAskPhone.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_ALWAYS_ASK_PHONE,
    )

    /** True while the car app is tearing down + redialing for a phone switch. */
    private val _carHotspotSwitching = MutableStateFlow(false)
    val carHotspotSwitching: StateFlow<Boolean> = _carHotspotSwitching.asStateFlow()

    /** Stashed WiFi callback so we can unregister in onCleared. */
    private var wifiAvailableCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * High-level Car Hotspot connection status surfaced to the projection
     * screen so the user always knows what's happening when streaming
     * isn't yet active. Distinct from [SessionState] because it captures
     * pre-session phases (scanning, picking, no default set).
     */
    enum class CarHotspotStatus {
        /** Car Hotspot mode isn't selected, no banner needed. */
        INACTIVE,
        /** Need user to pick a phone (no default set, or "always ask"). */
        AWAITING_USER_PICK,
        /** Searching the network — mDNS + sweep in flight. */
        SEARCHING,
        /** Tearing down + dialing a different phone. */
        SWITCHING,
        /** Found the phone, AA handshake in progress. */
        CONNECTING,
        /** AA streaming. */
        STREAMING,
        /** Discovery cycle finished without finding the default phone. */
        PHONE_NOT_FOUND,
    }
    private val _carHotspotStatus = MutableStateFlow(CarHotspotStatus.INACTIVE)
    val carHotspotStatus: StateFlow<CarHotspotStatus> = _carHotspotStatus.asStateFlow()
    /** Optional human-readable detail line under the headline status. */
    private val _carHotspotStatusDetail = MutableStateFlow<String?>(null)
    val carHotspotStatusDetail: StateFlow<String?> = _carHotspotStatusDetail.asStateFlow()

    /**
     * Last phone_id we deliberately dialed via the Car Hotspot flow. Used by
     * the chooser UI to mark the ACTIVE phone reliably (vs. comparing by
     * friendly_name, which is user-editable and not unique).
     */
    private val _activePhoneId = MutableStateFlow<String?>(null)
    val activePhoneId: StateFlow<String?> = _activePhoneId.asStateFlow()

    init {
        // Resolve the projection overlay's "connected phone" label from
        // whatever we currently know: prefer the live mDNS friendly_name for
        // [_activePhoneId], fall back to the known-phones store entry, and
        // null out when no phone is active. Recomputes when any of the three
        // inputs change. Must live in this init block (not the earlier one)
        // because phoneDiscovery and _activePhoneId are declared between the
        // two init blocks and Kotlin initializes properties in declaration
        // order.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                _activePhoneId,
                phoneDiscovery.phones,
                knownPhonesStore.phones,
            ) { activeId, discovered, known ->
                if (activeId.isNullOrBlank()) return@combine null
                discovered.firstOrNull { it.phoneId == activeId }?.friendlyName
                    ?: known.firstOrNull { it.phoneId == activeId }?.friendlyName
            }.collect { name -> _phoneName.value = name }
        }

        viewModelScope.launch {
            preferences.projectionConnectionPolicy.state.collect { policy ->
                if (!policy.loaded) return@collect
                if (policy.retirementRequired) reconcileWiredOnly()
                else if (policy.wirelessAllowed && wiredOnlyWasApplied) rearmNormalConnectionOnce()
            }
        }
        // Only the legacy outbound LAN transport uses phone discovery. WPP
        // and USB do not need a discovered host to start or reconnect.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                connectionMode,
                usbTransportActive,
                preferences.effectiveDirectTransport,
            ) { mode, usb, transport ->
                !usb && mode == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT &&
                    transport == AppPreferences.DIRECT_TRANSPORT_HOTSPOT
            }.distinctUntilChanged()
                .collect { discover ->
                    if (discover) phoneDiscovery.start() else phoneDiscovery.stop()
                }
        }
        // WPP: prepare inbound transport as soon as it is selected.
        //
        // Every other transport has an event that starts the session — discovery
        // resolving a phone (hotspot) or a cable attach (USB). WPP has neither:
        // the phone connects INBOUND to the {ip, port} we advertised over
        // Bluetooth. The selected interface must be ready before SDP, and the
        // one-shot listener opens only during the admitted Bluetooth exchange.
        //
        // So treat "transport == wpp" itself as the trigger: start the session,
        // which verifies bind readiness and then waits for the phone.
        viewModelScope.launch {
            preferences.effectiveDirectTransport
                .map { it == AppPreferences.DIRECT_TRANSPORT_WPP }
                .distinctUntilChanged()
                .collect { isWpp ->
                    if (!isWpp || (wiredOnlyWasApplied && normalRearmRevision != preferences.projectionConnectionPolicy.state.value.revision) ||
                        !preferences.projectionConnectionPolicy.wirelessAllowed) return@collect
                    if (preferences.effectiveCarPlaySettings.first().let { it.enabled && it.connectionMode == "wireless" }) return@collect
                    if (sessionManager.sessionState.value != SessionState.IDLE) return@collect
                    if (connectInFlight) return@collect
                    OalLog.i(TAG, "WPP transport selected — preparing inbound transport")
                    hasConnected = false
                    connect()
                }
        }
        // Debug aid for emulator testing: when manualIpEnabled is on, inject
        // a synthetic resolved phone into PhoneDiscovery so the picker /
        // auto-reconnect / IP-cache flows exercise the same code paths as
        // the car. The AVD's 10.0.2.0/24 NAT prevents real discovery from
        // ever surfacing a phone on the host's WiFi, but outbound TCP to a
        // home-WiFi IP still works (NAT'd through the host). On real
        // hardware the user shouldn't have manualIpEnabled on, so this is
        // a no-op there.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                preferences.manualIpEnabled,
                preferences.manualIpAddress,
                preferences.effectiveDirectTransport,
            ) { enabled, ip, transport ->
                if (enabled && transport == AppPreferences.DIRECT_TRANSPORT_HOTSPOT) ip else ""
            }
                .distinctUntilChanged()
                .collect { ip ->
                    if (ip.isNotBlank()) {
                        phoneDiscovery.injectDebugPhone(host = ip)
                    }
                }
        }
        // Auto-touch known phones as their identity becomes visible. We
        // distinct on (id, name, host) tuple so identical successive
        // emissions don't drive any DataStore writes (KnownPhonesStore.touch
        // also throttles by lastSeen, but cutting off here saves the
        // suspend round-trip entirely).
        viewModelScope.launch {
            phoneDiscovery.phones
                .map { list ->
                    list.mapNotNull { p ->
                        val id = p.phoneId
                        if (id.isNullOrBlank()) null
                        else id to (p.friendlyName ?: "")
                    }.toSet()
                }
                .distinctUntilChanged()
                .collect { tuples ->
                    if (!wirelessDiscoveryEnabled) return@collect
                    tuples.forEach { (id, name) ->
                        knownPhonesStore.touch(
                            phoneId = id,
                            friendlyName = name.takeIf { it.isNotBlank() },
                        )
                    }
                }
        }
        // Clear the in-memory active-phone pick on a long wake gap. The pick
        // sticks across mid-drive WiFi blips and short pit-stops (intentional:
        // "I picked phone B for this drive"), but a long sleep gap proxies for
        // "user left the car / fresh visit," after which the default phone
        // should win again. Threshold tuned conservatively — see
        // [LONG_WAKE_CLEAR_ACTIVE_PHONE_MS].
        viewModelScope.launch {
            sessionManager.wakeEvents.collect { event ->
                if (event.gapMs >= LONG_WAKE_CLEAR_ACTIVE_PHONE_MS &&
                    _activePhoneId.value != null) {
                    OalLog.i(
                        TAG,
                        "Wake gap ${event.gapMs}ms ≥ ${LONG_WAKE_CLEAR_ACTIVE_PHONE_MS}ms — " +
                            "clearing active phone pick (reason=${event.reason})",
                    )
                    _activePhoneId.value = null
                }
                // Force-kick session ownership on wake. WPP is deliberately
                // independent of the legacy phone picker and IP discovery: the
                // Bluetooth dial-back cannot happen until this car first binds
                // its listener and publishes SDP. Requiring a discovered default
                // here produced a 78s owner-less wait in one wake and no owner at
                // all in the next capture.
                val wppSelected = preferences.effectiveDirectTransport.first() ==
                    AppPreferences.DIRECT_TRANSPORT_WPP
                val shouldKick = event.gapMs >= WAKE_AUTO_RECONNECT_MIN_GAP_MS &&
                    WppWakeReconnectPolicy.shouldKickWake(
                        wppSelected = wppSelected,
                        wirelessDiscoveryEnabled = wirelessDiscoveryEnabled,
                        alwaysAskPhone = alwaysAskPhone.value,
                        defaultPhonePresent = defaultPhoneId.value.isNotBlank(),
                        resolvedPhonePresent = phoneDiscovery.phones.value.any { it.isResolved },
                        connectInFlight = connectInFlight,
                        sessionIdle = sessionManager.sessionState.value == SessionState.IDLE,
                        currentWppOwnerPresent = sessionManager.hasCurrentWppOwner(),
                    )
                if (shouldKick) {
                    val now = SystemClock.elapsedRealtime()
                    if (WppWakeReconnectPolicy.cooldownAllows(
                            wppSelected = wppSelected,
                            elapsedSinceAttemptMs = now - lastAutoReconnectAttemptMs,
                            minimumGapMs = AUTO_RECONNECT_MIN_GAP_MS,
                        )) {
                        lastAutoReconnectAttemptMs = now
                        if (wppSelected) {
                            connectForWppRearm(source = "wake")
                        } else {
                            OalLog.i(
                                TAG,
                                "Wake event (gap=${event.gapMs}ms) — kicking auto-reconnect",
                            )
                            hasConnected = false
                            connect()
                        }
                    }
                }
            }
        }
        // Ignition ON edge: when the user starts the car (IGNITION_STATE
        // transitions to ON=4 or START=5), kick an auto-reconnect even if
        // no other signal fired. This is the authoritative "car is alive
        // now" event — earlier triggers (WiFi onAvailable, periodic sweep,
        // phoneDiscovery edge) may race ahead of it, but on slow boots
        // they're noisier and this edge is the canonical wake.
        viewModelScope.launch {
            com.openautolink.app.input.IgnitionMonitor.ignitionState
                .collect { state ->
                    val on = state == 4 || state == 5
                    if (!on) return@collect
                    val wppSelected = preferences.effectiveDirectTransport.first() ==
                        AppPreferences.DIRECT_TRANSPORT_WPP
                    if (!WppWakeReconnectPolicy.shouldKickIgnition(
                            wppSelected = wppSelected,
                            wirelessDiscoveryEnabled = wirelessDiscoveryEnabled,
                            alwaysAskPhone = alwaysAskPhone.value,
                            defaultPhonePresent = defaultPhoneId.value.isNotBlank(),
                            connectInFlight = connectInFlight,
                            sessionIdle = sessionManager.sessionState.value == SessionState.IDLE,
                            currentWppOwnerPresent = sessionManager.hasCurrentWppOwner(),
                        )) return@collect
                    val now = SystemClock.elapsedRealtime()
                    if (!WppWakeReconnectPolicy.cooldownAllows(
                            wppSelected = wppSelected,
                            elapsedSinceAttemptMs = now - lastAutoReconnectAttemptMs,
                            minimumGapMs = AUTO_RECONNECT_MIN_GAP_MS,
                        )) return@collect
                    lastAutoReconnectAttemptMs = now
                    if (wppSelected) {
                        connectForWppRearm(source = "ignition")
                    } else {
                        OalLog.i(TAG, "Ignition ON — kicking auto-reconnect")
                        hasConnected = false
                        connect()
                    }
                }
        }
        // Ignition OFF edge: tell the phone we're going away.
        //
        // Previously the head unit just stopped — the socket died with the
        // process and the phone only noticed when its ~9s ping watchdog fired.
        // From the phone's point of view that is indistinguishable from driving
        // out of range, so it burns the full timeout and then flails through a
        // reconnect storm. Sending the protocol ByeBye turns an ambiguous
        // disappearance into a clean, expected teardown.
        //
        // Deliberately narrow: only fires on a real ON -> OFF/LOCK transition
        // while a session is actually up. The initial null -> OFF read on a cold
        // start must not count, or we would ByeBye a session we never had.
        viewModelScope.launch {
            var wasOn = false
            com.openautolink.app.input.IgnitionMonitor.ignitionState
                .collect { state ->
                    if (state == null) return@collect
                    val on = state == 4 || state == 5
                    if (on) {
                        // Re-arm the advertiser on every ignition ON. Bluetooth
                        // cycles with the car, and a socket created before that
                        // is dead — but nothing else notices, because the
                        // advertiser normally only starts on a preference
                        // change. Idempotent: a healthy advertiser is left alone.
                        com.openautolink.app.transport.bluetooth.AaWirelessBtControl
                            .ensureAdvertising()
                        wasOn = true
                        return@collect
                    }
                    // OFF (2) or LOCK (1), and we previously saw ON.
                    if (!wasOn) return@collect
                    if (state != 1 && state != 2) return@collect
                    wasOn = false
                    // Revoke outstanding WPP claims even without a live session.
                    // A previous Bluetooth offer cannot carry across ignition.
                    com.openautolink.app.transport.bluetooth.AaWirelessBtControl
                        .resetForNextIgnition()
                    if (sessionManager.sessionState.value == SessionState.IDLE) return@collect
                    OalLog.i(TAG, "Ignition OFF — sending ByeBye before teardown")
                    sessionManager.shutdownGracefully("ignition_off")
                }
        }
        // Auto-close the phone chooser once we successfully reach STREAMING.
        // Without this the picker stays up after a successful tap-reconnect
        // and the user has to dismiss it manually.
        viewModelScope.launch {
            sessionManager.sessionState
                .collect { state ->
                    if (state == SessionState.STREAMING && _showPhoneChooser.value) {
                        OalLog.i(TAG, "Session STREAMING — auto-closing phone chooser")
                        _showPhoneChooser.value = false
                        _carHotspotChooserMessage.value = null
                    }
                }
        }
        // Escalate to the picker after [PICKER_ESCALATION_THRESHOLD]
        // consecutive auto-reconnect failures. The reconnect itself is fine
        // (keeps retrying with backoff) but if we're failing this much, the
        // user almost certainly needs to intervene — wrong phone selected,
        // companion not running, network changed, etc. Open the chooser with
        // a contextual message so they have one tap to resolve it.
        viewModelScope.launch {
            sessionManager.reconnectAttempt
                .collect { attempt ->
                    if (attempt < PICKER_ESCALATION_THRESHOLD) return@collect
                    // Don't fight the user: if the chooser is already open
                    // (they might be mid-selection) or always-ask is on
                    // (chooser-driven mode), don't re-open or re-set the
                    // message.
                    if (_showPhoneChooser.value) return@collect
                    if (alwaysAskPhone.value) return@collect
                    // USB has no phone picker — escalating there would pop a
                    // wireless chooser over a working cable session.
                    if (!wirelessDiscoveryEnabled) return@collect

                    val activeId = _activePhoneId.value
                    val defaultId = defaultPhoneId.value
                    val targetId = activeId ?: defaultId.takeIf { it.isNotBlank() }
                    val targetName = targetId?.let { id ->
                        knownPhonesStore.phones.first()
                            .firstOrNull { it.phoneId == id }?.friendlyName
                    } ?: "your phone"
                    OalLog.w(
                        TAG,
                        "Reconnect attempt $attempt reached escalation threshold — opening chooser",
                    )
                    _carHotspotChooserMessage.value =
                        "Couldn't reach $targetName after $attempt attempts. " +
                            "Pick a phone or press Scan."
                    _showPhoneChooser.value = true
                }
        }
        // Drive the [carHotspotStatus] flow from connection mode +
        // sessionState + chooser visibility + switching flag + default-set
        // state. The projection UI uses this to render a clear "what's
        // happening" banner whenever streaming isn't yet active.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                connectionMode,
                sessionManager.sessionState,
                _carHotspotSwitching,
                defaultPhoneId,
                alwaysAskPhone,
                preferences.effectiveDirectTransport,
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                computeCarHotspotStatus(
                    mode = values[0] as String,
                    state = values[1] as SessionState,
                    switching = values[2] as Boolean,
                    defaultId = values[3] as String,
                    askMode = values[4] as Boolean,
                    transportIsWpp = values[5] as String == AppPreferences.DIRECT_TRANSPORT_WPP,
                )
            }.collect { status ->
                if (_carHotspotStatus.value != status) {
                    OalLog.d(TAG, "carHotspotStatus: ${_carHotspotStatus.value} -> $status")
                }
                _carHotspotStatus.value = status
            }
        }
        // Periodic background sweep while idle in Car Hotspot mode + has
        // a default phone. Covers two cases the auto-reconnect collector
        // alone can't handle:
        //   1. Mid-drive session drop where mDNS is filtered (AAOS 13
        //      IPv6-only NSD). phoneDiscovery.phones never changes →
        //      collector never fires → stuck IDLE forever. Periodic
        //      sweep produces a fresh mDNS-equivalent hit.
        //   2. Car wake-from-sleep where the phone is on a brand new
        //      subnet and nothing has triggered a re-resolve yet.
        viewModelScope.launch {
            while (true) {
                // Tighten cadence briefly after a resolve failure so the
                // common case (phone joined the AP a few seconds after we
                // gave up) recovers in ~3s instead of ~15s.
                val sinceFailure = if (lastResolveFailureMs == 0L) Long.MAX_VALUE
                    else SystemClock.elapsedRealtime() - lastResolveFailureMs
                val interval = if (sinceFailure < FAST_SWEEP_WINDOW_MS)
                    FAST_IDLE_SWEEP_INTERVAL_MS else IDLE_SWEEP_INTERVAL_MS
                kotlinx.coroutines.delay(interval)
                try {
                    val mode = connectionMode.value
                    val state = sessionManager.sessionState.value
                    val askMode = alwaysAskPhone.value
                    val haveDefault = defaultPhoneId.value.isNotBlank()
                    val idleAndCarHotspot = mode == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT &&
                        state == SessionState.IDLE
                    val transportNow = preferences.effectiveDirectTransport.first()
                    if (transportNow != AppPreferences.DIRECT_TRANSPORT_HOTSPOT) continue
                    if (!idleAndCarHotspot) continue
                    if (askMode) continue          // user wants to pick manually
                    if (!haveDefault) continue     // no default → chooser path handles it
                    if (connectInFlight) continue
                    if (phoneDiscovery.isSweeping.value) continue
                    OalLog.d(TAG, "Periodic idle probe (Car Hotspot, default set, no session)")
                    // Cheap-first: a single UDP broadcast costs ~1 packet
                    // and ~600ms wall time. Only escalate to the full /24
                    // sweep if broadcast comes back empty.
                    val hits = try {
                        phoneDiscovery.udpBroadcastAllInterfaces(listenWindowMs = 600L)
                    } catch (_: Exception) { 0 }
                    if (hits == 0) {
                        kickSweep()
                    }
                } catch (_: Exception) { /* keep loop alive */ }
            }
        }
        // WiFi-up trigger: when the head unit's WiFi (re)connects to the
        // car AP — typically the car waking from sleep — kick a discovery
        // immediately rather than waiting for the next [IDLE_SWEEP_INTERVAL_MS]
        // tick. Best-effort; if the callback fails we still have the
        // periodic timer above.
        try {
            val cm = application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!wirelessDiscoveryEnabled) return
                    if (sessionManager.sessionState.value != SessionState.IDLE) return
                    if (!defaultPhoneId.value.isNotBlank()) return
                    if (alwaysAskPhone.value) return
                    if (connectInFlight) return
                    OalLog.i(TAG, "WiFi onAvailable — kicking sweep to find phone")
                    kickSweep()
                }
            }
            cm?.registerNetworkCallback(req, cb)
            // Stash for cleanup
            wifiAvailableCallback = cb
        } catch (e: Exception) {
            OalLog.w(TAG, "Couldn't register WiFi NetworkCallback: ${e.message}")
        }
        // Car Hotspot mode auto-reconnect: when we're idle and a phone
        // appears in discovery, kick off a connect. Throttled to one attempt
        // every [AUTO_RECONNECT_MIN_GAP_MS] so a flapping discovery flow
        // doesn't hammer connect() — sessionState transitions can briefly
        // dip back to IDLE during reconnect retries, which would otherwise
        // re-trigger this collector immediately.
        viewModelScope.launch {
            phoneDiscovery.phones
                .map { list -> list.any { it.isResolved } }
                .distinctUntilChanged()
                .collect { anyResolved ->
                    if (!wirelessDiscoveryEnabled) return@collect
                    if (alwaysAskPhone.value) return@collect
                    if (!anyResolved) return@collect
                    // First-run / data-wipe path: no default yet. Promote the
                    // first resolved phone to default and use it. selectCar-
                    // HotspotPhone handles the upsert + setDefaultPhoneId.
                    if (defaultPhoneId.value.isBlank()) {
                        val firstResolved = phoneDiscovery.phones.value
                            .firstOrNull { it.isResolved && !it.phoneId.isNullOrBlank() && !it.host.isNullOrBlank() }
                        if (firstResolved != null) {
                            OalLog.i(TAG, "No default phone yet — auto-promoting first discovered '${firstResolved.friendlyName}'")
                            selectCarHotspotPhone(firstResolved)
                        }
                        return@collect
                    }
                    // Bail before logging if a connect is already running or
                    // the session is already past IDLE — saves logging spam
                    // when discovery emits multiple times during sweep.
                    if (connectInFlight) return@collect
                    if (sessionManager.sessionState.value != SessionState.IDLE) return@collect
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAutoReconnectAttemptMs < AUTO_RECONNECT_MIN_GAP_MS) {
                        // Note: keep this at debug — under sweep flapping it
                        // can fire dozens of times in a few ms.
                        return@collect
                    }
                    lastAutoReconnectAttemptMs = now
                    OalLog.i(TAG, "Car Hotspot auto-reconnect: phone discovered while idle")
                    hasConnected = false
                    connect()
                }
        }

        // Auto-start file logging on USB whenever the pref is on AND a USB
        // drive is mounted. Watch both the pref and storage-volume mount
        // events so attaching a stick mid-session also starts logging.
        registerUsbStorageReceiver()
        viewModelScope.launch {
            preferences.fileLoggingAutoStartUsb.collect { enabled ->
                evaluateAutoUsbLogging(enabled, "pref-change")
            }
        }
        // Maintainer "always log" mode: when the persisted pref is on, start
        // file logging as soon as the projection screen comes up so the whole
        // drive is captured without a manual toggle. Observe the pref so
        // enabling it mid-session starts logging immediately too. Idempotent —
        // startFileLoggingLocked no-ops when already active (e.g. USB-autostart
        // or a manual toggle already started it).
        viewModelScope.launch {
            preferences.logPersistEnabled.collect { persist ->
                if (persist) {
                    synchronized(fileLogToggleLock) {
                        if (!_fileLoggingActive.value) {
                            OalLog.i(TAG, "Always-log mode on — starting file logging")
                            startFileLoggingLocked(requireRemovable = false)
                        }
                    }
                }
            }
        }
    }

    /**
     * Pure mapping from inputs → [CarHotspotStatus]. Keeps the side-effect-
     * free logic out of the collector.
     */
    private fun computeCarHotspotStatus(
        mode: String,
        state: SessionState,
        switching: Boolean,
        defaultId: String,
        askMode: Boolean,
        transportIsWpp: Boolean,
    ): CarHotspotStatus {
        if (mode != AppPreferences.CONNECTION_MODE_CAR_HOTSPOT) {
            _carHotspotStatusDetail.value = null
            return CarHotspotStatus.INACTIVE
        }
        // Connection Mode and Transport are separate settings, and Connection
        // Mode still defaults to Car Hotspot — so on a Wireless (WPP) head unit
        // this banner appeared anyway, duplicating the status already shown
        // under the logo and describing a discovery flow WPP does not use.
        if (transportIsWpp) {
            _carHotspotStatusDetail.value = null
            return CarHotspotStatus.INACTIVE
        }
        if (switching) {
            _carHotspotStatusDetail.value = null
            return CarHotspotStatus.SWITCHING
        }
        return when (state) {
            SessionState.STREAMING -> {
                _carHotspotStatusDetail.value = null
                CarHotspotStatus.STREAMING
            }
            SessionState.CONNECTED, SessionState.CONNECTING -> {
                _carHotspotStatusDetail.value = null
                CarHotspotStatus.CONNECTING
            }
            SessionState.IDLE, SessionState.ERROR -> when {
                askMode -> {
                    _carHotspotStatusDetail.value = "Pick a phone in the chooser"
                    CarHotspotStatus.AWAITING_USER_PICK
                }
                defaultId.isBlank() -> {
                    _carHotspotStatusDetail.value = "Tap the phone icon to choose"
                    CarHotspotStatus.AWAITING_USER_PICK
                }
                phoneDiscovery.isSweeping.value || connectInFlight -> {
                    _carHotspotStatusDetail.value = phoneDiscovery.sweepProgress.value.takeIf { it.isNotBlank() }
                    CarHotspotStatus.SEARCHING
                }
                else -> {
                    // Idle, default set, not actively scanning — between
                    // sweep cycles. Treat as "searching" rather than the
                    // alarming "not found"; the periodic sweep will fire
                    // within IDLE_SWEEP_INTERVAL_MS.
                    _carHotspotStatusDetail.value = "Looking for your phone…"
                    CarHotspotStatus.SEARCHING
                }
            }
        }
    }

    /** Whether the phone chooser overlay is showing. */
    val showPhoneChooser: StateFlow<Boolean> = _showPhoneChooser.asStateFlow()

    /** Active transport ("hotspot" or "usb") — used by the projection screen
     *  to decide whether to render the USB device picker. */
    val transportMode: StateFlow<String> = sessionManager.transportMode

    /** Show the phone chooser: disconnect, restart discovery showing all phones. */
    fun showPhoneChooser() {
        _showPhoneChooser.value = true
        // Same reason as disconnect(): never tear the native session down on the
        // thread that draws the UI.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { sessionManager.stop() }
        hasConnected = false
        // Temporarily clear the default filter so all phones appear in discovery,
        // but don't persist — the saved default stays unchanged.
        viewModelScope.launch {
            val savedDefault = sessionManager.getDefaultPhoneName()
            sessionManager.setDefaultPhoneName("")
            connect()
            // Restore after discovery starts (the chooser UI handles selection)
        }
    }

    /**
     * Show the Car Hotspot phone chooser. Does NOT disconnect the active
     * session — the user can browse and dismiss without interruption.
     * Switching is only triggered by an explicit pick of a different phone.
     */
    fun showCarHotspotChooser() {
        _showPhoneChooser.value = true
        // mDNS keeps running passively while in Car Hotspot mode; don't fire
        // a sweep here. The user can press the explicit "Scan" button in
        // the chooser if mDNS hasn't found their phone.
    }

    /** User explicitly requested a re-scan from inside the chooser. */
    fun rescanCarHotspotPhones() {
        kickSweep()
    }

    /**
     * Start a sweep, honoring the user's auto-vs-manual interface preference.
     * When manual is selected, only the configured interface is scanned;
     * when auto is on, the full preferred → fallback two-phase sweep runs.
     */
    private fun kickSweep() {
        viewModelScope.launch {
            val transport = try { preferences.effectiveDirectTransport.first() } catch (_: Exception) { "" }
            if (transport != AppPreferences.DIRECT_TRANSPORT_HOTSPOT) return@launch
            val auto = try { preferences.carHotspotAutoInterface.first() } catch (_: Exception) { true }
            if (auto) {
                phoneDiscovery.startSweep()
            } else {
                val name = try { preferences.carHotspotInterfaceName.first() } catch (_: Exception) { "" }
                phoneDiscovery.startSweep(forcedInterfaceName = name.takeIf { it.isNotBlank() })
            }
        }
    }

    /**
     * User picked a phone from the Car Hotspot chooser. Persists the phone,
     * sets it as the default if no default exists yet, and triggers a
     * session reconnect to that phone's IP.
     *
     * Identity match is by `phone_id` (stable UUID), not `friendly_name`
     * (user-editable, not unique).
     *
     * The [carHotspotSwitching] flag tracks the actual session-state
     * transition: it stays true until the new session reaches STREAMING,
     * times out at 30s, or the user dismisses the projection.
     */
    /** Reentrancy guard for [selectCarHotspotPhone]. The chooser row's
     *  click handler can fire many times per physical tap on AAOS touch
     *  surfaces (observed: 21× in 36ms in production logs). Without this
     *  guard each fire launches a coroutine that does sessionManager.stop()
     *  + connect(), racing 20 stops against one in-flight startup. */
    @Volatile private var selectPhoneInFlight = false

    fun selectCarHotspotPhone(phone: com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone) {
        if (!preferences.projectionConnectionPolicy.wirelessAllowed) return
        if (selectPhoneInFlight) {
            OalLog.d(TAG, "selectCarHotspotPhone ignored — another selection is in flight")
            return
        }
        _showPhoneChooser.value = false
        _carHotspotChooserMessage.value = null
        val phoneId = phone.phoneId
        val host = phone.host
        if (phoneId.isNullOrBlank() || host.isNullOrBlank()) {
            OalLog.w(TAG, "Cannot select phone — missing phone_id or host: $phone")
            return
        }
        selectPhoneInFlight = true
        // IO: this path calls sessionManager.stop(), which blocks in native
        // teardown. viewModelScope alone is Dispatchers.Main.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                runSelectCarHotspotPhone(phone, phoneId, host)
            } finally {
                selectPhoneInFlight = false
            }
        }
    }

    private suspend fun runSelectCarHotspotPhone(
        phone: com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone,
        phoneId: String,
        host: String,
    ) {
            val selectionTicket = preferences.projectionConnectionPolicy.aaWirelessTicket() ?: return
            if (preferences.effectiveDirectTransport.first() != AppPreferences.DIRECT_TRANSPORT_HOTSPOT) return
            // Persist into the known-phones list. Auto-promote to default
            // only if there's no default set yet.
            knownPhonesStore.upsert(
                KnownPhone(
                    phoneId = phoneId,
                    friendlyName = phone.friendlyName ?: "Phone-${phoneId.take(4)}",
                    lastSeenMs = System.currentTimeMillis(),
                )
            )
            val currentDefault = preferences.defaultPhoneId.first()
            if (currentDefault.isBlank()) {
                preferences.setDefaultPhoneId(phoneId)
                OalLog.i(TAG, "Auto-promoted ${phone.friendlyName} to default phone")
            }

            if (!preferences.projectionConnectionPolicy.admitsAndroidAuto(selectionTicket)) return
            // If this phone is already the active session, do nothing.
            if (_activePhoneId.value == phoneId) {
                OalLog.i(TAG, "Already connected to id=${phoneId.take(8)}; no switch needed")
                return
            }

            OalLog.i(
                TAG,
                "Switching to ${phone.friendlyName} ($host:${phone.port}) src=${phone.source}",
            )
            val selectedTransport = preferences.effectiveDirectTransport.first()
            if (!preferences.projectionConnectionPolicy.admitsAndroidAuto(selectionTicket)) return
            if (selectedTransport != AppPreferences.DIRECT_TRANSPORT_HOTSPOT) return
            _carHotspotSwitching.value = true
            _activePhoneId.value = phoneId
            sessionManager.stop()
            hasConnected = false
            // Encode the port into the override string when it isn't the
            // canonical 5277 — TcpConnector parses "host:port" form so the
            // debug discovery-injection path can target USB-forwarded ports.
            val overrideStr = if (
                phone.port != 0 &&
                phone.port != com.openautolink.app.transport.hotspot.TcpConnector.COMPANION_PORT
            ) "$host:${phone.port}" else host
            connect(overrideIp = overrideStr)

            // Wait for the new session to settle. STREAMING means success;
            // any IDLE *after* we've seen at least one CONNECTING means the
            // attempt finished and bounced back without streaming (network
            // unreachable, handshake failed, etc.). 30s is the absolute
            // ceiling.
            val timeoutMs = 30_000L
            var sawConnecting = false
            val outcome = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                sessionManager.sessionState.first { state ->
                    if (state == SessionState.CONNECTING ||
                        state == SessionState.CONNECTED) sawConnecting = true
                    when {
                        state == SessionState.STREAMING -> true
                        state == SessionState.ERROR -> true
                        sawConnecting && state == SessionState.IDLE -> true
                        else -> false
                    }
                }
            }
            when (outcome) {
                null -> {
                    OalLog.w(TAG, "Switch to id=${phoneId.take(8)} timed out after ${timeoutMs}ms")
                    _activePhoneId.value = null
                }
                SessionState.STREAMING -> {
                    OalLog.i(TAG, "Switch to id=${phoneId.take(8)} succeeded")
                }
                else -> {
                    OalLog.w(
                        TAG,
                        "Switch to id=${phoneId.take(8)} failed: state settled to $outcome",
                    )
                    _activePhoneId.value = null
                }
            }
            _carHotspotSwitching.value = false
    }

    /** Mark a phone as the auto-connect default and persist. */
    fun setDefaultPhoneId(phoneId: String) {
        viewModelScope.launch {
            preferences.setDefaultPhoneId(phoneId)
            OalLog.i(TAG, "Default phone set to id=${phoneId.take(8)}")
        }
    }

    /** Forget a known phone (also clears it as default if it was set). */
    fun forgetKnownPhone(phoneId: String) {
        viewModelScope.launch {
            knownPhonesStore.remove(phoneId)
        }
    }

    /** Toggle Behavior 2: always show chooser instead of auto-connecting. */
    fun setAlwaysAskPhone(enabled: Boolean) {
        viewModelScope.launch { preferences.setAlwaysAskPhone(enabled) }
    }

    /**
     * Resolve a usable phone for the Car Hotspot connect flow.
     *
     * Strategy: **mDNS first, /24 sweep on fallback.** No IP cache —
     * automotive APs re-randomize their entire DHCP scope every boot
     * (`10.220.23.0/24` one drive, `10.59.121.0/24` the next), so any
     * cached "last known IP" is wrong as often as it's right. We always
     * re-discover fresh.
     *
     *   - mDNS passive grace window of [MDNS_GRACE_MS]. Returns
     *     immediately on AAOS 14+ if NSD's IPv4 path is healthy.
     *   - On expiry, kick a /24 TCP sweep on the AP-bridge interface(s)
     *     (`ap_br_swlan0` etc.). With high parallelism this completes in
     *     well under a second.
     *
     * Identity is keyed on `phone_id` — the chooser still tracks "your
     * phones" across drives even when their IPs change.
     */
    private suspend fun resolveCarHotspotPhone(
        timeoutMs: Long,
    ): com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone? {
        // Make sure discovery is actually running. The init-block flow starts
        // it on connectionMode change, but the user might call connect()
        // before that emit lands. Never start it in USB mode — doConnect()
        // already short-circuits, but guard here too so no future caller
        // resurrects the sweep on a cable session.
        if (usbTransportActive.value) {
            OalLog.i(TAG, "USB transport — skipping wireless phone resolution")
            return null
        }
        phoneDiscovery.start()

        val defaultId = try {
            preferences.defaultPhoneId.first().takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }

        // Phase 1: mDNS-only grace. Cheapest, fastest, no socket pressure.
        OalLog.i(TAG, "Resolving phone — mDNS grace ${MDNS_GRACE_MS}ms")
        val mdnsHit = kotlinx.coroutines.withTimeoutOrNull(MDNS_GRACE_MS) {
            collectWithDefaultHeadStart(defaultId)
        }
        if (mdnsHit != null) {
            OalLog.i(TAG, "Resolved via mDNS within ${MDNS_GRACE_MS}ms")
            return mdnsHit
        }

        // Phase 2: UDP broadcast. ~50ms when the AP allows it. Sits
        // between mDNS (often broken on AAOS 12/13) and the full /24
        // sweep (always works, ~400ms wall time).
        OalLog.i(TAG, "mDNS grace expired — trying UDP broadcast")
        val broadcastHits = phoneDiscovery.udpBroadcastAllInterfaces(listenWindowMs = 600L)
        if (broadcastHits > 0) {
            val picked = pickBestPhone(phoneDiscovery.phones.value, defaultId)
            if (picked != null) {
                OalLog.i(TAG, "Resolved via UDP broadcast ($broadcastHits hit(s))")
                return picked
            }
        }

        // Phase 3: full /24 TCP sweep. Always works on cooperative APs.
        OalLog.i(TAG, "UDP broadcast empty — kicking /24 sweep")
        kickSweep()
        val remaining = (timeoutMs - MDNS_GRACE_MS - 600L).coerceAtLeast(2_000L)
        return kotlinx.coroutines.withTimeoutOrNull(remaining) {
            collectWithDefaultHeadStart(defaultId)
        }
    }

    /**
     * Collect from discovery emitting the best-pick at each step, but if the
     * first non-null pick isn't the default phone, give the default a brief
     * head-start window ([DEFAULT_HEAD_START_MS]) to also appear before
     * committing. If the default shows up during the window, return it
     * instead. If it doesn't, return whatever non-default we have.
     *
     * No head-start when no default is configured — falls through to first
     * resolved phone immediately.
     *
     * Caller is expected to wrap this in a `withTimeoutOrNull(...)` so the
     * outer phase budget bounds total wait.
     */
    private suspend fun collectWithDefaultHeadStart(
        defaultId: String?,
    ): com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone? {
        if (defaultId.isNullOrBlank()) {
            // No default — first resolved phone wins, no head-start logic.
            return phoneDiscovery.phones
                .map { list -> pickBestPhone(list, null) }
                .first { it != null }
        }
        return kotlinx.coroutines.coroutineScope {
            // Concurrent collectors: one watches specifically for the default,
            // the other for any pick. We need both running in parallel because
            // a sequential .first{} chain would block on whichever we asked
            // for first.
            val defaultJob = async {
                phoneDiscovery.phones
                    .map { list ->
                        list.firstOrNull {
                            it.isResolved && it.phoneId == defaultId &&
                                !isUnusableHost(it.host.orEmpty())
                        }
                    }
                    .first { it != null }!!
            }
            val anyJob = async {
                phoneDiscovery.phones
                    .map { list -> pickBestPhone(list, defaultId) }
                    .first { it != null }!!
            }

            val firstPick = anyJob.await()
            if (firstPick.phoneId == defaultId) {
                defaultJob.cancel()
                return@coroutineScope firstPick
            }
            // Non-default came up first. Race the default-finder against a
            // short head-start window. Whichever wins decides.
            OalLog.i(
                TAG,
                "Non-default '${firstPick.friendlyName}' arrived first — " +
                    "waiting ${DEFAULT_HEAD_START_MS}ms for default head-start",
            )
            val maybeDefault = kotlinx.coroutines.withTimeoutOrNull(DEFAULT_HEAD_START_MS) {
                defaultJob.await()
            }
            if (maybeDefault != null) {
                OalLog.i(TAG, "Default arrived during head-start — using ${maybeDefault.friendlyName}")
                return@coroutineScope maybeDefault
            }
            OalLog.i(TAG, "Default head-start elapsed — using ${firstPick.friendlyName}")
            defaultJob.cancel()
            firstPick
        }
    }

    /**
     * Pick the most appropriate phone from the current discovery snapshot.
     * Prefers the default phone if it's currently resolved; otherwise the
     * first resolved phone in the list. Returns null if nothing is resolved.
     */
    private fun pickBestPhone(
        list: List<com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone>,
        defaultId: String?,
    ): com.openautolink.app.transport.PhoneDiscovery.DiscoveredPhone? {
        // Defensive: drop IPv6 link-local hosts that slipped through. They
        // aren't usable for TCP without a scope ID (e.g. %wlan0).
        val resolved = list.filter {
            it.isResolved && !it.host.isNullOrBlank() && !isUnusableHost(it.host)
        }
        if (resolved.isEmpty()) return null
        if (defaultId != null) {
            resolved.firstOrNull { it.phoneId == defaultId }?.let { return it }
        }
        return resolved.first()
    }

    private fun isUnusableHost(host: String): Boolean {
        // Delegates to the shared pure predicate so every selection site applies
        // the same rule. Rejects all IPv6 literals (link-local AND global): the
        // companion only ever serves IPv4 on the local link, and on a phone
        // hotspot a global IPv6 (e.g. cellular 2607:…) is advertised over mDNS
        // but not routable over the SoftAP bridge — dialing it pins the
        // connector to a dead address and never falls back to the IPv4 the
        // sweep already knows (issue #48).
        return com.openautolink.app.transport.HostUsability.isUnusable(host)
    }

    /**
     * Close the phone chooser without picking a new phone.
     *
     * In **Car Hotspot mode** this is purely a UI op — the chooser overlays
     * a live session and should never tear it down on dismiss. The user's
     * intent is "I changed my mind / closed the picker."
     *
     * In **Phone Hotspot mode** the chooser was historically opened by
     * actively disconnecting (so the user could pick from the discovery
     * list), so dismissing has to restore the default phone and reconnect.
     */
    fun dismissPhoneChooser() {
        _showPhoneChooser.value = false
        _carHotspotChooserMessage.value = null
        if (connectionMode.value == AppPreferences.CONNECTION_MODE_CAR_HOTSPOT) {
            // Car Hotspot: chooser was opened over a live session. Do nothing.
            return
        }
        // Phone Hotspot path: chooser was opened with the session torn down — restore.
        viewModelScope.launch {
            val savedDefault = preferences.defaultPhoneName.first()
            sessionManager.setDefaultPhoneName(savedDefault)
            hasConnected = false
            connect()
        }
    }

    /**
     * Resolve a saved network interface name to an [android.net.Network] for socket binding.
     * Uses two-tier lookup: first by interface name via ConnectivityManager, then falls back
     * to default routing if not found. Skips binding for loopback addresses.
     *
     * When no interface is configured (empty string), auto-selects eth0 if available.
     * On GM AAOS head units, a USB NIC always appears as eth0.
     */
    private fun resolveNetwork(interfaceName: String): Network? {
        val targetName = interfaceName.ifBlank {
            // Auto-select: prefer eth0 (USB NIC on GM AAOS), then any Ethernet interface
            val autoName = findDefaultEthernetInterface()
            if (autoName != null) {
                Log.i(TAG, "Auto-selected network interface: $autoName")
                com.openautolink.app.diagnostics.DiagnosticLog.i("transport",
                    "Auto-selected network interface: $autoName")
            }
            autoName ?: return null // no ethernet found — default routing
        }
        try {
            for (network in connectivityManager.allNetworks) {
                val linkProps = connectivityManager.getLinkProperties(network) ?: continue
                if (linkProps.interfaceName == targetName) {
                    val caps = connectivityManager.getNetworkCapabilities(network)
                    val transport = when {
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_USB) == true -> "USB"
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "WiFi"
                        else -> "other"
                    }
                    Log.i(TAG, "Bound to interface '$targetName' ($transport) handle=${network.networkHandle}")
                    com.openautolink.app.diagnostics.DiagnosticLog.i("transport",
                        "Bound to interface '$targetName' ($transport)")
                    return network
                }
            }
            Log.w(TAG, "Interface '$targetName' not found in ConnectivityManager — default routing")
            com.openautolink.app.diagnostics.DiagnosticLog.w("transport",
                "Interface '$targetName' not found — default routing")
        } catch (e: Exception) {
            Log.w(TAG, "Network resolution failed: ${e.message}")
        }
        return null
    }

    /**
     * Find the best default Ethernet interface for bridge communication.
     * Prefers eth0 (USB NIC on GM AAOS), then any other Ethernet/USB transport interface.
     */
    private fun findDefaultEthernetInterface(): String? {
        var fallback: String? = null
        try {
            for (network in connectivityManager.allNetworks) {
                val caps = connectivityManager.getNetworkCapabilities(network) ?: continue
                val linkProps = connectivityManager.getLinkProperties(network) ?: continue
                val name = linkProps.interfaceName ?: continue
                val isEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)
                if (!isEthernet) continue
                if (name == "eth0") return name // preferred — GM AAOS USB NIC
                if (fallback == null) fallback = name
            }
        } catch (e: Exception) {
            Log.w(TAG, "Ethernet interface scan failed: ${e.message}")
        }
        return fallback
    }

    fun toggleStats() {
        _showStats.value = !_showStats.value
    }

    /** True while the auto-start-on-USB pref owns the current file-logger session.
     *  When the user manually stops via the overlay record button we clear this
     *  so the auto-start observer won't immediately restart it on the next USB
     *  mount event \u2014 they'll have to toggle the pref off/on or restart the app. */
    @Volatile private var autoUsbLoggingActive = false

    /** Maintainer-only manual upload; the action owns status independently of the menu. */
    fun uploadLogsNow() {
        logUploadAction.upload(viewModelScope) {
            if (!preferences.logUploadEnabled.first()) {
                return@upload UploadResult.Failure("upload disabled", UploadFailureCode.DISABLED)
            }
            val url = preferences.logUploadUrl.first()
            val token = preferences.logUploadToken.first()
            val label = preferences.logUploadDeviceLabel.first()
            if (url.isBlank() || token.isBlank()) {
                OalLog.w(TAG, "Upload tapped but URL/token not configured")
                return@upload UploadResult.Failure("upload not configured", UploadFailureCode.NOT_CONFIGURED)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LogUploader(getApplication()).upload(url, token, label)
            }
        }
    }

    fun toggleFileLogging() {
        synchronized(fileLogToggleLock) {
            if (_fileLoggingActive.value) {
                stopFileLoggingLocked()
                autoUsbLoggingActive = false
            } else {
                startFileLoggingLocked(requireRemovable = false)
            }
        }
    }

    /**
     * Internal start helper \u2014 must be called under [fileLogToggleLock].
     * Returns true if logging actually started.
     */
    private fun startFileLoggingLocked(requireRemovable: Boolean): Boolean {
        if (_fileLoggingActive.value) return true
        val writer = FileLogWriter(getApplication())
        val path = writer.start(requireRemovable) ?: return false
        fileLogWriter = writer
        DiagnosticLog.fileLogWriter = writer
        java.io.File(path).parentFile?.let {
            com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.enable(it)
        }
        _fileLoggingActive.value = true
        _fileLoggingPath.value = path
        // Write existing ring buffer entries so we have context
        writer.writeExistingLogs(DiagnosticLog.localLogs.value)

        // Optionally start logcat capture if enabled in settings
        viewModelScope.launch {
            val captureEnabled = preferences.logcatCaptureEnabled.first()
            if (captureEnabled) {
                val logDir = java.io.File(path).parentFile
                if (logDir != null) {
                    val capture = LogcatCapture()
                    capture.start(logDir)
                    logcatCapture = capture
                }
            }
        }
        return true
    }

    /** Internal stop helper — must be called under [fileLogToggleLock]. */
    private fun stopFileLoggingLocked() {
        com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.disable()
        logcatCapture?.stop()
        logcatCapture = null
        fileLogWriter?.stop()
        DiagnosticLog.fileLogWriter = null
        fileLogWriter = null
        _fileLoggingActive.value = false
        _fileLoggingPath.value = null
    }

    /** Receiver for USB storage mount/unmount so auto-USB logging can react
     *  to a stick being plugged in or yanked mid-session. */
    private var usbStorageReceiver: android.content.BroadcastReceiver? = null

    private fun registerUsbStorageReceiver() {
        if (usbStorageReceiver != null) return
        val ctx = getApplication<Application>()
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, intent: android.content.Intent?) {
                val action = intent?.action ?: return
                viewModelScope.launch {
                    val enabled = preferences.fileLoggingAutoStartUsb.first()
                    evaluateAutoUsbLogging(enabled, action)
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_MEDIA_MOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_EJECT)
            addAction(android.content.Intent.ACTION_MEDIA_REMOVED)
            addAction(android.content.Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(r, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                ctx.registerReceiver(r, filter)
            }
            usbStorageReceiver = r
        } catch (e: Exception) {
            OalLog.w(TAG, "USB storage receiver registration failed: ${e.message}")
        }
    }

    private fun unregisterUsbStorageReceiver() {
        val ctx = getApplication<Application>()
        usbStorageReceiver?.let {
            try { ctx.unregisterReceiver(it) } catch (_: Exception) {}
        }
        usbStorageReceiver = null
    }

    /**
     * Apply the auto-USB-logging pref against current storage state.
     *
     * - Pref on + USB present + not currently logging → start (USB-only).
     * - Pref on + USB present + manually-stopped session → don't restart
     *   (user explicitly stopped via overlay button this app-run).
     * - Pref off + auto-owned session active → stop.
     * - USB removed while auto-owned session active → stop.
     */
    private fun evaluateAutoUsbLogging(prefEnabled: Boolean, reason: String) {
        synchronized(fileLogToggleLock) {
            if (!prefEnabled) {
                if (autoUsbLoggingActive && _fileLoggingActive.value) {
                    OalLog.i(TAG, "USB auto-logging: stopping (pref off, reason=$reason)")
                    stopFileLoggingLocked()
                }
                autoUsbLoggingActive = false
                return
            }
            val probe = FileLogWriter(getApplication())
            val hasUsb = probe.hasRemovableStorage()
            if (!hasUsb) {
                if (autoUsbLoggingActive && _fileLoggingActive.value) {
                    OalLog.i(TAG, "USB auto-logging: stopping (USB removed, reason=$reason)")
                    stopFileLoggingLocked()
                }
                // Keep autoUsbLoggingActive flag so we restart on next mount.
                autoUsbLoggingActive = true
                return
            }
            if (_fileLoggingActive.value) {
                autoUsbLoggingActive = true
                return
            }
            val started = startFileLoggingLocked(requireRemovable = true)
            if (started) {
                autoUsbLoggingActive = true
                OalLog.i(TAG, "USB auto-logging: started (reason=$reason)")
            }
        }
    }

    /**
     * Forward a touch event from the projection surface to the bridge.
     *
     * In Crop margin-zoom rendering, the SurfaceView is INFLATED beyond the
     * panel and anchored top-left, so codec [0..innerW]x[0..innerH] maps
     * directly to the visible panel rect. Touch coords from the SurfaceView's
     * MotionEvent come in inflated-view space, but only the visible portion
     * (the panel rect) is reachable.
     *
     * Map by: codec_xy = event_xy / scale, where scale was the inflate factor
     * the renderer chose. Equivalently: codec_xy = event_xy * innerW /
     * panelW. We pass [innerW]/[innerH] explicitly so the touch math doesn't
     * have to re-derive margins from prefs.
     */
    fun onTouchEvent(
        event: MotionEvent,
        surfaceWidth: Int,
        surfaceHeight: Int,
        innerW: Int = 0,
        innerH: Int = 0,
        panelW: Int = 0,
        panelH: Int = 0,
    ) {
        val stats = _videoStats.value
        // Gearhead injects coordinates in the selected video tier, not the
        // touchscreen capability's first-offer dimensions. Wait for Start.
        val target = sessionManager.captureTouchTarget() ?: return
        val protocolW = target.width
        val protocolH = target.height
        val videoW = if (stats.width > 0) stats.width else protocolW
        val videoH = if (stats.height > 0) stats.height else protocolH
        if (protocolW <= 0 || protocolH <= 0) {
            // The other way touch dies silently: video stats only start being
            // collected on SessionState.STREAMING, so a session that comes up via
            // a recovery path without publishing that state leaves these at zero
            // and every touch returns here. touchWidth/Height default to 1920x1080
            // so this should be unreachable — say so if it ever is not.
            val now = System.currentTimeMillis()
            if (now - lastNoTouchSizeWarnAt > 5_000L) {
                lastNoTouchSizeWarnAt = now
                com.openautolink.app.diagnostics.DiagnosticLog.w("input",
                    "Dropping touch — no advertised touchscreen dimensions yet " +
                        "(${protocolW}x${protocolH})")
            }
            return
        }
        // When inner+panel are provided, pretend the view is the panel rect
        // and the codec is the inner rect — this maps edge-of-panel to
        // edge-of-AA-UI (codec col innerW, row innerH) regardless of how the
        // SurfaceView is sized/clipped.
        val effSurfW: Int
        val effSurfH: Int
        val effCodecW: Int
        val effCodecH: Int
        if (innerW > 0 && innerH > 0 && panelW > 0 && panelH > 0) {
            effSurfW = panelW
            effSurfH = panelH
            val protocolInner = TouchCoordinateSpace.innerForProtocol(
                protocolWidth = protocolW,
                protocolHeight = protocolH,
                videoWidth = videoW,
                videoHeight = videoH,
                videoInnerWidth = innerW,
                videoInnerHeight = innerH,
            )
            effCodecW = protocolInner.first
            effCodecH = protocolInner.second
        } else {
            effSurfW = surfaceWidth
            effSurfH = surfaceHeight
            effCodecW = protocolW
            effCodecH = protocolH
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val sx = event.x * effCodecW / effSurfW
            val sy = event.y * effCodecH / effSurfH
            Log.d("TouchDebug", "viewSurf=${surfaceWidth}x${surfaceHeight} " +
                "video=${videoW}x${videoH} protocol=${protocolW}x${protocolH} " +
                "effSurf=${effSurfW}x${effSurfH} effTouch=${effCodecW}x${effCodecH} " +
                "raw=(${event.x.toInt()},${event.y.toInt()}) scaled=(${sx.toInt()},${sy.toInt()})")
            val now = System.currentTimeMillis()
            if (now - lastTouchMappingLogAt > 5_000L) {
                lastTouchMappingLogAt = now
                com.openautolink.app.diagnostics.DiagnosticLog.i(
                    "input",
                    "Touch mapping active: video=${videoW}x${videoH} " +
                        "protocol=${protocolW}x${protocolH} " +
                        "panel=${effSurfW}x${effSurfH} " +
                        "innerTouch=${effCodecW}x${effCodecH}",
                )
            }
        }
        // Capture before coroutine enqueue, not when the delayed sender runs.
        TouchForwarderImpl { message ->
            viewModelScope.launch { sessionManager.sendSelectedTouch(message, target) }
        }.onTouch(event, effSurfW, effSurfH, effCodecW, effCodecH)
    }

    /** Handle a steering wheel key event. Returns true if consumed. */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (_carPlayState.value.selected) return false // No invented CarPlay steering/HFP mapping.
        return steeringWheelController.onKeyEvent(event)
    }

    /**
     * Run a simulated ignition cycle: shutdown, Bluetooth loss, then reconnect.
     *
     * Exists so the sequence where every recent failure has occurred can be
     * exercised in the driveway, repeatedly, instead of once per drive.
     */
    fun simulateIgnitionCycle() {
        sessionManager.debugSimulateIgnitionCycle()
    }

    /** Called when the SurfaceView surface is created or changed. */
    fun onSurfaceAvailable(surface: Surface, width: Int, height: Int) {
        pendingSurface = surface
        pendingSurfaceWidth = width
        pendingSurfaceHeight = height

        // Debounce surface changes — AAOS animates surface size on launch (788→864 in ~30 steps).
        // Without debounce, each step resets the codec, losing the codec config frame.
        surfaceDebounceJob?.cancel()
        surfaceDebounceJob = viewModelScope.launch {
            kotlinx.coroutines.delay(150)
            Log.d(TAG, "Surface stabilized at ${width}x${height}")
            com.openautolink.app.diagnostics.DiagnosticLog.i("video",
                "Surface stabilized: ${width}x${height}")
            // Publish to the SessionManager so the surface survives decoder
            // recreation regardless of which lifecycle moves first.
            sessionManager.publishSurface(surface, width, height)
            val decoder = sessionManager.videoDecoder
            if (decoder == null) {
                // Say so. This is a silent no-op that produced a black screen
                // with a perfectly healthy 41fps stream behind it: the surface
                // was ready 42s before the decoder existed, and nothing later
                // handed it over. The pending surface is kept and attached when
                // a decoder appears — the log line matters because "Surface
                // stabilized" above makes it look like something happened.
                com.openautolink.app.diagnostics.DiagnosticLog.i("video",
                    "Surface ready but no decoder yet — will attach when one exists")
                return@launch
            }
            decoder.attach(surface, width, height)
            // Surface may have attached after the bridge's SPS/PPS+IDR replay arrived,
            // meaning the IDR was dropped (codec wasn't configured yet). Request a
            // fresh keyframe so the bridge sends a new IDR now that the codec is ready.
            sessionManager.requestKeyframe()
        }
    }

    /** Called when the SurfaceView surface is destroyed. */
    fun onSurfaceDestroyed() {
        pendingSurface = null
        pendingSurfaceWidth = 0
        pendingSurfaceHeight = 0
        sessionManager.publishSurface(null, 0, 0)
        // detach() touches MediaCodec, which blocks. This is a SurfaceView
        // callback, so it arrives on the main thread.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            sessionManager.videoDecoder?.detach()
        }
    }

    /** Attach pending surface to a newly created decoder. Called by session observer. */
    internal fun attachPendingSurface() {
        val s = pendingSurface
        val d = sessionManager.videoDecoder
        if (s == null || d == null) {
            // Both silent returns produced a black screen with a healthy stream
            // behind it, and neither left a trace. Say which half was missing.
            com.openautolink.app.diagnostics.DiagnosticLog.w("video",
                "Cannot attach surface: pendingSurface=${s != null} decoder=${d != null}")
            return
        }
        d.attach(s, pendingSurfaceWidth, pendingSurfaceHeight)
    }

    private fun registerTransportNetworkCallback() {
        try {
            connectivityManager.registerNetworkCallback(
                NetworkRequest.Builder().build(),
                transportNetworkCallback,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register transport network callback: ${e.message}")
        }
    }

    private fun handleTransportNetworkUpdate(network: Network, reason: String) {
        if (!isTransportNetwork(network)) return
        synchronized(trackedTransportNetworks) {
            trackedTransportNetworks.add(network.networkHandle)
        }
        requestTransportReconnect(reason)
    }

    private fun isTransportNetwork(network: Network): Boolean {
        val linkProps = connectivityManager.getLinkProperties(network)
        val interfaceName = linkProps?.interfaceName
        if (selectedNetworkInterfaceName.isNotBlank() && interfaceName == selectedNetworkInterfaceName) {
            return true
        }

        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)
    }

    private fun requestTransportReconnect(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTransportNetworkEventAt < 750L) return
        lastTransportNetworkEventAt = now
        Log.i(TAG, "Transport network event: $reason")
    }

    override fun onCleared() {
        gmFollowBound = false
        VehiclePhoneWppGate.process.clear(gmFollowOwner)
        usbDispatchEpoch.incrementAndGet()
        unifiedUsbManager?.stop()
        unifiedUsbManager = null
        sessionManager.externalUsbTransport = false
        try {
            connectivityManager.unregisterNetworkCallback(transportNetworkCallback)
        } catch (_: Exception) {}
        wifiAvailableCallback?.let {
            try { connectivityManager.unregisterNetworkCallback(it) } catch (_: Exception) {}
        }
        wifiAvailableCallback = null
        sessionManager.onDecoderCreated = null
        videoStatsJob?.cancel()
        audioStatsJob?.cancel()
        // Stop file logging if active
        com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.disable()
        logcatCapture?.stop()
        fileLogWriter?.stop()
        DiagnosticLog.fileLogWriter = null
        unregisterUsbStorageReceiver()
        // onCleared() runs on the main thread. Hand the native teardown to a
        // plain thread — viewModelScope is already cancelled by this point, so a
        // coroutine here would never run.
        Thread({
            try {
                kotlinx.coroutines.runBlocking {
                    usbDispatchMutex.lock()
                    try {
                        retireUsbProjection()
                        usbHandoff.release()
                        usbSwitchPolicy.clearRetired()
                    } finally { usbDispatchMutex.unlock() }
                }
            } catch (_: Exception) {
                // Keep a failed exact retirement fenced; never reopen WPP on an unproved close.
                OalLog.e(TAG, "USB handoff stage=FAILED")
            } finally { carPlayCoordinator.close() }
        }, "oal-session-stop").start()
        super.onCleared()
    }
}
