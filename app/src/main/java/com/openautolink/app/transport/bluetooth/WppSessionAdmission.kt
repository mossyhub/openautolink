package com.openautolink.app.transport.bluetooth

import java.net.Inet4Address
import java.net.InetSocketAddress

/**
 * Token-owned admission for the process-scoped WPP advertiser.
 *
 * A preference can change to WPP while the current protocol owner is still USB.
 * Only an installed WPP session owner may publish SDP. Tokens prevent late
 * teardown from an old session from revoking a replacement owner.
 */
class WppSessionAdmission {
    class Token internal constructor(
        val generation: Long,
        val transportMode: String,
        /** Immutable interface selected by this protocol-session generation. */
        val wppInterfaceName: String?,
        /** Non-null only for the explicit direct pilot, even while its listener is unavailable. */
        val directEndpoint: ((String) -> InetSocketAddress?)?,
    )

    private val lock = Any()
    private var generation = 0L
    private var active: Token? = null

    fun installSession(
        transportMode: String,
        wppInterfaceName: String? = null,
        directEndpoint: ((String) -> InetSocketAddress?)? = null,
    ): Token = synchronized(lock) {
        val ownedInterface = wppInterfaceName?.trim()?.takeIf { it.isNotEmpty() }
        require(transportMode != "wpp" || ownedInterface != null) {
            "WPP session admission requires an immutable interface name"
        }
        require(directEndpoint == null || transportMode == "wpp")
        Token(++generation, transportMode, ownedInterface, directEndpoint).also { active = it }
    }

    /** Resolve the live listener outside the owner lock, then recheck the original authority. */
    fun directEndpointFor(token: Token, localIpv4: String, phoneBtAddress: String): InetSocketAddress? {
        val resolve = synchronized(lock) { token.directEndpoint.takeIf { active === token } } ?: return null
        val endpoint = resolve(phoneBtAddress) ?: return null
        val address = endpoint.address as? Inet4Address ?: return null
        if (address.hostAddress != localIpv4 || address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isMulticastAddress || endpoint.port !in 1024..65535) return null
        return synchronized(lock) { endpoint.takeIf { active === token } }
    }

    fun clearSession(token: Token): Boolean = synchronized(lock) {
        if (active !== token) return false
        active = null
        true
    }

    fun currentWppOwner(): Token? = synchronized(lock) {
        active?.takeIf { it.transportMode == "wpp" }
    }

    fun isCurrent(token: Token): Boolean = synchronized(lock) { active === token }

    fun canAdvertise(): Boolean = currentWppOwner() != null
}
