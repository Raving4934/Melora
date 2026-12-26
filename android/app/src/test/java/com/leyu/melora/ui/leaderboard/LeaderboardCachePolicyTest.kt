package com.leyu.melora.ui.leaderboard

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.songPageCodec
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LeaderboardCachePolicyTest {
    @get:Rule val temporary = TemporaryFolder()

    @After fun cleanup() {
        OnlineCache.clear(DIRECTORY_KEY)
        OnlineCache.clear(FULL_KEY)
    }

    @Test fun coldDirectoryUsesOriginalAgeAndKeepsExpiredDataForDisplay() = runBlocking {
        val context = cacheContext()
        val boards = listOf(BoardItem(BOARD_ID, "测试榜单", BOARD_ID, "https://example.test/poster.jpg"))
        suspend fun restoreSnapshot(ageMs: Long) {
            val token = requireNotNull(OnlineCache.capturePageSnapshot(DIRECTORY_KEY))
            assertTrue(OnlineCache.persistBoardList(
                context, DIRECTORY_KEY, boards, token, System.currentTimeMillis() - ageMs,
            ))
            OnlineCache.clear(DIRECTORY_KEY)
            assertEquals(boards, OnlineCache.hydrateBoardList(context, DIRECTORY_KEY))
        }

        val hour = 60 * 60 * 1000L
        restoreSnapshot(13 * hour)
        assertNull(OnlineCache.get<List<BoardItem>>(DIRECTORY_KEY, BOARD_DIRECTORY_TTL_MS))
        assertEquals(boards, OnlineCache.peek<List<BoardItem>>(DIRECTORY_KEY))
        restoreSnapshot(11 * hour)
        assertEquals(boards, OnlineCache.get<List<BoardItem>>(DIRECTORY_KEY, BOARD_DIRECTORY_TTL_MS))
    }

    @Test fun manualRefreshBypassesFreshPageAndReplacesTheCompleteFirstPage() = runBlocking {
        val context = cacheContext()
        val old = songPage("old", 5)
        OnlineCache.put(FULL_KEY, old)
        val started = CompletableDeferred<Unit>()
        val new = CompletableDeferred<SongPage>()

        assertEquals(old.list, loadBoardFirstPage(context, PLATFORM, BOARD_ID) {
            error("The existing first page should be reused")
        }.list)
        val request = async {
            loadBoardFirstPage(context, PLATFORM, BOARD_ID, force = true) {
                started.complete(Unit)
                new.await()
            }
        }
        withTimeout(5_000) { started.await() }
        assertSame(old, OnlineCache.peek<SongPage>(FULL_KEY))

        val refreshed = songPage("new", 4).copy(allPage = 2)
        new.complete(refreshed)
        assertEquals(refreshed.list, request.await().list)
        OnlineCache.clear(FULL_KEY)
        val restored = loadBoardFirstPage(context, PLATFORM, BOARD_ID) {
            error("Reopening in a cold process should reuse the cached full page")
        }
        assertEquals(refreshed.list.map(OnlineSong::uid), restored.list.map(OnlineSong::uid))
        assertEquals(1, restored.page)
        assertTrue(restored.hasMore())
    }

    @Test fun filteredPreviewStopsWhenTheServerRepeatsFullPagesWithoutTotals() = runBlocking {
        val requests = mutableListOf<Int>()
        val failure = runCatching {
            loadBoardFirstPage(cacheContext(), PLATFORM, BOARD_ID) { number ->
                requests += number
                SongPage(emptyList(), total = 0, page = number, allPage = 0, rawCount = 30)
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(listOf(1, 2, 3, 4), requests)
        assertNull(OnlineCache.peek<SongPage>(FULL_KEY))
    }

    @Test fun filteredPreviewRespectsTheReportedLastPageAndSharesItsPlayableSnapshot() = runBlocking {
        val context = cacheContext()
        val requests = mutableListOf<Int>()
        val page = loadBoardFirstPage(context, PLATFORM, BOARD_ID) { number ->
            requests += number
            if (number < 5) SongPage(emptyList(), 121, number, 5, rawCount = 30)
            else songPage("last", 1).copy(total = 121, page = number, allPage = 5)
        }
        assertEquals((1..5).toList(), requests)
        assertEquals(121, page.receivedCount)
        assertEquals(5, page.page)
        assertEquals(false, page.hasMore())
        assertSame(page, loadBoardFirstPage(context, PLATFORM, BOARD_ID) { error("应复用首批可播内容") })
    }

    @Test fun staleDiskPageStaysVisibleWhenTheSourceReturnsEmpty() = runBlocking {
        val context = cacheContext()
        val old = songPage("old", 6)
        assertTrue(OnlineCache.persist(
            context, FULL_KEY, old, checkNotNull(OnlineCache.capturePageSnapshot(FULL_KEY)),
            System.currentTimeMillis() - BOARD_PREVIEW_TTL_MS - 60_000, songPageCodec,
        ))
        var shown: SongPage? = null
        val response = loadBoardFirstPage(context, PLATFORM, BOARD_ID, onCached = { shown = it }) {
            assertEquals(old.list.map(OnlineSong::uid), shown?.list?.map(OnlineSong::uid))
            songPage("empty", 0)
        }
        assertTrue(response.list.isEmpty())
        assertNotNull(shown)
        assertSame(shown, OnlineCache.peek<SongPage>(FULL_KEY))
        assertNull(OnlineCache.get<SongPage>(FULL_KEY, BOARD_PREVIEW_TTL_MS))
    }

    @Test fun emptyResultsAndCancelledRetryLeaveTheSuccessfulPageAvailable() = runBlocking {
        val context = cacheContext()
        val old = songPage("old", 3)
        OnlineCache.put(FULL_KEY, old)
        val empty = loadBoardFirstPage(context, PLATFORM, BOARD_ID, force = true) { songPage("empty", 0) }
        assertTrue(empty.list.isEmpty())
        assertSame(old, OnlineCache.peek<SongPage>(FULL_KEY))

        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val request = async {
            loadBoardFirstPage(context, PLATFORM, BOARD_ID, force = true) {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        withTimeout(5_000) { started.await() }
        request.cancelAndJoin()
        withTimeout(5_000) { stopped.await() }
        assertSame(old, OnlineCache.peek<SongPage>(FULL_KEY))
    }

    private fun cacheContext(): Context {
        val folder = temporary.newFolder()
        return object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = folder
        }
    }

    private fun songPage(prefix: String, count: Int): SongPage = SongPage(
        List(count) { index ->
            OnlineSong(JSONObject().put("source", PLATFORM).put("songmid", "$prefix-$index").put("name", "$prefix-$index"))
        },
        total = count,
        page = 1,
        allPage = 1,
    )

    private companion object {
        const val PLATFORM = "kw"
        const val BOARD_ID = "cache-policy-test"
        const val DIRECTORY_KEY = "boards.$PLATFORM.$BOARD_ID"
        const val FULL_KEY = "boardSongsPage.$PLATFORM.$BOARD_ID"
    }
}
