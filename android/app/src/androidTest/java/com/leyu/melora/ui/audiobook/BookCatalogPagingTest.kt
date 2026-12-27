package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.BookCatalogSnapshot
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import kotlinx.coroutines.runBlocking
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** 使用真实目录加载/刷新/续页组件，数据由测试提供，不请求线上榜单。 */
class BookCatalogPagingTest {
    @get:Rule val compose = createComposeRule()
    private val key = "book.rank.paging-${System.nanoTime()}"
    private val calls = CopyOnWriteArrayList<Int>()
    private val mounted = mutableStateOf(true)

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        OnlineCache.clear(key)
        if (PlaybackController.state.value.message == "请求超时，请稍后重试") PlaybackController.consumeMessage()
    }

    private fun page(vararg ids: Int, hasMore: Boolean, total: Int) = KwBookApi.BookPage(
        ids.map { id -> OnlinePlaylist(JSONObject().put("source", "kw").put("kind", "book")
            .put("id", "book_album_fixture_$id").put("name", "测试作品 $id")) },
        hasMore = hasMore, total = total,
    )

    private fun show(load: suspend (Int) -> KwBookApi.BookPage) {
        compose.setContent {
            MeloraTheme {
                if (mounted.value) Box(Modifier.size(360.dp, 600.dp)) {
                    BookCatalogContent(
                        cacheKey = key,
                        loadPage = { calls += it; load(it) },
                        onOpen = {},
                        primaryHeader = { Text("测试榜单") },
                        pullEnabled = true,
                    )
                }
            }
        }
    }

    @Test fun unavailableKuwoAlbumDisappearsFromTheCatalogWithoutChangingItsSnapshot() {
        val original = page(1, 2, hasMore = false, total = 2)
        show { original }
        val first = compose.onNodeWithText("测试作品 1")
        val second = compose.onNodeWithText("测试作品 2")
        val before = compose.awaitStable(first)
        second.assertIsDisplayed()
        try {
            runBlocking {
                runCatching { KwBookAvailability.load("fixture_2") { throw KwBookUnavailableException(false) } }
            }
            compose.waitForIdle()
            second.assertDoesNotExist()
            assertEquals(before, compose.awaitStable(first))
            val snapshot = checkNotNull(OnlineCache.peek<BookCatalogSnapshot>(key))
            assertEquals(1, snapshot.page)
            assertEquals(original.items, snapshot.items)
        } finally {
            KwBookAvailability.clear()
        }
        compose.awaitStable(second)
        assertEquals(listOf(1), calls.toList())
    }

    @Test fun shortPagesFillTheViewportAndStopWhenTheCatalogEnds() {
        show { number -> when (number) {
            1 -> page(1, hasMore = true, total = 4)
            2 -> page(2, hasMore = true, total = 4)
            3 -> page(3, 4, hasMore = false, total = 4)
            else -> error("unexpected page $number")
        } }
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.page == 3 }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(listOf(1, 2, 3), calls.toList())
            assertFalse(checkNotNull(OnlineCache.peek<BookCatalogSnapshot>(key)).hasMore)
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("已加载完毕"))
        compose.onNodeWithText("已加载完毕").assertIsDisplayed()
        compose.onNodeWithText("点击加载更多").assertDoesNotExist()
    }

    @Test fun pullingAnExhaustedCachedRankRefreshesItemsAndTotalTogether() {
        OnlineCache.put(key, BookCatalogSnapshot().withPage(page(1, hasMore = false, total = 1), 1))
        show { number ->
            assertEquals(1, number)
            page(2, 3, hasMore = false, total = 2)
        }
        compose.awaitStable(compose.onNodeWithText("测试作品 1"))
        compose.runOnIdle { assertEquals(emptyList<Int>(), calls.toList()) }
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(durationMillis = 600) }
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.total == 2 }
        compose.awaitStable(compose.onNodeWithText("测试作品 2"))
        compose.onNodeWithText("测试作品 1").assertDoesNotExist()
        compose.onNodeWithText("测试作品 3").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(1), calls.toList()) }
    }

    @Test fun refreshingTheSameShortFirstPageCanRetryViewportFilling() {
        var recovered = false
        show { number -> when (number) {
            1 -> page(1, hasMore = true, total = 2)
            2 -> if (recovered) page(2, hasMore = false, total = 2) else throw java.net.SocketTimeoutException("fixture page failure")
            else -> error("unexpected page $number")
        } }
        compose.waitUntil(5_000) { PlaybackController.state.value.message == "请求超时，请稍后重试" }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(listOf(1, 2), calls.toList())
            assertEquals(1, OnlineCache.peek<BookCatalogSnapshot>(key)?.page)
            recovered = true
        }
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(durationMillis = 600) }
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.page == 2 }
        compose.runOnIdle { assertEquals(listOf(1, 2, 1, 2), calls.toList()) }
    }
}
