package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.local.LocalSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 下载中心：任务状态与已保存资源生命周期分离，供「我的 → 下载」页展示与操作。 */
object DownloadCenter {
    enum class Status {
        Downloading, Paused, Done, Failed;

        internal val isTerminal: Boolean get() = this == Done || this == Failed
    }

    data class Record(
        val id: String,
        val name: String,
        val song: OnlineSong?,
        val status: Status,
        val percent: Int,
        val detail: String,
        val fileName: String?,
        val updatedAt: Long,
        val savedUri: String? = null,
        /** 与任务状态独立：失败/中断时仍可保留并读取旧资源。 */
        val hasSavedResource: Boolean = !fileName.isNullOrBlank() || !savedUri.isNullOrBlank(),
        /** 已保存文件被实际探测到的音质规格；未知时为 null。 */
        val audioSpec: AudioSpecification? = null,
        /** 升级任务重试仍以原本地文件为下限，不能悄悄退化为普通下载。 */
        val upgradeFrom: LocalSong? = null,
        /** 音源实际提供的母带档位，和已保存文件的实测规格分别记录。 */
        val sourceQuality: String? = null,
    ) {
        /** 封面只以歌曲快照为唯一数据源，避免记录字段与 song.img 长期不一致。 */
        val img: String? get() = song?.img
        internal val hasSavedAddress: Boolean get() = hasSavedResource && hasResourceAddress(fileName, savedUri)

        /** 异步补图不会改变正在读的下载文件和对应任务。 */
        internal fun sameDownloadStateAs(other: Record): Boolean =
            this == other || (song?.audioUid == other.song?.audioUid && copy(song = other.song) == other)
    }

    private const val MAX_FINISHED_RECORDS = 200
    private lateinit var file: File
    private var hasReadablePrimary = false
    private val lock = Any()
    private val _records = MutableStateFlow<List<Record>>(emptyList())
    val records: StateFlow<List<Record>> = _records
    private val artworkWriter = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val artworkLock = Any()
    private data class ArtworkTarget(val recordId: String, val audioUid: String)
    private var pendingArtwork = mutableMapOf<ArtworkTarget, String>()

    internal fun init(directory: File) = synchronized(lock) {
        if (::file.isInitialized) return@synchronized
        file = directory.resolve("downloads.json")
        val primary = read(file)
        hasReadablePrimary = primary != null
        val loaded = primary ?: read(file.resolveSibling("${file.name}.bak")).orEmpty()
        // 上次中断的下载恢复成暂停，下次正常状态提交时落盘。
        _records.value = retainActiveAndRecentFinished(loaded.map(::restoreInterrupted))
    }

    /** 任务 ID 与解析后的歌曲快照分离；本地歌曲匹配在线资源后仍保持同一条下载记录。 */
    fun start(song: OnlineSong, detail: String, id: String = song.audioUid, upgradeFrom: LocalSong? = null) = update(persist = true) { list ->
        val previous = list.firstOrNull { it.id == id }
        val saved = previous?.takeIf { it.hasSavedResource && hasResourceAddress(it.fileName, it.savedUri) }
        val record = Record(
            id = id,
            name = song.name,
            song = song,
            status = Status.Downloading,
            percent = 0,
            detail = detail,
            fileName = saved?.fileName,
            updatedAt = previous?.updatedAt ?: 0L,
            savedUri = saved?.savedUri,
            hasSavedResource = saved != null,
            audioSpec = saved?.audioSpec,
            upgradeFrom = upgradeFrom,
            sourceQuality = saved?.sourceQuality,
        )
        // 已在准备阶段且歌曲未变，避免仅因时钟推进而改写整个记录文件。
        if (record == previous) list
        else listOf(record.copy(updatedAt = System.currentTimeMillis())) + list.filterNot { it.id == id }
    }

    /** 返回仍有已保存资源地址的记录；任务失败/中断不影响本地资源可读性。 */
    fun saved(id: String): Record? = _records.value.firstOrNull {
        it.id == id && it.hasSavedAddress
    }

    internal fun savedFile(songUid: String, uri: String): Record? = _records.value.firstOrNull {
        it.hasSavedResource && it.savedUri == uri && (it.song?.audioUid == songUid || it.id == songUid)
    }

    /** 地址恢复与实测规格共用条件提交；同一资源的任务进度变化不影响回填。 */
    fun rememberSavedResource(expected: Record, uri: String, spec: AudioSpecification? = null) = update(persist = true) { list ->
        list.map { current ->
            if (current.id == expected.id && current.hasSavedResource &&
                sameResourceAddress(current.fileName, current.savedUri, expected.fileName, expected.savedUri) &&
                current.audioSpec == expected.audioSpec && current.sourceQuality == expected.sourceQuality
            ) {
                val sameFile = current.savedUri == uri
                val previousSpec = current.audioSpec.takeIf { sameFile }
                val measured = spec?.withKnownFileFields(previousSpec) ?: previousSpec
                val origin = current.sourceQuality.takeIf {
                    measured != null && previousSpec?.copy(bitrate = measured.bitrate) == measured
                }
                current.copy(
                    savedUri = uri,
                    audioSpec = measured,
                    sourceQuality = measured?.verifiedQuality?.let {
                        SourceResolver.verifiedSourceQuality(it, origin)
                    },
                )
            } else current
        }
    }

    fun progress(id: String, percent: Int, detail: String) = update(persist = false) { list ->
        list.map {
            if (it.id == id && it.status == Status.Downloading) {
                it.copy(percent = percent.coerceIn(0, 99), detail = detail, updatedAt = System.currentTimeMillis())
            } else it
        }
    }

    fun done(
        id: String,
        detail: String,
        fileName: String? = null,
        savedUri: String? = null,
        audioSpec: AudioSpecification? = null,
        sourceQuality: String? = null,
    ) = update(persist = true, requireSaved = true) { list ->
        list.recordTerminalChanges { record ->
            if (record.id != id) return@recordTerminalChanges record
            val nextFileName = fileName ?: record.fileName
            val nextSavedUri = savedUri ?: record.savedUri
            val sameSavedResource = record.hasSavedResource && sameResourceAddress(
                record.fileName, record.savedUri, nextFileName, nextSavedUri,
            )
            val measured = audioSpec ?: record.audioSpec.takeIf { sameSavedResource }
            record.copy(
                status = Status.Done,
                percent = 100,
                detail = detail,
                fileName = nextFileName,
                savedUri = nextSavedUri,
                hasSavedResource = hasResourceAddress(nextFileName, nextSavedUri),
                audioSpec = measured,
                sourceQuality = measured?.verifiedQuality?.let { quality ->
                    SourceResolver.verifiedSourceQuality(
                        quality,
                        sourceQuality ?: record.sourceQuality.takeIf { sameSavedResource && audioSpec == null },
                    )
                },
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    /** 下载任务可以标记自身失败；播放只可标记仍指向原资源的已完成记录。 */
    fun failed(id: String, message: String, expectedSaved: Record? = null) = update(persist = true) { list ->
        list.recordTerminalChanges { record ->
            if (record.id != id || expectedSaved != null && (record.status != Status.Done || !record.sameDownloadStateAs(expectedSaved))) {
                return@recordTerminalChanges record
            }
            record.copy(status = Status.Failed, percent = 0, detail = message, updatedAt = System.currentTimeMillis())
        }
    }

    /** 任务暂停：保留当前记录，更新状态为 Paused。 */
    fun paused(id: String, detail: String = "已暂停") = update(persist = true) { list ->
        list.map {
            if (it.id == id && (it.status == Status.Downloading || it.status == Status.Paused)) {
                it.copy(status = Status.Paused, detail = detail, updatedAt = System.currentTimeMillis())
            } else it
        }
    }

    /** 删除物理文件后同步清理引用同一URI的记录；不触碰已升级到另一URI的记录。 */
    fun clearSaved(id: String, message: String = "本地文件不存在或目录权限已失效", expectedUri: String? = null) = update(persist = true) { list ->
        list.recordTerminalChanges {
            if (if (expectedUri == null) it.id == id else it.savedUri == expectedUri) {
                it.copy(
                    status = if (it.status == Status.Downloading) it.status else Status.Failed,
                    percent = if (it.status == Status.Downloading) it.percent else 0,
                    detail = if (it.status == Status.Downloading) it.detail else message,
                    fileName = null,
                    savedUri = null,
                    hasSavedResource = false,
                    audioSpec = null,
                    sourceQuality = null,
                    updatedAt = System.currentTimeMillis(),
                )
            } else {
                it
            }
        }
    }

    /** 合并可见行和下载器补回的封面，提交时只修改仍是同一首歌且缺图的记录。 */
    internal fun updateArtwork(id: String, song: OnlineSong, url: String) {
        val artwork = validArtworkUrl(url) ?: return
        val target = ArtworkTarget(id, song.audioUid)
        val schedule = synchronized(artworkLock) {
            if (_records.value.none { it.id == id && it.song?.audioUid == target.audioUid && it.img == null }) return
            val first = pendingArtwork.isEmpty()
            pendingArtwork.putIfAbsent(target, artwork)
            first
        }
        if (schedule) artworkWriter.launch {
            delay(80)
            val batch = synchronized(artworkLock) {
                pendingArtwork.also {
                    pendingArtwork = mutableMapOf()
                }
            }
            // 与完成、暂停和删除持有同一把锁，按当前记录提交，避免旧列表覆盖新状态。
            update(persist = true) { list ->
                list.map { record ->
                    val artworkUrl = record.song?.let { batch[ArtworkTarget(record.id, it.audioUid)] }
                    if (artworkUrl == null) record else withArtwork(record, artworkUrl)
                }
            }
        }
    }

    /** 预检与完整文件规格不一致时撤销本次任务，保留此前仍有效的历史资源。 */
    internal fun restoreRecord(id: String, previous: Record?) = update(persist = true) { list ->
        val current = list.firstOrNull { it.id == id && !it.status.isTerminal } ?: return@update list
        // 升级期间用户可能已删除旧成品，不能再把失效的地址写回。
        if (!current.hasSavedResource && (previous == null || previous.hasSavedResource)) {
            return@update list.filterNot { it.id == id }
        }
        list.map { if (it.id == id) current.restoreTaskState(previous) else it }
    }

    /** 停止新任务，沿用仍登记的成品。应用重启后也能从暂停记录恢复这份成品。 */
    internal fun cancelTask(id: String, previous: Record?) = update(persist = true, requireSaved = true) { list ->
        val current = list.firstOrNull { it.id == id && !it.status.isTerminal } ?: return@update list
        if (!current.hasSavedResource) return@update list.filterNot { it.id == id }
        list.recordTerminalChanges { record ->
            if (record != current) return@recordTerminalChanges record
            record.restoreTaskState(previous?.takeIf { it.status == Status.Done && it.hasSavedResource })
        }
    }

    // 任务期间扫描可能修复旧文件地址或补齐实测规格。只回退任务状态，不回退资源。
    private fun Record.restoreTaskState(previous: Record?): Record = previous?.copy(
        fileName = fileName,
        savedUri = savedUri,
        hasSavedResource = hasSavedResource,
        audioSpec = audioSpec,
        sourceQuality = sourceQuality,
    )?.carryArtworkFrom(this) ?: copy(
        status = Status.Done,
        percent = 100,
        detail = "已保留下载文件：${fileName ?: name}",
        updatedAt = System.currentTimeMillis(),
    )

    fun remove(id: String) = update(persist = true, requireSaved = true) { list ->
        list.filterNot { it.id == id }
    }

    /** 文件已删除后，仅移除仍对应被删资源的记录；已切换到新 URI 的同 ID 记录必须保留。 */
    internal fun removeDeletedResource(expected: Record) = update(persist = true, requireSaved = true) { list ->
        list.filterNot { current ->
            current.status.isTerminal && current.id == expected.id &&
                (!current.hasSavedResource || expected.hasSavedResource && sameResourceAddress(
                    current.fileName,
                    current.savedUri,
                    expected.fileName,
                    expected.savedUri,
                ))
        }
    }

    /** 清空已结束记录，保留进行中与已暂停的任务。 */
    fun clearFinished() = update(persist = true, requireSaved = true) { list ->
        list.filterNot { it.status.isTerminal }
    }

    internal fun restoreInterrupted(record: Record): Record =
        if (record.status == Status.Downloading) {
            record.copy(status = Status.Paused, percent = 0, detail = "下载被中断")
        } else {
            record
        }

    private fun update(
        persist: Boolean,
        requireSaved: Boolean = false,
        change: (List<Record>) -> List<Record>,
    ): Boolean = synchronized(lock) {
        val current = _records.value
        val next = retainActiveAndRecentFinished(change(current))
        if (next == current) return@synchronized true
        val saved = !persist || !::file.isInitialized || runCatching {
            val payload = JSONArray().apply { next.forEach { put(recordToJson(it)) } }.toString()
            // 主文件损坏时保留上次可读的备份，直到新的主文件写入成功。
            writeTextAtomically(file, payload, keepBackup = hasReadablePrimary)
            hasReadablePrimary = true
        }.isSuccess
        // 完成态必须先落盘；失败/暂停等瞬时状态仍要反馈，不能因磁盘满永远显示下载中。
        if (saved || !requireSaved) _records.value = next
        saved
    }

    private fun read(source: File): List<Record>? {
        if (!source.isFile) return null
        return runCatching {
            val array = JSONArray(source.readText())
            val seen = hashSetOf<String>()
            val reserved = (0 until array.length()).mapNotNullTo(hashSetOf()) { array.optJSONObject(it)?.optString("id") }
            (0 until array.length()).mapNotNull { index ->
                val node = array.optJSONObject(index) ?: return@mapNotNull null
                val record = recordFromJson(node) ?: return@mapNotNull null
                // 同章的两份旧成品可能使用了两个平台别名。保留各自文件与独立任务。
                if (seen.add(record.id)) return@mapNotNull record
                var suffix = index + 1
                var id: String
                do {
                    id = "${record.id}#${suffix++}"
                } while (id in reserved || !seen.add(id))
                record.copy(id = id)
            }
        }.getOrNull()
    }

    /** 在同一锁内按终态提交顺序置顶；进度变化和相同终态的更新不影响顺序。 */
    private inline fun List<Record>.recordTerminalChanges(change: (Record) -> Record): List<Record> {
        val newest = mutableListOf<Record>()
        val remaining = mapNotNull { previous ->
            val next = change(previous)
            if (next.status != previous.status && next.status.isTerminal) {
                newest += next
                null
            } else next
        }
        return if (newest.isEmpty()) remaining else newest + remaining
    }

    private fun retainActiveAndRecentFinished(records: List<Record>): List<Record> {
        var finished = 0
        return records.filter { !it.status.isTerminal || finished++ < MAX_FINISHED_RECORDS }
    }

    /** 读取旧记录时把顶层 img 一次性迁入 song.img；新格式不再保存重复字段。 */
    internal fun recordFromJson(node: JSONObject): Record? {
        val id = node.optString("id")
        if (id.isBlank()) return null
        val legacyArtwork = validArtworkUrl(node.optString("img"))
        val songRaw = node.optJSONObject("song")?.let { JSONObject(it.toString()) }
        if (songRaw != null && validArtworkUrl(songRaw.optString("img")) == null && legacyArtwork != null) {
            songRaw.put("img", legacyArtwork)
        }
        val status = runCatching { Status.valueOf(node.optString("status")) }.getOrDefault(Status.Failed)
        val rawFileName = node.optString("fileName").takeIf { it.isNotBlank() }
        val rawSavedUri = node.optString("savedUri").takeIf { it.startsWith("content://") || it.startsWith("file://") }
        // 旧格式没有资源生命周期字段：只有 Done 记录能证明地址仍属于已保存资源；
        // 旧 Failed+filename 常来自删除/失效后的残留地址，不能在新模型中当作可播放资源。
        val legacyHasSavedResource = status == Status.Done
        val hasSavedResource = if (node.has("hasSavedResource")) {
            node.optBoolean("hasSavedResource")
        } else {
            legacyHasSavedResource
        }
        val keepResource = hasSavedResource && hasResourceAddress(rawFileName, rawSavedUri)
        val audioSpec = node.optJSONObject("audioSpec")?.takeIf { keepResource }?.let(::audioSpecificationFromJson)
        val song = OnlineSong.from(songRaw)
        return Record(
            // 旧章节记录按原 UID 存储。保留本地歌曲匹配在线资源后的独立任务 ID。
            id = if (song != null && (id == song.uid || song.isBookChapter && id == "book:${song.uid}")) song.audioUid else id,
            name = node.optString("name"),
            song = song,
            status = status,
            percent = node.optInt("percent"),
            detail = node.optString("detail"),
            fileName = rawFileName.takeIf { keepResource },
            updatedAt = node.optLong("updatedAt"),
            savedUri = rawSavedUri.takeIf { keepResource },
            hasSavedResource = keepResource,
            audioSpec = audioSpec,
            upgradeFrom = node.optJSONObject("upgradeFrom")?.let(LocalSong::fromJson),
            sourceQuality = audioSpec?.verifiedQuality?.let {
                SourceResolver.verifiedSourceQuality(it, node.opt("sourceQuality") as? String)
            },
        )
    }

    internal fun recordToJson(record: Record): JSONObject {
        val keepResource = record.hasSavedResource && hasResourceAddress(record.fileName, record.savedUri)
        return JSONObject().apply {
            put("id", record.id)
            put("name", record.name)
            put("song", record.song?.raw ?: JSONObject())
            put("status", record.status.name)
            put("percent", record.percent)
            put("detail", record.detail)
            put("fileName", if (keepResource) record.fileName ?: "" else "")
            put("updatedAt", record.updatedAt)
            put("savedUri", if (keepResource) record.savedUri ?: "" else "")
            put("hasSavedResource", keepResource)
            record.upgradeFrom?.let { put("upgradeFrom", it.toJson()) }
            if (keepResource) record.audioSpec?.let { put("audioSpec", audioSpecificationToJson(it)) }
            if (keepResource) record.sourceQuality?.let { put("sourceQuality", it) }
        }
    }

    internal fun withArtwork(record: Record, url: String): Record {
        val artwork = validArtworkUrl(url) ?: return record
        val song = record.song ?: return record
        if (song.img != null) return record
        val enrichedRaw = JSONObject(song.raw.toString()).put("img", artwork)
        return record.copy(song = OnlineSong(enrichedRaw))
    }

    private fun Record.carryArtworkFrom(current: Record?): Record {
        val artwork = current?.img ?: return this
        return if (song?.audioUid == current.song?.audioUid) withArtwork(this, artwork) else this
    }

    private fun hasResourceAddress(fileName: String?, savedUri: String?): Boolean =
        !fileName.isNullOrBlank() || !savedUri.isNullOrBlank()

    private fun sameResourceAddress(
        firstFileName: String?,
        firstSavedUri: String?,
        secondFileName: String?,
        secondSavedUri: String?,
    ): Boolean = hasResourceAddress(firstFileName, firstSavedUri) &&
        hasResourceAddress(secondFileName, secondSavedUri) &&
        firstFileName == secondFileName &&
        firstSavedUri == secondSavedUri

    private fun audioSpecificationFromJson(node: JSONObject): AudioSpecification {
        val mimeType = (node.opt("mimeType") as? String)?.takeIf { it.isNotBlank() }
        return AudioSpecification(
            mimeType = mimeType,
            sampleRate = node.optInt("sampleRate", -1),
            bitrate = node.optInt("bitrate", -1),
            bitDepth = node.optInt("bitDepth", -1),
            channelCount = node.optInt("channelCount", -1).takeIf { it > 0 } ?: -1,
        )
    }

    private fun audioSpecificationToJson(spec: AudioSpecification): JSONObject = JSONObject()
        .put("mimeType", spec.mimeType ?: JSONObject.NULL)
        .put("sampleRate", spec.sampleRate)
        .put("bitrate", spec.bitrate)
        .put("bitDepth", spec.bitDepth)
        .put("channelCount", spec.channelCount)

    private fun validArtworkUrl(value: String?): String? = value
        ?.trim()
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
}
