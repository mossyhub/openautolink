// SPDX-License-Identifier: GPL-3.0-only
// Narrow Android backend; CSD/NAL and PCM wire rules adapted from pinned DiPlay.
package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioFormat as PlatformAudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.openautolink.carplaylab.media.CarPlayDisplayPolicy
import com.openautolink.carplaylab.media.CarPlayDisplayPreferences
import com.openautolink.carplaylab.media.CarPlayDisplaySelection
import com.shilapi.xcertplay.airplay.*
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Transport permission is never an Android output grant. */
enum class CarPlayPlayDisposition(val token: String, val transportPermitted: Boolean, val outputPermitted: Boolean) {
    GRANTED("granted", true, true),
    RETAINED("retained", true, true),
    DEFERRED("deferred", true, false),
    INTERRUPTED("interrupted", true, false),
    DENIED("denied", false, false),
    CLOSED("closed", false, false),
}

/** H264/platform-decoded output and optional platform-encoded, permission-gated microphone. */
class AndroidMediaSink(
    context: Context,
    surface: Surface,
    private val display: CarPlayDisplaySelection = CarPlayDisplayPolicy.select(CarPlayDisplayPreferences()),
    private val onStatus: (String) -> Unit = {},
    // Retained source compatibility only: presentation loss must never call session teardown.
    @Suppress("UNUSED_PARAMETER") onSurfaceLost: () -> Unit = {},
    private val telemetry: com.openautolink.carplaylab.media.ReceiverTelemetry = com.openautolink.carplaylab.media.ReceiverTelemetry(0),
    private val videoSelection: CarPlayVideoSelection = CarPlayVideoSelection(display.display.width,
        display.display.height,display.display.fps,display.decoderName),
    private val videoCodecFactory: (String) -> MediaCodec = MediaCodec::createByCodecName,
    private val microphoneExperiment: CarPlayMicrophoneExperimentProfile? = null,
    private val microphoneCapability: MicrophoneCapability? = null,
    private val captureLedger: CaptureAcquisitionLedger? = null,
    private val audioDiagnostic: ((String, () -> Boolean) -> Boolean)? = null,
    private val speechRecognitionProfile: CarPlayMicrophoneExperimentProfile? = null,
    private val captureAdmission: () -> Boolean = { false },
    private val manualMicrophoneExperiment: Boolean = microphoneExperiment != null || speechRecognitionProfile != null,
    // Frozen exact qualification; null keeps the existing single-display path unchanged.
    clusterVideoSelection: CarPlayVideoSelection? = null,
) : MediaSink, Closeable {
    private val closed = AtomicBoolean()
    init { AndroidMicrophoneSupport.initialize(context) }
    // One exact session/type/audioType/generation, including stalled platform retirees.
    private val microphones = MicrophoneOwnerSlot<MicrophoneStreamId, MicrophoneUplink>(
        { it.isRetired }, { it.isClosed })
    private val microphoneOwners = ConcurrentHashMap.newKeySet<MicrophoneUplink>()
    private val captureRevoked = AtomicBoolean()
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var focusRevision = 0L
    // Last platform request retained for existing diagnostic/test readers, never used for ownership.
    private var focus: AudioFocusRequest? = null
    private class FocusOwner(val purpose: CarPlayFocusPurpose) {
        @Volatile var request: AudioFocusRequest? = null
        var retiring: AudioFocusRequest? = null
        var retirementRequired = false
        @Volatile var revision = 0L
        var granted = false
        var blocked = false // Only this purpose's real grant can clear denial/permanent loss.
        // Explicit PLAY authorizes one later attempt if this blocked purpose is inactive.
        // It is not a grant or a call-interaction identity; SETUP/packets never replenish it.
        var recoveryAuthorized = false
        var volume = 1f
        var mute = "unmuted"
    }
    private val focusOwners = CarPlayFocusPurpose.entries.associateWith { FocusOwner(it) }
    private class MediaPlayAuthorization(val generation: Long, val current: () -> Boolean)
    private val mediaPlayGeneration = AtomicLong()
    // Test boundary after listener ownership selection, before atomic revocation.
    @Volatile internal var beforePhoneResumeLossRevocation: (() -> Unit)? = null
    private class PhoneResumePermit(val epoch:Long,val current:()->Boolean)
    // One CAS domain: listener identity, original authority epochs and retained permit.
    // Neither ingress cancellation nor owner installation waits for focus Binder.
    private data class PhoneResumeState(val revision:Long=0,val epoch:Long=0,
        val observation:Long=0,val pending:PhoneResumePermit?=null)
    private val phoneResumeState=java.util.concurrent.atomic.AtomicReference(PhoneResumeState())
    fun phoneResumeGeneration():Long=phoneResumeState.get().epoch
    fun phoneObservationGeneration():Long=phoneResumeState.get().observation
    fun cancelPhoneResume(clearObservation:Boolean=true) {
        val old=phoneResumeState.getAndUpdate {
            it.copy(epoch=it.epoch+1,observation=it.observation+if(clearObservation) 1 else 0,pending=null)
        }
        if (old.pending!=null) phoneResumePolicy("canceled")
    }
    private fun takePhoneResume():PhoneResumePermit? =
        phoneResumeState.getAndUpdate { it.copy(pending=null) }.pending
    private fun cancelPhoneResumeForLoss(revision:Long) {
        var selected=phoneResumeState.get()
        if (selected.revision!=revision) return
        beforePhoneResumeLossRevocation?.invoke()
        while (selected.revision==revision) {
            val revoked=selected.copy(epoch=selected.epoch+1,observation=selected.observation+1,pending=null)
            if (phoneResumeState.compareAndSet(selected,revoked)) {
                if (selected.pending!=null) phoneResumePolicy("canceled")
                return
            }
            // Retry only while the exact listener still owns this authority. Never
            // perform a global epoch increment after a successor has been installed.
            selected=phoneResumeState.get()
        }
    }
    private fun phoneResumePolicy(result:String) = report("media stage=media-resume-policy reason=phone-resume result=$result")
    private class MediaOutputState
    private val mediaOutputState=java.util.concurrent.atomic.AtomicReference<MediaOutputState?>()
    @Volatile private var mediaOutputObserver:((Boolean,()->Boolean)->Unit)?=null
    /** Observer only enqueues bounded metadata work; never performs platform calls here. */
    fun setMediaOutputObserver(observer:(Boolean,()->Boolean)->Unit) { mediaOutputObserver=observer }
    private fun publishBlockedMediaOutput() {
        val state=MediaOutputState();mediaOutputState.set(state)
        mediaOutputObserver?.invoke(true) { !closed.get() && mediaOutputState.get()===state }
    }
    private fun publishGrantedMediaOutput(expected:MediaOutputState?,current:()->Boolean) {
        val state=MediaOutputState()
        // A STOP/loss delivered during Binder wins over this older positive completion.
        if (current() && mediaOutputState.compareAndSet(expected,state))
            mediaOutputObserver?.invoke(false) { !closed.get() && mediaOutputState.get()===state && current() }
    }
    // Lock-free mirror of MEDIA's focus, written by applyFocus after every MEDIA focus change, so
    // command ingress can read it without waiting on a focus Binder call that holds the monitor.
    @Volatile private var mediaFocusHeld=false
    /** MEDIA holds a granted request that no denial or permanent loss has blocked (ducking included). */
    fun holdsMediaFocus():Boolean = !closed.get() && mediaFocusHeld
    // Another source holds the speakers: MEDIA's latest focus outcome was a permanent loss or a
    // denied request, and no grant has followed. Never set merely because nothing has been
    // requested yet (session start, between streams) or by cancelling a request.
    @Volatile private var mediaFocusLost=false
    /** Another source took (permanent loss) or kept (denial) the speakers from MEDIA. */
    fun lostMediaFocus():Boolean = !closed.get() && mediaFocusLost
    @Volatile private var mediaFocusLossObserver:(()->Unit)?=null
    /** Permanent loss of granted MEDIA focus, or a denied MEDIA request, after local revocation. Must only queue work. */
    fun setMediaFocusLossObserver(observer:()->Unit) { mediaFocusLossObserver=observer }
    @Volatile private var communicationMode:Int?=runCatching { manager?.mode }.getOrNull()
    @Volatile private var phoneInteractionBusy=false
    private val communicationListener=AudioManager.OnModeChangedListener { mode ->
        communicationMode=mode
        if (knownCommunicationBusy(mode)) cancelPhoneResume()
        else synchronized(this) { resumeAuthorizedMedia() }
    }
    init { runCatching { manager?.addOnModeChangedListener(java.util.concurrent.Executor { it.run() },communicationListener) } }
    fun phoneResumeEligible():Boolean = !closed.get() &&
        (phoneInteractionBusy || !knownCommunicationBusy(communicationMode))
    private fun knownCommunicationBusy(mode:Int?):Boolean = mode?.let {
        it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION || it == AudioManager.MODE_RINGTONE
    } == true
    private fun communicationBusy():Boolean = runCatching { manager?.mode }.getOrNull()?.let {
        it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION || it == AudioManager.MODE_RINGTONE
    } == true // absence remains UNKNOWN, never evidence of a globally call-free vehicle
    /** MEDIA-only, no HID; one exact retained edge may defer behind live call/Siri membership. */
    @Synchronized fun preparePhoneResume(current:()->Boolean):Boolean {
        if (closed.get() || !current()) { phoneResumePolicy("canceled");return false }
        val permit=PhoneResumePermit(phoneResumeGeneration(),current)
        if (hasLiveInteraction() || communicationBusy() || trackPurposes.values.none { it == CarPlayFocusPurpose.MEDIA }) {
            phoneResumeState.getAndUpdate { if(it.epoch==permit.epoch) it.copy(pending=permit) else it }
            phoneResumePolicy("deferred");return true
        }
        return consumePhoneResume(permit)
    }
    private fun consumePhoneResume(permit:PhoneResumePermit):Boolean {
        fun current()=!closed.get() && permit.epoch==phoneResumeGeneration() && permit.current()
        if (!current() || hasLiveInteraction() || communicationBusy()) { phoneResumePolicy("canceled");return false }
        val media=focusOwners.getValue(CarPlayFocusPurpose.MEDIA)
        media.blocked=true;media.volume=0f;media.mute="denied";applyFocus(media)
        abandonFocus(media)
        val granted=requestFocus(media,"phone-resume",::current)
        phoneResumePolicy(if (!current()) "canceled" else if (granted) "granted" else "denied")
        return granted
    }
    private var deferredMediaStartGeneration: Long? = null
    private val pendingMediaPlay = java.util.concurrent.atomic.AtomicReference<MediaPlayAuthorization?>()
    private fun authorized(play: MediaPlayAuthorization) = !closed.get() &&
        mediaPlayGeneration.get() == play.generation && play.current()

    /** PAUSE/STOP and owner retirement cancel intent without waiting for a platform call. */
    fun cancelPendingMediaPlay(clearObservation:Boolean=true) {
        cancelPhoneResume(clearObservation)
        mediaPlayGeneration.incrementAndGet()
        pendingMediaPlay.set(null)
        publishBlockedMediaOutput()
    }
    // Test boundary after a caller selects pending PLAY, before its atomic consumption.
    @Volatile internal var beforeMediaPlayConsumption: (() -> Unit)? = null
    private fun requestAuthorizedMedia(media: FocusOwner): Boolean {
        beforeMediaPlayConsumption?.invoke()
        // Selecting deferred PLAY is not a grant, even if STOP clears it before consumption.
        // Latch output closed before nullable consumption, predicate evaluation or Binder.
        media.blocked = true
        media.volume = 0f
        media.mute = "denied"
        applyFocus(media)
        val play = pendingMediaPlay.getAndSet(null) ?: return false
        if (!authorized(play)) return false
        abandonFocus(media)
        return requestFocus(media,"user-play") { authorized(play) }
    }
    private val tracks = ConcurrentHashMap<AudioStreamId, AudioOutputTrack>()
    private val trackPurposes = mutableMapOf<AudioStreamId, CarPlayFocusPurpose?>()
    private fun focusAttenuation(owner: FocusOwner, alternate: Boolean): Pair<Float, String> {
        // Alternate has no primary request. Once MEDIA's listener is actually retired,
        // its temporary interruption has no recovery callback and must not strand guidance.
        // Real denial/permanent loss and unresolved retirement remain restrictive.
        val retiredInterruption = alternate && owner.request == null && owner.retiring == null &&
            !owner.blocked && (owner.mute == "transient" || owner.mute == "duck" || owner.mute == "deferred")
        return if (retiredInterruption) 1f to "unmuted" else owner.volume to owner.mute
    }
    private fun applyFocus(owner: FocusOwner) {
        if (owner.purpose == CarPlayFocusPurpose.MEDIA)
            mediaFocusHeld = owner.request != null && owner.granted && !owner.blocked
        tracks.forEach { (id, track) ->
            val purpose = trackPurposes[id]
            if ((purpose ?: CarPlayFocusPurpose.MEDIA) == owner.purpose) {
                val (volume, mute) = focusAttenuation(owner,alternate = purpose == null)
                track.volume(volume, mute, owner.revision)
            }
        }
    }
    private fun abandonFocus(owner: FocusOwner) {
        val old = owner.request ?: owner.retiring ?: return
        // Fence before Binder, but keep failed retirement as exact bounded debt.
        if (owner.purpose == CarPlayFocusPurpose.MEDIA)
            phoneResumeState.getAndUpdate { it.copy(revision=0) }
        owner.request = null
        owner.retiring = old
        owner.granted = false
        val result = runCatching { manager?.abandonAudioFocusRequest(old)
            ?: AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrNull()
        // An explicitly rejected request never owned focus. Still unregister its listener,
        // but a failed cleanup cannot create focus debt that the OS said it never granted.
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED || !owner.retirementRequired) {
            owner.retiring = null
            owner.retirementRequired = false
            applyFocus(owner)
        }
        else {
            owner.volume = 0f
            owner.mute = "denied"
            applyFocus(owner)
        }
        reportFocusOwner(owner,if (owner.retiring == null) "abandon" else "pending")
    }
    private fun reportFocusOwner(owner: FocusOwner, action: String) {
        val purpose = owner.purpose
        report("media stage=audio-focus-owner purpose=${purpose.name.lowercase(java.util.Locale.ROOT)} action=$action " +
            "usage=${purpose.usage} content=${purpose.content} gain=${purpose.gain} revision=${owner.revision}")
    }
    private fun requestFocus(owner: FocusOwner, reason: String, current: () -> Boolean = { true }): Boolean {
        if (!current()) return false
        if (owner.retiring != null) return false // Never overlap an unacknowledged predecessor.
        val outputBefore=mediaOutputState.get()
        val playGeneration=mediaPlayGeneration.get()
        val revision = ++focusRevision
        owner.revision = revision
        if (owner.purpose == CarPlayFocusPurpose.MEDIA)
            phoneResumeState.getAndUpdate { it.copy(revision=revision) }
        // Listener ingress is lock-free: a loss may arrive while Binder holds this monitor.
        val restrictiveEvent=java.util.concurrent.atomic.AtomicInteger()
        val request = AudioFocusRequest.Builder(owner.purpose.gain)
            .setAudioAttributes(owner.purpose.attributes())
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0) restrictiveEvent.set(change)
                // Revoke on the callback thread BEFORE a stalled Binder/monitor can complete.
                // A retired listener cannot revoke a replacement owner's fresh edge.
                if (change == AudioManager.AUDIOFOCUS_LOSS && owner.purpose == CarPlayFocusPurpose.MEDIA)
                    cancelPhoneResumeForLoss(revision)
                var mediaLost = false
                synchronized(this) {
                    if (!closed.get() && owner.request != null && owner.revision == revision &&
                        owner.granted && !owner.blocked) {
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { owner.volume = 0.2f; owner.mute = "duck" }
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { owner.volume = 0f; owner.mute = "transient" }
                            AudioManager.AUDIOFOCUS_LOSS -> { owner.volume = 0f; owner.blocked = true; owner.mute = "permanent-loss" }
                            AudioManager.AUDIOFOCUS_GAIN -> { owner.volume = 1f; owner.mute = "unmuted" }
                        }
                        applyFocus(owner)
                        if (owner.purpose == CarPlayFocusPurpose.MEDIA && change == AudioManager.AUDIOFOCUS_LOSS) {
                            publishBlockedMediaOutput()
                            mediaFocusLost = true
                            mediaLost = true
                        }
                        report("media stage=audio-focus-change change=$change volumePercent=${(owner.volume * 100).toInt()}")
                        reportMute(owner,"focus-change")
                    }
                }
                // Outside the monitor: the observer may queue phone control work.
                if (mediaLost) mediaFocusLossObserver?.let { runCatching { it() } }
            }, Handler(Looper.getMainLooper())).build()
        owner.request = request
        focus = request
        reportFocusOwner(owner,"request")
        val response = runCatching { manager?.requestAudioFocus(request) }
        val granted = response.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        owner.retirementRequired = granted || response.isFailure ||
            response.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        if (closed.get() || !current()) {
            owner.blocked = true // cancelled late grants cannot become implicit permission on SETUP
            owner.volume = 0f
            owner.mute = "denied"
            abandonFocus(owner)
            applyFocus(owner)
            reportFocus(owner,reason,"closed")
            if (owner.purpose == CarPlayFocusPurpose.MEDIA) publishBlockedMediaOutput()
            return false
        }
        val restricted=restrictiveEvent.get()
        owner.granted = granted
        owner.blocked = !granted || restricted == AudioManager.AUDIOFOCUS_LOSS
        owner.volume = when { !granted -> 0f; restricted == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> 0.2f; restricted < 0 -> 0f; else -> 1f }
        owner.mute = when { !granted -> "denied"; restricted == AudioManager.AUDIOFOCUS_LOSS -> "permanent-loss"; restricted == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "transient"; restricted < 0 -> "duck"; else -> "unmuted" }
        applyFocus(owner)
        report(if (granted) "media stage=audio-focus-granted" else "media stage=audio-focus-denied")
        reportFocus(owner,reason,if (granted) "granted" else "denied")
        if (owner.purpose == CarPlayFocusPurpose.MEDIA) {
            // A denial, or a permanent loss during Binder, means another source holds the speakers.
            mediaFocusLost = owner.blocked
            if (owner.blocked) {
                publishBlockedMediaOutput()
                mediaFocusLossObserver?.let { runCatching { it() } }
            }
            else if (granted && restricted >= 0) publishGrantedMediaOutput(outputBefore) {
                current() && mediaPlayGeneration.get()==playGeneration
            }
        }
        return granted && restricted >= 0
    }
    private fun reportMute(owner: FocusOwner, reason: String) {
        report("media stage=audio-mute reason=$reason revision=${owner.revision} volumePercent=${(owner.volume * 100).toInt()} mute=${owner.mute}")
    }
    private fun reportFocus(owner: FocusOwner, reason: String, result: String) {
        report("media stage=audio-focus-request reason=$reason result=$result revision=${owner.revision} volumePercent=${(owner.volume * 100).toInt()} mute=${owner.mute}")
    }
    @Volatile private var recovery: (() -> Unit)? = null
    @Volatile private var diagnostic: ((String) -> Unit)? = null
    // Package-internal test boundary: park the actual owner after its config snapshot, before poll.
    @Volatile internal var beforeVideoPoll: (() -> Unit)? = null
    private val videoQueue = ArrayBlockingQueue<VideoJob>(24)
    private val latestVideoConfig = java.util.concurrent.atomic.AtomicReference<VideoConfig?>()
    // Session-local counters only; never log codec records, hashes or connection identifiers.
    private var acceptedVideoConfigs = 0L // onVideoConfig monitor
    private var duplicateVideoConfigs = 0L
    private val rendered = AtomicLong()
    private val writtenBytes = AtomicLong()
    private val audioOwners = AtomicLong()
    private val videoRetired = AtomicBoolean()
    val isVideoRetired: Boolean get() = videoRetired.get()
    private val currentVideoCodec = java.util.concurrent.atomic.AtomicReference<MediaCodec?>()
    private val codecGeneration = AtomicLong()
    private val presentation = VideoPresentation(surface)
    private val clusterVideo = clusterVideoSelection?.let { CarPlayScreenVideoOwner(it, videoCodecFactory, ::report) }
    fun attachClusterSurface(surface: Surface): CarPlayClusterSurfaceLease? = clusterVideo?.attach(surface)
    fun detachClusterSurface(lease: CarPlayClusterSurfaceLease) { clusterVideo?.detach(lease) }
    init { telemetry.presentationChanged(presentation.snapshot().generation) }
    /** Receipts only: MediaCodec effects belong exclusively to lab-video. */
    fun attachSurface(surface: Surface) {
        presentation.attach(surface)
        telemetry.presentationChanged(presentation.snapshot().generation)
    }
    fun detachSurface(surface: Surface) {
        presentation.detach(surface)
        telemetry.presentationChanged(presentation.snapshot().generation)
    }
    @Volatile private var announcedCodec = VideoCodec.H264
    private val videoThread = Thread(::runVideo, "lab-video").apply { isDaemon = true; start() }
    private val routeDiagnostics = PassiveAudioRouteDiagnostics(manager, {
        // Include closed-but-not-retired platform owners: zero must not hide a stalled release.
        val (owners, volumes) = synchronized(this) {
            val retained = tracks.values.filter { !it.isRetired }.take(8)
            retained to retained.map { it.volumeReceipt() }
        }
        val receipts = owners.mapNotNull { it.routeReceipt() }
        listOf("media stage=audio-owners scope=own owners=${owners.size} tracks=${receipts.size}") + receipts + volumes
    }, ::report)
    private class VideoConfig(val codec: VideoCodec, val bytes: ByteArray, val receipt: Long,
        val recovery: (() -> Unit)?, val diagnostic: ((String) -> Unit)?)
    private fun videoReceiptDue(count: Long) = count <= 4 || count % 32 == 0L
    private sealed class VideoJob {
        class Frame(val bytes: ByteArray, val presentation: VideoPresentation.Receipt, val config: VideoConfig?) : VideoJob()
        class Reset(val presentation: VideoPresentation.Receipt) : VideoJob()
    }
    private fun report(message: String) { runCatching { onStatus(message) } }
    override fun setVideoRecoveryHandler(type: Int, handler: () -> Unit) {
        if (type == 110) recovery = handler else if (type == 111) clusterVideo?.setRecovery(handler)
    }
    override fun setVideoDiagnosticHandler(type: Int, handler: (String) -> Unit) {
        if (type == 110) diagnostic = handler else if (type == 111) clusterVideo?.setDiagnostic(handler)
    }
    @Synchronized override fun onVideoCodec(type: Int, codec: VideoCodec) {
        if (type == 111) { requireNotNull(clusterVideo) { "Secondary video not qualified" }.codec(codec); return }
        require(type == 110 && videoSelection.decoderName(codec) != null)
        if (!closed.get()) announcedCodec = codec
    }
    @Synchronized override fun onVideoConfig(type: Int, codecData: ByteArray) {
        if (type == 111) { clusterVideo?.config(codecData); return }
        if (closed.get() || type != 110) return
        val (actual, data) = ScreenCodec.detectConfig(codecData)
        require(actual == announcedCodec) { "Video codec/config mismatch" }
        val previous = latestVideoConfig.get()
        // Compare only the current canonical record: A -> B -> A must mint a fresh receipt.
        if (previous?.codec == actual && previous.bytes.contentEquals(data)) {
            val count = ++duplicateVideoConfigs
            if (videoReceiptDue(count)) report("media stage=video-config action=duplicate receipt=${previous.receipt} count=$count codec=${actual.name}")
            return
        }
        // Config must outlive frame overflow and presentation loss. One latest immutable receipt.
        val count = ++acceptedVideoConfigs
        latestVideoConfig.set(VideoConfig(actual,data.copyOf(),count,recovery,diagnostic))
        videoQueue.clear()
        if (videoReceiptDue(count)) report("media stage=video-config action=accepted receipt=$count count=$count codec=${actual.name}")
    }
    override fun onVideoFrame(type: Int, naluBytes: ByteArray) {
        if (type == 111) { clusterVideo?.frame(naluBytes); return }
        if (closed.get() || type != 110) return
        val target = presentation.snapshot()
        if (target.closed || target.surface == null) return // bounded offscreen discard; no recovery
        if (!videoQueue.offer(VideoJob.Frame(naluBytes, target, latestVideoConfig.get()))) {
            videoQueue.clear(); videoQueue.offer(VideoJob.Reset(target))
            report("media stage=video-queue-overflow")
        }
    }
    @Synchronized override fun onScreenStreamActive(type: Int, active: Boolean) {
        if (type == 111) { clusterVideo?.streamChanged(); return }
        if (type == 110) {
            // Replacement is a new stream epoch even when its CSD bytes are identical.
            latestVideoConfig.set(null); announcedCodec = VideoCodec.H264
            videoQueue.clear(); videoQueue.offer(VideoJob.Reset(presentation.snapshot()))
        }
    }
    override fun supportsAudio(format: AudioFormat): Boolean = AndroidAudioDecoderSupport.supports(format)
    override fun supportsMicrophone(format: AudioFormat): Boolean = !closed.get() &&
        MicrophoneSupport.source(format.audioType) != null &&
        MicrophoneSupport.bits(format)?.let { it in (microphoneCapability ?: AndroidMicrophoneSupport.capability).bits(format.audioType) } == true
    @Synchronized override fun onMicrophoneStarted(id: MicrophoneStreamId, config: MicrophoneConfig) {
        if (closed.get() || captureRevoked.get() || id.session.isClosed || id.type != 100 || id.audioType != config.audioType ||
            (!captureAdmission() || !AndroidMicrophoneSupport.permissionGranted())) { config.key.fill(0); return }
        microphoneOwners.removeIf { it.isRetired }
        val accepted = microphones.start(id) { MicrophoneUplink(config, ::report, microphoneExperiment, microphoneCapability, captureLedger,
            speechRecognitionProfile, captureAdmission = MicrophoneCaptureAdmission { !closed.get() && !captureRevoked.get() && !id.session.isClosed && captureAdmission() },
            manualCapture = manualMicrophoneExperiment).apply {
            microphoneOwners.add(this); start()
        } }
        if (!accepted) { config.key.fill(0); report("media stage=microphone-owner-busy") }
    }
    @Synchronized override fun onMicrophoneStopped(id: MicrophoneStreamId) {
        microphones.stop(id)
    }
    override fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
        if (CarPlayFocusPurpose.of(format)?.let { it != CarPlayFocusPurpose.MEDIA } == true) {
            phoneInteractionBusy=true;cancelPhoneResume()
        }
        synchronized(this) { try { startAudioLocked(id,format,firstSample) } finally { phoneInteractionBusy=hasLiveInteraction() } }
    }
    private fun startAudioLocked(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
        if (closed.get() || !supportsAudio(format)) return
        require(format.channels in 1..2)
        val retiredPurposes = mutableSetOf<CarPlayFocusPurpose>()
        tracks.entries.removeIf {
            if (!it.value.isRetired) false else {
                trackPurposes.remove(it.key)?.let(retiredPurposes::add)
                true
            }
        }
        retiredPurposes.filter { purpose -> trackPurposes.values.none { it == purpose } }
            .forEach { retireFocusMembership(focusOwners.getValue(it)) }
        tracks[id]?.let { old ->
            old.close()
            if (!old.isRetired) { report("media stage=audio-retirement-pending"); return }
            tracks.remove(id, old)
        }
        if (tracks.size >= 8) { report("media stage=audio-owner-limit"); return }
        val purpose = CarPlayFocusPurpose.of(format)
        if (purpose == CarPlayFocusPurpose.MEDIA && trackPurposes.values.none { it == purpose })
            deferredMediaStartGeneration = null
        val owner = focusOwners.getValue(purpose ?: CarPlayFocusPurpose.MEDIA)
        if (purpose != null) {
            if (purpose == CarPlayFocusPurpose.MEDIA && hasLiveInteraction()) {
                // A deferred PLAY never permits SETUP to request competing MEDIA focus.
                if (owner.request == null && !owner.blocked && owner.retiring == null) {
                    if (deferredMediaStartGeneration == null) deferredMediaStartGeneration = mediaPlayGeneration.get()
                    owner.volume = 0f
                    owner.mute = "deferred"
                }
            } else if (purpose == CarPlayFocusPurpose.MEDIA && phoneResumeState.get().pending!=null) {
                takePhoneResume()?.let { consumePhoneResume(it) }
            } else if (purpose == CarPlayFocusPurpose.MEDIA && pendingMediaPlay.get() != null) {
                requestAuthorizedMedia(owner)
            } else if (owner.recoveryAuthorized) {
                // Consume before Binder, including denial or unresolved abandonment.
                owner.recoveryAuthorized = false
                abandonFocus(owner)
                requestFocus(owner,"user-play")
            } else if (owner.request == null && !owner.blocked &&
                (purpose != CarPlayFocusPurpose.MEDIA || deferredMediaStartGeneration == null ||
                    deferredMediaStartGeneration == mediaPlayGeneration.get())) requestFocus(owner,"stream-start")
        }
        if (closed.get()) return
        telemetry.audioStreamStarted()
        val stream = audioOwners.incrementAndGet() // Local owner sequence, never a phone connection ID.
        val qualification = "stream=$stream type=${id.type} audioType=${format.audioType} codec=${format.codec}"
        report("media stage=audio-setup $qualification rate=${format.sampleRate} clock=${format.rtpClockRate} channels=${format.channels} spf=${format.samplesPerFrame}")
        reportMute(owner,"stream-start")
        trackPurposes[id] = purpose
        val (volume, mute) = focusAttenuation(owner,alternate = purpose == null)
        tracks[id] = AudioOutputTrack(format, firstSample, writtenBytes, telemetry, ::report, qualification, volume, mute, owner.revision,
            stream, audioDiagnostic ?: { line, current -> if (current()) { report(line); true } else false })
    }
    override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
        tracks[id]?.submit(rtp, sample)
    }
    /**
     * Explicit source/MediaSession PLAY is a bounded recovery opportunity for each purpose,
     * never a cross-purpose grant. Inactive blocked owners defer one attempt to their next
     * admitted primary stream. Compatibility callers get only actual MEDIA output permission;
     * the receiver uses prepareUserPlay to distinguish transport-only permission from a grant.
     */
    fun requestFocusForUserPlay(): Boolean = prepareUserPlay().outputPermitted

    /** current must be a nonblocking exact-session/command fence; retained only for one pending PLAY. */
    @Synchronized fun prepareUserPlay(current: () -> Boolean = { true }): CarPlayPlayDisposition {
        val media = focusOwners.getValue(CarPlayFocusPurpose.MEDIA)
        if (closed.get() || !current()) { reportFocus(media,"user-play", "closed"); return CarPlayPlayDisposition.CLOSED }
        val disposition = if (hasLiveInteraction() && media.request != null && !media.blocked) {
            reportFocus(media,"user-play", "retained")
            if (media.volume > 0f) CarPlayPlayDisposition.RETAINED else CarPlayPlayDisposition.INTERRUPTED
        } else if (hasLiveInteraction()) {
            // Native GM sends the transport key independently of its audio-start focus boundary.
            // Membership, not volume or a queued callback, determines a live interaction.
            pendingMediaPlay.set(MediaPlayAuthorization(mediaPlayGeneration.get(),current))
            CarPlayPlayDisposition.DEFERRED
        } else {
            pendingMediaPlay.set(null)
            abandonFocus(media)
            if (requestFocus(media,"user-play",current)) CarPlayPlayDisposition.GRANTED else CarPlayPlayDisposition.DENIED
        }
        for (owner in focusOwners.values) {
            if (closed.get() || !current()) return CarPlayPlayDisposition.CLOSED
            if (owner === media || (!owner.blocked && owner.retiring == null)) continue
            if (trackPurposes.values.any { it == owner.purpose }) {
                owner.recoveryAuthorized = false
                abandonFocus(owner)
                requestFocus(owner,"user-play",current)
            } else {
                owner.recoveryAuthorized = true // Coalesced, not an accumulating retry budget.
            }
        }
        return if (closed.get() || !current()) CarPlayPlayDisposition.CLOSED else disposition
    }
    private fun hasLiveInteraction() = trackPurposes.values.any { it != null && it != CarPlayFocusPurpose.MEDIA } ||
        focusOwners.values.any { it.purpose != CarPlayFocusPurpose.MEDIA && it.retiring != null }

    @Volatile internal var beforeInitialMediaResume: (() -> Unit)? = null
    private fun resumeAuthorizedMedia() {
        val media = focusOwners.getValue(CarPlayFocusPurpose.MEDIA)
        if (closed.get() || hasLiveInteraction() ||
            trackPurposes.values.none { it == CarPlayFocusPurpose.MEDIA }) return
        if (pendingMediaPlay.get() != null) {
            // Only explicit PLAY funds recovery of a blocked owner. Never a focus callback.
            requestAuthorizedMedia(media)
        } else if (phoneResumeState.get().pending != null) {
            if (!communicationBusy()) takePhoneResume()?.let { consumePhoneResume(it) }
        } else if (media.request == null && !media.blocked && media.retiring == null &&
            media.mute == "deferred" && deferredMediaStartGeneration == mediaPlayGeneration.get()) {
            // First admission, not recovery: SETUP arrived during an interaction, without a request.
            beforeInitialMediaResume?.invoke()
            val generation = deferredMediaStartGeneration ?: return
            requestFocus(media,"stream-start") { generation == mediaPlayGeneration.get() }
        }
    }

    @Synchronized override fun onAudioReplacing(id: AudioStreamId) {
        // Keep the existing MEDIA owner until onAudioStarted atomically retires/replaces
        // its track. SETUP alone neither cancels PLAY nor mints a new initial admission.
        // The old transport is closed; its output queue and membership remain bounded.
        // Nonmedia keeps its existing stop/start policy; TEARDOWN always uses onAudioStopped.
        if (trackPurposes[id] != CarPlayFocusPurpose.MEDIA) onAudioStopped(id)
    }

    override fun onAudioStopped(id: AudioStreamId) {
        // Stream retirement invalidates metadata permission before waiting for a stalled focus call.
        if (id.type != 101 && id.audioType !in setOf("telephony","alert","speechrecognition"))
            cancelPhoneResume(clearObservation=false)
        synchronized(this) { try { stopAudioLocked(id) } finally { phoneInteractionBusy=hasLiveInteraction() } }
    }
    private fun stopAudioLocked(id: AudioStreamId) {
        tracks[id]?.let { old -> old.close(); if (old.isRetired) tracks.remove(id, old) }
        val purpose = trackPurposes.remove(id) ?: return
        if (trackPurposes.values.none { it == purpose }) {
            retireFocusMembership(focusOwners.getValue(purpose))
        }
        if (purpose != CarPlayFocusPurpose.MEDIA) resumeAuthorizedMedia()
    }
    private fun retireFocusMembership(owner: FocusOwner) {
        // Explicit stop and independently retired output pruning share the same contract.
        if (owner.purpose == CarPlayFocusPurpose.MEDIA) {
            cancelPendingMediaPlay(clearObservation=false)
            deferredMediaStartGeneration = null
        }
        abandonFocus(owner)
    }
    private fun runVideo() {
        var codec: MediaCodec? = null
        var config: VideoConfig? = null
        var activeCodec = VideoCodec.H264
        var anchored = false
        var lastRecoveryNs = 0L
        var reconfigurations = 0L
        var recoveries = 0L
        var observed = presentation.snapshot()
        fun visible() = !closed.get() && presentation.isCurrent(observed) &&
            observed.surface?.isValid == true && latestVideoConfig.get() === config
        fun release() {
            codecGeneration.incrementAndGet()
            currentVideoCodec.set(null)
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
            anchored = false
        }
        fun recover(reason: String, force: Boolean = false) {
            anchored = false
            val handler = config?.recovery ?: return // no config/handler must not consume the throttle
            if (!visible()) return
            // Recovery-path entry, not proof the throttled forceKeyFrame was sent.
            val count = ++recoveries
            if (videoReceiptDue(count)) report("media stage=video-recovery reason=$reason receipt=${config?.receipt ?: 0} count=$count")
            val now = System.nanoTime()
            if (force || now - lastRecoveryNs > 1_000_000_000L) { lastRecoveryNs = now; handler?.invoke() }
        }
        fun configure(job: VideoConfig, reason: String) {
            release()
            activeCodec = job.codec
            val fmt = CarPlayVideoQualification.mediaFormat(job.codec,job.bytes,videoSelection)
            val target = observed
            if (!visible()) return
            val count = ++reconfigurations
            if (videoReceiptDue(count)) report("media stage=video-reconfigure reason=$reason receipt=${job.receipt} count=$count")
            val candidate = videoCodecFactory(checkNotNull(videoSelection.decoderName(job.codec)))
            val generation = codecGeneration.get()
            val streamDiagnostic = job.diagnostic
            val firstRendered = AtomicBoolean()
            try {
                val caps = candidate.codecInfo.getCapabilitiesForType(CarPlayVideoQualification.mime(job.codec))
                require(CarPlayVideoQualification.supports(caps,fmt,videoSelection.fps)) { "Incoming format unsupported by exact decoder" }
                if (!visible()) { candidate.release(); return }
                candidate.configure(fmt, target.surface, null, 0)
                candidate.setOnFrameRenderedListener({ _, _, nanoTime ->
                    if (!closed.get() && presentation.isCurrent(target) && latestVideoConfig.get() === job &&
                        codecGeneration.get() == generation && currentVideoCodec.get() === candidate) {
                        telemetry.frameRendered(nanoTime, target.generation)
                        if (firstRendered.compareAndSet(false, true)) {
                            // The callback was captured by this exact codec/stream config, not the latest handler.
                            streamDiagnostic?.invoke("first frame rendered")
                            report("media stage=presentation-rendered generation=${target.generation} codecGeneration=$generation")
                        }
                        val count = rendered.incrementAndGet()
                        if (count == 1L) report("media stage=first-frame-rendered count=1")
                        else if (count % 300 == 0L) report("media stage=frames-rendered count=$count")
                    }
                }, Handler(Looper.getMainLooper()))
                if (!visible()) { candidate.release(); return }
                candidate.start(); codec = candidate; currentVideoCodec.set(candidate)
                if (!visible()) { release(); return }
                telemetry.decoderConfigured(candidate.name)
                report("media stage=${if(job.codec==VideoCodec.H264) "h264" else "h265"}-configured")
            } catch (failure: Exception) { runCatching { candidate.release() }; throw failure }
        }
        fun drain(current: MediaCodec) {
            val info = MediaCodec.BufferInfo()
            // Busy decoders must not monopolize this owner and starve replacement/retirement.
            repeat(32) {
                if (!visible()) return
                val index = current.dequeueOutputBuffer(info, 0)
                if (index >= 0) current.releaseOutputBuffer(index, visible() && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Allowlist dimensions only: outputFormat.toString() can contain codec data.
                    val output = current.outputFormat
                    val width = output.getInteger(MediaFormat.KEY_WIDTH)
                    val height = output.getInteger(MediaFormat.KEY_HEIGHT)
                    fun dimension(key: String, fallback: Int) = if (output.containsKey(key)) output.getInteger(key) else fallback
                    telemetry.outputFormat(width, height,
                        dimension("crop-right", width - 1) - dimension("crop-left", 0) + 1,
                        dimension("crop-bottom", height - 1) - dimension("crop-top", 0) + 1)
                    CarPlayDisplayPolicy.outputDiagnostic(display.display, width, height,
                        dimension("crop-left", 0), dimension("crop-top", 0),
                        dimension("crop-right", width - 1), dimension("crop-bottom", height - 1))
                        // Preserve the display/crop numeric allowlist, but label the incoming codec,
                        // not the policy's legacy AVC-only diagnostic default.
                        ?.let { report(it.replace("codec=H264 ","codec=${activeCodec.name} ")) }
                } else return
            }
        }
        try {
            while (!closed.get()) {
                try {
                    val desired = presentation.snapshot()
                    if (desired.surface != null && !desired.surface.isValid) {
                        if (presentation.invalidate(desired)) {
                            telemetry.presentationChanged(presentation.snapshot().generation)
                            report("media stage=surface-lost")
                        }
                        continue
                    }
                    val latest = latestVideoConfig.get()
                    val configChanged = latest !== config
                    config = latest
                    if (desired !== observed) {
                        observed = desired
                        release()
                        if (desired.surface != null) {
                            report("media stage=presentation-attached generation=${desired.generation}")
                            config?.let { configure(it,"presentation") }; recover("presentation",force = true)
                        } else report("media stage=presentation-detached generation=${desired.generation}")
                    } else if (configChanged && desired.surface != null) {
                        if (config == null) release()
                        else { config?.let { configure(it,"config-change") }; recover("config-change") }
                    }
                    if (observed.surface == null) {
                        videoQueue.clear()
                        TimeUnit.MILLISECONDS.sleep(10)
                        continue
                    }
                    beforeVideoPoll?.invoke()
                    when (val job = videoQueue.poll(10, TimeUnit.MILLISECONDS)) {
                        is VideoJob.Reset -> if (job.presentation === observed) { release(); recover("queue-reset") }
                        is VideoJob.Frame -> {
                            // A config can be published while poll blocks. Reconcile on the owner
                            // before admitting this same waking frame; never relabel stale work.
                            if (job.presentation === observed && job.config === latestVideoConfig.get() &&
                                job.config !== config) {
                                config = job.config
                                config?.let { configure(it,"config-change") }; recover("config-change")
                            }
                            if (job.presentation !== observed || job.config !== config || !visible()) continue
                            val bytes = MediaCodecSupport.toAnnexB(job.bytes)
                            val idr = MediaCodecSupport.isRandomAccess(bytes, activeCodec)
                            if (!anchored && !idr) { recover("unanchored"); continue }
                            if (codec == null) config?.let { configure(it,"missing-codec") }
                            val current = codec ?: continue
                            drain(current)
                            var index = current.dequeueInputBuffer(0)
                            val deadline = System.nanoTime() + 100_000_000L
                            while (index < 0 && visible() && System.nanoTime() < deadline) {
                                drain(current); index = current.dequeueInputBuffer(5000)
                            }
                            if (!visible()) continue
                            if (index < 0) { release(); recover("input-timeout"); continue }
                            val input = checkNotNull(current.getInputBuffer(index)); input.clear()
                            if (bytes.isEmpty() || bytes.size > input.remaining()) { release(); recover("input-size"); continue }
                            input.put(bytes); current.queueInputBuffer(index, 0, bytes.size, System.nanoTime() / 1000, 0)
                            anchored = true
                        }
                        null -> Unit
                    }
                    codec?.let { drain(it) }
                } catch (_: Exception) { release(); report("media stage=video-decoder-failed"); recover("decoder-failed") }
            }
        } catch (_: InterruptedException) { /* shutdown */ }
        finally { release(); videoRetired.set(true); report("media stage=video-retired") }
    }
    /** Capture-only retirement: playback/video remain live. Worker-only, retryable on timeout. */
    fun retireMicrophoneCapture(timeoutMs: Long = 10_000) {
        captureRevoked.set(true)
        // Fence in-flight installation before snapshot; no platform calls while this monitor is held.
        val owners = synchronized(this) { microphoneOwners.toList() }
        owners.forEach { it.close() }
        val deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (owners.any { !it.isRetired }) {
            check(System.nanoTime() < deadline) { "CarPlay recorder retirement not acknowledged" }
            Thread.sleep(10)
        }
        microphoneOwners.removeAll(owners.toSet())
    }

    /** Nonblocking cancellation while user PLAY may be inside the platform focus call. */
    fun revokePendingWork() {
        cancelPendingMediaPlay()
        clusterVideo?.revoke()
        presentation.close()
        if (closed.compareAndSet(false, true)) telemetry.retire()
        videoThread.interrupt()
    }
    override fun close() {
        runCatching { manager?.removeOnModeChangedListener(communicationListener) }
        clusterVideo?.close()
        cancelPendingMediaPlay()
        routeDiagnostics.close()
        presentation.close()
        if (closed.compareAndSet(false, true)) telemetry.retire()
        currentVideoCodec.set(null)
        videoThread.interrupt(); videoQueue.clear()
        if (Thread.currentThread() !== videoThread) {
            try { videoThread.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        if (!videoRetired.get()) report("media stage=video-retirement-pending")
        synchronized(this) {
            tracks.values.forEach { it.close() }
            tracks.entries.removeIf { it.value.isRetired }
            microphones.close()
            microphoneOwners.removeIf { it.isRetired }
            trackPurposes.clear()
            focusOwners.values.forEach(::abandonFocus)
        }
        recovery = null; diagnostic = null
    }

    /** Exact retirement, not the bounded best-effort close join. Timed-out owners remain retryable. */
    fun awaitRetired(timeoutMs: Long): Boolean {
        require(timeoutMs >= 0)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val retired = synchronized(this) {
                tracks.entries.removeIf { it.value.isRetired }
                microphoneOwners.removeIf { it.isRetired }
                closed.get() && (clusterVideo?.isRetired != false) && routeDiagnostics.isRetired && videoRetired.get() && !videoThread.isAlive &&
                    tracks.isEmpty() && microphoneOwners.isEmpty() &&
                    focusOwners.values.all { it.request == null && it.retiring == null }
            }
            if (retired) return true
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) return false
            TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(10)))
        }
    }
}

/** Codec create/configure/feed/drain/stop/release and AudioTrack writes share one bounded owner. */
private class AudioOutputTrack(
    private val format: AudioFormat,
    private val firstSample: Int,
    private val writtenBytes: AtomicLong,
    private val telemetry: com.openautolink.carplaylab.media.ReceiverTelemetry,
    private val report: (String) -> Unit,
    private val qualification: String,
    initialVolume: Float,
    initialMuteReason: String,
    initialFocusRevision: Long,
    stream: Long,
    enqueuePcm: (String, () -> Boolean) -> Boolean,
) : Closeable {
    private val pcmDiagnostics = OutputPcmDiagnostics(format,stream,enqueuePcm)
    private val packets = AtomicLong()
    private val queueDrops = AtomicLong()
    private var decoderDrops = 0L
    private var streamWritten = 0L
    private var zeroWrites = 0L
    private var partialWrites = 0L
    private var writeErrors = 0L
    private var droppedBytes = 0L
    private var statsAtNs = System.nanoTime()
    private fun stats(ended: Boolean = false) {
        val now = System.nanoTime()
        if (!ended && now - statsAtNs < 5_000_000_000L) return
        statsAtNs = now
        val underruns = runCatching { track?.underrunCount }.getOrNull()
        val route = runCatching { track?.routedDevice?.type }.getOrNull()
        runCatching { report("media stage=audio-stats $qualification packets=${packets.get()} queue=${queue.size} " +
            "queueDrops=${queueDrops.get()} decoderDrops=$decoderDrops written=$streamWritten zero=$zeroWrites " +
            "partial=$partialWrites errors=$writeErrors droppedBytes=$droppedBytes underruns=$underruns route=$route ended=$ended") }
    }
    private data class Packet(val bytes: ByteArray, val sample: Int)
    private val closed = AtomicBoolean()
    private val retired = AtomicBoolean()
    private val queue = ArrayBlockingQueue<Packet>(64)
    @Volatile private var track: AudioTrack? = null
    @Volatile private var requestedVolume = initialVolume
    private data class VolumeObservation(val requestedPercent: Int, val mute: String, val revision: Long)
    @Volatile private var volumeObservation = VolumeObservation((initialVolume * 100).toInt(), initialMuteReason, initialFocusRevision)
    @Volatile private var appliedPercent: Int? = null
    // Only the output worker accesses this cache. A new platform track must receive its own gain.
    private var volumeAppliedTrack: AudioTrack? = null
    private var volumeAppliedValue: Float? = null
    val isClosed: Boolean get() = closed.get()
    val isRetired: Boolean get() = retired.get() && !thread.isAlive
    private val thread = Thread(::run, "lab-audio-output").apply { isDaemon = true; start() }
    fun submit(rtp: ByteArray, sample: Int) {
        if (closed.get()) return
        val bytes = AudioOutputSupport.payload(format,rtp) ?: return
        packets.incrementAndGet()
        if (queue.offer(Packet(bytes,sample))) telemetry.audioPacketAccepted()
        else { queueDrops.incrementAndGet(); report("media stage=audio-queue-overflow") }
    }
    fun volume(value: Float, mute: String, revision: Long) {
        requestedVolume = value
        volumeObservation = VolumeObservation((value * 100).toInt(), mute, revision)
    }
    /** Cached requested attenuation + last successful local setVolume, not a HAL gain query. */
    fun volumeReceipt(): String {
        val requested = volumeObservation
        return "media stage=audio-volume $qualification scope=own requestedPercent=${requested.requestedPercent} effectivePercent=$appliedPercent mute=${requested.mute} revision=${requested.revision}"
    }
    private fun applyVolume(built: AudioTrack) {
        val value = requestedVolume
        if (volumeAppliedTrack === built && volumeAppliedValue == value) return
        if (built.setVolume(value) == AudioTrack.SUCCESS) {
            // Cache the value actually sent, not a newer focus request arriving during the call.
            volumeAppliedTrack = built
            volumeAppliedValue = value
            appliedPercent = (value * 100).toInt()
        }
    }
    fun routeReceipt(): String? {
        val current = track ?: return null
        val attrs = runCatching { current.audioAttributes }.getOrNull()
        val device = runCatching { current.routedDevice?.type }.getOrNull()
        return "media stage=audio-route $qualification scope=own usage=${PassiveAudioRouteDiagnostics.bounded(attrs?.usage)} content=${PassiveAudioRouteDiagnostics.bounded(attrs?.contentType)} device=${PassiveAudioRouteDiagnostics.bounded(device)}"
    }
    private fun run() {
        var current: AudioTrack? = null
        var codec: MediaCodec? = null
        fun releaseTrack() {
            track = null
            volumeAppliedTrack = null; volumeAppliedValue = null; appliedPercent = null
            runCatching { current?.stop() }; runCatching { current?.release() }; current = null
        }
        fun createTrack(rate: Int, channels: Int, encoding: Int) {
            require(rate in 8000..48000 && channels in 1..2 && encoding == PlatformAudioFormat.ENCODING_PCM_16BIT)
            releaseTrack()
            val mask = if (channels == 1) PlatformAudioFormat.CHANNEL_OUT_MONO else PlatformAudioFormat.CHANNEL_OUT_STEREO
            val minimum = AudioTrack.getMinBufferSize(rate,mask,encoding)
            require(minimum > 0)
            // GM's alternate channel is NAV for every type101 purpose. Main defaults stay MEDIA.
            // Phone/Siri and alert match OAL's Android Auto usage/content contract; no focus changes.
            val (usage, content) = when {
                format.payloadType == 101 -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE to AudioAttributes.CONTENT_TYPE_SPEECH
                format.audioType == "telephony" -> AudioAttributes.USAGE_VOICE_COMMUNICATION to AudioAttributes.CONTENT_TYPE_SPEECH
                format.audioType == "speechrecognition" -> AudioAttributes.USAGE_ASSISTANT to AudioAttributes.CONTENT_TYPE_SPEECH
                format.audioType == "alert" -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE to AudioAttributes.CONTENT_TYPE_SONIFICATION
                else -> AudioAttributes.USAGE_MEDIA to AudioAttributes.CONTENT_TYPE_MUSIC
            }
            val built = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                .setUsage(usage).setContentType(content).build())
                .setAudioFormat(PlatformAudioFormat.Builder().setSampleRate(rate)
                    .setChannelMask(mask).setEncoding(encoding).build())
                .setBufferSizeInBytes(maxOf(minimum * 2,rate * channels * 2 / 10))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            current = built; track = built
            require(built.state == AudioTrack.STATE_INITIALIZED)
            pcmDiagnostics.configure(rate,channels)
            report("media stage=audio-track $qualification rate=$rate channels=$channels capacity=${built.bufferSizeInFrames}")
            if (!closed.get()) { applyVolume(built); report(volumeReceipt()); built.play() }
        }
        fun writePcm(pcm: ByteArray) {
            val built = checkNotNull(current)
            pcmDiagnostics.decoded(pcm)
            var offset = 0
            val deadline = System.nanoTime() + 250_000_000L
            try { while (offset < pcm.size && !closed.get()) {
                applyVolume(built)
                // Nonblocking writes allow the owner to observe retirement without cross-thread codec calls.
                val count = built.write(pcm,offset,pcm.size-offset,AudioTrack.WRITE_NON_BLOCKING)
                if (count < 0) writeErrors++
                check(count >= 0)
                if (count == 0) {
                    zeroWrites++
                    if (System.nanoTime() >= deadline) { droppedBytes += pcm.size - offset; report("media stage=audio-write-backpressure"); return }
                    Thread.sleep(2); continue
                }
                if (count < pcm.size - offset) partialWrites++
                pcmDiagnostics.accepted(pcm,offset,count)
                streamWritten += count
                telemetry.audioWritten(count)
                offset += count
                val total = writtenBytes.getAndAdd(count.toLong())
                if (total == 0L || total / 1_048_576 != (total + count) / 1_048_576)
                    report("media stage=audiotrack-written bytes=${total + count}; human audibility unverified")
            } } finally { pcmDiagnostics.acceptedTail(pcm,offset) }
        }
        fun drain(decoder: MediaCodec) {
            val info = MediaCodec.BufferInfo()
            // Bound each drain so shutdown and the next input always receive service.
            repeat(32) {
                if (closed.get()) return
                val index = decoder.dequeueOutputBuffer(info,0)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val output = decoder.outputFormat
                        createTrack(output.getInteger(MediaFormat.KEY_SAMPLE_RATE),output.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                            if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            else PlatformAudioFormat.ENCODING_PCM_16BIT)
                    }
                    index >= 0 -> try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (current == null) createTrack(format.sampleRate,format.channels,PlatformAudioFormat.ENCODING_PCM_16BIT)
                            val output = checkNotNull(decoder.getOutputBuffer(index))
                            require(info.offset >= 0 && info.size <= output.capacity()-info.offset)
                            output.position(info.offset); output.limit(info.offset+info.size)
                            val pcm = ByteArray(info.size); output.get(pcm); writePcm(pcm)
                        }
                    } finally { decoder.releaseOutputBuffer(index,false) }
                    else -> return
                }
            }
        }
        try {
            val config = AudioOutputSupport.configuration(format)
            if (config == null) createTrack(format.sampleRate,format.channels,PlatformAudioFormat.ENCODING_PCM_16BIT)
            else {
                if (closed.get()) return
                val decoder = MediaCodec.createByCodecName(checkNotNull(AndroidAudioDecoderSupport.decoderName(format)))
                // Assign immediately: configure/start failures still release the exact candidate in finally.
                codec = decoder
                decoder.configure(AndroidAudioDecoderSupport.mediaFormat(format,config),null,null,0)
                if (closed.get()) return
                decoder.start()
                report("media stage=audio-decoder-configured codec=${format.codec}")
            }
            while (!closed.get()) {
                val packet = queue.poll(10,TimeUnit.MILLISECONDS)
                val decoder = codec
                stats()
                pcmDiagnostics.tick()
                if (packet != null) {
                    if (decoder == null) writePcm(packet.bytes)
                    else {
                        drain(decoder)
                        var index = decoder.dequeueInputBuffer(0)
                        val deadline = System.nanoTime() + 50_000_000L
                        while (index < 0 && !closed.get() && System.nanoTime() < deadline) {
                            drain(decoder); index = decoder.dequeueInputBuffer(5000)
                        }
                        if (closed.get()) break
                        if (index < 0) { decoderDrops++; report("media stage=audio-decoder-backpressure"); continue }
                        val input = checkNotNull(decoder.getInputBuffer(index)); input.clear()
                        require(packet.bytes.size <= input.remaining())
                        input.put(packet.bytes)
                        val delta = (packet.sample.toLong()-firstSample.toLong()) and 0xffff_ffffL
                        decoder.queueInputBuffer(index,0,packet.bytes.size,delta*1_000_000L/format.rtpClockRate,0)
                    }
                }
                decoder?.let { drain(it) }
            }
        } catch (_: InterruptedException) { /* owner retirement */
        } catch (_: Exception) { if (!closed.get()) report("media stage=audio-output-failed codec=${format.codec}")
        } finally {
            pcmDiagnostics.finish()
            stats(ended = true)
            closed.set(true); queue.clear()
            runCatching { codec?.stop() }; runCatching { codec?.release() }
            releaseTrack(); retired.set(true)
        }
    }
    override fun close() {
        pcmDiagnostics.revoke()
        closed.set(true); queue.clear(); thread.interrupt()
        if (Thread.currentThread() !== thread) {
            try { thread.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        // Platform create/configure can stall despite interrupt: keep this owner counted until finally.
        if (!retired.get()) report("media stage=audio-retirement-pending")
    }
}
