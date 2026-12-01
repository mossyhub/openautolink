package com.openautolink.app.carplay

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.openautolink.app.data.CarPlayPhoneSelectionPolicy
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val CARPLAY_IAP2_PHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"

/** A short-lived connected socket, not an iAP2 session or a projection owner. */
internal class CarPlayStartupLink private constructor(
    private val address: String,
    private val elapsedRealtime: () -> Long,
    private val isCurrent: () -> Boolean,
    private val peerAllowed: (String) -> Boolean,
) : Closeable {
    private val lock = Any()
    private val closeLock = Any()
    private val revoked = AtomicBoolean()
    private var socket: BluetoothSocket? = null
    private var creatingSocket = false
    private var spent = false
    private var expiresAt = 0L
    private var expiry: ScheduledFuture<*>? = null
    internal val peerAddress: String get() = address

    private fun admitted() = !revoked.get() && isCurrent() && peerAllowed(address) &&
        !revoked.get() && isCurrent()

    /** The caller becomes the sole socket owner on success. A different peer cannot consume it. */
    @Suppress("MissingPermission")
    internal fun take(device: BluetoothDevice, transferAllowed: () -> Boolean = { true }): BluetoothSocket? {
        if (device.address != address) return null
        val bonded = device.bondState == BluetoothDevice.BOND_BONDED
        synchronized(lock) {
            if (spent || expiry == null || revoked.get()) return null
            val qualifies = bonded && socket?.isConnected == true && elapsedRealtime() < expiresAt &&
                admitted() && transferAllowed() && !revoked.get()
            stopUseLocked()
            if (qualifies) return socket.also { socket = null }
        }
        requireRetired()
        return null
    }

    internal class UnacknowledgedRetirement(cause: Exception? = null) :
        IllegalStateException("Prepared CarPlay startup link retirement unacknowledged", cause)

    /** Runtime cancel may run on the UI thread under the coordinator monitor. */
    internal fun revoke() {
        if (revoked.compareAndSet(false, true)) {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { close() } }
        }
    }

    // ViewModel abandonment cannot throw on Main, and still retains debt for the next exact gate.
    override fun close() { acknowledgeRetirement() }

    /** Fallback and runtime close must distinguish requested cleanup from acknowledgement. */
    internal fun requireRetired() {
        val acknowledged = try { retire() } catch (failure: Exception) { throw UnacknowledgedRetirement(failure) }
        if (!acknowledged) throw UnacknowledgedRetirement()
    }

    private fun retire(): Boolean {
        revoked.set(true)
        return synchronized(closeLock) {
            val exact = synchronized(lock) {
                stopUseLocked()
                if (creatingSocket || socket != null) retirementDebt.add(this)
                socket
            }
            // Never drop or replace the exact handle when close throws.
            exact?.close()
            synchronized(lock) {
                if (exact != null) socket = null
                val acknowledged = !creatingSocket && socket == null
                if (acknowledged) retirementDebt.remove(this)
                acknowledged
            }
        }
    }

    private fun stopUseLocked() {
        spent = true
        expiry?.cancel(false)
        expiry = null
    }

    private fun createOwnedSocket(createSocket: () -> BluetoothSocket?): BluetoothSocket? {
        synchronized(lock) {
            if (spent || revoked.get()) return null
            creatingSocket = true
        }
        try {
            return createSocket().also { exact -> synchronized(lock) { socket = exact } }
        } finally {
            val retirementPending = synchronized(lock) {
                creatingSocket = false
                spent
            }
            // Cancellation/timeout can finish before the platform returns the socket.
            // Until this worker has retired the late result, no successor may dial.
            if (retirementPending) runCatching { retire() }
        }
    }

    private fun publish(readyLifetimeMs: Long): Boolean = synchronized(lock) {
        val expiration = elapsedRealtime() + readyLifetimeMs
        if (spent || !admitted() || revoked.get()) return false
        expiresAt = expiration
        expiry = expiryWorker.schedule({ revoke() }, readyLifetimeMs, TimeUnit.MILLISECONDS)
        true
    }

    @Suppress("MissingPermission")
    private suspend fun connect(readyLifetimeMs: Long, createSocket: () -> BluetoothSocket?): CarPlayStartupLink? =
        suspendCancellableCoroutine { waiting ->
            // The caller's non-cancellable retirement closes the exact socket to break connect.
            waiting.invokeOnCancellation { revoked.set(true) }
            Dispatchers.IO.dispatch(waiting.context) {
                waiting.resumeWith(runCatching {
                    if (!waiting.isActive || !admitted()) return@runCatching null
                    val candidate = createOwnedSocket(createSocket) ?: return@runCatching null
                    if (!waiting.isActive || !admitted()) return@runCatching null
                    candidate.connect()
                    if (candidate.isConnected && publish(readyLifetimeMs)) this else null
                })
            }
        }

    private data class Preparation(val link: CarPlayStartupLink?, val retirementAcknowledged: Boolean)

    companion object {
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val READY_LIFETIME_MS = 10_000L
        private const val PREPARATION_BUDGET_MS = 30_000L
        private val bluetoothAddress = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
        private val iap2PhoneUuid = UUID.fromString(CARPLAY_IAP2_PHONE_UUID)
        // Unpublished/expired links otherwise have no caller to hold them for retry.
        private val retirementDebt = ConcurrentHashMap.newKeySet<CarPlayStartupLink>()
        private val expiryWorker = ScheduledThreadPoolExecutor(1) {
            Thread(it, "oal-carplay-startup-expiry").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }

        /** Off-main: a new preparation may retry earlier debt, but never proceed past it. */
        internal fun retirePending(): Boolean {
            return retireCarPlayStartupDebt(retirementDebt) { it.acknowledgeRetirement() }
        }

        private suspend fun retireBeforePreparation(): Boolean = retirementDebt.isEmpty() ||
            withContext(Dispatchers.IO) { retirePending() }

        /** [isCurrent] must be safe to read from a worker. Cancel/close promptly on revocation. */
        suspend fun open(context: Context, address: String, isCurrent: () -> Boolean): CarPlayStartupLink? =
            open(context, address, SystemClock::elapsedRealtime, READY_LIFETIME_MS, CONNECT_TIMEOUT_MS, isCurrent)

        /** Background, nonparallel preparation. This is only socket preparation, never CarPlay proof. */
        internal suspend fun openFirst(
            context: Context,
            addresses: List<String>,
            connectTimeoutMs: Long = 8_000,
            overallBudgetMs: Long = PREPARATION_BUDGET_MS,
            elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
            peerAllowed: (String) -> Boolean = { true },
            isCurrent: () -> Boolean,
        ): CarPlayStartupLink? {
            val startedAt = elapsedRealtime()
            fun remaining() = overallBudgetMs - (elapsedRealtime() - startedAt).coerceAtLeast(0L)
            fun withinBudget() = isCurrent() && remaining() > 0L
            if (!withinBudget() || !retireBeforePreparation()) return null
            for (address in addresses.mapNotNull(CarPlayPhoneSelectionPolicy::canonical).distinct()) {
                if (!withinBudget()) return null
                if (!peerAllowed(address)) continue
                val result = prepare(context, address, elapsedRealtime, READY_LIFETIME_MS,
                    minOf(connectTimeoutMs, remaining()), peerAllowed, ::withinBudget)
                result.link?.let { return it }
                if (!result.retirementAcknowledged) return null
            }
            return null
        }

        internal suspend fun open(
            context: Context,
            address: String,
            elapsedRealtime: () -> Long,
            readyLifetimeMs: Long,
            connectTimeoutMs: Long,
            isCurrent: () -> Boolean,
        ): CarPlayStartupLink? {
            if (!bluetoothAddress.matches(address) || !isCurrent()) return null
            if (!retireBeforePreparation()) return null
            return prepare(context, address, elapsedRealtime, readyLifetimeMs, connectTimeoutMs, { true }, isCurrent).link
        }

        @Suppress("MissingPermission")
        private suspend fun prepare(
            context: Context,
            address: String,
            elapsedRealtime: () -> Long,
            readyLifetimeMs: Long,
            connectTimeoutMs: Long,
            peerAllowed: (String) -> Boolean,
            isCurrent: () -> Boolean,
        ): Preparation {
            val link = CarPlayStartupLink(address, elapsedRealtime, isCurrent, peerAllowed)
            var accepted: CarPlayStartupLink? = null
            var retired = false
            try {
                val connected = withTimeoutOrNull(connectTimeoutMs) {
                    link.connect(readyLifetimeMs) {
                        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                            return@connect null
                        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return@connect null
                        if (!adapter.isEnabled || !link.admitted()) return@connect null
                        val device = adapter.getRemoteDevice(address)
                        if (device.address != address || device.bondState != BluetoothDevice.BOND_BONDED || !link.admitted())
                            return@connect null
                        device.createRfcommSocketToServiceRecord(iap2PhoneUuid)
                    }
                }
                if (connected != null && link.admitted()) accepted = connected
            } catch (_: IOException) {
                // The exact socket, if acquired, still needs retirement.
            } catch (_: SecurityException) {
                // Permission may have been lost during preparation.
            } finally {
                // Also covers the timeout winning while the connected result is in flight.
                if (accepted == null) retired = withContext(NonCancellable + Dispatchers.IO) { link.acknowledgeRetirement() }
            }
            return Preparation(accepted, retired)
        }
    }

    private fun acknowledgeRetirement(): Boolean = try { retire() } catch (_: Exception) { false }
}

/** Use the key set's weakly consistent iterator, not Kotlin's size-then-next snapshot. */
internal fun <T> retireCarPlayStartupDebt(debt: Set<T>, acknowledge: (T) -> Boolean): Boolean {
    var acknowledged = true
    for (entry in debt) {
        if (!acknowledge(entry)) acknowledged = false
    }
    // A close can add a new pending handle during the drain. Keep the next dial blocked.
    return acknowledged && debt.isEmpty()
}
