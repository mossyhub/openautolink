package com.openautolink.app.ui.projection

/** Explicit commands are not equivalent to a passive peer-change notification. */
internal object GmProjectionCommands {
    enum class Route { WAIT, CARPLAY, ANDROID_AUTO }

    fun route(offersIap2: Boolean, carPlayAllowed: Boolean, returnToAndroidAuto: Boolean): Route = when {
        !offersIap2 -> Route.ANDROID_AUTO
        carPlayAllowed && !returnToAndroidAuto -> Route.CARPLAY
        else -> Route.WAIT
    }

    fun canReplace(ownedAddress: String?, selectedAddress: String, departed: Boolean, explicitRetry: Boolean): Boolean {
        if (ownedAddress == null) return false
        return if (ownedAddress.equals(selectedAddress, ignoreCase = true)) explicitRetry else departed
    }

    fun observesGmHandoff(
        gmPhonesAvailable: Boolean,
        wppTransport: Boolean,
    ): Boolean = gmPhonesAvailable && wppTransport
}
