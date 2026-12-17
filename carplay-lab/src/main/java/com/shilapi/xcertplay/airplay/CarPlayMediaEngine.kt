// SPDX-License-Identifier: GPL-3.0-only
// Narrow adaptation of DiPlay e2fd8eadf5a6b705666f292055e72aa93387533d.
package com.shilapi.xcertplay.airplay

import com.openautolink.carplaylab.media.MediaPolicy
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import java.io.Closeable
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

data class AudioStreamId(val type: Int, val audioType: String)
data class MicrophoneStreamId(val session: AirPlaySession, val type: Int, val audioType: String, val generation: Long)
interface MediaSink {
    fun onVideoCodec(type: Int, codec: VideoCodec) {}
    fun onVideoConfig(type: Int, codecData: ByteArray) {}
    fun onVideoFrame(type: Int, naluBytes: ByteArray) {}
    fun setVideoRecoveryHandler(type: Int, handler: () -> Unit) {}
    fun setVideoDiagnosticHandler(type: Int, handler: (String) -> Unit) {}
    fun onScreenStreamActive(type: Int, active: Boolean) {}
    fun supportsAudio(format: AudioFormat): Boolean = format.codec == AudioCodecKind.LPCM
    fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {}
    fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {}
    fun onAudioStopped(id: AudioStreamId) {}
    /** An admitted SETUP replaces transport, not the intent of the existing output owner. */
    fun onAudioReplacing(id: AudioStreamId) { onAudioStopped(id) }
    fun supportsMicrophone(format: AudioFormat): Boolean = false
    fun onMicrophoneStarted(id: MicrophoneStreamId, config: MicrophoneConfig) {}
    fun onMicrophoneStopped(id: MicrophoneStreamId) {}
}

/** H264 display + negotiated platform audio + optional permission-gated PCM/Opus uplink. */
class CarPlayMediaEngine(
    private val sink: MediaSink,
    private val microphoneEnabled: Boolean = false,
    private val onDiagnostic: (AirPlaySession, String) -> Unit = { _, _ -> },
) : AirPlayMediaHandler {
    internal fun reportDiagnostic(session: AirPlaySession, message: String) {
        if (owns(session) && !session.isClosed) runCatching { onDiagnostic(session, message) }
    }
    private data class Key(val session: AirPlaySession, val type: Int, val audioType: String = "")
    private data class AudioMeta(val format: AudioFormat, val connectionId: Any?,
        val latencyMs: Int, val microphoneId: MicrophoneStreamId,
        @Volatile var firstSample: Int? = null, @Volatile var originNs: Long? = null)
    private data class BufferedStream(val stream: BufferedAudioStream, val connectionId: Any?)
    private val microphoneGeneration = java.util.concurrent.atomic.AtomicLong()
    private val owner = java.util.concurrent.atomic.AtomicReference<AirPlaySession?>()
    fun owns(session: AirPlaySession): Boolean = owner.get() === session
    private fun claim(session: AirPlaySession): Boolean = owns(session) || owner.compareAndSet(null, session)
    private val streams = ConcurrentHashMap<Key, Closeable>()
    private val bufferedStreams = ConcurrentHashMap<AirPlaySession, BufferedStream>()
    internal fun hasRenderedPrimary(session: AirPlaySession): Boolean {
        val id = Key(session, 110)
        val screen = streams[id] as? ScreenStream ?: return false
        return screen.hasRendered() && owns(session) && !session.isClosed && streams[id] === screen
    }
    // Never acquire the engine monitor from this gate. Event writes take eventWriteLock -> this
    // gate; screen mutations take engine -> this gate, with close/callbacks outside the gate.
    private val screenRecoveryLock = Any()
    private val audio = ConcurrentHashMap<Key, AudioMeta>()
    private val pending = ConcurrentHashMap<AirPlaySession, AirPlayIapTunnelStream>()
    @Volatile private var tunnelHandler: ((AirPlaySession, BlockingDuplexByteStream) -> Boolean)? = null
    fun setRuntimeTunnelHandler(handler: (AirPlaySession, BlockingDuplexByteStream) -> Boolean) { tunnelHandler = handler }
    override fun setIapTunnelHandler(handler: ((BlockingDuplexByteStream) -> Boolean)?) {
        tunnelHandler = handler?.let { callback -> { _, stream -> callback(stream) } }
    }

    @Synchronized override fun onScreen(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Int? {
        if (!session.acceptsScreenStream(type)) return null
        val key = outputKey(session, stream) ?: return null
        if (!claim(session)) return null
        val id = Key(session, type)
        val screen = ScreenStream(key, onDiagnostic = { reportDiagnostic(session, it) },
            expectedPeer = session.remoteAddress, socketBinding = session.socketBinding, streamType = type)
        // ScreenStream identity is the stream-instance epoch, not just session/type.
        fun current() = streams[id] === screen && owns(session) && !session.isClosed
        sink.setVideoDiagnosticHandler(type) {
            synchronized(this) {
                if (current() && type == 110 && it == "first frame rendered" && screen.markRendered()) session.videoFrameRendered()
            }
        }
        sink.setVideoRecoveryHandler(type) {
            session.sendCommandIfCurrent(if (type == 111)
                mapOf("type" to "forceKeyFrame", "params" to mapOf("uuid" to AirPlayInfoPlist.ALT_UUID))
                else mapOf("type" to "forceKeyFrame"), screenRecoveryLock, ::current)
        }
        val port = screen.listen(object : ScreenStream.Listener {
            override fun onCodec(codec: VideoCodec) {
                synchronized(this@CarPlayMediaEngine) {
                    if (!current()) return
                    require(session.acceptsVideoCodec(codec)) { "Video codec not negotiated for this session" }
                    sink.onVideoCodec(type, codec)
                }
            }
            override fun onConfig(codecData: ByteArray) {
                synchronized(this@CarPlayMediaEngine) { if (current()) sink.onVideoConfig(type, codecData) }
            }
            override fun onFrame(naluBytes: ByteArray) {
                synchronized(this@CarPlayMediaEngine) { if (current()) sink.onVideoFrame(type, naluBytes) }
            }
            override fun onClosed(cause: Throwable?) {
                synchronized(this@CarPlayMediaEngine) {
                    if (synchronized(screenRecoveryLock) { streams.remove(id, screen) }) {
                        session.logDebug("BENCH_DIAG screenClosedType=${cause?.javaClass?.simpleName ?: "EOF"}")
                        sink.onScreenStreamActive(type, false)
                        if (type == 110) session.close()
                    }
                }
            }
        })
        synchronized(screenRecoveryLock) { streams.put(id, screen) }?.close()
        sink.onScreenStreamActive(type, true)
        return port
    }

    @Synchronized override fun onAudio(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Map<String, Any?>? {
        val number = stream["audioFormat"] as? Number ?: return null
        val bits = number.toLong()
        if (number.toDouble() != bits.toDouble()) return null
        if (!MediaPolicy.supportsAudio(bits, type) || session.isClosed) return null
        if (stream.containsKey("audioType") && stream["audioType"] !is String) return null
        val audioType = (stream["audioType"] as? String)?.lowercase(java.util.Locale.ROOT) ?: "default"
        if (audioType !in setOf("compatibility", "default", "alert", "media", "telephony", "speechrecognition")) return null
        val negotiated = com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(bits, type, audioType) ?: return null
        val format = com.shilapi.xcertplay.media.AudioOutputSupport.withSamplesPerFrame(negotiated, stream["spf"]) ?: return null
        if (!sink.supportsAudio(format)) return null
        val key = outputKey(session, stream) ?: return null
        // Calls/Siri retain their port-driven input contract. Default app audio may be output-only.
        // DiPlay 6d3b8a8ce927cb4b115b8c3881f17619433e93b1: explicit input overrides the port.
        val inputAllowed = when (audioType) {
            "default", "compatibility" -> when (val input = stream["input"]) {
                is Boolean -> input
                is Number -> input.toInt() != 0
                else -> true // Absent/malformed flag retains the existing validated-port fallback.
            }
            else -> true
        }
        // A requested main input must not be silently acknowledged as an output-only stream.
        val inputRequested = inputAllowed && type == 100 && stream.containsKey("dataPort") &&
            com.shilapi.xcertplay.media.MicrophoneSupport.source(audioType) != null
        val microphone = if (inputRequested) microphoneConfig(session,type,stream,format) else null
        if (inputRequested && microphone == null) return null
        if (!claim(session)) { microphone?.key?.fill(0); return null }
        val id = Key(session, type, audioType)
        val streamId = AudioStreamId(type, audioType)
        val replacing = streams.remove(id)
        replacing?.close()
        audio.remove(id)?.let { sink.onMicrophoneStopped(it.microphoneId) }
        // An empty SETUP slot is not a retirement. In particular it must not revoke a
        // current post-STOP phone-resume permit intended for the next primary stream.
        if (replacing != null) sink.onAudioReplacing(streamId)
        val microphoneId = MicrophoneStreamId(session,type,audioType,microphoneGeneration.incrementAndGet())
        if (streams.keys.count { it.session === session && it.type in setOf(100, 101, 102) } >= 8) return null
        val meta = AudioMeta(format, stream["streamConnectionID"],
            ((stream["audioLatencyMs"] as? Number)?.toInt() ?: 0).coerceIn(0, 2000), microphoneId)
        val receiver = AudioStream(key, type, onDiagnostic = { reportDiagnostic(session, it) },
            expectedPeer = session.remoteAddress, socketBinding = session.socketBinding, format = format)
        val sharedControl = if (session.socketBinding?.receiverPorts != null) session::sharedAudioControlPort else null
        val (dataPort, controlPort) = try { receiver.listen(object : AudioStream.Listener {
            override fun onStarted(firstSample: Int) {
                synchronized(this@CarPlayMediaEngine) {
                    if (streams[id] !== receiver || session.isClosed) return
                    meta.firstSample = firstSample; meta.originNs = System.nanoTime()
                    sink.onAudioStarted(streamId, format, firstSample)
                    microphone?.let { sink.onMicrophoneStarted(microphoneId,it) }
                }
            }
            override fun onRtp(rtp: ByteArray, sample: Int) {
                synchronized(this@CarPlayMediaEngine) {
                    if (streams[id] === receiver && !session.isClosed) sink.onAudioRtp(streamId,format,rtp,sample)
                }
            }
        }, acquireSharedControlPort = sharedControl) } catch (failure: Exception) {
            // Failed replacement is a real retirement, not retained MEDIA continuity.
            receiver.close()
            sink.onAudioStopped(streamId)
            throw failure
        }
        streams[id] = receiver; audio[id] = meta
        return linkedMapOf("type" to type, "dataPort" to dataPort, "controlPort" to controlPort,
            "streamConnectionID" to unsignedPlistInteger(meta.connectionId))
    }

    @Synchronized override fun onBufferedAudio(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?>? {
        if (session.isClosed) return null
        val type = BufferedAudioStream.STREAM_TYPE
        val key = stream["shk"] as? ByteArray ?: return null
        if (key.size != 32) return null
        val number = stream["audioFormat"] as? Number ?: return null
        val bits = number.toLong()
        if (number.toDouble() != bits.toDouble()) return null
        val negotiated = com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(
            bits, type, "media", includeMainBuffered = true) ?: return null
        val format = com.shilapi.xcertplay.media.AudioOutputSupport.withSamplesPerFrame(negotiated, stream["spf"]) ?: return null
        if (format.codec != AudioCodecKind.AAC_LC || !sink.supportsAudio(format)) return null
        if (stream["ct"]?.let { it !is Number || it.toInt() != 4 } == true) return null
        val peer = session.remoteAddress ?: return null
        if (!claim(session)) return null
        val id = Key(session, type, "media")
        bufferedStreams.remove(session)?.stream?.close()
        streams.remove(id)?.close()
        val buffered = BufferedAudioStream(
            key = key,
            format = format,
            sink = sink,
            log = { reportDiagnostic(session, it) },
            expectedPeer = peer,
            localAddress = session.localAddress,
            socketBinding = session.socketBinding,
        )
        bufferedStreams[session] = BufferedStream(buffered, stream["streamConnectionID"])
        streams[id] = buffered
        buffered.start()
        return linkedMapOf(
            "type" to type,
            "dataPort" to buffered.port,
            "audioBufferSize" to BufferedAudioStream.AUDIO_BUFFER_BYTES,
        )
    }

    override fun onBufferedAudioControl(session: AirPlaySession, method: String, body: Map<String, Any?>): Map<String, Any?>? {
        val buffered = bufferedStreams[session]?.stream ?: return null
        val rtpTime = (body["rtpTime"] as? Number)?.toLong()
        val rate = when ((body["rate"] as? Number)?.toDouble()) {
            0.0 -> 0
            1.0 -> 1
            else -> null
        }
        return when (method) {
            "SETRATE", "SETRATEANCHORTIME" -> {
                if (rate == null) null else buffered.setRate(rtpTime, rate, session.syncedNtp())
            }
            "GETANCHOR" -> buffered.anchor()
            "FLUSHBUFFERED" -> {
                (body["flushUntilTS"] as? Number)?.toLong()?.let { buffered.flush(it) }
                null
            }
            else -> null
        }
    }

    @Synchronized override fun onDataStream(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?>? {
        if (session.isClosed || tunnelHandler == null) return null
        fun receipt(stage: Iap2TunnelMilestone) { runCatching { onDiagnostic(session, stage.receipt) } }
        fun reject(): Nothing? { receipt(Iap2TunnelMilestone.SETUP_REJECTED); return null }
        receipt(Iap2TunnelMilestone.SETUP_REQUESTED)
        if ((stream["clientTypeUUID"] as? String)?.uppercase(java.util.Locale.ROOT) != IAP_UUID) return reject()
        val shared = session.sharedSecret ?: return reject()
        val seed = unsignedPlistDecimal(stream["seed"]) ?: return reject()
        if (!claim(session)) return reject()
        val key = AirPlayCrypto.hkdfSha512(shared, "DataStream-Salt$seed".toByteArray(Charsets.US_ASCII),
            OUTPUT_KEY.toByteArray(Charsets.US_ASCII), 32)
        val bridge = AirPlayIapTunnelStream(session, IapTunnel(key, expectedPeer = session.remoteAddress,
            bindAddress = session.localAddress ?: java.net.InetAddress.getByName("::"), socketBinding = session.socketBinding),
            onMilestone = ::receipt)
        val port = try { bridge.listen() } catch (failure: Exception) {
            receipt(Iap2TunnelMilestone.SETUP_REJECTED)
            bridge.close()
            throw failure
        }
        receipt(Iap2TunnelMilestone.LISTENER_BOUND)
        pending.put(session, bridge)?.close()
        streams.put(Key(session, 130), bridge)?.close()
        return linkedMapOf<String, Any?>("type" to 130, "streamID" to 1L, "dataPort" to port).apply {
            stream["streamConnectionID"]?.let { this["streamConnectionID"] = unsignedPlistInteger(it) }
        }
    }
    override fun onSetupResponseSent(session: AirPlaySession) {
        val bridge = pending.remove(session) ?: return
        reportDiagnostic(session, Iap2TunnelMilestone.SETUP_REPLY_SENT.receipt)
        if (tunnelHandler?.invoke(session, bridge) != true) {
            reportDiagnostic(session, Iap2TunnelMilestone.RUNTIME_REJECTED.receipt)
            bridge.close(); session.close()
        }
    }
    override fun onFeedback(session: AirPlaySession): Map<String, Any?>? {
        val entries = audio.entries.filter { it.key.session === session }.map { (key, meta) ->
            linkedMapOf<String, Any?>("type" to key.type, "sampleRate" to meta.format.rtpClockRate).apply {
                val first = meta.firstSample; val origin = meta.originNs
                if (first != null && origin != null) {
                    val now = System.nanoTime()
                    val elapsed = maxOf(0.0, (now - origin) / 1e9 - meta.latencyMs / 1000.0)
                    this["streamConnectionID"] = unsignedPlistInteger(meta.connectionId)
                    this["timestamp"] = session.syncedNtp(); this["timestampRawNs"] = now
                    this["sampleTime"] = ((first.toLong() and 0xffffffffL) + Math.round(elapsed * meta.format.rtpClockRate)) and 0xffffffffL
                }
            }
        } + listOfNotNull(bufferedStreams[session]?.let { it.stream.feedback(session.syncedNtp(), it.connectionId) })
        return if (entries.isEmpty()) null else mapOf("streams" to entries)
    }
    @Synchronized override fun onTeardown(session: AirPlaySession, type: Int) {
        if (type == 130) pending.remove(session)
        if (type == BufferedAudioStream.STREAM_TYPE) {
            bufferedStreams.remove(session)?.stream?.close()
            streams.remove(Key(session, type, "media"))?.close()
            return
        }
        streams.keys.filter { it.session === session && it.type == type }.forEach { key ->
            val retiring = if (type == 110 || type == 111)
                synchronized(screenRecoveryLock) { streams.remove(key) } else streams.remove(key)
            retiring?.close()
            audio.remove(key)?.let { sink.onMicrophoneStopped(it.microphoneId) }
            if (type in setOf(100, 101, 102)) {
                sink.onAudioStopped(AudioStreamId(type, key.audioType))
            }
        }
        if ((type == 110 || type == 111) && owns(session)) sink.onScreenStreamActive(type, false)
    }
    @Synchronized override fun onSessionClosed(session: AirPlaySession) {
        pending.remove(session)
        bufferedStreams.remove(session)?.stream?.close()
        streams.remove(Key(session, BufferedAudioStream.STREAM_TYPE, "media"))?.close()
        streams.keys.filter { it.session === session }.map { it.type }.distinct().forEach { onTeardown(session, it) }
        owner.compareAndSet(session, null)
    }
    private fun microphoneConfig(session: AirPlaySession, type: Int, stream: Map<String,Any?>,
        format: AudioFormat): MicrophoneConfig? {
        if (!microphoneEnabled || !session.controlAuthenticated || !sink.supportsMicrophone(format)) return null
        val number = stream["dataPort"] as? Number ?: return null
        val port = number.toInt()
        if (number.toDouble() != port.toDouble() ||
            !com.shilapi.xcertplay.media.MicrophoneSupport.admits(format,type,port,stream["spf"])) return null
        // No caller-supplied host; PairVerify's session address is the only admissible destination.
        val host = session.remoteAddress ?: return null
        val shared = session.sharedSecret ?: return null
        val bits = com.shilapi.xcertplay.media.MicrophoneSupport.bits(format) ?: return null
        if (bits !in session.offeredMicrophone.bits(format.audioType)) return null
        val key = MicrophonePacketizer.inputKey(shared,stream["streamConnectionID"]) ?: return null
        return MicrophoneConfig(format.audioType,host,port,key,bits,
            checkNotNull(com.shilapi.xcertplay.media.MicrophoneSupport.rtpSamples(bits)),
            com.shilapi.xcertplay.media.MicrophoneSupport.bitrate(bits), socketBinding = session.socketBinding)
    }
    private fun outputKey(session: AirPlaySession, stream: Map<String, Any?>): ByteArray? {
        val shared = session.sharedSecret ?: return null
        val id = unsignedPlistDecimal(stream["streamConnectionID"]) ?: return null
        return AirPlayCrypto.hkdfSha512(shared, "DataStream-Salt$id".toByteArray(Charsets.US_ASCII),
            OUTPUT_KEY.toByteArray(Charsets.US_ASCII), 32)
    }
    private companion object {
        const val OUTPUT_KEY = "DataStream-Output-Encryption-Key"
        const val IAP_UUID = "E9459FD0-BCAD-4C45-820F-1E72447EF2F2"
    }
}
internal fun unsignedPlistDecimal(value: Any?): String? = when (value) {
    is Long -> java.lang.Long.toUnsignedString(value)
    is Int -> Integer.toUnsignedString(value)
    is BigInteger -> if (value.signum() >= 0 && value.bitLength() <= 64) value.toString() else null
    else -> null
}
internal fun unsignedPlistInteger(value: Any?): Any = when (value) {
    is Long -> if (value < 0) BigInteger(java.lang.Long.toUnsignedString(value)) else value
    is Int -> if (value < 0) BigInteger(Integer.toUnsignedString(value)) else value
    else -> value ?: 0L
}
