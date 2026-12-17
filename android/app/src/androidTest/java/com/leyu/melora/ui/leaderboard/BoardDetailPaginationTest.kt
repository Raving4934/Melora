package com.leyu.melora.ui.leaderboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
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
