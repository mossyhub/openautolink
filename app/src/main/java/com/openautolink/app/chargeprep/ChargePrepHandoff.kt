package com.openautolink.app.chargeprep

import android.content.Context
import android.content.Intent
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import com.openautolink.app.MainActivity
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.app.navigation.VehicleEnergyForecast
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Copies the phone's destination into the car's own Google Maps, which is what the car preconditions for. */
internal object ChargePrepHandoff {
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    /** Must stay under Android's 10 s background-launch grace after an activity start. */
    const val RETURN_DELAY_MS = 6_000L
    /** Time for Maps to finish starting the route once the car says it is navigating. */
    const val CONFIRMED_SETTLE_MS = 1_500L
    private const val LOCATE_TIMEOUT_MS = 8_000L

    fun directRouteUri(address: String): String {
        require(address.isNotBlank())
        return "google.navigation:q=${encode(address)}"
    }

    /** Marks the destination as a charger; Maps opens this on its route overview. */
    fun chargingStopUri(address: String, latitude: Double, longitude: Double, powerKw: Int?): String {
        require(address.isNotBlank())
        return buildString {
            append("google.navigation:q=").append(encode(address))
            append("&waypoints=").append(latitude).append("%2C").append(longitude)
            append("&waypoint_types=1")
            append("&waypoint_names=").append(encode(address))
            if (powerKw != null) append("&waypoint_power_outputs_kw=").append(powerKw)
        }
    }

    fun ratedPowerKw(forecast: VehicleEnergyForecast?): Int? =
        forecast?.nextChargingStop?.maximumRatedPowerWatts?.takeIf { it > 0 }
            ?.let { (it / 1000.0).roundToInt() }?.takeIf { it > 0 }

    fun mapsIntent(uri: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        .setPackage(MAPS_PACKAGE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun returnIntent(context: Context): Intent = Intent(context, MainActivity::class.java).addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    fun sendDirectRoute(context: Context, address: String, mute: Boolean) =
        launch(context, directRouteUri(address), returnToOal = true, address.takeIf { mute })
            .also { ChargePrepMute.markSent(address) }

    /** Returns false when the car cannot turn the address into a location. */
    suspend fun sendChargingStop(
        context: Context,
        address: String,
        powerKw: Int?,
        mute: Boolean,
        locate: (String) -> Address? = { geocode(context, it) },
    ): Boolean {
        // The lookup blocks and ignores cancellation, so it runs detached and only the wait is bounded.
        val lookup = CoroutineScope(Dispatchers.IO).async { runCatching { locate(address) }.getOrNull() }
        val location = withTimeoutOrNull(LOCATE_TIMEOUT_MS) { lookup.await() }
        if (location == null) {
            DiagnosticLog.w("chargeprep", "charger address could not be located")
            return false
        }
        launch(context, chargingStopUri(address, location.latitude, location.longitude, powerKw),
            returnToOal = false, address.takeIf { mute })
        ChargePrepMute.markSent(address)
        return true
    }

    @Suppress("DEPRECATION")
    private fun geocode(context: Context, address: String): Address? =
        Geocoder(context).getFromLocationName(address, 1)?.firstOrNull()

    private fun launch(context: Context, uri: String, returnToOal: Boolean, muteDestination: String?) {
        CarNavigationFocus.start(context)
        context.startActivity(ChargePrepLaunchActivity.intent(context, uri, returnToOal, muteDestination))
    }

    private fun encode(value: String): String = Uri.encode(value).replace("%20", "+")
}
