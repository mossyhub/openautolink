package com.openautolink.app.carplay

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.location.LocationManager
import android.os.SystemClock
import com.openautolink.app.input.GnssForwarderImpl
import android.view.Surface
import android.util.Log
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.carplaylab.EndpointOffer
import com.openautolink.carplaylab.SavedWifiPassword

import com.openautolink.carplaylab.media.CarPlayDisplayPreferences
import com.openautolink.carplaylab.media.ProjectionReceiver
import com.openautolink.carplaylab.network.ReceiverPortBindException
import com.openautolink.carplaylab.pairing.PhoneActivation
import com.openautolink.carplaylab.network.CarPlayInterface
import com.openautolink.carplaylab.network.CarPlayNetworkConfig
import com.openautolink.carplaylab.network.CarPlayNetworkPolicy
import com.openautolink.carplaylab.network.CarPlaySocketBinding
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.iap2.message.Iap2ControlMessages
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.mfi.Iap2MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.transport.BluetoothRfcommDuplexStream
import com.shilapi.xcertplay.transport.Iap2IdentificationClient
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2WirelessIdentification
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** No secrets in preferences, bundles, logs, toString, or shipped assets. This snapshot is next-start only. */
class CarPlayRuntimeConfig(
    val phoneAddress: String,
    val peerAddress: String,
    val interfaceName: String,
    val sharedWifiOverride: Boolean,
    val ssid: String,
    val receiverAddress: String,
    val apFrequencyMhz: Int,
    val display: CarPlayDisplayPreferences,
    val networkFamily: String = "auto",
    val apSecurity: String = "wpa2",
    val localAddress: String = "",
    val restrictionPolicy: CarPlayRestrictionPolicy = CarPlayRestrictionPolicy.from(com.openautolink.app.data.CarPlaySettings()),
    val useCarBluetoothAudio: Boolean = false,
    val phoneCandidates: List<String> = listOf(phoneAddress),
)

/** Actual OAL Surface adapter for the copied receiver. There is no Activity/Intent bootstrap.
 * Exact bonded candidates are tried one at a time; a completed iAP2/MFi bootstrap and runtime readiness
 * establish phone eligibility. Friendly names, bond order and an RFCOMM socket response do not.
 * Uses only the configured interface; ordinary-app vehicle ingress remains unverified.
 */
class OalCarPlayRuntime internal constructor(
    private val context: Context,
    private val config: CarPlayRuntimeConfig,
    private val surface: Surface,
    private val onStatus: (String) -> Unit,
    private val onDisplayQualified: (CarPlayDisplayPreferences) -> Unit = {},
    private val attemptContext: CarPlayAttemptContext? = null,
    private val displayOfferStore: CarPlayDisplayOfferStore = CarPlayDisplayOfferStore.PROCESS,
    private val clusterOutput: OalCarPlayClusterOutput? = null,
    private val clusterSelection: com.openautolink.app.cluster.ClusterOutputSelection? = null,
    private val wirelessStartAdmission: () -> Boolean = { true },
    private val preparedStartupLink: CarPlayStartupLink? = null,
    private val wirelessPeerStartAdmission: (String) -> Boolean = { true },
) : CarPlayRuntime {
    private val displayOfferLease = displayOfferStore.begin()
    private val canceled = AtomicBoolean()
    private val resourcesLock = Any()
    private val closeLock = Any()
    private val resources = mutableListOf<AutoCloseable>()
    @Volatile private var receiver: ProjectionReceiver? = null
    // Callbacks cannot wait behind the resource factory/retirement lock.
    private class PresentationReceipt(val surface: Surface?)
    private val initialPresentation = PresentationReceipt(surface)
    private val requestedPresentation = java.util.concurrent.atomic.AtomicReference(initialPresentation)
    // Applied target and receiver publication are owned together under resourcesLock.
    @Volatile private var presentation: PresentationReceipt? = initialPresentation
    private val presentationQueued = AtomicBoolean()
    private val presentationWorker = Executors.newSingleThreadExecutor {
        Thread(it, "oal-carplay-presentation").apply { isDaemon = true }
    }
    override fun attachSurface(surface: Surface) {
        while (!canceled.get()) {
            val old = requestedPresentation.get()
            if (old.surface === surface) return
            if (requestedPresentation.compareAndSet(old, PresentationReceipt(surface))) { schedulePresentation(); return }
        }
    }
    override fun detachSurface(surface: Surface) {
        while (!canceled.get()) {
            val old = requestedPresentation.get()
            if (old.surface !== surface) return
            if (requestedPresentation.compareAndSet(old, PresentationReceipt(null))) { schedulePresentation(); return }
        }
    }
    private fun schedulePresentation() {
        if (canceled.get() || receiver == null || !presentationQueued.compareAndSet(false, true)) return
        try {
            presentationWorker.execute {
                var observed = requestedPresentation.get()
                try {
                    synchronized(resourcesLock) { observed = requestedPresentation.get(); reconcilePresentation() }
                } finally {
                    presentationQueued.set(false)
                    if (requestedPresentation.get() !== observed) schedulePresentation()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { presentationQueued.set(false) }
    }
    private val deadlines = Executors.newSingleThreadScheduledExecutor { Thread(it, "oal-carplay-deadline").apply { isDaemon = true } }

    private val wirelessPolicy by lazy { com.openautolink.app.data.AppPreferences.getInstance(context).projectionConnectionPolicy }
    private val wirelessTicket by lazy { wirelessPolicy.wirelessTicket() }
    private fun active() {
        // Continued admitted runtime belongs to the call-qualified lifecycle owner.
        check(!canceled.get()) { "CarPlay attempt revoked" }
    }
    private fun wirelessStartsAllowed(): Boolean =
        !canceled.get() && wirelessStartAdmission() && wirelessPolicy.admits(wirelessTicket)
    private fun admitWireless() {
        active()
        check(wirelessStartsAllowed()) { "CarPlay wireless admission revoked" }
    }
    private fun peerStartsAllowed(address: String): Boolean =
        wirelessStartsAllowed() && wirelessPeerStartAdmission(address) && wirelessStartsAllowed()

    private fun admitPeer(address: String) {
        admitWireless()
        check(wirelessPeerStartAdmission(address)) { "CarPlay wireless peer admission revoked" }
        // Exact-peer qualification may read Android's bond state before returning.
        admitWireless()
    }
    private fun <T : AutoCloseable> own(create: () -> T): T = synchronized(resourcesLock) {
        // Creation belongs to the installation boundary: close's canceled snapshot must not
        // race an already-created owner that has not yet reached this list.
        check(!canceled.get()) { "CarPlay attempt revoked" }
        val resource = create()
        resources.add(resource)
        // cancel() is nonblocking and may have revoked the attempt during construction.
        // Keep that exact resource for close/retry rather than losing it on this exception.
        check(!canceled.get()) { "CarPlay attempt revoked" }
        resource
    }
    private fun requestHostUi(isCurrent: () -> Boolean) {
        val exactReceiver = receiver ?: return
        CarPlayHostUi.request {
            val published = receiver
            !canceled.get() && published === exactReceiver && published.runtimeReady && isCurrent()
        }
    }

    /** Real constructor boundary: frozen config and encoded-only listener are installed together. */
    internal fun createClusterReceiver(factory: (com.openautolink.carplaylab.media.CarPlayClusterVideoConfiguration?,
        com.openautolink.carplaylab.media.CarPlayClusterVideoListener?) -> ProjectionReceiver): ProjectionReceiver =
        ownReceiver { factory(clusterOutput?.configuration, clusterOutput?.takeIf { it.configuration != null }) }

    private fun ownReceiver(create: () -> ProjectionReceiver): ProjectionReceiver = synchronized(resourcesLock) {
        val projection = own(create)
        active()
        projection.setHostUiHandler(::requestHostUi)
        projection.clusterVideoPilotStatus?.let(::receiverStatus)
        receiver = projection
        presentation = initialPresentation // Constructor starts with the qualified bootstrap target.
        reconcilePresentation()
        // Observe the actual qualified offer once, never a request or a second probe.
        val qualified = projection.displayConfiguration
        if (displayOfferStore.publish(displayOfferLease, qualified)) {
            runCatching { onDisplayQualified(qualified) }
            val legacy = com.openautolink.carplaylab.media.CarPlayDisplayPolicy.scaleDiagnostic(qualified)
            runCatching { com.openautolink.app.diagnostics.DiagnosticLog.i("carplay-scale", legacy) }
            runCatching { Log.i("OalCarPlayScale", legacy) }
            audioDiagnostics.record(com.openautolink.carplaylab.media.CarPlayDisplayPolicy.scaleDiagnosticV2(qualified))
        }
        projection
    }
    private fun reconcilePresentation() {
        if (canceled.get()) return
        val projection = receiver ?: return
        val target = requestedPresentation.get()
        if (target === presentation) return
        val targetSurface = target.surface
        if (targetSurface != null) {
            // SurfaceHolder may recreate the SAME Java Surface. Preserve a coalesced
            // destroy/attach receipt by forcing the receiver's generation to advance.
            if (targetSurface === presentation?.surface) projection.detachSurface(targetSurface)
            projection.attachSurface(targetSurface)
        } else presentation?.surface?.let(projection::detachSurface)
        presentation = target
    }
    // Process-local runtime-session sequence, never pairing identity, phone address or persistence data.
    private val audioDiagnostics = CarPlayAudioDiagnosticReporter(
        diagnosticSessions.incrementAndGet(), System::nanoTime,
    ) { line ->
        // Receiver diagnostics arrive on its bounded status worker; failures cannot affect media/control.
        runCatching { DiagnosticLog.i("carplay-audio", line) }
        runCatching { Log.i("OalCarPlayAudio", line) }
    }
    private fun status(message: String) {
        if (canceled.get()) return
        audioDiagnostics.record(message)
        onStatus(message)
    }
    /** Only called with finite port-policy receipts; never log a platform exception message. */
    private fun hotspotPortStatus(message: String) {
        runCatching { DiagnosticLog.i("carplay", message) }
        status(message)
    }
    // Historical exact-receiver diagnostics survive runtime cancellation; only live UI is gated.
    // Called by that receiver's passive worker, never resolved through the mutable receiver field.
    private fun receiverStatus(message: String) {
        attemptContext?.hostMedia?.let {
            com.openautolink.app.diagnostics.MediaDiagnosticHooks.recordReceiverReceipt(it, message)
        }
        audioDiagnostics.record(message)
        if (!canceled.get()) onStatus(message)
    }

    // Only the connection thread retains the exact bound AP receiver for this one startup receipt.
    private var apStartupReceiver: ProjectionReceiver? = null
    private fun recordApStartupOutcome() {
        val projection = apStartupReceiver ?: return
        apStartupReceiver = null
        val outcome = projection.wirelessStartupOutcome ?: return
        // Keep the terminal evidence after cancellation without publishing to stale UI callbacks.
        runCatching { audioDiagnostics.record("CarPlay network stage=ap-startup outcome=$outcome") }
    }

    private var lastConnectionStage = "permissions"
    private fun connectionStage(stage: String) {
        lastConnectionStage = stage
        status("CarPlay connection stage=$stage result=started")
    }

    /** One exact retirement receipt, registered before any of the possibly partial constructors. */
    internal class BluetoothBootstrap(val address: String) : AutoCloseable {
        var socket: BluetoothSocket? = null
        var stream: BluetoothRfcommDuplexStream? = null
        var session: Iap2Session? = null
        private val socketCloseLock = Any()
        private var socketClosed = false

        fun closeSocket(): Unit = synchronized(socketCloseLock) {
            if (!socketClosed) socket?.let { exact ->
                exact.close()
                socketClosed = true
            }
            Unit
        }

        override fun close() {
            var failure: Exception? = null
            fun attempt(allowHistoricalEof: Boolean = false, action: () -> Unit) {
                try { action() } catch (error: Exception) {
                    // The iAP2 link reports a clean wire EOF as the finite "iAP2 link ended" error.
                    if (allowHistoricalEof && error.suppressed.isEmpty() && (error is EOFException ||
                            (error is IOException && error.message == "iAP2 link ended"))) return
                    val prior = failure
                    if (prior == null) failure = error else if (prior !== error) prior.addSuppressed(error)
                }
            }
            // Explicit socket acknowledgement is independent of facade worker termination.
            // Facades may themselves close the socket; they cannot certify its exact close for us.
            attempt { closeSocket() }
            attempt(allowHistoricalEof = true) { session?.close() }
            attempt { stream?.close() }
            attempt { check(session?.awaitClosed(5_000) != false) { "Bootstrap worker still alive" } }
            attempt { check(stream?.awaitClosed(5_000) != false) { "RFCOMM reader still alive" } }
            failure?.let { throw it }
        }
    }

    private fun retireBootstrap(bootstrap: BluetoothBootstrap) = synchronized(closeLock) {
        if (synchronized(resourcesLock) { resources.any { it === bootstrap } }) {
            bootstrap.close()
            synchronized(resourcesLock) { resources.removeAll { it === bootstrap } }
        }
    }

    private fun installBootstrapPart(address: String, install: () -> Unit) = synchronized(resourcesLock) {
        // Store the returned part before observing cancellation after construction.
        admitPeer(address)
        install()
        admitPeer(address)
    }
    override fun run() {
        try { runConnection() }
        catch (failure: Exception) {
            val reason = (failure as? CarPlayConnectionFailure)?.kind?.name ?: "SETUP"
            val type = when (failure) {
                is SecurityException -> "SecurityException"
                is IllegalArgumentException -> "IllegalArgumentException"
                is IllegalStateException -> "IllegalStateException"
                is java.net.SocketTimeoutException -> "SocketTimeoutException"
                is java.io.IOException -> "IOException"
                else -> "IllegalStateException"
            }
            status("CarPlay connection stage=$lastConnectionStage result=failed type=$type reason=$reason")
            throw failure
        } finally {
            try { preparedStartupLink?.requireRetired() } finally {
                recordApStartupOutcome()
                displayOfferStore.retire(displayOfferLease)
            }
        }
    }

    @Suppress("MissingPermission")
    private fun openBootstrapRfcomm(adapter: BluetoothAdapter, bootstrap: BluetoothBootstrap) {
        val address = bootstrap.address
        admitPeer(address)
        val device = adapter.getRemoteDevice(address).also {
            check(it.address == address && it.bondState == BluetoothDevice.BOND_BONDED) {
                "CarPlay candidate is no longer bonded"
            }
        }
        val prepared = preparedStartupLink
        connectionStage("rfcomm")
        if (prepared?.peerAddress == address) {
            installBootstrapPart(address) {
                bootstrap.socket = checkNotNull(prepared.take(device) { peerStartsAllowed(address) }) {
                    "Prepared CarPlay startup link unavailable"
                }
            }
            return
        }
        admitPeer(address)
        adapter.cancelDiscovery()
        installBootstrapPart(address) {
            bootstrap.socket = device.createRfcommSocketToServiceRecord(UUID.fromString(IAP2_PHONE_UUID))
        }
        val socket = checkNotNull(bootstrap.socket)
        val finished = AtomicBoolean()
        val timeout = deadlines.schedule({
            if (finished.compareAndSet(false, true)) runCatching { bootstrap.closeSocket() }
        }, 10, TimeUnit.SECONDS)
        try {
            status("CarPlay RFCOMM candidate connecting · timeout 10s")
            admitPeer(address)
            socket.connect()
            if (!finished.compareAndSet(false, true)) throw SocketTimeoutException("CarPlay RFCOMM connect timed out")
            admitPeer(address)
        } finally {
            finished.set(true)
            timeout.cancel(false)
        }
    }

    internal fun openAuthenticatedBootstrap(
        adapter: BluetoothAdapter,
        candidates: List<String>,
        withinBudget: () -> Boolean,
        onRejected: (Exception) -> Unit = {},
        authenticate: (String, Iap2Session) -> Unit,
    ): BluetoothBootstrap? {
        admitWireless()
        check(CarPlayStartupLink.retirePending()) { "Prepared CarPlay startup link retirement unacknowledged" }
        val prepared = preparedStartupLink
        var authenticated: BluetoothBootstrap? = null
        var accepted: BluetoothBootstrap? = null
        try {
            accepted = kotlinx.coroutines.runBlocking {
                com.openautolink.app.data.CarPlayPhoneSelectionPolicy.firstUsable(
                    candidates, { wirelessStartsAllowed() && withinBudget() },
                ) { address ->
                    if (prepared != null && (prepared.peerAddress != address || !peerStartsAllowed(address))) prepared.requireRetired()
                    if (!peerStartsAllowed(address)) return@firstUsable null
                    val candidate = own { BluetoothBootstrap(address) }
                    try {
                        openBootstrapRfcomm(adapter, candidate)
                        status("CarPlay RFCOMM connected · CarPlay identification pending")
                        installBootstrapPart(address) {
                            candidate.stream = BluetoothRfcommDuplexStream(checkNotNull(candidate.socket)) { }
                        }
                        installBootstrapPart(address) {
                            candidate.session = Iap2Session.openWireless(checkNotNull(candidate.stream))
                        }
                        authenticate(address, checkNotNull(candidate.session))
                        admitPeer(address)
                        candidate.also { authenticated = it }
                    } catch (failure: Throwable) {
                        try {
                            retireBootstrap(candidate)
                            if (prepared?.peerAddress == address && failure !is CarPlayStartupLink.UnacknowledgedRetirement) {
                                prepared.requireRetired()
                            }
                        } catch (retirement: Exception) {
                            if (failure !is Exception) {
                                if (failure !== retirement) failure.addSuppressed(retirement)
                                throw failure
                            }
                            throw IllegalStateException("CarPlay Bluetooth candidate retirement unacknowledged", retirement)
                                .apply { if (failure !== retirement) addSuppressed(failure) }
                        }
                        if (failure !is Exception || failure is CarPlayStartupLink.UnacknowledgedRetirement) throw failure
                        admitWireless() // Supersession is terminal, but does not excuse cleanup.
                        onRejected(failure)
                        status("CarPlay phone candidate rejected type=${failure.javaClass.simpleName}; trying next")
                        null
                    }
                }
            }
            return accepted
        } finally {
            // firstUsable can discard a finished result on its final budget/attempt fence.
            if (accepted == null) authenticated?.let(::retireBootstrap)
        }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun runConnection() {
        connectionStage("permissions")
        admitWireless()
        check(context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        check(context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED)
        connectionStage("bluetooth")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
        check(adapter.isEnabled)
        connectionStage("candidate-plan")
        val candidates = (listOfNotNull(preparedStartupLink?.peerAddress) + config.phoneCandidates)
            .mapNotNull(com.openautolink.app.data.CarPlayPhoneSelectionPolicy::canonical).distinct()
        check(candidates.isNotEmpty()) { "No eligible bonded CarPlay candidate" }
        check(candidates.any(::peerStartsAllowed)) { "No admitted CarPlay Bluetooth peer" }
        status("CarPlay phone candidates=${candidates.size}; trying sequentially")
        connectionStage("receiver-identity")
        require(config.receiverAddress.matches(Regex("[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}")))
        require(config.receiverAddress !in setOf("02:00:00:00:00:00", "00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF"))
        connectionStage("interface")
        require(config.ssid.isNotBlank() && config.interfaceName.isNotBlank())
        val nic = NetworkInterface.getByName(config.interfaceName) ?: error("Selected interface unavailable")
        val addresses = nic.inetAddresses.toList().filterIsInstance<Inet4Address>()
            .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }.map { requireNotNull(it.hostAddress) }
        connectionStage("wifi-profile")
        val frequency: Int
        val security: Int
        var wifiLocalAddress: String? = null
        if (config.sharedWifiOverride) {
            val wifi = context.getSystemService(WifiManager::class.java).connectionInfo
            check(wifi.ssid.removeSurrounding("\"") == config.ssid) { "Shared Wi-Fi SSID mismatch" }
            val currentIp = java.net.InetAddress.getByAddress(byteArrayOf(wifi.ipAddress.toByte(), (wifi.ipAddress shr 8).toByte(), (wifi.ipAddress shr 16).toByte(), (wifi.ipAddress shr 24).toByte())).hostAddress
            check(requireNotNull(currentIp) in addresses) { "Selected interface does not own shared Wi-Fi address" }
            wifiLocalAddress = currentIp
            frequency = wifi.frequency
            security = when (wifi.currentSecurityType) {
                WifiInfo.SECURITY_TYPE_PSK -> 2
                WifiInfo.SECURITY_TYPE_SAE -> 4
                else -> error("Unsupported Wi-Fi security; no guessed profile")
            }
        } else {
            // Deliberate configured AP profile, not a claim of actual OEM radio/network readiness.
            frequency = config.apFrequencyMhz
            security = when (config.apSecurity) {
                "wpa2" -> 2
                "wpa3" -> 4
                else -> error("Unsupported configured AP security")
            }
        }
        connectionStage("network-selection")
        val network = try { CarPlayNetworkPolicy.select(CarPlayNetworkConfig(
            config.sharedWifiOverride,
            CarHotspotPorts.family(config.networkFamily, config.sharedWifiOverride, config.localAddress, config.peerAddress),
            config.interfaceName,
            config.localAddress.ifEmpty { if (config.sharedWifiOverride && config.networkFamily != "ipv6") wifiLocalAddress.orEmpty() else "" },
            config.peerAddress,
        ), listOf(CarPlayInterface(nic.name, nic.index, nic.isUp, nic.isPointToPoint, nic.inetAddresses.toList()))) }
        catch (failure: IllegalArgumentException) {
            status("CarPlay network stage=address-selection-failed type=${failure.javaClass.simpleName}")
            throw CarPlayConnectionFailure(CarPlayFailureKind.NETWORK_SELECTION, config.peerAddress.isNotEmpty(), failure)
        }
        val hotspotPorts = try { CarHotspotPorts.plan(network.local, config.sharedWifiOverride) }
        catch (failure: IllegalArgumentException) {
            hotspotPortStatus("CarPlay network stage=hotspot-port-policy reason=ipv6-udp-unqualified action=select-ipv4")
            throw CarPlayConnectionFailure(CarPlayFailureKind.NETWORK_SELECTION, network.manualPeer != null, failure)
        }
        if (config.sharedWifiOverride && network.local is Inet4Address)
            check(network.local.hostAddress == wifiLocalAddress) { "Selected local address does not match shared Wi-Fi" }
        status("CarPlay network stage=address-selected family=${if (network.local is Inet4Address) 4 else 6} mode=${if (config.sharedWifiOverride) "shared" else "ap"}; ingress unverified")
        val channelNumber = when {
            frequency == 2484 -> 14
            frequency in 2412..2472 && (frequency - 2407) % 5 == 0 -> (frequency - 2407) / 5
            frequency in 5000..5900 && frequency % 5 == 0 -> (frequency - 5000) / 5
            else -> error("Configured Wi-Fi channel unavailable")
        }
        connectionStage("password")
        val password = SavedWifiPassword(context).load()
        check(password.isNotEmpty()) { "Saved encrypted Wi-Fi password required" }
        // First-use only: preserve existing credentials; bundled input still requires real crypto validation.
        connectionStage("identity-provisioning")
        val bundledNames by lazy { context.assets.list("offline-mfi").orEmpty().toSet() }
        val provisioner = com.openautolink.app.ui.settings.CarPlayMfiAssetBootstrap(context.noBackupFilesDir) { path ->
            if (path.substringAfterLast('/') in bundledNames) context.assets.open(path) else null
        }
        check(candidates.any(::peerStartsAllowed)) { "No admitted CarPlay Bluetooth peer" }
        val provisioning = provisioner.install()
        check(provisioning != com.openautolink.app.ui.settings.CarPlayMfiAssetBootstrap.Result.INVALID_BUNDLE &&
            provisioning != com.openautolink.app.ui.settings.CarPlayMfiAssetBootstrap.Result.INVALID_EXISTING) {
            "CarPlay authentication identity provisioning failed"
        }
        val auth = LocalMfiAuthenticationClient.load(File(context.noBackupFilesDir, LocalMfiAuthenticationClient.DIRECTORY)) { }
        val identification = Iap2IdentificationConfig(
            name = "OpenAutoLink", modelIdentifier = "OAL-native-CarPlay", manufacturer = "OpenAutoLink",
            serialNumber = "oal-private-receiver", firmwareVersion = "0.1", hardwareVersion = "Android",
            wireless = Iap2WirelessIdentification(config.receiverAddress, config.ssid),
            externalAccessoryProtocol = "com.openautolink.carplaylab",
        )
        admitWireless()
        val startedAt = SystemClock.elapsedRealtime()
        var lastCandidateFailure: Exception? = null
        val authenticated = openAuthenticatedBootstrap(adapter, candidates,
            { SystemClock.elapsedRealtime() - startedAt < 90_000L }, { lastCandidateFailure = it },
        ) { address, session ->
            connectionStage("bootstrap-identification")
            admitPeer(address)
            Iap2IdentificationClient(session,
                com.openautolink.carplaylab.metadata.CarPlayMetadataIdentification::bootstrap)
                .identify(identification, 20_000)
            admitPeer(address)
            status("CarPlay phone identification accepted")
            connectionStage("bootstrap-authentication")
            admitPeer(address)
            Iap2MfiAuthenticationClient(auth).run(session, 20_000) { }
            admitPeer(address)
            status("CarPlay receiver MFi authentication accepted · phone AirPlay trust pending")
        } ?: throw CarPlayConnectionFailure(CarPlayFailureKind.BOOTSTRAP_IDENTIFICATION,
            network.manualPeer != null, lastCandidateFailure)
        val bootstrap = checkNotNull(authenticated.session)
        val selectedPhoneAddress = authenticated.address
        fun admitSelectedPeer() = admitPeer(selectedPhoneAddress)
        fun selectedPeerStartsAllowed() = peerStartsAllowed(selectedPhoneAddress)
        admitSelectedPeer()
        val useCarBluetoothAudio = config.useCarBluetoothAudio && hotspotPorts != null
        if (useCarBluetoothAudio) {
            val lease = checkNotNull(attemptContext?.hostMedia) { "Car Bluetooth audio needs an owned attempt" }
            check(com.openautolink.app.media.OalMediaSessionManager.getInstance(context).useCarBluetoothAudio(lease) {
                selectedPeerStartsAllowed()
            }) { "Car Bluetooth audio media owner no longer current" }
            status("CarPlay network stage=hotspot-audio route=car-bluetooth")
        }
        val projection = createClusterReceiver { clusterConfiguration, clusterListener ->
            admitSelectedPeer()
            ProjectionReceiver(context, config.receiverAddress, surface, auth, config.display,
            clusterVideoConfiguration = clusterConfiguration,
            clusterVideoListener = clusterListener,
            disableCarPlayAudio = useCarBluetoothAudio,
            captureAdmission = { !useCarBluetoothAudio && !canceled.get() && attemptContext?.captureAdmission?.invoke() == true },
            trustedOnly = true, runtimeCarDataFactory = { session, send, receipt ->
                admitSelectedPeer()
                // Freeze truthful implemented capability flags per actual Wi-Fi link, not Bluetooth.
                val qualifiedGps = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                    runCatching { context.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true }.getOrDefault(false)
                OalCarPlayIntakeLink(qualifiedGps, OalCarPlayVehicleSnapshotAdapter.forContext(context),
                    OalCarPlayGnssSnapshotAdapter(SystemClock::elapsedRealtime, requireSourceTime = true) { sink ->
                        GnssForwarderImpl(context.applicationContext, sink, true)
                    }, SystemClock::elapsedRealtime, CarPlayAppearanceBridge(),
                    session::setNightModeIfEventReady, send, receipt,
                    restrictionPolicy = config.restrictionPolicy,
                    sendLimitedUI = session::setLimitedUIIfEventReady, evCapture = CarPlayEvLogCapture.Link())
            }, runtimeMetadataFactory = { session, receipt -> own {
                admitSelectedPeer()
                // Bluetooth media fallback deliberately routes sound over the car's Bluetooth; only
                // CarPlay audio has a second-controller conflict to observe. The link below releases
                // this hold when the session ends; the runtime list covers a failed construction.
                val carBluetoothMedia = if (useCarBluetoothAudio) null
                    else own { CarBluetoothMediaConflict.acquire(context, receipt) }
                val metadata = OalCarPlayMetadataLink(SystemClock::elapsedRealtime, receipt,
                    OalCarPlayMetadataHost(context.applicationContext, receipt = receipt, attemptContext = attemptContext,
                        clusterSelection = clusterSelection,
                        sourceSwitchRelease = {
                            carBluetoothMedia?.mediaConnected() == true && receiver?.releaseMediaOutput(session) == true
                        },
                        sourceSwitchReleaseActive = { receiver?.mediaReleaseActive(session) == true }) { index ->
                        receiver?.mediaCommand(session, index) == true
                    }).apply {
                        capturePlaybackObservation = capture@ {
                            if (useCarBluetoothAudio) return@capture null
                            val currentReceiver=receiver ?: return@capture null
                            PhonePlaybackResumeRecovery.capture(currentReceiver,session,attemptContext,
                                com.openautolink.app.media.OalMediaSessionManager.getInstance(context))
                        }
                    }
                CarPlayBluetoothDiagnosticLink(metadata, { listener ->
                    runCatching {
                        (context.applicationContext as? com.openautolink.app.OalApplication)
                            ?.carBluetoothConnectionObserver?.subscribeEvidence(listener)
                    }.getOrNull()
                }, receipt, sessionHold = carBluetoothMedia)
            } }, drivingRestrictions = config.restrictionPolicy.enabled,
            onCaptureTerminal = captureTerminalSink(context, ::receiverStatus), onStatus = ::receiverStatus) }
        attemptContext?.onInputAdvertised?.invoke(projection.inputAdvertised)
        attemptContext?.onCaptureRetirement?.invoke(projection::retireMicrophoneCapture)
        // Log the actual decoder-qualified offer, not an earlier requested preset or coded viewport.
        admitSelectedPeer()

        projection.setRuntimeIdentification(identification)
        admitSelectedPeer()
        com.openautolink.carplaylab.metadata.CarPlayMetadataIdentification.bootstrapSubscriptions(Iap2ControlMessages.subscriptions())
            .forEach { admitSelectedPeer(); bootstrap.send(it, 5000) }
        connectionStage("enrollment")
        // Start the listener immediately so stored PairVerify trust can reconnect without
        // waiting for another BT-side phone-selection receipt. Keep new PairSetup closed
        // until this exact MFi-qualified bootstrap carries a real phone request.
        admitSelectedPeer()
        projection.prepareWirelessListener()
        connectionStage("listener")
        // Shared IPv4 uses the same selected local address for receiver, offer and activation.
        try {
            admitSelectedPeer()
            when {
                hotspotPorts != null -> projection.startOnCarHotspot(network, hotspotPorts)
                config.sharedWifiOverride && network.local is Inet4Address -> projection.startSharedIpv4(network)
                else -> projection.start(network)
            }
        } catch (failure: ReceiverPortBindException) {
            hotspotPortStatus(failure.diagnostic)
            throw CarPlayConnectionFailure(CarPlayFailureKind.LISTENER_BIND, network.manualPeer != null, failure)
        } catch (failure: java.net.BindException) {
            throw CarPlayConnectionFailure(CarPlayFailureKind.LISTENER_BIND, network.manualPeer != null, failure)
        } catch (failure: IllegalArgumentException) {
            throw CarPlayConnectionFailure(CarPlayFailureKind.ADMISSION_POLICY, network.manualPeer != null, failure)
        }
        if (!config.sharedWifiOverride) apStartupReceiver = projection
        connectionStage("endpoint")
        val offer = EndpointOffer(config.ssid, password, channelNumber, security,
            network.advertisedAddresses,
            projection.port, projection.pairingId, projection.publicKeyHex)
        val enrollmentGate = com.openautolink.carplaylab.network.WirelessEnrollmentConsentGate()
        admitSelectedPeer()
        projection.setRuntimeReply { frame ->
            if (selectedPeerStartsAllowed() && enrollmentGate.mayReplyTo(frame)) offer.replyTo(frame) else null
        }
        val reply = offer.newReplyChannel()
        // Service requests already queued by the phone are handled by the live
        // bootstrap loop below after the real listener/port is available.
        network.manualPeer?.let { peer ->
            val binding = CarPlaySocketBinding(network.local, peer)
            // Explicit numeric-peer recovery has already bound the socket and completed
            // the selected Bluetooth/MFi bootstrap. It needs one bounded PairSetup grant
            // before activation, but this is not consent to reply with Wi-Fi credentials.
            admitSelectedPeer()
            projection.authorizeControllerEnrollment(120_000)
            status("carplay-enrollment stage=authorized windowMs=120000 boundary=explicit-manual-peer")
            val activation = own { PhoneActivation(context, checkNotNull(peer.hostAddress), config.receiverAddress, binding, ::status) }
            admitSelectedPeer()
            activation.start()
        } ?: status("CarPlay network stage=activation-skipped reason=trusted-control-peer-pending; phone initiation unverified")
        status("CarPlay endpoint listening · awaiting real phone / render evidence")
        connectionStage("runtime")
        val deadline = WirelessProjectionDeadline(System.nanoTime())
        var handoff = false
        var wasReady = false
        fun handOffBootstrap() {
            retireBootstrap(authenticated)
            handoff = true
            status("CarPlay bootstrap retired · authenticated AirPlay session retained; HFP unchanged")
        }
        while (!canceled.get()) {
            active()
            if (!wasReady && !deadline.retaining) admitSelectedPeer()
            projection.hotspotPortFailure?.let { failure ->
                hotspotPortStatus(failure.diagnostic)
                throw CarPlayConnectionFailure(CarPlayFailureKind.RUNTIME_TRANSPORT, network.manualPeer != null, failure)
            }
            projection.runtimeFailureStage?.let { stage ->
                val kind = when (stage) {
                    com.openautolink.carplaylab.media.RuntimeControlFailureStage.IDENTIFICATION -> CarPlayFailureKind.RUNTIME_IDENTIFICATION
                    com.openautolink.carplaylab.media.RuntimeControlFailureStage.AUTHENTICATION -> CarPlayFailureKind.RUNTIME_AUTHENTICATION
                    com.openautolink.carplaylab.media.RuntimeControlFailureStage.TRANSPORT -> CarPlayFailureKind.RUNTIME_TRANSPORT
                }
                throw CarPlayConnectionFailure(kind, network.manualPeer != null)
            }
            if (projection.runtimeReady && !wasReady) {
                if (deadline.retaining && !deadline.retains(projection.renderedWirelessProjectionOwner(requireAccessoryReady = true))) break
                wasReady = true
                recordApStartupOutcome()
            }
            if (wasReady && !projection.runtimeReady) break
            if (!wasReady) {
                when (deadline.poll(System.nanoTime()) { projection.renderedWirelessProjectionOwner() }) {
                    WirelessProjectionDeadline.Decision.WAIT -> Unit
                    WirelessProjectionDeadline.Decision.RETAIN ->
                        audioDiagnostics.record(com.shilapi.xcertplay.airplay.Iap2TunnelMilestone.DEADLINE_PROJECTION_RETAINED.receipt)
                    WirelessProjectionDeadline.Decision.END -> break
                    WirelessProjectionDeadline.Decision.TIMEOUT -> {
                        audioDiagnostics.record(com.shilapi.xcertplay.airplay.Iap2TunnelMilestone.DEADLINE_NO_PROJECTION.receipt)
                        throw CarPlayConnectionFailure(CarPlayFailureKind.RUNTIME_STARTUP_TIMEOUT, network.manualPeer != null)
                    }
                }
            }
            if (!handoff && projection.runtimeReady && projection.bluetoothHandoffRequested) {
                handOffBootstrap()
            }
            if (handoff) { Thread.sleep(100); continue }
            val frame = try { bootstrap.recv(1000) } catch (failure: java.io.IOException) {
                if (!projection.runtimeReady) throw failure
                handOffBootstrap()
                continue
            }
            if (frame != null && selectedPeerStartsAllowed()) {
                if (enrollmentGate.observe(frame) && network.manualPeer == null) {
                    admitSelectedPeer()
                    projection.authorizeControllerEnrollment(120_000)
                    status("carplay-enrollment stage=authorized windowMs=120000 boundary=selected-bootstrap-request")
                }
                val response = if (enrollmentGate.mayReplyTo(frame)) reply(frame) else null
                if (response != null && selectedPeerStartsAllowed()) { bootstrap.send(response, 5000); status("CarPlay endpoint reply id=${frame.messageId} result=sent") }
            }
            if (bootstrap.isClosed) {
                check(projection.runtimeReady) { "Bootstrap closed before wireless authentication" }
                handOffBootstrap()
            }
        }
    }

    private val touchMapper = CarPlayTouchMapper()
    fun touch(action: Int, actionIndex: Int, pointers: List<CarPlayPointer>, width: Int, height: Int) {
        if (!canceled.get()) receiver?.touchContacts(touchMapper.map(action, actionIndex, pointers, width, height))
    }
    fun touch(action: Int, x: Float, y: Float, width: Int, height: Int) {
        touch(action, 0, listOf(CarPlayPointer(0, x, y)), width, height)
    }
    override fun telemetrySnapshot(): com.openautolink.carplaylab.media.ReceiverTelemetrySnapshot? {
        if (canceled.get()) return null
        // Sampling must certify the requested receipt, not a rendered predecessor while
        // the presentation worker is queued. Never wait behind resource/decoder work.
        val requested = requestedPresentation.get()
        val applied = presentation
        val snapshot = receiver?.telemetrySnapshot() ?: return null
        if (canceled.get()) return null
        return if (applied === requested && presentation === requested &&
            requestedPresentation.get() === requested && requested.surface != null) snapshot
        else snapshot.copy(presentationRendered = false)
    }
    override fun clusterTelemetrySnapshot(): CarPlayClusterStatus? = clusterOutput?.snapshot()
    override fun cancel() {
        clusterOutput?.revoke()
        canceled.set(true)
        preparedStartupLink?.revoke()
        displayOfferStore.retire(displayOfferLease)
        presentationWorker.shutdownNow()
        receiver?.revokePendingAdmission()
    }
    override fun requestVoiceAssistant(): Boolean = !canceled.get() && receiver?.requestVoiceAssistant() == true
    override fun close() = synchronized(closeLock) {
        cancel()
        var failure: Exception? = null
        try { preparedStartupLink?.requireRetired() } catch (error: Exception) { failure = error }
        clusterOutput?.awaitRetirement()
        val retiring = synchronized(resourcesLock) { resources.toList().asReversed() }
        val closeFailures = java.util.IdentityHashMap<AutoCloseable, Exception>()
        // Revoke every transport before waiting for workers that can depend on one another.
        retiring.forEach { resource ->
            try { resource.close() } catch (error: Exception) { closeFailures[resource] = error }
        }
        retiring.forEach { resource ->
            try {
                when (resource) {
                    // Pairing ownership persists until all receiver control work terminates.
                    is ProjectionReceiver -> check(resource.awaitClosed(10_000)) { "Receiver retirement timed out" }
                }
                closeFailures[resource]?.let { throw it }
                // Forget only the exact owner whose close AND worker acknowledgement succeeded.
                // A failed owner remains available for retry; successful owners are never retried.
                synchronized(resourcesLock) { resources.removeAll { it === resource } }
            } catch (error: Exception) {
                if (failure == null) failure = error
            }
        }
        deadlines.shutdownNow()
        failure?.let { throw it }
        check(presentationWorker.awaitTermination(5, TimeUnit.SECONDS)) { "Presentation worker retirement timed out" }
        synchronized(resourcesLock) { receiver = null; presentation = null }
        Unit
    }
    companion object {
        internal const val IAP2_PHONE_UUID = CARPLAY_IAP2_PHONE_UUID
        private val diagnosticSessions = java.util.concurrent.atomic.AtomicLong()
    }
}