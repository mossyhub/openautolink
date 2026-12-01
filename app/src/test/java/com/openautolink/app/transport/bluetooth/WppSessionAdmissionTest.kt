package com.openautolink.app.transport.bluetooth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WppSessionAdmissionTest {
    @Test fun directEndpointFromRetiredOwnerCannotEscapeEvenWhenResolutionOverlapsReplacement() {
        val admission = WppSessionAdmission()
        val expected = java.net.InetSocketAddress("192.0.2.1", 7000)
        var replaceDuringResolve = false
        var opens = 0
        val owner = admission.installSession("wpp", "test0") { _, current ->
            if (replaceDuringResolve) admission.installSession("wpp", "test1")
            DirectWppOffer(expected, current) { opens++; true }
        }
        val staged = admission.directEndpointFor(owner, "192.0.2.1", "00:11:22:33:44:55")!!
        assertEquals(expected, staged.endpoint)
        assertNull(admission.directEndpointFor(owner, "192.0.2.2", "00:11:22:33:44:55"))
        replaceDuringResolve = true
        assertNull(admission.directEndpointFor(owner, "192.0.2.1", "00:11:22:33:44:55"))
        assertFalse(staged.openWindow())
        assertEquals(0, opens)
    }

    @Test
    fun `selected WPP preference cannot advertise through an old USB owner`() {
        val admission = WppSessionAdmission()
        val usb = admission.installSession("usb")

        assertFalse(admission.canAdvertise())
        assertTrue(admission.clearSession(usb))
    }

    @Test
    fun `WPP owner enables advertisement only after installation`() {
        val admission = WppSessionAdmission()

        assertFalse(admission.canAdvertise())
        val wpp = admission.installSession("wpp", "ap_br_swlan0")
        assertTrue(wpp.wppInterfaceName == "ap_br_swlan0")
        assertTrue(admission.canAdvertise())
        assertTrue(admission.clearSession(wpp))
        assertFalse(admission.canAdvertise())
    }

    @Test
    fun `stale teardown cannot clear a replacement WPP owner`() {
        val admission = WppSessionAdmission()
        val old = admission.installSession("wpp", "ap_br_swlan0")
        val replacement = admission.installSession("wpp", "wlan1")

        assertFalse(admission.clearSession(old))
        assertTrue(admission.canAdvertise())
        assertTrue(admission.clearSession(replacement))
        assertFalse(admission.canAdvertise())
    }
}
