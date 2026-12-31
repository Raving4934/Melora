package com.leyu.melora.ui.audiobook

import android.animation.ValueAnimator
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.sdk.BookCatalogSnapshot
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.swipeDownFromContent
import com.leyu.melora.ui.common.MAX_FILTERED_PAGE_SKIPS
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun show(
        cacheKey: () -> String = { key },
        load: suspend (Int) -> KwBookApi.BookPage,
    ) {
        compose.setContent {
            MeloraTheme {
                if (mounted.value) Box(Modifier.size(360.dp, 600.dp)) {
                    BookCatalogContent(
                        cacheKey = cacheKey(),
                        loadPage = { calls += it; load(it) },
                        onOpen = {},
                        primaryHeader = { Text("测试榜单") },
                        pullEnabled = true,
                    )
                }
            }
        }
    }

    @Test fun cachedRankFadesInDarkModeAndSwitchesDirectlyInInkMode() {
        val previousMode = MeloraAppearance.mode
        val previousTheme = MeloraSettings.themeMode.value
        val previousInk = MeloraSettings.eInkMode.value
        val second = "$key.dark"
        val selected = mutableStateOf(key)
        OnlineCache.put(key, BookCatalogSnapshot().withPage(page(1, hasMore = false, total = 1), 1))
        OnlineCache.put(second, BookCatalogSnapshot().withPage(page(2, hasMore = false, total = 1), 1))
        try {
            MeloraSettings.themeMode.value = ThemeMode.Dark
            MeloraSettings.eInkMode.value = false
            show(cacheKey = { selected.value }) { error("已缓存的榜单不应请求网络") }
            compose.waitUntil(5_000) { MeloraAppearance.isDark }
            val firstLabel = compose.onNodeWithText("测试作品 1", useUnmergedTree = true)
            compose.awaitStable(firstLabel)
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { selected.value = second }
            compose.mainClock.advanceTimeBy(64)
            if (ValueAnimator.areAnimatorsEnabled()) firstLabel.assertExists() else firstLabel.assertDoesNotExist()
            compose.onNodeWithText("测试作品 1").assertDoesNotExist()
            compose.mainClock.advanceTimeBy(250)
            firstLabel.assertDoesNotExist()
            compose.onNodeWithText("测试作品 2").assertIsDisplayed()

            compose.mainClock.autoAdvance = true
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { selected.value = key }
            compose.mainClock.advanceTimeBy(64)
            compose.onNodeWithText("测试作品 2", useUnmergedTree = true).assertDoesNotExist()
            firstLabel.assertIsDisplayed()
            assertEquals(emptyList<Int>(), calls.toList())
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle {
                mounted.value = false
                MeloraSettings.themeMode.value = previousTheme
                MeloraSettings.eInkMode.value = previousInk
                MeloraAppearance.mode = previousMode
            }
        }
    }

    @Test fun rapidRankSwitchKeepsTheCachedDestinationWhenThePreviousPageReturns() {
        val selectedKey = mutableStateOf(key)
        val pendingKey = "$key.pending"
        val destinationKey = "$key.destination"
        val first = BookCatalogSnapshot().withPage(page(1, hasMore = false, total = 1), 1)
        val cached = BookCatalogSnapshot().withPage(page(3, hasMore = false, total = 1), 1)
        OnlineCache.put(key, first)
        OnlineCache.put(destinationKey, cached)
        val response = CompletableDeferred<KwBookApi.BookPage>()
        val returned = CompletableDeferred<Unit>()
        val late = page(2, hasMore = false, total = 1)
        show(cacheKey = { selectedKey.value }) {
            try { withContext(NonCancellable) { response.await() } }
            finally { returned.complete(Unit) }
        }

        val original = compose.onNodeWithText("测试作品 1", useUnmergedTree = true)
        try {
            compose.awaitStable(original)
            compose.runOnIdle { selectedKey.value = pendingKey }
            // 先让 Compose 接续磁盘缓存读取，等首页请求确实发出后再手动推进动画。
            compose.waitUntil("未缓存榜单请求首页", 5_000) { calls.isNotEmpty() }
            compose.mainClock.autoAdvance = false
            original.assertIsDisplayed()

            compose.mainClock.advanceTimeBy(1_000)
            original.assertIsDisplayed()
            compose.onNodeWithText("测试作品 1").assertDoesNotExist()
            compose.runOnIdle { selectedKey.value = destinationKey }
            compose.mainClock.autoAdvance = true

            val destination = compose.onNodeWithText("测试作品 3")
            compose.awaitStable(destination)
            original.assertDoesNotExist()
            response.complete(late)
            compose.waitUntil(5_000) { returned.isCompleted }
            destination.assertIsDisplayed()
            compose.onNodeWithText("测试作品 2", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(1), calls.toList())
                assertEquals(cached, OnlineCache.peek<BookCatalogSnapshot>(destinationKey))
                assertNull(OnlineCache.peek<BookCatalogSnapshot>(pendingKey))
            }
        } finally {
            response.complete(late)
            compose.mainClock.autoAdvance = true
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
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
    }

    @Test fun pullingAnExhaustedCachedRankRefreshesItemsAndTotalTogether() {
        OnlineCache.put(key, BookCatalogSnapshot().withPage(page(1, hasMore = false, total = 1), 1))
        show { number ->
            assertEquals(1, number)
            page(2, 3, hasMore = false, total = 2)
        }
        val old = compose.onNodeWithText("测试作品 1")
        compose.awaitStable(old)
        compose.runOnIdle { assertEquals(emptyList<Int>(), calls.toList()) }
        compose.swipeDownFromContent(compose.onNode(hasScrollToIndexAction()), old)
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.total == 2 }
        compose.awaitStable(compose.onNodeWithText("测试作品 2"))
        compose.onNodeWithText("测试作品 1").assertDoesNotExist()
        compose.onNodeWithText("测试作品 3").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(1), calls.toList()) }
    }

    @Test fun aFilteredRefreshKeepsOldCardsUntilTheFailedPageIsRetried() {
        OnlineCache.put(key, BookCatalogSnapshot().withPage(page(1, hasMore = false, total = 1), 1))
        show { number -> when (number) {
            1 -> page(hasMore = true, total = 2)
            2 -> if (calls.count { it == 2 } == 1) throw java.net.SocketTimeoutException()
                else page(2, hasMore = false, total = 2)
            else -> error("unexpected page $number")
        } }
        val old = compose.onNodeWithText("测试作品 1")
        val list = compose.onNode(hasScrollToIndexAction())
        compose.awaitStable(old)
        compose.swipeDownFromContent(list, old)
        compose.awaitStable(compose.onNodeWithText("上滑加载更多"))
        old.assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(1, 2), calls.toList()) }
        list.performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("测试作品 2"))
        old.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(1, 2, 2), calls.toList())
            assertEquals(1, OnlineCache.peek<BookCatalogSnapshot>(key)?.items?.size)
        }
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
        compose.swipeDownFromContent(compose.onNode(hasScrollToIndexAction()), compose.onNodeWithText("测试作品 1"))
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.page == 2 }
        compose.runOnIdle { assertEquals(listOf(1, 2, 1, 2), calls.toList()) }
    }

    @Test fun aShortPageRetriesOnAnUpwardSwipeAfterFailure() {
        show { number -> when (number) {
            1 -> page(1, hasMore = true, total = 2)
            2 -> if (calls.count { it == 2 } == 1) throw java.net.SocketTimeoutException()
                else page(2, hasMore = false, total = 2)
            else -> error("unexpected page $number")
        } }
        compose.waitUntil(5_000) { PlaybackController.state.value.message == "请求超时，请稍后重试" }
        compose.awaitStable(compose.onNodeWithText("上滑加载更多"))
        compose.runOnIdle { assertEquals(listOf(1, 2), calls.toList()) }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performTouchInput { swipeDown(startY = height * 0.4f, endY = height * 0.48f, durationMillis = 300) }
        compose.runOnIdle { assertEquals(listOf(1, 2), calls.toList()) }
        list.performTouchInput { swipeUp(durationMillis = 400) }
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.page == 2 }
        compose.awaitStable(compose.onNodeWithText("测试作品 2"))
        compose.runOnIdle { assertEquals(listOf(1, 2, 2), calls.toList()) }
    }

    @Test fun anEntireFilteredLaterPageContinuesToTheLastPage() {
        show { number -> when (number) {
            1 -> page(*(1..20).toList().toIntArray(), hasMore = true, total = 40)
            2 -> page(hasMore = true, total = 40)
            3 -> page(21, hasMore = false, total = 40)
            else -> error("unexpected page $number")
        } }
        compose.awaitStable(compose.onNodeWithText("测试作品 1"))
        val list = compose.onNode(hasScrollToIndexAction())
        repeat(12) {
            if (calls.size == 1) list.performTouchInput { swipeUp(durationMillis = 220) }
        }
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(key)?.page == 3 }
        list.performScrollToNode(hasText("已加载完毕"))
        compose.runOnIdle {
            val last = checkNotNull(OnlineCache.peek<BookCatalogSnapshot>(key))
            assertEquals(listOf(1, 2, 3), calls.toList())
            assertFalse(last.hasMore)
            assertEquals(21, last.items.size)
        }
    }

    @Test fun aSwipeContinuesAnEmptyCatalogAfterTheAutomaticSearchLimit() {
        val lastPage = MAX_FILTERED_PAGE_SKIPS + 2
        show { number ->
            if (number < lastPage) page(hasMore = true, total = lastPage)
            else page(1, hasMore = false, total = lastPage)
        }
        val more = compose.onNodeWithText("上滑加载更多")
        compose.awaitStable(more)
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals((1 until lastPage).toList(), calls.toList())
            assertEquals(lastPage - 1, OnlineCache.peek<BookCatalogSnapshot>(key)?.page)
        }
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp(durationMillis = 400) }
        compose.awaitStable(compose.onNodeWithText("测试作品 1"))
        compose.runOnIdle {
            assertEquals((1..lastPage).toList(), calls.toList())
            assertFalse(checkNotNull(OnlineCache.peek<BookCatalogSnapshot>(key)).hasMore)
        }
    }

    @Test fun tappingTheEmptyCatalogFooterRetriesTheFailedPage() {
        show { number -> when (number) {
            1 -> page(hasMore = true, total = 2)
            2 -> if (calls.count { it == 2 } == 1) throw java.net.SocketTimeoutException()
                else page(1, hasMore = false, total = 2)
            else -> error("unexpected page $number")
        } }
        val more = compose.onNodeWithText("上滑加载更多")
        compose.awaitStable(more)
        compose.runOnIdle {
            assertEquals(listOf(1, 2), calls.toList())
            assertEquals(1, OnlineCache.peek<BookCatalogSnapshot>(key)?.page)
        }
        more.performClick()
        compose.awaitStable(compose.onNodeWithText("测试作品 1"))
        compose.runOnIdle { assertEquals(listOf(1, 2, 2), calls.toList()) }
    }
}
