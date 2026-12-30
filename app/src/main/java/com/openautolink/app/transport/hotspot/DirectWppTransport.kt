package com.openautolink.app.transport.hotspot

import com.openautolink.app.diagnostics.OalLog
import com.openautolink.app.data.WirelessPortSettings
import com.openautolink.app.transport.WppInterfacePolicy
import com.openautolink.app.transport.bluetooth.DirectWppOffer
import com.openautolink.app.transport.bluetooth.DirectWppWindow
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One selected interface, one port per bonded Bluetooth exchange, no stored client address. */
internal class DirectWppTransport(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val network: () -> WppInterfacePolicy.InterfaceIpv4?,
    private val permitted: () -> Boolean,
    private val newListener: () -> ServerSocket = ::ServerSocket,
    private val accepted: (Socket, () -> Boolean) -> Boolean,
) {
    private class Epoch(val ports: WirelessPortSettings) {
        val ready = CompletableDeferred<Boolean>()
        @Volatile var bound = false
    }
    private class Attempt(val reservation: Socket, val window: DirectWppWindow) {
        val endpoint = reservation.localSocketAddress as InetSocketAddress
        val listenerReady = CompletableDeferred<ServerSocket?>()
        // Listener publication, commit, and retirement belong to the transport lock.
        var listener: ServerSocket? = null
        var committed = false
        fun close() {
            window.revoke()
            runCatching { reservation.close() }
            runCatching { listener?.close() }
            listenerReady.complete(null)
        }
    }

    private val lock = Any()
    @Volatile private var epoch: Epoch? = null
    @Volatile private var attempt: Attempt? = null
    private var lastPort = 0

    fun start(ports: WirelessPortSettings = WirelessPortSettings(), onBound: () -> Unit = {}) {
        val next = Epoch(ports)
        synchronized(lock) {
            retireLocked()
            epoch = next
        }
        scope.launch(Dispatchers.IO) {
            val until = now() + 46_000L
            try {
                while (epoch === next && permitted() && now() < until) {
                    val link = link()
                    if (link != null) {
                        // Positive readiness for SDP, not the port advertised to the phone.
                        // Prove the selected address can bind without opening any TCP service.
                        reserve(link).close()
                        val ready = synchronized(lock) {
                            if (epoch !== next || !permitted()) false
                            else { next.bound = true; next.ready.complete(true) }
                        }
                        if (ready && epoch === next) runCatching { onBound() }
                        return@launch
                    }
                    delay(250)
                }
            } catch (_: IOException) {
                // An unavailable local bind is a readiness failure, not permission to use another interface.
            } finally { next.ready.complete(false) }
        }.invokeOnCompletion { next.ready.complete(false) }
    }

    suspend fun awaitReady(): Boolean = epoch?.ready?.await() == true

    fun prepare(peerCurrent: () -> Boolean): DirectWppOffer? = synchronized(lock) {
        val capturedEpoch = epoch ?: return null
        if (!capturedEpoch.bound || !scope.isActive || !permitted() || !peerCurrent() || attempt?.committed == true) return null
        val link = link() ?: return null
        val candidates = capturedEpoch.ports.wppTcp(link.name)
        val reservation = try {
            if (candidates != null) reserveHotspotPort(link, candidates) ?: run {
                OalLog.i("DirectWpp", "WPP_HOTSPOT_PORT_UNAVAILABLE reason=busy-or-retry-held")
                return null
            } else {
                val candidate = reserve(link)
                if (candidate.localPort != lastPort) candidate else {
                    // Keep the repeated port reserved until the kernel chooses a different one.
                    try { reserve(link) } finally { runCatching { candidate.close() } }
                }
            }
        } catch (_: IOException) { return null }
        val currentAttempt = arrayOfNulls<Attempt>(1)
        val window = DirectWppWindow(now, {
            epoch === capturedEpoch && attempt === currentAttempt[0] && scope.isActive &&
                permitted() && peerCurrent() && link() == link
        }) { address ->
            address != link.address && WppInterfacePolicy.isPeerOnSelectedSubnet(link.address, address, link.prefixLength)
        }
        val skipped = candidates?.indexOf(reservation.localPort) ?: 0
        OalLog.i("DirectWpp", "WPP_PORT_RESERVED role=wpp transport=tcp port=${reservation.localPort} skipped=$skipped")
        val next = Attempt(reservation, window)
        currentAttempt[0] = next
        attempt?.close()
        attempt = next
        lastPort = next.endpoint.port
        scope.launch(Dispatchers.IO) {
            while (isActive && next.window.canOffer()) {
                val listener = withTimeoutOrNull(POLL_MS.toLong()) { next.listenerReady.await() }
                if (listener != null) {
                    accept(next, listener, link)
                    break
                }
            }
        }.invokeOnCompletion {
            synchronized(lock) {
                if (!next.committed) retireAttemptLocked(next)
            }
        }
        DirectWppOffer(next.endpoint, window::canOffer) { open(next, candidates != null) }
    }

    private fun link(): WppInterfacePolicy.InterfaceIpv4? = network()?.takeIf { it.prefixLength in 1..30 }

    private fun reserveHotspotPort(link: WppInterfacePolicy.InterfaceIpv4, candidates: List<Int>): Socket? = synchronized(hotspotPortLock) {
        val time = now()
        hotspotPortHolds.entries.removeAll { it.value <= time }
        if (hotspotPortHolds.size >= 64) return null
        for (port in candidates) {
            val key = link.address to port
            if (key in hotspotPortHolds) continue
            val reservation = try { reserve(link, port) } catch (_: BindException) { continue }
            // Version may expose the endpoint even if Start never follows. Keep it out of
            // subsequent AA offers for its whole possible lifetime, also across AA owners.
            hotspotPortHolds[key] = time + DirectWppWindow.PREPARE_MS + DirectWppWindow.ACCEPT_MS
            return reservation
        }
        null
    }

    private fun reserve(link: WppInterfacePolicy.InterfaceIpv4, port: Int = 0): Socket {
        val address = InetSocketAddress(link.address, port)
        if (address.address !is Inet4Address || address.address.isAnyLocalAddress) {
            throw SocketException("Direct WPP requires an exact local IPv4 address")
        }
        val socket = Socket()
        try {
            // A bound TCP client socket owns the port without putting it in LISTEN.
            socket.reuseAddress = port != 0
            socket.bind(address)
            return socket
        } catch (failure: Exception) {
            runCatching { socket.close() }
            throw failure
        }
    }

    private fun open(candidate: Attempt, fixedHotspot: Boolean): Boolean = synchronized(lock) {
        if (attempt !== candidate || !candidate.window.open()) return false
        var opened = false
        try {
            // Java cannot promote the bound Socket to a listener. Rebind only the
            // advertised endpoint; if somebody took it in between, fail closed.
            candidate.reservation.close()
            val listener = listen(candidate.endpoint, fixedHotspot)
            candidate.listener = listener
            OalLog.i("DirectWpp", "WPP_PORT_BOUND role=wpp transport=tcp port=${listener.localPort}")
            if (candidate.window.canOffer()) opened = candidate.listenerReady.complete(listener)
            opened
        } catch (_: IOException) {
            false
        } finally {
            if (!opened) retireAttemptLocked(candidate)
        }
    }

    private fun listen(endpoint: InetSocketAddress, fixedHotspot: Boolean): ServerSocket {
        val server = newListener()
        try {
            // SO_REUSEADDR permits restart after TIME_WAIT, not a second live listener.
            server.reuseAddress = fixedHotspot
            server.soTimeout = POLL_MS
            server.bind(endpoint, 2)
            return server
        } catch (failure: Exception) {
            runCatching { server.close() }
            throw failure
        }
    }

    private fun accept(candidate: Attempt, listener: ServerSocket, link: WppInterfacePolicy.InterfaceIpv4) {
        // One summary per actual listener; no per-poll events or phone identifiers.
        val started = now()
        var tcpAccepts = 0
        var scopeRejects = 0
        var admissionRejects = 0
        var outcome = "window_ended"
        try {
            while (candidate.window.canOffer()) {
                val socket = try { listener.accept() } catch (_: SocketTimeoutException) { continue }
                tcpAccepts++
                val host = socket.inetAddress?.hostAddress
                val claimed = synchronized(lock) {
                    if (attempt === candidate && host != null && candidate.window.take(host)) {
                        candidate.committed = true
                        true
                    } else false
                }
                if (!claimed) {
                    runCatching { socket.close() }
                    if (host == null || host == link.address ||
                        !WppInterfacePolicy.isPeerOnSelectedSubnet(link.address, host, link.prefixLength)
                    ) scopeRejects++ else admissionRejects++
                    continue
                }
                runCatching { listener.close() }
                var handedOff = false
                outcome = "handoff_not_completed"
                try {
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    handedOff = accepted(socket, candidate.window::canOffer)
                    outcome = if (handedOff) "handed_off" else "handoff_rejected"
                } finally {
                    if (!handedOff) {
                        runCatching { socket.close() }
                        synchronized(lock) {
                            retireAttemptLocked(candidate)
                        }
                    }
                }
                return
            }
        } catch (_: IOException) {
            // Expected when a newer Bluetooth receipt or shutdown closes the listener.
            outcome = if (listener.isClosed && outcome == "window_ended") "listener_closed" else "socket_io"
        } finally {
            OalLog.i("DirectWpp", "WPP_TCP_WINDOW port=${candidate.endpoint.port} " +
                "interface=${link.name} prefix=${link.prefixLength} elapsedMs=${now() - started} " +
                "tcpAccepts=$tcpAccepts scopeRejects=$scopeRejects admissionRejects=$admissionRejects outcome=$outcome")
        }
    }

    private fun retireAttemptLocked(candidate: Attempt) {
        if (attempt !== candidate) return
        candidate.close()
        attempt = null
    }

    private fun retireLocked() {
        epoch?.ready?.complete(false)
        epoch = null
        attempt?.close()
        attempt = null
    }

    fun stop() = synchronized(lock) { retireLocked() }

    private companion object {
        const val POLL_MS = 250
        val hotspotPortLock = Any()
        val hotspotPortHolds = mutableMapOf<Pair<String, Int>, Long>()
    }
}
