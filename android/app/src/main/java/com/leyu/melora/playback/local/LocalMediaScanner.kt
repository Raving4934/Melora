package com.leyu.melora.playback.local

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.database.CursorWrapper
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.UserLibrary
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LocalMediaReference(val id: String, val uri: String, val folder: String) {
    val mediaStoreVolume = uri.takeIf {
        it.startsWith("content://media/") && it.substringBeforeLast('/').endsWith("/audio/media")
    }?.substringAfter("content://media/")?.substringBefore('/')
}

/**
 * 本地媒体扫描：
 * - 安卓媒体库（MediaStore，音乐类条目）
 * - 自定义文件夹（SAF 目录树递归）
 * 自定义文件夹启用时媒体库自动让位；短音频/小音频按开关过滤。
 */
object LocalMediaScanner {
    private const val SHORT_THRESHOLD_MS = 60_000L
    private const val SMALL_THRESHOLD_BYTES = 1_048_576L
    private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "wav", "ape", "aac", "m4a", "alac", "ogg", "opus", "wma", "dsf", "dff", "mp4")
    private val scanMutex = Mutex()

    private data class SourceIndex(
        val songs: List<LocalSong>,
        val observed: Set<String>,
    )

    private data class MediaStoreCoverage(val folders: Set<String>, val volumes: Set<String>) {
        fun covers(reference: LocalMediaReference): Boolean = when (val volume = reference.mediaStoreVolume) {
            AGGREGATE_MEDIA_VOLUME -> reference.folder in folders
            else -> volume in volumes
        }
    }

    internal fun missingAudioPermission(context: Context): String? =
        sharedAudioReadPermission.takeIf { MeloraSettings.localUseMediaStore.value && !context.canReadSharedAudio() }

    data class ScanResult(val count: Int, val failedSources: Int) {
        val message: String get() = "扫描完成，本地库共 $count 首歌曲" +
            if (failedSources > 0) "；$failedSources 个来源暂无法读取，已保留旧记录，请检查目录授权" else ""
    }

    suspend fun scan(context: Context): ScanResult =
        scanMutex.withLock {
            withContext(Dispatchers.IO) {
                val appContext = context.applicationContext
                LocalMediaStore.withScanning {
                    val baseline = LocalMediaStore.snapshot(canRebuild = true)
                    val references = UserLibrary.localMediaReferences()
                    val priorFiles = (baseline.songs.asSequence().map { LocalMediaReference(it.id, it.uri, it.folder) } + references)
                        .distinctBy { it.id to it.uri }.toList()
                    val successful = mutableListOf<LocalSong>()
                    val failed = mutableListOf<LocalSong>()
                    val observed = hashSetOf<String>()
                    val missing = mutableListOf<LocalMediaReference>()
                    var failedSources = 0
                    fun collect(
                        index: SourceIndex?,
                        previous: List<LocalMediaReference>,
                        canRemove: (LocalMediaReference) -> Boolean,
                    ) {
                        if (index != null) {
                            successful += index.songs
                            observed += index.observed
                        }
                        var incomplete = index == null
                        previous.forEach { song ->
                            if (index?.observed?.contains(song.observationKey()) == true) return@forEach
                            if (index != null && canRemove(song)) {
                                missing += song
                            } else {
                                baseline.byId[song.id]?.takeIf { it.uri == song.uri }?.let(failed::add)
                                // 旧聚合 URI 没有原卷信息，单条引用无法确认不代表来源读取失败。
                                incomplete = incomplete || when (song.mediaStoreVolume) {
                                    AGGREGATE_MEDIA_VOLUME -> song.folder.isNotBlank()
                                    INTERNAL_MEDIA_VOLUME -> false // 系统扫描使用外部集合。
                                    else -> true
                                }
                            }
                        }
                        if (incomplete) failedSources++
                    }
                    val useMediaStore = MeloraSettings.localUseMediaStore.value
                    if (useMediaStore) {
                        val libraryFolders by lazy(LazyThreadSafetyMode.NONE) {
                            references.asSequence().filter {
                                it.folder.isNotBlank() && it.mediaStoreVolume == AGGREGATE_MEDIA_VOLUME
                            }.groupingBy(LocalMediaReference::uri).fold(
                                initialValueSelector = { _, first -> first.folder },
                                operation = { _, agreed, next -> agreed.takeIf { it == next.folder }.orEmpty() },
                            )
                        }
                        val previous = priorFiles.mapNotNullCancellable { reference ->
                            val volume = reference.mediaStoreVolume ?: return@mapNotNullCancellable null
                            if (volume != AGGREGATE_MEDIA_VOLUME || reference.folder.isNotBlank()) return@mapNotNullCancellable reference
                            val folder = baseline.byUri[reference.uri]?.folder.orEmpty()
                                .ifBlank { libraryFolders[reference.uri].orEmpty() }
                            if (folder.isBlank()) reference else reference.copy(folder = folder)
                        }
                        val folders = previous.asSequence().filter { it.mediaStoreVolume == AGGREGATE_MEDIA_VOLUME }
                            .map(LocalMediaReference::folder).filter(String::isNotBlank).toSet()
                        val hasNamedVolumes = previous.any {
                            it.mediaStoreVolume != AGGREGATE_MEDIA_VOLUME && it.mediaStoreVolume != INTERNAL_MEDIA_VOLUME
                        }
                        val readableBefore = mediaStoreCoverage(appContext, folders, hasNamedVolumes)
                        val mediaStore = readableBefore?.let {
                            scanSource { scanMediaStore(appContext, previousById = baseline.byId) }
                        }
                        // 无权限时查询可能只返回自有文件。只有查询前后均有权限且已挂载的卷能确认缺失。
                        val readableAfter = readableBefore?.let { mediaStoreCoverage(appContext, folders, hasNamedVolumes) }
                        collect(mediaStore?.takeIf { readableAfter != null }, previous) {
                            readableBefore?.covers(it) == true && readableAfter?.covers(it) == true
                        }
                    }
                    val folders = MeloraSettings.localFolders.value
                    val idsByUri by lazy(LazyThreadSafetyMode.NONE) { documentIds(baseline, references) }
                    for (folderUri in folders) {
                        currentCoroutineContext().ensureActive()
                        val tree = folderUri.toUri()
                        val folder = scanSource { scanFolderTree(appContext, tree, idsByUri, baseline.byUri) }
                        val previous = priorFiles.mapNotNullCancellable {
                            it.takeIf { matchesTree(it.uri, tree, includeAliases = folder == null) }
                        }
                        collect(folder, previous) { true }
                    }
                    val scannedById = LinkedHashMap<String, LocalSong>(successful.size + failed.size)
                    successful.forEach { song ->
                        currentCoroutineContext().ensureActive()
                        if (keep(song)) scannedById.putIfAbsent(song.id, song)
                    }
                    // 成功来源优先，避免重叠配置时失败来源回填旧快照覆盖成功扫描结果。
                    failed.forEach { song ->
                        currentCoroutineContext().ensureActive()
                        scannedById.putIfAbsent(song.id, song)
                    }
                    val deleted = missing.filterNot { it.observationKey() in observed }
                    val scanned = scannedById.values.map { song ->
                        readChangedLocalSpecifications(song, baseline.byId[song.id], Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            LocalAudioSpecificationProbe.readForIndex(appContext, it)
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    // 提交时在 LocalMediaStore 锁内合并 baseline/scanned/current，冲突不重做 IO。
                    val rebuilt = LocalMediaStore.commitScanned(
                        baseline, scanned, deleted,
                        canRebuild = failedSources == 0 && (useMediaStore || folders.isNotEmpty()),
                    )
                    if (!rebuilt) com.leyu.melora.playback.PlaybackController.checkLocalQueue(appContext)
                    ScanResult(LocalMediaStore.count, failedSources)
                }
            }
        }

    private fun documentIds(baseline: LocalMediaStore.PreparedIndex, references: List<LocalMediaReference>): Map<String, String> {
        val saved = references.filterNot { it.id in baseline.byId || it.id.startsWith("cue_") }.distinctBy { it.id to it.uri }
        // 旧哈希 ID 仅在本机记录能唯一确定地址和身份时复用。
        val retained = saved.groupBy(LocalMediaReference::id).values.mapNotNull { it.singleOrNull() }
            .groupBy(LocalMediaReference::uri).values.mapNotNull { it.singleOrNull() }
        val ids = retained.associateTo(HashMap()) { it.uri to it.id }
        return baseline.songs.associateTo(ids) {
            it.uri to if (it.cue == null) it.id else it.id.substringAfter("cue_${it.cue.number}_")
        }
    }

    /** 后台补全媒体库条目的实测采样率、码率与位深。 */
    suspend fun enrich(context: Context, onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }) = scanMutex.withLock {
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val baseline = LocalMediaStore.snapshot()
            try {
                enrichLocalSpecifications(
                    baseline.songs, supportsSampleRate = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                    readSpec = { LocalAudioSpecificationProbe.readForIndex(appContext, it) },
                    onProgress = onProgress,
                ) { scanned ->
                    LocalMediaStore.publishScannedSpecifications(baseline, scanned)
                }
            } finally {
                LocalMediaStore.saveScannedSpecifications()
            }
        }
    }

    internal suspend fun <T> scanSource(scan: suspend () -> T): T? {
        return try {
            currentCoroutineContext().ensureActive()
            scan()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private suspend fun <T, R : Any> List<T>.mapNotNullCancellable(transform: (T) -> R?): List<R> {
        val caller = currentCoroutineContext()
        return mapNotNull { song ->
            caller.ensureActive()
            transform(song)
        }
    }

    private fun LocalMediaReference.observationKey(): String = if (mediaStoreVolume != null) "ms_${uri.substringAfterLast('/')}" else uri

    private fun mediaStoreCoverage(context: Context, folders: Set<String>, hasNamedVolumes: Boolean): MediaStoreCoverage? {
        if (!context.canReadSharedAudio()) return null
        val storage = context.getSystemService(StorageManager::class.java) ?: return MediaStoreCoverage(emptySet(), emptySet())
        val volumes = if (hasNamedVolumes && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getExternalVolumeNames(context) }.getOrDefault(emptySet())
        } else emptySet()
        return MediaStoreCoverage(folders.filterTo(hashSetOf(), storage::hasReadableMediaFolder), volumes)
    }

    private fun matchesTree(songUri: String, tree: Uri, includeAliases: Boolean): Boolean {
        val song = songUri.toUri()
        if (song.scheme != tree.scheme || song.authority != tree.authority) return false
        return runCatching {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(tree)
            val sameTree = DocumentsContract.isTreeUri(song) && DocumentsContract.getTreeDocumentId(song) == treeDocumentId
            // 无法扫描时允许按旧路径保留；只有同一个授权根能确认删除。
            sameTree || includeAliases && DocumentsContract.getDocumentId(song).let {
                it == treeDocumentId || it.startsWith("$treeDocumentId/")
            }
        }.getOrDefault(false)
    }

    private fun keep(song: LocalSong): Boolean {
        if (song.cue == null && MeloraSettings.localExcludeShort.value && song.durationMs in 1 until SHORT_THRESHOLD_MS) return false
        if (MeloraSettings.localExcludeSmall.value && song.sizeBytes in 1 until SMALL_THRESHOLD_BYTES) return false
        return true
    }

    /** 旧标签任务已作废。只重读它指向的媒体行，保留下次播放重新匹配的机会。 */
    internal suspend fun refreshChangedMediaStoreSong(context: Context, expected: LocalSong): Boolean {
        val reference = LocalMediaReference(expected.id, expected.uri, expected.folder)
        if (reference.mediaStoreVolume == null || expected.uri.substringAfterLast('/').toLongOrNull() == null) return false
        return scanSource {
            val row = scanMediaStore(context, expected.uri.toUri()).songs.singleOrNull() ?: return@scanSource false
            val current = row.copy(id = expected.id, uri = expected.uri)
            if (expected.sameFileVersion(current)) return@scanSource false
            val previous = LocalMediaStore.find(expected.id)?.takeIf(expected::sameFileVersion)
            val scanned = readChangedLocalSpecifications(current, previous, Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                LocalAudioSpecificationProbe.readForIndex(context, it)
            }
            currentCoroutineContext().ensureActive()
            LocalMediaStore.refreshScannedSong(expected, scanned)
            true
        } == true
    }

    private suspend fun scanMediaStore(
        context: Context,
        uri: Uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        previousById: Map<String, LocalSong> = emptyMap(),
    ): SourceIndex {
        val bitrateColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) MediaStore.MediaColumns.BITRATE else null
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.IS_MUSIC,
        )
        val result = mutableListOf<LocalSong>()
        val names = mutableListOf<String>()
        val observed = hashSetOf<String>()
        val cursor = if (bitrateColumn == null) query(context, uri, projection) else try {
            query(context, uri, projection + bitrateColumn)
        } catch (_: IllegalArgumentException) {
            // 个别系统媒体提供器不接受可选列，仍可读取基础目录并从文件补全。
            query(context, uri, projection)
        }
        cursor.use {
                check(it.hasCompleteMediaResults()) { "系统媒体库未完整读取" }
                val idIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val modifiedIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                val addedIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val yearIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val pathIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val musicIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_MUSIC)
                val bitrateIndex = bitrateColumn?.let(it::getColumnIndex) ?: -1
                while (it.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val mediaId = it.getLong(idIndex)
                    val id = "ms_$mediaId"
                    observed += id
                    if (it.getInt(musicIndex) == 0) continue
                    val path = it.getString(pathIndex).orEmpty()
                    val folder = path.substringBeforeLast('/', "")
                    names += path.substringAfterLast('/')
                    val stem = path.substringAfterLast('/').substringBeforeLast('.')
                    val rawTitle = it.getString(titleIndex).orEmpty().ifBlank { stem }
                    val (title, artist) = restoreFromFileName(
                        rawTitle,
                        cleanUnknown(it.getString(artistIndex)),
                        stem,
                    )
                    result += LocalSong(
                        id = id,
                        uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId).toString(),
                        title = title,
                        artist = artist,
                        album = cleanFolderAlbum(
                            cleanUnknown(it.getString(albumIndex)),
                            folder.substringAfterLast('/'),
                        ),
                        durationMs = it.getLong(durationIndex),
                        sizeBytes = it.getLong(sizeIndex),
                        mimeType = it.getString(mimeIndex).orEmpty(),
                        sampleRate = 0,
                        bitrate = if (bitrateIndex >= 0) it.getInt(bitrateIndex).coerceAtLeast(0) else 0,
                        modifiedAt = it.getLong(modifiedIndex) * 1000L,
                        addedAt = it.getLong(addedIndex) * 1000L,
                        year = it.getInt(yearIndex),
                        folder = folder,
                    )
                }
        }
        // 只在全库扫描时读取可见的同目录 CUE。分区存储下不可读的文本可改用 SAF 目录授权。
        val split = mutableMapOf<String, List<LocalSong>>()
        if (uri == MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) {
            for ((folder, indices) in result.indices.groupBy { result[it].folder }) {
                currentCoroutineContext().ensureActive()
                if (!folder.startsWith('/')) continue
                val sheets = runCatching { File(folder).list { _, name -> name.endsWith(".cue", true) } }.getOrNull()
                if (sheets.isNullOrEmpty()) continue
                val expanded = expandCueSheets(indices.map(result::get), indices.map(names::get), sheets.asList()) {
                    File(folder, it).inputStream()
                }
                split.putAll(expanded.filter { it.cue != null }.groupBy(LocalSong::uri))
            }
        }
        for (index in result.indices) {
            val song = result[index]
            if (song.uri in split) continue
            val name = names[index]
            result[index] = readIncompleteMediaStoreFlac(song, previousById[song.id], name) {
                LocalTagReader.read(context, song.uri, song.mimeType, name)
            }
        }
        val songs = if (split.isEmpty()) result else result.flatMap { split[it.uri] ?: listOf(it) }
        return SourceIndex(songs, observed)
    }

    /** 把扫描协程取消传给provider，信号生命周期覆盖查询和游标遍历。 */
    private suspend fun query(context: Context, uri: Uri, projection: Array<String>): Cursor {
        val cancellation = Job(currentCoroutineContext()[Job])
        val signal = CancellationSignal()
        cancellation.invokeOnCompletion { cause -> if (cause != null) signal.cancel() }
        try {
            val cursor = context.contentResolver.query(uri, projection, null, null, null, signal)
                ?: error("媒体目录暂时不可用")
            return object : CursorWrapper(cursor) {
                override fun close() {
                    try { super.close() } finally { cancellation.complete() }
                }
            }
        } catch (error: Throwable) {
            cancellation.complete()
            throw error
        }
    }

    private suspend fun scanFolderTree(
        context: Context,
        treeUri: Uri,
        idsByUri: Map<String, String>,
        previousByUri: Map<String, LocalSong>,
    ): SourceIndex {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("无法读取自定义目录")
        require(root.exists() && root.isDirectory && root.canRead()) { "自定义目录权限已失效" }
        val result = mutableListOf<LocalSong>()
        val observed = hashSetOf<String>()
        val queue = ArrayDeque(listOf(DocumentsContract.getDocumentId(root.uri) to root.name.orEmpty()))
        val visited = hashSetOf<String>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (directoryId, folderName) = queue.removeFirst()
            if (!visited.add(directoryId)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(root.uri, directoryId)
            val firstSong = result.size
            val names = mutableListOf<String>()
            val cues = mutableListOf<String>()
            val lyrics = mutableMapOf<String, String>()
            // DocumentFile.listFiles会吞查询异常并返回空数组；直接查询才能区别“空目录”和“扫描失败”。
            query(context, children, projection).use {
                // 任一目录返回部分结果或错误时，整棵树保留扫描前的索引。
                check(it.hasCompleteMediaResults()) { "自定义目录未完整读取" }
                while (it.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = it.getString(0) ?: error("目录条目缺少ID")
                    val name = it.getString(1).orEmpty()
                    val mime = it.getString(2).orEmpty()
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        queue.add(id to name)
                        continue
                    }
                    val address = DocumentsContract.buildDocumentUriUsingTree(root.uri, id).toString()
                    observed += address
                    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val stem = name.substringBeforeLast('.')
                    if (extension == "cue") {
                        cues += id
                        continue
                    }
                    if (extension in LYRIC_EXTENSIONS) {
                        // 同一目录存在重名条目时跳过歧义项，不按 provider 返回顺序猜测。
                        val key = "$stem.$extension"
                        lyrics[key] = if (key in lyrics) "" else id
                        continue
                    }
                    if (!mime.startsWith("audio") && extension !in AUDIO_EXTENSIONS) continue
                    names += name
                    val modifiedAt = it.getLong(4)
                    val sizeBytes = it.getLong(3)
                    val contentType = mime.ifBlank { "audio/${extension.ifBlank { "unknown" }}" }
                    val previous = previousByUri[address]
                    if (previous != null && modifiedAt > 0 && sizeBytes > 0 &&
                        previous.modifiedAt == modifiedAt && previous.sizeBytes == sizeBytes &&
                        previous.probedDocumentName == name && previous.folder == folderName
                    ) {
                        val type = measuredLocalMimeType(contentType, previous.mimeType)
                        result += if (previous.mimeType == type) previous else previous.copy(mimeType = type)
                        continue
                    }
                    val tag = LocalTagReader.read(context, address, contentType, name)
                    currentCoroutineContext().ensureActive()
                    val (title, artist) = restoreFromFileName(tag?.title?.ifBlank { null } ?: stem, tag?.artist.orEmpty(), stem)
                    result += LocalSong(
                        id = LocalMediaStore.idForUri(address, idsByUri[address]),
                        uri = address, title = title, artist = artist,
                        album = cleanFolderAlbum(tag?.album.orEmpty(), folderName),
                        durationMs = tag?.durationMs ?: 0L, sizeBytes = sizeBytes,
                        mimeType = measuredLocalMimeType(contentType, tag?.mimeType),
                        sampleRate = tag?.sampleRate ?: 0, bitrate = tag?.bitrate ?: 0,
                        bitDepth = tag?.bitDepth ?: -1,
                        channelCount = tag?.channelCount ?: -1,
                        modifiedAt = modifiedAt, addedAt = modifiedAt, year = tag?.year ?: 0,
                        folder = folderName,
                        // 只取得文件头规格时仍应重试标签；不能把 MMR 失败缓存成标签读取成功。
                        probedDocumentName = name.takeIf { tag?.retrieverSucceeded == true && it.isNotBlank() },
                    )
                }
            }
            // 文档 ID 可能完全不含路径。复用本轮目录枚举，音频标签命中缓存时也要刷新关联。
            names.forEachIndexed { index, name ->
                val song = result[firstSong + index]
                if (lyrics.isEmpty() && song.lyricDocumentIds.isEmpty()) return@forEachIndexed
                val stem = name.substringBeforeLast('.')
                val ids = LYRIC_EXTENSIONS.mapNotNull { lyrics["$stem.$it"]?.takeIf(String::isNotBlank) }
                if (ids != song.lyricDocumentIds) result[firstSong + index] = song.copy(lyricDocumentIds = ids)
            }
            if (cues.isNotEmpty() && names.isNotEmpty()) {
                val directory = result.subList(firstSong, result.size)
                val expanded = expandCueSheets(directory, names, cues) { id ->
                    context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(root.uri, id))
                }
                directory.clear()
                result.addAll(expanded)
            }
        }
        return SourceIndex(result, observed)
    }

    private fun cleanUnknown(value: String?): String {
        val text = value?.trim().orEmpty()
        return if (text.equals("<unknown>", true) || text == "null") "" else text
    }

    /**
     * 旧版下载器按「标题 - 歌手」命名、却未写入标签：媒体库会把整段文件名当标题、歌手为空。
     * 无歌手时从文件名还原，让列表展示与联网匹配（封面/歌词）都能用上真实歌手。
     */
    private fun restoreFromFileName(title: String, artist: String, fileNameStem: String): Pair<String, String> {
        if (artist.isNotBlank()) return title to artist
        val index = fileNameStem.lastIndexOf(" - ")
        if (index <= 0 || index + 3 >= fileNameStem.length) return title to artist
        val stemArtist = fileNameStem.substring(index + 3).trim()
        if (stemArtist.isEmpty()) return title to artist
        val stemTitle = fileNameStem.take(index).trim()
        return when {
            title.isBlank() || title == fileNameStem -> stemTitle to stemArtist
            else -> title to stemArtist
        }
    }

    /** 无专辑标签的文件，媒体库会拿所在文件夹名充当专辑（如「Melora」）：同名即清空，不显示假专辑。 */
    private fun cleanFolderAlbum(album: String, folderName: String): String =
        if (album.isNotBlank() && album == folderName) "" else album
}

/** 部分系统无法索引高采样率 FLAC，时长为零时读取原文件，已识别的同一版本继续复用。 */
internal suspend fun readIncompleteMediaStoreFlac(
    song: LocalSong,
    previous: LocalSong?,
    fileName: String,
    readTags: () -> LocalTagReader.Tag?,
): LocalSong {
    currentCoroutineContext().ensureActive()
    if (song.durationMs > 0L || song.cue != null || tagExtension(fileName, song.mimeType) != ".flac") return song
    if (previous != null && song.modifiedAt > 0L && song.sizeBytes > 0L &&
        song.sameFileVersion(previous) && previous.durationMs > 0L
    ) return previous.copy(addedAt = song.addedAt, folder = song.folder)

    val tags = readTags()
    currentCoroutineContext().ensureActive()
    if (tags == null) return song
    return song.copy(
        title = tags.title.ifBlank { song.title },
        artist = if (tags.retrieverSucceeded) tags.artist else song.artist,
        album = if (tags.retrieverSucceeded) tags.album else song.album,
        year = if (tags.retrieverSucceeded) tags.year else song.year,
        durationMs = tags.durationMs.takeIf { it > 0L } ?: song.durationMs,
        mimeType = measuredLocalMimeType(song.mimeType, tags.mimeType),
        sampleRate = tags.sampleRate.takeIf { it > 0 } ?: song.sampleRate,
        bitrate = tags.bitrate.takeIf { it > 0 } ?: song.bitrate,
        bitDepth = tags.bitDepth.takeIf { it > 0 } ?: song.bitDepth,
        channelCount = tags.channelCount.takeIf { it > 0 } ?: song.channelCount,
    )
}

/** 有徽标的既有曲目换了文件版本，先读新规格再发布，未变文件继续由扫描合并复用。 */
internal suspend fun readChangedLocalSpecifications(
    scanned: LocalSong,
    previous: LocalSong?,
    supportsSampleRate: Boolean,
    readSpec: (LocalSong) -> AudioSpecification?,
): LocalSong {
    currentCoroutineContext().ensureActive()
    if (scanned.sameFileVersion(previous)) {
        // 同一文件的播放/探测实测值优先于媒体库的文件级码率。
        val measuredBitrate = previous?.bitrate ?: 0
        return if (scanned.uri.startsWith("content://media/") && measuredBitrate > 0 && scanned.bitrate > 0 && scanned.bitrate != measuredBitrate) {
            scanned.copy(bitrate = measuredBitrate)
        } else scanned
    }
    if (previous?.qualityBadge == null) return scanned
    return readLocalSpecifications(scanned, supportsSampleRate, readSpec)
}

private suspend fun readLocalSpecifications(
    song: LocalSong,
    supportsSampleRate: Boolean,
    readSpec: (LocalSong) -> AudioSpecification?,
): LocalSong {
    if (!needsLocalAudioSpecification(song.audioSpecification, requireSampleRate = supportsSampleRate)) return song
    val spec = readSpec(song)
    currentCoroutineContext().ensureActive()
    if (spec == null) return song
    return song.copy(
        mimeType = measuredLocalMimeType(song.mimeType, spec.mimeType),
        sampleRate = spec.sampleRate.takeIf { it > 0 } ?: song.sampleRate,
        bitrate = spec.bitrate.takeIf { it > 0 } ?: song.bitrate,
        bitDepth = spec.bitDepth.takeIf { it > 0 } ?: song.bitDepth,
        channelCount = spec.channelCount.takeIf { it > 0 } ?: song.channelCount,
    )
}

/** 容器类型不冒充编码；提取器的 PCM 输出也不覆盖已知的无损源格式。 */
internal fun measuredLocalMimeType(declared: String, measured: String?): String {
    val codec = AudioSpecification.codecLabelForMime(measured) ?: return declared
    if (codec == "PCM" && AudioSpecification(declared, 0, 0).isLossless) return declared
    return measured!!.trim()
}

private const val SPECIFICATION_PUBLISH_INTERVAL_NANOS = 750_000_000L
private const val SPECIFICATION_MIN_BATCH_CHANGES = 16

internal suspend fun enrichLocalSpecifications(
    baseline: List<LocalSong>,
    supportsSampleRate: Boolean,
    readSpec: (LocalSong) -> AudioSpecification?,
    onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    nanoTime: () -> Long = System::nanoTime,
    publish: (List<LocalSong>) -> Unit,
) {
    val caller = currentCoroutineContext()
    var scanned: MutableList<LocalSong>? = null
    var pendingChanges = 0
    var publishedOnce = false
    var completed = 0
    var lastPublishedAt = nanoTime()
    fun publishCompleted() {
        if (pendingChanges == 0) return
        // 发布独立快照；后续探测不能修改已经交给 StateFlow 和索引层的列表。
        // 发布失败交给任务入口报告，不在 finally 中重复提交同一批。
        pendingChanges = 0
        publish(requireNotNull(scanned).toList())
        publishedOnce = true
    }
    onProgress(0, baseline.size)
    try {
        baseline.forEachIndexed { index, song ->
            caller.ensureActive()
            val updated = readLocalSpecifications(song, supportsSampleRate, readSpec)
            if (updated != song) {
                val rows = scanned ?: baseline.toMutableList().also { scanned = it }
                rows[index] = updated
                pendingChanges++
            }
            completed++
            if (nanoTime() - lastPublishedAt >= SPECIFICATION_PUBLISH_INTERVAL_NANOS) {
                // 首批尽快可见；之后至少积累一小批，减少列表更新和索引重建。
                if (!publishedOnce || pendingChanges >= SPECIFICATION_MIN_BATCH_CHANGES) publishCompleted()
                onProgress(completed, baseline.size)
                // 从发布结束计时，避免耗时的索引重建反过来增加发布频率。
                lastPublishedAt = nanoTime()
            }
        }
    } finally {
        // 发布取消前完成的规格。调用方负责最终落盘。
        publishCompleted()
        onProgress(completed, baseline.size)
    }
}

/** 仅在底层文件未变化时沿用联网补全和探测结果，避免替换文件后展示旧封面/旧标签。 */
internal fun preserveLocalEnrichment(scanned: LocalSong, previous: LocalSong?): LocalSong {
    if (previous == null || scanned === previous) return scanned
    if (previous.modifiedAt != scanned.modifiedAt || previous.sizeBytes != scanned.sizeBytes) return scanned
    val sameVersion = scanned.sameFileVersion(previous)
    val edited = previous.takeIf { sameVersion && it.tagEditId != null }
    val keepDetectedCodec = sameVersion && scanned.mimeType != previous.mimeType &&
        AudioSpecification.codecLabelForMime(scanned.mimeType) == null && AudioSpecification.codecLabelForMime(previous.mimeType) != null
    return scanned.copy(
        tagEditId = edited?.tagEditId,
        manualFields = if (sameVersion) previous.manualFields else 0,
        fillProfile = if (sameVersion) previous.fillProfile else 0,
        libraryLyrics = if (sameVersion) previous.libraryLyrics else null,
        title = edited?.title ?: scanned.title,
        artist = edited?.artist ?: scanned.artist.ifBlank { previous.artist },
        album = edited?.album ?: scanned.album.ifBlank { previous.album },
        mimeType = if (keepDetectedCodec) previous.mimeType else scanned.mimeType,
        sampleRate = if (scanned.sampleRate > 0) scanned.sampleRate else previous.sampleRate,
        bitrate = if (scanned.bitrate > 0) scanned.bitrate else previous.bitrate,
        bitDepth = if (scanned.bitDepth > 0) scanned.bitDepth else previous.bitDepth,
        channelCount = if (scanned.channelCount > 0 || !sameVersion) {
            scanned.channelCount
        } else previous.channelCount,
        year = edited?.year ?: if (scanned.year > 0) scanned.year else previous.year,
        coverUri = scanned.coverUri ?: previous.coverUri,
        infoFilled = previous.infoFilled,
    )
}

/** 新物理版本替换旧版本补全；同版本并发字段修改及已提交的新物理版本优先。 */
internal fun mergeScannedSong(
    scanned: LocalSong,
    baseline: LocalSong?,
    current: LocalSong?,
): LocalSong {
    if (current == null) return preserveLocalEnrichment(scanned, baseline)
    if (baseline == null) return current
    if (baseline.sameFileVersion(current) && !baseline.sameFileVersion(scanned)) return scanned
    if (current == baseline) return preserveLocalEnrichment(scanned, baseline)
    if (baseline.sameFileVersion(current) && baseline.lyricDocumentIds == current.lyricDocumentIds &&
        scanned.lyricDocumentIds != current.lyricDocumentIds
    ) return current.copy(lyricDocumentIds = scanned.lyricDocumentIds)
    // 当前条目已经被并发更新；即使 stamp 相同，也不能让扫描值复写 artist/cover 的删除。
    return current
}
