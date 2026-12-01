package com.openautolink.app.carplay

import android.bluetooth.BluetoothDevice
import android.view.Surface
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.transport.ProjectionConnectionPolicy
import com.openautolink.carplaylab.media.CarPlayDisplayPreferences
import com.shilapi.xcertplay.iap2.session.Iap2Session
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CarPlayStartupLinkRuntimeTest {
    @Test fun runtimeCancellationRevokesWithoutWaitingButCloseWaitsForSocketRetirement() = runBlocking {
        val f = StartupLinkFixture()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closing = CountDownLatch(1)
        every { f.socket.close() } answers {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            requireNotNull(f.open()).use { link ->
                f.runtime(link).use { runtime ->
                    try {
                        pool.submit { runtime.cancel() }.get(5, TimeUnit.SECONDS)
                        assertTrue(entered.await(5, TimeUnit.SECONDS))
                        assertNull(link.take(f.device))
                        val retirement = pool.submit { closing.countDown(); runtime.close() }
                        assertTrue(closing.await(5, TimeUnit.SECONDS))
                        assertThrows(TimeoutException::class.java) { retirement.get(200, TimeUnit.MILLISECONDS) }
                        release.countDown()
                        retirement.get(5, TimeUnit.SECONDS)
                    } finally { release.countDown() }
                }
            }
        } finally { pool.shutdownNow() }
        verify(exactly = 1) { f.socket.close() }
    }

    @Test fun runtimeFailureBeforeRfcommClosesUnconsumedLink() = runBlocking {
        val f = StartupLinkFixture()
        requireNotNull(f.open()).use { link ->
            f.runtime(link, admission = { false }).use { runtime ->
                val failure = runCatching { runtime.run() }.exceptionOrNull()
                assertEquals("CarPlay wireless admission revoked", failure?.message)
                verify(exactly = 1) { f.socket.close() }
                assertNull(link.take(f.device))
            }
        }
    }

    @Test fun rfcommStageAdoptsPreparedSocketIntoRuntimeRetirement() = runBlocking {
        val f = StartupLinkFixture().withStreams()
        requireNotNull(f.open()).use { link ->
            withWirelessAdmission(f) {
                f.runtime(link).use { runtime ->
                    val candidate = requireNotNull(runtime.openFirstBootstrap(f))
                    assertSame(f.socket, candidate.socket)
                    link.close()
                    assertNull(link.take(f.device))
                    verify(exactly = 0) { f.socket.close() }
                }
            }
        }
        verify(atLeast = 1) { f.socket.close() }
        verify(exactly = 1) { f.device.createRfcommSocketToServiceRecord(any()); f.socket.connect() }
        verify(exactly = 0) { f.adapter.cancelDiscovery() }
    }

    @Test fun staleSuppliedLinkFailsRfcommWithoutRedial() = runBlocking {
        val f = StartupLinkFixture()
        val current = AtomicBoolean(true)
        requireNotNull(f.open(isCurrent = current::get)).use { link ->
            current.set(false)
            withWirelessAdmission(f) {
                f.runtime(link).use { runtime ->
                    var failure: Exception? = null
                    assertNull(runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address), { true }, { failure = it }) { _, _ ->
                        fail("A stale prepared socket cannot authenticate")
                    })
                    assertEquals("Prepared CarPlay startup link unavailable", failure?.message)
                }
            }
        }
        verify(exactly = 1) { f.device.createRfcommSocketToServiceRecord(any()); f.socket.connect(); f.socket.close() }
        verify(exactly = 0) { f.adapter.cancelDiscovery() }
    }

    @Test fun noSuppliedLinkKeepsNormalRfcommDial() {
        val f = StartupLinkFixture().withStreams()
        withWirelessAdmission(f) {
            f.runtime(null).use { runtime -> assertSame(f.socket, runtime.openFirstBootstrap(f)?.socket) }
        }
        verify(exactly = 1) { f.adapter.cancelDiscovery(); f.device.createRfcommSocketToServiceRecord(any()); f.socket.connect() }
        verify(atLeast = 1) { f.socket.close() }
    }

    @Test fun provisionalPeerDenialSkipsPreparedTransferAndRetiresItBeforeDialingAllowedPeer() = runBlocking {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter).withStreams()
        val retired = AtomicBoolean()
        every { f.socket.close() } answers { retired.set(true) }
        every { next.socket.connect() } answers { assertTrue(retired.get()) }
        requireNotNull(f.open()).use { link ->
            withWirelessAdmission(f) {
                f.runtime(link, peerAdmission = { it == next.address }).use { runtime ->
                    val attempted = mutableListOf<String>()
                    runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { address, _ ->
                        attempted.add(address)
                    }
                    assertEquals(listOf(next.address), attempted)
                    verify(exactly = 0) { f.socket.inputStream; f.socket.outputStream }
                }
            }
        }
    }

    @Test fun peerRevokedDuringRawSocketCreationPreventsConnectAndRetiresBeforeFallback() {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter).withStreams()
        val retired = AtomicBoolean()
        val allowed = AtomicBoolean(true)
        every { f.device.createRfcommSocketToServiceRecord(any()) } answers { allowed.set(false); f.socket }
        every { f.socket.close() } answers { retired.set(true) }
        every { next.socket.connect() } answers { assertTrue(retired.get()) }
        withWirelessAdmission(f) {
            f.runtime(null, peerAdmission = { it != f.address || allowed.get() }).use { runtime ->
                assertNotNull(runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { address, _ ->
                    assertEquals(next.address, address)
                })
                verify(exactly = 0) { f.socket.connect(); f.socket.inputStream }
            }
        }
    }

    @Test fun peerRevokedDuringPreparedTransferCheckIsNeverAdopted() = runBlocking {
        val f = StartupLinkFixture()
        val allowed = AtomicBoolean(true)
        val checks = AtomicInteger()
        requireNotNull(f.open()).use { link ->
            every { f.device.bondState } answers {
                if (checks.incrementAndGet() == 2) allowed.set(false)
                BluetoothDevice.BOND_BONDED
            }
            withWirelessAdmission(f) {
                f.runtime(link, peerAdmission = { allowed.get() }).use { runtime ->
                    assertNull(runtime.openFirstBootstrap(f))
                    verify(exactly = 1) { f.socket.close() }
                    verify(exactly = 0) { f.socket.inputStream; f.socket.outputStream }
                }
            }
        }
    }

    @Test fun failedPreparedRejectionCloseCannotRetryAndAdvanceTheSameRuntimePlan() = runBlocking {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter)
        val current = AtomicBoolean(true)
        requireNotNull(f.open(isCurrent = current::get)).use { link ->
            current.set(false)
            every { f.socket.close() } throws IOException("close failed") andThen Unit
            withWirelessAdmission(f) {
                f.runtime(link).use { runtime ->
                    assertThrows(CarPlayStartupLink.UnacknowledgedRetirement::class.java) {
                        runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { _, _ ->
                            fail("Unretired prepared link blocks the next candidate")
                        }
                    }
                    verify(exactly = 1) { f.socket.close() }
                    verify(exactly = 0) { next.device.createRfcommSocketToServiceRecord(any()) }
                }
            }
        }
        verify(exactly = 2) { f.socket.close() }
    }

    @Test fun failedPartialStreamConstructionRetiresSocketBeforeFallback() {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter).withStreams()
        val closes = AtomicInteger()
        every { f.socket.inputStream } returns ByteArrayInputStream(byteArrayOf())
        every { f.socket.outputStream } throws IOException("partial stream construction")
        every { f.socket.close() } answers { closes.incrementAndGet(); Unit }
        every { next.socket.connect() } answers { assertTrue(closes.get() >= 2) }
        withWirelessAdmission(f) {
            f.runtime(null).use { runtime ->
                assertNotNull(runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { address, _ ->
                    assertEquals(next.address, address)
                })
            }
        }
    }

    @Test fun failedCloseStopsCandidateIterationAndExactSocketIsRetriedByRuntimeClose() {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter)
        every { f.socket.connect() } throws IOException("connect failed")
        every { f.socket.close() } throws IOException("close failed")
        withWirelessAdmission(f) {
            val runtime = f.runtime(null)
            try {
                assertThrows(IllegalStateException::class.java) {
                    runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { _, _ ->
                        fail("Failed socket cannot authenticate")
                    }
                }
                verify(exactly = 1) { f.socket.close() }
                verify(exactly = 0) { next.device.createRfcommSocketToServiceRecord(any()) }
            } finally {
                every { f.socket.close() } returns Unit
                runtime.close()
            }
        }
        verify(exactly = 2) { f.socket.close() }
    }

    @Test fun supersessionAfterStreamConstructionRetiresTheReaderWithoutOpeningIap2OrNextPeer() {
        val f = StartupLinkFixture().withStreams()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter)
        val active = AtomicBoolean(true)
        val output = ByteArrayOutputStream()
        every { f.socket.outputStream } answers { active.set(false); output }
        withWirelessAdmission(f) {
            f.runtime(null, admission = active::get).use { runtime ->
                assertThrows(IllegalStateException::class.java) {
                    runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { _, _ ->
                        fail("A superseded attempt cannot authenticate")
                    }
                }
                verify(atLeast = 1) { f.socket.close() }
                verify(exactly = 0) { next.device.createRfcommSocketToServiceRecord(any()) }
                assertEquals(0, output.size())
            }
        }
    }

    @Test fun historicalIap2EofAllowsFallbackAfterExactSessionAndSocketRetirement() {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter).withStreams()
        every { f.socket.inputStream } returns ByteArrayInputStream(byteArrayOf())
        every { f.socket.outputStream } returns ByteArrayOutputStream()
        var firstSession: Iap2Session? = null
        every { next.socket.connect() } answers {
            assertTrue(requireNotNull(firstSession).awaitClosed(1))
            verify(atLeast = 2) { f.socket.close() } // Reader's close and runtime's exact acknowledgement.
        }
        withWirelessAdmission(f) {
            f.runtime(null).use { runtime ->
                val result = runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { address, session ->
                    if (address == f.address) {
                        firstSession = session
                        val eof = assertThrows(IOException::class.java) { session.awaitReady(5_000) }
                        assertEquals("iAP2 link ended", eof.message)
                        throw eof
                    }
                }
                assertEquals(next.address, result?.address)
            }
        }
    }

    @Test fun historicalEofThrownByCloseDoesNotWaiveExactSessionAcknowledgement() {
        val f = StartupLinkFixture()
        val sessionFacade = mockk<Iap2Session>()
        every { sessionFacade.close() } throws EOFException("historical")
        every { sessionFacade.awaitClosed(any()) } returnsMany listOf(false, true)
        val candidate = OalCarPlayRuntime.BluetoothBootstrap(f.address).apply {
            socket = f.socket
            session = sessionFacade
        }
        val closeFailure = assertThrows(IllegalStateException::class.java) { candidate.close() }
        assertEquals("Bootstrap worker still alive", closeFailure.message)
        candidate.close()
        verify(exactly = 1) { f.socket.close() }
        verify(exactly = 2) { sessionFacade.awaitClosed(any()) }
    }

    @Test fun liveReaderAfterSocketCloseBlocksFallbackAndIsAcknowledgedOnRetry() {
        val f = StartupLinkFixture()
        val next = StartupLinkFixture("AA:BB:CC:DD:EE:11", f.adapter)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        var firstSession: Iap2Session? = null
        every { f.socket.outputStream } returns ByteArrayOutputStream()
        every { f.socket.inputStream } returns object : InputStream() {
            override fun read(): Int {
                reading.countDown()
                check(release.await(20, TimeUnit.SECONDS))
                return -1
            }
        }
        withWirelessAdmission(f) {
            val runtime = f.runtime(null)
            try {
                val error = assertThrows(IllegalStateException::class.java) {
                    runtime.openAuthenticatedBootstrap(f.adapter, listOf(f.address, next.address), { true }) { _, session ->
                        assertTrue(reading.await(5, TimeUnit.SECONDS))
                        firstSession = session
                        throw IOException("identification rejected")
                    }
                }
                assertEquals("CarPlay Bluetooth candidate retirement unacknowledged", error.message)
                val closeFailure = requireNotNull(error.cause)
                assertTrue((listOf(closeFailure) + closeFailure.suppressed).any { it.message == "RFCOMM reader still alive" })
                verify(exactly = 0) { next.device.createRfcommSocketToServiceRecord(any()) }
            } finally {
                release.countDown()
                runtime.close()
            }
        }
        assertTrue(requireNotNull(firstSession).awaitClosed(1))
    }

    private fun StartupLinkFixture.runtime(link: CarPlayStartupLink?, admission: () -> Boolean = { true },
        peerAdmission: (String) -> Boolean = { true }) =
        OalCarPlayRuntime(context, CarPlayRuntimeConfig(
            StartupLinkFixture.ADDRESS, "", "", false, "", "", 0, CarPlayDisplayPreferences(),
        ), mockk<Surface>(), {}, displayOfferStore = CarPlayDisplayOfferStore(), wirelessStartAdmission = admission,
            preparedStartupLink = link, wirelessPeerStartAdmission = peerAdmission)

    private fun OalCarPlayRuntime.openFirstBootstrap(f: StartupLinkFixture) =
        openAuthenticatedBootstrap(f.adapter, listOf(f.address), { true }) { _, _ -> }

    private fun StartupLinkFixture.withStreams() = apply {
        val closed = CountDownLatch(1)
        every { socket.inputStream } returns object : InputStream() {
            override fun read(): Int {
                check(closed.await(20, TimeUnit.SECONDS))
                return -1
            }
        }
        every { socket.outputStream } returns ByteArrayOutputStream()
        every { socket.close() } answers { closed.countDown() }
    }

    private fun withWirelessAdmission(f: StartupLinkFixture, block: () -> Unit) {
        val policy = ProjectionConnectionPolicy().apply { observe(wiredOnly = false) }
        val preferences = mockk<AppPreferences> { every { projectionConnectionPolicy } returns policy }
        mockkObject(AppPreferences.Companion)
        try {
            every { AppPreferences.getInstance(f.context) } returns preferences
            block()
        } finally { unmockkObject(AppPreferences.Companion) }
    }
}