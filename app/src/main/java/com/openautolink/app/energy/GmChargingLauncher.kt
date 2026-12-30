package com.openautolink.app.energy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Opens the GM Energy ("Charging") app's charging screen with a plain explicit Intent.
 *
 * Both entry points used here are exported with no permission guard in the GM Energy app
 * (com.gm.hmi.energy), so a normal app can start them — no signature/privileged access,
 * unlike the preconditioning trigger itself. This lands the
 * user on the Charging screen, one tap from Settings -> DC Fast Charge; it does NOT open
 * the fast-charge-prep toggle directly (that screen's host activity, SettingsDetailActivity,
 * is not exported) and does not start preconditioning.
 *
 * Primary: MainLauncherActivity + action SHOW_CHARGING_TAB_INTENT_ACTION (routes to the
 * charging tab). Fallbacks: BaseLandingCardActivity with cardfragmentId=0 (charging card),
 * then the package's default launcher Intent.
 */
object GmChargingLauncher {

    private const val TAG = "GmChargingLauncher"

    const val GM_ENERGY_PACKAGE = "com.gm.hmi.energy"
    private const val MAIN_LAUNCHER_ACTIVITY = "com.gm.hmi.energy.ui.main.MainLauncherActivity"
    private const val SHOW_CHARGING_TAB_ACTION = "SHOW_CHARGING_TAB_INTENT_ACTION"
    private const val LANDING_CARD_ACTIVITY = "com.gm.hmi.energy.ui.landingcard.BaseLandingCardActivity"
    private const val CARD_FRAGMENT_ID_TAG = "cardfragmentId"
    private const val CHARGE_CARD_ID = 0

    sealed interface LaunchResult {
        /** An activity was started. [via] names which route succeeded. */
        data class Launched(val via: String) : LaunchResult
        /** The GM Energy app is not installed / not visible to this app. */
        data object NotInstalled : LaunchResult
        /** The app is present but every launch route failed. */
        data class Failed(val detail: String) : LaunchResult
    }

    fun isGmEnergyInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getLaunchIntentForPackage(GM_ENERGY_PACKAGE) != null ||
            context.packageManager.getPackageInfo(GM_ENERGY_PACKAGE, 0) != null
    }.getOrDefault(false)

    /**
     * Try to open the GM charging screen. Attempts the charging-tab action first, then the
     * charging landing card, then the plain launcher Intent. Safe to call from any context;
     * adds FLAG_ACTIVITY_NEW_TASK so a non-Activity context can start it.
     */
    fun openChargingScreen(context: Context): LaunchResult {
        if (!isGmEnergyInstalled(context)) return LaunchResult.NotInstalled

        val attempts: List<Pair<String, () -> Intent>> = listOf(
            "charging-tab action" to {
                Intent(SHOW_CHARGING_TAB_ACTION).setComponent(
                    ComponentName(GM_ENERGY_PACKAGE, MAIN_LAUNCHER_ACTIVITY),
                )
            },
            "charging landing card" to {
                Intent().setComponent(
                    ComponentName(GM_ENERGY_PACKAGE, LANDING_CARD_ACTIVITY),
                ).putExtra(CARD_FRAGMENT_ID_TAG, CHARGE_CARD_ID)
            },
            "package launcher" to {
                context.packageManager.getLaunchIntentForPackage(GM_ENERGY_PACKAGE)
                    ?: error("no launcher intent")
            },
        )

        var lastError = "unknown"
        for ((label, build) in attempts) {
            try {
                val intent = build().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Log.i(TAG, "Opened GM charging via $label")
                return LaunchResult.Launched(label)
            } catch (e: Exception) {
                lastError = "$label: ${e.javaClass.simpleName}: ${e.message}"
                Log.w(TAG, "Route failed — $lastError")
            }
        }
        return LaunchResult.Failed(lastError)
    }
}
