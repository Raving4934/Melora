package com.leyu.melora.playback

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WebDavSyncLedgerTest {
    @get:Rule val temporary = TemporaryFolder()
    private class Server : RecordFiles {
        val files = linkedMapOf<String, String>()
        var loseReply = false
        var truncate = false
        var writes = 0
        var listing: List<String>? = null
        var listFailure: IOException? = null
        var readFailure: IOException? = null
        var unavailable: String? = null
        var deleteForbidden = false
        override suspend fun listNames(): List<String> {
            listFailure?.let { throw it }
            return listing ?: files.keys.toList().reversed()
        }
        override suspend fun read(name: String): String? {
            readFailure?.let { throw it }
            if (name == unavailable) throw IOException("server unavailable")
            return files[name]
        }
        override suspend fun writeFile(name: String, text: String) {
            files[name] = if (truncate) text.take(text.length / 2) else text
            writes++
            if (loseReply) { loseReply = false; throw IOException("response lost") }
        }
        override suspend fun deleteFile(name: String) {
            if (deleteForbidden) throw IOException("DELETE forbidden")
            files.remove(name)
        }
    }

    private class Device(val folder: File, n: Int) {
        val id = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
        var data = songs()
        var interruptApply = false
        var recoveryId: String? = null
        var conflicts = emptyList<RecordConflict>()
        suspend fun sync(server: Server, choices: Map<String, Boolean> = emptyMap(), legacy: Server? = null) {
            conflicts = WebDavSyncLedger(folder, recoveryId).sync(id, server, { data }, { expected, next, prepare, commit ->
                if (!RecordSyncMerge.contentEquals(data, expected)) false else {
                    prepare()
                    data = next
                    if (interruptApply) { interruptApply = false; error("process killed") }
                    commit()
                    true
                }
            }, choices, legacy)
        }
    }
    private fun device(n: Int) = Device(temporary.newFolder(), n)

    @Test fun libraryFallbackKeepsOfflineEditsAcrossInterruptedRepairAndAllowsLaterDeletes() = runBlocking {
        val server = Server()
        val phone = device(1).apply { data = songs("saved") }
        val tablet = device(2)
        phone.sync(server)
        tablet.sync(server)
        phone.recoveryId = "recovered"
        phone.data = songs("offline")
        phone.interruptApply = true
        assertEquals("process killed", runCatching { phone.sync(server) }.exceptionOrNull()?.message)
        phone.interruptApply = false
        phone.sync(server)
        tablet.sync(server)
        assertEquals(setOf("offline", "saved"), ids(tablet.data))
        phone.data = songs("offline")
        phone.sync(server)
        tablet.sync(server)
        assertEquals(setOf("offline"), ids(tablet.data))
    }

    @Test fun incompletePlaylistAfterFallbackRequiresAChoiceBeforeRemovingMembers() = runBlocking {
        val server = Server()
        val phone = device(1).apply { data = playlist("list", "1", "2") }
        val tablet = device(2)
        phone.sync(server)
        val writes = server.writes
        phone.recoveryId = "recovered"
        phone.data = playlist("list", "1")
        phone.sync(server)
        assertEquals(writes, server.writes)
        val conflict = phone.conflicts.single()
        phone.sync(server, mapOf(conflict.key to false))
        tablet.sync(server)
        assertTrue(phone.conflicts.isEmpty())
        assertEquals(setOf("1", "2"), tracks(phone.data))
        assertEquals(tracks(phone.data), tracks(tablet.data))
    }

    @Test fun sameNumberFavoriteConflictConvergesAndDoesNotRepeat() = runBlocking {
        val server = Server()
        val music = device(1)
        val chapter = device(2)
        music.data = songs("42")
        chapter.data = songs("42").apply {
            getJSONObject("library").getJSONArray("favorites").getJSONObject(0).put("isBookChapter", true)
        }
        music.sync(server)
        chapter.sync(server)
        music.sync(server)
        val choice = chapter.conflicts.single()
        assertEquals(choice.key, music.conflicts.single().key)
        chapter.sync(server, mapOf(choice.key to choice.localLabel.contains("章节")))
        music.sync(server)
        assertTrue(music.conflicts.isEmpty() && chapter.conflicts.isEmpty())
        assertTrue(music.data.getJSONObject("library").getJSONArray("favorites").getJSONObject(0).getBoolean("isBookChapter"))
        val writes = server.writes
        chapter.sync(server)
        music.sync(server)
        assertEquals(writes, server.writes)
    }

    @Test fun recordsFolderWorksWithoutRootPermissionAndLaterImportsOldDeviceRecords() = runBlocking {
        val root = Server()
        val records = Server()
        val oldDevice = device(1).apply { data = songs("old-root") }
        oldDevice.sync(root)
        val forbidden = WebDavException("旧目录无权限", 403)
        root.listFailure = forbidden
        root.readFailure = forbidden
        val phone = device(2).apply { data = songs("phone") }
        phone.sync(records, legacy = root)
        assertEquals(setOf("phone"), ids(phone.data))
        phone.data = songs("phone", "updated")
        phone.sync(records, legacy = root)
        assertEquals(setOf("phone", "updated"), ids(phone.data))
        assertEquals(1, records.files.size)

        root.listFailure = null
        root.readFailure = null
        phone.sync(records, legacy = root)
        assertEquals(setOf("phone", "updated", "old-root"), ids(phone.data))
        assertEquals(2, records.files.size)
    }

    @Test fun grantingRootPermissionLaterImportsV1OnceWithoutReintroducingDeletedRecords() = runBlocking {
        val root = Server().apply {
            files["melora-records-v1.json"] = songs("older", "deleted").toString()
        }
        val records = Server()
        val forbidden = WebDavException("旧目录无权限", 403)
        root.listFailure = forbidden
        root.readFailure = forbidden
        val phone = device(1).apply { data = songs("phone", "deleted") }
        phone.sync(records, legacy = root)
        phone.data = songs("edited-offline", "phone")
        phone.sync(records, legacy = root)
        assertEquals(setOf("edited-offline", "phone"), ids(phone.data))

        // 旧版可能已经在首次拒绝后创建了没有迁移标记的 checkout。
        val checkout = File(phone.folder, "checkout.json")
        checkout.writeText(JSONObject(checkout.readText()).apply { remove("legacyChecked") }.toString())
        val restarted = Device(phone.folder, 1).apply { data = phone.data }
        root.listFailure = null
        root.readFailure = null
        restarted.sync(records, legacy = root)
        val expected = setOf("edited-offline", "phone", "older")
        assertEquals(expected, ids(restarted.data))
        assertTrue(restarted.conflicts.isEmpty())
        val tablet = device(2)
        tablet.sync(records, legacy = root)
        assertEquals(expected, ids(tablet.data))

        val writes = records.writes
        root.files["melora-records-v1.json"] = songs("later-recreated").toString()
        restarted.sync(records, legacy = root)
        tablet.sync(records, legacy = root)
        assertEquals(expected, ids(tablet.data))
        assertEquals(writes, records.writes)
    }

    @Test fun rootNetworkErrorsStillFailSyncRatherThanAppearingToLoseRemoteRecords() = runBlocking {
        val root = Server().apply { listFailure = WebDavException("网络失败", 503) }
        val records = Server()
        val failure = runCatching { device(1).sync(records, legacy = root) }.exceptionOrNull()
        assertEquals(503, (failure as? WebDavException)?.status)
        assertTrue(records.files.isEmpty())
    }

    @Test fun recordDirectoryMigrationKeepsTheCheckoutAndImportsLateOldClientUpdates() = runBlocking {
        val root = Server().apply { deleteForbidden = true }
        val records = Server()
        val phone = device(1)
        val tablet = device(2)
        phone.data = songs("phone")
        phone.sync(root)
        val obsolete = root.files.keys.single()
        phone.data = songs("phone", "another")
        phone.sync(root)
        tablet.data = songs("tablet")
        tablet.sync(root)
        phone.sync(root)
        val old = root.files.toMap()

        phone.data = songs("tablet") // Offline deletion must survive the directory change.
        phone.sync(records, legacy = root)
        assertEquals(setOf("tablet"), ids(phone.data))
        assertEquals(old, root.files)
        assertEquals(2, records.files.size)
        val writes = records.writes
        root.deleteForbidden = false
        phone.sync(records, legacy = root)
        assertEquals(old - obsolete, root.files)
        assertEquals(writes, records.writes)

        tablet.data = songs("phone", "another", "tablet", "late")
        tablet.sync(root)
        phone.sync(records, legacy = root)
        val newcomer = device(3)
        newcomer.sync(records)
        assertEquals(setOf("tablet", "late"), ids(newcomer.data))
    }

    @Test fun oldVersionIsPrunedOnlyAfterNewUploadIsReadableAndListed() = runBlocking {
        val records = Server()
        val phone = device(1)
        val tablet = device(2)
        phone.data = songs("old")
        phone.sync(records)
        tablet.data = songs("tablet")
        tablet.sync(records)
        val original = records.files.keys.toSet()

        phone.data = songs("old", "tablet", "new")
        records.listing = original.toList()
        phone.sync(records)
        assertTrue(records.files.keys.containsAll(original))

        records.listing = null
        phone.sync(records)
        assertEquals(2, records.files.size)
        assertEquals(1, records.files.keys.count { it in original })

        phone.data = songs("tablet", "new", "newer")
        phone.sync(records)
        assertEquals("Clean up in the same successful sync", 2, records.files.size)
    }

    @Test fun upgradesOwnLegacyPackedAncestorWithoutAnotherLocalEdit() = runBlocking {
        val records = Server()
        val phone = device(1)
        val creator = device(2)
        creator.data = playlist("原名", "one", "two")
        creator.sync(records)
        phone.sync(records)
        phone.data = playlist("改名", "one", "two")
        phone.sync(records)
        val head = records.files.keys.single { it.contains(phone.id) }
        val old = backupObject(records.files.remove(head)!!)
        val ancestor = old.getJSONArray("edits").getJSONArray(0).getJSONObject(4)
        val original = ancestor.getJSONArray("songs")
        val sparse = JSONArray((0 until original.length()).map { index ->
            val song = original.getJSONObject(index)
            JSONObject().put("source", song.get("source")).put("songmid", song.get("songmid"))
        })
        sparse.getJSONObject(0).put("meloraRecordAncestorSongs", original.toString())
        ancestor.put("songs", sparse)
        val body = old.toString()
        val legacy = "melora-records-v2-${phone.id}-1-${body.sha256Hex()}.json"
        records.files[legacy] = body
        val checkout = File(phone.folder, "checkout.json")
        checkout.writeText(checkout.readText().replace(head, legacy))
        assertTrue(RecordReplica.decode(legacy, body).legacyPackedAncestors)

        phone.sync(records)
        val (updatedName, updatedBody) = records.files.entries.single { it.key.contains(phone.id) }
        val updated = RecordReplica.decode(updatedName, updatedBody)
        assertEquals(2L, updated.sequence)
        assertFalse(updated.legacyPackedAncestors)
        assertTrue(RecordSyncMerge.contentEquals(
            original, updated.edits.getValue(RecordKey("playlists", "list")).before?.getJSONArray("songs"),
        ))
        val seen = device(3)
        seen.sync(records)
        assertEquals("改名", seen.data.playlist().getString("name"))
        assertEquals(setOf("one", "two"), tracks(seen.data))
    }

    @Test fun combinedLargePlaylistsConvergeAcrossInterruptedLocalApply() = runBlocking {
        val server = Server()
        val phone = device(1)
        val tablet = device(2)
        phone.sync(server)
        tablet.sync(server)
        fun largePlaylist(id: String) = RecordSyncMerge.project(
            JSONObject().put("playlists", JSONArray().put(
                JSONObject().put("id", id).put("name", id).put("songs", JSONArray(largePlaylistSongs(id))),
            )),
            JSONArray(),
        )
        phone.data = largePlaylist("phone")
        tablet.data = largePlaylist("tablet")
        phone.sync(server)
        tablet.interruptApply = true
        assertEquals("process killed", runCatching { tablet.sync(server) }.exceptionOrNull()?.message)
        assertEquals(1, server.files.size)
        assertEquals(2, tablet.data.getJSONObject("library").getJSONArray("playlists").length())
        assertThrows(BackupJsonStructureLimit::class.java) { backupObject(tablet.data.toString()) }

        val restarted = Device(tablet.folder, 2).apply { data = tablet.data }
        restarted.sync(server)
        phone.sync(server)
        assertTrue(RecordSyncMerge.contentEquals(phone.data, restarted.data))
        val lists = restarted.data.getJSONObject("library").getJSONArray("playlists")
        assertEquals(setOf("phone", "tablet"), List(lists.length()) { lists.getJSONObject(it).getString("id") }.toSet())
        repeat(lists.length()) { assertEquals(4_000, lists.getJSONObject(it).getJSONArray("songs").length()) }
        assertEquals(2, server.files.size)
        assertTrue(server.files.all { (name, text) -> RecordReplica.decode(name, text).edits.size == 1 })
        val sections = setOf(BackupSection.PLAYLISTS)
        val persisted = RecordSyncMerge.applyLibrary(JSONObject(), restarted.data)
        val entries = encodeBackupEntries(JSONObject().put("library", persisted), sections)
        val archive = encodeBackupArchive(BackupOrigin("测试手机", "0.3.0"), 1796000000000L, entries)
        val backup = decodeBackup(archive)
        assertEquals(sections, backup.availableSections)
        assertTrue(RecordSyncMerge.contentEquals(lists, JSONObject(requireNotNull(backup.library)).getJSONArray("playlists")))
        // 在同一设备编辑两份大歌单后，须完整发布自己改过的两行。回包丢失后仍复用已暂存的版本。
        val renamed = (0 until lists.length()).map(lists::getJSONObject).single { it.getString("id") == "phone" }
        renamed.put("name", "平板重命名后的歌单")
        server.loseReply = true
        assertEquals("response lost", runCatching { restarted.sync(server) }.exceptionOrNull()?.message)
        val published = server.files.entries.single { (_, text) -> backupObject(text).getInt("version") == 4 }
        val (name, body) = published.key to published.value
        val replica = RecordReplica.decode(name, body)
        assertEquals(setOf(RecordKey("playlists", "phone"), RecordKey("playlists", "tablet")), replica.edits.keys)
        assertTrue(RecordSyncMerge.contentEquals(renamed, replica.edits.getValue(RecordKey("playlists", "phone")).value))
        assertEquals("phone", replica.edits.getValue(RecordKey("playlists", "phone")).before?.getString("name"))
        assertEquals(body, replica.encode())

        val resumed = Device(restarted.folder, 2).apply { data = restarted.data }
        resumed.sync(server)
        assertEquals(body, server.files.getValue(name))
        phone.sync(server)
        assertTrue(RecordSyncMerge.contentEquals(phone.data, resumed.data))
        val favorites = resumed.data.getJSONObject("library")
        favorites.put("favorites", JSONArray().put(song("随后收藏")))
        resumed.sync(server)
        phone.sync(server)
        assertEquals(setOf("随后收藏"), ids(phone.data))
        assertTrue(RecordSyncMerge.contentEquals(phone.data, resumed.data))
        assertTrue(resumed.conflicts.isEmpty() && phone.conflicts.isEmpty())

        val writes = server.writes
        resumed.sync(server)
        assertEquals(writes, server.writes)
    }

    @Test fun lostResponseUndoAndAnotherDeviceSurviveRestart() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        a.data = songs("one")
        a.sync(server)
        b.sync(server)
        a.data = songs("one", "two")
        server.loseReply = true
        assertTrue(runCatching { a.sync(server) }.isFailure)
        b.data = songs("one", "other")
        b.sync(server)
        val restarted = Device(a.folder, 1)
        restarted.data = songs("one")
        restarted.sync(server)
        b.sync(server)
        assertEquals(setOf("one", "other"), ids(b.data))
        assertEquals(ids(restarted.data), ids(b.data))
        val writes = server.writes
        restarted.sync(server)
        assertEquals(writes, server.writes)
        assertEquals(2, server.files.size)
    }

    @Test fun aTruncatedUploadCanBeRepairedByItsOwner() = runBlocking {
        val server = Server().apply { truncate = true }
        val a = device(1)
        a.data = songs("完整的记录")
        assertTrue(runCatching { a.sync(server) }.isFailure)
        val name = server.files.keys.single()
        server.truncate = false
        a.sync(server)
        assertEquals(listOf(name), server.files.keys.toList())
        val b = device(2)
        b.sync(server)
        assertEquals(ids(a.data), ids(b.data))
    }

    @Test fun otherDevicesContinueSynchronizingWhileANewerUploadIsIncomplete() = runBlocking {
        val server = Server()
        val phone = device(1)
        val tablet = device(2)
        phone.data = songs("old")
        phone.sync(server)
        tablet.sync(server)

        phone.data = songs("old", "phone")
        server.truncate = true
        assertTrue(runCatching { phone.sync(server) }.isFailure)
        server.truncate = false

        tablet.data = songs("old", "tablet")
        tablet.sync(server)
        val newcomer = device(3)
        newcomer.sync(server)
        assertEquals(setOf("old", "tablet"), ids(newcomer.data))

        phone.sync(server)
        tablet.sync(server)
        newcomer.sync(server)
        assertEquals(setOf("old", "phone", "tablet"), ids(tablet.data))
        assertEquals(ids(tablet.data), ids(newcomer.data))
    }

    @Test fun newerRemoteHeadRecoversAPrunedReplicaAlongsideOfflineEditsAndRemovals() = runBlocking {
        val server = Server()
        val phone = device(1).apply { data = songs("same", "local-remove", "remote-remove") }
        val tablet = device(2)
        phone.sync(server)
        tablet.sync(server)
        val old = server.files.keys.single()
        phone.data = songs("same", "local-remove", "remote-add")
        phone.sync(server)
        assertFalse(old in server.files)
        File(tablet.folder, "replicas/$old").writeText("{}")
        tablet.data = songs("same", "remote-remove", "local-add")
        tablet.sync(server)
        phone.sync(server)
        val expected = setOf("same", "local-add", "remote-add")
        assertEquals(expected, ids(phone.data))
        assertEquals(expected, ids(tablet.data))
        val deleting = server.files.entries.single { (name) -> name.contains(tablet.id) }
        val replica = RecordReplica.decode(deleting.key, deleting.value)
        assertNull(replica.edits.getValue(RecordKey("favorites", "wy_local-remove")).value)
        assertTrue(phone.conflicts.isEmpty())
        assertTrue(tablet.conflicts.isEmpty())
    }

    @Test fun reconstructingAPrunedReplicaDoesNotMarkANewerRenameAsAlreadySeen() = runBlocking {
        val server = Server()
        val phone = device(1).apply { data = playlist("原名", "一") }
        val tablet = device(2)
        phone.sync(server)
        tablet.sync(server)
        val old = server.files.keys.single()
        phone.data = playlist("手机名", "一", "二")
        phone.sync(server)
        assertFalse(old in server.files)
        File(tablet.folder, "replicas/$old").writeText("{}")

        tablet.data = playlist("平板名", "一", "三")
        tablet.sync(server)
        phone.sync(server)
        assertEquals(setOf("一", "二", "三"), tracks(tablet.data))
        val conflict = tablet.conflicts.single()
        assertEquals("手机名", conflict.localLabel)
        assertEquals("平板名", conflict.remoteLabel)
        assertEquals(conflict.key, phone.conflicts.single().key)
        tablet.sync(server, mapOf(conflict.key to false))
        phone.sync(server)
        assertEquals("平板名", phone.data.playlist().getString("name"))
        assertTrue(tablet.conflicts.isEmpty())
        assertTrue(phone.conflicts.isEmpty())
    }

    @Test fun losingTheLocalOutboxDoesNotGuessFromAnUnrelatedRemoteVersion() = runBlocking {
        val server = Server()
        val phone = device(1).apply { data = songs("base") }
        phone.sync(server)
        val own = server.files.keys.single()
        val old = RecordReplica.decode(own, server.files.getValue(own))
        val later = RecordHeads(listOf(old)).edit(old, songs("base"), songs("remote-fork"))
        val payload = later.encode()
        server.files.remove(own)
        server.files["melora-records-v2-${phone.id}-${later.sequence}-${payload.sha256Hex()}.json"] = payload
        File(phone.folder, "replicas/$own").writeText("{}")
        val checkout = File(phone.folder, "checkout.json")
        val sealedBaseline = checkout.readText()
        phone.data = songs("offline-edit")

        val error = runCatching { phone.sync(server) }.exceptionOrNull()
        assertEquals("无法读回本机设备记录，请重试", error?.message)
        assertEquals(setOf("offline-edit"), ids(phone.data))
        assertEquals(sealedBaseline, checkout.readText())
    }

    @Test fun missingListedHeadFallsBackButUnreadableOrInvalidCompleteHeadFails() = runBlocking {
        val server = Server()
        val phone = device(1)
        val tablet = device(2)
        phone.data = songs("old")
        phone.sync(server)
        tablet.sync(server)

        val previous = server.files.keys.single()
        val incompatible = JSONObject(server.files.getValue(previous)).put("sequence", 2).put("version", 5).toString()
        val next = "melora-records-v2-${phone.id}-2-${incompatible.sha256Hex()}.json"
        server.listing = listOf(next)
        tablet.sync(server)
        assertEquals(setOf("old"), ids(tablet.data))

        server.unavailable = next
        assertEquals("server unavailable", runCatching { tablet.sync(server) }.exceptionOrNull()?.message)
        server.unavailable = null
        server.files[next] = incompatible
        assertTrue(runCatching { tablet.sync(server) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun competingNamesAtTheSameVersionStillStopSync() = runBlocking {
        val server = Server()
        val phone = device(1)
        phone.data = songs("kept")
        phone.sync(server)
        val full = server.files.values.single()
        val other = full + "\n"
        val fork = "melora-records-v2-${phone.id}-1-${other.sha256Hex()}.json"
        server.files[fork] = other.take(8)
        assertTrue(runCatching { device(2).sync(server) }.exceptionOrNull()?.message.orEmpty().contains("互斥"))
    }

    @Test fun simultaneousFirstUploadsAndStaleListingsConvergeWithoutOverwrite() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        server.listing = emptyList()
        a.data = songs("offline")
        b.data = songs("other")
        a.sync(server)
        b.sync(server)
        server.listing = null
        a.sync(server)
        b.sync(server)
        assertEquals(setOf("offline", "other"), ids(a.data))
        assertEquals(ids(a.data), ids(b.data))
        server.listing = emptyList()
        a.sync(server)
        assertEquals(ids(b.data), ids(a.data))
    }

    @Test fun smartMergeCanApplyOtherRowsAndResolvingARenameSurvivesOtherDeviceAndRestart() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        a.data = playlist("原名", "一")
        a.sync(server)
        b.sync(server)
        a.data = playlist("手机名", "一", "二")
        b.data = playlist("平板名", "一", "三", fav = "另一首收藏")
        a.sync(server)
        b.sync(server)
        a.sync(server)
        val conflict = a.conflicts.single()
        assertEquals(conflict.key, b.conflicts.single().key)
        assertEquals(setOf("一", "二", "三"), tracks(a.data))
        assertEquals(setOf("另一首收藏"), ids(a.data))
        // B 的界面此刻预览 A 的名字。只加一首歌不能代替用户同意改名。
        b.data.playlist().getJSONArray("songs").put(song("四"))
        b.sync(server)
        a.sync(server)
        assertEquals(conflict.key, a.conflicts.single().key)
        assertEquals(setOf("一", "二", "三", "四"), tracks(a.data))
        a.sync(server, mapOf(conflict.key to false))
        b.sync(server)
        assertTrue(a.conflicts.isEmpty() && b.conflicts.isEmpty())
        assertEquals("平板名", b.data.playlist().getString("name"))
        val fresh = device(3)
        fresh.sync(server)
        assertEquals("平板名", fresh.data.playlist().getString("name"))
        assertEquals(tracks(a.data), tracks(fresh.data))
    }

    @Test fun offlineDeletionDoesNotResurrectWhenAnotherDeviceAddsAFavorite() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        a.data = songs("keep", "removed")
        a.sync(server)
        b.sync(server)
        b.data = songs("keep")
        b.sync(server)
        a.data = songs("keep", "removed", "new")
        a.sync(server)
        b.sync(server)
        assertEquals(setOf("keep", "new"), ids(b.data))
    }

    @Test fun differentSimultaneousManualDecisionsRemainAConflict() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        a.data = playlist("原", "一")
        a.sync(server)
        b.sync(server)
        a.data = playlist("甲", "一")
        b.data = playlist("乙", "一")
        a.sync(server)
        b.sync(server)
        a.sync(server)
        val key = a.conflicts.single().key
        server.listing = server.files.keys.toList()
        a.sync(server, mapOf(key to true))
        b.sync(server, mapOf(key to false))
        server.listing = null
        a.sync(server)
        b.sync(server)
        assertEquals(1, a.conflicts.size)
        assertEquals(a.conflicts.first().key, b.conflicts.single().key)
    }

    @Test fun firstReadMigratesLegacyBaselineAndCloudOnceWithoutResurrectingDeletedRows() = runBlocking {
        val server = Server()
        val root = Server()
        val a = device(1)
        File(a.folder, "base.json").writeText(songs("old", "keep").toString())
        val legacy = songs("old", "keep", "remote").put("writeReceipts", JSONObject()).toString()
        root.files["melora-records-v1.json"] = legacy
        a.data = songs("keep", "local")
        a.sync(server, legacy = root)
        assertEquals(setOf("keep", "local", "remote"), ids(a.data))
        val b = device(2)
        b.sync(server)
        assertEquals(ids(a.data), ids(b.data))
        assertEquals(mapOf("melora-records-v1.json" to legacy), root.files)
    }

    @Test fun migratingAnAcknowledgedV1WriteKeepsAnOfflineUndo() = runBlocking {
        val server = Server()
        val a = device(1)
        val id = "68dfc20b-d9d3-4edc-a03b-4125cf71c451"
        File(a.folder, "base.json").writeText(songs("one").toString())
        val pending = File(a.folder, "pending").apply { mkdir() }
        File(pending, "id").writeText(id)
        File(pending, "sent").writeText(songs("one", "two").toString())
        File(pending, "agreed").writeText(songs("one", "two", "other").toString())
        server.files["melora-records-v1.json"] = songs("one", "two", "other")
            .put("writeReceipts", JSONObject().put(a.id, id)).toString()
        a.data = songs("one")
        a.sync(server)
        val later = device(2)
        later.sync(server)
        assertEquals(setOf("one", "other"), ids(a.data))
        assertEquals(ids(a.data), ids(later.data))
    }

    @Test fun retiredV1TransactionUsesTheAlreadyCommittedBaseline() = runBlocking {
        val server = Server()
        val a = device(1)
        a.data = songs("one", "removedOnCloud")
        File(a.folder, "base.json").writeText(a.data.toString())
        val pending = File(a.folder, "pending").apply { mkdir() }
        File(pending, "id").writeText("")
        File(pending, "sent").writeText(songs("one").toString())
        server.files["melora-records-v1.json"] = songs("one").toString()
        a.sync(server)
        assertEquals(setOf("one"), ids(a.data))
    }

    @Test fun partialChoicesOnDifferentRecordsArePublishedIndependently() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        fun lists(name: String): JSONObject = playlist(name, "一").apply {
            getJSONObject("library").getJSONArray("playlists").put(
                JSONObject(playlist().toString()).put("id", "second").put("name", "第二单$name"))
        }
        a.data = lists("原名")
        a.sync(server)
        b.sync(server)
        a.data = lists("甲")
        b.data = lists("乙")
        a.sync(server)
        b.sync(server)
        a.sync(server)
        assertEquals(2, a.conflicts.size)
        val one = a.conflicts.single { it.remoteLabel.contains("第二单") }
        a.sync(server, mapOf(one.key to false))
        b.sync(server)
        assertEquals(1, b.conflicts.size)
        val second = b.data.getJSONObject("library").getJSONArray("playlists").let { rows ->
            (0 until rows.length()).map(rows::getJSONObject).single { it.getString("id") == "second" }
        }
        assertEquals("第二单乙", second.getString("name"))
    }

    @Test fun invalidFileOrInterruptedApplyNeverSilentlyErasesLocalChanges() = runBlocking {
        val server = Server()
        val a = device(1)
        val b = device(2)
        a.data = songs("a")
        a.sync(server)
        val name = server.files.keys.single()
        val good = server.files.getValue(name)
        server.files[name] = "{}"
        b.data = songs("b")
        assertTrue(runCatching { b.sync(server) }.isFailure)
        assertEquals(setOf("b"), ids(b.data))
        server.files[name] = good
        b.interruptApply = true
        assertTrue(runCatching { b.sync(server) }.isFailure)
        b.data = songs("a", "b", "new")
        b.sync(server)
        a.sync(server)
        assertEquals(setOf("a", "b", "new"), ids(a.data))
    }

    @Test fun alteredCheckoutViewCannotBringBackAnOfflineDeletion() = runBlocking {
        val server = Server()
        val phone = device(1).apply { data = songs("deleted") }
        phone.sync(server)
        val published = server.files.toMap()
        val checkout = JSONObject(File(phone.folder, "checkout.json").readText())
        val baseline = File(phone.folder, "replicas/${checkout.getString("view")}")
        val original = baseline.readText()

        phone.data = songs()
        baseline.writeText(phone.data.toString())
        val failure = runCatching { phone.sync(server) }.exceptionOrNull()
        assertEquals("本机同步基线已损坏，无法安全合并", failure?.message)
        assertTrue(ids(phone.data).isEmpty())
        assertEquals(published, server.files)

        baseline.writeText(original)
        phone.sync(server)
        val tablet = device(2)
        tablet.sync(server)
        assertTrue(ids(tablet.data).isEmpty())
    }

    companion object {
        private fun song(id: String) = JSONObject().put("name", id).put("source", "wy").put("songmid", id)
        private fun songs(vararg ids: String) = RecordSyncMerge.project(
            JSONObject().put("favorites", JSONArray(ids.map(::song))), JSONArray())
        private fun playlist(name: String, vararg tracks: String, fav: String? = null) = RecordSyncMerge.project(
            JSONObject().put("favorites", JSONArray(listOfNotNull(fav?.let(::song))))
                .put("playlists", JSONArray().put(JSONObject().put("id", "list").put("name", name)
                    .put("songs", JSONArray(tracks.map(::song))))), JSONArray())
        private fun JSONObject.playlist() = getJSONObject("library").getJSONArray("playlists").getJSONObject(0)
        private fun tracks(doc: JSONObject) = trackIds(doc.playlist().getJSONArray("songs"))
        private fun ids(doc: JSONObject) = trackIds(doc.getJSONObject("library").getJSONArray("favorites"))
        private fun trackIds(rows: JSONArray) = (0 until rows.length()).map { rows.getJSONObject(it).getString("songmid") }.toSet()
    }
}
