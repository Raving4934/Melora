package com.leyu.melora.playback

import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.local.writeApeLyrics
import com.leyu.melora.playback.local.writeAsfLyrics
import com.leyu.melora.playback.local.writeDsfLyrics
import com.leyu.melora.playback.local.writeWavLyrics
import com.leyu.melora.playback.local.writeMp4Lyrics
import com.leyu.melora.playback.local.writeOggLyrics
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.Locale

/** 下载与本地文件共用写入口。只支持歌词的容器不触发其它标签自动补写。 */
internal object DownloadMetadataWriter {
    fun supportsMetadata(extension: String): Boolean = extension.lowercase(Locale.ROOT) in fullTagExtensions

    fun supportsLyrics(extension: String): Boolean = extension.lowercase(Locale.ROOT) in lyricExtensions

    private val fullTagExtensions = setOf(".mp3", ".flac")
    private val lyricExtensions = fullTagExtensions + setOf(".m4a", ".mp4", ".ogg", ".opus", ".ape", ".wav", ".wma", ".dsf")

    fun write(
        file: File,
        extension: String,
        title: String,
        artist: String,
        album: String,
        cover: ByteArray?,
        lyric: EmbeddedLyrics?,
        year: Int? = null,
    ) {
        when (extension.lowercase(Locale.ROOT)) {
            ".mp3" -> Id3Writer.write(file, title, artist, album, cover, lyric, year)
            ".flac" -> FlacMetadataWriter.write(file, title, artist, album, cover, lyric, year)
            ".m4a", ".mp4" -> if (lyric != null) rewriteLyrics(file, lyric, ::writeMp4Lyrics)
            ".ogg", ".opus" -> if (lyric != null) rewriteLyrics(file, lyric, ::writeOggLyrics)
            ".ape" -> if (lyric != null) rewriteLyrics(file, lyric, ::writeApeLyrics)
            ".wav" -> if (lyric != null) rewriteLyrics(file, lyric, ::writeWavLyrics)
            ".wma" -> if (lyric != null) rewriteLyrics(file, lyric, ::writeAsfLyrics)
            ".dsf" -> if (lyric != null) rewriteLyrics(file, lyric, ::writeDsfLyrics)
        }
    }

    private inline fun rewriteLyrics(file: File, lyric: EmbeddedLyrics, write: (File, File, EmbeddedLyrics) -> Unit) {
        require(!lyric.isBlank) { "没有可写入的歌词" }
        val temp = File.createTempFile(".melora-", ".tag", file.absoluteFile.parentFile)
        try {
            write(file, temp, lyric)
            check(temp.inputStream().use(LocalTagReader::readEmbeddedLyrics) == lyric) {
                "歌词回读校验失败，原文件未修改"
            }
            replaceFile(temp, file, requireAtomicMove = true)
        } finally {
            temp.delete()
        }
    }
}

internal fun patchFlacTags(file: File, patch: LocalTagPatch) = FlacMetadataWriter.write(
    file, patch.title, patch.artist, patch.album, patch.cover,
    patch.lyrics?.let { EmbeddedLyrics(plain = it) }, patch.year, editing = true,
)

internal fun isEditableLyricTag(name: String): Boolean = when (name.trim().uppercase(Locale.ROOT)) {
    "LYRICS", EmbeddedLyrics.TTML_FIELD, "UNSYNCED LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS" -> true
    else -> false
}

/** 标准 FLAC 元数据写入：VORBIS_COMMENT 保存文本/歌词，PICTURE 保存封面，音频帧不重编码。 */
internal object FlacMetadataWriter {
    private const val STREAM_INFO = 0
    private const val PADDING = 1
    private const val VORBIS_COMMENT = 4
    private const val PICTURE = 6
    private const val FRONT_COVER = 3
    private const val MAX_BLOCK_SIZE = 0xFF_FF_FF
    private const val MAX_TOTAL_METADATA = 32 * 1024 * 1024
    private const val MAX_BLOCKS = 4096
    private const val MAX_COMMENT_COUNT = 10_000
    private const val MAX_COVER_SIZE = 8 * 1024 * 1024
    private val marker = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())

    private data class Block(val type: Int, val data: ByteArray)
    private data class Comments(val vendor: String, val entries: List<String>)

    fun write(
        file: File,
        title: String?,
        artist: String?,
        album: String?,
        cover: ByteArray?,
        lyric: EmbeddedLyrics?,
        year: Int? = null,
        editing: Boolean = false,
    ) {
        val rewritten = File.createTempFile(".melora-", ".tag", file.absoluteFile.parentFile)
        try {
            file.inputStream().buffered(AUDIO_TRANSFER_BUFFER_BYTES).use { input ->
                rewritten.outputStream().buffered(AUDIO_TRANSFER_BUFFER_BYTES).use { output ->
                    if (editing) {
                        require(input.readId3Prefix() == null) { "带前置 ID3 标签的 FLAC 文件暂不支持编辑" }
                    } else {
                        input.skipId3Prefix(output)
                    }
                    require(input.readExact(marker.size).contentEquals(marker)) { "不是有效的 FLAC 文件" }
                    val original = readBlocks(input)
                    require(original.firstOrNull()?.let { it.type == STREAM_INFO && it.data.size == 34 } == true) {
                        "FLAC STREAMINFO 缺失或损坏"
                    }
                    if (editing) {
                        require(original.count { it.type == STREAM_INFO } == 1 &&
                            original.count { it.type == VORBIS_COMMENT } <= 1) { "FLAC 元数据块重复或损坏" }
                        input.mark(2)
                        val frame = input.readExact(2)
                        require(frame[0] == 0xFF.toByte() && frame[1].toInt() and 0xFC == 0xF8) {
                            "FLAC 音频帧缺失或损坏"
                        }
                        input.reset()
                    }
                    val merged = mergeBlocks(original, title, artist, album, cover, lyric, year, editing)
                    require(merged.sumOf { it.data.size.toLong() + 4L } <= MAX_TOTAL_METADATA) { "FLAC 元数据过大" }
                    output.write(marker)
                    merged.forEachIndexed { index, block -> writeBlock(output, block, index == merged.lastIndex) }
                    input.copyTo(output, AUDIO_TRANSFER_BUFFER_BYTES)
                }
            }
            require(rewritten.length() > 4L) { "FLAC 标签写入结果为空" }
            replaceFile(rewritten, file, requireAtomicMove = editing)
        } finally {
            if (rewritten.exists()) rewritten.delete()
        }
    }

    private fun readBlocks(input: InputStream): List<Block> {
        val blocks = mutableListOf<Block>()
        var total = 0L
        var last: Boolean
        do {
            val header = input.readExact(4)
            last = header[0].toInt() and 0x80 != 0
            val type = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            total += length.toLong() + 4
            require(total <= MAX_TOTAL_METADATA.toLong()) { "FLAC 元数据过大" }
            require(blocks.size < MAX_BLOCKS) { "FLAC 元数据块过多" }
            blocks += Block(type, input.readExact(length))
        } while (!last)
        return blocks
    }

    private fun mergeBlocks(
        blocks: List<Block>,
        title: String?,
        artist: String?,
        album: String?,
        cover: ByteArray?,
        lyric: EmbeddedLyrics?,
        year: Int?,
        editing: Boolean,
    ): List<Block> {
        var vendor = "Melora"
        val existingComments = mutableListOf<String>()
        blocks.filter { it.type == VORBIS_COMMENT }.forEach { block ->
            val parsed = parseComments(block.data, editing)
            if (vendor == "Melora" && (editing || parsed.vendor.isNotBlank())) vendor = parsed.vendor
            existingComments += parsed.entries
        }
        if (editing && cover != null) {
            val pictures = blocks.filter { it.type == PICTURE }
            require(pictures.size <= 1 && existingComments.none {
                it.substringBefore('=').trim().uppercase(Locale.ROOT) in setOf("METADATA_BLOCK_PICTURE", "COVERART")
            }) { "文件含多个图片来源，请保留原封面后写入其他信息" }
            pictures.singleOrNull()?.let {
                require(canReplaceCover(it.data)) { "图片用途特殊或数据异常，请保留原封面后写入其他信息" }
            }
            require(cover.size <= MAX_COVER_SIZE) { "FLAC 封面过大" }
        }
        val updateText = !editing || title != null || artist != null || album != null || lyric != null || year != null
        val commentBlock = if (updateText) {
            Block(VORBIS_COMMENT, buildComments(vendor, existingComments, title, artist, album, lyric, year, editing))
        } else null
        val usableCover = cover?.takeIf { it.isNotEmpty() && it.size <= MAX_COVER_SIZE }
        val result = mutableListOf<Block>()
        var commentAdded = false
        blocks.forEach { block ->
            when {
                block.type == VORBIS_COMMENT && commentBlock != null -> if (!commentAdded) {
                    result += commentBlock
                    commentAdded = true
                }
                block.type == PICTURE && (editing && cover != null ||
                    usableCover != null && pictureType(block.data) == FRONT_COVER) -> Unit
                else -> result += block
            }
        }
        if (!commentAdded && commentBlock != null) {
            result.add(1.coerceAtMost(result.size), commentBlock)
        }
        if (usableCover != null) {
            val insertion = result.indexOfFirst { it.type == PADDING }.takeIf { it >= 0 } ?: result.size
            result.add(insertion, Block(PICTURE, buildPicture(usableCover)))
        }
        return result
    }

    private fun parseComments(data: ByteArray, editing: Boolean): Comments {
        val cursor = ByteCursor(data)
        val vendor = cursor.readUtf8(cursor.readLeSize(), editing)
        val count = cursor.readLeSize()
        require(count <= MAX_COMMENT_COUNT) { "FLAC 评论数量异常" }
        val entries = List(count) { cursor.readUtf8(cursor.readLeSize(), editing) }
        if (editing) require(cursor.atEnd && entries.all { it.indexOf('=') > 0 }) { "FLAC 评论块损坏" }
        return Comments(vendor, entries)
    }

    private fun buildComments(
        vendor: String,
        existing: List<String>,
        title: String?,
        artist: String?,
        album: String?,
        lyric: EmbeddedLyrics?,
        year: Int?,
        editing: Boolean,
    ): ByteArray {
        val replacedKeys = mutableSetOf<String>()
        if (!title.isNullOrBlank() || editing && title != null) replacedKeys += "TITLE"
        if (!artist.isNullOrBlank() || editing && artist != null) replacedKeys += "ARTIST"
        if (!album.isNullOrBlank() || editing && album != null) replacedKeys += "ALBUM"
        if (lyric != null) {
            replacedKeys += setOf("LYRICS", EmbeddedLyrics.TTML_FIELD, "UNSYNCED LYRICS", "UNSYNCEDLYRICS")
        }
        val yearRange = if (editing) 1000..9999 else 1900..2100
        val validYear = year?.takeIf { it in yearRange }
        if (validYear != null || editing && year == 0) replacedKeys += setOf("DATE", "YEAR")
        val entries = existing.filterNot { entry ->
            val key = entry.substringBefore('=', "").trim().uppercase(Locale.ROOT)
            key in replacedKeys || editing && lyric != null && isEditableLyricTag(key)
        }.toMutableList()
        fun add(key: String, value: String?) {
            value?.takeIf { it.isNotBlank() }?.let { entries += "$key=$it" }
        }
        add("TITLE", title)
        add("ARTIST", artist)
        add("ALBUM", album)
        add("DATE", validYear?.toString())
        if (lyric != null) {
            add("LYRICS", lyric.plain)
            add(EmbeddedLyrics.TTML_FIELD, lyric.ttml)
        }

        val output = ByteArrayOutputStream()
        output.writeLeUtf8(if (editing) vendor else vendor.ifBlank { "Melora" })
        output.writeLe32(entries.size)
        entries.forEach { output.writeLeUtf8(it) }
        return output.toByteArray().also { require(it.size <= MAX_BLOCK_SIZE) { "FLAC 歌词或标签过大" } }
    }

    internal fun buildPicture(cover: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(cover.size + 64)
        output.writeBe32(FRONT_COVER)
        output.writeBeUtf8(embeddedCoverMime(cover))
        output.writeBeUtf8("")
        repeat(4) { output.writeBe32(0) } // 宽、高、色深、调色板颜色数未知时写 0
        output.writeBe32(cover.size)
        output.write(cover)
        return output.toByteArray().also { require(it.size <= MAX_BLOCK_SIZE) { "FLAC 封面过大" } }
    }

    private fun canReplaceCover(data: ByteArray): Boolean = when (pictureType(data)) {
        0, FRONT_COVER -> true
        // 部分文件把唯一一张封面的用途标记为 0xFFFFFFFF。只兼容长度和图片签名均匹配的内嵌图。
        -1 -> decodeFlacPicture(data)?.let { image ->
            when (image.mime.lowercase(Locale.ROOT)) {
                "image/png" -> embeddedCoverMime(image.bytes) == "image/png"
                "image/jpeg" -> image.bytes.size >= 3 && image.bytes[0] == 0xff.toByte() &&
                    image.bytes[1] == 0xd8.toByte() && image.bytes[2] == 0xff.toByte()
                else -> false
            }
        } == true
        else -> false
    }

    private fun pictureType(data: ByteArray): Int? =
        data.takeIf { it.size >= 4 }?.let { readBe32(it, 0) }

    private fun writeBlock(output: OutputStream, block: Block, last: Boolean) {
        require(block.type in 0..126 && block.data.size <= MAX_BLOCK_SIZE) { "无效的 FLAC 元数据块" }
        output.write(block.type or if (last) 0x80 else 0)
        output.write((block.data.size ushr 16) and 0xFF)
        output.write((block.data.size ushr 8) and 0xFF)
        output.write(block.data.size and 0xFF)
        output.write(block.data)
    }

    private class ByteCursor(private val data: ByteArray) {
        private var position = 0
        val atEnd: Boolean get() = position == data.size

        fun readLeSize(): Int {
            require(data.size - position >= 4) { "FLAC 评论块损坏" }
            val value = (data[position].toLong() and 0xFF) or
                ((data[position + 1].toLong() and 0xFF) shl 8) or
                ((data[position + 2].toLong() and 0xFF) shl 16) or
                ((data[position + 3].toLong() and 0xFF) shl 24)
            position += 4
            require(value <= Int.MAX_VALUE && value <= data.size - position) { "FLAC 评论长度异常" }
            return value.toInt()
        }

        fun readUtf8(length: Int, strict: Boolean): String {
            require(length <= data.size - position) { "FLAC 评论内容不完整" }
            val value = if (strict) {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data, position, length)).toString()
            } else String(data, position, length, Charsets.UTF_8)
            position += length
            return value
        }
    }

    private fun InputStream.readExact(size: Int): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = read(result, offset, size - offset)
            require(count >= 0) { "FLAC 文件意外结束" }
            if (count == 0) continue
            offset += count
        }
        return result
    }

    private fun ByteArrayOutputStream.writeLeUtf8(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeLe32(bytes.size)
        write(bytes)
    }

    private fun ByteArrayOutputStream.writeBeUtf8(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeBe32(bytes.size)
        write(bytes)
    }

    private fun ByteArrayOutputStream.writeLe32(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeBe32(value: Int) {
        write((value ushr 24) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun readBe32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}

/** FLAC 原生 PICTURE 与 Ogg 的 METADATA_BLOCK_PICTURE 使用相同布局。 */
internal data class FlacPicture(val type: Int, val mime: String, val bytes: ByteArray)

internal fun decodeFlacPicture(block: ByteArray): FlacPicture? =
    readFlacPicture(block.inputStream(), block.size)

/** 只分配最终图片。无效字段也必须停在本块末尾，后面可能还有正面封面。 */
internal fun readFlacPicture(stream: InputStream, blockSize: Int): FlacPicture? {
    val input = DataInputStream(stream)
    fun skip(count: Int) {
        var left = count
        while (left > 0) {
            val n = input.skipBytes(left)
            if (n == 0) input.readByte()
            left -= maxOf(1, n)
        }
    }
    fun reject(remaining: Int): FlacPicture? {
        skip(remaining)
        return null
    }
    if (blockSize < 33) return reject(blockSize)
    val type = input.readInt()
    val mimeSize = input.readInt()
    if (mimeSize !in 1..minOf(128, blockSize - 32)) return reject(blockSize - 8)
    val mime = String(ByteArray(mimeSize).also(input::readFully), Charsets.US_ASCII)
    val descriptionSize = input.readInt()
    val available = blockSize - 32 - mimeSize
    if (!mime.startsWith("image/") || descriptionSize !in 0..available) return reject(available + 20)
    skip(descriptionSize + 16) // 描述、宽高、位深和调色板。
    val length = input.readInt()
    if (length <= 0 || length != available - descriptionSize) return reject(available - descriptionSize)
    return FlacPicture(type, mime, ByteArray(length).also(input::readFully))
}

internal fun embeddedCoverMime(cover: ByteArray): String = when {
    cover.size >= 8 && cover.copyOfRange(0, 8).contentEquals(
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A),
    ) -> "image/png"
    cover.size >= 12 && String(cover, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(cover, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
    else -> "image/jpeg"
}
