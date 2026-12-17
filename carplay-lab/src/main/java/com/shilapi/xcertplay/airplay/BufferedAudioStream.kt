// SPDX-License-Identifier: GPL-3.0-only
// Adapted from pinned DiPlay e2fd8eadf5a6b705666f292055e72aa93387533d with hotspot ReceiverPorts and peer scope.
package com.shilapi.xcertplay.airplay

import com.openautolink.carplaylab.network.CarPlaySocketBinding
import com.openautolink.carplaylab.network.ReceiverPortRole
import java.io.Closeable
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CarPlay Main Buffered Audio (stream type 103, feature "mainBuffered").
 *
 * Supported music apps stream length-prefixed, ChaCha20-Poly1305-sealed RTP frames ahead of time
 * over one TCP connection. Playback is paced by SETRATE / SETRATEANCHORTIME / GETANCHOR /
 * FLUSHBUFFERED and fed into [MediaSink] about [LEAD_MILLIS] ahead of playback so focus, ducking,
 * and AudioTrack routing match ordinary CarPlay media.
 */
internal class BufferedAudioStream(
    key: ByteArray,
    private val format: AudioFormat,
    private val sink: MediaSink,
    private val log: (String) -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime,
    private val expectedPeer: InetAddress,
    private val localAddress: InetAddress? = null,
    private val socketBinding: CarPlaySocketBinding? = null,
) : Closeable {
    internal class Frame(val sequence: Int, val timestamp: Long, val rtp: ByteArray)

    private val key = key.copyOf()
    private val id = AudioStreamId(format.payloadType, format.audioType)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private var cleanupStarted = false // guarded by lock; permits reentrant close without recursion
    @Volatile internal var outputCleanupComplete = false
        private set
    private val server: ServerSocket = socketBinding?.receiverPorts?.openTcp(ReceiverPortRole.BUFFERED_AUDIO, 2)
        ?: ServerSocket().apply {
            try {
                reuseAddress = false
                bind(InetSocketAddress(socketBinding?.local ?: localAddress ?: InetAddress.getByName("::"), 0), 2)
            } catch (failure: Exception) {
                runCatching { close() }
                throw failure
            }
        }
    private val boundPort = server.localPort
    @Volatile private var client: Socket? = null
    private val lock = Object()
    private val queue = ArrayDeque<Frame>()
    // Retain the small renderer preload until its estimated audible position passes it. A pause
    // destroys that renderer, so these frames must be available when playback resumes.
    private val fed = ArrayDeque<Frame>()
    // Includes queued and not-yet-audible fed frames, bounded by both bytes and frame count.
    private var queuedBytes = 0L
    private val maxBufferedFrames = (format.sampleRate * MAX_BUFFER_MILLIS / (SAMPLES_PER_FRAME * 1000)).toInt()

    // Playback state, guarded by [lock].
    private var rate = 0
    private var flushUntil: Long? = null
    private var anchorRtp: Long? = null
    private var anchorNtp: BigInteger? = null
    private var feedStartTimestamp: Long? = null
    private var feedStartNs = 0L
    private var fedSamples = 0L
    private var outputGeneration = 0L

    val port: Int get() = boundPort

    fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        Thread({ receive() }, "airplay-buffered-rx").apply { isDaemon = true; start() }
        Thread({ feed() }, "airplay-buffered-feed").apply { isDaemon = true; start() }
    }

    private fun receive() {
        var accepted: Socket? = null
        try {
            val socket = acceptPeer() ?: return
            accepted = socket
            // One stream has one TCP sender. Release the listening socket after ownership is set.
            runCatching { server.close() }
            log("BENCH_DIAG bufferedAudioConnected port=$boundPort")
            val input = DataInputStream(socket.getInputStream().buffered())
            var failures = 0
            var receivedBytes = 0L
            var windowStart = nanoTime()
            while (!closed.get()) {
                val length = input.readUnsignedShort()
                if (length < LENGTH_BYTES + RTP_HEADER + TAG_BYTES + NONCE_BYTES) {
                    log("BENCH_DIAG bufferedAudioInvalidLength=$length")
                    close()
                    return
                }
                val body = ByteArray(length - LENGTH_BYTES)
                input.readFully(body)
                val frame = open(key, body)
                if (frame == null) {
                    if (failures++ < 3) log("BENCH_DIAG bufferedAudioDecryptFailed bytes=${body.size}")
                    continue
                }
                receivedBytes += length
                val now = nanoTime()
                if (now - windowStart >= STATS_WINDOW_NS) {
                    val queuedMillis = synchronized(lock) { queue.size * SAMPLES_PER_FRAME * 1000L / format.sampleRate }
                    val kbps = receivedBytes * 8 * 1_000_000L / maxOf(1L, (now - windowStart) / 1000L) / 1000
                    log("BENCH_DIAG bufferedAudioStats queuedSec=${queuedMillis / 1000} kbps=$kbps")
                    receivedBytes = 0
                    windowStart = now
                }
                if (frame.rtp.size <= RTP_HEADER) continue
                synchronized(lock) {
                    while (!closed.get() &&
                        flushUntil?.let { before(frame.timestamp, it) } != true &&
                        (queuedBytes + frame.rtp.size > AUDIO_BUFFER_BYTES || queue.size + fed.size >= maxBufferedFrames)) {
                        // TCP backpressure preserves music rather than dropping an arbitrary part
                        // of a track. Close, playback and flush all wake the bounded receiver.
                        lock.wait()
                    }
                    if (closed.get()) return
                    if (flushUntil?.let { before(frame.timestamp, it) } == true) return@synchronized
                    queue.addLast(frame)
                    queuedBytes += frame.rtp.size
                    lock.notifyAll()
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) log("BENCH_DIAG bufferedAudioEnded type=${error.javaClass.simpleName}")
        } finally {
            runCatching { accepted?.close() }
            close()
            key.fill(0)
        }
    }

    private fun acceptPeer(): Socket? {
        while (!closed.get()) {
            val socket = server.accept()
            val accepted = synchronized(lock) {
                if (closed.get()) {
                    runCatching { socket.close() }
                    return null
                }
                val allowed = socketBinding?.let { it.allowsPeer(socket.inetAddress) && it.allowsLocal(socket.localAddress) }
                    ?: (socket.inetAddress == expectedPeer)
                if (!allowed) {
                    runCatching { socket.close() }
                    log("BENCH_DIAG bufferedAudioRejectedPeer")
                    false
                } else {
                    client = socket
                    true
                }
            }
            if (accepted) return socket
        }
        return null
    }

    /** Hands frames to the sink while playing, keeping about [LEAD_MILLIS] of audio ahead of real time. */
    private fun feed() {
        try {
            while (!closed.get()) {
                synchronized(lock) {
                    if (closed.get()) return
                    retireFedLocked()
                    if (rate == 0 || queue.isEmpty() || leadMillisLocked() >= LEAD_MILLIS) {
                        lock.wait(FEED_POLL_MILLIS)
                    } else {
                        queue.pollFirst()?.also { frame ->
                            fed.addLast(frame)
                            if (fed.size == 1 && feedStartTimestamp != null && leadMillisLocked() <= -START_LATENCY_MILLIS) {
                                restartOutputLocked()
                            }
                            val generation = outputGeneration
                            if (feedStartTimestamp == null) {
                                feedStartTimestamp = frame.timestamp
                                feedStartNs = nanoTime()
                                fedSamples = 0
                                sink.onAudioStarted(id, format, frame.timestamp.toInt())
                            }
                            // A sink may synchronously report state back to its owner. Respect a
                            // reentrant pause/flush/close just as a control call on another thread.
                            if (closed.get() || rate == 0 || generation != outputGeneration) return@synchronized
                            fedSamples += SAMPLES_PER_FRAME
                            // The same lock orders every sink callback against pause/flush/close.
                            // Otherwise a stale RTP callback can recreate a renderer after stop.
                            sink.onAudioRtp(id, format, frame.rtp, frame.timestamp.toInt())
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (error: Exception) {
            if (!closed.get()) log("BENCH_DIAG bufferedAudioFeedFailed type=${error.javaClass.simpleName}")
            close()
        }
    }

    private fun leadMillisLocked(): Long {
        if (feedStartTimestamp == null) return 0
        val playedMillis = (nanoTime() - feedStartNs) / 1_000_000L
        return fedSamples * 1000L / format.sampleRate - playedMillis
    }

    /**
     * SETRATE / SETRATEANCHORTIME. Rate 1 starts at [rtpTime] (frames before it are dropped) about
     * [START_LATENCY_MILLIS] from [nowNtp]; rate 0 pauses where playback is. Returns the new anchor.
     */
    fun setRate(rtpTime: Long?, newRate: Int, nowNtp: BigInteger): Map<String, Any?>? = synchronized(lock) {
        if (closed.get()) return@synchronized null
        if (newRate > 0) {
            val start = rtpTime ?: positionLocked() ?: queue.peekFirst()?.timestamp
            retireFedLocked()
            restoreFedLocked()
            if (start != null) dropBeforeLocked(start)
            restartOutputLocked()
            anchorRtp = start
            anchorNtp = nowNtp.add(millisToNtp(START_LATENCY_MILLIS))
        } else {
            val position = positionLocked()
            retireFedLocked()
            restoreFedLocked()
            position?.let { anchorRtp = it; dropBeforeLocked(it) }
            anchorNtp = nowNtp
            restartOutputLocked()
        }
        rate = newRate.coerceIn(0, 1)
        lock.notifyAll()
        anchorLocked()
    }

    /** GETANCHOR: the current anchor, or null before the first SETRATE. */
    fun anchor(): Map<String, Any?>? = synchronized(lock) { anchorLocked() }

    /** FLUSHBUFFERED: drop what was sent before [untilTimestamp] and restart the output there. */
    fun flush(untilTimestamp: Long?) = synchronized(lock) {
        if (closed.get()) return@synchronized
        restoreFedLocked()
        if (untilTimestamp != null) dropBeforeLocked(untilTimestamp)
        restartOutputLocked()
        lock.notifyAll()
    }

    /** The /feedback entry for this stream: the sample playing now on the session clock. */
    fun feedback(nowNtp: BigInteger, connectionId: Any?): Map<String, Any?> = synchronized(lock) {
        linkedMapOf<String, Any?>(
            "type" to format.payloadType,
            "sampleRate" to format.sampleRate,
        ).apply {
            val position = positionLocked() ?: return@apply
            put("streamConnectionID", unsignedPlistInteger(connectionId ?: 0L))
            put("timestamp", nowNtp)
            put("timestampRawNs", nanoTime())
            put("sampleTime", position)
        }
    }

    private fun positionLocked(): Long? {
        val start = feedStartTimestamp
        if (start != null && rate > 0) {
            val playedMillis = maxOf(0L, (nanoTime() - feedStartNs) / 1_000_000L - START_LATENCY_MILLIS)
            val playedSamples = minOf(fedSamples, playedMillis * format.sampleRate / 1000L)
            return (start + playedSamples) and U32
        }
        return anchorRtp
    }

    private fun anchorLocked(): Map<String, Any?>? {
        val rtp = anchorRtp ?: return null
        val at = anchorNtp ?: return null
        return anchorPlist(rtp, at, rate)
    }

    private fun dropBeforeLocked(timestamp: Long) {
        flushUntil = timestamp
        while (queue.peekFirst()?.let { before(it.timestamp, timestamp) } == true) {
            queuedBytes -= queue.pollFirst()!!.rtp.size
        }
        lock.notifyAll()
    }

    private fun retireFedLocked() {
        val position = positionLocked() ?: return
        while (fed.peekFirst()?.let { frame ->
            val end = (frame.timestamp + SAMPLES_PER_FRAME) and U32
            end == position || before(end, position)
        } == true) {
            queuedBytes -= fed.removeFirst().rtp.size
        }
        lock.notifyAll()
    }

    private fun restoreFedLocked() {
        while (fed.isNotEmpty()) queue.addFirst(fed.removeLast())
    }

    /** Stops what the sink still holds, so a pause or a track change is heard at once. */
    private fun restartOutputLocked() {
        outputGeneration++
        if (feedStartTimestamp != null) runCatching { sink.onAudioStopped(id) }
            .onFailure { log("BENCH_DIAG bufferedAudioCleanupFailed type=${it.javaClass.simpleName}") }
        feedStartTimestamp = null
        fedSamples = 0
    }

    override fun close() {
        closed.set(true)
        runCatching { server.close() }
        synchronized(lock) {
            // A second external closer must wait for the first one's sink cleanup, rather
            // than return just because closed was set while a delivery callback was active.
            if (cleanupStarted) return
            cleanupStarted = true
            try {
                runCatching { client?.close() }
                client = null
                queue.clear()
                fed.clear()
                queuedBytes = 0
                rate = 0
                restartOutputLocked()
                if (!started.get()) key.fill(0)
            } finally {
                outputCleanupComplete = true
                lock.notifyAll()
            }
        }
    }

    companion object {
        const val STREAM_TYPE = 103
        /** Advertised and locally enforced; a full buffer applies TCP backpressure. */
        const val AUDIO_BUFFER_BYTES = 8 * 1024 * 1024
        private const val MAX_BUFFER_MILLIS = 120_000L
        internal const val LEAD_MILLIS = 1_000L
        /** About when the first fed sample is heard: the media renderer's start level and the decoder. */
        internal const val START_LATENCY_MILLIS = 400L
        private const val FEED_POLL_MILLIS = 20L
        private const val STATS_WINDOW_NS = 10_000_000_000L
        private const val SAMPLES_PER_FRAME = 1024L
        private const val LENGTH_BYTES = 2
        private const val RTP_HEADER = 12
        private const val NONCE_BYTES = 8
        private const val TAG_BYTES = 16
        private const val U32 = 0xffff_ffffL
        /** Seconds between NTP's 1900 epoch and the 1970 epoch the anchor's networkTimeSecs uses. */
        private const val NTP_UNIX_OFFSET = 2_208_988_800L

        /**
         * One buffered frame: RTP header, ChaCha20-Poly1305 ciphertext and tag sealed with [key] (the
         * header's timestamp and SSRC as associated data), then an 8-byte nonce. Null when it does not open.
         */
        internal fun open(key: ByteArray, body: ByteArray): Frame? {
            if (body.size < RTP_HEADER + TAG_BYTES + NONCE_BYTES) return null
            // This wire format has exactly a 12-byte RTP v2 header; extensions, padding and CSRCs
            // cannot be interpreted as ciphertext or passed to the AAC renderer.
            if ((body[0].toInt() and 0xff) != 0x80) return null
            val sealedEnd = body.size - NONCE_BYTES
            val nonce = ByteArray(12).also { body.copyInto(it, 4, sealedEnd, body.size) }
            val payload = runCatching {
                AirPlayCrypto.chachaOpen(key, nonce, body.copyOfRange(RTP_HEADER, sealedEnd), body.copyOfRange(4, RTP_HEADER))
            }.getOrNull() ?: return null
            val sequence = ((body[2].toInt() and 0xff) shl 8) or (body[3].toInt() and 0xff)
            return Frame(sequence, u32(body, 4), body.copyOf(RTP_HEADER) + payload)
        }

        /**
         * The anchor plist: RTP sample [rtp] plays at [ntp] (NTP64 on the session's timing clock). The
         * iPhone reads networkTimeSecs on the 1970 epoch and networkTimeFrac as a 64-bit fraction.
         */
        internal fun anchorPlist(rtp: Long, ntp: BigInteger, rate: Int): Map<String, Any?> = linkedMapOf(
            "rtpTime" to (rtp and U32),
            "networkTimeSecs" to ntp.shiftRight(32).toLong() - NTP_UNIX_OFFSET,
            "networkTimeFrac" to ntp.and(BigInteger.valueOf(U32)).shiftLeft(32),
            "rate" to rate,
        )

        internal fun millisToNtp(millis: Long): BigInteger =
            BigInteger.valueOf(millis).shiftLeft(32).divide(BigInteger.valueOf(1000))

        /** Whether RTP timestamp [a] comes before [b], across the 32-bit wrap. */
        internal fun before(a: Long, b: Long): Boolean = ((a - b) and U32) >= 0x8000_0000L

        private fun u32(bytes: ByteArray, offset: Int): Long =
            ((bytes[offset].toLong() and 0xff) shl 24) or ((bytes[offset + 1].toLong() and 0xff) shl 16) or
                ((bytes[offset + 2].toLong() and 0xff) shl 8) or (bytes[offset + 3].toLong() and 0xff)
    }
}
