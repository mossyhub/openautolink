// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.carplaylab.network

import com.shilapi.xcertplay.airplay.AudioStream
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class ReceiverPortsTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val peer = InetAddress.getByName("127.0.0.2")

    @Test fun controlExhaustionDoesNotUseEvenAnAvailableAuxiliaryPort() {
        ServerSocket(0, 2, local).use { unrelated ->
            val auxiliary = ServerSocket(0, 2, local).use { it.localPort }
            val plan = ReceiverPorts(local, unrelated.localPort, listOf(auxiliary), listOf(5020))
            val failure = assertThrows(ReceiverPortBindException::class.java) {
                plan.openTcp(ReceiverPortRole.CONTROL, 2).close()
            }
            assertEquals("CarPlay network stage=hotspot-port-unavailable role=control transport=tcp candidates=${unrelated.localPort}", failure.diagnostic)
            plan.openTcp(ReceiverPortRole.EVENT, 2).use { assertEquals(auxiliary, it.localPort) }
            connectAndRead(unrelated)
            unrelated.localPort
        }.let { released ->
            val plan = ReceiverPorts(local, released, listOf(if (released == 5000) 5001 else 5000), listOf(5020))
            plan.openTcp(ReceiverPortRole.CONTROL, 2).use(::connectAndRead)
        }
    }

    @Test fun udpBindsAreExclusiveAndRetryUsesARealSocket() {
        udp().use { unrelated ->
            val ports = udpPorts(2)
            val plan = ReceiverPorts(local, 7000, listOf(5000), listOf(unrelated.localPort) + ports)
            plan.openUdp(ReceiverPortRole.TIMING).use { timing ->
                plan.openUdp(ReceiverPortRole.KEEPALIVE).use { keepalive ->
                    assertEquals(ports, listOf(timing.localPort, keepalive.localPort))
                    assertFalse(timing.reuseAddress)
                    assertFalse(keepalive.reuseAddress)
                    val failure = assertThrows(ReceiverPortBindException::class.java) {
                        plan.openUdp(ReceiverPortRole.AUDIO_DATA).close()
                    }
                    assertEquals(ReceiverPortRole.AUDIO_DATA, failure.role)
                    assertTrue("transport=udp" in failure.diagnostic)
                    udp().use { sender ->
                        listOf(unrelated, timing, keepalive).forEachIndexed { index, recipient ->
                            val payload = byteArrayOf((37 + index).toByte())
                            sender.send(DatagramPacket(payload, payload.size, local, recipient.localPort))
                            recipient.soTimeout = 2_000
                            val packet = DatagramPacket(ByteArray(1), 1)
                            recipient.receive(packet)
                            assertArrayEquals(payload, packet.data)
                        }
                    }
                }
            }
            plan.openUdp(ReceiverPortRole.AUDIO_DATA).use { assertEquals(ports.first(), it.localPort) }
        }
    }

    @Test fun failureToBindAudioControlReleasesThePartiallyOpenedDataPort() {
        val available = udpPorts(1).single()
        val plan = ReceiverPorts(local, 7000, listOf(5000), listOf(available))
        val binding = CarPlaySocketBinding(local, peer, plan)
        AudioStream(ByteArray(32), socketBinding = binding).use { audio ->
            val failure = assertThrows(ReceiverPortBindException::class.java) { audio.listen(object : AudioStream.Listener {}) }
            assertEquals(ReceiverPortRole.AUDIO_CONTROL, failure.role)
            // Demand reclamation before closing the AudioStream; the failed setup must not leak.
            plan.openUdp(ReceiverPortRole.AUDIO_DATA).use { assertEquals(available, it.localPort) }
        }
    }

    @Test fun wrongAddressOrIpv6ScopeCannotUseAnotherAttemptPlan() {
        val plan = ReceiverPorts(local, 7000, listOf(5000), listOf(5020))
        assertThrows(IllegalArgumentException::class.java) { CarPlaySocketBinding(peer, local, plan) }
        val bytes = InetAddress.getByName("fe80::10").address
        val scope1 = Inet6Address.getByAddress(null, bytes, 1)
        val scope2 = Inet6Address.getByAddress(null, bytes, 2)
        val scoped = ReceiverPorts(scope1, 7000, listOf(5000), listOf(5020))
        assertThrows(IllegalArgumentException::class.java) { CarPlaySocketBinding(scope2, scope2, scoped) }
    }

    private fun connectAndRead(listener: ServerSocket) {
        listener.soTimeout = 2_000
        Socket().use { client ->
            client.connect(InetSocketAddress(local, listener.localPort), 2_000)
            listener.accept().use { accepted ->
                accepted.soTimeout = 2_000
                client.getOutputStream().write(42)
                client.shutdownOutput()
                assertEquals(42, accepted.getInputStream().read())
                assertEquals(-1, accepted.getInputStream().read())
            }
        }
    }

    private fun udp() = DatagramSocket(InetSocketAddress(local, 0))
    private fun udpPorts(count: Int): List<Int> {
        val held = List(count) { udp() }
        return try { held.map { it.localPort } } finally { held.forEach { it.close() } }
    }
}
