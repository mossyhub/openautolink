package com.shilapi.xcertplay.airplay

/** Finite startup receipts. No peer identity, network parameters, or protocol payload. */
enum class Iap2TunnelMilestone(private val label: String) {
    SETUP_REQUESTED("setup-requested"),
    SETUP_REJECTED("setup-rejected"),
    LISTENER_BOUND("listener-bound"),
    SETUP_REPLY_SENT("setup-reply-sent"),
    TCP_CONNECTED("tcp-connected"),
    FIRST_DATA("first-data"),
    RUNTIME_STARTED("runtime-started"),
    IDENTIFICATION_PASSED("identification-passed"),
    AUTHENTICATED("authenticated"),
    TRANSPORT_ENDED("transport-ended"),
    IDENTIFICATION_FAILED("identification-failed"),
    AUTHENTICATION_FAILED("authentication-failed"),
    RUNTIME_REJECTED("runtime-rejected"),
    DEADLINE_PROJECTION_RETAINED("deadline-projection-retained"),
    DEADLINE_NO_PROJECTION("deadline-no-projection");

    val receipt: String = "CarPlay iap2-tunnel stage=$label"

    companion object {
        private val byReceipt = entries.associateBy { it.receipt }
        fun fromReceipt(message: String): Iap2TunnelMilestone? = byReceipt[message]
    }
}
