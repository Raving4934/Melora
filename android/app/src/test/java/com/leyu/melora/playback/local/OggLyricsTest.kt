package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OggLyricsTest {
    private val vorbisHead = "\u0001vorbis".toByteArray() + ByteArray(23)
    private val opusHead = "OpusHead".toByteArray() + ByteArray(11)
    private val lrc = "[00:01.000]第一句"

    @Test
    fun readsVorbisLyricsWhenTheCommentAndSetupShareAPage() {
        val comment = commentPacket("\u0003vorbis", "UNSYNCED LYRICS=$lrc") + byteArrayOf(1)
        val setup = "\u0005vorbis".toByteArray()
        val first = page(vorbisHead, sequence = 0, flags = 2)
        val second = page(comment + setup, sequence = 1, laces = intArrayOf(comment.size, setup.size))

        assertEquals(EmbeddedLyrics(plain = lrc), embedded(first + second))
    }

    @Test
    fun rejoinsOpusCommentAcrossPagesAndIgnoresTheOtherLogicalStream() {
        val ttml = "<tt><body><div><p begin=\"1s\">第一句</p></div></body></tt>"
        val comment = commentPacket("OpusTags", "DESCRIPTION=${"x".repeat(270)}", "lyrics=$lrc", "lyrics_ttml=$ttml")
        val first = page(opusHead, sequence = 0, flags = 2)
        val otherFirst = page(vorbisHead, sequence = 0, flags = 2, serial = 36)
        val otherComment = commentPacket("\u0003vorbis", "LYRICS=[00:05.00]另一曲") + byteArrayOf(1)
        val otherSecond = page(otherComment, sequence = 1, serial = 36)
        val start = page(comment.copyOfRange(0, 255), sequence = 1)
        val end = page(comment.copyOfRange(255, comment.size), sequence = 2, flags = 1)

        assertEquals(EmbeddedLyrics(lrc, ttml), embedded(first + otherFirst + start + otherSecond + end))
    }

    @Test
    fun usesZeroLengthLaceToEndAnExactMultipleOf255Bytes() {
        val packet = commentPacket("OpusTags", "LYRICS=$lrc").copyOf(255)
        val start = page(opusHead, sequence = 0, flags = 2) + page(packet, sequence = 1)
        val end = page(ByteArray(0), sequence = 2, flags = 1)

        assertNull(embedded(start))
        assertEquals(EmbeddedLyrics(plain = lrc), embedded(start + end))
    }

    @Test
    fun rejectsTruncationPageGapsAndContinuationWithoutAStart() {
        val comment = commentPacket("OpusTags", "LYRICS=$lrc")
        val first = page(opusHead, sequence = 0, flags = 2)
        val second = page(comment, sequence = 1)

        assertNull(embedded(first + second.copyOf(second.lastIndex)))
        assertNull(embedded(first + page(comment, sequence = 2)))
        assertNull(embedded(first + page(comment, sequence = 1, flags = 1)))
        assertNull(embedded(page(ByteArray(19), sequence = 0, flags = 2) + second))
    }

    @Test
    fun stopsReadingAtTheCommentPage() {
        val comment = commentPacket("OpusTags", "LYRICS=$lrc")
        val audio = page(ByteArray(27), sequence = 2, flags = 4)
        val bytes = page(opusHead, sequence = 0, flags = 2) + page(comment, sequence = 1) + audio

        bytes.inputStream().use {
            assertEquals(EmbeddedLyrics(plain = lrc), readOggLyrics(it))
            assertEquals(audio.size, it.available())
        }
    }

    private fun embedded(bytes: ByteArray): EmbeddedLyrics? =
        bytes.inputStream().use(LocalTagReader::readEmbeddedLyrics)

    private fun commentPacket(signature: String, vararg fields: String): ByteArray =
        ByteArrayOutputStream().apply {
            write(signature.toByteArray())
            val vendor = "Melora".toByteArray()
            write(littleEndian(vendor.size))
            write(vendor)
            write(littleEndian(fields.size))
            fields.forEach { field ->
                val bytes = field.toByteArray()
                write(littleEndian(bytes.size))
                write(bytes)
            }
        }.toByteArray()

    private fun littleEndian(value: Int) =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun page(
        payload: ByteArray,
        sequence: Int,
        flags: Int = 0,
        serial: Int = 12,
        laces: IntArray = intArrayOf(payload.size),
    ): ByteArray {
        require(laces.all { it in 0..255 } && laces.sum() == payload.size)
        return ByteBuffer.allocate(27 + laces.size + payload.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OggS".toByteArray())
            put(0)
            put(flags.toByte())
            putLong(0)
            putInt(serial)
            putInt(sequence)
            putInt(0)
            put(laces.size.toByte())
            laces.forEach { put(it.toByte()) }
            put(payload)
        }.array()
    }
}
