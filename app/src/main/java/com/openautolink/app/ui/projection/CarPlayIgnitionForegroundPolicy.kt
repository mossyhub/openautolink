package com.openautolink.app.ui.projection

/** Exact drive wake edge; this policy never starts projection or changes ownership. */
internal object CarPlayIgnitionForegroundPolicy {
    fun shouldRestore(previous: Int?, current: Int?, androidAutoEnabled: Boolean, carPlayEnabled: Boolean): Boolean =
        previous == 2 && current == 4 && (androidAutoEnabled || carPlayEnabled)

    suspend fun restoreAfterPreferences(
        previous: Int?, current: Int?, androidAutoEnabled: () -> Boolean, carPlayEnabled: suspend () -> Boolean,
        driveStillRunning: () -> Boolean, launch: () -> Unit,
    ) {
        if (!shouldRestore(previous, current, true, false) || !driveStillRunning()) return
        val enabled = carPlayEnabled()
        if (shouldRestore(previous, current, androidAutoEnabled(), enabled) && driveStillRunning()) launch()
    }
}
