// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.app.carplay

import com.openautolink.carplaylab.network.ReceiverPorts
import com.openautolink.app.data.WirelessPortSettings
import java.net.Inet4Address
import java.net.InetAddress

/** Bounded ports for an explicitly configured car hotspot, not a universal vehicle firewall profile. */
internal object CarHotspotPorts {
    /** Do not reinterpret saved typed endpoints. Network selection still validates both literally. */
    fun family(saved: String, sharedWifi: Boolean, local: String, peer: String): String = when {
        sharedWifi || saved != "auto" -> saved
        ':' in local.substringBefore('%') || ':' in peer.substringBefore('%') -> "ipv6"
        else -> "ipv4"
    }

    fun plan(local: InetAddress, sharedWifi: Boolean, settings: WirelessPortSettings = WirelessPortSettings(),
        report: (String) -> Unit = {}): ReceiverPorts? {
        if (sharedWifi) return null
        // PR #245 reports reachable TCP ports on both families but only qualifies IPv4 UDP.
        // Initial SETUP always advertises a timing UDP socket. Don't claim an IPv6-only plan works.
        require(local is Inet4Address) { "Car hotspot port policy requires IPv4; IPv6 UDP ports are unqualified" }
        return ReceiverPorts(local, settings.carPlayPorts(), report)
    }
}
