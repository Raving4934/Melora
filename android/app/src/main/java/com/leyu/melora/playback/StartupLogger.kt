package com.leyu.melora.playback

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.annotation.RequiresApi
import com.leyu.melora.BuildConfig
import com.leyu.melora.playback.lx.LxScriptStore
import java.io.File
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 仅在用户打开诊断日志后记录。设置只在当前设备生效。 */
internal object StartupLogger {
    const val STARTUP_FILE = "startup_log.txt"
    const val CRASH_FILE = "crash_log.txt"
    val DOWNLOAD_FOLDER = if (BuildConfig.DEBUG) "Download/Melora/Debug" else "Download/Melora"
    private const val MAX_LOG_BYTES = 512 * 1024
    private const val TAG = "MeloraDiagnostics"
    private val scope = CoroutineScope(Dispatchers.IO)
    private val lock = Any()
    private val storageLock = Any()
    private val pending = StringBuilder()
    // 首次初始化为关闭时，也要清理上个进程未完成删除的日志。
    private var enabled: Boolean? = null
    private var firstFrameSeen = false
    private var discardPending = false
    private var flushScheduled = false

    fun init(context: Context) {
        val enabled = runCatching {
            context.getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)
                .getBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, false)
        }.getOrDefault(false)
        setEnabled(context, enabled)
    }

    fun setEnabled(context: Context, value: Boolean) = synchronized(lock) {
        if (value == enabled) return@synchronized
        enabled = value
        if (value) {
            pending.appendLine("================ 诊断日志 ================")
            pending.appendLine("时间: ${now()}")
            pending.appendLine("应用版本: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            pending.appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
        } else {
            pending.clear()
            discardPending = true
        }
        scheduleFlush(context)
    }

    fun step(context: Context, name: String) = write(context, "→ $name")

    fun stepDone(context: Context, name: String, detail: String = "") =
        write(context, "✓ $name${if (detail.isEmpty()) "" else " · $detail"}")

    fun stepFailed(context: Context, name: String, error: Throwable) {
        if (!isEnabled()) return
        write(context, "✗ $name · ${Log.getStackTraceString(error).take(4000)}")
    }

    fun firstFrame(context: Context, committed: Boolean) = synchronized(lock) {
        if (firstFrameSeen) return@synchronized
        firstFrameSeen = true
        val frame = if (committed) "应用内容首帧已提交" else "应用内容首帧已绘制"
        write(context, "${now()} $frame")
    }

    fun snapshotData(context: Context) {
        if (!isEnabled()) return
        val text = buildString {
            val resolver = context.contentResolver
            for (setting in listOf(Settings.Global.ANIMATOR_DURATION_SCALE, Settings.Global.WINDOW_ANIMATION_SCALE,
                Settings.Global.TRANSITION_ANIMATION_SCALE)) {
                appendLine("  $setting = ${runCatching { Settings.Global.getFloat(resolver, setting, 1f) }.getOrNull()}")
            }
            appendLine("  封面样式: ${MeloraSettings.playerCoverStyle.value.storageValue}")
            appendLine("  启动自动播放: ${MeloraSettings.autoPlayOnStart.value}")
            for (name in listOf(MeloraSettings.PREFS, "melora-queue", "melora-backup-schedule", "webdav-sync",
                "melora-migration", PlaylistAutoUpdate.PREFS, LxScriptStore.PREFS, BookListeningProgress.PREFS)) {
                val summary = runCatching {
                    context.getSharedPreferences(name, Context.MODE_PRIVATE).all.values
                        .groupingBy { it?.javaClass?.simpleName ?: "null" }.eachCount().toSortedMap()
                }.getOrNull()
                appendLine("  [$name] ${summary ?: "读取失败"}")
            }
            for (directory in listOf(context.filesDir, context.noBackupFilesDir)) {
                val files = runCatching {
                    directory.listFiles().orEmpty().filter(File::isFile).sortedBy(File::getName).take(32)
                }.getOrDefault(emptyList())
                files.forEach { appendLine("  ${directory.name}/${it.name} · ${it.length()} 字节") }
            }
        }
        write(context, "---- 数据概况 ----\n$text--------------------")
    }

    /** 崩溃处理器返回前同步保存本次堆栈及还在队列里的启动步骤。 */
    fun recordCrash(context: Context, entry: String) {
        if (isEnabled()) flush(context, entry)
    }

    fun clearCrashLog(context: Context): Boolean = synchronized(storageLock) {
        runCatching { delete(context, CRASH_FILE) }.isSuccess
    }

    private fun isEnabled() = synchronized(lock) { enabled == true }

    private fun write(context: Context, message: String) = synchronized(lock) {
        if (enabled != true) return@synchronized
        pending.appendLine(message)
        if (pending.length > MAX_LOG_BYTES) pending.delete(0, pending.length - MAX_LOG_BYTES)
        scheduleFlush(context)
    }

    private fun scheduleFlush(context: Context) {
        if (flushScheduled) return
        flushScheduled = true
        val app = context.applicationContext
        scope.launch { flush(app) }
    }

    private fun flush(context: Context, crash: String? = null) = synchronized(storageLock) {
        val batch = synchronized(lock) {
            flushScheduled = false
            LogBatch(discardPending, pending.toString(), crash.takeIf { enabled == true }).also {
                discardPending = false
                pending.clear()
            }
        }
        if (batch.discard) {
            saveSafely { delete(context, STARTUP_FILE) }
            saveSafely { delete(context, CRASH_FILE) }
        }
        if (batch.startup.isNotEmpty()) saveSafely { append(context, STARTUP_FILE, batch.startup) }
        batch.crash?.let { saveSafely { append(context, CRASH_FILE, it) } }
    }

    private data class LogBatch(val discard: Boolean, val startup: String, val crash: String?)

    private inline fun saveSafely(action: () -> Unit) {
        runCatching(action).onFailure { Log.w(TAG, "诊断日志保存失败", it) }
    }

    private fun append(context: Context, name: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val offset = utf8Start(bytes, (bytes.size - MAX_LOG_BYTES).coerceAtLeast(0))
        withLog(context, name) { descriptor ->
            val fd = descriptor.fileDescriptor
            val length = Os.fstat(fd).st_size
            val remaining = MAX_LOG_BYTES - (bytes.size - offset)
            if (length > remaining) {
                val tail = ByteArray(remaining)
                Os.lseek(fd, length - remaining, OsConstants.SEEK_SET)
                var filled = 0
                while (filled < tail.size) {
                    val read = Os.read(fd, tail, filled, tail.size - filled)
                    if (read <= 0) break
                    filled += read
                }
                Os.lseek(fd, 0, OsConstants.SEEK_SET)
                writeBytes(fd, tail, utf8Start(tail, 0).coerceAtMost(filled), filled)
                writeBytes(fd, bytes, offset, bytes.size)
                Os.ftruncate(fd, Os.lseek(fd, 0, OsConstants.SEEK_CUR))
            } else {
                Os.lseek(fd, 0, OsConstants.SEEK_END)
                writeBytes(fd, bytes, offset, bytes.size)
            }
        }
    }

    private fun utf8Start(bytes: ByteArray, offset: Int): Int {
        var start = offset
        while (start < bytes.size && bytes[start].toInt() and 0xc0 == 0x80) start++
        return start
    }

    private fun writeBytes(fd: java.io.FileDescriptor, bytes: ByteArray, start: Int, end: Int) {
        var offset = start
        while (offset < end) {
            val written = Os.write(fd, bytes, offset, end - offset)
            check(written > 0) { "无法写入诊断日志" }
            offset += written
        }
    }

    private inline fun withLog(context: Context, name: String, action: (ParcelFileDescriptor) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val file = legacyFile(name)
            file.parentFile?.mkdirs()
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE)
                .use(action)
            return
        }

        val resolver = context.contentResolver
        // 直接分配最终路径，避免发布 pending 行重命名引发路径冲突。
        repeat(2) { attempt ->
            var existing = findDownload(context, name)
            val uri = existing ?: try {
                insertDownload(context, name)
            } catch (_: SQLiteConstraintException) {
                // 媒体扫描可能仍占用刚删除的路径。先复查本应用的记录，再用可识别的编号另建。
                existing = findDownload(context, name)
                existing ?: insertDownload(context, "${name.substringBeforeLast('.')} (${System.currentTimeMillis()}).txt")
            }
            var opened = false
            try {
                checkNotNull(resolver.openFileDescriptor(uri, "rw")).use {
                    opened = true
                    action(it)
                }
            } catch (error: Exception) {
                // 打开后若记录消失，fstat 或写入也会失败。清理前核实，不能重放已追加的内容。
                val retry = if (opened) findDownload(context, name) == null else error is FileNotFoundException
                if (existing == null) runCatching { resolver.delete(uri, null, null) }.exceptionOrNull()?.let(error::addSuppressed)
                if (!retry || attempt > 0) throw error
                return@repeat
            }
            // 句柄打开后也可能失去下载记录，确认记录消失时重新查询并写入一次。
            if (findDownload(context, name) != null) return
        }
        error("诊断日志创建后未在下载目录中找到")
    }

    private fun delete(context: Context, name: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            findDownload(context, name)?.let { context.contentResolver.delete(it, null, null) }
        } else {
            val file = legacyFile(name)
            check(!file.exists() || file.delete()) { "无法删除诊断日志" }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun downloads() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun insertDownload(context: Context, name: String) =
        checkNotNull(context.contentResolver.insert(downloads(), ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$DOWNLOAD_FOLDER/")
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        }))

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun findDownload(context: Context, name: String): Uri? {
        val displayName = MediaStore.MediaColumns.DISPLAY_NAME
        // 如果同名文件已由其他应用占用，MediaStore 会为当前应用的文件加编号。
        val suffixedName = "${name.substringBeforeLast('.')} ([0-9]*).txt"
        val collection = downloads()
        return checkNotNull(context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? " +
                "AND ($displayName = ? OR $displayName GLOB ?)",
            arrayOf("$DOWNLOAD_FOLDER/", context.packageName, name, suffixedName),
            "${MediaStore.MediaColumns._ID} ASC",
        )).use { cursor -> if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null }
    }

    @Suppress("DEPRECATION")
    private fun legacyFile(name: String) = File(Environment.getExternalStorageDirectory(), "$DOWNLOAD_FOLDER/$name")

    private fun now() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
}
