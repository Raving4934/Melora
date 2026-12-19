package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Mp4LyricWriterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fileType = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A ".toByteArray())
    private val audio = box("mdat", byteArrayOf(1, 14, 76, 3, 7, 5, 4, 90))
    private val oldLyric = "[00:01.00]旧词"
    private val newLyric = "[00:01.00]新词"
    private val newTtml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="1s">新词</p></div></body></tt>"""

    @Test
    fun replacesAllLyricsWhilePreservingOtherItemsInTerminalMovie() {
        val media = fileType + audio
        val title = box("\u00a9nam", textData("曲名"))
        val cover = box("covr", box("data", int32(14) + int32(0) + byteArrayOf(7, 32, 0, 23)))
        val otherFreeform = freeform("CATALOGNUMBER", "5678")
        val original = media + movie(title + cover + otherFreeform +
            box("\u00a9lyr", textData(oldLyric)) + box("\u00a9lyr", textData(oldLyric)) +
            freeform("LYRICS_TTML", "<tt>stale-words</tt>") + freeform("lyrics_ttml", "<tt>stale-duplicate</tt>"))
        val source = folder.newFile("source.m4a").apply { writeBytes(original) }
        val target = folder.newFile("target.m4a")

        writeMp4Lyrics(source, target, EmbeddedLyrics(plain = newLyric))

        val rewritten = target.readBytes()
        assertArrayEquals(original, source.readBytes())
        assertArrayEquals(media, rewritten.copyOfRange(0, media.size))
        for (item in listOf(title, cover, otherFreeform)) {
            assertTrue(rewritten.hasBytes(item))
        }
        assertFalse(rewritten.hasBytes(oldLyric.toByteArray()))
        assertFalse(rewritten.hasBytes("stale-words".toByteArray()))
        assertFalse(rewritten.hasBytes("stale-duplicate".toByteArray()))
        assertEquals(EmbeddedLyrics(plain = newLyric), readLyrics(target))
    }

    @Test
    fun movesFrontMovieOnceWithoutMovingAudioOrRetainingOldLyrics() {
        val frontMovie = movie(box("\u00a9lyr", textData(oldLyric)))
        val audioOffset = fileType.size + frontMovie.size
        val source = folder.newFile("front.m4a").apply { writeBytes(fileType + frontMovie + audio) }
        val firstWrite = folder.newFile("edited.m4a")
        val secondWrite = folder.newFile("edited-twice.m4a")
        val lyric = EmbeddedLyrics(newLyric, newTtml)

        writeMp4Lyrics(source, firstWrite, lyric)
        writeMp4Lyrics(firstWrite, secondWrite, lyric)

        val rewritten = firstWrite.readBytes()
        assertEquals("free", rewritten.copyOfRange(fileType.size + 4, fileType.size + 8).decodeToString())
        assertArrayEquals(audio, rewritten.copyOfRange(audioOffset, audioOffset + audio.size))
        assertFalse(rewritten.hasBytes(oldLyric.toByteArray()))
        assertEquals(lyric, readLyrics(firstWrite))
        assertArrayEquals(rewritten, secondWrite.readBytes())
    }

    @Test
    fun growsFrontMovieIntoExistingPadding() {
        val frontMovie = movie(box("\u00a9lyr", textData(oldLyric)))
        val padding = box("free", ByteArray(512))
        val audioOffset = fileType.size + frontMovie.size + padding.size
        val source = folder.newFile("padded.m4a").apply { writeBytes(fileType + frontMovie + padding + audio) }
        val target = folder.newFile("edited.m4a")
        val lyrics = EmbeddedLyrics(newLyric, newTtml)

        writeMp4Lyrics(source, target, lyrics)

        val rewritten = target.readBytes()
        assertEquals(source.length(), target.length())
        assertEquals("moov", rewritten.copyOfRange(fileType.size + 4, fileType.size + 8).decodeToString())
        assertArrayEquals(audio, rewritten.copyOfRange(audioOffset, audioOffset + audio.size))
        assertEquals(lyrics, readLyrics(target))
    }

    @Test
    fun createsAnItunesMetadataContainerWhenMissing() {
        val source = folder.newFile("untagged.m4a").apply {
            writeBytes(fileType + audio + box("moov", box("mvhd", ByteArray(100))))
        }
        val target = folder.newFile("tagged.m4a")

        writeMp4Lyrics(source, target, EmbeddedLyrics(plain = newLyric))

        assertEquals(EmbeddedLyrics(plain = newLyric), readLyrics(target))
    }

    @Test
    fun replacesExistingItunesLyricsWhenTheHandlerIsMissing() {
        val metadata = box("meta", int32(0) + box("ilst", box("\u00a9lyr", textData(oldLyric))))
        val source = folder.newFile("no-handler.m4a").apply {
            writeBytes(fileType + audio + box("moov", box("udta", metadata)))
        }
        val target = folder.newFile("edited.m4a")

        writeMp4Lyrics(source, target, EmbeddedLyrics(plain = newLyric))

        assertEquals(EmbeddedLyrics(plain = newLyric), readLyrics(target))
        assertTrue(target.readBytes().hasBytes("hdlr".toByteArray()))
    }

    @Test
    fun declinesGrowingFrontMovieWhenFinalMediaBoxExtendsToEnd() {
        val mediaToEnd = audio.copyOf().apply { int32(0).copyInto(this) }
        val original = fileType + movie(ByteArray(0)) + mediaToEnd
        val source = folder.newFile("open-ended.m4a").apply { writeBytes(original) }
        val target = folder.newFile("untouched.m4a").apply { writeText("预存内容") }

        assertThrows(IllegalArgumentException::class.java) {
            writeMp4Lyrics(source, target, EmbeddedLyrics(newLyric, newTtml))
        }

        assertArrayEquals(original, source.readBytes())
        assertEquals("预存内容", target.readText())
    }

    private fun readLyrics(file: File): EmbeddedLyrics? = file.inputStream().buffered().use(::readMp4Lyrics)

    private fun movie(items: ByteArray): ByteArray {
        val handler = box("hdlr", ByteArray(8) + "mdirappl".toByteArray() + ByteArray(9))
        return box("moov", box("udta", box("meta", int32(0) + handler + box("ilst", items))))
    }

    private fun freeform(name: String, value: String): ByteArray = box("----",
        box("mean", int32(0) + "com.apple.iTunes".toByteArray()) + box("name", int32(0) + name.toByteArray()) +
            textData(value),
    )

    private fun textData(text: String): ByteArray = box("data", int32(1) + int32(0) + text.toByteArray())

    private fun box(type: String, content: ByteArray): ByteArray =
        int32(content.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + content

    private fun int32(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun ByteArray.hasBytes(expected: ByteArray): Boolean =
        toString(Charsets.ISO_8859_1).contains(expected.toString(Charsets.ISO_8859_1))
}
