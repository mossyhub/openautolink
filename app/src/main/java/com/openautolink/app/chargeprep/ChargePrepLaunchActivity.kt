package com.openautolink.app.chargeprep

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.openautolink.app.diagnostics.DiagnosticLog

/** Starting this screen is what lets OAL come back to the front after Maps covers it. */
class ChargePrepLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra(EXTRA_URI)
        if (savedInstanceState == null && uri != null) openMaps(uri, intent.getBooleanExtra(EXTRA_RETURN, false))
        finish()
    }

    private fun openMaps(uri: String, returnToOal: Boolean) {
        val opened = runCatching { startActivity(ChargePrepHandoff.mapsIntent(uri)) }
        // The route holds the driver's destination, so only the outcome is logged.
        DiagnosticLog.i("chargeprep", "maps handoff opened=${opened.isSuccess} return=$returnToOal " +
            "error=${opened.exceptionOrNull()?.javaClass?.simpleName}")
        if (opened.isSuccess) intent.getStringExtra(EXTRA_MUTE)?.let(ChargePrepMute::mute)
        if (opened.isFailure) {
            Toast.makeText(this, "The car's Google Maps couldn't open this route", Toast.LENGTH_LONG).show()
        } else if (returnToOal) {
            val app = applicationContext
            Handler(Looper.getMainLooper()).postDelayed({
                val returned = runCatching { app.startActivity(ChargePrepHandoff.returnIntent(app)) }
                DiagnosticLog.i("chargeprep", "return requested=${returned.isSuccess}")
            }, ChargePrepHandoff.RETURN_DELAY_MS)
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
