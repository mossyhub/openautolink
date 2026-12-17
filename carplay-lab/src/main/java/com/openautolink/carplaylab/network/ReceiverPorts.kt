// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.carplaylab.network

import java.io.Closeable
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Collections

internal enum class ReceiverPortRole(val label: String, val transport: String) {
    CONTROL("control", "tcp"), EVENT("event", "tcp"), SCREEN("screen", "tcp"), TUNNEL("tunnel", "tcp"),
    BUFFERED_AUDIO("buffered-audio", "tcp"),
    TIMING("timing", "udp"), KEEPALIVE("keepalive", "udp"), AUDIO_DATA("audio-data", "udp"), AUDIO_CONTROL("audio-control", "udp"),
}

/** Address-free receipt: a configured port could not be bound, not a claim about firewall rules. */
class ReceiverPortBindException internal constructor(
    internal val role: ReceiverPortRole,
    ports: List<Int>,
    cause: BindException,
) : BindException("No CarPlay hotspot ${role.label} ${role.transport} port could be bound (${ports.joinToString()})") {
    init { initCause(cause) }
    val diagnostic = "CarPlay network stage=hotspot-port-unavailable role=${role.label} transport=${role.transport} candidates=${ports.joinToString(",")}"
}

/** One immutable port plan for one selected wireless receiver. No plan means the caller's legacy bind. */
class ReceiverPorts(val local: InetAddress, val control: Int, tcp: List<Int>, udp: List<Int>) {
    val tcp: List<Int> = Collections.unmodifiableList(tcp.toList())
    val udp: List<Int> = Collections.unmodifiableList(udp.toList())
    init {
        require(!local.isAnyLocalAddress && !local.isMulticastAddress) { "A scoped unicast bind address is required" }
        require(control in 1024..65535 && control !in this.tcp)
        require(listOf(this.tcp, this.udp).all { ports ->
            ports.isNotEmpty() && ports.size <= 16 && ports.all { it in 1024..65535 } && ports.distinct().size == ports.size
        })
    }

    internal fun openTcp(role: ReceiverPortRole, backlog: Int): ServerSocket {
        require(role.transport == "tcp")
        val candidates = if (role == ReceiverPortRole.CONTROL) listOf(control) else tcp
        return bind(role, candidates, ::ServerSocket) { socket, endpoint ->
            // Allow an exact listener restart after its own accepted connections reach TIME_WAIT.
            // Not SO_REUSEPORT: an existing listener still prevents the exact bind.
            socket.reuseAddress = true
            socket.bind(endpoint, backlog)
        }
    }

    internal fun openUdp(role: ReceiverPortRole): DatagramSocket {
        require(role.transport == "udp")
        return bind(role, udp, { DatagramSocket(null) }) { socket, endpoint ->
            socket.reuseAddress = false
            socket.bind(endpoint)
        }
    }

    private inline fun <T : Closeable> bind(role: ReceiverPortRole, candidates: List<Int>,
        create: () -> T, bind: (T, InetSocketAddress) -> Unit): T {
        var last: BindException? = null
        for (port in candidates) {
            // This is the actual socket returned to its owner, never a check-then-bind probe.
            val socket = create()
            try {
                bind(socket, InetSocketAddress(local, port))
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
