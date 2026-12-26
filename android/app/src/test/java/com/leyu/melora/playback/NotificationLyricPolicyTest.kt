package com.leyu.melora.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationLyricPolicyTest {
    private fun lyric(uid: String = "a", text: String = "第一句") = PlayerLyric(
        uid = uid,
        title = "歌名",
        artist = "歌手",
        source = "test",
        lines = listOf(LyricLine(100, text), LyricLine(1000, "第二句"), LyricLine(2000, "  ")),
    )

    @Test
    fun currentLineUsesPlaybackPositionIncludingSeekBack() {
        val lyric = lyric()
        assertNull(notificationLyricCue(true, "a", 99, lyric)?.text)
        assertEquals("第一句", notificationLyricCue(true, "a", 100, lyric)?.text)
        assertEquals("第二句", notificationLyricCue(true, "a", 1500, lyric)?.text)
        assertEquals("第一句", notificationLyricCue(true, "a", 500, lyric)?.text)
        assertNull(notificationLyricCue(true, "a", 2000, lyric)?.text)
    }

    @Test
    fun disabledStoppedAndMissingLyricsRestoreArtist() {
        assertNull(notificationLyricCue(false, "a", 500, lyric())?.text)
        assertNull(notificationLyricCue(true, null, 500, lyric())?.text)
        assertNull(notificationLyricCue(true, "a", 500, null)?.text)
        assertNull(notificationLyricCue(true, "a", 500, lyric().copy(lines = emptyList()))?.text)
    }

    @Test
    fun staleLyricsCannotCrossTrackBoundary() {
        assertNull(notificationLyricCue(true, "b", 500, lyric("a"))?.text)
        assertEquals("第一句", notificationLyricCue(true, "b", 500, lyric("b"))?.text)
    }

    @Test
    fun identicalCachedLyricsRemainValidForEachTrack() {
        for (uid in listOf("a", "b", "a")) {
            assertEquals("纯音乐，请欣赏", notificationLyricCue(true, uid, 500, lyric(uid, "纯音乐，请欣赏"))?.text)
        }
    }

    @Test
    fun usesForegroundIntervalAndSchedulesBoundariesAtPlaybackSpeed() {
        val lyric = lyric().copy(lines = listOf(
            LyricLine(0, "和声", endMs = 70, isBackground = true),
            LyricLine(100, "短句", endMs = 180),
            LyricLine(400, "末句", endMs = 600),
        ))
        val timeline = LyricTimeline(lyric.lines)
        fun cue(timeMs: Long) = checkNotNull(notificationLyricCue(true, "a", timeMs, lyric, timeline))

        assertNull(cue(0).text)
        assertEquals(70L, cue(0).nextBoundaryMs)
        assertEquals(50L, lyricBoundaryDelayMs(100L, 0L, 2f))
        assertEquals("短句", cue(100).text)
        assertEquals(40L, lyricBoundaryDelayMs(checkNotNull(cue(100).nextBoundaryMs), 100, 2f))
        assertNull(cue(180).text)
        assertEquals(400L, cue(180).nextBoundaryMs)
        assertEquals("末句", cue(400).text)
        assertNull(cue(600).text)
        assertNull(cue(600).nextBoundaryMs)
        assertEquals("短句", cue(120).text)
    }
}
