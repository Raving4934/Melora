package com.leyu.melora.playback.local

import com.leyu.melora.playback.writeCacheFile
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.net.toUri
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.FlacAudioMetadata
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.decodeFlacPicture
import com.leyu.melora.playback.parseFlacAudioMetadata
import com.leyu.melora.playback.readId3Prefix
import com.leyu.melora.playback.sha256Hex
import com.leyu.melora.playback.skipId3Bytes
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.LinkedHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 本地音频文件标签读取：基础元数据、内嵌封面（缓存为本地文件）与内嵌歌词。 */
internal const val LOCAL_COVER_CACHE_DIR = "local_covers"

object LocalTagReader {

    data class Tag(
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val sampleRate: Int,
        val bitrate: Int,
        val year: Int,
        val bitDepth: Int = -1,
        val mimeType: String? = null,
        val channelCount: Int = -1,
        /** 规格兜底不代表标题/歌手读取成功，SAF 仍需允许下次重试标签。 */
        internal val retrieverSucceeded: Boolean = true,
    )

    private const val MAX_MEMORY_COVERS = 256
    private const val MAX_DISK_COVERS = 512
    private const val MAX_DISK_COVER_BYTES = 64L * 1024L * 1024L
    private val UNSAFE_ID_REGEX = Regex("[^A-Za-z0-9_.-]")
    private val coverLock = ReentrantLock()
    private val coverCache = object : LinkedHashMap<String, String>(MAX_MEMORY_COVERS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_MEMORY_COVERS
    }
    private var coverGeneration = 0L
    private var diskCovers: DiskCoverIndex? = null

    private data class DiskCoverEntry(val sizeBytes: Long, val lastModified: Long)

    private class DiskCoverIndex(val directory: File) {
        var directoryModified = directory.lastModified()
        val entries = LinkedHashMap<File, DiskCoverEntry>()
        var totalBytes = 0L
            private set

        init {
            directory.listFiles { _, name -> name.endsWith(".img") }?.forEach { file ->
                try {
                    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                    if (attrs.isRegularFile) put(file, attrs.size(), attrs.lastModifiedTime().toMillis())
                } catch (_: IOException) { /* 跳过失效文件，保留目录与链接。 */ }
            }
        }

        fun put(file: File, size: Long, modified: Long) {
            totalBytes += size - (entries.put(file, DiskCoverEntry(size, modified))?.sizeBytes ?: 0L)
        }

        fun remove(file: File) {
            totalBytes -= entries.remove(file)?.sizeBytes ?: 0L
        }
    }

    fun read(context: Context, uri: String, mime: String? = null, name: String? = null): Tag? = runCatching {
        val parsed = uri.toUri()
        LocalMediaIoCoordinator.withRead(context, parsed) {
            val system = readTagUnderReadLease(context, parsed)
            val extension = tagExtension(name ?: uri, mime ?: system?.mimeType.orEmpty())
            if (extension == ".flac") {
                val flac = readFlacUnderLease(context, parsed, includeCover = false)
                val audio = flac?.audio
                if (audio != null) {
                    val spec = audio.spec
                    return@withRead Tag(
                        title = flac.tags.title ?: system?.title.orEmpty(),
                        artist = flac.tags.artist ?: system?.artist.orEmpty(),
                        album = flac.tags.album ?: system?.album.orEmpty(),
                        year = flac.tags.year ?: system?.year ?: 0,
                        durationMs = audio.durationMs.takeIf { it > 0 } ?: system?.durationMs ?: 0,
                        sampleRate = spec.sampleRate, bitrate = system?.bitrate ?: 0,
                        bitDepth = spec.bitDepth, mimeType = spec.mimeType, channelCount = spec.channelCount,
                        retrieverSucceeded = system != null || flac.hasComments,
                    )
                }
            }
            val extra = context.additionalTags(parsed, extension)
            val tag = if (extra == null) system else {
                val base = system ?: Tag("", "", "", 0L, 0, 0, 0)
                base.copy(title = extra.title ?: base.title, artist = extra.artist ?: base.artist,
                    album = extra.album ?: base.album, year = extra.year ?: base.year)
            }
            val known = tag?.let {
                AudioSpecification.fromLocal(it.mimeType, uri, it.sampleRate, it.bitrate, it.bitDepth, it.channelCount)
            }
            val native = if (needsNativeProbe(parsed, mime ?: tag?.mimeType, name)) {
                DecodedAudio.open(context, parsed, playback = false)?.use { it.metadata }
            } else null
            if (native == null && !needsLocalAudioSpecification(known, requireSampleRate = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)) {
                return@withRead tag
            }
            val probed = native ?: LocalAudioSpecificationProbe.readMetadataUnderReadLease(context, parsed, known)
                ?: return@withRead tag
            val original = tag ?: Tag("", "", "", 0L, 0, 0, 0, retrieverSucceeded = false)
            original.copy(
                mimeType = probed.spec.mimeType ?: original.mimeType,
                sampleRate = probed.spec.sampleRate,
                bitrate = probed.spec.bitrate,
                bitDepth = probed.spec.bitDepth,
                channelCount = probed.spec.channelCount,
                durationMs = original.durationMs.takeIf { it > 0 } ?: probed.durationMs,
            )
        }
    }.getOrNull()

    /** 调用方已经取得文件读取租约，可在同一租约下继续探测规格。 */
    internal fun readTagUnderReadLease(context: Context, uri: Uri): Tag? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val mime = retriever.string(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            Tag(
                mimeType = mime.ifBlank { null },
                title = retriever.string(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = retriever.string(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = retriever.string(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationMs = retriever.string(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L,
                sampleRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    retriever.string(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE).toIntOrNull() ?: 0
                } else 0,
                bitrate = retriever.string(MediaMetadataRetriever.METADATA_KEY_BITRATE).toIntOrNull() ?: 0,
                // FLAC 的 Vorbis DATE 是发行日期。MP4 的 DATE 则可能只是容器创建时间（默认 1904 年）。
                year = retriever.string(MediaMetadataRetriever.METADATA_KEY_YEAR).take(4).toIntOrNull()
                    ?: if (mime == "audio/flac") retriever.string(MediaMetadataRetriever.METADATA_KEY_DATE)
                        .take(4).toIntOrNull() ?: 0 else 0,
                bitDepth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    retriever.string(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)
                        .toIntOrNull()
                        ?.takeIf { it > 0 }
                        ?: -1
                } else {
                    -1
                },
            )
        } finally {
            val _ = runCatching { retriever.release() }
        }
    }.getOrNull()

    fun embeddedPicture(context: Context, uri: String): ByteArray? = runCatching {
        LocalMediaIoCoordinator.withRead(context, uri.toUri()) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri.toUri())
                retriever.embeddedPicture
            } finally {
                runCatching { retriever.release() }
            }
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** 内嵌封面：解出后落到 cacheDir/local_covers，返回 file:// 地址供 Coil 渲染。 */
    fun coverUri(context: Context, song: LocalSong): String? {
        val key = coverCacheKey(song)
        val cached = File(coverDir(context), "$key.img")
        val generation = coverLock.withLock {
            coverCache[key]?.let { value ->
                if (isUsableCoverUri(value)) return value
                coverCache.remove(key)
            }
            if (cached.isFile && cached.length() > 0L) {
                return Uri.fromFile(cached).toString().also { coverCache[key] = it }
            }
            coverGeneration
        }

        // 读取媒体可能较慢，不能阻塞清理与其它缓存提交。
        val bytes = embeddedPicture(context, song.uri) ?: LocalMediaIoCoordinator.withRead(context, song.uri.toUri()) {
            if (song.tagExtension() == ".flac") readFlacUnderLease(context, song.uri.toUri(), includeCover = true)?.tags?.cover
            else context.additionalTags(song.uri.toUri(), song.tagExtension())?.cover
        } ?: return null
        return commitCover(context, key, generation, bytes)
    }

    private fun commitCover(
        context: Context,
        key: String,
        generation: Long,
        bytes: ByteArray,
    ): String? = coverLock.withLock {
        if (generation != coverGeneration) return@withLock null
        writeCoverLocked(context, key, bytes)
    }


    /** 索引封面、已缓存内嵌封面和文件内嵌封面的统一入口；失效的 file:// 不会继续占位。 */
    fun bestCoverUri(context: Context, song: LocalSong): String? =
        song.coverUri?.takeIf(::isUsableCoverUri) ?: coverUri(context, song)

    internal fun bestCoverUri(context: Context, file: LocalPlaybackFile): String? {
        file.song?.takeIf { it.uri == file.uri }?.let { song ->
            return coverUri(context, song) ?: song.coverUri?.takeIf(::isUsableCoverUri)
        }
        // 下载可能已有实际播放 URI，但尚未入本地索引。仍从打开的音频读取。
        val generation = coverLock.withLock { coverGeneration }
        val bytes = embeddedPicture(context, file.uri) ?: return null
        val key = "playback-${file.uri.sha256Hex()}-${bytes.contentHashCode().toUInt().toString(16)}"
        return commitCover(context, key, generation, bytes)
    }

    internal fun isUsableCoverUri(value: String): Boolean {
        if (value.isBlank()) return false
        val uri = value.toUri()
        return uri.scheme != "file" || uri.path?.let(::File)?.let { it.isFile && it.length() > 0L } == true
    }

    fun cacheCover(context: Context, song: LocalSong, bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val key = coverCacheKey(song)
        return coverLock.withLock {
            writeCoverLocked(context, key, bytes, previousVersionPrefix = "${safeId(song.id)}-")
        }
    }

    private fun coverCacheKey(song: LocalSong): String =
        "${safeId(song.id)}-${song.modifiedAt}" + (song.tagEditId?.let { "-$it" } ?: "")

    private fun safeId(value: String): String = value.replace(UNSAFE_ID_REGEX, "_")

    fun clearCoverCache(context: Context) {
        val directory = coverDir(context)
        coverLock.withLock {
            coverGeneration++
            coverCache.clear()
            diskCovers = null
            var failure: Throwable? = null
            try {
                if (directory.exists() && (!directory.deleteRecursively() || directory.exists())) {
                    throw IOException("本地封面缓存目录无法删除：${directory.absolutePath}")
                }
            } catch (error: Throwable) {
                failure = error
            }

            // 删除失败也必须清除索引里的失效 file://，否则下次仍会持久化旧地址。
            try {
                LocalMediaStore.invalidateCachedCovers(directory)
            } catch (error: Throwable) {
                failure = failure?.also { it.addSuppressed(error) } ?: error
            }
            failure?.let { throw it }
        }
    }

    private fun writeCoverLocked(
        context: Context,
        key: String,
        bytes: ByteArray,
        previousVersionPrefix: String? = null,
    ): String? = runCatching {
        val dir = coverDir(context)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建本地封面缓存目录：${dir.absolutePath}")
        }
        // 系统清理缓存或切换目录时重新盘点。平时通过本次写入、删除增量维护。
        val index = diskCovers?.takeIf { it.directory == dir && it.directoryModified == dir.lastModified() }
            ?: DiskCoverIndex(dir).also { diskCovers = it }
        val cached = writeCacheFile(File(dir, "$key.img"), bytes)
        index.put(cached, bytes.size.toLong(), cached.lastModified())
        if (previousVersionPrefix != null) {
            index.entries.keys.filter { it != cached && it.name.startsWith(previousVersionPrefix) }
                .forEach { removeCoverLocked(index, it) }
        }
        val uri = Uri.fromFile(cached).toString()
        coverCache[key] = uri
        trimDiskCacheLocked(index, cached)
        index.directoryModified = dir.lastModified()
        uri
    }.getOrNull()

    private fun trimDiskCacheLocked(index: DiskCoverIndex, keep: File) {
        fun fits() = index.entries.size <= MAX_DISK_COVERS && index.totalBytes <= MAX_DISK_COVER_BYTES
        if (fits()) return
        for ((file, _) in index.entries.entries.sortedBy { it.value.lastModified }) {
            if (fits()) break
            if (file != keep) removeCoverLocked(index, file)
        }
    }

    private fun removeCoverLocked(index: DiskCoverIndex, file: File) {
        if (file.delete() || !file.exists()) {
            index.remove(file)
            coverCache.remove(file.name.removeSuffix(".img"))
        }
    }

    private fun coverDir(context: Context): File =
        File(context.cacheDir, LOCAL_COVER_CACHE_DIR)

    private fun MediaMetadataRetriever.string(key: Int): String =
        extractMetadata(key)?.trim().orEmpty()

    /** 内嵌歌词：只读取容器元数据块，不把整首音频载入内存。 */
    fun embeddedLyrics(context: Context, uri: String): EmbeddedLyrics? {
        return runCatching {
            LocalMediaIoCoordinator.withRead(context, uri.toUri()) {
                context.contentResolver.openInputStream(uri.toUri())?.use { input ->
                    readEmbeddedLyrics(input)
                }
            }
        }.getOrNull()?.takeUnless { it.isBlank }
    }

    /** 共用生产解析链，仅供容器帧/块的 instrumented fixture 注入字节。 */
    internal fun embeddedLyricsFromBytes(bytes: ByteArray): EmbeddedLyrics? = runCatching {
        ByteArrayInputStream(bytes).use(::readEmbeddedLyrics)
    }.getOrNull()?.takeUnless { it.isBlank }

    /** 生产与 JVM 测试共用的流入口；调用方负责关闭输入流。 */
    internal fun readEmbeddedLyrics(input: InputStream): EmbeddedLyrics? {
        val channel = input.lyricChannel()
        val stream = input.buffered()
        var id3Lyrics: EmbeddedLyrics? = null
        return try {
            while (true) {
                val tag = stream.readId3Prefix() ?: break
                if (id3Lyrics == null && tag.bodySize in 1..MAX_TAG_BYTES) {
                    val body = stream.readExact(tag.bodySize) ?: return null
                    id3Lyrics = parseId3Lyrics(tag.header + body)
                } else {
                    stream.skipId3Bytes(tag.bodySize)
                }
                stream.skipId3Bytes(tag.footerSize)
            }
            // 根据容器签名读取原生标签，保留旧文件前置 ID3 的回退路径。
            stream.mark(8)
            val header = stream.readExact(8) ?: return id3Lyrics
            stream.reset()
            when {
                channel != null && String(header, 0, 4, Charsets.US_ASCII) == "MAC " -> readApeLyrics(channel)
                channel != null && String(header, 0, 4, Charsets.US_ASCII) == "RIFF" -> readWavLyrics(channel)
                channel != null && String(header, 0, 4, Charsets.US_ASCII) == "DSD " -> readDsfLyrics(channel)
                channel != null && header[0] == 0x30.toByte() && header[1] == 0x26.toByte() -> readAsfLyrics(channel)
                String(header, 0, 4, Charsets.US_ASCII) == "fLaC" -> readFlac(stream, includeCover = false, lyricsOnly = true)?.lyrics
                String(header, 0, 4, Charsets.US_ASCII) == "OggS" -> readOggLyrics(stream)
                String(header, 4, 4, Charsets.US_ASCII) == "ftyp" -> readMp4Lyrics(stream)
                else -> null
            } ?: id3Lyrics
        } catch (_: EOFException) {
            id3Lyrics
        }
    }

    // --- MP3: ID3v2 USLT + TXXX[LYRICS_TTML] ---

    private fun parseId3Lyrics(bytes: ByteArray): EmbeddedLyrics? {
        val major = bytes[3].toInt() and 0xFF
        if (major != 3 && major != 4) return null
        val flags = bytes[5].toInt() and 0xFF
        val end = minOf(bytes.size, 10 + synchsafe(bytes, 6))
        var offset = 10
        if (flags and 0x40 != 0) {
            if (offset + 4 > end) return null
            val declared = if (major >= 4) synchsafe(bytes, offset) else beInt(bytes, offset, 4)
            val total = if (major >= 4) declared else 4 + declared
            if (total < 4 || offset.toLong() + total > end.toLong()) return null
            offset += total
        }

        var plain = ""
        var ttml = ""
        while (offset + 10 <= end) {
            val id = String(bytes, offset, 4, Charsets.ISO_8859_1)
            if (id.isBlank() || id[0] == '\u0000') break
            val size = if (major >= 4) synchsafe(bytes, offset + 4) else beInt(bytes, offset + 4, 4)
            val body = offset + 10
            if (size < 0 || size > end - body) break
            val frameFlags = bytes[offset + 9].toInt() and 0xFF
            if (frameFlags == 0 && (id == "USLT" || id == "TXXX")) {
                val fields = decodeId3Fields(bytes, body, size, if (id == "USLT") 4 else 1)
                if (fields != null && fields.second.isNotBlank()) {
                    if (fields.first.equals(EmbeddedLyrics.TTML_FIELD, ignoreCase = true)) {
                        if (ttml.isBlank()) ttml = fields.second
                    } else if (id == "USLT" && plain.isBlank()) {
                        plain = fields.second
                    }
                }
            }
            offset = body + size
        }
        return EmbeddedLyrics(plain = plain, ttml = ttml).takeUnless { it.isBlank }
    }

    /** 返回 (description, value)；USLT 的前缀含 encoding+language，TXXX 仅含 encoding。 */
    internal fun decodeId3Fields(
        bytes: ByteArray,
        start: Int,
        size: Int,
        prefixLength: Int,
        readValue: Boolean = true,
    ): Pair<String, String>? {
        if (size <= prefixLength || start < 0 || size > bytes.size - start) return null
        val encoding = bytes[start].toInt() and 0xFF
        val end = start + size
        val descriptionStart = start + prefixLength
        val hasDescriptionBom = encoding == 1 && bytes.hasUtf16Bom(descriptionStart, end)
        val charset = when (encoding) {
            0 -> Charsets.ISO_8859_1
            1 -> if (hasDescriptionBom && bytes[descriptionStart] == 0xFF.toByte()) Charsets.UTF_16LE else Charsets.UTF_16BE
            2 -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        val wide = encoding == 1 || encoding == 2
        var cursor = descriptionStart + if (hasDescriptionBom) 2 else 0

        val delimiter = if (wide) {
            var index = cursor
            while (index + 1 < end && !(bytes[index] == 0.toByte() && bytes[index + 1] == 0.toByte())) index += 2
            if (index + 1 >= end) return null
            index
        } else {
            while (cursor < end && bytes[cursor] != 0.toByte()) cursor++
            if (cursor >= end) return null
            cursor
        }
        val descriptionEnd = delimiter
        val valueStart = delimiter + if (wide) 2 else 1
        if (valueStart > end) return null
        val description = runCatching {
            String(bytes, descriptionStart, descriptionEnd - descriptionStart, charset).trim('\uFEFF', '\u0000')
        }.getOrNull() ?: return null
        if (!readValue) return description to ""
        val value = runCatching {
            val valueCharset = if (encoding == 1 && bytes.hasUtf16Bom(valueStart, end)) Charsets.UTF_16 else charset
            String(bytes, valueStart, end - valueStart, valueCharset).trimStart('\uFEFF').trimEnd('\u0000')
        }.getOrNull() ?: return null
        return description to value
    }

    private fun ByteArray.hasUtf16Bom(offset: Int, end: Int): Boolean =
        offset + 1 < end && (
            (this[offset] == 0xFF.toByte() && this[offset + 1] == 0xFE.toByte()) ||
                (this[offset] == 0xFE.toByte() && this[offset + 1] == 0xFF.toByte())
        )

    // --- FLAC: VORBIS_COMMENT ---

    internal data class FlacMetadata(
        val audio: FlacAudioMetadata?,
        val tags: LocalTagPatch,
        val lyrics: EmbeddedLyrics?,
        val hasComments: Boolean,
    )

    internal fun readFlacUnderLease(context: Context, uri: Uri, includeCover: Boolean): FlacMetadata? =
        runCatching {
            context.contentResolver.openInputStream(uri)?.buffered()?.use { readFlac(it, includeCover) }
        }.getOrNull()

    /** 系统媒体库可能只认出文件名。扫描、编辑和写后校验共用同一套原生标签读取。 */
    internal fun readFlac(input: InputStream, includeCover: Boolean, lyricsOnly: Boolean = false): FlacMetadata? {
        val marker = input.readExact(4) ?: return null
        if (marker.decodeToString() != "fLaC") return null
        var audio: FlacAudioMetadata? = null
        var tags: LocalTagPatch? = null
        var picture: ByteArray? = null
        var foundFront = false
        var plain = ""
        var ttml = ""
        var blockCount = 0
        while (blockCount++ < MAX_FLAC_BLOCKS) {
            val header = input.readExact(4) ?: return null
            val first = header[0].toInt() and 0xFF
            val type = first and 0x7F
            val length = beInt(header, 1, 3)
            when {
                type == 0 && length == 34 && blockCount == 1 && !lyricsOnly -> {
                    val body = input.readExact(length) ?: return null
                    audio = parseFlacAudioMetadata(marker + header + body)
                }
                type == 4 && length <= MAX_TAG_BYTES -> {
                    val body = input.readExact(length) ?: return null
                    if (!lyricsOnly && tags == null) tags = readVorbisTags(body, includeCover)
                    val found = readVorbisComment(body)
                    if (plain.isBlank()) plain = found.plain
                    if (ttml.isBlank()) ttml = found.ttml
                }
                type == 6 && includeCover && !foundFront && length <= MAX_TAG_BYTES -> {
                    val decoded = decodeFlacPicture(input.readExact(length) ?: return null)
                    if (decoded != null) {
                        foundFront = decoded.type == 3
                        if (picture == null || foundFront) picture = decoded.bytes
                    }
                }
                !input.skipExact(length.toLong()) -> return null
            }
            if (first and 0x80 != 0) {
                val lyrics = EmbeddedLyrics(plain, ttml).takeUnless { it.isBlank }
                val fields = tags ?: LocalTagPatch()
                return FlacMetadata(audio, fields.copy(cover = picture ?: fields.cover, lyrics = plain.ifBlank { ttml }),
                    lyrics, tags != null)
            }
        }
        return null
    }

    internal fun readVorbisComment(bytes: ByteArray): EmbeddedLyrics {
        val buffer = ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (buffer.remaining() < 4) return EmbeddedLyrics()
        val vendorLength = buffer.int
        if (vendorLength < 0 || vendorLength > buffer.remaining()) return EmbeddedLyrics()
        buffer.position(buffer.position() + vendorLength)
        if (buffer.remaining() < 4) return EmbeddedLyrics()
        val count = buffer.int
        if (count < 0) return EmbeddedLyrics()
        var plain = ""
        var ttml = ""
        repeat(minOf(count, buffer.remaining() / 4)) {
            if (buffer.remaining() < 4) return EmbeddedLyrics(plain, ttml)
            val size = buffer.int
            if (size < 0 || size > buffer.remaining()) return EmbeddedLyrics(plain, ttml)
            val text = String(bytes, buffer.position(), size, Charsets.UTF_8)
            buffer.position(buffer.position() + size)
            val key = text.substringBefore('=').trim()
            val value = text.substringAfter('=', "")
            when {
                key.equals(EmbeddedLyrics.TTML_FIELD, ignoreCase = true) && ttml.isBlank() -> ttml = value
                isPlainLyricsField(key) && plain.isBlank() -> plain = value
            }
        }
        return EmbeddedLyrics(plain, ttml)
    }

    private fun isPlainLyricsField(key: String): Boolean =
        key.equals("LYRICS", true) || key.equals("UNSYNCEDLYRICS", true) || key.equals("UNSYNCED LYRICS", true)

    private fun InputStream.readExact(size: Int): ByteArray? {
        if (size < 0) return null
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = read(buffer, offset, size - offset)
            if (count <= 0) return null
            offset += count
        }
        return buffer
    }

    private fun InputStream.skipExact(size: Long): Boolean {
        var remaining = size
        while (remaining > 0L) {
            val skipped = skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else if (read() >= 0) {
                remaining--
            } else {
                return false
            }
        }
        return true
    }

    private fun synchsafe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun beInt(bytes: ByteArray, offset: Int, length: Int): Int {
        var value = 0
        for (index in 0 until length) value = (value shl 8) or (bytes[offset + index].toInt() and 0xFF)
        return value
    }

    private const val MAX_TAG_BYTES = 8 * 1024 * 1024
    private const val MAX_FLAC_BLOCKS = 128

}
