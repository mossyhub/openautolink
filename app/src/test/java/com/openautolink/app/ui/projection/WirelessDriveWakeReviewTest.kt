package com.openautolink.app.ui.projection

import org.junit.Assert.*
import org.junit.Test

class WirelessDriveWakeReviewTest {
    @Test fun switchingToAaCancelsThisWakeButAllowsConfiguredIphoneOnNextDrive() {
        val policy = CarPlayIgnitionRestartPolicy()
        val choice = WirelessDriveChoice()
        policy.ignite(2, false)
        val before = policy.ignite(4, false, true) as CarPlayIgnitionRestartPolicy.Action.Restart
        choice.selectExplicitly(42L, WirelessDriveChoice.Phone.ANDROID_AUTO)
        policy.cancelForCurrentDrive()
        assertFalse(policy.isCurrent(before))
        assertFalse(policy.isStartupCurrent(before))
        assertFalse(choice.permits(42L, false, WirelessDriveChoice.Phone.CARPLAY))
        policy.ignite(2, false)
        assertTrue(choice.permits(43L, false, WirelessDriveChoice.Phone.CARPLAY))
        assertTrue(policy.ignite(4, false, true) is CarPlayIgnitionRestartPolicy.Action.Restart)
    }

    @Test fun driveLocalSwitchDoesNotUndoExplicitStopOrOfferInAccessory() {
        val policy = CarPlayIgnitionRestartPolicy()
        policy.cancel()
        policy.cancelForCurrentDrive()
        assertEquals(CarPlayIgnitionRestartPolicy.Action.Stop, policy.ignite(2, false))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(3, false, true))
        assertEquals(CarPlayIgnitionRestartPolicy.Action.None, policy.ignite(4, false, true))
    }
}
