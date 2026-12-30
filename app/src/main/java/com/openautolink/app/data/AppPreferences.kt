package com.openautolink.app.data

import android.content.Context
import com.openautolink.carplaylab.network.ReceiverPortRole
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.openautolink.app.secondary.SecondaryOutputId
import com.openautolink.app.secondary.SecondaryOutputPreference
import com.openautolink.app.secondary.SecondaryPreferencesSnapshot
import com.openautolink.app.secondary.AaSecondaryRole
import com.openautolink.app.cluster.ClusterDisplayMode
import com.openautolink.app.cluster.ClusterOutputSelection
import com.openautolink.app.transport.aasdk.GalProtocolPolicy
import com.openautolink.app.video.SeedIdrPolicy
import com.openautolink.app.video.SeedIdrThresholds
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    produceMigrations = { context -> listOf(DisplayModeInstallMigration.forContext(context)) },
)

// Not a data class: do not generate a credential-bearing toString().
internal class EvContributionScope(
    val url: String, val token: String, val enabled: Boolean, val binding: String, val revision: Long = 0L,
) {
    fun sameAs(other: EvContributionScope): Boolean = revision == other.revision &&
        url == other.url && token == other.token && enabled == other.enabled && binding == other.binding
}

internal enum class EvGrantDecision { GRANTED, SUPERSEDED, NOT_PARKED }
internal enum class EvReceiverField { OFF, URL, TOKEN }
internal class EvReceiverWrite(val field: EvReceiverField, val value: String)

/**
 * App preferences backed by DataStore.
 */
class AppPreferences private constructor(private val dataStore: DataStore<Preferences>) {
    /** One process-owned observer per preference store. No optimistic wireless default. */
    val projectionConnectionPolicy = com.openautolink.app.transport.ProjectionConnectionPolicy()
    private val connectionPolicyScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val connectionPublicationLock = Any()
    @Volatile internal var currentWirelessPorts = WirelessPortSettings()
        private set

    private fun readWirelessPorts(row: Preferences): WirelessPortSettings {
        val profile = WirelessPortProfile.entries.find { it.name == row[PORT_PROFILE] }
            ?: WirelessPortProfile.GM_EV_AAOS
        val carPlay = CARPLAY_PORTS.mapValues { (role, key) ->
            row[key] ?: WirelessPortSettings.defaults.getValue(role)
        }
        val settings = WirelessPortSettings(profile, carPlay, row[WPP_PORTS] ?: WirelessPortSettings.DEFAULT_WPP)
        return if (settings.validationError() == null) settings else WirelessPortSettings()
    }

    internal val wirelessPorts = dataStore.data.map(::readWirelessPorts)
    private var publishedConnectionRevision = -1L
    init {
        connectionPolicyScope.launch {
            try {
                dataStore.data.collect(::publishConnectionAdmission)
            } catch (failure: Exception) {
                projectionConnectionPolicy.unavailable()
            }
        }
    }

    private fun publishConnectionAdmission(row: Preferences) = synchronized(connectionPublicationLock) {
        val revision = row[CONNECTION_ADMISSION_REVISION] ?: 0L
        // The committed edit may reach us before the collector drains an older snapshot.
        if (revision < publishedConnectionRevision) return@synchronized
        publishedConnectionRevision = revision
        currentWirelessPorts = readWirelessPorts(row)
        val wired = row[WIRED_ONLY] ?: false
        val aa = row[ANDROID_AUTO_ENABLED] ?: true
        val ask = row[ASK_AT_STARTUP] ?: false
        val cp = if (ask && aa && !wired) CarPlaySettings.decode(row[CARPLAY_SETTINGS]) else null
        val bothWireless = cp?.enabled == true && cp.connectionMode == "wireless" &&
            row[DIRECT_TRANSPORT] != DIRECT_TRANSPORT_USB
        projectionConnectionPolicy.observe(wired, aa, askAtStartup = ask, askForWirelessProtocol = bothWireless)
    }

    private fun MutablePreferences.advanceConnectionAdmissionRevision() {
        val revision = this[CONNECTION_ADMISSION_REVISION] ?: 0L
        check(revision < Long.MAX_VALUE)
        this[CONNECTION_ADMISSION_REVISION] = revision + 1
    }

    val wiredOnly: Flow<Boolean> = dataStore.data.map { it[WIRED_ONLY] ?: false }
    suspend fun setWiredOnly(enabled: Boolean) {
        dataStore.edit {
            if ((it[WIRED_ONLY] ?: false) != enabled) it.advanceConnectionAdmissionRevision()
            it[WIRED_ONLY] = enabled
        }
        // Save cannot return while a stale in-memory snapshot still grants wireless admission.
        kotlinx.coroutines.withTimeout(5_000) {
            projectionConnectionPolicy.state.first { it.loaded && it.wiredOnly == enabled }
        }
    }
    /** The shared UI opts in both wireless paths explicitly. USB-only preserves their setup. */
    internal suspend fun saveConnectionTransport(wired: Boolean) {
        saveProjectionAdmission(wired = wired)
    }

    val effectiveDirectTransport: Flow<String> = dataStore.data.map {
        if (it[WIRED_ONLY] == true || it[DIRECT_TRANSPORT] == DIRECT_TRANSPORT_USB) DIRECT_TRANSPORT_USB else DIRECT_TRANSPORT_WPP
    }
    val effectiveCarPlaySettings: Flow<CarPlaySettings> = dataStore.data.map {
        val stored = CarPlaySettings.decode(it[CARPLAY_SETTINGS])
        val saved = stored.copy(alwaysInPark = readAlwaysInPark(it, stored))
        if (it[WIRED_ONLY] == true) saved.copy(connectionMode = "usb") else saved
    }
    /** Optional release metadata shares the existing app store; construction performs no IO. */
    val releaseAnnouncements by lazy { com.openautolink.app.announcements.ReleaseAnnouncementStore(dataStore) }
    /** First subscription migrates atomically before observing; never enables or launches outputs.
     * Do not edit DataStore from inside its data transform: the transaction runs before collection.
     */
    val secondaryDisplayPreferences: Flow<SecondaryPreferencesSnapshot> = kotlinx.coroutines.flow.flow {
        // Resolve read failures before attempting a migration write, and avoid no-op edits
        // on every later subscription. The transaction still rechecks the marker atomically.
        if (dataStore.data.first()[SECONDARY_AA_CALIBRATED_DEFAULTS] != true) {
            dataStore.edit { migrateSecondaryCalibratedDefaults(it) }
        }
        emitAll(dataStore.data.map(::readSecondaryPreferences))
    }

    private fun migrateSecondaryCalibratedDefaults(values: androidx.datastore.preferences.core.MutablePreferences) {
        if (values[SECONDARY_AA_CALIBRATED_DEFAULTS] == true) return
        val current = readSecondaryPreferences(values)
        // Bad records remain byte-for-byte; repair can still trigger the migration later.
        if (current.error != null) return
        if (current.outputs.isNotEmpty()) {
            check(current.revision < Long.MAX_VALUE) { "Secondary display revision exhausted" }
            val next = current.copy(revision = current.revision + 1, outputs = current.outputs.mapValues { (_, value) ->
                value.copy(aaDensityDpi = com.openautolink.app.secondary.SecondaryCalibratedDefaults.AA_DENSITY_DPI,
                    layout = value.layout?.let { layout ->
                        layout.copy(aaDirectSafe = com.openautolink.app.secondary.SecondaryCalibratedDefaults.directSafe)
                    })
            })
            values[SECONDARY_DISPLAY_OUTPUTS] = SecondaryDisplayPreferences.encode(next)
        }
        // Encoding, bounds, IO and cancellation failures roll back this key with the record.
        values[SECONDARY_AA_CALIBRATED_DEFAULTS] = true
    }

    suspend fun getSecondaryDisplayPreferences(): SecondaryPreferencesSnapshot = secondaryDisplayPreferences.first()

    /** Atomic optimistic merge. Failure/cancellation propagates; no output is launched here. */
    suspend fun updateSecondaryDisplayPreferences(
        expectedRevision: Long,
        edits: Map<SecondaryOutputId, SecondaryOutputPreference>,
    ): SecondaryPreferencesSnapshot {
        require(expectedRevision >= 0)
        val frozenEdits = LinkedHashMap(edits)
        val committed = dataStore.edit { values ->
            migrateSecondaryCalibratedDefaults(values)
            val current = readSecondaryPreferences(values)
            check(current.error == null) { current.error ?: "Invalid secondary display record" }
            if (current.revision != expectedRevision) throw ConcurrentModificationException("Secondary display preferences changed")
            if (frozenEdits.isNotEmpty()) {
                check(current.revision < Long.MAX_VALUE) { "Secondary display revision exhausted" }
                val next = current.copy(revision = current.revision + 1, outputs = current.outputs + frozenEdits)
                values[SECONDARY_DISPLAY_OUTPUTS] = SecondaryDisplayPreferences.encode(next)
            }
        }
        return readSecondaryPreferences(committed)
    }

    /**
     * Caller MUST first resolve the one unambiguous exact existing GM_HOSTED receipt.
     * An opaque ID cannot prove OEM qualification. Never call for generic inventory/UI rows.
     * Adds durable intent only, grants no rendering privilege and leaves all legacy keys intact.
     */
    suspend fun migrateSecondaryClusterPreference(id: SecondaryOutputId): SecondaryPreferencesSnapshot {
        val committed = dataStore.edit { values ->
            migrateSecondaryCalibratedDefaults(values)
            val current = readSecondaryPreferences(values)
            check(current.error == null) { current.error ?: "Invalid secondary display record" }
            if (id !in current.outputs) {
                check(current.revision < Long.MAX_VALUE) { "Secondary display revision exhausted" }
                val legacy = current.legacyCluster.selection
                val migrated = SecondaryOutputPreference(legacy.mode != ClusterDisplayMode.OFF,
                    AaSecondaryRole.AUXILIARY, legacy.androidAuto, legacy.carPlay)
                values[SECONDARY_DISPLAY_OUTPUTS] = SecondaryDisplayPreferences.encode(current.copy(
                    revision = current.revision + 1, outputs = current.outputs + (id to migrated)))
            }
        }
        return readSecondaryPreferences(committed)
    }

    val carPlayCallPreferences: Flow<CarPlayCallPreferences> = dataStore.data.map {
        CarPlayCallPreferences.decode(it[CARPLAY_CALL_PREFERENCES])
    }
    suspend fun updateCarPlayCallPreferences(transform: (CarPlayCallPreferences) -> CarPlayCallPreferences) {
        dataStore.edit { values ->
            values[CARPLAY_CALL_PREFERENCES] = transform(CarPlayCallPreferences.decode(values[CARPLAY_CALL_PREFERENCES])).encode()
        }
    }


    companion object {
        @Volatile
        private var instance: AppPreferences? = null

        fun getInstance(context: Context): AppPreferences {
            return instance ?: synchronized(this) {
                instance ?: AppPreferences(context.applicationContext.dataStore).also {
                    instance = it
                }
            }
        }

        val SECONDARY_DISPLAY_OUTPUTS = stringPreferencesKey("secondary_display_outputs_v1")
        private val SECONDARY_AA_CALIBRATED_DEFAULTS = booleanPreferencesKey("secondary_aa_calibrated_defaults_v1")

        private fun readSecondaryPreferences(values: Preferences): SecondaryPreferencesSnapshot =
            // Preference keys compare by name, not value type. A typed getter would cast before
            // the decoder can reject a record persisted under this name with another type.
            SecondaryDisplayPreferences.read(values.asMap()[SECONDARY_DISPLAY_OUTPUTS], readClusterPreferences(values))

        /** Atomic CarPlay-only record; no Wi-Fi password or authentication material. */
        val CARPLAY_SETTINGS = stringPreferencesKey("carplay_settings_v1")
        val CARPLAY_CALL_PREFERENCES = stringPreferencesKey("carplay_call_preferences_v1")

        val VIDEO_AUTO_NEGOTIATE = booleanPreferencesKey("video_auto_negotiate")
        val VIDEO_CODEC = stringPreferencesKey("video_codec")
        val VIDEO_SEED_THRESHOLD_H264 = intPreferencesKey("video_seed_threshold_h264")
        val VIDEO_SEED_THRESHOLD_H265 = intPreferencesKey("video_seed_threshold_h265")
        val VIDEO_SEED_THRESHOLD_VP9 = intPreferencesKey("video_seed_threshold_vp9")
        val VIDEO_FPS = intPreferencesKey("video_fps")
        // v2 deliberately starts every existing install on verified GAL 6.0.
        // Choices made after this migration persist normally under the new key.
        val GAL_VERSION = stringPreferencesKey("gal_version_v2")
        /** Retained only to remove the former Boolean toggle on the next write. */
        val EXPERIMENTAL_GAL6 = booleanPreferencesKey("experimental_gal6")
        val DISPLAY_MODE = stringPreferencesKey("display_mode")
        /** OAL controls/text only; never used for projection DPI or video geometry. */
        val OAL_UI_SCALE_PERCENT = intPreferencesKey("oal_ui_scale_percent")
        val OVERLAY_BUTTON_SHAPE = stringPreferencesKey("overlay_button_shape")
        val MIC_SOURCE = stringPreferencesKey("mic_source")
        // Manual override for the head unit's Bluetooth MAC, advertised in
        // the AA ServiceDiscoveryResponse's bluetooth_service.car_address.
        // Some AAOS builds return empty / 02:00:00:00:00:00 / "None" from
        // both Settings.Secure["bluetooth_address"] and BluetoothAdapter
        // .getAddress(), and a few phones won't enter wireless AA pairing
        // without a valid car MAC. Users can read the real MAC from
        // AAOS Settings → About → Bluetooth address and paste it here.
        // Does NOT affect call audio routing — calls always follow the
        // phone's BT pairing settings, regardless of what's in the SDR.
        val BT_MAC_OVERRIDE = stringPreferencesKey("bt_mac_override")
        val SYNC_AA_THEME = booleanPreferencesKey("sync_aa_theme")
        val HIDE_AA_CLOCK = booleanPreferencesKey("hide_aa_clock")
        val HIDE_PHONE_SIGNAL = booleanPreferencesKey("hide_phone_signal")
        val HIDE_BATTERY_LEVEL = booleanPreferencesKey("hide_battery_level")
        val SEND_IMU_SENSORS = booleanPreferencesKey("send_imu_sensors")
        val DISTANCE_UNITS = stringPreferencesKey("distance_units") // "auto", "metric", or "imperial"
        val VIDEO_SCALING_MODE = stringPreferencesKey("video_scaling_mode")
        val HOTSPOT_SSID = stringPreferencesKey("hotspot_ssid")
        val HOTSPOT_PASSWORD = stringPreferencesKey("hotspot_password")

        /**
         * BSSID of the access point the phone should join for WPP.
         *
         * Auto-config receives the scanned AP BSSID from the companion over
         * the WPP config side channel. Manual entry remains available.
         * Gearhead hard-rejects empty, zero and broadcast MACs
         * (WIFI_INVALID_BSSID) before it will attempt projection.
         */
        val WPP_BSSID = stringPreferencesKey("wpp_bssid")

        /**
         * Network interface whose address is advertised to the phone.
         *
         * Defaults to [DEFAULT_WPP_AP_INTERFACE], the bridged SoftAP on AAOS.
         * Configurable because the name is OEM-specific, and picking the wrong
         * interface is silent: the phone joins the AP fine and then cannot reach
         * the head unit.
         */
        val WPP_AP_INTERFACE = stringPreferencesKey("wpp_ap_interface")


        /**
         * Exact frequency (MHz) of the car's hotspot, e.g. 5805. 0 = auto.
         *
         * The phone rejects the connection outright when our advertised channel
         * list does not overlap its own scan, so a precise value here is the
         * difference between working and NO_COMPATIBLE_WIFI_CHANNEL_FOUND.
         */
        val WPP_CHANNEL_MHZ = intPreferencesKey("wpp_channel_mhz")
        private val PORT_PROFILE = stringPreferencesKey("wireless_function_port_profile")
        private val CARPLAY_PORTS = ReceiverPortRole.entries.associateWith { stringPreferencesKey("wireless_carplay_${it.label}") }
        private val WPP_PORTS = stringPreferencesKey("wireless_wpp_tcp")
        val DIRECT_TRANSPORT = stringPreferencesKey("direct_transport")
        val MANUAL_IP_ENABLED = booleanPreferencesKey("manual_ip_enabled")
        val MANUAL_IP_ADDRESS = stringPreferencesKey("manual_ip_address")
        val AA_RESOLUTION = stringPreferencesKey("aa_resolution")
        val AA_DPI = intPreferencesKey("aa_dpi")
        // When true (default), ignore AA_DPI and compute density at
        // session start from the live render rect so AA UI ends up at the
        // same physical size as native AAOS apps on the same panel.
        // Formula mirrors GM's getScaledDensity:
        //   fWidth = renderRectWidthPx / (codecW - widthMargin)
        //   density = round(panelDpi / fWidth)
        // The render rect is full panel in fullscreen_immersive mode and
        // the inset-shrunk rect in system_ui_visible mode — so this
        // automatically tracks the user's display-mode choice.
        val AA_AUTO_DPI = booleanPreferencesKey("aa_auto_dpi")
        val AA_WIDTH_MARGIN = intPreferencesKey("aa_width_margin")
        val AA_HEIGHT_MARGIN = intPreferencesKey("aa_height_margin")
        val AA_AUTO_MARGINS = booleanPreferencesKey("aa_auto_margins")
        val AA_PIXEL_ASPECT = intPreferencesKey("aa_pixel_aspect")
        val AA_TARGET_LAYOUT_WIDTH_DP = intPreferencesKey("aa_target_layout_width_dp")
        val AA_VIEWING_DISTANCE_MM = intPreferencesKey("aa_viewing_distance_mm")
        val AA_DECODER_ADDITIONAL_DEPTH = intPreferencesKey("aa_decoder_additional_depth")

        // App-side settings
        val DRIVE_SIDE = stringPreferencesKey("drive_side")
        val GPS_FORWARDING = booleanPreferencesKey("gps_forwarding")
        // Force the phone to always see the car as parked. Off by default, in
        // which case the real VHAL gear/driving state is forwarded as-is.
        // Intended for bench/diagnostic use and for head units whose VHAL never
        // reports a usable gear. See issue #61.
        val WIRED_ONLY = booleanPreferencesKey("wired_only")
        private val ANDROID_AUTO_ENABLED = booleanPreferencesKey("android_auto_enabled")
        private val ASK_AT_STARTUP = booleanPreferencesKey("ask_wireless_phone_at_startup")
        private val CONNECTION_ADMISSION_REVISION = longPreferencesKey("connection_admission_revision")
        val ALWAYS_IN_PARK = booleanPreferencesKey("always_in_park")
        val CLUSTER_NAVIGATION = booleanPreferencesKey("cluster_navigation")
        val CLUSTER_DISPLAY_MODE = stringPreferencesKey("cluster_display_mode_v1")
        val CLUSTER_LAST_ENABLED_MODE = stringPreferencesKey("cluster_last_enabled_mode_v1")

        private fun readClusterPreferences(values: Preferences): ClusterOutputPreferences {
            val selection = readClusterOutputSelection(values)
            val last = if (selection.mode != ClusterDisplayMode.OFF) selection.mode else {
                val raw = values[CLUSTER_LAST_ENABLED_MODE]
                if (raw != null) ClusterDisplayMode.entries.find { it.name == raw && it != ClusterDisplayMode.OFF }
                else if (values[CLUSTER_DISPLAY_MODE] == null || values[CLUSTER_DISPLAY_MODE] == "OFF")
                    ClusterDisplayMode.NATIVE_ICONS else null
            }
            return ClusterOutputPreferences(selection, last)
        }
        val CLUSTER_ANDROID_AUTO = booleanPreferencesKey("cluster_android_auto_v1")
        val CLUSTER_CARPLAY = booleanPreferencesKey("cluster_carplay_v1")
        val CLUSTER_NATIVE_ICONS_WITH_MAP = booleanPreferencesKey("cluster_native_icons_with_map_v1")
        val CLUSTER_DIRECT_VIDEO_WINDOW = booleanPreferencesKey("cluster_direct_video_window_v1")

        private fun readClusterOutputSelection(values: Preferences): ClusterOutputSelection {
            val storedMode = values[CLUSTER_DISPLAY_MODE]
            val mode = if (storedMode == null) {
                if (values[CLUSTER_NAVIGATION] == false) ClusterDisplayMode.OFF
                else ClusterDisplayMode.NATIVE_ICONS
            } else {
                ClusterDisplayMode.entries.find { it.name == storedMode } ?: ClusterDisplayMode.OFF
            }
            return ClusterOutputSelection(
                mode = mode,
                androidAuto = values[CLUSTER_ANDROID_AUTO] ?: true,
                carPlay = values[CLUSTER_CARPLAY] ?: true,
                nativeIconsWithMap = values[CLUSTER_NATIVE_ICONS_WITH_MAP] ?: false,
                directVideoWindow = values[CLUSTER_DIRECT_VIDEO_WINDOW] ?: false,
            )
        }

        private fun requestsNativeIcons(selection: ClusterOutputSelection): Boolean =
            selection.mode == ClusterDisplayMode.NATIVE_ICONS ||
                (selection.mode == ClusterDisplayMode.MAP_VIDEO && selection.nativeIconsWithMap)
        val OVERLAY_STATS_BUTTON = booleanPreferencesKey("overlay_stats_button")
        val OVERLAY_PHONE_SWITCH_BUTTON = booleanPreferencesKey("overlay_phone_switch_button")
        val OVERLAY_RECONNECT_BUTTON = booleanPreferencesKey("overlay_reconnect_button")
        val FILE_LOGGING_ENABLED = booleanPreferencesKey("file_logging_enabled")
        val FILE_LOGGING_AUTOSTART_USB = booleanPreferencesKey("file_logging_autostart_usb")
        val LOGCAT_CAPTURE_ENABLED = booleanPreferencesKey("logcat_capture_enabled")
        // Maintainer "always log" mode (car app). When enabled, file logging
        // starts automatically whenever the projection screen comes up, so a
        // drive is captured without the user remembering to toggle it on. The
        // car app's logging is already connection-independent (it survives
        // disconnects/reconnects; it's only torn down in onCleared at app exit),
        // so this just removes the manual step. Persisted, default off.
        val LOG_PERSIST_ENABLED = booleanPreferencesKey("log_persist_enabled")

        // Maintainer-only diagnostic log upload. OFF by default. When enabled,
        // the user supplies their own endpoint URL + bearer token + a device
        // label; the floating Upload button on the projection screen zips the
        // recent log files and POSTs them. Never imposed on other users — the
        // button and the feature are entirely gated behind LOG_UPLOAD_ENABLED.
        val LOG_UPLOAD_ENABLED = booleanPreferencesKey("log_upload_enabled")
        // Separate, explicit consent for compact EV-only automatic contributions.
        // Existing upload credentials and LOG_UPLOAD_ENABLED never migrate into consent.
        val EV_CONTRIBUTION_CONSENT = booleanPreferencesKey("ev_contribution_consent_v1")
        val EV_CONTRIBUTION_BINDING = stringPreferencesKey("ev_contribution_binding_v2")
        private val EV_RECEIVER_REVISION = longPreferencesKey("ev_contribution_receiver_revision")

        // Floating "simulate ignition cycle" button. OFF by default, maintainer
        // tool. Reproduces the shutdown -> Bluetooth loss -> republish ->
        // reconnect path in the driveway, so that sequence can be exercised in
        // seconds instead of needing a real ignition cycle per attempt.
        val SIMULATE_IGNITION_BUTTON = booleanPreferencesKey("simulate_ignition_button")

        // Addresses the companion has answered on, most recent first.
        //
        // An optimisation, never a requirement. On the development phone the
        // address was identical across 29 sessions and four days, including 20h+
        // parks — but only because that phone is set to use its real MAC for
        // this network. Android randomises the MAC per network BY DEFAULT, and a
        // new MAC means a new DHCP lease, so for most users these addresses will
        // often be stale.
        //
        // So: try them first because a hit costs one fast probe against a ~5s
        // subnet scan, but never depend on them. The scan and the background
        // retry remain the paths that have to work.
        val KNOWN_PHONE_IPS = stringPreferencesKey("known_phone_ips")
        val LOG_UPLOAD_URL = stringPreferencesKey("log_upload_url")
        val LOG_UPLOAD_TOKEN = stringPreferencesKey("log_upload_token")
        val LOG_UPLOAD_DEVICE_LABEL = stringPreferencesKey("log_upload_device_label")

        // AA safe area (stable) insets — maps render, UI stays inside
        val SAFE_AREA_TOP = intPreferencesKey("safe_area_top")
        val SAFE_AREA_BOTTOM = intPreferencesKey("safe_area_bottom")
        val SAFE_AREA_LEFT = intPreferencesKey("safe_area_left")
        val SAFE_AREA_RIGHT = intPreferencesKey("safe_area_right")

        // Custom viewport
        val CUSTOM_VIEWPORT_WIDTH = intPreferencesKey("custom_viewport_width")
        val CUSTOM_VIEWPORT_HEIGHT = intPreferencesKey("custom_viewport_height")
        val VIEWPORT_ASPECT_RATIO_LOCKED = booleanPreferencesKey("viewport_aspect_ratio_locked")

        // Key remapping — JSON string: {"androidKeycode": aaKeycode, ...}
        // e.g. {"138":88,"137":87} means F8→MEDIA_PREVIOUS, F7→MEDIA_NEXT
        val KEY_REMAP = stringPreferencesKey("key_remap")

        // Per-purpose volume offsets (-100 to +100, applied as gain multiplier)
        // 0 = default, +50 = 1.5x, -50 = 0.5x
        val VOLUME_OFFSET_MEDIA = intPreferencesKey("volume_offset_media")
        val VOLUME_OFFSET_NAVIGATION = intPreferencesKey("volume_offset_navigation")
        val VOLUME_OFFSET_ASSISTANT = intPreferencesKey("volume_offset_assistant")

        // Multi-phone: default phone to auto-connect to
        val DEFAULT_PHONE_NAME = stringPreferencesKey("default_phone_name")

        // Multi-phone (Car Hotspot mode):
        // - CONNECTION_MODE: "phone_hotspot" (default, current single-phone flow)
        //                    or "car_hotspot" (multi-phone over car AP).
        // - DEFAULT_PHONE_ID: stable phone_id (UUID published by companion in
        //   mDNS TXT) the car prefers when multiple phones are reachable.
        // - KNOWN_PHONES_JSON: JSON array of `{phone_id, friendly_name,
        //   last_seen_ms}` — the persistent list shown in the chooser even
        //   when the phone isn't currently advertising.
        // - ALWAYS_ASK_PHONE: when true, the car never auto-connects to the
        //   default phone; the chooser is shown on every connect. (Behavior 2.)
        // - CAR_HOTSPOT_AUTO_INTERFACE: when true (default), the discovery
        //   sweep prefers known AP-bridge interfaces (e.g. ap_br_swlan0 on
        //   GM AAOS) and falls back to other real interfaces. When false,
        //   only [CAR_HOTSPOT_INTERFACE_NAME] is scanned.
        // - CAR_HOTSPOT_INTERFACE_NAME: the explicit interface name to use
        //   when auto-detection is disabled. Empty = first real iface.
        val CONNECTION_MODE = stringPreferencesKey("connection_mode")
        val DEFAULT_PHONE_ID = stringPreferencesKey("default_phone_id")
        val KNOWN_PHONES_JSON = stringPreferencesKey("known_phones_json")
        val ALWAYS_ASK_PHONE = booleanPreferencesKey("always_ask_phone")
        val CAR_HOTSPOT_AUTO_INTERFACE = booleanPreferencesKey("car_hotspot_auto_interface")
        val CAR_HOTSPOT_INTERFACE_NAME = stringPreferencesKey("car_hotspot_interface_name")

        // EV energy model tuning — see docs/ev-energy-model-tuning-plan.md.
        // EV_TUNING_ENABLED is the master toggle; when false, all overrides
        // are ignored and we send today's hardcoded VEM values.
        // EV_DRIVING_MODE: "derived" | "manual" | "multiplier"
        val EV_TUNING_ENABLED = booleanPreferencesKey("ev_tuning_enabled")
        val EV_LEARN_EVALUATION_ENABLED = booleanPreferencesKey("ev_learn_evaluation_enabled")
        val CHARGE_PREP_BUTTON = booleanPreferencesKey("charge_prep_button")
        val CHARGE_PREP_AUTO_DRIVING = booleanPreferencesKey("charge_prep_auto_driving")
        val CHARGE_PREP_AUTO = booleanPreferencesKey("charge_prep_auto")
        val CHARGE_PREP_CAR_SCREEN = booleanPreferencesKey("charge_prep_car_screen")
        val CHARGE_PREP_CARPLAY = booleanPreferencesKey("charge_prep_carplay")
        val CHARGE_PREP_OTHER_APPS = booleanPreferencesKey("charge_prep_other_apps")
        val EV_DRIVING_MODE = stringPreferencesKey("ev_driving_mode")
        val EV_DRIVING_WH_PER_KM = intPreferencesKey("ev_driving_wh_per_km")
        val EV_DRIVING_MULTIPLIER_PCT = intPreferencesKey("ev_driving_multiplier_pct")
        val EV_AUX_WH_PER_KM_X10 = intPreferencesKey("ev_aux_wh_per_km_x10")
        val EV_AERO_COEF_X100 = intPreferencesKey("ev_aero_coef_x100")
        val EV_RESERVE_PCT = intPreferencesKey("ev_reserve_pct")
        val EV_MAX_CHARGE_KW = intPreferencesKey("ev_max_charge_kw")
        val EV_MAX_DISCHARGE_KW = intPreferencesKey("ev_max_discharge_kw")

        // Phase 2 — EPA / community-curated prefill profiles.
        // EV_USE_EPA_BASELINE: when true, baseline driving rate falls back to
        //   the bundled per-vehicle Wh/km when the auto-derived value isn't
        //   available or when the master tuning toggle is off.
        // EV_PROFILES_LAST_UPDATE_MS / EV_PROFILES_OVERLAY_PATH: track the
        //   user-fetched profile DB (Phase 2b). Empty path = use bundled JSON.
        // EV_PROFILES_UPDATE_URL: source of truth for refreshes; defaults to
        //   the OAL repo's bundled file. User-editable for forks.
        val EV_USE_EPA_BASELINE = booleanPreferencesKey("ev_use_epa_baseline")
        val EV_PROFILES_LAST_UPDATE_MS = androidx.datastore.preferences.core.longPreferencesKey("ev_profiles_last_update_ms")
        val EV_PROFILES_UPDATE_URL = stringPreferencesKey("ev_profiles_update_url")

        // Phase 3' — learned driving rate (per-vehicle JSON map). Stored as
        // a single JSON blob keyed by "Make|Model|Year". See
        // [EvLearnedRateEstimator].
        val EV_LEARNED_RATES_JSON = stringPreferencesKey("ev_learned_rates_json")

        const val DEFAULT_VIDEO_AUTO_NEGOTIATE = true
        // Fresh installs prefer the existing high-resolution GAL 6 path.
        // Saved codec choices remain authoritative; AVC Auto is limited to 1080p.
        const val DEFAULT_VIDEO_CODEC = "h265"
        const val DEFAULT_VIDEO_SEED_THRESHOLD_H264 = SeedIdrThresholds.DEFAULT_H264_BYTES
        const val DEFAULT_VIDEO_SEED_THRESHOLD_H265 = SeedIdrThresholds.DEFAULT_H265_BYTES
        const val DEFAULT_VIDEO_SEED_THRESHOLD_VP9 = SeedIdrThresholds.DEFAULT_VP9_BYTES
        const val DEFAULT_VIDEO_FPS = 60
        const val DEFAULT_GAL_VERSION = "6.0"
        const val DEFAULT_DISPLAY_MODE = "system_ui_visible"
        const val DEFAULT_OAL_UI_SCALE_PERCENT = 125
        const val OVERLAY_BUTTON_SHAPE_ROUND = "round"
        const val OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE = "rounded_square"
        const val DEFAULT_OVERLAY_BUTTON_SHAPE = OVERLAY_BUTTON_SHAPE_ROUND

        fun normalizeOverlayButtonShape(value: String?): String = when (value) {
            OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE -> OVERLAY_BUTTON_SHAPE_ROUNDED_SQUARE
            else -> OVERLAY_BUTTON_SHAPE_ROUND
        }

        /** Clamp out-of-range values and snap old/corrupt values to the nearest choice. */
        fun normalizeOalUiScalePercent(percent: Int): Int = when (percent.coerceIn(100, 150)) {
            in 100..112 -> 100
            in 113..137 -> 125
            else -> 150
        }
        const val DEFAULT_MIC_SOURCE = "car"
        const val DEFAULT_BT_MAC_OVERRIDE = ""
        const val DEFAULT_SYNC_AA_THEME = true
        const val DEFAULT_HIDE_AA_CLOCK = false
        const val DEFAULT_HIDE_PHONE_SIGNAL = false
        const val DEFAULT_HIDE_BATTERY_LEVEL = false
        const val DEFAULT_SEND_IMU_SENSORS = true
        const val DEFAULT_DISTANCE_UNITS = "auto" // "auto" = locale-based, "metric", "imperial"
        const val DEFAULT_VIDEO_SCALING_MODE = "crop" // "letterbox" or "crop"
        const val DEFAULT_HOTSPOT_SSID = ""
        const val DEFAULT_HOTSPOT_PASSWORD = ""
        const val DIRECT_TRANSPORT_HOTSPOT = "hotspot"
        const val DIRECT_TRANSPORT_USB = "usb"

        /**
         * Google WiFi Projection Protocol — the phone connects TO the head unit
         * after a Bluetooth handshake, rather than the head unit dialling out.
         *
         * This is the transport real OEM head units use, and the only one that
         * still works on Android Auto 17.4, which disabled the broadcast/intent
         * route every third-party app relied on. Requires the AA Wireless BT
         * advertiser to be running so the phone learns our {ip, port}.
         */
        const val DIRECT_TRANSPORT_WPP = "wpp"

        /**
         * Bridged SoftAP interface on AAOS head units — the one the phone
         * associates to. Confirmed constant on a 2024 Blazer EV across restarts,
         * even though the subnet it serves is reassigned on every boot.
         */
        const val DEFAULT_WPP_AP_INTERFACE = "ap_br_swlan0"
        const val DEFAULT_DIRECT_TRANSPORT = "wpp" // Wireless AA by default; explicit shared Wi-Fi and USB selections are retained.
        const val DEFAULT_MANUAL_IP_ENABLED = false
        const val DEFAULT_MANUAL_IP_ADDRESS = ""
        const val DEFAULT_AA_RESOLUTION = "1080p" // "480p", "720p", "1080p", "1440p", "4k"
        const val DEFAULT_AA_DPI = 160
        const val DEFAULT_AA_AUTO_DPI = true
        const val DEFAULT_AA_WIDTH_MARGIN = 0
        const val DEFAULT_AA_HEIGHT_MARGIN = 0
        // When true, ignore the WIDTH/HEIGHT_MARGIN values and compute
        // per-tier margins so the codec's inner rect matches panel AR.
        // The renderer (Crop mode) uses the same formula on the decoded
        // frame so square pixels arrive on the panel. Disable to send
        // exactly the user-set width/height margin values (or 0 for no
        // margins, letting the panel stretch the full codec frame).
        const val DEFAULT_AA_AUTO_MARGINS = true
        const val DEFAULT_AA_PIXEL_ASPECT = -1  // -1 = auto-compute from display/video AR in crop mode
        const val DEFAULT_AA_TARGET_LAYOUT_WIDTH_DP = 0  // 0 = disabled (use DPI slider directly)
        // Viewing distance from driver eye to display, in millimetres. GM
        // sends this in their VideoConfiguration so the phone can pick text
        // sizes that look correct at the actual seating distance. 700mm is
        // the typical mid-IP-screen distance GM uses; tune per vehicle from
        // a tape measure or VHAL prop if available. 0 = omit field.
        const val DEFAULT_AA_VIEWING_DISTANCE_MM = 700
        // Number of additional decoded frames the car can buffer beyond the
        // codec's reorder requirement. GM hard-codes 1; matching this is
        // safest cross-phone. 0 = omit field.
        const val DEFAULT_AA_DECODER_ADDITIONAL_DEPTH = 1
        const val DEFAULT_DRIVE_SIDE = "left"
        const val DEFAULT_GPS_FORWARDING = true
        const val DEFAULT_ALWAYS_IN_PARK = false
        const val DEFAULT_CLUSTER_NAVIGATION = true
        const val DEFAULT_OVERLAY_STATS_BUTTON = true
        const val DEFAULT_OVERLAY_PHONE_SWITCH_BUTTON = true
        const val DEFAULT_OVERLAY_RECONNECT_BUTTON = false
        const val DEFAULT_FILE_LOGGING_ENABLED = false
        const val DEFAULT_FILE_LOGGING_AUTOSTART_USB = false
        // On by default. There is no adb on the head unit, so this capture is
        // the only route to native and framework messages — the ANR evidence in
        // this project came entirely from it, and none of it appears in the
        // app's own log. Runs one `logcat --pid=<us>` process and writes
        // alongside the existing log, so the cost is one file per session.
        const val DEFAULT_LOGCAT_CAPTURE_ENABLED = true
        const val DEFAULT_LOG_PERSIST_ENABLED = false
        const val DEFAULT_LOG_UPLOAD_ENABLED = false
        const val DEFAULT_EV_CONTRIBUTION_CONSENT = false
        const val DEFAULT_SIMULATE_IGNITION_BUTTON = false
        const val DEFAULT_KNOWN_PHONE_IPS = ""
        const val DEFAULT_LOG_UPLOAD_URL = ""
        const val DEFAULT_LOG_UPLOAD_TOKEN = ""
        const val DEFAULT_LOG_UPLOAD_DEVICE_LABEL = "" // empty -> Build.MODEL fallback at runtime
        const val DEFAULT_SAFE_AREA_TOP = 0
        const val DEFAULT_SAFE_AREA_BOTTOM = 0
        const val DEFAULT_SAFE_AREA_LEFT = 0
        const val DEFAULT_SAFE_AREA_RIGHT = 0
        const val DEFAULT_CUSTOM_VIEWPORT_WIDTH = 0 // 0 = use full usable width
        const val DEFAULT_CUSTOM_VIEWPORT_HEIGHT = 0 // 0 = use full usable height
        const val DEFAULT_VIEWPORT_ASPECT_RATIO_LOCKED = true
        const val DEFAULT_KEY_REMAP = "" // empty = use built-in defaults
        const val DEFAULT_VOLUME_OFFSET_MEDIA = 0
        const val DEFAULT_VOLUME_OFFSET_NAVIGATION = 0
        const val DEFAULT_VOLUME_OFFSET_ASSISTANT = 0
        const val DEFAULT_DEFAULT_PHONE_NAME = "" // empty = connect to first found

        // Connection-mode constants. Kept as `const val` strings so call sites
        // can `when (mode) { CONNECTION_MODE_PHONE_HOTSPOT -> ... }` cleanly.
        const val CONNECTION_MODE_PHONE_HOTSPOT = "phone_hotspot"
        const val CONNECTION_MODE_CAR_HOTSPOT = "car_hotspot"
        const val DEFAULT_CONNECTION_MODE = CONNECTION_MODE_CAR_HOTSPOT
        const val DEFAULT_DEFAULT_PHONE_ID = ""
        const val DEFAULT_KNOWN_PHONES_JSON = "[]"
        const val DEFAULT_ALWAYS_ASK_PHONE = false
        const val DEFAULT_CAR_HOTSPOT_AUTO_INTERFACE = true
        const val DEFAULT_CAR_HOTSPOT_INTERFACE_NAME = ""

        // EV tuning defaults — must reproduce current hardcoded VEM behavior
        // when EV_TUNING_ENABLED=false (see sendEnergyModelSensor in
        // app/src/main/cpp/jni_session.cpp).
        const val EV_DRIVING_MODE_DERIVED = "derived"
        const val EV_DRIVING_MODE_MANUAL = "manual"
        const val EV_DRIVING_MODE_MULTIPLIER = "multiplier"
        const val EV_DRIVING_MODE_LEARNED = "learned"

        const val DEFAULT_EV_TUNING_ENABLED = false
        const val DEFAULT_EV_DRIVING_MODE = EV_DRIVING_MODE_DERIVED
        const val DEFAULT_EV_DRIVING_WH_PER_KM = 160
        const val DEFAULT_EV_DRIVING_MULTIPLIER_PCT = 100
        const val DEFAULT_EV_AUX_WH_PER_KM_X10 = 20      // 2.0
        const val DEFAULT_EV_AERO_COEF_X100 = 36         // 0.36
        const val DEFAULT_EV_RESERVE_PCT = 5
        const val DEFAULT_EV_MAX_CHARGE_KW = 150
        const val DEFAULT_EV_MAX_DISCHARGE_KW = 150

        const val DEFAULT_EV_USE_EPA_BASELINE = false
        const val DEFAULT_EV_PROFILES_LAST_UPDATE_MS = 0L
        const val DEFAULT_EV_PROFILES_UPDATE_URL =
            "https://raw.githubusercontent.com/mossyhub/openautolink/main/app/src/main/assets/ev_profiles.json"

        const val DEFAULT_EV_LEARNED_RATES_JSON = "{}"
    }

    /** Explicit shared choice wins; only a validated legacy CarPlay Boolean supplies migration fallback. */
    private fun readAlwaysInPark(prefs: Preferences, legacy: CarPlaySettings = CarPlaySettings.decode(prefs[CARPLAY_SETTINGS])): Boolean =
        prefs[ALWAYS_IN_PARK] ?: legacy.alwaysInPark

    val carPlaySettings: Flow<CarPlaySettings> = dataStore.data.map { prefs ->
        val stored = CarPlaySettings.decode(prefs[CARPLAY_SETTINGS])
        stored.copy(alwaysInPark = readAlwaysInPark(prefs, stored))
    }

    val carPlayEnabled: Flow<Boolean> = carPlaySettings.map { it.enabled }
    val carPlayConnectionMode: Flow<String> = carPlaySettings.map { it.connectionMode }
    val carPlayPhoneAddress: Flow<String> = carPlaySettings.map { it.phoneAddress }
    val carPlayPeerAddress: Flow<String> = carPlaySettings.map { it.peerAddress }
    val carPlayInterface: Flow<String> = carPlaySettings.map { it.interfaceName }
    val carPlaySharedWifiOverride: Flow<Boolean> = carPlaySettings.map { it.sharedWifiOverride }
    val carPlaySsid: Flow<String> = carPlaySettings.map { it.ssid }
    val carPlayReceiverAddress: Flow<String> = carPlaySettings.map { it.receiverAddress }
    val carPlayResolution: Flow<String> = carPlaySettings.map { it.resolution }
    val carPlayFps: Flow<Int> = carPlaySettings.map { it.fps }

    /** Change opt-in without overwriting a concurrently saved phone/network profile. */
    suspend fun setCarPlayEnabled(enabled: Boolean) {
        dataStore.edit {
            it[CARPLAY_SETTINGS] = CarPlaySettings.encode(CarPlaySettings.decode(it[CARPLAY_SETTINGS]).copy(enabled = enabled))
        }
    }

    /** Merge only edited CarPlay fields against the record inside the atomic DataStore edit. */
    suspend fun updateCarPlaySettings(
        transform: (CarPlaySettings) -> CarPlaySettings,
        beforeWrite: (CarPlaySettings) -> Unit = {},
    ) {
        dataStore.edit { prefs ->
            val stored = CarPlaySettings.decode(prefs[CARPLAY_SETTINGS])
            // This legacy field is format compatibility, not a second shared-toggle writer.
            val next = transform(stored).copy(alwaysInPark = stored.alwaysInPark)
            val record = CarPlaySettings.encode(next)
            beforeWrite(next) // Validate and save an optional encrypted secret before publishing.
            prefs[CARPLAY_SETTINGS] = record
        }
    }

    /** Atomically commit the phone-mode choice with the matching CarPlay configuration.
     * Wait for the process-owned AA admission view before the caller may reconnect. */
    internal suspend fun savePhoneProjectionMode(
        mode: PhoneProjectionMode,
        transform: (CarPlaySettings) -> CarPlaySettings,
        beforeWrite: (CarPlaySettings) -> Unit,
    ) {
        saveProjectionAdmission(androidAuto = mode.androidAuto,
            transformCarPlay = { transform(it).copy(enabled = mode.carPlay) },
            validate = { next, _ -> beforeWrite(next) })
    }

    /** Final shared Save write. Validation and failures precede publication; there is no fallible
     * observer wait after the edit. The returned flag is the actual wired-only transition. */
    internal suspend fun saveProjectionAdmission(
        androidAuto: Boolean? = null,
        wired: Boolean? = null,
        directTransport: String? = null,
        askAtStartup: Boolean? = null,
        ports: WirelessPortSettings? = null,
        transformCarPlay: (CarPlaySettings) -> CarPlaySettings = { it },
        validate: (CarPlaySettings, Boolean) -> Unit = { _, _ -> },
    ): Boolean {
        var wiredChanged = false
        val committed = dataStore.edit { prefs ->
            val stored = CarPlaySettings.decode(prefs[CARPLAY_SETTINGS])
            val next = transformCarPlay(stored).let { edited ->
                edited.copy(connectionMode = if (wired == false) "wireless" else edited.connectionMode,
                    alwaysInPark = stored.alwaysInPark)
            }
            val previousWired = prefs[WIRED_ONLY] ?: false
            validate(next, wired ?: previousWired)
            wiredChanged = wired != null && wired != previousWired
            val aaChanged = androidAuto != null && androidAuto != (prefs[ANDROID_AUTO_ENABLED] ?: true)
            if (ports != null) {
                require(ports.validationError() == null)
                prefs[PORT_PROFILE] = ports.profile.name
                if (ports.profile == WirelessPortProfile.CUSTOM) {
                    for ((role, key) in CARPLAY_PORTS) prefs[key] = ports.carPlay.getValue(role)
                    prefs[WPP_PORTS] = ports.wpp
                }
            }
            if (ports != null || wiredChanged || aaChanged || askAtStartup != null && (prefs[ASK_AT_STARTUP] ?: false) != askAtStartup) prefs.advanceConnectionAdmissionRevision()
            if (askAtStartup != null) prefs[ASK_AT_STARTUP] = askAtStartup
            if (wired != null) prefs[WIRED_ONLY] = wired
            if (androidAuto != null) prefs[ANDROID_AUTO_ENABLED] = androidAuto
            // An explicit per-protocol AA choice takes precedence over the shared wireless default.
            val nextDirect = directTransport ?: DIRECT_TRANSPORT_WPP.takeIf { wired == false }
            if (nextDirect != null) prefs[DIRECT_TRANSPORT] = nextDirect
            if (next != stored) prefs[CARPLAY_SETTINGS] = CarPlaySettings.encode(next)
        }
        publishConnectionAdmission(committed)
        return wiredChanged
    }

    suspend fun setCarPlaySettings(settings: CarPlaySettings) {
        dataStore.edit { it[CARPLAY_SETTINGS] = CarPlaySettings.encode(settings) }
    }

    val videoAutoNegotiate: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[VIDEO_AUTO_NEGOTIATE] ?: DEFAULT_VIDEO_AUTO_NEGOTIATE
    }

    val videoCodec: Flow<String> = dataStore.data.map { prefs ->
        prefs[VIDEO_CODEC] ?: DEFAULT_VIDEO_CODEC
    }

    val seedIdrThresholds: Flow<SeedIdrThresholds> = dataStore.data.map { prefs ->
        SeedIdrThresholds(
            h264Bytes = SeedIdrPolicy.sanitizeThreshold(
                prefs[VIDEO_SEED_THRESHOLD_H264] ?: DEFAULT_VIDEO_SEED_THRESHOLD_H264,
            ),
            h265Bytes = SeedIdrPolicy.sanitizeThreshold(
                prefs[VIDEO_SEED_THRESHOLD_H265] ?: DEFAULT_VIDEO_SEED_THRESHOLD_H265,
            ),
            vp9Bytes = SeedIdrPolicy.sanitizeThreshold(
                prefs[VIDEO_SEED_THRESHOLD_VP9] ?: DEFAULT_VIDEO_SEED_THRESHOLD_VP9,
            ),
        )
    }

    val videoFps: Flow<Int> = dataStore.data.map { prefs ->
        prefs[VIDEO_FPS] ?: DEFAULT_VIDEO_FPS
    }

    val galVersion: Flow<String> = dataStore.data.map { prefs ->
        GalProtocolPolicy.resolvePersistedVersion(prefs[GAL_VERSION])
    }

    data class DisplayModePreference(val mode: String, val explicitlySaved: Boolean)
    val displayModePreference: Flow<DisplayModePreference> = dataStore.data.map { prefs ->
        DisplayModePreference(
            prefs[DISPLAY_MODE] ?: prefs[DisplayModeInstallMigration.INHERITED_MODE] ?: DEFAULT_DISPLAY_MODE,
            DISPLAY_MODE in prefs,
        )
    }
    val displayMode: Flow<String> = displayModePreference.map { it.mode }

    val oalUiScalePercent: Flow<Int> = dataStore.data.map { prefs ->
        normalizeOalUiScalePercent(prefs[OAL_UI_SCALE_PERCENT] ?: DEFAULT_OAL_UI_SCALE_PERCENT)
    }

    val overlayButtonShape: Flow<String> = dataStore.data.map { prefs ->
        normalizeOverlayButtonShape(prefs[OVERLAY_BUTTON_SHAPE])
    }

    val micSource: Flow<String> = dataStore.data.map { prefs ->
        prefs[MIC_SOURCE] ?: DEFAULT_MIC_SOURCE
    }

    val btMacOverride: Flow<String> = dataStore.data.map { prefs ->
        prefs[BT_MAC_OVERRIDE] ?: DEFAULT_BT_MAC_OVERRIDE
    }

    val syncAaTheme: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[SYNC_AA_THEME] ?: DEFAULT_SYNC_AA_THEME
    }

    val hideAaClock: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[HIDE_AA_CLOCK] ?: DEFAULT_HIDE_AA_CLOCK
    }

    val hidePhoneSignal: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[HIDE_PHONE_SIGNAL] ?: DEFAULT_HIDE_PHONE_SIGNAL
    }

    val hideBatteryLevel: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[HIDE_BATTERY_LEVEL] ?: DEFAULT_HIDE_BATTERY_LEVEL
    }

    val sendImuSensors: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[SEND_IMU_SENSORS] ?: DEFAULT_SEND_IMU_SENSORS
    }

    val distanceUnits: Flow<String> = dataStore.data.map { prefs ->
        prefs[DISTANCE_UNITS] ?: DEFAULT_DISTANCE_UNITS
    }

    val videoScalingMode: Flow<String> = dataStore.data.map { prefs ->
        prefs[VIDEO_SCALING_MODE] ?: DEFAULT_VIDEO_SCALING_MODE
    }

    val hotspotSsid: Flow<String> = dataStore.data.map { prefs ->
        prefs[HOTSPOT_SSID] ?: DEFAULT_HOTSPOT_SSID
    }

    val hotspotPassword: Flow<String> = dataStore.data.map { prefs ->
        prefs[HOTSPOT_PASSWORD] ?: DEFAULT_HOTSPOT_PASSWORD
    }

    /** AP BSSID advertised to the phone during the WPP handshake. */
    val wppBssid: Flow<String> = dataStore.data.map { prefs ->
        prefs[WPP_BSSID] ?: ""
    }

    /** Exact AP frequency in MHz advertised to the phone; 0 = use the default set. */
    val wppChannelMhz: Flow<Int> = dataStore.data.map { prefs ->
        prefs[WPP_CHANNEL_MHZ] ?: 0
    }


    /** Interface whose IPv4 is advertised to the phone. */
    val wppApInterface: Flow<String> = dataStore.data.map { prefs ->
        prefs[WPP_AP_INTERFACE]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_WPP_AP_INTERFACE
    }

    val directTransport: Flow<String> = dataStore.data.map { prefs ->
        // Retain USB; migrate retired AA Wi-Fi/Nearby choices to modern wireless WPP.
        val raw = prefs[DIRECT_TRANSPORT] ?: DEFAULT_DIRECT_TRANSPORT
        if (raw == DIRECT_TRANSPORT_USB) DIRECT_TRANSPORT_USB else DIRECT_TRANSPORT_WPP
    }

    val manualIpEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[MANUAL_IP_ENABLED] ?: DEFAULT_MANUAL_IP_ENABLED
    }

    val manualIpAddress: Flow<String> = dataStore.data.map { prefs ->
        prefs[MANUAL_IP_ADDRESS] ?: DEFAULT_MANUAL_IP_ADDRESS
    }

    val aaResolution: Flow<String> = dataStore.data.map { prefs ->
        prefs[AA_RESOLUTION] ?: DEFAULT_AA_RESOLUTION
    }

    val aaDpi: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_DPI] ?: DEFAULT_AA_DPI
    }

    val aaAutoDpi: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[AA_AUTO_DPI] ?: DEFAULT_AA_AUTO_DPI
    }

    val aaWidthMargin: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_WIDTH_MARGIN] ?: DEFAULT_AA_WIDTH_MARGIN
    }

    val aaHeightMargin: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_HEIGHT_MARGIN] ?: DEFAULT_AA_HEIGHT_MARGIN
    }

    val aaAutoMargins: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[AA_AUTO_MARGINS] ?: DEFAULT_AA_AUTO_MARGINS
    }

    val aaPixelAspect: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_PIXEL_ASPECT] ?: DEFAULT_AA_PIXEL_ASPECT
    }

    val aaTargetLayoutWidthDp: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_TARGET_LAYOUT_WIDTH_DP] ?: DEFAULT_AA_TARGET_LAYOUT_WIDTH_DP
    }

    val aaViewingDistanceMm: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_VIEWING_DISTANCE_MM] ?: DEFAULT_AA_VIEWING_DISTANCE_MM
    }

    val aaDecoderAdditionalDepth: Flow<Int> = dataStore.data.map { prefs ->
        prefs[AA_DECODER_ADDITIONAL_DEPTH] ?: DEFAULT_AA_DECODER_ADDITIONAL_DEPTH
    }

    val driveSide: Flow<String> = dataStore.data.map { prefs ->
        prefs[DRIVE_SIDE] ?: DEFAULT_DRIVE_SIDE
    }

    val gpsForwarding: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[GPS_FORWARDING] ?: DEFAULT_GPS_FORWARDING
    }

    val alwaysInPark: Flow<Boolean> = dataStore.data.map { prefs ->
        readAlwaysInPark(prefs)
    }

    /** Coherent mode + retained previous mode from the same DataStore snapshot. */
    val clusterOutputPreferences: Flow<ClusterOutputPreferences> = dataStore.data.map(::readClusterPreferences)

    /** One coherent next-session intent snapshot. Reading never starts cluster output. */
    val clusterOutputSelection: Flow<ClusterOutputSelection> = clusterOutputPreferences.map { it.selection }
    val lastEnabledClusterMode: Flow<ClusterDisplayMode?> = clusterOutputPreferences.map { it.lastEnabledClusterMode }

    suspend fun getClusterOutputPreferences(): ClusterOutputPreferences = clusterOutputPreferences.first()

    /** Explicit master switch; unlike the legacy native-icon toggle this restores the saved Map choice. */
    suspend fun setClusterOutputEnabled(enabled: Boolean): ClusterOutputPreferences =
        updateClusterOutputPreferences { saved ->
            saved.selection.copy(mode = if (enabled) saved.lastEnabledClusterMode ?: ClusterDisplayMode.OFF else ClusterDisplayMode.OFF)
        }

    /** Global native-icon compatibility view; new consumers must apply protocol-specific policy. */
    val clusterNavigation: Flow<Boolean> = clusterOutputSelection.map(::requestsNativeIcons)

    val overlayStatsButton: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[OVERLAY_STATS_BUTTON] ?: DEFAULT_OVERLAY_STATS_BUTTON
    }

    val overlayPhoneSwitchButton: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[OVERLAY_PHONE_SWITCH_BUTTON] ?: DEFAULT_OVERLAY_PHONE_SWITCH_BUTTON
    }

    val overlayReconnectButton: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[OVERLAY_RECONNECT_BUTTON] ?: DEFAULT_OVERLAY_RECONNECT_BUTTON
    }

    val fileLoggingEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[FILE_LOGGING_ENABLED] ?: DEFAULT_FILE_LOGGING_ENABLED
    }

    val fileLoggingAutoStartUsb: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[FILE_LOGGING_AUTOSTART_USB] ?: DEFAULT_FILE_LOGGING_AUTOSTART_USB
    }

    val logcatCaptureEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[LOGCAT_CAPTURE_ENABLED] ?: DEFAULT_LOGCAT_CAPTURE_ENABLED
    }

    val logPersistEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[LOG_PERSIST_ENABLED] ?: DEFAULT_LOG_PERSIST_ENABLED
    }

    val logUploadEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[LOG_UPLOAD_ENABLED] ?: DEFAULT_LOG_UPLOAD_ENABLED
    }

    val evContributionConsent: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[EV_CONTRIBUTION_CONSENT] ?: DEFAULT_EV_CONTRIBUTION_CONSENT
    }

    val evContributionBinding: Flow<String> = dataStore.data.map { prefs ->
        prefs[EV_CONTRIBUTION_BINDING] ?: ""
    }

    // Sample all authority-bearing preferences from one DataStore record, never separate flows.
    internal val evContributionScope: Flow<EvContributionScope> = dataStore.data.map { it.evScope() }
        .distinctUntilChanged { previous, current -> previous.sameAs(current) }

    private fun Preferences.evScope() = EvContributionScope(
        this[LOG_UPLOAD_URL] ?: DEFAULT_LOG_UPLOAD_URL,
        this[LOG_UPLOAD_TOKEN] ?: DEFAULT_LOG_UPLOAD_TOKEN,
        this[EV_CONTRIBUTION_CONSENT] ?: DEFAULT_EV_CONTRIBUTION_CONSENT,
        this[EV_CONTRIBUTION_BINDING] ?: "",
        this[EV_RECEIVER_REVISION] ?: 0L,
    )

    val simulateIgnitionButton: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[SIMULATE_IGNITION_BUTTON] ?: DEFAULT_SIMULATE_IGNITION_BUTTON
    }

    val knownPhoneIps: Flow<String> = dataStore.data.map { prefs ->
        prefs[KNOWN_PHONE_IPS] ?: DEFAULT_KNOWN_PHONE_IPS
    }

    val logUploadUrl: Flow<String> = dataStore.data.map { prefs ->
        prefs[LOG_UPLOAD_URL] ?: DEFAULT_LOG_UPLOAD_URL
    }

    val logUploadToken: Flow<String> = dataStore.data.map { prefs ->
        prefs[LOG_UPLOAD_TOKEN] ?: DEFAULT_LOG_UPLOAD_TOKEN
    }

    val logUploadDeviceLabel: Flow<String> = dataStore.data.map { prefs ->
        prefs[LOG_UPLOAD_DEVICE_LABEL] ?: DEFAULT_LOG_UPLOAD_DEVICE_LABEL
    }

    val safeAreaTop: Flow<Int> = dataStore.data.map { prefs ->
        prefs[SAFE_AREA_TOP] ?: DEFAULT_SAFE_AREA_TOP
    }

    val safeAreaBottom: Flow<Int> = dataStore.data.map { prefs ->
        prefs[SAFE_AREA_BOTTOM] ?: DEFAULT_SAFE_AREA_BOTTOM
    }

    val safeAreaLeft: Flow<Int> = dataStore.data.map { prefs ->
        prefs[SAFE_AREA_LEFT] ?: DEFAULT_SAFE_AREA_LEFT
    }

    val safeAreaRight: Flow<Int> = dataStore.data.map { prefs ->
        prefs[SAFE_AREA_RIGHT] ?: DEFAULT_SAFE_AREA_RIGHT
    }

    val customViewportWidth: Flow<Int> = dataStore.data.map { prefs ->
        prefs[CUSTOM_VIEWPORT_WIDTH] ?: DEFAULT_CUSTOM_VIEWPORT_WIDTH
    }

    val customViewportHeight: Flow<Int> = dataStore.data.map { prefs ->
        prefs[CUSTOM_VIEWPORT_HEIGHT] ?: DEFAULT_CUSTOM_VIEWPORT_HEIGHT
    }

    val viewportAspectRatioLocked: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[VIEWPORT_ASPECT_RATIO_LOCKED] ?: DEFAULT_VIEWPORT_ASPECT_RATIO_LOCKED
    }

    /** One atomic edit of the common wireless network; null leaves that credential untouched. */
    suspend fun setCommonWifi(ssid: String?, password: String?) {
        dataStore.edit { prefs ->
            if (ssid != null) prefs[HOTSPOT_SSID] = ssid
            if (password != null) prefs[HOTSPOT_PASSWORD] = password
        }
    }

    suspend fun setHotspotSsid(ssid: String) {
        dataStore.edit { it[HOTSPOT_SSID] = ssid }
    }


    suspend fun setWppBssid(bssid: String) {
        dataStore.edit { it[WPP_BSSID] = bssid.trim() }
    }

    suspend fun setWppChannelMhz(mhz: Int) {
        dataStore.edit { it[WPP_CHANNEL_MHZ] = mhz }
    }

    suspend fun setWppApInterface(name: String) {
        dataStore.edit {
            it[WPP_AP_INTERFACE] = name.trim().ifEmpty { DEFAULT_WPP_AP_INTERFACE }
        }
    }

    suspend fun setHotspotPassword(password: String) {
        dataStore.edit { it[HOTSPOT_PASSWORD] = password }
    }

    suspend fun setDirectTransport(transport: String) {
        dataStore.edit { it[DIRECT_TRANSPORT] = if (transport == DIRECT_TRANSPORT_USB) DIRECT_TRANSPORT_USB else DIRECT_TRANSPORT_WPP }
    }

    suspend fun setManualIpEnabled(enabled: Boolean) {
        dataStore.edit { it[MANUAL_IP_ENABLED] = enabled }
    }

    suspend fun setManualIpAddress(address: String) {
        dataStore.edit { it[MANUAL_IP_ADDRESS] = address }
    }

    suspend fun setAaResolution(resolution: String) {
        dataStore.edit { it[AA_RESOLUTION] = resolution }
    }

    suspend fun setAaDpi(dpi: Int) {
        dataStore.edit { it[AA_DPI] = dpi }
    }

    suspend fun setAaAutoDpi(value: Boolean) {
        dataStore.edit { it[AA_AUTO_DPI] = value }
    }

    suspend fun setAaWidthMargin(margin: Int) {
        dataStore.edit { it[AA_WIDTH_MARGIN] = margin }
    }

    suspend fun setAaHeightMargin(margin: Int) {
        dataStore.edit { it[AA_HEIGHT_MARGIN] = margin }
    }

    suspend fun setAaAutoMargins(value: Boolean) {
        dataStore.edit { it[AA_AUTO_MARGINS] = value }
    }

    suspend fun setAaPixelAspect(value: Int) {
        dataStore.edit { it[AA_PIXEL_ASPECT] = value }
    }

    suspend fun setAaTargetLayoutWidthDp(value: Int) {
        dataStore.edit { it[AA_TARGET_LAYOUT_WIDTH_DP] = value }
    }

    suspend fun setAaViewingDistanceMm(value: Int) {
        dataStore.edit { it[AA_VIEWING_DISTANCE_MM] = value }
    }

    suspend fun setAaDecoderAdditionalDepth(value: Int) {
        dataStore.edit { it[AA_DECODER_ADDITIONAL_DEPTH] = value }
    }

    suspend fun setVideoAutoNegotiate(enabled: Boolean) {
        dataStore.edit { it[VIDEO_AUTO_NEGOTIATE] = enabled }
    }

    suspend fun setLogUploadEnabled(value: Boolean) {
        dataStore.edit { it[LOG_UPLOAD_ENABLED] = value }
    }

    // The monitor orders intent and transform admission only. Never hold it across
    // DataStore suspension, disk I/O, network I/O, or flow publication.
    private val evConsentLock = Any()
    private var evConsentGeneration = 0L
    private val evReceiverWrites = mutableMapOf<EvReceiverField, EvReceiverWrite>()
    private var evRequiredRevision: Long? = null

    internal fun beginEvContributionRenewal(): Long? = synchronized(evConsentLock) {
        if (evReceiverWrites.isEmpty()) ++evConsentGeneration else null
    }

    internal fun isEvRenewalCurrent(generation: Long): Boolean = synchronized(evConsentLock) {
        generation == evConsentGeneration && evReceiverWrites.isEmpty()
    }

    internal suspend fun grantExpandedEvContribution(
        generation: Long,
        expected: EvContributionScope,
        encoded: String,
        rawParkCurrent: () -> Boolean,
    ): EvGrantDecision {
        val caller = currentCoroutineContext()
        var decision = EvGrantDecision.SUPERSEDED
        dataStore.edit { prefs ->
            synchronized(evConsentLock) {
                caller.ensureActive()
                decision = when {
                    generation != evConsentGeneration || evReceiverWrites.isNotEmpty() ||
                        !expected.sameAs(prefs.evScope()) -> EvGrantDecision.SUPERSEDED
                    !rawParkCurrent() -> EvGrantDecision.NOT_PARKED
                    else -> {
                        caller.ensureActive()
                        prefs[EV_CONTRIBUTION_CONSENT] = true
                        prefs[EV_CONTRIBUTION_BINDING] = encoded
                        prefs[EV_RECEIVER_REVISION] = expected.revision + 1L
                        EvGrantDecision.GRANTED
                    }
                }
            }
        }
        return decision
    }

    internal fun reserveEvReceiverWrite(field: EvReceiverField, value: String = ""): EvReceiverWrite =
        synchronized(evConsentLock) {
            ++evConsentGeneration
            EvReceiverWrite(field, value.trim()).also { evReceiverWrites[field] = it }
        }

    internal fun finishEvReceiverWrite(write: EvReceiverWrite) {
        synchronized(evConsentLock) {
            if (evReceiverWrites[write.field] === write) evReceiverWrites.remove(write.field)
        }
    }

    internal suspend fun applyEvReceiverWrite(write: EvReceiverWrite) {
        val caller = currentCoroutineContext()
        dataStore.edit { prefs ->
            synchronized(evConsentLock) {
                caller.ensureActive()
                if (evReceiverWrites[write.field] !== write) return@synchronized
                when (write.field) {
                    EvReceiverField.OFF -> {
                        prefs.clearEvConsent()
                    }
                    EvReceiverField.URL -> prefs[LOG_UPLOAD_URL] = write.value
                    EvReceiverField.TOKEN -> prefs[LOG_UPLOAD_TOKEN] = write.value
                }
                prefs.advanceEvReceiverFence()
            }
        }
    }

    // A cached service snapshot must not re-admit work after an intent but before
    // the corresponding DataStore record is observed. Pending writes are not deletion authority.
    internal fun isEvCaptureScopeCurrent(revision: Long): Boolean = synchronized(evConsentLock) {
        evReceiverWrites.isEmpty() && (evRequiredRevision?.let { revision >= it } ?: true)
    }

    // An unauthorized response is only authority to clear the exact committed grant it used.
    internal suspend fun clearEvContributionIfCurrent(expected: EvContributionScope) {
        val caller = currentCoroutineContext()
        dataStore.edit { prefs ->
            synchronized(evConsentLock) {
                caller.ensureActive()
                if (evReceiverWrites.isEmpty() && expected.enabled && expected.sameAs(prefs.evScope())) {
                    ++evConsentGeneration
                    prefs.clearEvConsent()
                    prefs.advanceEvReceiverFence()
                }
            }
        }
    }

    private fun MutablePreferences.advanceEvReceiverFence() {
        val revision = (this[EV_RECEIVER_REVISION] ?: 0L) + 1L
        this[EV_RECEIVER_REVISION] = revision
        evRequiredRevision = revision
    }

    private fun MutablePreferences.clearEvConsent() {
        this[EV_CONTRIBUTION_CONSENT] = false
        remove(EV_CONTRIBUTION_BINDING)
    }

    private suspend fun writeEvReceiver(field: EvReceiverField, value: String = "") {
        val write = reserveEvReceiverWrite(field, value)
        try {
            applyEvReceiverWrite(write)
        } finally {
            finishEvReceiverWrite(write)
        }
    }

    suspend fun setEvContributionConsent(value: Boolean) {
        require(!value) { "Expanded EV consent requires a guarded renewal" }
        writeEvReceiver(EvReceiverField.OFF)
    }

    suspend fun setSimulateIgnitionButton(value: Boolean) {
        dataStore.edit { it[SIMULATE_IGNITION_BUTTON] = value }
    }

    suspend fun setKnownPhoneIps(value: String) {
        dataStore.edit { it[KNOWN_PHONE_IPS] = value }
    }

    suspend fun setLogUploadUrl(value: String) {
        writeEvReceiver(EvReceiverField.URL, value)
    }

    suspend fun setLogUploadToken(value: String) {
        writeEvReceiver(EvReceiverField.TOKEN, value)
    }

    suspend fun setLogUploadDeviceLabel(value: String) {
        dataStore.edit { it[LOG_UPLOAD_DEVICE_LABEL] = value.trim() }
    }

    suspend fun setVideoCodec(codec: String) {
        dataStore.edit { it[VIDEO_CODEC] = codec }
    }

    suspend fun setVideoSeedThresholdH264(bytes: Int) {
        dataStore.edit { it[VIDEO_SEED_THRESHOLD_H264] = SeedIdrPolicy.sanitizeThreshold(bytes) }
    }

    suspend fun setVideoSeedThresholdH265(bytes: Int) {
        dataStore.edit { it[VIDEO_SEED_THRESHOLD_H265] = SeedIdrPolicy.sanitizeThreshold(bytes) }
    }

    suspend fun setVideoSeedThresholdVp9(bytes: Int) {
        dataStore.edit { it[VIDEO_SEED_THRESHOLD_VP9] = SeedIdrPolicy.sanitizeThreshold(bytes) }
    }

    suspend fun setVideoFps(fps: Int) {
        dataStore.edit { it[VIDEO_FPS] = fps }
    }

    suspend fun setGalVersion(version: String) {
        val safeVersion = version.takeIf { it in GalProtocolPolicy.supportedVersions }
            ?: DEFAULT_GAL_VERSION
        dataStore.edit {
            it[GAL_VERSION] = safeVersion
            it.remove(EXPERIMENTAL_GAL6)
        }
    }

    suspend fun setDisplayMode(mode: String) {
        dataStore.edit { it[DISPLAY_MODE] = mode }
    }

    suspend fun setOalUiScalePercent(percent: Int) {
        dataStore.edit { it[OAL_UI_SCALE_PERCENT] = normalizeOalUiScalePercent(percent) }
    }

    suspend fun setOverlayButtonShape(shape: String) {
        dataStore.edit { it[OVERLAY_BUTTON_SHAPE] = normalizeOverlayButtonShape(shape) }
    }

    suspend fun setMicSource(source: String) {
        dataStore.edit { it[MIC_SOURCE] = source }
    }

    /** Normalise a user-entered MAC: strip whitespace, uppercase, accept blank to clear. */
    suspend fun setBtMacOverride(mac: String) {
        val cleaned = mac.trim().uppercase().replace('-', ':')
        dataStore.edit { it[BT_MAC_OVERRIDE] = cleaned }
    }

    suspend fun setSyncAaTheme(enabled: Boolean) {
        dataStore.edit { it[SYNC_AA_THEME] = enabled }
    }

    suspend fun setHideAaClock(enabled: Boolean) {
        dataStore.edit { it[HIDE_AA_CLOCK] = enabled }
    }

    suspend fun setHidePhoneSignal(enabled: Boolean) {
        dataStore.edit { it[HIDE_PHONE_SIGNAL] = enabled }
    }

    suspend fun setHideBatteryLevel(enabled: Boolean) {
        dataStore.edit { it[HIDE_BATTERY_LEVEL] = enabled }
    }

    suspend fun setSendImuSensors(enabled: Boolean) {
        dataStore.edit { it[SEND_IMU_SENSORS] = enabled }
    }

    suspend fun setDistanceUnits(units: String) {
        dataStore.edit { it[DISTANCE_UNITS] = units }
    }

    suspend fun setVideoScalingMode(mode: String) {
        dataStore.edit { it[VIDEO_SCALING_MODE] = mode }
    }

    suspend fun setDriveSide(side: String) {
        dataStore.edit { it[DRIVE_SIDE] = side }
    }

    suspend fun setGpsForwarding(enabled: Boolean) {
        dataStore.edit { it[GPS_FORWARDING] = enabled }
    }

    suspend fun setAlwaysInPark(enabled: Boolean) {
        dataStore.edit { it[ALWAYS_IN_PARK] = enabled }
    }

    /** Saved intent snapshot only; not an active negotiated output or admission lease. */
    suspend fun getClusterOutputSelection(): ClusterOutputSelection = clusterOutputSelection.first()

    /** Atomically save all selection fields. Returns this transaction's committed intent, not activation. */
    suspend fun setClusterOutputSelection(selection: ClusterOutputSelection): ClusterOutputSelection =
        updateClusterOutputSelection { selection }

    /** Merge edited fields against the snapshot inside the transaction; unrelated settings are untouched. */
    suspend fun updateClusterOutputSelection(
        transform: (ClusterOutputSelection) -> ClusterOutputSelection,
    ): ClusterOutputSelection = updateClusterOutputPreferences { transform(it.selection) }.selection

    /** Transform current committed state, preserving concurrent field edits and returning this edit's snapshot. */
    suspend fun updateClusterOutputPreferences(
        transform: (ClusterOutputPreferences) -> ClusterOutputSelection,
    ): ClusterOutputPreferences = updateClusterOutputState { current -> current.copy(selection = transform(current)) }

    /** Use when a staged non-Off choice was followed by Off before Save; persist both in one edit.
     * Transform only edited fields against current, rather than replacing an old UI snapshot.
     */
    suspend fun updateClusterOutputState(
        transform: (ClusterOutputPreferences) -> ClusterOutputPreferences,
    ): ClusterOutputPreferences {
        val committed = dataStore.edit { values ->
            val updated = transform(readClusterPreferences(values))
            val next = updated.selection
            val last = next.mode.takeUnless { it == ClusterDisplayMode.OFF } ?: updated.lastEnabledClusterMode
            // Explicit invalid sentinel prevents a later OFF read inventing a previous enabled mode.
            values[CLUSTER_LAST_ENABLED_MODE] = last?.name ?: "UNAVAILABLE"
            values[CLUSTER_DISPLAY_MODE] = next.mode.name
            values[CLUSTER_ANDROID_AUTO] = next.androidAuto
            values[CLUSTER_CARPLAY] = next.carPlay
            values[CLUSTER_NATIVE_ICONS_WITH_MAP] = next.nativeIconsWithMap
            values[CLUSTER_DIRECT_VIDEO_WINDOW] = next.directVideoWindow
            values[CLUSTER_NAVIGATION] = requestsNativeIcons(next)
        }
        return readClusterPreferences(committed)
    }

    /** Scoped custom intent. Invalid/stale records return Automatic plus a truthful reason, never a resized guess. */
    fun clusterLayout(scope: ClusterLayoutScope, canvas: com.openautolink.app.cluster.PixelRect): Flow<ClusterLayoutRead> =
        dataStore.data.map { ClusterLayoutStorage.decode(it[scope.preferenceKey], scope, canvas) }

    suspend fun getClusterLayout(scope: ClusterLayoutScope, canvas: com.openautolink.app.cluster.PixelRect): ClusterLayoutRead =
        clusterLayout(scope, canvas).first()

    /** Single-record save; no preview, reconnect, or runtime activation. Returns this exact edit's snapshot. */
    suspend fun saveClusterLayout(layout: SavedClusterLayout): ClusterLayoutRead {
        val key = layout.scope.preferenceKey
        val committed = dataStore.edit { it[key] = layout.encode() }
        return ClusterLayoutStorage.decode(committed[key], layout.scope, layout.canvas)
    }

    /** Removing one override means Automatic; no other vehicle/profile or unrelated preferences are touched. */
    suspend fun resetClusterLayout(scope: ClusterLayoutScope, canvas: com.openautolink.app.cluster.PixelRect): ClusterLayoutRead {
        require(scope.panel.bounds.contains(canvas))
        val key = scope.preferenceKey
        val committed = dataStore.edit { it.remove(key) }
        return ClusterLayoutStorage.decode(committed[key], scope, canvas)
    }

    /** Legacy toggle changes mode, never an independent bypass of the selected output. */
    suspend fun setClusterNavigation(enabled: Boolean) {
        updateClusterOutputSelection {
            it.copy(mode = if (enabled) ClusterDisplayMode.NATIVE_ICONS else ClusterDisplayMode.OFF)
        }
    }

    suspend fun setOverlayStatsButton(visible: Boolean) {
        dataStore.edit { it[OVERLAY_STATS_BUTTON] = visible }
    }

    suspend fun setOverlayPhoneSwitchButton(visible: Boolean) {
        dataStore.edit { it[OVERLAY_PHONE_SWITCH_BUTTON] = visible }
    }

    suspend fun setOverlayReconnectButton(visible: Boolean) {
        dataStore.edit { it[OVERLAY_RECONNECT_BUTTON] = visible }
    }

    suspend fun setFileLoggingEnabled(enabled: Boolean) {
        dataStore.edit { it[FILE_LOGGING_ENABLED] = enabled }
    }

    suspend fun setFileLoggingAutoStartUsb(enabled: Boolean) {
        dataStore.edit { it[FILE_LOGGING_AUTOSTART_USB] = enabled }
    }

    suspend fun setLogcatCaptureEnabled(enabled: Boolean) {
        dataStore.edit { it[LOGCAT_CAPTURE_ENABLED] = enabled }
    }

    suspend fun setLogPersistEnabled(enabled: Boolean) {
        dataStore.edit { it[LOG_PERSIST_ENABLED] = enabled }
    }

    /** Persist the four legacy control-area values as one record update, without rescaling. */
    suspend fun setSafeAreaInsets(top: Int, bottom: Int, left: Int, right: Int) {
        dataStore.edit { prefs ->
            prefs[SAFE_AREA_TOP] = top
            prefs[SAFE_AREA_BOTTOM] = bottom
            prefs[SAFE_AREA_LEFT] = left
            prefs[SAFE_AREA_RIGHT] = right
        }
    }

    suspend fun setSafeAreaTop(value: Int) {
        dataStore.edit { it[SAFE_AREA_TOP] = value }
    }

    suspend fun setSafeAreaBottom(value: Int) {
        dataStore.edit { it[SAFE_AREA_BOTTOM] = value }
    }

    suspend fun setSafeAreaLeft(value: Int) {
        dataStore.edit { it[SAFE_AREA_LEFT] = value }
    }

    suspend fun setSafeAreaRight(value: Int) {
        dataStore.edit { it[SAFE_AREA_RIGHT] = value }
    }

    suspend fun setCustomViewportWidth(width: Int) {
        dataStore.edit { it[CUSTOM_VIEWPORT_WIDTH] = width }
    }

    suspend fun setCustomViewportHeight(height: Int) {
        dataStore.edit { it[CUSTOM_VIEWPORT_HEIGHT] = height }
    }

    suspend fun setViewportAspectRatioLocked(locked: Boolean) {
        dataStore.edit { it[VIEWPORT_ASPECT_RATIO_LOCKED] = locked }
    }

    // Key remapping
    val keyRemap: Flow<String> = dataStore.data.map { prefs ->
        prefs[KEY_REMAP] ?: DEFAULT_KEY_REMAP
    }

    suspend fun setKeyRemap(json: String) {
        dataStore.edit { it[KEY_REMAP] = json }
    }

    // Per-purpose volume offsets
    val volumeOffsetMedia: Flow<Int> = dataStore.data.map { prefs ->
        prefs[VOLUME_OFFSET_MEDIA] ?: DEFAULT_VOLUME_OFFSET_MEDIA
    }
    val volumeOffsetNavigation: Flow<Int> = dataStore.data.map { prefs ->
        prefs[VOLUME_OFFSET_NAVIGATION] ?: DEFAULT_VOLUME_OFFSET_NAVIGATION
    }
    val volumeOffsetAssistant: Flow<Int> = dataStore.data.map { prefs ->
        prefs[VOLUME_OFFSET_ASSISTANT] ?: DEFAULT_VOLUME_OFFSET_ASSISTANT
    }

    suspend fun setVolumeOffsetMedia(offset: Int) {
        dataStore.edit { it[VOLUME_OFFSET_MEDIA] = offset.coerceIn(-100, 100) }
    }
    suspend fun setVolumeOffsetNavigation(offset: Int) {
        dataStore.edit { it[VOLUME_OFFSET_NAVIGATION] = offset.coerceIn(-100, 100) }
    }
    suspend fun setVolumeOffsetAssistant(offset: Int) {
        dataStore.edit { it[VOLUME_OFFSET_ASSISTANT] = offset.coerceIn(-100, 100) }
    }

    // Default phone name for auto-connect
    val defaultPhoneName: Flow<String> = dataStore.data.map { prefs ->
        prefs[DEFAULT_PHONE_NAME] ?: DEFAULT_DEFAULT_PHONE_NAME
    }

    suspend fun setDefaultPhoneName(name: String) {
        dataStore.edit { it[DEFAULT_PHONE_NAME] = name }
    }

    // ── Multi-phone (Car Hotspot mode) ──────────────────────────────

    val connectionMode: Flow<String> = dataStore.data.map { prefs ->
        prefs[CONNECTION_MODE] ?: DEFAULT_CONNECTION_MODE
    }

    suspend fun setConnectionMode(mode: String) {
        // Sanitize unknown values to the default rather than persisting junk.
        val sanitized = when (mode) {
            CONNECTION_MODE_PHONE_HOTSPOT, CONNECTION_MODE_CAR_HOTSPOT -> mode
            else -> DEFAULT_CONNECTION_MODE
        }
        dataStore.edit { it[CONNECTION_MODE] = sanitized }
    }

    val defaultPhoneId: Flow<String> = dataStore.data.map { prefs ->
        prefs[DEFAULT_PHONE_ID] ?: DEFAULT_DEFAULT_PHONE_ID
    }

    suspend fun setDefaultPhoneId(id: String) {
        dataStore.edit { it[DEFAULT_PHONE_ID] = id }
    }

    val knownPhonesJson: Flow<String> = dataStore.data.map { prefs ->
        prefs[KNOWN_PHONES_JSON] ?: DEFAULT_KNOWN_PHONES_JSON
    }

    suspend fun setKnownPhonesJson(json: String) {
        dataStore.edit { it[KNOWN_PHONES_JSON] = json }
    }

    val alwaysAskPhone: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[ALWAYS_ASK_PHONE] ?: DEFAULT_ALWAYS_ASK_PHONE
    }

    suspend fun setAlwaysAskPhone(enabled: Boolean) {
        dataStore.edit { it[ALWAYS_ASK_PHONE] = enabled }
    }

    val carHotspotAutoInterface: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[CAR_HOTSPOT_AUTO_INTERFACE] ?: DEFAULT_CAR_HOTSPOT_AUTO_INTERFACE
    }

    suspend fun setCarHotspotAutoInterface(enabled: Boolean) {
        dataStore.edit { it[CAR_HOTSPOT_AUTO_INTERFACE] = enabled }
    }

    val carHotspotInterfaceName: Flow<String> = dataStore.data.map { prefs ->
        prefs[CAR_HOTSPOT_INTERFACE_NAME] ?: DEFAULT_CAR_HOTSPOT_INTERFACE_NAME
    }

    suspend fun setCarHotspotInterfaceName(name: String) {
        dataStore.edit { it[CAR_HOTSPOT_INTERFACE_NAME] = name }
    }

    // ── EV energy model tuning ──────────────────────────────────────

    val evTuningEnabled: Flow<Boolean> = dataStore.data.map { p ->
        p[EV_TUNING_ENABLED] ?: DEFAULT_EV_TUNING_ENABLED
    }

    /** Local comparison only; never migrated from wire tuning or upload consent. */
    val evLearnEvaluationEnabled: Flow<Boolean> = dataStore.data.map { p ->
        p[EV_LEARN_EVALUATION_ENABLED] == true
    }

    val chargePrepButton: Flow<Boolean> = dataStore.data.map { it[CHARGE_PREP_BUTTON] == true }

    val chargePrepAuto: Flow<Boolean> = dataStore.data.map { it[CHARGE_PREP_AUTO] == true }

    suspend fun setChargePrepAuto(enabled: Boolean) {
        dataStore.edit { it[CHARGE_PREP_AUTO] = enabled }
    }

    val chargePrepAutoDriving: Flow<Boolean> = dataStore.data.map { it[CHARGE_PREP_AUTO_DRIVING] == true }

    suspend fun setChargePrepAutoDriving(enabled: Boolean) {
        dataStore.edit { it[CHARGE_PREP_AUTO_DRIVING] = enabled }
    }

    val chargePrepOtherApps: Flow<Boolean> = dataStore.data.map { it[CHARGE_PREP_OTHER_APPS] == true }

    suspend fun setChargePrepOtherApps(enabled: Boolean) {
        dataStore.edit { it[CHARGE_PREP_OTHER_APPS] = enabled }
    }

    val chargePrepCarPlay: Flow<Boolean> = dataStore.data.map { it[CHARGE_PREP_CARPLAY] == true }

    suspend fun setChargePrepCarPlay(enabled: Boolean) {
        dataStore.edit { it[CHARGE_PREP_CARPLAY] = enabled }
    }

    val chargePrepCarScreen: Flow<Boolean> = dataStore.data.map { it[CHARGE_PREP_CAR_SCREEN] == true }

    suspend fun setChargePrepCarScreen(enabled: Boolean) {
        dataStore.edit { it[CHARGE_PREP_CAR_SCREEN] = enabled }
    }

    suspend fun setChargePrepButton(enabled: Boolean) {
        dataStore.edit { it[CHARGE_PREP_BUTTON] = enabled }
    }

    suspend fun setEvLearnEvaluationEnabled(enabled: Boolean) {
        dataStore.edit { it[EV_LEARN_EVALUATION_ENABLED] = enabled }
    }

    suspend fun setEvTuningEnabled(enabled: Boolean) {
        dataStore.edit { it[EV_TUNING_ENABLED] = enabled }
    }

    val evDrivingMode: Flow<String> = dataStore.data.map { p ->
        p[EV_DRIVING_MODE] ?: DEFAULT_EV_DRIVING_MODE
    }

    suspend fun setEvDrivingMode(mode: String) {
        val sanitized = when (mode) {
            EV_DRIVING_MODE_DERIVED, EV_DRIVING_MODE_MANUAL,
            EV_DRIVING_MODE_MULTIPLIER, EV_DRIVING_MODE_LEARNED -> mode
            else -> DEFAULT_EV_DRIVING_MODE
        }
        dataStore.edit { it[EV_DRIVING_MODE] = sanitized }
    }

    val evDrivingWhPerKm: Flow<Int> = dataStore.data.map { p ->
        p[EV_DRIVING_WH_PER_KM] ?: DEFAULT_EV_DRIVING_WH_PER_KM
    }

    suspend fun setEvDrivingWhPerKm(value: Int) {
        dataStore.edit { it[EV_DRIVING_WH_PER_KM] = value.coerceIn(80, 300) }
    }

    val evDrivingMultiplierPct: Flow<Int> = dataStore.data.map { p ->
        p[EV_DRIVING_MULTIPLIER_PCT] ?: DEFAULT_EV_DRIVING_MULTIPLIER_PCT
    }

    suspend fun setEvDrivingMultiplierPct(value: Int) {
        dataStore.edit { it[EV_DRIVING_MULTIPLIER_PCT] = value.coerceIn(50, 150) }
    }

    val evAuxWhPerKmX10: Flow<Int> = dataStore.data.map { p ->
        p[EV_AUX_WH_PER_KM_X10] ?: DEFAULT_EV_AUX_WH_PER_KM_X10
    }

    suspend fun setEvAuxWhPerKmX10(value: Int) {
        dataStore.edit { it[EV_AUX_WH_PER_KM_X10] = value.coerceIn(0, 100) }
    }

    val evAeroCoefX100: Flow<Int> = dataStore.data.map { p ->
        p[EV_AERO_COEF_X100] ?: DEFAULT_EV_AERO_COEF_X100
    }

    suspend fun setEvAeroCoefX100(value: Int) {
        dataStore.edit { it[EV_AERO_COEF_X100] = value.coerceIn(20, 45) }
    }

    val evReservePct: Flow<Int> = dataStore.data.map { p ->
        p[EV_RESERVE_PCT] ?: DEFAULT_EV_RESERVE_PCT
    }

    suspend fun setEvReservePct(value: Int) {
        dataStore.edit { it[EV_RESERVE_PCT] = value.coerceIn(0, 15) }
    }

    val evMaxChargeKw: Flow<Int> = dataStore.data.map { p ->
        p[EV_MAX_CHARGE_KW] ?: DEFAULT_EV_MAX_CHARGE_KW
    }

    suspend fun setEvMaxChargeKw(value: Int) {
        dataStore.edit { it[EV_MAX_CHARGE_KW] = value.coerceIn(50, 350) }
    }

    val evMaxDischargeKw: Flow<Int> = dataStore.data.map { p ->
        p[EV_MAX_DISCHARGE_KW] ?: DEFAULT_EV_MAX_DISCHARGE_KW
    }

    suspend fun setEvMaxDischargeKw(value: Int) {
        dataStore.edit { it[EV_MAX_DISCHARGE_KW] = value.coerceIn(50, 300) }
    }

    // ── EV profile prefill (Phase 2 / 2b) ───────────────────────────

    val evUseEpaBaseline: Flow<Boolean> = dataStore.data.map { p ->
        p[EV_USE_EPA_BASELINE] ?: DEFAULT_EV_USE_EPA_BASELINE
    }

    suspend fun setEvUseEpaBaseline(enabled: Boolean) {
        dataStore.edit { it[EV_USE_EPA_BASELINE] = enabled }
    }

    val evProfilesLastUpdateMs: Flow<Long> = dataStore.data.map { p ->
        p[EV_PROFILES_LAST_UPDATE_MS] ?: DEFAULT_EV_PROFILES_LAST_UPDATE_MS
    }

    suspend fun setEvProfilesLastUpdateMs(ms: Long) {
        dataStore.edit { it[EV_PROFILES_LAST_UPDATE_MS] = ms }
    }

    val evProfilesUpdateUrl: Flow<String> = dataStore.data.map { p ->
        val raw = p[EV_PROFILES_UPDATE_URL] ?: DEFAULT_EV_PROFILES_UPDATE_URL
        if (raw.isBlank()) DEFAULT_EV_PROFILES_UPDATE_URL else raw
    }

    suspend fun setEvProfilesUpdateUrl(url: String) {
        dataStore.edit { it[EV_PROFILES_UPDATE_URL] = url }
    }

    val evLearnedRatesJson: Flow<String> = dataStore.data.map { p ->
        p[EV_LEARNED_RATES_JSON] ?: DEFAULT_EV_LEARNED_RATES_JSON
    }

    suspend fun setEvLearnedRatesJson(json: String) {
        dataStore.edit { it[EV_LEARNED_RATES_JSON] = json }
    }
}
