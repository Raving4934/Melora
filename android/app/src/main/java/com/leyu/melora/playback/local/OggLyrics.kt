package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val MAX_OGG_HEADER_PAGES = 256
internal const val MAX_OGG_COMMENT_BYTES = 8 * 1024 * 1024
internal const val OGG_PAGE_CONTINUED = 0x01
internal const val OGG_PAGE_FIRST = 0x02
internal const val OGG_PAGE_LAST = 0x04
internal const val OGG_SEGMENT_LIMIT = 255
internal const val OGG_PAGE_HEADER_BYTES = 27
internal const val OGG_PAGE_MAGIC = 0x5367674f
internal const val OGG_MAX_PAGE_BYTES = OGG_PAGE_HEADER_BYTES + OGG_SEGMENT_LIMIT + OGG_SEGMENT_LIMIT * OGG_SEGMENT_LIMIT

internal enum class OggAudioCodec(identification: String, private val minimumIdSize: Int, comment: String) {
    Vorbis("\u0001vorbis", 30, "\u0003vorbis"),
    Opus("OpusHead", 19, "OpusTags");

    private val idPrefix = identification.toByteArray(Charsets.US_ASCII)
    val commentPrefix = comment.toByteArray(Charsets.US_ASCII)

    fun identifies(page: OggPage, part: OggPacketPart): Boolean =
        part.complete && part.byteCount >= minimumIdSize && page.payloadStartsWith(idPrefix, part.byteCount)
}

internal data class OggPacketPart(val endSegment: Int, val byteCount: Int, val complete: Boolean)

/** Ogg 页的头、分段表和数据共用一个固定大小的缓冲区。 */
internal class OggPage {
    val bytes = ByteArray(OGG_MAX_PAGE_BYTES)
    private val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var size = 0
        private set
    val flags: Int get() = bytes[5].toInt() and 0xff
    val first: Boolean get() = flags and OGG_PAGE_FIRST != 0
    val continued: Boolean get() = flags and OGG_PAGE_CONTINUED != 0
    val last: Boolean get() = flags and OGG_PAGE_LAST != 0
    val granule: Long get() = fields.getLong(6)
    val serial: Int get() = fields.getInt(14)
    val sequence: Int get() = fields.getInt(18)
    val checksum: Int get() = fields.getInt(22)
    val segmentCount: Int get() = bytes[26].toInt() and 0xff
    val payloadOffset: Int get() = OGG_PAGE_HEADER_BYTES + segmentCount

    fun read(input: DataInputStream): Boolean {
        val firstByte = input.read()
        if (firstByte < 0) return false
        bytes[0] = firstByte.toByte()
        input.readFully(bytes, 1, OGG_PAGE_HEADER_BYTES - 1)
        if (fields.getInt(0) != OGG_PAGE_MAGIC || bytes[4].toInt() != 0) return false
        val count = segmentCount
        input.readFully(bytes, OGG_PAGE_HEADER_BYTES, count)
        val bodySize = (0 until count).sumOf(::segmentSize)
        input.readFully(bytes, payloadOffset, bodySize)
        size = payloadOffset + bodySize
        return true
    }

    fun segmentSize(index: Int): Int = bytes[OGG_PAGE_HEADER_BYTES + index].toInt() and 0xff

    fun packetPart(startSegment: Int = 0): OggPacketPart {
        var length = 0
        for (index in startSegment until segmentCount) {
            val segmentSize = segmentSize(index)
            length += segmentSize
            if (segmentSize < OGG_SEGMENT_LIMIT) return OggPacketPart(index + 1, length, true)
        }
        return OggPacketPart(segmentCount, length, false)
    }

    fun payloadStartsWith(prefix: ByteArray, byteCount: Int, startByte: Int = 0): Boolean =
        byteCount >= prefix.size && prefix.indices.all { bytes[payloadOffset + startByte + it] == prefix[it] }
}

/** 只读取首个 Vorbis 或 Opus 逻辑流的注释包，支持同一包跨页。 */
internal fun readOggLyrics(input: InputStream): EmbeddedLyrics? {
    val stream = DataInputStream(input)
    val page = OggPage()
    val comment = ByteArrayOutputStream()
    var codec: OggAudioCodec? = null
    var serialNumber = 0
    var nextSequence = 0
    try {
        repeat(MAX_OGG_HEADER_PAGES) {
            if (!page.read(stream)) return null
            val signature = codec?.commentPrefix
            // 每个逻辑流的识别包都在起始页，多路流的起始页排在数据页之前。
            val part = page.packetPart()
            if (signature == null) {
                if (!page.first) return null
                if (page.continued) return@repeat
                codec = OggAudioCodec.entries.firstOrNull { it.identifies(page, part) }
                serialNumber = page.serial
                nextSequence = page.sequence + 1
                return@repeat
            }
            if (page.serial != serialNumber) return@repeat
            if (page.first || page.sequence != nextSequence || page.continued != (comment.size() > 0)) return null
            nextSequence = page.sequence + 1

            val offset = if (page.continued) {
                0
            } else {
                if (!page.payloadStartsWith(signature, part.byteCount)) return null
                signature.size
            }
            val size = part.byteCount - offset
            if (comment.size() + size > MAX_OGG_COMMENT_BYTES) return null
            comment.write(page.bytes, page.payloadOffset + offset, size)
            if (part.complete) {
                return LocalTagReader.readVorbisComment(comment.toByteArray()).takeUnless { it.isBlank }
            }
            if (page.last) return null
        }
    } catch (_: EOFException) {
        return null
    }
    return null
}
