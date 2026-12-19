package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OggLyricWriterTest {
    @get:Rule val files = TemporaryFolder()
    private val vorbisId = "\u0001vorbis".toByteArray() + ByteArray(23)
    private val opusId = "OpusHead".toByteArray() + ByteArray(11)
    private val unrelated = listOf("ARTIST=歌手", "CUSTOM=保留", "CUSTOM=保留第二条")
    private val oldLyrics = listOf("Lyrics=旧", "unsynced lyrics=旧", "UNSYNCEDLYRICS=旧", "lyrics_ttml=<tt/>")
    private val replacement = EmbeddedLyrics("[00:01.000]新歌词", "<tt><body><div><p begin=\"1s\">新歌词</p></div></body></tt>")
    private val audio = ByteArray(280) { (it * 3).toByte() }

    @Test
    fun growsVorbisCommentAndPreservesSetupAndAudioPacketsAcrossPages() {
        val setup = "\u0005vorbis".toByteArray() + ByteArray(280) { (it * 5).toByte() }
        val oldComment = comment("\u0003vorbis", unrelated + oldLyrics, byteArrayOf(1))
        val secondAudio = byteArrayOf(4, 5, 6)
        val source = page(vorbisId, 0, flags = 2) +
            page(oldComment + setup.copyOf(255), 1, lacing = intArrayOf(oldComment.size, 255)) +
            page(setup.copyOfRange(255, setup.size), 2, flags = 1) +
            page(audio.copyOf(255), 3, granule = -1, lacing = intArrayOf(255)) +
            page(audio.copyOfRange(255, audio.size) + secondAudio, 4, flags = 5, granule = 1234, lacing = intArrayOf(25, 3))
        val lyric = replacement.copy(plain = replacement.plain + "字".repeat(22_000))

        val rewritten = rewrite(source, lyric)
        val pages = verifiedPages(rewritten)
        val packets = packets(pages)

        assertEquals(lyric, embeddedLyrics(rewritten))
        assertEquals(5, packets.size)
        assertArrayEquals(vorbisId, packets[0])
        assertArrayEquals(comment("\u0003vorbis", unrelated + lyricFields(lyric), byteArrayOf(1)), packets[1])
        assertArrayEquals(setup, packets[2])
        assertArrayEquals(audio, packets[3])
        assertArrayEquals(secondAudio, packets[4])
        assertEquals(listOf(-1L, 1234L), pages.takeLast(2).map { it.granule })
        assertEquals(listOf(0, 5), pages.takeLast(2).map { it.flags })
        assertEquals(-1L, pages[3].granule) // 从注释页分离出来的 setup 仍需跨页。
    }

    @Test
    fun shrinksOpusCommentAndPreservesSuffixAndRepeatedComments() {
        val suffix = byteArrayOf(1, 33, 14)
        val longComment = comment("OpusTags", unrelated + oldLyrics + "LYRICS=${"x".repeat(70_000)}", suffix)
        val source = page(opusId, 0, flags = 2) +
            page(longComment.copyOf(65_025), 1, granule = -1, lacing = IntArray(255) { 255 }) +
            page(longComment.copyOfRange(65_025, longComment.size), 2, flags = 1) +
            page(audio, 3, flags = 4, granule = 6789)
        val lyric = EmbeddedLyrics(plain = replacement.plain)

        val rewritten = rewrite(source, lyric)
        val pages = verifiedPages(rewritten)
        val packets = packets(pages)

        assertEquals(3, pages.size)
        assertEquals(lyric, embeddedLyrics(rewritten))
        assertArrayEquals(opusId, packets[0])
        assertArrayEquals(comment("OpusTags", unrelated + lyricFields(lyric), suffix), packets[1])
        assertArrayEquals(audio, packets[2])
        assertEquals(6789L, pages.last().granule)
        assertArrayEquals(rewritten, rewrite(rewritten, lyric))
    }

    @Test
    fun outputsZeroLengthTerminatorOnItsOwnPageWhenCommentFillsAllLaces() {
        val source = page(opusId, 0, flags = 2) + page(comment("OpusTags", unrelated), 1) + page(audio, 2, flags = 4)
        val base = comment("OpusTags", unrelated + lyricFields(replacement)).size
        val lyric = replacement.copy(plain = replacement.plain + "x".repeat(65_025 - base))
        val rewritten = rewrite(source, lyric)
        val pages = verifiedPages(rewritten)

        assertEquals(4, pages.size)
        assertEquals(listOf(0), pages[2].lacing)
        assertEquals(1, pages[2].flags)
        assertEquals(0L, pages[2].granule)
        assertEquals(lyric, embeddedLyrics(rewritten))
        assertArrayEquals(audio, packets(pages).last())
    }

    @Test
    fun rejectsBadChecksumsMixedLogicalStreamsAndMissingEndPages() {
        val header = page(opusId, 0, flags = 2)
        val comments = page(comment("OpusTags", unrelated), 1)
        val audioPage = page(audio, 2, flags = 4)
        val source = header + comments + audioPage
        val badChecksum = source.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }

        assertRejected(badChecksum)
        assertRejected(source + source)
        assertRejected(header + page(comment("OpusTags", unrelated), 1, serial = 7) + audioPage)
        assertRejected(header + comments + page(audio, 2))
    }

    private fun rewrite(bytes: ByteArray, lyric: EmbeddedLyrics): ByteArray {
        val source = files.newFile().apply { writeBytes(bytes) }
        val target = files.newFile()
        writeOggLyrics(source, target, lyric)
        assertArrayEquals(bytes, source.readBytes())
        return target.readBytes()
    }

    private fun assertRejected(bytes: ByteArray) {
        val source = files.newFile().apply { writeBytes(bytes) }
        val target = files.newFile()
        assertThrows(IllegalArgumentException::class.java) { writeOggLyrics(source, target, replacement) }
        assertArrayEquals(bytes, source.readBytes())
    }

    private fun embeddedLyrics(bytes: ByteArray) =
        bytes.inputStream().use(LocalTagReader::readEmbeddedLyrics)

    private data class Page(val flags: Int, val granule: Long, val lacing: List<Int>, val payload: ByteArray)

    private fun verifiedPages(bytes: ByteArray): List<Page> = buildList {
        DataInputStream(bytes.inputStream()).use { input ->
            val page = OggPage()
            while (input.available() > 0) {
                assertTrue(page.read(input))
                assertEquals(size, page.sequence)
                assertEquals(checksum(page.bytes, page.size), page.checksum)
                add(Page(page.flags, page.granule, (0 until page.segmentCount).map(page::segmentSize),
                    page.bytes.copyOfRange(page.payloadOffset, page.size)))
            }
        }
    }

    private fun packets(pages: List<Page>): List<ByteArray> = buildList {
        val packet = ByteArrayOutputStream()
        pages.forEach { page ->
            var offset = 0
            page.lacing.forEach { size ->
                packet.write(page.payload, offset, size)
                offset += size
                if (size < 255) {
                    add(packet.toByteArray())
                    packet.reset()
                }
            }
        }
        assertEquals(0, packet.size())
    }

    private fun lyricFields(lyric: EmbeddedLyrics): List<String> = buildList {
        if (lyric.plain.isNotBlank()) add("LYRICS=${lyric.plain}")
        if (lyric.ttml.isNotBlank()) add("LYRICS_TTML=${lyric.ttml}")
    }

    private fun comment(prefix: String, entries: List<String>, suffix: ByteArray = byteArrayOf()): ByteArray =
        ByteArrayOutputStream().apply {
            val vendor = "测试封装器".toByteArray()
            write(prefix.toByteArray())
            write(littleEndian(vendor.size))
            write(vendor)
            write(littleEndian(entries.size))
            entries.forEach {
                val field = it.toByteArray()
                write(littleEndian(field.size))
                write(field)
            }
            write(suffix)
        }.toByteArray()

    private fun littleEndian(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun page(
        payload: ByteArray,
        sequence: Int,
        flags: Int = 0,
        granule: Long = 0,
        serial: Int = 12,
        lacing: IntArray = IntArray(payload.size / 255 + 1) { index ->
            if (index == payload.size / 255) payload.size % 255 else 255
        },
    ): ByteArray {
        require(lacing.all { it in 0..255 } && lacing.sum() == payload.size)
        val buffer = ByteBuffer.allocate(27 + lacing.size + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("OggS".toByteArray())
        buffer.put(0)
        buffer.put(flags.toByte())
        buffer.putLong(granule)
        buffer.putInt(serial)
        buffer.putInt(sequence)
        buffer.putInt(0)
        buffer.put(lacing.size.toByte())
        lacing.forEach { buffer.put(it.toByte()) }
        buffer.put(payload)
        buffer.putInt(22, checksum(buffer.array(), buffer.capacity()))
        return buffer.array()
    }

    private fun checksum(bytes: ByteArray, size: Int): Int {
        var value = 0
        for (index in 0 until size) {
            val byte = if (index in 22..25) 0 else bytes[index].toInt() and 0xff
            value = value xor (byte shl 24)
            repeat(8) {
                val needsPolynomial = value < 0
                value = value shl 1
                if (needsPolynomial) value = value xor 0x04c11db7
            }
        }
        return value
    }
}
