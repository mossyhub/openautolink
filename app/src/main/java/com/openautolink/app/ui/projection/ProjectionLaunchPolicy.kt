package com.openautolink.app.ui.projection

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** A ViewModel launch request, not a recomposition/reconnect timer. */
internal class ProjectionLaunchPolicy {
    class CarPlayLaunch internal constructor()

    private var requested = false
    private var carPlayLaunch: CarPlayLaunch? = null

    @Synchronized fun suppress() { requested = true; carPlayLaunch = null }

    @Synchronized fun isCurrent(ticket: CarPlayLaunch): Boolean = carPlayLaunch === ticket

    /** Wait only for this launch to clear a temporary owner, with one non-renewable deadline. */
    suspend fun awaitUnblocked(
        ticket: CarPlayLaunch,
        eligible: suspend () -> Boolean,
        blocked: () -> Boolean,
        onReady: suspend () -> Unit = {},
    ): Boolean =
        withTimeoutOrNull(120_000L) {
            while (isCurrent(ticket) && eligible() && isCurrent(ticket)) {
                if (!blocked()) {
                    onReady()
                    return@withTimeoutOrNull true
                }
                delay(750L)
            }
            false
        } == true

    @Synchronized fun request(
        carPlayEnabled: Boolean,
        configured: Boolean,
        ignitionOff: Boolean,
        connectAndroidAuto: () -> Unit,
        connectCarPlay: (CarPlayLaunch) -> Unit,
        showSetup: () -> Unit,
    ) {
        if (requested) return
        requested = true
        when {
            !carPlayEnabled -> connectAndroidAuto()
            !configured || ignitionOff -> showSetup()
            else -> connectCarPlay(CarPlayLaunch().also { carPlayLaunch = it })
        }
    }
}
