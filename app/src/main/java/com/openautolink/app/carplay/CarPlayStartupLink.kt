package com.openautolink.app.carplay

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import java.io.Closeable
import java.io.IOException
import java.util.UUID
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
) : Closeable {
    private val lock = Any()
    private val closeLock = Any()
    private val revoked = AtomicBoolean()
    private var socket: BluetoothSocket? = null
    private var spent = false
    private var expiresAt = 0L
    private var expiry: ScheduledFuture<*>? = null

    /** The caller becomes the sole socket owner on success. A different peer cannot consume it. */
    @Suppress("MissingPermission")
    internal fun take(device: BluetoothDevice): BluetoothSocket? {
        if (device.address != address) return null
        val bonded = device.bondState == BluetoothDevice.BOND_BONDED
        val (owned, rejected) = synchronized(lock) {
            if (spent || expiry == null || revoked.get()) return null
            val qualifies = bonded && socket?.isConnected == true && isCurrent() && elapsedRealtime() < expiresAt
            if (revoked.get()) return null
            val exact = retireLocked()
            if (qualifies) exact to null else null to exact
        }
        rejected?.closeSilently()
        return owned
    }

    /** Runtime cancel may run on the UI thread under the coordinator monitor. */
    internal fun revoke() {
        if (revoked.compareAndSet(false, true)) {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { close() }
        }
    }

    override fun close() {
        revoked.set(true)
        synchronized(closeLock) { synchronized(lock) { retireLocked() }?.closeSilently() }
    }

    private fun retireLocked(): BluetoothSocket? {
        spent = true
        expiry?.cancel(false)
        expiry = null
        return socket.also { socket = null }
    }

    private fun install(candidate: BluetoothSocket): Boolean = synchronized(lock) {
        if (spent || revoked.get()) false else { socket = candidate; true }
    }

    private fun publish(readyLifetimeMs: Long): Boolean = synchronized(lock) {
        if (spent || revoked.get() || !isCurrent()) return false
        expiresAt = elapsedRealtime() + readyLifetimeMs
        expiry = expiryWorker.schedule({ revoke() }, readyLifetimeMs, TimeUnit.MILLISECONDS)
        true
    }

    @Suppress("MissingPermission")
    private suspend fun connect(readyLifetimeMs: Long, createSocket: () -> BluetoothSocket?): CarPlayStartupLink? =
        suspendCancellableCoroutine { waiting ->
            // BluetoothSocket.connect is blocking. Closing the exact socket (not interrupting a
            // thread or changing the adapter) aborts it; install also covers cancel-before-create.
            waiting.invokeOnCancellation { revoke() }
            Dispatchers.IO.dispatch(waiting.context) {
                waiting.resumeWith(runCatching {
                    if (!waiting.isActive || !isCurrent()) return@runCatching null
                    val candidate = createSocket() ?: return@runCatching null
                    if (!install(candidate)) {
                        candidate.closeSilently()
                        return@runCatching null
                    }
                    if (!waiting.isActive || !isCurrent()) return@runCatching null
                    candidate.connect()
                    if (candidate.isConnected && publish(readyLifetimeMs)) this else null
                })
            }
        }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val READY_LIFETIME_MS = 10_000L
        private val bluetoothAddress = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
        private val iap2PhoneUuid = UUID.fromString(CARPLAY_IAP2_PHONE_UUID)
        private val expiryWorker = ScheduledThreadPoolExecutor(1) {
            Thread(it, "oal-carplay-startup-expiry").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }

        /** [isCurrent] must be safe to read from a worker. Cancel/close promptly on revocation. */
        suspend fun open(context: Context, address: String, isCurrent: () -> Boolean): CarPlayStartupLink? =
            open(context, address, SystemClock::elapsedRealtime, READY_LIFETIME_MS, CONNECT_TIMEOUT_MS, isCurrent)

        @Suppress("MissingPermission")
        internal suspend fun open(
            context: Context,
            address: String,
            elapsedRealtime: () -> Long,
            readyLifetimeMs: Long,
            connectTimeoutMs: Long,
            isCurrent: () -> Boolean,
        ): CarPlayStartupLink? {
            if (!bluetoothAddress.matches(address)) return null
            val link = CarPlayStartupLink(address, elapsedRealtime, isCurrent)
            var accepted: CarPlayStartupLink? = null
            try {
                accepted = withTimeoutOrNull(connectTimeoutMs) {
                    link.connect(readyLifetimeMs) {
                        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                            return@connect null
                        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return@connect null
                        if (!adapter.isEnabled) return@connect null
                        val device = adapter.getRemoteDevice(address)
                        if (device.address != address || device.bondState != BluetoothDevice.BOND_BONDED || !isCurrent())
                            return@connect null
                        device.createRfcommSocketToServiceRecord(iap2PhoneUuid)
                    }
                }
                return accepted
            } catch (_: IOException) {
                return null
            } catch (_: SecurityException) {
                return null
            } finally {
                // Also covers the timeout winning while the connected result is in flight.
                if (accepted == null) withContext(NonCancellable + Dispatchers.IO) { link.close() }
            }
        }

        private fun BluetoothSocket.closeSilently() { runCatching { close() } }
    }
}
