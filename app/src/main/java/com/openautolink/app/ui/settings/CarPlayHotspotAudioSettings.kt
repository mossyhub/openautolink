@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.openautolink.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Bluetooth media fallback is not the Bluetooth hands-free call selector. */
@Composable
internal fun CarPlayHotspotAudioSettings(viewModel: SettingsViewModel) {
    val settings by viewModel.carPlaySettings.collectAsStateWithLifecycle()
    val wiredOnly by viewModel.wiredOnly.collectAsStateWithLifecycle()
    val loaded by viewModel.carPlaySettingsLoaded.collectAsStateWithLifecycle()
    val saving by viewModel.carPlaySettingsSaving.collectAsStateWithLifecycle()
    if (!loaded || !settings.enabled) return

    if (!wiredOnly && settings.connectionMode == "wireless" && !settings.sharedWifiOverride) {
        AudioSectionTitle("Car hotspot audio")
        SettingsGroup {
            Text("CarPlay · Applies on the next connection", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioChoice("CarPlay audio", !settings.hotspotBluetoothAudio, "hotspotCarPlayAudio", !saving) {
                    viewModel.updateCarPlayHotspotAudio(bluetoothMedia = false)
                }
                AudioChoice("Bluetooth media fallback", settings.hotspotBluetoothAudio, "hotspotBluetoothAudio", !saving) {
                    viewModel.updateCarPlayHotspotAudio(bluetoothMedia = true)
                }
            }
            SettingsHelp(if (settings.hotspotBluetoothAudio)
                "CarPlay audio and microphone are off. Enable Media audio for the iPhone and select Bluetooth in the car’s Audio app."
            else "Keeps music, navigation and Siri on CarPlay. To use Bluetooth for phone calls only, change Call handling below.")
        }
    }

    AudioSectionTitle("CarPlay media status")
    SettingsGroup {
        SettingsToggleRow(label = "Hide CarPlay playing status",
            checked = settings.hideCarPlayPlayingStatus,
            onCheckedChange = viewModel::updateHideCarPlayPlayingStatus,
            enabled = !saving && (wiredOnly || !settings.useCarBluetoothAudio),
            controlModifier = Modifier.testTag("hideCarPlayPlayingStatus")) {
            Text("CarPlay audio · Applies on the next connection",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsHelp("Keeps the car from seeing CarPlay’s Playing status. Audio and media commands are unchanged. " +
            "Turn this off if the car won’t select the OpenAutoLink audio source.")
    }
}