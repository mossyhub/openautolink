package com.openautolink.app.chargeprep

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.app.energy.GmChargingLauncher
import com.openautolink.app.ui.components.DraggableOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal object CarChargingScreen {
    /**
     * GM's Fast Charge Prep page is private, but this public screen brings the charging app back on
     * whatever page it was left on. An action or card extra could send it to another page instead.
     */
    fun lastPageIntent(): Intent = Intent(Intent.ACTION_MAIN)
        .setComponent(ComponentName(GmChargingLauncher.GM_ENERGY_PACKAGE,
            "com.gm.hmi.energy.ui.landingcard.BaseLandingCardActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun open(context: Context) = context.startActivity(
        Intent(context, CarChargingLaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Starting this screen is what lets OAL come back to the front after GM's screen covers it. */
class CarChargingLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openChargingTab()
        finish()
    }

    private fun openChargingTab() {
        val result = runCatching { startActivity(CarChargingScreen.lastPageIntent()) }.fold(
            { GmChargingLauncher.LaunchResult.Launched("last page") },
            { GmChargingLauncher.openChargingScreen(this) })
        DiagnosticLog.i("chargeprep", "car charging screen $result")
        val error = when (result) {
            is GmChargingLauncher.LaunchResult.Launched -> null
            GmChargingLauncher.LaunchResult.NotInstalled -> "GM's charging app wasn't found"
            is GmChargingLauncher.LaunchResult.Failed -> result.detail
        }
        if (error != null) {
            Toast.makeText(this, "The car's charging screen couldn't open: $error", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Tap Start. Returning to OpenAutoLink in about 8 seconds.", Toast.LENGTH_LONG).show()
        val app = applicationContext
        // Outlives this screen, which finishes as soon as GM's opens.
        CoroutineScope(Dispatchers.Main).launch {
            delay(ChargePrepHandoff.RETURN_DELAY_MS)
            val returned = runCatching { app.startActivity(ChargePrepHandoff.returnIntent(app)) }
            DiagnosticLog.i("chargeprep", "return from car charging requested=${returned.isSuccess}")
        }
    }
}

@Composable
internal fun CarChargingButton(visible: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val enabled by remember(context) { AppPreferences.getInstance(context).chargePrepCarScreen }
        .collectAsStateWithLifecycle(false)
    if (!enabled || !visible) return
    DraggableOverlay("overlay_manual_prep", Alignment.TopEnd, modifier) {
        FilledTonalButton(onClick = { CarChargingScreen.open(context) },
            modifier = Modifier.testTag("carChargingScreen")) { Text("Fast charge prep") }
    }
}
