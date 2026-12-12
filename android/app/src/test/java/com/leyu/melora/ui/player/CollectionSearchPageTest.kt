package com.leyu.melora.ui.player

import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionSearchPageTest {
    private val song = OnlineSong(JSONObject().put("source", "wy").put("songmid", "1").put("name", "测试"))

    @Test fun threeFilteredPagesLeaveNextPageAvailable() = runBlocking {
        val requested = mutableListOf<Int>()
        val first = collectMatchingSongPage(1, { false }) {
            requested += it
            SongPage(emptyList(), total = 0, page = 1, allPage = 4, rawCount = 30)
        }
        assertTrue(first.songs.isEmpty())
        assertEquals(4, first.nextPage)

        val second = collectMatchingSongPage(checkNotNull(first.nextPage), { true }) {
            requested += it
            SongPage(listOf(song), total = 0, page = 1, allPage = 4)
        }
        assertEquals(listOf(1, 2, 3, 4), requested)
        assertEquals(listOf(song), second.songs)
        assertNull(second.nextPage)
    }

    @Test fun suppliedTotalStopsOnTheLastPageEvenIfEveryRowIsFiltered() = runBlocking {
        val requested = mutableListOf<Int>()
        val last = collectMatchingSongPage(1, { false }) {
            requested += it
            SongPage(emptyList(), total = 31, page = 1, allPage = 0, rawCount = if (it == 1) 30 else 1)
        }
        assertEquals(listOf(1, 2), requested)
        assertTrue(last.songs.isEmpty())
        assertNull(last.nextPage)
    }

    private val album = SongsCollection("范特西", "专辑", "范特西", "kw", "范特西", "周杰伦")

    private fun track(id: Int, title: String = "范特西", albumId: String = "1287") =
        OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("name", "歌$id")
            .put("albumId", albumId).put("albumName", title).put("singer", "周杰伦"))

    @Test fun unrelatedAndDuplicatePagesCannotKeepTheAlbumFooterAlive() = runBlocking {
        val requested = mutableListOf<Int>()
        val rows = mutableListOf<OnlineSong>()
        val next = CollectionSearch(album).load(1, emptyList(), { rows.addAll(it.songs) }) {
            requested += it
            if (it > 1) assertEquals(1, rows.size)
            SongPage(listOf(track(1), track(2, "依然范特西"), track(3, "范特西PLUS")), 1140, it, 38)
        }
        assertEquals(listOf(1, 2, 3, 4), requested)
        assertEquals(listOf("kw_1"), rows.map { it.uid })
        assertNull(next)
    }

    @Test fun albumLookaheadSkipsBlockedAndRepeatedRowsAndConsumesTheLastPageOnce() = runBlocking {
        val search = CollectionSearch(album)
        val asked = mutableListOf<Int>()
        var visible = emptyList<OnlineSong>()
        suspend fun load(page: Int) = search.load(page, visible, { visible = it.songs }) {
            asked += it
            val entries = when (it) {
                1, 2 -> listOf(track(1))
                3 -> emptyList()
                else -> listOf(track(2), track(2))
            }
            SongPage(entries, total = 92, page = 1, allPage = 0, rawCount = if (it == 4) 2 else 30)
        }
        val next = checkNotNull(load(1))
        assertEquals(listOf("kw_1"), visible.map { it.uid })
        assertNull(load(next))
        assertEquals(listOf("kw_1", "kw_2"), visible.map { it.uid })
        assertEquals(listOf(1, 2, 3, 4), asked)
    }

    @Test fun albumPublishesFirstMatchBeyondThreeFilteredPagesWithoutAnEmptyScreen() = runBlocking {
        val requested = mutableListOf<Int>()
        val rows = mutableListOf<OnlineSong>()
        val next = CollectionSearch(album).load(1, emptyList(), { rows.addAll(it.songs) }) {
            requested += it
            val entries = if (it == 4) listOf(track(4)) else emptyList()
            SongPage(entries, total = 150, page = it, allPage = 5, rawCount = 30)
        }
        assertEquals(listOf(1, 2, 3, 4, 5), requested)
        assertEquals(listOf("kw_4"), rows.map { it.uid })
        assertNull(next)
    }

    @Test fun failedProbeKeepsSongsAndCursorForRetry() = runBlocking {
        val search = CollectionSearch(album)
        var shown = CollectionSearchPage(emptyList(), 1)
        val result = runCatching {
            search.load(1, shown.songs, { shown = it }) {
                if (it == 2) error("离线")
                SongPage(listOf(track(1)), 31, it, 2)
            }
        }
        assertEquals("离线", result.exceptionOrNull()?.message)
        assertEquals(1, shown.songs.size)
        assertNull(search.load(checkNotNull(shown.nextPage), shown.songs, { shown = it }) {
            assertEquals(2, it)
            SongPage(listOf(track(2)), 31, it, 2)
        })
        assertEquals(listOf("kw_1", "kw_2"), shown.songs.map { it.uid })
    }

    @Test fun artistSearchRetainsItsCursorWithoutAlbumLookahead() = runBlocking {
        val search = CollectionSearch(album.copy(albumName = null))
        assertEquals(2, search.load(1, emptyList(), {}) {
            assertEquals(1, it)
            SongPage(listOf(track(1, "依然范特西")), 31, it, 2)
        })
    }

    @Test fun playerUsesProviderAlbumIdsAndIgnoresPlaceholderAndBookIds() {
        val selected = UiTrack.fromOnline(track(1))
        val id = selected.musicAlbumId()
        val known = album.copy(albumId = id)
        assertEquals("1287", known.albumCatalogId())
        assertTrue(!known.searchMatcher()(track(2, albumId = "47981920")))
        assertNull(selected.copy(source = "local").musicAlbumId())
        val tx = selected.copy(source = "tx", raw = JSONObject().put("albumId", "空"))
        assertNull(tx.musicAlbumId())
        val mid = "000I5jJB3blWeN"
        val raw = JSONObject().put("albumId", 8217).put("albumMid", mid)
        assertEquals(mid, album.copy(source = "tx", albumId = tx.copy(raw = raw).musicAlbumId()).albumCatalogId())
        assertNull(tx.copy(raw = raw.put("isBookChapter", true)).musicAlbumId())
    }
}
