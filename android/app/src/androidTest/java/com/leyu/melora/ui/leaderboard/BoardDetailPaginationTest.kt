package com.leyu.melora.ui.leaderboard

import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.songPageCodec
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class BoardDetailPaginationTest {
    @get:Rule val compose = createComposeRule()
    private val requests = CopyOnWriteArrayList<Int>()
    private val boardId = "fixture-${System.nanoTime()}"
    private val testContext = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)

    @After fun clearFixture() {
        OnlineCache.clear("boardSongsPage.kw.$boardId")
        runBlocking { OnlineCache.clearDisk(testContext) }
        testContext.root.deleteRecursively()
    }

    private fun show(fetch: suspend (Int) -> SongPage) {
        compose.setContent {
            CompositionLocalProvider(LocalContext provides testContext) {
                MeloraTheme {
                    Box(Modifier.size(340.dp, 440.dp)) {
                        SongListStateProvider {
                            BoardDetailContent(
                                PlatformSource.Kuwo, BoardItem(boardId, "测试榜", boardId), onBack = {},
                                loadPage = { _, _, _, page -> requests += page; fetch(page) },
                            )
                        }
                    }
                }
            }
        }
    }

    // 模拟平台不回传实际页码，末页必须按请求页判断。
    private fun songs(ids: IntRange, pages: Int) = SongPage(
        ids.map { OnlineSong(JSONObject().put("source", "kw").put("songmid", "$it").put("name", "歌曲 $it")) },
        total = 0, page = 1, allPage = pages,
    )

    @Test fun tabletBannerMovesIntoTheCompactToolbarWithoutRefetching() {
        val wide = mutableStateOf(true)
        val result = CompletableDeferred<SongPage>()
        var returned = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(0.5f)) {
                MeloraTheme {
                    Box(Modifier.size(if (wide.value) 900.dp else 370.dp, 700.dp)) {
                        SongListStateProvider {
                            BoardDetailContent(
                                PlatformSource.Kuwo, BoardItem(boardId, "测试榜", boardId), onBack = { returned = true },
                                loadPage = { _, _, _, page -> requests += page; result.await() },
                            )
                        }
                    }
                }
            }
        }
        val title = compose.onNodeWithText("测试榜")
        val back = compose.onNodeWithContentDescription("返回")
        val before = compose.awaitStable(compose.onNodeWithTag("board-detail-banner"))
        result.complete(songs(1..40, 1).copy(total = 40))
        compose.awaitStable(compose.onNodeWithText("歌曲 1"))
        val top = compose.awaitStable(back)
        val banner = compose.awaitStable(compose.onNodeWithTag("board-detail-banner"))
        assertEquals(before, banner)
        check(banner.contains(top.center))
        check(compose.awaitStable(title).top >= top.bottom)
        compose.onNodeWithText("播放全部").assertIsDisplayed()
        compose.onNodeWithText("歌曲列表").assertDoesNotExist()
        val query = compose.onNodeWithContentDescription("搜索歌曲、歌手")
        query.performTextReplacement("曲 27")
        compose.awaitStable(compose.onNodeWithText("歌曲 27"))
        compose.onNodeWithText("27").assertIsDisplayed()
        compose.onNodeWithText("歌曲 1").assertDoesNotExist()
        query.performTextReplacement("")
        compose.awaitStable(compose.onNodeWithText("歌曲 1"))
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(17)
        val pinned = compose.awaitStable(compose.onNodeWithTag("track-pinned-controls"))
        check(pinned.contains(compose.awaitStable(title).center))
        check(pinned.contains(compose.awaitStable(compose.onNodeWithText("40 首")).center))
        check(pinned.contains(compose.awaitStable(back).center))
        check(pinned.contains(compose.awaitStable(compose.onNodeWithText("播放全部")).center))
        list.performScrollToIndex(0)
        compose.awaitStable(compose.onNodeWithTag("board-detail-banner"))
        compose.onNodeWithTag("track-pinned-controls").assertDoesNotExist()
        compose.runOnIdle { wide.value = false }
        check(compose.awaitStable(title).top < compose.awaitStable(back).bottom)
        compose.onNodeWithText("播放全部").assertIsDisplayed()
        assertEquals(listOf(1), requests)
        back.performClick()
        assertEquals(true, returned)
    }

    @Test fun swipeLoadsOnceSkipsFilteredPageAndStopsAtLastUniqueSong() {
        val gate = CompletableDeferred<Unit>()
        show { page ->
            when (page) {
                1 -> songs(1..10, 4)
                2 -> {
                    gate.await()
                    songs(10..20, 4)
                }
                3 -> songs(IntRange.EMPTY, 4).copy(rawCount = 10, receivedCount = 10)
                else -> songs(20..22, 4)
            }
        }
        compose.awaitStable(compose.onNodeWithText("歌曲 1"))
        assertEquals(listOf(1), requests.toList())
        val list = compose.onNode(hasScrollToIndexAction())
        repeat(3) { list.performTouchInput { swipeUp(durationMillis = 240) } }
        compose.awaitStable(compose.onNodeWithText("加载中…"))
        assertEquals(listOf(1, 2), requests.toList())
        gate.complete(Unit)
        compose.waitForIdle()
        repeat(3) { list.performTouchInput { swipeUp(durationMillis = 240) } }
        compose.waitUntil(5_000) { requests.size == 4 }
        list.performScrollToIndex(21)
        compose.awaitStable(compose.onNodeWithText("歌曲 22"))
        list.performTouchInput { swipeUp() }
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(listOf(1, 2, 3, 4), requests.toList())
    }

    @Test fun shortBoardStopsAtTheFilteredPageBudgetUntilAnotherSwipe() {
        show { page ->
            when (page) {
                1 -> songs(1..1, 6)
                in 2..5 -> songs(IntRange.EMPTY, 6).copy(rawCount = 10, receivedCount = 10)
                6 -> songs(1..2, 6)
                else -> error("意外的页码 $page")
            }
        }
        compose.awaitStable(compose.onNodeWithText("加载更多"))
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals((1..5).toList(), requests.toList())
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("歌曲 2"))
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals((1..6).toList(), requests.toList())
    }

    @Test fun shortBoardFillsViewportAndFailedPageCanBeRetriedByTap() {
        show { page ->
            if (requests.size == 2) error("加载更多失败")
            songs(page..page, 2)
        }
        val footer = compose.onNodeWithText("加载更多")
        compose.awaitStable(footer)
        assertEquals(listOf(1, 2), requests.toList())
        compose.onNodeWithText("歌曲 1").assertExists()
        footer.performClick()
        compose.awaitStable(compose.onNodeWithText("歌曲 2"))
        footer.assertDoesNotExist()
        assertEquals(listOf(1, 2, 2), requests.toList())
    }

    @Test fun persistedFirstPageIsReusedUntilPulledToRefresh() {
        val previousPull = MeloraSettings.pullToRefresh.value
        val clock = compose.mainClock
        val refreshResult = CompletableDeferred<SongPage>()
        try {
            MeloraSettings.pullToRefresh.value = true
            val key = "boardSongsPage.kw.$boardId"
            val cached = songs(1..40, 1).forRequestedPage(1)
            runBlocking {
                val token = checkNotNull(OnlineCache.capturePageSnapshot(key))
                assertTrue(OnlineCache.persist(testContext, key, cached, token, System.currentTimeMillis(), songPageCodec))
            }
            OnlineCache.clear(key)
            show { refreshResult.await() }

            val refreshedTitle = "刷新歌曲 1"
            val first = compose.onNode(hasText("歌曲 1") or hasText(refreshedTitle))
            val row = compose.awaitStable(first)
            val initialTop = first.getUnclippedBoundsInRoot().top.value
            fun firstRowShift() = first.getUnclippedBoundsInRoot().top.value - initialTop
            compose.runOnIdle { assertEquals(emptyList<Int>(), requests.toList()) }
            val motion = ValueAnimator.areAnimatorsEnabled() && !MeloraSettings.eInkMode.value
            val heldShift = if (motion) 48f else 0f
            val busyShift = if (motion) 38f else 0f
            val list = compose.onNode(hasScrollToIndexAction())
            val start = row.center.y - compose.awaitStable(list).top
            list.performTouchInput {
                down(Offset(center.x, start))
                repeat(13) { moveBy(Offset(0f, height * 0.05f), 20L) }
            }
            try {
                compose.onNodeWithContentDescription(testContext.getString(R.string.refresh_release)).assertExists()
                compose.runOnIdle { assertTrue(requests.isEmpty()) }
                assertEquals(heldShift, firstRowShift(), 1f)
            } finally {
                clock.autoAdvance = false
                list.performTouchInput { advanceEventTime(160L); up() }
            }

            // 单页榜单的请求切换会改变底部回弹开关，顶部留白仍应连续。
            repeat(26) { frame ->
                if (frame > 0) clock.advanceTimeByFrame()
                val shift = firstRowShift()
                assertTrue("松手后第 $frame 帧的首行偏移为 ${shift}dp", shift in (busyShift - 1f)..(heldShift + 1f))
            }
            val busy = compose.onNodeWithContentDescription(testContext.getString(R.string.refresh_busy))
            busy.assertExists()
            assertEquals(busyShift, firstRowShift(), 1f)
            compose.waitUntil(5_000) { requests.isNotEmpty() }
            assertEquals(listOf(1), requests.toList())

            var previousShift = firstRowShift()
            fun checkReturnFrame() {
                clock.advanceTimeByFrame()
                val shift = firstRowShift()
                assertTrue("刷新结束时首行从 ${previousShift}dp 移到 ${shift}dp", previousShift - shift in -1f..12f)
                previousShift = shift
            }
            refreshResult.complete(SongPage(
                (1..40).map { OnlineSong(JSONObject().put("source", "kw").put("songmid", "ref-$it").put("name", "刷新歌曲 $it")) },
                total = 40, page = 1, allPage = 1,
            ))
            val refreshed = compose.onAllNodesWithText(refreshedTitle)
            compose.waitUntil(5_000) {
                checkReturnFrame()
                refreshed.fetchSemanticsNodes().isNotEmpty()
            }
            repeat(16) { checkReturnFrame() }
            assertEquals(0f, firstRowShift(), 1f)
            busy.assertDoesNotExist()
            compose.onNodeWithText(refreshedTitle).assertIsDisplayed()
            assertEquals(listOf(1), requests.toList())
        } finally {
            clock.autoAdvance = true
            MeloraSettings.pullToRefresh.value = previousPull
        }
    }

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root: File = Files.createTempDirectory(base.cacheDir.toPath(), "board-detail-").toFile()
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
    }
}
