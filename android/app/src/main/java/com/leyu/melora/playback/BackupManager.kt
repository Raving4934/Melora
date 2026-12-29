package com.leyu.melora.playback

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.leyu.melora.playback.local.LocalMediaScanTasks
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

internal data class LocalScanSettings(
    val mediaStore: Boolean = MeloraSettings.localUseMediaStore.value,
    val folders: List<String> = MeloraSettings.localFolders.value,
    val excludeShort: Boolean = MeloraSettings.localExcludeShort.value,
    val excludeSmall: Boolean = MeloraSettings.localExcludeSmall.value,
)

/** 整包备份：字段预验证→暂存原始快照→可恢复提交；不复制媒体文件或迁移系统授权。 */
object BackupManager {
    private val operations = Mutex()
    private const val RECOVERY_PREFIX = "backup-export-recovery-"
    val hasExportRecovery = MutableStateFlow(false)

    private fun retainedExports(context: Context): List<File> = context.filesDir.listFiles {
        file -> file.isFile && file.name.startsWith(RECOVERY_PREFIX) && file.length() > 0L
    }?.sortedBy(File::lastModified).orEmpty()

    internal suspend fun recoveryFileName(context: Context): String = withContext(Dispatchers.IO) {
        val saved = retainedExports(context).firstOrNull() ?: error("没有待取回的原文档副本")
        val format = saved.inputStream().use { input ->
            val signature = ByteArray(4)
            signature.toByteString(0, input.read(signature).coerceAtLeast(0))
        }
        "melora-recovered-backup.${if (format.isBackupArchive()) "zip" else "json"}"
    }

    /** 外部存储拒绝回写时，用户可把保留的原文档另存到可用位置；取消/失败不删除副本。 */
    suspend fun saveExportRecovery(context: Context, uri: Uri): Result<String> = ioResult {
        operations.withLock {
            val saved = retainedExports(context).firstOrNull() ?: error("没有待取回的原文档副本")
            require(uri.scheme != "file" || File(requireNotNull(uri.path)).canonicalFile != saved.canonicalFile) { "请选择其它保存位置" }
            val job = currentCoroutineContext()
            val bytes = saved.inputStream().use { it.readBackupBytes { job.ensureActive() } }
            writeExport(context, uri, bytes) { job.ensureActive() }
            val removed = saved.delete()
            hasExportRecovery.value = retainedExports(context).isNotEmpty()
            if (removed) "原文件副本已导出" else "原文件副本已导出，本地保留副本暂未清理"
        }
    }

    suspend fun import(context: Context, uri: Uri): Result<String> = ioResult {
        val job = currentCoroutineContext()
        val bytes = context.contentResolver.openPickedDocument(uri, "无法读取备份文件，请重新选择")
            .use { it.readBackupBytes { job.ensureActive() } }
        restore(context, bytes)
    }

    internal suspend fun snapshot(
        context: Context,
        sections: Set<BackupSection> = BackupSection.entries.toSet(),
    ): BackupSnapshot = withContext(Dispatchers.IO) {
        require(sections.isNotEmpty()) { "请至少保留一项备份内容" }
        operations.withLock {
            val id = BackupFileId(System.currentTimeMillis(), WebDavConfigStore.deviceId(context).take(8), UUID.randomUUID())
            BackupSnapshot(id, createSnapshot(context, id.createdAt, sections))
        }
    }

    internal suspend fun restore(context: Context, bytes: ByteString): String = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        val backup = decodeBackup(bytes) { job.ensureActive() }
        val selected = backup.availableSections - BackupSchedule.restoreIgnored(context)
        when {
            backup.availableSections.isEmpty() -> "这份备份没有可恢复的内容。"
            selected.isEmpty() -> "这份备份中的内容均已跳过，未恢复数据。"
            else -> operations.withLock { restoreSnapshot(context, backup, selected) }
        }
    }

    private suspend fun createSnapshot(context: Context, createdAt: Long, sections: Set<BackupSection>): ByteString {
        val job = currentCoroutineContext()
        val libraryFields = sections.flatMapTo(hashSetOf()) { it.libraryKeys }
        val root = UserLibrary.enqueueWrite {
            synchronized(BackupStateLock.monitor) {
                job.ensureActive()
                check(BackupRestoreTransaction.failure.value == null) { "请先完成上一次备份恢复" }
                JSONObject().apply {
                    if (BackupSection.SETTINGS in sections) put("settings", BackupSettings.collect())
                    val ids = PortableChapterIds()
                    val library = if (libraryFields.isEmpty()) null else UserLibrary.backupSnapshot(libraryFields)
                    library?.let(ids::reserveLibrary)
                    if (BackupSection.PLAYBACK_PROGRESS in sections) {
                        put("playbackProgress", BookListeningProgress.backupSnapshot(context, ids))
                    }
                    library?.let {
                        ids.project(it)
                        put("library", it)
                    }
                    if (BackupSection.SOURCES in sections) {
                        val scripts = LxScriptStore(context).backupSnapshot { job.ensureActive() }
                        put("scripts", JSONArray().apply {
                            scripts.forEach { script ->
                                val item = JSONObject().put("fileName", script.fileName)
                                    .put("code", script.code).put("enabled", script.enabled)
                                script.originUrl?.let { item.put("originUrl", it) }
                                put(item)
                            }
                        })
                    }
                }
            }
        }.await()
        val files = encodeBackupEntries(root, sections) { job.ensureActive() }
        return encodeBackupArchive(BackupOrigin.current(), createdAt, files) { job.ensureActive() }
    }

    private suspend fun restoreSnapshot(context: Context, backup: ParsedBackup, sections: Set<BackupSection>): String {
        val job = currentCoroutineContext()
        val settingsSelected = BackupSection.SETTINGS in sections
        val libraryFields = sections.flatMapTo(hashSetOf()) { it.libraryKeys }
        val progress = backup.playbackProgress.takeIf { BackupSection.PLAYBACK_PROGRESS in sections }
        val scripts = backup.scripts.takeIf { BackupSection.SOURCES in sections }
        val stores = buildSet {
            if (settingsSelected) add(BackupRestoreTransaction.Store.SETTINGS)
            if (libraryFields.isNotEmpty()) add(BackupRestoreTransaction.Store.LIBRARY)
            if (progress != null) add(BackupRestoreTransaction.Store.PROGRESS)
            if (scripts != null) add(BackupRestoreTransaction.Store.SOURCES)
        }
        val grants = context.contentResolver.persistedUriPermissions
        val readable = grants.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri.toString() }
        val writable = grants.filter { it.isReadPermission && it.isWritePermission }.mapTo(hashSetOf()) { it.uri.toString() }
        var changedScripts: Set<String> = emptySet()
        var scanChanged = false
        val notice = withContext(NonCancellable) {
            UserLibrary.enqueueWrite {
                job.ensureActive()
                var publishSettings: (() -> Unit)? = null
                BackupRestoreTransaction.run(context, { job.ensureActive() }, stores, onCommitted = {
                    publishSettings?.let { publish ->
                        val scanBefore = LocalScanSettings()
                        publish()
                        scanChanged = scanBefore != LocalScanSettings()
                    }
                    if (progress != null) BookListeningProgress.onBackupCommitted()
                }) {
                    val settings = backup.settings.takeIf { settingsSelected }
                        ?.let { BackupSettings.prepare(it, readable, writable) }
                    settings?.first?.let { prepared ->
                        BackupSettings.apply(prepared) { publishSettings = it }
                    }
                    job.ensureActive()
                    val restoredSyncHistory = if (libraryFields.isNotEmpty()) {
                        UserLibrary.restoreBackupSections(requireNotNull(backup.library), libraryFields)
                    } else false
                    progress?.let { BookListeningProgress.restoreBackup(context, it) }
                    job.ensureActive()
                    scripts?.let { changedScripts = LxScriptStore(context).restoreBackup(it) { job.ensureActive() } }
                    val syncNotice = if (restoredSyncHistory && WebDavSync.enabled.value) {
                        "最近播放已写入本机。如果先前同步过清空操作，更早的记录可能在下次同步时被移除。"
                    } else ""
                    settings?.second.orEmpty() + syncNotice
                }
            }.await()
        }
        // 提交后即使取消也完成运行时同步，初始化失败只提示运行状态。
        val runtimeNotice = syncRestoredRuntime(
            context, changedScripts.takeIf { scripts != null }, settingsSelected, rescanLocalMedia = scanChanged,
        )
        val restored = BackupSection.entries.filter(sections::contains).joinToString("、") { it.label }
        return "已恢复$restored。" + notice + runtimeNotice
    }

    /** Application初始化任何存储/播放模块之前调用，清理已提交日志或回滚中断事务。 */
    internal fun recoverInterruptedRestore(context: Context, keepCurrent: Boolean = false) {
        val retrying = BackupRestoreTransaction.failure.value != null
        if (keepCurrent) BackupRestoreTransaction.retain(context)
        BackupRestoreTransaction.recover(context)
        // 回滚期间本地索引仍能补全。释放恢复锁后按最新索引协调引用，保持索引锁在用户库锁之前。
        if (retrying) runPlaybackMaintenance("恢复本地歌曲资料") { LocalMediaStore.refreshLibrary() }
        hasExportRecovery.value = retainedExports(context).isNotEmpty()
    }

    /** 正常导入及运行中恢复重试共用运行态同步，不能只重载磁盘快照。 */
    internal suspend fun syncRestoredRuntime(
        context: Context,
        changedScripts: Set<String>?,
        restoreSettings: Boolean = true,
        rescanLocalMedia: Boolean = false,
    ): String =
        withContext(NonCancellable) {
            if (restoreSettings || changedScripts != null) SourceResolver.clearCache(sourcesChanged = true)
            var warning = ""
            if (changedScripts != null) runCatching { LxScriptPool.refresh(context, changedScripts) }.onFailure {
                warning += "音源已保存，初始化未完成，请到音源设置重试。"
            }
            if (restoreSettings) withContext(Dispatchers.Main.immediate) {
                runCatching { applyRuntimeSettings(context) }.onFailure {
                    warning += "设置已恢复，部分运行状态需重启应用后生效。"
                }
            }
            if (rescanLocalMedia) {
                val _ = LocalMediaScanTasks.request(context, rescanIfRunning = true)
            }
            warning
        }

    private suspend fun applyRuntimeSettings(context: Context) {
        PlaybackController.applyMusicPlayMode()
        AudioCacheStore.cancelPrefetch()
        CacheBudget.applyLimit(context).join()
        PlaylistAutoUpdate.onSettingsRestored(context)
        DesktopLyricService.setEnabled(context)
    }

    /** 任意SAF不保证rename原子性：先保留目标原文，写入/关闭失败回写；新建空文档失败则尽力删除。 */
    private fun writeExport(context: Context, uri: Uri, bytes: ByteString, checkCancelled: () -> Unit) {
        val previous = File.createTempFile(RECOVERY_PREFIX, ".bak", context.filesDir)
        var retainOriginal = false
        try {
            context.contentResolver.openPickedDocument(uri, "无法读取备份目标以保护原文件，请新建备份文档").use { input ->
                previous.outputStream().use { input.readBackupBytes(checkCancelled = checkCancelled).write(it) }
            }
            checkCancelled()
            try {
                context.contentResolver.writeVerifiedBackup(uri, bytes, checkCancelled)
                checkCancelled()
            } catch (failure: Throwable) {
                try {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                        previous.inputStream().use { it.copyTo(output) }
                    } ?: error("无法还原备份目标")
                } catch (rollbackFailure: Throwable) {
                    failure.addSuppressed(rollbackFailure)
                    retainOriginal = previous.length() > 0L
                    if (retainOriginal) hasExportRecovery.value = true
                    if (previous.length() == 0L) {
                        runCatching {
                            if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
                            else DocumentsContract.deleteDocument(context.contentResolver, uri)
                        }.exceptionOrNull()?.let(failure::addSuppressed)
                    }
                    throw IllegalStateException(if (retainOriginal) {
                        "备份写入失败且目标不可还原。原文件副本已保留，请在备份设置中另存副本，取回前勿清除应用数据。"
                    } else "备份写入失败，请检查存储权限后新建备份文档。", failure)
                }
                throw failure
            }
        } finally { if (!retainOriginal) previous.delete() }
    }

    private suspend fun <T> ioResult(block: suspend () -> T): Result<T> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}
