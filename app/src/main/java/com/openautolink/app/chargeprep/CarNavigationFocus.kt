package com.openautolink.app.chargeprep

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.openautolink.app.diagnostics.DiagnosticLog
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Watches which app the car considers to be navigating. Every answer is optional: cars may not share it. */
internal object CarNavigationFocus {
    private const val TYPE_NAVIGATION = 1
    private const val CONNECT_TIMEOUT_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val takeovers = MutableStateFlow(0L)
    private var started = false
    @Volatile private var manager: Any? = null
    // Held so the car service connection and listener outlive this call.
    private var car: Any? = null
    private var listener: Any? = null

    val available: Boolean get() = manager != null

    fun start(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
        }
        val app = context.applicationContext
        scope.launch {
            runCatching { connect(app) }
                .onSuccess { DiagnosticLog.i("chargeprep", "navigation focus watch started") }
                .onFailure { DiagnosticLog.w("chargeprep", "navigation focus unavailable: ${it.javaClass.simpleName}") }
        }
    }

    fun mark(): Long = takeovers.value

    /** Waits for an app to take over navigation after [mark]; OAL's own cluster guidance does not count. */
    suspend fun awaitMapsAfter(mark: Long) {
        var seen = mark
        while (true) {
            seen = takeovers.first { it > seen }
            if (mapsNavigating() != false) return
        }
    }

    /** Null when the car won't say who is navigating. */
    fun mapsNavigating(): Boolean? = runCatching {
        val focus = manager ?: return null
        val owners = when (val raw = focus.javaClass.getMethod("getAppTypeOwner", Int::class.javaPrimitiveType)
            .invoke(focus, TYPE_NAVIGATION)) {
            is Collection<*> -> raw.toList()
            is Array<*> -> raw.toList()
            else -> return false
        }
        ChargePrepHandoff.MAPS_PACKAGE in owners
    }.getOrNull()

    fun onChanged(type: Int, active: Boolean) {
        if (type != TYPE_NAVIGATION) return
        DiagnosticLog.i("chargeprep", "navigation focus active=$active mapsOwner=${mapsNavigating()}")
        // Nothing in the car is giving directions any more, so the phone's must be audible.
        if (active) takeovers.value++ else ChargePrepMute.clear()
    }

    private fun connect(context: Context) {
        val carClass = Class.forName("android.car.Car")
        val connection = checkNotNull(carClass.getMethod("createCar", Context::class.java).invoke(null, context))
        val isConnected = carClass.getMethod("isConnected")
        if (isConnected.invoke(connection) != true) {
            runCatching { carClass.getMethod("connect").invoke(connection) }
            val deadline = SystemClock.elapsedRealtime() + CONNECT_TIMEOUT_MS
            while (isConnected.invoke(connection) != true && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        }
        val focus = checkNotNull(carClass.getMethod("getCarManager", String::class.java)
            .invoke(connection, carClass.getField("APP_FOCUS_SERVICE").get(null)))
        val listenerClass = Class.forName("android.car.CarAppFocusManager\$OnAppFocusChangedListener")
        val main = Handler(Looper.getMainLooper())
        val proxy = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass),
            InvocationHandler { self, method, args ->
                when (method.name) {
                    "onAppFocusChanged" -> {
                        // The last two arguments are the type and state on every platform version.
                        val active = args[args.size - 1] as Boolean
                        val type = args[args.size - 2] as Int
                        main.post { onChanged(type, active) }
                        null
                    }
                    "hashCode" -> System.identityHashCode(self)
                    "equals" -> self === args?.firstOrNull()
                    "toString" -> "CarNavigationFocus"
                    else -> null
                }
            })
        focus.javaClass.getMethod("addFocusListener", listenerClass, Int::class.javaPrimitiveType)
            .invoke(focus, proxy, TYPE_NAVIGATION)
        car = connection
        listener = proxy
        manager = focus
    }

    internal fun setManagerForTest(value: Any?) { manager = value }
}
