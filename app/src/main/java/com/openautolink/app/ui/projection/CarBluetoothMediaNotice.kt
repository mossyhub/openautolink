package com.openautolink.app.ui.projection

import android.app.Activity
import android.content.ContextWrapper
import android.view.Display
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openautolink.app.ui.diagnostics.MicrophoneDiagnosticPark
import com.openautolink.app.ui.settings.VehiclePhoneSettingsLauncher

internal const val CAR_BLUETOOTH_MEDIA_MESSAGE =
    "The car’s Bluetooth media is connected to a phone. This can make CarPlay music pause. " +
        "While parked, turn off Media audio for your iPhone in the car’s phone settings."

/**
 * Shown while the car's own Bluetooth media links stay connected during CarPlay audio. They make the
 * vehicle a second controller of the phone, which can pause CarPlay music. Opening the car's phone
 * settings is parked-only and, unlike Switch phone, never ends projection.
 *
 * [alwaysInPark] is the live Settings → Input → Driving restrictions choice, passed in from the
 * projection UI state. Like the Android Bluetooth settings button and the Switch-phone action, this
 * button treats that override as "parked" so all parked-only actions agree.
 *
 * [expanded] is hoisted (ProjectionViewModel) so Hide survives the notice leaving the screen.
 */
@Composable
internal fun CarBluetoothMediaNotice(
    alwaysInPark: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var status by remember { mutableStateOf<String?>(null) }
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = remember(view) {
        generateSequence(view.context) { (it as? ContextWrapper)?.baseContext?.takeUnless { base -> base === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    Row(modifier.padding(8.dp).widthIn(max = 432.dp).clip(RoundedCornerShape(12.dp))
        .background(Color(0xE6000000)).testTag("carBluetoothMediaNotice"),
        verticalAlignment = Alignment.CenterVertically) {
        if (expanded) {
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Text(CAR_BLUETOOTH_MEDIA_MESSAGE, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                status?.let { Text(it, color = Color.White, style = MaterialTheme.typography.bodySmall) }
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = {
                    fun foreground() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        view.isAttachedToWindow && view.display?.displayId == Display.DEFAULT_DISPLAY
                    status = VehiclePhoneSettingsLauncher.launch(activity, foreground()) {
                        alwaysInPark || MicrophoneDiagnosticPark.isFreshPark()
                    }.message
                }, modifier = Modifier.testTag("carBluetoothMediaSettings")) { Text("Phone settings", color = Color.White) }
                TextButton(onClick = { onExpandedChange(false); status = null },
                    modifier = Modifier.testTag("carBluetoothMediaHide")) { Text("Hide", color = Color.White) }
            }
        } else {
            TextButton(onClick = { onExpandedChange(true) }, modifier = Modifier.testTag("carBluetoothMediaShow")) {
                Text("Bluetooth media on", color = Color.White)
            }
        }
    }
}
