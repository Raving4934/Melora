package com.leyu.melora.ui.search

import android.content.ContextWrapper
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.PlaylistPage
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSearchPaginationTest {
    private val context = ContextWrapper(null)
    private val keyword = "playlist-cursor-${System.nanoTime()}"

    @After fun cleanup() {
        for (source in PlatformSource.musicIds) OnlineCache.clear("search:playlists:$source:$keyword:1")
    }

    @Test fun filteredFirstPageFindsSecondPageAndStopsAtTheKnownLastPage() = runBlocking {
        val requests = mutableListOf<Int>()
        suspend fun load(batch: Int, cursors: Map<String, Int>? = null): SearchResults =
            searchResultPage(
                context, SearchCategory.Playlist, PlatformSource.Netease, keyword, batch, sourcePages = cursors,
                loadPlaylistPage = { _, source, _, page ->
                    assertEquals("wy", source)
                    requests += page
                    when (page) {
                        1 -> PlaylistPage(emptyList(), total = 41, page = 1, pageSize = 20, rawCount = 20)
                        2 -> PlaylistPage((21..40).map { playlist(source, it) }, total = 0, page = 2, pageSize = 20)
                        3 -> PlaylistPage(listOf(playlist(source, 41)), total = 0, page = 3, pageSize = 20)
                        else -> error("目录已结束，不应读取第 $page 页")
                    }
                },
            )

        val first = load(1)
        assertTrue(first.isEmpty)
        assertEquals(mapOf("wy" to 2), first.nextSourcePages)
        val second = first.withPage(load(2, first.nextSourcePages))
        assertEquals((21..40).map(Int::toString), second.playlists.map(OnlinePlaylist::id))
        assertEquals(mapOf("wy" to 3), second.nextSourcePages)
        val third = second.withPage(load(3, second.nextSourcePages))
        assertEquals((21..41).map(Int::toString), third.playlists.map(OnlinePlaylist::id))
        assertFalse(third.hasMore)
        assertEquals(listOf(1, 2, 3), requests)
    }

    @Test fun aggregateAdvancesEachSourceAndRetriesOnlyItsFailedCursor() = runBlocking {
        val requests = CopyOnWriteArrayList<Pair<String, Int>>()
        var rejectTencent = true
        suspend fun load(batch: Int, cursors: Map<String, Int>? = null): SearchResults =
            searchResultPage(
                context, SearchCategory.Playlist, PlatformSource.All, keyword, batch, sourcePages = cursors,
                loadPlaylistPage = { _, source, _, page ->
                    requests += source to page
                    when (source) {
                        "kw" -> PlaylistPage(listOf(playlist(source, 2)), total = 1, page = page)
                        "kg" -> PlaylistPage(emptyList(), total = 100, page = page, rawCount = 0)
                        "tx" -> {
                            if (rejectTencent) throw IOException("测试超时")
                            PlaylistPage(listOf(playlist(source, 2)), total = 1, page = page)
                        }
                        "wy" -> if (page == 1) {
                            PlaylistPage(listOf(playlist(source, 1), playlist(source, 2)), total = 40, page = page, rawCount = 20)
                        } else {
                            PlaylistPage(listOf(playlist(source, 2), playlist(source, 3)), total = 0, page = page)
                        }
                        "mg" -> if (page == 1) {
                            PlaylistPage(emptyList(), total = 0, page = page, rawCount = 20)
                        } else {
                            PlaylistPage(listOf(playlist(source, 2)), total = 21, page = page)
                        }
                        else -> error("未知测试源 $source")
                    }
                },
            )
        val first = load(1)
        assertEquals(mapOf("tx" to 1, "wy" to 2, "mg" to 2), first.nextSourcePages)
        val firstSize = requests.size
        assertEquals(PlatformSource.musicIds.associateWith { 1 }, requests.toMap())
        assertEquals(PlatformSource.musicIds.size, firstSize)
        rejectTencent = false
        val second = first.withPage(load(2, first.nextSourcePages))
        assertEquals(setOf("tx" to 1, "wy" to 2, "mg" to 2), requests.drop(firstSize).toSet())
        assertEquals(3, requests.size - firstSize)
        assertEquals(setOf("kw" to "2", "wy" to "1", "wy" to "2", "wy" to "3", "tx" to "2", "mg" to "2"),
            second.playlists.map { it.source to it.id }.toSet())
        assertEquals(6, second.playlists.size)
        assertFalse(second.hasMore)
    }

    @Test fun actualEmptyPageStopsAndFailedPageCanBeRetried() = runBlocking {
        val failure = IOException("测试响应异常")
        var reject = true
        val requests = mutableListOf<Int>()
        suspend fun load(requested: Int): SearchResults = searchResultPage(
            context, SearchCategory.Playlist, PlatformSource.Kuwo, keyword, requested,
            sourcePages = mapOf("kw" to requested),
            loadPlaylistPage = { _, _, _, page ->
                requests += page
                if (reject) throw failure
                PlaylistPage(emptyList(), total = 500, page = page, rawCount = 0)
            },
        )
        assertSame(failure, runCatching { load(2) }.exceptionOrNull())
        reject = false
        val retried = load(2)
        assertTrue(retried.isEmpty)
        assertFalse(retried.hasMore)
        assertEquals(listOf(2, 2), requests)
    }

    @Test fun reportedPageSizeAndEndFlagKeepCursorWithinTheSource() {
        val filtered = PlaylistPage(emptyList(), total = 7, page = 2, pageSize = 3, rawCount = 3)
        assertTrue(filtered.hasMoreSearchResults(2))
        assertFalse(filtered.hasMoreSearchResults(3))
        assertFalse(filtered.copy(hasMore = false).hasMoreSearchResults(2))
        assertFalse(filtered.copy(total = 0).hasMoreSearchResults(Int.MAX_VALUE))
    }

    private fun playlist(source: String, id: Int) = OnlinePlaylist(JSONObject()
        .put("source", source).put("id", id.toString()).put("name", "$source 歌单 $id"))
}
