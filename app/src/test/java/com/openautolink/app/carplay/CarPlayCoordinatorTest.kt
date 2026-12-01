package com.openautolink.app.carplay

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class CarPlayCoordinatorTest {
    @Test fun unsuccessfulAutomaticCarPlayYieldsAfterExactRuntimeClose() = exerciseAutomaticEnd(false)

    @Test fun establishedAutomaticCarPlayKeepsItsReservationAtSessionEnd() = exerciseAutomaticEnd(true)

    private fun exerciseAutomaticEnd(established: Boolean) {
        val ownership = CarPlayOwnership()
        val closing = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val settled = CountDownLatch(1)
        val fallback = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val retiredAtFallback = AtomicBoolean()
        val stillReservedAtFallback = AtomicBoolean(true)
        val coordinator = CarPlayCoordinator(
            ownership = ownership,
            retireAndroidAuto = {},
            retireAndroidAutoIfAdmitted = { admitted -> admitted() },
            onState = { if (!it.busy) settled.countDown() },
        )
        try {
            assertTrue(coordinator.connectWithContext(true, admission = { true }, onUnestablishedEnd = { aaRetired ->
                retiredAtFallback.set(aaRetired)
                stillReservedAtFallback.set(ownership.blocksAndroidAuto)
                fallback.countDown()
            }) { _, report ->
                object : CarPlayRuntime {
                    override fun run() {
                        if (established) {
                            report("media stage=video-first-frame-confirmed count=1")
                            report("media stage=session-ended")
                        }
                    }
                    override fun cancel() {}
                    override fun close() {
                        closing.countDown()
                        check(allowClose.await(5, TimeUnit.SECONDS))
                    }
                }
            })
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            assertTrue("still owns projection until close completes", ownership.blocksAndroidAuto)
            assertEquals(1L, fallback.count)
            allowClose.countDown()
            assertTrue(settled.await(5, TimeUnit.SECONDS))
            assertEquals("only an unestablished attempt should give AA back its slot", established, ownership.blocksAndroidAuto)
            if (established) {
                assertEquals(1L, fallback.count)
            } else {
                assertTrue(fallback.await(5, TimeUnit.SECONDS))
                assertTrue(retiredAtFallback.get())
                assertFalse(stillReservedAtFallback.get())
            }
        } finally {
            allowClose.countDown()
            coordinator.returnToAndroidAuto { returned.countDown() }
            try { assertTrue(returned.await(5, TimeUnit.SECONDS)) } finally { coordinator.close() }
        }
    }

    @Test fun delayedPermissionRetiresOnlyItsOriginalAaOwnerAtTheActualStopBoundary() {
        fun trySwitch(replace: Boolean) {
            val original = Any()
            val aa = java.util.concurrent.atomic.AtomicReference(original)
            val stopEntered = CountDownLatch(1)
            val allowStop = CountDownLatch(1)
            val settled = CountDownLatch(1)
            val stopped = java.util.concurrent.atomic.AtomicBoolean()
            val returned = CountDownLatch(1)
            val teardownCalls = java.util.concurrent.atomic.AtomicInteger()
            val factoryCalled = java.util.concurrent.atomic.AtomicBoolean()
            val coordinator = CarPlayCoordinator(
                ownership = CarPlayOwnership(), retireAndroidAuto = { teardownCalls.incrementAndGet() },
                retireAndroidAutoIfAdmitted = { admitted ->
                    stopEntered.countDown()
                    check(allowStop.await(5, TimeUnit.SECONDS))
                    admitted().also { if (it) stopped.set(true) }
                },
                onState = { if (!it.busy) settled.countDown() },
            )
            try {
                val receipt = coordinator.ownerReceipt()
                assertTrue(coordinator.connectFromIdleReceipt(receipt, { true }, { aa.get() === original }) { _, _ ->
                    factoryCalled.set(true)
                    object : CarPlayRuntime {
                        override fun run() = Unit
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                })
                assertTrue(stopEntered.await(5, TimeUnit.SECONDS))
                if (replace) aa.set(Any())
                allowStop.countDown()
                assertTrue(settled.await(5, TimeUnit.SECONDS))
                assertEquals("no unguarded retirement during the permission handoff", 0, teardownCalls.get())
                assertEquals(!replace, stopped.get())
                assertEquals(!replace, factoryCalled.get())
                assertFalse("an old idle receipt cannot restart after the intervening attempt", coordinator.isCurrent(receipt))
            } finally {
                allowStop.countDown()
                coordinator.returnToAndroidAuto { returned.countDown() }
                try { assertTrue("fixture must relinquish its exact claim", returned.await(5, TimeUnit.SECONDS)) }
                finally { coordinator.close() }
            }
            val diagnostic = com.shilapi.xcertplay.media.MicrophoneCaptureFence.tryDiagnostic()
            try { assertNotNull("next fixture must be able to acquire the process claim", diagnostic) }
            finally { diagnostic?.release() }
        }
        trySwitch(replace = true)
        trySwitch(replace = false)
    }

    @Test fun rejectedRetirementRevokesPreparationBeforeAnyRuntimeFactory() {
        val disposed = CountDownLatch(1)
        val factory = CountDownLatch(1)
        val coordinator = CarPlayCoordinator(
            ownership = CarPlayOwnership(), retireAndroidAuto = {},
            retireAndroidAutoIfAdmitted = { false }, onState = {},
        )
        try {
            assertTrue(coordinator.connectWithContext(true, admission = { true },
                disposePreparation = { disposed.countDown() }) { _, _ ->
                factory.countDown(); error("Unretired Android Auto cannot yield to the prepared socket")
            })
            assertTrue(disposed.await(3, TimeUnit.SECONDS))
            assertEquals(1L, factory.count)
        } finally { coordinator.close() }
    }

    @Test fun failedNewAaRetirementCannotInheritAcknowledgmentFromRetainedCarPlayToken() {
        val ownership = CarPlayOwnership()
        val settled = java.util.concurrent.LinkedBlockingQueue<CarPlayUiState>()
        val returned = CountDownLatch(1)
        val fallbackCalls = AtomicInteger()
        val refuseRetirement = AtomicBoolean(false)
        val coordinator = CarPlayCoordinator(
            ownership = ownership,
            retireAndroidAuto = {},
            retireAndroidAutoIfAdmitted = { admitted ->
                check(!refuseRetirement.get()) { "No retirement acknowledgement" }
                admitted()
            },
            onState = { if (!it.busy) settled.offer(it) },
        )
        try {
            assertTrue(coordinator.connectWithContext(true, admission = { true }) { _, report ->
                object : CarPlayRuntime {
                    override fun run() { report("media stage=video-first-frame-confirmed count=1") }
                    override fun cancel() {}
                    override fun close() {}
                }
            })
            assertTrue(checkNotNull(settled.poll(5, TimeUnit.SECONDS)).selected)
            refuseRetirement.set(true)
            assertTrue(coordinator.connectWithContext(true, admission = { true },
                onUnestablishedEnd = { fallbackCalls.incrementAndGet() }) { _, _ -> error("must not bootstrap") })
            assertTrue(checkNotNull(settled.poll(5, TimeUnit.SECONDS)).selected)
            assertTrue("failed retirement must retain the exact token", ownership.blocksAndroidAuto)
            assertEquals(0, fallbackCalls.get())
        } finally {
            coordinator.returnToAndroidAuto { returned.countDown() }
            try { assertTrue(returned.await(5, TimeUnit.SECONDS)) } finally { coordinator.close() }
        }
    }

    @Test fun admittedCallWhileForegroundReadinessIsHeldDoesNotRetireAa() =
        exerciseHeldAutomaticStart(Revocation.DURING_READINESS)

    @Test fun stopWhileForegroundReadinessIsHeldDoesNotRetireAa() =
        exerciseHeldAutomaticStart(Revocation.STOP)

    @Test fun returnWhileForegroundReadinessIsHeldDoesNotRetryAaRetirement() =
        exerciseHeldAutomaticStart(Revocation.RETURN)

    @Test fun revokedAfterAaRetirementDoesNotBootstrapCarPlay() =
        exerciseHeldAutomaticStart(Revocation.AFTER_AA_STOP)

    @Test fun currentAutomaticAttemptStillRetiresAaAndRuns() =
        exerciseHeldAutomaticStart(Revocation.NONE)

    private enum class Revocation { NONE, DURING_READINESS, STOP, RETURN, AFTER_AA_STOP }

    private fun exerciseHeldAutomaticStart(revoke: Revocation) {
        val readinessEntered = CountDownLatch(1)
        val allowReady = CountDownLatch(1)
        val settled = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val callAdmitted = AtomicBoolean()
        val guardedCalls = AtomicInteger()
        val aaRetirements = AtomicInteger()
        val factories = AtomicInteger()
        val runtimeStarts = AtomicInteger()
        val released = AtomicInteger()
        val retainedHostCanceled = AtomicInteger()
        val ownership = CarPlayOwnership()
        val coordinator = CarPlayCoordinator(
            ownership = ownership,
            retireAndroidAuto = { aaRetirements.incrementAndGet() },
            sessionLeases = CarPlaySessionLeaseSource {
                object : CarPlaySessionLease {
                    override fun awaitReady() {
                        readinessEntered.countDown()
                        check(allowReady.await(5, TimeUnit.SECONDS))
                    }
                    override fun releaseAndAwait() { released.incrementAndGet() }
                }
            },
            captureRetainedClusterHostCancellation = { { retainedHostCanceled.incrementAndGet() } },
            retireAndroidAutoIfAdmitted = { admitted ->
                guardedCalls.incrementAndGet()
                admitted().also {
                    if (it) {
                        aaRetirements.incrementAndGet()
                        if (revoke == Revocation.AFTER_AA_STOP) callAdmitted.set(true)
                    }
                }
            },
            onState = { if (!it.busy) settled.countDown() },
        )
        try {
            assertTrue(coordinator.connectWithContext(true, admission = { !callAdmitted.get() }) { _, _ ->
                factories.incrementAndGet()
                object : CarPlayRuntime {
                    override fun run() { runtimeStarts.incrementAndGet() }
                    override fun cancel() {}
                    override fun close() {}
                }
            })
            assertTrue(readinessEntered.await(5, TimeUnit.SECONDS))
            assertTrue(ownership.blocksAndroidAuto)
            assertEquals(0, aaRetirements.get())
            when (revoke) {
                Revocation.DURING_READINESS -> callAdmitted.set(true)
                Revocation.STOP -> coordinator.stop()
                Revocation.RETURN -> coordinator.returnToAndroidAuto { returned.countDown() }
                else -> Unit
            }
            allowReady.countDown()
            assertTrue(settled.await(5, TimeUnit.SECONDS))
            if (revoke == Revocation.RETURN) assertTrue(returned.await(5, TimeUnit.SECONDS))
            val expectedRetirements = if (revoke == Revocation.NONE || revoke == Revocation.AFTER_AA_STOP) 1 else 0
            val expectedStarts = if (revoke == Revocation.NONE) 1 else 0
            assertEquals("obsolete attempt must not retire AA", expectedRetirements, aaRetirements.get())
            assertEquals(expectedRetirements, guardedCalls.get())
            assertEquals(expectedStarts, factories.get())
            assertEquals(expectedStarts, runtimeStarts.get())
            assertEquals(1, released.get())
            assertEquals(expectedRetirements, retainedHostCanceled.get())
            assertEquals(expectedRetirements == 1, ownership.blocksAndroidAuto)
        } finally {
            allowReady.countDown()
            coordinator.returnToAndroidAuto { returned.countDown() }
            try {
                assertTrue(returned.await(5, TimeUnit.SECONDS))
                assertFalse(ownership.blocksAndroidAuto)
            } finally { coordinator.close() }
        }
    }
    @Test fun receiverDoesNotStartUntilAaRetirementReturns() {
        val retiring = CountDownLatch(1)
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val owner = CarPlayOwnership()
        val coordinator = CarPlayCoordinator(owner, { retiring.countDown(); check(release.await(3, TimeUnit.SECONDS)) }) { }
        try {
            assertTrue(coordinator.connect(true) { object : CarPlayRuntime {
                override fun run() { started.countDown() }
                override fun cancel() {}
                override fun close() {}
            } })
            assertTrue(retiring.await(3, TimeUnit.SECONDS))
            assertTrue(owner.blocksAndroidAuto)
            assertFalse(started.await(50, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(started.await(3, TimeUnit.SECONDS))
        } finally { release.countDown(); coordinator.close() }
    }
    @Test fun stopDuringBlockedAaRetirementNeverBootstraps() {
        val retiring = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        var constructed = false
        val owner = CarPlayOwnership()
        val coordinator = CarPlayCoordinator(owner, { retiring.countDown(); check(release.await(3, TimeUnit.SECONDS)) }) { }
        assertTrue(coordinator.connect(true) { constructed = true; error("must not construct") })
        assertTrue(retiring.await(3, TimeUnit.SECONDS))
        coordinator.returnToAndroidAuto { returned.countDown() }
        release.countDown()
        assertTrue(returned.await(3, TimeUnit.SECONDS))
        assertFalse(constructed)
        assertFalse(owner.blocksAndroidAuto)
        coordinator.close()
    }
    @Test fun returnCancelsQueuedReconnectWhileOldRuntimeIsRetiring() {
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val owner = CarPlayOwnership()
        var starts = 0
        val coordinator = CarPlayCoordinator(owner, {}) { }
        coordinator.connect(true) { object : CarPlayRuntime {
            override fun run() { starts++; running.countDown(); check(release.await(3, TimeUnit.SECONDS)) }
            override fun cancel() {}
            override fun close() {}
        } }
        assertTrue(running.await(3, TimeUnit.SECONDS))
        coordinator.reconnect(true) { starts++; error("queued restart must be revoked") }
        coordinator.returnToAndroidAuto { returned.countDown() }
        release.countDown()
        assertTrue(returned.await(3, TimeUnit.SECONDS))
        assertEquals(1, starts)
        assertFalse(owner.blocksAndroidAuto)
        coordinator.close()
    }

    @Test fun failedAaRetirementNeverBootstrapsOrReleasesAdmission() {
        val ended = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val allowRetirement = java.util.concurrent.atomic.AtomicBoolean()
        val owner = CarPlayOwnership()
        val coordinator = CarPlayCoordinator(owner, {
            check(allowRetirement.get()) { "native stop failed" }
        }) { if (!it.busy && it.selected) ended.countDown() }
        try {
            coordinator.connect(true) { error("must not create runtime") }
            assertTrue(ended.await(3, TimeUnit.SECONDS))
            assertTrue(owner.blocksAndroidAuto)
        } finally {
            // The failed retirement must retain ownership above. Only a real successful retry
            // may retire this fixture's process-global capture claim before its successor.
            allowRetirement.set(true)
            try {
                coordinator.returnToAndroidAuto { returned.countDown() }
                assertTrue("fixture retirement retry must finish", returned.await(3, TimeUnit.SECONDS))
                assertFalse(owner.blocksAndroidAuto)
            } finally { coordinator.close() }
        }
    }

    @Test fun liveCarPlayRuntimeReceivesAssistantGesture() {
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val invoked = CountDownLatch(1)
        val coordinator = CarPlayCoordinator(CarPlayOwnership(), {}) { }
        try {
            assertTrue(coordinator.connect(true) { object : CarPlayRuntime {
                override fun run() { running.countDown(); check(release.await(3, TimeUnit.SECONDS)) }
                override fun cancel() { release.countDown() }
                override fun close() {}
                override fun requestVoiceAssistant(): Boolean { invoked.countDown(); return true }
            } })
            assertTrue(running.await(3, TimeUnit.SECONDS))
            assertTrue(com.openautolink.app.voice.ProjectionVoiceAssistantRouter.request("carplay-test"))
            assertTrue(invoked.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            coordinator.close()
        }
    }

    @Test fun stoppedCarPlayRuntimeCannotReceiveAssistantGesture() {
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val invoked = CountDownLatch(1)
        val coordinator = CarPlayCoordinator(CarPlayOwnership(), {}) { }
        assertTrue(coordinator.connect(true) { object : CarPlayRuntime {
            override fun run() { running.countDown(); check(release.await(3, TimeUnit.SECONDS)) }
            override fun cancel() { release.countDown() }
            override fun close() {}
            override fun requestVoiceAssistant(): Boolean { invoked.countDown(); return true }
        } })
        assertTrue(running.await(3, TimeUnit.SECONDS))
        coordinator.stop()
        assertFalse(com.openautolink.app.voice.ProjectionVoiceAssistantRouter.request("stopped-carplay-test"))
        assertFalse(invoked.await(100, TimeUnit.MILLISECONDS))
        coordinator.close()
    }

    @Test fun disabledDoesNotInvokeRetirementOrRuntimeFactory() {
        val coordinator = CarPlayCoordinator(CarPlayOwnership(), { error("disabled retirement") }) { }
        assertFalse(coordinator.connect(false) { error("disabled bootstrap") })
        coordinator.close()
    }
}
