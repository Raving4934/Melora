package com.leyu.melora.playback

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.sdk.OnlineSong
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UserLibraryRecoveryTest {
    @Test fun healthyLegacyPrimaryAndBackupMigrateWithTheirOwnData() {
        val local = JSONObject().put("source", "local").put("songmid", 42).put("name", "")
        val primary = JSONObject().put("favorites", JSONArray().put(local))
            .put("recents", JSONArray().put(local))
            .put("historyClearedAt", 89)
            .put("playlists", JSONArray().put(JSONObject().put("id", "legacy").put("name", "旧歌单")
                .put("songs", JSONArray().put(local)))
                .put(JSONObject().put("id", "unlinked").put("name", "旧来源歌单")
                    .put("songs", JSONArray().put(local)).put("importSource", "失效的旧来源")))
        withLegacyLibrary(primary.toString(), library("stale").toString()) { file ->
            UserLibrary.reloadAfterRestore()

            assertEquals("local_42", UserLibrary.favorites.value.single().uid)
            assertEquals("local_42", UserLibrary.recents.value.single().uid)
            assertEquals(listOf("旧歌单", "旧来源歌单"), UserLibrary.playlists.value.map { it.name })
            assertTrue(UserLibrary.playlists.value.all { it.songs.single().uid == "local_42" && it.importSource == null })
            assertEquals(89L, readLibraryFixture(file).getLong("historyClearedAt"))
            assertEquals("stale", favoriteIn(libraryBackup(file)))
            assertRollbackCheckpoint(file)
            UserLibrary.reloadAfterRestore()
            assertEquals("local_42", UserLibrary.favorites.value.single().uid)
        }
    }

    @Test fun malformedLegacyCollectionsAndRowsFallBackToTheHealthyBackup() {
        val malformed = listOf(
            library("partial").put("favorites", "damaged"),
            library("partial").put("favorites", JSONArray().put(false)),
            library("partial").apply { getJSONArray("favorites").getJSONObject(0).remove("songmid") },
            library("partial").apply { getJSONArray("playlists").getJSONObject(0).put("songs", JSONObject()) },
            library("partial").apply { getJSONArray("playlists").getJSONObject(0).getJSONArray("songs").put(false) },
        )
        for (primary in malformed) {
            withLegacyLibrary(primary.toString(), library("recovered").toString(2)) { file ->
                UserLibrary.reloadAfterRestore()

                assertLibraryContains("recovered")
                val recovery = UserLibrary.recoveryId
                assertNotNull(recovery)
                assertRollbackCheckpoint(file)
                UserLibrary.addSearchKeyword("first save after recovery")
                assertEquals("recovered", favoriteIn(libraryBackup(file)))
                assertEquals("existing search", readLibraryFixture(libraryBackup(file)).getJSONArray("searchHistory").getString(0))
                UserLibrary.reloadAfterRestore()
                assertEquals(recovery, UserLibrary.recoveryId)
                assertLibraryContains("recovered")
            }
        }
    }

    @Test fun legacyMigrationSalvagesReadablePrimaryCollectionsWhenNeitherFileIsHealthy() {
        val saved = library("salvaged").put("recents", false).toString()
        withLegacyLibrary(saved, """{"playlists":false}""") { file ->
            UserLibrary.reloadAfterRestore()

            assertLibraryContains("salvaged")
            assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
            assertTrue(UserLibrary.recents.value.isEmpty())
            assertNotNull(UserLibrary.recoveryId)
            assertRollbackCheckpoint(file)
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("salvaged")
        }
    }

    @Test fun recoveredLegacyRowsStayReadableAcrossRestartsAndEdits() {
        val root = library("kept")
        root.getJSONArray("playlists").getJSONObject(0).remove("id")
        root.put("recents", JSONArray().put(JSONObject("""{"songmid":"old","source":123,"playedAt":"456"}""")))
        withLegacyLibrary(root.toString(), null) { file ->
            UserLibrary.reloadAfterRestore()
            val id = UserLibrary.playlists.value.single().id
            assertTrue(id.isNotBlank())
            assertEquals("kept", favoriteIn(libraryBackup(file)))
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("kept")
                assertEquals(id, UserLibrary.playlists.value.single().id)
                val recent = UserLibrary.recents.value.single().raw
                assertEquals("123", recent.get("source"))
                assertEquals(456L, recent.getLong("playedAt"))
                UserLibrary.addSearchKeyword("edit $it")
            }
        }
    }

    @Test fun uninitializedLibraryCannotPublishAnEmptyBackupOrSyncSnapshot() {
        bindLibraryDatabase(null).use {
            val failure = runCatching { BackupStateLock.write { UserLibrary.backupSnapshot() } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException && "用户库尚未加载" in failure.message.orEmpty())
        }
    }

    @Test fun missingLegacyPrimaryUsesBackupAndDiscardsUncommittedTemporarySnapshot() {
        withLegacyLibrary(null, library("committed").toString()) { file ->
            legacyFile(file, ".tmp").writeText(library("not committed").toString())
            UserLibrary.reloadAfterRestore()

            assertLibraryContains("committed")
            assertRollbackCheckpoint(file)
            UserLibrary.addSearchKeyword("after restart")
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("committed")
            assertEquals(listOf("after restart", "existing search"), UserLibrary.searchHistory.value)
        }
    }

    @Test fun existingDatabaseWinsIfOldFilesRemainAfterMigrationCommit() {
        val stale = library("legacy").toString()
        withLegacyLibrary(stale, stale) { file ->
            UserLibrary.reloadAfterRestore()
            UserLibrary.replaceFromBackup(library("new edit").toString())
            for (suffix in listOf("", ".bak", ".tmp")) legacyFile(file, suffix).writeText(stale)

            UserLibrary.reloadAfterRestore()

            assertLibraryContains("new edit")
            assertRollbackCheckpoint(file)
            assertEquals("legacy", favoriteIn(libraryBackup(file)))
        }
    }

    @Test fun rollbackReconcilesIndependentEditsWithoutResurrectingRemovedFavorites() {
        val original = library("original")
        withLegacyLibrary(original.toString(), null) { file ->
            UserLibrary.reloadAfterRestore()
            val checkpoint = legacyFile(file).readBytes()
            val updated = library("sqlite")
            updated.getJSONArray("playlists").getJSONObject(0).put("name", "新版改名")
            UserLibrary.replaceFromBackup(updated.toString())
            UserLibrary.addSearchKeyword("new search")
            assertArrayEquals(checkpoint, legacyFile(file).readBytes())

            val returned = library("original")
            val addition = JSONObject().put("source", "local").put("songmid", "42").put("name", "旧版新增")
            returned.getJSONArray("favorites").put(addition)
            returned.getJSONArray("playlists").getJSONObject(0).getJSONArray("songs").put(addition)
            returned.put("searchHistory", JSONArray().put("old search").put("existing search"))
            writeTextAtomically(legacyFile(file), returned.toString(), keepBackup = true)
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertEquals(setOf("kg_sqlite", "local_42"), UserLibrary.favoriteUids.value)
                val playlist = UserLibrary.playlists.value.single()
                assertEquals("新版改名", playlist.name)
                assertEquals(setOf("kg_sqlite", "local_42"), playlist.songs.map { it.uid }.toSet())
                assertEquals(listOf("old search", "new search", "existing search"), UserLibrary.searchHistory.value)
                assertRollbackCheckpoint(file)
            }
        }
    }

    @Test fun checkpointCannotReplaceANewerSurvivingDatabase() {
        withLegacyLibrary(library("old").toString(), null) { file ->
            UserLibrary.reloadAfterRestore()
            UserLibrary.replaceFromBackup(library("sqlite").toString())
            assertEquals(libraryBackup(file), physicalLibraryFile(file))
            assertTrue(file.delete())
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("sqlite")
                assertNotNull(UserLibrary.recoveryId)
            }
        }
    }

    @Test fun checkpointIsUsableAfterBothSlotsAreLost() {
        withLegacyLibrary(library("old").toString(), null) { file ->
            UserLibrary.reloadAfterRestore()
            file.writeText("broken")
            libraryBackup(file).writeText("broken")
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("old")
                assertNotNull(UserLibrary.recoveryId)
            }
        }
    }

    @Test fun rollbackKeepsDifferentChaptersWithTheSameProviderIdAndHonorsHistoryClear() {
        fun chapter(album: String, time: Long) = JSONObject().put("source", "wy")
            .put("songmid", "1").put("albumId", album).put("playedAt", time).put("isBookChapter", true)
        fun listWith(song: JSONObject) = JSONObject().put("playlists", JSONArray().put(
            JSONObject().put("id", "book").put("name", "节目").put("songs", JSONArray().put(song))
        )).put("recents", JSONArray().put(song))
        withLegacyLibrary("{}", null) { file ->
            UserLibrary.reloadAfterRestore()
            UserLibrary.replaceFromBackup(listWith(chapter("101", 40)).toString())
            legacyFile(file).writeText(listWith(chapter("202", 80)).put("historyClearedAt", 50).toString())
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertEquals(setOf("101", "202"), UserLibrary.playlists.value.single().songs.map { it.albumId }.toSet())
                assertEquals("202", UserLibrary.recents.value.single().albumId)
            }
        }
    }

    @Test fun failedRollbackImportLeavesOldEditsForRetry() {
        withLegacyLibrary(library("before").toString(), null) { file ->
            UserLibrary.reloadAfterRestore()
            UserLibrary.addSearchKeyword("kept")
            val returned = library("after").toString()
            legacyFile(file).writeText(returned)
            withFailedLibraryWrite(file) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("before")
                assertEquals(returned, legacyFile(file).readText())
            }
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("after")
            assertEquals(listOf("kept", "existing search"), UserLibrary.searchHistory.value)
            assertRollbackCheckpoint(file)
        }
    }

    @Test fun emptyLegacyLibraryMigratesAndPersistsNewEdits() {
        withLegacyLibrary("{}", null) { file ->
            UserLibrary.reloadAfterRestore()

            assertTrue(UserLibrary.favorites.value.isEmpty())
            assertTrue(UserLibrary.playlists.value.isEmpty())
            assertTrue(UserLibrary.recents.value.isEmpty())
            assertRollbackCheckpoint(file)
            UserLibrary.addSearchKeyword("first search")
            UserLibrary.reloadAfterRestore()
            assertEquals(listOf("first search"), UserLibrary.searchHistory.value)
        }
    }

    @Test fun ordinaryWriteKeepsDuplicateLegacyHistorySlotsAndTheirRawFields() {
        // The UTF-8 value crosses SQLite's bounded read chunks.
        val extra = "音乐🙂".repeat(35_000)
        val tracks = JSONArray().put(JSONObject().put("source", "kg").put("songmid", "same")
            .put("name", "second play").put("playedAt", 22).put("extra", extra))
            .put(JSONObject().put("source", "kg").put("songmid", "same").put("name", "first play").put("playedAt", 21))
        val primary = JSONObject().put("recents", tracks).toString()
        withLegacyLibrary(primary, null) { file ->
            UserLibrary.reloadAfterRestore()
            UserLibrary.addSearchKeyword("new search")
            UserLibrary.reloadAfterRestore()

            assertEquals(listOf("kg_same", "kg_same"), UserLibrary.recents.value.map { it.uid })
            assertEquals(listOf("second play", "first play"), UserLibrary.recents.value.map { it.name })
            assertEquals(listOf(22L, 21L), UserLibrary.recents.value.map { it.raw.getLong("playedAt") })
            assertTrue(UserLibrary.recents.value.first().raw.getString("extra") == extra)
            assertRollbackCheckpoint(file)
        }
    }

    @Test fun upgradingSingleRowDatabaseKeepsItsRollbackPointAndOrder() = withLibraryDatabase { file ->
        val current = physicalLibraryFile(file)
        val songs = List(1300) { JSONObject().put("source", "kg").put("songmid", "old-$it").put("tag", "旧🎵$it") }
        SQLiteDatabase.openDatabase(current.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("DROP TABLE items")
            db.execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY,section TEXT NOT NULL,pos INTEGER NOT NULL,data BLOB NOT NULL)")
            db.execSQL("CREATE INDEX items_order ON items(section,pos)")
            db.execSQL("PRAGMA user_version=1")
            db.execSQL("PRAGMA auto_vacuum=NONE")
            db.execSQL("VACUUM")
            db.beginTransaction()
            try {
                songs.forEachIndexed { i, song ->
                    db.execSQL("INSERT INTO items(section,pos,data) VALUES('favorites',?,?)",
                        arrayOf<Any>(i - 130, song.toString().toByteArray()))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        val other = LibraryDatabase.other(current)
        current.copyTo(other, overwrite = true)
        val size = current.length()
        UserLibrary.reloadAfterRestore()
        val original = UserLibrary.exportSnapshot()
        assertEquals(songs.map { it.toString() }, UserLibrary.favorites.value.map { it.raw.toString() })
        UserLibrary.addSearchKeyword("upgrade")
        assertEquals(JSONArray(songs).toString(), readLibraryFixture(libraryBackup(file)).getJSONArray("favorites").toString())
        UserLibrary.addSearchKeyword("both")
        UserLibrary.reloadAfterRestore()
        for (dbFile in listOf(current, other)) {
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(2, db.version)
                db.rawQuery("PRAGMA auto_vacuum", null).use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
            }
            assertTrue(dbFile.length() < size)
        }
        assertEquals(listOf("both", "upgrade"), UserLibrary.searchHistory.value)
        assertEquals(JSONObject(original).getJSONArray("favorites").toString(), JSONArray(UserLibrary.favorites.value.map { it.raw }).toString())
    }

    @Test fun individualAddsCompactSmallBlocksWithoutChangingTheOrder() = withLibraryDatabase { file ->
        val songs = (1..160).map { OnlineSong(JSONObject().put("source", "kw").put("songmid", "one-$it")) }
        val list = UserLibrary.createPlaylist("逐首")
        for (song in songs) {
            UserLibrary.toggleFavorite(song)
            UserLibrary.addToPlaylist(list.id, listOf(song))
        }
        UserLibrary.reloadAfterRestore()
        assertEquals(songs.map { it.uid }, UserLibrary.playlists.value.single().songs.map { it.uid })
        assertEquals(songs.asReversed().map { it.uid }, UserLibrary.favorites.value.map { it.uid })
        SQLiteDatabase.openDatabase(physicalLibraryFile(file).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*) FROM items", null).use {
                assertTrue(it.moveToFirst())
                assertTrue(it.getInt(0) < songs.size / 2)
            }
        }
    }

    @Test fun invalidBackupBlockSizeIsRebuiltOnTheNextEdit() = withLibraryDatabase { file ->
        val songs = (1..180).map { OnlineSong(JSONObject().put("source", "kw").put("songmid", "one-$it")) }
        UserLibrary.setFavorites(songs, true)
        UserLibrary.addSearchKeyword("rotate")
        val older = physicalLibraryFile(libraryBackup(file))
        SQLiteDatabase.openDatabase(older.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE items SET span=999 WHERE section='favorites'")
        }
        UserLibrary.setFavorites(songs.takeLast(10), false)
        UserLibrary.reloadAfterRestore()
        assertEquals(songs.dropLast(10).asReversed().map { it.uid }, UserLibrary.favorites.value.map { it.uid })
        assertEquals(songs.size, readLibraryFixture(libraryBackup(file)).getJSONArray("favorites").length())
    }

    @Test fun partialBatchDeletesKeepOrderAndUntouchedBlocksAcrossRotations() = withLibraryDatabase { file ->
        val tracks = List(1030) { OnlineSong(JSONObject().put("source", "kg").put("songmid", "track-$it")) }
        UserLibrary.setFavorites(tracks, true)
        UserLibrary.addSearchKeyword("settle")
        val removed = setOf(0, 1, 126, 127, 128, 259, 518, 770, 1029)
        UserLibrary.setFavorites(removed.map { tracks[it] }, false)
        UserLibrary.addSearchKeyword("repeat")
        val kept = tracks.filterIndexed { i, _ -> i !in removed }.asReversed().map { it.uid }
        UserLibrary.reloadAfterRestore()
        assertEquals(kept, UserLibrary.favorites.value.map { it.uid })
        assertEquals(kept, UserLibrary.decode(readLibraryFixture(libraryBackup(file))).favorites.map { it.uid })
    }

    @Test fun corruptPackedBlockFallsBackToTheLastCommittedList() = withLibraryDatabase { file ->
        val songs = (0..299).map { OnlineSong(JSONObject().put("source", "kg").put("songmid", "track-$it")) }
        UserLibrary.setFavorites(songs, true)
        UserLibrary.addSearchKeyword("latest")
        SQLiteDatabase.openDatabase(physicalLibraryFile(file).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE items SET data=zeroblob(32) WHERE section='favorites' AND span>1")
        }
        UserLibrary.reloadAfterRestore()
        assertTrue(UserLibrary.searchHistory.value.isEmpty())
        assertEquals(songs.asReversed().map { it.uid }, UserLibrary.favorites.value.map { it.uid })
    }

    @Test fun replacingTheHeadAcrossTwoCommitsDoesNotRewriteTheUnchangedTail() = withLibraryDatabase { file ->
        fun song(id: String) = OnlineSong(JSONObject().put("source", "kw").put("songmid", id))
        val tail = List(500) { song("saved-$it") }
        val first = listOf(song("old"))
        val batch = List(100) { song("batch-$it") }
        UserLibrary.setFavorites(tail, true)
        UserLibrary.setFavorites(first, true)
        UserLibrary.setFavorites(first, false)
        val target = physicalLibraryFile(libraryBackup(file))
        SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            // 首块含待移除的旧置顶项，后续块必须原样复用。
            val head = db.rawQuery("SELECT min(pos) FROM items WHERE section='favorites'", null).use {
                assertTrue(it.moveToFirst())
                it.getLong(0)
            }
            db.execSQL("CREATE TRIGGER keep_tail BEFORE DELETE ON items WHEN OLD.section='favorites' AND " +
                "OLD.pos > $head BEGIN SELECT RAISE(ABORT,'tail rewritten'); END")
        }
        assertEquals(100, UserLibrary.setFavorites(batch, true))
        UserLibrary.reloadAfterRestore()
        assertEquals((batch.asReversed() + tail.asReversed()).map { it.uid }, UserLibrary.favorites.value.map { it.uid })
        assertEquals(500, readLibraryFixture(libraryBackup(file)).getJSONArray("favorites").length())
    }

    @Test fun historySearchAndPlaylistWritesLeaveTheFavoriteRowsUntouched() = withLibraryDatabase { file ->
        val root = library("first")
        repeat(250) { root.getJSONArray("favorites").put(JSONObject().put("source", "kg").put("songmid", it)) }
        UserLibrary.replaceFromBackup(root.toString())
        UserLibrary.addSearchKeyword("prepare first slot")
        UserLibrary.addSearchKeyword("prepare second slot")
        val song = UserLibrary.favorites.value.last()
        for (slot in listOf(file, libraryBackup(file))) {
            val database = physicalLibraryFile(slot)
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                for (action in listOf("INSERT", "DELETE", "UPDATE")) {
                    val row = if (action == "INSERT") "NEW" else "OLD"
                    db.execSQL("CREATE TRIGGER guard_$action BEFORE $action ON items WHEN $row.section='favorites' " +
                        "BEGIN SELECT RAISE(ABORT,'unrelated favorites rewrite'); END")
                }
            }
        }
        UserLibrary.markPlayed(song)
        UserLibrary.addSearchKeyword("test")
        assertEquals(1, UserLibrary.addToPlaylist("saved-id", listOf(song)))
        assertEquals(0, UserLibrary.addToPlaylist("saved-id", listOf(song)))
        val backup = UserLibrary.decode(readLibraryFixture(libraryBackup(file)))
        assertEquals(1, backup.playlists.single().songs.size)
        assertEquals(song.uid, backup.recents.single().uid)
        UserLibrary.reloadAfterRestore()
        assertEquals(251, UserLibrary.favoriteUids.value.size)
        assertEquals(2, UserLibrary.playlists.value.single().songs.size)
        assertEquals("test", UserLibrary.searchHistory.value.first())
    }

    @Test fun playlistLargerThanACursorWindowSurvivesMigrationAndReload() {
        val songs = JSONArray()
        val cover = "https://example.invalid/" + "x".repeat(750)
        repeat(4_000) { index ->
            songs.put(JSONObject().put("source", "kg").put("songmid", "track-$index")
                .put("name", "track $index").put("img", cover))
        }
        val primary = JSONObject().put("playlists", JSONArray().put(JSONObject()
            .put("id", "large").put("name", "large playlist").put("songs", songs))).toString()
        assertTrue(primary.toByteArray().size > 3 * 1024 * 1024)
        withLegacyLibrary(primary, null) { file ->
            UserLibrary.reloadAfterRestore()
            UserLibrary.addSearchKeyword("new search")
            UserLibrary.reloadAfterRestore()

            val stored = readLibraryFixture(file).getJSONArray("playlists").getJSONObject(0).getJSONArray("songs")
            assertEquals(songs.toString(), stored.toString())
            assertEquals((0 until 4_000).map { "kg_track-$it" },
                UserLibrary.playlists.value.single().songs.map { it.uid })
        }
    }

    @Test fun legacyPlaylistWithLongIdRemainsReadableOnBothSidesOfMigration() {
        val id = "歌单".repeat(524_288)
        val original = library("large")
        original.getJSONArray("playlists").getJSONObject(0).put("id", id)
        withLegacyLibrary(original.toString(), null) { file ->
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("large")
                assertTrue(UserLibrary.playlists.value.single().id == id)
                val saved = JSONObject(legacyFile(file).readText())
                assertTrue(saved.getJSONArray("playlists").getJSONObject(0).getString("id") == id)
                assertTrue(physicalLibraryFile(file).isFile)
            }
        }
    }

    @Test fun interruptedMigrationPreservesBothLegacyFilesAndRetriesWithoutDataLoss() {
        val saved = library("legacy primary").toString(2)
        val backup = library("legacy backup").toString(2)
        withLegacyLibrary(saved, backup) { file ->
            val migrationTarget = physicalLibraryFile(file)
            blockRepair(file) {
                // A failed upgrade may expose the read-only legacy snapshot or leave startup waiting for retry.
                val load = runCatching { UserLibrary.reloadAfterRestore() }
                if (load.isSuccess) assertLibraryContains("legacy primary")
                assertFalse(migrationTarget.isFile)
                assertEquals(saved, legacyFile(file).readText())
                assertEquals(backup, legacyFile(file, ".bak").readText())
            }

            UserLibrary.reloadAfterRestore()

            assertLibraryContains("legacy primary")
            assertRollbackCheckpoint(file)
            assertEquals("legacy backup", favoriteIn(libraryBackup(file)))
        }
    }

    @Test fun firstEditRetriesMigrationBeforeRemovingLegacyFavorites() {
        for (blocked in listOf("user-library.db", "user-library.rollback.gz")) {
            withLegacyLibrary(library("old").toString(), null) { file ->
                blockStaging(File(file.parentFile, blocked)) {
                    UserLibrary.reloadAfterRestore()
                    assertLibraryContains("old")
                    assertTrue(runCatching { UserLibrary.setFavorites(UserLibrary.favorites.value, false) }.isFailure)
                    assertLibraryContains("old")
                }
                assertEquals(1, UserLibrary.setFavorites(UserLibrary.favorites.value, false))
                assertRollbackCheckpoint(file)
                repeat(2) {
                    UserLibrary.reloadAfterRestore()
                    assertTrue(UserLibrary.favorites.value.isEmpty())
                    assertEquals("old", UserLibrary.playlists.value.single().songs.single().songmid)
                }
            }
        }
    }

    @Test fun failedImportAfterBlockedMigrationCanOnlyRollBackToTheOriginalLibrary() {
        withLegacyLibrary(library("old").toString(), null) { file ->
            val dir = requireNotNull(file.parentFile)
            val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
                override fun getFilesDir() = dir
            }
            val stores = setOf(BackupRestoreTransaction.Store.LIBRARY)
            blockStaging(libraryBackup(file)) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("old")
                assertTrue(runCatching { BackupRestoreTransaction.prepare(context, stores) }.isFailure)
                assertFalse(BackupRestoreTransaction.hasJournal(context))
            }
            val failure = runCatching {
                BackupRestoreTransaction.run(context, {}, stores) {
                    UserLibrary.restoreBackupSections(library("incoming").toString(), setOf("favorites", "playlists"))
                    assertLibraryContains("incoming")
                    throw IOException("abort after import")
                }
            }.exceptionOrNull()
            assertEquals("abort after import", failure?.message)
            assertFalse(BackupRestoreTransaction.hasJournal(context))
            assertLibraryContains("old")
            repeat(2) {
                UserLibrary.reloadAfterRestore()
                assertLibraryContains("old")
            }
        }
    }

    @Test fun aBlockedQuarantineCannotMakeTheDamagedSlotACopySource() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        val damaged = physicalLibraryFile(file)
        val healthy = physicalLibraryFile(libraryBackup(file))
        val before = healthy.readBytes()
        SQLiteDatabase.openDatabase(damaged.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE items SET data=zeroblob(10) WHERE section='favorites'")
        }
        val directory = requireNotNull(file.parentFile)
        assertTrue(directory.setWritable(false, false))
        try {
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("recover")
            assertTrue(damaged.isFile)
            assertTrue(runCatching { UserLibrary.addSearchKeyword("blocked") }.isFailure)
            assertArrayEquals(before, healthy.readBytes())
        } finally {
            check(directory.setWritable(true, true))
        }
        UserLibrary.addSearchKeyword("after repair")
        for (slot in listOf(file, libraryBackup(file))) assertEquals("recover", favoriteIn(slot))
        repeat(2) {
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("recover")
            assertEquals(listOf("after repair", "existing search"), UserLibrary.searchHistory.value)
        }
    }

    @Test fun transactionFailureRollsBackTheLibraryAndBackupOnEveryRetry() = withLibraryDatabase { file ->
        UserLibrary.replaceFromBackup(library("older").toString())
        UserLibrary.replaceFromBackup(library("healthy").toString())
        val backup = libraryBackup(file)
        val healthy = readLibraryFixture(file).toString()
        val older = readLibraryFixture(backup).toString()
        val before = UserLibrary.exportSnapshot()
        val revision = UserLibrary.revisions.value
        assertNotEquals(healthy, older)

        withFailedLibraryWrite(file) {
            repeat(2) {
                assertLibraryWriteFailed { UserLibrary.addSearchKeyword("new edit") }
                assertEquals(before, UserLibrary.exportSnapshot())
                assertEquals(revision, UserLibrary.revisions.value)
                assertEquals(healthy, readLibraryFixture(file).toString())
                assertEquals(older, readLibraryFixture(backup).toString())
            }
        }

        UserLibrary.addSearchKeyword("new edit")
        assertEquals(healthy, readLibraryFixture(backup).toString())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("healthy")
        assertEquals(listOf("new edit", "existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun failedItemWriteKeepsBothSlotsAndMemoryHealthyAndCanRetry() = withLibraryDatabase { file ->
        UserLibrary.replaceFromBackup(library("older").toString())
        UserLibrary.replaceFromBackup(library("healthy").toString())
        val backup = libraryBackup(file)
        val healthy = readLibraryFixture(file).toString()
        val older = readLibraryFixture(backup).toString()
        val before = UserLibrary.exportSnapshot()

        withFailedLibraryWrite(file, table = "items") {
            assertLibraryWriteFailed { UserLibrary.addSearchKeyword("new edit") }
            assertEquals(healthy, readLibraryFixture(file).toString())
            assertEquals(older, readLibraryFixture(backup).toString())
            assertEquals(before, UserLibrary.exportSnapshot())
        }

        UserLibrary.addSearchKeyword("new edit")
        assertEquals(healthy, readLibraryFixture(backup).toString())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("healthy")
        assertEquals("new edit", UserLibrary.searchHistory.value.first())
    }

    @Test fun healthyPrimaryCanSaveAndRebuildADamagedBackup() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        val backup = libraryBackup(file)
        val healthy = readLibraryFixture(file).toString()
        physicalLibraryFile(backup).writeText("damaged backup beside healthy primary")

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        val recovery = UserLibrary.recoveryId
        UserLibrary.addSearchKeyword("new edit")

        assertEquals(healthy, readLibraryFixture(backup).toString())
        UserLibrary.reloadAfterRestore()
        assertEquals(recovery, UserLibrary.recoveryId)
        assertEquals(listOf("new edit", "edit after recovery point", "existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun damagedRowsInTheOlderSlotCannotPoisonTheNextCommit() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        UserLibrary.addSearchKeyword("second edit")
        val older = physicalLibraryFile(libraryBackup(file))
        SQLiteDatabase.openDatabase(older.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE items SET data=zeroblob(10) WHERE section='favorites'")
        }
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        UserLibrary.addSearchKeyword("after damage")
        repeat(2) {
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("recover")
            assertEquals("after damage", UserLibrary.searchHistory.value.first())
            assertEquals("recover", favoriteIn(libraryBackup(file)))
        }
    }

    @Test fun missingTruncatedAndIncompleteBackupsAreRecreatedFromTheLastCommit() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        val backup = libraryBackup(file)
        repeat(3) { step ->
            val previous = readLibraryFixture(file).toString()
            val previousSlot = physicalLibraryFile(backup)
            when (step) {
                0 -> assertTrue(previousSlot.delete())
                1 -> previousSlot.writeBytes(byteArrayOf())
                2 -> SQLiteDatabase.openDatabase(previousSlot.path, null, SQLiteDatabase.OPEN_READWRITE).use {
                    it.execSQL("DROP TABLE items")
                }
            }
            UserLibrary.addSearchKeyword("after damage $step")
            assertEquals(previous, readLibraryFixture(backup).toString())
            UserLibrary.reloadAfterRestore()
            assertEquals("after damage $step", UserLibrary.searchHistory.value.first())
        }
        physicalLibraryFile(file).writeBytes(byteArrayOf())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        assertEquals("after damage 1", UserLibrary.searchHistory.value.first())
    }

    @Test fun damagedDatabaseRemainsReadableFromBackupWhileRepairIsBlocked() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        val backup = libraryBackup(file)
        val healthy = readLibraryFixture(backup).toString()
        val broken = "damaged primary"
        physicalLibraryFile(file).writeText(broken)

        blockRepair(file) {
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("recover")
            assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
            assertTrue(runCatching { UserLibrary.addSearchKeyword("blocked edit") }.isFailure)
            assertEquals(healthy, readLibraryFixture(backup).toString())
            assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
        }

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        assertNotNull(UserLibrary.recoveryId)
        assertDamagedFilePreserved(file, broken)
        UserLibrary.addSearchKeyword("first edit")
        assertEquals(healthy, readLibraryFixture(backup).toString())
        val repaired = readLibraryFixture(file).toString()
        UserLibrary.addSearchKeyword("second edit")
        assertEquals(repaired, readLibraryFixture(backup).toString())
        val recovery = UserLibrary.recoveryId
        UserLibrary.reloadAfterRestore()
        assertEquals(recovery, UserLibrary.recoveryId)
        assertEquals(listOf("second edit", "first edit", "existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun failedFirstWriteWithMissingDatabaseCanBeRetriedFromBackup() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        // Verify the same physical files while reload exposes the healthy copy.
        val primary = physicalLibraryFile(file)
        val backup = physicalLibraryFile(libraryBackup(file))
        val healthy = backup.readBytes()
        assertTrue(primary.delete())

        blockRepair(file) {
            UserLibrary.reloadAfterRestore()
            assertLibraryContains("recover")
            assertTrue(runCatching { UserLibrary.createPlaylist("must not appear") }.isFailure)
            assertFalse(primary.exists())
            assertArrayEquals(healthy, backup.readBytes())
            assertEquals(listOf("saved playlist"), UserLibrary.playlists.value.map { it.name })
        }

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        UserLibrary.createPlaylist("saved after repair")
        UserLibrary.reloadAfterRestore()
        assertEquals(listOf("saved playlist", "saved after repair"), UserLibrary.playlists.value.map { it.name })
    }

    @Test fun failedRestoreCannotPublishIncomingDataOrOverwriteRecoveredBackup() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        physicalLibraryFile(file).writeText("damaged before restore")
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        val before = UserLibrary.exportSnapshot()
        val healthy = readLibraryFixture(libraryBackup(file)).toString()
        val incoming = library("incoming").toString()

        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed { UserLibrary.replaceFromBackup(incoming) }
            assertEquals(before, UserLibrary.exportSnapshot())
            assertEquals(healthy, readLibraryFixture(libraryBackup(file)).toString())
        }

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recover")
        UserLibrary.replaceFromBackup(incoming)
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("incoming")
    }

    @Test fun unreadablePrimaryAndBackupArePreservedAndRecoverySurvivesNewEdits() = withLibraryDatabase { file ->
        seedRecoveryPoint()
        val backup = libraryBackup(file)
        val brokenPrimary = "damaged primary"
        val brokenBackup = "damaged backup"
        physicalLibraryFile(file).writeText(brokenPrimary)
        physicalLibraryFile(backup).writeText(brokenBackup)

        UserLibrary.reloadAfterRestore()

        assertTrue(UserLibrary.favorites.value.isEmpty())
        assertTrue(UserLibrary.playlists.value.isEmpty())
        assertTrue(UserLibrary.searchHistory.value.isEmpty())
        val recovery = UserLibrary.recoveryId
        assertNotNull(recovery)
        assertDamagedFilePreserved(file, brokenPrimary)
        assertDamagedFilePreserved(backup, brokenBackup)
        UserLibrary.addSearchKeyword("offline edit")
        UserLibrary.reloadAfterRestore()
        assertEquals(recovery, UserLibrary.recoveryId)
        assertEquals(listOf("offline edit"), UserLibrary.searchHistory.value)
    }

    private fun seedRecoveryPoint() {
        UserLibrary.replaceFromBackup(library("recover").toString())
        UserLibrary.addSearchKeyword("edit after recovery point")
    }

    private fun library(id: String): JSONObject {
        val song = JSONObject().put("source", "kg").put("songmid", id).put("name", id)
        return JSONObject().put("favorites", JSONArray().put(song))
            .put("playlists", JSONArray().put(JSONObject().put("id", "saved-id").put("name", "saved playlist")
                .put("songs", JSONArray().put(song))))
            .put("searchHistory", JSONArray().put("existing search"))
    }

    private fun assertLibraryContains(id: String) {
        assertEquals(listOf(id), UserLibrary.favorites.value.map { it.songmid })
        assertEquals(setOf("kg_$id"), UserLibrary.favoriteUids.value)
        assertEquals(listOf(id), UserLibrary.playlists.value.single().songs.map { it.songmid })
    }

    private fun favoriteIn(file: File) =
        readLibraryFixture(file).getJSONArray("favorites").getJSONObject(0).getString("songmid")

    private fun legacyFile(file: File, suffix: String = "") = File(file.parentFile, "user-library.json" + suffix)

    private fun assertRollbackCheckpoint(file: File) {
        val root = JSONObject(legacyFile(file).readText())
        assertTrue(root.hasReadableLibraryCollections())
        assertEquals(1, root.getInt("_meloraRollback"))
        for (suffix in listOf(".bak", ".tmp")) assertFalse(legacyFile(file, suffix).exists())
    }

    private fun withLegacyLibrary(primary: String?, backup: String?, test: (File) -> Unit) = withLibraryDatabase { file ->
        for (database in listOf(file, libraryBackup(file)).map(::physicalLibraryFile)) {
            assertTrue(!database.exists() || database.delete())
        }
        primary?.let { legacyFile(file).writeText(it) }
        backup?.let { legacyFile(file, ".bak").writeText(it) }
        test(file)
    }

    private fun blockRepair(file: File, test: () -> Unit) = blockStaging(physicalLibraryFile(file), test)

    private fun blockStaging(target: File, test: () -> Unit) {
        val temporary = File(target.path + ".tmp")
        assertTrue(temporary.mkdir())
        // The path must remain blocked if cleanup tries to remove a stale staging file first.
        File(temporary, "blocker").writeText("blocked migration or repair")
        try {
            test()
        } finally {
            assertTrue(temporary.deleteRecursively())
        }
    }

    private fun assertDamagedFilePreserved(file: File, content: String) {
        assertTrue("应保留损坏的 ${file.name}", file.parentFile?.listFiles().orEmpty().any { candidate ->
            candidate.isFile && candidate.length() == content.toByteArray().size.toLong() && candidate.readText() == content
        })
    }
}
