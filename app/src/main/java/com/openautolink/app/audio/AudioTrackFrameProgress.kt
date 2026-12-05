package com.openautolink.app.audio

internal object AudioTrackFrameProgress {
    private const val UINT32_MASK = 0xffff_ffffL

    fun framesPlayed(start: Int, current: Int): Long {
        val startFrames = start.toLong() and UINT32_MASK
        val currentFrames = current.toLong() and UINT32_MASK
        val advanced = (currentFrames - startFrames) and UINT32_MASK
        return if (advanced <= Int.MAX_VALUE.toLong()) advanced else 0L
    }
}
