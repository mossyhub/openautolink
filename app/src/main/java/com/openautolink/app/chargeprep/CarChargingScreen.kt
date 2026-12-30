package com.openautolink.app.chargeprep

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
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
import com.openautolink.app.carplay.CarPlayForegroundVisibility
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.app.ui.components.DraggableOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal object CarChargingScreen {
    const val PACKAGE = "com.gm.hmi.energy"

    /**
     * GM's Fast Charge Prep page is private, but this public screen brings the charging app back on
     * whatever page it was left on. An action or card extra could send it to another page instead.
     */
    fun lastPageIntent(): Intent = plainIntent("$PACKAGE.ui.landingcard.BaseLandingCardActivity")

    /** The app's own start screen, opened as its icon would, for when there is no last page. */
    fun mainMenuIntent(): Intent = plainIntent("$PACKAGE.ui.main.MainLauncherActivity")

    private fun plainIntent(screen: String) = Intent(Intent.ACTION_MAIN)
        .setComponent(ComponentName(PACKAGE, screen)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun open(context: Context, mainMenu: Boolean = false) = context.startActivity(
        Intent(context, CarChargingLaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_MAIN_MENU, mainMenu))

    /**
     * With no page to go back to, because it was never opened or was force-stopped, GM's screen closes itself
     * and OAL is in front again. Two equal readings, so a passing resume while GM's screen opens does not count.
     */
    suspend fun closedItself(before: Long?): Boolean = withTimeoutOrNull(CLOSED_ITSELF_MS) {
        var last = before
        while (true) {
            delay(CLOSED_ITSELF_POLL_MS)
            val front = CarPlayForegroundVisibility.generation()
            if (front != null && front != before && front == last) break
            last = front
        }
    } != null

    const val EXTRA_MAIN_MENU = "main_menu"
    /** Covers a cold start of GM's app, but not a driver who has read the page and come back. */
    const val CLOSED_ITSELF_MS = 4_000L
    private const val CLOSED_ITSELF_POLL_MS = 250L
    /**
     * As long as Android's 10 s limit allows, because the driver has to find the page from the main screen.
     * GM's app then stays on that page, so the next press opens it.
     */
    const val MAIN_MENU_RETURN_MS = 9_000L
}

/** Starting this screen is what lets OAL come back to the front after GM's screen covers it. */
class CarChargingLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openChargingApp()
        finish()
    }

    private fun open(screen: Intent): Boolean {
        val opened = runCatching { startActivity(screen) }
        DiagnosticLog.i("chargeprep", "car charging screen=${screen.component?.shortClassName} " +
            "opened=${opened.isSuccess} error=${opened.exceptionOrNull()?.javaClass?.simpleName}")
        return opened.isSuccess
    }

    private fun openChargingApp() {
        val before = CarPlayForegroundVisibility.generation()
        val lastPage = !intent.getBooleanExtra(CarChargingScreen.EXTRA_MAIN_MENU, false) &&
            open(CarChargingScreen.lastPageIntent())
        if (!lastPage && !open(CarChargingScreen.mainMenuIntent())) {
            Toast.makeText(this, "The car's Charging app couldn't open", Toast.LENGTH_LONG).show()
            return
        }
        val hint = Toast.makeText(this, if (lastPage) "Tap Start. Returning to OpenAutoLink in about 8 seconds."
            else "Open Fast Charge Prep. Returning to OpenAutoLink in about 9 seconds.", Toast.LENGTH_LONG)
        hint.show()
        val app = applicationContext
        // Outlives this screen, which finishes as soon as GM's opens.
        CoroutineScope(Dispatchers.Main).launch {
            val openedAt = SystemClock.uptimeMillis()
            if (lastPage && CarChargingScreen.closedItself(before)) {
                hint.cancel()
                val opened = runCatching { CarChargingScreen.open(app, mainMenu = true) }
                DiagnosticLog.i("chargeprep", "car charging screen had no last page; main menu=${opened.isSuccess}")
                return@launch
            }
            val returnDelay = if (lastPage) ChargePrepHandoff.RETURN_DELAY_MS else CarChargingScreen.MAIN_MENU_RETURN_MS
            delay(returnDelay - (SystemClock.uptimeMillis() - openedAt))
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
