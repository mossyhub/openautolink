// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.carplaylab.network

import java.io.Closeable
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Collections

enum class ReceiverPortRole(val label: String, val transport: String) {
    CONTROL("control", "tcp"), EVENT("event", "tcp"), SCREEN("screen", "tcp"), TUNNEL("tunnel", "tcp"),
    BUFFERED_AUDIO("buffered-audio", "tcp"),
    TIMING("timing", "udp"), KEEPALIVE("keepalive", "udp"), AUDIO_DATA("audio-data", "udp"), AUDIO_CONTROL("audio-control", "udp"),
}

/** Address-free receipt: a configured port could not be bound, not a claim about firewall rules. */
class ReceiverPortBindException internal constructor(
    internal val role: ReceiverPortRole,
    ports: List<Int>,
    cause: BindException,
) : BindException("No CarPlay hotspot ${role.label} ${role.transport} port could be bound (${ports.joinToString(limit = 16)})") {
    init { initCause(cause) }
    val diagnostic = "CarPlay network stage=hotspot-port-unavailable role=${role.label} transport=${role.transport} candidates=${ports.joinToString(",", limit = 16)}"
}

/** One immutable port plan for one selected wireless receiver. No plan means the caller's legacy bind. */
class ReceiverPorts(
    val local: InetAddress,
    configurations: Map<ReceiverPortRole, List<Int>>,
    private val report: (String) -> Unit = {},
) {
    private val byRole = ReceiverPortRole.entries.associateWith { role ->
        val ports = configurations.getValue(role).toList()
        require(ports == listOf(0) || (ports.isNotEmpty() && ports.all { it in 1024..65535 } &&
            ports.distinct().size == ports.size)) { "Invalid ${role.label} ports" }
        Collections.unmodifiableList(ports)
    }

    init {
        require(!local.isAnyLocalAddress && !local.isMulticastAddress) { "A scoped unicast bind address is required" }
    }

    operator fun get(role: ReceiverPortRole): List<Int> = byRole.getValue(role)

    internal fun openTcp(role: ReceiverPortRole, backlog: Int): ServerSocket {
        require(role.transport == "tcp")
        // The control listener stays open, so subsequent roles skip its actual port.
        return bind(role, ::ServerSocket) { socket, endpoint ->
            // Allow an exact listener restart after its own accepted connections reach TIME_WAIT.
            // Not SO_REUSEPORT: an existing listener still prevents the exact bind.
            socket.reuseAddress = true
            socket.bind(endpoint, backlog)
        }
    }

    internal fun openUdp(role: ReceiverPortRole): DatagramSocket {
        require(role.transport == "udp")
        return bind(role, { DatagramSocket(null) }) { socket, endpoint ->
            socket.reuseAddress = false
            socket.bind(endpoint)
        }
    }

    private inline fun <T : Closeable> bind(role: ReceiverPortRole,
        create: () -> T, bind: (T, InetSocketAddress) -> Unit): T {
        var last: BindException? = null
        val candidates = this[role]
        for ((index, port) in candidates.withIndex()) {
            // This is the actual socket returned to its owner, never a check-then-bind probe.
            val socket = create()
            try {
                bind(socket, InetSocketAddress(local, port))
                val actual = when (socket) {
                    is ServerSocket -> socket.localPort
                    is DatagramSocket -> socket.localPort
                    else -> port
                }
                runCatching {
                    report("CarPlay network stage=port-bound role=${role.label} transport=${role.transport} port=$actual skipped=$index")
                }
                return socket
            } catch (failure: Exception) {
                runCatching { socket.close() }
                if (failure !is BindException) throw failure
                last = failure
            }
        }
        throw ReceiverPortBindException(role, candidates, checkNotNull(last))
    }
}
