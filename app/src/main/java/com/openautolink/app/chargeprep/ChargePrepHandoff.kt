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

    /**
     * Must stay under Android's 10 s background-launch grace after an activity start, yet leave time
     * for the countdown Maps runs on its Start button.
     */
    const val RETURN_DELAY_MS = 8_500L
    /** Time for Maps to finish starting the route once the car says it is navigating. */
    const val CONFIRMED_SETTLE_MS = 1_500L
    /** How long picking a charger by hand may take before OAL stops waiting to come back. */
    const val BROWSE_WAIT_MS = 3 * 60_000L
    private const val LOCATE_TIMEOUT_MS = 8_000L

    /** A place search, because Maps resolves a bare address to the shop there rather than its chargers. */
    fun chargerSearchUri(address: String, network: ChargerNetwork): String {
        require(address.isNotBlank())
        return "google.navigation:q=${encode("${network.searchName} near $address")}"
    }

    /** Google's documented form for a destination that is itself a charging station. */
    fun chargingStationUri(network: ChargerNetwork, latitude: Double, longitude: Double, powerKw: Int?): String =
        buildString {
            append("google.navigation:q=").append(latitude).append(',').append(longitude)
            append("&q_type=1&q_name=").append(encode(network.searchName))
            if (powerKw != null) append("&q_power_output_kw=").append(powerKw)
        }

    /** For map apps that share no destination: a charger list the driver picks from. */
    fun browseChargersUri(network: ChargerNetwork): String =
        if (network == ChargerNetwork.ANY) "geo:0,0?c=electric_vehicle_charging_station"
        else "geo:0,0?q=${encode(network.searchName)}"

    fun ratedPowerKw(forecast: VehicleEnergyForecast?): Int? =
        forecast?.nextChargingStop?.maximumRatedPowerWatts?.takeIf { it > 0 }
            ?.let { (it / 1000.0).roundToInt() }?.takeIf { it > 0 }

    fun mapsIntent(uri: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        .setPackage(MAPS_PACKAGE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun returnIntent(context: Context): Intent = Intent(context, MainActivity::class.java).addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    fun sendRoute(context: Context, address: String, network: ChargerNetwork, mute: Boolean) {
        launch(context, chargerSearchUri(address, network), address.takeIf { mute })
        ChargePrepMute.markSent(address)
    }

    fun browseChargers(context: Context, network: ChargerNetwork) {
        CarNavigationFocus.start(context)
        context.startActivity(ChargePrepLaunchActivity.browseIntent(context, browseChargersUri(network)))
    }

    /** Returns false when the car cannot turn the address into a location. */
    suspend fun sendAsCharger(
        context: Context,
        address: String,
        network: ChargerNetwork,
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
        launch(context, chargingStationUri(network, location.latitude, location.longitude, powerKw),
            address.takeIf { mute }, startPrompt = true)
        ChargePrepMute.markSent(address)
        return true
    }

    @Suppress("DEPRECATION")
    private fun geocode(context: Context, address: String): Address? =
        Geocoder(context).getFromLocationName(address, 1)?.firstOrNull()

    private fun launch(context: Context, uri: String, muteDestination: String?, startPrompt: Boolean = false) {
        CarNavigationFocus.start(context)
        context.startActivity(ChargePrepLaunchActivity.intent(context, uri, muteDestination, startPrompt))
    }

    private fun encode(value: String): String = Uri.encode(value).replace("%20", "+")
}
