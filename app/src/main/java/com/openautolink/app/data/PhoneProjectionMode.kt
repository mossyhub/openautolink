package com.openautolink.app.data

/** Which phone protocols this installation will accept, independent of how they connect. */
internal enum class PhoneProjectionMode(val androidAuto: Boolean, val carPlay: Boolean, val tag: String) {
    ANDROID_AUTO(true, false, "androidAuto"),
    CARPLAY(false, true, "carPlay"),
    BOTH(true, true, "both");

    companion object {
        fun fromSaved(androidAuto: Boolean, carPlay: Boolean): PhoneProjectionMode = when {
            !carPlay -> ANDROID_AUTO
            !androidAuto -> CARPLAY
            else -> BOTH
        }
    }
}
