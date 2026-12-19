package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.charset.Charset

/** 读取 iTunes 歌词标签，媒体数据和其它元数据按 box 长度跳过。 */
internal fun readMp4Lyrics(input: InputStream): EmbeddedLyrics? = Mp4LyricReader(input).read()

private class Mp4LyricReader(input: InputStream) {
    private val input = DataInputStream(input)
    private var position = 0L
    private var boxCount = 0
    private var lyricBytesLeft = 8 * 1024 * 1024
    private var plain = ""
    private var ttml = ""

    fun read(): EmbeddedLyrics? {
        try {
            forEachBox(Long.MAX_VALUE) { type, end ->
                if (type == "moov") {
                    readMovie(end)
                    return lyrics()
                }
            }
        } catch (_: EOFException) {
            // 截断前已完整读到的歌词仍可用。
        }
        return lyrics()
    }

    private fun lyrics(): EmbeddedLyrics? = EmbeddedLyrics(plain, ttml).takeUnless { it.isBlank }

    private fun readMovie(end: Long) {
        forEachBox(end) { type, boxEnd ->
            when (type) {
                "udta" -> forEachBox(boxEnd) { childType, childEnd ->
                    if (childType == "meta") readMetadata(childEnd)
                }
                "meta" -> readMetadata(boxEnd)
            }
        }
    }

    private fun readMetadata(end: Long) {
        if (end - position < 4) return
        skipTo(position + 4) // meta 的版本与标志。
        forEachBox(end) { type, boxEnd ->
            if (type == "ilst") readItems(boxEnd)
        }
    }

    private fun readItems(end: Long) {
        forEachBox(end) { type, boxEnd ->
            when (type) {
                "\u00a9lyr" -> if (plain.isBlank()) plain = readLyricsItem(boxEnd).orEmpty()
                "----" -> if (ttml.isBlank()) ttml = readFreeformTtml(boxEnd).orEmpty()
            }
            if (plain.isNotBlank() && ttml.isNotBlank()) return
        }
    }

    private fun readLyricsItem(end: Long): String? {
        forEachBox(end) { type, boxEnd ->
            if (type == "data") readTextData(boxEnd)?.let { return it }
        }
        return null
    }

    private fun readFreeformTtml(end: Long): String? {
        var matchingName = false
        var value: String? = null
        forEachBox(end) { type, boxEnd ->
            when (type) {
                "name" -> {
                    val nameSize = boxEnd - position - 4
                    if (nameSize !in 1L..128L) return null
                    skipTo(position + 4)
                    val name = readString(nameSize.toInt(), Charsets.UTF_8).trimEnd('\u0000')
                    if (!name.equals(EmbeddedLyrics.TTML_FIELD, ignoreCase = true)) return null
                    matchingName = true
                }
                "data" -> if (value == null) value = readTextData(boxEnd)
            }
            if (matchingName && value != null) return value
        }
        return null
    }

    private fun readTextData(end: Long): String? {
        val textSize = end - position - 8
        if (textSize <= 0 || textSize > lyricBytesLeft) return null
        val charset = when (readInt()) {
            1 -> Charsets.UTF_8
            2 -> Charsets.UTF_16
            else -> return null
        }
        skipTo(position + 4) // locale
        lyricBytesLeft -= textSize.toInt()
        return readString(textSize.toInt(), charset).trimEnd('\u0000').takeIf { it.isNotBlank() }
    }

    private inline fun forEachBox(parentEnd: Long, visit: (type: String, end: Long) -> Unit) {
        while (parentEnd - position >= 8 && boxCount++ < 4096) {
            val start = position
            val size32 = readInt().toLong() and 0xFFFF_FFFFL
            val type = readString(4, Charsets.ISO_8859_1)
            val size = when (size32) {
                0L -> parentEnd - start
                1L -> {
                    if (parentEnd - position < 8) return
                    input.readLong().also { position += 8 }
                }
                else -> size32
            }
            if (size < position - start || size > parentEnd - start) return
            val end = start + size
            visit(type, end)
            if (end == Long.MAX_VALUE) return
            skipTo(end)
        }
    }

    private fun readInt(): Int = input.readInt().also { position += 4 }

    private fun readString(size: Int, charset: Charset): String {
        val bytes = ByteArray(size)
        input.readFully(bytes)
        position += size
        return String(bytes, charset)
    }

    private fun skipTo(end: Long) {
        while (position < end) {
            val skipped = input.skip(end - position)
            if (skipped > 0) {
                position += skipped
            } else {
                input.readByte()
                position++
            }
        }
    }
}
