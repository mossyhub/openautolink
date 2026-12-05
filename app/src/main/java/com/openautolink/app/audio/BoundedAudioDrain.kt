package com.openautolink.app.audio

import java.util.ArrayDeque

/**
 * Single-writer audio drain with a bounded newest-data queue.
 *
 * [offer] never blocks the protocol callback. When the pending-byte budget is
 * exceeded, the oldest queued chunks are discarded so a temporary slow
 * AudioTrack cannot turn into seconds of stale playback. [stopAndFlush]
 * closes admission, lets the worker finish accepted chunks, waits for any sink
 * tail, and only then pauses/flushes. [stopAndDiscard] keeps the immediate
 * cancellation path for focus loss and teardown.
 */
internal class BoundedAudioDrain(
    maxQueuedBytes: Int,
    private val gracefulStopTimeoutMs: Long = 1_500L,
    private val threadName: String,
    private val onWrite: (ByteArray) -> Unit,
    private val onTailDrain: () -> Unit = {},
    private val onCancelTailDrain: () -> Unit = {},
    private val onPause: () -> Unit,
    private val onFlush: () -> Unit,
    private val onWorkerStart: () -> Unit = {},
    private val onChunkClaimed: () -> Unit = {},
    private val onChunkFinished: () -> Unit = {},
) {
    data class OfferResult(
        val accepted: Boolean,
        val droppedChunks: Int,
        val droppedBytes: Int,
        val queuedBytes: Int,
    )

    data class StopResult(
        val generation: Long,
        val droppedChunks: Int,
        val droppedBytes: Int,
        val preempted: Boolean = false,
    )

    private data class Chunk(val generation: Long, val data: ByteArray)

    private val byteBudget = maxQueuedBytes.coerceAtLeast(1)
    private val monitor = Object()
    private val writeLock = Any()
    private val queue = ArrayDeque<Chunk>()

    private var queuedBytes = 0
    private var generation = 0L
    private var running = false
    private var accepting = false
    private var cancelled = false
    private var worker: Thread? = null
    private var claimedChunk: Chunk? = null
    private var claimedWriting = false

    val pendingBytes: Int
        get() = synchronized(monitor) { queuedBytes }

    val pendingChunks: Int
        get() = synchronized(monitor) { queue.size }

    val isCancelled: Boolean
        get() = synchronized(monitor) { cancelled }

    fun start(): Long = synchronized(monitor) {
        check(!running) { "audio drain is already running" }
        generation++
        val workerGeneration = generation
        running = true
        accepting = true
        cancelled = false
        worker = Thread({ drainLoop(workerGeneration) }, threadName).apply {
            isDaemon = true
            start()
        }
        workerGeneration
    }

    fun offer(data: ByteArray): OfferResult = synchronized(monitor) {
        if (!running || !accepting || data.isEmpty()) {
            return@synchronized OfferResult(
                accepted = false,
                droppedChunks = 0,
                droppedBytes = 0,
                queuedBytes = queuedBytes,
            )
        }

        var droppedChunks = 0
        var droppedBytes = 0
        var queuedData = data
        if (data.size > byteBudget) {
            val trimBytes = data.size - byteBudget
            queuedData = data.copyOfRange(trimBytes, data.size)
            droppedChunks++
            droppedBytes += trimBytes
        }
        while (queue.isNotEmpty() && queuedBytes + queuedData.size > byteBudget) {
            val stale = queue.removeFirst()
            queuedBytes -= stale.data.size
            droppedChunks++
            droppedBytes += stale.data.size
        }

        queue.addLast(Chunk(generation, queuedData))
        queuedBytes += queuedData.size
        monitor.notifyAll()
        OfferResult(
            accepted = true,
            droppedChunks = droppedChunks,
            droppedBytes = droppedBytes,
            queuedBytes = queuedBytes,
        )
    }

    fun stopAndFlush(): StopResult {
        val stoppedGeneration: Long
        val writer: Thread?
        synchronized(monitor) {
            if (!running && worker == null) {
                return StopResult(
                    generation = generation,
                    droppedChunks = 0,
                    droppedBytes = 0,
                    preempted = cancelled,
                )
            }
            stoppedGeneration = generation
            accepting = false
            writer = worker
            monitor.notifyAll()
        }
        val deadlineNs = System.nanoTime() + gracefulStopTimeoutMs.coerceAtLeast(0L) * 1_000_000L
        var interrupted = false
        while (writer?.isAlive == true && !isCancelled) {
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0L) break
            // Ceil to >=1ms: Thread.join(0) waits indefinitely in Java.
            val waitMs = (remainingNs + 999_999L) / 1_000_000L
            try {
                writer.join(waitMs)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (isCancelled) {
            if (interrupted) Thread.currentThread().interrupt()
            return StopResult(stoppedGeneration, 0, 0, preempted = true)
        }
        val drained = writer?.isAlive != true
        if (!drained) {
            val fallback = stopAndDiscard()
            if (interrupted) Thread.currentThread().interrupt()
            return fallback
        }
        val drainedResult: StopResult
        synchronized(monitor) {
            if (cancelled) {
                if (interrupted) Thread.currentThread().interrupt()
                return StopResult(stoppedGeneration, 0, 0, preempted = true)
            }
            var droppedBytes = 0
            for (chunk in queue) droppedBytes += chunk.data.size
            val claimedDrop = claimedChunk?.takeIf {
                !claimedWriting && it.generation == stoppedGeneration
            }
            drainedResult = StopResult(
                stoppedGeneration,
                queue.size + if (claimedDrop != null) 1 else 0,
                droppedBytes + (claimedDrop?.data?.size ?: 0),
            )
            queue.clear()
            queuedBytes = 0
            running = false
            generation++
            worker = null
            monitor.notifyAll()
        }
        var preempted = false
        try {
            try {
                onTailDrain()
            } finally {
                preempted = isCancelled
                if (!preempted) {
                    try {
                        onPause()
                    } finally {
                        synchronized(writeLock) { onFlush() }
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        return if (preempted) drainedResult.copy(preempted = true) else drainedResult
    }

    fun stopAndDiscard(): StopResult {
        val result: StopResult
        synchronized(monitor) {
            val stoppedGeneration = generation
            accepting = false
            running = false
            cancelled = true
            generation++
            var droppedBytes = 0
            for (chunk in queue) droppedBytes += chunk.data.size
            val claimedDrop = claimedChunk?.takeIf {
                !claimedWriting && it.generation == stoppedGeneration
            }
            result = StopResult(
                generation = stoppedGeneration,
                droppedChunks = queue.size + if (claimedDrop != null) 1 else 0,
                droppedBytes = droppedBytes + (claimedDrop?.data?.size ?: 0),
            )
            queue.clear()
            queuedBytes = 0
            worker = null
            monitor.notifyAll()
        }
        onCancelTailDrain()
        onPause()
        synchronized(writeLock) { onFlush() }
        return result
    }

    private fun drainLoop(workerGeneration: Long) {
        onWorkerStart()
        while (true) {
            val chunk = synchronized(monitor) {
                while (running && generation == workerGeneration && queue.isEmpty()) {
                    if (!accepting) return
                    try {
                        monitor.wait()
                    } catch (_: InterruptedException) {
                        // Re-check generation/running state below.
                    }
                }
                if (!running || generation != workerGeneration) return
                queue.removeFirst().also {
                    queuedBytes -= it.data.size
                    claimedChunk = it
                    claimedWriting = false
                }
            }

            try {
                onChunkClaimed()
                synchronized(writeLock) {
                    val current = synchronized(monitor) {
                        val valid = running && generation == workerGeneration &&
                            chunk.generation == workerGeneration
                        if (valid) claimedWriting = true
                        valid
                    }
                    if (current) onWrite(chunk.data)
                }
            } finally {
                synchronized(monitor) {
                    if (claimedChunk === chunk) {
                        claimedChunk = null
                        claimedWriting = false
                    }
                }
                onChunkFinished()
            }
        }
    }
}
