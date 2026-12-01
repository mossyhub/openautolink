package com.openautolink.app.carplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.view.Surface
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.transport.ProjectionConnectionPolicy
import com.openautolink.carplaylab.media.CarPlayDisplayPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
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
        val f = StartupLinkFixture()
        requireNotNull(f.open()).use { link ->
            withWirelessAdmission(f) {
                f.runtime(link).use { runtime ->
                    assertSame(f.socket, runtime.openRfcomm(f))
                    link.close()
                    assertNull(link.take(f.device))
                    verify(exactly = 0) { f.socket.close() }
                }
            }
        }
        verify(exactly = 1) { f.socket.close() }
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
                    val failure = runCatching { runtime.openRfcomm(f) }.exceptionOrNull()
                    assertEquals("Prepared CarPlay startup link unavailable", failure?.message)
                }
            }
        }
        verify(exactly = 1) { f.device.createRfcommSocketToServiceRecord(any()); f.socket.connect(); f.socket.close() }
        verify(exactly = 0) { f.adapter.cancelDiscovery() }
    }

    @Test fun noSuppliedLinkKeepsNormalRfcommDial() {
        val f = StartupLinkFixture()
        every { f.adapter.cancelDiscovery() } returns true
        withWirelessAdmission(f) {
            f.runtime(null).use { runtime -> assertSame(f.socket, runtime.openRfcomm(f)) }
        }
        verify(exactly = 1) { f.adapter.cancelDiscovery(); f.device.createRfcommSocketToServiceRecord(any()); f.socket.connect(); f.socket.close() }
    }

    private fun StartupLinkFixture.runtime(link: CarPlayStartupLink?, admission: () -> Boolean = { true }) =
        OalCarPlayRuntime(context, CarPlayRuntimeConfig(
            StartupLinkFixture.ADDRESS, "", "", false, "", "", 0, CarPlayDisplayPreferences(),
        ), mockk<Surface>(), {}, displayOfferStore = CarPlayDisplayOfferStore(), wirelessStartAdmission = admission,
            preparedStartupLink = link)

    private fun OalCarPlayRuntime.openRfcomm(f: StartupLinkFixture): BluetoothSocket {
        val stage = javaClass.getDeclaredMethod("openBootstrapRfcomm", BluetoothAdapter::class.java, BluetoothDevice::class.java)
            .apply { isAccessible = true }
        try { return stage.invoke(this, f.adapter, f.device) as BluetoothSocket }
        catch (failure: InvocationTargetException) { throw failure.targetException }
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
