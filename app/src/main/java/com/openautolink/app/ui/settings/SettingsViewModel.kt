package com.openautolink.app.ui.settings

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.openautolink.app.carplay.CARPLAY_IAP2_PHONE_UUID
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.data.WirelessPortSettings
import com.openautolink.app.data.PhoneProjectionMode
import com.openautolink.app.data.EvReceiverField
import com.openautolink.app.data.ClusterOutputPreferences
import com.openautolink.app.cluster.ClusterDisplayMode
import com.openautolink.app.cluster.ClusterOutputSelection
import com.openautolink.app.secondary.withDefaultAaRole
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.data.CarPlayPairedPhone

import com.openautolink.carplaylab.SavedWifiPassword as EncryptedSavedWifiPassword
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

data class SettingsUiState(
    val directTransport: String = AppPreferences.DEFAULT_DIRECT_TRANSPORT,
    val androidAutoEnabled: Boolean = true,
    val askAtStartup: Boolean = false,
    val hotspotSsid: String = AppPreferences.DEFAULT_HOTSPOT_SSID,
    val hotspotPassword: String = AppPreferences.DEFAULT_HOTSPOT_PASSWORD,
    /** AP BSSID advertised to the phone in WPP mode. */
    val wppBssid: String = "",
    /** Interface serving the car's hotspot; its IPv4 is advertised to the phone. */
    val wppApInterface: String = AppPreferences.DEFAULT_WPP_AP_INTERFACE,
    /** Exact AP frequency in MHz sent to the phone; 0 = advertise the default 5GHz set. */
    val wppChannelMhz: String = "",
    val videoAutoNegotiate: Boolean = AppPreferences.DEFAULT_VIDEO_AUTO_NEGOTIATE,
    val videoCodec: String = AppPreferences.DEFAULT_VIDEO_CODEC,
    val videoSeedThresholdH264: Int = AppPreferences.DEFAULT_VIDEO_SEED_THRESHOLD_H264,
    val videoSeedThresholdH265: Int = AppPreferences.DEFAULT_VIDEO_SEED_THRESHOLD_H265,
    val videoSeedThresholdVp9: Int = AppPreferences.DEFAULT_VIDEO_SEED_THRESHOLD_VP9,
    val videoFps: Int = AppPreferences.DEFAULT_VIDEO_FPS,
    val galVersion: String = AppPreferences.DEFAULT_GAL_VERSION,
    val displayMode: String = AppPreferences.DEFAULT_DISPLAY_MODE,
    val oalUiScalePercent: Int = AppPreferences.DEFAULT_OAL_UI_SCALE_PERCENT,
    val overlayButtonShape: String = AppPreferences.DEFAULT_OVERLAY_BUTTON_SHAPE,
    val micSource: String = AppPreferences.DEFAULT_MIC_SOURCE,
    val btMacOverride: String = AppPreferences.DEFAULT_BT_MAC_OVERRIDE,
    val videoScalingMode: String = AppPreferences.DEFAULT_VIDEO_SCALING_MODE,
    val aaResolution: String = AppPreferences.DEFAULT_AA_RESOLUTION,
    val aaDpi: Int = AppPreferences.DEFAULT_AA_DPI,
    val aaAutoDpi: Boolean = AppPreferences.DEFAULT_AA_AUTO_DPI,
    val aaWidthMargin: Int = AppPreferences.DEFAULT_AA_WIDTH_MARGIN,
    val aaHeightMargin: Int = AppPreferences.DEFAULT_AA_HEIGHT_MARGIN,
    val aaAutoMargins: Boolean = AppPreferences.DEFAULT_AA_AUTO_MARGINS,
    val aaPixelAspect: Int = AppPreferences.DEFAULT_AA_PIXEL_ASPECT,
    val aaTargetLayoutWidthDp: Int = AppPreferences.DEFAULT_AA_TARGET_LAYOUT_WIDTH_DP,
    val aaViewingDistanceMm: Int = AppPreferences.DEFAULT_AA_VIEWING_DISTANCE_MM,
    val aaDecoderAdditionalDepth: Int = AppPreferences.DEFAULT_AA_DECODER_ADDITIONAL_DEPTH,
    // App-side
    val driveSide: String = AppPreferences.DEFAULT_DRIVE_SIDE,
    val gpsForwarding: Boolean = AppPreferences.DEFAULT_GPS_FORWARDING,
    val alwaysInPark: Boolean = AppPreferences.DEFAULT_ALWAYS_IN_PARK,
    val clusterNavigation: Boolean = AppPreferences.DEFAULT_CLUSTER_NAVIGATION,
    val overlayStatsButton: Boolean = AppPreferences.DEFAULT_OVERLAY_STATS_BUTTON,
    val overlayPhoneSwitchButton: Boolean = AppPreferences.DEFAULT_OVERLAY_PHONE_SWITCH_BUTTON,
    val overlayReconnectButton: Boolean = AppPreferences.DEFAULT_OVERLAY_RECONNECT_BUTTON,
    val fileLoggingEnabled: Boolean = AppPreferences.DEFAULT_FILE_LOGGING_ENABLED,
    val fileLoggingAutoStartUsb: Boolean = AppPreferences.DEFAULT_FILE_LOGGING_AUTOSTART_USB,
    val logcatCaptureEnabled: Boolean = AppPreferences.DEFAULT_LOGCAT_CAPTURE_ENABLED,
    val logPersistEnabled: Boolean = AppPreferences.DEFAULT_LOG_PERSIST_ENABLED,
    // Maintainer log upload (off by default)
    val logUploadEnabled: Boolean = AppPreferences.DEFAULT_LOG_UPLOAD_ENABLED,
    val simulateIgnitionButton: Boolean = AppPreferences.DEFAULT_SIMULATE_IGNITION_BUTTON,
    val logUploadUrl: String = AppPreferences.DEFAULT_LOG_UPLOAD_URL,
    val logUploadToken: String = AppPreferences.DEFAULT_LOG_UPLOAD_TOKEN,
    val logUploadDeviceLabel: String = AppPreferences.DEFAULT_LOG_UPLOAD_DEVICE_LABEL,
    val evContributionConsent: Boolean = AppPreferences.DEFAULT_EV_CONTRIBUTION_CONSENT,
    // UI customization
    val syncAaTheme: Boolean = AppPreferences.DEFAULT_SYNC_AA_THEME,
    val hideAaClock: Boolean = AppPreferences.DEFAULT_HIDE_AA_CLOCK,
    val hidePhoneSignal: Boolean = AppPreferences.DEFAULT_HIDE_PHONE_SIGNAL,
    val hideBatteryLevel: Boolean = AppPreferences.DEFAULT_HIDE_BATTERY_LEVEL,
    val sendImuSensors: Boolean = AppPreferences.DEFAULT_SEND_IMU_SENSORS,
    val distanceUnits: String = AppPreferences.DEFAULT_DISTANCE_UNITS,
    // AA safe area insets
    val safeAreaTop: Int = AppPreferences.DEFAULT_SAFE_AREA_TOP,
    val safeAreaBottom: Int = AppPreferences.DEFAULT_SAFE_AREA_BOTTOM,
    val safeAreaLeft: Int = AppPreferences.DEFAULT_SAFE_AREA_LEFT,
    val safeAreaRight: Int = AppPreferences.DEFAULT_SAFE_AREA_RIGHT,
    // Key remap
    val keyRemap: String = AppPreferences.DEFAULT_KEY_REMAP,
    // Volume offsets
    val volumeOffsetMedia: Int = AppPreferences.DEFAULT_VOLUME_OFFSET_MEDIA,
    val volumeOffsetNavigation: Int = AppPreferences.DEFAULT_VOLUME_OFFSET_NAVIGATION,
    val volumeOffsetAssistant: Int = AppPreferences.DEFAULT_VOLUME_OFFSET_ASSISTANT,
    // Multi-phone
    val defaultPhoneName: String = AppPreferences.DEFAULT_DEFAULT_PHONE_NAME,
    // Manual IP (emulator testing)
    val manualIpEnabled: Boolean = AppPreferences.DEFAULT_MANUAL_IP_ENABLED,
    val manualIpAddress: String = AppPreferences.DEFAULT_MANUAL_IP_ADDRESS,
)

/** Next-session intent only. No preference write, host launch or reconnect during editing. */
internal class ClusterSettingsDraft {
    private val edits = mutableListOf<(ClusterOutputSelection) -> ClusterOutputSelection>()
    private var lastDisplay: ClusterDisplayMode? = ClusterDisplayMode.NATIVE_ICONS
    private var retainedOverride: ClusterDisplayMode? = null
    @Synchronized fun observe(saved: ClusterOutputPreferences) {
        if (edits.isEmpty()) lastDisplay = saved.lastEnabledClusterMode
    }
    @Synchronized fun observe(saved: ClusterOutputSelection) {
        if (edits.isEmpty() && saved.mode != ClusterDisplayMode.OFF) lastDisplay = saved.mode
    }
    @Synchronized fun update(edit: (ClusterOutputSelection) -> ClusterOutputSelection) { edits += edit }
    @Synchronized fun preview(saved: ClusterOutputSelection): ClusterOutputSelection = edits.fold(saved) { value, edit -> edit(value) }
    @Synchronized fun chooseDisplay(mode: ClusterDisplayMode) {
        require(mode != ClusterDisplayMode.OFF)
        lastDisplay = mode
        retainedOverride = mode
        update { it.copy(mode = mode) }
    }
    @Synchronized fun setEnabled(enabled: Boolean) {
        val next = if (enabled) lastDisplay ?: ClusterDisplayMode.OFF else ClusterDisplayMode.OFF
        update { it.copy(mode = next) }
    }
    /** Merge edited fields and a staged previous mode against one current DataStore record. */
    suspend fun commitPreferences(persist: suspend ((ClusterOutputPreferences) -> ClusterOutputPreferences) -> Unit): Boolean {
        val (pending, retained) = synchronized(this) { edits.toList() to retainedOverride }
        if (pending.isEmpty()) return true
        return try {
            persist { latest -> latest.copy(
                selection = pending.fold(latest.selection) { value, edit -> edit(value) },
                lastEnabledClusterMode = retained ?: latest.lastEnabledClusterMode,
            ) }
            synchronized(this) {
                edits.subList(0, pending.size).clear()
                if (edits.isEmpty()) retainedOverride = null
            }
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    suspend fun commit(persist: suspend ((ClusterOutputSelection) -> ClusterOutputSelection) -> Unit): Boolean {
        val pending = synchronized(this) { edits.toList() }
        if (pending.isEmpty()) return true
        return try {
            persist { latest -> pending.fold(latest) { value, edit -> edit(value) } }
            synchronized(this) { edits.subList(0, pending.size).clear() }
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }
}

/** Optimistic next-session draft. A concurrent record change is not silently rebased. */
internal class SecondaryDisplaysDraft {
    private var expectedRevision: Long? = null
    private val edits = linkedMapOf<com.openautolink.app.secondary.SecondaryOutputId, com.openautolink.app.secondary.SecondaryOutputPreference>()

    @Synchronized fun update(saved: com.openautolink.app.secondary.SecondaryPreferencesSnapshot,
        id: com.openautolink.app.secondary.SecondaryOutputId,
        edit: (com.openautolink.app.secondary.SecondaryOutputPreference) -> com.openautolink.app.secondary.SecondaryOutputPreference) {
        if (expectedRevision == null) expectedRevision = saved.revision
        edits[id] = edit((edits[id] ?: saved.outputs[id] ?: com.openautolink.app.secondary.SecondaryOutputPreference())
            .withDefaultAaRole(android.os.Build.PRODUCT))
    }
    @Synchronized fun preview(saved: com.openautolink.app.secondary.SecondaryPreferencesSnapshot) =
        saved.copy(outputs = saved.outputs + edits)

    suspend fun commit(persist: suspend (Long, Map<com.openautolink.app.secondary.SecondaryOutputId,
        com.openautolink.app.secondary.SecondaryOutputPreference>) -> Unit): Boolean {
        val pending = synchronized(this) { expectedRevision?.let { it to edits.toMap() } } ?: return true
        return try {
            persist(pending.first, pending.second)
            synchronized(this) { edits.clear(); expectedRevision = null }
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }
}

/** Memory-only edits shared by every CarPlay tab; transformations copy only edited fields. */
internal class CarPlaySettingsDraft {
    private val edits = mutableListOf<(CarPlaySettings) -> CarPlaySettings>()
    private var password: String? = null
    private var passwordRevision = 0

    @Synchronized fun setPassword(value: String?) { password = value; passwordRevision++ }
    @Synchronized fun pendingPassword(): String? = password

    @Synchronized fun update(edit: (CarPlaySettings) -> CarPlaySettings) { edits += edit }
    @Synchronized fun preview(latest: CarPlaySettings): CarPlaySettings = edits.fold(latest) { value, edit -> edit(value) }

    suspend fun commit(persist: suspend ((CarPlaySettings) -> CarPlaySettings, String?) -> Unit): Boolean {
        val (pendingEdits, pendingPassword, revision) = synchronized(this) { Triple(edits.toList(), password, passwordRevision) }
        if (pendingEdits.isEmpty() && pendingPassword == null) return true
        return try {
            persist({ latest ->
                val next = pendingEdits.fold(latest) { value, edit -> edit(value) }
                // The ordinary UI no longer edits legacy calibration. Only validate a changed
                // calibration so an old unusable record cannot block the new EV switch or Save.
                if (next.evRoutingPilot != latest.evRoutingPilot) {
                    require(next.evRoutingPilot.validationError() == null)
                }
                next
            }, pendingPassword)
            synchronized(this) {
                edits.subList(0, pendingEdits.size).clear()
                if (passwordRevision == revision) password = null
            }
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false // Never export an exception that could contain a secret.
        }
    }
}

/** The global action never restarts or dismisses settings before persistence succeeds. */
internal suspend fun applySettingsAndRestart(
    commit: suspend () -> Boolean,
    restart: () -> Unit,
    close: () -> Unit,
) {
    if (commit()) { restart(); close() }
}

/** Incomplete setup is saveable; malformed entered values are not. Readiness is separate. */
internal fun carPlayEditError(settings: CarPlaySettings): String? {
    if (settings.connectionMode == "wireless" && settings.enabled &&
        com.openautolink.app.data.CarPlayReceiverAddressPolicy.canonicalOrNull(settings.receiverAddress) == null) {
        return "Enter the head unit's real Bluetooth address in CarPlay settings."
    }
    if (settings.receiverAddress.isNotBlank() &&
        com.openautolink.app.data.CarPlayReceiverAddressPolicy.canonicalOrNull(settings.receiverAddress) == null) {
        return "Enter a valid head unit Bluetooth address in CarPlay settings."
    }
    return when {
        com.openautolink.carplaylab.media.CarPlayDockPosition.entries.none { it.id == settings.dockPosition } ->
            "Choose Automatic, Bottom or Driver side for the CarPlay status bar in Display."
        settings.networkFamily !in setOf("auto", "ipv4", "ipv6") -> "Choose Auto, IPv4 or IPv6 in Connection."
        settings.apSecurity !in setOf("wpa2", "wpa3") -> "Choose WPA2 or WPA3 in Connection."
        !(settings.apFrequencyMhz == 2484 ||
            settings.apFrequencyMhz in 2412..2472 && (settings.apFrequencyMhz - 2407) % 5 == 0 ||
            settings.apFrequencyMhz in 5000..5900 && settings.apFrequencyMhz % 5 == 0) ->
            "Enter a supported AP frequency in MHz in Connection."
        settings.sharedWifiOverride && settings.peerAddress.isEmpty() -> "Shared LAN requires an explicit numeric phone IP in Connection."
        settings.peerAddress.isNotEmpty() && !com.openautolink.app.data.CarPlaySettingsPolicy.configuredEndpoint(settings.peerAddress, settings) ->
            "Enter a numeric phone IP matching the family and interface in Connection."
        settings.localAddress.isNotEmpty() && !com.openautolink.app.data.CarPlaySettingsPolicy.configuredEndpoint(settings.localAddress, settings) ->
            "Enter an exact numeric local address matching the family and interface in Connection."
        // A retired picker address is only an ordering hint; candidate admission validates it separately.
        settings.videoError() != null -> settings.videoError()
        settings.widthPhysicalMm !in com.openautolink.carplaylab.media.CarPlayDisplayPreferences.PHYSICAL_WIDTHS_MM ||
            settings.physicalWidthDraft?.let { it != settings.widthPhysicalMm.toString() } == true ->
            "Enter a whole number from 100 to 400 for UI calibration in Display."
        else -> settings.evAverageDcChargeError() ?: settings.evConnectorError()
    }
}
class SettingsViewModel @JvmOverloads constructor(
    application: Application,
    displayOfferStore: com.openautolink.app.carplay.CarPlayDisplayOfferStore = com.openautolink.app.carplay.CarPlayDisplayOfferStore.PROCESS,
) : AndroidViewModel(application) {
    /** Observation only: opening Display never starts a runtime, probes or persists an offer. */
    val carPlayDisplayOffer = displayOfferStore.state


    private val preferences = AppPreferences.getInstance(application)
    private data class SafeAreaDraft(val top: Int, val bottom: Int, val left: Int, val right: Int)
    private val safeAreaDraft = MutableStateFlow<SafeAreaDraft?>(null)

    private suspend fun persistSafeAreaDraft() {
        val draft = safeAreaDraft.value ?: return
        preferences.setSafeAreaInsets(draft.top, draft.bottom, draft.left, draft.right)
        safeAreaDraft.compareAndSet(draft, null)
    }

    private val commonWifiDraftRevision = MutableStateFlow(0)
    private val commonWifiMutex = Mutex()
    private val commonSsidEdit = MutableStateFlow<String?>(null)
    private val savedCommonWifiPassword = preferences.hotspotPassword.stateIn(
        viewModelScope, SharingStarted.Eagerly, AppPreferences.DEFAULT_HOTSPOT_PASSWORD,
    )
    private var commonPasswordDraft: String? = null
    val commonWifiDraftReady = combine(preferences.hotspotSsid, savedCommonWifiPassword, preferences.carPlaySettings) { _, _, _ -> true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val commonWifiSsidDraft = combine(preferences.hotspotSsid, preferences.carPlaySettings, commonSsidEdit, commonWifiDraftRevision) { aaSsid, carPlay, editedSsid, _ ->
        editedSsid ?: aaSsid.ifBlank { carPlay.ssid }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun updateCommonWifiSsid(ssid: String) {
        if (settingsEditsBlocked || ssid.length > 32) return
        commonSsidEdit.value = ssid
        updateCarPlayDraft { it.copy(ssid = ssid) }
    }

    fun updateCommonWifiPassword(password: String) {
        if (settingsEditsBlocked || password.length > 63) return
        commonPasswordDraft = password
        carPlayDraft.setPassword(password.takeIf { it.isNotEmpty() })
    }

    private suspend fun persistCommonWifiDraft() = commonWifiMutex.withLock {
        val ssid = commonSsidEdit.value
        val password = commonPasswordDraft?.takeIf { it.isNotEmpty() }
        if (ssid != null || password != null) {
            preferences.setCommonWifi(ssid, password)
        }
        if (ssid != null) commonSsidEdit.compareAndSet(ssid, null)
        commonPasswordDraft = null
        commonWifiDraftRevision.value++
    }



    private val wiredOnlyEdit = MutableStateFlow<Boolean?>(null)
    val wiredOnly = combine(preferences.wiredOnly, wiredOnlyEdit) { saved, draft -> draft ?: saved }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private var wiredOnlyChangedBySave = false
    fun consumeWiredOnlySaveChange(): Boolean = wiredOnlyChangedBySave.also { wiredOnlyChangedBySave = false }
    fun updateWiredOnly(enabled: Boolean) {
        if (!settingsEditsBlocked) wiredOnlyEdit.value = enabled
    }

    private val _carPlayApplyError = MutableStateFlow("")
    val carPlayApplyError: StateFlow<String> = _carPlayApplyError
    private val clusterDraft = ClusterSettingsDraft()
    private val secondaryDraft = SecondaryDisplaysDraft()
    private val secondaryRevision = MutableStateFlow(0)
    private var latestSecondarySaved: com.openautolink.app.secondary.SecondaryPreferencesSnapshot? = null
    val secondaryPreferences: StateFlow<com.openautolink.app.secondary.SecondaryPreferencesSnapshot?> = combine(
        preferences.secondaryDisplayPreferences.onEach { latestSecondarySaved = it }.catch {
            _carPlayApplyError.value = "Secondary display preferences could not be read. Optional edits are unavailable."
        }, secondaryRevision,
    ) { saved, _ -> secondaryDraft.preview(saved) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun updateSecondaryOutput(id: com.openautolink.app.secondary.SecondaryOutputId,
        edit: (com.openautolink.app.secondary.SecondaryOutputPreference) -> com.openautolink.app.secondary.SecondaryOutputPreference) {
        if (settingsEditsBlocked) return
        val saved = latestSecondarySaved ?: return
        if (saved.error != null) return
        secondaryDraft.update(saved, id, edit)
        secondaryRevision.value++
        _carPlayApplyError.value = ""
    }

    private var secondaryPresentationObserved = false
    private var secondaryPresentationTarget: com.openautolink.app.secondary.SecondaryDisplayDescriptor? = null

    /** Observe UI identity only. Discovery/composition must never mutate saved or staged intent. */
    fun observeSecondaryPresentationTarget(target: com.openautolink.app.secondary.SecondaryDisplayDescriptor?) {
        secondaryPresentationObserved = true
        secondaryPresentationTarget = target
    }

    /** Clear stale locator/epoch observations even when another settings tab is open. */
    fun observeSecondaryPresentationInventory(inventory: com.openautolink.app.secondary.SecondaryInventorySnapshot?) {
        val target = secondaryPresentationTarget ?: return
        if (inventory?.displays?.singleOrNull { it.id == target.id } != target) secondaryPresentationTarget = null
    }

    /** Shared Save is the explicit migration boundary for the binary presentation UI. */
    private fun stageSecondaryPresentationForSave(): Boolean {
        if (!secondaryPresentationObserved) return true
        val saved = latestSecondarySaved ?: return false
        if (saved.error != null) return false
        val selection = clusterDraft.preview(saved.legacyCluster.selection)
        val video = selection.mode == ClusterDisplayMode.MAP_VIDEO
        val target = secondaryPresentationTarget
        if (video && target == null) {
            _carPlayApplyError.value = "Choose a connected display before saving video."
            return false
        }
        val mode = if (video) ClusterDisplayMode.MAP_VIDEO else ClusterDisplayMode.NATIVE_ICONS
        clusterDraft.chooseDisplay(mode)
        val current = secondaryDraft.preview(saved)
        val ids = current.outputs.keys + listOfNotNull(target?.id)
        ids.forEach { id -> secondaryDraft.update(saved, id) { it.copy(enabled = video && id == target?.id) } }
        secondaryRevision.value++
        clusterRevision.value++
        return true
    }

    private val clusterRevision = MutableStateFlow(0)
    private val _clusterLoaded = MutableStateFlow(false)
    val clusterLoaded: StateFlow<Boolean> = _clusterLoaded
    private val _clusterSaving = MutableStateFlow(false)
    val clusterSaving: StateFlow<Boolean> = _clusterSaving
    val clusterSelection: StateFlow<ClusterOutputSelection> = combine(
        preferences.secondaryDisplayPreferences.onEach { clusterDraft.observe(it.legacyCluster); _clusterLoaded.value = true }
            .catch { _carPlayApplyError.value = "Secondary display preferences could not be read." },
        clusterRevision,
    ) { saved, _ -> clusterDraft.preview(saved.legacyCluster.selection) }.stateIn(viewModelScope, SharingStarted.Eagerly, ClusterOutputSelection())

    fun updateClusterSelection(edit: (ClusterOutputSelection) -> ClusterOutputSelection) {
        if (!_clusterLoaded.value || settingsEditsBlocked) return
        clusterDraft.update(edit)
        clusterRevision.value++
        _carPlayApplyError.value = ""
    }
    fun chooseClusterDisplay(mode: ClusterDisplayMode) {
        if (!_clusterLoaded.value || settingsEditsBlocked) return
        clusterDraft.chooseDisplay(mode)
        clusterRevision.value++
    }
    fun setClusterEnabled(enabled: Boolean) {
        if (!_clusterLoaded.value || settingsEditsBlocked) return
        clusterDraft.setEnabled(enabled)
        clusterRevision.value++
    }

    /** Shared Save boundary. Layout persistence is required from the production adapter.
     * Each store acknowledges separately; on any failure no restart/close is authorized.
     */
    suspend fun commitSettings(commitLayoutDraft: (suspend () -> Boolean)?): Boolean = kotlinx.coroutines.withContext(
        kotlinx.coroutines.currentCoroutineContext()[SettingsSaveTransaction] ?: SettingsSaveTransaction.next()
    ) {
        val receipt = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[SettingsSaveTransaction])
        receipt.event("begin", "pending", "revision=${clusterRevision.value} adapter=${commitLayoutDraft != null}")
        if (settingsEditsBlocked || !_clusterLoaded.value) {
            _carPlayApplyError.value = if (!_clusterLoaded.value)
                "Settings are still loading. Draft retained; retry Save when ready."
            else "Another settings operation is still running. Draft retained; retry Save when it finishes."
            receipt.event("blocked", "failed", "loaded=${_clusterLoaded.value} busy=$settingsEditsBlocked")
            return@withContext false
        }
        wirelessPortsEdit.value?.validationError()?.let {
            _carPlayApplyError.value = it
            return@withContext false
        }
        if (!stageSecondaryPresentationForSave()) return@withContext false
        _clusterSaving.value = true
        var stage = "carplay"
        try {
            // Audio controls still autosave. The explicit shared Save must not reconnect
            // ahead of audio writes already submitted from the same settings screen.
            audioMutation.withLock { }
            val carPlaySaved = persistCarPlaySettings(deferAdmission = true)
            receipt.event(stage, if (carPlaySaved) "success" else "failed")
            if (!carPlaySaved) return@withContext false
            stage = "common-wifi"
            persistCommonWifiDraft()
            stage = "secondary"
            val secondarySaved = secondaryDraft.commit { revision, edits ->
                preferences.updateSecondaryDisplayPreferences(revision, edits)
            }
            receipt.event(stage, if (secondarySaved) "success" else "failed")
            if (!secondarySaved) {
                _carPlayApplyError.value = "Secondary display settings could not be saved or changed elsewhere. Draft retained; no reconnect."
                return@withContext false
            }
            secondaryRevision.value++
            stage = "cluster"
            val saved = clusterDraft.commitPreferences { merge -> preferences.updateClusterOutputState(merge) }
            receipt.event(stage, if (saved) "success" else "failed")
            if (!saved) {
                _carPlayApplyError.value = "Cluster settings could not be saved. Try again."
                return@withContext false
            }
            clusterRevision.value++
            stage = "layout"
            if (commitLayoutDraft == null) {
                receipt.event(stage, "unavailable", "acceptedEdits=false")
            } else {
                val layoutSaved = try { commitLayoutDraft() }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                receipt.event(stage, if (layoutSaved) "success" else "failed")
                if (!layoutSaved) {
                    _carPlayApplyError.value = "Cluster layout could not be saved. Try again."
                    return@withContext false
                }
            }
            stage = "safe-area"
            persistSafeAreaDraft()
            receipt.event(stage, "success")
            stage = "projection-admission"
            val admissionSaved = persistProjectionAdmissionDraft()
            receipt.event(stage, if (admissionSaved) "success" else "failed")
            admissionSaved
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            _carPlayApplyError.value = "Save was interrupted. Draft retained; retry Save."
            receipt.event(stage, "cancelled")
            throw cancelled
        } catch (_: Exception) {
            _carPlayApplyError.value = "Settings could not be saved. Draft retained; try again."
            receipt.event(stage, "failed", "unexpected=true")
            false
        } finally { _clusterSaving.value = false }
    }

    // Shared, memory-only next-session draft. Reading it never starts either protocol.
    private val wirelessPortsEdit = MutableStateFlow<WirelessPortSettings?>(null)
    internal val wirelessPorts = combine(preferences.wirelessPorts, wirelessPortsEdit) { saved, edit ->
        edit ?: saved
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal fun updateWirelessPorts(change: (WirelessPortSettings) -> WirelessPortSettings) {
        if (settingsEditsBlocked) return
        val draft = wirelessPortsEdit.value ?: wirelessPorts.value ?: return
        wirelessPortsEdit.value = change(draft)
    }

    private val phoneProjectionModeEdit = MutableStateFlow<PhoneProjectionMode?>(null)
    private val askAtStartupEdit = MutableStateFlow<Boolean?>(null)
    internal fun updateAskAtStartup(value: Boolean) {
        if (!settingsEditsBlocked) askAtStartupEdit.value = value
    }
    private data class CarPlayConnectionEdit(val enabled: Boolean? = null, val transport: String? = null) {
        val isEmpty: Boolean get() = enabled == null && transport == null
        fun applyTo(settings: CarPlaySettings) = settings.copy(
            enabled = enabled ?: settings.enabled,
            connectionMode = transport ?: settings.connectionMode,
        )
    }
    private val carPlayConnectionEdit = MutableStateFlow(CarPlayConnectionEdit())
    private val carPlayDraft = CarPlaySettingsDraft()
    private val carPlayDraftRevision = MutableStateFlow(0)
    private val _carPlaySettingsLoaded = MutableStateFlow(false)
    val carPlaySettingsLoaded: StateFlow<Boolean> = _carPlaySettingsLoaded
    val carPlaySettings: StateFlow<CarPlaySettings> = combine(
        preferences.carPlaySettings.onEach { _carPlaySettingsLoaded.value = true },
        carPlayDraftRevision,
        wiredOnlyEdit,
        phoneProjectionModeEdit,
        carPlayConnectionEdit,
    ) { latest, _, wired, phones, connection ->
        val draft = carPlayDraft.preview(connection.applyTo(latest))
        draft.copy(enabled = phones?.carPlay ?: draft.enabled,
            connectionMode = if (wired == false) "wireless" else draft.connectionMode)
    }.stateIn(
        viewModelScope, SharingStarted.Eagerly, CarPlaySettings(),
    )
    private val carPlayMutation = Mutex()
    private val _carPlayPhones = MutableStateFlow<List<CarPlayPairedPhone>>(emptyList())
    val carPlayPhones: StateFlow<List<CarPlayPairedPhone>> = _carPlayPhones
    private val _carPlayIdentityReady = MutableStateFlow(false)
    val carPlayIdentityReady: StateFlow<Boolean> = _carPlayIdentityReady
    private val _carPlayPasswordSaved = MutableStateFlow(false)
    val carPlayPasswordSaved: StateFlow<Boolean> = _carPlayPasswordSaved
    private val _carPlaySettingsStatus = MutableStateFlow("")
    val carPlaySettingsStatus: StateFlow<String> = _carPlaySettingsStatus
    private val _carPlaySettingsSaving = MutableStateFlow(false)
    /** Transaction-wide edit/busy boundary, including the final runtime layout acknowledgement. */
    val carPlaySettingsSaving: StateFlow<Boolean> = combine(_carPlaySettingsSaving, _clusterSaving) { cp, cluster ->
        cp || cluster
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val settingsEditsBlocked: Boolean get() = _carPlaySettingsSaving.value || _clusterSaving.value

    private val _carPlayCredentialImportStatus = MutableStateFlow("")
    val carPlayCredentialImportStatus: StateFlow<String> = _carPlayCredentialImportStatus
    private val _carPlayCredentialImportBusy = MutableStateFlow(false)
    val carPlayCredentialImportBusy: StateFlow<Boolean> = _carPlayCredentialImportBusy

    /** Explicit import, independent of the shared preference Apply/Restart transaction. */
    fun importCarPlayCredentials(privateKey: android.net.Uri, certificate: android.net.Uri) {
        if (_carPlayCredentialImportBusy.value || settingsEditsBlocked) return
        _carPlayCredentialImportBusy.value = true
        _carPlayCredentialImportStatus.value = "Validating selected pair…"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                require(privateKey.scheme == "content" && certificate.scheme == "content")
                val imported = resolver.openInputStream(privateKey)?.use { key ->
                    resolver.openInputStream(certificate)?.use { cert ->
                        CarPlayCredentialImporter(getApplication<Application>().noBackupFilesDir).importPair(key, cert)
                    }
                } == true
                _carPlayCredentialImportStatus.value = if (imported) {
                    _carPlayIdentityReady.value = true
                    "Identity imported and locally validated. Save changes, then reconnect your phone. Phone acceptance is not verified."
                } else "Import failed. Choose a matching P-256 PKCS#8 key and single certificate (each at most 16 KiB). Existing identity is unchanged."
            } catch (_: Exception) {
                _carPlayCredentialImportStatus.value = "Could not read or import the selected files. Existing identity is unchanged."
            } finally {
                _carPlayCredentialImportBusy.value = false
            }
        }
    }

    internal fun updatePhoneProjectionMode(mode: PhoneProjectionMode) {
        if (settingsEditsBlocked || !_carPlaySettingsLoaded.value) return
        phoneProjectionModeEdit.value = mode
        _carPlayApplyError.value = ""
    }

    fun updateCarPlayEnabled(enabled: Boolean) {
        updateCarPlayDraft { it.copy(enabled = enabled) }
    }

    fun updateCarPlayDraft(edit: (CarPlaySettings) -> CarPlaySettings) {
        if (settingsEditsBlocked || !_carPlaySettingsLoaded.value) return
        carPlayDraft.update(edit)
        carPlayDraftRevision.value++
        _carPlayApplyError.value = ""
    }

    /** Secret remains only in this ViewModel's private memory, not a StateFlow or Bundle. */
    fun pendingCarPlayPassword(): String? = carPlayDraft.pendingPassword()
    fun updateCarPlayPassword(password: String?) {
        if (settingsEditsBlocked) return
        carPlayDraft.setPassword(password)
        _carPlayApplyError.value = ""
    }

    /** Reads only bonded devices. Never discovers, picks by name or starts either protocol. */
    fun refreshCarPlaySetup() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!carPlaySettings.value.enabled) return@launch
            try {
                val adapter = getApplication<Application>().getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
                _carPlayPhones.value = adapter?.bondedDevices.orEmpty().map { device ->
                    val cached = device.uuids?.takeIf { it.isNotEmpty() }
                    CarPlayPairedPhone(device.address, device.name ?: "Paired phone",
                        cached?.any { parcel ->
                            parcel.uuid.toString().equals(CARPLAY_IAP2_PHONE_UUID, ignoreCase = true)
                        })
                }.sortedWith(compareBy({ it.name }, { it.address }))
                _carPlaySettingsStatus.value = if (adapter?.isEnabled == true) "" else "Turn on Bluetooth in Android settings"
            } catch (_: SecurityException) {
                _carPlayPhones.value = emptyList()
                _carPlaySettingsStatus.value = "Allow Bluetooth access in the system app, then reopen Connection setup"
            }
            _carPlayIdentityReady.value = runCatching {
                com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient.load(java.io.File(
                    getApplication<Application>().noBackupFilesDir,
                    com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient.DIRECTORY,
                ))
            }.isSuccess // Local key consistency only; not proof that an iPhone trusts it.
            _carPlayPasswordSaved.value = runCatching {
                EncryptedSavedWifiPassword(getApplication()).load().isNotEmpty()
            }.getOrDefault(false)
        }
    }

    /** CarPlay-only editor commit; the shared Save always uses [commitSettings]. */
    suspend fun commitCarPlaySettings(): Boolean {
        if (settingsEditsBlocked) return false
        return persistCarPlaySettings()
    }

    private fun carPlaySaveError(next: CarPlaySettings, wired: Boolean, qualifyVideo: Boolean): String? {
        val error = carPlayEditError(if (wired) next.copy(connectionMode = "usb") else next)
        if (error != null) return error
        if (qualifyVideo && next.enabled && !next.usesWindowGeometry &&
            !com.openautolink.carplaylab.media.CarPlayDisplayPolicy.isQualified(next.displayRequest())) {
            return "This exact resolution and maximum FPS are not supported by the local decoder in Video."
        }
        return null
    }

    private suspend fun persistCarPlaySettings(deferAdmission: Boolean = false): Boolean {
        _carPlaySettingsSaving.value = true
        _carPlayApplyError.value = ""
        return try {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                carPlayMutation.withLock {
                    var validationError: String? = null
                    val mode = phoneProjectionModeEdit.value.takeIf { deferAdmission }
                    val retained = if (deferAdmission) carPlayConnectionEdit.value else CarPlayConnectionEdit()
                    var staged = retained
                    val wired = wiredOnlyEdit.value
                    val effectiveWired = wired ?: wiredOnly.value
                    fun validate(next: CarPlaySettings, qualifyVideo: Boolean) {
                        validationError = carPlaySaveError(next.copy(
                            enabled = mode?.carPlay ?: next.enabled,
                            connectionMode = if (wired == false) "wireless" else next.connectionMode,
                        ), effectiveWired, qualifyVideo)
                    }
                    var wroteCarPlay = false
                    val saved = carPlayDraft.commit { merge, password ->
                        preferences.updateCarPlaySettings({ stored ->
                            val next = merge(retained.applyTo(stored))
                            validate(next, qualifyVideo = true)
                            check(validationError == null)
                            if (deferAdmission) {
                                // Keep the existing partial save for unrelated CarPlay fields.
                                staged = CarPlayConnectionEdit(
                                    next.enabled.takeIf { it != stored.enabled },
                                    next.connectionMode.takeIf { it != stored.connectionMode },
                                )
                                next.copy(enabled = stored.enabled, connectionMode = stored.connectionMode)
                            } else {
                                next
                            }
                        }) {
                            if (password != null) EncryptedSavedWifiPassword(getApplication()).save(password)
                        }
                        wroteCarPlay = true
                    }
                    if (saved && !wroteCarPlay && deferAdmission && (mode != null || wired == false || !retained.isEmpty)) {
                        validate(retained.applyTo(preferences.carPlaySettings.first()), qualifyVideo = mode != null || !retained.isEmpty)
                    }
                    if (saved && validationError == null) {
                        if (deferAdmission) carPlayConnectionEdit.value = staged
                        carPlayDraftRevision.value++
                        _carPlayPasswordSaved.value = runCatching {
                            EncryptedSavedWifiPassword(getApplication()).load().isNotEmpty()
                        }.getOrDefault(false)
                    } else {
                        _carPlayApplyError.value = validationError ?: "CarPlay settings could not be saved. Check storage and try again."
                    }
                    saved && validationError == null
                }
            }
        } finally {
            _carPlaySettingsSaving.value = false
        }
    }

    private suspend fun persistProjectionAdmissionDraft(): Boolean {
        val phones = phoneProjectionModeEdit.value
        val wired = wiredOnlyEdit.value
        val aaTransport = directTransportEdit.value
        val carPlay = carPlayConnectionEdit.value
        val ask = askAtStartupEdit.value
        val ports = wirelessPortsEdit.value
        if (ports == null && phones == null && wired == null && aaTransport == null && ask == null && carPlay.isEmpty) return true

        // A cancelled prerequisite never enters this last stage. Once admitted, finish the
        // atomic write, process-policy publication and draft acknowledgement together.
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            var validationError: String? = null
            val changed = try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    preferences.saveProjectionAdmission(
                        ports = ports,
                        androidAuto = phones?.androidAuto, wired = wired, directTransport = aaTransport, askAtStartup = ask,
                        transformCarPlay = { saved ->
                            val next = carPlay.applyTo(saved)
                            next.copy(enabled = phones?.carPlay ?: next.enabled)
                        },
                        validate = { next, effectiveWired ->
                            if (phones != null || wired == false || !carPlay.isEmpty) {
                                validationError = carPlaySaveError(next, effectiveWired,
                                    qualifyVideo = phones != null || !carPlay.isEmpty)
                                check(validationError == null)
                            }
                        },
                    )
                }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException || validationError == null) throw failure
                _carPlayApplyError.value = requireNotNull(validationError)
                return@withContext false
            }
            wiredOnlyChangedBySave = wiredOnlyChangedBySave || changed
            wirelessPortsEdit.value = null
            phoneProjectionModeEdit.value = null
            askAtStartupEdit.value = null
            wiredOnlyEdit.value = null
            directTransportEdit.value = null
            carPlayConnectionEdit.value = CarPlayConnectionEdit()
            true
        }
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        preferences.videoAutoNegotiate,
        preferences.videoCodec,
        preferences.videoFps,
        preferences.displayMode,
        preferences.micSource,
        preferences.videoScalingMode,
        preferences.aaResolution,
        preferences.aaDpi,
        preferences.aaAutoDpi,
        preferences.aaWidthMargin,
        preferences.aaHeightMargin,
        preferences.aaAutoMargins,
        preferences.aaPixelAspect,
        preferences.aaTargetLayoutWidthDp,
        preferences.aaViewingDistanceMm,
        preferences.aaDecoderAdditionalDepth,
        preferences.driveSide,
        preferences.gpsForwarding,
        preferences.clusterNavigation,
        preferences.overlayStatsButton,
        preferences.fileLoggingEnabled,
        preferences.fileLoggingAutoStartUsb,
        preferences.logcatCaptureEnabled,
        preferences.syncAaTheme,
        preferences.hideAaClock,
        preferences.hidePhoneSignal,
        preferences.hideBatteryLevel,
        preferences.sendImuSensors,
        preferences.distanceUnits,
        preferences.safeAreaTop,
        preferences.safeAreaBottom,
        preferences.safeAreaLeft,
        preferences.safeAreaRight,
        preferences.keyRemap,
        preferences.volumeOffsetMedia,
        preferences.volumeOffsetNavigation,
        preferences.volumeOffsetAssistant,
        preferences.defaultPhoneName,
        preferences.manualIpEnabled,
        preferences.manualIpAddress,
        preferences.btMacOverride,
        preferences.logUploadEnabled,
        preferences.logUploadUrl,
        preferences.logUploadToken,
        preferences.logUploadDeviceLabel,
        preferences.logPersistEnabled,
        preferences.alwaysInPark,
        preferences.simulateIgnitionButton,
        preferences.overlayPhoneSwitchButton,
        preferences.overlayReconnectButton,
        preferences.evContributionConsent,
        preferences.oalUiScalePercent,
        preferences.overlayButtonShape,
    ) { values: Array<Any> ->
        SettingsUiState(
            videoAutoNegotiate = values[0] as Boolean,
            videoCodec = values[1] as String,
            videoFps = values[2] as Int,
            displayMode = values[3] as String,
            micSource = values[4] as String,
            videoScalingMode = values[5] as String,
            aaResolution = values[6] as String,
            aaDpi = values[7] as Int,
            aaAutoDpi = values[8] as Boolean,
            aaWidthMargin = values[9] as Int,
            aaHeightMargin = values[10] as Int,
            aaAutoMargins = values[11] as Boolean,
            aaPixelAspect = values[12] as Int,
            aaTargetLayoutWidthDp = values[13] as Int,
            aaViewingDistanceMm = values[14] as Int,
            aaDecoderAdditionalDepth = values[15] as Int,
            driveSide = values[16] as String,
            gpsForwarding = values[17] as Boolean,
            clusterNavigation = values[18] as Boolean,
            overlayStatsButton = values[19] as Boolean,
            fileLoggingEnabled = values[20] as Boolean,
            fileLoggingAutoStartUsb = values[21] as Boolean,
            logcatCaptureEnabled = values[22] as Boolean,
            syncAaTheme = values[23] as Boolean,
            hideAaClock = values[24] as Boolean,
            hidePhoneSignal = values[25] as Boolean,
            hideBatteryLevel = values[26] as Boolean,
            sendImuSensors = values[27] as Boolean,
            distanceUnits = values[28] as String,
            safeAreaTop = values[29] as Int,
            safeAreaBottom = values[30] as Int,
            safeAreaLeft = values[31] as Int,
            safeAreaRight = values[32] as Int,
            keyRemap = values[33] as String,
            volumeOffsetMedia = values[34] as Int,
            volumeOffsetNavigation = values[35] as Int,
            volumeOffsetAssistant = values[36] as Int,
            defaultPhoneName = values[37] as String,
            manualIpEnabled = values[38] as Boolean,
            manualIpAddress = values[39] as String,
            btMacOverride = values[40] as String,
            logUploadEnabled = values[41] as Boolean,
            logUploadUrl = values[42] as String,
            logUploadToken = values[43] as String,
            logUploadDeviceLabel = values[44] as String,
            logPersistEnabled = values[45] as Boolean,
            alwaysInPark = values[46] as Boolean,
            simulateIgnitionButton = values[47] as Boolean,
            overlayPhoneSwitchButton = values[48] as Boolean,
            overlayReconnectButton = values[49] as Boolean,
            evContributionConsent = values[50] as Boolean,
            oalUiScalePercent = values[51] as Int,
            overlayButtonShape = values[52] as String,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SettingsUiState()
    )

    val galVersion: StateFlow<String> = preferences.galVersion.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_GAL_VERSION,
    )


    private val _hotspotSsidOverride = MutableStateFlow(AppPreferences.DEFAULT_HOTSPOT_SSID)
    private val _hotspotPasswordOverride = MutableStateFlow(AppPreferences.DEFAULT_HOTSPOT_PASSWORD)
    private val _wppBssidOverride = MutableStateFlow("")
    private val _wppApInterfaceOverride = MutableStateFlow(AppPreferences.DEFAULT_WPP_AP_INTERFACE)
    private val _wppChannelMhzOverride = MutableStateFlow("")
    private val _directTransportOverride = MutableStateFlow(AppPreferences.DEFAULT_DIRECT_TRANSPORT)
    private val directTransportEdit = MutableStateFlow<String?>(null)
    private val directTransportPreview = combine(_directTransportOverride, directTransportEdit, wiredOnlyEdit) { saved, draft, wired ->
        if (wired == false) AppPreferences.DIRECT_TRANSPORT_WPP else draft ?: saved
    }

    private val seedIdrThresholds = preferences.seedIdrThresholds.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        com.openautolink.app.video.SeedIdrThresholds(),
    )

    init {
        viewModelScope.launch {
            preferences.hotspotSsid.collect { _hotspotSsidOverride.value = it }
        }
        viewModelScope.launch {
            preferences.hotspotPassword.collect { _hotspotPasswordOverride.value = it }
        }
        viewModelScope.launch {
            preferences.wppBssid.collect { _wppBssidOverride.value = it }
        }
        viewModelScope.launch {
            preferences.wppApInterface.collect { _wppApInterfaceOverride.value = it }
        }
        viewModelScope.launch {
            preferences.wppChannelMhz.collect {
                _wppChannelMhzOverride.value = if (it > 0) it.toString() else ""
            }
        }
        viewModelScope.launch {
            preferences.directTransport.collect { _directTransportOverride.value = it }
        }
    }

    val settingsState: StateFlow<SettingsUiState> = combine(
        uiState,
        _hotspotSsidOverride,
        _hotspotPasswordOverride,
        directTransportPreview,
        _wppBssidOverride,
        _wppApInterfaceOverride,
        _wppChannelMhzOverride,
        galVersion,
        seedIdrThresholds,
        safeAreaDraft,
        combine(preferences.projectionConnectionPolicy.state, phoneProjectionModeEdit) { saved, pending -> pending?.androidAuto ?: saved.androidAutoAllowed },
        combine(preferences.projectionConnectionPolicy.state, askAtStartupEdit) { saved, pending -> pending ?: saved.askAtStartup },
    ) { arr ->
        val state = arr[0] as SettingsUiState
        val controlArea = arr[9] as SafeAreaDraft?
        state.copy(
            safeAreaTop = controlArea?.top ?: state.safeAreaTop,
            safeAreaBottom = controlArea?.bottom ?: state.safeAreaBottom,
            safeAreaLeft = controlArea?.left ?: state.safeAreaLeft,
            safeAreaRight = controlArea?.right ?: state.safeAreaRight,
            hotspotSsid = arr[1] as String, hotspotPassword = arr[2] as String,
            directTransport = arr[3] as String, wppBssid = arr[4] as String,
            androidAutoEnabled = arr[10] as Boolean,
            askAtStartup = arr[11] as Boolean,
            wppApInterface = arr[5] as String,
            wppChannelMhz = arr[6] as String,
            galVersion = arr[7] as String,
            videoSeedThresholdH264 = (arr[8] as com.openautolink.app.video.SeedIdrThresholds).h264Bytes,
            videoSeedThresholdH265 = (arr[8] as com.openautolink.app.video.SeedIdrThresholds).h265Bytes,
            videoSeedThresholdVp9 = (arr[8] as com.openautolink.app.video.SeedIdrThresholds).vp9Bytes,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SettingsUiState()
    )

    // ── Multi-phone (Car Hotspot mode) ─────────────────────────────────
    // Exposed as separate flows rather than baked into [SettingsUiState] —
    // [combine] is already at its max-arg limit and the multi-phone settings
    // change independently of the rest.

    private val knownPhonesStore = com.openautolink.app.data.KnownPhonesStore(preferences)

    val connectionMode: StateFlow<String> = preferences.connectionMode.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_CONNECTION_MODE,
    )

    val defaultPhoneId: StateFlow<String> = preferences.defaultPhoneId.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_DEFAULT_PHONE_ID,
    )

    val knownPhones: StateFlow<List<com.openautolink.app.data.KnownPhone>> =
        knownPhonesStore.phones.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            emptyList(),
        )

    val alwaysAskPhone: StateFlow<Boolean> = preferences.alwaysAskPhone.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppPreferences.DEFAULT_ALWAYS_ASK_PHONE,
    )

    fun updateConnectionMode(mode: String) {
        viewModelScope.launch { preferences.setConnectionMode(mode) }
    }

    fun setDefaultPhoneId(id: String) {
        viewModelScope.launch { preferences.setDefaultPhoneId(id) }
    }

    fun forgetKnownPhone(id: String) {
        viewModelScope.launch { knownPhonesStore.remove(id) }
    }

    fun setAlwaysAskPhone(enabled: Boolean) {
        viewModelScope.launch { preferences.setAlwaysAskPhone(enabled) }
    }

    val carHotspotAutoInterface: StateFlow<Boolean> =
        preferences.carHotspotAutoInterface.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            AppPreferences.DEFAULT_CAR_HOTSPOT_AUTO_INTERFACE,
        )

    val carHotspotInterfaceName: StateFlow<String> =
        preferences.carHotspotInterfaceName.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            AppPreferences.DEFAULT_CAR_HOTSPOT_INTERFACE_NAME,
        )

    fun setCarHotspotAutoInterface(enabled: Boolean) {
        viewModelScope.launch { preferences.setCarHotspotAutoInterface(enabled) }
    }

    fun setCarHotspotInterfaceName(name: String) {
        viewModelScope.launch { preferences.setCarHotspotInterfaceName(name) }
    }

    /**
     * Snapshot of currently-up, non-virtual interfaces from
     * [com.openautolink.app.transport.PhoneDiscovery]. Used by the dropdown
     * when the user disables auto-detection.
     */
    fun listCarHotspotInterfaces(): List<Pair<String, String>> {
        return com.openautolink.app.transport.PhoneDiscovery
            .getInstance(getApplication())
            .listRealInterfaces()
    }

    fun updateWppChannelMhz(mhz: String) {
        _wppChannelMhzOverride.value = mhz
        viewModelScope.launch { preferences.setWppChannelMhz(mhz.trim().toIntOrNull() ?: 0) }
    }

    fun updateWppApInterface(name: String) {
        _wppApInterfaceOverride.value = name
        viewModelScope.launch { preferences.setWppApInterface(name) }
    }

    fun updateWppBssid(bssid: String) {
        _wppBssidOverride.value = bssid
        viewModelScope.launch { preferences.setWppBssid(bssid) }
    }


    fun updateDirectTransport(transport: String) {
        if (settingsEditsBlocked) return
        if (transport != AppPreferences.DIRECT_TRANSPORT_WPP && transport != AppPreferences.DIRECT_TRANSPORT_USB) return
        directTransportEdit.value = transport
    }

    fun updateHotspotSsid(ssid: String) {
        viewModelScope.launch { preferences.setHotspotSsid(ssid) }
    }

    fun updateHotspotPassword(password: String) {
        viewModelScope.launch { preferences.setHotspotPassword(password) }
    }
    fun updateVideoCodec(codec: String) {
        viewModelScope.launch { preferences.setVideoCodec(codec) }
    }

    fun updateVideoSeedThresholdH264(bytes: Int) {
        viewModelScope.launch { preferences.setVideoSeedThresholdH264(bytes) }
    }

    fun updateVideoSeedThresholdH265(bytes: Int) {
        viewModelScope.launch { preferences.setVideoSeedThresholdH265(bytes) }
    }

    fun updateVideoSeedThresholdVp9(bytes: Int) {
        viewModelScope.launch { preferences.setVideoSeedThresholdVp9(bytes) }
    }

    fun updateVideoAutoNegotiate(enabled: Boolean) {
        viewModelScope.launch { preferences.setVideoAutoNegotiate(enabled) }
    }

    fun updateVideoFps(fps: Int) {
        viewModelScope.launch { preferences.setVideoFps(fps) }
    }

    fun updateGalVersion(version: String) {
        viewModelScope.launch { preferences.setGalVersion(version) }
    }

    /** Local UI preference applies live; never enters the projection reconnect transaction. */
    fun updateOalUiScalePercent(percent: Int) {
        viewModelScope.launch { preferences.setOalUiScalePercent(percent) }
    }

    /** Local appearance preference applies immediately without reconnecting. */
    fun updateOverlayButtonShape(shape: String) {
        viewModelScope.launch { preferences.setOverlayButtonShape(shape) }
    }

    fun updateDisplayMode(mode: String) {
        viewModelScope.launch { preferences.setDisplayMode(mode) }
    }

    private val audioMutation = Mutex()
    private val _audioSaveError = MutableStateFlow("")
    val audioSaveError: StateFlow<String> = _audioSaveError

    /** Ordinary audio writes never validate or commit the connection/video/display draft. */
    private fun saveAudio(write: suspend () -> Unit) {
        viewModelScope.launch {
            audioMutation.withLock {
                try {
                    write()
                    _audioSaveError.value = ""
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _audioSaveError.value = "Audio settings could not be saved. Try again."
                }
            }
        }
    }

    fun updateMicSource(source: String) {
        saveAudio { preferences.setMicSource(source) }
    }

    fun updateCarPlayHotspotAudio(bluetoothMedia: Boolean) {
        saveAudio {
            preferences.updateCarPlaySettings(transform = { it.copy(hotspotBluetoothAudio = bluetoothMedia) })
        }
    }

    fun updateCarPlayBufferedAudio(enabled: Boolean) {
        saveAudio {
            preferences.updateCarPlaySettings(transform = { it.copy(bufferedAudio = enabled) })
        }
    }

    fun updateBtMacOverride(mac: String) {
        viewModelScope.launch { preferences.setBtMacOverride(mac) }
    }

    fun updateVideoScalingMode(mode: String) {
        viewModelScope.launch { preferences.setVideoScalingMode(mode) }
    }

    fun updateAaResolution(resolution: String) {
        viewModelScope.launch { preferences.setAaResolution(resolution) }
    }

    fun updateAaDpi(dpi: Int) {
        viewModelScope.launch { preferences.setAaDpi(dpi) }
    }

    fun updateAaAutoDpi(value: Boolean) {
        viewModelScope.launch { preferences.setAaAutoDpi(value) }
    }

    fun updateAaWidthMargin(margin: Int) {
        viewModelScope.launch { preferences.setAaWidthMargin(margin) }
    }

    fun updateAaHeightMargin(margin: Int) {
        viewModelScope.launch { preferences.setAaHeightMargin(margin) }
    }

    fun updateAaAutoMargins(value: Boolean) {
        viewModelScope.launch { preferences.setAaAutoMargins(value) }
    }

    fun updateAaPixelAspect(value: Int) {
        viewModelScope.launch { preferences.setAaPixelAspect(value) }
    }

    fun updateAaTargetLayoutWidthDp(value: Int) {
        viewModelScope.launch { preferences.setAaTargetLayoutWidthDp(value) }
    }

    fun updateAaViewingDistanceMm(value: Int) {
        viewModelScope.launch { preferences.setAaViewingDistanceMm(value) }
    }

    fun updateAaDecoderAdditionalDepth(value: Int) {
        viewModelScope.launch { preferences.setAaDecoderAdditionalDepth(value) }
    }

    fun updateDriveSide(side: String) {
        viewModelScope.launch { preferences.setDriveSide(side) }
    }

    fun updateGpsForwarding(enabled: Boolean) {
        viewModelScope.launch { preferences.setGpsForwarding(enabled) }
    }

    fun updateAlwaysInPark(enabled: Boolean) {
        viewModelScope.launch { preferences.setAlwaysInPark(enabled) }
    }

    fun updateClusterNavigation(enabled: Boolean) = setClusterEnabled(enabled)

    fun updateOverlayStatsButton(visible: Boolean) {
        viewModelScope.launch { preferences.setOverlayStatsButton(visible) }
    }

    fun updateOverlayPhoneSwitchButton(visible: Boolean) {
        viewModelScope.launch { preferences.setOverlayPhoneSwitchButton(visible) }
    }

    fun updateOverlayReconnectButton(visible: Boolean) {
        viewModelScope.launch { preferences.setOverlayReconnectButton(visible) }
    }

    fun updateFileLoggingEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setFileLoggingEnabled(enabled) }
    }

    fun updateFileLoggingAutoStartUsb(enabled: Boolean) {
        viewModelScope.launch { preferences.setFileLoggingAutoStartUsb(enabled) }
    }

    fun updateLogcatCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setLogcatCaptureEnabled(enabled) }
    }

    fun updateLogPersistEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setLogPersistEnabled(enabled) }
    }

    fun updateLogUploadEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setLogUploadEnabled(enabled) }
    }

    private val evRenewal = EvContributionRenewal(
        preferences = preferences,
        rawParkCurrent = {
            val data = com.openautolink.app.input.ProcessVehicleDataRuntime.latestVehicleData()?.value
            data != null && com.openautolink.app.diagnostics.EvFreshParkGate().run {
                val now = SystemClock.elapsedRealtime()
                observe(data, now)
                rawParkAuthorization(now)
            }
        },
        supportsAccuracy = EvReceiverCapability()::supportsAccuracy,
    )

    /** Called only by the explicit confirmation, in the lifetime of the Diagnostics pane. */
    internal suspend fun updateEvContributionConsent(): EvRenewalResult = try {
        evRenewal.renew()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        EvRenewalResult.SAVE_FAILED
    }

    fun disableEvContributionConsent() = mutateEvReceiverSettings(EvReceiverField.OFF)

    private fun mutateEvReceiverSettings(field: EvReceiverField, value: String = "") {
        // All Settings entry points reserve against the shared store before dispatch.
        val write = preferences.reserveEvReceiverWrite(field, value)
        viewModelScope.launch { preferences.applyEvReceiverWrite(write) }
            .invokeOnCompletion { preferences.finishEvReceiverWrite(write) }
    }

    fun deletePendingEvContributions() {
        viewModelScope.launch(Dispatchers.IO) {
            com.openautolink.app.diagnostics.EvContributionService.deletePendingEvContributions()
        }
    }

    fun updateSimulateIgnitionButton(enabled: Boolean) {
        viewModelScope.launch { preferences.setSimulateIgnitionButton(enabled) }
    }

    fun updateLogUploadUrl(url: String) = mutateEvReceiverSettings(EvReceiverField.URL, url)

    fun updateLogUploadToken(token: String) = mutateEvReceiverSettings(EvReceiverField.TOKEN, token)

    fun updateLogUploadDeviceLabel(label: String) {
        viewModelScope.launch { preferences.setLogUploadDeviceLabel(label) }
    }

    fun updateSyncAaTheme(enabled: Boolean) {
        viewModelScope.launch { preferences.setSyncAaTheme(enabled) }
    }

    fun updateHideAaClock(enabled: Boolean) {
        viewModelScope.launch { preferences.setHideAaClock(enabled) }
    }

    fun updateHidePhoneSignal(enabled: Boolean) {
        viewModelScope.launch { preferences.setHidePhoneSignal(enabled) }
    }

    fun updateHideBatteryLevel(enabled: Boolean) {
        viewModelScope.launch { preferences.setHideBatteryLevel(enabled) }
    }

    fun updateSendImuSensors(enabled: Boolean) {
        viewModelScope.launch { preferences.setSendImuSensors(enabled) }
    }

    fun updateDistanceUnits(units: String) {
        viewModelScope.launch {
            preferences.setDistanceUnits(units)
            com.openautolink.app.cluster.ClusterNavigationState.distanceUnits = units
        }
    }

    /** Editor Done stages next-session control-area values; only shared Save persists them. */
    fun updateSafeAreaInsets(top: Int, bottom: Int, left: Int, right: Int) {
        if (settingsEditsBlocked) return
        safeAreaDraft.value = SafeAreaDraft(top, bottom, left, right)
    }

    fun updateKeyRemap(json: String) {
        viewModelScope.launch {
            preferences.setKeyRemap(json)
            val count = if (json.isBlank()) {
                0
            } else {
                runCatching { org.json.JSONObject(json).length() }.getOrDefault(0)
            }
            com.openautolink.app.diagnostics.OalLog.i(
                "input",
                "Key remap persisted: count=$count mappings=$json",
            )
        }
    }

    fun updateVolumeOffsetMedia(offset: Int) {
        saveAudio { preferences.setVolumeOffsetMedia(offset) }
    }

    fun updateVolumeOffsetNavigation(offset: Int) {
        saveAudio { preferences.setVolumeOffsetNavigation(offset) }
    }

    fun updateVolumeOffsetAssistant(offset: Int) {
        saveAudio { preferences.setVolumeOffsetAssistant(offset) }
    }

    fun updateManualIpEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setManualIpEnabled(enabled) }
    }

    fun updateManualIpAddress(address: String) {
        viewModelScope.launch { preferences.setManualIpAddress(address) }
    }


    /** Reconnect the AA session with current settings. Called from Settings "Save changes". */
    fun saveAndReconnect() {
        viewModelScope.launch {
            val sm = com.openautolink.app.session.SessionManager.instanceOrNull() ?: return@launch
            val codec = preferences.videoCodec.first()
            val seedIdrThresholds = preferences.seedIdrThresholds.first()
            val micSrc = preferences.micSource.first()
            val scalingMode = preferences.videoScalingMode.first()
            val hotspotSsid = preferences.hotspotSsid.first()
            val hotspotPassword = preferences.hotspotPassword.first()
            val directTransport = preferences.effectiveDirectTransport.first()
            val wppInterfaceName = _wppApInterfaceOverride.value
            preferences.setWppApInterface(wppInterfaceName)
            val videoAutoNeg = preferences.videoAutoNegotiate.first()
            val aaRes = preferences.aaResolution.first()
            val aaDpi = preferences.aaDpi.first()
            val aaAutoDpi = preferences.aaAutoDpi.first()
            val aaWM = preferences.aaWidthMargin.first()
            val aaHM = preferences.aaHeightMargin.first()
            val aaPA = preferences.aaPixelAspect.first()
            val aaTargetLayoutDp = preferences.aaTargetLayoutWidthDp.first()
            val aaViewDistMm = preferences.aaViewingDistanceMm.first()
            val aaDecAddDepth = preferences.aaDecoderAdditionalDepth.first()
            val aaAutoM = preferences.aaAutoMargins.first()
            val videoFps = preferences.videoFps.first()
            val galVersion = preferences.galVersion.first()
            val driveSide = preferences.driveSide.first()
            val hideClock = preferences.hideAaClock.first()
            val hideSignal = preferences.hidePhoneSignal.first()
            val hideBattery = preferences.hideBatteryLevel.first()
            val gpsForwarding = preferences.gpsForwarding.first()
            val volMedia = preferences.volumeOffsetMedia.first()
            val volNav = preferences.volumeOffsetNavigation.first()
            val volAssistant = preferences.volumeOffsetAssistant.first()
            val manualIpEnabled = preferences.manualIpEnabled.first()
            val manualIp = if (manualIpEnabled) preferences.manualIpAddress.first().takeIf { it.isNotBlank() } else null
            val saTop = preferences.safeAreaTop.first()
            val saBottom = preferences.safeAreaBottom.first()
            val saLeft = preferences.safeAreaLeft.first()
            val saRight = preferences.safeAreaRight.first()
            sm.reconnect(
                codecPreference = codec,
                micSourcePreference = micSrc,
                scalingMode = scalingMode,
                directTransport = directTransport,
                wppInterfaceName = wppInterfaceName,
                hotspotSsid = hotspotSsid,
                hotspotPassword = hotspotPassword,
                videoAutoNegotiate = videoAutoNeg,
                aaResolution = aaRes,
                aaDpi = aaDpi,
                aaAutoDpi = aaAutoDpi,
                aaWidthMargin = aaWM,
                aaHeightMargin = aaHM,
                aaPixelAspect = aaPA,
                aaTargetLayoutWidthDp = aaTargetLayoutDp,
                aaViewingDistanceMm = aaViewDistMm,
                aaDecoderAdditionalDepth = aaDecAddDepth,
                aaAutoMargins = aaAutoM,
                videoFps = videoFps,
                driveSide = driveSide,
                hideClock = hideClock,
                hideSignal = hideSignal,
                hideBattery = hideBattery,
                volumeOffsetMedia = volMedia,
                volumeOffsetNavigation = volNav,
                volumeOffsetAssistant = volAssistant,
                manualIpAddress = manualIp,
                safeAreaTop = saTop,
                safeAreaBottom = saBottom,
                safeAreaLeft = saLeft,
                safeAreaRight = saRight,
                gpsForwarding = gpsForwarding,
                galVersion = galVersion,
                seedIdrThresholds = seedIdrThresholds,
            )
        }
    }
}
