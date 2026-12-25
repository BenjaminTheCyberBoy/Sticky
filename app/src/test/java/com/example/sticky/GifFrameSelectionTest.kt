package com.example.sticky

import com.example.sticky.utils.image.TimedFrame
import com.example.sticky.utils.image.selectGifFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GifFrameSelectionTest {
    @Test
    fun trimsDurationAndEnforcesMinimumFrameDelay() {
        assertEquals(
            listOf(TimedFrame(0, 8), TimedFrame(1, 9992)),
            selectGifFrames(listOf(0, 12_000, 30))
        )
    }

    @Test
    fun samplesLongFrameSequencesWithoutChangingTotalDuration() {
        val selected = selectGifFrames(List(100) { 50 })
        assertEquals(24, selected.size)
        assertEquals(5000, selected.sumOf { it.duration })
        assertEquals(0, selected.first().index)
        assertTrue(selected.zipWithNext().all { (a, b) -> a.index < b.index })
    }

    @Test
    fun keepsAnimationWhenFirstFrameExceedsDurationLimit() {
        assertEquals(
            listOf(TimedFrame(0, 9_900), TimedFrame(1, 100)),
            selectGifFrames(listOf(20_000, 100))
        )
    }
}
