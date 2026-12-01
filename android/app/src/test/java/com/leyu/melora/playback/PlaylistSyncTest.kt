package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistSyncTest {
    private val link = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=123")
    private fun song(id: String, source: String = "wy") = OnlineSong(JSONObject()
        .put("source", source).put("songmid", id).put("name", id))
    private fun remote(vararg ids: String) = PlaylistImportResult("网易云音乐", "远端改名", null,
        ids.map { song(it) }, ids.size, 0, true, link)
    private fun local() = UserLibrary.UserPlaylist("same-id", "手动改名", listOf(song("a"), song("b"), song("extra")),
        link, setOf("wy_a", "wy_b"), locallyAddedUids = setOf("wy_extra"))

    @Test fun incompleteReadsKeepExistingSongsAndDeferEverySourceDeletion() = runBlocking {
        val incomplete = listOf(
            PlaylistImporter.read(link) { n -> if (n == 2) error("offline") else SongPage(listOf(song("a")), 3, n, 3) },
            PlaylistImporter.read(link) { n -> SongPage(listOf(song("a")), 3, n, 3) },
            PlaylistImporter.read(link) { n -> SongPage(if (n == 1) listOf(song("a")) else emptyList(), 3, n, 3) },
            PlaylistImporter.read(link) { SongPage(listOf(song("a")), 3, 1, 1) },
            PlaylistImporter.read(link) { SongPage(listOf(song("a")), 2, 1, 1, rawCount = 2) },
            remote("a").copy(membershipComplete = false, readWarnings = listOf("读取上限")),
        )
        incomplete.forEach { result ->
            assertNotNull(result.warning)
            assertFalse(result.membershipComplete)
            assertFalse(result.memberOrderComplete)
            val preview = previewPlaylistSync(local(), result)
            assertTrue(preview.isPartial)
            assertTrue(preview.deletionsDeferred)
            assertFalse(preview.sourceOrderApplied)
            assertTrue(preview.removed.isEmpty())
            assertEquals(local().songs.map { it.uid }, preview.updated.songs.map { it.uid })
            assertEquals(local().lastSyncedUids, preview.updated.lastSyncedUids)
        }
    }

    @Test fun inconsistentPaginationMetadataCannotAuthorizeSourceDeletions() = runBlocking {
        val first = SongPage(listOf(song("a"), song("b")), 4, 1, 2, pageSize = 2)
        val second = SongPage(listOf(song("c"), song("d")), 4, 2, 2, pageSize = 2)
        val variants = linkedMapOf(
            "total decreased" to second.copy(total = 3),
            "total increased" to second.copy(total = 5, entries = listOf(song("c"), song("d"), song("e")), rawCount = 3),
            "total disappeared" to second.copy(total = 0),
            "allPage decreased" to second.copy(allPage = 1),
            "allPage disappeared" to second.copy(allPage = 0),
            "pageSize changed" to second.copy(pageSize = 3),
            "pageSize invalid" to second.copy(pageSize = 0),
            "wrong page" to second.copy(page = 1),
        )
        val accepted = variants.mapNotNull { (label, last) ->
            val result = PlaylistImporter.read(link) { n -> if (n == 1) first else last }
            val preview = previewPlaylistSync(local(), result)
            label.takeUnless {
                !result.membershipComplete && !result.memberOrderComplete &&
                    preview.deletionsDeferred && !preview.sourceOrderApplied && preview.removed.isEmpty()
            }
        }
        assertEquals("Metadata contradictions must not authorize managed deletions", emptyList<String>(), accepted)
    }

    @Test fun reportedTotalMustMatchRawRecordsNotTheDeduplicatedSongCount() = runBlocking {
        val records = listOf(song("a"), song("a"), song("b"), song("c"))
        val complete = PlaylistImporter.read(link) { SongPage(records, 4, 1, 1) }
        assertNull(complete.warning)
        assertTrue(complete.memberOrderComplete)
        assertEquals(1, complete.duplicates)
        assertEquals(listOf("wy_a", "wy_b", "wy_c"), previewPlaylistSync(local(), complete).updated.lastSyncedUids!!.toList())
        for (reported in listOf(3, 5)) {
            val inconsistent = PlaylistImporter.read(link) { SongPage(records, reported, 1, 1) }
            assertNotNull("total=$reported contradicts four raw records even if deduplication yields three", inconsistent.warning)
            assertFalse(inconsistent.membershipComplete)
            assertFalse(inconsistent.memberOrderComplete)
            assertTrue(previewPlaylistSync(local(), inconsistent).removed.isEmpty())
        }
    }

    @Test fun overfullRawPageCannotAuthorizeDeletionEvenWhenItsTotalAndMemberIdsAgree() = runBlocking {
        val result = PlaylistImporter.read(link) {
            SongPage(listOf(song("b"), song("c"), song("d")), total = 3, page = 1, allPage = 1,
                pageSize = 2, memberUids = listOf("wy_b", "wy_c", "wy_d"))
        }
        val preview = previewPlaylistSync(local(), result)
        assertFalse(result.membershipComplete)
        assertFalse(result.memberOrderComplete)
        assertTrue(preview.deletionsDeferred)
        assertFalse(preview.sourceOrderApplied)
        assertTrue(preview.removed.isEmpty())
        assertEquals(listOf("wy_a", "wy_b", "wy_extra", "wy_c", "wy_d"), preview.updated.songs.map { it.uid })
    }

    @Test fun consistentPagesCanContainDuplicatesWithinAPageWithoutBeingRejected() = runBlocking {
        val result = PlaylistImporter.read(link) { n ->
            SongPage(if (n == 1) listOf(song("a"), song("a")) else listOf(song("b"), song("c")),
                total = 4, page = n, allPage = 2, pageSize = 2)
        }
        assertNull(result.warning)
        assertTrue(result.memberOrderComplete)
        assertEquals(1, result.duplicates)
        assertEquals(listOf("wy_a", "wy_b", "wy_c"), previewPlaylistSync(local(), result).updated.lastSyncedUids!!.toList())
    }

    @Test fun emptyMissingOrMismatchedSourceCannotClearOrRebindAnExistingPlaylist() {
        for (invalid in listOf(remote(), remote("a").copy(importSource = null),
            remote("a").copy(importSource = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=456")),
            remote("a").copy(importSource = PlaylistImportLink("wy", "https://evil.example/playlist/1")))) {
            assertThrows(IllegalArgumentException::class.java) { previewPlaylistSync(local(), invalid) }
        }
    }

    @Test fun firstBindingKeepsEveryExistingSongAndDeduplicatesRemoteOverlap() {
        val before = local().copy(importSource = null, lastSyncedUids = null,
            songs = listOf(song("a"), song("b"), song("extra"), song("extra"), song("b", "tx")))
        val first = previewPlaylistSync(before, remote("b", "b", "c"))
        assertTrue(first.firstBinding)
        assertEquals(listOf("wy_b", "wy_c", "wy_a", "wy_extra", "tx_b"), first.updated.songs.map { it.uid })
        assertTrue(first.removed.isEmpty())
        val next = previewPlaylistSync(first.updated, remote("c"))
        assertEquals(listOf("wy_c", "wy_a", "wy_extra", "tx_b"), next.updated.songs.map { it.uid })
        assertFalse(next.firstBinding)
    }

    @Test fun locallyDeletedRemoteSongsStayExcludedAndRemoteExtrasAreNotDuplicated() {
        val before = local().copy(songs = listOf(song("b"), song("extra"), song("extra")),
            excludedImportedUids = setOf("wy_a"))
        val result = previewPlaylistSync(before, remote("extra", "a", "b", "b"))
        assertEquals(listOf("wy_extra", "wy_b"), result.updated.songs.map { it.uid })
        assertEquals(setOf("wy_a"), result.updated.excludedImportedUids)
        assertEquals(setOf("wy_extra", "wy_a", "wy_b"), result.updated.lastSyncedUids)
        assertTrue(result.added.isEmpty())
        assertTrue(result.removed.isEmpty())
    }

    @Test fun unchangedVersusReorderAndMetadataRefreshAreDistinguished() {
        val before = local()
        assertFalse(previewPlaylistSync(before, remote("a", "b")).hasChanges)
        assertTrue(previewPlaylistSync(before, remote("b", "a")).hasChanges)
        val changed = remote("a", "b")
        changed.songs.first().raw.put("name", "新元数据")
        assertTrue(previewPlaylistSync(before, changed).hasChanges)
    }

    @Test fun locallyAddedSongsSurviveBeingAddedAndRemovedByTheOriginalPlaylist() {
        val overlap = previewPlaylistSync(local(), remote("a", "b", "extra")).updated
        val next = previewPlaylistSync(overlap, remote("a", "b"))
        assertEquals(listOf("wy_a", "wy_b", "wy_extra"), next.updated.songs.map { it.uid })
        assertEquals(setOf("wy_extra"), next.updated.locallyAddedUids)
        assertTrue(next.removed.isEmpty())
    }

    @Test fun duplicateLegacyRemovalsAppearOnlyOnceInDifferenceList() {
        val before = local().copy(songs = listOf(song("a"), song("a"), song("b")))
        val preview = previewPlaylistSync(before, remote("b"))
        assertEquals(listOf("wy_a"), preview.removed.map { it.uid })
    }

    @Test fun previewUsesRemoteOrderRemovesOnlyManagedTracksAndKeepsLocalIdentity() {
        val before = local()
        val preview = previewPlaylistSync(before, remote("b", "c"))
        assertEquals(listOf("wy_b", "wy_c", "wy_extra"), preview.updated.songs.map { it.uid })
        assertEquals(before.id, preview.updated.id)
        assertEquals(before.name, preview.updated.name)
        assertEquals(setOf("wy_b", "wy_c"), preview.updated.lastSyncedUids)
        assertEquals(listOf("wy_c"), preview.added.map { it.uid })
        assertEquals(listOf("wy_a"), preview.removed.map { it.uid })
        assertEquals(listOf("wy_a", "wy_b", "wy_extra"), before.songs.map { it.uid })
    }

    @Test fun completeMembershipKeepsUnavailableOldDetailsAndRemovesOnlyConfirmedMissingMembers() {
        val result = remote("c").copy(memberUids = listOf("wy_b", "wy_unreadable-new", "wy_c"), unavailableCount = 2)
        val preview = previewPlaylistSync(local(), result)

        assertTrue(preview.isPartial)
        assertFalse(preview.deletionsDeferred)
        assertEquals(listOf("wy_b", "wy_c", "wy_extra"), preview.updated.songs.map { it.uid })
        assertEquals(listOf("wy_a"), preview.removed.map { it.uid })
        assertEquals(listOf("wy_c"), preview.added.map { it.uid })
        assertEquals(result.memberUids.toSet(), preview.updated.lastSyncedUids)
        assertTrue(preview.warning.orEmpty().contains("2 条歌曲信息不可用"))

        val recovered = previewPlaylistSync(preview.updated, remote("b", "unreadable-new", "c"))
        assertEquals(listOf("wy_b", "wy_unreadable-new", "wy_c", "wy_extra"), recovered.updated.songs.map { it.uid })
        assertEquals(listOf("wy_unreadable-new"), recovered.added.map { it.uid })
        assertFalse(recovered.isPartial)
    }

    @Test fun knownMembershipWithoutAnyDetailsCanKeepTheExistingSongs() {
        val result = remote().copy(memberUids = listOf("wy_a", "wy_b"), unavailableCount = 2)
        val preview = previewPlaylistSync(local(), result)
        assertEquals(local().songs.map { it.uid }, preview.updated.songs.map { it.uid })
        assertTrue(preview.isPartial)
        assertFalse(preview.deletionsDeferred)
        assertFalse(preview.hasChanges)
        assertTrue(preview.removed.isEmpty())
    }

    @Test fun partialUpdateKeepsOrderRefreshesDetailsAndRetainsTheManagedBaselineUntilACompleteRead() {
        val result = remote("b", "new").copy(membershipComplete = false, unavailableCount = 1)
        result.songs.first().raw.put("name", "新的歌曲信息")
        val partial = previewPlaylistSync(local(), result)

        assertEquals(listOf("wy_a", "wy_b", "wy_extra", "wy_new"), partial.updated.songs.map { it.uid })
        assertEquals("新的歌曲信息", partial.updated.songs[1].name)
        assertEquals(setOf("wy_a", "wy_b", "wy_new"), partial.updated.lastSyncedUids)
        assertEquals(setOf("wy_extra"), partial.updated.locallyAddedUids)
        assertTrue(partial.removed.isEmpty())
        assertTrue(partial.deletionsDeferred)
        assertFalse(partial.sourceOrderApplied)

        val complete = previewPlaylistSync(partial.updated, remote("b"))
        assertEquals(listOf("wy_b", "wy_extra"), complete.updated.songs.map { it.uid })
        assertEquals(listOf("wy_a", "wy_new"), complete.removed.map { it.uid })
        assertFalse(complete.deletionsDeferred)
    }

    @Test fun partialFirstBindingKeepsOldOrderAndOnlyHandsKnownOverlappingMembersToTheSource() {
        val before = local().copy(importSource = null, lastSyncedUids = null, locallyAddedUids = emptySet())
        val partial = previewPlaylistSync(before, remote("b", "c").copy(membershipComplete = false))
        assertTrue(partial.firstBinding)
        assertEquals(listOf("wy_a", "wy_b", "wy_extra", "wy_c"), partial.updated.songs.map { it.uid })
        assertEquals(setOf("wy_a", "wy_extra"), partial.updated.locallyAddedUids)
        val complete = previewPlaylistSync(partial.updated, remote("c"))
        assertEquals(listOf("wy_c", "wy_a", "wy_extra"), complete.updated.songs.map { it.uid })
        assertEquals(listOf("wy_b"), complete.removed.map { it.uid })
    }

    @Test fun partialAndCompleteUpdatesPreserveExplicitExclusionsAndLocalAdditions() {
        val before = local().copy(songs = listOf(song("b"), song("extra")), excludedImportedUids = setOf("wy_a"))
        val partial = previewPlaylistSync(before, remote("a", "c").copy(membershipComplete = false))
        assertEquals(listOf("wy_b", "wy_extra", "wy_c"), partial.updated.songs.map { it.uid })
        assertEquals(setOf("wy_a"), partial.updated.excludedImportedUids)
        assertEquals(setOf("wy_extra"), partial.updated.locallyAddedUids)
        val complete = previewPlaylistSync(partial.updated, remote("a", "c"))
        assertEquals(listOf("wy_c", "wy_extra"), complete.updated.songs.map { it.uid })
        assertEquals(listOf("wy_b"), complete.removed.map { it.uid })
    }

    @Test fun completeKugouPagesWithUnknownSlotsAndInPageDuplicatesPlaceNewSongsInSourceOrder() = runBlocking {
        val kgLink = PlaylistImportLink.parse("https://www.kugou.com/songlist/gcid_abc123/")
        fun kgSong(id: String) = song(id, "kg")
        val before = UserLibrary.UserPlaylist("kg-local", "本地名称",
            listOf(kgSong("a"), kgSong("b"), kgSong("unconfirmed"), kgSong("manual")),
            kgLink, setOf("kg_a", "kg_b", "kg_unconfirmed"), locallyAddedUids = setOf("kg_manual"))
        val requested = mutableListOf<Int>()
        // 缩小真实酷狗返回的形状：未知槽位计入原始条目，合法重复只出现在同一页。
        val result = PlaylistImporter.read(kgLink) { page ->
            requested += page
            when (page) {
                1 -> SongPage(listOf(kgSong("top"), kgSong("a"), kgSong("a")),
                    total = 7, page = 1, allPage = 2, pageSize = 4, rawCount = 4,
                    memberUids = listOf("kg_top", "kg_a", null, "kg_a"))
                2 -> SongPage(listOf(kgSong("middle"), kgSong("b")),
                    total = 7, page = 2, allPage = 2, pageSize = 4, rawCount = 3,
                    memberUids = listOf("kg_middle", "kg_b", null))
                else -> error("不应读取额外页面")
            }
        }

        assertEquals(listOf(1, 2), requested)
        assertEquals(7, requireNotNull(result.reportedTotal))
        assertEquals(1, result.duplicates)
        assertEquals(2, result.unavailableCount)
        assertFalse(result.membershipComplete)
        assertTrue(result.memberOrderComplete)
        assertEquals(listOf("kg_top", "kg_a", "kg_middle", "kg_b"), result.memberUids)
        val preview = previewPlaylistSync(before, result)
        assertEquals(listOf("kg_top", "kg_a", "kg_middle", "kg_b", "kg_unconfirmed", "kg_manual"),
            preview.updated.songs.map { it.uid })
        assertEquals(listOf("kg_top", "kg_middle"), preview.added.map { it.uid })
        assertTrue(preview.removed.isEmpty())
        assertTrue(preview.deletionsDeferred)
        assertTrue(preview.sourceOrderApplied)
        assertEquals(setOf("kg_a", "kg_b", "kg_unconfirmed", "kg_top", "kg_middle"), preview.updated.lastSyncedUids)
        assertEquals(before.locallyAddedUids, preview.updated.locallyAddedUids)
        assertEquals(before.id, preview.updated.id)
        assertEquals(before.name, preview.updated.name)
    }

    @Test fun knownSourceOrderRepairsPreviouslyAppendedSongsWithoutAdditionsAndIsIdempotent() = runBlocking {
        val before = local().copy(
            songs = listOf(song("a"), song("b"), song("late"), song("unconfirmed"), song("extra")),
            lastSyncedUids = setOf("wy_a", "wy_b", "wy_late", "wy_unconfirmed", "wy_excluded"),
            excludedImportedUids = setOf("wy_excluded"),
        )
        val result = PlaylistImporter.read(link) {
            SongPage(listOf(song("late"), song("a"), song("b"), song("excluded")),
                total = 5, page = 1, allPage = 1, pageSize = 5, rawCount = 5,
                memberUids = listOf("wy_late", "wy_a", "wy_b", "wy_excluded", null))
        }
        val preview = previewPlaylistSync(before, result)

        assertFalse(result.membershipComplete)
        assertTrue(result.memberOrderComplete)
        assertEquals(listOf("wy_late", "wy_a", "wy_b", "wy_unconfirmed", "wy_extra"), preview.updated.songs.map { it.uid })
        assertTrue(preview.hasChanges)
        assertTrue(preview.added.isEmpty())
        assertTrue(preview.removed.isEmpty())
        assertTrue(preview.deletionsDeferred)
        assertTrue(preview.sourceOrderApplied)
        assertEquals(before.lastSyncedUids, preview.updated.lastSyncedUids)
        assertEquals(before.excludedImportedUids, preview.updated.excludedImportedUids)
        assertEquals(before.locallyAddedUids, preview.updated.locallyAddedUids)
        assertEquals(before.id, preview.updated.id)
        assertEquals(before.name, preview.updated.name)
        val repeated = previewPlaylistSync(preview.updated, result)
        assertFalse(repeated.hasChanges)
        assertTrue(repeated.added.isEmpty())
        assertTrue(repeated.removed.isEmpty())
        assertTrue(repeated.deletionsDeferred)
        assertTrue(repeated.sourceOrderApplied)
    }

    @Test fun knownMemberOrderWinsOverDetailOrderAndReusesMissingOldDetails() = runBlocking {
        val before = local()
        before.songs.single { it.uid == "wy_b" }.raw.put("albumName", "保留的旧专辑")
        val refreshedA = song("a").also { it.raw.put("name", "已更新的 A") }
        val result = PlaylistImporter.read(link) {
            SongPage(listOf(refreshedA, song("new")), total = 4, page = 1, allPage = 1,
                pageSize = 4, rawCount = 4, memberUids = listOf("wy_b", "wy_new", "wy_a", null))
        }
        val preview = previewPlaylistSync(before, result)

        assertFalse(result.membershipComplete)
        assertTrue(result.memberOrderComplete)
        assertEquals(2, result.unavailableCount)
        assertEquals(listOf("wy_b", "wy_new", "wy_a", "wy_extra"), preview.updated.songs.map { it.uid })
        assertEquals("b", preview.updated.songs.first().name)
        assertEquals("保留的旧专辑", preview.updated.songs.first().albumName)
        assertEquals("已更新的 A", preview.updated.songs.single { it.uid == "wy_a" }.name)
        assertEquals(listOf("wy_new"), preview.added.map { it.uid })
        assertTrue(preview.removed.isEmpty())
        assertTrue(preview.deletionsDeferred)
        assertTrue(preview.sourceOrderApplied)
    }

    @Test fun unknownSlotsCannotRestoreOrderEvidenceAfterLaterPageFailuresOrContradictions() = runBlocking {
        val first = SongPage(listOf(song("b")), total = 4, page = 1, allPage = 2,
            pageSize = 2, rawCount = 2, memberUids = listOf("wy_b", null))
        val second = SongPage(listOf(song("new")), total = 4, page = 2, allPage = 2,
            pageSize = 2, rawCount = 2, memberUids = listOf("wy_new", null))
        val variants = listOf(
            Triple("later page failed", null, listOf("wy_a", "wy_b", "wy_extra")),
            Triple("metadata changed before another unknown slot", second.copy(total = 5),
                listOf("wy_a", "wy_b", "wy_extra", "wy_new")),
            Triple("overlapping pages with unknown slots",
                second.copy(entries = listOf(song("b")), memberUids = listOf("wy_b", null)),
                listOf("wy_a", "wy_b", "wy_extra")),
        )
        for ((label, last, expected) in variants) {
            val result = PlaylistImporter.read(link) { page ->
                if (page == 1) first else last ?: error("offline")
            }
            val preview = previewPlaylistSync(local(), result)
            assertFalse(label, result.membershipComplete)
            assertFalse(label, result.memberOrderComplete)
            assertFalse(label, preview.sourceOrderApplied)
            assertTrue(label, preview.deletionsDeferred)
            assertTrue(label, preview.removed.isEmpty())
            assertEquals(label, expected, preview.updated.songs.map { it.uid })
        }
    }

    @Test fun repairingDetailMembershipCannotRestoreRejectedSourceOrderEvidence() = runBlocking {
        val result = PlaylistImporter.read(link) {
            SongPage(listOf(song("new"), song("b")), total = 2, page = 1, allPage = 1,
                pageSize = 2, rawCount = 2, memberUids = listOf("wy_b", "wy_a"))
        }
        // 导入器为保留可用歌曲补入 new 后，结果身份表面一致，但原始成员顺序已失去证据。
        assertEquals(listOf("wy_b", "wy_a", "wy_new"), result.memberUids)
        assertTrue(result.songs.all { it.uid in result.memberUids })
        assertTrue(result.warning.orEmpty().contains("身份不一致"))
        assertFalse(result.membershipComplete)
        assertFalse(result.memberOrderComplete)
        val preview = previewPlaylistSync(local(), result)
        assertEquals(listOf("wy_a", "wy_b", "wy_extra", "wy_new"), preview.updated.songs.map { it.uid })
        assertFalse(preview.sourceOrderApplied)
        assertTrue(preview.deletionsDeferred)
        assertTrue(preview.removed.isEmpty())
    }

    @Test fun contradictoryMembersCannotAuthorizeDeletionEvenIfAResultClaimsCompleteness() {
        for (ids in listOf(listOf("wy_a"), listOf("wy_b", ""), listOf("tx_b"))) {
            val preview = previewPlaylistSync(local(), remote("b").copy(memberUids = ids, memberOrderComplete = true))
            assertTrue(preview.deletionsDeferred)
            assertFalse(preview.sourceOrderApplied)
            assertTrue(preview.isPartial)
            assertTrue(preview.removed.isEmpty())
            assertEquals(listOf("wy_a", "wy_b", "wy_extra"), preview.updated.songs.map { it.uid })
            assertTrue(preview.warning.orEmpty().contains("身份不一致"))
        }
    }

    @Test fun partialBaselineOverTheStorageLimitFailsBeforeTheFrozenSnapshotCanLoseItsBinding() {
        val baseline = (1..PlaylistImporter.MAX_SONGS).mapTo(linkedSetOf()) { "wy_$it" }
        val before = local().copy(lastSyncedUids = baseline)
        val error = assertThrows(IllegalArgumentException::class.java) {
            previewPlaylistSync(before, remote("new").copy(membershipComplete = false))
        }
        assertTrue(error.message.orEmpty().contains("来源更新记录超过"))
        assertEquals(link, before.importSource)
        assertEquals(baseline, before.lastSyncedUids)
    }
}
