package com.openautolink.app.ui.projection

import com.openautolink.app.transport.bluetooth.GmIgnitionEpoch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectionLaunchPolicyTest {
    private fun request(policy: ProjectionLaunchPolicy, enabled: Boolean, ready: Boolean = true,
        off: Boolean = false): List<String> {
        val events = mutableListOf<String>()
        policy.request(enabled, ready, off, { events += "aa" }, { events += "cp" }, { events += "setup" })
        return events
    }
    @Test fun configuredEnabledLaunchStartsCarPlayInsteadOfAndroidAuto() {
        assertEquals(listOf("cp"), request(ProjectionLaunchPolicy(), true))
    }
    @Test fun disabledLaunchPreservesAndroidAuto() {
        assertEquals(listOf("aa"), request(ProjectionLaunchPolicy(), false))
    }
    @Test fun recompositionDoesNotStartAnotherAttempt() {
        val policy = ProjectionLaunchPolicy()
        request(policy, true)
        assertEquals(emptyList<String>(), request(policy, true))
    }
    @Test fun incompleteSetupShowsGuidanceWithoutEitherProtocolStart() {
        assertEquals(listOf("setup"), request(ProjectionLaunchPolicy(), true, false))
    }
    @Test fun incompleteSetupDoesNotAutomaticallyRetryWhenItBecomesReady() {
        val policy = ProjectionLaunchPolicy()
        request(policy, true, false)
        assertEquals(emptyList<String>(), request(policy, true, true))
    }
    @Test fun explicitSaveSuppressesAnAutomaticLaunchStillWaitingForPreferences() {
        val policy = ProjectionLaunchPolicy()
        policy.suppress()
        assertEquals(emptyList<String>(), request(policy, true))
    }
    @Test fun ignitionOffDoesNotBootstrap() {
        assertEquals(listOf("setup"), request(ProjectionLaunchPolicy(), true, true, true))
    }

    private fun carPlayRequest(policy: ProjectionLaunchPolicy): ProjectionLaunchPolicy.CarPlayLaunch {
        var launch: ProjectionLaunchPolicy.CarPlayLaunch? = null
        policy.request(true, true, false, { error("Not AA") }, { launch = it }, { error("Not setup") })
        return checkNotNull(launch)
    }

    @Test fun blockedCarPlayLaunchWaitsForOwnerThenBecomesReadyOnce() = runTest {
        val policy = ProjectionLaunchPolicy()
        val ticket = carPlayRequest(policy)
        var inCall = true
        var starts = 0
        val ready = async { policy.awaitUnblocked(ticket, eligible = { true }, blocked = { inCall }, onReady = { starts++ }) }
        advanceTimeBy(1_000)
        assertFalse(ready.isCompleted)
        assertEquals(0, starts)
        inCall = false
        advanceTimeBy(1_000)
        assertTrue(ready.await())
        assertEquals(1, starts)
        assertTrue(request(policy, true).isEmpty())
    }

    @Test fun changedContextRevokesBlockedCarPlayLaunchWithoutWaitingForCallEnd() = runTest {
        val policy = ProjectionLaunchPolicy()
        val request = carPlayRequest(policy)
        var sameContext = true
        val ready = async { policy.awaitUnblocked(request, eligible = { sameContext }, blocked = { true }) }
        runCurrent()
        sameContext = false
        advanceTimeBy(1_000)
        assertFalse(ready.await())
    }

    @Test fun stopRevokesBlockedCarPlayLaunch() = runTest {
        val policy = ProjectionLaunchPolicy()
        val request = carPlayRequest(policy)
        val ready = async { policy.awaitUnblocked(request, eligible = { true }, blocked = { true }) }
        runCurrent()
        policy.suppress()
        advanceTimeBy(1_000)
        assertFalse(ready.await())
    }

    @Test fun offOnRoundTripCannotReviveBlockedLaunch() = runTest {
        val policy = ProjectionLaunchPolicy()
        val ticket = carPlayRequest(policy)
        var ignition = GmIgnitionEpoch().observed(4)
        val epoch = ignition.generation
        var inCall = true
        val ready = async {
            policy.awaitUnblocked(ticket, eligible = { ignition.generation == epoch }, blocked = { inCall },
                onReady = { error("An old drive may not start CarPlay") })
        }
        runCurrent()
        ignition = ignition.observed(2).observed(4)
        inCall = false
        assertFalse(ready.await())
    }

    @Test fun unbrokenCallExpiresTheSingleLaunchRequest() = runTest {
        val policy = ProjectionLaunchPolicy()
        assertFalse(policy.awaitUnblocked(carPlayRequest(policy), eligible = { true }, blocked = { true }))
        assertEquals(120_000L, currentTime)
        assertTrue(request(policy, true).isEmpty())
    }
}
