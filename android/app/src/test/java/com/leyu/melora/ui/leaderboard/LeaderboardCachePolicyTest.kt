package com.leyu.melora.ui.leaderboard

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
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
        OnlineCache.clear(PREVIEW_KEY)
    }

    @Test fun coldDirectoryUsesOriginalAgeAndKeepsExpiredDataForDisplay() = runBlocking {
        val folder = temporary.newFolder()
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = folder
        }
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

    @Test fun manualRefreshBypassesFreshFullPageAndPublishesOnlyPreview() = runBlocking {
        val old = songPage("old", 5)
        OnlineCache.put(FULL_KEY, old)
        val started = CompletableDeferred<Unit>()
        val new = CompletableDeferred<SongPage>()

        assertEquals(old.list.take(3), loadBoardPreview(PLATFORM, BOARD_ID, force = false) {
            error("A fresh full page already contains the preview")
        }.list)
        val request = async {
            loadBoardPreview(PLATFORM, BOARD_ID, force = true) {
                started.complete(Unit)
                new.await()
            }
        }
        withTimeout(5_000) { started.await() }
        assertSame(old, OnlineCache.peek<SongPage>(FULL_KEY))
        assertNull(OnlineCache.peek<SongPage>(PREVIEW_KEY))

        val refreshed = songPage("new", 4)
        new.complete(refreshed)
        assertEquals(refreshed.list.take(3), request.await().list)
        assertSame(old, OnlineCache.peek<SongPage>(FULL_KEY))
        assertEquals(refreshed.list.take(3), loadBoardPreview(PLATFORM, BOARD_ID, force = false) {
            error("The newer preview should win over a previously cached full page")
        }.list)
    }

    @Test fun emptyResultsAndCancelledRetryLeaveTheSuccessfulPreviewAvailable() = runBlocking {
        val old = songPage("old", 3)
        OnlineCache.put(PREVIEW_KEY, old)
        val empty = loadBoardPreview(PLATFORM, BOARD_ID, force = true) { songPage("empty", 0) }
        assertTrue(empty.list.isEmpty())
        assertSame(old, OnlineCache.peek<SongPage>(PREVIEW_KEY))

        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val request = async {
            loadBoardPreview(PLATFORM, BOARD_ID, force = true) {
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
        assertSame(old, OnlineCache.peek<SongPage>(PREVIEW_KEY))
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
        const val PREVIEW_KEY = "boardSongsPreview.$PLATFORM.$BOARD_ID"
        const val FULL_KEY = "boardSongsPage.$PLATFORM.$BOARD_ID"
    }
}
