package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.decodeFlacPicture
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale

internal const val MAX_OGG_HEADER_PAGES = 256
internal const val MAX_OGG_COMMENT_BYTES = 8 * 1024 * 1024
internal const val OGG_PAGE_CONTINUED = 0x01
internal const val OGG_PAGE_FIRST = 0x02
internal const val OGG_PAGE_LAST = 0x04
internal const val OGG_SEGMENT_LIMIT = 255
internal const val OGG_PAGE_HEADER_BYTES = 27
internal const val OGG_PAGE_MAGIC = 0x5367674f
internal const val OGG_MAX_PAGE_BYTES = OGG_PAGE_HEADER_BYTES + OGG_SEGMENT_LIMIT + OGG_SEGMENT_LIMIT * OGG_SEGMENT_LIMIT
internal const val MAX_OGG_COMMENT_FIELDS = 10_000
internal const val OGG_PICTURE = "METADATA_BLOCK_PICTURE"

internal val oggLyricFields = setOf("LYRICS", EmbeddedLyrics.TTML_FIELD, "UNSYNCEDLYRICS", "UNSYNCED LYRICS")

internal data class OggCommentField(val start: Int, val end: Int, val name: String, val valueStart: Int) {
    fun valueIn(packet: ByteArray): String = String(packet, valueStart, end - valueStart, Charsets.UTF_8)
}

internal data class OggCommentTable(val vendorEnd: Int, val suffixStart: Int, val fields: List<OggCommentField>)

internal fun parseOggCommentTable(packet: ByteArray, prefixSize: Int): OggCommentTable {
    val buffer = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
    buffer.position(prefixSize)
    val fields = mutableListOf<OggCommentField>()
    val vendorEnd = buffer.visitVorbisFields(recoverLyrics = false) { start, separator, end, _ ->
        val name = if (separator == end) "" else
            String(packet, start, separator - start, Charsets.US_ASCII).trim().uppercase(Locale.ROOT)
        fields.add(OggCommentField(start - 4, end, name, minOf(separator + 1, end)))
    }
    return OggCommentTable(vendorEnd, buffer.position(), fields)
}

// 写入和基础标签必须有完整的表。歌词允许从损坏或超量的表中取出有效前缀。
private inline fun ByteBuffer.visitVorbisFields(
    recoverLyrics: Boolean,
    visit: (start: Int, separator: Int, end: Int, validCount: Boolean) -> Unit,
): Int {
    skipOggCommentField()
    val vendorEnd = position()
    require(remaining() >= 4) { "Ogg 注释数量缺失" }
    val count = int
    val valid = count <= minOf(MAX_OGG_COMMENT_FIELDS, remaining() / 4)
    require(count >= 0 && (valid || recoverLyrics)) { "Ogg 注释数量无效" }
    val packet = array()
    repeat(minOf(count, remaining() / 4)) {
        val start = position() + 4
        skipOggCommentField()
        val end = position()
        var separator = start
        while (separator < end && packet[separator] != '='.code.toByte()) separator++
        visit(start, separator, end, valid)
    }
    return if (valid) vendorEnd else -1
}

private fun ByteBuffer.skipOggCommentField() {
    require(remaining() >= 4) { "Ogg 注释字段长度缺失" }
    val size = int
    require(size in 0..remaining()) { "Ogg 注释字段长度无效" }
    position(position() + size)
}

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
internal fun readOggLyrics(input: InputStream): EmbeddedLyrics? =
    readOggComment(input)?.let { readVorbis(it, readTags = false, includeCover = false).lyrics }?.takeUnless { it.isBlank }

internal fun readOggTags(input: InputStream): LocalTagPatch? =
    readOggComment(input)?.let { readVorbis(it, readTags = true, includeCover = true, readLyrics = false).tags }

internal class VorbisMetadata(val tags: LocalTagPatch?, val lyrics: EmbeddedLyrics)

internal fun readVorbis(packet: ByteArray, readTags: Boolean, includeCover: Boolean, readLyrics: Boolean = true): VorbisMetadata {
    var plain = ""
    var ttml = ""
    val text = HashMap<String, String>()
    val pictures = mutableListOf<OggCommentField>()
    val valid = try {
        val buffer = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        buffer.visitVorbisFields(readLyrics) { start, separator, end, validCount ->
            if (start == end || (!readLyrics && separator == end)) return@visitVorbisFields
            val valueStart = minOf(separator + 1, end)
            val raw = String(packet, start, separator - start, Charsets.UTF_8)
            val name = raw.trim()
            // 基础字段名按 ASCII 读取，歌词键则沿用 UTF-8 的空白与大小写规则。
            val key = if (raw.all { it.code < 128 }) {
                name.uppercase(Locale.ROOT)
            } else oggLyricFields.firstOrNull { name.equals(it, true) }
            fun value() = String(packet, valueStart, end - valueStart, Charsets.UTF_8)
            when (key) {
                EmbeddedLyrics.TTML_FIELD -> if (readLyrics && ttml.isBlank()) ttml = value()
                in oggLyricFields -> if (readLyrics && plain.isBlank()) plain = value()
                "TITLE", "ARTIST", "ALBUM", "DATE", "YEAR" -> if (readTags && validCount && key !in text) {
                    value().takeIf(String::isNotBlank)?.let { text[key] = it }
                }
                OGG_PICTURE, "COVERART" -> if (readTags && validCount && includeCover && separator < end) {
                    pictures.add(OggCommentField(start - 4, end, key, valueStart))
                }
            }
        } >= 0
    } catch (_: IllegalArgumentException) {
        false
    }
    fun String?.asYear() = this?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1000..9999 }
    val tags = if (!readTags || !valid) null else LocalTagPatch(
        title = text["TITLE"], artist = text["ARTIST"], album = text["ALBUM"],
        year = text["DATE"].asYear() ?: text["YEAR"].asYear(),
        cover = if (pictures.isEmpty()) null else readVorbisPicture(packet, pictures),
    )
    return VorbisMetadata(tags, EmbeddedLyrics(plain, ttml))
}

private fun readVorbisPicture(packet: ByteArray, fields: List<OggCommentField>): ByteArray? {
    var picture: ByteArray? = null
    for (field in fields) {
        if (field.name != OGG_PICTURE) continue
        val decoded = decodeOggBase64(field.valueIn(packet))?.let(::decodeFlacPicture) ?: continue
        if (picture == null || decoded.type == 3) picture = decoded.bytes
        if (decoded.type == 3) break
    }
    if (picture == null) {
        picture = fields.asSequence().filter { it.name == "COVERART" }
            .mapNotNull { decodeOggBase64(it.valueIn(packet))?.takeIf(ByteArray::isNotEmpty) }.firstOrNull()
    }
    return picture
}

internal fun decodeOggBase64(value: String): ByteArray? = try {
    Base64.getDecoder().decode(value)
} catch (_: IllegalArgumentException) {
    null
}

private fun readOggComment(input: InputStream): ByteArray? {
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
            if (part.complete) return comment.toByteArray()
            if (page.last) return null
        }
    } catch (_: EOFException) {
        return null
    }
    return null
}
