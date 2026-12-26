package com.leyu.melora.playback.local

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.net.toUri
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.CacheBudget
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.FlacAudioMetadata
import com.leyu.melora.playback.Id3Writer
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.readFlacPicture
import com.leyu.melora.playback.parseFlacAudioMetadata
import com.leyu.melora.playback.readId3Prefix
import com.leyu.melora.playback.sdk.SingleFlight
import com.leyu.melora.playback.sha256Hex
import com.leyu.melora.playback.skipId3Bytes
import com.leyu.melora.playback.writeCacheFile
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.LinkedHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** 本地音频文件标签读取：基础元数据、内嵌封面（缓存为本地文件）与内嵌歌词。 */
internal const val LOCAL_COVER_CACHE_DIR = "local_covers"

internal enum class FlacRead { TAGS, FULL, LYRICS, COVER }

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
    private const val MAX_THUMBNAILS = 4096
    private const val MISSING_TTL_MS = 5 * 60_000L
    // 限制解码线程数量，避免在整个 IO 线程池上积累解码缓冲；离开曲库后回收空闲线程。
    private val coverWorkers = ThreadPoolExecutor(
        2, 2, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task -> Thread(task, "local-cover").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }
    private val coverScope = CoroutineScope(SupervisorJob() + coverWorkers.asCoroutineDispatcher())
    // 提取与编码之间会挂起，限制等待编码的大图数量。
    private val thumbnailSlots = Semaphore(2)
    private class Picture(val bytes: ByteArray?)
    private class Cover(val uri: String?)
    private val pictures = SingleFlight<String, Picture>(coverScope)
    private val thumbnails = SingleFlight<String, Cover>(coverScope)
    private val missing = object : LinkedHashMap<String, Long>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 2048
    }
    private val coverLock = ReentrantLock()
    private val coverCache = object : LinkedHashMap<String, String>(MAX_MEMORY_COVERS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_MEMORY_COVERS
    }
    private var coverGeneration = 0L
    private var diskCovers: DiskCoverIndex? = null
    private var diskThumbnails: DiskCoverIndex? = null
    // 首次盘点前也要记住近期命中。只留有限路径和时间，不读目录、不留图片字节。
    private val unindexedCoverReads = object : LinkedHashMap<File, Long>(MAX_MEMORY_COVERS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<File, Long>?) = size > MAX_MEMORY_COVERS
    }

    private class DiskCoverEntry(val sizeBytes: Long, var lastUsedAt: Long)

    private class DiskCoverIndex(val directory: File, lastReadAt: (File) -> Long) {
        var directoryModified: Long? = directory.lastModified()
        val entries = LinkedHashMap<File, DiskCoverEntry>()
        var totalBytes = 0L
            private set

        init {
            directory.listFiles { _, name -> name.endsWith(".img") }?.forEach { file ->
                try {
                    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                    if (attrs.isRegularFile) {
                        put(file, attrs.size(), maxOf(attrs.lastModifiedTime().toMillis(), lastReadAt(file)))
                    }
                } catch (_: IOException) { /* 跳过失效文件，保留目录与链接。 */ }
            }
        }

        fun put(file: File, size: Long, lastUsedAt: Long) {
            totalBytes += size - (entries.put(file, DiskCoverEntry(size, lastUsedAt))?.sizeBytes ?: 0L)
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
                val flac = readFlacUnderLease(context, parsed, FlacRead.TAGS)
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

    internal fun readPictureUnderLease(context: Context, uri: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.embeddedPicture?.takeIf { it.isNotEmpty() }
        } finally {
            val _ = runCatching { retriever.release() }
        }
    }

    fun embeddedPicture(context: Context, uri: String): ByteArray? = runCatching {
        val parsed = uri.toUri()
        LocalMediaIoCoordinator.withRead(context, parsed) { readPictureUnderLease(context, parsed) }
    }.getOrNull()

    // 播放器与列表可同时请求同一个文件。只共享正在提取的字节，不常驻保留原图。
    private suspend fun readPicture(context: Context, song: LocalSong, key: String, generation: Long): ByteArray? {
        return pictures.run("$generation:$key") {
            coverLock.withLock {
                if (generation != coverGeneration ||
                    (missing[key] ?: 0L) > SystemClock.elapsedRealtime()) return@run Picture(null)
            }
            val uri = song.uri.toUri()
            var readable = false
            val bytes = LocalMediaIoCoordinator.withCoverRead(context, uri) {
                val extension = tagExtension(song.probedDocumentName ?: uri.lastPathSegment.orEmpty(), song.mimeType)
                // 只需要封面时直接读常见容器的标签，复杂标签再交给系统提取器。
                val tagged = when (extension) {
                    ".mp3" -> runCatching {
                        context.contentResolver.openInputStream(uri)?.buffered()?.use(Id3Writer::readFrontCover)
                    }.getOrNull()
                    ".flac" -> readFlacUnderLease(context, uri, FlacRead.COVER)?.tags?.cover
                    else -> null
                }
                tagged ?: runCatching { readPictureUnderLease(context, uri).also { readable = true } }.getOrNull()
                    ?: context.additionalTags(uri, extension)?.cover
            }
            currentCoroutineContext().ensureActive()
            // 读取失败（例如授权暂时失效）不记作无图，文件版本变化也会立即重试。
            if (readable && bytes == null) coverLock.withLock {
                if (generation == coverGeneration) missing[key] = SystemClock.elapsedRealtime() + MISSING_TTL_MS
            }
            Picture(bytes)
        }.bytes
    }

    private fun cachedCover(context: Context, key: String, small: Boolean): String? {
        val dir = if (small) thumbnailDir(context) else coverDir(context)
        val file = File(dir, "$key.img")
        if (!file.isFile || file.length() == 0L) {
            unindexedCoverReads.remove(file)
            if (!small) coverCache.remove(key)
            return null
        }
        val now = System.currentTimeMillis()
        val index = (if (small) diskThumbnails else diskCovers)?.takeIf { it.directory == dir }
        // 在内存中更新访问时间；同一文件至多每小时触碰一次磁盘时间戳。
        if (now - file.lastModified() >= 3_600_000L) file.setLastModified(now)
        val entry = index?.entries?.get(file)
        if (entry != null) {
            entry.lastUsedAt = now
        } else {
            unindexedCoverReads[file] = now
            // 外部新建的文件不在旧索引里，下一次写入或清理时统一重建。
            index?.directoryModified = null
        }
        if (small) return Uri.fromFile(file).toString()
        return coverCache.getOrPut(key) { Uri.fromFile(file).toString() }
    }

    internal suspend fun coverUri(context: Context, song: LocalSong): String? {
        val key = coverCacheKey(song)
        val generation = coverLock.withLock {
            cachedCover(context, key, small = false)?.let { return it }
            if ((missing[key] ?: 0L) > SystemClock.elapsedRealtime()) return null
            coverGeneration
        }
        val bytes = readPicture(context, song, key, generation) ?: return null
        currentCoroutineContext().ensureActive()
        return commitCover(context, key, generation, bytes)
    }

    private fun commitCover(
        context: Context,
        key: String,
        generation: Long,
        bytes: ByteArray,
    ): String? = coverLock.withLock {
        if (generation != coverGeneration) return@withLock null
        cachedCover(context, key, small = false) ?: writeCoverLocked(context, key, bytes)
    }

    /** 列表派生图与原图使用独立容量，派生地址永不回写曲库或播放器。 */
    internal suspend fun listCoverUri(context: Context, song: LocalSong): String? {
        val indexed = song.coverUri?.takeIf(::isUsableCoverUri)
        if (indexed != null && !indexed.startsWith("file:")) return indexed
        if (Build.VERSION.SDK_INT < 28) return indexed ?: coverUri(context, song)
        val key = coverCacheKey(song)
        val smallKey = if (indexed == null) key else "$key-${indexed.sha256Hex(8)}"
        val generation = coverLock.withLock {
            if (indexed == null && (missing[key] ?: 0L) > SystemClock.elapsedRealtime()) return null
            cachedCover(context, smallKey, small = true)?.let { return it }
            coverGeneration
        }
        return thumbnails.run("$generation:$smallKey") {
            thumbnailSlots.withPermit {
                val original = coverLock.withLock {
                    if (generation != coverGeneration) return@withPermit Cover(null)
                    cachedCover(context, smallKey, small = true)?.let { return@withPermit Cover(it) }
                    indexed ?: cachedCover(context, key, small = false)
                }
                val bytes = if (original != null) {
                    val file = original.toUri().path?.let(::File) ?: return@withPermit Cover(original)
                    if (file.length() > 16 * 1024 * 1024) return@withPermit Cover(original)
                    try { file.readBytes() } catch (_: IOException) { null }
                } else null
                val input = bytes ?: readPicture(context, song, key, generation) ?: return@withPermit Cover(null)
                currentCoroutineContext().ensureActive()
                val thumbnail = localThumbnail(input)
                currentCoroutineContext().ensureActive()
                coverLock.withLock {
                    if (generation != coverGeneration) return@withLock Cover(null)
                    if (thumbnail == null && bytes != null) return@withLock Cover(original)
                    val small = thumbnail ?: input.takeIf { it.size <= 64 * 1024 }
                    Cover(small?.let { writeCoverLocked(context, smallKey, it, small = true) }
                        ?: original?.takeIf(::isUsableCoverUri) ?: writeCoverLocked(context, key, input))
                }
            }
        }.uri
    }

    internal suspend fun bestCoverUri(context: Context, file: LocalPlaybackFile): String? {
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
            missing.remove(key)
            val prefix = key.substringBefore('-') + "-"
            diskThumbnails?.takeIf { it.directory == thumbnailDir(context) }?.let { index ->
                val before = index.totalBytes
                index.entries.keys.filter { it.name.startsWith(prefix) }.forEach { removeCoverLocked(index, it) }
                if (index.totalBytes != before) CacheBudget.changed()
            }
            writeCoverLocked(context, key, bytes, previousVersionPrefix = prefix)
        }
    }

    // CUE 的多个曲目共用同一物理文件，标签编辑和同秒变长的替换都产生新的版本。
    internal fun coverCacheKey(song: LocalSong): String =
        "${song.uri.sha256Hex(16)}-${song.modifiedAt}-${song.sizeBytes}" + (song.tagEditId?.let { "-${it.sha256Hex(8)}" } ?: "")

    fun clearCoverCache(context: Context) = try {
        val directory = coverDir(context)
        coverLock.withLock {
            coverGeneration++
            coverCache.clear()
            diskCovers = null
            diskThumbnails = null
            unindexedCoverReads.clear()
            missing.clear()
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
            Unit
        }
    } finally {
        CacheBudget.changed()
    }

    /** 后台整理复用写入侧目录索引。两个目录分别按各自的字节和文件数限制淘汰。 */
    internal fun trimDisk(context: Context, coverBytes: Long, thumbnailBytes: Long): Long = coverLock.withLock {
        val covers = diskCoverIndexLocked(coverDir(context), small = false)
        val thumbnails = diskCoverIndexLocked(thumbnailDir(context), small = true)
        trimDiskCacheLocked(covers, MAX_DISK_COVERS, coverBytes)
        trimDiskCacheLocked(thumbnails, MAX_THUMBNAILS, thumbnailBytes)
        covers.totalBytes + thumbnails.totalBytes
    }

    private fun diskCoverIndexLocked(directory: File, small: Boolean): DiskCoverIndex {
        val existing = (if (small) diskThumbnails else diskCovers)?.takeIf { it.directory == directory }
        // 系统清理缓存或切换目录时重新盘点。平时通过写入、删除增量维护。
        if (existing != null && existing.directoryModified == directory.lastModified()) return existing
        return DiskCoverIndex(directory) { file ->
            maxOf(existing?.entries?.get(file)?.lastUsedAt ?: 0L, unindexedCoverReads[file] ?: 0L)
        }.also {
            unindexedCoverReads.keys.removeAll { file -> file.parentFile == directory }
            if (small) diskThumbnails = it else diskCovers = it
        }
    }

    private fun writeCoverLocked(
        context: Context,
        key: String,
        bytes: ByteArray,
        previousVersionPrefix: String? = null,
        small: Boolean = false,
    ): String? {
        val limits = CacheBudget.limits
        val maxBytes = if (small) limits.thumbnailBytes else limits.localCoverBytes
        if (bytes.isEmpty() || bytes.size.toLong() > maxBytes) return null
        return runCatching {
            val dir = if (small) thumbnailDir(context) else coverDir(context)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("无法创建本地封面缓存目录：${dir.absolutePath}")
            }
            val index = diskCoverIndexLocked(dir, small)
            val cached = writeCacheFile(File(dir, "$key.img"), bytes)
            index.put(cached, bytes.size.toLong(), cached.lastModified())
            if (previousVersionPrefix != null) {
                index.entries.keys.filter { it != cached && it.name.startsWith(previousVersionPrefix) }
                    .forEach { removeCoverLocked(index, it) }
            }
            val uri = Uri.fromFile(cached).toString()
            if (!small) coverCache[key] = uri
            trimDiskCacheLocked(index, if (small) MAX_THUMBNAILS else MAX_DISK_COVERS, maxBytes, keep = cached)
            CacheBudget.changed()
            uri
        }.getOrNull()
    }

    private fun trimDiskCacheLocked(index: DiskCoverIndex, maxCount: Int, maxBytes: Long, keep: File? = null) {
        val count = if (maxBytes > 0L) maxCount else 0
        fun fits() = index.entries.size <= count && index.totalBytes <= maxBytes
        if (!fits()) {
            // 通常只需淘汰一张，避免大曲库每插入一张就重新排序整个索引。
            val oldest = index.entries.minByOrNull { if (it.key == keep) Long.MAX_VALUE else it.value.lastUsedAt }?.key
            if (oldest != null && oldest != keep) removeCoverLocked(index, oldest)
        }
        if (!fits()) {
            for ((file, _) in index.entries.entries.sortedBy { it.value.lastUsedAt }) {
                if (fits()) break
                if (file != keep) removeCoverLocked(index, file)
            }
        }
        index.directoryModified = index.directory.lastModified()
    }

    private fun removeCoverLocked(index: DiskCoverIndex, file: File) {
        if (file.delete() || !file.exists()) {
            index.remove(file)
            if (index === diskCovers) coverCache.remove(file.name.removeSuffix(".img"))
        }
    }

    private fun thumbnailDir(context: Context) = File(coverDir(context), "thumbs")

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
                String(header, 0, 4, Charsets.US_ASCII) == "fLaC" -> readFlac(stream, FlacRead.LYRICS)?.lyrics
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

    internal fun readFlacUnderLease(context: Context, uri: Uri, mode: FlacRead): FlacMetadata? =
        runCatching {
            context.contentResolver.openInputStream(uri)?.buffered()?.use { readFlac(it, mode) }
        }.getOrNull()

    /** 系统媒体库可能只认出文件名。扫描、编辑和写后校验共用同一套原生标签读取。 */
    internal fun readFlac(input: InputStream, mode: FlacRead): FlacMetadata? {
        val includeCover = mode == FlacRead.FULL || mode == FlacRead.COVER
        val readTags = mode == FlacRead.FULL || mode == FlacRead.TAGS
        var deferredComments: ByteArray? = null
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
                type == 0 && length == 34 && blockCount == 1 && readTags -> {
                    val body = input.readExact(length) ?: return null
                    audio = parseFlacAudioMetadata(marker + header + body)
                }
                // 常规封面来自 PICTURE。无原生图片时才解析 Vorbis 的内嵌图片。
                type == 4 && mode == FlacRead.COVER -> {
                    if (deferredComments == null && picture == null && length <= MAX_TAG_BYTES) {
                        deferredComments = input.readExact(length) ?: return null
                    } else if (!input.skipExact(length.toLong())) return null
                }
                type == 4 && length <= MAX_TAG_BYTES -> {
                    val body = input.readExact(length) ?: return null
                    if (readTags && tags == null) tags = readVorbisTags(body, includeCover)
                    val found = readVorbisComment(body)
                    if (plain.isBlank()) plain = found.plain
                    if (ttml.isBlank()) ttml = found.ttml
                }
                type == 6 && includeCover && !foundFront && length <= MAX_TAG_BYTES -> {
                    val decoded = try { readFlacPicture(input, length) } catch (_: EOFException) { return null }
                    if (decoded != null) {
                        foundFront = decoded.type == 3
                        if (picture == null || foundFront) picture = decoded.bytes
                        if (mode == FlacRead.COVER && foundFront) {
                            return FlacMetadata(null, LocalTagPatch(cover = picture), null, false)
                        }
                    }
                }
                !input.skipExact(length.toLong()) -> return null
            }
            if (first and 0x80 != 0) {
                val lyrics = EmbeddedLyrics(plain, ttml).takeUnless { it.isBlank }
                if (picture == null) deferredComments?.let { picture = readVorbisTags(it, includeCover = true)?.cover }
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
