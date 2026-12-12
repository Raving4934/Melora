package com.leyu.melora.playback

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UserLibraryRecoveryTest {
    @Test fun invalidPrimaryCollectionsDoNotHideOrReplaceTheLastHealthyBackup() = isolated { storage ->
        val saved = library("recovered").toString(2)
        storage.primary.writeText("""{"favorites":"damaged","searchHistory":["unrelated"]}""")
        storage.backup.writeText(saved)

        UserLibrary.reloadAfterRestore()

        assertLibraryContains("recovered")
        UserLibrary.addSearchKeyword("first save after recovery")
        assertEquals(saved, storage.backup.readText())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recovered")
    }

    @Test fun invalidPlaylistTrackListRecoversTheCompletePriorPlaylist() = isolated { storage ->
        storage.primary.writeText(library("partial").apply {
            getJSONArray("playlists").getJSONObject(0).put("songs", JSONObject())
        }.toString())
        storage.backup.writeText(library("recovered").toString())

        UserLibrary.reloadAfterRestore()

        assertLibraryContains("recovered")
    }

    @Test fun malformedRowsDoNotDisplaceTheLastHealthyBackup() = isolated { storage ->
        val saved = library("recovered").toString(2)
        val malformed = listOf(
            library("partial").put("favorites", JSONArray().put(false)),
            library("partial").apply { getJSONArray("favorites").getJSONObject(0).remove("songmid") },
            library("partial").apply { getJSONArray("playlists").getJSONObject(0).getJSONArray("songs").put(false) },
        )
        for (root in malformed) {
            storage.primary.writeText(root.toString())
            storage.backup.writeText(saved)

            UserLibrary.reloadAfterRestore()

            assertLibraryContains("recovered")
            UserLibrary.addSearchKeyword("after recovery")
            assertEquals(saved, storage.backup.readText())
        }
    }

    @Test fun olderLocalRowsWithMissingOptionalFieldsStillWinOverAnOlderBackup() = isolated { storage ->
        val local = JSONObject().put("source", "local").put("songmid", 42).put("name", "")
        val root = JSONObject().put("favorites", JSONArray().put(local))
            .put("recents", JSONArray().put(local))
            .put("playlists", JSONArray().put(JSONObject().put("id", "legacy").put("name", "旧歌单")
                .put("songs", JSONArray().put(local)))
                .put(JSONObject().put("id", "unlinked").put("name", "旧来源歌单")
                    .put("songs", JSONArray().put(local)).put("importSource", "失效的旧来源")))
        storage.primary.writeText(root.toString())
        storage.backup.writeText(library("stale").toString())

        UserLibrary.reloadAfterRestore()

        assertEquals("local_42", UserLibrary.favorites.value.single().uid)
        assertEquals("local_42", UserLibrary.recents.value.single().uid)
        assertEquals(listOf("旧歌单", "旧来源歌单"), UserLibrary.playlists.value.map { it.name })
        assertTrue(UserLibrary.playlists.value.all { it.songs.single().uid == "local_42" && it.importSource == null })
    }

    @Test fun invalidCollectionWithoutAHealthyBackupKeepsOtherReadablePrimaryData() = isolated { storage ->
        storage.primary.writeText(library("salvaged").put("recents", false).toString())
        storage.backup.writeText("""{"playlists":false}""")

        UserLibrary.reloadAfterRestore()

        assertLibraryContains("salvaged")
        assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun corruptPrimaryLoadsBackupWithoutRequiringARepairWrite() = isolated { storage ->
        val saved = library("recovered").toString(2)
        storage.primary.writeText("{broken primary")
        storage.backup.writeText(saved)
        // 读取期间不能因为临时文件不可写而拒绝健康备份。
        assertTrue(storage.temporary.mkdir())

        UserLibrary.reloadAfterRestore()

        assertLibraryContains("recovered")
        assertEquals("{broken primary", storage.primary.readText())
        assertEquals(saved, storage.backup.readText())
        assertTrue(storage.temporary.isDirectory)
    }

    @Test fun missingPrimaryLoadsBackupAndTheFirstSaveKeepsItsOriginalBytes() = isolated { storage ->
        val saved = library("recovered").toString(2)
        assertTrue(storage.primary.delete())
        storage.backup.writeText(saved)

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recovered")
        assertFalse(storage.primary.exists())

        UserLibrary.addSearchKeyword("first save")

        assertEquals(saved, storage.backup.readText())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recovered")
        assertEquals(listOf("first save", "existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun temporaryWriteFailureKeepsTheHealthyPrimaryEligibleForBackupOnRetry() = isolated { storage ->
        UserLibrary.replaceFromBackup(library("older").toString())
        UserLibrary.replaceFromBackup(library("healthy").toString())
        val healthy = storage.primary.readText()
        val older = storage.backup.readText()
        val before = UserLibrary.exportSnapshot()
        assertNotEquals(healthy, older)
        assertTrue(storage.temporary.mkdir())
        File(storage.temporary, "blocker").writeText("keep the failed temporary directory")

        assertThrows(IOException::class.java) { UserLibrary.addSearchKeyword("new edit") }

        assertEquals(healthy, storage.primary.readText())
        assertEquals(older, storage.backup.readText())
        assertEquals(before, UserLibrary.exportSnapshot())
        assertTrue(storage.temporary.deleteRecursively())
        // 不重新加载：保存失败不能让仍健康的主文件失去滚动备份资格。
        UserLibrary.addSearchKeyword("new edit")
        assertEquals(healthy, storage.backup.readText())
        assertEquals("new edit", UserLibrary.searchHistory.value.first())

        storage.primary.writeText("{later damage")
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("healthy")
        assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun backupWriteFailureDoesNotDisableRollingTheHealthyPrimaryOnRetry() = isolated { storage ->
        UserLibrary.replaceFromBackup(library("older").toString())
        UserLibrary.replaceFromBackup(library("healthy").toString())
        val healthy = storage.primary.readText()
        val before = UserLibrary.exportSnapshot()
        assertTrue(storage.backup.delete())
        assertTrue(storage.backup.mkdir())
        File(storage.backup, "blocker").writeText("make the backup destination unreplaceable")

        assertThrows(IOException::class.java) { UserLibrary.addSearchKeyword("new edit") }

        assertEquals(healthy, storage.primary.readText())
        assertEquals(before, UserLibrary.exportSnapshot())
        assertTrue(storage.backup.isDirectory)
        assertFalse(storage.temporary.exists())
        assertTrue(storage.backup.deleteRecursively())
        // 真实 copyTo 失败后直接重试，必须重新写出备份，不能跳过复制。
        UserLibrary.addSearchKeyword("new edit")
        assertEquals(healthy, storage.backup.readText())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("healthy")
        assertEquals("new edit", UserLibrary.searchHistory.value.first())
    }

    @Test fun failedRepairSavesPreserveBackupAndMemoryUntilRetrySucceeds() = isolated { storage ->
        val saved = library("recovered").toString(2)
        storage.primary.writeText("{broken primary")
        storage.backup.writeText(saved)
        UserLibrary.reloadAfterRestore()
        val before = UserLibrary.exportSnapshot()
        val failed = storage.failFinalMove {
            // 到达真实原子替换边界时，新快照已经写完，健康备份仍不能被坏主文件覆盖。
            assertEquals(saved, storage.backup.readText())
            assertTrue(storage.temporary.isFile)
            assertEquals("first save", JSONObject(storage.temporary.readText()).getJSONArray("searchHistory").getString(0))
        }

        repeat(2) {
            assertThrows(IOException::class.java) { UserLibrary.addSearchKeyword("first save") }
            assertEquals(before, UserLibrary.exportSnapshot())
            assertEquals(saved, storage.backup.readText())
            assertEquals("{broken primary", storage.primary.readText())
            assertFalse(storage.temporary.exists())
        }
        assertEquals(2, failed.moves)

        storage.bindPrimary()
        // 重新从磁盘读取，不依赖上一次进程/加载留下的主文件可信标记。
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recovered")
        assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
        UserLibrary.addSearchKeyword("first save")
        assertEquals(saved, storage.backup.readText())
        val repaired = storage.primary.readText()

        UserLibrary.addSearchKeyword("second save")
        assertEquals(repaired, storage.backup.readText())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recovered")
        assertEquals(listOf("second save", "first save", "existing search"), UserLibrary.searchHistory.value)
    }

    @Test fun failedFirstSaveWithMissingPrimaryStillRestoresFromBackup() = isolated { storage ->
        val saved = library("recovered").toString(2)
        assertTrue(storage.primary.delete())
        storage.backup.writeText(saved)
        UserLibrary.reloadAfterRestore()
        storage.failFinalMove { assertEquals(saved, storage.backup.readText()) }

        assertThrows(IOException::class.java) { UserLibrary.createPlaylist("must not appear") }

        assertFalse(storage.primary.exists())
        assertEquals(saved, storage.backup.readText())
        assertEquals(listOf("saved playlist"), UserLibrary.playlists.value.map { it.name })
        storage.bindPrimary()
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("recovered")
        assertEquals(listOf("saved playlist"), UserLibrary.playlists.value.map { it.name })
    }

    @Test fun failedReplacementDoesNotPublishTheIncomingLibraryOrOverwriteRecoveredBackup() = isolated { storage ->
        val saved = library("recovered").toString(2)
        storage.primary.writeText("{broken primary")
        storage.backup.writeText(saved)
        UserLibrary.reloadAfterRestore()
        storage.failFinalMove { assertEquals(saved, storage.backup.readText()) }

        assertThrows(IOException::class.java) { UserLibrary.replaceFromBackup(library("incoming").toString()) }

        assertLibraryContains("recovered")
        assertEquals(saved, storage.backup.readText())
        storage.bindPrimary()
        UserLibrary.replaceFromBackup(library("incoming").toString())
        assertEquals(saved, storage.backup.readText())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("incoming")
    }

    @Test fun reloadIgnoresUncommittedTemporarySnapshotAndRecoversTheBackupAgain() = isolated { storage ->
        val saved = library("committed").toString(2)
        storage.primary.writeText("{broken primary")
        storage.backup.writeText(saved)
        // 进程在临时文件 fsync 后、主文件替换前终止时留下的磁盘状态。
        storage.temporary.writeText(library("not committed").toString())

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("committed")
        UserLibrary.addSearchKeyword("after restart")

        assertFalse(storage.temporary.exists())
        assertEquals(saved, storage.backup.readText())
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("committed")
        assertEquals("after restart", UserLibrary.searchHistory.value.first())
    }

    @Test fun successfulPrimarySaveCanRecoverAgainAfterLaterPrimaryDamage() = isolated { storage ->
        UserLibrary.replaceFromBackup(library("healthy").toString())
        val saved = storage.primary.readText()
        UserLibrary.addSearchKeyword("later edit")
        assertEquals(saved, storage.backup.readText())
        storage.primary.writeText("{later damage")

        UserLibrary.reloadAfterRestore()
        assertLibraryContains("healthy")
        storage.failFinalMove { assertEquals(saved, storage.backup.readText()) }
        assertThrows(IOException::class.java) { UserLibrary.addSearchKeyword("failed retry") }

        assertEquals(saved, storage.backup.readText())
        storage.bindPrimary()
        UserLibrary.reloadAfterRestore()
        assertLibraryContains("healthy")
        assertEquals(listOf("existing search"), UserLibrary.searchHistory.value)
    }

    private fun library(id: String): JSONObject {
        val song = JSONObject().put("source", "kg").put("songmid", id).put("name", id)
        return JSONObject()
            .put("favorites", JSONArray().put(song))
            .put("playlists", JSONArray().put(JSONObject().put("id", "saved-id").put("name", "saved playlist")
                .put("songs", JSONArray().put(song))))
            .put("searchHistory", JSONArray().put("existing search"))
    }

    private fun assertLibraryContains(id: String) {
        assertEquals(listOf(id), UserLibrary.favorites.value.map { it.songmid })
        assertEquals(listOf("kg_$id"), UserLibrary.favoriteUids.value.toList())
        assertEquals(listOf(id), UserLibrary.playlists.value.single().songs.map { it.songmid })
    }

    private class Storage(val primary: File, private val bind: (File) -> Unit) {
        val backup: File get() = File(primary.parentFile, "${primary.name}.bak")
        val temporary: File get() = File(primary.parentFile, "${primary.name}.tmp")
        fun bindPrimary() = bind(primary)
        fun failFinalMove(check: () -> Unit): FailingMoveFile = FailingMoveFile(primary, check).also(bind)
    }

    /** 执行真实生产读写，只在最终 Files.move 取目标 Path 时注入可重试的 I/O 失败。 */
    private class FailingMoveFile(file: File, private val check: () -> Unit) : File(file.path) {
        var moves = 0
            private set
        override fun toPath(): Path {
            moves++
            check()
            throw IOException("Injected final atomic move failure")
        }
    }

    private fun isolated(block: (Storage) -> Unit) = synchronized(BackupStateLock.monitor) {
        val fileField = UserLibrary::class.java.getDeclaredField("file").apply { isAccessible = true }
        val primaryField = UserLibrary::class.java.getDeclaredField("hasReadablePrimary").apply { isAccessible = true }
        val previousFile = fileField.get(UserLibrary)
        val previousPrimary = primaryField.getBoolean(UserLibrary)
        val snapshot = UserLibrary.exportSnapshot()
        val directory = Files.createTempDirectory("melora-library-recovery").toFile()
        val file = File(directory, "user-library.json")
        val storage = Storage(file) { fileField.set(UserLibrary, it) }
        try {
            storage.bindPrimary()
            UserLibrary.replaceFromBackup("{}")
            block(storage)
        } finally {
            try {
                // 故障目标/临时目录不能妨碍恢复测试之前的全局内存快照。
                storage.bindPrimary()
                storage.temporary.deleteRecursively()
                if (storage.backup.isDirectory) storage.backup.deleteRecursively()
                UserLibrary.replaceFromBackup(snapshot)
            } finally {
                fileField.set(UserLibrary, previousFile)
                primaryField.setBoolean(UserLibrary, previousPrimary)
                directory.deleteRecursively()
            }
        }
    }
}
