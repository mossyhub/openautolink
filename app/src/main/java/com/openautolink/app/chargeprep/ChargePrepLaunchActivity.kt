package com.openautolink.app.chargeprep

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.openautolink.app.diagnostics.DiagnosticLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Starting this screen is what lets OAL come back to the front after Maps covers it. */
class ChargePrepLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra(EXTRA_URI)
        if (savedInstanceState == null && uri != null) openMaps(uri, intent.getBooleanExtra(EXTRA_RETURN, false))
        finish()
    }

    private fun openMaps(uri: String, returnToOal: Boolean) {
        val focusMark = CarNavigationFocus.mark()
        val opened = runCatching { startActivity(ChargePrepHandoff.mapsIntent(uri)) }
        // The route holds the driver's destination, so only the outcome is logged.
        DiagnosticLog.i("chargeprep", "maps handoff opened=${opened.isSuccess} return=$returnToOal " +
            "error=${opened.exceptionOrNull()?.javaClass?.simpleName}")
        val mute = intent.getStringExtra(EXTRA_MUTE)
        if (opened.isFailure) {
            Toast.makeText(this, "The car's Google Maps couldn't open this route", Toast.LENGTH_LONG).show()
        } else if (returnToOal) {
            returnWhenNavigating(applicationContext, focusMark, mute)
        } else {
            // The driver still has to tap Start in Maps, so there is nothing to wait for here.
            mute?.let(ChargePrepMute::mute)
        }
    }

    /** Outlives this screen. Returns early once the car reports navigation, and by the deadline regardless. */
    private fun returnWhenNavigating(app: Context, focusMark: Long, mute: String?) {
        CoroutineScope(Dispatchers.Main).launch {
            val signalled = withTimeoutOrNull(
                ChargePrepHandoff.RETURN_DELAY_MS - ChargePrepHandoff.CONFIRMED_SETTLE_MS) {
                CarNavigationFocus.awaitMapsAfter(focusMark)
            } != null
            delay(ChargePrepHandoff.CONFIRMED_SETTLE_MS)
            val watching = CarNavigationFocus.available
            val confirmed = signalled || CarNavigationFocus.mapsNavigating() == true
            if (mute != null) {
                // Without confirmation the phone may be the only one giving directions.
                if (confirmed || !watching) ChargePrepMute.mute(mute)
                else Toast.makeText(app, "Couldn't confirm the car's Maps is navigating. Android Auto directions stay on.",
                    Toast.LENGTH_LONG).show()
            }
            val returned = runCatching { app.startActivity(ChargePrepHandoff.returnIntent(app)) }
            DiagnosticLog.i("chargeprep",
                "return requested=${returned.isSuccess} watching=$watching confirmed=$confirmed")
        }
    }

    companion object {
        private const val EXTRA_URI = "uri"
        private const val EXTRA_RETURN = "return"
        private const val EXTRA_MUTE = "mute"

        internal fun intent(context: Context, uri: String, returnToOal: Boolean, muteDestination: String?): Intent =
            Intent(context, ChargePrepLaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_URI, uri)
                .putExtra(EXTRA_RETURN, returnToOal)
                .putExtra(EXTRA_MUTE, muteDestination)
    }
}
