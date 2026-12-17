package com.leyu.melora.playback

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SimulatedLyricsTest {
    private fun song(vararg lines: LyricLine) = PlayerLyric("a", "标题", "歌手", lines.toList(), "fixture")

    @Test fun plainLyricsStayUntimedByDefault() = runBlocking {
        assertFalse(MeloraSettings.simulateWordLyrics.value)
        val plain = song(LyricLine(0, "普通歌词"))
        assertSame(plain, flowOf(plain).forPlayback(UiTrack("a", "", "", ""), flowOf(3_000L)).first())
    }

    @Test fun mixedScriptsKeepOriginalOffsetsAndPunctuationPauses() {
        val text = "“我爱你，don't stop 🎵 𠮷野家！”"
        val line = song(LyricLine(1_000, text)).withSimulatedWords(5_000).lines.single()
        val words = line.displayWords
        assertEquals(text, words.joinToString("") { it.text })
        assertEquals(listOf("“我", "爱", "你，", "don't ", "stop 🎵 ", "𠮷", "野", "家！”"), words.map { it.text })
        assertEquals(1_000L, words.first().startMs)
        assertTrue(words.last().endMs < 5_000)
        assertTrue(words.all { it.endMs > it.startMs })
        assertTrue(words.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
        assertTrue(words[2].endMs < words[3].startMs)
        assertTrue(words.last().let { it.endMs - it.startMs } > words[1].let { it.endMs - it.startMs })
    }

    @Test fun fillsMissingLinesOnlyAndNeverExportsEstimatedTimings() {
        val real = LyricLine(0, "真的", words = listOf(LyricWord("真的", 0, 850)), endMs = 850)
        val plain = LyricLine(1_000, "我们的歌", translation = "Our song", romanization = "test")
        val raw = song(real, plain)
        val shown = raw.withSimulatedWords(4_000)
        assertSame(real, shown.lines.first())
        assertEquals(4, shown.lines.last().displayWords.size)
        assertEquals(plain, shown.lines.last().copy(simulatedWords = emptyList()))
        assertTrue(plain.displayWords.isEmpty())
        assertEquals(raw, decodePlayerLyric(encodePlayerLyric(shown)))
        assertEquals(EmbeddedLyrics.fromLines(raw.lines), EmbeddedLyrics.fromLines(shown.lines))
        assertEquals("", EmbeddedLyrics.fromLines(song(plain.copy(translation = null, romanization = null))
            .withSimulatedWords(4_000).lines)?.ttml)
    }

    @Test fun shortWindowsLongInterludesAndUnknownLastLineAreBounded() {
        val raw = song(LyricLine(0, "唱得太快"), LyricLine(100, "轻声唱"), LyricLine(22_000, "尾音"))
        val (short, middle, last) = raw.withSimulatedWords(0).lines
        assertTrue(short.displayWords.isEmpty())
        assertTrue(middle.displayWords.last().endMs in 101..5_100)
        assertTrue(last.displayWords.last().endMs in 22_001..27_000)
        assertNull(last.endMs)
        assertTrue(raw.withSimulatedWords(22_500).lines.last().displayWords.last().endMs < 22_500)
        assertTrue(song(LyricLine(10, "有句尾", endMs = 810)).withSimulatedWords(10_000)
            .lines.single().displayWords.last().endMs < 810)
    }

    @Test fun skipsCreditsBackgroundTranslationAndAmbiguousDuplicateLines() {
        val rows = listOf("标题 - 歌手", "作词：张三", "编曲 : 歌手", "Lyrics by A", "纯音乐，请欣赏",
            "出品人：张三", "出品厂牌：乐屿", "【未经许可不得翻唱】", "…🎵", "重叠\n同句", "a".repeat(513))
            .mapIndexed { i, text -> LyricLine(i * 2000L, text) }
        val raw = song(*rows.toTypedArray(), LyricLine(24_000, "", translation = "译文"),
            LyricLine(25_000, "和声", isBackground = true))
        assertSame(raw, raw.withSimulatedWords(30_000))
        assertEquals(3, song(LyricLine(0, "Music never stops")).withSimulatedWords(3_000).lines.single().displayWords.size)
    }

    @Test fun pausesSeekAndSameTimestampKeepRealMediaClock() {
        val line = song(LyricLine(1_000, "我的歌"), LyricLine(1_000, "和声", isBackground = true),
            LyricLine(3_000, "下一句")).withSimulatedWords(6_000).lines.first()
        val word = line.displayWords[1]
        assertEquals(1f, lyricWordProgress(word, 3_000), 0f)
        assertEquals(0f, lyricWordProgress(word, 1_000), 0f)
        assertEquals(.5f, lyricWordProgress(word, (word.startMs + word.endMs) / 2), .01f)
    }

    @Test fun switchAndEInkReuseTheOriginalLyricsWithoutReloading() = runBlocking {
        val enabled = MeloraSettings.simulateWordLyrics
        val ink = MeloraSettings.eInkMode
        val previous = enabled.value to ink.value
        val source = song(LyricLine(0, "原始歌词"))
        val updates = Channel<PlayerLyric?>(Channel.UNLIMITED)
        var loads = 0
        try {
            enabled.value = true
            ink.value = false
            val book = UiTrack("b", "章节", "", "", raw = JSONObject().put("isBookChapter", true))
            assertSame(source, flowOf(source).forPlayback(book, flowOf(3_000L)).first())
            val job = launch {
                flow { loads++; emit(source) }.forPlayback(UiTrack("a", "", "", ""), flowOf(3_000L))
                    .collect { updates.send(it) }
            }
            withTimeout(5_000L) {
                assertEquals(4, updates.receive()!!.lines.single().displayWords.size)
                enabled.value = false
                assertSame(source, updates.receive())
                enabled.value = true
                assertEquals(4, updates.receive()!!.lines.single().displayWords.size)
                ink.value = true
                assertSame(source, updates.receive())
                assertEquals(1, loads)
            }
            job.cancel()
        } finally {
            enabled.value = previous.first
            ink.value = previous.second
        }
    }
}
