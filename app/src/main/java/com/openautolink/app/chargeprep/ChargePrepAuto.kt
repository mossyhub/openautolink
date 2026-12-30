package com.openautolink.app.chargeprep

import com.openautolink.app.navigation.VehicleEnergyForecast
import com.openautolink.app.navigation.VehicleEnergyForecastPolicy
import kotlin.math.abs
import kotlin.math.max

/** Decides when a phone route is certain enough to hand off without a tap. */
internal object ChargePrepAuto {
    /** Leaves out AC chargers, which top out near 22 kW. */
    const val MIN_FAST_CHARGER_WATTS = 40_000
    /** Lets a newly picked route settle before Maps covers the screen. */
    const val SETTLE_MS = 3_000L
    const val POLL_MS = 1_000L
    /** A reconnect or reroute must not keep interrupting for the same stop. */
    const val REPEAT_MS = 30 * 60_000L

    /** Maps covers the phone's directions for up to 8.5 s, so leave time to look again before a turn. */
    private const val CLEAR_SECONDS = 20
    const val MIN_CLEAR_METERS = 500
    /** Used when the car doesn't report its speed. */
    private const val ASSUMED_KMH = 130f

    private var lastDestination: String? = null
    private var lastSentMs = 0L

    /** True only when the fast charger in the forecast is the stop the address belongs to. */
    fun isFastCharger(
        forecast: VehicleEnergyForecast?,
        destinationDistanceMeters: Int?,
        destinationSinceMs: Long,
        nowMs: Long,
    ): Boolean {
        if (forecast == null || !VehicleEnergyForecastPolicy.isFresh(forecast, nowMs)) return false
        val watts = forecast.nextChargingStop?.maximumRatedPowerWatts ?: return false
        if (watts < MIN_FAST_CHARGER_WATTS) return false
        val stopMeters = forecast.energyAtNextStop?.distanceMeters?.takeIf { it >= 0 }
        if (stopMeters == null || destinationDistanceMeters == null) {
            return forecast.receivedAtElapsedMs >= destinationSinceMs
        }
        // Both describe the same route from about the same place.
        return abs(stopMeters - destinationDistanceMeters) <= max(500, destinationDistanceMeters / 10)
    }

    /** While driving, an unknown next turn counts as a close one. */
    fun isClearAhead(nextTurnMeters: Int?, speedKmh: Float?): Boolean {
        if (nextTurnMeters == null) return false
        val speed = speedKmh?.takeIf { it.isFinite() }?.let(::abs) ?: ASSUMED_KMH
        return nextTurnMeters >= max(MIN_CLEAR_METERS.toFloat(), speed / 3.6f * CLEAR_SECONDS)
    }

    /** Claims the one automatic send for this destination. */
    @Synchronized
    fun claim(destination: String, nowMs: Long): Boolean {
        if (destination == lastDestination && nowMs - lastSentMs < REPEAT_MS) return false
        lastDestination = destination
        lastSentMs = nowMs
        return true
    }

    @Synchronized
    internal fun reset() { lastDestination = null; lastSentMs = 0L }
}
