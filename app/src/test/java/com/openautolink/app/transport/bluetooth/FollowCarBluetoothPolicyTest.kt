package com.openautolink.app.transport.bluetooth

import org.junit.Assert.*
import org.junit.Test

class FollowCarBluetoothPolicyTest {
    private val iphone = "02:11:22:33:44:55"
    private val android = "02:11:22:33:44:66"
    private val newerIphone = "02:11:22:33:44:77"

    @Test fun eachFreshSingleCompatiblePhoneGetsTheSameProjectionTreatment() {
        for (address in listOf(iphone, newerIphone)) {
            assertEquals(FollowCarBluetoothPolicy.Decision.StartCarPlay(address),
                FollowCarBluetoothPolicy.decide(snapshot(address, offersIap2 = true), 4, true, true, false))
        }
    }

    @Test fun unresolvedPhoneCapabilityWaitsForTheExactAndroidAutoRequest() {
        val result = FollowCarBluetoothPolicy.decide(snapshot(android, offersIap2 = false), 4, true, true, false)
        assertEquals(FollowCarBluetoothPolicy.Decision.AwaitAndroidAuto(android), result)
        assertTrue(FollowCarBluetoothPolicy.permitsAndroidAuto(result, android))
        assertFalse(FollowCarBluetoothPolicy.permitsAndroidAuto(result, iphone))
    }

    @Test fun startupWithoutAnObservedCurrentPhoneIsNotPermissionToTryPairedPhones() {
        assertEquals(FollowCarBluetoothPolicy.Decision.WaitForPhone,
            FollowCarBluetoothPolicy.decide(emptyList(), 4, true, true, false))
        assertEquals(FollowCarBluetoothPolicy.Decision.WaitForPhone,
            FollowCarBluetoothPolicy.decide(snapshot(iphone, offersIap2 = true, epoch = 3), 4, true, true, false))
        assertEquals(FollowCarBluetoothPolicy.Decision.WaitForPhone,
            FollowCarBluetoothPolicy.decide(listOf(FollowCarBluetoothPolicy.Peer(iphone, 4, false, true, true)), 4, true, true, false))
    }

    @Test fun activeProjectionOrCallWinsWithoutReorderingTheCarsBluetooth() {
        assertEquals(FollowCarBluetoothPolicy.Decision.KeepCurrent,
            FollowCarBluetoothPolicy.decide(snapshot(newerIphone, offersIap2 = true), 4, true, true, true))
    }

    @Test fun conflictingProfileReportsDoNotPickAnArbitraryPairedPhone() {
        assertEquals(FollowCarBluetoothPolicy.Decision.WaitForSinglePhone,
            FollowCarBluetoothPolicy.decide(snapshot(iphone,true)+snapshot(android,false),4,true,true,false))
    }

    @Test fun disabledWirelessProjectionsRemainDisabled() {
        assertEquals(FollowCarBluetoothPolicy.Decision.WaitForPhone,
            FollowCarBluetoothPolicy.decide(snapshot(iphone, true), 4, false, true, false))
        assertEquals(FollowCarBluetoothPolicy.Decision.WaitForPhone,
            FollowCarBluetoothPolicy.decide(snapshot(android, false), 4, true, false, false))
    }

    private fun snapshot(address: String, offersIap2: Boolean, epoch: Long = 4) =
        listOf(FollowCarBluetoothPolicy.Peer(address, epoch, true, true, offersIap2))
}
