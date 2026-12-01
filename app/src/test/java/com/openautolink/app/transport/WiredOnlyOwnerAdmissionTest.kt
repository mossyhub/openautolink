package com.openautolink.app.transport

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.session.SessionManager
import com.openautolink.app.session.SessionState
import com.openautolink.app.transport.aasdk.AasdkSession
import com.openautolink.app.transport.bluetooth.AaWirelessBtControl
import com.openautolink.app.transport.bluetooth.AaWirelessBtServer
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WiredOnlyOwnerAdmissionTest {
    @get:Rule val temp = org.junit.rules.TemporaryFolder()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val ownedPreferences = mutableListOf<AppPreferences>()
    private fun own(preferences: AppPreferences): AppPreferences = preferences.also(ownedPreferences::add)
    private suspend fun setup(): AppPreferences {
        val store = PreferenceDataStoreFactory.create(scope = scope,
            produceFile = { java.io.File(temp.root, "wired.preferences_pb") })
        val preferences = own(AppPreferences::class.java.getDeclaredConstructor(DataStore::class.java)
            .apply { isAccessible = true }.newInstance(store))
        val initial = awaitWhileServicingMain(scope.async {
            withTimeout(5_000) { preferences.projectionConnectionPolicy.state.first { it.loaded } }
        })
        assertFalse("A fresh preference store must publish wireless policy before Save", initial.wiredOnly)
        saveWhileServicingMain(preferences, true)
        mockkObject(AppPreferences.Companion)
        every { AppPreferences.getInstance(any()) } returns preferences
        return preferences
    }
    /** Keep the real five-second Save deadline while servicing Robolectric's paused Main queue. */
    private suspend fun saveWhileServicingMain(preferences: AppPreferences, enabled: Boolean) {
        awaitWhileServicingMain(scope.async { preferences.setWiredOnly(enabled) })
    }
    private suspend fun <T> awaitWhileServicingMain(write: Deferred<T>): T {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (!write.isCompleted && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            delay(2)
        }
        return write.await() // Preserve the actual producer exception; never substitute a loaded policy.
    }

    @Test fun mainDependentPolicyPublicationCompletesTheSamePendingDurableSave() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope,
            produceFile = { java.io.File(temp.root, "main-boundary.preferences_pb") })
        val entered = java.util.concurrent.CountDownLatch(1)
        val durable = java.util.concurrent.CountDownLatch(1)
        // Controlled OS/fixture schedule, not attribution of the historical hosted timeout.
        val mainBound = object : DataStore<Preferences> {
            override val data = kotlinx.coroutines.flow.flow {
                entered.countDown()
                withContext(Dispatchers.Main) { Unit }
                emitAll(store.data)
            }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                store.updateData(transform).also { durable.countDown() }
        }
        val preferences = own(AppPreferences::class.java.getDeclaredConstructor(DataStore::class.java)
            .apply { isAccessible = true }.newInstance(mainBound))
        val write = scope.async { preferences.setWiredOnly(true) }
        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(durable.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(preferences.projectionConnectionPolicy.state.value.loaded)
        try {
            withTimeout(50) { write.await() }
            fail("A paused Main-dependent observer cannot acknowledge the Save")
        } catch (_: TimeoutCancellationException) { }
        assertFalse(write.isCompleted)
        awaitWhileServicingMain(write)
        assertTrue(preferences.projectionConnectionPolicy.state.value.loaded)
        assertTrue(preferences.projectionConnectionPolicy.state.value.wiredOnly)
    }

    @After fun close() = runBlocking {
        try {
            for (preferences in ownedPreferences) {
                val owner = AppPreferences::class.java.getDeclaredField("connectionPolicyScope")
                    .apply { isAccessible = true }.get(preferences) as CoroutineScope
                owner.coroutineContext[Job]?.cancelAndJoin()
            }
            job.cancelAndJoin()
        } finally {
            unmockkAll()
        }
    }

    @Test fun actualAaSessionAndManagerRejectWirelessStartAndRecovery() = runBlocking {
        setup()
        val app = RuntimeEnvironment.getApplication()
        val manager = SessionManager(scope, app)
        for (mode in listOf("wpp", "hotspot")) {
            manager.start(directTransport = mode)
            assertEquals(SessionState.IDLE, manager.sessionState.value)
            val session = AasdkSession(scope, app)
            session.transportMode = mode
            session.start()
            session.forceReconnect("held old wireless recovery")
            session.dialCompanion("127.0.0.1", "02:00:00:00:00:0A")
            for (name in listOf("_tcpConnector", "_wppServer", "_usbConnectionManager")) {
                assertNull(name, session.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(session))
            }
        }
    }

    @Test fun advertiserRetirementRetainsFailedExactOwnerAndRetriesWithoutAdmission() = runBlocking {
        val preferences = setup()
        val contextField = AaWirelessBtControl.javaClass.getDeclaredField("appContext").apply { isAccessible = true }
        val serverField = AaWirelessBtControl.javaClass.getDeclaredField("btServer").apply { isAccessible = true }
        val previousContext = contextField.get(AaWirelessBtControl)
        assertNull(serverField.get(AaWirelessBtControl))
        val server = mockk<AaWirelessBtServer>(relaxed = true)
        contextField.set(AaWirelessBtControl, RuntimeEnvironment.getApplication())
        serverField.set(AaWirelessBtControl, server)
        var closeFails = true
        coEvery { server.stopAndAwait() } coAnswers { if (closeFails) error("held close failed") }
        try {
            assertNull(AaWirelessBtControl.beginHandshake())
            try {
                AaWirelessBtControl.retireForWiredOnly()
                fail("close failure must propagate")
            } catch (_: IllegalStateException) { }
            preferences.setWiredOnly(false)
            assertFalse("Failed retirement cannot let OFF reopen admission", preferences.projectionConnectionPolicy.wirelessAllowed)
            closeFails = false
            AaWirelessBtControl.retireForWiredOnly()
            preferences.projectionConnectionPolicy.retired(preferences.projectionConnectionPolicy.state.value.revision)
            assertTrue(preferences.projectionConnectionPolicy.wirelessAllowed)
            coVerify(exactly = 2) { server.stopAndAwait() }
        } finally {
            closeFails = false
            // Exact retained retirement is acknowledged even if an earlier assertion fails.
            if (!preferences.projectionConnectionPolicy.wirelessAllowed) AaWirelessBtControl.retireForWiredOnly()
            contextField.set(AaWirelessBtControl, previousContext)
        }
    }
}
