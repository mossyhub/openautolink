package com.openautolink.app.transport.aasdk

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.openautolink.app.audio.AudioFrame
import com.openautolink.app.diagnostics.OalLog
import com.openautolink.app.navigation.ChargingStationDetails
import com.openautolink.app.navigation.EnergyAtDistance
import com.openautolink.app.navigation.VehicleEnergyForecast
import com.openautolink.app.transport.AudioPurpose
import com.openautolink.app.transport.ConnectionState
import com.openautolink.app.transport.ControlMessage
import com.openautolink.app.transport.WppInterfacePolicy
import com.openautolink.app.transport.bluetooth.AaWirelessBtControl
import com.openautolink.app.transport.hotspot.TcpConnector
import com.openautolink.app.transport.usb.UsbConnectionManager
import com.openautolink.app.video.VideoFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The exact Bluetooth peer of an admitted WPP native stream, not a handshake claim. */
internal class AdmittedWppPeer(val address: String, val nativeGeneration: Long)

internal class AasdkTransportOwnership {
    class Stream(val pipe: AasdkTransportPipe, wppPeerAddress: String?, generation: Long) {
        val wppPeer = wppPeerAddress?.let { AdmittedWppPeer(it, generation) }
    }

    private val active = AtomicReference<Stream?>(null)
    fun current(): Stream? = active.get()
    fun admit(stream: Stream): Boolean = active.compareAndSet(null, stream)

    // A JNI callback can run while native stop is waiting for it. Never acquire
    // connectionStartLock here, and never close/clear a successor's pipe.
    fun retire(stream: Stream): Boolean {
        if (active.get() !== stream) return false
        stream.pipe.close()
        return active.compareAndSet(stream, null)
    }

    fun stop(nativeStop: () -> Unit) {
        val stream = active.get()
        NativeTransportTeardown.closePipeBeforeNativeStop(stream?.pipe, nativeStop)
        if (stream != null) active.compareAndSet(stream, null)
    }
}

/**
 * AA session backed by native aasdk via JNI.
 *
 * The Kotlin layer owns transport (TCP socket to the phone-side companion app
 * over the shared WiFi — Car Hotspot or Phone Hotspot) and exposes the
 * resulting byte streams to the native aasdk C++ library, which speaks the
 * full AA wire protocol. Decoded frames + control messages come back through
 * JNI callbacks and are republished as Kotlin flows.
 *
 * Data flow:
 *   Phone ↔ TCP (companion app over shared WiFi) ↔ TcpConnector ↔ streams
 *     → AasdkTransportPipe → JNI → aasdk C++ → JNI callbacks
 *     → AasdkSession flows → SessionManager → VideoDecoder/AudioPlayer
 */
class AasdkSession(
    private val scope: CoroutineScope,
    private val context: Context,
) : AasdkSessionCallback {

    companion object {
        private const val TAG = "AasdkSession"
        private const val FORCE_RECONNECT_GUARD_MS = 3_000L

        /** Process-wide native onError coalescer.
         *
         *  Lives in the companion object (not on instances) so it survives
         *  AasdkSession instance churn — every startSession() in
         *  SessionManager creates a new AasdkSession, and per-instance state
         *  would reset the dedup window on each new instance. Production logs
         *  showed 14+ identical "Native error: AASDK Error: 30" lines at the
         *  same ms because the storm spans several rapid session recreations.
         *
         *  At most one log per second per (instance-agnostic) message text.
         */
        @Volatile private var lastOnErrorLogMs: Long = 0
        @Volatile private var lastOnErrorMsg: String = ""
        private var onErrorSuppressedCount = 0
        private val onErrorLock = Any()
    }

    // -- Output flows (consumed by SessionManager) --

    private val clusterVideo = AasdkClusterVideoStream()
    private val secondaryVideo = AasdkSecondaryVideoStreams()
    @Volatile var lastProtocolPongAtMs = 0L
        private set
    @Volatile var lastPrimaryPictureAtMs = 0L
        private set
    private data class NativeOutputOwner(
        val generation: Long, val owner: String, val legacyOwner: String, val offers: List<AasdkSecondaryVideoOffer>,
    )
    @Volatile private var secondaryNativeOwner: NativeOutputOwner? = null
    private val secondaryStartLock = Any()
    private class SecondaryStart(val generation: Long, val selected: List<AasdkSecondaryVideoOffer>) {
        val retired = mutableSetOf<Int>()
        var committed = selected
        var owner: NativeOutputOwner? = null
    }
    private var secondaryStart: SecondaryStart? = null // protected by secondaryStartLock
    internal class WirelessSecondaryAdmission(
        val ready: () -> List<AasdkSecondaryVideoOffer>,
        val isCurrent: (AasdkSecondaryVideoOffer) -> Boolean,
    )
    internal var wirelessSecondaryAdmission: WirelessSecondaryAdmission? = null
    val secondaryVideoSelections: StateFlow<Map<Int, AasdkSecondaryVideoSelection>> = secondaryVideo.selections
    val secondaryVideoFrames: Flow<AasdkSecondaryVideoFrame> = secondaryVideo.frames
    fun isCurrentSecondaryVideo(frame: AasdkSecondaryVideoFrame) = secondaryVideo.isCurrent(frame)
    fun retireSecondaryVideo(channelId: Int) = retireSecondaryVideo(channelId, null)
    internal fun retireSecondaryVideo(offer: AasdkSecondaryVideoOffer) = retireSecondaryVideo(offer.channelId, offer)

    private fun retireSecondaryVideo(channelId: Int, offer: AasdkSecondaryVideoOffer?) {
        val (authority, sendNative) = synchronized(secondaryStartLock) {
            val starting = secondaryStart
            if (starting != null) {
                if (starting.committed.none { it.channelId == channelId && (offer == null || it === offer) } ||
                    !starting.retired.add(channelId)) return
                (starting.owner ?: return) to false
            } else {
                val active = secondaryNativeOwner ?: return
                if (offer != null && active.offers.none { it === offer }) return
                active to true
            }
        }
        retireManagedSecondary(channelId, authority)
        if (sendNative && authority.generation > 0) AasdkNative.nativeRetireSecondaryVideo(channelId, authority.generation)
    }

    private fun retireManagedSecondary(channelId: Int, authority: NativeOutputOwner) {
        secondaryVideo.retire(channelId, expectedOwner = authority.owner)
        if (channelId == 3) clusterVideo.retire(authority.legacyOwner)
    }
    val clusterVideoSelection: StateFlow<AasdkClusterVideoSelection?> = clusterVideo.selection
    val clusterVideoFrames: Flow<AasdkClusterVideoFrame> = clusterVideo.frames

    /** Recheck after every consumer queue, immediately before decoder admission. */
    fun isCurrentClusterVideo(frame: AasdkClusterVideoFrame): Boolean = clusterVideo.isCurrent(frame)

    /** Local optional-output retirement only; never stops/reconnects the AA session. */
    fun retireClusterVideo() = retireSecondaryVideo(3)

    @Volatile var evTelemetryToken: String = java.util.UUID.randomUUID().toString()
        private set
    private val evReceiptLock = Any()
    class SelectedTouchGeometry internal constructor(
        val width: Int,
        val height: Int,
        internal val nativeGeneration: Long,
        internal val nativeSelection: Long,
    )
    private var selectedVideoGeometry: SelectedTouchGeometry? = null
    private var videoGeometryEpoch = 0L
    val activeVideoGeometry: Pair<Int, Int>?
        get() = synchronized(evReceiptLock) { selectedVideoGeometry?.let { it.width to it.height } }
    internal val selectedTouchGeometry: SelectedTouchGeometry?
        get() = synchronized(evReceiptLock) { selectedVideoGeometry }
    fun beginEvTelemetryGeneration() {
        secondaryVideo.retire()
        clusterVideo.retire()
        synchronized(evReceiptLock) {
            evTelemetryToken = java.util.UUID.randomUUID().toString()
            selectedVideoGeometry = null
            videoGeometryEpoch++
        }
    }
    private fun resetSelectedVideoGeometry() = synchronized(evReceiptLock) {
        selectedVideoGeometry = null
        videoGeometryEpoch++
    }
    private fun telemetryCallback(): AasdkSessionCallback = telemetryCallback(sdrConfig)

    private fun telemetryCallback(
        config: AasdkSdrConfig,
        start: SecondaryStart? = null,
        stream: AasdkTransportOwnership.Stream? = nativeTransport.current(),
    ): AasdkSessionCallback {
        val owner = evTelemetryToken
        val geometryEpoch = synchronized(evReceiptLock) { videoGeometryEpoch }
        lastProtocolPongAtMs = 0L
        lastPrimaryPictureAtMs = 0L
        val frozenOffers = config.frozenSecondaryOffers()
        val clusterOwner = clusterVideo.begin(config.clusterOffer?.takeIf { frozenOffers.any { offer -> offer.channelId == 3 } })
        secondaryVideo.configure(frozenOffers)
        val secondaryOwner = secondaryVideo.begin()
        secondaryNativeOwner = NativeOutputOwner(nativeSessionGeneration.get(), secondaryOwner, clusterOwner, frozenOffers)
        return object : AasdkSessionCallback by this {
            override fun onSessionStarted() {
                // Native emits this after discovery and after creating the optional handlers.
                start?.let(::secondaryHandlersStarted)
                this@AasdkSession.onSessionStarted()
            }
            override fun onVideoFrame(data: ByteArray, timestampUs: Long, width: Int, height: Int, flags: Int) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken && geometryEpoch == videoGeometryEpoch) {
                        this@AasdkSession.onVideoFrame(data, timestampUs, width, height, flags)
                    }
                }
            }
            override fun onProtocolPong() {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken && geometryEpoch == videoGeometryEpoch) {
                        this@AasdkSession.onProtocolPong()
                    }
                }
            }
            override fun onSecondaryVideoState(channelId: Int, streamEpoch: Long, codecType: Int, configurationIndex: Int, mediaSessionId: Int, active: Boolean) {
                secondaryVideo.onState(secondaryOwner, channelId, streamEpoch, codecType, configurationIndex, mediaSessionId, active)
                if (channelId == 3) clusterVideo.onState(clusterOwner, streamEpoch, codecType, configurationIndex, mediaSessionId, active)
            }
            override fun onSecondaryVideoFrame(channelId: Int, data: ByteArray, timestampUs: Long, streamEpoch: Long, flags: Int) {
                secondaryVideo.onFrame(secondaryOwner, channelId, data, timestampUs, streamEpoch, flags)
                if (channelId == 3) clusterVideo.onFrame(clusterOwner, data, timestampUs, streamEpoch, flags)
            }
            override fun onClusterVideoState(streamEpoch: Long, codecType: Int, configurationIndex: Int, mediaSessionId: Int, active: Boolean) {
                secondaryVideo.onState(secondaryOwner, 3, streamEpoch, codecType, configurationIndex, mediaSessionId, active)
                clusterVideo.onState(clusterOwner, streamEpoch, codecType, configurationIndex, mediaSessionId, active)
            }
            override fun onClusterVideoFrame(data: ByteArray, timestampUs: Long, streamEpoch: Long, flags: Int) {
                secondaryVideo.onFrame(secondaryOwner, 3, data, timestampUs, streamEpoch, flags)
                clusterVideo.onFrame(clusterOwner, data, timestampUs, streamEpoch, flags)
            }
            override fun onVideoGeometrySelected(width: Int, height: Int) {
                onVideoGeometrySelected(width, height, 0L)
            }
            override fun onVideoGeometrySelected(width: Int, height: Int, selection: Long) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken && geometryEpoch == videoGeometryEpoch) {
                        this@AasdkSession.onVideoGeometrySelected(width, height, selection)
                    }
                }
            }
            override fun onSessionStopped(reason: String) {
                synchronized(secondaryStartLock) { if (secondaryStart === start) secondaryStart = null }
                secondaryVideo.retire(expectedOwner = secondaryOwner)
                clusterVideo.retire(clusterOwner)
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) {
                        if (geometryEpoch == videoGeometryEpoch) {
                            selectedVideoGeometry = null
                            videoGeometryEpoch++
                        }
                        com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.gap(owner, "phone_disconnected")
                    }
                }
                if (stream == null || nativeTransport.retire(stream)) {
                    this@AasdkSession.onSessionStopped(reason)
                }
            }
            override fun onNavigationStatus(status: Int) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) this@AasdkSession.onNavigationStatus(status)
                }
            }
            override fun onNavigationTurn(maneuver: String, road: String, iconPng: ByteArray?) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) this@AasdkSession.onNavigationTurn(maneuver, road, iconPng)
                }
            }
            override fun onNavigationDistance(distanceMeters: Int, etaSeconds: Int, displayDistance: String?, displayUnit: String?) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) this@AasdkSession.onNavigationDistance(distanceMeters, etaSeconds, displayDistance, displayUnit)
                }
            }
            override fun onNavigationFullState(maneuver: String?, road: String?, iconPng: ByteArray?, distanceMeters: Int, etaSeconds: Int, displayDistance: String?, displayUnit: String?, lanes: String?, cue: String?, roundaboutExitNumber: Int, currentRoad: String?, destination: String?, etaFormatted: String?, timeToArrivalSeconds: Long, destDistanceMeters: Int, destDistDisplay: String?, destDistUnit: String?) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) this@AasdkSession.onNavigationFullState(maneuver, road, iconPng, distanceMeters, etaSeconds, displayDistance, displayUnit, lanes, cue, roundaboutExitNumber, currentRoad, destination, etaFormatted, timeToArrivalSeconds, destDistanceMeters, destDistDisplay, destDistUnit)
                }
            }
            override fun onVehicleEnergyForecast(nextStopDistanceMeters: Int, nextStopArrivalEnergyWh: Int, nextStopTimeSeconds: Int, distanceToEmptyMeters: Int, distanceToEmptyEnergyWh: Int, distanceToEmptyTimeSeconds: Int, forecastQuality: Int, minimumDepartureEnergyWh: Int, maximumRatedPowerWatts: Int, estimatedChargingTimeSeconds: Int) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) this@AasdkSession.onVehicleEnergyForecast(nextStopDistanceMeters, nextStopArrivalEnergyWh, nextStopTimeSeconds, distanceToEmptyMeters, distanceToEmptyEnergyWh, distanceToEmptyTimeSeconds, forecastQuality, minimumDepartureEnergyWh, maximumRatedPowerWatts, estimatedChargingTimeSeconds)
                }
            }
            override fun onNativeLog(level: Int, tag: String, message: String) {
                synchronized(evReceiptLock) {
                    if (owner == evTelemetryToken) this@AasdkSession.onNativeLog(level, tag, message)
                }
            }
        }
    }
    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _videoFrames = MutableSharedFlow<VideoFrame>(extraBufferCapacity = 30)
    val videoFrames: SharedFlow<VideoFrame> = _videoFrames.asSharedFlow()

    /** Negotiated video codec type from phone. 3=H.264, 5=VP9, 7=H.265 */
    private val _negotiatedCodecType = MutableStateFlow(0)
    val negotiatedCodecType: StateFlow<Int> = _negotiatedCodecType.asStateFlow()

    private val _audioFrames = MutableSharedFlow<AudioFrame>(extraBufferCapacity = 60)
    val audioFrames: SharedFlow<AudioFrame> = _audioFrames.asSharedFlow()

    private val _controlMessages = MutableSharedFlow<ControlMessage>(extraBufferCapacity = 64)
    val controlMessages: Flow<ControlMessage> = _controlMessages.asSharedFlow()

    /**
     * Native audio callbacks arrive on one io_service strand. The mailbox keeps
     * only the latest lifecycle state for each of the five purposes, while a
     * conflated wake signal preserves nonblocking delivery without an unbounded
     * peer-driven queue.
     */
    private val pendingAudioLifecycle = AudioLifecycleMailbox()
    private val audioLifecycleSignals = Channel<Unit>(Channel.CONFLATED)
    private val audioLifecycleLock = Any()
    private val audioLifecycleClosed = AtomicBoolean(false)
    private val audioLifecycleJob: Job = scope.launch {
        for (signal in audioLifecycleSignals) {
            while (true) {
                var rejected: ControlMessage? = null
                val hadMessage = synchronized(audioLifecycleLock) {
                    if (audioLifecycleClosed.get()) {
                        false
                    } else {
                        val message = pendingAudioLifecycle.poll()
                            ?: return@synchronized false
                        if (!_controlMessages.tryEmit(message)) rejected = message
                        true
                    }
                }
                if (!hadMessage) break
                rejected?.let { message ->
                    val requeued = synchronized(audioLifecycleLock) {
                        !audioLifecycleClosed.get() && pendingAudioLifecycle.offerFirst(message)
                    }
                    if (requeued) {
                        delay(1)
                    } else {
                        com.openautolink.app.diagnostics.DiagnosticLog.e(
                            "audio",
                            "Audio lifecycle publication rejected: ${message::class.simpleName}",
                        )
                    }
                }
            }
        }
    }

    private val _vehicleEnergyForecast = MutableStateFlow<VehicleEnergyForecast?>(null)
    val vehicleEnergyForecast: StateFlow<VehicleEnergyForecast?> =
        _vehicleEnergyForecast.asStateFlow()

    // -- Config (set before start()) --

    var sdrConfig = AasdkSdrConfig()

    // TCP connector — hotspot transport or WPP's companion-proxy route.
    @Volatile private var _tcpConnector: TcpConnector? = null
    /** Serializes connector ownership, socket handoff, and synchronous teardown. */
    private val connectionStartLock = Any()
    private var tcpConnectorWppPeer: String? = null // protected by connectionStartLock

    /** WPP inbound fallback while no companion-proxy endpoint has been selected. */
    @Volatile
    private var _wppServer: com.openautolink.app.transport.hotspot.WppTcpServer? = null
    /** Frozen before start; the two WPP routes never poll each other's sockets or addresses. */
    internal var directWppEnabled = false
    private class DirectPeerOffer(val endpoint: InetSocketAddress, val address: String)
    private var directPeerOffer: DirectPeerOffer? = null // protected by connectionStartLock
    private val directWpp = com.openautolink.app.transport.hotspot.DirectWppTransport(
        scope = scope,
        now = android.os.SystemClock::elapsedRealtime,
        network = { com.openautolink.app.transport.WppInterfacePolicy.liveInterfaceIpv4(wppInterfaceName) },
        permitted = { directWppEnabled && !explicitStop && wirelessPermitted() },
        accepted = { socket, current ->
            synchronized(connectionStartLock) {
                val offer = directPeerOffer?.takeIf { it.endpoint == socket.localSocketAddress }
                // current() qualifies this exact attempt/epoch even if its port was reused.
                if (offer == null || !current() || transportPipe != null) false
                else {
                    OalLog.i(TAG, "Direct WPP: scoped offered socket accepted — starting AASDK")
                    com.openautolink.app.transport.hotspot.WppTcpServer.tuneSocket(socket)
                    handleConnection(socket, offer.address, current)
                    transportPipe != null
                }
            }
        },
    )

    internal fun directWppListener(phoneBtAddress: String, ownerCurrent: () -> Boolean): com.openautolink.app.transport.bluetooth.DirectWppOffer? {
        val peerCurrent = com.openautolink.app.transport.bluetooth.VehiclePhoneWppGate.process.admit(phoneBtAddress) ?: return null
        return synchronized(connectionStartLock) {
            if (transportPipe != null) return@synchronized null
            directWpp.prepare { ownerCurrent() && peerCurrent() }?.also {
                directPeerOffer = DirectPeerOffer(it.endpoint, phoneBtAddress)
            }
        }
    }

    // -- (A) Video frame-flow diagnostic counters --
    // Periodically summarize inbound frame flow into the triaged DiagnosticLog
    // so a black-video gap definitively shows whether bytes are still arriving
    // (P-frames flowing but no IDR to anchor) vs the encoder being silent.
    // All touched only from onVideoFrame (native io thread) + reset on start.
    private var vfWindowStartMs: Long = 0L
    private var vfFrameCount: Int = 0
    private var vfKeyframeCount: Int = 0
    private var vfByteCount: Long = 0L
    private var vfLastFrameMs: Long = 0L
    private val vfLogIntervalMs = 2000L

    // USB connection manager — only used in "usb" transport mode
    private var _usbConnectionManager: UsbConnectionManager? = null

    /** Current transport mode: "hotspot", "usb", or "wpp". */
    var transportMode: String = "hotspot"

    /** Immutable interface name owned by this WPP session generation. */
    var wppInterfaceName: String = "ap_br_swlan0"

    /** Manual IP address for testing (emulator). Overrides gateway/mDNS discovery. */
    var manualIpAddress: String? = null

    /** True when stop() was called explicitly (user-initiated). False when session died on its own. */
    @Volatile
    private var explicitStop = false

    /** Consecutive reconnect failures — drives exponential backoff. Also
     *  exposed as a StateFlow so the UI controller can escalate (e.g., open
     *  the phone picker) after a threshold of repeated failures. */
    @Volatile
    private var consecutiveReconnectFailures = 0
    private val _reconnectAttempt = MutableStateFlow(0)
    val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    /** True when the last failure was an AA protocol/handshake error (Error 30). */
    @Volatile
    private var lastFailureWasProtocolError = false

    private val nativeTransport = AasdkTransportOwnership()
    private val transportPipe: AasdkTransportPipe? get() = nativeTransport.current()?.pipe
    internal fun admittedWppPeer(): AdmittedWppPeer? = nativeTransport.current()?.wppPeer
    private val detachedUsbTransports =
        java.util.concurrent.ConcurrentHashMap.newKeySet<AasdkTransportPipe>()

    /**
     * Handle to the single pending auto-reconnect coroutine (the backoff delay +
     * transport restart scheduled from [onSessionStopped]). Tracked so that (a)
     * a new teardown cancels an already-pending retry instead of stacking a
     * second timer, and (b) a successful [onSessionStarted] cancels any pending
     * retry so a STALE timer can't tear down the healthy session it raced with.
     *
     * Root cause of the deep-sleep reconnect storm (0.1.363 log 2026-07-19):
     * several rapid teardowns during the wake window each armed their own
     * fire-and-forget `scope.launch { delay(); startTcp() }` with no handle, so
     * a leftover timer restarted the transport on top of an already-connected
     * session — killing it and scheduling yet another retry (self-perpetuating).
     * Guarded by [reconnectLock]; assignments and cancels are serialized.
     */
    @Volatile
    private var reconnectJob: kotlinx.coroutines.Job? = null
    private val reconnectLock = Any()
    private val forceReconnectGate = ReconnectSingleFlightGate()

    private fun cancelPendingReconnect(why: String) {
        synchronized(reconnectLock) {
            reconnectJob?.let {
                if (it.isActive) {
                    it.cancel()
                    OalLog.i(TAG, "Cancelled pending reconnect ($why)")
                }
            }
            reconnectJob = null
        }
    }

    private val wirelessPolicy by lazy { com.openautolink.app.data.AppPreferences.getInstance(context).projectionConnectionPolicy }
    private var wirelessTicket: com.openautolink.app.transport.ProjectionConnectionPolicy.AaWirelessTicket? = null
    private fun wirelessPermitted() = wirelessPolicy.admitsAndroidAuto(wirelessTicket)

    fun start() {
        if (transportMode != "usb") {
            wirelessTicket = wirelessPolicy.aaWirelessTicket()
            if (!wirelessPermitted()) return
        }
        explicitStop = false
        consecutiveReconnectFailures = 0
        _reconnectAttempt.value = 0
        lastFailureWasProtocolError = false
        _connectionState.value = ConnectionState.DISCONNECTED

        when (transportMode) {
            "usb" -> startUsb()
            "wpp" -> startWpp()
            else -> startTcp()
        }
    }

    /**
     * Google WiFi Projection Protocol bootstrap.
     *
     * Standard WPP advertises the head unit's `{ip, port}` over Bluetooth RFCOMM
     * and the phone opens TCP inbound. On GM, OAL may instead advertise the
     * companion's phone-local proxy; then [dialCompanion] stops this inbound
     * listener and the car dials outbound from the same selected interface.
     *
     * The native session neither knows nor cares which side dialled — it needs a
     * connected socket — so this reuses [handleConnection] unchanged.
     */
    private fun startWpp(recovery: Boolean = false) {
        if (!wirelessPermitted()) return
        if (directWppEnabled) {
            val ports = com.openautolink.app.data.AppPreferences.getInstance(context).currentWirelessPorts
            directWpp.start(ports) {
                OalLog.i(TAG, "Direct WPP: selected interface ready for Bluetooth offers")
                if (recovery) com.openautolink.app.transport.bluetooth.AaWirelessBtControl.readvertise()
            }
            return
        }
        // Which side dials depends on which endpoint we advertised over Bluetooth.
        //
        //   companion loopback  -> the COMPANION is the server (it listens on 5277
        //                          for us, and bridges AA's localhost connection to
        //                          that socket). We must DIAL OUT, exactly as in
        //                          ordinary hotspot mode.
        //   car's own address   -> WE are the server and the phone dials in.
        //
        // Getting this wrong deadlocks silently with both ends listening: observed
        // in-vehicle at 16:18, where AA connected to the companion's proxy and the
        // companion then timed out with "No car socket within 30000ms — AA
        // connected but no car ready", because the car was listening too.
        // If we already know where the companion is, dial it now.
        //
        // Save & Reconnect restarts the session, and the restart came up in
        // listen mode waiting for an inbound connection the car's AP will not
        // permit. No new Bluetooth handshake follows a restart — the phone is
        // already connected and has no reason to re-dial — so the car sat
        // listening forever showing "searching for phone" while the phone showed
        // "connected". Discovery even found the phone; nothing acted on it,
        // because in WPP mode only the handshake triggers a dial.
        if (recovery) {
            val known = com.openautolink.app.transport.bluetooth.AaWirelessBtControl
                .withIdentityValidatedCompanion { address, peerAddress ->
                    OalLog.i(TAG, "WPP recovery with a known companion at $address — dialling " +
                            "and refreshing SDP so Android Auto opens a replacement socket")
                    startTcp(manualIp = address, wppPeerAddress = peerAddress)
                }
            // One recovery owner performs exactly one refresh. If a companion is
            // known, its source-bound connector is started before publication. If
            // not, the bind-ready callback below publishes only after the selected-
            // interface listener really exists.
            if (known != null) {
                com.openautolink.app.transport.bluetooth.AaWirelessBtControl.readvertise()
                return
            }
        } else {
            OalLog.i(TAG, "Initial WPP owner installed — waiting for its admitted Bluetooth " +
                    "handshake instead of pre-dialling a cached companion")
        }
        // NOTE: the ByeBye for this path lives in startTcp(), not here — Save &
        // Reconnect reaches the transport through connect(), never through
        // SessionManager.reconnect(), so a goodbye added there is never sent.
        // Measured: "stop() closing transport WITHOUT ByeBye reason=stopped"
        // followed by ~50 handshakes in 60s with no reconnection.

        // Otherwise wait for the handshake to tell us where to go.
        // Deliberately NOT deciding listen-vs-dial here.
        //
        // At session start the companion's address is almost always unknown -
        // discovery has not run yet - so this used to pick "listen" every time and
        // could never change its mind. Measured: the listener bound at 16:16:43,
        // the companion was located at 16:21:35, and in between the car completed
        // ten handshakes advertising the companion's proxy while never dialling it
        // once. Android Auto connected to that proxy ten times and timed out ten
        // times.
        //
        // The dial is now triggered by the Bluetooth handshake instead, at the
        // moment it selects the loopback endpoint and therefore knows the address.
        // See AaWirelessBtControl -> onCompanionSelected.

        OalLog.i(TAG, "Starting WPP selected-interface inbound listener; " +
                "the handshake may switch to the companion's outbound proxy")
        _wppServer?.stop()
        lateinit var server: com.openautolink.app.transport.hotspot.WppTcpServer
        server = com.openautolink.app.transport.hotspot.WppTcpServer(
            scope = scope,
            onSocketReady = { wppSocket ->
                scope.launch(Dispatchers.IO) {
                    synchronized(connectionStartLock) {
                        if (_wppServer !== server) {
                            OalLog.i(TAG, "Retired WPP server delivered a late socket — closing it")
                            runCatching { wppSocket.close() }
                        } else {
                            OalLog.i(TAG, "WPP socket accepted — starting aasdk native session")
                            handleConnection(wppSocket)
                        }
                    }
                }
            },
            onBound = {
                if (recovery) {
                    OalLog.i(TAG, "WPP recovery listener bound — refreshing SDP")
                    com.openautolink.app.transport.bluetooth.AaWirelessBtControl.readvertise()
                }
            },
            bindInterfaceName = wppInterfaceName,
            admissionCheck = ::wirelessPermitted,
        )
        _wppServer = server
        server.start()
    }

    /** Wait until WPP has a real selected-interface listener before admission. */
    suspend fun awaitWppTransportReady(): Boolean {
        if (transportMode != "wpp") return true
        if (directWppEnabled) return directWpp.awaitReady()
        return _wppServer?.awaitBound() == true
    }

    /** Resolve a pending bind wait before a lifecycle replacement queues on its mutex. */
    fun cancelPendingWppTransportStart(reason: String) {
        if (transportMode != "wpp") return
        directWpp.stop()
        val server = _wppServer ?: return
        OalLog.i(TAG, "Cancelling WPP transport start before $reason")
        server.stop()
        if (_wppServer === server) _wppServer = null
    }

    /**
     * Dial a companion that the Bluetooth handshake just located.
     *
     * Called when the handshake selects the loopback endpoint, so the car socket
     * is opened before Android Auto is told to connect - rather than the proxy
     * holding an AA connection open waiting for a car that never dials.
     */
    /**
     * Invoked immediately before each native session start, so the UI can make
     * sure the decoder still has a surface.
     */
    @Volatile
    var onNativeSessionStarting: (() -> Boolean)? = null

    /** Desired HU mute state, retained across native transport replacement. */
    private val headUnitMuteLock = Any()
    @Volatile
    var desiredHeadUnitMuted: Boolean? = null
        private set
    private val nativeSessionGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    fun currentNativeSessionGeneration(): Long = nativeSessionGeneration.get()

    /** Tracks the TCP target across every start path, including WPP restart. */
    private val companionDialState = CompanionDialState()

    /**
     * True briefly around a deliberate session replacement.
     *
     * The native error that follows our own teardown looks identical to a real
     * protocol rejection, and misreading it inflates the reconnect backoff.
     */
    @Volatile
    private var selfInflictedTeardown = false

    // Manual IP-only dials remain supported but cannot assert Bluetooth ownership.
    fun dialCompanion(ip: String, peerAddress: String? = null) = synchronized(connectionStartLock) {
        if (directWppEnabled || explicitStop || !wirelessPermitted()) return@synchronized
        if (transportMode == "wpp" && transportPipe != null) return@synchronized
        // The ignition-cycle simulation holds the session down deliberately;
        // reconnecting mid-window makes the test meaningless.
        if (com.openautolink.app.transport.bluetooth.AaWirelessBtControl.simulatedIgnitionOff) {
            OalLog.i(TAG, "Ignition simulation is in its off window — not dialling $ip")
            return@synchronized
        }
        // Refuse only a same-target dial that is genuinely in flight. An active
        // connector can also be an endless retry to a phone that has left the car;
        // when Bluetooth resolves a different phone, that retry must be replaced.
        // Refusing whenever a connector merely EXISTS makes stale ownership
        // permanent and is why Liz's reachable companion was ignored all day.
        val existing = _tcpConnector
        val existingIsActive = existing?.isActive == true
        if (companionDialState.shouldIgnoreActiveDial(ip, existingIsActive) &&
            (transportMode != "wpp" || tcpConnectorWppPeer.equals(peerAddress, ignoreCase = true))) {
            OalLog.i(TAG, "Already dialling $ip — ignoring the same-target request while " +
                    "that connector is still active")
            return@synchronized
        }
        // A live native session outranks a fresh handshake asking us to dial.
        //
        // Re-advertising (0.1.422) makes the phone re-dial over Bluetooth, which
        // produces a new handshake, which resolves the endpoint and calls back
        // here. Dialling then tears down the session that handshake was for —
        // handleConnection() replaces the live pipe — which surfaces as a
        // protocol error, schedules a retry, and the retry re-advertises again.
        // Measured 2026-08-10 08:21-08:24: 13 endpoint resolutions, 21 session
        // deaths, sessions dying 8ms after being created, for three minutes.
        //
        // It only stopped because the backoff grew to 30s and finally left a gap
        // long enough for one session to outlive the next handshake.
        //
        // If a session is already carrying data to this same companion, the
        // handshake is telling us something we have already acted on.
        if (companionDialState.shouldIgnoreRedial(ip, transportPipe != null)) {
            OalLog.i(TAG, "Already connected to $ip — ignoring the re-dial from " +
                    "this handshake rather than tearing down a live session")
            return@synchronized
        }
        if (existing != null) {
            if (existingIsActive) {
                OalLog.i(TAG, "Replacing active connector target " +
                        "${existing.manualIp ?: "discovery"} with different phone $ip")
            } else {
                OalLog.i(TAG, "Replacing a dead connector to dial $ip")
            }
        }
        OalLog.i(TAG, "Companion at $ip — dialling its proxy now (companion is the server)")
        _wppServer?.stop()
        _wppServer = null
        startTcp(manualIp = ip, wppPeerAddress = peerAddress)
    }

    private fun startTcp(manualIp: String? = null, wppPeerAddress: String? = null) {
        if (!wirelessPermitted()) return
        OalLog.i(TAG, "Starting TCP connector (hotspot or WPP companion-proxy transport)")
        synchronized(connectionStartLock) {
            if (transportMode == "wpp" && (explicitStop || transportPipe != null)) return
            // Record at the common ownership boundary. WPP restart calls startTcp()
            // directly, so recording only in dialCompanion() leaves the guard stale.
            companionDialState.recordStartTcpTarget(manualIp)
            if (!manualIp.isNullOrBlank()) {
                OalLog.i(TAG, "Recorded TCP target $manualIp for the live-session re-dial guard")
            }

            _tcpConnector?.stop()
            _tcpConnector = null
            lateinit var connector: TcpConnector
            connector = TcpConnector(
                context,
                scope,
                onSocketReady = { tcpSocket ->
                    scope.launch(Dispatchers.IO) {
                        synchronized(connectionStartLock) {
                            if (_tcpConnector !== connector) {
                                OalLog.i(TAG, "Superseded connector delivered a late socket — closing it")
                                runCatching { tcpSocket.close() }
                            } else {
                                OalLog.i(TAG, "TCP socket ready — starting aasdk native session")
                                handleConnection(tcpSocket, wppPeerAddress)
                            }
                        }
                    }
                },
                admissionCheck = ::wirelessPermitted,
                onConnectFailure = {
                    synchronized(connectionStartLock) {
                        if (_tcpConnector === connector) {
                            // Drive the same reconnectAttempt counter the session-stopped
                            // path uses, even when TCP never reaches native aasdk.
                            consecutiveReconnectFailures++
                            _reconnectAttempt.value = consecutiveReconnectFailures
                        } else {
                            OalLog.i(TAG, "Ignoring connect failure from a superseded connector")
                        }
                    }
                },
            )
            // WPP owns exactly one interface end-to-end; bind its selected source.
            if (transportMode == "wpp") {
                val selectedSourceIpv4 = WppInterfacePolicy.liveIpv4(wppInterfaceName)
                if (selectedSourceIpv4 == null) {
                    OalLog.e(TAG, "Selected WPP interface $wppInterfaceName has no live IPv4 — " +
                            "aborting connector start; no fallback allowed")
                    connector.stop()
                    if (_tcpConnector === connector) _tcpConnector = null
                    _connectionState.value = ConnectionState.DISCONNECTED
                    return@synchronized
                }
                connector.sourceIpv4 = selectedSourceIpv4
            }
            // An explicit dial target wins over the configured manual IP.
            connector.manualIp = manualIp ?: manualIpAddress
            _tcpConnector = connector
            tcpConnectorWppPeer = wppPeerAddress
            connector.start()
        }
    }

    /** Device detection lives with the unified projection owner, not the AA session. */
    var externalUsbTransport: Boolean = false

    fun acceptUsbTransport(pipe: AasdkTransportPipe) = handleUsbConnection(pipe)

    fun detachUsbTransport(pipe: AasdkTransportPipe, retired: () -> Unit) {
        detachedUsbTransports.add(pipe)
        scope.launch(Dispatchers.IO) {
            if (retireDetachedUsbTransport(pipe)) retired()
        }
    }

    private fun startUsb() {
        if (externalUsbTransport) return
        OalLog.i(TAG, "Starting aasdk session (USB transport)")
        _usbConnectionManager?.stop()
        _usbConnectionManager = UsbConnectionManager(
            context = context,
            scope = scope,
            onTransportReady = { usbTransportPipe ->
                scope.launch(Dispatchers.IO) {
                    OalLog.i(TAG, "USB transport ready — starting aasdk native session")
                    handleUsbConnection(usbTransportPipe)
                }
            },
            onTransportDetached = { usbTransportPipe, retired ->
                // Revoke synchronously at the manager callback boundary. The
                // ready callback is queued on IO too; without this marker it can
                // run after retirement acknowledged and start a detached pipe.
                detachedUsbTransports.add(usbTransportPipe)
                scope.launch(Dispatchers.IO) {
                    if (retireDetachedUsbTransport(usbTransportPipe)) {
                        retired()
                    } else {
                        OalLog.e(TAG, "Detached USB native attempt did not retire — " +
                                "replacement remains blocked")
                    }
                }
            },
        )
        _usbConnectionManager?.start()
    }

    private fun handleUsbConnection(pipe: AasdkTransportPipe) {
        synchronized(connectionStartLock) {
            if (detachedUsbTransports.remove(pipe)) {
                OalLog.i(TAG, "Queued USB transport was detached before native start — discarding it")
                pipe.close()
                return
            }
            _connectionState.value = ConnectionState.CONNECTING
            OalLog.i(TAG, "Starting native aasdk session (USB): " +
                    "${sdrConfig.videoWidth}x${sdrConfig.videoHeight}")
            if (onNativeSessionStarting?.invoke() == false) {
                OalLog.i(TAG, "USB native start rejected by session owner")
                pipe.close()
                _connectionState.value = ConnectionState.DISCONNECTED
                return
            }
            try {
                resetSelectedVideoGeometry()
                nativeSessionGeneration.set(AasdkNative.nativeCreateSession())
                primeDesiredHeadUnitMuteOnNativeSession()
                check(nativeTransport.admit(AasdkTransportOwnership.Stream(pipe, null, nativeSessionGeneration.get())))
                AasdkNative.nativeStartSession(pipe, telemetryCallback(), sdrConfig)
            } catch (e: Exception) {
                OalLog.e(TAG, "Native session start failed (USB): ${e.message}")
                closeFailedNativeStart(pipe)
                _connectionState.value = ConnectionState.DISCONNECTED
            }
        }
    }

    private fun retireDetachedUsbTransport(pipe: AasdkTransportPipe): Boolean =
        synchronized(connectionStartLock) {
            if (transportPipe !== pipe) {
                OalLog.i(TAG, "Ignoring stale USB detach — its native transport is no longer current")
                return@synchronized true
            }
            OalLog.i(TAG, "Active USB pipe detached — closing transport before native stop")
            explicitStop = true
            try {
                nativeTransport.stop {
                    AasdkNative.nativeStopSession()
                }
                detachedUsbTransports.remove(pipe)
                _connectionState.value = ConnectionState.DISCONNECTED
                OalLog.i(TAG, "Detached USB native attempt retired — ready for re-enumeration")
                true
            } catch (e: Exception) {
                OalLog.e(TAG, "Detached USB native retirement failed: ${e.message}")
                false
            } finally {
                explicitStop = false
            }
        }

    private fun closeFailedNativeStart(pipe: AasdkTransportPipe) {
        val stream = nativeTransport.current()?.takeIf { it.pipe === pipe }
        if (stream != null) nativeTransport.retire(stream) else pipe.close()
    }

    private fun handleConnection(socket: Socket) = handleConnection(socket, wppPeerAddress = null)

    private fun handleConnection(socket: Socket, wppPeerAddress: String?, directCurrent: () -> Boolean = { true }) {
        synchronized(connectionStartLock) {
        if (!wirelessPermitted() || !directCurrent() ||
            (transportMode == "wpp" && (explicitStop || transportPipe != null))) {
            runCatching { socket.close() }
            return
        }
        _connectionState.value = ConnectionState.CONNECTING

        // Say goodbye to the phone before replacing a live native session.
        //
        // Every teardown on this path logged "stop() closing transport WITHOUT
        // ByeBye", so the phone kept believing the old session was alive and
        // refused the new one — about 50 handshakes in 60 seconds with no
        // reconnection. Save & Reconnect reaches the transport through
        // connect(), never through SessionManager.reconnect(), which is why a
        // goodbye added there was never sent.
        if (transportPipe != null) {
            OalLog.i(TAG, "Replacing a live session — sending ByeBye first")
            selfInflictedTeardown = true
            runCatching { AasdkNative.nativeShutdownGracefully("reconnect", 400) }
            Thread.sleep(400)
            // Give the native error that follows our own stop() a moment to be
            // attributed correctly, then go back to trusting Error 30.
            scope.launch {
                kotlinx.coroutines.delay(1500)
                selfInflictedTeardown = false
            }
        }

        try {
            socket.soTimeout = AasdkTransportPipe.READ_POLL_TIMEOUT_MS
        } catch (e: Exception) {
            OalLog.e(TAG, "Cannot bound TCP read for safe teardown: ${e.message}")
            runCatching { socket.close() }
            _connectionState.value = ConnectionState.DISCONNECTED
            return
        }
        val input = socket.getInputStream()
        val output = socket.getOutputStream()

        OalLog.i(TAG, "Starting native aasdk session: ${sdrConfig.videoWidth}x${sdrConfig.videoHeight}")
        // Re-attach the surface on EVERY native session start, not only when a
        // decoder is constructed. A transport restart (retry, or a dial from the
        // Bluetooth handshake) reuses the existing decoder, so the
        // decoder-created hook never fires — and the reused decoder has no
        // surface after the old one was destroyed. Measured: video ran at 41fps
        // for 25s into a decoder with nothing to render to.
        if (!directCurrent() || onNativeSessionStarting?.invoke() == false || !wirelessPermitted() || !directCurrent()) {
            OalLog.i(TAG, "TCP native start rejected by session owner")
            runCatching { socket.close() }
            _connectionState.value = ConnectionState.DISCONNECTED
            return
        }

        val pipe = AasdkTransportPipe(input, output)

        try {
            resetSelectedVideoGeometry()
            nativeSessionGeneration.set(AasdkNative.nativeCreateSession())
            primeDesiredHeadUnitMuteOnNativeSession()
            val peer = wppPeerAddress.takeIf { transportMode == "wpp" }
            val stream = AasdkTransportOwnership.Stream(pipe, peer, nativeSessionGeneration.get())
            startWirelessNative(stream, directCurrent)
        } catch (e: Exception) {
            OalLog.e(TAG, "Native session start failed: ${e.message}")
            closeFailedNativeStart(pipe)
            _connectionState.value = ConnectionState.DISCONNECTED
        }
        }
    }

    private fun startWirelessNative(stream: AasdkTransportOwnership.Stream, directCurrent: () -> Boolean) {
        fun startNative(callback: AasdkSessionCallback, config: AasdkSdrConfig) {
            // Optional-host preparation can take time. Recheck the direct offer
            // after it, before JNI gets the pipe.
            check(wirelessPermitted() && directCurrent() && (transportMode != "wpp" || !explicitStop))
            check(nativeTransport.admit(stream))
            AasdkNative.nativeStartSession(stream.pipe, callback, config)
        }
        val admission = wirelessSecondaryAdmission.also { wirelessSecondaryAdmission = null }
        val selected = sdrConfig
        synchronized(secondaryStartLock) { secondaryStart = null }
        if (admission == null || selected.secondaryOffers.isEmpty()) {
            startNative(telemetryCallback(selected, stream = stream), selected)
            return
        }
        // Native create may have waited for the old session. Reserve this exact replacement
        // before sampling host readiness, so revocations cannot disappear between sampling
        // the owner and installing the managed callbacks for the new native generation.
        val start = SecondaryStart(nativeSessionGeneration.get(), selected.secondaryOffers.toList())
        synchronized(secondaryStartLock) { secondaryStart = start }
        var started = false
        try {
            val ready = admission.ready()
            val committed = synchronized(secondaryStartLock) {
                start.committed = start.selected.filter { offer ->
                    offer.channelId !in start.retired && ready.any { it === offer } && admission.isCurrent(offer)
                }
                selected.withSecondaryOffers(start.committed)
            }
            sdrConfig = committed
            val callback = telemetryCallback(committed, start, stream)
            val owner = checkNotNull(secondaryNativeOwner)
            val revokedBeforeCallback = synchronized(secondaryStartLock) {
                start.owner = owner
                start.committed.map { it.channelId }.filter { it in start.retired }
            }
            revokedBeforeCallback.forEach { retireManagedSecondary(it, owner) }
            startNative(callback, committed)
            started = true
        } finally {
            if (!started) synchronized(secondaryStartLock) { if (secondaryStart === start) secondaryStart = null }
        }
    }

    private fun secondaryHandlersStarted(start: SecondaryStart) {
        val retired = synchronized(secondaryStartLock) {
            if (secondaryStart !== start) return
            secondaryStart = null
            start.committed.map { it.channelId }.filter { it in start.retired }
        }
        if (start.generation > 0) retired.forEach { AasdkNative.nativeRetireSecondaryVideo(it, start.generation) }
    }

    /**
     * Queue a ByeBye to the phone. Returns immediately; the native side sends the
     * frame and then tears the transport down on its own worker once the phone
     * acknowledges or [timeoutMs] elapses.
     *
     * Marks the stop as explicit so the reconnect logic treats the resulting
     * disconnect as intentional rather than a dropout to be recovered from.
     */
    fun shutdownGracefully(reason: String, timeoutMs: Int) {
        explicitStop = true
        directWpp.stop()
        OalLog.i(TAG, "Graceful shutdown requested (reason=$reason, timeout=${timeoutMs}ms)")
        cancelPendingReconnect("graceful shutdown")
        AasdkNative.nativeShutdownGracefully(reason, timeoutMs)
    }

    fun stop() {
        beginEvTelemetryGeneration()
        closeAudioLifecycle()
        explicitStop = true
        directWpp.stop()
        OalLog.i(TAG, "Stopping aasdk session")
        cancelPendingReconnect("explicit stop")
        synchronized(connectionStartLock) {
            _tcpConnector?.stop()
            _tcpConnector = null
            _wppServer?.stop()
            _wppServer = null
            _usbConnectionManager?.stop()
            _usbConnectionManager = null
            nativeTransport.stop {
                OalLog.i(TAG, "Transport pipe closed — stopping native session")
                AasdkNative.nativeStopSession()
                OalLog.i(TAG, "Native session stop completed after transport close")
            }
        }
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    /**
     * Force a clean reconnect without setting [explicitStop]. Used for sleep/wake
     * recovery and for the JNI abort path. The native session is torn down (which
     * fires onSessionStopped → auto-reconnect path) and the transport connector
     * is restarted.
     */
    fun forceReconnect(reason: String) {
        if (transportMode != "usb" && !wirelessPermitted()) return
        if (!forceReconnectGate.tryStart()) {
            OalLog.i(TAG, "Force reconnect already in flight — ignoring duplicate: $reason")
            return
        }
        try {
            OalLog.w(TAG, "Force reconnect: $reason")
            // Treat the upcoming nativeStopSession() as an explicit stop so the
            // onSessionStopped handler doesn't schedule its own auto-reconnect 3s
            // later — we're doing the restart ourselves immediately. Without this
            // both reconnects race and one fails with "Native session start failed".
            explicitStop = true
            directWpp.stop()
            cancelPendingReconnect("force reconnect")
            synchronized(connectionStartLock) {
                _tcpConnector?.stop()
                _tcpConnector = null
                _wppServer?.stop()
                _wppServer = null
                _usbConnectionManager?.stop()
                _usbConnectionManager = null
                nativeTransport.stop {
                    OalLog.i(TAG, "Transport pipe closed — stopping native session")
                    AasdkNative.nativeStopSession()
                    OalLog.i(TAG, "Native session stop completed after transport close")
                }
            }
            _connectionState.value = ConnectionState.DISCONNECTED
            // Now clear the explicitStop flag so the freshly-started session can
            // auto-reconnect normally if its connection later dies.
            explicitStop = false
            // Restart transport.
            when (transportMode) {
                "usb" -> startUsb()
                "wpp" -> startWpp(recovery = true)
                else -> {
                    // Same reason as the retry path: without the known address this
                    // falls through to the gateway heuristic and dials the house
                    // router.
                    val known = com.openautolink.app.transport.bluetooth
                        .AaWirelessBtControl.withIdentityValidatedCompanion { address, _ ->
                            startTcp(manualIp = address)
                        }
                    if (known == null) startTcp(manualIp = null)
                }
            }
        } finally {
            explicitStop = false
            // Keep the gate through the native teardown/start overlap, then allow
            // a genuinely later recovery request. This also prevents a surface,
            // wake and stall trigger from stacking synchronous native restarts.
            scope.launch {
                delay(FORCE_RECONNECT_GUARD_MS)
                forceReconnectGate.finish()
            }
        }
    }

    // -- Input forwarding (app → phone via native aasdk) --

    internal fun sendSelectedTouch(message: ControlMessage.Touch, geometry: SelectedTouchGeometry) {
        // Do not hold the callback monitor across JNI. Native validates the exact
        // generation under its publication lock, then selection again on its IO queue.
        if (selectedTouchGeometry !== geometry) return
        val pointers = message.pointers?.takeIf { it.isNotEmpty() }
        val ids = pointers?.map { it.id }?.toIntArray() ?: intArrayOf(message.pointerId ?: 0)
        val xs = pointers?.map { it.x }?.toFloatArray() ?: floatArrayOf(message.x ?: return)
        val ys = pointers?.map { it.y }?.toFloatArray() ?: floatArrayOf(message.y ?: return)
        AasdkNative.nativeSendSelectedTouch(message.action, message.actionIndex ?: 0,
            ids, xs, ys, geometry.nativeGeneration, geometry.nativeSelection)
    }

    fun sendTouchEvent(action: Int, pointerId: Int, x: Float, y: Float, pointerCount: Int) {
        AasdkNative.nativeSendTouchEvent(action, pointerId, x, y, pointerCount)
    }

    fun sendMultiTouchEvent(action: Int, actionIndex: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) {
        AasdkNative.nativeSendMultiTouchEvent(action, actionIndex, ids, xs, ys)
    }

    fun sendKeyEvent(keyCode: Int, isDown: Boolean) {
        AasdkNative.nativeSendKeyEvent(keyCode, isDown)
    }

    fun sendKeyPress(keyCode: Int, expectedNativeGeneration: Long): Boolean =
        AasdkNative.nativeSendKeyPress(keyCode, expectedNativeGeneration)

    fun sendGpsLocation(lat: Double, lon: Double, alt: Double,
                        speed: Float, bearing: Float, timestampMs: Long) {
        AasdkNative.nativeSendGpsLocation(lat, lon, alt, speed, bearing, timestampMs)
    }

    fun sendVehicleSensor(sensorType: Int, data: ByteArray) {
        AasdkNative.nativeSendVehicleSensor(sensorType, data)
    }

    fun sendSpeed(speedMmPerS: Int) = AasdkNative.nativeSendSpeed(speedMmPerS)
    fun sendGear(gear: Int) = AasdkNative.nativeSendGear(gear)
    fun sendParkingBrake(engaged: Boolean) = AasdkNative.nativeSendParkingBrake(engaged)
    fun sendNightMode(night: Boolean) = AasdkNative.nativeSendNightMode(night)
    fun sendDrivingStatus(moving: Boolean) = AasdkNative.nativeSendDrivingStatus(moving)
    fun sendFuel(levelPct: Int, rangeM: Int, lowFuel: Boolean) = AasdkNative.nativeSendFuel(levelPct, rangeM, lowFuel)
    /**
     * Send VEM sensor batch. Override args with `< 0` (or `Float.NaN`) mean
     * "derive on the C++ side from the legacy formula / hardcoded value".
     */
    fun sendEnergyModel(
        batteryLevelWh: Int, batteryCapacityWh: Int, rangeM: Int, chargeRateW: Int,
        drivingWhPerKm: Float = -1f, auxWhPerKm: Float = -1f, aeroCoef: Float = -1f,
        reservePct: Float = -1f, maxChargeW: Int = -1, maxDischargeW: Int = -1,
    ) = AasdkNative.nativeSendEnergyModel(
        batteryLevelWh, batteryCapacityWh, rangeM, chargeRateW,
        drivingWhPerKm, auxWhPerKm, aeroCoef, reservePct, maxChargeW, maxDischargeW,
    )
    fun sendAccelerometer(xE3: Int, yE3: Int, zE3: Int) = AasdkNative.nativeSendAccelerometer(xE3, yE3, zE3)
    fun sendGyroscope(rxE3: Int, ryE3: Int, rzE3: Int) = AasdkNative.nativeSendGyroscope(rxE3, ryE3, rzE3)
    fun sendCompass(bearingE6: Int, pitchE6: Int, rollE6: Int) = AasdkNative.nativeSendCompass(bearingE6, pitchE6, rollE6)
    fun sendRpm(rpmE3: Int) = AasdkNative.nativeSendRpm(rpmE3)

    fun sendMicAudio(data: ByteArray) {
        AasdkNative.nativeSendMicAudio(data)
    }

    fun requestKeyframe() {
        AasdkNative.nativeRequestKeyframe()
    }

    /**
     * Mirrors AAOS stream mute state into AA so phone apps can react
     * (e.g., pause/resume on mute/unmute).
     */
    fun setHeadUnitMuted(muted: Boolean): Boolean {
        synchronized(headUnitMuteLock) {
            desiredHeadUnitMuted = muted
            val generation = nativeSessionGeneration.get()
            return generation != 0L && AasdkNative.nativeSetHeadUnitMuted(muted, generation)
        }
    }

    fun primeHeadUnitMuted(muted: Boolean): Boolean {
        synchronized(headUnitMuteLock) {
            desiredHeadUnitMuted = muted
            val generation = nativeSessionGeneration.get()
            return generation != 0L && AasdkNative.nativePrimeHeadUnitMuted(muted, generation)
        }
    }

    private fun primeDesiredHeadUnitMuteOnNativeSession() {
        synchronized(headUnitMuteLock) {
            desiredHeadUnitMuted?.let {
                AasdkNative.nativePrimeHeadUnitMuted(it, nativeSessionGeneration.get())
            }
        }
    }

    /**
     * Invoked when the phone subscribes to a sensor type, so the owner
     * (SessionManager) can push current vehicle state immediately instead of
     * waiting for a VHAL change event that a parked car never produces.
     * See issue #61.
     */
    @Volatile var onSensorSubscribedListener: ((Int) -> Unit)? = null

    // -- AasdkSessionCallback (called from native thread → dispatch to flows) --

    override fun onSessionStarted() {
        OalLog.i(TAG, "AA session started (native)")
        // The outcome line. Everything before this is intent; this says the
        // session actually came up, which is what a log reader needs to see.
        OalLog.i(TAG, "CONNECT SUMMARY: result=session started — " +
                "video should follow within a few seconds")
        com.openautolink.app.wake.PreWakeMonitor.reportSessionReady("native-session-started")
        // Cancel any pending auto-reconnect timer: this session is now healthy,
        // so a leftover retry from an earlier teardown must NOT fire and restart
        // the transport underneath us (the deep-sleep reconnect-storm root cause).
        cancelPendingReconnect("session started")
        consecutiveReconnectFailures = 0
        _reconnectAttempt.value = 0
        lastFailureWasProtocolError = false
        // (A) Reset frame-flow counters so each session's video trace is clean.
        vfWindowStartMs = 0L
        vfFrameCount = 0
        vfKeyframeCount = 0
        vfByteCount = 0L
        vfLastFrameMs = 0L
        scope.launch {
            _connectionState.value = ConnectionState.CONNECTED
            _controlMessages.emit(ControlMessage.PhoneConnected(phoneName = "", phoneType = "wireless"))
        }
    }

    override fun onSessionStopped(reason: String) {
        OalLog.i(TAG, "AA session stopped: $reason")
        _vehicleEnergyForecast.value = null

        // Phone-initiated user exit (Exit button in AA app launcher) — treat
        // as an explicit stop so the auto-reconnect path below is skipped.
        // MainActivity will background the app in response to the
        // PhoneDisconnected(reason) message; user re-launches our icon to come
        // back, which starts a fresh session.
        if (reason == "byebye_user_selection") {
            explicitStop = true
        }

        // Auto-reconnect if this wasn't an explicit stop (e.g., car sleep/wake,
        // phone disconnect). Restart the transport connector after a delay so it
        // retries connecting once WiFi comes back.
        //
        // Single-flight: cancel any already-pending retry before arming a new
        // one, and track this coroutine in [reconnectJob] so a later
        // onSessionStarted() can cancel it. Without this, several rapid
        // teardowns during a deep-sleep wake each armed an independent timer;
        // leftover timers then restarted the transport on top of a healthy
        // session → reconnect storm (0.1.363 log 2026-07-19).
        if (!explicitStop) {
            consecutiveReconnectFailures++
            _reconnectAttempt.value = consecutiveReconnectFailures

            // Exponential backoff: 3s base, longer if protocol error (phone
            // needs time to tear down old SSL session). Cap at 30s.
            val baseDelayMs = if (lastFailureWasProtocolError) 5000L else 3000L
            val backoffMs = (baseDelayMs * (1L shl (consecutiveReconnectFailures - 1).coerceAtMost(3)))
                .coerceAtMost(30_000L)
            OalLog.i(TAG, "Session died unexpectedly — retry #$consecutiveReconnectFailures in ${backoffMs}ms" +
                if (lastFailureWasProtocolError) " (protocol error, extended backoff)" else "")
            lastFailureWasProtocolError = false

            // Recovery owns SDP refresh at the transport-restart boundary below.
            // Doing it here as well produced two refreshes for one failure and let
            // the second handshake replace the session created by the first.

            cancelPendingReconnect("superseded by newer teardown")
            val job = scope.launch {
                _connectionState.value = ConnectionState.DISCONNECTED
                _controlMessages.emit(ControlMessage.PhoneDisconnected(reason = reason))

                kotlinx.coroutines.delay(backoffMs)
                // Guard: if a session already reconnected while we waited (the
                // CONNECTED guard) or an explicit stop landed, do NOT restart —
                // restarting would tear down a working session.
                if (explicitStop) {
                    OalLog.i(TAG, "Pending reconnect aborted (explicit stop)")
                } else if (_connectionState.value == ConnectionState.CONNECTED) {
                    OalLog.i(TAG, "Pending reconnect skipped (already CONNECTED)")
                } else {
                    OalLog.i(TAG, "Restarting transport connector")
                    when (transportMode) {
                        "usb" -> startUsb()
                        "wpp" -> startWpp(recovery = true)
                        else -> {
                            // Keep the companion's address on a retry.
                            //
                            // Without it startTcp() falls through to the gateway
                            // heuristic, which on a head unit sitting on home
                            // WiFi means repeatedly dialling the house router:
                            //     Connecting to 192.168.0.1:5277 (gateway)  x10
                            // The companion is never at the gateway in WPP mode.
                            val known = com.openautolink.app.transport.bluetooth
                                .AaWirelessBtControl.withIdentityValidatedCompanion { address, _ ->
                                    startTcp(manualIp = address)
                                }
                            if (known == null) startTcp(manualIp = null)
                        }
                    }
                }
            }
            synchronized(reconnectLock) { reconnectJob = job }
        } else {
            scope.launch {
                _connectionState.value = ConnectionState.DISCONNECTED
                _controlMessages.emit(ControlMessage.PhoneDisconnected(reason = reason))
            }
        }
    }

    override fun onProtocolPong() {
        lastProtocolPongAtMs = SystemClock.elapsedRealtime()
    }

    override fun onVideoFrame(data: ByteArray, timestampUs: Long, width: Int, height: Int, flags: Int) {
        if (flags and (VideoFrame.FLAG_CODEC_CONFIG or VideoFrame.FLAG_END_OF_STREAM) == 0) {
            lastPrimaryPictureAtMs = SystemClock.elapsedRealtime()
        }
        recordVideoFrameFlow(data.size, flags)
        val frame = VideoFrame(
            width = width,
            height = height,
            ptsMs = timestampUs / 1000,
            flags = flags,
            data = data
        )
        _videoFrames.tryEmit(frame)
    }

    /**
     * (A) Frame-flow diagnostic. Accumulates inbound frames and emits a
     * DiagnosticLog summary at most every [vfLogIntervalMs]. The gap-since-last
     * frame is the key signal: during a black-video gap this shows whether the
     * phone's encoder is still sending bytes (P-frames, no IDR) or is silent.
     * Called on the native io thread; cheap and lock-free (single producer).
     */
    private fun recordVideoFrameFlow(size: Int, flags: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        val isKeyframe = (flags and 0x0001) != 0
        val gap = if (vfLastFrameMs == 0L) 0L else now - vfLastFrameMs
        vfLastFrameMs = now
        if (vfWindowStartMs == 0L) vfWindowStartMs = now
        vfFrameCount++
        if (isKeyframe) vfKeyframeCount++
        vfByteCount += size
        val elapsed = now - vfWindowStartMs
        // Flush a summary every interval, or immediately after a >1s starvation
        // gap between frames (so a stall is captured even at low frame rates).
        if (elapsed >= vfLogIntervalMs || gap > 1000L) {
            val kbps = if (elapsed > 0) (vfByteCount * 8 / elapsed) else 0
            com.openautolink.app.diagnostics.DiagnosticLog.i(
                "vflow",
                "frames=$vfFrameCount idr=$vfKeyframeCount bytes=$vfByteCount " +
                    "~${kbps}kbps window=${elapsed}ms maxGap=${gap}ms"
            )
            vfWindowStartMs = now
            vfFrameCount = 0
            vfKeyframeCount = 0
            vfByteCount = 0L
        }
    }

    override fun onVideoGeometrySelected(width: Int, height: Int) {
        onVideoGeometrySelected(width, height, 0L)
    }

    override fun onVideoGeometrySelected(width: Int, height: Int, selection: Long) {
        synchronized(evReceiptLock) {
            selectedVideoGeometry = if (width > 0 && height > 0)
                SelectedTouchGeometry(width, height, nativeSessionGeneration.get(), selection) else null
        }
        OalLog.i(TAG, "Selected video touch geometry: ${width}x${height}")
    }

    override fun onVideoCodecConfigured(codecType: Int) {
        OalLog.i(TAG, "Phone negotiated codec type: $codecType")
        _negotiatedCodecType.value = codecType
    }

    override fun onAudioFrame(data: ByteArray, purpose: Int, sampleRate: Int, channels: Int) {
        val audioPurpose = audioPurposeFromWire(purpose)
        val frame = AudioFrame(
            direction = AudioFrame.DIRECTION_PLAYBACK,
            data = data,
            purpose = audioPurpose,
            sampleRate = sampleRate,
            channels = channels
        )
        _audioFrames.tryEmit(frame)
    }

    override fun onAudioStart(purpose: Int, sampleRate: Int, channels: Int) {
        queueAudioLifecycle(
            ControlMessage.AudioStart(
                purpose = audioPurposeFromWire(purpose),
                sampleRate = sampleRate,
                channels = channels,
            ),
        )
    }

    override fun onAudioStop(purpose: Int) {
        queueAudioLifecycle(ControlMessage.AudioStop(audioPurposeFromWire(purpose)))
    }

    private fun queueAudioLifecycle(message: ControlMessage) {
        val purpose = when (message) {
            is ControlMessage.AudioStart -> message.purpose
            is ControlMessage.AudioStop -> message.purpose
            else -> return
        }
        val accepted = synchronized(audioLifecycleLock) {
            if (audioLifecycleClosed.get()) {
                false
            } else {
                pendingAudioLifecycle.offer(message)
                if (audioLifecycleSignals.trySend(Unit).isFailure) {
                    pendingAudioLifecycle.remove(message)
                    false
                } else {
                    true
                }
            }
        }
        if (!accepted) {
            com.openautolink.app.diagnostics.DiagnosticLog.e(
                "audio",
                "Audio lifecycle control rejected: ${message::class.simpleName} purpose=$purpose",
            )
        }
    }

    private fun closeAudioLifecycle() {
        synchronized(audioLifecycleLock) {
            if (!audioLifecycleClosed.compareAndSet(false, true)) return
            pendingAudioLifecycle.clear()
            audioLifecycleSignals.close()
        }
        audioLifecycleJob.cancel()
        com.openautolink.app.diagnostics.DiagnosticLog.i(
            "audio",
            "Audio lifecycle delivery retired: pending=0 consumerCancelled=true",
        )
    }

    private fun audioPurposeFromWire(purpose: Int): AudioPurpose =
        when (purpose) {
            0 -> AudioPurpose.MEDIA
            1 -> AudioPurpose.NAVIGATION
            2 -> AudioPurpose.ALERT
            3 -> AudioPurpose.ASSISTANT
            4 -> AudioPurpose.PHONE_CALL
            else -> AudioPurpose.MEDIA
        }

    override fun onMicRequest(open: Boolean) {
        scope.launch {
            if (open) _controlMessages.emit(ControlMessage.MicStart(sampleRate = 16000))
            else _controlMessages.emit(ControlMessage.MicStop)
        }
    }

    override fun onNavigationStatus(status: Int) {
        val meaning = NavigationStatusSemantics.fromWire(status)
        val recorder = com.openautolink.app.diagnostics.EvTelemetryRecorder.instance
        recorder.event(evTelemetryToken, "navigation_status", mapOf(
            "status" to status,
            "statusName" to meaning.name,
        ))
        when (meaning.routeAction) {
            NavigationRouteAction.ACTIVATE -> recorder.navigationLifecycle(evTelemetryToken, active = true)
            NavigationRouteAction.REROUTE -> recorder.navigation(evTelemetryToken, null, reroute = true)
            NavigationRouteAction.CLEAR -> {
                recorder.navigationLifecycle(evTelemetryToken, active = false)
                recorder.navigation(evTelemetryToken, null)
            }
        }
        scope.launch {
            com.openautolink.app.diagnostics.DiagnosticLog.i("nav", "Status: $status (${meaning.name})")
            if (meaning.routeAction == NavigationRouteAction.CLEAR) {
                _vehicleEnergyForecast.value = null
                _controlMessages.emit(ControlMessage.NavStateClear)
            }
        }
    }

    override fun onNavigationTurn(maneuver: String, road: String, iconPng: ByteArray?) {
        scope.launch {
            val iconBase64 = iconPng?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
            com.openautolink.app.diagnostics.DiagnosticLog.d("nav", "Turn: $maneuver road=$road icon=${iconPng?.size ?: 0}B")
            _controlMessages.emit(ControlMessage.NavState(
                maneuver = maneuver,
                distanceMeters = null,
                road = road,
                etaSeconds = null,
                navImageBase64 = iconBase64
            ))
        }
    }

    override fun onNavigationDistance(distanceMeters: Int, etaSeconds: Int,
                                      displayDistance: String?, displayUnit: String?) {
        scope.launch {
            com.openautolink.app.diagnostics.DiagnosticLog.d("nav", "Distance: ${distanceMeters}m eta=${etaSeconds}s display=$displayDistance $displayUnit")
            _controlMessages.emit(ControlMessage.NavState(
                maneuver = null,
                distanceMeters = distanceMeters,
                road = null,
                etaSeconds = etaSeconds,
                displayDistance = displayDistance,
                displayDistanceUnit = displayUnit
            ))
        }
    }

    override fun onNavigationFullState(
        maneuver: String?, road: String?, iconPng: ByteArray?,
        distanceMeters: Int, etaSeconds: Int,
        displayDistance: String?, displayUnit: String?,
        lanes: String?, cue: String?, roundaboutExitNumber: Int,
        currentRoad: String?, destination: String?, etaFormatted: String?,
        timeToArrivalSeconds: Long, destDistanceMeters: Int,
        destDistDisplay: String?, destDistUnit: String?
    ) {
        // Capture before any coroutine/collector queue: consent and route belong to receipt.
        com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.navigation(evTelemetryToken,
            ControlMessage.NavState(maneuver, distanceMeters, road, etaSeconds,
                destination = destination, destDistanceMeters = destDistanceMeters.takeIf { it > 0 },
                timeToArrivalSeconds = timeToArrivalSeconds.takeIf { it > 0 }))
        scope.launch {
            val iconBase64 = iconPng?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
            val parsedLanes = parseLanesString(lanes)
            com.openautolink.app.diagnostics.DiagnosticLog.d("nav", "FullState: $maneuver road=$road cue=$cue lanes=${parsedLanes?.size ?: 0} dest=$destination dist=${distanceMeters}m")
            _controlMessages.emit(ControlMessage.NavState(
                maneuver = maneuver,
                distanceMeters = if (distanceMeters > 0) distanceMeters else null,
                road = road,
                etaSeconds = if (etaSeconds > 0) etaSeconds else null,
                navImageBase64 = iconBase64,
                lanes = parsedLanes,
                cue = cue,
                roundaboutExitNumber = if (roundaboutExitNumber >= 0) roundaboutExitNumber else null,
                displayDistance = displayDistance,
                displayDistanceUnit = displayUnit,
                currentRoad = currentRoad,
                destination = destination,
                etaFormatted = etaFormatted,
                timeToArrivalSeconds = if (timeToArrivalSeconds > 0) timeToArrivalSeconds else null,
                destDistanceMeters = if (destDistanceMeters > 0) destDistanceMeters else null,
                destDistanceDisplay = destDistDisplay,
                destDistanceUnit = destDistUnit
            ))
        }
    }

    override fun onVehicleEnergyForecast(
        nextStopDistanceMeters: Int,
        nextStopArrivalEnergyWh: Int,
        nextStopTimeSeconds: Int,
        distanceToEmptyMeters: Int,
        distanceToEmptyEnergyWh: Int,
        distanceToEmptyTimeSeconds: Int,
        forecastQuality: Int,
        minimumDepartureEnergyWh: Int,
        maximumRatedPowerWatts: Int,
        estimatedChargingTimeSeconds: Int,
    ) {
        val receivedForecast = VehicleEnergyForecast(
            energyAtNextStop = if (nextStopArrivalEnergyWh >= 0) {
                EnergyAtDistance(
                    nextStopDistanceMeters,
                    nextStopArrivalEnergyWh,
                    nextStopTimeSeconds,
                )
            } else null,
            distanceToEmpty = if (distanceToEmptyMeters >= 0) {
                EnergyAtDistance(
                    distanceToEmptyMeters,
                    distanceToEmptyEnergyWh,
                    distanceToEmptyTimeSeconds,
                )
            } else null,
            forecastQuality = forecastQuality,
            nextChargingStop = if (maximumRatedPowerWatts >= 0 || minimumDepartureEnergyWh >= 0) {
                ChargingStationDetails(
                    minimumDepartureEnergyWh,
                    maximumRatedPowerWatts,
                    estimatedChargingTimeSeconds,
                )
            } else null,
            receivedAtElapsedMs = SystemClock.elapsedRealtime(),
        )
        com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.forecast(evTelemetryToken, receivedForecast)
        com.openautolink.app.diagnostics.EvContributionService.onForecast(receivedForecast)
        _vehicleEnergyForecast.value = receivedForecast
        com.openautolink.app.diagnostics.DiagnosticLog.i(
            "vem",
            "Maps forecast received: arrival=${nextStopArrivalEnergyWh}Wh " +
                "distance=${nextStopDistanceMeters}m quality=$forecastQuality " +
                "charge=${maximumRatedPowerWatts}W",
        )
    }

    /**
     * Parse serialized lane string from C++ JNI.
     * Format: "shape:highlighted,shape:highlighted|shape:highlighted,..."
     * Pipes separate lanes, commas separate directions within a lane.
     */
    private fun parseLanesString(lanes: String?): List<ControlMessage.NavLane>? {
        if (lanes.isNullOrEmpty()) return null
        return lanes.split('|').map { laneStr ->
            val directions = laneStr.split(',').map { dirStr ->
                val parts = dirStr.split(':')
                ControlMessage.NavLaneDirection(
                    shape = parts.getOrElse(0) { "unknown" },
                    highlighted = parts.getOrElse(1) { "0" } == "1"
                )
            }
            ControlMessage.NavLane(directions)
        }
    }

    override fun onMediaMetadata(title: String, artist: String, album: String, albumArt: ByteArray?) {
        scope.launch {
            val artBase64 = albumArt?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
            com.openautolink.app.diagnostics.DiagnosticLog.i("media", "Metadata: title=$title artist=$artist art=${albumArt?.size ?: 0}B")
            _controlMessages.emit(ControlMessage.MediaMetadata(
                title = title, artist = artist, album = album,
                albumArtBase64 = artBase64, playing = null, positionMs = null, durationMs = null
            ))
        }
    }

    override fun onMediaPlayback(state: Int, positionMs: Long) {
        scope.launch {
            // AA proto: STOPPED=1, PLAYING=2, PAUSED=3
            val playing = state == 2
            com.openautolink.app.diagnostics.DiagnosticLog.d("media", "Playback: state=$state ${if (playing) "PLAYING" else if (state == 3) "PAUSED" else "STOPPED"} pos=${positionMs}ms")
            _controlMessages.emit(ControlMessage.MediaPlaybackState(
                playing = playing, positionMs = positionMs
            ))
        }
    }

    override fun onPhoneStatus(signalStrength: Int, callState: Int) {
        scope.launch {
            _controlMessages.emit(ControlMessage.PhoneStatus(signalStrength = signalStrength, calls = emptyList()))
        }
    }

    override fun onPhoneBattery(level: Int, charging: Boolean) {
        scope.launch {
            _controlMessages.emit(ControlMessage.PhoneBattery(level = level, timeRemainingSeconds = 0, critical = level < 10))
        }
    }

    override fun onVoiceSession(active: Boolean) {
        scope.launch {
            _controlMessages.emit(ControlMessage.VoiceSession(started = active))
        }
    }

    override fun onAudioFocusRequest(focusType: Int) {
        // Audio focus is handled by the native layer — always grants
    }

    /** Coalesce native onError log spam: at most one log per second per
     *  message text, deduplicated across instance churn (the state lives in
     *  the companion object, see [Companion.onErrorLock]). */
    override fun onError(message: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        var shouldEmit = false
        synchronized(onErrorLock) {
            if (message == lastOnErrorMsg && (now - lastOnErrorLogMs) < 1000) {
                onErrorSuppressedCount++
                return
            }
            val suppressed = onErrorSuppressedCount
            lastOnErrorMsg = message
            lastOnErrorLogMs = now
            onErrorSuppressedCount = 0
            if (suppressed > 0) OalLog.e(TAG, "Native error (×${suppressed + 1}): $message")
            else OalLog.e(TAG, "Native error: $message")
            shouldEmit = true
        }
        // Flag protocol/handshake errors so reconnect uses extended backoff.
        // AASDK Error 30 = SSL handshake rejected (phone still holds old session).
        //
        // But not when WE caused it. Replacing a live session in
        // handleConnection() tears down the old transport, and the native layer
        // reports that as Error 30 milliseconds later — indistinguishable from a
        // genuine rejection. Treating our own teardown as a protocol failure
        // escalated the backoff to 5s, 10s, 20s, 30s during the 08:21-08:24 loop,
        // punishing a session that had nothing wrong with it.
        if ("AASDK Error: 30" in message && !selfInflictedTeardown) {
            lastFailureWasProtocolError = true
        }
        // Only emit at most once per second (matches the log coalescing). Auto-reconnect
        // is wired to onSessionStopped, not onError, so suppressing extra emits doesn't
        // hurt recovery — it just keeps the UI from flickering "Error" 100 times.
        if (shouldEmit) {
            scope.launch {
                _controlMessages.emit(ControlMessage.Error(code = -1, message = message))
            }
        }
    }

    override fun onNativeLog(level: Int, tag: String, message: String) {
        if (tag == "vem") com.openautolink.app.diagnostics.EvTelemetryRecorder.instance.nativeModel(evTelemetryToken, tag, message)
        if (tag == "secondary-video" && message.startsWith("OPTIONAL_AA_V1 ")) {
            val owner = secondaryDiagnosticOwner
            val line = "session=${owner?.first ?: -1} attempt=${owner?.second ?: -1} $message"
            if (level >= 2) com.openautolink.app.diagnostics.DiagnosticLog.w(tag, line)
            else com.openautolink.app.diagnostics.DiagnosticLog.i(tag, line)
            return
        }
        when (level) {
            0 -> com.openautolink.app.diagnostics.DiagnosticLog.d(tag, message)
            2 -> com.openautolink.app.diagnostics.DiagnosticLog.w(tag, message)
            3 -> com.openautolink.app.diagnostics.DiagnosticLog.e(tag, message)
            else -> com.openautolink.app.diagnostics.DiagnosticLog.i(tag, message)
        }
    }

    @Volatile private var secondaryDiagnosticOwner: Pair<Long, Long>? = null
    internal fun bindSecondaryDiagnosticOwner(projectionEpoch: Long, attempt: Long) {
        secondaryDiagnosticOwner = projectionEpoch to attempt
    }
    override fun onSensorSubscribed(sensorType: Int) {
        com.openautolink.app.diagnostics.DiagnosticLog.i(
            "vhal", "phone subscribed sensor type=$sensorType — pushing current state"
        )
        try {
            onSensorSubscribedListener?.invoke(sensorType)
        } catch (t: Throwable) {
            OalLog.w(TAG, "onSensorSubscribed($sensorType): ${t.message}")
        }
    }
}
