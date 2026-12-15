package com.openautolink.app.carplay

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Best-effort census of the car's OWN Bluetooth media links to any phone: A2DP sink (profile 11)
 * and AVRCP controller (profile 12).
 *
 * When CarPlay starts, the iPhone sends `disableBluetooth`, asking the head unit to drop these
 * links. Factory head units do; an ordinary app cannot. While either link stays connected, the
 * vehicle's native media stack is a second controller of the projecting phone: CarMediaService
 * source switches (STOP to the previously selected source) and the Bluetooth stack's own AVRCP
 * pauses can stop CarPlay music.
 *
 * Same evidence rules as [com.openautolink.carplaylab.telecom.HfpCallGuard]: no reflection,
 * privileged permission, profile-policy setter or device identity. Broadcasts only trigger a
 * re-read. Only a fresh, nonempty CONNECTED census is positive evidence. Empty, OFF, failed or
 * stale reads mean "not observed", never proof that the links are down.
 */
class CarBluetoothMediaGuard(
    private val context: Context,
    private val changed: (Census) -> Unit = {},
) : AutoCloseable {
    /** Identity-free. Both false means "not observed", not "disconnected". */
    data class Census(val a2dpSink: Boolean = false, val avrcpController: Boolean = false) {
        val mediaConnected: Boolean get() = a2dpSink || avrcpController
        /** Finite diagnostic receipt; never a device name, address or count. */
        fun receipt(): String = "media stage=car-bluetooth-media state=${observed(mediaConnected)} " +
            "a2dp=${observed(a2dpSink)} avrcp=${observed(avrcpController)} scope=device owner=unknown"
        private fun observed(value: Boolean) = if (value) "connected" else "unknown"
    }
    private data class Snapshot(val census: Census, val at: Long)

    private val lock = Any()
    private val revision = AtomicLong()
    private val proxies = ConcurrentHashMap<Int, BluetoothProfile>()
    // Every proxy the platform handed over, connected or not, closed once in close(). After a
    // Bluetooth restart the retried bind adds a second one while the first reconnects by itself;
    // closing either mid-session could drop the live one through the shared listener.
    private val owned = java.util.IdentityHashMap<BluetoothProfile, Int>() // Guarded by lock.
    private val bindRequested: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    @Volatile private var closed = false
    @Volatile private var started = false
    @Volatile private var snapshot = Snapshot(Census(), 0)
    private var published: Census? = null
    private var registered = false
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "carplay-bt-media-census").apply { isDaemon = true }
    }
    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val hasPermission: Boolean get() =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Fresh positive evidence only. A stale or never-read census reports nothing observed. */
    val census: Census get() {
        val read = snapshot
        return if (!closed && SystemClock.elapsedRealtime() - read.at in 0..FRESH_MS) read.census else Census()
    }

    internal val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile !in PROFILES) return
            val late = synchronized(lock) {
                if (closed) true else { owned[proxy] = profile; proxies[profile] = proxy; false }
            }
            // Never stored after close(), so it would otherwise stay registered for good.
            if (late) retireProxy(profile, proxy)
            wake()
        }
        override fun onServiceDisconnected(profile: Int) {
            if (profile !in PROFILES) return
            proxies.remove(profile)
            bindRequested.remove(profile)
            wake()
        }
    }
    /** Closes one proxy. Replaced only by tests, to observe every close. */
    internal var retireProxy: (Int, BluetoothProfile) -> Unit = { profile, proxy ->
        runCatching { adapter?.closeProfileProxy(profile, proxy) }
    }
    private val receiver = object : BroadcastReceiver() {
        // Intent state and device extras are not authority, including sender spoofing.
        override fun onReceive(context: Context?, intent: Intent?) = wake()
    }

    fun start() {
        synchronized(lock) {
            if (closed || started) return
            started = true
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(A2DP_SINK_ACTION)
                addAction(AVRCP_CONTROLLER_ACTION)
            }
            try {
                // Bluetooth is a separate privileged UID; NOT_EXPORTED can drop its broadcasts.
                if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                else context.registerReceiver(receiver, filter)
                registered = true
            } catch (_: RuntimeException) { }
        }
        bind()
        try {
            worker.scheduleWithFixedDelay({ bind(); refresh() }, 0, POLL_MS, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) { }
    }

    private fun wake() {
        revision.incrementAndGet()
        if (started && !closed) try { worker.execute { refresh() } } catch (_: RejectedExecutionException) { }
    }

    /** Retry binding after a missing startup grant or a Bluetooth restart; never prompts. */
    private fun bind() {
        if (closed || !hasPermission) return
        val radio = adapter ?: return
        for (profile in PROFILES) {
            if (proxies.containsKey(profile) || !bindRequested.add(profile)) continue
            val accepted = runCatching { radio.getProfileProxy(context, listener, profile) }.getOrDefault(false)
            if (!accepted) bindRequested.remove(profile)
        }
    }

    /** Off-main Binder work. A newer wake-up discards this read rather than publishing it. */
    fun refresh() {
        if (closed) return
        val ticket = revision.incrementAndGet()
        val startedAt = SystemClock.elapsedRealtime()
        val value = read()
        synchronized(lock) {
            if (closed || revision.get() != ticket) return
            snapshot = Snapshot(value, startedAt)
            if (published == value) return
            published = value
        }
        runCatching { changed(value) }
    }

    private fun read(): Census {
        if (!hasPermission) return Census()
        val radio = adapter ?: return Census()
        return try {
            if (radio.state != BluetoothAdapter.STATE_ON) Census()
            else Census(a2dpSink = connected(A2DP_SINK), avrcpController = connected(AVRCP_CONTROLLER))
        } catch (_: RuntimeException) { Census() }
    }

    // BLUETOOTH_CONNECT is checked by read() immediately before this census.
    @SuppressLint("MissingPermission")
    private fun connected(profile: Int): Boolean = try {
        proxies[profile]?.getDevicesMatchingConnectionStates(intArrayOf(BluetoothProfile.STATE_CONNECTED))
            ?.isNotEmpty() == true
    } catch (_: RuntimeException) { false }

    override fun close() {
        val (retired, unregister) = synchronized(lock) {
            if (closed) return
            closed = true
            snapshot = Snapshot(Census(), 0)
            proxies.clear()
            owned.toList().also { owned.clear() } to registered
        }
        if (unregister) runCatching { context.unregisterReceiver(receiver) }
        retired.forEach { (proxy, profile) -> retireProxy(profile, proxy) }
        worker.shutdownNow()
    }

    companion object {
        private const val A2DP_SINK = 11
        private const val AVRCP_CONTROLLER = 12
        private val PROFILES = intArrayOf(A2DP_SINK, AVRCP_CONTROLLER)
        private const val A2DP_SINK_ACTION = "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private const val AVRCP_CONTROLLER_ACTION = "android.bluetooth.avrcp-controller.profile.action.CONNECTION_STATE_CHANGED"
        private const val POLL_MS = 1_000L
        private const val FRESH_MS = 3_000L
    }
}

/**
 * Process owner of the session-scoped census. Each CarPlay AirPlay session holds it while a phone
 * is projecting over CarPlay audio, released with that session's metadata link; the guard runs
 * only while at least one hold is open.
 */
object CarBluetoothMediaConflict {
    private val lock = Any()
    @Volatile private var guard: CarBluetoothMediaGuard? = null
    private val holds = mutableListOf<Hold>()
    private val mutableState = MutableStateFlow(CarBluetoothMediaGuard.Census())
    /** Latest census while any CarPlay runtime holds it; cleared when the last hold closes. UI only. */
    val state: StateFlow<CarBluetoothMediaGuard.Census> = mutableState.asStateFlow()

    class Hold internal constructor(private val receipt: (String) -> Unit) : AutoCloseable {
        @Volatile internal var held = true
        /** Fresh positive evidence that the car's own Bluetooth media links are connected. */
        fun mediaConnected(): Boolean = held && guard?.census?.mediaConnected == true
        internal fun report(line: String) { if (held) runCatching { receipt(line) } }
        override fun close() = release(this)
    }

    /** [receipt] receives the current census now and every later change until the hold closes. */
    fun acquire(context: Context, receipt: (String) -> Unit = {}): Hold {
        val hold = Hold(receipt)
        var created: CarBluetoothMediaGuard? = null
        val current = synchronized(lock) {
            holds.add(hold)
            val existing = guard
            if (existing != null) existing.census
            else {
                val fresh = CarBluetoothMediaGuard(context.applicationContext) { census ->
                    created?.let { publish(it, census) }
                }
                created = fresh
                guard = fresh
                null
            }
        }
        current?.let { hold.report(it.receipt()) } // A new guard publishes its first read itself.
        created?.start()
        return hold
    }

    private fun publish(source: CarBluetoothMediaGuard, census: CarBluetoothMediaGuard.Census) {
        val targets = synchronized(lock) {
            if (guard !== source) return
            mutableState.value = census
            holds.toList()
        }
        val line = census.receipt()
        targets.forEach { it.report(line) }
    }

    private fun release(hold: Hold) {
        val retired = synchronized(lock) {
            hold.held = false
            if (!holds.remove(hold) || holds.isNotEmpty()) return
            mutableState.value = CarBluetoothMediaGuard.Census()
            guard.also { guard = null }
        }
        retired?.close()
    }
}
