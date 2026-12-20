package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.Id3Writer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Id3ContainerLyricsTest {
    @get:Rule val files = TemporaryFolder()

    private val old = EmbeddedLyrics("[00:00.10]旧歌词", "<tt><body><div><p begin=\"0.1s\">旧歌词</p></div></body></tt>")
    private val new = EmbeddedLyrics("[00:00.10]新歌词", "<tt><body><div><p begin=\"0.1s\">新歌词</p></div></body></tt>")
    private val otherFrames = frame("TIT2", byteArrayOf(0) + "Title".toByteArray()) +
        frame("PRIV", "melora.test".toByteArray() + byteArrayOf(0, 5, 2))
    private val wavFormat = wavChunk("fmt ", little(16)
        .putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8).array())
    private val wavAudio = wavChunk("data", ByteArray(1_027) { it.toByte() })
    private val wavExtra = wavChunk("bext", byteArrayOf(7, 9, 6))

    @Test
    fun wavAudioDigestKeepsTrackOfAudioBlocksAfterChangingTags() {
        val silence = wavChunk("slnt", little(4).putInt(12).array())
        val wavl = wavChunk("LIST", "wavl".toByteArray() + silence + wavChunk("data", byteArrayOf(5, 1, 3)))
        val prefix = 12 + wavFormat.size + wavAudio.size + wavExtra.size
        val source = files.newFile("before.wav").apply { writeBytes(wav(wavFormat, wavAudio, wavExtra, wavl)) }
        val written = files.newFile("after.wav")
        val digest = source.audioDigest(".wav")
        writeWavLyrics(source, written, new)
        assertArrayEquals(digest, written.audioDigest(".wav"))

        val bytes = written.readBytes()
        bytes[prefix + 8 + 4 + silence.size + 8] = 7
        written.writeBytes(bytes)
        assertFalse(digest.contentEquals(written.audioDigest(".wav")))
    }

    @Test
    fun dsfAudioDigestExcludesTagOffsetButDetectsAlteredAudio() {
        val source = files.newFile("before.dsf").apply { writeBytes(dsf()) }
        val written = files.newFile("after.dsf")
        val digest = source.audioDigest(".dsf")
        writeDsfLyrics(source, written, new)
        assertArrayEquals(digest, written.audioDigest(".dsf"))

        val bytes = written.readBytes()
        bytes[28 + 52 + 12 + 101] = 0
        written.writeBytes(bytes)
        assertFalse(digest.contentEquals(written.audioDigest(".dsf")))
    }

    @Test
    fun appendsWavId3AfterExistingBlocksAndKeepsOddChunkPadding() {
        val source = wav(wavFormat, wavAudio, wavExtra)
        assertNull(read(source, ::readWavLyrics))

        val result = rewrite(source, new, ::writeWavLyrics)

        assertArrayEquals(source.copyOfRange(8, source.size), result.copyOfRange(8, source.size))
        assertEquals(result.size - 8, little(result).getInt(4))
        assertEquals("id3 ", String(result, source.size, 4, Charsets.US_ASCII))
        assertEquals(new, read(result, ::readWavLyrics))
    }

    @Test
    fun reusesPaddedWavId3SlotAndClearsOldTtml() {
        val tag = Id3Writer.rewriteLyrics(id3(), old, minimumBytes = 1024)
        val id3Start = 12 + wavFormat.size
        val audioStart = id3Start + 8 + tag.size
        val source = wav(wavFormat, wavChunk("ID3 ", tag), wavAudio, wavExtra)
        assertEquals(old, read(source, ::readWavLyrics))

        val lyric = EmbeddedLyrics(plain = new.plain)
        val result = rewrite(source, lyric, ::writeWavLyrics)

        assertEquals(source.size, result.size)
        assertEquals("ID3 ", String(result, id3Start, 4, Charsets.US_ASCII))
        assertEquals(tag.size, little(result).getInt(id3Start + 4))
        assertArrayEquals(source.copyOfRange(audioStart, source.size), result.copyOfRange(audioStart, result.size))
        assertPreservedFrames(result, id3Start + 8)
        assertEquals(lyric, read(result, ::readWavLyrics))
        assertArrayEquals(result, rewrite(result, lyric, ::writeWavLyrics))
    }

    @Test
    fun outgrowingAnInteriorWavTagKeepsAllOtherBlockOffsets() {
        val oldTag = Id3Writer.rewriteLyrics(id3(), old)
        val oldSlot = wavChunk("id3 ", oldTag)
        val tagStart = 12 + wavFormat.size
        val audioStart = tagStart + oldSlot.size
        val source = wav(wavFormat, oldSlot, wavAudio, wavExtra)
        val lyric = new.copy(plain = new.plain + "字".repeat(500))

        val result = rewrite(source, lyric, ::writeWavLyrics)

        assertEquals("JUNK", String(result, tagStart, 4, Charsets.US_ASCII))
        assertTrue(result.copyOfRange(tagStart + 8, audioStart).all { it == 0.toByte() })
        assertArrayEquals(source.copyOfRange(audioStart, source.size), result.copyOfRange(audioStart, source.size))
        assertPreservedFrames(result, source.size + 8)
        assertEquals(lyric, read(result, ::readWavLyrics))
    }

    @Test
    fun extendsFinalWavId3SlotWithoutAddingJunk() {
        val prefix = wav(wavFormat, wavAudio, wavExtra)
        val source = wav(wavFormat, wavAudio, wavExtra, wavChunk("ID3 ", id3()))
        val result = rewrite(source, new, ::writeWavLyrics)

        assertEquals("ID3 ", String(result, prefix.size, 4, Charsets.US_ASCII))
        assertArrayEquals(prefix.copyOfRange(8, prefix.size), result.copyOfRange(8, prefix.size))
        assertEquals(result.size, prefix.size + 8 + wordAligned(little(result).getInt(prefix.size + 4)))
        assertPreservedFrames(result, prefix.size + 8)
        assertEquals(new, read(result, ::readWavLyrics))
    }

    @Test
    fun setsDsfLengthAndMetadataPointerAndPreservesAudioAndFormat() {
        val source = dsf()
        assertNull(read(source, ::readDsfLyrics))
        val result = rewrite(source, new, ::writeDsfLyrics)

        assertEquals(result.size.toLong(), little(result).getLong(12))
        assertEquals(source.size.toLong(), little(result).getLong(20))
        assertArrayEquals(source.copyOfRange(28, source.size), result.copyOfRange(28, source.size))
        assertEquals(new, read(result, ::readDsfLyrics))
    }

    @Test
    fun rewritesDsfV24WithFooterAndPreservesExistingTagOffsetAndOtherFrames() {
        val tag = Id3Writer.rewriteLyrics(id3(major = 4), old).apply { this[5] = 0x10 }
        val footer = tag.copyOf(10).apply { "3DI".toByteArray().copyInto(this) }
        val source = dsf(tag + footer, beforeTag = byteArrayOf(9, 0, 5))
        val tagOffset = little(source).getLong(20).toInt()
        assertEquals(old, read(source, ::readDsfLyrics))

        val lyric = EmbeddedLyrics(plain = new.plain)
        val result = rewrite(source, lyric, ::writeDsfLyrics)
        assertEquals(tagOffset.toLong(), little(result).getLong(20))
        assertEquals(result.size.toLong(), little(result).getLong(12))
        assertArrayEquals(source.copyOfRange(28, tagOffset), result.copyOfRange(28, tagOffset))
        assertPreservedFrames(result, tagOffset)
        assertEquals(lyric, read(result, ::readDsfLyrics))
    }

    @Test
    fun readsId3AtAnOffsetPastTheWav32BitLimit() {
        val tag = Id3Writer.rewriteLyrics(id3(), new)
        val dataOffset = 80L
        val metadataOffset = 0x1_0000_0080L
        val end = metadataOffset + tag.size
        val headers = dsf().copyOf(92)
        little(headers).putLong(12, end).putLong(20, metadataOffset).putLong(84, metadataOffset - dataOffset)
        SegmentedChannel(end, mapOf(0L to headers, metadataOffset to tag)).use { channel ->
            assertEquals(new, readDsfLyrics(channel))
            assertTrue(channel.isOpen)
        }
    }

    @Test
    fun rejectsDamagedOrAmbiguousWavAndDsfWithoutChangingEitherFile() {
        val tag = wavChunk("id3 ", id3())
        val ordinaryWav = wav(wavFormat, wavAudio)
        assertRejected(ordinaryWav.copyOf(ordinaryWav.size - 1), ::writeWavLyrics)
        assertRejected(wav(wavFormat, tag, wavAudio, tag), ::writeWavLyrics)
        assertRejected(wav(wavFormat, wavAudio, wavChunk("id3 ", id3() + byteArrayOf(1))), ::writeWavLyrics)
        val badPadding = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, 4, 0, 0, 0, 1)
        assertRejected(wav(wavFormat, wavAudio, wavChunk("id3 ", badPadding)), ::writeWavLyrics)
        assertRejected(ordinaryWav.copyOf().apply { "RF64".toByteArray().copyInto(this) }, ::writeWavLyrics)
        assertRejected(dsf(id3()).apply { little(this).putLong(20, 92) }, ::writeDsfLyrics)
        val extraDsf = dsf(id3() + byteArrayOf(1))
        assertRejected(extraDsf, ::writeDsfLyrics)
        assertNull(read(dsf(id3()).apply { little(this).putLong(12, 8) }, ::readDsfLyrics))
    }

    private fun assertPreservedFrames(bytes: ByteArray, tagOffset: Int) {
        assertArrayEquals(otherFrames, bytes.copyOfRange(tagOffset + 10, tagOffset + 10 + otherFrames.size))
    }

    private fun rewrite(bytes: ByteArray, lyric: EmbeddedLyrics, write: (File, File, EmbeddedLyrics) -> Unit): ByteArray {
        val source = files.newFile().apply { writeBytes(bytes) }
        val output = files.newFile()
        write(source, output, lyric)
        assertArrayEquals(bytes, source.readBytes())
        return output.readBytes()
    }

    private fun assertRejected(bytes: ByteArray, write: (File, File, EmbeddedLyrics) -> Unit) {
        val source = files.newFile().apply { writeBytes(bytes) }
        val untouched = "before".toByteArray()
        val output = files.newFile().apply { writeBytes(untouched) }
        assertThrows(IllegalArgumentException::class.java) { write(source, output, new) }
        assertArrayEquals(bytes, source.readBytes())
        assertArrayEquals(untouched, output.readBytes())
    }

    private fun read(bytes: ByteArray, read: (SeekableByteChannel) -> EmbeddedLyrics?): EmbeddedLyrics? =
        files.newFile().apply { writeBytes(bytes) }.inputStream().channel.use {
            read(it).also { _ -> assertTrue(it.isOpen) }
        }

    private fun wav(vararg chunks: ByteArray): ByteArray {
        val riffSize = 4 + chunks.sumOf { it.size }
        val buffer = little(8 + riffSize).put("RIFF".toByteArray()).putInt(riffSize).put("WAVE".toByteArray())
        chunks.forEach { buffer.put(it) }
        return buffer.array()
    }

    private fun wavChunk(id: String, payload: ByteArray): ByteArray =
        little(8 + wordAligned(payload.size)).put(id.toByteArray()).putInt(payload.size).put(payload).array()

    private fun dsf(tag: ByteArray = ByteArray(0), beforeTag: ByteArray = ByteArray(0)): ByteArray {
        val audio = ByteArray(4096) { 0x69 }
        val metadata = 28 + 52 + 12 + audio.size + beforeTag.size
        return little(metadata + tag.size)
            .put("DSD ".toByteArray()).putLong(28).putLong((metadata + tag.size).toLong())
            .putLong(if (tag.isEmpty()) 0L else metadata.toLong())
            .put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(1).putInt(1).putInt(2_822_400)
            .putInt(1).putLong(audio.size * 8L).putInt(4096).putInt(0)
            .put("data".toByteArray()).putLong(12 + audio.size.toLong()).put(audio).put(beforeTag).put(tag).array()
    }

    private fun id3(major: Int = 3): ByteArray =
        "ID3".toByteArray() + byteArrayOf(major.toByte(), 0, 0, 0, 0, 0, otherFrames.size.toByte()) + otherFrames

    private fun frame(id: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(10 + payload.size).put(id.toByteArray()).putInt(payload.size).putShort(0).put(payload).array()

    private class SegmentedChannel(private val length: Long, private val segments: Map<Long, ByteArray>) : SeekableByteChannel {
        private var offset = 0L
        private var open = true

        override fun size() = length
        override fun position() = offset
        override fun position(newPosition: Long): SeekableByteChannel = apply { offset = newPosition }
        override fun isOpen() = open
        override fun close() { open = false }
        override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()
        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

        override fun read(dst: ByteBuffer): Int {
            val (start, bytes) = segments.entries.first { offset in it.key until it.key + it.value.size }
            val index = (offset - start).toInt()
            val count = minOf(dst.remaining(), bytes.size - index)
            dst.put(bytes, index, count)
            offset += count
            return count
        }
    }

    private fun wordAligned(size: Int): Int = size + (size and 1)
    private fun little(size: Int): ByteBuffer = little(ByteArray(size))
    private fun little(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}
