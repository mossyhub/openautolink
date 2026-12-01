package com.openautolink.app.ui.projection

import com.openautolink.app.transport.bluetooth.GmIgnitionEpoch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayIgnitionForegroundPolicyTest {
    @Test fun offToOnRestoresForegroundForConfiguredProjection() {
        assertTrue(CarPlayIgnitionForegroundPolicy.shouldRestore(previous = 2, current = 4,
            androidAutoEnabled = true, carPlayEnabled = false))
        assertTrue(CarPlayIgnitionForegroundPolicy.shouldRestore(previous = 2, current = 4,
            androidAutoEnabled = false, carPlayEnabled = true))
    }

    @Test fun nonEdgeStatesAndDisabledProjectionNeverLaunchAnActivity() {
        assertFalse(CarPlayIgnitionForegroundPolicy.shouldRestore(null, 4, true, true))
        assertFalse(CarPlayIgnitionForegroundPolicy.shouldRestore(3, 4, true, true))
        assertFalse(CarPlayIgnitionForegroundPolicy.shouldRestore(4, 5, true, true))
        assertFalse(CarPlayIgnitionForegroundPolicy.shouldRestore(2, 4, false, false))
        assertFalse(CarPlayIgnitionForegroundPolicy.shouldRestore(2, 2, true, true))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun foregroundRequestAfterSuspendedPreferencesRequiresTheSameRunningDrive() = runTest {
        for (changes in listOf(listOf(2), listOf(1), listOf(2, 4), listOf(3), listOf(5), emptyList())) {
            var ignition = GmIgnitionEpoch().observed(2).observed(4)
            val generation = ignition.generation
            val preferencesStarted = CompletableDeferred<Unit>()
            val carPlayEnabled = CompletableDeferred<Boolean>()
            var launches = 0
            val request = launch {
                CarPlayIgnitionForegroundPolicy.restoreAfterPreferences(2, 4,
                    androidAutoEnabled = { false },
                    carPlayEnabled = { preferencesStarted.complete(Unit); carPlayEnabled.await() },
                    driveStillRunning = { ignition.permits(generation) },
                    launch = { launches++ })
            }
            runCurrent()
            assertTrue(preferencesStarted.isCompleted)
            assertEquals(0, launches)
            changes.forEach { ignition = ignition.observed(it) }
            carPlayEnabled.complete(true)
            request.join()
            assertEquals("ignition changes while prefs were held: $changes",
                if (changes.isEmpty() || changes == listOf(5)) 1 else 0, launches)
        }
    }
}
