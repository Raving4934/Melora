package com.leyu.melora.playback

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import com.leyu.melora.playback.UserLibrary.RECOVERY_ID
import com.leyu.melora.playback.UserLibrary.Snapshot
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 仅在用户库锁内打开。事务结束关库，跨设置恢复日志可以直接保存两个已提交的文件。 */
internal object LibraryDatabase {
    const val NAME = "user-library.db"
    private const val OTHER = "$NAME.bak"
    fun other(file: File) = File(file.parentFile, if (file.name == NAME) OTHER else NAME)

    private const val LEGACY = "user-library.json"
    private val legacyFiles = listOf(LEGACY, "$LEGACY.bak", "$LEGACY.tmp")
    val files = listOf(NAME, OTHER, "$NAME-journal", "$OTHER-journal")

    private fun open(file: File, create: Boolean = false): SQLiteDatabase {
        val flags = if (create) SQLiteDatabase.CREATE_IF_NECESSARY else SQLiteDatabase.OPEN_READWRITE
        // 平台默认的损坏处理会删除数据库及关联备份。由 load 核实健康副本后再处理。
        return SQLiteDatabase.openDatabase(file.path, null, flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS) {}
    }

    private inline fun SQLiteDatabase.transaction(write: () -> Unit) {
        beginTransaction()
        try {
            write()
            setTransactionSuccessful()
        } finally {
            endTransaction()
        }
    }

    private fun SQLiteDatabase.configure() {
        rawQuery("PRAGMA main.journal_mode=DELETE", null).use {
            if (!it.moveToFirst() || !it.getString(0).equals("delete", ignoreCase = true)) {
                throw IOException("用户库无法切换到回滚日志")
            }
        }
        execSQL("PRAGMA main.synchronous=FULL")
    }

    private fun SQLiteDatabase.createSchema() {
        execSQL("CREATE TABLE main.meta(id INTEGER PRIMARY KEY, generation INTEGER NOT NULL, cleared INTEGER, recovery TEXT)")
        execSQL("CREATE TABLE main.items(id INTEGER PRIMARY KEY, section TEXT NOT NULL, pos INTEGER NOT NULL, span INTEGER NOT NULL, data BLOB NOT NULL)")
        execSQL("CREATE INDEX main.items_order ON items(section,pos)")
        execSQL("PRAGMA main.user_version=2")
    }

    private fun SQLiteDatabase.requireSchema(): Int {
        val version = this.version
        check(version <= 2) { "请使用新版应用读取用户库" }
        // 缺列的查询只会抛普通 SQLiteException，须与暂时的 I/O 失败、新版格式区分。
        fun columns(table: String) = rawQuery("PRAGMA main.table_info($table)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }
        val items = columns("items")
        if (version < 1 || !columns("meta").containsAll(META_COLUMNS) ||
            !items.containsAll(ITEM_COLUMNS) || (version == 2 && "span" !in items)
        ) throw SQLiteDatabaseCorruptException("用户库结构损坏")
        return version
    }

    private val META_COLUMNS = listOf("id", "generation", "cleared", "recovery")
    private val ITEM_COLUMNS = listOf("id", "section", "pos", "data")

    fun save(
        file: File, prior: Snapshot?, current: Snapshot?, next: Snapshot, recovery: String?,
        verify: Boolean = false,
    ): File = try {
        writeSnapshot(file, prior, current, next, recovery, verify)
    } catch (error: SQLiteException) {
        // 保持文件写入的异常契约，标签编辑可以仅重试索引与引用，不重复改写音频。
        throw IOException("无法写入用户库", error)
    }

    /** 两个槽轮换，始终只写上一版。刚启动时没有可信的旧槽快照，先从已验证的当前库复制基线。 */
    private fun writeSnapshot(
        file: File, prior: Snapshot?, current: Snapshot?, next: Snapshot, recovery: String?, verify: Boolean,
    ): File {
        val target = other(file)
        if (!file.isFile) {
            if (!target.exists()) create(target, current ?: UserLibrary.decode(JSONObject()), recovery)
            create(file, next, recovery, (header(target)?.generation ?: 0L) + 1, verify = verify)
            return file
        }
        val active = header(file) ?: throw IOException("用户库未就绪")
        val version = active.generation + 1
        // 旧库升级只在非活动槽新建，避免继承旧文件的空闲页和自动回收设置。
        if (active.schema == 1) {
            create(target, next, recovery, version, verify = true)
            return target
        }
        if (!verify && (prior != null || current == null)) {
            try {
                if (target.isFile) open(target).use { db ->
                    if (db.requireSchema() == 1) return@use
                    db.disableWriteAheadLogging()
                    db.configure()
                    db.transaction {
                        val before = if (current != null && db.generation() == active.generation - 1) prior else null
                        db.store(before, next, recovery, version)
                    }
                    return target
                }
            } catch (failure: SQLiteDatabaseCorruptException) {
                if (header(target) != null) throw failure
                quarantine(target)
            }
        }
        create(target, next, recovery, version, current?.let { file }, current, verify)
        return target
    }

    private fun SQLiteDatabase.store(old: Snapshot?, next: Snapshot, recovery: String?, version: Long) {
        if (old == null) execSQL("DELETE FROM main.items")
        rows("favorites", old?.favorites, next.favorites) { it.raw }
        rows("recents", old?.recents, next.recents) { it.raw }
        rows("musicSignals", old?.signals, next.signals, MusicSignal::toJson)
        rows("favoritePlaylists", old?.favoritePlaylists, next.favoritePlaylists) { it.raw }
        rows("favoriteAlbums", old?.favoriteAlbums, next.favoriteAlbums) { it.toJson() }
        rows("favoriteArtists", old?.favoriteArtists, next.favoriteArtists) { it.toJson() }
        rows("recentContainers", old?.recentContainers, next.recentContainers) { it.toJson() }
        rows("searchHistory", old?.searchHistory, next.searchHistory) { it }
        if (old?.playlists !== next.playlists) {
            fun Snapshot.headers() = playlists.map { it.copy(songs = emptyList()) }
            rows("playlists", old?.headers(), next.headers()) { it.toJson() }
            val original = old?.playlists.orEmpty().associateByTo(hashMapOf()) { it.id }
            for (list in next.playlists) {
                rows("songs:" + list.id, original.remove(list.id)?.songs, list.songs) { it.raw }
            }
            for (id in original.keys) execSQL("DELETE FROM items WHERE section=?", arrayOf("songs:$id"))
        }
        execSQL("INSERT OR REPLACE INTO meta VALUES(1,?,?,?)", arrayOf<Any?>(version, next.historyClearedAt, recovery))
    }

    private const val BLOCK_SIZE = 128
    private const val MERGE_COUNT = 8

    /** 单条变动沿用原始字节。批量写入按有序块存储，整库重开只需跨一次游标读取一块。 */
    private fun <T> List<T>.pack(encode: (T) -> Any): ByteArray {
        if (size == 1) return encode(first()).toString().toByteArray()
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(JSONArray(map(encode)).toString().toByteArray()) }
        return output.toByteArray()
    }

    private fun JSONArray.unpack(bytes: ByteArray, span: Int, search: Boolean, buffer: ByteArrayOutputStream) {
        if (span == 1) {
            val text = String(bytes, Charsets.UTF_8)
            put(if (search) text else JSONObject(text))
            return
        }
        val entries = try {
            buffer.reset()
            GZIPInputStream(bytes.inputStream(), 8192).use { it.copyTo(buffer) }
            JSONArray(buffer.toString("UTF-8"))
        } catch (_: IOException) {
            throw SQLiteDatabaseCorruptException("用户库数据块损坏")
        }
        if (span !in 2..BLOCK_SIZE || entries.length() != span) throw SQLiteDatabaseCorruptException("用户库数量不符")
        repeat(span) { put(entries.get(it)) }
    }

    private class Block(val pos: Long, val span: Int)

    /** 只复用和上次提交一致的块索引。索引损坏时在当前事务内重建这一组。 */
    private fun SQLiteDatabase.blocks(section: String, expected: Int): List<Block> {
        if (expected == 0) return emptyList()
        val args = arrayOf(section)
        val blocks = rawQuery("SELECT pos,span FROM items WHERE section=? ORDER BY pos", args).use { cursor ->
            List(cursor.count) {
                check(cursor.moveToNext())
                Block(cursor.getLong(0), cursor.getInt(1))
            }
        }
        if (blocks.sumOf { it.span } == expected && blocks.indices.all {
                blocks[it].span in 1..BLOCK_SIZE && (it == 0 || blocks[it].pos > blocks[it - 1].pos)
            }) return blocks
        execSQL("DELETE FROM items WHERE section=?", args)
        return emptyList()
    }

    /** 保留有序子序列，首尾插入不移动旧块。连续单首增删积累的小块就地合并。 */
    private fun <T> SQLiteDatabase.rows(section: String, before: List<T>?, after: List<T>, encode: (T) -> Any) {
        if (before === after) return
        val old = before.orEmpty()
        if (after.isEmpty()) {
            if (old.isNotEmpty()) execSQL("DELETE FROM items WHERE section=?", arrayOf(section))
            return
        }
        val blocks = blocks(section, old.size)
        val head = if (blocks.isEmpty()) 0 else {
            val first = after.indexOf(old.first())
            if (first >= 0) first else after.indexOfFirst(old.toHashSet()::contains).coerceAtLeast(0)
        }
        compileStatement("INSERT INTO items(section,pos,span,data) VALUES(?,?,?,?)").use { insert ->
            insert.bindString(1, section)
            fun append(start: Int, end: Int, pos: Long) {
                for (i in start until end step BLOCK_SIZE) {
                    val part = after.subList(i, minOf(i + BLOCK_SIZE, end))
                    insert.bindLong(2, pos + (i - start))
                    insert.bindLong(3, part.size.toLong())
                    insert.bindBlob(4, part.pack(encode))
                    insert.execute()
                }
            }
            var seen = 0
            var kept = head
            var i = 0
            while (i < blocks.size) {
                val first = blocks[i++]
                var span = first.span
                val group = i - 1 until i - 1 + MERGE_COUNT
                if (group.last < blocks.size && group.all { blocks[it].span <= BLOCK_SIZE / MERGE_COUNT }) {
                    repeat(MERGE_COUNT - 1) { span += blocks[i++].span }
                }
                val start = kept
                repeat(span) {
                    if (kept < after.size && old[seen] == after[kept]) kept++
                    seen++
                }
                if (span != first.span || kept - start != span) {
                    execSQL("DELETE FROM items WHERE section=? AND pos BETWEEN ? AND ?",
                        arrayOf<Any>(section, first.pos, blocks[i - 1].pos))
                    append(start, kept, first.pos)
                }
            }
            append(0, head, (blocks.firstOrNull()?.pos ?: 0L) - head)
            append(kept, after.size, (blocks.lastOrNull()?.pos ?: 0L) + 1)
        }
    }

    private const val WINDOW_CHUNK = 256 * 1024

    // 大字段按字节拼合后再解码，避免多字节字符在窗口边界被拆开。
    private fun SQLiteDatabase.largeItem(id: Long, length: Int, column: String): ByteArray {
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            rawQuery("SELECT substr($column,?,$WINDOW_CHUNK) FROM items WHERE id=?", arrayOf((offset + 1).toString(), id.toString())).use {
                check(it.moveToFirst())
                val bytes = it.getBlob(0)
                check(bytes.isNotEmpty())
                bytes.copyInto(result, offset)
                offset += bytes.size
            }
        }
        return result
    }

    fun read(file: File): JSONObject = open(file).use { db ->
        val span = if (db.requireSchema() == 1) "1" else "span"
        val root = JSONObject()
        db.rawQuery("SELECT cleared,recovery FROM meta WHERE id=1", null).use {
            if (!it.moveToFirst()) throw SQLiteDatabaseCorruptException("缺少用户库快照")
            if (it.getLong(0) > 0) root.put("historyClearedAt", it.getLong(0))
            if (!it.isNull(1)) root.put(RECOVERY_ID, it.getString(1))
        }
        val collections = linkedMapOf<String, JSONArray>()
        val buffer = ByteArrayOutputStream()
        db.rawQuery(
            """SELECT id, $span, length(data), CASE WHEN length(data)<=$WINDOW_CHUNK THEN data END,
                      length(CAST(section AS BLOB)), CASE WHEN length(CAST(section AS BLOB))<=$WINDOW_CHUNK THEN section END
               FROM items ORDER BY items.section,pos""",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val key = if (cursor.isNull(5)) {
                    db.largeItem(id, cursor.getInt(4), "CAST(section AS BLOB)").decodeToString()
                } else cursor.getString(5)
                val bytes = if (cursor.isNull(3)) db.largeItem(id, cursor.getInt(2), "data") else cursor.getBlob(3)
                collections.getOrPut(key) { JSONArray() }.unpack(bytes, cursor.getInt(1), key == "searchHistory", buffer)
            }
        }
        val playlists = collections["playlists"]
        repeat(playlists?.length() ?: 0) {
            val list = requireNotNull(playlists).getJSONObject(it)
            collections.remove("songs:" + list.getString("id"))?.let { songs -> list.put("songs", songs) }
        }
        for ((key, entries) in collections) root.put(key, entries)
        if (!root.hasReadableLibraryCollections()) throw SQLiteDatabaseCorruptException("用户库条目损坏")
        root
    }

    private fun create(
        file: File, snapshot: Snapshot, recovery: String?, generation: Long = 0,
        source: File? = null, previous: Snapshot? = null, verify: Boolean = false,
    ) {
        val temp = File(file.path + ".tmp")
        if (temp.isFile) SQLiteDatabase.deleteDatabase(temp)
        if (temp.exists()) throw IOException("无法暂存用户库")
        try {
            if (source != null) java.nio.file.Files.copy(source.toPath(), temp.toPath())
            open(temp, create = true).use { db ->
                db.disableWriteAheadLogging()
                db.configure()
                if (source == null) db.execSQL("PRAGMA auto_vacuum=FULL")
                db.transaction {
                    if (source == null) db.createSchema()
                    db.store(previous, snapshot, recovery, generation)
                }
            }
            if (verify && readable(temp) == null) throw IOException("迁移后的用户库无法读取")
            replaceFile(temp, file, requireAtomicMove = true)
        } finally {
            if (temp.isFile) SQLiteDatabase.deleteDatabase(temp)
        }
    }

    private fun SQLiteDatabase.generation(): Long? = rawQuery("SELECT generation FROM meta WHERE id=1", null)
        .use { if (it.moveToFirst()) it.getLong(0) else null }

    private class Header(val schema: Int, val generation: Long)

    private fun header(file: File): Header? = readable(file) {
        open(file).use { db ->
            val schema = db.requireSchema()
            db.generation()?.let { Header(schema, it) }
        }
    }

    private inline fun <T> readable(file: File, block: () -> T): T? {
        if (!file.isFile || file.length() == 0L) return null
        return try {
            block()
        } catch (_: SQLiteDatabaseCorruptException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    private fun readable(file: File) = readable(file) { read(file) }

    /** 先校验暂存库。旧 APK 的日志只管理 JSON，回滚时应保留已经提交的 SQLite 槽。 */
    fun rollbackFiles(directory: File, requireDatabase: Boolean = false): List<String> {
        val primary = File(directory, NAME)
        val backup = other(primary)
        if (!requireDatabase && !primary.exists() && !backup.exists()) return legacyFiles
        val first = header(primary)
        val second = header(backup)
        check((first != null && readable(primary) != null) || (second != null && readable(backup) != null)) {
            "恢复日志中的用户库损坏"
        }
        return files
    }

    private fun quarantine(file: File) {
        val damaged = File(file.path + ".corrupt-" + UUID.randomUUID())
        for (suffix in listOf("-journal", "")) {
            val source = File(file.path + suffix)
            if (source.isFile) replaceFile(source, File(damaged.path + suffix), requireAtomicMove = true)
        }
    }

    private fun preserve(file: File) {
        if (file.isFile) file.copyTo(File(file.path + ".corrupt-" + UUID.randomUUID()))
    }

    private fun legacy(file: File): JSONObject? {
        if (!file.isFile) return null
        return try { JSONObject(file.readText()) } catch (_: JSONException) { null }
    }

    /** 仅在两份旧库都不完整时修复可读条目，避免把相同坏字段带入两份新库。 */
    private fun repairLegacy(root: JSONObject) {
        fun JSONObject.each(key: String, repair: JSONObject.() -> Unit) {
            val rows = optJSONArray(key) ?: return
            repeat(rows.length()) { rows.optJSONObject(it)?.repair() }
        }
        fun JSONObject.song() {
            put("source", optString("source"))
            if (opt("songmid") !is Number) put("songmid", optString("songmid"))
        }
        root.each("favorites") { song() }
        root.each("recents") {
            song()
            if (has("playedAt")) put("playedAt", optLong("playedAt").coerceIn(0, MAX_LIBRARY_TIMESTAMP))
        }
        root.each("favoritePlaylists") {
            put("name", optString("name"))
            if (opt("id") !is Number) put("id", optString("id"))
        }
        root.each("playlists") {
            if (optString("id").isBlank()) put("id", UUID.randomUUID().toString())
            if (optString("name").isBlank()) put("name", "未命名歌单")
            each("songs") { song() }
        }
    }

    // 暂时读到的快照可以展示，但未完成建库、隔离或回装核对时，file 还不能作为增量写入基底。
    data class Loaded(val file: File, val snapshot: Snapshot, val recovery: String?, val pending: Exception? = null)

    // 只在迁移时留一个旧版可读的快照。旧版重新序列化时会去掉标记，平时仅读文件头。
    private const val CHECKPOINT = "{\"_meloraRollback\":1,"

    private fun File.isCheckpoint(): Boolean = isFile && inputStream().use { input ->
        val prefix = ByteArray(CHECKPOINT.length)
        input.read(prefix) == prefix.size && prefix.decodeToString() == CHECKPOINT
    }

    private fun readBaseline(file: File): Snapshot? {
        if (!file.isFile) return null
        return try {
            val data = file.inputStream().buffered().use { input ->
                GZIPInputStream(input).reader().use { it.readText() }
            }
            JSONObject(data).takeIf { it.hasReadableLibraryCollections() }?.let(UserLibrary::decode)
        } catch (_: JSONException) {
            null
        } catch (_: java.util.zip.ZipException) {
            null
        } catch (_: java.io.EOFException) {
            null
        }
    }

    private fun writeCheckpoint(primary: File, baseline: File, snapshot: Snapshot, recovery: String?) {
        val bytes = UserLibrary.buildRoot(snapshot).put(RECOVERY_ID, recovery).toString().toByteArray()
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(bytes) }
        writeFileAtomically(baseline, requireAtomicMove = true) { compressed.writeTo(it) }
        writeFileAtomically(primary, requireAtomicMove = true) {
            it.write(CHECKPOINT.toByteArray())
            it.write(bytes, 1, bytes.size - 1)
        }
    }

    private fun reconcile(old: List<File>, loaded: Loaded, migrating: Boolean = false): Loaded {
        val (primary, backup, temporary) = old
        val baseline = File(primary.parentFile, "user-library.rollback.gz")
        var committed = loaded
        try {
            if (!migrating && (primary.isCheckpoint() || !primary.isFile && !backup.isFile)) return loaded
            val checkpoint = if (migrating) loaded.snapshot else {
                val healthy = legacy(primary)?.takeIf { it.hasReadableLibraryCollections() }
                val root = healthy ?: legacy(backup)?.takeIf { it.hasReadableLibraryCollections() } ?: return loaded
                if (healthy == null) preserve(primary)
                val returned = UserLibrary.decode(root)
                val merged = RecordSyncMerge.mergeRollback(readBaseline(baseline), loaded.snapshot, returned).apply {
                    if (historyClearedAt > loaded.snapshot.historyClearedAt) resetMusic() else signals = loaded.snapshot.signals
                }
                if (!RecordSyncMerge.contentEquals(UserLibrary.buildRoot(loaded.snapshot), UserLibrary.buildRoot(merged))) {
                    val file = save(loaded.file, null, loaded.snapshot, merged, loaded.recovery, verify = true)
                    committed = Loaded(file, merged, loaded.recovery)
                }
                // 保留旧版最后一次看见的内容作下次比较基线，避免中断重试把新版独有项当成删除。
                returned
            }
            writeCheckpoint(primary, baseline, checkpoint, loaded.recovery)
            backup.delete()
            temporary.delete()
        } catch (failure: IOException) {
            // 保留旧版源文件，重试成功前不能让新编辑与无基线的旧数据合并。
            android.util.Log.w("LibraryDatabase", "旧版用户库暂未完成迁移，将在下次写入或启动时重试", failure)
            return committed.copy(pending = failure)
        }
        return committed
    }

    fun load(slot: File): Loaded {
        val old = legacyFiles.map { File(slot.parentFile, it) }
        val first = File(slot.parentFile, NAME)
        val second = other(first)
        val a = header(first)?.generation
        val b = header(second)?.generation
        // 代数 0 可能是迁移中断时刚发布的备槽。更高代数的单槽仍是有效用户库。
        val hasLegacy = old[0].isFile || old[1].isFile
        val interrupted = !first.exists() && b == 0L && hasLegacy
        // 仅剩一份时以它为回退点，并记录恢复标识，避免离线期间向远端传播误删。
        val file = if (a != null && (b == null || b > a)) second else first
        val backup = other(file)
        if (a != null && b != null) {
            readable(file)?.let { current ->
                val snapshot = UserLibrary.decode(current).apply {
                    signals = MusicTaste.decode(current.optJSONArray("musicSignals"))
                }
                return reconcile(old, Loaded(file, snapshot, current.opt(RECOVERY_ID) as? String))
            }
        }
        val saved = if (interrupted) null else readable(backup)
        val migrating = saved == null && hasLegacy
        val primary = if (migrating) legacy(old[0]) else null
        val previous = if (migrating) legacy(old[1]) else saved
        val healthy = primary?.takeIf { it.hasReadableLibraryCollections() }
        val fallback = previous?.takeIf { it.hasReadableLibraryCollections() }
        val root = healthy ?: fallback ?: primary ?: previous ?: JSONObject()
        val recovering = healthy == null || first.exists() || (second.exists() && !interrupted)
        val recovery = if (recovering) UUID.randomUUID().toString() else healthy.opt(RECOVERY_ID) as? String
        if (migrating && healthy == null && fallback == null) repairLegacy(root)
        val snapshot = UserLibrary.decode(root).apply {
            if (!migrating) signals = MusicTaste.decode(root.optJSONArray("musicSignals"))
        }
        // 两个槽都不可用时也能从回装快照恢复。先保留损坏文件，再发布备份和主库。
        try {
            if (migrating) {
                if (healthy == null) preserve(old[0])
                if (fallback == null) preserve(old[1])
                quarantine(file)
                if (!interrupted) quarantine(backup)
                create(backup, fallback?.let(UserLibrary::decode) ?: snapshot, recovery, verify = true)
            } else {
                quarantine(file)
                if (fallback == null) {
                    quarantine(backup)
                    create(backup, snapshot, recovery)
                }
            }
            // 修复后第一笔增量写会复用另一个槽，必须先读回重建的主库。
            create(file, snapshot, recovery, maxOf(a ?: 0, b ?: 0) + 1, verify = migrating || fallback != null)
        } catch (failure: Exception) {
            // 满盘时仍能展示健康快照，未成功创建主库前不清除迁移来源。
            if (fallback == null && primary == null) throw failure
            return Loaded(file, snapshot, recovery, pending = failure)
        }
        return reconcile(old, Loaded(file, snapshot, recovery), migrating)
    }
}
