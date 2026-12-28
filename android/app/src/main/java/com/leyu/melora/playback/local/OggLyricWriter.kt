package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.FlacMetadataWriter
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.decodeFlacPicture
import com.leyu.melora.playback.replaceFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

/** 把单逻辑流的 Ogg Vorbis 或 Opus 写到临时文件，音频包和时间戳保持原样。 */
internal fun writeOggLyrics(source: File, target: File, lyric: EmbeddedLyrics) {
    val entries = listOfNotNull(
        lyric.plain.takeIf(String::isNotBlank)?.let { "LYRICS=$it" },
        lyric.ttml.takeIf(String::isNotBlank)?.let { "${EmbeddedLyrics.TTML_FIELD}=$it" },
    )
    writeOggComments(source, target, oggLyricFields, entries)
}

/** 对待写入的私有文件副本修改 Vorbis Comment，适用于 Ogg Vorbis 与 Opus。 */
internal fun patchOggTags(file: File, patch: LocalTagPatch) {
    val values = buildMap {
        patch.title?.let { put("TITLE", it) }
        patch.artist?.let { put("ARTIST", it) }
        patch.album?.let { put("ALBUM", it) }
        patch.year?.let { put("DATE", if (it == 0) "" else it.toString()) }
        patch.lyrics?.let { put("LYRICS", it) }
        patch.cover?.let { cover ->
            val picture = if (cover.isEmpty()) "" else Base64.getEncoder().encodeToString(FlacMetadataWriter.buildPicture(cover))
            put(OGG_PICTURE, picture)
        }
    }
    if (values.isEmpty()) return
    val removed = buildSet {
        addAll(values.keys)
        if (patch.year != null) add("YEAR")
        if (patch.lyrics != null) {
            addAll(oggLyricFields)
            add("SYNCEDLYRICS")
        }
        if (patch.cover != null) {
            add("COVERART")
            add("COVERARTMIME")
        }
    }
    val entries = values.mapNotNull { (name, value) -> value.takeIf(String::isNotEmpty)?.let { "$name=$it" } }
    val temp = File.createTempFile(".melora-", ".tag", file.absoluteFile.parentFile)
    try {
        writeOggComments(file, temp, removed, entries)
        replaceFile(temp, file, requireAtomicMove = true)
    } finally {
        temp.delete()
    }
}

private fun writeOggComments(source: File, target: File, keys: Set<String>, entries: List<String>) {
    require(!target.exists() || !Files.isSameFile(source.toPath(), target.toPath())) { "Ogg 输出必须使用临时文件" }
    DataInputStream(source.inputStream().buffered()).use { input ->
        target.outputStream().buffered().use { output ->
            OggCommentRewrite(input, output).write(keys, entries)
        }
    }
}

private val vorbisSetupPrefix = "\u0005vorbis".toByteArray(Charsets.US_ASCII)

/** 摘要保留编解码头与音频包，注释内容和页边界不参与比较。 */
internal fun oggAudioDigest(file: File): ByteArray = DataInputStream(file.inputStream().buffered()).use { input ->
    val stream = OggSingleStream(input)
    val page = stream.page
    stream.readPage()
    val codec = page.identificationCodec()
    val firstAudioPacket = if (codec == OggAudioCodec.Vorbis) 3L else 2L
    val digest = MessageDigest.getInstance("SHA-256")
    var packet = 0L
    var startsPacket = true
    var endGranule = -1L
    while (true) {
        var offset = 0
        for (segment in 0 until page.segmentCount) {
            val size = page.segmentSize(segment)
            if (startsPacket) {
                when {
                    packet == 1L -> require(page.payloadStartsWith(codec.commentPrefix, size, offset)) { "Ogg 注释包缺失" }
                    packet == 2L && codec == OggAudioCodec.Vorbis ->
                        require(page.payloadStartsWith(vorbisSetupPrefix, size, offset)) { "Vorbis 设置包缺失" }
                }
            }
            if (packet != 1L) {
                // 包长的 lacing 编码固定。保留它可区分字节相同而包切分不同的录音。
                digest.update(size.toByte())
                digest.update(page.bytes, page.payloadOffset + offset, size)
            }
            offset += size
            startsPacket = size < OGG_SEGMENT_LIMIT
            if (startsPacket) packet++
        }
        if (packet > firstAudioPacket && page.granule >= 0) endGranule = page.granule
        if (page.last) break
        stream.readPage()
    }
    stream.requireEnd()
    require(packet >= firstAudioPacket) { "Ogg 编解码头不完整" }
    // EOS 的采样位置决定最后一个音频包的有效长度。
    digest.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(endGranule).array())
    digest.digest()
}

private class OggSingleStream(private val input: DataInputStream) {
    val page = OggPage()
    private var serial = 0
    private var inputSequence = 0L
    private var packetContinues = false

    fun readPage() {
        require(page.read(input)) { "Ogg 页缺失或损坏" }
        require(oggChecksum(page.bytes, page.size) == page.checksum) { "Ogg 页校验失败" }
        if (inputSequence == 0L) serial = page.serial
        require(page.serial == serial && page.first == (inputSequence == 0L)) { "暂不支持写入多逻辑流 Ogg 文件" }
        require(page.sequence == inputSequence.toInt() && page.flags < 8 && page.continued == packetContinues) {
            "Ogg 页序号或续包标记无效"
        }
        require(page.segmentCount > 0 || (page.last && !packetContinues)) { "Ogg 页没有分段" }
        packetContinues = page.segmentCount > 0 && page.segmentSize(page.segmentCount - 1) == OGG_SEGMENT_LIMIT
        require(!page.last || !packetContinues) { "Ogg 最后一个包不完整" }
        inputSequence++
    }

    fun requireEnd() {
        require(input.read() == -1) { "暂不支持写入串接的 Ogg 文件" }
    }
}

private fun OggPage.identificationCodec(): OggAudioCodec {
    val identification = packetPart()
    val codec = requireNotNull(OggAudioCodec.entries.firstOrNull { it.identifies(this, identification) }) {
        "仅支持改写 Ogg Vorbis 和 Opus 标签"
    }
    require(identification.endSegment == segmentCount) { "Ogg 识别包必须独占首页" }
    return codec
}

private class OggCommentRewrite(input: DataInputStream, private val output: OutputStream) {
    private val stream = OggSingleStream(input)
    private val page = stream.page
    private val originalPage = ByteBuffer.wrap(page.bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val newPage = ByteBuffer.allocate(OGG_MAX_PAGE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var outputSequence = 0

    fun write(keys: Set<String>, entries: List<String>) {
        stream.readPage()
        val codec = page.identificationCodec()
        requireHeaderPage(page.packetPart())
        writeOriginalPage()

        val (oldComment, commentEnd) = readComment(codec)
        if (codec == OggAudioCodec.Opus) {
            require(commentEnd.endSegment == page.segmentCount) { "Opus 注释与音频不能共用一页" }
        }
        writeCommentPages(rewriteComment(oldComment, codec, keys, entries))
        if (codec == OggAudioCodec.Vorbis) writeVorbisSetup(commentEnd)

        do {
            stream.readPage()
            writeOriginalPage()
        } while (!page.last)
        stream.requireEnd()
    }

    private fun requireHeaderPage(part: OggPacketPart) {
        require(!page.last && (page.granule == 0L || (!part.complete && page.granule == -1L))) { "Ogg 头部时间戳无效" }
    }

    private fun readComment(codec: OggAudioCodec): Pair<ByteArray, OggPacketPart> {
        val packet = ByteArrayOutputStream()
        val prefix = codec.commentPrefix
        repeat(MAX_OGG_HEADER_PAGES) { index ->
            stream.readPage()
            val part = page.packetPart()
            requireHeaderPage(part)
            require(index != 0 || page.payloadStartsWith(prefix, part.byteCount)) { "Ogg 注释包缺失" }
            require(packet.size() + part.byteCount <= prefix.size + MAX_OGG_COMMENT_BYTES) { "Ogg 注释包过大" }
            packet.write(page.bytes, page.payloadOffset, part.byteCount)
            if (part.complete) return packet.toByteArray() to part
        }
        error("Ogg 注释页过多")
    }

    private fun writeCommentPages(packet: ByteArray) {
        var remainingSegments = packet.size / OGG_SEGMENT_LIMIT + 1
        var offset = 0
        while (remainingSegments > 0) {
            val count = minOf(remainingSegments, OGG_SEGMENT_LIMIT)
            remainingSegments -= count
            val complete = remainingSegments == 0
            val lacing = ByteArray(count) { OGG_SEGMENT_LIMIT.toByte() }
            if (complete) lacing[count - 1] = (packet.size % OGG_SEGMENT_LIMIT).toByte()
            val length = if (complete) packet.size - offset else count * OGG_SEGMENT_LIMIT
            val flags = if (offset == 0) 0 else OGG_PAGE_CONTINUED
            writeNewPage(flags, if (complete) 0L else -1L, lacing, packet, offset, length)
            offset += length
        }
    }

    private fun writeVorbisSetup(commentEnd: OggPacketPart) {
        val sharedPage = commentEnd.endSegment < page.segmentCount
        if (!sharedPage) stream.readPage()
        val firstSegment = if (sharedPage) commentEnd.endSegment else 0
        val firstByte = if (sharedPage) commentEnd.byteCount else 0
        var part = page.packetPart(firstSegment)
        require(page.payloadStartsWith(vorbisSetupPrefix, part.byteCount, firstByte)) { "Vorbis 设置包缺失" }
        repeat(MAX_OGG_HEADER_PAGES) { index ->
            requireHeaderPage(part)
            require(part.endSegment == page.segmentCount) { "Vorbis 设置包结束后必须另起音频页" }
            if (sharedPage && index == 0) {
                // 旧注释后的设置包仍按原分段保存，分离后的页从新包开始。
                val lacing = page.bytes.copyOfRange(OGG_PAGE_HEADER_BYTES + firstSegment, page.payloadOffset)
                writeNewPage(0, if (part.complete) 0L else -1L, lacing, page.bytes, page.payloadOffset + firstByte, part.byteCount)
            } else {
                writeOriginalPage()
            }
            if (part.complete) return
            stream.readPage()
            part = page.packetPart()
        }
        error("Vorbis 设置页过多")
    }

    private fun writeOriginalPage() {
        val sequence = outputSequence++
        if (page.sequence != sequence) {
            originalPage.putInt(18, sequence)
            originalPage.putInt(22, oggChecksum(page.bytes, page.size))
        }
        output.write(page.bytes, 0, page.size)
    }

    private fun writeNewPage(flags: Int, granule: Long, lacing: ByteArray, payload: ByteArray, offset: Int, length: Int) {
        newPage.clear()
        newPage.putInt(OGG_PAGE_MAGIC)
        newPage.put(0)
        newPage.put(flags.toByte())
        newPage.putLong(granule)
        newPage.putInt(page.serial)
        newPage.putInt(outputSequence++)
        newPage.putInt(0)
        newPage.put(lacing.size.toByte())
        newPage.put(lacing)
        newPage.put(payload, offset, length)
        val size = newPage.position()
        val bytes = newPage.array()
        newPage.putInt(22, oggChecksum(bytes, size))
        output.write(bytes, 0, size)
    }
}

private fun rewriteComment(packet: ByteArray, codec: OggAudioCodec, keys: Set<String>, entries: List<String>): ByteArray {
    val (vendorEnd, suffixStart, fields) = parseOggCommentTable(packet, codec.commentPrefix.size)
    if (OGG_PICTURE in keys) {
        val pictures = fields.filter { it.name == OGG_PICTURE || it.name == "COVERART" }
        require(pictures.size <= 1) { "Ogg 含多张内嵌图片，请保留原封面后写入其他信息" }
        pictures.singleOrNull()?.takeIf { it.name == OGG_PICTURE }?.let { picture ->
            val type = decodeOggBase64(picture.valueIn(packet))?.let(::decodeFlacPicture)?.type
            require(type == 0 || type == 3) { "Ogg 图片用途特殊或数据异常，请保留原封面后写入其他信息" }
        }
    }
    val retained = fields.filterNot { it.name in keys }
    if (codec == OggAudioCodec.Vorbis) {
        require(suffixStart < packet.size && packet[suffixStart].toInt() and 1 != 0) { "Vorbis 注释结束标记无效" }
    }
    val additions = entries.map { it.toByteArray(Charsets.UTF_8) }
    val resultSize = vendorEnd + 4L + packet.size - suffixStart +
        retained.sumOf { it.end - it.start } + additions.sumOf { it.size + 4L }
    require(resultSize <= codec.commentPrefix.size + MAX_OGG_COMMENT_BYTES &&
        retained.size + additions.size <= MAX_OGG_COMMENT_FIELDS) { "Ogg 标签或注释过大" }
    return ByteArrayOutputStream(resultSize.toInt()).apply {
        write(packet, 0, vendorEnd)
        writeLeInt(retained.size + additions.size)
        retained.forEach { write(packet, it.start, it.end - it.start) }
        additions.forEach {
            writeLeInt(it.size)
            write(it)
        }
        // 保留 Vorbis 的结束位以及 Opus 注释列表后的扩展数据。
        write(packet, suffixStart, packet.size - suffixStart)
    }.toByteArray()
}

private fun ByteArrayOutputStream.writeLeInt(value: Int) {
    repeat(4) { write(value ushr (it * 8)) }
}

// 每张表包含一个字节在 4 字节组内相应位置的 CRC 贡献。
private val oggChecksumTables = Array(4) { offset ->
    IntArray(256) { index ->
        var value = index shl 24
        repeat(8 * (offset + 1)) { value = (value shl 1) xor if (value < 0) 0x04c11db7 else 0 }
        value
    }
}

internal fun oggChecksum(bytes: ByteArray, size: Int): Int {
    val tables = oggChecksumTables
    var crc = 0
    // 校验字段占第 22..25 字节，按零计入。余数一起在头部处理，后续每组正好 4 字节。
    val start = 26 + (size - 26) % 4
    for (index in 0 until start) {
        val byte = if (index in 22..25) 0 else bytes[index].toInt() and 0xff
        crc = (crc shl 8) xor tables[0][(crc ushr 24) xor byte]
    }
    for (i in start until size step 4) {
        crc = tables[3][(crc ushr 24) xor (bytes[i].toInt() and 0xff)] xor
            tables[2][((crc ushr 16) xor bytes[i + 1].toInt()) and 0xff] xor
            tables[1][((crc ushr 8) xor bytes[i + 2].toInt()) and 0xff] xor
            tables[0][(crc xor bytes[i + 3].toInt()) and 0xff]
    }
    return crc
}
