package com.openautolink.app.session

import android.app.Application
import android.os.SystemClock
import com.openautolink.app.transport.aasdk.AasdkSession
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class SessionManagerWakeReconnectTest {
    @Test fun `return after a long background period keeps a session with recent protocol pongs despite stale video`() = runBlocking {
        val fixture = Fixture()
        fixture.pongAt(fixture.now)
        try {
            fixture.manager.markWake("activity_resume")
            fixture.settle()
            verify(exactly = 0) { fixture.session.forceReconnect(any()) }
        } finally { fixture.close() }
    }

    @Test fun `recent video still keeps the session when pongs are absent`() = runBlocking {
        val fixture = Fixture()
        field(fixture.manager, "lastVideoFrameArrivedMs", fixture.now)
        try {
            fixture.manager.markWake("activity_resume")
            fixture.settle()
            verify(exactly = 0) { fixture.session.forceReconnect(any()) }
        } finally { fixture.close() }
    }

    @Test fun `a long gap with no recent video or pong still requests reconnect`() = runBlocking {
        val fixture = Fixture()
        val reconnect = CompletableDeferred<String>()
        every { fixture.session.forceReconnect(any()) } answers { reconnect.complete(firstArg()); Unit }
        try {
            fixture.manager.markWake("screen_on")
            org.junit.Assert.assertEquals("wake gap 1m0s", withTimeout(3000) { reconnect.await() })
            verify(exactly = 1) { fixture.session.forceReconnect(any()) }
        } finally { fixture.close() }
    }

    @Test fun `short returns do not reconnect when no recent video or pong exists`() = runBlocking {
        val fixture = Fixture()
        field(fixture.manager, "lastActiveTimestamp", fixture.now - 5_000L)
        try {
            fixture.manager.markWake("activity_resume")
            fixture.settle()
            verify(exactly = 0) { fixture.session.forceReconnect(any()) }
        } finally { fixture.close() }
    }

    private inner class Fixture {
        val manager = SessionManager(CoroutineScope(Dispatchers.Unconfined + SupervisorJob()))
        val session = mockk<AasdkSession>(relaxed = true)
        val now = SystemClock.elapsedRealtime().coerceAtLeast(1L)
        init {
            field(manager, "aasdkSession", session)
            @Suppress("UNCHECKED_CAST")
            (field(manager, "_sessionState") as MutableStateFlow<SessionState>).value = SessionState.STREAMING
            field(manager, "lastActiveTimestamp", now - 60_000L)
            field(manager, "lastWakeHandledAtMs", now - 10_000L)
            field(manager, "lastVideoFrameArrivedMs", 0L)
            field(manager, "isGoingIdle", true)
        }
        fun pongAt(at: Long) { every { session.lastProtocolPongAtMs } returns at }
        suspend fun settle() {
            val scope = field(manager, "scope") as CoroutineScope
            scope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
        }
        suspend fun close() {
            val scope = field(manager, "scope") as CoroutineScope
            scope.coroutineContext[Job]!!.cancelAndJoin()
            for (name in listOf("videoDispatcher", "audioDispatcher")) {
                (field(manager, name) as ExecutorCoroutineDispatcher).close()
            }
        }
    }

    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(owner)

    private fun field(owner: Any, name: String, value: Any) {
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)
    }
}
