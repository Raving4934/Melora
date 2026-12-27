package com.leyu.melora.playback

import com.leyu.melora.playback.local.FlacRead
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.local.patchDsfTags
import com.leyu.melora.playback.local.patchWavTags
import com.leyu.melora.playback.local.readContainerTags
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalAudioTagPatchTest {
    @get:Rule val files = TemporaryFolder()

    private val picture = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aXygAAAAASUVORK5CYII=",
    )
    private val mp3Audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 7, 6, 5, 4)
    private val flacAudio = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 5, 4, 3, 2, 1, 0)

    @Test fun frontCoverSkipsLargeTextAndStopsAtTheDeclaredTagBoundary() {
        val bytes = picture + ByteArray(2048) { it.toByte() }
        fun syncSafe(n: Int) = ByteArray(4) { ((n ushr (21 - 7 * it)) and 127).toByte() }
        for (version in 3..4) {
            fun frame(id: String, body: ByteArray): ByteArray {
                val size = if (version == 4) syncSafe(body.size) else ByteBuffer.allocate(4).putInt(body.size).array()
                return id.toByteArray() + size + byteArrayOf(0, 0) + body
            }
            fun tag(body: ByteArray) = "ID3".toByteArray() + byteArrayOf(version.toByte(), 0, 0) + syncSafe(body.size) + body
            val text = frame("USLT", ByteArray(32 * 1024))
            fun image(type: Int) = frame("APIC", byteArrayOf(0) + "image/png".toByteArray() +
                byteArrayOf(0, type.toByte(), 0) + bytes)
            fun cover(data: ByteArray) = data.inputStream().buffered().use(Id3Writer::readFrontCover)
            assertArrayEquals(bytes, cover(tag(text + image(3)) + mp3Audio))
            assertNull(cover(tag(text) + image(3)))
            assertNull(cover(tag(image(4))))
            assertNull(cover(tag(image(3).copyOf(64))))
            assertNull(cover(tag(image(3)).apply { this[5] = 0x40 }))
        }
    }

    @Test fun mp3TagPatchClearsRequestedFieldsAndTheirLegacyValues() {
        val original = files.newFile("song.mp3")
        val legacy = ByteArray(128).apply {
            "TAG".toByteArray().copyInto(this)
            "Old Title".toByteArray().copyInto(this, 3)
            "Old Artist".toByteArray().copyInto(this, 33)
            "Old Album".toByteArray().copyInto(this, 63)
            "1980".toByteArray().copyInto(this, 93)
            "Keep comment".toByteArray().copyInto(this, 97)
        }
        val id3 = Id3Writer.rewriteTags(null, LocalTagPatch(
            title = "原题", artist = "原歌手", album = "原专辑", year = 1980, cover = picture,
        ))
        val rich = EmbeddedLyrics("[00:01.00]旧词", "<tt>旧时间轴</tt>")
        val old = Id3Writer.rewriteLyrics(id3, rich)
        original.writeBytes(old + mp3Audio + legacy)
        patchMp3Tags(original, LocalTagPatch(title = "新题", artist = "", year = 0, lyrics = "", cover = ByteArray(0)))

        val written = original.readBytes()
        val tagEnd = 10 + (6..9).fold(0) { length, i -> (length shl 7) or written[i].toInt() }
        val read = Id3Writer.readTags(written.copyOf(tagEnd))
        assertEquals("新题", read.title)
        assertNull(read.artist)
        assertEquals("原专辑", read.album)
        assertNull(read.year)
        assertNull(read.cover)
        assertNull(LocalTagReader.embeddedLyricsFromBytes(written))
        assertArrayEquals(mp3Audio, written.copyOfRange(tagEnd, written.size - 128))
        assertArrayEquals(legacy.copyOfRange(63, 93), written.copyOfRange(written.size - 65, written.size - 35))
        assertArrayEquals(legacy.copyOfRange(97, 128), written.takeLast(31).toByteArray())
        assertTrue(written.copyOfRange(written.size - 125, written.size - 65).all { it == 0.toByte() })
        assertTrue(written.copyOfRange(written.size - 35, written.size - 31).all { it == 0.toByte() })
    }

    @Test fun writesMp3WithoutAnExistingId3TagAndRejectsInvalidAudioPrefix() {
        val original = files.newFile("new.mp3").apply { writeBytes(mp3Audio) }
        patchMp3Tags(original, LocalTagPatch(year = 1850))
        val bytes = original.readBytes()
        assertEquals(1850, Id3Writer.readTags(bytes.copyOf(bytes.size - mp3Audio.size)).year)
        assertArrayEquals(mp3Audio, bytes.takeLast(mp3Audio.size).toByteArray())

        val malformed = bytes.copyOf().apply { this[size - mp3Audio.size] = 0 }
        original.writeBytes(malformed)
        assertThrows(IllegalArgumentException::class.java) { patchMp3Tags(original, LocalTagPatch(title = "破损")) }
        assertArrayEquals(malformed, original.readBytes())
    }

    @Test fun flacCoverReadsOnlyThroughFrontPictureAndSurvivesInvalidPredecessors() {
        val header = "fLaC".encodeToByteArray() + flacBlock(0, ByteArray(34))
        val front = FlacMetadataWriter.buildPicture(picture)
        val back = FlacMetadataWriter.buildPicture(byteArrayOf(1, 2)).apply { this[3] = 4 }
        val trailing = flacBlock(128 or 1, ByteArray(256))
        for (invalid in listOf(ByteArray(6), front.copyOf(35),
            front.clone().apply { this[4] = -1 }, front.clone().apply { this[8] = 0 },
            front.clone().apply { this[17] = -1 }, front.dropLast(1).toByteArray())) {
            val stream = (header + flacBlock(6, invalid) + flacBlock(6, back) +
                flacBlock(6, front) + trailing).inputStream()
            assertArrayEquals(picture, LocalTagReader.readFlac(stream, FlacRead.COVER)?.tags?.cover)
            assertEquals(trailing.size, stream.available())
        }
        assertArrayEquals(byteArrayOf(1, 2), LocalTagReader.readFlac(
            (header + flacBlock(134, back)).inputStream(), FlacRead.COVER)?.tags?.cover)
        val truncated = (header + flacBlock(134, front)).dropLast(1).toByteArray()
        assertNull(LocalTagReader.readFlac(truncated.inputStream(), FlacRead.COVER))
    }

    @Test fun flacKeepsLyricsBeforeCorruptionButOnlyAcceptsCompleteTagTables() {
        val broken = vorbisComment("TITLE=忽略", " UNSYNCED LYRICS = 第一行\n第二=行", "ARTIST=x").dropLast(1).toByteArray()
        val valid = vorbisComment("TITLE= ", " title = 曲目\t名 ", "TITLE=忽略", "DATE=错误", "DATE=2024", "YEAR=2019",
            "LYRICS=忽略", "lyrics_ttml=<tt/>")
        val header = "fLaC".encodeToByteArray()
        val partial = requireNotNull(LocalTagReader.readFlac((header + flacBlock(132, broken)).inputStream(), FlacRead.TAGS))
        assertFalse(partial.hasComments)
        assertNull(partial.tags.title)
        assertEquals(" 第一行\n第二=行", partial.lyrics?.plain)
        val file = header + flacBlock(4, broken) + flacBlock(132, valid)
        val result = requireNotNull(LocalTagReader.readFlac(file.inputStream(), FlacRead.TAGS))
        assertTrue(result.hasComments)
        assertEquals(" 曲目\t名 ", result.tags.title)
        assertEquals(2019, result.tags.year)
        assertEquals(EmbeddedLyrics(" 第一行\n第二=行", "<tt/>"), result.lyrics)
    }

    @Test fun flacLyricsSurviveExcessCommentsAndUseUtf8KeysIndependentlyOfAsciiTags() {
        val fields = Array(10_001) { if (it == 10_000) "\u3000LYRICS\u3000=末条" else "" }
        val file = "fLaC".encodeToByteArray() + flacBlock(132, vorbisComment(*fields))
        val result = requireNotNull(LocalTagReader.readFlac(file.inputStream(), FlacRead.TAGS))
        assertFalse(result.hasComments)
        assertEquals("末条", result.lyrics?.plain)
        val invalid = vorbisComment("\u3000TITLE=忽略", "ARTIST=x").apply { this[lastIndex] = -1 }
        val tags = LocalTagReader.readFlac(("fLaC".encodeToByteArray() + flacBlock(132, invalid)).inputStream(), FlacRead.TAGS)?.tags
        assertNull(tags?.title)
        assertEquals("\uFFFD", tags?.artist)
    }

    @Test fun flacCoverRetainsCommentFallbackWithoutLoadingTextOrLyrics() {
        val comment = vorbisComment("TITLE=title", "LYRICS=lyrics",
            "COVERART=" + java.util.Base64.getEncoder().encodeToString(picture))
        val file = "fLaC".encodeToByteArray() + flacBlock(132, comment)
        val result = requireNotNull(LocalTagReader.readFlac(file.inputStream(), FlacRead.COVER))
        assertArrayEquals(picture, result.tags.cover)
        assertNull(result.tags.title)
        assertNull(result.lyrics)
    }

    @Test fun flacPatchPreservesOtherBlocksAndClearsRemovedCommentsAndPicture() {
        val original = files.newFile("song.flac")
        val comment = vorbisComment("ARTIST=旧歌手", "album=不改", "YEAR=2017", "GENRE=保留", "LYRICS_TTML=<tt>旧</tt>")
        val application = flacBlock(2, "test-other".encodeToByteArray())
        val streamInfo = flacBlock(0, ByteArray(34))
        original.writeBytes(
            "fLaC".encodeToByteArray() + streamInfo + application + flacBlock(4, comment) +
                flacBlock(6 or 128, FlacMetadataWriter.buildPicture(picture)) + flacAudio,
        )
        patchFlacTags(original, LocalTagPatch(artist = "", year = 1850, lyrics = "新词", cover = ByteArray(0)))
        val written = original.readBytes()
        val metadata = written.decodeToString()
        assertFalse(metadata.contains("ARTIST="))
        assertFalse(metadata.contains("YEAR="))
        assertFalse(metadata.contains("image/png"))
        assertTrue(metadata.contains("DATE=1850"))
        assertTrue(metadata.contains("album=不改"))
        assertTrue(metadata.contains("GENRE=保留"))
        assertArrayEquals(streamInfo + application, written.copyOfRange(4, 4 + streamInfo.size + application.size))
        assertEquals(EmbeddedLyrics(plain = "新词"), LocalTagReader.embeddedLyricsFromBytes(written))
        assertArrayEquals(flacAudio, written.takeLast(flacAudio.size).toByteArray())
    }

    @Test fun flacSingleUnknownPngIsReplacedAsFrontCoverAndCanBeRemoved() {
        val original = files.newFile("unknown.flac")
        val stream = flacBlock(0, ByteArray(34))
        val legacy = FlacMetadataWriter.buildPicture(picture).apply { fill(-1, 0, 4) }
        val bytes = "fLaC".encodeToByteArray() + stream + flacBlock(6 or 128, legacy) + flacAudio
        original.writeBytes(bytes)
        patchFlacTags(original, LocalTagPatch(cover = picture))
        assertArrayEquals("fLaC".encodeToByteArray() + stream +
            flacBlock(6 or 128, FlacMetadataWriter.buildPicture(picture)) + flacAudio, original.readBytes())
        original.writeBytes(bytes)
        patchFlacTags(original, LocalTagPatch(cover = byteArrayOf()))
        assertArrayEquals("fLaC".encodeToByteArray() + flacBlock(128, ByteArray(34)) + flacAudio, original.readBytes())
    }

    @Test fun flacUnknownMalformedAndBackCoverAreNotOverwritten() {
        val file = files.newFile("protected.flac")
        val legacy = FlacMetadataWriter.buildPicture(picture).apply { fill(-1, 0, 4) }
        for (block in listOf(
            legacy.copyOf(legacy.size - 1),
            legacy.copyOf().apply { this[size - picture.size] = 0 },
            legacy.copyOf().apply { ByteBuffer.wrap(this).putInt(4) },
        )) {
            val original = "fLaC".encodeToByteArray() + flacBlock(0, ByteArray(34)) +
                flacBlock(6 or 128, block) + flacAudio
            file.writeBytes(original)
            assertThrows(IllegalArgumentException::class.java) {
                patchFlacTags(file, LocalTagPatch(year = 2020, cover = picture))
            }
            assertArrayEquals(original, file.readBytes())
            patchFlacTags(file, LocalTagPatch(year = 2020))
            val suffix = flacBlock(6 or 128, block) + flacAudio
            assertArrayEquals(suffix, file.readBytes().takeLast(suffix.size).toByteArray())
        }
    }

    @Test fun editingCoverRejectsMultiplePicturesWithoutChangingTheFile() {
        val original = files.newFile("many.flac")
        val front = FlacMetadataWriter.buildPicture(picture)
        val back = front.copyOf().apply { this[3] = 4 }
        val bytes = "fLaC".encodeToByteArray() + flacBlock(0, ByteArray(34)) +
            flacBlock(6, front) + flacBlock(6 or 128, back) + flacAudio
        original.writeBytes(bytes)
        assertThrows(IllegalArgumentException::class.java) {
            patchFlacTags(original, LocalTagPatch(cover = ByteArray(0)))
        }
        assertArrayEquals(bytes, original.readBytes())
    }

    @Test fun wavReadsLegacyInfoAndReplacesOnlyConflictingFieldsWithoutMovingAudio() {
        val format = riffChunk("fmt ", little(16)
            .putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8).array())
        val audio = riffChunk("data", ByteArray(511) { it.toByte() })
        val comment = riffChunk("ICMT", "Keep this comment\u0000".encodeToByteArray())
        val info = riffChunk("LIST", "INFO".encodeToByteArray() +
            riffChunk("INAM", "Legacy title\u0000".encodeToByteArray()) +
            riffChunk("IART", "Legacy artist\u0000".encodeToByteArray()) + comment)
        val raw = little(12).put("RIFF".encodeToByteArray()).putInt(4 + format.size + info.size + audio.size)
            .put("WAVE".encodeToByteArray()).array() + format + info + audio
        val file = files.newFile("edit.wav").apply { writeBytes(raw) }
        fun read() = file.inputStream().channel.use { readContainerTags(it, ".wav")!! }
        assertEquals("Legacy title", read().title)
        assertEquals("Legacy artist", read().artist)

        patchWavTags(file, LocalTagPatch(title = "新标题", artist = "", album = "新专辑", year = 2110,
            lyrics = "[00:01.00]新词", cover = picture))
        val edited = file.readBytes()
        val audioStart = 12 + format.size + info.size
        assertArrayEquals(audio, edited.copyOfRange(audioStart, audioStart + audio.size))
        assertArrayEquals(comment, edited.copyOfRange(audioStart - comment.size, audioStart))
        assertFalse(edited.decodeToString().contains("Legacy title"))
        assertEquals("新标题", read().title)
        assertEquals("新专辑", read().album)
        assertEquals(2110, read().year)
        assertNull(read().artist)
        assertArrayEquals(picture, read().cover)
        assertEquals(EmbeddedLyrics("[00:01.00]新词"), file.inputStream().use(LocalTagReader::readEmbeddedLyrics))
    }

    @Test fun dsfTagPatchPreservesAudioAndRemovesOnlySelectedFields() {
        val audio = ByteArray(4096) { 0x69 }
        val tagOffset = 28 + 52 + 12 + audio.size
        val tag = Id3Writer.rewriteTags(null, LocalTagPatch(
            title = "原题", artist = "保留", album = "原专辑", year = 2170, lyrics = "原词", cover = picture,
        ))
        val raw = little(tagOffset + tag.size)
            .put("DSD ".encodeToByteArray()).putLong(28).putLong((tagOffset + tag.size).toLong()).putLong(tagOffset.toLong())
            .put("fmt ".encodeToByteArray()).putLong(52).putInt(1).putInt(0).putInt(1).putInt(1).putInt(2_822_400)
            .putInt(1).putLong(audio.size * 8L).putInt(4096).putInt(0)
            .put("data".encodeToByteArray()).putLong(12L + audio.size).put(audio).put(tag).array()
        val file = files.newFile("edit.dsf").apply { writeBytes(raw) }
        patchDsfTags(file, LocalTagPatch(album = "", year = 0, lyrics = "", cover = ByteArray(0)))
        val edited = file.readBytes()
        assertEquals(edited.size.toLong(), ByteBuffer.wrap(edited).order(ByteOrder.LITTLE_ENDIAN).getLong(12))
        assertArrayEquals(raw.copyOfRange(28, tagOffset), edited.copyOfRange(28, tagOffset))
        val stored = file.inputStream().channel.use { readContainerTags(it, ".dsf")!! }
        assertEquals("原题", stored.title)
        assertEquals("保留", stored.artist)
        assertNull(stored.album)
        assertNull(stored.year)
        assertNull(stored.cover)
        assertNull(file.inputStream().use(LocalTagReader::readEmbeddedLyrics))
    }

    private fun vorbisComment(vararg commentEntries: String): ByteArray =
        little(4 + 4 + 4 + commentEntries.sumOf { 4 + it.encodeToByteArray().size })
            .putInt(4).put("test".encodeToByteArray()).putInt(commentEntries.size).apply {
                commentEntries.forEach { text ->
                    val bytes = text.encodeToByteArray()
                    putInt(bytes.size).put(bytes)
                }
            }.array()

    private fun flacBlock(type: Int, bytes: ByteArray): ByteArray =
        ByteBuffer.allocate(4 + bytes.size).putInt((type shl 24) or bytes.size).put(bytes).array()

    private fun riffChunk(id: String, bytes: ByteArray): ByteArray =
        little(8 + bytes.size + (bytes.size and 1)).put(id.encodeToByteArray()).putInt(bytes.size).put(bytes).array()

    private fun little(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
