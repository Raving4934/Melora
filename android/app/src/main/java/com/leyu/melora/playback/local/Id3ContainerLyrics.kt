package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.Id3Writer
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.readId3Prefix
import com.leyu.melora.playback.replaceFile
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.security.MessageDigest

private const val ID3_HEADER_BYTES = 10
private const val MAX_ID3_BODY_BYTES = 8 * 1024 * 1024
private const val WAV_HEADER_BYTES = 12
private const val RIFF_CHUNK_HEADER_BYTES = 8
private const val MAX_RIFF_SIZE = 0xffff_ffffL
private const val MAX_WAV_CHUNKS = 32_768
private const val MAX_WAV_INFO_BYTES = 64 * 1024
private const val DSF_HEADER_BYTES = 28
private const val DSF_FORMAT_BYTES = 52
private const val DSF_CHUNK_HEADER_BYTES = 12

internal fun wavAudioDigest(file: File): ByteArray = file.inputStream().channel.use { input ->
    val layout = input.wavLayout()
    require(layout.end == input.size()) { "WAV 在 RIFF 块后有附加数据" }
    val digest = MessageDigest.getInstance("SHA-256")
    // 每块带类型与长度。多个 data 块按原顺序校验，wavl 同时保留 slnt 等播放信息。
    layout.audio.forEach { chunk ->
        digest.update(file.audioRangeDigest(chunk.start, chunk.payloadEnd - chunk.start))
    }
    digest.digest()
}

internal fun dsfAudioDigest(file: File): ByteArray = file.inputStream().channel.use { input ->
    val layout = input.dsfLayout()
    require(layout.end == input.size()) { "DSF 文件长度与头部声明不一致" }
    val end = layout.id3Offset.takeIf { it != 0L } ?: layout.end
    // 文件长度和标签指针可变。fmt 块、data 块与此前的填充保持原样。
    file.audioRangeDigest(DSF_HEADER_BYTES.toLong(), end - DSF_HEADER_BYTES)
}

internal fun readWavLyrics(input: SeekableByteChannel): EmbeddedLyrics? = readId3Container {
    input.wavLayout().id3?.let { chunk ->
        LocalTagReader.embeddedLyricsFromBytes(input.id3At(chunk.payloadStart, chunk.payloadEnd))
    }
}

internal fun readDsfLyrics(input: SeekableByteChannel): EmbeddedLyrics? = readId3Container {
    val layout = input.dsfLayout()
    layout.id3Offset.takeIf { it != 0L }?.let {
        LocalTagReader.embeddedLyricsFromBytes(input.id3At(it, layout.end))
    }
}

internal fun readContainerTags(input: SeekableByteChannel, extension: String): LocalTagPatch? = readId3Container {
    when (extension) {
        ".wav" -> {
            val layout = input.wavLayout()
            val id3 = layout.id3?.let { Id3Writer.readTags(input.id3At(it.payloadStart, it.payloadEnd)) }
            val info = layout.info.flatMap { input.wavInfoFields(it) }
            fun text(id: String): String? = info.firstOrNull { it.id == id }?.let(input::wavInfoText)
            if (id3 == null && info.isEmpty()) null else LocalTagPatch(
                title = id3?.title ?: text("INAM"),
                artist = id3?.artist ?: text("IART"),
                album = id3?.album ?: text("IPRD"),
                year = id3?.year ?: text("ICRD")?.take(4)?.toIntOrNull(),
                cover = id3?.cover,
            )
        }
        ".dsf" -> {
            val layout = input.dsfLayout()
            layout.id3Offset.takeIf { it != 0L }?.let {
                Id3Writer.readTags(input.id3At(it, layout.end))
            }
        }
        else -> null
    }
}

internal fun patchWavTags(file: File, patch: LocalTagPatch) = replaceContainer(file) { target ->
    val infoKeys = buildSet {
        if (patch.title != null) add("INAM")
        if (patch.artist != null) add("IART")
        if (patch.album != null) add("IPRD")
        if (patch.year != null) add("ICRD")
    }
    rewriteWav(file, target, infoKeys) { old, minimum -> Id3Writer.rewriteTags(old, patch, minimum) }
}

internal fun patchDsfTags(file: File, patch: LocalTagPatch) = replaceContainer(file) { target ->
    rewriteDsf(file, target) { Id3Writer.rewriteTags(it, patch) }
}

internal fun writeWavLyrics(source: File, target: File, lyric: EmbeddedLyrics) =
    rewriteWav(source, target) { old, minimum -> Id3Writer.rewriteLyrics(old, lyric, minimum) }

internal fun writeDsfLyrics(source: File, target: File, lyric: EmbeddedLyrics) =
    rewriteDsf(source, target) { Id3Writer.rewriteLyrics(it, lyric) }

private inline fun replaceContainer(file: File, rewrite: (File) -> Unit) {
    val temp = File.createTempFile(".melora-", ".tag", file.absoluteFile.parentFile)
    try {
        rewrite(temp)
        replaceFile(temp, file, requireAtomicMove = true)
    } finally {
        temp.delete()
    }
}

private inline fun rewriteWav(
    source: File,
    target: File,
    replacedInfoKeys: Set<String> = emptySet(),
    rewriteId3: (ByteArray?, Int) -> ByteArray,
) {
    requireSeparateFile(source, target)
    source.inputStream().channel.use { input ->
        val layout = input.wavLayout()
        require(layout.end == input.size()) { "WAV 在 RIFF 块后有附加数据" }
        val chunk = layout.id3
        val oldTag = chunk?.let { input.id3ForRewrite(it.payloadStart, it.payloadEnd) }
        val oldSlotBytes = chunk?.size ?: 0L
        val tag = rewriteId3(oldTag, minOf(oldSlotBytes, (MAX_ID3_BODY_BYTES + ID3_HEADER_BYTES).toLong()).toInt())
        require(tag.size - ID3_HEADER_BYTES <= MAX_ID3_BODY_BYTES) { "WAV 标签过大" }
        val replacedInfo = if (replacedInfoKeys.isEmpty()) emptyList() else {
            layout.info.flatMap { input.wavInfoFields(it) }.filter { it.id in replacedInfoKeys }
        }
        require(replacedInfo.all { it.size <= MAX_WAV_INFO_BYTES }) { "WAV INFO 标签过大" }
        val fits = chunk != null && tag.size.toLong() <= chunk.size
        val replacesTail = chunk?.end == layout.end
        val added = if (fits) 0L else RIFF_CHUNK_HEADER_BYTES + wordAligned(tag.size.toLong())
        val removed = if (!fits && replacesTail) RIFF_CHUNK_HEADER_BYTES + wordAligned(oldSlotBytes) else 0L
        val riffSize = layout.end + added - removed - RIFF_CHUNK_HEADER_BYTES
        require(riffSize <= MAX_RIFF_SIZE) { "写入后的 WAV 超出 RIFF 大小上限" }
        layout.header.le().putInt(4, riffSize.toInt())

        target.outputStream().channel.use { output ->
            output.writeAll(layout.header)
            if (chunk == null) {
                input.copyRange(WAV_HEADER_BYTES.toLong(), layout.end, output)
            } else {
                input.copyRange(WAV_HEADER_BYTES.toLong(), chunk.start, output)
                when {
                    fits -> output.writeWavChunk(chunk.id, tag, chunk.size.toInt())
                    // 中部标签增大时保留原槽位，避免移动音频和其它块。
                    !replacesTail -> output.writeWavChunk("JUNK", ByteArray(0), chunk.size.toInt())
                }
                input.copyRange(chunk.end, layout.end, output)
            }
            if (!fits) output.writeWavChunk(chunk?.id ?: "id3 ", tag, tag.size)
            // 原有音频和其它块始终保留偏移。只清掉已迁移到 ID3 的 INFO 字段。
            for (info in replacedInfo) {
                output.position(info.start)
                output.writeWavChunk("JUNK", ByteArray(0), info.size.toInt())
            }
        }
    }
}

private inline fun rewriteDsf(source: File, target: File, rewriteId3: (ByteArray?) -> ByteArray) {
    requireSeparateFile(source, target)
    source.inputStream().channel.use { input ->
        val layout = input.dsfLayout()
        require(layout.end == input.size()) { "DSF 文件长度与头部声明不一致" }
        val oldTag = layout.id3Offset.takeIf { it != 0L }?.let { input.id3ForRewrite(it, layout.end) }
        val offset = layout.id3Offset.takeIf { it != 0L } ?: layout.end
        val tag = rewriteId3(oldTag)
        require(tag.size - ID3_HEADER_BYTES <= MAX_ID3_BODY_BYTES) { "DSF 标签过大" }
        val end = Math.addExact(offset, tag.size.toLong())
        layout.header.le().putLong(12, end).putLong(20, offset)

        target.outputStream().channel.use { output ->
            output.writeAll(layout.header)
            input.copyRange(DSF_HEADER_BYTES.toLong(), offset, output)
            output.writeAll(tag)
        }
    }
}

private data class WavChunk(val id: String, val start: Long, val size: Long) {
    val payloadStart get() = start + RIFF_CHUNK_HEADER_BYTES
    val payloadEnd get() = payloadStart + size
    val end get() = payloadStart + wordAligned(size)
}

private data class WavLayout(
    val header: ByteArray,
    val end: Long,
    val id3: WavChunk?,
    val info: List<WavChunk>,
    val audio: List<WavChunk>,
)

private fun SeekableByteChannel.wavLayout(): WavLayout {
    val header = readAt(0L, WAV_HEADER_BYTES)
    require(header.fourCc() == "RIFF" && header.fourCc(8) == "WAVE") { "仅支持标准 RIFF/WAVE 标签" }
    val end = RIFF_CHUNK_HEADER_BYTES + header.le().unsignedInt(4)
    require(end in WAV_HEADER_BYTES.toLong()..size()) { "WAV RIFF 块长度无效" }
    var id3: WavChunk? = null
    val info = mutableListOf<WavChunk>()
    val audio = mutableListOf<WavChunk>()
    var foundFormat = false
    var foundAudio = false
    var offset = WAV_HEADER_BYTES.toLong()
    var chunkCount = 0
    while (offset < end) {
        require(++chunkCount <= MAX_WAV_CHUNKS && end - offset >= RIFF_CHUNK_HEADER_BYTES) { "WAV 块列表无效" }
        val chunkHeader = readAt(offset, RIFF_CHUNK_HEADER_BYTES)
        val name = chunkHeader.fourCc()
        val length = chunkHeader.le().unsignedInt(4)
        val payload = offset + RIFF_CHUNK_HEADER_BYTES
        val next = payload + wordAligned(length)
        require(next <= end) { "WAV 块超出 RIFF 边界" }
        val chunk = WavChunk(name, offset, length)
        when {
            name == "fmt " -> {
                foundFormat = length >= 16
                audio += chunk
            }
            name == "data" -> {
                foundAudio = true
                audio += chunk
            }
            name == "fact" -> audio += chunk
            name == "LIST" && length >= 4 -> when (readAt(payload, 4).fourCc()) {
                "wavl" -> {
                    foundAudio = true
                    audio += chunk
                }
                "INFO" -> info += chunk
                else -> Unit
            }
            name.equals("id3 ", ignoreCase = true) -> {
                require(id3 == null) { "WAV 含有多个 ID3 块" }
                id3 = chunk
            }
        }
        offset = next
    }
    require(foundFormat && foundAudio) { "WAV 缺少格式块或音频块" }
    return WavLayout(header, end, id3, info, audio)
}

private fun SeekableByteChannel.wavInfoFields(info: WavChunk): List<WavChunk> {
    val fields = mutableListOf<WavChunk>()
    var offset = info.payloadStart + 4
    while (offset < info.payloadEnd) {
        require(fields.size < MAX_WAV_CHUNKS && info.payloadEnd - offset >= RIFF_CHUNK_HEADER_BYTES) {
            "WAV INFO 标签结构无效"
        }
        val header = readAt(offset, RIFF_CHUNK_HEADER_BYTES)
        val field = WavChunk(header.fourCc(), offset, header.le().unsignedInt(4))
        require(field.end <= info.payloadEnd) { "WAV INFO 标签超出边界" }
        fields += field
        offset = field.end
    }
    return fields
}

private fun SeekableByteChannel.wavInfoText(field: WavChunk): String? {
    if (field.size !in 1..MAX_WAV_INFO_BYTES.toLong()) return null
    val bytes = readAt(field.payloadStart, field.size.toInt())
    val end = bytes.indexOf(0).takeIf { it >= 0 } ?: bytes.size
    val value = runCatching {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, end)).toString()
    }.getOrElse { String(bytes, 0, end, Charsets.ISO_8859_1) }
    return value.trim().takeIf(String::isNotEmpty)
}

private data class DsfLayout(val header: ByteArray, val end: Long, val id3Offset: Long)

private fun SeekableByteChannel.dsfLayout(): DsfLayout {
    val header = readAt(0L, DSF_HEADER_BYTES)
    val sizes = header.le()
    val end = sizes.getLong(12)
    val metadata = sizes.getLong(20)
    val minSize = (DSF_HEADER_BYTES + DSF_FORMAT_BYTES + DSF_CHUNK_HEADER_BYTES).toLong()
    require(header.fourCc() == "DSD " && sizes.getLong(4) == DSF_HEADER_BYTES.toLong() && end in minSize..size()) {
        "DSF 文件头或长度无效"
    }

    val format = readAt(DSF_HEADER_BYTES.toLong(), 20)
    val fields = format.le()
    val formatSize = fields.getLong(4)
    require(format.fourCc() == "fmt " &&
        formatSize in DSF_FORMAT_BYTES.toLong()..end - DSF_HEADER_BYTES - DSF_CHUNK_HEADER_BYTES &&
        fields.getInt(12) == 1 && fields.getInt(16) == 0) { "DSF 格式块无效" }
    val dataOffset = DSF_HEADER_BYTES + formatSize
    val data = readAt(dataOffset, DSF_CHUNK_HEADER_BYTES)
    val dataSize = data.le().getLong(4)
    require(data.fourCc() == "data" && dataSize in DSF_CHUNK_HEADER_BYTES.toLong()..end - dataOffset) {
        "DSF 音频块无效"
    }
    val dataEnd = dataOffset + dataSize
    require(metadata == 0L || metadata in dataEnd..end - ID3_HEADER_BYTES) { "DSF 标签指针无效" }
    return DsfLayout(header, end, metadata)
}

/** 仅把声明的 ID3 标签交给通用解析器，避免将容器再次传入分派入口。 */
private fun SeekableByteChannel.id3At(offset: Long, limit: Long): ByteArray {
    require(limit - offset >= ID3_HEADER_BYTES) { "ID3 头不完整" }
    val prefix = requireNotNull(readAt(offset, ID3_HEADER_BYTES).inputStream().buffered().readId3Prefix()) {
        "容器中的 ID3 标签无效"
    }
    val length = ID3_HEADER_BYTES + prefix.bodySize + prefix.footerSize
    require(prefix.bodySize <= MAX_ID3_BODY_BYTES && length.toLong() <= limit - offset) { "容器中的 ID3 标签长度无效" }
    return readAt(offset, length)
}

private fun SeekableByteChannel.id3ForRewrite(offset: Long, limit: Long): ByteArray {
    val tag = id3At(offset, limit)
    if (tag[3].toInt() == 4 && tag[5].toInt() and 0x10 != 0) {
        val footer = tag.size - ID3_HEADER_BYTES
        require(String(tag, footer, 3, Charsets.US_ASCII) == "3DI" &&
            (3 until ID3_HEADER_BYTES).all { tag[it] == tag[footer + it] }) { "ID3 尾标记无效" }
    }
    var end = offset + tag.size
    require(limit - end <= MAX_ID3_BODY_BYTES) { "ID3 标签后的填充过大" }
    while (end < limit) {
        val padding = readAt(end, minOf(limit - end, DEFAULT_BUFFER_SIZE.toLong()).toInt())
        require(padding.all { it == 0.toByte() }) { "ID3 标签后有未知数据" }
        end += padding.size
    }
    return tag
}

private fun FileChannel.writeWavChunk(id: String, data: ByteArray, size: Int) {
    val header = ByteBuffer.allocate(RIFF_CHUNK_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        .put(id.toByteArray(Charsets.US_ASCII)).putInt(size).array()
    writeAll(header)
    writeAll(data)
    var padding = wordAligned(size.toLong()) - data.size
    if (padding == 0L) return
    val zeros = ByteArray(minOf(padding, DEFAULT_BUFFER_SIZE.toLong()).toInt())
    while (padding > 0) {
        val count = minOf(padding, zeros.size.toLong()).toInt()
        writeAll(zeros, count)
        padding -= count
    }
}

private fun requireSeparateFile(source: File, target: File) {
    require(!target.exists() || !Files.isSameFile(source.toPath(), target.toPath())) { "标签输出必须使用临时文件" }
}

private fun FileChannel.copyRange(start: Long, end: Long, output: FileChannel) {
    var position = start
    while (position < end) {
        val copied = transferTo(position, end - position, output)
        if (copied <= 0) throw EOFException("音频文件在写入前发生变化")
        position += copied
    }
}

private fun FileChannel.writeAll(bytes: ByteArray, count: Int = bytes.size) {
    val buffer = ByteBuffer.wrap(bytes, 0, count)
    while (buffer.hasRemaining()) if (write(buffer) <= 0) throw IOException("写入标签失败")
}

private inline fun <T> readId3Container(read: () -> T?): T? = try {
    read()
} catch (_: IllegalArgumentException) {
    null
} catch (_: IOException) {
    null
}

private fun wordAligned(size: Long): Long = size + (size and 1L)
private fun ByteArray.fourCc(offset: Int = 0): String = String(this, offset, 4, Charsets.US_ASCII)
private fun ByteArray.le(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.unsignedInt(offset: Int): Long = getInt(offset).toLong() and MAX_RIFF_SIZE
