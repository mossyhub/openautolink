package com.openautolink.app.data

import java.net.Inet6Address
import java.net.InetAddress

/** Android's bond list is not a phone selector; eligibility requires exact runtime receipts. */
data class CarPlayPairedPhone(val address: String, val name: String, val offersIap2: Boolean? = false)

internal object CarPlayPhoneSelectionPolicy {
    private val addressFormat = Regex("[0-9A-F]{2}(?::[0-9A-F]{2}){5}")

    internal fun canonical(raw: String): String? = raw.trim().uppercase(java.util.Locale.ROOT).takeIf {
        addressFormat.matches(it) && it !in setOf("00:00:00:00:00:00", "02:00:00:00:00:00", "FF:FF:FF:FF:FF:FF")
    }

    /** Cached SDP and the legacy saved address only rank bonded candidates; neither proves identity.
     * A nonempty UUID cache can be incomplete, so absence of iAP2 comes last, not never.
     * Only the bounded exact iAP2 probe can qualify a candidate, one at a time.
     */
    fun ordered(legacySaved: String, phones: List<CarPlayPairedPhone>): List<String> {
        val byAddress = phones.mapNotNull { phone -> canonical(phone.address)?.let { it to phone } }
            .groupBy({ it.first }, { it.second })
        val hint = canonical(legacySaved)?.takeIf { it in byAddress }
        return byAddress.keys.sortedWith(compareBy<String> { address ->
            val entries = byAddress.getValue(address)
            when {
                address == hint -> 0
                entries.any { it.offersIap2 == true } -> 1
                entries.any { it.offersIap2 == null } -> 2
                else -> 3
            }
        }.thenBy { it })
    }

    /** No parallel dialing: a non-null result must be the candidate's completed CarPlay handshake. */
    suspend fun <T> firstUsable(
        addresses: List<String>,
        isCurrent: () -> Boolean,
        attempt: suspend (String) -> T?,
    ): T? {
        for (raw in addresses) {
            val address = canonical(raw) ?: continue
            if (!isCurrent()) return null
            val result = attempt(address)
            if (!isCurrent()) return null
            if (result != null) return result
        }
        return null
    }
}

object CarPlaySettingsPolicy {
    /** Pure immutable mapping; the runtime still owns real interface and persisted-trust admission. */
    fun runtimeConfig(settings: CarPlaySettings, display: com.openautolink.carplaylab.media.CarPlayDisplayPreferences,
        phoneCandidates: List<String> = listOf(settings.phoneAddress)):
        com.openautolink.app.carplay.CarPlayRuntimeConfig {
        require(settings.enabled) { "CarPlay disabled before bootstrap" }
        return com.openautolink.app.carplay.CarPlayRuntimeConfig(
            settings.phoneAddress, settings.peerAddress, settings.interfaceName, settings.sharedWifiOverride,
            settings.ssid, CarPlayReceiverAddressPolicy.runtimeAddress(settings.receiverAddress), settings.apFrequencyMhz, display,
            networkFamily = settings.networkFamily, apSecurity = settings.apSecurity,
            localAddress = settings.localAddress,
            restrictionPolicy = com.openautolink.app.carplay.CarPlayRestrictionPolicy.from(settings),
            useCarBluetoothAudio = settings.useCarBluetoothAudio,
            useBufferedAudio = settings.useBufferedAudio,
            phoneCandidates = phoneCandidates,
        )
    }

    fun selectedPhone(address: String, phones: List<CarPlayPairedPhone>): CarPlayPairedPhone? =
        phones.firstOrNull { address.isNotEmpty() && it.address == address }

    fun requiredAction(settings: CarPlaySettings, phones: List<CarPlayPairedPhone>, identityReady: Boolean,
        passwordSaved: Boolean): String = when {
        !settings.enabled -> "CarPlay is off"
        !identityReady -> "Provision authentication identity on this head unit"
        phones.isEmpty() -> "Pair an iPhone in the vehicle Bluetooth settings"
        settings.sharedWifiOverride && settings.peerAddress.isEmpty() -> "Enter the phone's numeric IP address"
        settings.peerAddress.isNotEmpty() && !configuredEndpoint(settings.peerAddress, settings) ->
            "Enter a numeric phone IP matching the selected family and interface"
        settings.interfaceName.isBlank() -> "Choose the network interface"
        settings.localAddress.isNotEmpty() && !configuredEndpoint(settings.localAddress, settings) ->
            "Enter an exact numeric local address matching the selected family and interface"
        CarPlayReceiverAddressPolicy.canonicalOrNull(settings.receiverAddress).isNullOrEmpty() ->
            "Enter this head unit's real Bluetooth MAC address; not the AP BSSID or phone MAC"
        settings.ssid.isEmpty() -> "Enter the actual Wi-Fi SSID"
        !passwordSaved -> "Save a Wi-Fi passphrase"
        !settings.sharedWifiOverride && settings.peerAddress.isEmpty() ->
            "AP connection requires one persisted trusted controller; fresh provisioning is unavailable here"
        else -> "Ready for an explicit connection; phone acceptance is not verified"
    }

    /** Scope omission is resolved only by runtime against the actual configured interface. */
    fun configuredEndpoint(value: String, settings: CarPlaySettings): Boolean {
        if (!numericPeer(value, requireLinkLocalScope = false)) return false
        val family = com.openautolink.app.carplay.CarHotspotPorts.family(settings.networkFamily,
            settings.sharedWifiOverride, settings.localAddress, settings.peerAddress)
        val ipv6 = family == "ipv6"
        if ((':' in value.substringBefore('%')) != ipv6) return false
        if ('%' in value) {
            val scope = value.substringAfter('%')
            if (scope != settings.interfaceName && (scope.toIntOrNull() ?: 0) <= 0) return false
        }
        val parsed = runCatching { InetAddress.getByName(value.substringBefore('%')) }.getOrNull() ?: return false
        return if (ipv6) parsed is Inet6Address && parsed.isLinkLocalAddress else !parsed.isLinkLocalAddress
    }

    /** Validate numeric IPs without DNS or dropping an IPv6 interface scope. */
    fun numericPeer(value: String, requireLinkLocalScope: Boolean = true): Boolean {
        if (value.isEmpty() || value.length > 128 || value.any { it.isWhitespace() }) return false
        val address = value.substringBefore('%')
        val parsed = if (':' in address) {
            if (!address.matches(Regex("[0-9a-fA-F:.]+"))) return false
            if ('%' in value && !value.substringAfter('%').matches(Regex("[a-zA-Z0-9_.-]+"))) return false
            runCatching { InetAddress.getByName(address) }.getOrNull() as? Inet6Address ?: return false
        } else {
            if ('%' in value || !address.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) return false
            val octets = address.split('.').map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray())
        }
        return !(requireLinkLocalScope && parsed.isLinkLocalAddress && parsed is Inet6Address && '%' !in value) &&
            !parsed.isAnyLocalAddress && !parsed.isLoopbackAddress && !parsed.isMulticastAddress &&
            !(parsed.address.all { (it.toInt() and 255) == 255 })
    }
}
