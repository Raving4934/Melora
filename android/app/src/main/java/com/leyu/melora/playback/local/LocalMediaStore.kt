package com.leyu.melora.playback.local

import android.content.Context
import android.util.Log
import android.net.Uri
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.DeletedLocalFiles
import com.leyu.melora.playback.NativeDsp
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.sha256Hex
import com.leyu.melora.playback.writeFileAtomically
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 本地媒体内存索引：
 * - 播放时按标题/歌手/时长匹配（纯内存快照查询，不影响网络源解析速度）
 * - source=local 曲目按 id 反查真实文件
 * - 索引原子持久化到 filesDir/local_media.json
 */
object LocalMediaStore {
    private const val FILE_NAME = "local_media.json"
    private const val RECOVERY_SUFFIX = ".recovery"
    private const val BLOCK_SONGS = 16
    private const val READ_BUFFER_SIZE = 32 * 1024
    private const val DURATION_TOLERANCE_MS = 5_000L
    private val lock = Any()
    private val audioSpecificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _songs = MutableStateFlow<List<LocalSong>>(emptyList())
    val songs: StateFlow<List<LocalSong>> = _songs.asStateFlow()
    // 规格补全可在一次扫描内分批显示；只保留最后一次落盘的索引用于写入失败时恢复。
    private var durableBeforeEnrichment: PreparedIndex? = null

    private val scanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = scanning.asStateFlow()

    // 先整体发布映射，再通知歌曲列表的订阅者。
    @Volatile private var index = prepareIndex(emptyList())
        set(value) {
            field = value
            _songs.value = value.songs
        }
    @Volatile private var appContext: Context? = null
    // 读取或建索引中途失败时，保留上次发布的快照，并阻止写入覆盖磁盘原件。
    private var indexNeedsRead = false
    // 只复用本进程已成功提交的完整块。旧文件第一次重写仍按 LocalSong 规范化。
    private var diskBlocks = emptyList<Block>()

    fun init(context: Context) = synchronized(lock) {
        val app = context.applicationContext
        appContext = app
        loadIndexLocked(app)
    }

    private fun loadIndexLocked(context: Context) {
        indexNeedsRead = true
        diskBlocks = emptyList()
        val prepared = try {
            val loaded = readIndex(File(context.filesDir, FILE_NAME))
            prepareIndex(loaded).also { if (it.songs != loaded) persist(it.songs) }
        } catch (error: OutOfMemoryError) {
            throw IOException("内存不足，无法读取本地曲库索引", error)
        }
        publishIndexLocked(prepared)
        refreshLibrary()
    }

    // 只有完整扫描可从格式损坏的原件重建。内存或 IO 失败必须向上传递。
    private fun retryIndexReadLocked(canRebuild: Boolean = false): Boolean {
        if (!indexNeedsRead) return false
        return try {
            loadIndexLocked(checkNotNull(appContext))
            false
        } catch (error: InvalidIndexException) {
            if (!canRebuild) throw error
            true
        }
    }

    private fun publishIndexLocked(prepared: PreparedIndex) {
        indexNeedsRead = false
        durableBeforeEnrichment = null
        index = prepared
    }

    fun setScanning(value: Boolean) { scanning.value = value }

    internal suspend fun <T> withScanning(block: suspend () -> T): T {
        setScanning(true)
        return try {
            block()
        } finally {
            setScanning(false)
        }
    }

    /** 扫描结果整体替换索引并持久化。 */
    fun replaceAll(list: List<LocalSong>) { mutate { list } }

    internal fun discardIndexEntry(id: String) = mutate { songs -> songs.filterNot { it.id == id } }

    internal fun removeDeleted(files: DeletedLocalFiles) = synchronized(lock) {
        retryIndexReadLocked()
        commitLocked(index.songs.filterNot { it.id in files.ids || it.uri in files.uris }, files)
    }

    /**
     * 下载完成且真实 URI 已通过访问校验后，将这一个文件增量写入本地索引。
     * 不扫描目录，也不替换其它本地文件；同 URI 条目沿用原有 ID 与用户补全信息。
     * modifiedAt 由调用方传入真实目录时间；没有真实来源时保持为 0，不能用入库时间伪造。
     */
    fun registerDownloaded(
        song: OnlineSong,
        uri: String,
        spec: AudioSpecification,
        durationMs: Long,
        sizeBytes: Long,
        displayName: String,
        modifiedAt: Long = 0L,
    ): LocalSong = synchronized(lock) {
        require(uri.isNotBlank()) { "下载文件 URI 不能为空" }
        retryIndexReadLocked()
        val current = index.songs
        val existing = findByUri(uri)
        val registered = buildDownloadedSong(
            song = song,
            uri = uri,
            spec = spec,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            displayName = displayName,
            modifiedAt = modifiedAt,
            existing = existing,
        )
        val updated = if (existing == null) {
            current + registered
        } else {
            current.map { if (it.id == existing.id) registered else it }
        }
        commitLocked(updated)
        registered
    }

    /** 按读取快照提交标签结果，保留同一文件后来测得的音频规格；失效结果不写盘、不发布。 */
    internal suspend fun updateMetadata(expected: LocalSong, song: LocalSong): LocalSong? {
        require(song.id == expected.id && song.uri == expected.uri)
        return retryIndexWrite { retry ->
            synchronized(lock) {
                retryIndexReadLocked()
                val latest = index.byId[expected.id]
                if (latest == null || !expected.sameTagVersion(latest)) {
                    // 索引可能已提交，失败的是后续用户库保存。重试只能刷新已提交版本的引用。
                    if (retry && song.sameTagVersion(latest)) {
                        UserLibrary.refreshLocalSongs(index.byId)
                        return@synchronized latest
                    }
                    return@synchronized null
                }
                val updated = song.copy(lyricDocumentIds = latest.lyricDocumentIds,
                    mimeType = latest.mimeType, sampleRate = latest.sampleRate,
                    bitrate = latest.bitrate, bitDepth = latest.bitDepth, channelCount = latest.channelCount)
                if (updated != latest) commitLocked(index.songs.map { if (it.id == expected.id) updated else it })
                else if (retry) UserLibrary.refreshLocalSongs(index.byId)
                updated
            }
        }
    }

    /**
     * 由播放层在 resourceId=localmedia 且已识别实际音轨后调用。
     * observed 是数据源实际选中的不可变本地文件快照，不重新按标题/歌手匹配。
     * 索引更新与 JSON 持久化全部在 IO 协程中执行，不阻塞点播或主线程。
     * 返回的 Job 仅用于需要等待索引刷新（例如测试）的调用方，普通播放调用可直接忽略。
     */
    fun recordAudioSpecification(observed: LocalSong, spec: AudioSpecification): Job =
        audioSpecificationScope.launch {
            try {
                retryIndexWrite {
                    mutate { current ->
                        // 只允许把这次播放识别到的规格写回同一个文件；删除/替换后的条目不接受旧播放结果。
                        val currentSong = index.byId[observed.id]?.takeIf(observed::sameFileVersion) ?: return@mutate current

                        val measuredMime = spec.mimeType?.trim()?.takeIf { it.isNotEmpty() }
                        // PCM 轨可来自已知无损容器；其余格式以这次实际选中的编码为准。
                        val mime = if (measuredMime == "audio/raw" && currentSong.isLossless) {
                            currentSong.mimeType
                        } else measuredMime ?: currentSong.mimeType
                        val measured = spec.copy(mimeType = mime).withKnownFileFields(currentSong.audioSpecification)
                        val updated = currentSong.copy(
                            mimeType = mime,
                            sampleRate = measured.sampleRate,
                            bitrate = measured.bitrate,
                            bitDepth = measured.bitDepth,
                            channelCount = measured.channelCount,
                        )
                        if (updated == currentSong) current else current.map { if (it.id == updated.id) updated else it }
                    }
                }
            } catch (error: IOException) {
                Log.e("LocalMediaStore", "写入本地音频规格失败", error)
            }
        }

    fun clear() { mutate { emptyList() } }

    /** 启动时两边谁先就绪都能刷新，索引与记录始终按同一锁顺序提交。 */
    internal fun refreshLibrary() = synchronized(lock) {
        if (index.byId.isNotEmpty()) UserLibrary.refreshLocalSongs(index.byId)
    }

    /** 在索引锁内读取当前完整快照。 */
    internal fun <T> withIndexLock(block: (List<LocalSong>) -> T): T = synchronized(lock) { block(index.songs) }

    /** 捕获一次扫描/补全使用的索引基线；提交时会在同一锁内与当前索引三方合并。 */
    internal fun snapshot(canRebuild: Boolean = false): PreparedIndex = synchronized(lock) {
        retryIndexReadLocked(canRebuild)
        index
    }

    /**
     * 在索引锁内合并 baseline、单次 IO 得到的 scanned 与当前索引：
     * - baseline 中存在、当前已删除的条目不重新加入；
     * - 当前相对 baseline 的更新优先保留；
     * - 扫描开始后新增的当前条目和本次扫描新发现的条目都保留。
     * 读取失败的来源由扫描器回填其 baseline 条目，因此不会被误判为空来源而清除。
     * 从损坏索引重建时返回 true，扫描器据此跳过本轮队列清理。
     */
    internal fun commitScanned(
        baseline: PreparedIndex,
        scanned: List<LocalSong>,
        missing: List<LocalMediaReference> = emptyList(),
        canRebuild: Boolean = false,
    ): Boolean = synchronized(lock) {
        val rebuilding = retryIndexReadLocked(canRebuild)
        val merged = mergeScanned(baseline, scanned)
        if (rebuilding) {
            val prepared = prepareIndex(merged)
            preserveUnreadableIndex(File(checkNotNull(appContext).filesDir, FILE_NAME))
            persist(prepared.songs)
            publishIndexLocked(prepared)
            refreshLibrary()
            return@synchronized true
        }
        val confirmed = missing.takeIf { it.isNotEmpty() }?.let {
            val remainingIds = merged.mapTo(hashSetOf(), LocalSong::id)
            val remainingUris = merged.mapTo(hashSetOf(), LocalSong::uri)
            val deleted = it.filterNot { song -> song.id in remainingIds || song.uri in remainingUris }
            DeletedLocalFiles(deleted.mapTo(hashSetOf(), LocalMediaReference::id), deleted.mapTo(hashSetOf(), LocalMediaReference::uri))
        }
        commitLocked(merged, confirmed, rescan = true)
        appContext?.let { context ->
            // 恢复文件可能仍引用原索引的歌词和封面。
            val recoveryFiles = context.filesDir.list { _, name ->
                name.startsWith("$FILE_NAME.") && name.endsWith(RECOVERY_SUFFIX)
            }
            if (recoveryFiles?.isEmpty() == true) pruneLocalFillFiles(context, index.songs)
        }
        false
    }

    internal fun publishScannedSpecifications(baseline: PreparedIndex, scanned: List<LocalSong>) = synchronized(lock) {
        retryIndexReadLocked()
        val merged = mergeScanned(baseline, scanned)
        if (merged != index.songs) {
            val prepared = prepareIndex(merged)
            if (durableBeforeEnrichment == null) durableBeforeEnrichment = index
            index = prepared
        }
    }

    internal fun saveScannedSpecifications() = synchronized(lock) {
        retryIndexReadLocked()
        val before = durableBeforeEnrichment ?: return@synchronized
        try {
            persist(index.songs)
        } catch (failure: Exception) {
            index = before
            throw failure
        } finally {
            durableBeforeEnrichment = null
        }
    }

    private fun mergeScanned(baseline: PreparedIndex, scanned: List<LocalSong>): List<LocalSong> {
        val latest = index
        val merged = scanned.mapNotNullTo(ArrayList(scanned.size)) { song ->
            val old = baseline.byId[song.id]
            val current = latest.byId[song.id]
            if (current == null && old != null) null else mergeScannedSong(song, old, current)
        }
        if (baseline !== latest) {
            val scannedIds = scanned.mapTo(hashSetOf(), LocalSong::id)
            latest.songs.filterTo(merged) { it.id !in scannedIds && it != baseline.byId[it.id] }
        }
        return merged
    }

    internal fun refreshScannedSong(expected: LocalSong, scanned: LocalSong) = mutate { songs ->
        songs.map { if (it.id == expected.id) mergeScannedSong(scanned, expected, it) else it }
    }

    /** 清除缓存目录后同步移除只指向该目录的封面地址，避免持久化失效 file URI。 */
    fun invalidateCachedCovers(directory: File): Boolean {
        val root = directory.absolutePath.trimEnd(File.separatorChar) + File.separator
        var changed = false
        mutate { current ->
            current.map { song ->
                val path = song.coverUri?.let(Uri::parse)?.takeIf { it.scheme == "file" }?.path
                if (path != null && File(path).absolutePath.startsWith(root)) {
                    changed = true
                    song.copy(coverUri = null, infoFilled = false)
                } else {
                    song
                }
            }
        }
        return changed
    }

    val count: Int get() = index.byId.size

    fun find(id: String): LocalSong? = index.byId[id]

    // MediaStore的external和external_primary可指向同一媒体ID，不能按地址字符串拆成两首。
    fun findByUri(uri: String): LocalSong? = index.run {
        byUri[uri] ?: byId[idForUri(uri)]?.takeIf { it.id.startsWith("ms_") }
    }

    private fun versionedCandidates(title: String, album: String, excludedUris: Set<String>): List<LocalSong> {
        val candidates = index.byTitle[LocalSong.titleKeyOf(title)] ?: return emptyList()
        val version = SourceResolver.versionTags(title, album)
        return candidates.filter { song ->
            song.uri !in excludedUris && SourceResolver.versionTags(song.title, song.album) == version
        }
    }

    fun match(title: String, artist: String, album: String = ""): LocalSong? {
        val artistKey = LocalSong.artistKeyOf(artist)
        return versionedCandidates(title, album, emptySet()).asSequence()
            .filter { it.artistKey == artistKey }.maxWithOrNull(localPreferenceComparator)
    }

    /**
     * 只在两边的音频规格都能给出明确结论时返回 true。
     * 未知规格、不同压缩编码或同档位不作猜测，下载记录继续保持优先。
     */
    internal fun isHigherQuality(local: LocalSong, downloaded: AudioSpecification): Boolean =
        compareAudioSpecifications(local.audioSpecification, downloaded) > 0

    /** 网络曲目 → 本地文件：标题/歌手候选还需通过时长校验，避免 Live/Remix 被归一化后误播。 */
    fun matchSong(song: OnlineSong, excludedUris: Set<String> = emptySet()): LocalSong? {
        if (song.source == LocalSong.SOURCE) return index.byId[song.songmid]
        if (song.isBookChapter) return null
        val candidates = versionedCandidates(song.name, song.albumName, excludedUris)
        if (candidates.isEmpty()) return null
        val durationMs = song.intervalSeconds.takeIf { it > 0 }?.times(1_000L)
        val artistKey = LocalSong.artistKeyOf(song.singer)
        val exactArtist = candidates.filter { artistKey.isNotBlank() && it.artistKey == artistKey }
        bestCandidate(exactArtist, durationMs)?.let { return it }
        if (durationMs == null) return null
        return bestCandidate(
            candidates.filter {
                (artistKey.isBlank() || it.artistKey.isBlank()) &&
                    SourceResolver.compatibleKnownAlbums(song.albumName, it.album)
            },
            durationMs,
            allowUnknownDuration = false,
        )
    }

    private fun bestCandidate(
        candidates: List<LocalSong>,
        durationMs: Long?,
        allowUnknownDuration: Boolean = true,
    ): LocalSong? {
        val viable = candidates.filter { local ->
            durationMs == null ||
                (allowUnknownDuration && local.durationMs <= 0L) ||
                (local.durationMs > 0L && abs(local.durationMs - durationMs) <= DURATION_TOLERANCE_MS)
        }
        val durationComparator = compareBy<LocalSong> { local ->
            when {
                durationMs == null -> 0L
                local.durationMs <= 0L -> -(DURATION_TOLERANCE_MS + 1L)
                else -> -abs(local.durationMs - durationMs)
            }
        }
        // 身份/版本和时长已过门槛：不能因编码尾部相差几十毫秒就让128K压过HR。
        // 已知且匹配的时长仍优先于完全未知的文件，然后按真实规格选优。
        return viable.maxWithOrNull(compareBy<LocalSong> { durationMs == null || it.durationMs > 0 }
            .then(localPreferenceComparator).then(durationComparator))
    }

    fun matchTrack(track: UiTrack): LocalSong? {
        if (track.source == LocalSong.SOURCE) return index.byId[track.uid.removePrefix("${LocalSong.SOURCE}_")]
        val raw = track.raw ?: return match(track.title, track.artist, track.album)
        return OnlineSong.from(raw)?.let { matchSong(it) }
    }

    private fun mutate(transform: (List<LocalSong>) -> List<LocalSong>) = synchronized(lock) {
        retryIndexReadLocked()
        commitLocked(transform(index.songs))
    }

    private fun commitLocked(updated: List<LocalSong>, deleted: DeletedLocalFiles? = null, rescan: Boolean = false) {
        val previous = index
        val prepared = updated.takeUnless { it == previous.songs }?.let(::prepareIndex)?.takeUnless { it.songs == previous.songs }
        if (prepared != null) {
            persist(prepared.songs)
            publishIndexLocked(prepared)
        }
        // 上次标签编辑可能已写入索引但未能更新用户库，重扫时仍须核对引用。
        if (prepared != null || deleted != null || rescan) UserLibrary.refreshLocalSongs(index.byId, previous.byId, deleted)
    }

    /** 旧版本重复ID按原顺序合并，修复时不删除媒体文件。 */
    private fun prepareIndex(list: List<LocalSong>): PreparedIndex {
        val idIndex = LinkedHashMap<String, LocalSong>(list.size)
        for (song in list) idIndex[song.id] = preserveLocalEnrichment(song, idIndex[song.id])
        // 固定已提交的顺序，避免调用方复用可变列表时把改动误判为未变化。
        val unique = idIndex.values.toList()
        val uriIndex = HashMap<String, LocalSong>()
        val titleIndex = HashMap<String, MutableList<LocalSong>>()
        unique.forEach { song ->
            // 在线曲目打开文件时才做匹配，此时不能再指定分轨边界。
            if (song.cue != null) return@forEach
            uriIndex[song.uri] = song
            titleIndex.getOrPut(song.titleKey) { ArrayList(1) }.add(song)
        }
        return PreparedIndex(unique, idIndex, uriIndex, titleIndex)
    }

    // 根对象仅保留数组序号，让 JSONObject 裁决转义键、重复键和非数组覆盖。
    // 完整校验根对象后才发布歌曲，截断文件不能留下已读的前几批。
    internal fun readIndex(file: File): List<LocalSong> {
        val stream = try {
            file.inputStream()
        } catch (error: FileNotFoundException) {
            if (Files.notExists(file.toPath())) return emptyList()
            throw error
        }
        try {
            stream.use { input ->
                val root = StringBuilder()
                val arrays = ArrayList<ArrayList<LocalSong>>()
                var buffer = ByteArray(READ_BUFFER_SIZE)
                var size = 0
                var depth = 0
                while (true) {
                    if (size == buffer.size) {
                        val extra = input.available().coerceIn(1, size)
                        buffer = buffer.copyOf(size + extra)
                    }
                    val read = input.read(buffer, size, buffer.size - size)
                    if (read > 0) size += read
                    val end = NativeDsp.indexBoundary(buffer, size, depth)
                    if (end < 0) {
                        if (read < 0) throw InvalidIndexException("本地曲库索引不完整")
                        continue
                    }
                    val separator = buffer[end].toInt().toChar()
                    val inArray = depth == 2
                    if (inArray) buffer[end] = ']'.code.toByte()
                    val text = buffer.decodeToString(0, if (inArray) end + 1 else end)
                    if (!inArray && separator == '}') {
                        val key = JSONObject(root.append(text).append('}').toString()).optJSONArray("songs")
                            ?: throw InvalidIndexException("本地曲库索引缺少有效的 songs 数组")
                        return arrays[key.getInt(0)]
                    }

                    depth = if (inArray && separator == ']') 1 else 2
                    // 原地复用分隔符。长记录结束后先缩小缓冲区，再交给 Android JSON 解析。
                    val consumed = if (depth == 2) end else end + 1
                    val remaining = size - consumed
                    val next = if (buffer.size > READ_BUFFER_SIZE && remaining < READ_BUFFER_SIZE) {
                        ByteArray(READ_BUFFER_SIZE)
                    } else buffer
                    buffer = buffer.copyInto(next, 0, consumed, size)
                    size = remaining
                    if (depth == 2) buffer[0] = '['.code.toByte()

                    if (inArray) {
                        val batch = JSONArray(text)
                        val songs = arrays.last()
                        for (i in 0 until batch.length()) {
                            LocalSong.fromJson(batch.optJSONObject(i) ?: continue)?.let(songs::add)
                        }
                    } else {
                        root.append(text).append('[').append(arrays.size).append(']')
                        arrays.add(ArrayList())
                    }
                }
            }
        } catch (_: JSONException) {
            throw InvalidIndexException("本地曲库索引格式损坏")
        } catch (error: StackOverflowError) {
            throw IOException("本地曲库索引嵌套层级过深", error)
        } catch (error: LinkageError) {
            throw IOException("本地曲库索引解析模块不可用", error)
        }
    }

    private fun preserveUnreadableIndex(file: File) {
        // 归档后若新索引落盘失败，重试时复用已校验的副本，避免占满剩余空间。
        val digest = file.inputStream().use { it.sha256Hex() }
        val archive = file.resolveSibling("$FILE_NAME.$digest$RECOVERY_SUFFIX")
        if (archive.isFile && archive.inputStream().use { it.sha256Hex() } == digest) return
        writeFileAtomically(archive, requireAtomicMove = true) { output ->
            if (file.inputStream().use { it.sha256Hex(output) } != digest) throw IOException("归档时本地曲库索引已变更")
        }
    }

    private class InvalidIndexException(message: String) : IOException(message)

    private fun buildDownloadedSong(
        song: OnlineSong,
        uri: String,
        spec: AudioSpecification,
        durationMs: Long,
        sizeBytes: Long,
        displayName: String,
        modifiedAt: Long,
        existing: LocalSong?,
    ): LocalSong {
        val measuredMime = spec.mimeType?.trim()?.takeIf { it.isNotEmpty() }
        val displayMime = mimeTypeFromDisplayName(displayName)
        val mimeType = when {
            measuredMime == "audio/raw" -> displayMime ?: existing?.mimeType ?: measuredMime
            else -> measuredMime ?: displayMime ?: existing?.mimeType.orEmpty()
        }
        val title = song.name.trim().ifBlank {
            existing?.title?.takeIf { it.isNotBlank() }
                ?: displayName.substringBeforeLast('.', displayName).trim().ifBlank { "未知歌曲" }
        }
        val downloaded = LocalSong(
            id = idForUri(uri, existing?.id),
            uri = uri,
            title = title,
            artist = song.singer.trim(),
            album = song.albumName.trim(),
            durationMs = durationMs.coerceAtLeast(0L),
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            mimeType = mimeType,
            sampleRate = spec.sampleRate.coerceAtLeast(0),
            bitrate = spec.bitrate.coerceAtLeast(0),
            modifiedAt = modifiedAt.coerceAtLeast(0L),
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            year = song.year ?: 0,
            folder = existing?.folder?.takeIf { it.isNotBlank() } ?: downloadedFolder(uri, displayName),
            coverUri = existing?.coverUri ?: song.img,
            infoFilled = existing?.infoFilled ?: false,
            bitDepth = spec.bitDepth.takeIf { it > 0 } ?: -1,
            channelCount = spec.channelCount.takeIf { it > 0 } ?: -1,
        )
        if (existing == null) return downloaded

        // 下载注册只刷新这个 URI 的物理文件信息；已有联网补全、年份和封面不能被新快照抹掉。
        val sameVersion = downloaded.sameFileVersion(existing)
        return downloaded.copy(
            artist = existing.artist.ifBlank { downloaded.artist },
            album = existing.album.ifBlank { downloaded.album },
            year = existing.year.takeIf { it > 0 } ?: downloaded.year,
            coverUri = existing.coverUri,
            infoFilled = existing.infoFilled,
            lyricDocumentIds = existing.lyricDocumentIds,
            tagEditId = existing.tagEditId.takeIf { sameVersion },
            manualFields = if (sameVersion) existing.manualFields else 0,
            fillProfile = if (sameVersion) existing.fillProfile else 0,
            libraryLyrics = existing.libraryLyrics.takeIf { sameVersion },
        )
    }

    /** 扫描与下载共用文件身份；已入库ID原样保留，新文档不再使用易碰撞的32位哈希。 */
    internal fun idForUri(uri: String, existingId: String? = null): String {
        if (existingId != null) return existingId
        val parsed = runCatching { java.net.URI(uri) }.getOrNull()
        val mediaId = parsed?.takeIf {
            it.authority == "media" && it.path?.substringBeforeLast('/')?.endsWith("/audio/media") == true
        }?.path?.substringAfterLast('/')?.toLongOrNull()
        return if (mediaId != null) "ms_$mediaId" else "doc_${uri.sha256Hex()}"
    }

    private fun mimeTypeFromDisplayName(displayName: String): String? = when (
        displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    ) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav", "wave" -> "audio/wav"
        "ape" -> "audio/ape"
        "m4a", "mp4" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "dsf", "dff", "dsd" -> "audio/dsd"
        else -> null
    }

    private fun downloadedFolder(uri: String, displayName: String): String {
        val parsed = runCatching { java.net.URI(uri) }.getOrNull()
        if (parsed?.authority == "media") return "Melora"
        val path = parsed?.path.orEmpty()
        return path.substringBeforeLast('/', "").substringAfterLast('/').substringAfter(':')
            .ifBlank { displayName.substringBeforeLast('/', "").substringAfterLast('/').ifBlank { "Melora" } }
    }

    private suspend fun <T> retryIndexWrite(write: (retry: Boolean) -> T): T = try {
        write(false)
    } catch (error: IOException) {
        Log.w("LocalMediaStore", "本地索引写入失败，稍后重试", error)
        delay(1_000L)
        write(true)
    }

    private class Block(val offset: Long, val size: Long, val checksum: Long) {
        // 旧文件仅作编码缓存。缺失、截断或内容改变时用完整内存快照重新编码。
        fun read(source: RandomAccessFile, buffer: ByteArray): Boolean {
            if (size > buffer.size) return false
            return try {
                source.seek(offset)
                source.readFully(buffer, 0, size.toInt())
                CRC32().apply { update(buffer, 0, size.toInt()) }.value == checksum
            } catch (_: IOException) {
                false
            }
        }
    }

    // 编码和旧块复用共享一条输出流，边写边统计区间，不持有整批曲目的 JSON。
    private class IndexOutput(private val out: OutputStream) : OutputStream() {
        val crc = CRC32()
        var position = 0L
        override fun write(value: Int) {
            out.write(value)
            crc.update(value)
            position++
        }
        override fun write(data: ByteArray, off: Int, len: Int) {
            out.write(data, off, len)
            crc.update(data, off, len)
            position += len
        }
    }

    private fun persist(snapshot: List<LocalSong>) {
        val file = File(appContext?.filesDir ?: return, FILE_NAME)
        try {
            val next = ArrayList<Block>(snapshot.size / BLOCK_SONGS)
            writeFileAtomically(file) { output ->
                val sink = output.buffered(READ_BUFFER_SIZE)
                val source = if (diskBlocks.isEmpty()) null else try {
                    RandomAccessFile(file, "r")
                } catch (_: FileNotFoundException) {
                    null
                }
                source.use { writeRows(snapshot, IndexOutput(sink), it, next) }
                sink.flush()
            }
            diskBlocks = next
        } catch (error: OutOfMemoryError) {
            throw IOException("内存不足，无法保存本地曲库索引", error)
        }
    }

    private fun writeRows(
        songs: List<LocalSong>,
        out: IndexOutput,
        source: RandomAccessFile?,
        blocks: MutableList<Block>,
    ) {
        val previous = (durableBeforeEnrichment ?: index).songs
        val buffer = ByteArray(READ_BUFFER_SIZE)
        val writer = out.bufferedWriter()
        writer.write("""{"version":1,"savedAt":${System.currentTimeMillis()},"songs":[""")
        writer.flush()
        for (start in songs.indices step BLOCK_SONGS) {
            if (start > 0) out.write(','.code)
            val end = minOf(songs.size, start + BLOCK_SONGS)
            val old = diskBlocks.getOrNull(start / BLOCK_SONGS)
            val offset = out.position
            out.crc.reset()
            if (old != null && source != null && end <= previous.size && end - start == BLOCK_SONGS &&
                (start until end).all { previous[it] == songs[it] } && old.read(source, buffer)
            ) {
                out.write(buffer, 0, old.size.toInt())
            } else {
                songs.subList(start, end).joinTo(writer, separator = ",") { it.toJson().toString() }
                writer.flush()
            }
            if (end - start == BLOCK_SONGS) blocks.add(Block(offset, out.position - offset, out.crc.value))
        }
        writer.write("]}")
        writer.flush()
    }

    internal class PreparedIndex(
        val songs: List<LocalSong>,
        val byId: Map<String, LocalSong>,
        val byUri: Map<String, LocalSong>,
        val byTitle: Map<String, List<LocalSong>>,
    )

    private enum class AudioKind { Compressed, Lossless, Dsd }

    private fun compareAudioSpecifications(left: AudioSpecification, right: AudioSpecification): Int {
        val leftKind = knownAudioKind(left) ?: return 0
        val rightKind = knownAudioKind(right) ?: return 0
        if (leftKind != rightKind) return leftKind.ordinal.compareTo(rightKind.ordinal)

        return when (leftKind) {
            AudioKind.Compressed -> {
                if (normalizedCodec(left.mimeType) != normalizedCodec(right.mimeType)) 0
                else compareKnownPositive(left.bitrate, right.bitrate)
            }
            AudioKind.Lossless -> {
                // 位深是无损音质的第一判据；缺任一值时不拿采样率猜测高低。
                if (left.bitDepth <= 0 || right.bitDepth <= 0) 0
                else compareKnownPositive(left.bitDepth, right.bitDepth).let { depth ->
                    if (depth != 0) depth else compareKnownPositive(left.sampleRate, right.sampleRate)
                }
            }
            AudioKind.Dsd -> compareKnownPositive(left.sampleRate, right.sampleRate)
        }
    }

    private fun knownAudioKind(spec: AudioSpecification): AudioKind? = when {
        spec.isDsd -> AudioKind.Dsd
        spec.isLossless -> AudioKind.Lossless
        spec.verifiedQuality != null -> AudioKind.Compressed
        else -> null
    }

    private fun normalizedCodec(mimeType: String?): String? = mimeType
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.takeIf { it.isNotEmpty() }
        ?.let { mime ->
            when (mime) {
                "audio/mp3" -> "audio/mpeg"
                "audio/aac" -> "audio/mp4a-latm"
                else -> mime
            }
        }

    private fun compareKnownPositive(left: Int, right: Int): Int = when {
        left <= 0 || right <= 0 -> 0
        else -> left.compareTo(right)
    }

    private val localPreferenceComparator = compareBy<LocalSong>(
        { it.isMaster },
        { it.isLossless },
        // 同为无损时，实测位深优先于码率/采样率，避免 16bit/96k 压过 24bit/48k。
        { song -> if (song.isLossless) song.bitDepth.takeIf { it > 0 } ?: 0 else 0 },
        { it.bitrate },
        { it.sampleRate },
        { it.sizeBytes },
    )
}
