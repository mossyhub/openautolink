// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.carplaylab.network

import com.shilapi.xcertplay.airplay.AudioStream
import com.shilapi.xcertplay.airplay.IapTunnel
import com.shilapi.xcertplay.airplay.NtpClock
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class CarPlayHotspotSocketTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val peer = InetAddress.getByName("127.0.0.2")

    @Test fun timingFallsThroughToAnOwnedUdpPortAndUnplannedTimingDoesNotUseIt() {
        DatagramSocket(InetSocketAddress(local, 0)).use { unrelated ->
            val next = udpPorts(1).single()
            val binding = plannedBinding(ReceiverPorts(local, 7000, listOf(5000), listOf(unrelated.localPort, next)))
            NtpClock(socketBinding = binding).use { planned ->
                assertEquals(next, planned.listen())
                NtpClock(socketBinding = CarPlaySocketBinding(local, peer)).use { unplanned ->
                    assertTrue(unplanned.listen() !in listOf(unrelated.localPort, next))
                }
            }
        }
    }

    @Test fun tunnelAdvertisesTheFirstBoundAuxiliaryTcpPortWithoutInheritingOtherPlans() {
        ServerSocket(0, 2, local).use { unrelated ->
            val next = tcpPorts(1).single()
            val binding = plannedBinding(ReceiverPorts(local, 7000, listOf(unrelated.localPort, next), listOf(5020)))
            IapTunnel(ByteArray(32), socketBinding = binding).use { planned ->
                val advertised = planned.listen(object : IapTunnel.Listener {})
                assertEquals(next, advertised)
                Socket().use { phone ->
                    phone.bind(InetSocketAddress(peer, 0))
                    phone.connect(InetSocketAddress(local, advertised), 2_000)
                    assertTrue(planned.awaitPeerConnection(2_000))
                }
                IapTunnel(ByteArray(32), socketBinding = CarPlaySocketBinding(local, peer)).use { unplanned ->
                    assertTrue(unplanned.listen(object : IapTunnel.Listener {}) !in listOf(unrelated.localPort, next))
                }
            }
        }
    }

    // Allow this exact owner regression to run against the pre-policy API as a behavioral RED.
    private fun plannedBinding(plan: ReceiverPorts): CarPlaySocketBinding =
        CarPlaySocketBinding::class.java.constructors.singleOrNull { it.parameterCount == 3 }
            ?.newInstance(local, peer, plan) as? CarPlaySocketBinding ?: CarPlaySocketBinding(local, peer)

    private fun udpPorts(count: Int): List<Int> {
        val sockets = List(count) { DatagramSocket(InetSocketAddress(local, 0)) }
        return try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
    }

    private fun tcpPorts(count: Int): List<Int> {
        val sockets = List(count) { ServerSocket(0, 2, local) }
        return try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
    }
}
