package com.openautolink.app.chargeprep

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openautolink.app.diagnostics.DiagnosticLog
import com.openautolink.app.ui.settings.SettingsToggleRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Battery prep as GM's Charge Assist reports it. Its notification is up while the car says prep is
 * active or the battery is at target; the car property behind it isn't shared with other apps.
 */
internal object PrepStatus {
    const val CHARGE_ASSIST = "com.gm.energyassist"
    private const val ENERGY = "com.gm.hmi.energy"
    private const val PREP_ID = 123456
    /** The same id is reused on another channel for "Monitoring Your Route", which isn't prep. */
    private const val PREP_CHANNEL = "ea_notification_high_priority"
    private const val PREP_TITLE = "Preparing Battery for Fast Charging"

    private val _running = MutableStateFlow<Boolean?>(null)
    /** Null until the car lets OAL read its notifications. */
    val running: StateFlow<Boolean?> = _running.asStateFlow()

    private val _lastTitle = MutableStateFlow<String?>(null)
    /** Latest title from GM's charging apps, in case this car words it differently. */
    val lastTitle: StateFlow<String?> = _lastTitle.asStateFlow()

    fun isFromChargingApps(sbn: StatusBarNotification) = sbn.packageName == CHARGE_ASSIST || sbn.packageName == ENERGY

    fun isPrep(sbn: StatusBarNotification): Boolean = isFromChargingApps(sbn) &&
        ((sbn.packageName == CHARGE_ASSIST && sbn.id == PREP_ID && sbn.notification.channelId == PREP_CHANNEL) ||
            title(sbn) == PREP_TITLE)

    fun update(active: List<StatusBarNotification>) {
        val relevant = active.filter(::isFromChargingApps)
        relevant.maxByOrNull { it.postTime }?.let(::title)?.let { _lastTitle.value = it }
        val now = relevant.any(::isPrep)
        if (_running.value != now) DiagnosticLog.i("chargeprep", "car reports battery prep running=$now")
        _running.value = now
    }

    fun disconnected() { _running.value = null }

    private fun title(sbn: StatusBarNotification): String? =
        sbn.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }

    // The listener's own enabled state is the setting, so while off Android can't start it at all.
    fun component(context: Context) = ComponentName(context, PrepStatusListener::class.java)

    fun isEnabled(context: Context): Boolean = context.packageManager.getComponentEnabledSetting(component(context)) ==
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setEnabled(context: Context, enabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(component(context),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
        if (!enabled) { disconnected(); _lastTitle.value = null }
        else if (hasAccess(context)) runCatching { NotificationListenerService.requestRebind(component(context)) }
    }

    fun hasAccess(context: Context): Boolean = runCatching {
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))
    }.getOrDefault(false)

    /** False when the car has no such settings screen. */
    fun openAccessSettings(context: Context): Boolean = listOf(
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString()),
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
    ).any { intent ->
        val opened = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        DiagnosticLog.i("chargeprep", "notification access screen ${intent.action?.substringAfterLast('.')} " +
            "opened=${opened.isSuccess} error=${opened.exceptionOrNull()?.javaClass?.simpleName}")
        opened.isSuccess
    }
}

/** Off until the driver opts in. Notifications from other apps are ignored and never logged. */
class PrepStatusListener : NotificationListenerService() {
    override fun onListenerConnected() = refresh()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (PrepStatus.isFromChargingApps(sbn)) refresh()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (PrepStatus.isFromChargingApps(sbn)) refresh()
    }

    override fun onListenerDisconnected() = PrepStatus.disconnected()

    private fun refresh() {
        runCatching { activeNotifications?.toList().orEmpty() }
            .onSuccess(PrepStatus::update).onFailure { PrepStatus.disconnected() }
    }
}

/** Information only. Absorbs taps, which would otherwise press whatever the phone shows underneath. */
@Composable
internal fun PrepStatusBanner(modifier: Modifier = Modifier) {
    val running by PrepStatus.running.collectAsStateWithLifecycle()
    var wasRunning by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    LaunchedEffect(running) {
        stopped = wasRunning && running == false
        wasRunning = running == true
        if (stopped) { delay(STOPPED_NOTICE_MS); stopped = false }
    }
    val text = when {
        running == true -> "Battery prep on"
        stopped -> "Battery prep stopped"
        else -> return
    }
    Text(text, modifier.background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
        .pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
        }
        .padding(horizontal = 16.dp, vertical = 4.dp).testTag("prepStatusBanner"),
        color = Color.White, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun PrepStatusSetting() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(PrepStatus.isEnabled(context)) }
    var access by remember { mutableStateOf(PrepStatus.hasAccess(context)) }
    var unavailable by remember { mutableStateOf(false) }
    val running by PrepStatus.running.collectAsStateWithLifecycle()
    val lastTitle by PrepStatus.lastTitle.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        access = PrepStatus.hasAccess(context)
        onPauseOrDispose { }
    }
    SettingsToggleRow(
        label = "Show prep status",
        checked = enabled,
        onCheckedChange = { PrepStatus.setEnabled(context, it); enabled = it; unavailable = false },
        controlModifier = Modifier.testTag("prepStatusSetting"),
    ) {
        Text("Show prep status", style = MaterialTheme.typography.bodyLarge)
        Text("Shows when the car says it’s preparing the battery, and when it stops. Needs notification access. " +
            "OAL only uses notifications from the car’s charging apps.", style = MaterialTheme.typography.bodyMedium)
        if (enabled) Text(when {
            !access -> "Notification access is off."
            running == null -> "Waiting for the car’s notifications."
            running == true -> "Battery prep is on."
            else -> "Battery prep isn’t running."
        } + (lastTitle?.let { " Last charging message: “$it”." } ?: ""),
            Modifier.testTag("prepStatusState"), style = MaterialTheme.typography.bodyMedium)
        if (unavailable) Text("This car doesn’t offer a notification access screen.",
            Modifier.testTag("prepStatusUnavailable"), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium)
    }
    if (enabled && !access) TextButton(onClick = { unavailable = !PrepStatus.openAccessSettings(context) },
        modifier = Modifier.testTag("prepStatusAccess")) { Text("Open notification access") }
}

private const val STOPPED_NOTICE_MS = 10_000L
