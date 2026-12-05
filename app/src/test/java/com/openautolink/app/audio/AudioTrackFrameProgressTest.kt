package com.openautolink.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioTrackFrameProgressTest {
    @Test fun signedPlaybackHeadRolloverCountsForwardProgress() {
        assertEquals(1, AudioTrackFrameProgress.framesPlayed(Int.MAX_VALUE, Int.MIN_VALUE))
        assertEquals(2, AudioTrackFrameProgress.framesPlayed(-1, 1))
        assertEquals(5, AudioTrackFrameProgress.framesPlayed(-10, -5))
    }

    @Test fun unchangedOrEarlierHeadNeverReportsNegativeProgress() {
        assertEquals(0, AudioTrackFrameProgress.framesPlayed(7, 7))
        assertEquals(0, AudioTrackFrameProgress.framesPlayed(8, 0))
    }
}
