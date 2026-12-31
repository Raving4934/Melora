package com.leyu.melora.playback

import com.leyu.melora.playback.RecentPlaybackTracker.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentPlaybackTrackerTest {
    @Test
    fun `music is recorded after five seconds of actual playback`() {
        val tracker = RecentPlaybackTracker()

        assertNull(tracker.update("song", isPlaying = false, isBookChapter = false, nowMs = 0))
        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 1_000))
        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 5_999))
        assertEquals(Event.Played, tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 6_000))
        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 120_000))
    }

    @Test
    fun `paused playback keeps accumulated listening time without counting the pause`() {
        val tracker = RecentPlaybackTracker()

        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 0))
        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 3_000))
        assertNull(tracker.update("song", isPlaying = false, isBookChapter = false, nowMs = 30_000))
        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 40_000))
        assertNull(tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 41_999))
        assertEquals(Event.Played, tracker.update("song", isPlaying = true, isBookChapter = false, nowMs = 42_000))
    }

    @Test
    fun `book chapters use ten second threshold and changing track resets progress`() {
        val tracker = RecentPlaybackTracker()

        assertNull(tracker.update("chapter-1", isPlaying = true, isBookChapter = true, nowMs = 0))
        assertNull(tracker.update("chapter-1", isPlaying = true, isBookChapter = true, nowMs = 9_999))
        assertNull(tracker.update("chapter-2", isPlaying = true, isBookChapter = true, nowMs = 10_000))
        assertNull(tracker.update("chapter-2", isPlaying = true, isBookChapter = true, nowMs = 19_999))
        assertEquals(Event.Played, tracker.update("chapter-2", isPlaying = true, isBookChapter = true, nowMs = 20_000))
    }

    @Test
    fun `two minutes of actual book playback add exactly one milestone`() {
        val tracker = RecentPlaybackTracker()
        fun sample(nowMs: Long, playing: Boolean = true) = tracker.update("chapter", playing, true, nowMs)

        assertNull(sample(0))
        assertEquals(Event.Played, sample(10_000))
        assertNull(sample(10_000, playing = false))
        assertNull(sample(130_000))
        assertNull(sample(239_999))
        assertEquals(Event.Listened, sample(240_000))
        assertNull(sample(241_000))
    }

    @Test
    fun `one sample crossing both thresholds records the recent and the milestone together`() {
        val tracker = RecentPlaybackTracker()

        assertNull(tracker.update("chapter", isPlaying = true, isBookChapter = true, nowMs = 0))
        assertEquals(Event.PlayedAndListened, tracker.update("chapter", isPlaying = true, isBookChapter = true, nowMs = 121_000))
        assertNull(tracker.update("chapter", isPlaying = true, isBookChapter = true, nowMs = 122_000))
    }
}
