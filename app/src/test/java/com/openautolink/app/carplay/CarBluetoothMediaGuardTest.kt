package com.openautolink.app.carplay

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE, application = Application::class)
class CarBluetoothMediaGuardTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val adapter: BluetoothAdapter get() = app.getSystemService(BluetoothManager::class.java).adapter

    private fun proxy(connected: Boolean): BluetoothProfile = mockk {
        every { getDevicesMatchingConnectionStates(any()) } returns
            if (connected) listOf(mockk<BluetoothDevice>()) else emptyList()
    }

    private fun bluetooth(on: Boolean = true, permitted: Boolean = true, a2dp: BluetoothProfile? = null,
        avrcp: BluetoothProfile? = null) {
        if (permitted) shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        else shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(adapter).setState(if (on) BluetoothAdapter.STATE_ON else BluetoothAdapter.STATE_OFF)
        a2dp?.let { shadowOf(adapter).setProfileProxy(A2DP_SINK, it) }
        avrcp?.let { shadowOf(adapter).setProfileProxy(AVRCP_CONTROLLER, it) }
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out: $message" }
            Thread.sleep(10)
        }
    }

    @Test fun connectedA2dpSinkIsFreshPositiveEvidenceAndClosingRetiresTheProxies() {
        bluetooth(a2dp = proxy(connected = true), avrcp = proxy(connected = false))
        val changes = CopyOnWriteArrayList<CarBluetoothMediaGuard.Census>()
        val guard = CarBluetoothMediaGuard(app) { changes.add(it) }
        try {
            guard.start()
            await("census") { guard.census.mediaConnected }
            assertEquals(CarBluetoothMediaGuard.Census(a2dpSink = true, avrcpController = false), guard.census)
            assertTrue(shadowOf(adapter).hasActiveProfileProxy(A2DP_SINK))
            await("published change") { changes.lastOrNull()?.mediaConnected == true }
            assertEquals("media stage=car-bluetooth-media state=connected a2dp=connected avrcp=unknown scope=device owner=unknown",
                guard.census.receipt())
        } finally { guard.close() }
        assertFalse("a closed guard is never evidence", guard.census.mediaConnected)
        assertFalse(shadowOf(adapter).hasActiveProfileProxy(A2DP_SINK))
    }

    @Test fun avrcpControllerAloneStillControlsThePhone() {
        // Media audio OFF can leave AVRCP connected; the car can still pause the phone through it.
        bluetooth(a2dp = proxy(connected = false), avrcp = proxy(connected = true))
        val guard = CarBluetoothMediaGuard(app)
        try {
            guard.start()
            await("census") { guard.census.mediaConnected }
            assertEquals(CarBluetoothMediaGuard.Census(a2dpSink = false, avrcpController = true), guard.census)
        } finally { guard.close() }
    }

    @Test fun radioOffEmptyOrUnpermittedCensusIsNeverEvidence() {
        for ((on, permitted, connected) in listOf(Triple(false, true, true), Triple(true, true, false), Triple(true, false, true))) {
            val a2dp = proxy(connected)
            val avrcp = proxy(connected)
            bluetooth(on = on, permitted = permitted, a2dp = a2dp, avrcp = avrcp)
            val changes = CopyOnWriteArrayList<CarBluetoothMediaGuard.Census>()
            val guard = CarBluetoothMediaGuard(app) { changes.add(it) }
            try {
                guard.start()
                await("first read on=$on permitted=$permitted connected=$connected") { changes.isNotEmpty() }
                assertFalse(guard.census.mediaConnected)
                assertEquals(CarBluetoothMediaGuard.Census(), changes.single())
                if (!permitted) {
                    io.mockk.verify(exactly = 0) { a2dp.getDevicesMatchingConnectionStates(any()) }
                    io.mockk.verify(exactly = 0) { avrcp.getDevicesMatchingConnectionStates(any()) }
                }
            } finally { guard.close() }
        }
    }

    @Test fun processHoldsShareOneCensusAndTheLastCloseClearsIt() {
        bluetooth(a2dp = proxy(connected = false), avrcp = proxy(connected = true))
        val first = CopyOnWriteArrayList<String>()
        val second = CopyOnWriteArrayList<String>()
        val a = CarBluetoothMediaConflict.acquire(app) { first.add(it) }
        val b = CarBluetoothMediaConflict.acquire(app) { second.add(it) }
        val connected = "media stage=car-bluetooth-media state=connected a2dp=unknown avrcp=connected scope=device owner=unknown"
        try {
            await("both holds") { a.mediaConnected() && b.mediaConnected() }
            await("ui state") { CarBluetoothMediaConflict.state.value.mediaConnected }
            await("receipts") { connected in first && connected in second }
            a.close()
            assertFalse("a closed hold is never evidence", a.mediaConnected())
            assertTrue("the remaining hold keeps the census running", b.mediaConnected())
            assertTrue(CarBluetoothMediaConflict.state.value.mediaConnected)
            val received = first.size
            a.close()
            assertEquals("a closed hold receives nothing further", received, first.size)
        } finally { a.close(); b.close() }
        assertFalse(b.mediaConnected())
        assertFalse(CarBluetoothMediaConflict.state.value.mediaConnected)
        assertFalse(shadowOf(adapter).hasActiveProfileProxy(AVRCP_CONTROLLER))
    }

    @Test fun everyProxyHandedOverIsClosedOnceAndALateOneAtOnce() {
        bluetooth()
        val guard = CarBluetoothMediaGuard(app)
        val closed = mutableListOf<BluetoothProfile>()
        guard.retireProxy = { _, proxy -> closed.add(proxy) }
        val original = proxy(connected = true); val retry = proxy(connected = true)
        guard.listener.onServiceConnected(A2DP_SINK, original)
        // Bluetooth restart: the original drops, the retried bind hands over a second proxy, and
        // the original then reconnects by itself. Nothing is closed while the guard runs.
        guard.listener.onServiceDisconnected(A2DP_SINK)
        guard.listener.onServiceConnected(A2DP_SINK, retry)
        guard.listener.onServiceConnected(A2DP_SINK, original)
        assertTrue(closed.isEmpty())
        guard.close()
        assertEquals("each registered proxy is closed exactly once", 2, closed.size)
        assertTrue(closed.any { it === original } && closed.any { it === retry })
        val late = proxy(connected = true)
        guard.listener.onServiceConnected(AVRCP_CONTROLLER, late)
        assertTrue("a proxy that connects after close is closed at once", closed.last() === late)
        assertFalse(guard.census.mediaConnected)
    }

    @Test fun newReceiptsPassTheFailClosedExportBoundary() {
        listOf(
            CarBluetoothMediaGuard.Census().receipt(),
            CarBluetoothMediaGuard.Census(a2dpSink = true, avrcpController = true).receipt(),
            "media stage=media-command-policy command=STOP controller=car-service applied=release-local-output reason=car-bluetooth-media",
            "media stage=media-control index=2 outcome=withheld reason=car-bluetooth-media",
            "media stage=media-release-policy reason=audio-focus-loss action=pause",
            "media stage=media-release-policy reason=focus-lost-or-denied action=pause",
        ).forEach { line -> assertNotNull(line, CarPlayAudioDiagnostics.sanitize(1, line)) }
        assertNull("identity suffixes fail closed", CarPlayAudioDiagnostics.sanitize(1,
            "media stage=car-bluetooth-media state=connected a2dp=connected avrcp=connected scope=device owner=02:11:22:33:44:55"))
    }

    private companion object {
        const val A2DP_SINK = 11
        const val AVRCP_CONTROLLER = 12
    }
}
