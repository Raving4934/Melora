package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer

class Mp4LyricsTest {
    private val fileType = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A ".toByteArray())

    @Test
    fun readsItunesLyricsAfterSkippingAnExtendedMediaBox() {
        val audio = ByteArray(64 * 1024)
        val media = int32(1) + "mdat".toByteArray() +
            ByteBuffer.allocate(8).putLong(audio.size.toLong() + 16).array() + audio
        val plain = "[00:01.25]听见风"
        val movie = box("moov", box("udta", metadata(box("\u00a9lyr", data(plain)))))
        val input = object : ByteArrayInputStream(fileType + media + movie) {
            var skippedBytes = 0L

            override fun skip(count: Long): Long = super.skip(count).also { skippedBytes += it }
        }

        assertEquals(EmbeddedLyrics(plain = plain), readMp4Lyrics(input))
        assertTrue(input.skippedBytes >= audio.size)
    }

    @Test
    fun recognizesUtf16TtmlByFreeformNameAndKeepsOrdinaryLyricsForFallback() {
        val plain = "[00:01.00]风"
        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="1s">海</p></div></body></tt>"""
        val otherField = box("----", fullBox("name", "comment".toByteArray()) + data("不作为歌词"))
        val ttmlField = box("----", fullBox("mean", "com.apple.iTunes".toByteArray()) +
            fullBox("name", EmbeddedLyrics.TTML_FIELD.toByteArray()) +
            box("data", int32(2) + int32(0) + ttml.toByteArray(Charsets.UTF_16BE)))
        val movie = box("moov", metadata(otherField + box("\u00a9lyr", data(plain)) + ttmlField))

        val result = LocalTagReader.readEmbeddedLyrics(ByteArrayInputStream(fileType + movie))

        assertEquals(EmbeddedLyrics(plain, ttml), result)
        assertEquals("海", result?.parse()?.single()?.text)
    }

    @Test
    fun rejectsLyricsDataThatExtendsPastItsParentBox() {
        val lyricData = data("[00:01.00]边界")
        val truncatedItem = box("\u00a9lyr", lyricData.copyOf(8))
        // data 声明的歌词内容实际在其父 atom 外，不能从后续 box 中读出来。
        val movie = box("moov", box("udta", metadata(truncatedItem + lyricData.copyOfRange(8, lyricData.size))))

        assertNull(readMp4Lyrics(ByteArrayInputStream(fileType + movie)))
    }

    @Test
    fun ignoresTextInsideMediaAndTruncatedTags() {
        val fakeMetadata = metadata(box("\u00a9lyr", data("[00:01.00]音频负载")))
        val truncated = box("moov", fakeMetadata).dropLast(2).toByteArray()

        assertNull(readMp4Lyrics(ByteArrayInputStream(fileType + box("mdat", fakeMetadata) + truncated)))
    }

    private fun metadata(items: ByteArray): ByteArray =
        fullBox("meta", box("hdlr", ByteArray(24)) + box("ilst", items))

    private fun data(text: String): ByteArray = box("data", int32(1) + int32(0) + text.toByteArray())

    private fun fullBox(type: String, content: ByteArray): ByteArray = box(type, int32(0) + content)

    private fun box(type: String, content: ByteArray): ByteArray =
        int32(content.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + content

    private fun int32(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
}
