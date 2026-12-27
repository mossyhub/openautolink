// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.app.carplay

import org.junit.Assert.*
import com.openautolink.app.data.WirelessPortProfile
import com.openautolink.app.data.WirelessPortSettings
import com.openautolink.carplaylab.network.ReceiverPortRole
import org.junit.Test
import java.net.InetAddress

class CarHotspotPortsTest {
    @Test fun autoDefaultsToIpv4OnlyForTheExistingCarHotspotMode() {
        assertEquals("ipv4", CarHotspotPorts.family("auto", sharedWifi = false, "", ""))
        assertEquals("auto", CarHotspotPorts.family("auto", sharedWifi = true, "", ""))
        assertEquals("ipv4", CarHotspotPorts.family("ipv4", sharedWifi = true, "", ""))
        assertEquals("ipv6", CarHotspotPorts.family("ipv6", sharedWifi = false, "", ""))
    }

    @Test fun autoDoesNotReinterpretOrDropAnExactConfiguredEndpoint() {
        assertEquals("ipv6", CarHotspotPorts.family("auto", false, "", "fe80::1%9"))
        assertEquals("ipv6", CarHotspotPorts.family("auto", false, "fe80::1%9", ""))
        assertEquals("ipv4", CarHotspotPorts.family("auto", false, "", "192.168.1.2"))
        assertEquals("ipv4", CarHotspotPorts.family("ipv4", false, "", "fe80::1%9"))
    }

    @Test fun customAndDynamicRemainScopedToTheSelectedHotspot() {
        val local = InetAddress.getByName("192.168.1.1")
        val fields = ReceiverPortRole.entries.associateWith { role ->
            when (role) {
                ReceiverPortRole.CONTROL -> "7011"
                ReceiverPortRole.SCREEN -> "0"
                else -> "${8000 + role.ordinal}, 6030-6032"
            }
        }
        val settings = WirelessPortSettings(WirelessPortProfile.CUSTOM, fields, "9000")
        val plan = checkNotNull(CarHotspotPorts.plan(local, false, settings))
        assertEquals(local, plan.local)
        for ((role, field) in fields) assertEquals(WirelessPortSettings.parse(field), plan[role])
        assertNull(CarHotspotPorts.plan(local, true, settings))
    }

    @Test fun onlyCarHotspotReceivesEvidenceQualifiedFixedPorts() {
        val v4 = InetAddress.getByName("192.168.1.1")
        val v6 = InetAddress.getByName("fe80::1%9")
        assertNull(CarHotspotPorts.plan(v4, sharedWifi = true))
        assertNull(CarHotspotPorts.plan(v6, sharedWifi = true))
        val plan = checkNotNull(CarHotspotPorts.plan(v4, sharedWifi = false))
        assertEquals(v4, plan.local)
        for (role in ReceiverPortRole.entries) {
            val expected = when {
                role == ReceiverPortRole.CONTROL -> listOf(7000)
                role.transport == "tcp" -> listOf(5000, 5001, 6030, 6031, 30514, 30515, 1935)
                else -> listOf(5020, 6000, 6003, 6004, 6011)
            }
            assertEquals(expected, plan[role])
        }
        assertThrows(IllegalArgumentException::class.java) { CarHotspotPorts.plan(v6, sharedWifi = false) }
    }
}
