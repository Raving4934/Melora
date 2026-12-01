package com.leyu.melora.ui.my

import com.leyu.melora.playback.*
import com.leyu.melora.playback.sdk.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistUpdateControllerTest {
    private val link = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=123")
    private fun song(id: String) = OnlineSong(JSONObject().put("source", "wy").put("songmid", id).put("name", id))
    private val local get() = UserLibrary.UserPlaylist("local", "本地名", listOf(song("a")), link, setOf("wy_a"))
    private val remote get() = PlaylistImportResult("网易云音乐", "远端名", null, listOf(song("b")), 1, 0, true, link)

    @Test fun partialPreviewReplacesThePreviousDiffAndFailedRetryCannotReuseIt() = runBlocking {
        var result = remote
        var fail = false
        var commits = 0
        val controller = PlaylistUpdateController({ local }, { _, _ -> if (fail) error("网络失败") else result }, { commits++; it.updated })
        controller.read()
        assertNotNull(controller.state.value.preview)
        result = remote.copy(membershipComplete = false, reportedTotal = 2, readWarnings = listOf("第2页失败"))
        controller.read()
        val partial = checkNotNull(controller.state.value.preview)
        assertTrue(partial.isPartial)
        assertTrue(partial.deletionsDeferred)
        assertTrue(partial.removed.isEmpty())
        assertEquals(listOf("wy_a", "wy_b"), partial.updated.songs.map { it.uid })
        assertNull(controller.state.value.error)
        fail = true
        controller.read()
        assertNull(controller.state.value.preview)
        assertTrue(controller.state.value.error!!.contains("网络失败"))
        assertNull(controller.confirm())
        assertFalse(controller.state.value.busy)
        assertEquals(0, commits)
        fail = false; result = remote
        controller.read()
        assertNotNull(controller.state.value.preview)
        assertNull(controller.state.value.error)
    }

    @Test fun partialReadCanConfirmKnownAdditionsAndRefreshedDetailsWithoutRemovingOldSongs() = runBlocking {
        val refreshed = OnlineSong(JSONObject(song("a").raw.toString()).put("name", "已更新的信息"))
        val partial = remote.copy(songs = listOf(refreshed, song("b")), memberUids = listOf("wy_a", "wy_b"),
            membershipComplete = false, reportedTotal = 3, readWarnings = listOf("后续分页失败"))
        var commits = 0
        val controller = PlaylistUpdateController({ local }, { _, _ -> partial }, { commits++; it.updated })
        controller.read()
        val preview = checkNotNull(controller.state.value.preview)
        assertTrue(preview.isPartial)
        assertTrue(preview.deletionsDeferred)
        assertEquals(listOf("wy_b"), preview.added.map { it.uid })
        assertTrue(preview.removed.isEmpty())
        assertEquals(0, commits)

        val saved = checkNotNull(controller.confirm())
        assertEquals(listOf("wy_a", "wy_b"), saved.songs.map { it.uid })
        assertEquals("已更新的信息", saved.songs.first().name)
        assertEquals(1, commits)
    }

    @Test fun partialReadWithConfirmedOrderCanSaveAnOrderOnlyCorrection() = runBlocking {
        val before = local.copy(songs = listOf(song("a"), song("b")), lastSyncedUids = setOf("wy_a", "wy_b"))
        val reordered = remote.copy(songs = listOf(song("b"), song("a")), memberUids = listOf("wy_b", "wy_a"),
            reportedTotal = 3, membershipComplete = false, memberOrderComplete = true, unavailableCount = 1)
        var commits = 0
        val controller = PlaylistUpdateController({ before }, { _, _ -> reordered }, { commits++; it.updated })
        controller.read()
        val preview = checkNotNull(controller.state.value.preview)
        assertTrue(preview.sourceOrderApplied)
        assertTrue(preview.deletionsDeferred)
        assertTrue(preview.added.isEmpty())
        assertTrue(preview.removed.isEmpty())
        assertTrue(preview.hasChanges)
        assertEquals(0, commits)

        val saved = checkNotNull(controller.confirm())
        assertEquals(listOf("wy_b", "wy_a"), saved.songs.map { it.uid })
        assertEquals(before.lastSyncedUids, saved.lastSyncedUids)
        assertEquals(1, commits)
    }

    @Test fun completeMembershipWithMissingDetailsPreservesKnownSongsAndAllowsConfirmedRemovals() = runBlocking {
        val before = local.copy(songs = listOf(song("a"), song("removed")), lastSyncedUids = setOf("wy_a", "wy_removed"))
        val missingDetails = remote.copy(memberUids = listOf("wy_a", "wy_b"), reportedTotal = 2, unavailableCount = 1)
        var commits = 0
        val controller = PlaylistUpdateController({ before }, { _, _ -> missingDetails }, { commits++; it.updated })
        controller.read()
        val preview = checkNotNull(controller.state.value.preview)
        assertTrue(preview.isPartial)
        assertFalse(preview.deletionsDeferred)
        assertEquals(listOf("wy_removed"), preview.removed.map { it.uid })
        assertEquals(listOf("wy_a", "wy_b"), preview.updated.songs.map { it.uid })
        assertEquals("a", preview.updated.songs.first().name)
        assertNotNull(controller.confirm())
        assertEquals(1, commits)
    }

    @Test fun partialNoOpAndAllMissingDetailsCannotReportASave() = runBlocking {
        for (complete in listOf(false, true)) {
            var commits = 0
            val missingDetails = remote.copy(songs = emptyList(), memberUids = listOf("wy_a"),
                membershipComplete = complete, reportedTotal = if (complete) 1 else 2, unavailableCount = 1)
            val controller = PlaylistUpdateController({ local }, { _, _ -> missingDetails }, { commits++; it.updated })
            controller.read()
            val preview = checkNotNull(controller.state.value.preview)
            assertTrue(preview.isPartial)
            assertEquals(!complete, preview.deletionsDeferred)
            assertFalse(preview.hasChanges)
            assertNull(controller.confirm())
            assertEquals(0, commits)
            assertNotNull(controller.state.value.preview)
        }
    }

    @Test fun cancellationEvenFromNonCooperativeReaderNeverPublishesPreviewOrError() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = PlaylistUpdateController({ local }, { _, _ ->
            withContext(NonCancellable) { entered.complete(Unit); release.await() }
            remote
        })
        val task = launch { controller.read() }
        entered.await(); task.cancel(); release.complete(Unit); task.join()
        assertNull(controller.state.value.preview)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.busy)
    }

    @Test fun busyReadAndConfirmationAreNotDuplicatedAndDeletionIsReported() = runBlocking {
        var reads = 0
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var current: UserLibrary.UserPlaylist? = local
        val controller = PlaylistUpdateController({ current }, { _, _ -> reads++; entered.complete(Unit); release.await(); remote })
        val task = launch { controller.read() }
        entered.await()
        controller.read()
        assertNull(controller.confirm())
        assertEquals(1, reads)
        release.complete(Unit); task.join()
        current = null
        controller.read()
        assertNull(controller.state.value.preview)
        assertTrue(controller.state.value.error!!.contains("删除"))
    }

    @Test fun saveFailureKeepsPreviewForRetryAndConflictRequiresFreshRead() = runBlocking {
        var failure: Exception? = java.io.IOException("disk full")
        val controller = PlaylistUpdateController({ local }, { _, _ -> remote }, { failure?.let { throw it }; it.updated })
        controller.read()
        assertNull(controller.confirm())
        assertNotNull(controller.state.value.preview)
        assertTrue(controller.state.value.error!!.contains("disk full"))
        failure = IllegalStateException("歌单已被修改")
        assertNull(controller.confirm())
        assertNull(controller.state.value.preview)
        assertFalse(controller.state.value.busy)
        failure = null
        controller.read()
        assertNotNull(controller.confirm())
    }

    @Test fun sourceLessPlaylistCannotReadOrCommitEvenWithPlatformSongs() = runBlocking {
        val before = local.copy(importSource = null, lastSyncedUids = null)
        var reads = 0
        var commits = 0
        val controller = PlaylistUpdateController({ before }, { _, _ -> reads++; remote }, { commits++; it.updated })
        repeat(2) { controller.read() }
        assertEquals(0, reads)
        assertNull(controller.state.value.preview)
        assertTrue(controller.state.value.error!!.contains("没有导入来源"))
        assertFalse(controller.state.value.busy)
        assertNull(controller.confirm())
        assertEquals(0, commits)
    }

    @Test fun differentReturnedSourceIsRejectedAndRereadCanRecover() = runBlocking {
        var result = remote.copy(importSource = PlaylistImportLink.parse("https://music.163.com/#/playlist?id=999"))
        val controller = PlaylistUpdateController({ local }, { _, _ -> result })
        controller.read()
        assertNull(controller.state.value.preview)
        assertNotNull(controller.state.value.error)
        result = remote
        controller.read()
        assertNotNull(controller.state.value.preview)
        assertNull(controller.state.value.error)
    }

    @Test fun importedPlaylistWithoutBaselineKeepsExistingSongsOnFirstUpdate() = runBlocking {
        val before = local.copy(lastSyncedUids = null)
        val controller = PlaylistUpdateController({ before }, { _, _ -> remote })
        controller.read()
        val preview = controller.state.value.preview!!
        assertTrue(preview.firstBinding)
        assertTrue(preview.removed.isEmpty())
        assertTrue(preview.updated.songs.map { it.uid }.containsAll(before.songs.map { it.uid }))
        assertEquals(link, preview.updated.importSource)
    }

    @Test fun unchangedReadCannotBeConfirmedOrWritten() = runBlocking {
        var commits = 0
        val controller = PlaylistUpdateController({ local }, { _, _ -> remote.copy(songs = local.songs, memberUids = local.songs.map { it.uid }) }, { commits++; it.updated })
        controller.read()
        assertFalse(controller.state.value.preview!!.hasChanges)
        assertNull(controller.confirm())
        assertEquals(0, commits)
    }

    @Test fun readingProducesPreviewAndOnlyExplicitConfirmCallsCommit() = runBlocking {
        var commits = 0
        var requested: String? = null
        val controller = PlaylistUpdateController(currentPlaylist = { local },
            readPlaylist = { text, progress ->
                requested = text
                progress(PlaylistImportProgress(1, 1, 1))
                remote
            }, commit = { commits++; it.updated })
        controller.read()
        assertEquals(link.value, requested)
        assertEquals(0, commits)
        assertEquals(listOf("wy_b"), controller.state.value.preview!!.added.map { it.uid })
        assertFalse(controller.state.value.loading)
        val saved = controller.confirm()
        assertEquals("local", saved!!.id)
        assertEquals("本地名", saved.name)
        assertEquals(1, commits)
    }
}
