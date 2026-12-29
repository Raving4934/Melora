package com.leyu.melora.ui.common

import com.leyu.melora.ui.awaitStable

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.discover.RoamSongsPage
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 冷加载、卡片传入的推荐列表与重入均不能被当成可分页榜单。 */
@RunWith(AndroidJUnit4::class)
class RecommendationSongsPageTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val visible = mutableStateOf(true)
    private val rows = (1..30).map { index ->
        OnlineSong(JSONObject().put("source", "test").put("songmid", index.toString())
            .put("name", "推荐曲目 $index").put("singer", "测试歌手"))
    }
    private val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))

    @Test fun coldThirtySongListEndsWithoutFetchingAnotherBatch() {
        val calls = AtomicInteger()
        show { calls.incrementAndGet(); rows }
        assertLastSongWithoutPagination()
        assertEquals(1, calls.get())
    }

    @Test fun displayedCardSnapshotAndReentryNeverFetchAnotherBatch() {
        val calls = AtomicInteger()
        show(initialSongs = rows) {
            calls.incrementAndGet()
            emptyList()
        }
        assertLastSongWithoutPagination()
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        assertLastSongWithoutPagination()
        assertEquals(0, calls.get())
    }

    @Test fun failedLoadCanRetryTheCompleteListWithoutPagination() {
        val calls = AtomicInteger()
        show {
            if (calls.incrementAndGet() == 1) error("暂时无法加载推荐")
            rows
        }
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.catalog_retry)))
        compose.onNodeWithText(context.getString(R.string.catalog_retry)).assertIsDisplayed().performClick()
        assertLastSongWithoutPagination()
        assertEquals(2, calls.get())
    }

    @Test fun emptyRecommendationHasNoLoadMoreAction() {
        val calls = AtomicInteger()
        show { calls.incrementAndGet(); emptyList() }
        compose.awaitStable(compose.onNodeWithText("暂无歌曲"))
        compose.onNodeWithText("暂无歌曲").assertIsDisplayed()
        compose.onAllNodesWithText("上滑加载更多").assertCountEquals(0)
        assertEquals(1, calls.get())
    }

    @Test fun exposureRecordsMostlyVisibleRowsOnlyAfterThePageIsActive() {
        val active = mutableStateOf(false)
        val recorded = CopyOnWriteArrayList<String>()
        compose.setContent {
            val host = LocalWindowInfo.current
            val window = object : WindowInfo by host { override val isWindowFocused = true }
            CompositionLocalProvider(LocalPageActive provides active.value, LocalWindowInfo provides window) {
                val state = rememberLazyListState()
                LazyColumn(state = state, modifier = Modifier.height(96.dp)) {
                    items(rows, key = OnlineSong::audioUid) { row ->
                        Text(row.name, Modifier.height(64.dp))
                    }
                }
                RecommendationExposure(state, rows, wide = false) { batch ->
                    recorded.addAll(batch.map(OnlineSong::audioUid))
                }
            }
        }

        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(3)
        compose.runOnIdle { assertEquals(emptyList<String>(), recorded.toList()) }
        compose.runOnIdle { active.value = true }
        compose.waitUntil(5_000) { recorded.isNotEmpty() }
        assertEquals(listOf(rows[3].audioUid), recorded.toList())
        list.performScrollToIndex(12)
        compose.waitUntil(5_000) { recorded.size >= 2 }
        assertEquals(listOf(rows[3].audioUid, rows[12].audioUid), recorded.toList())
    }

    @Test fun exposureScopeExcludesNewSongsAndUnrelatedQueues() {
        assertEquals(
            listOf(true, true, true, false, false),
            listOf(
                RecommendationSongs.Daily.queueId,
                RecommendationSongs.Guess.queueId,
                Recommender.ROAM_QUEUE_ID,
                RecommendationSongs.New.queueId,
                "playlist.test.1",
            ).map(String::tracksRecommendationExposure),
        )
    }

    @Test fun idleRoamShowsStartWithoutFetchingOverExistingSongs() {
        val label = context.getString(R.string.recommendation_roam_start)
        val calls = AtomicInteger()
        show(rows, Recommender.ROAM_QUEUE_ID) { calls.incrementAndGet(); emptyList() }
        compose.awaitStable(compose.onNodeWithText(label))
        compose.onNodeWithText(label).assertIsDisplayed()
        assertLastSongWithoutPagination()
        assertEquals(0, calls.get())
    }

    @Test fun emptyRoamRetriesFromTheNextPageAndReopeningStartsOver() {
        val requestedPages = CopyOnWriteArrayList<Int>()
        val empty = compose.onNodeWithText(context.getString(R.string.recommendation_roam_empty))
        showRoam(requestedPages)

        compose.awaitStable(empty)
        assertEquals(listOf(1, 2), requestedPages.toList())
        retryRoamAndAwaitThirdPageSong()
        empty.assertDoesNotExist()
        assertEquals(listOf(1, 2, 3), requestedPages.toList())

        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(rows[1].name).assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        compose.awaitStable(empty)
        assertEquals(listOf(1, 2, 3, 1, 2), requestedPages.toList())
    }

    @Test fun roamRetryKeepsHealthyBoardProgressWhenAnotherBoardFails() {
        val requestedPages = CopyOnWriteArrayList<Int>()
        val failed = compose.onNodeWithText(context.getString(R.string.recommendation_load_failed))
        showRoam(requestedPages, secondaryBoardOffline = true)

        compose.awaitStable(failed)
        compose.onNodeWithText(context.getString(R.string.recommendation_roam_empty)).assertDoesNotExist()
        assertEquals(listOf(1, 2), requestedPages.toList())
        retryRoamAndAwaitThirdPageSong()
        failed.assertDoesNotExist()
        assertEquals(listOf(1, 2, 3), requestedPages.toList())
    }

    private fun showRoam(requestedPages: MutableList<Int>, secondaryBoardOffline: Boolean = false) {
        val (healthyBoard, secondaryBoard) = Recommender.firstRoamPages.map { it.board }
        val known = Recommender.RecordingIndex(sequenceOf(rows.first()))
        val load: suspend (List<Recommender.RoamPage>) -> Recommender.RoamBatch = { pages ->
            Recommender.buildRoam(emptyList(), emptyList(), known, pages = pages) { cursor ->
                when {
                    cursor.board == healthyBoard -> {
                        requestedPages.add(cursor.page)
                        val song = when (cursor.page) {
                            3 -> rows[1]
                            4 -> rows[2]
                            else -> rows.first()
                        }
                        // 读到第三页后仍留有游标，重进必须丢弃它。
                        SongPage(listOf(song), total = 4, page = cursor.page, allPage = 4)
                    }
                    cursor.board == secondaryBoard && secondaryBoardOffline -> throw IOException("offline")
                    else -> SongPage(emptyList(), total = 0, page = cursor.page, allPage = 1)
                }
            }
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    DetailPageHost(
                        target = Unit.takeIf { visible.value },
                        modifier = Modifier.fillMaxSize(),
                        detail = { RoamSongsPage(onBack = { visible.value = false }, load = load) },
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
    }

    private fun retryRoamAndAwaitThirdPageSong() {
        val retry = compose.onNodeWithText(context.getString(R.string.catalog_retry))
        compose.awaitStable(retry)
        retry.performClick()
        compose.awaitStable(compose.onNodeWithText(rows[1].name))
    }

    private fun show(
        initialSongs: List<OnlineSong> = emptyList(),
        queueId: String = "test.recommendation",
        fetch: suspend () -> List<OnlineSong>,
    ) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    if (visible.value) {
                        OnlineSongsPage(
                            title = "新歌推荐", subtitle = "近期新歌精选 30 首",
                            queueId = queueId,
                            onBack = {}, initialSongs = initialSongs, fetchSongs = fetch,
                        )
                    } else {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    private fun assertLastSongWithoutPagination() {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("推荐曲目 30"))
        compose.onNodeWithText("推荐曲目 30").assertIsDisplayed()
        compose.onAllNodesWithText("上滑加载更多").assertCountEquals(0)
        compose.onAllNodesWithText("正在加载…").assertCountEquals(0)
    }
}
