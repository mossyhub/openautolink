package com.openautolink.app.transport.bluetooth

import java.net.InetSocketAddress

/** The endpoint and the authority to offer it must cross Bluetooth together. */
data class DirectWppOffer(
    val endpoint: InetSocketAddress,
    val isCurrent: () -> Boolean,
    val openWindow: () -> Boolean,
)

/** Single-use, nonrenewable TCP admission; a new exchange requires a new listener. */
internal class DirectWppWindow(
    private val now: () -> Long,
    private val current: () -> Boolean,
    private val inScope: (String) -> Boolean,
) {
    private var until = now() + PREPARE_MS
    private var phase = Phase.STAGED
    private enum class Phase { STAGED, OFFERED, TAKEN, CLOSED }

    @Synchronized fun canOffer(): Boolean = phase != Phase.CLOSED && current() && now() < until

    @Synchronized fun open(): Boolean {
        if (phase != Phase.STAGED || !canOffer()) return false
        until = now() + ACCEPT_MS
        phase = Phase.OFFERED
        return true
    }

    @Synchronized fun accepts(host: String): Boolean =
        phase == Phase.OFFERED && canOffer() && inScope(host)

    @Synchronized fun take(host: String): Boolean {
        if (!accepts(host)) return false
        phase = Phase.TAKEN
        return true
    }

    @Synchronized fun revoke() { phase = Phase.CLOSED }

    companion object {
        const val PREPARE_MS = 20_000L
        const val ACCEPT_MS = 45_000L
    }
}
