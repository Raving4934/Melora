package com.leyu.melora.ui.leaderboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BoardBookDetailInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val mounted = mutableStateOf(true)
    private val fixtureId = System.nanoTime()
    private val chartId = "fixture-$fixtureId"
    private val albumId = "UiFixtureAlbum$fixtureId"

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        OnlineCache.clear("boardBooksPage.tx.$chartId")
        OnlineCache.clear("playlistDetail.book.tx.$albumId")
    }

    @Test fun retriesTheBookChartAndReturnsFromASecondPageAlbum() = openSecondAlbum(restore = false)

    @Test fun recreationKeepsTheAlbumInsideItsChartUntilBack() = openSecondAlbum(restore = true)

    private fun openSecondAlbum(restore: Boolean) {
        val restoration = StateRestorationTester(compose)
        val requestedPages = CopyOnWriteArrayList<Int>()
        val requestedChapters = CopyOnWriteArrayList<Pair<String, Int>>()
        var exitedChart = false
        restoration.setContent {
            MeloraTheme {
                if (mounted.value) Box(Modifier.size(360.dp, 620.dp)) {
                    SongListStateProvider {
                        BoardBookDetailContent(
                            PlatformSource.Tencent,
                            BoardItem("tx__$chartId", "有声榜", chartId),
                            onBack = { exitedChart = true },
                            loadPage = { _, source, id, page ->
                                assertEquals("tx" to chartId, source to id)
                                requestedPages += page
                                if (requestedPages.size == 1) error("榜单暂时读取失败")
                                val bookId = if (page == 1) "UiFixtureFirst$fixtureId" else albumId
                                PlaylistPage(listOf(book(bookId, "榜单作品 $page")), 2, page, hasMore = page == 1)
                            },
                            loadChapters = { id, page ->
                                requestedChapters += id to page
                                KwBookApi.BookChapters(
                                    listOf(chapter(id)), hasMore = false,
                                    metadata = KwBookApi.BookMetadata(total = 1),
                                    page = page,
                                )
                            },
                        )
                    }
                }
            }
        }
        compose.awaitStable(compose.onNodeWithText("榜单暂时读取失败"))
        compose.onNodeWithText(context.getString(R.string.catalog_retry)).performClick()
        val secondBook = compose.onNodeWithText("榜单作品 2")
        compose.awaitStable(secondBook)
        secondBook.performClick()
        compose.awaitStable(compose.onNodeWithText(CHAPTER_TITLE))
        assertEquals(listOf(albumId to 1), requestedChapters.toList())
        if (restore) {
            restoration.emulateSavedInstanceStateRestore()
            compose.awaitStable(compose.onNodeWithText(CHAPTER_TITLE))
            assertEquals(albumId to 1, requestedChapters.last())
            assertEquals(false, exitedChart)
        }

        pressBack()
        compose.awaitStable(secondBook)
        assertEquals(listOf(1, 1, 2), requestedPages.toList())
        pressBack()
        compose.waitUntil(5_000) { exitedChart }
    }

    private fun book(id: String, name: String) = OnlinePlaylist(JSONObject()
        .put("id", id).put("name", name).put("source", "tx").put("kind", "book").put("total", 1))

    private fun chapter(id: String) = OnlineSong(JSONObject()
        .put("name", CHAPTER_TITLE).put("songmid", "UiFixtureTrack01").put("source", "tx")
        .put("albumId", id).put("albumName", "榜单作品 2").put("isBookChapter", true))

    private companion object {
        const val CHAPTER_TITLE = "测试专辑第一章"
    }
}
