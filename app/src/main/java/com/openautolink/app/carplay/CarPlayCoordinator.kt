package com.openautolink.app.carplay

import android.view.Surface
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

interface CarPlayRuntime : Closeable {
    /** Blocking attempt; all OS/protocol work lives on the coordinator's owned worker. */
    fun run()
    /** Nonblocking revocation; subsequent resource installation/effects must fail closed. */
    fun cancel()
    /** Presentation only; never cancel transport/audio or wait for decoder retirement. */
    fun attachSurface(surface: Surface) {}
    /** Ignore stale Surface callbacks; only the exact current presentation can detach. */
    fun detachSurface(surface: Surface) {}
    /** Constant-space observed receiver counters, never inferred from status strings. */
    fun telemetrySnapshot(): com.openautolink.carplaylab.media.ReceiverTelemetrySnapshot? = null
    fun clusterTelemetrySnapshot(): CarPlayClusterStatus? = null
    /** Raw track controls use the authenticated AirPlay event channel, independently of iAP2 metadata. */
    fun steeringMedia(index: Int): Boolean = false
    /** Route AAOS's assistant gesture to the exact live CarPlay session, if it exists. */
    fun requestVoiceAssistant(): Boolean = false
}

/** Safe memory-only UI receipt: never retain an exception, cause or diagnostic message. */
data class CarPlayFailureUi(
    val kind: CarPlayFailureKind,
    val manualPeer: Boolean,
    val userGuidance: String,
)

data class CarPlayUiState(
    val selected: Boolean = false,
    val busy: Boolean = false,
    val status: String = "CarPlay ready",
    val evidence: CarPlayEvidence = CarPlayEvidence(),
    val failure: CarPlayFailureUi? = null,
    /** Revoked by Stop/failure, independently of the worker's retirement-in-progress busy flag. */
    val videoWaitActive: Boolean = true,
    val cluster: CarPlayClusterStatus = CarPlayClusterStatus(),
) {
    val waitingForVideo: Boolean get() = selected && busy && videoWaitActive && failure == null &&
        evidence.telemetry?.presentationRendered != true
}

/** One worker serializes complete AA retirement, CarPlay setup, and full receiver retirement.
 * No preference or Bluetooth-friendly name starts this owner. Stop keeps CP selected; only explicit
 * Return releases AA admission, so legacy auto-reconnect cannot undo a user Stop or failed start.
 */
class CarPlayCoordinator(
    private val ownership: CarPlayOwnership = CarPlayOwnership.process,
    private val retireAndroidAuto: () -> Unit,
    private val sessionLeases: CarPlaySessionLeaseSource = CarPlaySessionLeaseSource.NONE,
    private val mediaLeases: CarPlayHostMediaLeaseSource = CarPlayHostMediaLeaseSource.NONE,
    private val cancelRetainedClusterHost: () -> Unit = {},
    private val captureRetainedClusterHostCancellation: () -> (() -> Unit) = { {} },
    private val retireAndroidAutoRetainingHost: () -> Unit = retireAndroidAuto,
    // False acknowledges that AA stop did not begin; exceptions retain ownership for retry.
    private val retireAndroidAutoIfAdmitted: ((() -> Boolean) -> Boolean)? = null,
    private val onState: (CarPlayUiState) -> Unit,
) : Closeable {
    // Preserve positional and trailing-onState callers as well as existing named arguments.
    constructor(ownership: CarPlayOwnership, retireAndroidAuto: () -> Unit, onState: (CarPlayUiState) -> Unit) :
        this(ownership, retireAndroidAuto, CarPlaySessionLeaseSource.NONE, onState)

    constructor(ownership: CarPlayOwnership, retireAndroidAuto: () -> Unit,
                sessionLeases: CarPlaySessionLeaseSource, onState: (CarPlayUiState) -> Unit) :
        this(ownership, retireAndroidAuto, sessionLeases, CarPlayHostMediaLeaseSource.NONE, onState = onState)

    constructor(ownership: CarPlayOwnership, retireAndroidAuto: () -> Unit,
        sessionLeases: CarPlaySessionLeaseSource, mediaLeases: CarPlayHostMediaLeaseSource, onState: (CarPlayUiState) -> Unit) :
        this(ownership, retireAndroidAuto, sessionLeases, mediaLeases, cancelRetainedClusterHost = {}, onState = onState)

    private class Attempt(val token: CarPlayOwnership.Token, val initialSurface: Surface?, val sessionLease: CarPlaySessionLease,
        val retainedClusterHost: Boolean, val cancelRetainedHost: () -> Unit, val newReservation: Boolean,
        val admission: (() -> Boolean)?, val retirementAdmission: () -> Boolean,
        val onUnestablishedEnd: ((Boolean) -> Unit)?, val disposePreparation: (() -> Unit)?,
        val quietStartupFailure: Boolean) {
        // Sticky for this attempt: the end marker clears the live evidence but not this fact.
        var established = false
        val preserveHostOnClose = AtomicBoolean()
        val context = CarPlayAttemptContext(CarPlayHostMediaLease(
            CarPlayPlayingPublicationExperiment.snapshotMode()), captureAdmission = { !canceled.get() && sessionLease.captureAllowed() },
            onCaptureRetirement = sessionLease::onCaptureRetirement, onInputAdvertised = sessionLease::inputAdvertised,
            playbackAdmission = { !canceled.get() && sessionLease.playbackAllowed() })
        var mediaBegun = false
        var runtimeClosed = false
        var protectionReleased = false
        val canceled = AtomicBoolean()
        @Volatile var aaRetirementMayHaveBegun = admission == null
        var aaRetirementAcknowledged = false
        val abandonReservation get() = newReservation && !aaRetirementMayHaveBegun
        @Volatile var runtime: CarPlayRuntime? = null
    }
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "oal-carplay-owner").apply { isDaemon = true } }
    private val interrupter = Executors.newSingleThreadExecutor { Thread(it, "oal-carplay-revoke").apply { isDaemon = true } }
    private var token: CarPlayOwnership.Token? = null
    private var current: Attempt? = null
    private var presentation: Surface? = null
    private var state = CarPlayUiState()
    private var closed = false
    private var commandEpoch = 0L
    private var attemptEpoch = 0L

    /** Exact lease/attempt at a user action, including idle before a permission prompt. */
    internal class OwnerReceipt internal constructor(
        val selected: Boolean, internal val lease: Any?, internal val attempt: Any?,
        internal val epoch: Long, internal val attemptEpoch: Long,
    )

    internal fun ownerReceipt(): OwnerReceipt = synchronized(lock) {
        OwnerReceipt(token != null, token, current, commandEpoch, attemptEpoch)
    }

    private fun matches(receipt: OwnerReceipt): Boolean = !closed &&
        token === receipt.lease && current === receipt.attempt && commandEpoch == receipt.epoch &&
        attemptEpoch == receipt.attemptEpoch

    internal fun isCurrent(receipt: OwnerReceipt): Boolean = synchronized(lock) { matches(receipt) }

    internal fun connectFromIdleReceipt(
        receipt: OwnerReceipt,
        admission: () -> Boolean,
        retirementAdmission: () -> Boolean,
        factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime,
    ): Boolean = synchronized(lock) {
        !receipt.selected && matches(receipt) && admission() &&
            connectOwned(true, factory, false, admission, retirementAdmission)
    }

    fun connect(enabled: Boolean, factory: ((String) -> Unit) -> CarPlayRuntime): Boolean =
        connectWithContext(enabled) { _, report -> factory(report) }

    fun connectWithContext(enabled: Boolean, factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime): Boolean =
        connectOwned(enabled, factory, false)
    /** Automatic wireless only. Callbacks are live, non-suspending and must not take a lifecycle/USB lock. */
    fun connectWithContext(
        enabled: Boolean,
        admission: () -> Boolean,
        retirementAdmission: () -> Boolean = { true },
        onUnestablishedEnd: ((aaRetired: Boolean) -> Unit)? = null,
        disposePreparation: (() -> Unit)? = null,
        quietStartupFailure: Boolean = false,
        factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime,
    ): Boolean = connectOwned(enabled, factory, false, admission, retirementAdmission, onUnestablishedEnd, disposePreparation, quietStartupFailure)

    fun connectForExplicitReconnect(enabled: Boolean, factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime): Boolean =
        connectOwned(enabled, factory, true)
    private fun connectOwned(enabled: Boolean, factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime,
        retainClusterHost: Boolean, admission: (() -> Boolean)? = null,
        retirementAdmission: () -> Boolean = { true },
        onUnestablishedEnd: ((Boolean) -> Unit)? = null, disposePreparation: (() -> Unit)? = null,
        quietStartupFailure: Boolean = false): Boolean = synchronized(lock) {
        if (closed || !enabled || current != null || com.shilapi.xcertplay.media.MicrophoneCaptureFence.projectionPaused()) return false
        if (admission != null && retireAndroidAutoIfAdmitted == null) return false
        val newReservation = token == null
        val lease = token ?: ownership.reserve(enabled)?.also { token = it } ?: return false
        val sessionLease = try { sessionLeases.acquire() } catch (_: Exception) {
            if (admission != null && newReservation) {
                ownership.acknowledgeCarPlayRetired(lease)
                if (ownership.abandonUnretiredReservation(lease)) token = null
            }
            publish(CarPlayUiState(selected = token != null, status = "CarPlay protection unavailable · reconnect while app is visible"))
            return false
        }
        val attempt = Attempt(lease, presentation, sessionLease, retainClusterHost, captureRetainedClusterHostCancellation(),
            newReservation, admission, retirementAdmission, onUnestablishedEnd, disposePreparation, quietStartupFailure)
        current = attempt
        attemptEpoch++
        publish(CarPlayUiState(selected = true, busy = true, status = "Retiring Android Auto before CarPlay"))
        worker.execute { run(attempt, factory) }
        true
    }

    private fun run(attempt: Attempt, factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime) {
        var failedStatus: String? = null
        fun stillAdmitted() = !attempt.canceled.get() && ownership.isCurrent(attempt.token) &&
            (attempt.admission?.invoke() != false) && !attempt.canceled.get()
        fun mayRetireAa() = stillAdmitted() && attempt.retirementAdmission() && !attempt.canceled.get()
        fun mayBootstrap() = ownership.canBootstrap(attempt.token) && stillAdmitted()
        try {
            attempt.sessionLease.onProtectionLost {
                attempt.canceled.set(true)
                com.openautolink.app.voice.ProjectionVoiceAssistantRouter.clear(attempt)
                if (attempt.aaRetirementMayHaveBegun) attempt.cancelRetainedHost()
                attempt.sessionLease.revokeCapture()
                attempt.runtime?.cancel()
                interrupter.execute { runCatching { attempt.runtime?.close() } }
            }
            // OS acceptance is not promotion. Never retire AA/bootstrap transport unprotected.
            attempt.sessionLease.awaitReady()
            // Return means real stop completion, never an IDLE snapshot.
            if (attempt.admission != null) {
                if (!mayRetireAa()) return
                // The bridge repeats this predicate at the actual stop under AA's lifecycle mutex.
                val retired = try { checkNotNull(retireAndroidAutoIfAdmitted)(::mayRetireAa) } catch (failure: Throwable) {
                    attempt.aaRetirementMayHaveBegun = true
                    throw failure
                }
                if (!retired) return
                attempt.aaRetirementMayHaveBegun = true
            } else if (attempt.retainedClusterHost) retireAndroidAutoRetainingHost() else retireAndroidAuto()
            ownership.acknowledgeAaRetired(attempt.token)
            attempt.aaRetirementAcknowledged = true
            if (!mayBootstrap()) return
            attempt.mediaBegun = true // even partial apply owns retryable cleanup debt.
            mediaLeases.begin(attempt.context.hostMedia)
            CarPlaySessionLeases.refreshNotification()
            if (!mayBootstrap()) return
            val runtime = factory(attempt.context) { message -> record(attempt, message) }
            // Retain the exact runtime for cleanup if the factory straddled revocation, even
            // if revalidating the caller-provided admission fails with an exception.
            var mayInstall = false
            try {
                mayInstall = attempt.admission == null || mayBootstrap()
            } finally {
                if (!mayInstall) attempt.canceled.set(true)
                synchronized(lock) {
                    attempt.runtime = runtime
                    if (current === attempt && !attempt.canceled.get()) {
                        com.openautolink.app.voice.ProjectionVoiceAssistantRouter.install(attempt) {
                            val owned = synchronized(lock) { current === attempt && !attempt.canceled.get() && attempt.runtime === runtime }
                            owned && runtime.requestVoiceAssistant()
                        }
                        // A destroy/replacement may arrive while the factory is blocked. Never
                        // revive its original target when installing this exact runtime.
                        attempt.initialSurface?.takeIf { it !== presentation }?.let(runtime::detachSurface)
                        presentation?.let(runtime::attachSurface)
                    }
                }
            }
            if (!mayBootstrap()) runtime.cancel() else runtime.run()
        } catch (failure: CarPlayConnectionFailure) {
            failedStatus = "CarPlay connection failed · reconnect or Return to Android Auto"
            synchronized(lock) {
                if (current === attempt && !attempt.canceled.get()) {
                    publish(state.copy(status = failedStatus, videoWaitActive = false,
                        failure = if (attempt.quietStartupFailure && !attempt.established) null else CarPlayFailureUi(
                        failure.kind, failure.manualPeer, failure.userGuidance +
                            if (!failure.manualPeer && failure.kind in setOf(
                                CarPlayFailureKind.RUNTIME_STARTUP_TIMEOUT,
                                CarPlayFailureKind.WIRELESS_REQUEST_TIMEOUT,
                            )) " Manual fallback is optional; inbound IPv4 may be blocked on the car AP." else "",
                    )))
                }
            }
        } catch (failure: Exception) {
            failedStatus = "CarPlay failed type=${failure.javaClass.simpleName}; check setup / reconnect"
            if (!attempt.canceled.get()) record(attempt, failedStatus)
            synchronized(lock) { if (current === attempt) publish(state.copy(videoWaitActive = false)) }
        } finally {
            // An accepted candidate may never reach the runtime factory. Revoke its untouched socket here.
            runCatching { attempt.disposePreparation?.invoke() }
            if (attempt.aaRetirementMayHaveBegun && !attempt.preserveHostOnClose.get()) attempt.cancelRetainedHost()
            try {
                finishAttempt(attempt)
                val resumeAa = synchronized(lock) {
                    current === attempt && publishFinishedAttempt(attempt,
                        if (attempt.canceled.get()) "CarPlay stopped · reconnect or Return to Android Auto" else failedStatus ?: "CarPlay ended · reconnect or Return to Android Auto",
                        allowFallback = true)
                }
                if (resumeAa) runCatching { attempt.onUnestablishedEnd?.invoke(attempt.aaRetirementAcknowledged) }
            } catch (_: Exception) {
                if (attempt.mediaBegun) attempt.context.hostMedia.record("failed", "unknown", "failed")
                // Keep exact retiring owner/runtime for a Stop retry; never admit a successor.
                synchronized(lock) { if (current === attempt) publish(state.copy(status = "CarPlay retirement failed · Stop again to retry")) }
            }
        }
    }

    /** Coordinator monitor held, after the foreground lease and any runtime actually retired. */
    private fun publishFinishedAttempt(attempt: Attempt, status: String, allowFallback: Boolean = false): Boolean {
        val yieldToAa = allowFallback && attempt.onUnestablishedEnd != null && !attempt.established && !attempt.canceled.get()
        val released = if (attempt.abandonReservation) ownership.abandonUnretiredReservation(attempt.token)
            else yieldToAa && attempt.aaRetirementAcknowledged && ownership.release(attempt.token)
        if (released) {
            token = null
            current = null
            publish(CarPlayUiState(failure = state.failure))
        } else {
            current = null
            publish(state.copy(busy = false, evidence = CarPlayEvidence(), status = status))
        }
        return released && yieldToAa
    }

    /** One retryable finalizer, including failed factory/null-runtime and partial-apply debt. */
    private fun finishAttempt(attempt: Attempt) {
        com.openautolink.app.voice.ProjectionVoiceAssistantRouter.clear(attempt)
        if (attempt.mediaBegun) attempt.context.hostMedia.record("pending", "unknown", "pending")
        if (!attempt.runtimeClosed) retirementStage(CarPlayForegroundStage.RUNTIME_CLOSE) {
            attempt.runtime?.cancel()
            attempt.runtime?.close()
            attempt.runtime?.clusterTelemetrySnapshot()?.let { cluster ->
                synchronized(lock) { if (current === attempt) publish(state.copy(cluster = cluster)) }
            }
            attempt.runtimeClosed = true
            attempt.runtime = null
        }
        if (!attempt.protectionReleased) retirementStage(CarPlayForegroundStage.PROTECTION_RELEASE) {
            attempt.sessionLease.releaseAndAwait()
            attempt.protectionReleased = true
        }
        if (attempt.mediaBegun) retirementStage(CarPlayForegroundStage.MEDIA_FINISH) {
            mediaLeases.finish(attempt.context.hostMedia)
        }
        retirementStage(CarPlayForegroundStage.OWNERSHIP_RELEASE) {
            ownership.acknowledgeCarPlayRetired(attempt.token)
        }
    }

    /** Stage failure, not arbitrary exception text, survives in the existing diagnostic export. */
    private inline fun retirementStage(stage: CarPlayForegroundStage, action: () -> Unit) {
        CarPlayForegroundReceipts.emit(stage,CarPlayForegroundStatus.REQUESTED)
        try {
            action()
            CarPlayForegroundReceipts.emit(stage,CarPlayForegroundStatus.ACKNOWLEDGED)
        } catch (failure: Exception) {
            CarPlayForegroundReceipts.emit(stage,CarPlayForegroundStatus.FAILED)
            throw failure
        }
    }

    private fun record(attempt: Attempt, message: String) = synchronized(lock) {
        if (current === attempt && !attempt.canceled.get()) {
            val evidence = state.evidence.accept(message)
            attempt.established = attempt.established || evidence.runtimeAuthenticated || evidence.videoRendered
            publish(state.copy(status = message.take(220), evidence = evidence))
        }
    }
    fun attachSurface(surface: Surface) = synchronized(lock) {
        if (closed || presentation === surface) return@synchronized
        presentation = surface
        current?.takeUnless { it.canceled.get() }?.runtime?.attachSurface(surface)
        if (current?.canceled?.get() == false)
            publish(state.copy(evidence = state.evidence.copy(telemetry = null)))
    }

    fun detachSurface(surface: Surface) = synchronized(lock) {
        if (presentation !== surface) return@synchronized
        presentation = null
        current?.takeUnless { it.canceled.get() }?.runtime?.detachSurface(surface)
        if (current?.canceled?.get() == false)
            publish(state.copy(evidence = state.evidence.copy(telemetry = null)))
    }

    fun steeringMedia(index: Int): Boolean = synchronized(lock) {
        val attempt = current ?: return@synchronized false
        if (closed || attempt.canceled.get()) return@synchronized false
        attempt.runtime?.steeringMedia(index) == true
    }

    /** Called at UI sampling cadence, not from media callbacks. Exact attempt gates retirement. */
    fun refreshTelemetry() = synchronized(lock) {
        val attempt = current ?: return@synchronized
        if (attempt.canceled.get()) return@synchronized
        attempt.runtime?.clusterTelemetrySnapshot()?.let { cluster ->
            if (state.cluster != cluster) publish(state.copy(cluster = cluster))
        }
        val snapshot = attempt.runtime?.telemetrySnapshot() ?: return@synchronized
        if (state.evidence.telemetry != snapshot)
            publish(state.copy(evidence = state.evidence.copy(telemetry = snapshot)))
    }
    private fun publish(next: CarPlayUiState) { state = next; runCatching { onState(next) } }

    fun dismissFailure() = synchronized(lock) {
        if (state.failure != null) publish(state.copy(failure = null))
    }

    /** Presentation only: rejecting a fenced USB candidate must not retire a healthy owner. */
    internal fun presentFailure(failure: CarPlayFailureUi) = synchronized(lock) {
        if (!closed) publish(state.copy(failure = failure))
    }

    fun stop(preserveClusterHostForReconnect: Boolean = false) {
        if (!preserveClusterHostForReconnect && synchronized(lock) { current?.aaRetirementMayHaveBegun != false })
            cancelRetainedClusterHost()
        synchronized(lock) {
        commandEpoch++ // revoke already-queued reconnects even if no runtime exists yet.
        val attempt = current ?: return@synchronized
        com.openautolink.app.voice.ProjectionVoiceAssistantRouter.clear(attempt)
        attempt.preserveHostOnClose.set(preserveClusterHostForReconnect)
        attempt.canceled.set(true)
        attempt.sessionLease.revokeCapture()
        attempt.runtime?.cancel()
        publish(state.copy(videoWaitActive = false,
            cluster = attempt.runtime?.clusterTelemetrySnapshot() ?: state.cluster,
            status = "Stopping CarPlay; waiting for exact receiver/control retirement"))
        // Socket closure breaks blocking connect/recv. Never close/join MediaCodec on UI thread.
        interrupter.execute { runCatching { attempt.runtime?.close() } }
        // Also retries a previously failed close after the original worker returned.
        worker.execute {
            if (synchronized(lock) { current === attempt }) {
                runCatching { finishAttempt(attempt) }.onSuccess {
                    synchronized(lock) { if (current === attempt) publishFinishedAttempt(attempt, "CarPlay stopped") }
                }.onFailure {
                    if (attempt.mediaBegun) attempt.context.hostMedia.record("failed", "unknown", "failed")
                    synchronized(lock) { if (current === attempt) publish(state.copy(status = "CarPlay retirement failed · Stop again to retry")) }
                }
            }
        }
    }

    }

    fun reconnect(enabled: Boolean, factory: ((String) -> Unit) -> CarPlayRuntime) =
        reconnectWithContext(enabled) { _, report -> factory(report) }

    fun reconnectWithContext(enabled: Boolean, factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime) {
        synchronized(lock) {
            if (closed || !enabled || token == null) return
            stop(preserveClusterHostForReconnect = true)
            val requestEpoch = commandEpoch
            worker.execute {
                synchronized(lock) {
                    if (!closed && requestEpoch == commandEpoch) connectOwned(enabled, factory, true)
                }
            }
        }
    }
    internal fun reconnectFromOwnerReceipt(
        receipt: OwnerReceipt,
        admission: () -> Boolean,
        retirementAdmission: () -> Boolean,
        factory: (CarPlayAttemptContext, (String) -> Unit) -> CarPlayRuntime,
    ): Boolean = synchronized(lock) {
        if (!receipt.selected || !matches(receipt) || !admission() || !retirementAdmission()) return false
        stop(preserveClusterHostForReconnect = true)
        val requestEpoch = commandEpoch
        worker.execute {
            synchronized(lock) {
                if (!closed && requestEpoch == commandEpoch && attemptEpoch == receipt.attemptEpoch &&
                    token === receipt.lease && admission() && retirementAdmission()) {
                    connectOwned(true, factory, true, admission, retirementAdmission)
                }
            }
        }
        true
    }

    internal fun returnFromOwnerReceipt(receipt: OwnerReceipt, admission: () -> Boolean, onReturned: () -> Unit): Boolean = synchronized(lock) {
        if (!matches(receipt) || !receipt.selected || worker.isShutdown || !admission()) return@synchronized false
        returnToAndroidAuto(onReturned = onReturned)
        true
    }

    /** Ignition ends the drive, not just the receiver. Release the exact current wireless selection. */
    internal fun retireWirelessForIgnition(admission: () -> Boolean): Boolean = synchronized(lock) {
        returnFromOwnerReceipt(ownerReceipt(), admission) {}
    }

    fun returnToAndroidAuto(preserveFailure: Boolean = false, preserveClusterHostForReconnect: Boolean = false, onReturned: () -> Unit = {}) = synchronized(lock) {
        if (worker.isShutdown) return@synchronized
        val requestedLease = token
        val requestedAttempt = current
        // Automatic cable retirement releases ownership, not the user's failure receipt.
        if (!preserveFailure) dismissFailure()
        stop(preserveClusterHostForReconnect)
        worker.execute {
            val lease = synchronized(lock) {
                // A pending automatic attempt may have discarded only its reservation. Never
                // retry AA retirement on its behalf or pick up a successor's token here.
                if (token == null) {
                    if (requestedLease == null || requestedAttempt?.abandonReservation == true) onReturned()
                    return@execute
                }
                if (token !== requestedLease || requestedAttempt?.abandonReservation == true) return@execute
                checkNotNull(requestedLease)
            }
            try {
                // Also retry AA retirement if the initial handoff failed.
                if (preserveClusterHostForReconnect) retireAndroidAutoRetainingHost() else retireAndroidAuto()
                ownership.acknowledgeAaRetired(lease)
                synchronized(lock) {
                    if (current != null) return@synchronized
                    ownership.acknowledgeCarPlayRetired(lease)
                    if (ownership.release(lease)) {
                        token = null
                        publish(CarPlayUiState(failure = state.failure.takeIf { preserveFailure }))
                        onReturned()
                    }
                }
            } catch (_: Exception) {
                synchronized(lock) { publish(state.copy(status = "AA retirement failed · Return again to retry")) }
            }
        }
    }

    override fun close() = synchronized(lock) {
        if (worker.isShutdown) return@synchronized
        returnToAndroidAuto()
        closed = true // Admission stays revoked even if retirement needs an explicit close retry.
        worker.execute {
            synchronized(lock) {
                if (current == null && token == null) {
                    worker.shutdown()
                    interrupter.shutdown()
                }
            }
        }
    }
}
