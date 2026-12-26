package com.leyu.melora.playback.sdk

import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverKindTest {
    @Test fun onlyNetworkImagesScheduleRevalidation() {
        assertTrue(supportsCoverRefresh("https://example.org/album"))
        assertTrue(supportsCoverRefresh("http://example.org/book"))
        for (uri in listOf("file:///album.jpg", "content://media/1", "android.resource://app/1", "")) {
            assertFalse(supportsCoverRefresh(uri))
        }
    }

    @Test fun booksAndSongsShareLongExpiryWhileDirectoriesCanChangeSooner() {
        assertEquals(TimeUnit.DAYS.toMillis(90), CoverKind.Song.ttlMs)
        assertEquals(TimeUnit.DAYS.toMillis(90), CoverKind.Book.ttlMs)
        assertEquals(TimeUnit.DAYS.toMillis(7), CoverKind.Playlist.ttlMs)
        assertEquals(TimeUnit.HOURS.toMillis(12), CoverKind.Board.ttlMs)
    }

    @Test fun bookIdsAndExplicitBookKindsUseTheSamePolicyAcrossPlatforms() {
        val album = OnlinePlaylist(JSONObject().put("id", "book_album_21"))
        val qq = OnlinePlaylist(JSONObject().put("id", "albumMid").put("kind", "book"))
        val playlist = OnlinePlaylist(JSONObject().put("id", "21").put("name", "听书歌单"))
        assertEquals(CoverKind.Book, album.coverKind)
        assertEquals(CoverKind.Book, qq.coverKind)
        assertEquals(CoverKind.Playlist, playlist.coverKind)
    }
}
