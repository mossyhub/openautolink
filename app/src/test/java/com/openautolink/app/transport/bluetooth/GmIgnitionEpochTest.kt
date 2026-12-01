package com.openautolink.app.transport.bluetooth

import org.junit.Assert.*
import org.junit.Test

class GmIgnitionEpochTest {
    @Test fun offAccAndNewOnCannotResurrectAnOldBluetoothReceipt() {
        val on = GmIgnitionEpoch().observed(4)
        assertTrue(on.permits(on.generation))
        val off = on.observed(2)
        val locked = off.observed(1)
        assertEquals(off.generation, locked.generation)
        val acc = locked.observed(3)
        assertFalse(acc.permits(on.generation))
        assertFalse(acc.permits(acc.generation))
        val newOn = acc.observed(4)
        assertFalse(newOn.permits(on.generation))
        assertTrue(newOn.permits(acc.generation)) // Protected HFP fact during the new power epoch.
        assertTrue(newOn.observed(5).permits(acc.generation))
    }

    @Test fun anUnknownVehicleStateCannotActivateProjection() {
        val noSignal = GmIgnitionEpoch()
        assertFalse(noSignal.permits(noSignal.generation))
        val on = noSignal.observed(5)
        assertFalse(on.observed(0).permits(on.generation))
    }
}
