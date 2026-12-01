package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistImportLink
import com.leyu.melora.playback.sdk.PlaylistImportResult
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistAutoUpdateTest {
    @Test fun aCheckRemainsDueAfterOneDayOrAfterClockCorrection() {
        val firstAttempt = 1_700_000_000_000L
        val day = 86_400_000L
        assertTrue(isPlaylistUpdateDue(0L, firstAttempt))
        assertFalse(isPlaylistUpdateDue(firstAttempt, firstAttempt))
        assertFalse(isPlaylistUpdateDue(firstAttempt, firstAttempt + day - 1))
        assertTrue(isPlaylistUpdateDue(firstAttempt, firstAttempt + day))
        assertTrue(isPlaylistUpdateDue(firstAttempt, firstAttempt - 1))
    }

    @Test fun automaticChecksSkipUnboundAndRecentPlaylistsAndSafelyMergeIncompleteOnes() = runBlocking {
        val notBound = playlist(1).copy(importSource = null, lastSyncedUids = null)
        val alreadyChecked = playlist(2)
        val incomplete = playlist(3)
        val unchanged = playlist(4)
        val changed = playlist(5)
        val playlists = listOf(notBound, alreadyChecked, incomplete, unchanged, changed)
        val attempts = mutableListOf<String>()
        val reads = mutableListOf<String>()
        val commits = mutableListOf<PlaylistSyncPreview>()
        val failures = mutableListOf<Exception>()

        updateImportedPlaylists(
            playlistIds = playlists.map { it.id },
            currentPlaylist = { id -> playlists.firstOrNull { it.id == id } },
            claimAttempt = { id ->
                attempts += id
                id != alreadyChecked.id
            },
            read = { link ->
                reads += link
                when (link) {
                    incomplete.importSource!!.value -> remote(incomplete, song("partial"))
                        .copy(membershipComplete = false, readWarnings = listOf("读取不完整"))
                    unchanged.importSource!!.value -> remote(unchanged, song("old"))
                    changed.importSource!!.value -> remote(changed, song("new"))
                    else -> error("Unexpected playlist URL")
                }
            },
            commit = { preview ->
                commits += preview
                preview.updated
            },
            onFailure = { failure -> failures += failure },
        )

        assertEquals(listOf(alreadyChecked.id, incomplete.id, unchanged.id, changed.id), attempts)
        assertEquals(listOf(incomplete, unchanged, changed).map { it.importSource!!.value }, reads)
        assertTrue(failures.isEmpty())
        assertEquals(listOf(incomplete.id, changed.id), commits.map { it.expected.id })
        assertEquals(listOf("wy_old", "wy_partial"), commits.first().updated.songs.map { it.uid })
        assertEquals(setOf("wy_old", "wy_partial"), commits.first().updated.lastSyncedUids)
        assertTrue(commits.first().deletionsDeferred)
        assertEquals(listOf("wy_new"), commits.last().updated.songs.map { it.uid })
    }

    @Test fun cancelledReadCannotCommitOrContinueToNextPlaylist() = runBlocking {
        val first = playlist(1)
        val playlists = listOf(first, playlist(2))
        var readCount = 0
        var commitCount = 0
        val refresh = launch {
            updateImportedPlaylists(
                playlistIds = playlists.map { it.id },
                currentPlaylist = { id -> playlists.firstOrNull { it.id == id } },
                claimAttempt = { true },
                read = {
                    readCount++
                    coroutineContext.cancel()
                    remote(first, song("new"))
                },
                commit = { preview ->
                    commitCount++
                    preview.updated
                },
                onFailure = { error("Cancellation was reported as an update failure") },
            )
        }
        refresh.join()
        assertTrue(refresh.isCancelled)
        assertEquals(1, readCount)
        assertEquals(0, commitCount)
    }

    @Test fun automaticCheckRepairsOnlyKnownSourceOrderWithoutWritingAgain() = runBlocking {
        var current = playlist(1).copy(
            songs = listOf(song("old"), song("unknown-old"), song("manual"), song("new")),
            lastSyncedUids = linkedSetOf("wy_old", "wy_unknown-old", "wy_new"),
            locallyAddedUids = setOf("wy_manual"),
        )
        val original = current
        val loaded = remote(current, song("new")).copy(
            songs = listOf(song("new"), song("old")), reportedTotal = 3,
            membershipComplete = false, memberUids = listOf("wy_new", "wy_old"),
            unavailableCount = 1, memberOrderComplete = true,
        )
        val commits = mutableListOf<PlaylistSyncPreview>()
        var readCount = 0

        repeat(2) {
            updateImportedPlaylists(
                playlistIds = listOf(current.id),
                currentPlaylist = { id -> current.takeIf { it.id == id } },
                claimAttempt = { true },
                read = { source ->
                    assertEquals(current.importSource!!.value, source)
                    readCount++
                    loaded
                },
                commit = { preview ->
                    commits += preview
                    current = preview.updated
                    current
                },
                onFailure = { throw it },
            )
        }

        assertEquals(2, readCount)
        assertEquals(1, commits.size)
        val applied = commits.single()
        assertTrue(applied.hasChanges)
        assertTrue(applied.sourceOrderApplied)
        assertTrue(applied.isPartial)
        assertTrue(applied.deletionsDeferred)
        assertTrue(applied.added.isEmpty())
        assertTrue(applied.removed.isEmpty())
        assertEquals(listOf("wy_new", "wy_old", "wy_unknown-old", "wy_manual"), current.songs.map { it.uid })
        assertEquals(original.lastSyncedUids, current.lastSyncedUids)
        assertEquals(original.locallyAddedUids, current.locallyAddedUids)
    }

    private fun playlist(id: Int) = UserLibrary.UserPlaylist(
        id.toString(), "歌单 $id", listOf(song("old")),
        PlaylistImportLink.parse("https://music.163.com/#/playlist?id=$id"), setOf("wy_old"),
    )

    private fun remote(playlist: UserLibrary.UserPlaylist, song: OnlineSong) = PlaylistImportResult(
        "网易云音乐", playlist.name, null, listOf(song), 1, 0, true, playlist.importSource,
    )

    private fun song(id: String) = OnlineSong(JSONObject().put("source", "wy").put("songmid", id).put("name", id))
}
