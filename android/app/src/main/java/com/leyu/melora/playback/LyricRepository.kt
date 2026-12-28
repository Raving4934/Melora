package com.leyu.melora.playback

import android.content.Context
import androidx.core.net.toUri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.libraryLyricText
import com.leyu.melora.playback.local.deferLocalLookup
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.readSidecarLyrics
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.FlightFencedException
import com.leyu.melora.playback.sdk.SingleFlight
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject

enum class LyricSourceMode(val storageValue: String) {
    Auto("auto"), Embedded("embedded"), Matched("matched");

    companion object {
        fun restore(value: String?): LyricSourceMode = entries.firstOrNull { it.storageValue == value } ?: Auto
    }
}

/** 唯一渐进加载链路：先显示已有歌词，匹配结果只更新缓存；物理标签写入由用户单独确认。 */
object LyricRepository {
    private val cache = LyricCacheStore(onDiskChanged = CacheBudget::changed)

    private fun cacheDirectory(context: Context) = File(context.cacheDir, "lyrics")

    private fun choices(context: Context) = LyricChoiceStore(File(context.filesDir, "lyric_choices"))

    internal fun sourceChoice(context: Context, uid: String) = choices(context).read(uid)

    internal suspend fun chooseSource(context: Context, uid: String, mode: LyricSourceMode, selected: PlayerLyric? = null) =
        withContext(Dispatchers.IO) { choices(context.applicationContext).write(uid, mode, selected) }

    internal fun observe(
        context: Context,
        track: UiTrack,
        local: LocalPlaybackFile?,
        background: Boolean = false,
        source: LyricChoice? = null,
    ): Flow<PlayerLyric?> = flow {
        val app = context.applicationContext
        val song = local?.song?.takeUnless { track.isBookChapter || it.cue != null }
        val preferWords = preferWordTimings(track, local)
        val choice = source ?: if (local == null) LyricChoice() else sourceChoice(app, track.audioUid)
        val localLyric = local?.let { file ->
            choice.selectLocal(preferWords, sidecar = {
                if (track.isBookChapter) null else readSidecarLyrics(app, file)
                    ?.let { file.cue?.relativeLyrics(it) ?: it }?.takeIf { it.isNotEmpty() }
                    ?.let { PlayerLyric(track.audioUid, track.title, track.artist, it, "外挂歌词") }
                    // SAF 音频流可能仍在等待读锁。先显示已经可用的外挂正文。
                    ?.also { if (it.needsLyrics(preferWords)) emit(it) }
            }, embedded = { readEmbedded(app, track, file) }, library = {
                song?.let { LocalMediaStore.find(it.id)?.takeIf(it::sameTagVersion) ?: it }
                    ?.libraryLyricText(app)?.let { LyricParser.parse(it) }?.takeIf { it.isNotEmpty() }
                    ?.let { PlayerLyric(track.audioUid, track.title, track.artist, it, "曲库补全") }
            })
        }
        if (choice.mode != LyricSourceMode.Auto || !localLyric.needsLyrics(preferWords)) {
            emit(localLyric)
            return@flow
        }
        val identity = matchedVersion(app, local)
        val baseVersion = identity.forWordPreference(preferWords)
        val localLines = localLyric?.lines.orEmpty()
        val version = baseVersion.forLyricAlignment(localLines)
        val directory = cacheDirectory(app)
        val snapshot = cache.peek(directory, track.audioUid, version)
        // 同一文件的旧缓存可先补齐能对齐的句子，只有当前正文的快照可以结束查询。
        val cached = snapshot?.lyric ?: when {
            version != baseVersion -> cache.peek(directory, track.audioUid, baseVersion)?.lyric
            local != null && localLyric == null -> cache.peek(directory, track.audioUid, identity.forWordPreference(!preferWords))?.lyric
            else -> null
        }
        val initial = localLyric.withTimingsFrom(cached)
        if (initial != null) emit(initial)
        if (song.deferLocalLookup(app, LocalFillFields.LYRICS, missing = localLyric == null)) {
            if (initial == null) emit(null)
            return@flow
        }
        if (snapshot?.fresh == true) return@flow
        val matched = loadCandidate(app, track, local, version, preferWords, force = false,
            background = background || localLyric != null, localLines = localLines)
        val resolved = localLyric.withTimingsFrom(matched ?: cached)
        if (resolved != null || initial == null) emit(resolved)
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    suspend fun embedded(context: Context, track: UiTrack, local: LocalPlaybackFile?): PlayerLyric? = withContext(Dispatchers.IO) {
        local?.let { readEmbedded(context.applicationContext, track, it) }
    }

    /** 手动重新查找也经过同一缓存/请求合并；失败保留旧候选，不清除音乐文件或其它曲目。 */
    suspend fun candidate(context: Context, track: UiTrack, local: LocalPlaybackFile?, force: Boolean = false): PlayerLyric? =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val preferWords = preferWordTimings(track, local)
            loadCandidate(app, track, local, matchedVersion(app, local).forWordPreference(preferWords), preferWords, force, background = false)
        }

    private fun preferWordTimings(track: UiTrack, local: LocalPlaybackFile?): Boolean =
        local != null && (track.isBookChapter || MeloraSettings.localFillWordLyrics.value)

    private suspend fun loadCandidate(
        app: Context, track: UiTrack, local: LocalPlaybackFile?, version: String,
        preferWords: Boolean, force: Boolean, background: Boolean, localLines: List<LyricLine> = emptyList(),
    ): PlayerLyric? {
        val directory = cacheDirectory(app)
        while (true) {
            val generation = cache.generation()
            try {
                return recoverableOrNull {
                    cache.load(directory, track.audioUid, version, generation, force) {
                        // 下载文件只提供内嵌歌词，听书章节仍按目录身份查询，不能转为本地歌曲匹配。
                        val song = local?.song?.takeUnless { track.isBookChapter }
                            ?.toOnlineSong() ?: OnlineSong.from(track.raw)
                        val remote = song?.let { SourceResolver.lyric(app, it, background, preferWords, force, localLines) }
                        val lines = remote?.let { LyricParser.parse(it.lyric, it.tlyric, it.rlyric, wordByWord = it.lxlyric) }.orEmpty()
                        if (lines.isEmpty()) null else PlayerLyric(track.audioUid,
                            remote?.song?.name ?: track.title, remote?.song?.singer ?: track.artist, lines, remote!!.source)
                    }
                }
            } catch (_: FlightFencedException) {
                currentCoroutineContext().ensureActive()
                if (background || generation == cache.generation()) return null
            }
        }
    }

    suspend fun prefetch(context: Context, track: UiTrack) {
        val local = if (track.source == LocalSong.SOURCE) LocalMediaStore.matchTrack(track) else null
        recoverableOrNull { observe(context, track, local?.let { LocalPlaybackFile(it.uri, it) }, background = true).collect {} }
    }

    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        com.leyu.melora.playback.sdk.OnlineCache.clear(SourceResolver.LYRIC_LOOKUP_PREFIX)
        cache.clear(cacheDirectory(context))
    }

    internal fun trimDisk(context: Context, maxBytes: Long): Long =
        cache.trimDisk(cacheDirectory(context), maxBytes)

    private fun readEmbedded(context: Context, track: UiTrack, local: LocalPlaybackFile): PlayerLyric? {
        val source = LocalTagReader.embeddedLyrics(context, local.uri)?.parse().orEmpty()
        val lines = local.cue?.relativeLyrics(source) ?: source
        return lines.takeIf { it.isNotEmpty() }?.let { PlayerLyric(track.audioUid, track.title, track.artist, it, "本地文件") }
    }

    // 旧版本地歌词缓存均按逐字优先获取，保留其身份。纯在线曲目沿用空版本。
    private fun String.forWordPreference(preferWords: Boolean): String =
        if (isEmpty() || preferWords) this else this + "\u0000first"

    private fun matchedVersion(context: Context, local: LocalPlaybackFile?): String {
        if (local == null) return ""
        val uri = local.uri.toUri()
        val song = local.song
        var modified = song?.modifiedAt ?: 0L
        var size = song?.sizeBytes ?: 0L
        if (uri.scheme == "file") {
            runCatching { File(java.net.URI(local.uri)) }.getOrNull()?.let { modified = it.lastModified(); size = it.length() }
        } else if (uri.scheme == "content") {
            val columns = if (uri.authority == MediaStore.AUTHORITY)
                arrayOf(MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE)
            else arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE)
            val _ = runCatching {
                context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) modified = cursor.getLong(0)
                        if (!cursor.isNull(1)) size = cursor.getLong(1)
                    }
                }
            }
        }
        return "${local.uri}:${song?.modifiedAt}:${song?.sizeBytes}:$modified:$size:matched\u0000${song?.title}\u0000${song?.artist}\u0000${song?.album}\u0000${song?.durationMs}"
    }
}

/** 延迟读取下一来源，选中的本地正文始终不变。 */
internal inline fun LyricChoice.selectLocal(
    preferWords: Boolean, sidecar: () -> PlayerLyric?, embedded: () -> PlayerLyric?, library: () -> PlayerLyric?,
): PlayerLyric? {
    if (mode != LyricSourceMode.Auto) return lyric ?: embedded()
    var current = sidecar()
    if (current.needsLyrics(preferWords)) current = current.withTimingsFrom(embedded())
    if (current.needsLyrics(preferWords)) current = current.withTimingsFrom(library())
    return current
}

/** 有缺行的本地正文决定自动候选的选择；手选和旧缓存继续使用原始文件版本。 */
internal fun String.forLyricAlignment(lines: List<LyricLine>): String {
    if (lines.isEmpty()) return this
    val alignmentKey = buildString {
        for (line in lines) {
            append(line.startMs).append(':').append(line.endMs).append(':')
            append(line.isBackground).append(':').append(line.words.isNotEmpty()).append(':')
            append(line.text.length).append(':').append(line.text)
        }
    }.sha256Hex()
    return "$this\u0000aligned:$alignmentKey"
}

internal fun PlayerLyric?.needsLyrics(preferWords: Boolean) = this == null ||
    (preferWords && lines.indices.any { lines[it].words.isEmpty() && isTimedText(it) })

internal fun PlayerLyric?.withTimingsFrom(candidate: PlayerLyric?): PlayerLyric? {
    if (this == null) return candidate
    if (candidate == null) return this
    val enriched = LyricParser.enrich(lines, candidate.lines)
    if (enriched == lines) return this
    return copy(lines = enriched, source = "本地歌词 · ${candidate.source}逐字")
}

/** 同一把锁只在IO线程保护缓存提交/删除；网络请求在锁外，清理代次阻断旧结果回填。 */
internal class LyricCacheStore(
    private val maxEntries: Int = 64,
    private val maxMemoryBytes: Long = 4L * 1024 * 1024,
    private val maxDiskFiles: Int = 3000,
    private val diskByteLimit: () -> Long = { CacheBudget.limits.lyricBytes },
    private val ttlMs: Long = 7L * 24 * 60 * 60 * 1000,
    private val now: () -> Long = System::currentTimeMillis,
    private val onDiskChanged: () -> Unit = {},
) {
    private data class Entry(val lyric: PlayerLyric, val savedAt: Long, val bytes: Long, val cacheVersion: Int)
    private data class Result(val lyric: PlayerLyric?)
    private data class DiskEntry(val file: File, val bytes: Long, val modified: Long, val obsolete: Boolean)
    private data class DiskUsage(val directory: File, var count: Int, var bytes: Long, var modified: Long)
    private fun currentUsage(directory: File) =
        diskUsage?.takeIf { it.directory == directory && it.modified == directory.lastModified() }
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(16, .75f, true)
    private var memoryBytes = 0L
    private var diskUsage: DiskUsage? = null
    @Volatile private var epoch = 0L
    private val flights = SingleFlight<String, Result>(CoroutineScope(SupervisorJob() + Dispatchers.IO), lock)

    // 调用方可在切换IO线程前取代次，不争用磁盘提交锁。
    fun generation(): Long = epoch

    data class Snapshot(val lyric: PlayerLyric, val fresh: Boolean)

    suspend fun peek(directory: File, uid: String, version: String = ""): Snapshot? = withContext(Dispatchers.IO) {
        synchronized(lock) { cached(directory, lyricCacheKey(uid, version), uid, version)?.let {
            Snapshot(it.lyric, it.cacheVersion == CACHE_VERSION && fresh(it.savedAt))
        } }
    }

    suspend fun load(directory: File, uid: String, version: String = "", generation: Long = generation(),
                     force: Boolean = false, fetch: suspend () -> PlayerLyric?): PlayerLyric? {
        val key = lyricCacheKey(uid, version)
        val requestGeneration = generation
        return flights.run(key, requestGeneration, restart = force) {
            withContext(Dispatchers.IO) {
                val producer = currentCoroutineContext()
                val cached = synchronized(lock) {
                    checkGeneration(requestGeneration)
                    cached(directory, key, uid, version)
                }
                if (!force && cached != null && cached.cacheVersion == CACHE_VERSION && fresh(cached.savedAt)) {
                    return@withContext Result(cached.lyric)
                }
                val lyric = try { fetch() } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { if (cached == null) throw error else null }
                // 到期刷新失败保留同一文件版本的旧歌词，不把断网变成歌词突然消失。
                if (lyric == null) return@withContext Result(cached?.lyric)
                require(lyric.uid == uid) { "歌词身份与请求不一致" }
                val savedAt = now()
                val text = encodePlayerLyric(lyric).put("cacheVersion", CACHE_VERSION).put("fileVersion", version)
                    .put("savedAt", savedAt).toString()
                synchronized(lock) {
                    producer.ensureActive()
                    checkGeneration(requestGeneration)
                    // 超大歌词仍可显示，但不占满缓存或挤掉所有常用歌词。
                    val bytes = text.toByteArray()
                    if (bytes.size <= MAX_FILE_BYTES) {
                        put(key, Entry(lyric, savedAt, text.length * 2L, CACHE_VERSION))
                        try { write(directory, key, bytes) } catch (_: IOException) { /* 磁盘不可用不影响歌词显示 */ }
                    }
                }
                Result(lyric)
            }
        }.lyric
    }

    fun clear(directory: File) = synchronized(lock) {
        epoch = flights.fence()
        entries.clear()
        memoryBytes = 0
        diskUsage = null
        if (directory.exists()) {
            try {
                if (!directory.deleteRecursively()) throw IOException("部分歌词缓存无法删除，请重试")
            } finally {
                onDiskChanged()
            }
        }
    }

    fun trimDisk(directory: File, maxBytes: Long): Long = synchronized(lock) {
        val limit = maxBytes.coerceAtLeast(0L)
        val usage = currentUsage(directory)
        if (usage != null && usage.bytes <= limit && usage.count <= fileLimit(limit)) usage.bytes
        else scanAndTrim(directory, limit)
    }

    /** 调用方持有lock；peek和load共用同一磁盘/内存读取与LRU路径。 */
    private fun cached(directory: File, key: String, uid: String, version: String): Entry? =
        (entries[key] ?: read(directory, key, uid, version)?.also { put(key, it) })
            ?.also { File(directory, "$key.json").setLastModified(now()) }

    private fun checkGeneration(expected: Long) {
        if (expected != generation()) throw FlightFencedException()
    }

    private fun fresh(savedAt: Long): Boolean = now() - savedAt in 0..ttlMs

    private fun put(key: String, entry: Entry) {
        entries.remove(key)?.let { memoryBytes -= it.bytes }
        if (entry.bytes > maxMemoryBytes) return
        entries[key] = entry
        memoryBytes += entry.bytes
        while (entries.size > maxEntries || memoryBytes > maxMemoryBytes) {
            val eldest = entries.entries.iterator()
            memoryBytes -= eldest.next().value.bytes
            eldest.remove()
        }
    }

    private fun read(directory: File, key: String, uid: String, version: String): Entry? {
        val file = File(directory, "$key.json")
        if (!file.isFile) return null
        val size = file.length()
        val entry = try {
            if (size > MAX_FILE_BYTES) null else {
                val text = file.readText()
                val obj = JSONObject(text)
                val savedAt = obj.optLong("savedAt", -1)
                val cacheVersion = obj.optInt("cacheVersion", -1)
                if ((cacheVersion != 2 && cacheVersion != CACHE_VERSION) || obj.optString("uid") != uid ||
                    obj.optString("fileVersion") != version || savedAt < 0) null
                else decodePlayerLyric(obj)?.let { Entry(it, savedAt, text.length * 2L, cacheVersion) }
            }
        } catch (_: Exception) { null }
        if (entry == null && file.delete()) {
            diskUsage = null
            onDiskChanged()
        }
        return entry
    }

    private fun write(directory: File, key: String, bytes: ByteArray) {
        val limit = diskByteLimit().coerceAtLeast(0L)
        if (fileLimit(limit) == 0 || bytes.size > limit) return
        val file = File(directory, "$key.json")
        val usage = currentUsage(directory)
        val previousBytes = if (usage == null) 0L else file.length()
        val newFile = usage != null && previousBytes == 0L && !file.exists()
        writeLyricFile(directory, key, bytes).setLastModified(now())
        if (usage != null) {
            if (newFile) usage.count++
            usage.bytes = (usage.bytes + bytes.size - previousBytes).coerceAtLeast(0L)
            usage.modified = directory.lastModified()
        }
        if (usage == null || usage.count > maxDiskFiles || usage.bytes > limit) {
            scanAndTrim(directory, limit, file, bytes.size.toLong())
        }
        onDiskChanged()
    }

    private fun fileLimit(maxBytes: Long): Int = if (maxBytes == 0L) 0 else maxDiskFiles

    /** 首次访问与超限时盘点；每次容量淘汰留出少量余量，用于后续写入。 */
    private fun scanAndTrim(directory: File, maxBytes: Long, keep: File? = null, keepBytes: Long = 0L): Long {
        val files = directory.listFiles()?.mapNotNull { file ->
            try {
                val stat = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                if (stat.isRegularFile) {
                    val size = stat.size()
                    DiskEntry(file, size, stat.lastModifiedTime().toMillis(), !CACHE_FILE.matches(file.name) || size > MAX_FILE_BYTES)
                } else null
            } catch (_: IOException) { null }
        }.orEmpty()
        val usage = DiskUsage(directory, files.size, files.sumOf { it.bytes }, 0L)
        val fileCap = fileLimit(maxBytes)
        val targetCount = if (usage.count > fileCap) fileCap - fileCap / 10 else fileCap
        val targetBytes = if (usage.bytes > maxBytes && maxBytes >= MIN_BATCH_BYTES) {
            maxOf(maxBytes - maxBytes / 10, keepBytes)
        } else maxBytes
        if (usage.count > fileCap || usage.bytes > maxBytes || files.any { it.obsolete }) {
            val oldestFirst = compareBy<DiskEntry>({ !it.obsolete }, { it.file == keep }, { it.modified })
            for (entry in files.sortedWith(oldestFirst)) {
                if (!entry.obsolete && usage.count <= targetCount && usage.bytes <= targetBytes) break
                if (entry.file.delete()) {
                    usage.count--
                    usage.bytes -= entry.bytes
                }
            }
        }
        usage.modified = directory.lastModified()
        diskUsage = usage
        if (keep == null && usage.count != files.size) onDiskChanged()
        return usage.bytes
    }

    private companion object {
        const val CACHE_VERSION = 3
        const val MAX_FILE_BYTES = 2L * 1024 * 1024
        const val MIN_BATCH_BYTES = 1024L * 1024
        val CACHE_FILE = Regex("[a-f0-9]{64}\\.json")
    }
}

/** 一次生效的歌词快照。确认写入时按对象身份核对，避免同词换源复用旧授权。 */
internal class LyricPublication(
    val uid: String,
    val localFile: LocalPlaybackFile?,
    val choice: LyricChoice,
    val lyric: PlayerLyric?,
)

/** 用户确认的歌词是持久化选择，不随自动缓存过期、重查或清理而被替换。 */
internal data class LyricChoice(val mode: LyricSourceMode = LyricSourceMode.Auto, val lyric: PlayerLyric? = null) {
    // 候选与已保存原词比较，播放时生成的模拟时间不参与选中判断。
    fun selectedMode(candidate: PlayerLyric?): LyricSourceMode? =
        mode.takeIf { lyric == null || (candidate != null && lyric.source == candidate.source && lyric.lines == candidate.lines) }
}

internal class LyricChoiceStore(private val directory: File) {
    fun read(uid: String): LyricChoice = try {
        val file = File(directory, "${lyricCacheKey(uid, "")}.json")
        if (!file.isFile) LyricChoice() else {
            val value = JSONObject(file.readText())
            val mode = LyricSourceMode.restore(value.optString("mode"))
            val lyric = value.optJSONObject("lyric")?.let { decodePlayerLyric(it) }
                ?.takeIf { it.uid == uid && it.lines.any { line -> line.words.isNotEmpty() } }
            if (mode == LyricSourceMode.Matched && lyric == null) LyricChoice()
            else LyricChoice(mode, if (mode == LyricSourceMode.Matched) lyric else null)
        }
    } catch (_: Exception) { LyricChoice() }

    fun write(uid: String, mode: LyricSourceMode, selected: PlayerLyric? = null): LyricChoice {
        val key = lyricCacheKey(uid, "")
        if (mode == LyricSourceMode.Auto) {
            val file = File(directory, "$key.json")
            if (file.exists() && !file.delete()) throw IOException("无法清除歌词选择")
            return LyricChoice()
        }
        val value = JSONObject().put("mode", mode.storageValue)
        if (mode == LyricSourceMode.Matched) {
            require(selected?.uid == uid && selected.lines.any { it.words.isNotEmpty() }) { "请选择当前曲目的有效逐字歌词" }
            value.put("lyric", encodePlayerLyric(selected))
        }
        writeLyricFile(directory, key, value.toString().toByteArray())
        return LyricChoice(mode, selected.takeIf { mode == LyricSourceMode.Matched })
    }
}

private fun writeLyricFile(directory: File, key: String, bytes: ByteArray): File {
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建歌词目录")
    return writeCacheFile(File(directory, "$key.json"), bytes)
}

internal fun lyricCacheKey(uid: String, version: String): String = "$uid\u0000$version".sha256Hex()

/** 磁盘缓存编码集中在边界，避免业务模型携带旧字段兼容逻辑。 */
internal fun encodePlayerLyric(lyric: PlayerLyric): JSONObject {
    val lines = JSONArray()
    lyric.lines.forEach { line ->
        val words = JSONArray()
        line.words.forEach { word ->
            words.put(
                JSONObject()
                    .put("text", word.text)
                    .put("startMs", word.startMs)
                    .put("endMs", word.endMs),
            )
        }
        lines.put(
            JSONObject()
                .put("startMs", line.startMs)
                .put("text", line.text)
                .put("translation", line.translation ?: JSONObject.NULL)
                .put("endMs", line.endMs ?: JSONObject.NULL)
                .put("words", words)
                .put("romanization", line.romanization ?: JSONObject.NULL)
                .put("alignment", line.alignment.name)
                .put("isBackground", line.isBackground),
        )
    }
    return JSONObject()
        .put("uid", lyric.uid)
        .put("title", lyric.title)
        .put("artist", lyric.artist)
        .put("source", lyric.source)
        .put("lines", lines)
}

/**
 * 读取缓存边界：新字段优先，旧 `timeMs` 仅在这里回退；翻译-only 行必须保留。
 */
internal fun decodePlayerLyric(obj: JSONObject, fallbackUid: String = ""): PlayerLyric? {
    val array = obj.optJSONArray("lines") ?: return null
    val lines = buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val startMs = optionalLong(item, "startMs")
                ?: optionalLong(item, "timeMs")
                ?: continue
            val text = item.optString("text", "")
            val translation = optionalText(item, "translation")
            val endMs = optionalLong(item, "endMs")
            val words = decodeWords(item.optJSONArray("words")).takeIf { words ->
                words.all { it.endMs >= it.startMs } && words.joinToString("") { it.text } == text
            }.orEmpty()
            val romanization = optionalText(item, "romanization")
            val alignment = when (item.optString("alignment").trim().lowercase()) {
                "end" -> LyricAlignment.End
                else -> LyricAlignment.Start
            }
            val isBackground = item.optBoolean("isBackground", false)
            if (text.isBlank() && translation.isNullOrBlank() && romanization.isNullOrBlank() && words.isEmpty()) {
                continue
            }
            add(
                LyricLine(
                    startMs = startMs,
                    text = text,
                    translation = translation,
                    endMs = endMs,
                    words = words,
                    romanization = romanization,
                    alignment = alignment,
                    isBackground = isBackground,
                ),
            )
        }
    }
    if (lines.isEmpty()) return null
    return PlayerLyric(
        uid = obj.optString("uid", fallbackUid).ifBlank { fallbackUid },
        title = obj.optString("title", ""),
        artist = obj.optString("artist", ""),
        lines = lines.sortedBy { it.startMs },
        source = obj.optString("source", ""),
    )
}

private fun decodeWords(array: JSONArray?): List<LyricWord> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val startMs = optionalLong(item, "startMs") ?: continue
            val endMs = optionalLong(item, "endMs") ?: continue
            add(LyricWord(item.optString("text", ""), startMs, endMs))
        }
    }
}

private fun optionalLong(obj: JSONObject, key: String): Long? {
    if (!obj.has(key) || obj.isNull(key)) return null
    val value = obj.opt(key)
    return (value as? Number)?.toLong() ?: (value as? String)?.trim()?.toLongOrNull()
}

private fun optionalText(obj: JSONObject, key: String): String? =
    if (!obj.has(key) || obj.isNull(key)) null else obj.optString(key, "").takeIf { it.isNotBlank() }

internal suspend fun <T> recoverableOrNull(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Throwable) {
    null
}
