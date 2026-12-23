package com.leyu.melora.ui.leaderboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class BoardDetailPaginationTest {
    @get:Rule val compose = createComposeRule()
    private val requests = CopyOnWriteArrayList<Int>()

    private fun show(fetch: suspend (Int) -> SongPage) {
        compose.setContent {
            MeloraTheme {
                Box(Modifier.size(340.dp, 440.dp)) {
                    SongListStateProvider {
                        BoardDetailContent(
                            PlatformSource.Kuwo, BoardItem("fixture", "测试榜", "fixture"), onBack = {},
                            loadPage = { _, _, _, page -> requests += page; fetch(page) },
                        )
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
                                PlatformSource.Kuwo, BoardItem("wide", "测试榜", "wide"), onBack = { returned = true },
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
}
