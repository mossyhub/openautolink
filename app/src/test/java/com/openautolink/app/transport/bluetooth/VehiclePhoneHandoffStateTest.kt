package com.openautolink.app.transport.bluetooth

import org.junit.Assert.*
import org.junit.Test

class VehiclePhoneHandoffStateTest {
    private val a = "02:11:22:33:44:55"
    private val b = "02:11:22:33:44:66"

    @Test fun aNewPhoneIsNotASwitchUntilThePreviousOwnerActuallyLeaves() {
        val one = VehiclePhoneHandoffState().connected(a, true)
        val both = one.connected(b, false)
        assertNull(both.single())
        assertFalse(both.replaces(a))
        val next = both.disconnected(a)
        assertEquals(b, next.single()?.address)
        assertTrue(next.replaces(a))
        assertFalse(next.replaces(b))
        assertFalse(next.replaces("02:11:22:33:44:77"))
    }

    @Test fun permissionOrRadioResetDoesNotCarryPeersOrDeparturesForward() {
        val old = VehiclePhoneHandoffState().connected(a, true).disconnected(a).connected(b, false)
        val reset = old.reset()
        assertNull(reset.single())
        assertFalse(reset.connected(b, false).replaces(a))
        assertNotEquals(old.revision, reset.connected(b, false).revision)
    }

    @Test fun sdpResultCanOnlyEnrichTheStillConnectedExactPhone() {
        val first = VehiclePhoneHandoffState().connected(a, false)
        assertSame(first, first.iap2Found(b))
        val gone = first.disconnected(a)
        assertSame(gone, gone.iap2Found(a))
        assertTrue(first.iap2Found(a).single()!!.offersIap2)
    }

    @Test fun aPauseOrModeRoundTripNeverRevivesAnEarlierOffer() {
        val gate = VehiclePhoneWppGate()
        val owner = Any()
        val legacy = gate.admit(a)!!
        gate.bind(owner) { { true } }
        val first = gate.admit(a)!!
        gate.invalidate(owner)
        assertFalse(first())
        assertTrue(gate.admit(a)!!())
        gate.clear(owner)
        assertFalse(legacy())
        assertTrue(gate.admit(a)!!())
    }

    @Test fun observedLiveBondLossCannotReviveAnOldPermitEvenWithoutABroadcast() {
        val bonds = VehiclePhoneWppBonds()
        val gate = VehiclePhoneWppGate()
        var bonded = true
        gate.bind(Any()) { address -> bonds.capture(address) { bonded && it == a } }
        assertNull(gate.admit(b))
        val exact = gate.admit(a)!!
        val sibling = gate.admit(a)!!
        assertTrue(exact())
        bonded = false
        assertFalse(exact())
        assertNull(gate.admit(a))
        bonded = true
        assertFalse(exact())
        assertFalse(sibling())
        assertTrue(gate.admit(a)!!())
    }

    @Test fun boundedWppGenerationEvictionCannotReviveTheOldPermitWhenAnAddressReturns() {
        val bonds = VehiclePhoneWppBonds()
        val first = bonds.capture(a) { true }!!
        val newest = (1..16).map { bonds.capture("02:00:00:00:00:${it.toString(16).padStart(2, '0')}") { true }!! }.last()
        assertFalse(first())
        assertTrue(newest())
        assertTrue(bonds.capture(a) { true }!!())
        assertFalse(first())
        assertTrue(newest())
    }

    @Test fun wppRechecksTheExactBondGenerationAfterALiveRead() {
        val bonds = VehiclePhoneWppBonds()
        var afterBondRead: (() -> Unit)? = null
        val old = bonds.capture(a) { afterBondRead?.invoke(); true }!!
        var fresh: (() -> Boolean)? = null
        afterBondRead = {
            bonds.revoke(a)
            fresh = bonds.capture(a) { true }
        }
        // The Bluetooth boundary returns a successful read while the captured generation changes.
        assertFalse(old())
        assertTrue(fresh!!())
    }

    @Test fun wppGuardCannotBeReusedAfterOwnerChanges() {
        val gate = VehiclePhoneWppGate()
        val owner = Any()
        gate.bind(owner) { if (it == a) ({ true }) else null }
        val exact = gate.admit(a)!!
        val successor = Any()
        gate.bind(successor) { if (it == b) ({ true }) else null }
        gate.clear(owner)
        assertFalse(exact())
        assertNull(gate.admit(a))
        assertTrue(gate.admit(b)!!())
        gate.clear(successor)
        assertTrue(gate.admit(a)!!())
    }
}
