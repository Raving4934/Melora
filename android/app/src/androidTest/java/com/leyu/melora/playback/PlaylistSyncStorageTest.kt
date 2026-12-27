package com.leyu.melora.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.sdk.*
import java.io.File
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistSyncStorageTest {
    private val link = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=123")
    private fun song(id: String) = OnlineSong(JSONObject().put("source", "wy").put("songmid", id).put("name", id))

    @Test fun localPlaybackAtCapacityDoesNotPublishDeletionOfOnlineHistory() = withLibraryDatabase {
        val shared = RecordSyncMerge.project(JSONObject().put("recents", JSONArray(
            (UserLibrary.MAX_RECENTS downTo 1).map { song("online-$it").raw.put("playedAt", it) },
        )).put("recentContainers", JSONArray(
            (UserLibrary.MAX_RECENT_CONTAINERS downTo 1).map { id ->
                JSONObject().put("source", "wy").put("kind", "playlist").put("id", "remote-$id")
                    .put("name", "远程 $id").put("updatedAt", id)
                    .put("queueId", "").put("artist", "").put("img", "")
            },
        )), JSONArray())
        val phone = RecordHeads(emptyList()).edit(RecordReplica("phone"), recordDocument(), shared)
        UserLibrary.replaceFromBackup(RecordSyncMerge.applyLibrary(JSONObject(), shared).toString())

        UserLibrary.markPlayed(OnlineSong(song("local-song").raw.put("source", "local")))
        UserLibrary.markContainerPlayed(UserLibrary.PlayContainer("playlist", "local-list", "本地歌单", null, "local", "local-queue"))
        assertEquals(UserLibrary.MAX_RECENTS, UserLibrary.recents.value.size)
        assertEquals(UserLibrary.MAX_RECENT_CONTAINERS, UserLibrary.recentContainers.value.size)
        assertEquals("local", UserLibrary.recents.value.first().source)
        assertEquals("local", UserLibrary.recentContainers.value.first().source)
        UserLibrary.reloadAfterRestore()

        val tablet = RecordReplica("tablet")
        val current = RecordSyncMerge.project(JSONObject(UserLibrary.exportSnapshot()), JSONArray())
        assertSame("本地播放不能生成在线历史变更", tablet, RecordHeads(listOf(phone)).edit(tablet, shared, current))
    }

    @Test fun explicitClearStillClearsSharedHistoryWhilePreservingPeerLocalHistory() = withLibraryDatabase {
        val shared = RecordSyncMerge.project(JSONObject().put("recents", JSONArray()
            .put(song("remote").raw.put("playedAt", 1))), JSONArray())
        val phone = RecordHeads(emptyList()).edit(RecordReplica("phone"), recordDocument(), shared)
        val heads = RecordHeads(listOf(phone))
        UserLibrary.replaceFromBackup(RecordSyncMerge.applyLibrary(JSONObject(), shared).toString())
        UserLibrary.clearRecents()

        val snapshot = RecordSyncMerge.project(JSONObject(UserLibrary.exportSnapshot()), JSONArray())
        val tablet = heads.edit(RecordReplica("tablet"), shared, snapshot)
        assertTrue(tablet.clearedAt > 1)
        val merged = RecordHeads(listOf(phone, tablet)).view(tablet, emptyMap()).records
        val local = JSONObject().put("recents", JSONArray().put(song("peer-local").raw.put("source", "local")))
        val retained = RecordSyncMerge.applyLibrary(local, merged).getJSONArray("recents")
        assertEquals(1, retained.length())
        assertEquals("peer-local", retained.getJSONObject(0).getString("songmid"))
    }

    @Test fun sourceAndBaselineSurviveLibraryAndBackupRoundTripWhileLegacyStaysUnbound() = withLibraryDatabase {
        val linked = JSONObject().put("id", "linked").put("name", "手改名")
            .put("songs", JSONArray().put(song("a").raw))
            .put("importSource", JSONObject().put("source", link.source).put("value", link.value))
            .put("lastSyncedUids", JSONArray().put("wy_a").put("wy_removedLocally"))
        val legacy = JSONObject().put("id", "old").put("name", "旧歌单").put("songs", JSONArray())
        UserLibrary.replaceFromBackup(JSONObject().put("playlists", JSONArray().put(linked).put(legacy)).toString())
        val first = UserLibrary.playlists.value.first()
        assertEquals(link, first.importSource)
        assertEquals(setOf("wy_a", "wy_removedLocally"), first.lastSyncedUids)
        assertEquals(setOf("wy_removedLocally"), first.excludedImportedUids)
        assertNull(UserLibrary.playlists.value.last().importSource)
        assertNull(UserLibrary.playlists.value.last().lastSyncedUids)
        val backup = parseBackupDocument(JSONObject().put("library", UserLibrary.exportSnapshot()).toString())
        UserLibrary.replaceFromBackup(backup.library!!)
        assertEquals(link, UserLibrary.playlists.value.first().importSource)
        assertEquals(first.lastSyncedUids, UserLibrary.playlists.value.first().lastSyncedUids)
        assertEquals(first.excludedImportedUids, UserLibrary.playlists.value.first().excludedImportedUids)
    }

    @Test fun catalogActionsResolveTheStoredAliasWithoutTouchingOtherBooksOrSongExclusions() = withLibraryDatabase {
        fun chapter(book: String, mid: String = "123") = OnlineSong(song(mid).raw.put("source", "kw")
            .put("albumId", book).put("isBookChapter", true))
        val a = chapter("11")
        val b = chapter("22")
        val alias = chapter("kw:book_album_22", "MUSIC_123")
        val music = OnlineSong(song("123").raw.put("source", "kw"))
        UserLibrary.setFavorites(listOf(music, a, alias), true)
        UserLibrary.toggleFavorite(b)
        UserLibrary.reloadAfterRestore()
        assertEquals(setOf(music.uid, a.audioUid), UserLibrary.favoriteUids.value)
        listOf(music, a, alias, b).forEach(UserLibrary::markPlayed)
        assertEquals(listOf(b.audioUid, a.audioUid, music.uid), UserLibrary.recents.value.map { it.audioUid })
        assertEquals(alias.uid, UserLibrary.recents.value.first().uid)
        UserLibrary.removeRecentProgram(alias)
        assertEquals(listOf(a.audioUid, music.uid), UserLibrary.recents.value.map { it.audioUid })

        val source = PlaylistImportLink.parse("https://www.kuwo.cn/playlist/123")
        val imported = PlaylistImportResult("酷我音乐", "榜单", null, listOf(music), 1, 0, true, source)
        val id = UserLibrary.createImportedPlaylist("绑定歌单", imported).id
        UserLibrary.removeFromPlaylist(id, music.uid)
        assertEquals(1, UserLibrary.addToPlaylist(id, listOf(b)))
        assertEquals(0, UserLibrary.addToPlaylist(id, listOf(alias)))
        fun current() = UserLibrary.playlists.value.single { it.id == id }
        assertEquals(setOf(alias.uid), current().locallyAddedUids)
        assertEquals(setOf(music.uid), current().excludedImportedUids)
        assertEquals(alias.uid, current().songs.single().uid)
        UserLibrary.removeFromPlaylist(id, b.audioUid)
        assertTrue(current().songs.isEmpty())
        assertTrue(current().locallyAddedUids.isEmpty())
        assertEquals(setOf(music.uid), current().excludedImportedUids)
    }

    @Test fun addingMusicAfterAManualChapterMovesOnlyTheLocalChapterAlias() = withLibraryDatabase {
        val source = PlaylistImportLink.parse("https://www.kuwo.cn/playlist/123")
        fun music(mid: String) = OnlineSong(song(mid).raw.put("source", "kw"))
        val chapter = OnlineSong(music("123").raw.put("albumId", "11").put("isBookChapter", true))
        val remote = PlaylistImportResult("酷我音乐", "榜单", null, listOf(music("1")), 1, 0, true, source)
        val id = UserLibrary.createImportedPlaylist("绑定歌单", remote).id
        assertEquals(1, UserLibrary.addToPlaylist(id, listOf(chapter)))
        assertEquals(1, UserLibrary.addToPlaylist(id, listOf(music("123"))))
        val stored = UserLibrary.playlists.value.single { it.id == id }
        assertEquals(setOf("kw_1"), stored.lastSyncedUids)
        assertEquals(setOf("kw_MUSIC_123", "kw_123"), stored.locallyAddedUids)
        assertEquals(listOf("kw_1", "kw_MUSIC_123", "kw_123"), stored.songs.map { it.uid })
        assertEquals("123", chapter.songmid)
        assertEquals(stored.songs.map { it.audioUid }, previewPlaylistSync(stored, remote).updated.songs.map { it.audioUid })
    }

    @Test fun firstBindingOfAMixedLocalPlaylistKeepsTheSongAfterRemovingItsSameNumberChapter() = withLibraryDatabase {
        val source = PlaylistImportLink.parse("https://www.kuwo.cn/playlist/123")
        val music = OnlineSong(song("123").raw.put("source", "kw"))
        val chapter = OnlineSong(song("123").raw.put("source", "kw").put("albumId", "11").put("isBookChapter", true))
        val remote = PlaylistImportResult("酷我音乐", "榜单", null, listOf(music), 1, 0, true, source)
        for (items in listOf(listOf(music, chapter), listOf(chapter, music))) {
            for (complete in listOf(true, false)) {
                val original = UserLibrary.createPlaylist("混合歌单", items)
                val preview = previewPlaylistSync(original, remote.copy(membershipComplete = complete))
                assertTrue(preview.added.isEmpty() && preview.removed.isEmpty())
                assertEquals(setOf("kw_MUSIC_123"), preview.updated.locallyAddedUids)
                assertEquals(setOf("kw_123", "kw_MUSIC_123"), preview.updated.songs.map { it.uid }.toSet())
                assertEquals("123", chapter.songmid)
                kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
                UserLibrary.removeFromPlaylist(original.id, chapter.audioUid)
                val remaining = UserLibrary.playlists.value.single { it.id == original.id }
                assertTrue(remaining.excludedImportedUids.isEmpty() && remaining.locallyAddedUids.isEmpty())
                assertEquals(music.audioUid, previewPlaylistSync(remaining, remote).updated.songs.single().audioUid)
            }
        }
    }

    @Test fun sourceRefreshNeverReplacesALocalChapterWithASameNumberSong() = withLibraryDatabase {
        val source = PlaylistImportLink.parse("https://www.kuwo.cn/playlist/123")
        fun music(id: String) = OnlineSong(song(id).raw.put("source", "kw"))
        val chapter = OnlineSong(music("7").raw.put("isBookChapter", true).put("albumId", "8").put("name", "第七章"))
        val incoming = PlaylistImportResult("酷我音乐", "榜单", null, listOf(music("7"), music("9")), 2, 0, true, source)
        val original = UserLibrary.createPlaylist("混合歌单", listOf(chapter))
        for (result in listOf(
            incoming,
            incoming.copy(membershipComplete = false),
            incoming.copy(membershipComplete = false, memberOrderComplete = true),
        )) {
            val preview = previewPlaylistSync(original, result)
            assertEquals(listOf(chapter.audioUid, "kw_9"), preview.updated.songs.map { it.audioUid })
            assertEquals(setOf(chapter.uid), preview.updated.locallyAddedUids)
            assertEquals(listOf("kw_9"), preview.added.map { it.uid })
            assertTrue(preview.removed.isEmpty())
            assertTrue(preview.isPartial)
            assertFalse(preview.warning.isNullOrBlank())
        }

        val normal = incoming.copy(songs = listOf(music("9")), memberUids = listOf("kw_9"), reportedTotal = 1)
        val unidentified = previewPlaylistSync(original, incoming.copy(songs = normal.songs))
        assertEquals(setOf(chapter.uid), unidentified.updated.locallyAddedUids)
        assertTrue(previewPlaylistSync(unidentified.updated, normal).removed.isEmpty())
        kotlinx.coroutines.runBlocking {
            val created = UserLibrary.createImportedPlaylist("来自网络", normal)
            UserLibrary.addToPlaylist(created.id, listOf(chapter))
            fun current() = UserLibrary.playlists.value.single { it.id == created.id }
            UserLibrary.commitPlaylistSync(previewPlaylistSync(current(), incoming))
            UserLibrary.replaceFromBackup(decodeBackup(archivePlaylists()).library!!)
            assertEquals("第七章", current().songs.single { it.uid == chapter.uid }.name)
            assertFalse(previewPlaylistSync(current(), incoming).hasChanges)
            val removed = UserLibrary.commitPlaylistSync(previewPlaylistSync(current(), normal))
            assertEquals(listOf("kw_9", chapter.audioUid), removed.songs.map { it.audioUid })
        }
    }

    @Test fun manualRemovalSurvivesSourceChangesAndBackupUntilExplicitlyAddedBack() = withLibraryDatabase {
        val playlist = UserLibrary.createImportedPlaylist("自定名称", remote("a", "b"))
        UserLibrary.removeFromPlaylist(playlist.id, "wy_a")
        kotlinx.coroutines.runBlocking {
            var current = UserLibrary.playlists.value.single()
            current = UserLibrary.commitPlaylistSync(previewPlaylistSync(current, remote("b", "c")))
            assertEquals(setOf("wy_a"), current.excludedImportedUids)
            val backup = decodeBackup(archivePlaylists())
            UserLibrary.replaceFromBackup(backup.library!!)
            current = UserLibrary.playlists.value.single()
            current = UserLibrary.commitPlaylistSync(previewPlaylistSync(current, remote("a", "b", "c")))
            assertEquals(listOf("wy_b", "wy_c"), current.songs.map { it.uid })

            assertEquals(1, UserLibrary.addToPlaylist(playlist.id, listOf(song("a"))))
            current = UserLibrary.playlists.value.single()
            assertTrue(current.excludedImportedUids.isEmpty())
            current = UserLibrary.commitPlaylistSync(previewPlaylistSync(current, remote("a", "b", "c")))
            assertEquals(listOf("wy_a", "wy_b", "wy_c"), current.songs.map { it.uid })
        }
    }

    @Test fun importedSourceComesFromLoadedResultAndStoresOnlyKnownRemoteUids() = withLibraryDatabase { file ->
        val loaded = kotlinx.coroutines.runBlocking {
            PlaylistImporter.read(link) { page ->
                if (page == 2) error("网络中断")
                SongPage(listOf(song("a"), song("a")), 3, 1, 2)
            }
        }
        assertEquals(link, loaded.importSource)
        assertNotNull(loaded.warning)
        val created = UserLibrary.createImportedPlaylist("自定名称", loaded)
        assertEquals(link, created.importSource)
        assertEquals(setOf("wy_a"), created.lastSyncedUids)
        assertEquals(listOf("wy_a"), created.songs.map { it.uid })
        UserLibrary.replaceFromBackup(readLibraryFixture(file).toString())
        assertEquals(created.id, UserLibrary.playlists.value.single().id)
        assertEquals(link, UserLibrary.playlists.value.single().importSource)
    }

    @Test fun initialImportKeepsUnavailableMemberIdsThroughReloadAndBackupWithoutExcludingThem() = withLibraryDatabase {
        val loaded = remote("a").copy(memberUids = listOf("wy_a", "wy_unreadable"), unavailableCount = 1)
        UserLibrary.createImportedPlaylist("本地名称", loaded)
        UserLibrary.reloadAfterRestore()
        val archive = decodeBackup(archivePlaylists())
        UserLibrary.replaceFromBackup(archive.library!!)
        val restored = UserLibrary.playlists.value.single()

        assertEquals(link, restored.importSource)
        assertEquals(setOf("wy_a", "wy_unreadable"), restored.lastSyncedUids)
        assertTrue(restored.excludedImportedUids.isEmpty())
        assertTrue(restored.locallyAddedUids.isEmpty())
        val recovered = previewPlaylistSync(restored, remote("a", "unreadable"))
        assertEquals(listOf("wy_unreadable"), recovered.added.map { it.uid })
        kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(recovered) }
        assertEquals(listOf("wy_a", "wy_unreadable"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun manuallyAddingAnUnavailableMemberSurvivesReloadAndItsLaterRemovalFromTheSource() = withLibraryDatabase {
        val created = UserLibrary.createImportedPlaylist("本地名称", remote("a")
            .copy(memberUids = listOf("wy_a", "wy_b"), unavailableCount = 1))
        UserLibrary.addToPlaylist(created.id, listOf(song("b")))
        UserLibrary.reloadAfterRestore()
        val restored = UserLibrary.playlists.value.single()

        assertEquals(setOf("wy_b"), restored.locallyAddedUids)
        assertTrue(restored.excludedImportedUids.isEmpty())
        val preview = previewPlaylistSync(restored, remote("a"))
        assertTrue(preview.removed.isEmpty())
        kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
        assertEquals(listOf("wy_a", "wy_b"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun addingBackAnExcludedCurrentMemberRestoresSourceManagementButAnOldMemberStaysLocal() = withLibraryDatabase {
        val current = UserLibrary.createImportedPlaylist("当前来源", remote("a", "b"))
        UserLibrary.removeFromPlaylist(current.id, "wy_b")
        UserLibrary.addToPlaylist(current.id, listOf(song("b")))
        val readded = UserLibrary.playlists.value.single()
        assertTrue(readded.excludedImportedUids.isEmpty())
        assertTrue(readded.locallyAddedUids.isEmpty())
        val removed = kotlinx.coroutines.runBlocking {
            UserLibrary.commitPlaylistSync(previewPlaylistSync(readded, remote("a")))
        }
        assertEquals(listOf("wy_a"), removed.songs.map { it.uid })

        UserLibrary.deletePlaylist(current.id)
        val old = UserLibrary.createImportedPlaylist("曾经的来源成员", remote("a", "b"))
        UserLibrary.removeFromPlaylist(old.id, "wy_b")
        kotlinx.coroutines.runBlocking {
            UserLibrary.commitPlaylistSync(previewPlaylistSync(UserLibrary.playlists.value.single(), remote("a")))
        }
        assertEquals(setOf("wy_b"), UserLibrary.playlists.value.single().excludedImportedUids)
        UserLibrary.addToPlaylist(old.id, listOf(song("b")))
        assertEquals(setOf("wy_b"), UserLibrary.playlists.value.single().locallyAddedUids)
        val kept = previewPlaylistSync(UserLibrary.playlists.value.single(), remote("a"))
        assertEquals(listOf("wy_a", "wy_b"), kept.updated.songs.map { it.uid })
    }

    @Test fun partialUpdateBaselineAndLocalIntentSurviveBackupBeforeTheNextCompleteUpdate() = withLibraryDatabase {
        val created = UserLibrary.createImportedPlaylist("手动名称", remote("a", "b"))
        UserLibrary.removeFromPlaylist(created.id, "wy_a")
        UserLibrary.addToPlaylist(created.id, listOf(song("manual")))
        val current = UserLibrary.playlists.value.single()
        val partial = previewPlaylistSync(current, remote("c").copy(
            membershipComplete = false, memberUids = listOf("wy_c", "wy_unknown-details"), unavailableCount = 2,
        ))
        kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(partial) }
        UserLibrary.replaceFromBackup(decodeBackup(archivePlaylists()).library!!)
        val restored = UserLibrary.playlists.value.single()

        assertEquals(listOf("wy_b", "wy_manual", "wy_c"), restored.songs.map { it.uid })
        assertEquals(setOf("wy_a", "wy_b", "wy_c", "wy_unknown-details"), restored.lastSyncedUids)
        assertEquals(setOf("wy_a"), restored.excludedImportedUids)
        assertEquals(setOf("wy_manual"), restored.locallyAddedUids)
        val complete = previewPlaylistSync(restored, remote("a", "c"))
        assertEquals(listOf("wy_b"), complete.removed.map { it.uid })
        kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(complete) }
        val saved = UserLibrary.playlists.value.single()
        assertEquals("手动名称", saved.name)
        assertEquals(listOf("wy_c", "wy_manual"), saved.songs.map { it.uid })
    }

    @Test fun knownSourceOrderRepairsEarlierAppendAndSurvivesReloadAndBackup() = withLibraryDatabase { file ->
        val created = UserLibrary.createImportedPlaylist("手动名称", remote("a", "unknown-old", "b"))
        UserLibrary.addToPlaylist(created.id, listOf(song("manual")))
        // 旧版遇到未知成员时只会追加，新歌已经保存后也应能修复顺序。
        val previousPartial = remote("new", "a", "b").copy(membershipComplete = false)
        kotlinx.coroutines.runBlocking {
            UserLibrary.commitPlaylistSync(previewPlaylistSync(UserLibrary.playlists.value.single(), previousPartial))
        }
        val before = UserLibrary.playlists.value.single()
        assertEquals(listOf("wy_a", "wy_unknown-old", "wy_b", "wy_manual", "wy_new"), before.songs.map { it.uid })
        val bytes = physicalLibraryFile(file).readBytes()
        val loaded = kotlinx.coroutines.runBlocking {
            PlaylistImporter.read(link) { page ->
                SongPage(listOf(song("new"), song("a"), song("b")), total = 4, page = page, allPage = 1,
                    pageSize = 4, rawCount = 4, memberUids = listOf("wy_new", "wy_a", null, "wy_b"))
            }
        }
        assertFalse(loaded.membershipComplete)
        assertTrue(loaded.memberOrderComplete)
        val preview = previewPlaylistSync(before, loaded)
        val expectedOrder = listOf("wy_new", "wy_a", "wy_b", "wy_unknown-old", "wy_manual")
        assertTrue(preview.hasChanges)
        assertTrue(preview.sourceOrderApplied)
        assertTrue(preview.isPartial)
        assertTrue(preview.deletionsDeferred)
        assertTrue(preview.added.isEmpty())
        assertTrue(preview.removed.isEmpty())
        assertEquals(expectedOrder, preview.updated.songs.map { it.uid })
        assertArrayEquals(bytes, physicalLibraryFile(file).readBytes())

        val saved = kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
        assertEquals(expectedOrder, saved.songs.map { it.uid })
        UserLibrary.reloadAfterRestore()
        assertEquals(expectedOrder, UserLibrary.playlists.value.single().songs.map { it.uid })
        UserLibrary.replaceFromBackup(decodeBackup(archivePlaylists()).library!!)
        val restored = UserLibrary.playlists.value.single()
        assertEquals("手动名称", restored.name)
        assertEquals(expectedOrder, restored.songs.map { it.uid })
        assertEquals(before.lastSyncedUids, restored.lastSyncedUids)
        assertEquals(setOf("wy_manual"), restored.locallyAddedUids)
        assertTrue(restored.excludedImportedUids.isEmpty())
        val repeated = previewPlaylistSync(restored, loaded)
        assertTrue(repeated.sourceOrderApplied)
        assertTrue(repeated.deletionsDeferred)
        assertFalse(repeated.hasChanges)
        assertTrue(repeated.added.isEmpty())
        assertTrue(repeated.removed.isEmpty())
    }

    @Test fun identityOnlyInitialImportCannotCreateAnEmptyPlaylist() = withLibraryDatabase { file ->
        val before = physicalLibraryFile(file).readBytes()
        assertThrows(IllegalArgumentException::class.java) {
            UserLibrary.createImportedPlaylist("不能保存", remote().copy(memberUids = listOf("wy_a"), unavailableCount = 1))
        }
        assertTrue(UserLibrary.playlists.value.isEmpty())
        assertArrayEquals(before, physicalLibraryFile(file).readBytes())
    }

    @Test fun partialPreviewFreezesMemberIdsAndDetailsBeforeConfirmation() = withLibraryDatabase {
        val before = UserLibrary.createImportedPlaylist("本地名称", remote("a", "b"))
        val members = mutableListOf("wy_b", "wy_c")
        val result = remote("b", "c").copy(membershipComplete = false, memberUids = members)
        val preview = previewPlaylistSync(before, result)
        members.clear()
        result.songs.last().raw.put("songmid", "mutated")
        val saved = kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
        assertEquals(listOf("wy_a", "wy_b", "wy_c"), saved.songs.map { it.uid })
        assertEquals(setOf("wy_a", "wy_b", "wy_c"), saved.lastSyncedUids)
        assertEquals(link, saved.importSource)
    }

    @Test fun repeatedImportIsRejectedWithoutAnyWriteOrChangesToOriginal() = withLibraryDatabase { file ->
        val first = UserLibrary.createImportedPlaylist("手改名", remote("a"))
        UserLibrary.addToPlaylist(first.id, listOf(song("local")))
        val current = UserLibrary.playlists.value.single()
        val primary = physicalLibraryFile(file).readBytes()
        val backup = readLibraryFixture(libraryBackup(file)).toString()
        val alias = remote("b").copy(importSource = PlaylistImportLink.parse("https://music.163.com/playlist/123?from=other"))
        val error = assertThrows(PlaylistAlreadyImportedException::class.java) {
            UserLibrary.createImportedPlaylist("另一个名称", alias)
        }
        assertEquals(listOf(current), error.matches)
        assertSame(current, UserLibrary.playlists.value.single())
        assertEquals(link, current.importSource)
        assertArrayEquals(primary, physicalLibraryFile(file).readBytes())
        assertEquals(backup, readLibraryFixture(libraryBackup(file)).toString())
    }

    @Test fun explicitCopyIsAllowedAndEveryExistingCopyIsReturnedAfterRestore() = withLibraryDatabase { file ->
        val original = UserLibrary.createImportedPlaylist("本地名称", remote("a"))
        val copy = UserLibrary.createImportedPlaylist("副本名称", remote("b"), allowCopy = true)
        assertNotEquals(original.id, copy.id)
        UserLibrary.replaceFromBackup(parseBackupDocument(JSONObject().put("library", readLibraryFixture(file).toString()).toString()).library!!)
        val before = UserLibrary.exportSnapshot()
        val error = assertThrows(PlaylistAlreadyImportedException::class.java) {
            UserLibrary.createImportedPlaylist("不会保存", remote("c"))
        }
        assertEquals(listOf(original.id, copy.id), error.matches.map { it.id })
        assertEquals(listOf("本地名称", "副本名称"), error.matches.map { it.name })
        assertEquals(before, UserLibrary.exportSnapshot())
        assertEquals(link, error.matches.first().importSource)
        assertEquals(original.lastSyncedUids, error.matches.first().lastSyncedUids)
    }

    @Test fun simultaneousImportPublishesOnlyOnePlaylistAndNeverWritesRejectedAttempt() = withLibraryDatabase { file ->
        val initial = readLibraryFixture(file).toString()
        val barrier = java.util.concurrent.CyclicBarrier(2)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val results = (1..2).map { n -> pool.submit(java.util.concurrent.Callable {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                runCatching { UserLibrary.createImportedPlaylist("name$n", remote("$n")) }
            }) }.map { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(1, results.count { it.isSuccess })
            assertEquals(1, results.count { it.exceptionOrNull() is PlaylistAlreadyImportedException })
            assertEquals(1, UserLibrary.playlists.value.size)
            assertEquals(1, readLibraryFixture(file).getJSONArray("playlists").length())
            // Only the winning creation backed up the original snapshot; a loser must not write.
            assertEquals(initial, readLibraryFixture(libraryBackup(file)).toString())
        } finally { pool.shutdownNow() }
    }

    @Test fun sameNameSongsAndUnknownSourceNeverGuessAnIdentity() = withLibraryDatabase {
        UserLibrary.createPlaylist("same", listOf(song("a")))
        UserLibrary.createImportedPlaylist("same", remote("a"))
        UserLibrary.createImportedPlaylist("same", remote("a").copy(importSource = PlaylistImportLink.parse("https://music.163.com/playlist?id=456")))
        UserLibrary.createImportedPlaylist("same", remote("a").copy(importSource = PlaylistImportLink.parse("https://y.qq.com/playlist/123")))
        val short = remote("a").copy(importSource = PlaylistImportLink.parse("https://163cn.tv/AbCd12"))
        UserLibrary.createImportedPlaylist("same", short)
        assertThrows(PlaylistAlreadyImportedException::class.java) { UserLibrary.createImportedPlaylist("different", short) }
        UserLibrary.createImportedPlaylist("same", short.copy(importSource = PlaylistImportLink.parse("https://163cn.tv/Other12")))
        assertEquals(6, UserLibrary.playlists.value.size)
    }

    @Test fun failedCopyWriteDoesNotPublishOrDamageExistingPlaylistAndCanRetry() = withLibraryDatabase { file ->
        val original = UserLibrary.createImportedPlaylist("original", remote("a"))
        val primary = readLibraryFixture(file).toString()
        val backup = readLibraryFixture(libraryBackup(file)).toString()
        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed { UserLibrary.createImportedPlaylist("copy", remote("b"), allowCopy = true) }
            assertSame(original, UserLibrary.playlists.value.single())
            assertEquals(primary, readLibraryFixture(file).toString())
            assertEquals(backup, readLibraryFixture(libraryBackup(file)).toString())
        }
        UserLibrary.createImportedPlaylist("copy", remote("b"), allowCopy = true)
        assertEquals(2, UserLibrary.playlists.value.size)
    }

    @Test fun deletionBeforeImportAllowsNewCreationWithoutResurrectingTheOldTarget() = withLibraryDatabase {
        val original = UserLibrary.createImportedPlaylist("original", remote("a"))
        UserLibrary.deletePlaylist(original.id)
        val saved = UserLibrary.createImportedPlaylist("new", remote("b"))
        assertEquals(listOf(saved), UserLibrary.playlists.value)
        assertEquals("new", saved.name)
        assertEquals(listOf("wy_b"), saved.songs.map { it.uid })
    }

    @Test fun cancelledImportDoesNotCreateAndPublicationCancellationStillReportsSuccess() = withLibraryDatabase { file ->
        kotlinx.coroutines.runBlocking {
            var reportedSuccess = false
            var reportedCancellation = false
            lateinit var task: kotlinx.coroutines.Job
            val cancelled = kotlinx.coroutines.Job().apply { cancel() }
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                kotlinx.coroutines.runBlocking(cancelled) { UserLibrary.saveImportedPlaylist("cancelled", remote("a")) }
            }
            assertTrue(UserLibrary.playlists.value.isEmpty())
            val observer = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                UserLibrary.playlists.collect { lists -> if (lists.isNotEmpty()) task.cancel() }
            }
            task = launch {
                try {
                    val saved = UserLibrary.saveImportedPlaylist("saved", remote("a"))
                    reportedSuccess = saved.name == "saved"
                } catch (_: kotlinx.coroutines.CancellationException) { reportedCancellation = true }
            }
            task.join(); observer.cancel()
            assertTrue(reportedSuccess)
            assertFalse(reportedCancellation)
            assertEquals(1, readLibraryFixture(file).getJSONArray("playlists").length())
        }
    }

    private fun remote(vararg ids: String) = PlaylistImportResult("网易云音乐", "源名称", null,
        ids.map(::song), ids.size, 0, true, link)

    @Test fun overlappingPagesOnlyPreviewSafeAdditionsAndKeepOldTracksOnCommit() = withLibraryDatabase { file ->
        val before = UserLibrary.createImportedPlaylist("原歌单", remote("a", "b", "c", "d"))
        val primary = physicalLibraryFile(file).readBytes()
        val backupFile = libraryBackup(file)
        val backup = readLibraryFixture(backupFile).toString()
        val snapshot = UserLibrary.exportSnapshot()
        val requested = mutableListOf<Int>()
        val controller = com.leyu.melora.ui.my.PlaylistUpdateController(
            currentPlaylist = { UserLibrary.playlists.value.single() },
            readPlaylist = { text, progress ->
                PlaylistImporter.read(PlaylistImportLink.parse(text), progress) { page ->
                    requested += page
                    SongPage((if (page == 1) listOf("a", "b") else listOf("b", "new")).map(::song),
                        total = 4, page = page, allPage = 2, pageSize = 2)
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            controller.read()
            assertEquals(listOf(1, 2), requested)
            val preview = controller.state.value.preview!!
            assertTrue(preview.deletionsDeferred)
            assertTrue(preview.removed.isEmpty())
            assertEquals(listOf("wy_new"), preview.added.map { it.uid })
            assertSame(before, UserLibrary.playlists.value.single())
            assertEquals(snapshot, UserLibrary.exportSnapshot())
            assertArrayEquals(primary, physicalLibraryFile(file).readBytes())
            assertEquals(backup, readLibraryFixture(backupFile).toString())
            val saved = controller.confirm()!!
            assertEquals(listOf("wy_a", "wy_b", "wy_c", "wy_d", "wy_new"), saved.songs.map { it.uid })
        }
        UserLibrary.reloadAfterRestore()
        assertEquals(listOf("wy_a", "wy_b", "wy_c", "wy_d", "wy_new"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun overlappingPagesRemainExplicitlySaveableAsAnInitialDeduplicatedImport() = withLibraryDatabase { file ->
        val bytes = physicalLibraryFile(file).readBytes()
        val requested = mutableListOf<Int>()
        val loaded = kotlinx.coroutines.runBlocking {
            PlaylistImporter.read(link) { n ->
                requested += n
                val ids = when (n) {
                    1 -> listOf("a", "b")
                    2 -> listOf("b", "c")
                    else -> listOf("d", "e")
                }
                SongPage(ids.map(::song), total = 6, page = n, allPage = 3, pageSize = 2)
            }
        }
        assertEquals(listOf(1, 2, 3), requested)
        assertEquals(listOf("wy_a", "wy_b", "wy_c", "wy_d", "wy_e"), loaded.songs.map { it.uid })
        assertEquals(1, loaded.duplicates)
        assertTrue(loaded.warning.orEmpty().contains("跨页重复"))
        assertTrue(UserLibrary.playlists.value.isEmpty())
        assertArrayEquals(bytes, physicalLibraryFile(file).readBytes())
        val saved = UserLibrary.createImportedPlaylist("明确保存去重结果", loaded)
        assertEquals(loaded.songs.map { it.uid }, saved.songs.map { it.uid })
        UserLibrary.replaceFromBackup(readLibraryFixture(file).toString())
        assertEquals(saved.songs.map { it.uid }, UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun confirmReplacesExactlyOnePlaylistAfterPreviewAndPersistsBeforePublishing() = withLibraryDatabase { file ->
        val target = UserLibrary.createImportedPlaylist("手改名", remote("a", "b"))
        val other = UserLibrary.createPlaylist("另一歌单", listOf(song("untouched")))
        UserLibrary.addToPlaylist(target.id, listOf(song("local")))
        val before = UserLibrary.playlists.value.first()
        val stored = readLibraryFixture(file).toString()
        val preview = previewPlaylistSync(before, remote("b", "c"))
        assertEquals(stored, readLibraryFixture(file).toString())
        assertSame(before, UserLibrary.playlists.value.first())
        val saved = kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
        assertEquals(target.id, saved.id)
        assertEquals("手改名", saved.name)
        assertEquals(listOf("wy_b", "wy_c", "wy_local"), saved.songs.map { it.uid })
        assertEquals(listOf(target.id, other.id), UserLibrary.playlists.value.map { it.id })
        UserLibrary.replaceFromBackup(readLibraryFixture(file).toString())
        assertEquals(saved.songs.map { it.uid }, UserLibrary.playlists.value.first().songs.map { it.uid })
        assertEquals(setOf("wy_b", "wy_c"), UserLibrary.playlists.value.first().lastSyncedUids)
    }

    @Test fun automaticUpdateAppliesToReloadedPlaylistAndKeepsConcurrentEditsAndDeletions() = withLibraryDatabase { file ->
        val edit = UserLibrary.createImportedPlaylist("导入歌单", remote("a"))
        val deletedSource = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=456")
        val deleted = UserLibrary.createImportedPlaylist("要删除的歌单", remote("deleted").copy(importSource = deletedSource))
        val requested = mutableListOf<String>()
        kotlinx.coroutines.runBlocking {
            updateImportedPlaylists(
                playlistIds = listOf(edit.id, deleted.id),
                currentPlaylist = { id -> UserLibrary.playlists.value.firstOrNull { it.id == id } },
                claimAttempt = { true },
                read = { source ->
                    requested += source
                    when (source) {
                        link.value -> {
                            UserLibrary.renamePlaylist(edit.id, "本地改名")
                            UserLibrary.addToPlaylist(edit.id, listOf(song("manual")))
                            val edited = UserLibrary.playlists.value.first()
                            UserLibrary.replaceFromBackup(UserLibrary.exportSnapshot())
                            assertNotSame(edited, UserLibrary.playlists.value.first())
                            remote("b")
                        }
                        deletedSource.value -> {
                            UserLibrary.deletePlaylist(deleted.id)
                            remote("wouldResurrect").copy(importSource = deletedSource)
                        }
                        else -> error("读取了意外来源")
                    }
                },
                commit = UserLibrary::commitPlaylistSync,
                onFailure = { throw it },
            )
        }
        assertEquals(listOf(link.value, deletedSource.value), requested)
        val saved = UserLibrary.playlists.value.single()
        assertEquals(edit.id, saved.id)
        assertEquals("本地改名", saved.name)
        assertEquals(listOf("wy_b", "wy_manual"), saved.songs.map { it.uid })
        UserLibrary.replaceFromBackup(readLibraryFixture(file).toString())
        assertEquals(listOf("wy_b", "wy_manual"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun failedWriteKeepsPrimaryBackupAndPublishedStateAndCanRetry() = withLibraryDatabase { file ->
        val before = UserLibrary.createImportedPlaylist("原歌单", remote("a"))
        val preview = previewPlaylistSync(before, remote("b"))
        val primary = readLibraryFixture(file).toString()
        val backup = readLibraryFixture(libraryBackup(file)).toString()
        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed { kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) } }
            assertSame(before, UserLibrary.playlists.value.single())
            assertEquals(primary, readLibraryFixture(file).toString())
            assertEquals(backup, readLibraryFixture(libraryBackup(file)).toString())
        }
        kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
        assertEquals(listOf("wy_b"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun concurrentEditDeletionAndRestoreRejectStalePreviewWithoutWriting() = withLibraryDatabase { file ->
        val edits: List<(String) -> Unit> = listOf(
            { UserLibrary.renamePlaylist(it, "并发改名") },
            { UserLibrary.addToPlaylist(it, listOf(song("concurrent"))) },
            { UserLibrary.removeFromPlaylist(it, "wy_a") },
            { UserLibrary.deletePlaylist(it) },
            { UserLibrary.replaceFromBackup(UserLibrary.exportSnapshot()) },
        )
        edits.forEach { edit ->
            UserLibrary.replaceFromBackup("{}")
            val before = UserLibrary.createImportedPlaylist("target", remote("a"))
            val preview = previewPlaylistSync(before, remote("b"))
            edit(before.id)
            val snapshot = UserLibrary.exportSnapshot()
            val bytes = physicalLibraryFile(file).readBytes()
            assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) } }
            assertEquals(snapshot, UserLibrary.exportSnapshot())
            assertArrayEquals(bytes, physicalLibraryFile(file).readBytes())
        }
    }

    @Test fun cancelledConfirmationDoesNotWrite() = withLibraryDatabase { file ->
        val before = UserLibrary.createImportedPlaylist("target", remote("a"))
        val preview = previewPlaylistSync(before, remote("b"))
        val bytes = physicalLibraryFile(file).readBytes()
        val job = kotlinx.coroutines.Job().apply { cancel() }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            kotlinx.coroutines.runBlocking(job) { UserLibrary.commitPlaylistSync(preview) }
        }
        assertSame(before, UserLibrary.playlists.value.single())
        assertArrayEquals(bytes, physicalLibraryFile(file).readBytes())
    }

    @Test fun malformedSyncMetadataIsRejectedByBackupAndCannotBecomeATrustedLocalSource() {
        val validSource = JSONObject().put("source", "wy").put("value", link.value)
        val variants = listOf(
            JSONObject().put("importSource", JSONObject().put("source", "tx").put("value", link.value)),
            JSONObject().put("importSource", JSONObject().put("source", "wy").put("value", "https://evil.test/playlist/123")),
            JSONObject().put("importSource", "not-an-object"),
            JSONObject().put("importSource", validSource).put("lastSyncedUids", JSONArray().put("wy_a").put(42)),
            JSONObject().put("importSource", validSource).put("lastSyncedUids", "wrong-type"),
            JSONObject().put("lastSyncedUids", JSONArray().put("wy_a")),
            JSONObject().put("importSource", validSource).put("excludedImportedUids", JSONArray().put(42)),
            JSONObject().put("excludedImportedUids", JSONArray().put("wy_a")),
        )
        variants.forEach { node ->
            node.put("id", "x").put("name", "x").put("songs", JSONArray())
            assertThrows(IllegalArgumentException::class.java) {
                parseBackupDocument(JSONObject().put("library", JSONObject().put("playlists", JSONArray().put(node))).toString())
            }
            val degraded = playlistFromJson(node)
            assertNull(degraded.importSource)
            assertNull(degraded.lastSyncedUids)
        }
    }

    @Test fun sourceResultMutationAfterPreviewCannotChangeConfirmedContent() = withLibraryDatabase {
        val before = UserLibrary.createImportedPlaylist("target", remote("a"))
        val loaded = remote("b")
        val preview = previewPlaylistSync(before, loaded)
        loaded.songs.single().raw.put("songmid", "unexpected")
        val saved = kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) }
        assertEquals(listOf("wy_b"), saved.songs.map { it.uid })
    }

    @Test fun inPlaceMetadataEditAfterPreviewIsAConflict() = withLibraryDatabase { file ->
        val before = UserLibrary.createImportedPlaylist("target", remote("a"))
        val preview = previewPlaylistSync(before, remote("b"))
        before.songs.single().raw.put("name", "并发元数据修改")
        val bytes = physicalLibraryFile(file).readBytes()
        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { UserLibrary.commitPlaylistSync(preview) } }
        assertArrayEquals(bytes, physicalLibraryFile(file).readBytes())
        assertEquals("并发元数据修改", UserLibrary.playlists.value.single().songs.single().name)
    }

    @Test fun exportCountsRemoteBaselineEntriesInTheSameBackupLimitAsRestore() = withLibraryDatabase<Unit> {
        val many = (1..9_000).map { song(it.toString()) }
        UserLibrary.playlists.value = (1..3).map { index ->
            UserLibrary.UserPlaylist("large-$index", "large", many, link, many.mapTo(linkedSetOf()) { it.uid })
        }
        assertThrows(IllegalArgumentException::class.java) { archivePlaylists() }
    }

    private fun archivePlaylists(): okio.ByteString {
        val section = BackupSection.PLAYLISTS
        val files = synchronized(BackupStateLock.monitor) {
            val root = JSONObject().put("library", UserLibrary.backupSnapshot(section.libraryKeys))
            encodeBackupEntries(root, setOf(section))
        }
        return encodeBackupArchive(BackupOrigin("Fixture", "0.2.8"), 1_000L, files)
    }

    @Test fun cancellationAtPublicationDoesNotMisreportSuccessfulCommitAsCancelled() = withLibraryDatabase { file ->
        kotlinx.coroutines.runBlocking {
            val before = UserLibrary.createImportedPlaylist("target", remote("a"))
            val preview = previewPlaylistSync(before, remote("b"))
            var reportedSuccess = false
            var reportedCancellation = false
            lateinit var task: kotlinx.coroutines.Job
            val observer = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                UserLibrary.playlists.collect { lists ->
                    if (lists.singleOrNull()?.songs?.singleOrNull()?.uid == "wy_b") task.cancel()
                }
            }
            task = launch {
                try {
                    val saved = UserLibrary.commitPlaylistSync(preview)
                    reportedSuccess = saved.songs.single().uid == "wy_b"
                } catch (_: kotlinx.coroutines.CancellationException) { reportedCancellation = true }
            }
            task.join(); observer.cancel()
            assertTrue(reportedSuccess)
            assertFalse(reportedCancellation)
            assertEquals("wy_b", playlistFromJson(readLibraryFixture(file).getJSONArray("playlists").getJSONObject(0)).songs.single().uid)
        }
    }

    @Test fun failedRenameKeepsPublishedPlaylistAndDiskUnchanged() = withLibraryDatabase { file ->
        val playlist = UserLibrary.createPlaylist("原名称", listOf(song("a")))
        val primary = readLibraryFixture(file).toString()
        val backup = readLibraryFixture(libraryBackup(file)).toString()
        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed { UserLibrary.renamePlaylist(playlist.id, "未保存的名称") }
            assertSame(playlist, UserLibrary.playlists.value.single())
            assertEquals(primary, readLibraryFixture(file).toString())
            assertEquals(backup, readLibraryFixture(libraryBackup(file)).toString())
        }
    }

    @Test fun failedFavoriteWriteKeepsPublishedSongsAndDerivedIdsUnchanged() = withLibraryDatabase { file ->
        UserLibrary.setFavorites(listOf(song("a")), true)
        val before = UserLibrary.exportSnapshot()
        val primary = readLibraryFixture(file).toString()
        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed { UserLibrary.setFavorites(listOf(song("b")), true) }
            assertEquals(before, UserLibrary.exportSnapshot())
            assertEquals(setOf("wy_a"), UserLibrary.favoriteUids.value)
            assertEquals(primary, readLibraryFixture(file).toString())
        }
    }

    @Test fun failedOrdinaryMutationsNeverEmitTransientStateAndCanRetry() = withLibraryDatabase { file ->
        kotlinx.coroutines.runBlocking {
            val playlist = UserLibrary.createPlaylist("列表", listOf(song("a")))
            UserLibrary.markPlayed(song("a"))
            UserLibrary.addSearchKeyword("旧搜索")
            val before = UserLibrary.exportSnapshot()
            val stored = readLibraryFixture(file).toString()
            val emissions = mutableListOf<List<UserLibrary.UserPlaylist>>()
            val observer = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                UserLibrary.playlists.collect { emissions += it }
            }
            try {
                val writes: List<() -> Unit> = listOf(
                    { UserLibrary.deletePlaylist(playlist.id) },
                    { UserLibrary.addToPlaylist(playlist.id, listOf(song("b"))) },
                    { UserLibrary.removeFromPlaylist(playlist.id, "wy_a") },
                    { UserLibrary.markPlayed(song("b")) },
                    { UserLibrary.clearRecents(RecentCategory.SONGS) },
                    { UserLibrary.clearRecents() },
                    { UserLibrary.addSearchKeyword("未保存搜索") },
                    { UserLibrary.clearSearchHistory() },
                )
                withFailedLibraryWrite(file) {
                    writes.forEach { write ->
                        assertLibraryWriteFailed(write)
                        assertEquals(before, UserLibrary.exportSnapshot())
                        assertEquals(stored, readLibraryFixture(file).toString())
                    }
                }
                assertEquals(1, emissions.size)
            } finally { observer.cancel() }
            UserLibrary.addToPlaylist(playlist.id, listOf(song("b")))
            UserLibrary.addToPlaylist(playlist.id, listOf(song("b")))
            val committed = UserLibrary.exportSnapshot()
            UserLibrary.replaceFromBackup(committed)
            assertEquals(committed, UserLibrary.exportSnapshot())
            assertEquals(listOf("wy_a", "wy_b"), UserLibrary.playlists.value.single().songs.map { it.uid })
        }
    }

    @Test fun batchPlaylistAddDeduplicatesPersistsOnceAndSkipsNoOpWrites() = withLibraryDatabase { file ->
        val playlist = UserLibrary.createPlaylist("批量歌单", listOf(song("a")))
        val before = readLibraryFixture(file).toString()

        assertEquals(2, checkNotNull(UserLibrary.addToPlaylist(playlist.id, listOf(song("b"), song("c"), song("b"), song("a")))))
        assertEquals(listOf("wy_a", "wy_b", "wy_c"), UserLibrary.playlists.value.single().songs.map { it.uid })
        assertEquals(
            "A batch must create one backup from the pre-batch state",
            before,
            readLibraryFixture(libraryBackup(file)).toString(),
        )

        val committed = readLibraryFixture(file).toString()
        val snapshot = UserLibrary.exportSnapshot()
        withFailedLibraryWrite(file) {
            assertEquals(0, checkNotNull(UserLibrary.addToPlaylist(playlist.id, listOf(song("c"), song("b"), song("b")))))
            assertNull(UserLibrary.addToPlaylist("deleted", listOf(song("d"))))
            assertEquals(snapshot, UserLibrary.exportSnapshot())
            assertEquals(committed, readLibraryFixture(file).toString())
        }
    }

    @Test fun failedBatchPlaylistAddKeepsDiskAndPublishedStateUnchangedAndCanRetry() = withLibraryDatabase { file ->
        val playlist = UserLibrary.createPlaylist("批量歌单", listOf(song("a")))
        val published = UserLibrary.playlists.value.single()
        val snapshot = UserLibrary.exportSnapshot()
        val primary = readLibraryFixture(file).toString()
        val backupFile = libraryBackup(file)
        val backup = readLibraryFixture(backupFile).toString()
        withFailedLibraryWrite(file) {
            assertLibraryWriteFailed {
                UserLibrary.addToPlaylist(playlist.id, listOf(song("b"), song("c")))
            }
            assertSame(published, UserLibrary.playlists.value.single())
            assertEquals(snapshot, UserLibrary.exportSnapshot())
            assertEquals(primary, readLibraryFixture(file).toString())
            assertEquals(backup, readLibraryFixture(backupFile).toString())
        }

        assertEquals(2, checkNotNull(UserLibrary.addToPlaylist(playlist.id, listOf(song("b"), song("c")))))
        assertEquals(listOf("wy_a", "wy_b", "wy_c"), UserLibrary.playlists.value.single().songs.map { it.uid })
    }

    @Test fun thousandSongBatchPreservesOrderDeduplicatesAndPersistsOnce() = withLibraryDatabase { file ->
        val playlist = UserLibrary.createPlaylist("千首批量", listOf(song("existing")))
        val before = readLibraryFixture(file).toString()
        val batch = (0 until 500).flatMap { listOf(song("bulk_$it"), song("bulk_$it")) }
        val expected = listOf("wy_existing") + (0 until 500).map { "wy_bulk_$it" }

        assertEquals(500, checkNotNull(UserLibrary.addToPlaylist(playlist.id, batch)))
        assertEquals(expected, UserLibrary.playlists.value.single().songs.map { it.uid })
        val savedSongs = readLibraryFixture(file).getJSONArray("playlists")
            .getJSONObject(0).getJSONArray("songs")
        assertEquals(expected, (0 until savedSongs.length()).map {
            requireNotNull(OnlineSong.from(savedSongs.getJSONObject(it))).uid
        })
        assertEquals(before, readLibraryFixture(libraryBackup(file)).toString())
    }

    @Test fun loadingAndRestoringLibraryDeduplicatesCollectionsByTheirListKeys() = withLibraryDatabase { file ->
        fun favoritePlaylist(source: String, name: String) =
            JSONObject().put("id", "123").put("source", source).put("name", name)

        fun favoriteAlbum(source: String, cover: String) =
            JSONObject().put("name", "album").put("artist", "artist").put("source", source).put("img", cover)

        fun userPlaylist(id: String, name: String, songId: String) =
            JSONObject().put("id", id).put("name", name).put("songs", JSONArray().put(song(songId).raw))

        val library = JSONObject()
            .put("favoritePlaylists", JSONArray()
                .put(favoritePlaylist("wy", "favorite"))
                .put(favoritePlaylist("kw", "other source"))
                .put(favoritePlaylist("wy", "duplicate favorite")))
            .put("favoriteAlbums", JSONArray()
                .put(favoriteAlbum("wy", "first-cover"))
                .put(favoriteAlbum("kw", "other-cover"))
                .put(favoriteAlbum("wy", "duplicate-cover")))
            .put("playlists", JSONArray()
                .put(userPlaylist("one", "playlist", "first"))
                .put(userPlaylist("two", "another playlist", "second"))
                .put(userPlaylist("one", "duplicate playlist", "duplicate")))

        fun assertCollections() {
            assertEquals(listOf("favorite", "other source"), UserLibrary.favoritePlaylists.value.map { it.name })
            assertEquals(listOf("first-cover", "other-cover"), UserLibrary.favoriteAlbums.value.map { it.img })
            assertEquals(listOf("playlist", "another playlist"), UserLibrary.playlists.value.map { it.name })
            assertEquals(listOf("wy_first", "wy_second"), UserLibrary.playlists.value.map { it.songs.single().uid })
        }

        check(file.delete())
        check(!libraryBackup(file).exists() || libraryBackup(file).delete())
        File(file.parentFile, "user-library.json").writeText(library.toString())
        UserLibrary.reloadAfterRestore()
        assertCollections()

        UserLibrary.replaceFromBackup(JSONObject()
            .put("searchHistory", JSONArray().put("local search")).toString())
        val parsed = parseBackupDocument(JSONObject().put("library", library).toString())
        UserLibrary.restoreBackupSections(
            requireNotNull(parsed.library),
            setOf("favoritePlaylists", "favoriteAlbums", "playlists"),
        )
        assertCollections()
        assertEquals(listOf("local search"), UserLibrary.searchHistory.value)
    }

    @Test fun partialRestoreOnlyOverwritesCategoriesPresentInTheBackup() = withLibraryDatabase {
        UserLibrary.replaceFromBackup(JSONObject()
            .put("favorites", JSONArray().put(song("local-fav").raw))
            .put("playlists", JSONArray().put(JSONObject().put("id", "local").put("name", "本地歌单")
                .put("songs", JSONArray())))
            .put("recents", JSONArray().put(song("local-recent").raw.put("playedAt", 10L)))
            .put("historyClearedAt", 99L).toString())

        UserLibrary.restoreBackupSections(
            JSONObject().put("favorites", JSONArray().put(song("backup-fav").raw))
                .put("playlists", JSONArray()).toString(),
            setOf("favorites", "playlists", "recents", "searchHistory"),
        )

        assertEquals(listOf("backup-fav"), UserLibrary.favorites.value.map { it.songmid })
        // 缺失的类别保留本机现状，不能被静默清空。
        assertTrue(UserLibrary.playlists.value.isEmpty())
        assertEquals(listOf("local-recent"), UserLibrary.recents.value.map { it.songmid })
        assertEquals(99L, UserLibrary.exportSnapshot().let { JSONObject(it).optLong("historyClearedAt") })
    }

    @Test fun restoringRecentsWithoutClearTimestampOverridesRatherThanInherits() = withLibraryDatabase {
        UserLibrary.replaceFromBackup(JSONObject()
            .put("recents", JSONArray().put(song("local-recent").raw.put("playedAt", 10L)))
            .put("historyClearedAt", 99L).toString())

        UserLibrary.restoreBackupSections(JSONObject().put("recents", JSONArray()).toString(), setOf("recents"))

        assertTrue(UserLibrary.recents.value.isEmpty())
        assertEquals(0L, UserLibrary.exportSnapshot().let { JSONObject(it).optLong("historyClearedAt") })
    }
}
