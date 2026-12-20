package com.leyu.melora.playback.local

import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CueSheetTest {
    private val disc = LocalSong("doc_abc", "content://music/23", "原盘", "歌手", "", 140000L,
        10000000, "audio/flac", 44100, 900000, 15, 15, folder = "Music")
    private val text = """
        REM GENRE Jazz
        PERFORMER "组合"
        TITLE "专辑"
        FILE "Disc 01.flac" WAVE
          TRACK 01 AUDIO
            TITLE "第一首"
            INDEX 01 00:00:00
          TRACK 02 AUDIO
            TITLE "第二首"
            PERFORMER "独唱"
            INDEX 00 00:59:10
            INDEX 01 01:00:15
    """.trimIndent()
    private val files = mapOf("disc 01.flac" to disc)

    @Test fun usesIndexOnePreservesFileIdentityAndSeparatesTracks() {
        val tracks = parseCueSheet(text, files)!!.values.single()
        assertEquals(listOf("第一首", "第二首"), tracks.map { it.title })
        assertEquals(listOf("组合", "独唱"), tracks.map { it.artist })
        assertEquals(listOf(60200L, 79800L), tracks.map { it.durationMs })
        assertEquals(2, tracks.distinctBy { it.id }.size)
        assertEquals(CueTrack(1, 0, 60200), tracks.first().cue)
        assertEquals(CueTrack(2, 60200, null), tracks.last().cue)
        for (song in tracks) {
            assertEquals("专辑", song.album)
            assertEquals(disc.uri, song.uri)
            assertEquals(song, LocalSong.fromJson(song.toJson()))
            assertEquals(song.cue, CueTrack.fromJson(song.toOnlineSong().raw))
            assertFalse(shouldFillLocalInfo(song))
            assertNull(song.tagExtension())
        }
        val changed = parseCueSheet(text.replace("01:00:15", "01:10:00"), files)!!.values.single()
        assertEquals(tracks.map { it.id }, changed.map { it.id })
        assertFalse(tracks[0].sameFileVersion(changed[0]))
        assertEquals(changed[0], mergeScannedSong(changed[0], tracks[0], tracks[0]))
        assertNull(LocalSong.fromJson(tracks[0].toJson().apply { remove("cue") }))
    }

    @Test fun supportsMultipleFilesAndRestartsTheClock() {
        val two = text + "\nFILE B.ape WAVE\n TRACK 03 AUDIO\n INDEX 01 00:00:00"
        val expanded = parseCueSheet(two, files + ("b.ape" to disc.copy(id = "other", uri = "file:///B.ape")))!!
        assertEquals(2, expanded.size)
        val last = expanded.getValue("b.ape").single()
        assertEquals(CueTrack(3, 0, null), last.cue)
        assertEquals(disc.durationMs, last.durationMs)
        assertNull(parseCueSheet(two, files))
    }

    @Test fun rejectsBrokenOrAmbiguousBoundariesAndUnknownReferences() {
        for (invalid in listOf(
            text.replace("01:00:15", "00:00:00"), text.replace("01:00:15", "01:00:75"),
            text.replace("01:00:15", "02:20:00"), text.replace("INDEX 01 01:00:15", "INDEX 00 01:00:15"),
            text.replace("02 AUDIO", "01 AUDIO"), text.replace("01 AUDIO", "01 MODE1/2352"),
            text.replace("Disc 01", "../Disc 01"), text + "\nINDEX 01 01:02:00",
        )) assertNull(invalid, parseCueSheet(invalid, files))
    }

    @Test fun fallsBackToWholeDiscOnAmbiguityOrBadSheetAndHandlesOldEncodings() = runBlocking {
        val songs = listOf(disc)
        val names = listOf("Disc 01.FLAC")
        for (codec in listOf(Charsets.UTF_8, Charsets.UTF_16, charset("GB18030"))) {
            val tracks = expandCueSheets(songs, names, listOf("1")) { text.byteInputStream(codec) }
            assertEquals("第二首", tracks.last().title)
        }
        assertEquals(songs, expandCueSheets(songs, names, listOf("1", "2")) { text.byteInputStream() })
        assertEquals(songs, expandCueSheets(songs, names, listOf("1")) { throw SecurityException() })
        assertEquals(songs, expandCueSheets(songs, names, listOf("1")) { "bad".byteInputStream() })
        assertEquals(songs + songs, expandCueSheets(songs + songs, names + names, listOf("1")) { text.byteInputStream() })
    }

    @Test fun lyricsAreRelativeToEachTrackIncludingWordTiming() {
        val lines = listOf(
            LyricLine(900, "前"), LyricLine(1000, "歌词", endMs = 2300, translation = "译文",
                words = listOf(LyricWord("歌", 1100, 1600), LyricWord("词", 1600, 2300))),
            LyricLine(2000, "后"),
        )
        val clip = CueTrack(2, 1000, 2000)
        val row = clip.relativeLyrics(lines).single()
        assertEquals(0L, row.startMs)
        assertEquals(1000L, row.endMs)
        assertEquals("译文", row.translation)
        assertEquals(listOf(LyricWord("歌", 100, 600), LyricWord("词", 600, 1000)), row.words)
        assertEquals(1000L, lines[1].startMs)
        assertEquals("后", CueTrack(3, 2000, null).relativeLyrics(lines).single().text)
    }
}
