package com.leyu.melora.playback.local

import com.leyu.melora.playback.sharedNetworkClient
import android.app.RecoverableSecurityException
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.activity.result.IntentSenderRequest
import androidx.core.net.toUri
import com.leyu.melora.playback.DownloadMetadataWriter
import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.LyricRepository
import com.leyu.melora.playback.LyricSourceMode
import com.leyu.melora.playback.replaceFile
import com.leyu.melora.playback.LyricParser
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.audioExtensionFromContentType
import com.leyu.melora.playback.recoverableOrNull
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.sha256Hex
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** 待系统确认的媒体文件标签写入。只暴露启动授权所需数据，写入内容继续封装在本地补全器中。 */
internal data class LocalTagWriteAuthorization(
    val id: Long,
    val songTitle: String,
    val request: IntentSenderRequest,
)

/**
 * 自动补全本地文件缺失信息，并承接手动编辑和歌词写入。
 * 物理标签等当前曲目离开播放器后再写，手动编辑成功后才更新曲库。
 */
object LocalTagFiller {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val pendingWrites = ConcurrentHashMap<String, PendingTagWrite>()
    // 从入队到授权、写盘结束都持有请求；取出 pendingWrites 后仍要防止歌词写入覆盖整份编辑。
    private val manualWrites = ConcurrentHashMap<String, PendingTagWrite>()
    private val authorizationDeclined = ConcurrentHashMap.newKeySet<String>()
    private val writeFailureNotified = ConcurrentHashMap.newKeySet<String>()
    private val authorizationLock = Any()
    private val _writeAuthorization = MutableStateFlow<LocalTagWriteAuthorization?>(null)
    internal val writeAuthorization: StateFlow<LocalTagWriteAuthorization?> = _writeAuthorization.asStateFlow()
    private var authorizationSequence = 0L
    private var awaitingAuthorization: PendingTagWrite? = null
    /** 自动匹配或后台写入失败后的冷却，避免每次播放都重复尝试。 */
    private val retryAfter = ConcurrentHashMap<String, Long>()
    private const val TAG = "LocalTagFiller"
    private const val RETRY_COOLDOWN_MS = 30 * 60 * 1000L  // 30 min
    private val client by lazy {
        sharedNetworkClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun consider(context: Context, track: UiTrack?, activeLocal: LocalSong? = null) {
        val app = context.applicationContext
        if (!MeloraSettings.localAutoFillInfo.value) {
            clearAutomaticRequests()
            scope.launch { flushPendingWrites(app, activeLocal?.id, manualOnly = true) }
            return
        }
        scope.launch { flushPendingWrites(app, activeLocal?.id) }
        if (track == null) return
        if (track.isBookChapter) return
        val local = activeLocal ?: return
        if (!shouldFillLocalInfo(local) || !canFill(local.id)) return
        val cooldown = retryAfter[local.id]
        if (cooldown != null && System.currentTimeMillis() < cooldown) return
        if (pendingWrites.containsKey(local.id) || !inFlight.add(local.id)) return
        scope.launch {
            try {
                fill(app, track.uid, local)
            } catch (error: IOException) {
                retryAfter[local.id] = System.currentTimeMillis() + RETRY_COOLDOWN_MS
                Log.e(TAG, "保存本地补全信息失败", error)
            } finally {
                inFlight.remove(local.id)
            }
        }
    }

    /** 编辑窗口打开时取得整文件摘要。写入延迟或经历系统授权后也不能覆盖同名的新文件。 */
    internal fun readRevision(context: Context, local: LocalSong): String {
        check(local.sameTagVersion(LocalMediaStore.find(local.id))) { "歌曲已变化，请刷新曲库" }
        checkStorageState(context, local)
        val revision = context.contentResolver.openInputStream(local.uri.toUri())?.use(::sha256)
            ?: error("无法读取音频文件")
        checkStorageState(context, local)
        return revision
    }

    internal fun requestMetadataWrite(context: Context, snapshot: LocalMetadataSnapshot, patch: LocalTagPatch): String {
        val song = snapshot.local
        require(song.cue == null && song.tagExtension() != null) { "不支持编辑此文件" }
        patch.validate()
        check(song.sameTagVersion(LocalMediaStore.find(song.id))) { "歌曲已变化，请重新编辑" }
        val request = PendingTagWrite(
            song, LocalInfoGaps(false, false, false, false, false), null, null,
            resolved = false, manual = true, edit = LocalMetadataEdit(snapshot.revision, patch),
        )
        synchronized(authorizationLock) {
            check(!hasManualWrite(song.id)) { "此文件已在等待写入，请稍后再试" }
            manualWrites[song.id] = request
            pendingWrites[song.id] = request
            authorizationDeclined.remove(song.id)
            writeFailureNotified.remove(song.id)
        }
        val app = context.applicationContext
        scope.launch { flushPendingWrites(app, currentLocalId()) }
        return if (isCurrentLocal(song)) "已排队，切歌或清空播放队列后写入歌曲信息" else "歌曲信息已排队，写入后会提示结果"
    }

    /** 显式歌词写入不查网络、不依赖自动补全开关；实际写盘仍复用授权与排他队列。 */
    fun requestLyricWrite(context: Context, track: UiTrack, lyric: PlayerLyric, song: LocalSong?): String {
        val embedded = EmbeddedLyrics.fromLines(lyric.lines)
        manualLyricWriteRejection(track.audioUid, lyric.uid, embedded, song)?.let { return it }
        val acceptedLyrics = checkNotNull(embedded)
        val acceptedSong = checkNotNull(song)
        val request = PendingTagWrite(
            local = acceptedSong,
            gaps = LocalInfoGaps(artist = false, album = false, cover = false, lyric = true, year = false),
            coverBytes = null,
            lyric = acceptedLyrics,
            resolved = false,
            manual = true,
        )
        synchronized(authorizationLock) {
            if (manualWrites[acceptedSong.id]?.edit != null) return "歌曲信息正在等待写入，请稍后再试"
            manualWrites[acceptedSong.id] = request
            pendingWrites[acceptedSong.id] = request
            authorizationDeclined.remove(acceptedSong.id)
            writeFailureNotified.remove(acceptedSong.id)
        }
        if (!isCurrentLocal(acceptedSong)) {
            val app = context.applicationContext
            scope.launch { flushPendingWrites(app, currentLocalId()) }
        }
        return if (isCurrentLocal(acceptedSong)) {
            "歌词写入已排队；切换曲目或清空播放队列后写入文件"
        } else {
            "歌词写入已排队；完成后会提示结果"
        }
    }

    private fun clearAutomaticRequests() {
        pendingWrites.entries.removeIf { !it.value.manual }
        authorizationDeclined.removeIf { !hasManualWrite(it) }
        writeFailureNotified.removeIf { !hasManualWrite(it) }
        synchronized(authorizationLock) {
            if (awaitingAuthorization?.manual != true) {
                awaitingAuthorization = null
                _writeAuthorization.value = null
            }
        }
    }

    private suspend fun fill(context: Context, trackUid: String, original: LocalSong) {
        val local = LocalMediaStore.find(original.id)?.takeIf(original::sameTagVersion) ?: return
        if (!canFill(local.id) || !shouldFillLocalInfo(local)) return
        val existingCover = LocalTagReader.bestCoverUri(context, LocalPlaybackFile(local.uri, local))
        val existingLyric = LocalTagReader.embeddedLyrics(context, local.uri)
        val hasLyrics = existingLyric?.isBlank == false || readSidecarLyrics(context, LocalPlaybackFile(local.uri, local)) != null
        val gaps = localInfoGaps(local, existingCover != null, hasLyrics)
        if (!gaps.any) {
            val complete = local.copy(coverUri = existingCover, infoFilled = true)
            if (LocalMediaStore.updateMetadata(local, complete) != null && existingCover != null) {
                PlaybackController.publishFilledArtwork(trackUid, local, existingCover)
            }
            return
        }
        val matched = try {
            SourceResolver.matchOnline(context, local.toOnlineSong(), background = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (!canFill(local.id)) return
        if (matched == null) {
            retryAfter[local.id] = System.currentTimeMillis() + RETRY_COOLDOWN_MS
            // 在线匹配失败仍保留已提取的内嵌封面
            if (existingCover != null && local.coverUri.isNullOrBlank()) {
                val patched = local.copy(coverUri = existingCover)
                if (LocalMediaStore.updateMetadata(local, patched) != null) {
                    PlaybackController.publishFilledArtwork(trackUid, local, existingCover)
                }
            }
            return
        }

        val coverBytes = if (gaps.cover) recoverableOrNull { fetchCover(context, matched) } else null
        val lyric = if (gaps.lyric) {
            recoverableOrNull {
                SourceResolver.lyric(context, matched, background = true)?.let { source ->
                    EmbeddedLyrics.fromLines(
                        LyricParser.parse(
                            raw = source.lyric,
                            translation = source.tlyric,
                            romanization = source.rlyric,
                            wordByWord = source.lxlyric,
                        ),
                    )
                }
            }?.takeUnless { it.isBlank }
        } else {
            existingLyric
        }
        if (!canFill(local.id)) return
        val coverUri = when {
            existingCover != null -> existingCover
            coverBytes != null -> LocalTagReader.cacheCover(context, local, coverBytes)
            else -> null
        }
        val enriched = mergeLocalInfo(local, matched, coverUri)
        val remaining = localInfoGaps(
            song = enriched,
            hasCover = coverUri != null,
            hasLyric = hasLyrics || lyric?.isBlank == false,
        )
        val resolved = !remaining.unresolvedRequired
        val writeFile = remaining != gaps && local.tagExtension()?.let(DownloadMetadataWriter::supportsMetadata) == true
        val updated = LocalMediaStore.updateMetadata(local, enriched.copy(infoFilled = resolved && !writeFile)) ?: return
        coverUri?.let { PlaybackController.publishFilledArtwork(trackUid, local, it) }
        if (!writeFile) {
            if (!resolved) retryAfter[local.id] = System.currentTimeMillis() + RETRY_COOLDOWN_MS
            return
        }
        val request = PendingTagWrite(updated, gaps, coverBytes, lyric, resolved)
        if (isCurrentLocal(updated)) {
            enqueuePendingWrite(request)
            return
        }
        handleWriteOutcome(context, request, writeTagsNow(context, request))
    }

    /** Activity 的系统授权回调：授权只代表可以重试，只有第二次物理写入成功才更新索引。 */
    internal fun onWriteAuthorizationResult(context: Context, granted: Boolean) {
        val request = synchronized(authorizationLock) {
            val current = awaitingAuthorization
            awaitingAuthorization = null
            _writeAuthorization.value = null
            current
        } ?: return
        val app = context.applicationContext
        scope.launch {
            if (!granted) {
                val newerManual = synchronized(authorizationLock) {
                    val newer = pendingWrites[request.local.id]?.let { it.manual && it !== request } == true
                    if (newer) authorizationDeclined.remove(request.local.id)
                    else authorizationDeclined += request.local.id
                    pendingWrites.remove(request.local.id, request)
                    newer
                }
                finishManualWrite(request)
                val message = when {
                    newerManual -> "系统未授权此前的写入；《${request.local.title}》较新的写入请求仍排队，需单独授权"
                    request.manual -> "系统未授权，未写入《${request.local.title}》${request.description}"
                    else -> "系统未授权，未写入《${request.local.title}》音乐文件"
                }
                PlaybackController.postMessage(app, message)
                flushPendingWrites(app, currentLocalId())
                return@launch
            }
            if (!request.manual && !MeloraSettings.localAutoFillInfo.value) {
                pendingWrites.remove(request.local.id, request)
                PlaybackController.postMessage(app, "自动补全已关闭，未写入《${request.local.title}》文件")
                flushPendingWrites(app, currentLocalId())
                return@launch
            }
            handleWriteOutcome(app, request, writeTagsNow(app, request, allowAuthorization = false))
            flushPendingWrites(app, currentLocalId())
        }
    }

    private suspend fun flushPendingWrites(
        context: Context,
        activeLocalId: String?,
        manualOnly: Boolean = false,
    ) {
        pendingWrites.entries.toList().sortedBy { !it.value.manual }.forEach { (id, request) ->
            if ((manualOnly && !request.manual) || id == activeLocalId || isCurrentLocal(request.local)) return@forEach
            if (!pendingWrites.remove(id, request)) return@forEach
            try {
                handleWriteOutcome(context, request, writeTagsNow(context, request))
            } catch (cancelled: CancellationException) {
                if (cancelled.suppressed.none { it is ContentUriRestoreFailure }) {
                    enqueuePendingWrite(request)
                } else if (request.manual) {
                    finishManualWrite(request)
                }
                throw cancelled
            }
        }
    }

    private suspend fun handleWriteOutcome(context: Context, request: PendingTagWrite, outcome: TagWriteOutcome) {
        when (outcome) {
            is TagWriteOutcome.Written -> {
                authorizationDeclined.remove(request.local.id)
                writeFailureNotified.remove(request.local.id)
                pendingWrites.remove(request.local.id, request)
                try {
                    // 文件标签已经写好，只重试索引提交。
                    val edit = request.edit
                    val written = if (edit != null) {
                        val patch = edit.patch
                        val song = outcome.song.copy(
                            title = patch.title ?: request.local.title,
                            durationMs = request.local.durationMs.takeIf { it > 0 } ?: outcome.song.durationMs,
                            artist = patch.artist ?: request.local.artist,
                            album = patch.album ?: request.local.album,
                            year = patch.year ?: request.local.year,
                            tagEditId = edit.revision.take(16),
                        )
                        if (patch.cover == null) song else song.copy(coverUri = LocalTagReader.cacheCover(context, song, patch.cover))
                    } else outcome.song.copy(infoFilled = request.resolved || outcome.song.infoFilled)
                    val saved = LocalMediaStore.updateMetadata(request.local, written)
                    if (edit != null && saved != null) {
                        PlaybackController.refreshEditedSong(saved)
                        if (edit.patch.lyrics != null) LyricRepository.chooseSource(context, saved.localUid(), LyricSourceMode.Auto)
                    }
                    if (request.manual) {
                        val suffix = if (saved == null) "，请重新扫描曲库" else ""
                        PlaybackController.postMessage(context, "《${written.title}》${request.description}已写入本地文件$suffix")
                    }
                    Log.i(TAG, "标签写入成功: ${request.local.id} ${request.local.title}")
                } catch (error: IOException) {
                    retryAfter[request.local.id] = System.currentTimeMillis() + RETRY_COOLDOWN_MS
                    Log.e(TAG, "媒体标签已写入，保存本地索引失败", error)
                    if (request.manual) {
                        PlaybackController.postMessage(context, "《${request.local.title}》${request.description}已写入文件，重新扫描可更新索引")
                    }
                } finally {
                    if (request.manual) finishManualWrite(request)
                }
            }
            TagWriteOutcome.Deferred -> enqueuePendingWrite(request)
            is TagWriteOutcome.NeedsAuthorization -> {
                if (!requestWriteAuthorization(context, request, outcome.error)) {
                    notifyWriteFailure(context, request, outcome.error, outcome.backup)
                }
            }
            is TagWriteOutcome.Failed -> notifyWriteFailure(context, request, outcome.error, outcome.backup)
        }
    }

    private fun canFill(id: String): Boolean = MeloraSettings.localAutoFillInfo.value &&
        !hasManualWrite(id) && id !in authorizationDeclined

    private fun shouldDeferWrite(request: PendingTagWrite): Boolean {
        val queued = pendingWrites[request.local.id]
        return isCurrentLocal(request.local) || shouldDeferTagWriteForQueuedManual(
            request.manual, queued?.manual == true, queued === request,
        ) || hasOtherAuthorization(request.local.id, request) || (!request.manual && !canFill(request.local.id))
    }

    private suspend fun writeTagsNow(
        context: Context,
        request: PendingTagWrite,
        allowAuthorization: Boolean = true,
    ): TagWriteOutcome = try {
        if (shouldDeferWrite(request)) TagWriteOutcome.Deferred else {
            val local = LocalMediaStore.find(request.local.id)
            check(request.local.sameTagVersion(local)) { "本地文件已删除或发生变化，请重新读取后再写入" }
            requireNotNull(local)
            val extension = requireNotNull(request.extension) { "不支持的音频容器" }
            val uri = local.uri.toUri()
            LocalMediaIoCoordinator.withWrite(context, uri) {
                if (shouldDeferWrite(request)) TagWriteOutcome.Deferred else {
                    check(request.local.sameTagVersion(LocalMediaStore.find(local.id))) {
                        "本地文件已删除或发生变化，请重新读取后再写入"
                    }
                    when (uri.scheme) {
                        "file" -> {
                            checkStorageState(context, local)
                            val file = uri.path?.let(::File)?.takeIf { it.isFile && it.canWrite() }
                                ?: error("文件不存在或不可写")
                            if (request.edit == null) writeMetadata(file, extension, local, request)
                            else {
                                val staged = File.createTempFile(".melora-", extension, file.parentFile)
                                try {
                                    file.inputStream().use { input -> staged.outputStream().use { input.copyTo(it) } }
                                    writeMetadata(staged, extension, local, request)
                                    checkStorageState(context, local)
                                    if (file.inputStream().use(::sha256) != request.edit.revision) throw ChangedTagFile()
                                    replaceFile(staged, file, requireAtomicMove = true)
                                } finally { staged.delete() }
                            }
                            TagWriteOutcome.Written(refreshStorageState(context, local))
                        }
                        "content" -> writeContentTags(context, local, uri, extension, request, allowAuthorization)
                        else -> TagWriteOutcome.Failed(IllegalArgumentException("不支持的媒体 URI: ${uri.scheme}"))
                    }
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        TagWriteOutcome.Failed(error)
    }

    private fun writeContentTags(
        context: Context,
        local: LocalSong,
        uri: Uri,
        extension: String,
        request: PendingTagWrite,
        allowAuthorization: Boolean,
    ): TagWriteOutcome {
        val root = File(context.filesDir, "local-tag-writes")
        val readTarget = { target: String ->
            context.contentResolver.openInputStream(target.toUri()) ?: error("无法读取媒体文件")
        }
        val writeTarget = { target: String ->
            context.contentResolver.openOutputStream(target.toUri(), "rwt") ?: error("无法打开媒体文件写入流")
        }
        var writtenVersion: StorageVersion? = null
        val transaction = try {
            // 上次恢复未获授权时保留原件；同一 URI 再次写入前必须先恢复，不能备份损坏文件。
            ContentTagWrite.recover(root, uri.toString(), onRestored = { target, original ->
                recordRestoredVersion(context, target, original)
            }, readTarget = readTarget, writeTarget = writeTarget)
            checkStorageState(context, local)
            root.mkdirs()
            ContentTagWrite(Files.createTempDirectory(root.toPath(), "write-").toFile(),
                onRestored = { target, original -> recordRestoredVersion(context, target, original) },
                onWritten = { target, rewritten ->
                    if (request.edit != null) {
                        check(readTarget(target).use(::sha256) == rewritten.inputStream().use(::sha256)) {
                            "写入后文件校验失败"
                        }
                    }
                    val actual = storageVersion(context, target.toUri())
                    if (actual.modifiedAt == null && local.modifiedAt > 0L) {
                        recordRestoredVersion(context, target, rewritten, actual)
                    } else restoredVersionFile(context, target).delete()
                    writtenVersion = actual
                })
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (error is SecurityException && allowAuthorization) return TagWriteOutcome.NeedsAuthorization(error)
            return TagWriteOutcome.Failed(error)
        }
        try {
            readTarget(uri.toString()).use { input ->
                transaction.original.outputStream().use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            transaction.original.copyTo(transaction.rewritten)
            writeMetadata(transaction.rewritten, extension, local, request)
            transaction.overwrite(uri.toString(), { readTarget(uri.toString()) }) { writeTarget(uri.toString()) }
            val actual = checkNotNull(writtenVersion)
            return TagWriteOutcome.Written(local.copy(sizeBytes = actual.sizeBytes ?: local.sizeBytes,
                modifiedAt = actual.modifiedAt ?: local.modifiedAt))
        } catch (error: Throwable) {
            if (error is CancellationException) {
                if (transaction.pending) PlaybackController.postMessage(context,
                    "本地标签写入取消且原文件恢复失败；原始备份保留在 ${transaction.original.absolutePath}")
                throw error
            }
            val backup = transaction.original.takeIf { transaction.pending }
            return if (error is SecurityException && allowAuthorization) TagWriteOutcome.NeedsAuthorization(error, backup)
            else TagWriteOutcome.Failed(error, backup)
        } finally {
            transaction.close()
        }
    }

    /** 只在 IO 启动屏障内执行；无未完成事务时不读取任何音频。 */
    internal fun recoverInterruptedWrites(context: Context) {
        val root = File(context.filesDir, "local-tag-writes")
        root.listFiles()?.filter(File::isDirectory)?.forEach { directory ->
            try {
                ContentTagWrite(directory, onRestored = { target, original ->
                    recordRestoredVersion(context, target, original)
                }).use { transaction ->
                    transaction.recover(
                        readTarget = { context.contentResolver.openInputStream(it.toUri()) ?: error("无法读取媒体文件") },
                        writeTarget = { context.contentResolver.openOutputStream(it.toUri(), "rwt") ?: error("无法恢复媒体文件") },
                    )
                }
            } catch (error: Exception) {
                // 失效的 SAF 授权不能封锁整个应用，更不能删除唯一原件。
                Log.e(TAG, "标签恢复待重试，原始文件保留在 ${directory.absolutePath}", error)
            }
        }
    }

    private fun writeMetadata(
        file: File,
        extension: String,
        local: LocalSong,
        request: PendingTagWrite,
    ) {
        request.edit?.let {
            if (file.inputStream().use(::sha256) != it.revision) throw ChangedTagFile()
            patchLocalTags(file, extension, it.patch)
            return
        }
        DownloadMetadataWriter.write(
            file = file,
            extension = extension,
            title = "",
            artist = if (request.gaps.artist) local.artist else "",
            album = if (request.gaps.album) local.album else "",
            // null 表示不修改；不要把已有内容解码后重写，否则会丢失 APIC 类型/描述及其他原始帧。
            cover = if (request.gaps.cover) request.coverBytes else null,
            lyric = if (request.gaps.lyric) request.lyric else null,
            year = local.year.takeIf { request.gaps.year && it in 1900..2100 },
        )
    }

    private fun requestWriteAuthorization(
        context: Context,
        request: PendingTagWrite,
        error: SecurityException,
    ): Boolean {
        if (!request.manual && hasManualWrite(request.local.id)) {
            enqueuePendingWrite(request)
            return true
        }
        val queuedManual = pendingWrites[request.local.id]?.takeIf { it.manual }
        if (shouldDeferTagWriteForQueuedManual(
                requestIsManual = request.manual,
                queuedIsManual = queuedManual?.manual == true,
                sameRequest = queuedManual === request,
            )
        ) {
            enqueuePendingWrite(request)
            return true
        }
        var created: LocalTagWriteAuthorization? = null
        synchronized(authorizationLock) {
            if (request.local.id in authorizationDeclined) return false
            if (awaitingAuthorization != null) {
                enqueuePendingWrite(request)
                return@synchronized
            }
            val intent = createWriteAuthorization(context, request.local.uri, error) ?: return false
            awaitingAuthorization = request
            created = LocalTagWriteAuthorization(
                id = ++authorizationSequence,
                songTitle = request.local.title,
                request = intent,
            )
            _writeAuthorization.value = created
        }
        if (created == null) return true // 已有系统授权流程，当前请求留在队列中。
        Log.i(TAG, "等待媒体写入授权: ${request.local.id} ${request.local.title}")
        val target = if (request.manual) request.description else "封面和歌词"
        PlaybackController.postMessage(context, "需要系统授权才能写入《${request.local.title}》的$target")
        return true
    }

    private fun createWriteAuthorization(
        context: Context,
        uriValue: String,
        error: SecurityException,
    ): IntentSenderRequest? {
        val uri = uriValue.toUri().takeIf { it.scheme == "content" } ?: return null
        val sender = runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> MediaStore.createWriteRequest(
                    context.contentResolver,
                    listOf(uri),
                ).intentSender
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    (error as? RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
                else -> null
            }
        }.getOrNull() ?: return null
        return IntentSenderRequest.Builder(sender).build()
    }

    private suspend fun notifyWriteFailure(
        context: Context,
        request: PendingTagWrite,
        error: Throwable,
        backup: File? = null,
    ) {
        pendingWrites.remove(request.local.id, request)
        if (request.manual) finishManualWrite(request)
        Log.e(TAG, "标签写入失败: ${request.local.id} ${request.local.title}", error)
        val message = when {
            error is ContentUriRestoreConflict ->
                "《${request.local.title}》文件已变化，备份保留在 ${error.backup.absolutePath}"
            backup != null -> "《${request.local.title}》写入失败且原文件恢复失败；备份保留在 ${backup.absolutePath}"
            request.edit != null -> when (error) {
                is SecurityException -> "未获得文件写入权限，请检查音乐目录读写授权"
                is IllegalArgumentException, is IllegalStateException -> "未写入：${error.message.orEmpty().take(90)}"
                else -> "歌曲信息写入失败，请检查文件和可用空间"
            }
            request.manual -> "《${request.local.title}》歌词写入失败，未确认写入"
            else -> {
                if (error !is ChangedTagFile || !LocalMediaScanner.refreshChangedMediaStoreSong(context, request.local)) {
                    retryAfter[request.local.id] = System.currentTimeMillis() + RETRY_COOLDOWN_MS
                }
                return
            }
        }
        if (writeFailureNotified.add(request.local.id)) PlaybackController.postMessage(context, message)
    }

    private fun hasManualWrite(id: String): Boolean =
        manualWrites.containsKey(id) || pendingWrites[id]?.manual == true

    private fun hasOtherAuthorization(id: String, request: PendingTagWrite): Boolean =
        synchronized(authorizationLock) {
            awaitingAuthorization?.let { it.local.id == id && it !== request } == true
        }

    private fun finishManualWrite(request: PendingTagWrite) {
        manualWrites.computeIfPresent(request.local.id) { _, latest -> latest.takeUnless { it === request } }
    }

    private fun currentLocalId(): String? = PlaybackController.state.value.localPlaybackFile?.song?.id

    private fun checkStorageState(context: Context, song: LocalSong) {
        val actual = storageVersion(context, song.uri.toUri())
        val receiptFile = restoredVersionFile(context, song.uri)
        val restored = readRestoredVersion(receiptFile, song.uri)
        // 只信任本应用成功恢复后持久化的精确版本，不豁免后续外部替换。
        val ownRestore = when {
            actual.modifiedAt != null && actual == restored?.storage -> true
            // 恢复时 Provider 可能暂不提供 mtime：只在原始内容散列相同且读取期间版本稳定时协调新版本。
            restored?.storage?.modifiedAt == null && restored?.sha256 != null && actual.modifiedAt != null -> {
                val matches = context.contentResolver.openInputStream(song.uri.toUri())?.use { sha256(it) } == restored.sha256
                if (matches && storageVersion(context, song.uri.toUri()) == actual) {
                    writeRestoredVersion(receiptFile, song.uri, RestoredVersion(actual))
                    true
                } else false
            }
            else -> false
        }
        val previous = restored?.storage
        if (!ownRestore && previous != null &&
            ((actual.sizeBytes != null && previous.sizeBytes != null && actual.sizeBytes != previous.sizeBytes) ||
                (actual.modifiedAt != null && actual.modifiedAt != previous.modifiedAt))) receiptFile.delete()
        // 旧索引的 0 和 Provider 的 null 均表示未知；真实零长度仍必须拒绝旧请求。
        val sizeChanged = song.sizeBytes > 0L && actual.sizeBytes != null && song.sizeBytes != actual.sizeBytes
        val timeChanged = song.modifiedAt > 0L && actual.modifiedAt != null && song.modifiedAt != actual.modifiedAt && !ownRestore
        if (sizeChanged || timeChanged) throw ChangedTagFile()
    }

    private fun refreshStorageState(context: Context, song: LocalSong): LocalSong {
        val actual = storageVersion(context, song.uri.toUri())
        return song.copy(sizeBytes = actual.sizeBytes ?: song.sizeBytes, modifiedAt = actual.modifiedAt ?: song.modifiedAt)
    }

    private class ChangedTagFile : IllegalStateException("本地文件已变化，请重新读取后再写入")

    private data class StorageVersion(val sizeBytes: Long? = null, val modifiedAt: Long? = null)
    private data class RestoredVersion(val storage: StorageVersion, val sha256: String? = null)

    private fun storageVersion(context: Context, uri: Uri): StorageVersion {
        val file = writableFile(uri.toString())
        if (file != null) {
            return StorageVersion(
                sizeBytes = file.length(),
                modifiedAt = file.lastModified().takeIf { it > 0L },
            )
        }
        val media = uri.authority == MediaStore.AUTHORITY
        val columns = if (media) arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
            else arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        val result = runCatching {
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use StorageVersion()
                fun value(column: String): Long? = cursor.getColumnIndex(column).takeIf { it >= 0 }
                    ?.takeUnless(cursor::isNull)?.let(cursor::getLong)
                StorageVersion(sizeBytes = value(columns[0])?.takeIf { it >= 0L },
                    modifiedAt = value(columns[1])?.takeIf { it > 0L }?.let { if (media) it * 1000L else it })
            } ?: StorageVersion()
        }
        return if (media) result.getOrThrow() else result.getOrDefault(StorageVersion())
    }

    private fun restoredVersionFile(context: Context, uri: String): File =
        File(context.filesDir, "local-tag-writes/restored-${uri.sha256Hex()}.json")

    private fun readRestoredVersion(file: File, uri: String): RestoredVersion? = runCatching {
        val json = JSONObject(file.readText())
        if (json.optString("uri") != uri) return@runCatching null
        val modifiedAt = json.optLong("modifiedAt").takeIf { it > 0L }
        val hash = json.optString("sha256").takeIf { it.matches(Regex("[0-9a-f]{64}")) }
        if (modifiedAt == null && hash == null) return@runCatching null
        RestoredVersion(StorageVersion(json.optLong("sizeBytes", -1L).takeIf { it >= 0L }, modifiedAt), hash)
    }.getOrNull()

    /** 恢复流成功关闭后、撤销 pending 前落盘，跨进程保留恢复造成的 mtime 变更凭据。 */
    private fun recordRestoredVersion(
        context: Context,
        uri: String,
        source: File,
        actual: StorageVersion = storageVersion(context, uri.toUri()),
    ) {
        val receipt = restoredVersionFile(context, uri)
        val hash = if (actual.modifiedAt == null) source.inputStream().use { sha256(it) } else null
        writeRestoredVersion(receipt, uri, RestoredVersion(actual, hash))
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun writeRestoredVersion(receipt: File, uri: String, version: RestoredVersion) {
        receipt.parentFile?.mkdirs()
        val ready = File(receipt.path + ".tmp")
        try {
            ready.outputStream().use { output ->
                output.write(JSONObject().put("uri", uri).put("sizeBytes", version.storage.sizeBytes ?: JSONObject.NULL)
                    .put("modifiedAt", version.storage.modifiedAt ?: JSONObject.NULL)
                    .put("sha256", version.sha256 ?: JSONObject.NULL).toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(ready.toPath(), receipt.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { ready.delete() }
    }

    private suspend fun fetchCover(context: Context, song: OnlineSong): ByteArray? {
        val url = CoverLoader.resolve(context, song) ?: return null
        return CoverLoader.fetchBytes(url, client)
    }

    private fun isCurrentLocal(local: LocalSong): Boolean =
        PlaybackController.state.value.localPlaybackFile?.let { it.song?.id == local.id || it.uri == local.uri } == true

    private fun writableFile(uri: String): File? {
        val parsed = uri.toUri()
        return parsed.takeIf { it.scheme == "file" }
            ?.path
            ?.let(::File)
            ?.takeIf { it.isFile && it.canWrite() }
    }

    private sealed interface TagWriteOutcome {
        data class Written(val song: LocalSong) : TagWriteOutcome
        data object Deferred : TagWriteOutcome
        data class NeedsAuthorization(val error: SecurityException, val backup: File? = null) : TagWriteOutcome
        data class Failed(val error: Throwable, val backup: File? = null) : TagWriteOutcome
    }

    private fun enqueuePendingWrite(request: PendingTagWrite) {
        val id = request.local.id
        if (!request.manual && !canFill(id)) return
        pendingWrites.compute(id) { _, current ->
            when {
                request.manual && current?.manual == true && current !== request -> current
                request.manual -> request
                current?.manual == true || manualWrites.containsKey(id) -> current
                else -> request
            }
        }
    }

    private data class PendingTagWrite(
        val local: LocalSong,
        val gaps: LocalInfoGaps,
        val coverBytes: ByteArray?,
        val lyric: EmbeddedLyrics?,
        val resolved: Boolean,
        val manual: Boolean = false,
        val edit: LocalMetadataEdit? = null,
    ) {
        val description get() = if (edit != null) "歌曲信息" else "歌词"
        val extension = local.tagExtension()
    }
}


internal fun shouldDeferTagWriteForQueuedManual(
    requestIsManual: Boolean,
    queuedIsManual: Boolean,
    sameRequest: Boolean,
): Boolean = queuedIsManual && (!requestIsManual || !sameRequest)

/** 保存原件和写入内容，用实际字节判断目标是否仍属于本次事务。 */
internal class ContentTagWrite(
    private val directory: File,
    private val onRestored: (String, File) -> Unit = { _, _ -> },
    private val onWritten: (String, File) -> Unit = { _, _ -> },
) : Closeable {
    val original = File(directory, "original")
    val rewritten = File(directory, "rewritten")
    private val journal = File(directory, "pending")
    private val conflict = File(directory, "conflict")
    val pending: Boolean get() = journal.exists()

    fun overwrite(uri: String, readTarget: () -> InputStream, writeTarget: () -> OutputStream) {
        // 重启时必须还能识别写入中断前已复制的所有内容。
        if (!rewritten.isFile) throw IOException("缺少待写入的媒体文件")
        java.io.RandomAccessFile(rewritten, "rw").use { it.fd.sync() }
        val ready = File(directory, "ready")
        ready.outputStream().use { output ->
            output.write(uri.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        // 编辑临时副本期间，外部应用仍可在同一 URI 下替换音频。
        if (targetVersion(readTarget, editedFile = null) != TargetVersion.ORIGINAL) preserveConflict(ready)
        Files.move(ready.toPath(), journal.toPath(), StandardCopyOption.ATOMIC_MOVE)
        val output = try {
            writeTarget()
        } catch (error: Throwable) {
            // 提供器可能在返回写流前截断文件。只有确认字节未变化才能撤销恢复日志。
            if (error is Exception && error !is CancellationException &&
                runCatching { targetVersion(readTarget, editedFile = null) == TargetVersion.ORIGINAL }.getOrDefault(false)
            ) {
                try { Files.delete(journal.toPath()) } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            }
            throw error
        }
        try {
            output.use { target -> rewritten.inputStream().use { it.copyTo(target) } }
            // 版本凭据与文件同属一次提交；发布失败仍沿统一恢复路径回滚原件。
            onWritten(uri, rewritten)
            Files.delete(journal.toPath())
        } catch (error: Throwable) {
            try {
                recover({ readTarget() }) { writeTarget() }
            } catch (restore: Throwable) {
                error.addSuppressed(ContentUriRestoreFailure(original, restore))
            }
            throw error
        }
    }

    fun recover(readTarget: (String) -> InputStream, writeTarget: (String) -> OutputStream) {
        if (!pending) return
        val uri = journal.readText()
        when (targetVersion({ readTarget(uri) })) {
            TargetVersion.ORIGINAL -> Unit
            TargetVersion.INTERRUPTED -> original.inputStream().use { input ->
                writeTarget(uri).use { target -> input.copyTo(target) }
            }
            TargetVersion.CHANGED -> preserveConflict(journal)
        }
        onRestored(uri, original)
        Files.delete(journal.toPath())
    }

    override fun close() {
        if (!pending && !conflict.exists()) directory.deleteRecursively()
    }

    private fun preserveConflict(marker: File): Nothing {
        Files.move(marker.toPath(), conflict.toPath(), StandardCopyOption.ATOMIC_MOVE)
        rewritten.delete()
        throw ContentUriRestoreConflict(original)
    }

    private enum class TargetVersion { ORIGINAL, INTERRUPTED, CHANGED }

    private fun targetVersion(readTarget: () -> InputStream, editedFile: File? = rewritten): TargetVersion =
        DataInputStream(original.inputStream().buffered()).use { before ->
            val edited = editedFile?.takeIf(File::isFile)?.let { DataInputStream(it.inputStream().buffered()) }
            edited.use { after ->
                readTarget().use { current ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    val expected = ByteArray(buffer.size)
                    var matchesOriginal = true
                    var matchesEdited = after != null
                    while (matchesOriginal || matchesEdited) {
                        val count = current.read(buffer)
                        if (count < 0) {
                            return if (matchesOriginal && before.read() == -1) TargetVersion.ORIGINAL
                            else TargetVersion.INTERRUPTED
                        }
                        matchesOriginal = matchesOriginal && before.matches(buffer, expected, count)
                        matchesEdited = matchesEdited && checkNotNull(after).matches(buffer, expected, count)
                    }
                    TargetVersion.CHANGED
                }
            }
        }

    // 部分新文件和恢复中断后的原件前缀都可以继续回滚。没有临时副本的旧事务仍可恢复空文件或原件前缀。
    private fun DataInputStream.matches(actual: ByteArray, scratch: ByteArray, count: Int): Boolean = try {
        readFully(scratch, 0, count)
        (0 until count).all { actual[it] == scratch[it] }
    } catch (_: EOFException) { false }

    companion object {
        fun recover(
            root: File, uri: String, onRestored: (String, File) -> Unit,
            readTarget: (String) -> InputStream, writeTarget: (String) -> OutputStream,
        ) {
            root.listFiles()?.filter(File::isDirectory)?.forEach { directory ->
                val transaction = ContentTagWrite(directory, onRestored)
                if (transaction.pending && transaction.journal.readText() == uri) {
                    transaction.use { it.recover(readTarget, writeTarget) }
                }
            }
        }
    }
}

internal class ContentUriRestoreFailure(val backup: File, cause: Throwable) :
    IOException("Unable to restore content URI; original backup retained at ${backup.absolutePath}", cause)

private class ContentUriRestoreConflict(val backup: File) :
    IOException("本地文件已变化，原始备份保留在 ${backup.absolutePath}")

internal fun manualLyricWriteRejection(
    trackUid: String,
    lyricUid: String,
    lyric: EmbeddedLyrics?,
    local: LocalSong?,
): String? = when {
    trackUid != lyricUid -> "歌词与当前歌曲不匹配，未写入"
    lyric == null || lyric.isBlank -> "没有可写入的歌词"
    local == null -> "请先将歌曲加入本地曲库"
    local.cue != null -> "CUE 分轨共用音频文件，无法单独写入歌词"
    local.tagExtension() == null -> "此文件暂不支持写入歌词"
    else -> null
}

internal fun shouldFillLocalInfo(song: LocalSong): Boolean =
    song.cue == null && song.tagEditId == null && (!song.infoFilled || song.coverUri.isNullOrBlank())

internal data class LocalInfoGaps(
    val artist: Boolean,
    val album: Boolean,
    val cover: Boolean,
    val lyric: Boolean,
    val year: Boolean,
) {
    val any: Boolean get() = artist || album || cover || lyric || year
    val unresolvedRequired: Boolean get() = artist || album || cover || lyric
}

internal fun localInfoGaps(song: LocalSong, hasCover: Boolean, hasLyric: Boolean) = LocalInfoGaps(
    artist = song.artist.isBlank(),
    album = song.album.isBlank(),
    cover = !hasCover,
    lyric = !hasLyric,
    year = song.year !in 1900..2100,
)

internal fun mergeLocalInfo(local: LocalSong, online: OnlineSong, coverUri: String?): LocalSong = local.copy(
    artist = local.artist.ifBlank { online.singer },
    album = local.album.ifBlank { online.albumName },
    year = local.year.takeIf { it in 1900..2100 } ?: online.year ?: 0,
    coverUri = local.coverUri ?: coverUri,
)

internal fun LocalSong.tagExtension(): String? {
    if (cue != null) return null
    return tagExtension(probedDocumentName ?: uri.substringBefore('?').substringBefore('#'), mimeType)
}

internal fun tagExtension(name: String, mimeType: String): String? {
    return when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "m4a", "mp4" -> ".m4a"
        "ogg", "opus" -> ".ogg"
        "mp3" -> ".mp3"
        "flac" -> ".flac"
        "wav", "wave" -> ".wav"
        "ape" -> ".ape"
        "wma" -> ".wma"
        "dsf" -> ".dsf"
        "aac", "webm", "mka", "dff" -> null
        else -> when (val mime = mimeType.lowercase(Locale.ROOT)) {
            "audio/vorbis", "audio/opus" -> ".ogg"
            "audio/alac", "audio/mp4a-latm" -> ".m4a"
            else -> audioExtensionFromContentType(mime)?.takeIf(DownloadMetadataWriter::supportsLyrics)
        }
    }
}
