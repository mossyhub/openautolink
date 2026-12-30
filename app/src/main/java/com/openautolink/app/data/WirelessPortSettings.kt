// SPDX-License-Identifier: GPL-3.0-only
package com.openautolink.app.data

import com.openautolink.carplaylab.network.ReceiverPortRole

internal enum class WirelessPortProfile(val label: String) {
    GM_EV_AAOS("GM EV AAOS"),
    GM_AAOS_3_7_IPV4("GM AAOS 3.7"),
    CUSTOM("Custom"),
}

internal val ReceiverPortRole.title: String get() = when (this) {
    ReceiverPortRole.CONTROL -> "Control"
    ReceiverPortRole.EVENT -> "Events"
    ReceiverPortRole.SCREEN -> "Video"
    ReceiverPortRole.TUNNEL -> "iAP2 tunnel"
    ReceiverPortRole.BUFFERED_AUDIO -> "Buffered audio"
    ReceiverPortRole.TIMING -> "Timing"
    ReceiverPortRole.KEEPALIVE -> "Keepalive"
    ReceiverPortRole.AUDIO_DATA -> "Audio data"
    ReceiverPortRole.AUDIO_CONTROL -> "Audio control"
}

/** Keep the custom draft separate from the built-in profile, including when switching profiles. */
internal data class WirelessPortSettings(
    val profile: WirelessPortProfile = WirelessPortProfile.GM_EV_AAOS,
    val carPlay: Map<ReceiverPortRole, String> = defaults,
    val wpp: String = DEFAULT_WPP,
) {
    fun validationError(): String? {
        if (profile != WirelessPortProfile.CUSTOM) return null
        for (role in ReceiverPortRole.entries) {
            if (!valid(carPlay[role].orEmpty())) return "Check CarPlay ${role.title} ports in Advanced connection settings."
        }
        return if (valid(wpp)) null else "Check Android Auto WPP ports in Advanced connection settings."
    }

    fun carPlayPorts(): Map<ReceiverPortRole, List<Int>> {
        val selected = when (profile) {
            WirelessPortProfile.GM_EV_AAOS -> defaults
            WirelessPortProfile.GM_AAOS_3_7_IPV4 -> gmAaos37
            WirelessPortProfile.CUSTOM -> carPlay
        }
        return ReceiverPortRole.entries.associateWith { requireNotNull(parse(selected.getValue(it))) }
    }

    fun wppTcp(interfaceName: String): List<Int>? {
        val config = when (profile) {
            WirelessPortProfile.GM_EV_AAOS ->
                if (interfaceName == AppPreferences.DEFAULT_WPP_AP_INTERFACE) DEFAULT_WPP else return null
            WirelessPortProfile.GM_AAOS_3_7_IPV4 -> "5000, 5001, 6030, 30515"
            WirelessPortProfile.CUSTOM -> wpp
        }
        val ports = requireNotNull(parse(config))
        return ports.takeUnless { it.singleOrNull() == 0 }
    }

    companion object {
        const val DEFAULT_TCP = "5000, 5001, 6030, 6031, 30514, 30515, 1935"
        const val DEFAULT_UDP = "5020, 6000, 6003, 6004, 6011"
        const val DEFAULT_WPP = "7000, 5000, 5001, 6030, 6031, 1935, 30514, 30515"
        // All four reachable TCP ports are used during projection with Bluetooth media.
        private val gmAaos37 = ReceiverPortRole.entries.associateWith { role ->
            when (role) {
                ReceiverPortRole.CONTROL -> "5000"
                ReceiverPortRole.EVENT -> "5001"
                ReceiverPortRole.SCREEN -> "6030"
                ReceiverPortRole.TUNNEL -> "30515"
                ReceiverPortRole.BUFFERED_AUDIO -> "0"
                ReceiverPortRole.TIMING -> "5020"
                ReceiverPortRole.KEEPALIVE -> "6000"
                ReceiverPortRole.AUDIO_DATA -> "6003"
                ReceiverPortRole.AUDIO_CONTROL -> "6011"
            }
        }
        val defaults = ReceiverPortRole.entries.associateWith {
            when {
                it == ReceiverPortRole.CONTROL -> "7000"
                it.transport == "udp" -> DEFAULT_UDP
                else -> DEFAULT_TCP
            }
        }
        const val MAX_INPUT_LENGTH = 256
        const val MAX_CANDIDATES = 256
        private val entry = Regex("""([0-9]{1,5})(?:\s*-\s*([0-9]{1,5}))?""")

        // Bound both UI parsing and the number of synchronous bind attempts per socket.
        private fun ranges(text: String): List<IntRange>? {
            if (text.length > MAX_INPUT_LENGTH) return null
            if (text.trim() == "0") return listOf(0..0)
            val result = mutableListOf<IntRange>()
            var count = 0
            for (token in text.split(',')) {
                val match = entry.matchEntire(token.trim()) ?: return null
                val start = match.groupValues[1].toInt()
                val end = match.groups[2]?.value?.toInt() ?: start
                if (start !in 1024..65535 || end !in start..65535) return null
                count += end - start + 1
                if (count > MAX_CANDIDATES || result.any { start <= it.last && end >= it.first }) return null
                result.add(start..end)
            }
            return result
        }
        fun valid(text: String) = ranges(text) != null
        fun parse(text: String): List<Int>? = ranges(text)?.flatMap { it }
    }
}
