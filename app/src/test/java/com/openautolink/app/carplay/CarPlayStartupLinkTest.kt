package com.openautolink.app.carplay

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CarPlayStartupLinkTest {
    @Test fun exactSelectedPhoneConnectsWithoutDiscoveryOrBondEnumerationThenTransfersOnce() = runBlocking {
        val f = StartupLinkFixture()
        requireNotNull(f.open()).use { link ->
            verify(exactly = 1) { f.adapter.getRemoteDevice(StartupLinkFixture.ADDRESS) }
            verify(exactly = 1) { f.device.createRfcommSocketToServiceRecord(StartupLinkFixture.UUID) }
            verify(exactly = 1) { f.socket.connect() }
            verify(exactly = 0) { f.adapter.bondedDevices }
            verify(exactly = 0) { f.adapter.cancelDiscovery() }
            verify(exactly = 0) { f.socket.inputStream; f.socket.outputStream }
            val socket = requireNotNull(link.take(f.device))
            try {
                assertSame(f.socket, socket)
                assertNull(link.take(f.device))
                link.close()
                verify(exactly = 0) { socket.close() }
            } finally { socket.close() }
        }
        verify(exactly = 1) { f.socket.close() }
    }

    @Test fun wrongPeerCannotConsumeTheLink() = runBlocking {
        val f = StartupLinkFixture()
        val wrong = mockk<BluetoothDevice> { every { address } returns "AA:BB:CC:DD:EE:20" }
        requireNotNull(f.open()).use { link ->
            assertNull(link.take(wrong))
            verify(exactly = 0) { f.socket.close() }
            requireNotNull(link.take(f.device)).use { assertSame(f.socket, it) }
        }
    }

    @Test fun staleGenerationCannotTransferEvenToTheOriginalPeer() = runBlocking {
        val f = StartupLinkFixture()
        val current = AtomicBoolean(true)
        requireNotNull(f.open(isCurrent = current::get)).use { link ->
            current.set(false)
            assertNull(link.take(f.device))
            current.set(true)
            assertNull(link.take(f.device))
            verify(exactly = 1) { f.socket.close() }
        }
    }

    @Test fun bondLossAfterConnectRevokesThePreparedSocket() = runBlocking {
        val f = StartupLinkFixture()
        requireNotNull(f.open()).use { link ->
            every { f.device.bondState } returns BluetoothDevice.BOND_NONE
            assertNull(link.take(f.device))
            verify(exactly = 1) { f.socket.close() }
        }
    }

    @Test fun expiredLinkCannotTransferEvenBeforeTheScheduledCloseRuns() = runBlocking {
        val f = StartupLinkFixture()
        requireNotNull(f.open()).use { link ->
            f.now.addAndGet(StartupLinkFixture.LIFETIME_MS)
            assertNull(link.take(f.device))
            verify(exactly = 1) { f.socket.close() }
        }
    }

    @Test fun abandonedLinkExpiresAndClosesWithoutATake() = runBlocking {
        val f = StartupLinkFixture()
        val closed = CountDownLatch(1)
        every { f.socket.close() } answers { closed.countDown() }
        requireNotNull(f.open(readyLifetimeMs = 100)).use { link ->
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            assertNull(link.take(f.device))
            verify(exactly = 1) { f.socket.close() }
        }
    }

    @Test fun ownerCanRevokeAnUnconsumedLinkIdempotently() = runBlocking {
        val f = StartupLinkFixture()
        requireNotNull(f.open()).use { link ->
            link.close()
            link.close()
            assertNull(link.take(f.device))
            verify(exactly = 1) { f.socket.close() }
        }
    }

    @Test fun cancellationClosesTheExactSocketWhileConnectIsBlocked() = runBlocking {
        val f = StartupLinkFixture()
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val exited = CountDownLatch(1)
        every { f.socket.connect() } answers {
            entered.countDown()
            try {
                assertTrue("Only closing this socket should unblock connect", closed.await(5, TimeUnit.SECONDS))
                throw IOException("fixture socket closed")
            } finally { exited.countDown() }
        }
        every { f.socket.close() } answers { closed.countDown() }
        val attempt = async(start = CoroutineStart.UNDISPATCHED) { f.open() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            attempt.cancelAndJoin()
            assertTrue(attempt.isCancelled)
            assertTrue(exited.await(5, TimeUnit.SECONDS))
            verify(exactly = 1) { f.socket.close() }
        } finally { attempt.cancelAndJoin() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun connectionTimeoutClosesTheBlockedSocketAndReturnsNoLink() = runTest {
        val f = StartupLinkFixture()
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val exited = CountDownLatch(1)
        every { f.socket.connect() } answers {
            entered.countDown()
            try {
                check(closed.await(5, TimeUnit.SECONDS))
                throw IOException("fixture socket closed")
            } finally { exited.countDown() }
        }
        every { f.socket.close() } answers { closed.countDown() }
        val attempt = async(start = CoroutineStart.UNDISPATCHED) { f.open(connectTimeoutMs = 1000) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            advanceTimeBy(1000)
            runCurrent()
            assertNull(attempt.await())
            assertTrue(exited.await(5, TimeUnit.SECONDS))
            verify(exactly = 1) { f.socket.close() }
        } finally { attempt.cancelAndJoin() }
    }

    @Test fun failedConnectClosesWithoutAPreparedReceipt() = runBlocking {
        val f = StartupLinkFixture()
        every { f.socket.connect() } throws IOException("fixture failure")
        assertNull(f.open())
        verify(exactly = 1) { f.socket.close() }
    }

    @Test fun cancellationBeforeSocketCreationReturnsClosesLateSocketWithoutDialing() = runBlocking {
        val f = StartupLinkFixture()
        val creating = CountDownLatch(1)
        val creationMayFinish = CountDownLatch(1)
        val closed = CountDownLatch(1)
        every { f.device.createRfcommSocketToServiceRecord(StartupLinkFixture.UUID) } answers {
            creating.countDown()
            assertTrue(creationMayFinish.await(5, TimeUnit.SECONDS))
            f.socket
        }
        every { f.socket.close() } answers { closed.countDown() }
        val attempt = async(start = CoroutineStart.UNDISPATCHED) { f.open() }
        try {
            assertTrue(creating.await(5, TimeUnit.SECONDS))
            attempt.cancelAndJoin()
            creationMayFinish.countDown()
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            verify(exactly = 0) { f.socket.connect() }
            verify(exactly = 1) { f.socket.close() }
        } finally {
            creationMayFinish.countDown()
            attempt.cancelAndJoin()
        }
    }

    @Test fun revokedDuringConnectNeverPublishesTheLateConnection() = runBlocking {
        val f = StartupLinkFixture()
        val current = AtomicBoolean(true)
        every { f.socket.connect() } answers { current.set(false) }
        assertNull(f.open(isCurrent = current::get))
        verify(exactly = 1) { f.socket.connect(); f.socket.close() }
    }

    @Test fun missingBluetoothConnectPermissionPreventsAnyAdapterAccess() = runBlocking {
        val f = StartupLinkFixture()
        every { f.context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) } returns PackageManager.PERMISSION_DENIED
        assertNull(f.open())
        verify(exactly = 0) { f.context.getSystemService(BluetoothManager::class.java) }
    }

    @Test fun invalidAddressIsNotNormalizedOrDialed() = runBlocking {
        val f = StartupLinkFixture()
        val opened = CarPlayStartupLink.open(f.context, "aa:bb:cc:dd:ee:10", f.now::get,
            StartupLinkFixture.LIFETIME_MS, 5000) { true }
        assertNull(opened)
        verify(exactly = 0) { f.adapter.getRemoteDevice(any<String>()) }
    }

    @Test fun staleOrUnbondedSelectionCannotDial() = runBlocking {
        val f = StartupLinkFixture()
        assertNull(f.open(isCurrent = { false }))
        verify(exactly = 0) { f.adapter.getRemoteDevice(any<String>()) }
        every { f.device.bondState } returns BluetoothDevice.BOND_NONE
        assertNull(f.open())
        verify(exactly = 0) { f.device.createRfcommSocketToServiceRecord(any()) }
        verify(exactly = 0) { f.socket.connect() }
    }
}

internal class StartupLinkFixture {
    val context = mockk<Context>()
    val adapter = mockk<BluetoothAdapter>()
    val device = mockk<BluetoothDevice>()
    val socket = mockk<BluetoothSocket>()
    val now = AtomicLong(10000L)

    init {
        val manager = mockk<BluetoothManager>()
        every { context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) } returns PackageManager.PERMISSION_GRANTED
        every { context.getSystemService(BluetoothManager::class.java) } returns manager
        every { manager.adapter } returns adapter
        every { adapter.isEnabled } returns true
        every { adapter.getRemoteDevice(ADDRESS) } returns device
        every { device.address } returns ADDRESS
        every { device.bondState } returns BluetoothDevice.BOND_BONDED
        every { device.createRfcommSocketToServiceRecord(UUID) } returns socket
        every { socket.connect() } returns Unit
        every { socket.isConnected } returns true
        every { socket.close() } returns Unit
    }

    suspend fun open(
        readyLifetimeMs: Long = LIFETIME_MS,
        connectTimeoutMs: Long = 5000,
        isCurrent: () -> Boolean = { true },
    ) = CarPlayStartupLink.open(context, ADDRESS, now::get, readyLifetimeMs, connectTimeoutMs, isCurrent)

    companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:10"
        const val LIFETIME_MS = 30_000L
        val UUID: UUID = java.util.UUID.fromString("00000000-deca-fade-deca-deafdecacafe")
    }
}
