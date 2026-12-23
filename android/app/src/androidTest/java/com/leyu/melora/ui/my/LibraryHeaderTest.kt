package com.leyu.melora.ui.my

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryHeaderTest {
    @get:Rule val compose = createComposeRule()

    private data class Viewport(val width: Int, val height: Int, val fontScale: Float = 1f)

    private val phone = Viewport(390, 800)
    private val portraitTablet = Viewport(800, 1150)
    private val landscapePane = Viewport(1050, 710)
    private val largeTextSplit = Viewport(640, 440, fontScale = 2f)
    private val viewport = mutableStateOf(phone)
    private val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "library-header-song")
        .put("name", "标题栏测试歌曲"))

    @Test fun favoritesMoveTabsIntoWideHeaderAndKeepSelectionWhenNarrowed() {
        showFavorites(listOf(song))
        val tabs = compose.onNodeWithTag("favorite-tabs")
        val title = compose.onNodeWithText("我的收藏", useUnmergedTree = true)
        assertHeader(phone, title, tabs, inline = false)
        assertHeader(portraitTablet, title, tabs, inline = true)
        assertHeader(landscapePane, title, tabs, inline = true)

        val playAll = compose.onNodeWithText("播放全部")
        val (classification, toolbar) = compose.boundsInSameFrame(tabs, playAll)
        assertTrue(toolbar.top >= classification.bottom - 1f)
        compose.onNodeWithContentDescription("批量管理").assertHasClickAction()

        val collection = compose.onNodeWithText("歌单 1")
        collection.performClick().assertIsSelected()
        compose.onNodeWithText("标题栏测试歌单").assertIsDisplayed()
        assertHeader(largeTextSplit, title, tabs, inline = false)
        collection.assertIsSelected()
        compose.onNodeWithText("单曲 1").performClick().assertIsSelected()
        playAll.assertIsDisplayed()
    }

    @Test fun favoritesBatchControlsReplaceOnlyTheSongToolbar() {
        val anotherSong = OnlineSong(JSONObject().put("source", "kw").put("songmid", "library-header-song-2")
            .put("name", "第二首收藏"))
        showFavorites(listOf(song, anotherSong))
        val title = compose.onNodeWithText("我的收藏", useUnmergedTree = true)
        val tabs = compose.onNodeWithTag("favorite-tabs")
        val firstSong = compose.onNodeWithText(song.name, useUnmergedTree = true)
        val playAll = compose.onNodeWithText("播放全部")
        val enterBatch = compose.onNodeWithContentDescription("批量管理")
        val exitBatch = compose.onNodeWithContentDescription("退出批量管理")
        val selectAll = compose.onNodeWithText("全选")
        val emptySelection = compose.onNodeWithText("已选 0 首")

        for ((size, inline) in listOf(phone to false, landscapePane to true, largeTextSplit to false)) {
            assertHeader(size, title, tabs, inline)
            val (playBounds, enterBounds, titleBounds, tabBounds, songBounds) =
                compose.boundsInSameFrame(playAll, enterBatch, title, tabs, firstSong)

            enterBatch.performClick()
            compose.awaitStable(exitBatch)
            playAll.assertDoesNotExist()
            enterBatch.assertDoesNotExist()
            compose.onNodeWithText("单曲 2").assertIsDisplayed().assertIsSelected()
            val (exitBounds, allBounds, countBounds) =
                compose.boundsInSameFrame(exitBatch, selectAll, emptySelection)
            assertEquals("$size 关闭与进入控件的水平中心应对齐", enterBounds.center.x, exitBounds.center.x, 1f)
            assertEquals("$size 关闭与进入控件的垂直中心应对齐", enterBounds.center.y, exitBounds.center.y, 1f)
            assertTrue("$size 全选和计数应出现在原工具行", shareRow(playBounds, allBounds) && shareRow(playBounds, countBounds))
            assertTrue("$size 操作与计数应各自拥有空间", allBounds.right <= countBounds.left + 1f &&
                countBounds.right <= exitBounds.left + 1f)
            val (selectedTitleBounds, selectedTabBounds, selectedSongBounds) =
                compose.boundsInSameFrame(title, tabs, firstSong)
            assertEquals("$size 进入多选时标题与分类应留在原位", listOf(titleBounds, tabBounds),
                listOf(selectedTitleBounds, selectedTabBounds))
            assertEquals("$size 进入多选时首行歌曲应留在原位", songBounds.top, selectedSongBounds.top, 1f)

            compose.onNodeWithText(song.name).performClick()
            compose.onNodeWithText("已选 1 首").assertIsDisplayed()
            selectAll.performClick()
            compose.onNodeWithText("已选 2 首").assertIsDisplayed()
            compose.onNodeWithText("取消全选").performClick()
            emptySelection.assertIsDisplayed()
            exitBatch.performClick()
            compose.awaitStable(enterBatch)
            exitBatch.assertDoesNotExist()
            assertEquals("$size 退出多选时首行歌曲应留在原位", songBounds.top,
                compose.boundsInSameFrame(firstSong).single().top, 1f)
        }
    }

    @Test fun favoritesBatchEndsWhenChangingTabsOrGoingBack() {
        var departures = 0
        showFavorites(listOf(song), onBack = { departures++ })
        val enterBatch = compose.onNodeWithContentDescription("批量管理")
        val exitBatch = compose.onNodeWithContentDescription("退出批量管理")
        val back = compose.onNodeWithContentDescription("返回")

        enterBatch.performClick()
        compose.onNodeWithText(song.name).performClick()
        compose.onNodeWithText("歌单 1").performClick().assertIsSelected()
        compose.onNodeWithText("标题栏测试歌单").assertIsDisplayed()
        exitBatch.assertDoesNotExist()
        compose.onNodeWithText("单曲 1").performClick().assertIsSelected()

        enterBatch.performClick()
        compose.onNodeWithText("已选 0 首").assertIsDisplayed()
        back.performClick()
        enterBatch.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, departures) }

        enterBatch.performClick()
        Espresso.pressBack()
        enterBatch.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, departures) }
        back.performClick()
        compose.runOnIdle { assertEquals(1, departures) }
    }

    @Test fun recentTabsLeaveClearReachableAndKeepSelectionWhenNarrowed() {
        val playlist = UserLibrary.RecentContainer(
            "playlist", "library-header-recent", "标题栏测试播放记录", null, "kw", "recent-header", 1L,
        )
        show { RecentsPage(listOf(song), listOf(playlist), {}, {}, {}, {}) }
        val title = compose.onNodeWithText("最近播放", useUnmergedTree = true)
        val tabs = compose.onNodeWithTag("recent-tabs")
        val clear = compose.onNodeWithText("清空")
        assertHeader(phone, title, tabs, inline = false, clear = clear)
        assertHeader(portraitTablet, title, tabs, inline = true, clear = clear)
        assertHeader(landscapePane, title, tabs, inline = true, clear = clear)

        val collection = compose.onNodeWithText("歌单专辑 1")
        collection.performClick().assertIsSelected()
        compose.onNodeWithText("标题栏测试播放记录").assertIsDisplayed()
        assertHeader(largeTextSplit, title, tabs, inline = false, clear = clear)
        collection.assertIsSelected()
        compose.onNodeWithText("单曲 1").performClick().assertIsSelected()
        compose.onNodeWithText("标题栏测试歌曲").assertIsDisplayed()
    }

    @Test fun recentTabletKeepsMixedRecordColumnsAlignedAcrossOrientations() {
        val now = System.currentTimeMillis()
        val recent = OnlineSong(JSONObject(song.raw.toString()).put("playedAt", now))
        val episode = OnlineSong(JSONObject().put("source", "kw").put("songmid", "library-header-episode")
            .put("name", "续听测试节目").put("isBookChapter", true).put("playedAt", now - 1))
        val playlist = UserLibrary.RecentContainer(
            "playlist", "library-header-recent-playlist", "歌单记录", null, "kw", "recent-playlist", now - 2,
        )
        val book = UserLibrary.RecentContainer(
            "book", "library-header-recent-book", "听书记录", null, "kw", "recent-book", now - 3,
        )
        show { RecentsPage(listOf(recent, episode), listOf(playlist, book), {}, {}, {}, {}) }

        for (size in listOf(landscapePane, portraitTablet)) {
            compose.runOnIdle { viewport.value = size }
            compose.awaitStable("recent-panel")
            for (tag in listOf("recent-type-cell", "recent-time-cell")) {
                val cells = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
                assertEquals("$size 的四种记录应共用同一列", 4, cells.size)
                val first = cells.first().boundsInRoot
                cells.drop(1).forEach {
                    assertEquals("$size 的 ${tag} 应左对齐", first.left, it.boundsInRoot.left, 1f)
                    assertEquals("$size 的 ${tag} 应右对齐", first.right, it.boundsInRoot.right, 1f)
                }
            }
        }
    }

    @Test fun ownedPlaylistSearchKeepsOriginalIndicesAndCanEnterBatchMode() {
        val other = OnlineSong(JSONObject().put("source", "kw").put("songmid", "library-header-lookup")
            .put("name", "平板歌单第二首").put("singer", "只搜索此歌手"))
        val playlist = UserLibrary.UserPlaylist("library-header-owned", "平板自建歌单", listOf(song, other))
        viewport.value = portraitTablet
        show { UserPlaylistDetail(playlist, {}, {}, {}, {}) }
        compose.awaitStable("user-playlist-panel")
        compose.onNodeWithContentDescription("歌单选项").assertHasClickAction()
        compose.onNodeWithContentDescription("随机播放全部").assertHasClickAction()

        val search = compose.onNodeWithContentDescription("搜索歌曲、歌手")
        search.performTextInput("只搜索此歌手")
        compose.onNodeWithText(song.name).assertDoesNotExist()
        val result = compose.onNode(hasText(other.name) and hasText("02"))
        compose.awaitStable(result)
        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.onNodeWithText(other.name).performClick()
        compose.onNodeWithText("已选 1 首").assertIsDisplayed()
        compose.onNodeWithContentDescription("退出批量管理").performClick()
        compose.onNodeWithContentDescription("批量管理").assertIsDisplayed()
        result.assertIsDisplayed()

        compose.runOnIdle { viewport.value = phone }
        compose.onNodeWithTag("user-playlist-panel").assertDoesNotExist()
        compose.onNodeWithText(song.name).assertIsDisplayed()
        compose.onNodeWithContentDescription("歌单选项").assertIsDisplayed()
    }

    private fun showFavorites(songs: List<OnlineSong>, onBack: () -> Unit = {}) {
        val playlist = OnlinePlaylist(JSONObject().put("source", "kw").put("id", "library-header-playlist")
            .put("name", "标题栏测试歌单"))
        show {
            var tab by remember { mutableIntStateOf(0) }
            FavoritesPage(
                singleSongs = songs,
                favoriteCollections = listOf(playlist),
                favoriteAlbums = emptyList(),
                favoriteArtists = emptyList(),
                favoriteBooks = emptyList(),
                favoriteChapters = emptyList(),
                onBack = onBack,
                onOpenPlaylist = {},
                onOpenAlbum = {},
                onOpenArtist = {},
                onMoreSong = {},
                tab = tab,
                onTabChange = { tab = it },
            )
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val size = viewport.value
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density = Density(
                    minOf(constraints.maxWidth / size.width.toFloat(), constraints.maxHeight / size.height.toFloat()),
                    fontScale = size.fontScale,
                )
                val hostWindow = LocalWindowInfo.current
                val window = remember(hostWindow, density, size) {
                    object : WindowInfo by hostWindow {
                        override val containerSize = with(density) {
                            IntSize(size.width.dp.roundToPx(), size.height.dp.roundToPx())
                        }
                    }
                }
                CompositionLocalProvider(LocalDensity provides density, LocalWindowInfo provides window) {
                    Box(Modifier.size(size.width.dp, size.height.dp)) {
                        MeloraTheme { SongListStateProvider { content() } }
                    }
                }
            }
        }
    }

    private fun assertHeader(
        size: Viewport,
        title: SemanticsNodeInteraction,
        tabs: SemanticsNodeInteraction,
        inline: Boolean,
        clear: SemanticsNodeInteraction? = null,
    ) {
        compose.runOnIdle { viewport.value = size }
        compose.awaitStable(tabs)
        val (titleBounds, tabBounds) = compose.boundsInSameFrame(title, tabs)
        if (inline) {
            assertTrue("$size 分类应在主标题右侧", titleBounds.right <= tabBounds.left + 1f)
            val song = compose.onNodeWithText("单曲 ", substring = true, useUnmergedTree = true)
            val songCenter = song.fetchSemanticsNode().boundsInRoot.center.y
            assertTrue("$size 分类文字与标题应居中对齐", kotlin.math.abs(titleBounds.center.y - songCenter) <= 1.5f)
        } else {
            assertTrue("$size 分类应在主标题下方", titleBounds.bottom <= tabBounds.top + 1f)
        }
        clear?.let {
            it.assertIsDisplayed().assertHasClickAction()
            val clearBounds = it.fetchSemanticsNode().boundsInRoot
            assertTrue("$size 清空操作应保留在标题栏右侧", shareRow(titleBounds, clearBounds))
            val preceding = if (inline) tabBounds else titleBounds
            assertTrue("$size 清空操作应有独立点击区域", preceding.right <= clearBounds.left + 1f)
        }
        compose.onNodeWithContentDescription("返回").assertIsDisplayed().assertHasClickAction()
    }

    private fun shareRow(first: Rect, second: Rect): Boolean =
        first.top < second.bottom && second.top < first.bottom
}
