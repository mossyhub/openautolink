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

internal fun sharedTestPorts(local: InetAddress, tcp: List<Int>, udp: List<Int>) =
    ReceiverPorts(local, ReceiverPortRole.entries.associateWith { if (it.transport == "tcp") tcp else udp })

class ReceiverPortsTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val peer = InetAddress.getByName("127.0.0.2")

    @Test fun fixedControlDoesNotBorrowFromVideoAndAutomaticTimingStaysIndependent() {
        ServerSocket(0, 2, local).use { busy ->
            val free = ServerSocket(0, 2, local).use { it.localPort }
            val roles = ReceiverPortRole.entries.associateWith { listOf(0) }.toMutableMap()
            roles[ReceiverPortRole.CONTROL] = listOf(busy.localPort)
            roles[ReceiverPortRole.SCREEN] = listOf(busy.localPort, free)
            val receipts = mutableListOf<String>()
            val plan = ReceiverPorts(local, roles, receipts::add)
            roles.clear()
            val failure = assertThrows(ReceiverPortBindException::class.java) {
                plan.openTcp(ReceiverPortRole.CONTROL, 2).close()
            }
            assertEquals(ReceiverPortRole.CONTROL, failure.role)
            plan.openTcp(ReceiverPortRole.SCREEN, 2).use { screen ->
                assertEquals(free, screen.localPort)
                assertTrue(receipts.single().contains("role=screen transport=tcp port=$free skipped=1"))
                connectAndRead(screen)
            }
            plan.openUdp(ReceiverPortRole.TIMING).use { assertTrue(it.localPort > 0) }
        }
    }

    @Test fun busyControlFallsBackAndSessionSkipsTheActualListener() {
        ServerSocket(0, 2, local).use { busy ->
            val (second, third) = ServerSocket(0, 2, local).use { a ->
                ServerSocket(0, 2, local).use { b -> a.localPort to b.localPort }
            }
            val tcp = listOf(busy.localPort, second, third)
            val plan = sharedTestPorts(local, tcp, listOf(5020))
            plan.openTcp(ReceiverPortRole.CONTROL, 2).use { control ->
                assertEquals(second, control.localPort)
                plan.openTcp(ReceiverPortRole.EVENT, 2).use { event ->
                    assertEquals(third, event.localPort)
                    val failure = assertThrows(ReceiverPortBindException::class.java) {
                        plan.openTcp(ReceiverPortRole.CONTROL, 2).close()
                    }
                    assertTrue(failure.diagnostic.endsWith("role=control transport=tcp candidates=${tcp.joinToString(",")}"))
                    listOf(busy, control, event).forEach(::connectAndRead)
                }
            }
            busy.close()
            plan.openTcp(ReceiverPortRole.CONTROL, 2).use { assertEquals(tcp.first(), it.localPort) }
        }
    }

    @Test fun dynamicBindsRealScopedPortsForAllRoles() {
        val plan = sharedTestPorts(local, listOf(0), listOf(0))
        plan.openTcp(ReceiverPortRole.CONTROL, 2).use { control ->
            assertEquals(local, control.inetAddress)
            assertTrue(control.localPort > 0)
            plan.openTcp(ReceiverPortRole.SCREEN, 2).use { screen ->
                assertNotEquals(control.localPort, screen.localPort)
                connectAndRead(screen)
            }
        }
        plan.openUdp(ReceiverPortRole.TIMING).use {
            assertTrue(it.localPort > 0)
            assertEquals(local, it.localAddress)
        }
        assertThrows(IllegalArgumentException::class.java) { sharedTestPorts(local, listOf(0, 5000), listOf(0)) }
    }

    @Test fun udpBindsAreExclusiveAndRetryUsesARealSocket() {
        udp().use { unrelated ->
            val ports = udpPorts(2)
            val plan = sharedTestPorts(local, listOf(5000), listOf(unrelated.localPort) + ports)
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
        val plan = sharedTestPorts(local, listOf(5000), listOf(available))
        val binding = CarPlaySocketBinding(local, peer, plan)
        AudioStream(ByteArray(32), socketBinding = binding).use { audio ->
            val failure = assertThrows(ReceiverPortBindException::class.java) { audio.listen(object : AudioStream.Listener {}) }
            assertEquals(ReceiverPortRole.AUDIO_CONTROL, failure.role)
            // Demand reclamation before closing the AudioStream; the failed setup must not leak.
            plan.openUdp(ReceiverPortRole.AUDIO_DATA).use { assertEquals(available, it.localPort) }
        }
    }

    @Test fun wrongAddressOrIpv6ScopeCannotUseAnotherAttemptPlan() {
        val plan = sharedTestPorts(local, listOf(5000), listOf(5020))
        assertThrows(IllegalArgumentException::class.java) { CarPlaySocketBinding(peer, local, plan) }
        val bytes = InetAddress.getByName("fe80::10").address
        val scope1 = Inet6Address.getByAddress(null, bytes, 1)
        val scope2 = Inet6Address.getByAddress(null, bytes, 2)
        val scoped = sharedTestPorts(scope1, listOf(5000), listOf(5020))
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
