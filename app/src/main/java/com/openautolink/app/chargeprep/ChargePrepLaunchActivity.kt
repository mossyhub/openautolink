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
        if (savedInstanceState == null && uri != null) openMaps(uri)
        finish()
    }

    private fun openMaps(uri: String) {
        val focusMark = CarNavigationFocus.mark()
        val opened = runCatching { startActivity(ChargePrepHandoff.mapsIntent(uri)) }
        // The route holds the driver's destination, so only the outcome is logged.
        DiagnosticLog.i("chargeprep", "maps handoff opened=${opened.isSuccess} " +
            "error=${opened.exceptionOrNull()?.javaClass?.simpleName}")
        if (opened.isFailure) {
            Toast.makeText(this, "The car's Google Maps couldn't open this route", Toast.LENGTH_LONG).show()
        } else if (intent.getBooleanExtra(EXTRA_BROWSE, false)) {
            Toast.makeText(this, "Pick your charger and tap Start. Reopen OpenAutoLink if it doesn't come back.",
                Toast.LENGTH_LONG).show()
            returnAfterBrowsing(applicationContext, focusMark)
        } else {
            if (intent.getBooleanExtra(EXTRA_START_PROMPT, false)) {
                Toast.makeText(this, "Tap Start if Maps asks. Returning to OpenAutoLink in about 8 seconds.",
                    Toast.LENGTH_LONG).show()
            }
            returnWhenNavigating(applicationContext, focusMark, intent.getStringExtra(EXTRA_MUTE))
        }
    }

    /** Never interrupts the driver's choice. Android may refuse this late return, so it is only an attempt. */
    private fun returnAfterBrowsing(app: Context, focusMark: Long) {
        CoroutineScope(Dispatchers.Main).launch {
            withTimeoutOrNull(ChargePrepHandoff.BROWSE_WAIT_MS) {
                CarNavigationFocus.awaitMapsAfter(focusMark)
            } ?: return@launch
            delay(ChargePrepHandoff.CONFIRMED_SETTLE_MS)
            val requested = runCatching { app.startActivity(ChargePrepHandoff.returnIntent(app)) }
            DiagnosticLog.i("chargeprep", "return after browsing requested=${requested.isSuccess}")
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
            if (confirmed || !watching) {
                mute?.let(ChargePrepMute::mute)
            } else {
                // The phone may be the only one giving directions, so it stays audible.
                Toast.makeText(app, "Couldn't confirm the car's Maps started the route. Open Maps and check it. " +
                    "Android Auto directions stay on.", Toast.LENGTH_LONG).show()
            }
            val returned = runCatching { app.startActivity(ChargePrepHandoff.returnIntent(app)) }
            DiagnosticLog.i("chargeprep",
                "return requested=${returned.isSuccess} watching=$watching confirmed=$confirmed")
        }
    }

    companion object {
        private const val EXTRA_URI = "uri"
        private const val EXTRA_START_PROMPT = "start_prompt"
        private const val EXTRA_MUTE = "mute"
        private const val EXTRA_BROWSE = "browse"

        internal fun browseIntent(context: Context, uri: String): Intent =
            intent(context, uri, muteDestination = null, startPrompt = false).putExtra(EXTRA_BROWSE, true)

        internal fun intent(context: Context, uri: String, muteDestination: String?, startPrompt: Boolean): Intent =
            Intent(context, ChargePrepLaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_URI, uri)
                .putExtra(EXTRA_START_PROMPT, startPrompt)
                .putExtra(EXTRA_MUTE, muteDestination)
    }
}
