package com.leyu.melora.playback

import android.content.Context
import android.content.SharedPreferences
import com.leyu.melora.playback.lx.LxScriptStore
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.write
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 设置、用户库与源文件的短暂持久化临界区；常规更新和恢复共用，不跨挂起点持锁。 */
internal object BackupStateLock {
    val monitor = Any()
    private val playbackAccess = ReentrantReadWriteLock()
    private val deferredPlayback = linkedMapOf<Pair<SharedPreferences, String>, () -> Unit>()

    /** 未完成的回滚只由应用的恢复入口重试。 */
    inline fun <T> write(block: () -> T): T = synchronized(monitor) {
        BackupRestoreTransaction.ensureWritable()
        block()
    }

    inline fun <T> playback(block: () -> T): T? =
        withPlaybackAccess {
            synchronized(monitor) {
                val pending = synchronized(deferredPlayback) {
                    if (deferredPlayback.isEmpty()) emptyList()
                    else deferredPlayback.values.toList().also { deferredPlayback.clear() }
                }
                pending.forEach { runPlaybackMaintenance("补写播放断点", it) }
                block()
            }
        }

    private inline fun <T> withPlaybackAccess(block: () -> T): T? {
        val read = playbackAccess.readLock()
        if (!read.tryLock()) return null
        try {
            if (playbackAccess.isWriteLocked || BackupRestoreTransaction.failure.value != null) return null
            return block()
        } finally {
            read.unlock()
        }
    }

    /** 跨文件提交期间，播放回调可以跳过定时采样并延期关键事件。 */
    inline fun <T> withPlaybackDeferred(block: () -> T): T {
        val outermost = !playbackAccess.isWriteLockedByCurrentThread
        try {
            return playbackAccess.write { synchronized(monitor, block) }
        } finally {
            if (outermost) flushDeferredPlayback()
        }
    }

    fun deferPlayback(prefs: SharedPreferences, uid: String, write: () -> Unit) {
        synchronized(deferredPlayback) {
            val key = prefs to uid
            deferredPlayback.remove(key)
            deferredPlayback[key] = write
        }
        flushDeferredPlayback()
    }

    // 与写锁释放方同时尝试，覆盖回调入队前提交刚好结束的情况。
    private fun flushDeferredPlayback() {
        if (synchronized(deferredPlayback) { deferredPlayback.isNotEmpty() }) playback { Unit }
    }
}

/** 可恢复提交：先落盘原始快照，异常回滚；进程中断由启动屏障先回滚，再初始化播放器。 */
internal object BackupRestoreTransaction {
    enum class Store(val preferences: String? = null) {
        SETTINGS(MeloraSettings.PREFS),
        LIBRARY,
        PROGRESS(BookListeningProgress.PREFS),
        SOURCES(LxScriptStore.PREFS),
    }

    private val _failure = MutableStateFlow<Exception?>(null)
    val failure = _failure.asStateFlow()

    internal fun ensureWritable() {
        check(Thread.holdsLock(BackupStateLock.monitor))
        check(_failure.value == null) { "请先完成上一次备份恢复" }
    }

    private const val DIRECTORY = "backup-restore-sqlite"
    internal fun directory(context: Context) = File(context.filesDir, DIRECTORY)
    // 旧 APK 只识别旧路径。回装后留下的旧版事务发生得更晚，应当先撤销。
    private fun journals(context: Context) = listOf(File(context.filesDir, "backup-restore"), directory(context))
    fun hasJournal(context: Context): Boolean = journals(context).any(File::exists)
    private val allStores = Store.entries.toSet()

    fun recover(context: Context) = BackupStateLock.withPlaybackDeferred {
        try {
            for (journal in journals(context).filter(File::exists)) {
                val committed = File(journal, "committed")
                if (File(journal, "ready").isFile && !(committed.isFile && committed.readText() == "1")) {
                    rollback(context, journal)
                }
                // 先退出活动路径再删除：清理中断不能遗留可回滚已接受新业务的旧 ready 日志。
                check(retireJournal(context, journal)) { "无法清理恢复日志" }
            }
            context.filesDir.listFiles { file -> file.name.startsWith("backup-restore-cleanup-") }
                ?.forEach {
                    val _ = runCatching { it.deleteRecursively() }
                }
            _failure.value = null
        } catch (error: Exception) {
            // 在释放共用写锁之前关闸，运行中导入失败与冷启动恢复使用同一状态。
            _failure.value = error
            throw error
        }
    }

    /** 单独暴露准备阶段给故障恢复测试；正式入口始终通过run提交。 */
    fun prepare(
        context: Context,
        stores: Set<Store> = allStores,
        checkCancelled: () -> Unit = {},
    ) = BackupStateLock.withPlaybackDeferred {
        recover(context)
        require(stores.isNotEmpty())
        // 新事务必须在建库成功后取快照。只有来自旧 APK 的日志才可能只保存 JSON。
        if (Store.LIBRARY in stores) UserLibrary.prepareRestore(context.filesDir)
        val journal = directory(context)
        check(journal.mkdirs()) { "无法创建恢复暂存目录" }
        val preferences = JSONObject()
        stores.mapNotNull(Store::preferences).forEach { name ->
            preferences.put(name, encodePreferences(context.getSharedPreferences(name, Context.MODE_PRIVATE)))
        }
        writeTextAtomically(File(journal, "preferences.json"), preferences.toString(), requireAtomicMove = true)
        if (Store.LIBRARY in stores) LibraryDatabase.files.forEach { name ->
            val source = File(context.filesDir, name)
            if (source.isFile) copyFile(source, File(journal, name), checkCancelled)
        }
        if (Store.SOURCES in stores) {
            val sourceDir = File(context.filesDir, LxScriptStore.DIRECTORY)
            if (sourceDir.exists()) copyTree(sourceDir, File(journal, "sources"), checkCancelled)
        }
        checkCancelled()
        writeTextAtomically(
            File(journal, "ready"), JSONArray(stores.map(Store::name)).toString(), requireAtomicMove = true,
        )
    }

    fun <T> run(
        context: Context,
        checkCancelled: () -> Unit,
        stores: Set<Store> = allStores,
        onCommitted: () -> Unit = {},
        write: () -> T,
    ): T = BackupStateLock.withPlaybackDeferred {
        ensureWritable()
        checkCancelled()
        val result = try {
            prepare(context, stores, checkCancelled)
            checkCancelled()
            val result = write()
            checkCancelled()
            writeTextAtomically(File(directory(context), "committed"), "1", requireAtomicMove = true)
            // 提交已完成。清理失败只留下可幂等清理的committed日志，不把成功谎报为失败。
            val _ = runCatching { retireJournal(context, directory(context)) }
            result
        } catch (failure: Throwable) {
            try {
                recover(context)
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
                // 未清掉的ready日志保留给下次启动，不能带着半恢复状态继续下一次导入。
                throw IllegalStateException("恢复失败且回滚未完成，请释放存储空间后重启应用", failure)
            }
            throw failure
        }
        onCommitted()
        result
    }

    /** 先确认当前偏好落盘，再原子改名保留现场；失败仍由原日志保护。 */
    fun retain(context: Context): File = BackupStateLock.withPlaybackDeferred {
        try {
            val journals = journals(context).filter(File::exists)
            check(journals.isNotEmpty() && journals.all(File::isDirectory)) { "无法保留恢复快照，请释放存储空间后重试" }
            // commit=false 也可能已更新 SharedPreferences 缓存，必须确认当前值均落盘。
            Store.entries.mapNotNull(Store::preferences).forEach { name ->
                val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                prefs.replaceValues(prefs.all, clear = true)
            }
            MeloraSettings.reloadAfterRestore()
            UserLibrary.reloadAfterRestore()
            val retained = journals.map { journal ->
                File(context.filesDir, "backup-restore-retained-${UUID.randomUUID()}").also { saved ->
                    check(journal.renameTo(saved)) { "无法保留恢复快照，请释放存储空间后重试" }
                }
            }
            BookListeningProgress.onBackupCommitted()
            _failure.value = null
            retained.last()
        } catch (error: Exception) {
            _failure.value = error
            throw error
        }
    }

    private fun rollback(context: Context, journal: File) {
        val marker = File(journal, "ready").readText()
        val sqlite = journal.name == DIRECTORY
        val legacy = !sqlite && marker == "1"
        val stores = if (legacy) allStores else JSONArray(marker).let { array ->
            List(array.length()) { Store.valueOf(array.getString(it)) }.toSet().also {
                require(it.isNotEmpty() && it.size == array.length()) { "无效恢复日志" }
            }
        }
        // 必须一次解析全部偏好，再动用户库/音源。后一个偏好损坏也不能造成半回滚。
        val preferences = decodePreferences(journal, stores, legacy)
        if (Store.LIBRARY in stores) {
            for (name in LibraryDatabase.rollbackFiles(journal, requireDatabase = sqlite)) {
                val saved = File(journal, name)
                val target = File(context.filesDir, name)
                if (saved.isFile) copyFile(saved, target) else check(!target.exists() || target.delete()) { "无法回滚用户库" }
            }
        }
        if (Store.SOURCES in stores) {
            val sourceDir = File(context.filesDir, LxScriptStore.DIRECTORY)
            LxScriptStore.invalidateDirectoryRevisions(sourceDir)
            check(!sourceDir.exists() || sourceDir.deleteRecursively()) { "无法回滚音源目录" }
            val sources = File(journal, "sources")
            if (sources.exists()) copyTree(sources, sourceDir)
        }
        preferences.forEach { (name, values) ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).replaceValues(values, clear = true)
        }
        if (Store.SETTINGS in stores) MeloraSettings.reloadAfterRestore()
        if (Store.LIBRARY in stores) UserLibrary.reloadAfterRestore()
        if (Store.PROGRESS in stores) BookListeningProgress.onRestore()
    }

    private fun decodePreferences(journal: File, stores: Set<Store>, legacy: Boolean): Map<String, Map<String, Any>> {
        // 私有事务日志包含全部原始偏好及类型，可以超过导入备份的大小上限。
        val preferences = InputStreamReader(
            File(journal, "preferences.json").inputStream(), Charsets.UTF_8.newDecoder(),
        ).use { JSONObject(it.readText()) }
        // 旧版未完成的恢复日志只有设置和音源偏好。
        val names = stores.mapNotNull(Store::preferences)
        val required = if (legacy) names - BookListeningProgress.PREFS else names
        require(required.all(preferences::has)) { "无效恢复日志" }
        return names.filter(preferences::has).associateWith { name ->
            val saved = preferences.getJSONObject(name)
            saved.keys().asSequence().associateWith { key ->
                val field = saved.getJSONArray(key)
                when (field.getString(0)) {
                    "boolean" -> field.getBoolean(1)
                    "int" -> field.getInt(1)
                    "long" -> field.getLong(1)
                    "float" -> field.getDouble(1).toFloat()
                    "float-bits" -> Float.fromBits(field.getInt(1))
                    "string" -> field.getString(1)
                    "set" -> field.getJSONArray(1).let { array -> List(array.length()) { array.getString(it) }.toSet() }
                    else -> error("无效恢复日志")
                }
            }
        }
    }

    private fun encodePreferences(prefs: SharedPreferences): JSONObject = JSONObject().apply {
        prefs.all.forEach { (key, value) ->
            val type = when (value) {
                is Boolean -> "boolean"
                is Int -> "int"
                is Long -> "long"
                is Float -> "float-bits"
                is String -> "string"
                is Set<*> -> "set"
                else -> error("不支持的原始偏好类型: $key")
            }
            val encoded = when (value) {
                is Float -> value.toRawBits()
                is Set<*> -> JSONArray(value)
                else -> value
            }
            put(key, JSONArray().put(type).put(encoded))
        }
    }

    private fun copyTree(from: File, to: File, checkCancelled: () -> Unit = {}) {
        check(to.isDirectory || to.mkdirs()) { "无法创建恢复目录" }
        val files = from.listFiles() ?: error("无法读取音源目录")
        files.forEach { source ->
            checkCancelled()
            if (source.isDirectory) copyTree(source, File(to, source.name), checkCancelled)
            else copyFile(source, File(to, source.name), checkCancelled)
        }
    }
    private fun copyFile(from: File, to: File, checkCancelled: () -> Unit = {}) {
        from.inputStream().use { input -> to.outputStream().use { output ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.fd.sync()
        } }
    }
    private fun retireJournal(context: Context, journal: File): Boolean {
        val retired = File(context.filesDir, "backup-restore-cleanup-${UUID.randomUUID()}")
        if (!journal.renameTo(retired)) return false
        val _ = runCatching { retired.deleteRecursively() }
        return true
    }
}
