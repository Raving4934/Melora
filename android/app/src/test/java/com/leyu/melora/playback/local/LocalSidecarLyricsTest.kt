package com.leyu.melora.playback.local

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalSidecarLyricsTest {
    @Test fun platformTimingsNormalizeToTheSameTimeline() = runBlocking {
        val inputs = listOf(
            "[1200,900]<0,350,0>开<450,400,0>始",
            "[1200,900](1200,350,0)开(1650,400,0)始",
            "[1200,900]开(1200,350)始(1650,400)",
        )
        for (input in inputs) {
            val line = firstReadableLyrics(listOf("doc")) { "[offset:100]\n$input".byteInputStream() }!!.single()
            assertEquals("开始", line.text)
            assertEquals(1100L, line.startMs)
            assertEquals(listOf(1100L, 1550L), line.words.map { it.startMs })
            assertEquals(listOf(1450L, 1950L), line.words.map { it.endMs })
        }
    }

    @Test fun qrcXmlRestoresLineBoundariesAndEscapedCharacters() = runBlocking {
        val xml = """<?xml version="1.0"?><QrcInfos><LyricInfo><Lyric_1 LyricContent="[1000,700]A&amp;B(1000,700)
            [2100,800]第二行(2100,800)" /></LyricInfo></QrcInfos>"""
        val rows = firstReadableLyrics(listOf("xml")) { xml.byteInputStream() }!!
        assertEquals(listOf("A&B", "第二行"), rows.map { it.text })
        assertEquals(listOf(1700L, 2900L), rows.map { it.endMs })
    }

    @Test fun invalidWordRowsAndBinaryFilesDoNotHideOrdinaryLrc() = runBlocking {
        val lines = firstReadableLyrics(LYRIC_EXTENSIONS) { ext ->
            when (ext) {
                "yrc" -> "[1000,800](bad,300,0)无效"
                "qrc" -> "[0,500]无效(1,200)尾"
                "krc" -> "krc1\n[00:00]无效"
                "lrc" -> "[00:00]普通歌词"
                else -> null
            }?.byteInputStream()
        }
        assertEquals("普通歌词", lines!!.single().text)
    }

    @Test fun ttmlStopsBeforeLrcAndKeepsWordTiming() = runBlocking {
        val opened = mutableListOf<String>()
        val lines = firstReadableLyrics(LYRIC_EXTENSIONS) { id ->
            opened += id
            """<tt><body><div><p begin="1s" end="3s"><span begin="1s" end="2s">你</span><span begin="2s" end="3s">好</span></p></div></body></tt>""".byteInputStream()
        }
        assertEquals(listOf("ttml"), opened)
        assertEquals(listOf(1000L, 2000L), lines!!.single().words.map { it.startMs })
    }

    @Test fun missingDeniedMalformedAndOversizeLyricsFallBack() = runBlocking {
        val lines = firstReadableLyrics(listOf("gone", "denied", "bad", "huge", "lrc")) {
            when (it) {
                "gone" -> throw IOException()
                "denied" -> throw SecurityException()
                "bad" -> "没有时间轴".byteInputStream()
                "huge" -> ("[00:01]超限" + " ".repeat(2 * 1024 * 1024)).byteInputStream()
                else -> "[00:01]原文".byteInputStream(charset("GB18030"))
            }
        }
        assertEquals("原文", lines!!.single().text)
        assertNull(firstReadableLyrics(LYRIC_EXTENSIONS) { null })
    }

    @Test fun unicodeBomAndCancellationArePreserved() {
        for (encoding in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val lines = runBlocking {
                firstReadableLyrics(listOf("lrc")) { "\uFEFF[00:02]双语".byteInputStream(encoding) }
            }
            assertEquals("双语", lines!!.single().text)
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { firstReadableLyrics(LYRIC_EXTENSIONS) { throw CancellationException() } }
        }
    }
}
