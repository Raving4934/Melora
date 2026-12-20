package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.skipId3Prefix
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.util.Locale

internal fun apeAudioDigest(file: File): ByteArray = file.inputStream().channel.use { input ->
    val tagEnd = input.tagEnd(input.size())
    val audio = input.audioRangeBeforeTag(readTailTag(input, tagEnd)?.start ?: tagEnd)
    file.audioRangeDigest(audio.start, audio.end - audio.start)
}

/** APEv2 尾部标签可以位于末尾的 ID3v1 标签之前。 */
internal fun readApeLyrics(input: SeekableByteChannel): EmbeddedLyrics? {
    val position = input.position()
    return try {
        readTailTag(input, input.tagEnd(input.size()))?.lyrics()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    } finally {
        input.position(position)
    }
}

internal fun writeApeLyrics(source: File, target: File, lyric: EmbeddedLyrics) {
    require(source.canonicalFile != target.canonicalFile &&
        (!target.exists() || !Files.isSameFile(source.toPath(), target.toPath()))
    ) { "APE 歌词需写入临时文件" }
    require(!lyric.isBlank && '\u0000' !in lyric.plain && '\u0000' !in lyric.ttml) { "APE 歌词为空或含无效字符" }
    writeApeTag(source, target, LocalTagPatch(lyrics = lyric.plain), lyric.ttml)
}

private const val FRONT = "COVER ART (FRONT)"

internal fun readApeTags(input: SeekableByteChannel): LocalTagPatch? {
    val tag = readTailTag(input, input.tagEnd(input.size())) ?: return null
    fun text(key: String): String? {
        val item = tag.items.firstOrNull { it.key == key && it.flags and ITEM_TYPE == 0 } ?: return null
        return tag.body.decodeToString(item.value, item.end).substringBefore('\u0000')
    }
    val cover = tag.items.firstOrNull { it.key == FRONT && it.flags and ITEM_TYPE == 2 }?.let { item ->
        val first = (item.value until item.end).firstOrNull { tag.body[it] == 0.toByte() } ?: return@let null
        tag.body.copyOfRange(first + 1, item.end)
    }
    return LocalTagPatch(text("TITLE"), text("ARTIST"), text("ALBUM"),
        (text("YEAR") ?: text("DATE"))?.take(4)?.toIntOrNull(), cover = cover)
}

internal fun writeApeTag(source: File, target: File, patch: LocalTagPatch, ttml: String = "") {
    val changes = buildMap<String, ByteArray> {
        patch.title?.let { put("TITLE", it.encodeToByteArray()) }
        patch.artist?.let { put("ARTIST", it.encodeToByteArray()) }
        patch.album?.let { put("ALBUM", it.encodeToByteArray()) }
        patch.year?.let {
            put("YEAR", if (it == 0) byteArrayOf() else it.toString().encodeToByteArray())
            put("DATE", byteArrayOf())
        }
        patch.lyrics?.let {
            for (alias in plainFields) put(alias, byteArrayOf())
            put("LYRICS", it.encodeToByteArray())
            put(EmbeddedLyrics.TTML_FIELD, ttml.encodeToByteArray())
        }
        patch.cover?.let {
            val name = if (it.firstOrNull() == 0x89.toByte()) "cover.png" else "cover.jpg"
            put(FRONT, if (it.isEmpty()) it else (name + "\u0000").encodeToByteArray() + it)
        }
    }
    val additions = changes.filterValues { it.isNotEmpty() }.entries
    val newBytes = additions.sumOf { (key, value) -> 9L + key.length + value.size }
    require(newBytes < MAX_TAG_BYTES) { "APE 标签过大" }

    source.inputStream().channel.use { input ->
        val length = input.size()
        val oldEnd = input.tagEnd(length)
        val oldTag = readTailTag(input, oldEnd)
        val tagStart = oldTag?.start ?: oldEnd
        input.audioRangeBeforeTag(tagStart)
        require(oldTag?.flags?.and(READ_ONLY) != READ_ONLY) { "APE 标签为只读" }

        val kept = oldTag?.items.orEmpty().filter { item ->
            val replace = item.key in changes
            require(!replace || item.flags and READ_ONLY == 0) { "APE 标签项为只读" }
            !replace
        }
        val count = kept.size + additions.size
        val size = BLOCK_SIZE + kept.sumOf { (it.end - it.start).toLong() } + newBytes
        require(count <= MAX_ITEMS && size <= MAX_TAG_BYTES) { "APE 标签过大" }
        val footerFlags = oldTag?.flags ?: HAS_HEADER

        target.outputStream().channel.use { output ->
            input.copyTo(output, 0, tagStart)
            if (footerFlags and HAS_HEADER != 0) {
                output.writeFully(tagBlock(size.toInt(), count, footerFlags or IS_HEADER))
            }
            kept.forEach { item ->
                output.writeFully(ByteBuffer.wrap(checkNotNull(oldTag).body, item.start, item.end - item.start))
            }
            additions.forEach { (key, value) ->
                val name = if (key == FRONT) "Cover Art (Front)" else key
                output.writeFully(littleEndian(9 + name.length)
                    .putInt(value.size).putInt(if (key == FRONT) 2 else 0).put(name.toByteArray(Charsets.US_ASCII)).put(0).apply { flip() })
                output.writeFully(ByteBuffer.wrap(value))
            }
            output.writeFully(tagBlock(size.toInt(), count, footerFlags))
            if (oldEnd != length) {
                // 删除旧版 ID3v1 中对应的回退值，保留备注、流派和未修改字段。
                val legacy = input.readAt(oldEnd, ID3V1_BYTES.toInt())
                if (patch.title != null) legacy.fill(0, 3, 33)
                if (patch.artist != null) legacy.fill(0, 33, 63)
                if (patch.album != null) legacy.fill(0, 63, 93)
                if (patch.year != null) legacy.fill(0, 93, 97)
                output.writeFully(ByteBuffer.wrap(legacy))
            }
        }
    }
}

private data class ApeBlock(val size: Int, val count: Int, val flags: Int)

private data class ApeItem(val key: String, val flags: Int, val start: Int, val value: Int, val end: Int) {
    fun isLyric(): Boolean = key == EmbeddedLyrics.TTML_FIELD || key in plainFields
}

private class ApeTag(val start: Long, val flags: Int, val body: ByteArray, val items: List<ApeItem>) {
    fun lyrics(): EmbeddedLyrics? {
        var plain = ""
        var ttml = ""
        for (item in items) {
            if (item.flags and ITEM_TYPE != 0 || !item.isLyric()) continue
            val text = try {
                body.decodeToString(item.value, item.end, throwOnInvalidSequence = true)
                    .splitToSequence('\u0000').firstOrNull(String::isNotBlank).orEmpty()
            } catch (_: CharacterCodingException) {
                continue
            }
            if (item.key == EmbeddedLyrics.TTML_FIELD) {
                if (ttml.isEmpty()) ttml = text
            } else if (plain.isEmpty()) {
                plain = text
            }
        }
        return EmbeddedLyrics(plain, ttml).takeUnless { it.isBlank }
    }
}

private fun readTailTag(input: SeekableByteChannel, end: Long): ApeTag? {
    if (end < BLOCK_SIZE) return null
    val footer = parseBlock(input.readAt(end - BLOCK_SIZE, BLOCK_SIZE)) ?: return null
    require(footer.flags and (HAS_HEADER or READ_ONLY).inv() == 0) { "不支持此 APE 标签布局" }
    val itemsStart = end - footer.size
    val start = itemsStart - if (footer.flags and HAS_HEADER != 0) BLOCK_SIZE else 0
    require(start >= 0) { "APE 标签超出文件范围" }
    if (start < itemsStart) {
        val header = parseBlock(input.readAt(start, BLOCK_SIZE))
        require(header == footer.copy(flags = footer.flags or IS_HEADER)) { "APE 标签头与尾不一致" }
    }

    val body = input.readAt(itemsStart, footer.size - BLOCK_SIZE)
    val buffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
    val items = List(footer.count) {
        val itemStart = buffer.position()
        require(buffer.remaining() >= MIN_ITEM_BYTES) { "APE 标签项不完整" }
        val valueSize = buffer.int
        val flags = buffer.int
        val keyStart = buffer.position()
        while (buffer.hasRemaining() && buffer.position() - keyStart <= 255 && body[buffer.position()] != 0.toByte()) {
            require(buffer.get().toInt() in 0x20..0x7e) { "APE 标签项名称无效" }
        }
        val keyEnd = buffer.position()
        require(keyEnd - keyStart in 2..255 && buffer.hasRemaining() && buffer.get() == 0.toByte() &&
            valueSize in 0..buffer.remaining()
        ) { "APE 标签项长度无效" }
        val value = buffer.position()
        buffer.position(value + valueSize)
        val key = String(body, keyStart, keyEnd - keyStart, Charsets.US_ASCII).uppercase(Locale.ROOT)
        ApeItem(key, flags, itemStart, value, buffer.position())
    }
    require(!buffer.hasRemaining()) { "APE 标签大小与内容不一致" }
    return ApeTag(start, footer.flags, body, items)
}

private fun parseBlock(bytes: ByteArray): ApeBlock? {
    if (!bytes.startsWith(apeTagMagic)) return null
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply { position(apeTagMagic.size) }
    require(buffer.int == 2000) { "只支持 APEv2 标签" }
    val size = buffer.int
    val count = buffer.int
    val flags = buffer.int
    require(size in BLOCK_SIZE..MAX_TAG_BYTES && count in 0..minOf(MAX_ITEMS, (size - BLOCK_SIZE) / MIN_ITEM_BYTES) &&
        buffer.long == 0L
    ) { "APE 标签头或尾无效" }
    return ApeBlock(size, count, flags)
}

private fun SeekableByteChannel.tagEnd(length: Long): Long =
    if (length >= ID3V1_BYTES && readAt(length - ID3V1_BYTES, id3v1Magic.size).contentEquals(id3v1Magic)) {
        length - ID3V1_BYTES
    } else length

private data class ApeAudioRange(val start: Long, val end: Long)

private fun SeekableByteChannel.audioRangeBeforeTag(end: Long): ApeAudioRange {
    val start = Channels.newInputStream(position(0)).buffered().skipId3Prefix()
    require(end - start >= 32) { "APE 音频头不完整" }
    val header = readAt(start, 6)
    require(header.startsWith(apeMagic)) { "不是可写入的 APE 文件" }
    val version = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getShort(4).toInt()
    require(version in 3800..3990) { "不支持此 APE 音频版本" }
    if (version < 3980) return ApeAudioRange(start, end)

    // 新版 APE 描述符带完整的音频区长度。不能按损坏的标签长度截掉一部分音频。
    require(end - start >= 52) { "APE 音频描述符不完整" }
    val descriptor = ByteBuffer.wrap(readAt(start, 52)).order(ByteOrder.LITTLE_ENDIAN)
    fun unsigned(offset: Int) = descriptor.getInt(offset).toLong() and 0xffff_ffffL
    val descriptorSize = unsigned(8)
    val headerSize = unsigned(12)
    val audioHigh = unsigned(28)
    require(descriptorSize >= 52 && headerSize >= 24 && audioHigh <= Int.MAX_VALUE) { "APE 音频描述符无效" }
    val audioBytes = (audioHigh shl 32) or unsigned(24)
    require(audioBytes > 0) { "APE 文件没有音频数据" }
    val chunks = longArrayOf(descriptorSize, headerSize, unsigned(16), unsigned(20), audioBytes, unsigned(32))
    var audioEnd = start
    for (length in chunks) {
        require(length <= end - audioEnd) { "APE 标签与音频数据重叠" }
        audioEnd += length
    }
    require(audioEnd == end ||
        end - audioEnd == ID3V1_BYTES && readAt(audioEnd, id3v1Magic.size).contentEquals(id3v1Magic)
    ) { "APE 音频后存在无法确认的尾部数据" }
    return ApeAudioRange(start, audioEnd)
}

private fun FileChannel.copyTo(output: FileChannel, start: Long, end: Long) {
    var offset = start
    while (offset < end) {
        val copied = transferTo(offset, end - offset, output)
        if (copied == 0L) {
            val bytes = readAt(offset, minOf(end - offset, 64L * 1024).toInt())
            output.writeFully(ByteBuffer.wrap(bytes))
            offset += bytes.size
        } else {
            offset += copied
        }
    }
}

private fun FileChannel.writeFully(buffer: ByteBuffer) {
    while (buffer.hasRemaining()) {
        if (write(buffer) <= 0) throw IOException("无法写入 APE 临时文件")
    }
}

private fun tagBlock(size: Int, count: Int, flags: Int): ByteBuffer =
    littleEndian(BLOCK_SIZE).put(apeTagMagic).putInt(2000).putInt(size).putInt(count).putInt(flags).putLong(0).apply { flip() }

private fun littleEndian(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

private const val BLOCK_SIZE = 32
private const val ID3V1_BYTES = 128L
private const val MIN_ITEM_BYTES = 11
private const val MAX_ITEMS = 65_536
private const val MAX_TAG_BYTES = 8 * 1024 * 1024
private const val HAS_HEADER = Int.MIN_VALUE
private const val IS_HEADER = 1 shl 29
private const val READ_ONLY = 1
private const val ITEM_TYPE = 6
private val apeTagMagic = "APETAGEX".toByteArray(Charsets.US_ASCII)
private val apeMagic = "MAC ".toByteArray(Charsets.US_ASCII)
private val id3v1Magic = "TAG".toByteArray(Charsets.US_ASCII)
private val plainFields = setOf("LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")
