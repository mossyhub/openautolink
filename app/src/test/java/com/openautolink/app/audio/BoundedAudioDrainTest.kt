package com.openautolink.app.audio

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedAudioDrainTest {

    @Test
    fun `empty chunks are rejected without consuming queue entries`() {
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-empty-test",
            onWrite = {},
            onPause = {},
            onFlush = {},
        )

        drain.start()
        repeat(1_000) {
            assertFalse(drain.offer(ByteArray(0)).accepted)
        }
        assertEquals(0, drain.pendingBytes)
        assertEquals(0, drain.pendingChunks)
        drain.stopAndFlush()
    }

    @Test
    fun `overflow keeps newest queued audio instead of replaying stale chunks`() {
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val allExpectedWrites = CountDownLatch(3)
        val writes = Collections.synchronizedList(mutableListOf<Int>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-overflow-test",
            onWrite = { data ->
                writes += data.first().toInt()
                allExpectedWrites.countDown()
                if (data.first() == 1.toByte()) {
                    firstWriteEntered.countDown()
                    assertTrue(releaseFirstWrite.await(2, TimeUnit.SECONDS))
                }
            },
            onPause = {},
            onFlush = {},
        )

        drain.start()
        drain.offer(byteArrayOf(1, 1, 1, 1))
        assertTrue(firstWriteEntered.await(2, TimeUnit.SECONDS))

        drain.offer(byteArrayOf(2, 2, 2, 2))
        drain.offer(byteArrayOf(3, 3, 3, 3))
        val overflow = drain.offer(byteArrayOf(4, 4, 4, 4))

        assertEquals(1, overflow.droppedChunks)
        assertEquals(4, overflow.droppedBytes)
        assertEquals(8, overflow.queuedBytes)

        releaseFirstWrite.countDown()
        assertTrue(allExpectedWrites.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(1, 3, 4), writes.toList())

        drain.stopAndFlush()
    }

    @Test
    fun `oversized chunk keeps only its newest bytes within the budget`() {
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val secondWriteCompleted = CountDownLatch(1)
        val writes = Collections.synchronizedList(mutableListOf<ByteArray>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-oversized-test",
            onWrite = { data ->
                writes += data
                if (writes.size == 1) {
                    firstWriteEntered.countDown()
                    assertTrue(releaseFirstWrite.await(2, TimeUnit.SECONDS))
                } else {
                    secondWriteCompleted.countDown()
                }
            },
            onPause = {},
            onFlush = {},
        )

        drain.start()
        drain.offer(byteArrayOf(99))
        assertTrue(firstWriteEntered.await(2, TimeUnit.SECONDS))
        val result = drain.offer(ByteArray(12) { it.toByte() })

        assertEquals(1, result.droppedChunks)
        assertEquals(4, result.droppedBytes)
        assertEquals(8, result.queuedBytes)

        releaseFirstWrite.countDown()
        assertTrue(secondWriteCompleted.await(2, TimeUnit.SECONDS))
        assertArrayEquals(ByteArray(8) { (it + 4).toByte() }, writes[1])
        drain.stopAndFlush()
    }

    @Test
    fun `graceful stop writes queued audio before flushing the sink`() {
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val freshWriteCompleted = CountDownLatch(1)
        val pauseApplied = CountDownLatch(1)
        val writes = Collections.synchronizedList(mutableListOf<Int>())
        val events = Collections.synchronizedList(mutableListOf<String>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 16,
            threadName = "bounded-audio-stop-test",
            onWrite = { data ->
                val id = data.first().toInt()
                writes += id
                events += "write-$id"
                if (id == 1) {
                    firstWriteEntered.countDown()
                    assertTrue(releaseFirstWrite.await(2, TimeUnit.SECONDS))
                } else if (id == 3) {
                    freshWriteCompleted.countDown()
                }
            },
            onPause = {
                events += "pause"
                pauseApplied.countDown()
            },
            onFlush = { events += "flush" },
        )

        val firstGeneration = drain.start()
        drain.offer(byteArrayOf(1, 1, 1, 1))
        assertTrue(firstWriteEntered.await(2, TimeUnit.SECONDS))
        drain.offer(byteArrayOf(2, 2, 2, 2))

        var stopResult: BoundedAudioDrain.StopResult? = null
        val stopper = Thread {
            stopResult = drain.stopAndFlush()
        }.also { it.start() }

        assertTrue("graceful stop must wait for queued audio", stopper.isAlive)
        releaseFirstWrite.countDown()
        stopper.join(2_000)
        assertFalse("stop must complete after the in-flight write returns", stopper.isAlive)

        assertEquals(0, stopResult?.droppedChunks)
        assertEquals(0, stopResult?.droppedBytes)
        assertEquals(listOf(1, 2), writes.toList())
        assertEquals(listOf("write-1", "write-2", "pause", "flush"), events.toList())

        val secondGeneration = drain.start()
        assertTrue(secondGeneration > firstGeneration)
        drain.offer(byteArrayOf(3, 3, 3, 3))
        assertTrue(freshWriteCompleted.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(1, 2, 3), writes.toList())

        drain.stopAndFlush()
    }

    @Test
    fun `graceful stop falls back to discard when a blocking sink never returns`() {
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val workerFinished = CountDownLatch(1)
        val pauseApplied = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 16,
            threadName = "bounded-audio-timeout-test",
            gracefulStopTimeoutMs = 25,
            onWrite = { data ->
                events += "write-${data.first()}"
                writeEntered.countDown()
                assertTrue(releaseWrite.await(2, TimeUnit.SECONDS))
            },
            onPause = { events += "pause"; pauseApplied.countDown(); releaseWrite.countDown() },
            onFlush = { events += "flush" },
            onChunkFinished = { workerFinished.countDown() },
        )
        drain.start()
        drain.offer(byteArrayOf(1, 1, 1, 1))
        assertTrue(writeEntered.await(2, TimeUnit.SECONDS))
        drain.offer(byteArrayOf(2, 2, 2, 2))
        val result = drain.stopAndFlush()
        assertTrue(pauseApplied.await(0, TimeUnit.MILLISECONDS))
        assertTrue(workerFinished.await(2, TimeUnit.SECONDS))
        assertEquals(1, result.droppedChunks)
        assertEquals(4, result.droppedBytes)
        assertEquals(listOf("write-1", "pause", "flush"), events.toList())
    }

    @Test
    fun `graceful stop waits for sink tail before pause and flush`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-tail-test",
            onWrite = { events += "write" },
            onTailDrain = { events += "tail" },
            onPause = { events += "pause" },
            onFlush = { events += "flush" },
        )
        drain.start()
        drain.offer(byteArrayOf(1))
        drain.stopAndFlush()
        assertEquals(listOf("write", "tail", "pause", "flush"), events.toList())
    }

    @Test
    fun `stop accounts for chunk claimed before sink lock`() {
        val chunkClaimed = CountDownLatch(1)
        val releaseClaim = CountDownLatch(1)
        val chunkFinished = CountDownLatch(1)
        val writes = Collections.synchronizedList(mutableListOf<Int>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-claimed-stop-test",
            onWrite = { writes += it.first().toInt() },
            onPause = {},
            onFlush = {},
            onChunkClaimed = {
                chunkClaimed.countDown()
                assertTrue(releaseClaim.await(2, TimeUnit.SECONDS))
            },
            onChunkFinished = { chunkFinished.countDown() },
        )

        drain.start()
        drain.offer(byteArrayOf(7, 7, 7, 7))
        assertTrue(chunkClaimed.await(2, TimeUnit.SECONDS))

        val result = drain.stopAndDiscard()
        assertEquals(1, result.droppedChunks)
        assertEquals(4, result.droppedBytes)

        releaseClaim.countDown()
        assertTrue(chunkFinished.await(2, TimeUnit.SECONDS))
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `zero-ms graceful stop timeout never hangs on join(0) and falls back to discard`() {
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 16,
            gracefulStopTimeoutMs = 0,
            threadName = "bounded-audio-zero-timeout-test",
            onWrite = {
                writeEntered.countDown()
                assertTrue(releaseWrite.await(2, TimeUnit.SECONDS))
            },
            onPause = { releaseWrite.countDown() },
            onFlush = {},
        )
        drain.start()
        drain.offer(byteArrayOf(1, 1, 1, 1))
        assertTrue(writeEntered.await(2, TimeUnit.SECONDS))
        drain.offer(byteArrayOf(2, 2, 2, 2))
        val result = drain.stopAndFlush()
        assertEquals(1, result.droppedChunks)
        assertEquals(4, result.droppedBytes)
        assertFalse(result.preempted)
    }

    @Test
    fun `stopAndDiscard preempts in-flight tail drain and avoids duplicate pause or flush`() {
        val tailEntered = CountDownLatch(1)
        val tailCancelled = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-preempt-tail-test",
            onWrite = { events += "write" },
            onTailDrain = {
                events += "tail-start"
                tailEntered.countDown()
                assertTrue(tailCancelled.await(2, TimeUnit.SECONDS))
                events += "tail-exit"
            },
            onCancelTailDrain = {
                events += "cancel-tail"
                tailCancelled.countDown()
            },
            onPause = { events += "pause" },
            onFlush = { events += "flush" },
        )
        drain.start()
        drain.offer(byteArrayOf(1))
        var flushResult: BoundedAudioDrain.StopResult? = null
        val stopper = Thread { flushResult = drain.stopAndFlush() }.also { it.start() }
        assertTrue(tailEntered.await(2, TimeUnit.SECONDS))

        val discardResult = drain.stopAndDiscard()
        stopper.join(2_000)
        assertFalse(stopper.isAlive)
        assertFalse(discardResult.preempted)
        assertTrue(flushResult?.preempted == true)
        assertEquals(1, events.count { it == "pause" })
        assertEquals(1, events.count { it == "flush" })
        assertTrue(events.contains("cancel-tail"))
    }

    @Test
    fun `graceful stop still pauses and flushes if tail drain throws`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-tail-throws-test",
            onWrite = { events += "write" },
            onTailDrain = {
                events += "tail"
                throw IllegalStateException("simulated tail failure")
            },
            onPause = { events += "pause" },
            onFlush = { events += "flush" },
        )
        drain.start()
        drain.offer(byteArrayOf(1))
        var threw = false
        try {
            drain.stopAndFlush()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(listOf("write", "tail", "pause", "flush"), events.toList())
    }

    @Test
    fun `graceful stop still flushes and restores interrupt if onPause throws`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val drain = BoundedAudioDrain(
            maxQueuedBytes = 8,
            threadName = "bounded-audio-pause-throws-test",
            onWrite = { events += "write" },
            onTailDrain = { events += "tail" },
            onPause = {
                events += "pause"
                throw IllegalStateException("simulated pause failure")
            },
            onFlush = { events += "flush" },
        )
        drain.start()
        drain.offer(byteArrayOf(1))
        var threw = false
        try {
            drain.stopAndFlush()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(listOf("write", "tail", "pause", "flush"), events.toList())
    }
}
