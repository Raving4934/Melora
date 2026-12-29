package com.leyu.melora.playback

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.sdk.OnlineSong
import kotlinx.coroutines.runBlocking
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryDatabaseEdgeTest {
    private fun drain() = runBlocking { UserLibrary.enqueueWrite {}.await() }

    @Test fun learningStaysLocalAndClearingSongsFencesLatePlayback() = withLibraryDatabase { file ->
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "1").put("singer", "A"))
        val book = OnlineSong(JSONObject(song.raw.toString()).put("isBookChapter", true))
        val start = System.currentTimeMillis() + 1
        val version = UserLibrary.revisions.value
        val exported = UserLibrary.exportSnapshot()
        MusicTaste.record(book, 8000, 180000, true, start)
        MusicTaste.record(song, 8000, 180000, false, start)
        drain()
        assertTrue(UserLibrary.musicSignals.isEmpty())
        MusicTaste.record(song, 174000, 180000, false, start)
        MusicTaste.record(song, 174000, 180000, false, start)
        drain()
        assertEquals(3.0, UserLibrary.musicSignals.single().longTerm, 0.0)
        MusicTaste.shown(listOf(song, book))
        drain()
        val stored = UserLibrary.musicSignals
        assertTrue(stored.single().seen > 0)
        assertEquals(version, UserLibrary.revisions.value)
        assertEquals(exported, UserLibrary.exportSnapshot())
        assertEquals(stored, LibraryDatabase.load(file).snapshot.signals)
        UserLibrary.replaceFromSync(JSONObject(exported))
        UserLibrary.clearRecents(RecentCategory.PROGRAMS)
        assertEquals(stored, UserLibrary.musicSignals)
        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed { UserLibrary.clearRecents(RecentCategory.SONGS) }
            assertEquals(stored, UserLibrary.musicSignals)
        }
        assertTrue(UserLibrary.clearRecents(RecentCategory.SONGS))
        MusicTaste.record(song, 4000, 180000, true, start)
        drain()
        assertTrue(UserLibrary.musicSignals.isEmpty())
        assertTrue(LibraryDatabase.load(file).snapshot.signals.isEmpty())
    }

    @Test fun shortTrackSkipLowersPreferenceAndCompletionKeepsItsScore() = withLibraryDatabase {
        val skipped = OnlineSong(song("short-skip"))
        val completed = OnlineSong(song("short-complete"))
        val started = System.currentTimeMillis() + 1
        MusicTaste.record(skipped, 8_000, 15_000, skipped = true, startedAt = started)
        MusicTaste.record(completed, 8_000, 8_500, skipped = false, startedAt = started)
        drain()
        assertEquals(
            mapOf(skipped.audioUid to -4.0, completed.audioUid to 3.0),
            UserLibrary.musicSignals.associate { it.uid to it.shortTerm },
        )
    }

    @Test fun eitherSlotCanRecoverWhenTheOtherLacksGeneration() {
        assertRecoversFromDamagedSlot(::removeGeneration)
    }

    @Test fun eitherSlotCanRecoverWhenTheOtherLacksItemData() {
        assertRecoversFromDamagedSlot(::removeItemData)
    }

    @Test fun rollbackUsesHealthyBackupWhenTheStagedPrimaryLacksItemData() = withLibraryDatabase { file ->
        seedSlots()
        val expected = storedFavorite(libraryBackup(file))
        val directory = requireNotNull(file.parentFile)
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getFilesDir(): File = directory
        }
        val journal = BackupRestoreTransaction.directory(context)
        try {
            BackupRestoreTransaction.prepare(context, setOf(BackupRestoreTransaction.Store.LIBRARY))
            removeItemData(journal.resolve(LibraryDatabase.NAME))
            UserLibrary.replaceFromBackup(favorites("uncommitted").toString())

            BackupRestoreTransaction.recover(context)

            assertFalse(journal.exists())
            assertEquals(expected, UserLibrary.favorites.value.single().songmid)
            assertNotNull(UserLibrary.recoveryId)
        } finally {
            // 测试失败时也解除恢复写入屏障，避免影响后续用例。
            check(journal.deleteRecursively())
            BackupRestoreTransaction.recover(context)
        }
    }

    @Test fun rollbackRejectsBothSlotsWhenNeitherHasAGenerationColumn() = withLibraryDatabase { file ->
        removeGeneration(file)
        removeGeneration(libraryBackup(file))

        val failure = runCatching { LibraryDatabase.rollbackFiles(requireNotNull(file.parentFile)) }.exceptionOrNull()

        assertEquals("恢复日志中的用户库损坏", failure?.message)
    }

    @Test fun eitherSlotWithANewerVersionIsPreserved() {
        for (newerIsPrimary in listOf(true, false)) {
            withLibraryDatabase { file ->
                seedSlots()
                val backup = libraryBackup(file)
                val newer = if (newerIsPrimary) file else backup
                removeGeneration(newer)
                editSlot(newer) { version += 1 }
                val originals = listOf(file, backup).associateWith(File::readBytes)

                val failure = runCatching { UserLibrary.reloadAfterRestore() }.exceptionOrNull()

                assertEquals("请使用新版应用读取用户库", failure?.message)
                val rollback = runCatching { LibraryDatabase.rollbackFiles(requireNotNull(file.parentFile)) }
                assertEquals("请使用新版应用读取用户库", rollback.exceptionOrNull()?.message)
                originals.forEach { (slot, bytes) -> assertArrayEquals(slot.name, bytes, slot.readBytes()) }
            }
        }
    }

    @Test fun longImportedPlaylistIdsKeepTheirOwnSongsAfterReload() = withLibraryDatabase {
        val firstId = "x".repeat(3 * 1024 * 1024)
        val secondId = firstId.dropLast(1) + "y"
        importPlaylists(
            playlist(firstId, "first", "first-1", "first-2"),
            playlist(secondId, "second", "second-1"),
        )

        UserLibrary.reloadAfterRestore()

        val playlists = UserLibrary.playlists.value
        assertEquals(listOf("first", "second"), playlists.map { it.name })
        assertPlaylist(playlists[0], firstId, "first-1", "first-2")
        assertPlaylist(playlists[1], secondId, "second-1")
    }

    @Test fun longLegacyTextSectionPreservesMultibyteIdAndSongs() = withLibraryDatabase { file ->
        // 每次重复占 8 个 UTF-8 字节。6 字节的 songs: 前缀使汉字跨过 256 KiB 分块边界。
        val id = "x曲🎵".repeat(3 * 1024 * 1024 / 8)
        editSlot(physicalLibraryFile(file)) {
            execSQL("DROP TABLE items")
            execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY,section TEXT NOT NULL,pos INTEGER NOT NULL,data BLOB NOT NULL)")
            execSQL("CREATE INDEX items_order ON items(section,pos)")
            version = 1
            execSQL(
                "INSERT INTO items(section,pos,data) VALUES('playlists',0,?)",
                arrayOf<Any>(playlist(id, "legacy").toString().toByteArray()),
            )
            execSQL(
                "INSERT INTO items(section,pos,data) VALUES(?,0,?)",
                arrayOf<Any>("songs:$id", song("legacy-1").toString().toByteArray()),
            )
        }

        UserLibrary.reloadAfterRestore()

        assertPlaylist(UserLibrary.playlists.value.single(), id, "legacy-1")
    }

    private fun assertRecoversFromDamagedSlot(damage: (File) -> Unit) {
        for (damagedIsPrimary in listOf(true, false)) {
            withLibraryDatabase { file ->
                seedSlots()
                val backup = libraryBackup(file)
                val damaged = if (damagedIsPrimary) file else backup
                val survivor = LibraryDatabase.other(damaged)
                val expected = storedFavorite(survivor)
                damage(damaged)
                val damagedBytes = damaged.readBytes()

                UserLibrary.reloadAfterRestore()

                assertEquals(expected, UserLibrary.favorites.value.single().songmid)
                assertEquals(expected, storedFavorite(damaged))
                val recovery = UserLibrary.recoveryId
                assertNotNull(recovery)
                val preserved = requireNotNull(file.parentFile?.listFiles()).single {
                    it.name.startsWith(damaged.name + ".corrupt-") && !it.name.endsWith("-journal")
                }
                assertArrayEquals(damagedBytes, preserved.readBytes())

                UserLibrary.addSearchKeyword("after recovery")
                UserLibrary.addSearchKeyword("second write")
                UserLibrary.reloadAfterRestore()

                assertEquals(expected, UserLibrary.favorites.value.single().songmid)
                assertEquals(listOf("second write", "after recovery"), UserLibrary.searchHistory.value)
                assertEquals(recovery, UserLibrary.recoveryId)
            }
        }
    }

    private fun seedSlots() {
        UserLibrary.replaceFromBackup(favorites("older").toString())
        UserLibrary.replaceFromBackup(favorites("latest").toString())
    }

    private fun favorites(id: String) = JSONObject().put("favorites", JSONArray().put(song(id)))

    private fun storedFavorite(slot: File): String =
        LibraryDatabase.read(slot).getJSONArray("favorites").getJSONObject(0).getString("songmid")

    private fun song(id: String) = JSONObject().put("source", "kg").put("songmid", id)

    private fun playlist(id: String, name: String, vararg songs: String) =
        JSONObject().put("id", id).put("name", name).put("songs", JSONArray(songs.map(::song)))

    private fun importPlaylists(vararg playlists: JSONObject) {
        val library = JSONObject().put("playlists", JSONArray(playlists.toList()))
        val backup = parseBackupDocument(JSONObject().put("library", library))
        UserLibrary.restoreBackupSections(requireNotNull(backup.library), BackupSection.PLAYLISTS.libraryKeys)
    }

    private fun assertPlaylist(playlist: UserLibrary.UserPlaylist, id: String, vararg songs: String) {
        assertTrue("歌单 ${playlist.name} 的 ID 未完整恢复", playlist.id == id)
        assertEquals(songs.toList(), playlist.songs.map { it.songmid })
    }

    private fun removeGeneration(file: File) = editSlot(file) {
        execSQL("CREATE TABLE incomplete_meta(id INTEGER PRIMARY KEY,cleared INTEGER,recovery TEXT)")
        execSQL("INSERT INTO incomplete_meta SELECT id,cleared,recovery FROM meta")
        execSQL("DROP TABLE meta")
        execSQL("ALTER TABLE incomplete_meta RENAME TO meta")
    }

    private fun removeItemData(file: File) = editSlot(file) {
        execSQL("CREATE TABLE incomplete_items(id INTEGER PRIMARY KEY,section TEXT NOT NULL,pos INTEGER NOT NULL,span INTEGER NOT NULL)")
        execSQL("INSERT INTO incomplete_items SELECT id,section,pos,span FROM items")
        execSQL("DROP TABLE items")
        execSQL("ALTER TABLE incomplete_items RENAME TO items")
        execSQL("CREATE INDEX items_order ON items(section,pos)")
    }

    private fun editSlot(file: File, edit: SQLiteDatabase.() -> Unit) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.edit() }
    }
}
