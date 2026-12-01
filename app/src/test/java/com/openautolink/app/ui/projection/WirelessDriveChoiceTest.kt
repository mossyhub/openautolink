package com.openautolink.app.ui.projection

import org.junit.Assert.*
import org.junit.Test

class WirelessDriveChoiceTest {
    @Test fun manualSwitchClearsProtocolChoiceButOnlyHoldsTheOutgoingPeer() {
        val choice = WirelessDriveChoice()
        val aa = WirelessDriveChoice.Phone.ANDROID_AUTO
        val cp = WirelessDriveChoice.Phone.CARPLAY
        val drive = 12L
        val oldPrompt = checkNotNull(choice.offer(drive, ask = true, parkedAndIdle = true))
        choice.selectExplicitly(drive, aa)
        choice.useCarPhoneSettings(drive, aa to "aa:bb", 100L)
        org.junit.Assert.assertTrue(choice.permits(drive, ask = true, aa))
        org.junit.Assert.assertTrue(choice.permits(drive, ask = true, cp))
        org.junit.Assert.assertNull(choice.offer(drive, ask = true, parkedAndIdle = true))
        org.junit.Assert.assertFalse(choice.choose(oldPrompt, drive, true, aa))
        org.junit.Assert.assertFalse(choice.permitsPeer(drive, aa, "AA:BB", 101L))
        org.junit.Assert.assertTrue(choice.permitsPeer(drive, aa, "cc:dd", 101L))
        org.junit.Assert.assertTrue(choice.permitsPeer(drive, cp, "aa:bb", 101L))
        org.junit.Assert.assertTrue(choice.permitsPeer(drive, aa, "aa:bb", 100L + WirelessDriveChoice.RECLAIM_GRACE_MS))
        org.junit.Assert.assertFalse(choice.permits(drive + 1, ask = true, aa))
        org.junit.Assert.assertNotNull(choice.offer(drive + 1, ask = true, parkedAndIdle = true))
    }

    @Test fun noAutomaticClaimOccursBeforeTheParkedChoice() {
        val policy = WirelessDriveChoice()
        assertFalse(policy.permits(7, ask = true, WirelessDriveChoice.Phone.ANDROID_AUTO))
        assertFalse(policy.permits(7, ask = true, WirelessDriveChoice.Phone.CARPLAY))
        assertNull(policy.offer(7, ask = true, parkedAndIdle = false))
        val prompt = policy.offer(7, ask = true, parkedAndIdle = true)!!
        assertSame(prompt, policy.offer(7, ask = true, parkedAndIdle = true))
        assertFalse(policy.choose(prompt, 7, eligible = false, WirelessDriveChoice.Phone.CARPLAY))
        assertTrue(policy.choose(prompt, 7, eligible = true, WirelessDriveChoice.Phone.CARPLAY))
        assertTrue(policy.permits(7, ask = true, WirelessDriveChoice.Phone.CARPLAY))
        assertFalse(policy.permits(7, ask = true, WirelessDriveChoice.Phone.ANDROID_AUTO))
        assertNull(policy.offer(7, ask = true, parkedAndIdle = true))
        assertFalse(policy.choose(prompt, 7, eligible = true, WirelessDriveChoice.Phone.ANDROID_AUTO))
    }

    @Test fun nextIgnitionCannotConsumePreviousPromptAndExplicitSwitchIsSeparate() {
        val policy = WirelessDriveChoice()
        val previous = policy.offer(2, ask = true, parkedAndIdle = true)!!
        val fresh = policy.offer(3, ask = true, parkedAndIdle = true)!!
        assertNotSame(previous, fresh)
        assertFalse(policy.choose(previous, 3, eligible = true, WirelessDriveChoice.Phone.CARPLAY))
        assertTrue(policy.choose(fresh, 3, eligible = true, WirelessDriveChoice.Phone.CARPLAY))
        policy.selectExplicitly(3, WirelessDriveChoice.Phone.ANDROID_AUTO)
        assertTrue(policy.permits(3, ask = true, WirelessDriveChoice.Phone.ANDROID_AUTO))
        assertFalse(policy.permits(3, ask = true, WirelessDriveChoice.Phone.CARPLAY))
        assertFalse(policy.permits(4, ask = true, WirelessDriveChoice.Phone.ANDROID_AUTO))
        assertFalse(policy.permits(4, ask = true, WirelessDriveChoice.Phone.CARPLAY))
    }

    @Test fun autoStartupPermitsBothButAnExplicitCommandStaysWithTheChosenPath() {
        val policy = WirelessDriveChoice()
        assertNull(policy.offer(1, ask = false, parkedAndIdle = true))
        assertTrue(policy.permits(1, ask = false, WirelessDriveChoice.Phone.ANDROID_AUTO))
        assertTrue(policy.permits(1, ask = false, WirelessDriveChoice.Phone.CARPLAY))
        policy.selectExplicitly(1, WirelessDriveChoice.Phone.ANDROID_AUTO)
        assertFalse(policy.permits(1, ask = false, WirelessDriveChoice.Phone.CARPLAY))
        assertTrue(policy.permits(2, ask = false, WirelessDriveChoice.Phone.CARPLAY))
    }
}
