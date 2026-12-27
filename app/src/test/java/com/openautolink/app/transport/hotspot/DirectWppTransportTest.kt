package com.openautolink.app.transport.hotspot

import com.openautolink.app.transport.WppInterfacePolicy.InterfaceIpv4
import com.openautolink.app.transport.bluetooth.DirectWppOffer
import com.openautolink.app.transport.bluetooth.DirectWppWindow
import java.io.IOException
import java.net.BindException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import com.openautolink.app.data.WirelessPortProfile
import com.openautolink.app.data.WirelessPortSettings
import org.junit.Test

class DirectWppTransportTest {
    @Test fun preStartDialCannotQueueWhileTheWorkerIsHeldAcrossStart() = runBlocking {
        val f = Fixture()
        val workerAtGate = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        val offer = CompletableFuture<DirectWppOffer>()
        val started = CompletableFuture<Boolean>()
        val prepareThread = Thread.currentThread()
        val firstWorkerCheck = AtomicBoolean(true)
        var early: Socket? = null
        try {
            f.ready()
            val staged = f.transport.prepare {
                if (Thread.currentThread() !== prepareThread && firstWorkerCheck.getAndSet(false)) {
                    // The worker is inside its pre-accept owner check. Start reentrantly from
                    // that check so the worker cannot dequeue a socket until Start returns.
                    workerAtGate.countDown()
                    check(releaseWorker.await(2, TimeUnit.SECONDS))
                    started.complete(offer.get(2, TimeUnit.SECONDS).openWindow())
                }
                true
            }!!
            offer.complete(staged)
            assertTrue("worker did not reach its pre-accept owner check", workerAtGate.await(2, TimeUnit.SECONDS))

            early = try { dial(staged.endpoint, "127.0.0.2") } catch (_: ConnectException) { null }
            early?.getOutputStream()?.write(11)
            releaseWorker.countDown()
            assertTrue(started.get(2, TimeUnit.SECONDS))

            if (early != null) {
                // Keep the early connection open across Start. On the old transport this
                // observes the actual early payload at handoff, not merely connect success.
                assertNull("pre-Start connection consumed the handoff", f.accepted.poll(2, TimeUnit.SECONDS))
                fail("TCP connected before Start")
            }
            f.send(staged.endpoint, "127.0.0.3", 42)
            assertEquals("127.0.0.3:42", f.accepted.poll(2, TimeUnit.SECONDS))
        } finally {
            releaseWorker.countDown()
            early?.close()
            f.close()
        }
    }

    @Test fun twoAndroidSourcesUseTheirCurrentIpAndEachGetsItsOwnPort() = runBlocking {
        val f = Fixture()
        try {
            f.ready()
            val first = f.transport.prepare { true }!!
            assertFalse(first.endpoint.address.isAnyLocalAddress)
            assertTrue(first.openWindow())
            f.send(first.endpoint, "127.0.0.2", 23)
            assertEquals("127.0.0.2:23", f.accepted.poll(2, TimeUnit.SECONDS))
            assertNull(f.transport.prepare { true })
            f.ready() // Previous native transport retired; fresh WPP owner.
            val second = f.transport.prepare { true }!!
            assertNotEquals(first.endpoint, second.endpoint)
            assertFalse(first.isCurrent())
            assertTrue(second.openWindow())
            f.send(second.endpoint, "127.0.0.3", 42)
            assertEquals("127.0.0.3:42", f.accepted.poll(2, TimeUnit.SECONDS))
        } finally { f.close() }
    }

    @Test fun changingBluetoothOwnerRetiresThePriorListeningPortBeforeNewOffer() = runBlocking {
        val f = Fixture()
        try {
            f.ready()
            val oldPeer = AtomicBoolean(true)
            val first = f.transport.prepare(oldPeer::get)!!
            assertTrue(first.openWindow())
            oldPeer.set(false)
            val second = f.transport.prepare { true }!!
            assertNotEquals(first.endpoint.port, second.endpoint.port)
            assertFalse(first.isCurrent())
            assertFalse(first.openWindow())
            assertThrows(IOException::class.java) { dial(first.endpoint, "127.0.0.2").close() }
            assertTrue(second.openWindow())
            f.send(second.endpoint, "127.0.0.3", 87)
            assertEquals("127.0.0.3:87", f.accepted.poll(2, TimeUnit.SECONDS))
        } finally { f.close() }
    }

    @Test fun stagedReservationOwnsThePortUntilExpiryOrStop() = runBlocking {
        val f = Fixture()
        try {
            f.ready()
            val expiring = f.transport.prepare { true }!!
            assertThrows(BindException::class.java) { bindExact(expiring.endpoint).close() }
            f.time.set(DirectWppWindow.PREPARE_MS)
            assertFalse(expiring.openWindow())
            withTimeout(2_000) {
                while (true) {
                    try {
                        bindExact(expiring.endpoint).close()
                        break
                    } catch (_: BindException) { delay(10) }
                }
            }

            val stopped = f.transport.prepare { true }!!
            assertThrows(BindException::class.java) { bindExact(stopped.endpoint).close() }
            f.transport.stop()
            bindExact(stopped.endpoint).close()
            assertFalse(stopped.openWindow())
        } finally { f.close() }
    }

    @Test fun losingTheAdvertisedPortAtStartFailsClosedAndASuccessorCanStart() = runBlocking {
        ServerSocket().use { rival ->
            var steal: InetSocketAddress? = null
            var failedListener: ServerSocket? = null
            val f = Fixture {
                val endpoint = steal
                if (endpoint == null) ServerSocket() else {
                    // Run a real competing bind after the reservation closes and before listen.
                    steal = null
                    rival.reuseAddress = false
                    rival.bind(endpoint)
                    ServerSocket().also { failedListener = it }
                }
            }
            try {
                f.ready()
                val first = f.transport.prepare { true }!!
                steal = first.endpoint
                assertFalse(first.openWindow())
                assertEquals(first.endpoint, rival.localSocketAddress)
                assertEquals(true, failedListener?.isClosed)
                assertFalse(first.isCurrent())
                assertFalse(first.openWindow())
                assertNull(f.accepted.poll())

                val successor = f.transport.prepare { true }!!
                assertNotEquals(first.endpoint, successor.endpoint)
                assertTrue(successor.openWindow())
                assertFalse(first.openWindow())
                f.send(successor.endpoint, "127.0.0.3", 87)
                assertEquals("127.0.0.3:87", f.accepted.poll(2, TimeUnit.SECONDS))
            } finally { f.close() }
        }
    }

    @Test fun expiredOfferAndRetiredOwnerCannotHandOffASocket() = runBlocking {
        val f = Fixture()
        try {
            f.ready()
            val first = f.transport.prepare { true }!!
            assertTrue(first.openWindow())
            f.time.set(DirectWppWindow.ACCEPT_MS + 1)
            assertFalse(first.isCurrent())
            val second = f.transport.prepare { true }!!
            f.transport.stop()
            assertFalse(second.openWindow())
            assertThrows(IOException::class.java) { dial(second.endpoint, "127.0.0.3").close() }
            assertNull(f.accepted.poll())
        } finally { f.close() }
    }

    @Test fun gmCarHotspotOffersAnEvidencedPortWithoutListeningBeforeStart() = runBlocking {
        val f = Fixture("ap_br_swlan0", "127.0.0.11")
        try {
            f.ready()
            val offer = f.transport.prepare { true }!!
            assertEquals(7000, offer.endpoint.port)
            assertThrows(IOException::class.java) { dial(offer.endpoint, "127.0.0.2").close() }
            assertTrue(offer.openWindow())
            f.send(offer.endpoint, "127.0.0.2", 42)
            assertEquals("127.0.0.2:42", f.accepted.poll(2, TimeUnit.SECONDS))
        } finally { f.close() }
    }

    @Test fun gmHotspotDoesNotStealBusyPortOrReuseSupersededOffer() = runBlocking {
        bindExact(InetSocketAddress("127.0.0.22", 7000), reuse = true).use { busy ->
            val f = Fixture("ap_br_swlan0", "127.0.0.22")
            try {
                f.ready()
                val first = f.transport.prepare { true }!!
                assertEquals(5000, first.endpoint.port)
                assertTrue(first.openWindow())
                val second = f.transport.prepare { true }!!
                assertEquals(5001, second.endpoint.port)
                assertFalse(first.isCurrent())
                assertThrows(IOException::class.java) { dial(first.endpoint, "127.0.0.2").close() }
                dial(busy.localSocketAddress as InetSocketAddress, "127.0.0.2").use { client ->
                    client.getOutputStream().write(91)
                    busy.soTimeout = 1_000
                    busy.accept().use { assertEquals(91, it.getInputStream().read()) }
                }
                assertTrue(second.openWindow())
                f.send(second.endpoint, "127.0.0.3", 42)
                assertEquals("127.0.0.3:42", f.accepted.poll(2, TimeUnit.SECONDS))
            } finally { f.close() }
        }
    }

    @Test fun gmHotspotExhaustionDoesNotOfferARandomPort() = runBlocking {
        val busy = mutableListOf<ServerSocket>()
        val f = Fixture("ap_br_swlan0", "127.0.0.13")
        try {
            for (p in listOf(7000, 5000, 5001, 6030, 6031, 1935, 30514, 30515)) {
                busy += bindExact(InetSocketAddress("127.0.0.13", p))
            }
            f.ready()
            assertNull(f.transport.prepare { true })
        } finally { f.close(); busy.forEach { it.close() } }
    }

    @Test fun retiredHotspotSessionDoesNotImmediatelyReofferTheSameEndpoint() = runBlocking {
        val first = Fixture("ap_br_swlan0", "127.0.0.14")
        val next = Fixture("ap_br_swlan0", "127.0.0.14")
        try {
            first.ready()
            val old = first.transport.prepare { true }!!
            assertEquals(7000, old.endpoint.port)
            assertTrue(old.openWindow())
            first.transport.stop()
            next.ready()
            val replacement = next.transport.prepare { true }!!
            assertEquals(5000, replacement.endpoint.port)
            assertFalse(old.isCurrent())
            assertTrue(replacement.openWindow())
            next.send(replacement.endpoint, "127.0.0.3", 42)
            assertEquals("127.0.0.3:42", next.accepted.poll(2, TimeUnit.SECONDS))
        } finally { first.close(); next.close() }
    }

    @Test fun wlan0RetainsEphemeralOffer() = runBlocking {
        assertEphemeralOffer("wlan0", "127.0.0.15")
    }

    @Test fun similarInterfaceNameDoesNotUseTheGmPortPlan() = runBlocking {
        assertEphemeralOffer("ap_br_swlan0_backup", "127.0.0.16")
    }

    private suspend fun assertEphemeralOffer(interfaceName: String, localAddress: String) {
        val f = Fixture(interfaceName, localAddress)
        try {
            f.ready()
            val offer = f.transport.prepare { true }!!
            assertFalse(offer.endpoint.port in setOf(7000, 5000, 5001, 6030, 6031, 1935, 30514, 30515))
            assertTrue(offer.openWindow())
            f.send(offer.endpoint, "127.0.0.3", 42)
            assertEquals("127.0.0.3:42", f.accepted.poll(2, TimeUnit.SECONDS))
        } finally { f.close() }
    }

    @Test fun customUsesTheNextFreePortAndNeverReoffersAHeldPort() = runBlocking {
        val f = Fixture("other-ap")
        try {
            bindExact(InetSocketAddress("127.0.0.1", 0), reuse = false).use { busy ->
                val next = ServerSocket(0, 1, busy.inetAddress).use { it.localPort }
                val custom = WirelessPortSettings(WirelessPortProfile.CUSTOM, wpp = "${busy.localPort},$next")
                f.ready(custom)
                val offer = requireNotNull(f.transport.prepare { true })
                assertEquals(next, offer.endpoint.port)
                assertTrue(offer.openWindow())
                f.ready(custom)
                assertNull(f.transport.prepare { true })
            }
        } finally { f.close() }
    }

    @Test fun dynamicSkipsTheGmPoolOnTheGmBridge() = runBlocking {
        val f = Fixture("ap_br_swlan0")
        try {
            f.ready(WirelessPortSettings(WirelessPortProfile.CUSTOM, wpp = "0"))
            val offer = requireNotNull(f.transport.prepare { true })
            assertTrue(offer.endpoint.port > 0)
            assertFalse(offer.endpoint.port in WirelessPortSettings().wppTcp("ap_br_swlan0")!!)
            assertTrue(offer.openWindow())
        } finally { f.close() }
    }

    private class Fixture(
        interfaceName: String = "test0",
        localAddress: String = "127.0.0.1",
        newListener: () -> ServerSocket = ::ServerSocket,
    ) {
        val owner = SupervisorJob()
        val time = AtomicLong()
        val accepted = LinkedBlockingQueue<String>()
        val transport = DirectWppTransport(CoroutineScope(owner + Dispatchers.IO), time::get,
            { InterfaceIpv4(interfaceName, localAddress, 8) }, { true }, newListener) { socket, current ->
            if (!current()) false else {
                socket.use {
                    it.soTimeout = 1_000
                    accepted.put("${it.inetAddress.hostAddress}:${it.getInputStream().read()}")
                }
                true
            }
        }
        suspend fun ready(ports: WirelessPortSettings = WirelessPortSettings()) {
            transport.start(ports)
            assertTrue(withTimeout(2_000) { transport.awaitReady() })
        }
        fun send(to: InetSocketAddress, from: String, value: Int) {
            dial(to, from).use { it.getOutputStream().write(value); it.getOutputStream().flush() }
        }
        fun close() { transport.stop(); owner.cancel() }
    }

    companion object {
        private fun bindExact(endpoint: InetSocketAddress, reuse: Boolean = false): ServerSocket {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = reuse
                socket.bind(endpoint)
                return socket
            } catch (e: Exception) { socket.close(); throw e }
        }

        private fun dial(to: InetSocketAddress, from: String): Socket {
            val s = Socket()
            try {
                s.soTimeout = 1_000
                s.bind(InetSocketAddress(from, 0))
                s.connect(to, 500)
                return s
            } catch (e: Exception) { s.close(); throw e }
        }
    }
}
