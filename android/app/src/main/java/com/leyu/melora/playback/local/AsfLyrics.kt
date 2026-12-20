package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.MAX_EMBEDDED_COVER_BYTES
import com.leyu.melora.playback.replaceFile
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal fun asfAudioDigest(file: File): ByteArray = file.inputStream().channel.use { AsfFile(it).audioDigest(file) }

internal fun readAsfLyrics(input: SeekableByteChannel): EmbeddedLyrics? = readAsf(input, AsfFile::readLyrics)

internal fun readAsfTags(input: SeekableByteChannel): LocalTagPatch? = readAsf(input, AsfFile::readTags)

private inline fun <T> readAsf(input: SeekableByteChannel, read: (AsfFile) -> T): T? = try {
    read(AsfFile(input))
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/** 在临时文件中改写 ASF 标签。音频包和相对 Data Object 的索引位置保持原样。 */
internal fun writeAsfLyrics(source: File, target: File, lyric: EmbeddedLyrics) {
    require(source.canonicalFile != target.canonicalFile) { "WMA 歌词需写入临时文件" }
    require(!lyric.isBlank) { "WMA 歌词为空" }
    val changes = mapOf(AsfField.Plain to lyric.plain.asfValue(), AsfField.Ttml to lyric.ttml.asfValue())
    source.inputStream().use { AsfFile(it.channel).writeTags(target, changes) }
}

/** 仅接收应用私有的工作副本，提交原媒体文件由调用方负责。 */
internal fun patchAsfTags(file: File, patch: LocalTagPatch) {
    patch.validate()
    val changes = buildMap {
        patch.title?.let { put(AsfField.Title, it.asfValue()) }
        patch.artist?.let { put(AsfField.Artist, it.asfValue()) }
        patch.album?.let { put(AsfField.Album, it.asfValue()) }
        patch.year?.let { put(AsfField.Year, if (it == 0) ByteArray(0) else it.toString().toAsfText()) }
        patch.lyrics?.let {
            put(AsfField.Plain, it.asfValue())
            put(AsfField.Ttml, ByteArray(0))
        }
        patch.cover?.let { put(AsfField.Cover, if (it.isEmpty()) it else asfPicture(it)) }
    }
    val target = File.createTempFile(".melora-wma-", ".tmp", file.absoluteFile.parentFile)
    try {
        file.inputStream().use { AsfFile(it.channel).writeTags(target, changes) }
        replaceFile(target, file, requireAtomicMove = true)
    } finally {
        target.delete()
    }
}

private const val OBJECT_HEADER = 24
private const val HEADER_PREFIX = 30
private const val EXTENSION_PREFIX = 22
private const val MAX_LYRIC_BYTES = 8 * 1024 * 1024
private const val ASF_BINARY = 1
private const val FRONT_COVER = 3
private val audioMedia = guid("F8699E40-5B4D-11CF-A8FD-00805F5C442B")
private val extensionReserved = guid("ABD3D211-A9BA-11CF-8EE6-00C00C205365")

private fun guid(text: String): ByteArray = guid(UUID.fromString(text))

private fun guid(id: UUID): ByteArray = leBytes(16) {
    val high = id.mostSignificantBits
    putInt((high ushr 32).toInt())
    putShort((high ushr 16).toShort())
    putShort(high.toShort())
    order(ByteOrder.BIG_ENDIAN).putLong(id.leastSignificantBits)
}

private enum class AsfKind(id: String) {
    Header("75B22630-668E-11CF-A6D9-00AA0062CE6C"),
    Data("75B22636-668E-11CF-A6D9-00AA0062CE6C"),
    FileProperties("8CABDCA1-A947-11CF-8EE4-00C00C205365"),
    StreamProperties("B7DC0791-A9B7-11CF-8EE6-00C00C205365"),
    HeaderExtension("5FBF03B5-A92E-11CF-8EE3-00C00C205365"),
    ContentDescription("75B22633-668E-11CF-A6D9-00AA0062CE6C"),
    ExtendedContent("D2D0A440-E307-11D2-97F0-00A0C95EA850"),
    Metadata("C5F8CBEA-5BAF-4877-8467-AA8C44FA4CCA"),
    MetadataLibrary("44231C94-9498-49D1-A141-1D134E457054"),
    Padding("1806D474-CADF-4509-A4BA-9AABCB96AAE8"),
    SimpleIndex("33000890-E5B1-11CF-89F4-00A0C90349CB"),
    Index("D6E229D3-35DA-11D1-9034-00A0C90349BE"),
    MediaIndex("FEB103F8-12AD-4C64-840F-2A1D2F7AD48C"),
    TimecodeIndex("3CB73FD0-0C4A-4803-953D-EDF7B6228F0C"),
    ContentEncryption("2211B3FB-BD23-11D2-B4B7-00A0C955FC6E"),
    ExtendedEncryption("298AE614-2622-4C17-B935-DAE07EE9289C"),
    AdvancedEncryption("43058533-6981-49E6-9B74-AD12CB86D58C"),
    DigitalSignature("2211B3FC-BD23-11D2-B4B7-00A0C955FC6E");

    val guid = guid(id)
}

private data class AsfObject(val kind: AsfKind?, val start: Long, val size: Long) {
    val body: Long get() = start + OBJECT_HEADER
    val end: Long get() = start + size
}

private enum class AsfField(val key: String, val type: Int = 0) {
    Title("Title"),
    Artist("Author"),
    Album("WM/AlbumTitle"),
    Year("WM/Year"),
    Plain("WM/Lyrics"),
    Ttml(EmbeddedLyrics.TTML_FIELD),
    Cover("WM/Picture", ASF_BINARY),
}

private data class AsfDescriptor(
    val field: AsfField?,
    val stream: Int,
    val type: Int,
    val start: Long,
    val value: Long,
    val size: Long,
) {
    val end: Long get() = value + size
}

private class AsfFile(private val input: SeekableByteChannel) {
    private val length = input.size()
    private val header = readObject(0, length).also {
        require(it.kind == AsfKind.Header && it.size >= HEADER_PREFIX) { "无效的 WMA 文件头" }
    }
    private val headerBytes = input.readAt(header.body, 6)
    private val children = readObjects(HEADER_PREFIX.toLong(), header.end).also {
        require(it.size.toLong() == headerBytes.littleEndian().uint()) { "WMA 文件头对象数量不符" }
    }
    private val extension = children.unique(AsfKind.HeaderExtension)
    private val extensionHeader = extension?.let {
        require(it.size >= OBJECT_HEADER + EXTENSION_PREFIX) { "WMA 扩展文件头不完整" }
        input.readAt(it.body, EXTENSION_PREFIX)
    }
    private val extended = extension?.let {
        val dataStart = it.body + EXTENSION_PREFIX
        require(extensionHeader!!.littleEndian().getInt(18).toLong() and 0xFFFF_FFFFL == it.end - dataStart) {
            "WMA 扩展文件头长度不符"
        }
        readObjects(dataStart, it.end)
    }.orEmpty()
    private val streamProperties = (children + extended).filter { it.kind == AsfKind.StreamProperties }
    private val streams = streamProperties.map {
        require(it.size >= 78) { "WMA 音频流信息不完整" }
        val info = input.readAt(it.body, 50).littleEndian()
        val streamType = info.array().copyOf(16)
        val flags = info.getShort(48).toInt() and 0xFFFF
        flags to streamType.contentEquals(audioMedia)
    }
    private val audioStream = streams.filter { it.second }.singleOrNull()?.first?.and(0x7F)
    private val descriptors by lazy {
        (children + extended).filter {
            it.kind == AsfKind.ExtendedContent || it.kind == AsfKind.Metadata || it.kind == AsfKind.MetadataLibrary
        }.associateWith(::readDescriptors)
    }
    private val selectedRecords get() = sequence {
        for (stream in listOfNotNull(0, audioStream).distinct()) {
            for (records in descriptors.values) yieldAll(records.asSequence().filter { it.stream == stream })
        }
    }
    private val description by lazy { children.unique(AsfKind.ContentDescription) }
    private val copyBuffer by lazy { ByteBuffer.allocate(64 * 1024) }

    fun readLyrics(): EmbeddedLyrics? {
        var plain = ""
        var ttml = ""
        var bytesLeft = MAX_LYRIC_BYTES
        for (record in selectedRecords) {
            val field = record.field
            if (field != AsfField.Plain && field != AsfField.Ttml) continue
            if (field == AsfField.Plain && plain.isNotBlank() || field == AsfField.Ttml && ttml.isNotBlank()) continue
            val text = readText(record, bytesLeft) ?: continue
            bytesLeft -= record.size.toInt()
            if (field == AsfField.Plain) plain = text else ttml = text
            if (plain.isNotBlank() && ttml.isNotBlank()) break
        }
        return EmbeddedLyrics(plain, ttml).takeUnless { it.isBlank }
    }

    fun readTags(): LocalTagPatch? {
        val basic = description?.let(::readDescription)
        fun tag(field: AsfField): String? = selectedRecords.firstNotNullOfOrNull { record ->
            if (record.field == field) readText(record, 0xFFFF)?.takeIf(String::isNotBlank) else null
        }
        val title = basic?.get(0)?.asfText()?.takeIf(String::isNotBlank) ?: tag(AsfField.Title)
        val artist = basic?.get(1)?.asfText()?.takeIf(String::isNotBlank) ?: tag(AsfField.Artist)
        val year = selectedRecords.firstNotNullOfOrNull { if (it.field == AsfField.Year) readYear(it) else null }
        val picture = selectedRecords.mapNotNull { if (it.field == AsfField.Cover) picture(it) else null }
            .maxByOrNull { if (it.type == FRONT_COVER) 1 else 0 }
        return LocalTagPatch(title, artist, tag(AsfField.Album), year,
            cover = picture?.let { input.readAt(it.offset, it.size) }).takeIf { it.fields.isNotEmpty() }
    }

    private fun readText(record: AsfDescriptor, limit: Int): String? =
        if (record.type == 0 && record.size in 2..limit.toLong() && record.size % 2 == 0L) {
            input.readAt(record.value, record.size.toInt()).asfText()
        } else null

    private fun readYear(record: AsfDescriptor): Int? {
        val year = when {
            record.type == 0 -> readText(record, 32)?.trim()?.take(4)?.toLongOrNull()
            record.type == 3 && record.size == 4L -> input.readAt(record.value, 4).littleEndian().uint()
            record.type == 4 && record.size == 8L -> input.readAt(record.value, 8).littleEndian().long
            record.type == 5 && record.size == 2L -> input.readAt(record.value, 2).littleEndian().ushort().toLong()
            else -> null
        }
        return year?.takeIf { it in 1000..9999 }?.toInt()
    }

    private data class Picture(val type: Int, val offset: Long, val size: Int)

    private fun picture(record: AsfDescriptor): Picture? {
        if (record.type != ASF_BINARY || record.size < 9) return null
        val prefix = input.readAt(record.value, 5).littleEndian()
        val type = prefix.get().toInt() and 0xFF
        val imageSize = prefix.uint()
        val stringBytes = record.size - imageSize - 5
        if (imageSize !in 1..MAX_EMBEDDED_COVER_BYTES.toLong() || stringBytes !in 4..0xFFFFL * 2L ||
            stringBytes % 2 != 0L
        ) return null
        val names = input.readAt(record.value + 5, stringBytes.toInt()).littleEndian()
        var terminated = 0
        while (names.hasRemaining() && terminated < 2) {
            if (names.short == 0.toShort()) terminated++
        }
        if (terminated != 2 || names.hasRemaining()) return null
        return Picture(type, record.value + 5 + stringBytes, imageSize.toInt())
    }

    private fun readDescription(obj: AsfObject): List<ByteArray> {
        val cursor = Cursor(input, obj.body, obj.end)
        val sizes = cursor.take(10).littleEndian()
        return List(5) {
            val size = sizes.ushort()
            require(size % 2 == 0) { "WMA 内容描述长度无效" }
            cursor.take(size)
        }.also { require(cursor.position == obj.end) { "WMA 内容描述长度不符" } }
    }

    fun writeTags(target: File, changes: Map<AsfField, ByteArray>) {
        val protectedKinds = setOf(AsfKind.ContentEncryption, AsfKind.ExtendedEncryption,
            AsfKind.AdvancedEncryption, AsfKind.DigitalSignature)
        require((children + extended).none { it.kind in protectedKinds } && streams.none { it.first and 0x8000 != 0 }) {
            "WMA 文件受保护，无法改写标签"
        }
        val (properties, previousId, data) = audioLayout()
        val indexes = readObjects(data.end, length)
        for (index in indexes) {
            when (index.kind) {
                AsfKind.SimpleIndex -> {
                    require(index.size >= 56) { "WMA 简单索引不完整" }
                    val info = input.readAt(index.body, 32)
                    val indexId = info.copyOf(16)
                    require((indexId.all { it == 0.toByte() } || indexId.contentEquals(previousId)) &&
                        info.littleEndian().getInt(28).toLong().and(0xFFFF_FFFFL) * 6 == index.size - 56
                    ) { "WMA 简单索引无效" }
                }
                AsfKind.Index, AsfKind.MediaIndex, AsfKind.TimecodeIndex ->
                    require(index.size >= 34) { "WMA 索引不完整" }
                else -> error("WMA 文件含无法安全改写的顶层对象")
            }
        }

        val main = children.filterNot { it.kind == AsfKind.Padding }
        val parts = editMetadata(main, changes)
        val remaining = header.size - HEADER_PREFIX - parts.sumOf { it.size }
        if (remaining >= OBJECT_HEADER) {
            val padding = Part(remaining - OBJECT_HEADER) { it.position(it.position() + remaining - OBJECT_HEADER) }
            parts += objectPart(AsfKind.Padding, listOf(padding))
        }
        val headerSize = parts.sumOf { it.size } + HEADER_PREFIX
        val fileSize = Math.addExact(length - header.size, headerSize)
        val id = guid(UUID.randomUUID())
        parts[main.indexOf(properties)] = objectPart(AsfKind.FileProperties, listOf(
            bytes(id), bytes(leBytes(8) { putLong(fileSize) }), range(properties.body + 24, properties.end),
        ))
        // 标准索引按包序号或 Data Object 内偏移定位。只更新引用同一文件的 ID。
        val tail = listOf(data) + indexes
        target.outputStream().use { stream ->
            val out = stream.channel
            val prefix = bytes(leBytes(6) {
                putInt(parts.size)
                put(headerBytes, 4, 2)
            })
            objectPart(AsfKind.Header, listOf(prefix) + parts).emit(out)
            for (obj in tail) {
                if (obj.kind == AsfKind.Data || obj.kind == AsfKind.SimpleIndex) {
                    range(obj.start, obj.body).emit(out)
                    bytes(id).emit(out)
                    range(obj.body + 16, obj.end).emit(out)
                } else original(obj).emit(out)
            }
            check(out.position() == fileSize) { "WMA 写入长度不符" }
        }
    }

    private data class AudioLayout(val properties: AsfObject, val id: ByteArray, val data: AsfObject)

    private fun audioLayout(): AudioLayout {
        val properties = requireNotNull(children.unique(AsfKind.FileProperties)) { "WMA 缺少文件属性" }
        require(properties.size >= 104 && streams.any { it.second }) { "无法确认 WMA 音频流" }
        val props = input.readAt(properties.body, 68).littleEndian()
        val id = props.array().copyOf(16)
        require(props.getLong(16) == length && props.getInt(64) and 1 == 0) { "WMA 文件不完整或属于广播流" }
        val data = readObject(header.end, length)
        require(data.kind == AsfKind.Data && data.size >= 50 && input.readAt(data.body, 16).contentEquals(id) &&
            input.readAt(data.body + 16, 8).littleEndian().long == props.getLong(32)
        ) { "WMA 音频数据无效" }
        return AudioLayout(properties, id, data)
    }

    fun audioDigest(file: File): ByteArray {
        val (properties, _, data) = audioLayout()
        val digest = MessageDigest.getInstance("SHA-256")
        // 写标签会更新文件 ID 和长度，流属性、包数量和原始数据包需要保留。
        val fixedProperties = properties.body + 24
        digest.update(file.audioRangeDigest(fixedProperties, properties.end - fixedProperties))
        streamProperties.forEach { digest.update(file.audioRangeDigest(it.start, it.size)) }
        val packets = data.body + 16
        digest.update(file.audioRangeDigest(packets, data.end - packets))
        return digest.digest()
    }

    private fun editMetadata(main: List<AsfObject>, changes: Map<AsfField, ByteArray>): MutableList<Part> {
        require(changes.keys.filter { it == AsfField.Plain || it == AsfField.Ttml }
            .sumOf { changes.getValue(it).size.toLong() } <= MAX_LYRIC_BYTES) { "WMA 歌词过大" }
        if (AsfField.Cover in changes) {
            val pictures = selectedRecords.filter { it.field == AsfField.Cover }.toList()
            require(pictures.size <= 1 && pictures.all { picture(it)?.type in setOf(0, FRONT_COVER) }) {
                "WMA 含多张或特殊用途的内嵌图片，请保留原封面后写入其他信息"
            }
        }
        val values = changes.entries.filter { (field, value) ->
            field != AsfField.Title && field != AsfField.Artist && value.isNotEmpty()
        }
        val (short, long) = values.partition { it.value.size <= 0xFFFF }
        val descriptionPart = if (AsfField.Title in changes || AsfField.Artist in changes) {
            val previous = description?.let(::readDescription)
            val fields = List(5) { index ->
                val changed = when (index) {
                    0 -> changes[AsfField.Title]
                    1 -> changes[AsfField.Artist]
                    else -> null
                }
                changed ?: previous?.get(index) ?: ByteArray(0)
            }
            objectPart(AsfKind.ContentDescription, listOf(bytes(leBytes(10) {
                fields.forEach { putShort(it.size.toShort()) }
            })) + fields.map(::bytes))
        } else null
        val content = main.unique(AsfKind.ExtendedContent)
        val library = extended.unique(AsfKind.MetadataLibrary)
        val extParts = extended.map { item ->
            if (item == library) editDescriptors(item, changes.keys, AsfKind.MetadataLibrary, long)
            else editDescriptors(item, changes.keys)
        }.toMutableList()
        if (library == null && long.isNotEmpty()) extParts += editDescriptors(null, changes.keys, AsfKind.MetadataLibrary, long)
        val extPart = if (extension != null || extParts.isNotEmpty()) {
            val size = extParts.sumOf { it.size }
            require(size <= 0xFFFF_FFFFL) { "WMA 扩展文件头过大" }
            val reserved = extensionHeader?.copyOf(18) ?: extensionReserved + byteArrayOf(6, 0)
            objectPart(AsfKind.HeaderExtension, listOf(bytes(reserved + leBytes(4) { putInt(size.toInt()) })) + extParts)
        } else null
        return main.map { item ->
            when (item) {
                extension -> checkNotNull(extPart)
                content -> editDescriptors(item, changes.keys, AsfKind.ExtendedContent, short)
                else -> if (descriptionPart != null && item == description) descriptionPart else editDescriptors(item, changes.keys)
            }
        }.toMutableList().apply {
            if (extension == null && extPart != null) add(extPart)
            if (descriptionPart != null && description == null) add(descriptionPart)
            if (content == null && short.isNotEmpty()) add(editDescriptors(null, changes.keys, AsfKind.ExtendedContent, short))
        }
    }

    private fun editDescriptors(
        obj: AsfObject?,
        changed: Set<AsfField>,
        kind: AsfKind? = obj?.kind,
        values: List<Map.Entry<AsfField, ByteArray>> = emptyList(),
    ): Part {
        val previous = descriptors[obj]
        val kept = previous.orEmpty().filter { it.field !in changed || it.stream != 0 && it.stream != audioStream }
        if (obj != null && previous.orEmpty().size == kept.size && values.isEmpty()) return original(obj)
        val count = kept.size + values.size
        require(count <= 0xFFFF && kind != null) { "WMA 标签数量异常" }
        val replacement = values.map { (field, value) ->
            val name = field.key.toAsfText()
            val descriptor = if (kind == AsfKind.ExtendedContent) {
                leBytes(2) { putShort(name.size.toShort()) } + name +
                    leBytes(4) { putShort(field.type.toShort()); putShort(value.size.toShort()) }
            } else {
                leBytes(12) {
                    putInt(0) // Language List Index, Stream Number
                    putShort(name.size.toShort())
                    putShort(field.type.toShort())
                    putInt(value.size)
                } + name
            }
            bytes(descriptor + value)
        }
        return objectPart(kind, listOf(bytes(leBytes(2) { putShort(count.toShort()) })) +
            kept.map { range(it.start, it.end) } + replacement)
    }

    private fun readDescriptors(obj: AsfObject): List<AsfDescriptor> {
        val cursor = Cursor(input, obj.body, obj.end)
        val count = cursor.take(2).littleEndian().ushort()
        return List(count) {
            val start = cursor.position
            if (obj.kind == AsfKind.ExtendedContent) {
                val nameSize = cursor.take(2).littleEndian().ushort()
                val field = cursor.readName(nameSize)
                val descriptor = cursor.take(4).littleEndian()
                val type = descriptor.ushort()
                val size = descriptor.ushort().toLong()
                AsfDescriptor(field, 0, type, start, cursor.skip(size), size)
            } else {
                val descriptor = cursor.take(12).littleEndian()
                descriptor.ushort() // Language List Index / Reserved
                val stream = descriptor.ushort()
                val nameSize = descriptor.ushort()
                val type = descriptor.ushort()
                val size = descriptor.uint()
                val field = cursor.readName(nameSize)
                require(obj.kind == AsfKind.MetadataLibrary || size <= 0xFFFF) { "WMA 标签长度异常" }
                AsfDescriptor(field, stream, type, start, cursor.skip(size), size)
            }
        }.also { require(cursor.position == obj.end) { "WMA 标签对象长度不符" } }
    }

    private fun readObjects(start: Long, end: Long): List<AsfObject> = buildList {
        var position = start
        while (position < end) {
            require(size < 4096) { "WMA 对象数量异常" }
            val obj = readObject(position, end)
            add(obj)
            position = obj.end
        }
    }

    private fun readObject(start: Long, end: Long): AsfObject {
        require(start >= 0 && end - start >= OBJECT_HEADER) { "WMA 对象头不完整" }
        val prefix = input.readAt(start, OBJECT_HEADER)
        val size = prefix.littleEndian().getLong(16)
        require(size in OBJECT_HEADER.toLong()..(end - start)) { "WMA 对象长度越界" }
        val id = prefix.copyOf(16)
        return AsfObject(AsfKind.entries.firstOrNull { it.guid.contentEquals(id) }, start, size)
    }

    private data class Part(val size: Long, val emit: (FileChannel) -> Unit)

    private fun original(obj: AsfObject): Part = range(obj.start, obj.end)

    private fun range(start: Long, end: Long): Part = Part(end - start) { out ->
        input.position(start)
        var remaining = end - start
        while (remaining > 0) {
            copyBuffer.clear()
            copyBuffer.limit(minOf(remaining, copyBuffer.capacity().toLong()).toInt())
            val read = input.read(copyBuffer)
            check(read > 0) { "WMA 文件读取提前结束" }
            copyBuffer.flip()
            writeFully(out, copyBuffer)
            remaining -= read
        }
    }

    private fun bytes(data: ByteArray): Part = Part(data.size.toLong()) { writeFully(it, ByteBuffer.wrap(data)) }

    private fun objectPart(kind: AsfKind, parts: List<Part>): Part {
        val size = OBJECT_HEADER + parts.sumOf { it.size }
        return Part(size) { out ->
            bytes(leBytes(OBJECT_HEADER) { put(kind.guid); putLong(size) }).emit(out)
            parts.forEach { it.emit(out) }
        }
    }
}

private class Cursor(private val input: SeekableByteChannel, var position: Long, private val end: Long) {
    fun take(size: Int): ByteArray = input.readAt(skip(size.toLong()), size)

    fun skip(size: Long): Long {
        require(size in 0..(end - position)) { "WMA 标签越界" }
        val start = position
        position += size
        return start
    }

    fun readName(size: Int): AsfField? {
        require(size % 2 == 0) { "WMA 标签名称长度异常" }
        if (size > 256) {
            skip(size.toLong())
            return null
        }
        return when (take(size).asfText().lowercase(Locale.ROOT)) {
            "wm/lyrics", "lyrics", "unsyncedlyrics", "unsynced lyrics" -> AsfField.Plain
            "lyrics_ttml", "wm/lyrics_ttml" -> AsfField.Ttml
            "title", "wm/title" -> AsfField.Title
            "author", "wm/author", "artist", "wm/artist" -> AsfField.Artist
            "wm/albumtitle", "album", "albumtitle" -> AsfField.Album
            "wm/year", "year" -> AsfField.Year
            "wm/picture" -> AsfField.Cover
            else -> null
        }
    }
}

private fun List<AsfObject>.unique(kind: AsfKind): AsfObject? {
    val matches = filter { it.kind == kind }
    require(matches.size <= 1) { "WMA 文件含重复的 $kind 对象" }
    return matches.firstOrNull()
}

private fun ByteArray.asfText(): String = toString(Charsets.UTF_16LE).trimStart('\uFEFF').trimEnd('\u0000')
private fun String.toAsfText(): ByteArray = toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)
private fun String.asfValue(): ByteArray = if (isEmpty()) ByteArray(0) else toAsfText()

private fun asfPicture(image: ByteArray): ByteArray {
    val mime = if (image[0] == 0x89.toByte()) "image/png" else "image/jpeg"
    return leBytes(5) { put(FRONT_COVER.toByte()); putInt(image.size) } +
        mime.toAsfText() + "".toAsfText() + image
}
private fun ByteArray.littleEndian(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.ushort(): Int = short.toInt() and 0xFFFF
private fun ByteBuffer.uint(): Long = int.toLong() and 0xFFFF_FFFFL
private fun leBytes(size: Int, write: ByteBuffer.() -> Unit): ByteArray =
    ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()

private fun writeFully(output: FileChannel, data: ByteBuffer) {
    while (data.hasRemaining()) check(output.write(data) > 0) { "WMA 文件写入失败" }
}
