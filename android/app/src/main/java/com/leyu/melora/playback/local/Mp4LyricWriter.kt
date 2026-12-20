package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.embeddedCoverMime
import com.leyu.melora.playback.replaceFile
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Locale

private const val LYRICS_ATOM = "\u00a9lyr"
private const val COVER_ATOM = "covr"
private val LEGACY_LYRIC_NAMES = setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")

/** 只改写 iTunes 歌词项，源文件保持只读。 */
internal fun writeMp4Lyrics(source: File, target: File, lyric: EmbeddedLyrics) {
    require(source.canonicalFile != target.canonicalFile) { "M4A 歌词需写入临时文件" }
    val plain = lyric.plain.toByteArray()
    val ttml = lyric.ttml.toByteArray()
    require(!lyric.isBlank && plain.size.toLong() + ttml.size <= 8 * 1024 * 1024) { "M4A 歌词为空或过大" }

    RandomAccessFile(source, "r").use {
        Mp4TagFile(it).write(target, mapOf(LYRICS_ATOM to plain), richLyrics = ttml)
    }
}

/** 对待写入的私有文件副本修改 iTunes 标签，未选字段原样保留。 */
internal fun patchMp4Tags(file: File, patch: LocalTagPatch) {
    val text = buildMap {
        patch.title?.let { put("\u00a9nam", it.toByteArray()) }
        patch.artist?.let { put("\u00a9ART", it.toByteArray()) }
        patch.album?.let { put("\u00a9alb", it.toByteArray()) }
        patch.year?.let { put("\u00a9day", if (it == 0) ByteArray(0) else it.toString().toByteArray()) }
        patch.lyrics?.let { put(LYRICS_ATOM, it.toByteArray()) }
    }
    if (text.isEmpty() && patch.cover == null) return

    val temp = File.createTempFile(".melora-", ".tag", file.absoluteFile.parentFile)
    try {
        RandomAccessFile(file, "r").use {
            Mp4TagFile(it).write(target = temp, text = text, cover = patch.cover, removeLegacyLyrics = true)
        }
        replaceFile(temp, file, requireAtomicMove = true)
    } finally {
        temp.delete()
    }
}

/** 比较所有媒体数据 box 的载荷，允许 moov 标签与填充空间改变。 */
internal fun mp4AudioDigest(file: File): ByteArray = RandomAccessFile(file, "r").use { Mp4TagFile(it).audioDigest() }

private class Mp4TagFile(private val input: RandomAccessFile) {
    private data class Box(
        val type: String,
        val start: Long,
        val body: Long,
        val end: Long,
        val extendsToEnd: Boolean,
    ) {
        val size: Long get() = end - start
    }

    private data class Metadata(val box: Box, val children: List<Box>, val isItunes: Boolean)

    private data class Part(val size: Long, val write: (RandomAccessFile) -> Unit)

    private data class Edit(
        val replacements: Map<String, Part?>,
        val richLyrics: Part?,
        val removeLegacyLyrics: Boolean,
    )

    private val copyBuffer = ByteArray(64 * 1024)

    private fun topLevelBoxes(length: Long): List<Box> = readBoxes(0, length, allowOpenEnd = true).also { boxes ->
        require(boxes.firstOrNull()?.type == "ftyp" && boxes.any { it.type == "mdat" && it.body < it.end }) {
            "不是有效的 M4A/MP4 文件"
        }
    }

    fun audioDigest(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val length = ByteBuffer.allocate(Long.SIZE_BYTES)
        for (box in topLevelBoxes(input.length())) {
            if (box.type != "mdat") continue
            length.putLong(0, box.end - box.body)
            digest.update(length.array())
            readRange(box.body, box.end) { buffer, count -> digest.update(buffer, 0, count) }
        }
        return digest.digest()
    }

    fun write(
        target: File,
        text: Map<String, ByteArray>,
        cover: ByteArray? = null,
        richLyrics: ByteArray = ByteArray(0),
        removeLegacyLyrics: Boolean = false,
    ) {
        val length = input.length()
        val boxes = topLevelBoxes(length)
        val unsupported = setOf("moof", "mfra", "sidx", "ssix", "meta")
        require(boxes.none { it.type in unsupported }) { "不支持改写此 MP4 布局" }
        val movie = requireNotNull(boxes.uniqueBox("moov")) { "M4A 缺少媒体索引" }
        val replacements = buildMap {
            text.forEach { (type, value) ->
                put(type, value.takeIf { it.isNotEmpty() }?.let { tag(type, 1, it) })
            }
            cover?.let { value ->
                put(COVER_ATOM, value.takeIf { it.isNotEmpty() }?.let {
                    val type = when (embeddedCoverMime(it)) {
                        "image/png" -> 14
                        "image/jpeg" -> 13
                        else -> throw IllegalArgumentException("M4A 封面需要 JPEG 或 PNG")
                    }
                    tag(COVER_ATOM, type, it)
                })
            }
        }
        val ttmlItem = richLyrics.takeIf { it.isNotEmpty() }?.let {
            box("----", listOf(
                box("mean", listOf(bytes(ByteArray(4) + "com.apple.iTunes".toByteArray()))),
                box("name", listOf(bytes(ByteArray(4) + EmbeddedLyrics.TTML_FIELD.toByteArray()))),
                data(1, it),
            ))
        }
        val editedMovie = editMovie(movie, Edit(replacements, ttmlItem, removeLegacyLyrics))
        val padding = boxes.getOrNull(boxes.indexOf(movie) + 1)?.takeIf { it.type == "free" }
        val reserved = listOfNotNull(movie.size, padding?.let { movie.size + it.size }).firstOrNull {
            it == editedMovie.size || it - editedMovie.size >= 8
        }
        require(movie.end == length || reserved != null || !boxes.last().extendsToEnd) { "M4A 文件没有可安全改写标签的空间" }

        RandomAccessFile(target, "rw").use { output ->
            output.setLength(0)
            copyRange(0, movie.start, output)
            when {
                movie.end == length -> editedMovie.write(output)
                reserved != null -> {
                    editedMovie.write(output)
                    output.writeFree(reserved - editedMovie.size)
                    copyRange(movie.start + reserved, length, output)
                }
                else -> {
                    // 保持 mdat 原位置，已存在的 stco/co64 偏移量不需要修改。
                    output.writeFree(movie.size)
                    copyRange(movie.end, length, output)
                    editedMovie.write(output)
                }
            }
            output.setLength(output.filePointer)
        }
    }

    private fun editMovie(movie: Box, edit: Edit): Part {
        val movieChildren = children(movie)
        require(movieChildren.none { it.type == "mvex" || it.type == "cmov" }) { "不支持改写此 MP4 媒体索引" }
        var trackBoxes = movieChildren
        for (container in listOf("trak", "mdia", "minf", "stbl")) {
            trackBoxes = trackBoxes.filter { it.type == container }.flatMap { children(it) }
        }
        require(trackBoxes.none { it.type == "saio" }) { "不支持改写含辅助样本偏移量的 MP4" }

        val userData = movieChildren.uniqueBox("udta")
        val userChildren = userData?.let(::children).orEmpty()
        val directMeta = readMetadata(movieChildren)
        val userMeta = readMetadata(userChildren)
        require(directMeta?.isItunes != true || userMeta?.isItunes != true) { "M4A 含重复的 iTunes 元数据" }

        if (directMeta?.isItunes == true) {
            return box("moov", replaceChild(movieChildren, directMeta.box, editMetadata(directMeta, edit)))
        }
        require(userMeta == null || userMeta.isItunes) { "不支持改写此 MP4 元数据类型" }
        val editedUserData = box("udta", replaceChild(userChildren, userMeta?.box, editMetadata(userMeta, edit)))
        return box("moov", replaceChild(movieChildren, userData, editedUserData))
    }

    private fun readMetadata(parent: List<Box>): Metadata? {
        val meta = parent.uniqueBox("meta") ?: return null
        require(meta.end - meta.body >= 4) { "M4A 元数据不完整" }
        input.seek(meta.body)
        require(input.readInt() ushr 24 == 0) { "不支持此 MP4 元数据版本" }
        val parts = readBoxes(meta.body + 4, meta.end)
        require(parts.none { it.type == "iloc" }) { "不支持改写含项目位置索引的 MP4" }
        val handler = parts.uniqueBox("hdlr")
        val handlerType = handler?.takeIf { it.end - it.body >= 12 }?.let {
            input.seek(it.body + 8)
            readText(4, Charsets.ISO_8859_1)
        }
        val hasUnkeyedItems = parts.any { it.type == "ilst" } && parts.none { it.type == "keys" }
        return Metadata(meta, parts, handlerType == "mdir" || (handler == null && hasUnkeyedItems))
    }

    private fun editMetadata(meta: Metadata?, edit: Edit): Part {
        val parts = meta?.children.orEmpty()
        val list = parts.uniqueBox("ilst")
        val items = list?.let(::children).orEmpty()
        if (COVER_ATOM in edit.replacements) {
            val pictures = items.filter { it.type == COVER_ATOM }
            require(pictures.size <= 1 && pictures.all { children(it).singleOrNull()?.type == "data" }) {
                "M4A 含多张或无法识别的内嵌图片，请保留原封面后写入其他信息"
            }
        }
        val keptItems = items.filterNot { item ->
            item.type in edit.replacements ||
                (LYRICS_ATOM in edit.replacements && isFreeformLyric(item, edit.removeLegacyLyrics))
        }
        val updatedItems = keptItems.map(::original) + edit.replacements.values.filterNotNull() + listOfNotNull(edit.richLyrics)
        val updated = box("ilst", updatedItems)
        val header = meta?.let { range(it.box.body, it.box.body + 4) } ?: bytes(ByteArray(4))
        val handler = if (parts.none { it.type == "hdlr" }) {
            box("hdlr", listOf(bytes(ByteArray(8) + "mdirappl".toByteArray() + ByteArray(9))))
        } else null
        return box("meta", listOfNotNull(header, handler) + replaceChild(parts, list, updated))
    }

    private fun isFreeformLyric(box: Box, removeLegacyLyrics: Boolean): Boolean {
        if (box.type != "----") return false
        val name = children(box).uniqueBox("name") ?: return false
        val size = name.end - name.body - 4
        if (size !in 1L..128L) return false
        input.seek(name.body + 4)
        val key = readText(size.toInt(), Charsets.UTF_8).trimEnd('\u0000').trim().uppercase(Locale.ROOT)
        return key == EmbeddedLyrics.TTML_FIELD || (removeLegacyLyrics && key in LEGACY_LYRIC_NAMES)
    }

    private fun children(box: Box): List<Box> = readBoxes(box.body, box.end, allowTerminator = box.type == "udta")

    private fun readBoxes(
        start: Long,
        end: Long,
        allowOpenEnd: Boolean = false,
        allowTerminator: Boolean = false,
    ): List<Box> = buildList {
        var offset = start
        while (offset < end) {
            input.seek(offset)
            val remaining = end - offset
            if (allowTerminator && remaining == 4L && input.readInt() == 0) break
            require(remaining >= 8 && size < 4096) { "M4A box 数量或长度异常" }
            val shortSize = input.readInt().toLong() and 0xFFFF_FFFFL
            val type = readText(4, Charsets.ISO_8859_1)
            val size = when (shortSize) {
                0L -> {
                    require(allowOpenEnd) { "M4A box 长度未声明" }
                    remaining
                }
                1L -> {
                    require(remaining >= 16) { "M4A 扩展 box 不完整" }
                    input.readLong()
                }
                else -> shortSize
            }
            require(size in (input.filePointer - offset)..remaining) { "M4A box 越界" }
            add(Box(type, offset, input.filePointer, offset + size, shortSize == 0L))
            offset += size
        }
    }

    private fun List<Box>.uniqueBox(type: String): Box? {
        val matches = filter { it.type == type }
        require(matches.size <= 1) { "M4A 含重复的 $type box" }
        return matches.firstOrNull()
    }

    private fun readText(size: Int, charset: Charset): String =
        ByteArray(size).also(input::readFully).toString(charset)

    private fun replaceChild(boxes: List<Box>, old: Box?, updated: Part): List<Part> =
        boxes.map { if (it == old) updated else original(it) } + listOfNotNull(updated.takeIf { old == null })

    private fun tag(name: String, type: Int, value: ByteArray): Part = box(name, listOf(data(type, value)))

    private fun data(type: Int, value: ByteArray): Part =
        box("data", listOf(bytes(byteArrayOf(0, 0, 0, type.toByte(), 0, 0, 0, 0)), bytes(value)))

    private fun original(box: Box): Part = range(box.start, box.end)

    private fun range(start: Long, end: Long): Part = Part(end - start) { copyRange(start, end, it) }

    private fun bytes(data: ByteArray): Part = Part(data.size.toLong()) { it.write(data) }

    private fun box(type: String, parts: List<Part>): Part {
        val bodySize = parts.sumOf { it.size }
        val size = bodySize + if (bodySize <= 0xFFFF_FFFFL - 8) 8 else 16
        return Part(size) { output ->
            output.writeBoxHeader(type, size)
            parts.forEach { it.write(output) }
        }
    }

    private fun RandomAccessFile.writeBoxHeader(type: String, size: Long) {
        val extended = size > 0xFFFF_FFFFL
        writeInt(if (extended) 1 else size.toInt())
        writeBytes(type)
        if (extended) writeLong(size)
    }

    private fun RandomAccessFile.writeFree(size: Long) {
        if (size == 0L) return
        val end = filePointer + size
        writeBoxHeader("free", size)
        seek(end)
    }

    private fun copyRange(start: Long, end: Long, output: RandomAccessFile) =
        readRange(start, end) { buffer, count -> output.write(buffer, 0, count) }

    private inline fun readRange(start: Long, end: Long, consume: (ByteArray, Int) -> Unit) {
        input.seek(start)
        var remaining = end - start
        while (remaining > 0) {
            val count = minOf(remaining, copyBuffer.size.toLong()).toInt()
            input.readFully(copyBuffer, 0, count)
            consume(copyBuffer, count)
            remaining -= count
        }
    }
}
