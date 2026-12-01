package com.openautolink.app.ui.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings

/** Opens owner-operated settings only. No pairing, profile, or projection commands. */
internal object VehiclePhoneSettingsLauncher {
    private const val GM_PHONES_ACTION = "com.gm.settings.app.PHONES"
    private val gmPhones = ComponentName("com.gm.hmi.connection", "com.gm.connection.phones.PhonesActivity")
    private const val RESOLVE_FLAGS = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY

    enum class Result(val message: String? = null) {
        GM_PHONES,
        BLUETOOTH_SETTINGS("GM Phones is unavailable. Opening Bluetooth settings instead."),
        UNAVAILABLE("Phone settings couldn’t open. Use the car’s own Settings screen."),
        PARK_REQUIRED("Park couldn’t be confirmed. Safely park and try again."),
        FOREGROUND_REQUIRED("Return to OpenAutoLink on the main screen and try again."),
    }

    fun checkLaunch(activity: Activity?, foregroundOnMainDisplay: Boolean, isFreshPark: () -> Boolean): Result? {
        if (activity == null || activity.isFinishing || activity.isDestroyed || !foregroundOnMainDisplay) {
            return Result.FOREGROUND_REQUIRED
        }
        if (!isFreshPark()) return Result.PARK_REQUIRED
        return null
    }

    fun launch(activity: Activity?, foregroundOnMainDisplay: Boolean, isFreshPark: () -> Boolean): Result {
        checkLaunch(activity, foregroundOnMainDisplay, isFreshPark)?.let { return it }
        requireNotNull(activity)

        // Archived GM AAOS 12 and 14 both advertise this action on the exported Phones activity.
        // Resolve the installed action as well, then pin the exact component. No Add Phone or SUW extras.
        val pm = activity.packageManager
        val gm = Intent(GM_PHONES_ACTION).setPackage(gmPhones.packageName)
        if (findPublicHandler(pm, gm) { it.component() == gmPhones && it.targetActivity == null } != null &&
            start(activity, Intent(GM_PHONES_ACTION).setComponent(gmPhones))) return Result.GM_PHONES

        // GM also advertises the generic action. Do not retry an unverified/denied GM target that way.
        val bluetooth = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        val fallback = findPublicHandler(pm, bluetooth) { it.packageName != gmPhones.packageName &&
            it.packageName != activity.packageName }
        if (fallback != null && start(activity, bluetooth.setComponent(fallback))) return Result.BLUETOOTH_SETTINGS
        return Result.UNAVAILABLE
    }

    private fun ActivityInfo.component() = ComponentName(packageName, name)

    private fun findPublicHandler(
        pm: PackageManager,
        intent: Intent,
        accepts: (ActivityInfo) -> Boolean,
    ): ComponentName? = try {
        pm.queryIntentActivities(intent, RESOLVE_FLAGS).asSequence()
            .mapNotNull { it.activityInfo }
            .firstOrNull { info ->
                accepts(info) && info.exported && info.enabled && info.applicationInfo.enabled &&
                    info.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
                    info.permission.isNullOrEmpty() && info.applicationInfo.permission.isNullOrEmpty()
            }?.component()
    } catch (_: SecurityException) {
        null
    }

    private fun start(activity: Activity, intent: Intent): Boolean = try {
        // Let the system own Back/task behavior (GM Phones is singleTask, with its own affinity).
        activity.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
