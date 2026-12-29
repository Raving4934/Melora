package com.leyu.melora.playback

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.util.Log
import com.leyu.melora.R
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalMediaIoCoordinator
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.local.canReadLocalAudio
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.ByteArrayInputStream
import java.io.SequenceInputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val MAX_DOWNLOAD_TRANSFER_RESOURCES = 3
/** 首个音频资源失败后启动的重试窗口，限制新尝试的启动与换源解析，不打断已开始的传输。 */
internal const val DOWNLOAD_RETRY_WINDOW_MS = 20_000L

internal fun shouldRetryDownloadTransfer(
    autoSwitch: Boolean,
    networkAvailable: Boolean,
    attemptedResources: Int,
    remainingRetryWindowMs: Long,
): Boolean = autoSwitch && networkAvailable &&
    attemptedResources < MAX_DOWNLOAD_TRANSFER_RESOURCES && remainingRetryWindowMs > 0L

/** 下载标签必须对应实际音频；缺少身份时宁可不写，也不把另一版本降级成普通歌词混入。 */
internal fun embeddedLyricsForDownload(lyric: OnlineLyric, audioSongUid: String): EmbeddedLyrics? {
    if (lyric.song?.uid != audioSongUid) return null
    return EmbeddedLyrics.fromLines(
        LyricParser.parse(lyric.lyric, lyric.tlyric, lyric.rlyric, wordByWord = lyric.lxlyric),
    )?.takeUnless { it.isBlank }
}

internal fun findDownloadHttpTransferFailure(failure: Throwable): DownloadHttpTransferFailure? {
    val visited = mutableSetOf<Throwable>()
    var current: Throwable? = failure
    while (current != null && visited.add(current)) {
        if (current is DownloadHttpTransferFailure) return current
        current = current.cause
    }
    return null
}

/** 下载器：解析直链后流式写入系统媒体库或用户选择的 SAF 目录，支持跳过同名、嵌入封面/歌词。 */
object Downloader {
    internal const val TEMP_DIRECTORY = "download_tmp"
    private val client = sharedNetworkClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val slots = DynamicDownloadGate(MeloraSettings.downloadConcurrentTasks)
    private val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val taskLock = Any()
    // 同曲的持久化与撤销必须有序。短时占用全局任务表，不在该锁下落盘或通知。
    private val recordLocks = Array(64) { Any() }
    private fun recordLock(id: String) = recordLocks[id.hashCode() and (recordLocks.size - 1)]
    private val deletingTasks = mutableSetOf<String>()
    private data class DownloadRequest(
        val quality: String, val path: String, val nameFormat: String,
        val skipExisting: Boolean, val autoSwitch: Boolean, val embedCover: Boolean, val embedLyric: Boolean,
        val upgradeFrom: LocalSong? = null,
    ) {
        val prefersMaster: Boolean get() = SourceResolver.normalizedQuality(quality) == "master"
    }
    private data class ActiveDownload(
        val token: Long,
        val task: Deferred<Result<String>>,
        val request: DownloadRequest,
        var recordStarted: Boolean,
        val previousRecord: DownloadCenter.Record?,
    )
    private val tasks = mutableMapOf<String, ActiveDownload>()
    private var nextTaskToken = 0L

    private const val CONFLICT_MESSAGE = "已有任务在进行，请先暂停后重试"
    private const val DELETE_IN_PROGRESS_MESSAGE = "下载文件正在删除，请稍后重试"

    /** 与提交任务使用同一把锁，避免“一键清空”删除正在写入/尚待导出的临时音频。 */
    internal fun clearTemporaryFiles(directory: File): Boolean = synchronized(taskLock) {
        if (tasks.values.any { !it.task.isCompleted }) false else {
            if (directory.exists() && !directory.deleteRecursively()) throw IOException("下载临时文件无法清理")
            true
        }
    }

    /** 下载归应用级作用域所有；关闭操作面板或离开页面只停止等待，不会中断实际任务。 */
    fun enqueue(context: Context, song: OnlineSong): Deferred<Result<String>> {
        val app = context.applicationContext
        val task = submit(app, song)
        taskScope.launch {
            val message = task.await().fold({ it }, { downloadFailureMessage(app, it) })
            PlaybackController.postMessage(app, message)
        }
        return task
    }

    /** 升级检查与下载共用任务去重/并发/缓存，检查期间不创建下载记录。 */
    fun upgrade(context: Context, song: OnlineSong, local: LocalSong): Deferred<Result<String>> =
        submit(context, song, local)

    /** 继续/重试保留原任务ID与升级下限，不因本地歌曲已匹配到在线ID而另建记录。 */
    fun retry(context: Context, record: DownloadCenter.Record): Deferred<Result<String>> =
        submit(context, requireNotNull(record.song), record.upgradeFrom, record.id)

    /** 取消指定歌曲的唯一在途任务；终态由调用方明确写入，旧任务不得覆盖新状态。 */
    private fun cancel(uid: String): Boolean = synchronized(recordLock(uid)) {
        val active = synchronized(taskLock) { tasks.remove(uid) } ?: return@synchronized false
        active.task.cancel(CancellationException("下载已取消"))
        true
    }

    /** 暂停下载：终止当前传输并保留记录；继续时会重新建立下载流。 */
    fun pause(context: Context, uid: String) = synchronized(recordLock(uid)) {
        cancel(uid)
        DownloadCenter.paused(uid, "已暂停，继续后将重新建立下载")
        DownloadNotifications.cancel(context, uid.hashCode())
    }

    /** 删除以用户点击时的记录决定是撤销任务还是删除已保存的文件。 */
    suspend fun delete(context: Context, record: DownloadCenter.Record): Result<String> {
        val id = record.id
        val reserved = synchronized(taskLock) { deletingTasks.add(id) }
        if (!reserved) return Result.failure(IllegalStateException(DELETE_IN_PROGRESS_MESSAGE))
        try {
            synchronized(recordLock(id)) {
                val current = DownloadCenter.records.value.firstOrNull { it.id == id }
                if (!record.status.isTerminal) {
                    if (current == null) return Result.success("下载任务已删除")
                    if (current.status.isTerminal) return Result.success(
                        if (current.hasSavedResource) "下载任务已结束，本地文件仍保留" else "下载任务已结束",
                    )
                    val previous = synchronized(taskLock) { tasks[id]?.previousRecord }
                    // 与完成提交共用锁。先保存保留结果，再取消传输和清理临时文件。
                    check(DownloadCenter.cancelTask(id, previous)) { "下载记录保存失败，请检查存储后重试" }
                    cancel(id)
                    DownloadNotifications.cancel(context, id.hashCode())
                    return Result.success(if (current.hasSavedResource) "下载任务已删除，旧文件仍保留" else "下载任务已删除")
                }
                check(current?.status?.isTerminal != false) { "下载任务正在进行，请先删除该任务" }
                cancel(id)
                DownloadNotifications.cancel(context, id.hashCode())
            }
            val result = if (record.hasSavedResource) deleteSaved(context.applicationContext, record)
                else Result.success("下载记录已删除")
            return result.mapCatching { message ->
                check(DownloadCenter.removeDeletedResource(record)) { "下载记录保存失败，请检查存储后重试" }
                message
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return Result.failure(failure)
        } finally {
            synchronized(taskLock) { deletingTasks.remove(id) }
        }
    }

    /** 仅移除已结束记录，绝不停止任务、绝不删除本地文件。 */
    fun removeRecordOnly(context: Context, id: String): Result<String> = synchronized(recordLock(id)) {
        runCatching {
            check(synchronized(taskLock) { id !in deletingTasks }) { DELETE_IN_PROGRESS_MESSAGE }
            val record = checkNotNull(DownloadCenter.records.value.firstOrNull { it.id == id }) { "下载记录已不存在" }
            check(record.status.isTerminal) {
                "任务尚未结束，请先暂停或删除任务"
            }
            check(DownloadCenter.remove(id)) { "移除记录失败，请检查存储后重试" }
            DownloadNotifications.cancel(context, id.hashCode())
            "已移除下载记录，本地文件仍保留"
        }
    }

    /**
     * 立即提交批量下载；按下载任务去重，返回的是提交请求数，不承诺实际网络传输数。
     * 任务始终挂在应用级 taskScope 上，不受多选底栏或页面协程生命周期影响。
     */
    fun enqueue(context: Context, songs: List<OnlineSong>): Int {
        val uniqueSongs = distinctDownloadSongs(songs)
        uniqueSongs.forEach { submit(context, it, reportConflict = true) }
        return uniqueSongs.size
    }

    private fun submit(
        context: Context,
        song: OnlineSong,
        upgradeFrom: LocalSong? = null,
        taskId: String = song.audioUid,
        reportConflict: Boolean = upgradeFrom != null,
    ): Deferred<Result<String>> {
        val appContext = context.applicationContext
        val request = DownloadRequest(MeloraSettings.downloadQuality.value, MeloraSettings.downloadPath.value,
            MeloraSettings.downloadFileNameFormat.value, MeloraSettings.downloadSkipSameName.value,
            MeloraSettings.downloadAutoSwitchSource.value, MeloraSettings.downloadEmbedCover.value, MeloraSettings.downloadEmbedLyric.value, upgradeFrom)
        val task = synchronized(taskLock) {
            val active = tasks[taskId]?.takeUnless { it.task.isCompleted }
            val rejection = when {
                taskId in deletingTasks -> DELETE_IN_PROGRESS_MESSAGE
                active != null && active.request != request -> CONFLICT_MESSAGE
                else -> null
            }
            if (rejection != null) {
                val failure = Result.failure<String>(IllegalStateException(rejection))
                return@synchronized if (reportConflict) {
                    taskScope.async(Dispatchers.Main, start = CoroutineStart.LAZY) {
                        PlaybackController.postMessage(appContext, rejection)
                        failure
                    }
                } else CompletableDeferred(failure)
            }
            if (active != null) return@synchronized active.task

            val token = ++nextTaskToken
            val deferred = taskScope.async(start = CoroutineStart.LAZY) {
                if (upgradeFrom != null) postCurrentMessage(appContext, taskId, token, "正在检查更高音质…")
                performDownload(appContext, song, request, token, taskId)
            }
            tasks[taskId] = ActiveDownload(token, deferred, request, upgradeFrom == null,
                DownloadCenter.records.value.firstOrNull { it.id == taskId })
            deferred.invokeOnCompletion {
                synchronized(taskLock) {
                    if (tasks[taskId]?.token == token) tasks.remove(taskId)
                }
            }
            deferred
        }
        task.start()
        return task
    }

    private suspend fun performDownload(
        context: Context,
        original: OnlineSong,
        request: DownloadRequest,
        token: Long,
        taskId: String,
    ): Result<String> = runCatching {
        if (request.upgradeFrom == null) {
            val queued = updateCurrent(taskId, token) {
                check(DownloadCenter.start(original, context.getString(R.string.download_stage_wait), id = taskId)) { "无法保存下载记录" }
            }
            if (!queued) throw CancellationException("下载已取消")
        }
        val localSpec = request.upgradeFrom?.let { local ->
            val spec = local.audioSpecification.takeIf { it.verifiedQuality != null }
                ?: inspectDownloadAudio(context, local.uri.toUri())?.spec
                ?: error("无法识别本地歌曲音质，请重新扫描后再试")
            val quality = spec.verifiedQuality ?: error("本地歌曲音质未知，未开始升级")
            if (SourceResolver.qualitySatisfies(request.quality, quality)) {
                return@runCatching "本地已达到所选音质，无需升级"
            }
            spec
        }
        slots.acquire()
        try {
            if (localSpec == null) updateCurrent(taskId, token) {
                check(DownloadCenter.start(original, context.getString(R.string.download_stage_prepare), id = taskId)) { "无法保存下载记录" }
            }
            if (original.source == LocalSong.SOURCE) check(LxScriptPool.hasEnabledScripts(context)) {
                SourceResolver.NO_SOURCE_MESSAGE
            }
            val song = SourceResolver.localAsOnline(context, original) ?: error("没有找到可下载的同版本在线歌曲")
            check(original.source != LocalSong.SOURCE || SourceResolver.alternativeScore(original, song) != null) {
                "本地歌曲的歌手或版本信息不足，请补全后再下载"
            }
            ensureCurrent(taskId, token)
            if (localSpec == null) updateCurrent(taskId, token) {
                check(DownloadCenter.start(song, context.getString(R.string.download_stage_prepare), id = taskId)) { "无法保存下载记录" }
            }
            downloadToTarget(context, song, taskId, request, token, localSpec)
        } finally {
            slots.release()
        }
    }.onSuccess {
        if (request.upgradeFrom != null) postCurrentMessage(context, taskId, token, it)
    }.onFailure {
        if (it is CancellationException) throw it
        failCurrent(context, taskId, token, it)
        if (request.upgradeFrom != null) {
            postCurrentMessage(context, taskId, token, downloadFailureMessage(context, it))
        }
    }

    private suspend fun postCurrentMessage(context: Context, taskId: String, token: Long, message: String) {
        // 等主线程发布提示再完成回执，并在投递时确认任务仍有效。
        withContext(Dispatchers.Main) {
            if (synchronized(taskLock) { tasks[taskId]?.token == token }) PlaybackController.postMessage(context, message)
        }
    }

    private fun ensureCurrent(uid: String, token: Long) {
        val current = synchronized(taskLock) { tasks[uid]?.token == token }
        if (!current) throw CancellationException("下载已取消")
    }

    private inline fun updateCurrent(uid: String, token: Long, update: (ActiveDownload) -> Unit): Boolean =
        synchronized(recordLock(uid)) {
            val active = synchronized(taskLock) { tasks[uid] }
            if (active == null || active.token != token) return@synchronized false
            update(active)
            true
        }

    private fun failCurrent(context: Context, uid: String, token: Long, failure: Throwable) {
        val detail = downloadFailureDetail(failure)
        updateCurrent(uid, token) {
            if (it.recordStarted) {
                DownloadCenter.failed(uid, detail)
                DownloadNotifications.failed(context, uid.hashCode(), downloadFailureMessage(context, detail))
            }
        }
    }

    private data class Target(val name: String, val uri: Uri, val size: Long, val modifiedAt: Long)
    private data class VerifiedTarget(
        val target: Target,
        val audio: DownloadAudio,
        val sourceQuality: String? = null,
    )
    private sealed interface DownloadTransfer {
        data class Copied(val file: File, val input: CachedAudioInput, val audio: DownloadAudio) : DownloadTransfer {
            val measured = audio.spec.verifiedStreamQuality(input.actualQuality)

            fun improvesOn(previous: Copied, preferMaster: Boolean): Boolean =
                isBetterDownloadQuality(audio.spec, previous.audio.spec, preferMaster)
                    ?: (audio.spec.verifiedQuality != null && previous.audio.spec.verifiedQuality == null)
        }
        data class Reused(val description: String) : DownloadTransfer
    }

    private suspend fun downloadToTarget(
        context: Context,
        song: OnlineSong,
        recordId: String,
        request: DownloadRequest,
        token: Long,
        localSpec: AudioSpecification?,
    ): String {
        val baseName = buildBaseName(song, request.nameFormat)
        val previous = DownloadCenter.saved(recordId)
        val notificationId = recordId.hashCode()
        fun inspect(target: Target): VerifiedTarget? {
            val audio = inspectDownloadAudio(context, target.uri) ?: return null
            val trusted = previous?.savedUri == target.uri.toString()
            if (!audio.matches(song, trusted)) return null
            val knownSource = previous?.sourceQuality?.takeIf {
                trusted && previous.audioSpec?.copy(bitrate = audio.spec.bitrate) == audio.spec
            }
            return VerifiedTarget(target, audio, knownSource)
        }
        fun register(verified: VerifiedTarget) {
            val (target, audio) = verified
            try {
                LocalMediaStore.registerDownloaded(song, target.uri.toString(), audio.spec, audio.durationMs,
                    target.size, target.name, target.modifiedAt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("Downloader", "已保存音频，本地索引更新失败", failure)
            }
        }
        suspend fun finish(verified: VerifiedTarget, detail: String, createdFile: Boolean = false): String {
            val target = verified.target
            var rollbackUri = target.uri.takeIf { createdFile }
            try {
                if (!updateCurrent(recordId, token) {
                        check(DownloadCenter.done(
                            recordId, detail, target.name, target.uri.toString(),
                            audioSpec = verified.audio.spec, sourceQuality = verified.sourceQuality,
                        )) {
                            "无法保存下载完成记录，请检查可用存储后重试"
                        }
                        // 持久化成功即移交文件所有权，清除记录不会再使它进入回滚。
                        rollbackUri = null
                        register(verified)
                        DownloadNotifications.done(context, notificationId, target.name)
                    }
                ) {
                    throw CancellationException("下载任务已结束")
                }
            } catch (failure: Exception) {
                rollbackUri?.let { uri ->
                    runCatching {
                        withContext(NonCancellable) {
                            LocalMediaIoCoordinator.withWrite(context, uri, allowOpenReaders = true) {
                                check(deleteUri(context, uri)) { "无法清理未完成的下载文件" }
                            }
                        }
                    }.exceptionOrNull()?.let(failure::addSuppressed)
                }
                throw failure
            }
            return "$detail：${target.name}"
        }
        // 目标目录内只查当前命名规则的候选，不把其它目录已有文件当作本次导出完成。
        val initial = downloadTargets(context, request.path, baseName).mapNotNull(::inspect)
        val initialByTarget = initial.associateBy(VerifiedTarget::target)
        initial.forEach(::register) // 保留旧高版在本地候选中，随后下载低码率副本也不会抢占播放。
        val upgradeBaseline = localSpec?.let { baseline ->
            initial.fold(baseline) { best, target ->
                target.audio.spec.takeIf { isBetterDownloadQuality(it, best, request.prefersMaster) == true } ?: best
            }
        }
        val existingUpgrade = initial.firstOrNull { it.audio.spec == upgradeBaseline }
        val upgradeQuality = upgradeBaseline?.verifiedQuality?.let { SourceResolver.effectiveQuality(it, existingUpgrade?.sourceQuality) }
        if (upgradeQuality != null && SourceResolver.qualitySatisfies(request.quality, upgradeQuality)) {
            // 文件发布与完成记录之间可能发生进程中断；重试必须补齐同一个完成提交。
            if (DownloadCenter.records.value.any { it.id == recordId }) {
                existingUpgrade?.let {
                    return finish(it, "已恢复（已有升级文件）")
                }
            }
            return "本地已达到所选音质，无需升级"
        }
        if (request.skipExisting && upgradeBaseline == null) {
            initial.firstOrNull { downloadQualityMatches(it.audio.spec, request.quality, it.sourceQuality) }?.let {
                return finish(it, "已跳过（已有同版本、同音质文件）")
            }
        }
        val existingMasterTargets = if (request.prefersMaster && request.skipExisting && upgradeBaseline == null) {
            initial.filter { it.audio.flacPcmChecksum != null }
        } else emptyList()
        suspend fun reuseMaster(incoming: DownloadAudio, sourceQuality: String?): String? {
            val matches = existingMasterTargets.filter { it.audio.sameFlacPcm(incoming) }
            if (matches.isEmpty()) return null
            return DownloadTargetLocks.withLock(targetLockKey(request.path, "")) {
                val target = downloadTargets(context, request.path, baseName).asSequence()
                    .filter { current -> matches.any { it.target.uri == current.uri } }
                    .mapNotNull(::inspect)
                    .firstOrNull { it.audio.sameFlacPcm(incoming) } ?: return@withLock null
                val note = downloadQualityNote(request.quality, requireNotNull(target.audio.spec.verifiedQuality), sourceQuality)
                val verified = target.copy(sourceQuality = sourceQuality ?: target.sourceQuality)
                finish(verified, "已跳过（已有相同音频）$note")
            }
        }
        fun noUpgrade(message: String = "当前可用音源暂无更优音质版本"): String {
            updateCurrent(recordId, token) { active ->
                if (active.recordStarted) {
                    DownloadCenter.restoreRecord(recordId, active.previousRecord)
                    active.recordStarted = false
                    DownloadNotifications.cancel(context, notificationId)
                }
            }
            return message
        }
        val tempDir = File(context.cacheDir, TEMP_DIRECTORY).apply { mkdirs() }
        val transfer = when (val result = downloadAudioTransfer(
            context, song, recordId, request, token, upgradeBaseline, tempDir, baseName, notificationId,
            reuseMaster = if (existingMasterTargets.isEmpty()) null else ::reuseMaster,
        )) {
            null -> return noUpgrade()
            is DownloadTransfer.Reused -> return result.description
            is DownloadTransfer.Copied -> result
        }
        val (temp, input, audio) = transfer
        try {
            ensureCurrent(recordId, token)
            if (upgradeBaseline != null && isBetterDownloadQuality(audio.spec, upgradeBaseline, request.prefersMaster) != true) {
                return if (audio.spec.verifiedQuality == null) noUpgrade("无法确认实际音质提升，原文件未修改") else noUpgrade()
            }
            val extension = detectAudioExtension(temp) ?: audioExtensionFromContentType(audio.spec.mimeType)
                ?: error("无法识别实际音频格式，原文件未修改")
            val note = audio.spec.verifiedQuality?.let { downloadQualityNote(request.quality, it, input.sourceQuality) }
                ?: "（实际音质尚未识别）"
            val fullTags = DownloadMetadataWriter.supportsMetadata(extension)
            if (fullTags || request.embedLyric && DownloadMetadataWriter.supportsLyrics(extension)) {
                val fallback = if (fullTags && shouldLookupDownloadMetadata(input.completeCacheHit, song)) {
                    recoverableOrNull { SourceResolver.matchOnline(context, song, background = true) }
                } else null
                val cover = if (fullTags && request.embedCover) recoverableOrNull { fetchCover(context, recordId, song) } else null
                val lyric = if (request.embedLyric) recoverableOrNull {
                    val lyricSong = if (input.sourceIdentity == song.uid) song else {
                        recoverableOrNull {
                            SourceResolver.findAlternatives(context, song, background = true)
                                .firstOrNull { it.uid == input.sourceIdentity }
                        }
                    }
                    val exactLyrics = lyricSong?.let { matchedSong ->
                        recoverableOrNull {
                            OnlineRepository.lyric(context, matchedSong.source, matchedSong, background = true)
                        }?.takeIf { it.hasLyrics }
                    }
                    exactLyrics?.let { matched ->
                        embeddedLyricsForDownload(matched, input.sourceIdentity)
                    }
                } else null
                recoverableOrNull {
                    DownloadMetadataWriter.write(temp, extension, song.name,
                        song.singer.ifBlank { fallback?.singer.orEmpty() }, song.albumName.ifBlank { fallback?.albumName.orEmpty() },
                        cover, lyric, year = song.year ?: fallback?.year)
                }
            }
            // 同一目录共用发布锁，避免截短文件名或跨平台并发冲突；网络下载仍并行。
            return DownloadTargetLocks.withLock(targetLockKey(request.path, "")) {
                val current = downloadTargets(context, request.path, baseName)
                if (request.skipExisting) {
                    current.asSequence().mapNotNull { initialByTarget[it] ?: inspect(it) }
                        .firstOrNull { sameDownloadTarget(context, it, audio, temp, request.prefersMaster) }?.let {
                        val verified = if (request.prefersMaster && audio.spec.isLossless) {
                            it.copy(sourceQuality = input.sourceQuality ?: it.sourceQuality)
                        } else it
                        return@withLock finish(verified, "已跳过（实际下载音质已有同版本文件）$note")
                    }
                }
                val names = current.map { it.name }.toSet()
                val displayName = generateSequence(0) { it + 1 }.map { downloadVariantName(baseName, extension, audio.spec, it) }
                    .first { it !in names }
                ensureCurrent(recordId, token)
                val size = temp.length()
                val uri = temp.inputStream().use { stream ->
                    when {
                        request.path.startsWith("content://") -> saveToTree(context, request.path, displayName, stream)
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> saveToMediaStore(context, displayName, stream)
                        else -> saveToPublicDir(displayName, stream)
                    }
                }
                val saved = VerifiedTarget(Target(displayName, uri, size, 0L), audio, input.sourceQuality)
                val label = if (input.completeCacheHit) "已从缓存导出" else "已下载"
                finish(saved, "$label$note", createdFile = true)
            }
        } finally {
            val _ = runCatching { temp.delete() }
        }
    }

    private fun sameDownloadTarget(
        context: Context,
        existing: VerifiedTarget,
        audio: DownloadAudio,
        downloaded: File,
        preferMaster: Boolean,
    ): Boolean {
        val saved = existing.audio
        if (!preferMaster || !saved.spec.isLossless && !audio.spec.isLossless) {
            return sameDownloadedQuality(saved.spec, audio.spec)
        }
        if (!saved.sameFileFormat(audio)) return false
        if (saved.flacPcmChecksum != null && audio.flacPcmChecksum != null) return saved.sameFlacPcm(audio)

        // 有些 FLAC 没有 STREAMINFO 校验值，对比音频帧时略过可变的封面和标签。
        val uri = existing.target.uri
        return LocalMediaIoCoordinator.withRead(context, uri) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.buffered()?.use { original ->
                    downloaded.inputStream().buffered().use { candidate ->
                        sameDownloadedBytes(original, candidate, audio.spec.mimeType == "audio/flac")
                    }
                } == true
            }.getOrDefault(false)
        }
    }

    private val CachedAudioInput.progressLength get() = contentLength.takeUnless { completeCacheHit }

    private fun CachedAudioInput.confirmQuality(context: Context, quality: String) {
        val resource = audioResourceId(resourceKey) ?: return
        SourceResolver.confirmQuality(resource, quality)
        AudioCacheStore.recordObservedQuality(context, resource, quality)
    }

    /** 虚标、传输失败和刷新签名共用资源数与时间预算。 */
    private class TransferAttempts(private val context: Context, private val request: DownloadRequest) {
        val excludedResources = mutableSetOf<String>()
        val excludedUrls = mutableSetOf<String>()
        var best: DownloadTransfer.Copied? = null
        var consumed = 0
        var deadlineNanos: Long? = null
        var rejectedCacheKey: String? = null
        var fallbackCause: Throwable? = null
        private var lastFailure: Throwable? = null
        private var refreshed = false

        private fun retry(id: String, url: String?, expired: Boolean = false): Boolean {
            url?.let(excludedUrls::add)
            consumed++
            val remaining = TimeUnit.NANOSECONDS.toMillis(startRetryWindow() - System.nanoTime())
            val retry = shouldRetryDownloadTransfer(request.autoSwitch, NetworkState.isConnected(context), consumed, remaining)
            if (retry && expired && !refreshed) refreshed = true else excludedResources.add(id)
            return retry
        }

        private fun startRetryWindow(): Long {
            deadlineNanos?.let { return it }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DOWNLOAD_RETRY_WINDOW_MS)
            deadlineNanos = deadline
            return deadline
        }

        /** 留下已校验的最高档整曲，只在需要继续换源时返回 true。 */
        fun shouldTryBetterSource(candidate: DownloadTransfer.Copied): Boolean {
            val previous = best
            val input = candidate.input
            val measured = candidate.measured
            if (measured != null) input.confirmQuality(context, measured)
            if (previous == null || candidate.improvesOn(previous, request.prefersMaster)) {
                previous?.file?.delete()
                best = candidate
            }
            if (!request.autoSwitch || fallbackCause != null || measured == null) return false
            // 解析器主动降档时已找过高档，只有实物比所选档还低才继续。
            val actual = SourceResolver.effectiveQuality(measured, input.sourceQuality)
            val selected = SourceResolver.effectiveQuality(input.actualQuality, input.sourceQuality)
            if (SourceResolver.qualitySatisfies(request.quality, actual) ||
                SourceResolver.qualityRank(actual) >= SourceResolver.qualityRank(selected)) return false
            val id = audioResourceId(input.resourceKey) ?: return false
            return LxScriptPool.hasEnabledScripts(context) && retry(id, input.requestUrl)
        }

        fun retryAfterFailure(song: OnlineSong, input: CachedAudioInput?, failure: Throwable): Boolean {
            val invalid = input?.takeIf { failure is InvalidDownloadedAudio }
            if (invalid != null) AudioCacheStore.discardInvalidDownload(song, invalid)
            if (fallbackCause != null) {
                if (invalid != null && best != null) return false
                throw failure
            }
            val http = findDownloadHttpTransferFailure(failure)
            val id = invalid?.resourceKey?.let(::audioResourceId) ?: http?.resourceId
            // 本地读写错误不触发重试。仅上游明确拒绝链接时才让直链缓存失效。
            if (id == null && failure !is SourceResolver.DownloadUnavailable) throw failure
            val expired = http?.requestUrl?.takeIf { http.expired }
            expired?.let(SourceResolver::invalidateUrl)
            // 损坏的旧缓存允许绕过一次，不占用网络传输次数。
            if (invalid?.completeCacheHit == true && rejectedCacheKey == null &&
                NetworkState.isConnected(context) && LxScriptPool.hasEnabledScripts(context)) {
                startRetryWindow()
                rejectedCacheKey = invalid.resourceKey
                lastFailure = failure
                return true
            }
            if (!request.autoSwitch) throw if (id == null) lastFailure ?: failure else failure
            if (id != null) {
                lastFailure = failure
                if (retry(id, invalid?.requestUrl ?: http?.requestUrl, expired != null)) return true
            }
            val cause = lastFailure ?: failure
            if (request.upgradeFrom != null) {
                if (best != null) return false
                throw cause
            }
            fallbackCause = cause
            return true
        }
    }

    /** 每个资源在独立临时文件中完成传输和音频校验，失败可换源，存储故障直接退出。 */
    private suspend fun downloadAudioTransfer(
        context: Context,
        song: OnlineSong,
        recordId: String,
        request: DownloadRequest,
        token: Long,
        baseline: AudioSpecification?,
        tempDir: File,
        baseName: String,
        notificationId: Int,
        reuseMaster: (suspend (DownloadAudio, String?) -> String?)?,
    ): DownloadTransfer? {
        val attempts = TransferAttempts(context, request)
        fun report(stage: Int, percent: Int? = null) {
            updateCurrent(recordId, token) { task ->
                // 升级探测期间，原有的已完成记录和通知保持不变。
                if (!task.recordStarted) return@updateCurrent
                val title = context.getString(stage)
                DownloadCenter.progress(recordId, percent ?: 0, title)
                DownloadNotifications.progress(context, notificationId, baseName, title, percent)
            }
        }

        suspend fun copy(input: CachedAudioInput, probe: DownloadUpgradeProbe?, temp: File): DownloadTransfer {
            val prefix = probe?.prefix ?: byteArrayOf()
            val progressLength = input.progressLength
            val coroutine = currentCoroutineContext()
            input.stream.use { stream ->
                ensureCurrent(recordId, token)
                probe?.flac?.let { flac ->
                    reuseMaster?.invoke(flac, input.sourceQuality)?.let {
                        return DownloadTransfer.Reused(it)
                    }
                }
                if (baseline != null) updateCurrent(recordId, token) {
                    if (it.recordStarted) return@updateCurrent
                    it.recordStarted = true
                    check(DownloadCenter.start(song, "已确认更高音质，开始下载…", id = recordId, upgradeFrom = request.upgradeFrom)) { "无法保存下载记录" }
                }
                report(if (input.completeCacheHit) R.string.download_stage_cache else R.string.download_stage_transfer)
                temp.outputStream().use { output ->
                    copyWithProgress(
                        input = if (prefix.isEmpty()) stream else SequenceInputStream(ByteArrayInputStream(prefix), stream),
                        output = output,
                        totalBytes = progressLength,
                        checkActive = {
                            coroutine.ensureActive()
                            ensureCurrent(recordId, token)
                        },
                    ) { percent ->
                        report(R.string.download_stage_transfer, percent)
                    }
                }
            }
            ensureCurrent(recordId, token)
            report(R.string.download_stage_verify, progressLength?.let { 99 })
            val size = temp.length()
            val expectedSize = input.contentLength
            if (size <= 0 || (expectedSize != null && expectedSize > 0 && size != expectedSize)) {
                throw InvalidDownloadedAudio("音频下载不完整，原文件未修改")
            }
            val audio = inspectDownloadAudio(context, Uri.fromFile(temp))
                ?: throw InvalidDownloadedAudio("下载内容不是可识别的音频，原文件未修改")
            if (audio.durationMs <= 0 || isPreviewDuration(song.intervalSeconds, audio.durationMs)) {
                throw InvalidDownloadedAudio(
                    "下载音频时长异常，可能是试听片段，原文件未修改",
                    "duration ${song.intervalSeconds.coerceAtLeast(0)} ${audio.durationMs.coerceAtLeast(0)} ${attempts.consumed + 1}",
                )
            }
            ensureCurrent(recordId, token)
            return DownloadTransfer.Copied(temp, input, audio)
        }

        try {
            while (true) {
                ensureCurrent(recordId, token)
                val temp = File.createTempFile("melora-", ".part", tempDir)
                var input: CachedAudioInput? = null
                try {
                    val (opened, probe) = openDownloadInput(
                        context, song, request, baseline, recordId, token, attempts, reuseMaster != null,
                    ) ?: break
                    input = opened
                    when (val candidate = copy(opened, probe, temp)) {
                        is DownloadTransfer.Reused -> return candidate
                        is DownloadTransfer.Copied -> if (!attempts.shouldTryBetterSource(candidate)) break
                    }
                } catch (failure: Throwable) {
                    if (failure is CancellationException) throw failure
                    currentCoroutineContext().ensureActive()
                    ensureCurrent(recordId, token)
                    if (!attempts.retryAfterFailure(song, input, failure)) break
                } finally {
                    if (temp != attempts.best?.file) temp.delete()
                }
                report(when {
                    attempts.fallbackCause != null -> R.string.download_stage_cache
                    attempts.consumed == 0 -> R.string.download_stage_prepare
                    else -> R.string.download_stage_switch
                })
            }
            val winner = attempts.best ?: return null
            report(R.string.download_stage_save, winner.input.progressLength?.let { 99 })
            attempts.best = null
            return winner
        } finally {
            attempts.best?.file?.delete()
        }
    }

    /** 一次查询当前下载目录的文件名/统计信息，不递归扫描本地库，不反复listFiles。 */
    private fun downloadTargets(context: Context, path: String, baseName: String): List<Target> {
        fun matches(name: String) = matchesCurrentDownloadFileName(name, baseName)
        if (path.startsWith("content://")) {
            val tree = path.toUri()
            val root = DocumentsContract.getTreeDocumentId(tree)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            return context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1).orEmpty()
                        if (matches(name)) add(Target(name, DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
                            cursor.getLong(2), cursor.getLong(3)))
                    }
                }
            } ?: error("无法读取下载目录")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            return context.contentResolver.query(collection,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED),
                "${MediaStore.Audio.Media.RELATIVE_PATH}=? AND ${MediaStore.Audio.Media.IS_PENDING}=0",
                arrayOf("${Environment.DIRECTORY_MUSIC}/Melora/"), null)?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1).orEmpty()
                        if (matches(name)) add(Target(name, ContentUris.withAppendedId(collection, cursor.getLong(0)), cursor.getLong(2), cursor.getLong(3) * 1000))
                    }
                }
            }.orEmpty()
        }
        val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Melora")
        return directory.listFiles()?.filter { it.isFile && matches(it.name) }
            ?.map { Target(it.name, Uri.fromFile(it), it.length(), it.lastModified()) }.orEmpty()
    }

    /** 真实下载文件优先于缓存/网络；旧记录只在定位成功后补齐URI。必须在IO线程调用。 */
    internal fun downloadedUri(context: Context, record: DownloadCenter.Record): Uri? {
        val saved = record.savedUri?.toUri()
        if (saved != null && canReadLocalAudio(context, saved)) return saved

        // 目录变更或暂时失权时保留旧记录。只有身份匹配的成品才能回填地址。
        val path = MeloraSettings.downloadPath.value
        // SAF 中可读的同名文件也可能是另一首，仍需检查默认目录。
        val (found, measured) = locateSavedAudio(context, record, path)
            ?: (if (path.startsWith("content://")) locateSavedAudio(context, record, "") else null)
            ?: return null
        DownloadCenter.rememberSavedResource(record, found.toString(), measured.spec)
        return found
    }

    /** 只读有界前缀；命中后复用同一条流与已读字节，不二次解析或重新下载。 */
    private suspend fun openDownloadInput(
        context: Context, song: OnlineSong, request: DownloadRequest, baseline: AudioSpecification?,
        recordId: String, token: Long, attempts: TransferAttempts, probeExistingMaster: Boolean,
    ): Pair<CachedAudioInput, DownloadUpgradeProbe?>? {
        attempts.fallbackCause?.let { failure ->
            val cached = AudioCacheStore.openDownloadFallback(context, song, request.quality, attempts.excludedResources)
            if (cached == null && attempts.best == null) throw failure
            return cached?.let { it to null }
        }
        repeat(if (baseline == null) 1 else MAX_DOWNLOAD_TRANSFER_RESOURCES - attempts.consumed) {
            val resolveTimeoutMs = attempts.deadlineNanos?.let { deadline ->
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0L) throw SourceResolver.DownloadUnavailable("自动换源解析超时，已停止重试")
                remaining
            }
            val input = AudioCacheStore.openForDownload(
                context, song, request.quality, request.autoSwitch,
                excludedResources = attempts.excludedResources,
                excludedUrls = attempts.excludedUrls,
                resolveTimeoutMs = resolveTimeoutMs,
                rejectedCacheKey = attempts.rejectedCacheKey,
            )
            try {
                ensureCurrent(recordId, token)
                if (baseline == null && !probeExistingMaster) return input to null
                val probe = probeDownloadUpgrade(input.stream)
                currentCoroutineContext().ensureActive()
                ensureCurrent(recordId, token)
                val actual = probe.spec
                actual?.verifiedQuality?.let { input.confirmQuality(context, it) }
                if (baseline == null) return input to probe
                checkNotNull(actual) { "无法确认音源的实际音质，未开始下载" }
                when (isBetterDownloadQuality(actual, baseline, request.prefersMaster)) {
                    true -> return input to probe
                    null -> error("无法确认音源的实际音质，未开始下载")
                    false -> {
                        input.stream.close()
                        // 标称HR却返回低档时，纠正该资源后再让原解析器尝试同档其它资源；不污染全局失败名单。
                        if (SourceResolver.qualityRank(input.actualQuality) <= SourceResolver.qualityRank(baseline.verifiedQuality.orEmpty())) return null
                    }
                }
            } catch (failure: Exception) {
                runCatching { input.stream.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
        error("音源标注与实际音质不一致，暂未确认更优版本")
    }

    /** 以已保存记录的真实地址删除，不受用户后来更改下载目录影响。 */
    suspend fun deleteSaved(context: Context, record: DownloadCenter.Record): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            DownloadTargetLocks.withLock("song:${record.id}") {
                // 绑定用户点选的文件快照，不能在升级完成后误删同ID刚保存的新文件。
                val uri = record.savedUri?.toUri() ?: locateSavedAudio(context, record, MeloraSettings.downloadPath.value)?.first
                    ?: error("无法确认待删除的本地文件，原文件未修改")
                val deleted = LocalMediaIoCoordinator.withWrite(context, uri, allowOpenReaders = true) {
                    deleteUri(context, uri)
                }
                check(deleted) { "删除失败，请检查文件或目录权限" }
                // 旧格式没有URI时，仅在当前记录仍是同一快照时清理；新记录严格按URI绑定。
                val recordSaved = if (record.savedUri != null || DownloadCenter.saved(record.id)?.sameDownloadStateAs(record) == true) {
                    DownloadCenter.clearSaved(record.id, "本地文件已删除", expectedUri = record.savedUri)
                } else true
                PlaybackController.onLocalFilesDeleted(context, emptySet(), setOf(uri.toString())).join()
                check(recordSaved) { "本地文件已删除，但记录未能保存，请检查存储后重试" }
                "已从本地删除：${record.fileName ?: record.name}"
            }
        }
    }

    private fun deleteUri(context: Context, uri: Uri): Boolean = when {
        uri.scheme == "file" -> File(requireNotNull(uri.path)).delete()
        uri.authority == MediaStore.AUTHORITY -> context.contentResolver.delete(uri, null, null) > 0
        else -> DocumentFile.fromSingleUri(context, uri)?.delete() == true
    }

    private fun buildBaseName(song: OnlineSong, nameFormat: String): String {
        val raw = when (nameFormat) {
            "artist-song" -> "${song.singer} - ${song.name}"
            "song" -> song.name
            else -> "${song.name} - ${song.singer}"
        }
        return raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80).ifBlank { "未知歌曲" }
    }

    /** 核对每个候选后再停下，目录里同名的不相关文件不应挡住正确地址。 */
    private fun locateSavedAudio(
        context: Context, record: DownloadCenter.Record, customPath: String,
    ): Pair<Uri, DownloadAudio>? {
        val displayName = record.fileName ?: return null
        val song = record.song ?: return null
        fun verify(uri: Uri) = inspectDownloadAudio(context, uri)
            ?.takeIf { it.matches(song, trustedIdentity = false) }?.let { uri to it }
        if (displayName.isBlank() || displayName != File(displayName).name) return null
        return runCatching {
            when {
                customPath.startsWith("content://") -> {
                    val target = DocumentFile.fromTreeUri(context, customPath.toUri())?.findFile(displayName)
                    target?.takeIf { it.isFile }?.uri?.let(::verify)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    context.contentResolver.query(
                        collection,
                        arrayOf(MediaStore.Audio.Media._ID),
                        "${MediaStore.Audio.Media.DISPLAY_NAME}=? AND ${MediaStore.Audio.Media.RELATIVE_PATH}=? AND ${MediaStore.Audio.Media.IS_PENDING}=0",
                        arrayOf(displayName, "${Environment.DIRECTORY_MUSIC}/Melora/"),
                        null,
                    )?.use { cursor ->
                        var found: Pair<Uri, DownloadAudio>? = null
                        while (found == null && cursor.moveToNext()) {
                            val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                            found = verify(uri)
                        }
                        found
                    }
                }
                else -> {
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Melora")
                    File(dir, displayName).takeIf(::isNonEmptyRegularFile)?.let(Uri::fromFile)?.let(::verify)
                }
            }
        }.getOrNull()
    }

    private suspend fun fetchCover(context: Context, recordId: String, song: OnlineSong): ByteArray? {
        val url = CoverLoader.resolve(context, song) ?: return null
        DownloadCenter.updateArtwork(recordId, song, url)
        return CoverLoader.fetchBytes(context, url, client)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(context: Context, displayName: String, input: InputStream): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, audioContentTypeFromFileName(displayName))
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Melora")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: error("无法写入系统媒体库")
        try {
            resolver.openOutputStream(uri, "w")?.use { copyNonEmpty(input, it) }
                ?: error("无法写入系统媒体库")
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) > 0) { "无法发布系统媒体库文件" }
            return uri
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    // 下载只发布新名字，旧音频不参与替换/删除；provider不支持rename时保留原文件并报错。
    private fun saveToTree(context: Context, treeUri: String, displayName: String, input: InputStream): Uri {
        val tree = DocumentFile.fromTreeUri(context, treeUri.toUri()) ?: error("无法访问下载目录")
        check(tree.findFile(displayName) == null) { "目标名称已被占用，原文件未修改，请重试" }
        val staged = tree.createFile(audioContentTypeFromFileName(displayName), ".melora-${UUID.randomUUID()}.part")
            ?: error("无法创建下载临时文件")
        var published = false
        try {
            context.contentResolver.openOutputStream(staged.uri, "w")?.use { copyNonEmpty(input, it) } ?: error("无法写入下载目录")
            check(tree.findFile(displayName) == null && staged.renameTo(displayName)) { "无法安全发布，原文件未修改" }
            published = true
            return staged.uri
        } finally {
            if (!published) {
                val _ = runCatching { staged.delete() }
            }
        }
    }

    private fun saveToPublicDir(displayName: String, input: InputStream): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Melora")
        check(dir.isDirectory || dir.mkdirs()) { "无法创建下载目录" }
        val target = File(dir, displayName)
        check(!target.exists()) { "目标名称已被占用，原文件未修改，请重试" }
        publishFileAtomically(target, input)
        return Uri.fromFile(target)
    }
}

internal object DownloadTargetLocks {
    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val entries = mutableMapOf<String, Entry>()

    suspend fun <T> withLock(key: String, block: suspend () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(key) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(entries) {
                entry.users--
                if (entry.users == 0 && entries[key] === entry) entries.remove(key)
            }
        }
    }

    fun size(): Int = synchronized(entries) { entries.size }
}

private fun targetLockKey(customPath: String, displayName: String): String =
    "$customPath\u0000$displayName"

/** 在目标同目录完整写入后用原子 move 发布；失败时原文件保持不变。 */
internal fun publishFileAtomically(
    target: File,
    input: InputStream,
) {
    val parent = target.parentFile ?: error("无法确定下载目录")
    check(parent.isDirectory || parent.mkdirs()) { "无法创建下载目录" }
    val staged = File.createTempFile(".melora-", ".part", parent)
    try {
        staged.outputStream().use { copyNonEmpty(input, it) }
        moveFileAtomically(staged, target)
    } finally {
        val _ = runCatching { if (staged.exists()) staged.delete() }
    }
}

private fun moveFileAtomically(staged: File, target: File) {
    try {
        replaceFile(staged, target, requireAtomicMove = true)
    } catch (error: IOException) {
        throw IllegalStateException("无法安全发布下载文件，原文件未修改", error)
    }
}

/** 下载系统通知：进度常驻通知 + 完成/失败终态。通知权限未授予时静默跳过。 */
private object DownloadNotifications {
    private const val CHANNEL_ID = "melora-downloads"

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "歌曲下载", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "下载进度与完成提醒"
                    setShowBadge(false)
                },
            )
        }
    }

    fun progress(context: Context, id: Int, displayName: String, title: String, percent: Int?) {
        ensureChannel(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(displayName)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (percent == null) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, percent, false)
        }
        notify(context, id, builder.build())
    }

    fun done(context: Context, id: Int, displayName: String) {
        try {
            ensureChannel(context)
            notify(
                context,
                id,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("下载完成")
                    .setContentText(displayName)
                    .setAutoCancel(true)
                    .setProgress(0, 0, false)
                    .build(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("Downloader", "无法显示下载完成通知", failure)
        }
    }

    fun failed(context: Context, id: Int, message: String) {
        ensureChannel(context)
        notify(
            context,
            id,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("下载失败")
                .setContentText(message)
                .setAutoCancel(true)
                .build(),
        )
    }

    fun cancel(context: Context, id: Int) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(id)
    }

    private fun notify(context: Context, id: Int, notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val _ = runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }
}

internal fun patchMp3Tags(file: File, patch: LocalTagPatch) = Id3Writer.write(
    file, patch.title, patch.artist, patch.album, patch.cover,
    patch.lyrics?.let { EmbeddedLyrics(plain = it) }, patch.year, editing = true,
)

/** ID3 标签写入：保留未更新的既有帧，容器负责写回标签和音频。 */
internal object Id3Writer {
    private const val MAX_TAG_SIZE = 32 * 1024 * 1024
    private val frameIdPattern = Regex("[A-Z0-9]{4}")

    private data class Frame(val id: String, val flags: ByteArray, val payload: ByteArray)
    private data class ExistingTag(val major: Int = 3, val audioOffset: Long = 0L, val frames: List<Frame> = emptyList())

    fun write(
        file: File,
        title: String?,
        artist: String?,
        album: String?,
        cover: ByteArray?,
        lyric: EmbeddedLyrics?,
        year: Int? = null,
        editing: Boolean = false,
    ) {
        val existing = file.inputStream().buffered().use { input ->
            if (editing) input.mark(10)
            readExistingTag(input, file.length(), validatePadding = editing, editing = editing).also {
                if (editing) {
                    if (it.audioOffset == 0L) input.reset()
                    requireMp3Header(input)
                }
            }
        }
        val frames = updateFrames(
            existing, title, artist, album, cover, lyric, year, editing,
        )
        if (!editing && frames.isEmpty()) return

        val tag = buildTag(frames, existing.major)
        val temp = File.createTempFile(".melora-", ".tag", file.absoluteFile.parentFile)
        try {
            file.inputStream().use { input ->
                check(existing.audioOffset <= file.length()) { "原有 ID3 标签长度无效，音频文件未修改" }
                input.channel.position(existing.audioOffset)
                temp.outputStream().use { output ->
                    output.write(tag)
                    input.copyTo(output, AUDIO_TRANSFER_BUFFER_BYTES)
                }
            }
            if (editing && (title != null || artist != null || album != null || year != null)) {
                clearLegacyFields(temp, tag.size, title != null, artist != null, album != null, year != null)
            }
            moveFileAtomically(temp, file)
        } finally {
            val _ = runCatching { if (temp.exists()) temp.delete() }
        }
    }

    /** 在已有 ID3v2 标签上仅替换歌词，也可为容器生成新的标签。 */
    internal fun rewriteLyrics(tag: ByteArray?, lyric: EmbeddedLyrics, minimumBytes: Int = 0): ByteArray {
        val existing = tag?.let { readBlob(it, editing = false) } ?: ExistingTag()
        val frames = updateFrames(existing, null, null, null, null, lyric, null)
        return buildTag(frames, existing.major, minimumBytes)
    }

    internal fun rewriteTags(tag: ByteArray?, patch: LocalTagPatch, minimumBytes: Int = 0): ByteArray {
        val existing = tag?.let { readBlob(it, editing = true) } ?: ExistingTag()
        val frames = updateFrames(
            existing, patch.title, patch.artist, patch.album, patch.cover,
            patch.lyrics?.let { EmbeddedLyrics(plain = it) }, patch.year, editing = true,
        )
        return buildTag(frames, existing.major, minimumBytes)
    }

    internal fun readTags(tag: ByteArray): LocalTagPatch = readBlob(tag, editing = false).metadata()

    /** 列表仅读取标准 ID3v2.3/4 正面图片，跳过歌词和其它帧，避免复制整个标签。 */
    internal fun readFrontCover(input: java.io.BufferedInputStream): ByteArray? {
        val tag = input.readId3Prefix() ?: return null
        val major = tag.header[3].toInt()
        if (major !in 3..4 || tag.header[5].toInt() != 0 || tag.bodySize > MAX_TAG_SIZE) return null
        val header = ByteArray(10)
        val data = java.io.DataInputStream(input)
        var remaining = tag.bodySize
        while (remaining >= header.size) {
            data.readFully(header)
            if (header[0].toInt() == 0) return null
            val length = if (major == 4) syncSafe(header, 4) else beInt(header, 4)
            remaining -= header.size
            if (length !in 1..remaining) return null
            if (beInt(header, 0) == 0x41504943 /* APIC */ && header[9].toInt() == 0 && length <= MAX_EMBEDDED_COVER_BYTES) {
                val start = ByteArray(minOf(length, 256))
                input.mark(start.size)
                data.readFully(start)
                val offset = pictureOffset(start)
                if (pictureType(start) == 3 && offset != null && length > offset) {
                    input.reset()
                    input.skipId3Bytes(offset)
                    return ByteArray(length - offset).also { data.readFully(it) }
                }
                return null
            }
            input.skipId3Bytes(length)
            remaining -= length
        }
        return null
    }

    internal fun readMp3Tags(input: InputStream): LocalTagPatch? =
        readExistingTag(input, Long.MAX_VALUE).takeIf { it.audioOffset > 0L }?.metadata()

    private fun ExistingTag.metadata(): LocalTagPatch {
        val frames = this.frames.filter { it.flags[1] == 0.toByte() }
        fun text(id: String): String? = frames.firstNotNullOfOrNull {
            if (it.id == id) decodeText(it.payload) else null
        }
        val pictures = frames.filter { it.id == "APIC" }
        val cover = pictures.firstOrNull { pictureType(it.payload) == 3 } ?: pictures.firstOrNull()
        return LocalTagPatch(
            title = text("TIT2"),
            artist = text("TPE1"),
            album = text("TALB"),
            year = (text("TDRC") ?: text("TYER"))?.take(4)?.toIntOrNull(),
            cover = cover?.let { decodePicture(it.payload) },
        )
    }

    private fun readBlob(tag: ByteArray, editing: Boolean): ExistingTag =
        ByteArrayInputStream(tag).use {
            readExistingTag(it, tag.size.toLong(), validatePadding = true, editing = editing)
        }.also {
            require(it.audioOffset > 0L && it.audioOffset == tag.size.toLong()) { "ID3 标签边界无效" }
        }

    private fun updateFrames(
        existing: ExistingTag,
        title: String?,
        artist: String?,
        album: String?,
        cover: ByteArray?,
        lyric: EmbeddedLyrics?,
        year: Int?,
        editing: Boolean = false,
    ): List<Frame> {
        if (editing && cover != null) {
            val pictures = existing.frames.filter { it.id == "APIC" }
            require(pictures.size <= 1 && pictures.all { pictureType(it.payload) in setOf(0, 3) }) {
                "此文件含有多张或特殊用途的内嵌图片，无法修改封面"
            }
        }
        val yearRange = if (editing) 1000..9999 else 1900..2100
        val validYear = year?.takeIf { it in yearRange }
        val usableCover = cover?.takeIf { it.isNotEmpty() }
        val usableLyric = lyric?.plain?.takeIf { it.isNotBlank() }
        val usableTtml = lyric?.ttml?.takeIf { it.isNotBlank() }
        val replacedFrameIds = buildSet {
            if (!title.isNullOrBlank() || editing && title != null) add("TIT2")
            if (!artist.isNullOrBlank() || editing && artist != null) add("TPE1")
            if (!album.isNullOrBlank() || editing && album != null) add("TALB")
            if (validYear != null || editing && year == 0) addAll(listOf("TYER", "TDRC"))
            if (lyric != null) {
                add("USLT")
                if (editing) add("SYLT")
            }
        }
        val frames = existing.frames.filterNot { frame ->
            frame.id in replacedFrameIds ||
                (frame.id == "APIC" && (editing && cover != null || usableCover != null && pictureType(frame.payload) == 3)) ||
                (lyric != null && frame.id == "TXXX" && isReplacedLyricField(frame.payload, editing))
        }.toMutableList()
        addText(frames, "TIT2", title)
        addText(frames, "TPE1", artist)
        addText(frames, "TALB", album)
        validYear?.let { addText(frames, if (existing.major >= 4) "TDRC" else "TYER", it.toString()) }
        usableCover?.let { frames += Frame("APIC", ZERO_FLAGS, apicPayload(it)) }
        usableLyric?.let { frames += Frame("USLT", ZERO_FLAGS, usltPayload(it)) }
        usableTtml?.let { frames += Frame("TXXX", ZERO_FLAGS, txxxPayload(EmbeddedLyrics.TTML_FIELD, it)) }
        return frames
    }

    private fun readExistingTag(
        input: InputStream,
        fileSize: Long,
        validatePadding: Boolean = false,
        editing: Boolean = false,
    ): ExistingTag {
        val header = input.readNBytesCompat(10)
        if (header.size < 10 || String(header, 0, 3, Charsets.US_ASCII) != "ID3") {
            return ExistingTag()
        }
        val major = header[3].toInt() and 0xFF
        require(major == 3 || major == 4) { "暂不支持 ID3v2.$major，音频文件未修改" }
        val headerFlags = header[5].toInt() and 0xFF
        require(headerFlags and 0x80 == 0) { "暂不支持 ID3 全局去同步，音频文件未修改" }
        if (editing) {
            require(header[4] == 0.toByte() && headerFlags == 0) { "此 ID3 标签使用扩展头或页脚，暂不支持编辑" }
        }
        val size = syncSafe(header, 6)
        val footer = if (major == 4 && headerFlags and 0x10 != 0) 10L else 0L
        val audioOffset = 10L + size + footer
        require(size <= MAX_TAG_SIZE && audioOffset <= fileSize) { "原有 ID3 标签长度无效，音频文件未修改" }
        val body = input.readNBytesCompat(size)
        require(body.size == size) { "原有 ID3 标签不完整，音频文件未修改" }
        val start = extendedHeaderSize(body, major, headerFlags)
        val frames = parseFrames(body, start, major, validatePadding)
        if (editing) {
            require(frames.all { it.flags.contentEquals(ZERO_FLAGS) && it.payload.isNotEmpty() }) {
                "此 ID3 标签含有损坏或特殊编码的字段，暂不支持编辑"
            }
        }
        return ExistingTag(major, audioOffset, frames)
    }

    private fun extendedHeaderSize(body: ByteArray, major: Int, headerFlags: Int): Int {
        if (headerFlags and 0x40 == 0) return 0
        require(body.size >= 4) { "ID3 扩展头损坏，音频文件未修改" }
        val declared = if (major >= 4) syncSafe(body, 0) else beInt(body, 0)
        val total = if (major >= 4) declared else 4 + declared
        require(total in 4..body.size) { "ID3 扩展头长度无效，音频文件未修改" }
        return total
    }

    private fun parseFrames(body: ByteArray, start: Int, major: Int, validatePadding: Boolean): List<Frame> {
        val result = mutableListOf<Frame>()
        var offset = start
        while (offset + 10 <= body.size) {
            val idBytes = body.copyOfRange(offset, offset + 4)
            if (idBytes.all { it == 0.toByte() }) break
            val id = String(idBytes, Charsets.US_ASCII)
            require(frameIdPattern.matches(id)) { "ID3 帧标识无效，音频文件未修改" }
            val size = if (major >= 4) syncSafe(body, offset + 4) else beInt(body, offset + 4)
            require(size >= 0 && offset + 10L + size <= body.size) { "ID3 帧长度无效，音频文件未修改" }
            result += Frame(
                id = id,
                flags = body.copyOfRange(offset + 8, offset + 10),
                payload = body.copyOfRange(offset + 10, offset + 10 + size),
            )
            offset += 10 + size
        }
        if (validatePadding) {
            require((offset until body.size).all { body[it] == 0.toByte() }) { "ID3 标签填充无效，音频文件未修改" }
        }
        return result
    }

    private fun addText(frames: MutableList<Frame>, id: String, value: String?) {
        if (value.isNullOrBlank()) return
        frames += Frame(
            id = id,
            flags = ZERO_FLAGS,
            payload = byteArrayOf(1) + byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE),
        )
    }

    private fun pictureType(payload: ByteArray): Int? {
        val mimeEnd = (1 until payload.size).firstOrNull { payload[it] == 0.toByte() } ?: return null
        return payload.getOrNull(mimeEnd + 1)?.toInt()
    }

    private fun decodePicture(payload: ByteArray): ByteArray? {
        val start = pictureOffset(payload) ?: return null
        if (payload.size - start !in 1..MAX_EMBEDDED_COVER_BYTES) return null
        return payload.copyOfRange(start, payload.size)
    }

    private fun pictureOffset(payload: ByteArray): Int? {
        val mimeEnd = (1 until payload.size).firstOrNull { payload[it] == 0.toByte() } ?: return null
        val stride = when (payload.first().toInt()) {
            0, 3 -> 1
            1, 2 -> 2
            else -> return null
        }
        for (offset in mimeEnd + 2..payload.size - stride step stride) {
            if ((offset until offset + stride).all { payload[it] == 0.toByte() }) {
                return offset + stride
            }
        }
        return null
    }

    private fun decodeText(payload: ByteArray): String? {
        val encoding = when (payload.firstOrNull()?.toInt()) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> return null
        }
        return String(payload, 1, payload.size - 1, encoding)
            .trim('\uFEFF', '\u0000', ' ', '\r', '\n', '\t').takeIf(String::isNotEmpty)
    }

    private fun isReplacedLyricField(payload: ByteArray, editing: Boolean): Boolean {
        val name = LocalTagReader.decodeId3Fields(
            payload, 0, payload.size, prefixLength = 1, readValue = false,
        )?.first ?: return false
        return if (editing) isEditableLyricTag(name) else name.equals(EmbeddedLyrics.TTML_FIELD, true)
    }

    private fun requireMp3Header(input: InputStream) {
        val header = input.readNBytesCompat(4)
        require(header.size == 4) { "MP3 音频缺失或损坏" }
        val sync = header[0].toInt() and 0xFF
        val flags = header[1].toInt() and 0xFF
        val rate = header[2].toInt() and 0xFF
        require(sync == 0xFF && flags and 0xE0 == 0xE0 && flags and 6 != 0 && flags and 0x18 != 8 &&
            rate ushr 4 in 1..14 && (rate ushr 2) and 3 != 3) { "不是有效的 MP3 音频" }
    }

    private fun clearLegacyFields(
        file: File, audioStart: Int, title: Boolean, artist: Boolean, album: Boolean, year: Boolean,
    ) = RandomAccessFile(file, "rw").use { output ->
        // ID3v1 存在时只清理被编辑的字段，避免读取端在清空 ID3v2 后回退到旧值。
        val start = output.length() - 128
        if (start < audioStart + 4L) return@use
        output.seek(start)
        val tag = ByteArray(128)
        output.readFully(tag)
        if (String(tag, 0, 3, Charsets.US_ASCII) != "TAG") return@use
        if (title) tag.fill(0, 3, 33)
        if (artist) tag.fill(0, 33, 63)
        if (album) tag.fill(0, 63, 93)
        if (year) tag.fill(0, 93, 97)
        output.seek(start)
        output.write(tag)
    }

    private fun txxxPayload(description: String, value: String): ByteArray =
        java.io.ByteArrayOutputStream().apply {
            write(1) // UTF-16 with BOM
            write(0xFF)
            write(0xFE)
            write(description.toByteArray(Charsets.UTF_16LE))
            write(0)
            write(0)
            write(0xFF)
            write(0xFE)
            write(value.toByteArray(Charsets.UTF_16LE))
        }.toByteArray()

    private fun apicPayload(cover: ByteArray): ByteArray {
        val mime = embeddedCoverMime(cover)
        val out = java.io.ByteArrayOutputStream()
        out.write(0) // ISO-8859-1 编码（mime/描述均 ASCII）
        out.write(mime.toByteArray(Charsets.ISO_8859_1))
        out.write(0)
        out.write(3) // front cover
        out.write(0) // 空描述
        out.write(cover)
        return out.toByteArray()
    }

    private fun usltPayload(lyric: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(1) // UTF-16 带 BOM
        out.write("xxx".toByteArray(Charsets.US_ASCII)) // 语言
        out.write(0xFF)
        out.write(0xFE) // 内容描述：空
        out.write(0x00)
        out.write(0x00)
        out.write(0xFF)
        out.write(0xFE)
        out.write(lyric.toByteArray(Charsets.UTF_16LE))
        return out.toByteArray()
    }

    private fun buildTag(frames: List<Frame>, major: Int, minimumBytes: Int = 0): ByteArray {
        val body = java.io.ByteArrayOutputStream()
        frames.forEach { frame ->
            body.write(frame.id.toByteArray(Charsets.US_ASCII))
            body.write(if (major >= 4) syncSafe(frame.payload.size) else be32(frame.payload.size))
            body.write(frame.flags)
            body.write(frame.payload)
        }
        val content = body.toByteArray()
        val paddedSize = maxOf(content.size, minimumBytes - 10)
        require(paddedSize <= MAX_TAG_SIZE) { "ID3 标签过大，音频文件未修改" }
        return ByteArray(10 + paddedSize).apply {
            "ID3".toByteArray(Charsets.US_ASCII).copyInto(this)
            this[3] = major.toByte()
            syncSafe(paddedSize).copyInto(this, 6)
            content.copyInto(this, 10)
        }
    }

    private fun InputStream.readNBytesCompat(size: Int): ByteArray {
        if (size <= 0) return ByteArray(0)
        val output = java.io.ByteArrayOutputStream(size)
        val buffer = ByteArray(minOf(DEFAULT_BUFFER_SIZE, size))
        var remaining = size
        while (remaining > 0) {
            val read = read(buffer, 0, minOf(buffer.size, remaining))
            if (read <= 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
        return output.toByteArray()
    }

    private fun beInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun syncSafe(bytes: ByteArray, offset: Int): Int {
        require((offset until offset + 4).all { bytes[it] >= 0 }) { "ID3 标签长度无效，音频文件未修改" }
        return (bytes[offset].toInt() shl 21) or (bytes[offset + 1].toInt() shl 14) or
            (bytes[offset + 2].toInt() shl 7) or bytes[offset + 3].toInt()
    }

    private fun be32(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte(),
    )

    private fun syncSafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    private val ZERO_FLAGS = byteArrayOf(0, 0)
}

internal const val MAX_EMBEDDED_COVER_BYTES = 8 * 1024 * 1024

internal fun InputStream.readBoundedBytes(maxBytes: Int): ByteArray? {
    if (maxBytes <= 0) return null
    val output = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

private val DOWNLOAD_FILE_EXTENSIONS = setOf(
    ".flac",
    ".m4a",
    ".wav",
    ".ape",
    ".wma",
    ".dsf",
    ".ogg",
    ".aac",
    ".mp3",
)

internal fun distinctDownloadSongs(songs: List<OnlineSong>): List<OnlineSong> =
    songs.distinctBy(OnlineSong::audioUid)

/** 仅接受当前命名规则生成的单文件名，避免历史记录的其它命名格式误判。 */
internal fun matchesCurrentDownloadFileName(fileName: String?, baseName: String): Boolean {
    val name = fileName?.takeIf { it.isNotBlank() } ?: return false
    if (name.contains('/') || name.contains('\\')) return false
    val extensionStart = name.lastIndexOf('.')
    if (extensionStart <= 0 || name.substring(extensionStart).lowercase() !in DOWNLOAD_FILE_EXTENSIONS) return false
    val stem = name.substring(0, extensionStart)
    if (stem == baseName) return true
    val prefix = Regex.escape(baseName.take(70))
    return Regex("""$prefix \[(?:HR|SQ|HQ|MASTER|[0-9]+K|音质待识别)\](?: \([0-9]+\))?""").matches(stem)
}

internal fun isNonEmptyRegularFile(file: File): Boolean = file.isFile && file.length() > 0L

internal fun downloadQualityNote(preferred: String, actual: String, sourceQuality: String? = null): String = when {
    preferred == actual -> ""
    preferred == "master" && SourceResolver.verifiedSourceQuality(actual, sourceQuality) == "master" ->
        "（母带档 · 实际音质 $actual）"
    preferred == "master" -> "（母带档不可用，已使用 $actual）"
    SourceResolver.qualitySatisfies(preferred, actual) -> "（实际音质：$actual）"
    else -> "（$preferred 不可用，已使用 $actual）"
}

internal fun shouldLookupDownloadMetadata(completeCacheHit: Boolean, song: OnlineSong): Boolean =
    !completeCacheHit && (song.albumName.isBlank() || song.singer.isBlank())

/** 容量释放或并发设置变化时才唤醒排队任务，不为每首等待歌曲创建定时轮询。 */
internal class DynamicDownloadGate(private val limit: StateFlow<Int>) {
    private val active = MutableStateFlow(0)

    suspend fun acquire() {
        while (true) {
            val (count, _) = combine(active, limit) { count, ceiling -> count to ceiling.coerceIn(1, 4) }
                .first { (count, ceiling) -> count < ceiling }
            // 等待订阅完全结束后才占许可；CAS竞争失败重新订阅，避免合并0→1→0后丢失唤醒。
            if (count < limit.value.coerceIn(1, 4) && active.compareAndSet(count, count + 1)) return
        }
    }

    fun release() = active.update { count ->
        check(count > 0) { "下载并发许可重复释放" }
        count - 1
    }
}

internal fun detectAudioExtension(file: File): String? {
    val header = ByteArray(12)
    val count = try {
        file.inputStream().buffered().use { input ->
            input.skipId3Prefix()
            input.read(header)
        }
    } catch (_: java.io.EOFException) {
        return null
    }
    if (count < 3) return null
    fun ascii(start: Int, end: Int): String = header.copyOfRange(start, end).toString(Charsets.US_ASCII)
    return when {
        count >= 4 && ascii(0, 4) == "fLaC" -> ".flac"
        (header[0].toInt() and 0xff) == 0xff &&
            (header[1].toInt() and 0xe0) == 0xe0 &&
            (header[1].toInt() and 0x06) == 0 -> ".aac"
        (header[0].toInt() and 0xff) == 0xff && (header[1].toInt() and 0xe0) == 0xe0 -> ".mp3"
        count >= 12 && ascii(0, 4) == "RIFF" && ascii(8, 12) == "WAVE" -> ".wav"
        count >= 4 && ascii(0, 4) == "OggS" -> ".ogg"
        count >= 8 && ascii(4, 8) == "ftyp" -> ".m4a"
        count >= 4 && ascii(0, 4) == "MAC " -> ".ape"
        count >= 4 && ascii(0, 4) == "DSD " -> ".dsf"
        count >= 8 && header.copyOf(8).contentEquals(byteArrayOf(0x30, 0x26, 0xb2.toByte(), 0x75, 0x8e.toByte(), 0x66, 0xcf.toByte(), 0x11)) -> ".wma"
        else -> null
    }
}

internal fun copyWithProgress(
    input: InputStream,
    output: OutputStream,
    totalBytes: Long?,
    checkActive: () -> Unit = {},
    onProgress: (Int) -> Unit,
): Long {
    var copied = 0L
    var lastPercent = -1
    val buffer = ByteArray(AUDIO_TRANSFER_BUFFER_BYTES)
    while (true) {
        checkActive()
        val read = input.read(buffer)
        if (read < 0) break
        checkActive()
        output.write(buffer, 0, read)
        copied += read
        val total = totalBytes?.takeIf { it > 0L } ?: continue
        // 100% 由 DownloadCenter.done 在文件和下载记录均提交后发布。
        val percent = (copied * 100 / total).toInt().coerceAtMost(99)
        if (percent != lastPercent && percent > 0 && (percent % 2 == 0 || percent == 99)) {
            lastPercent = percent
            onProgress(percent)
        }
    }
    require(copied > 0L) { "下载失败：文件为空" }
    return copied
}

internal fun copyNonEmpty(input: InputStream, output: OutputStream): Long =
    input.copyTo(output, AUDIO_TRANSFER_BUFFER_BYTES).also { require(it > 0) { "下载失败：文件为空" } }
