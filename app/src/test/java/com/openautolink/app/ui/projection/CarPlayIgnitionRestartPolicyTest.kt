package com.openautolink.app.ui.projection

import com.openautolink.app.carplay.CarPlayConnectionFailure
import com.openautolink.app.carplay.CarPlayCoordinator
import com.openautolink.app.carplay.CarPlayFailureKind
import com.openautolink.app.carplay.CarPlayOwnership
import com.openautolink.app.carplay.CarPlayRuntime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class CarPlayIgnitionRestartPolicyTest {
    @Test fun ignitionWiringReleasesWirelessSelectionBeforeEitherProtocolRearms() {
        val name = "com/openautolink/app/ui/projection/ProjectionViewModel.kt"
        val source = listOf(java.io.File("src/main/java", name), java.io.File("app/src/main/java", name))
            .single { it.isFile }.readText()
        val off = source.substringAfter("CarPlayIgnitionRestartPolicy.Action.Stop -> {")
            .substringBefore("is CarPlayIgnitionRestartPolicy.Action.Restart -> {")
        assertTrue("Ignition stop must release CarPlay selection, not just close its runtime", off.contains("retireWirelessForIgnition("))
        val wake = source.substringAfter("private suspend fun restartCarPlayAfterIgnition(")
            .substringBefore("fun stopCarPlay()")
        val wait = wake.indexOf("_carPlayState.first { !it.selected }")
        val aa = wake.indexOf("connectForWppRearm(source = \"ignition\")")
        val cp = wake.indexOf("queueWirelessCarPlay(saved, quietStartupFailure = true")
        assertTrue("AA and unowned CarPlay preparation must both follow release", wait >= 0 && aa > wait && cp > aa)
    }

    @Test fun exactReturnKeepsAaClosedUntilOldCarPlayRuntimeAndLeaseRetire() {
        val ownership = CarPlayOwnership()
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val coordinator = CarPlayCoordinator(ownership = ownership, retireAndroidAuto = {}, onState = {})
        try {
            assertTrue(coordinator.connect(true) { report ->
                object : CarPlayRuntime {
                    override fun run() {
                        report("runtime-ready")
                        started.countDown()
                        check(cancelled.await(5, TimeUnit.SECONDS))
                    }
                    override fun cancel() { cancelled.countDown() }
                    override fun close() {
                        closing.countDown()
                        check(allowClose.await(5, TimeUnit.SECONDS))
                    }
                }
            })
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val receipt = coordinator.ownerReceipt()
            assertFalse(coordinator.returnFromOwnerReceipt(receipt, admission = { false }) { returned.countDown() })
            assertEquals(1L, cancelled.count)
            assertTrue(coordinator.returnFromOwnerReceipt(receipt, admission = { true }) { returned.countDown() })
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            assertTrue(ownership.blocksAndroidAuto)
            assertEquals(1L, returned.count)
            allowClose.countDown()
            assertTrue(returned.await(5, TimeUnit.SECONDS))
            assertFalse(ownership.blocksAndroidAuto)
            assertFalse(coordinator.ownerReceipt().selected)
            assertFalse(coordinator.returnFromOwnerReceipt(receipt, admission = { true }) { fail("stale return") })
        } finally {
            allowClose.countDown()
            coordinator.close()
        }
    }
    @Test fun configuredWirelessCarPlayStartsOnWakeWithoutPreviousOwnership() {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.ignite(2, wirelessCarPlayOwned = false)
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(3, wirelessCarPlayOwned = false, wirelessCarPlayConfigured = true))
        val resume = policy.ignite(4, wirelessCarPlayOwned = false, wirelessCarPlayConfigured = true)
        assertTrue("saved wireless CarPlay should wake even when it did not own the last session", resume is CarPlayIgnitionRestartPolicy.Action.Restart)
        assertTrue(policy.isCurrent(resume as CarPlayIgnitionRestartPolicy.Action.Restart))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(5, wirelessCarPlayOwned = false, wirelessCarPlayConfigured = true))
    }

    @Test fun configuredWirelessCarPlayDoesNotOverrideExplicitStop() {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.ignite(2, wirelessCarPlayOwned = false)
        policy.cancel()
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(4, wirelessCarPlayOwned = false, wirelessCarPlayConfigured = true))
    }

    @Test fun shutdownOfSelectedWirelessCarPlayRearmsExactlyOnceAfterOn() {
        val policy = CarPlayIgnitionRestartPolicy()
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(4, wirelessCarPlayOwned = true))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.Stop, policy.ignite(2, wirelessCarPlayOwned = true))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(1, wirelessCarPlayOwned = true))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(3, wirelessCarPlayOwned = false))
        val resume = policy.ignite(4, wirelessCarPlayOwned = false) as CarPlayIgnitionRestartPolicy.Action.Restart
        assertTrue(policy.isCurrent(resume))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(5, wirelessCarPlayOwned = false))
        assertTrue(policy.finish(resume))
        assertFalse(policy.finish(resume))
    }

    @Test fun coldLaunchOrWiredStopDoesNotManufactureAFormerWirelessOwner() {
        val policy = CarPlayIgnitionRestartPolicy()
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(null, wirelessCarPlayOwned = false))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.Stop, policy.ignite(2, wirelessCarPlayOwned = false))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(4, wirelessCarPlayOwned = false))
    }

    @Test fun successivePowerOffAndExplicitStopInvalidateAlreadyQueuedResume() {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.ignite(2, wirelessCarPlayOwned = true)
        val first = policy.ignite(4, wirelessCarPlayOwned = false) as CarPlayIgnitionRestartPolicy.Action.Restart
        policy.ignite(2, wirelessCarPlayOwned = false)
        assertFalse(policy.isCurrent(first))
        val next = policy.ignite(4, wirelessCarPlayOwned = false) as CarPlayIgnitionRestartPolicy.Action.Restart
        assertNotSame(first, next)
        assertFalse(policy.finish(first))
        assertTrue(policy.isCurrent(next))
        policy.cancel()
        assertFalse(policy.isCurrent(next))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(5, wirelessCarPlayOwned = false))
    }

    @Test fun manualStopSuppressesRetainedSelectedStateUntilExplicitReconnect() {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.cancel()
        policy.ignite(2, wirelessCarPlayOwned = true)
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(4, wirelessCarPlayOwned = true))
        policy.cancel(suppressUntilRequested = false)
        policy.ignite(2, wirelessCarPlayOwned = true)
        assertTrue(policy.ignite(4, wirelessCarPlayOwned = true) is CarPlayIgnitionRestartPolicy.Action.Restart)
    }

    @Test fun returningToAndroidAutoWhileParkedClearsCarPlayResumeIntent() {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.ignite(2, wirelessCarPlayOwned = true)
        policy.cancel()
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(4, wirelessCarPlayOwned = false))
    }

    @Test fun typedWakeFailureCanFinishObservationBeforeExactRetirementAndStillRearmAa() =
        exerciseFailureBeforeRetirement(stopWhileClosing = false)

    @Test fun explicitStopWhileFailedWakeIsRetiringRevokesFallback() =
        exerciseFailureBeforeRetirement(stopWhileClosing = true)

    @Test fun automaticDualWakeFailureRetiresWithoutModalAndRearmsAndroidAuto() =
        exerciseFailureBeforeRetirement(stopWhileClosing = false, quietStartupFailure = true)

    private fun exerciseFailureBeforeRetirement(stopWhileClosing: Boolean, quietStartupFailure: Boolean = false) {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.ignite(2, wirelessCarPlayOwned = true)
        val wake = policy.ignite(4, wirelessCarPlayOwned = false) as CarPlayIgnitionRestartPolicy.Action.Restart
        val ownership = CarPlayOwnership()
        val failureShown = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val retired = CountDownLatch(1)
        val fallbackComplete = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val rearmed = AtomicBoolean()
        val coordinator = CarPlayCoordinator(
            ownership = ownership,
            retireAndroidAuto = {},
            retireAndroidAutoIfAdmitted = { admitted -> admitted() },
            onState = {
                if (it.failure != null) failureShown.countDown()
                if (!it.busy) retired.countDown()
            },
        )
        try {
            assertTrue(coordinator.connectWithContext(true, admission = { policy.isStartupCurrent(wake) },
                quietStartupFailure = quietStartupFailure,
                onUnestablishedEnd = { retired ->
                    rearmed.set(policy.isStartupCurrent(wake) && retired && !ownership.blocksAndroidAuto)
                    fallbackComplete.countDown()
                }) { _, _ ->
                object : CarPlayRuntime {
                    override fun run() { throw CarPlayConnectionFailure(CarPlayFailureKind.BOOTSTRAP_IDENTIFICATION, false) }
                    override fun cancel() = Unit
                    override fun close() {
                        closing.countDown()
                        check(allowClose.await(5, TimeUnit.SECONDS))
                    }
                }
            })
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            if (quietStartupFailure) assertEquals(1L, failureShown.count)
            else assertTrue(failureShown.await(5, TimeUnit.SECONDS))
            assertTrue(policy.finish(wake, keepStartup = true))
            assertFalse(policy.isCurrent(wake))
            assertTrue(ownership.blocksAndroidAuto)
            assertEquals(1L, fallbackComplete.count)
            if (stopWhileClosing) {
                policy.cancel()
                assertFalse(policy.isStartupCurrent(wake))
                coordinator.stop()
            }
            allowClose.countDown()
            assertTrue(retired.await(5, TimeUnit.SECONDS))
            if (stopWhileClosing) {
                assertEquals(1L, fallbackComplete.count)
                assertTrue("Stop retains protocol selection", ownership.blocksAndroidAuto)
            } else {
                assertTrue(fallbackComplete.await(5, TimeUnit.SECONDS))
                assertTrue(rearmed.get())
            }
        } finally {
            allowClose.countDown()
            coordinator.returnToAndroidAuto { returned.countDown() }
            try { assertTrue(returned.await(5, TimeUnit.SECONDS)) } finally { coordinator.close() }
        }
    }
}
