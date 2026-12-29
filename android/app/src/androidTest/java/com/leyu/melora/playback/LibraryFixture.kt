package com.leyu.melora.playback

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

internal fun libraryBackup(file: File): File = File(file.parentFile, "${file.name}.bak")

internal fun physicalLibraryFile(file: File): File {
    val field = UserLibrary.javaClass.getDeclaredField("file").apply { isAccessible = true }
    val active = field.get(UserLibrary) as File
    check(active.parentFile == file.parentFile)
    return if (file.name == LibraryDatabase.NAME) active else LibraryDatabase.other(active)
}

internal fun readLibraryFixture(file: File): JSONObject =
    LibraryDatabase.read(physicalLibraryFile(file)).apply { remove(UserLibrary.RECOVERY_ID) }

/** 绑定独立本地索引。调用方在删除夹具目录前退出绑定。 */
internal fun bindLocalMediaIndex(context: Context): AutoCloseable = LocalMediaStore.withIndexLock {
    val store = LocalMediaStore
    val savedFields = listOf("appContext", "index", "indexNeedsRead", "diskBlocks", "durableBeforeEnrichment")
        .map { store.javaClass.getDeclaredField(it).apply { isAccessible = true } }
        .associateWith { it.get(store) }
    @Suppress("UNCHECKED_CAST")
    val songs = store.javaClass.getDeclaredField("_songs").apply { isAccessible = true }
        .get(store) as MutableStateFlow<List<LocalSong>>
    val previousSongs = songs.value
    val previousScanning = store.isScanning.value
    val restore = AutoCloseable {
        store.withIndexLock {
            savedFields.forEach { (field, value) -> field.set(store, value) }
            songs.value = previousSongs
            store.setScanning(previousScanning)
        }
    }
    try {
        store.init(context)
        store.setScanning(false)
        restore
    } catch (failure: Throwable) {
        restore.close()
        throw failure
    }
}

/** 临时绑定用户库。调用方在绑定和关闭前排空已提交的后台写入。 */
internal fun bindLibraryDatabase(file: File?): AutoCloseable =
    synchronized(BackupStateLock.monitor) {
        val library = UserLibrary
        val fields = listOf("file", "repairPending", "prior", "recoveryId", "historyClearedAt", "recordedRecents", "recordedContainers", "musicResetAt")
            .associateWith { name -> library.javaClass.getDeclaredField(name).apply { isAccessible = true } }
        val savedFields = fields.values.associateWith { it.get(library) }
        val savedFlows = library.javaClass.declaredFields
            .filter { MutableStateFlow::class.java.isAssignableFrom(it.type) }
            .associate { field ->
                field.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val flow = field.get(library) as MutableStateFlow<Any?>
                flow to flow.value
            }
        val restore = AutoCloseable {
            synchronized(BackupStateLock.monitor) {
                savedFields.forEach { (field, value) -> field.set(library, value) }
                savedFlows.forEach { (flow, value) -> flow.value = value }
            }
        }
        try {
            fields.getValue("file").set(library, file)
            fields.getValue("repairPending").setBoolean(library, false)
            fields.getValue("prior").set(library, null)
            fields.getValue("recoveryId").set(library, null)
            if (file != null) library.replaceFromBackup("{}")
            restore
        } catch (failure: Throwable) {
            restore.close()
            throw failure
        }
    }

internal fun <T> withLibraryDatabase(block: (File) -> T): T {
    val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    val dir = Files.createTempDirectory(cache.toPath(), "library-fixture-").toFile()
    val file = File(dir, LibraryDatabase.NAME)
    return try {
        runBlocking { UserLibrary.enqueueWrite {}.await() }
        bindLibraryDatabase(file).use {
            try {
                block(file)
            } finally {
                runBlocking { UserLibrary.enqueueWrite {}.await() }
            }
        }
    } finally {
        check(dir.deleteRecursively()) { "无法清理用户库测试目录" }
    }
}

private const val FAILURE_TRIGGER = "melora_fixture_write_abort"
private const val WRITE_FAILURE = "melora fixture write failure"

internal fun <T> withFailedLibraryWrite(file: File, table: String = "meta", block: () -> T): T {
    val slots = listOf(file, libraryBackup(file))
    fun execute(sql: String) {
        for (slot in slots) {
            SQLiteDatabase.openDatabase(slot.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(sql) }
        }
    }
    execute(
        """CREATE TRIGGER $FAILURE_TRIGGER BEFORE INSERT ON $table
           BEGIN SELECT RAISE(ABORT, '$WRITE_FAILURE'); END""",
    )
    return try {
        block()
    } finally {
        execute("DROP TRIGGER $FAILURE_TRIGGER")
    }
}

internal fun assertLibraryWriteFailed(action: () -> Unit) {
    val failure = runCatching(action).exceptionOrNull()
    if (failure !is IOException || failure.cause !is SQLiteException ||
        generateSequence(failure, Throwable::cause).none { WRITE_FAILURE in it.message.orEmpty() }
    ) {
        throw AssertionError("预期事务因写入触发器中断", failure)
    }
}
