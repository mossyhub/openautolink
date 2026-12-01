package com.openautolink.app.ui.projection

import com.openautolink.app.data.AppPreferences

internal object PhoneSwitcherPolicy {
    // Menu capability is independent of the retired floating-button visibility preference.
    fun visible(androidAutoEnabled: Boolean, transport: String, wirelessCarPlay: Boolean, usbOwner: Boolean): Boolean =
        !usbOwner && (wirelessCarPlay || androidAutoEnabled && transport.isNotEmpty() && transport != AppPreferences.DIRECT_TRANSPORT_USB)
}
