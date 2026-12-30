// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.app.data

import com.openautolink.carplaylab.network.ReceiverPortRole
import org.junit.Assert.*
import org.junit.Test

class WirelessPortSettingsTest {
    @Test fun orderedRangesAndSingleAutoAssignment() {
        assertEquals(listOf(65535, 6000, 6001, 6002, 1024, 1025), WirelessPortSettings.parse("65535, 6000 - 6002, 1024-1025"))
        assertEquals(101, WirelessPortSettings.parse("8000-8100")?.size)
        assertEquals(listOf(0), WirelessPortSettings.parse(" 0 "))
        for (text in listOf("", "1023", "0,7000", "0-0", "0,0", "7000-7003,0", "65536", "5000,",
            "5000,,5001", "a", "-1", "5001-5000", "5000,5000", "5000-5002,5002", "7000-")) {
            assertNull(text, WirelessPortSettings.parse(text))
        }
    }

    @Test fun expandedCandidatesAreBoundedAcrossRanges() {
        assertEquals(256, WirelessPortSettings.parse("8000-8127, 9000-9127")?.size)
        assertFalse(WirelessPortSettings.valid("8000-8127, 9000-9128"))
        assertNull(WirelessPortSettings.parse("1024-65535"))
    }

    @Test fun gmAaos37UsesFixedIpv4AssignmentsIndependentlyOfCustomDraft() {
        val profile = WirelessPortSettings(WirelessPortProfile.GM_AAOS_3_7_IPV4, emptyMap(), "bad")
        assertNull(profile.validationError())
        assertEquals(mapOf(
            ReceiverPortRole.CONTROL to listOf(5000),
            ReceiverPortRole.EVENT to listOf(5001),
            ReceiverPortRole.SCREEN to listOf(6030),
            ReceiverPortRole.TUNNEL to listOf(30515),
            ReceiverPortRole.BUFFERED_AUDIO to listOf(0),
            ReceiverPortRole.TIMING to listOf(5020),
            ReceiverPortRole.KEEPALIVE to listOf(6000),
            ReceiverPortRole.AUDIO_DATA to listOf(6003),
            ReceiverPortRole.AUDIO_CONTROL to listOf(6011),
        ), profile.carPlayPorts())
        assertEquals(listOf(5000, 5001, 6030, 30515), profile.wppTcp("br0"))
    }

    @Test fun onlyCustomUsesEditedFieldsAndValidatesEveryRole() {
        val gm = WirelessPortSettings(wpp = "bad")
        assertNull(gm.validationError())
        assertNull(gm.wppTcp("wlan0"))
        assertEquals(listOf(7000, 5000, 5001, 6030, 6031, 1935, 30514, 30515), gm.wppTcp("ap_br_swlan0"))
        assertNotNull(gm.copy(profile = WirelessPortProfile.CUSTOM).validationError())
        val custom = WirelessPortSettings(WirelessPortProfile.CUSTOM, wpp = "0")
        assertNull(custom.wppTcp("ap_br_swlan0"))
        assertEquals(listOf(5001, 5000), custom.copy(wpp = "5001,5000").wppTcp("wlan0"))
        for (role in ReceiverPortRole.entries) {
            val bad = custom.copy(carPlay = custom.carPlay + (role to "0,5000"))
            assertTrue(bad.validationError()!!.contains(role.title))
        }
    }
}
