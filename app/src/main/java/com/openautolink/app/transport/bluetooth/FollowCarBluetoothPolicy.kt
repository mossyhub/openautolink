package com.openautolink.app.transport.bluetooth

/** Reduces exact, current-epoch profile facts. A saved bond or a phone's name is not a fact here. */
internal object FollowCarBluetoothPolicy {
    data class Peer(val address: String, val epoch: Long, val bonded: Boolean, val hfpConnected: Boolean,
        val offersIap2: Boolean)

    sealed interface Decision {
        data object KeepCurrent : Decision
        data object WaitForPhone : Decision
        data object WaitForSinglePhone : Decision
        data class StartCarPlay(val address: String) : Decision
        /** No assertion of OS or support: only a successful exact WPP request can admit it. */
        data class AwaitAndroidAuto(val address: String) : Decision
    }

    private val validAddress = Regex("[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}")

    fun decide(peers: Collection<Peer>, currentEpoch: Long, carPlayWireless: Boolean,
        androidAutoWireless: Boolean, projectionOrCallActive: Boolean): Decision {
        if (projectionOrCallActive) return Decision.KeepCurrent
        val eligible = peers.filter { it.epoch == currentEpoch && it.bonded && it.hfpConnected &&
            validAddress.matches(it.address) && !it.address.equals("00:00:00:00:00:00", true) }
        if (eligible.size > 1) return Decision.WaitForSinglePhone
        val peer = eligible.singleOrNull() ?: return Decision.WaitForPhone
        return when {
            peer.offersIap2 && carPlayWireless -> Decision.StartCarPlay(peer.address)
            !peer.offersIap2 && androidAutoWireless -> Decision.AwaitAndroidAuto(peer.address)
            else -> Decision.WaitForPhone
        }
    }

    fun permitsAndroidAuto(decision: Decision, callerAddress: String): Boolean =
        decision is Decision.AwaitAndroidAuto && decision.address.equals(callerAddress, ignoreCase = true)
}
