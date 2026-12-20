package com.leyu.melora.ui.local

import com.leyu.melora.playback.LyricParser
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.toEditorLrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMetadataSearchTest {
    @Test
    fun retrievedLyricRetainsAlignedWordTimingAndPrimaryText() {
        val plain = "[00:01.000]你好\n[00:02.000]原句"
        val words = "[00:01.000]<00:01.100>你<00:01.230>好<00:01.390>\n" +
            "[00:02.000]<00:02.000>另一<00:02.100>版<00:02.300>"

        val draft = OnlineLyric(lyric = plain, lxlyric = words).toEditorLrc()
        val parsed = LyricParser.parse(draft)

        assertEquals(listOf("你好", "原句"), parsed.map { it.text })
        assertEquals(listOf(1100L, 1230L), parsed.first().words.map { it.startMs })
        assertEquals(1390L, parsed.first().words.last().endMs)
        assertTrue(parsed.last().words.isEmpty())
    }

    @Test
    fun editorKeepsPausesBetweenTimedWords() {
        val draft = OnlineLyric(lyric = "[00:01.000]你好", lxlyric = "[00:01.000]<0,130>你<380,240>好").toEditorLrc()
        val words = LyricParser.parse(draft).single().words
        assertEquals(listOf(1000L, 1380L), words.map { it.startMs })
        assertEquals(listOf(1130L, 1620L), words.map { it.endMs })
    }

    @Test
    fun duplicateTimestampsAndUntimedTextKeepTheirLineBreaks() {
        val twoLines = "[00:01.000]第一句\n[00:01.000]第二句"
        assertEquals(twoLines, OnlineLyric(lyric = twoLines).toEditorLrc())
        val plain = "第一句\n第二句"
        assertEquals(plain, OnlineLyric(lyric = plain).toEditorLrc())
    }
}
