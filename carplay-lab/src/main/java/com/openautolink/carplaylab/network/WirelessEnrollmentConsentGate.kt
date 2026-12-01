package com.openautolink.carplaylab.network

import com.shilapi.xcertplay.iap2.wire.Iap2Frame

/** Called only on the exact selected, identified and MFi-qualified bootstrap after OAL opt-in.
 * Native/OAL consent plus the phone's real Wi-Fi/session request authorize TOFU, not BT key binding.
 * Transport identity/availability notifications alone never authorize credential disclosure. */
class WirelessEnrollmentConsentGate {
    var isAuthorized: Boolean = false
        private set

    /** A real request/availability frame from the selected, MFi-qualified bootstrap. */
    fun observe(frame: Iap2Frame): Boolean {
        val qualifies = when (frame.messageId) {
            0x5702 -> frame.payload.isEmpty()
            0x4300 -> runCatching {
                com.shilapi.xcertplay.iap2.message.Iap2CarPlayMessages.availability(frame).wireless?.available == true
            }.getOrDefault(false)
            else -> false
        }
        if (qualifies) isAuthorized = true
        return qualifies
    }

    /** Never disclose Wi-Fi configuration for a transport notification by itself. A notification
     * may trigger the protocol's bounded resend only after a real request authorized this exact
     * selected, identified and MFi-qualified bootstrap. EndpointOffer enforces the resend budget. */
    fun mayReplyTo(frame: Iap2Frame): Boolean = isAuthorized && when (frame.messageId) {
        0x5702 -> frame.payload.isEmpty()
        0x4300 -> runCatching {
            com.shilapi.xcertplay.iap2.message.Iap2CarPlayMessages.availability(frame).wireless?.available == true
        }.getOrDefault(false)
        0x4e0e -> true
        else -> false
    }
}
