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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.QualityBadgeMode
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.time.LocalDate
import java.time.ZoneId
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

    @Test fun olderRecentsShareDateHeadingsAndKeepTheFullClockOnLongRows() {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.of(LocalDate.now(zone).year - 1, 12, 29)
        fun record(id: String, day: LocalDate, hour: Int) = UserLibrary.RecentContainer(
            "playlist", id, "长标题歌单 $id · 这是一条用于验证时分不会被挤压的播放记录", null, "kw", "playlist.$id",
            day.atTime(hour, 58).atZone(zone).toInstant().toEpochMilli(),
        )
        val records = listOf(record("1", date, 23), record("2", date, 20), record("3", date.minusDays(1), 9))
        val heading = "${date.year}年12月29日"
        val previousTheme = MeloraSettings.themeMode.value
        val previousInk = MeloraSettings.eInkMode.value
        val previousMode = MeloraAppearance.mode
        try {
            show { RecentsPage(emptyList(), records, {}, {}, {}, {}) }
            for ((size, mode, ink) in listOf(
                Triple(phone, ThemeMode.Light, false),
                Triple(Viewport(844, 390), ThemeMode.Dark, false),
                Triple(Viewport(320, 640), ThemeMode.Light, true),
                Triple(largeTextSplit, ThemeMode.Light, false),
                Triple(Viewport(1050, 710, fontScale = 1.5f), ThemeMode.Light, true),
                Triple(portraitTablet, ThemeMode.Dark, false),
            )) {
                compose.runOnIdle {
                    viewport.value = size
                    MeloraSettings.themeMode.value = mode
                    MeloraSettings.eInkMode.value = ink
                }
                compose.waitUntil(3_000) {
                    MeloraAppearance.isDark == (mode == ThemeMode.Dark) && MeloraAppearance.isEInk == ink
                }
                val clock = compose.onNodeWithText("23:58", useUnmergedTree = true)
                compose.awaitStable(clock)
                val header = compose.onNodeWithText(heading)
                header.assertIsDisplayed()
                for (node in listOf(header, clock)) {
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                    val layout = layouts.single()
                    // 右对齐文字的段落可能比组件宽，按实际行宽和可见末字检查裁切。
                    val label = layout.layoutInput.text.text
                    val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
                    val message = "$size $label 实际行宽 $lineWidth，布局 ${layout.size}"
                    assertEquals(message, 1, layout.lineCount)
                    assertEquals(message, label.length, layout.getLineEnd(0, visibleEnd = true))
                    assertTrue(message, !layout.didOverflowHeight && !layout.isLineEllipsized(0))
                    assertTrue(message, lineWidth <= layout.size.width + 1f)
                }
            }
            compose.onNodeWithText("歌单专辑 3").performClick()
            compose.awaitStable(compose.onNodeWithText(heading))
            compose.onNodeWithText("20:58").assertIsDisplayed()
            compose.onNodeWithText("${date.year}年12月28日").assertIsDisplayed()
            compose.onNodeWithText("09:58").assertIsDisplayed()
            compose.runOnIdle { viewport.value = phone }
            compose.awaitStable("recent-tabs")
            compose.onNodeWithText(heading).assertDoesNotExist()
            compose.onNodeWithText("23:58").assertDoesNotExist()
        } finally {
            compose.runOnIdle {
                MeloraSettings.themeMode.value = previousTheme
                MeloraSettings.eInkMode.value = previousInk
                MeloraAppearance.mode = previousMode
            }
        }
    }

    @Test fun recentTabletKeepsMixedRecordColumnsAlignedAcrossOrientations() {
        val covers = MeloraSettings.showSongCovers.value
        val badges = MeloraSettings.qualityBadgeMode.value
        try {
            MeloraSettings.showSongCovers.value = true
            MeloraSettings.qualityBadgeMode.value = QualityBadgeMode.Split
            checkMixedTabletRecents()
        } finally {
            MeloraSettings.showSongCovers.value = covers
            MeloraSettings.qualityBadgeMode.value = badges
        }
    }

    private fun checkMixedTabletRecents() {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun at(daysAgo: Long, hour: Int) = today.minusDays(daysAgo).atTime(hour, 13).atZone(zone).toInstant().toEpochMilli()
        val recent = OnlineSong(JSONObject(song.raw.toString()).put("playedAt", at(0, 15))
            .put("_types", JSONObject().put("flac", JSONObject()))
            .put("name", "Power").put("singer", "EXO").put("albumName", "THE POWER OF MUSIC").put("interval", "03:42"))
        val episode = OnlineSong(JSONObject().put("source", "kw").put("songmid", "library-header-episode")
            .put("name", "第 28 集 归途").put("albumName", "海岛来信").put("isBookChapter", true).put("playedAt", at(1, 10)))
        val playlist = UserLibrary.RecentContainer(
            "playlist", "library-header-recent-playlist", "收藏量 100w+ 韩语热歌合集", null, "kw", "recent-playlist", at(0, 14),
        )
        val book = UserLibrary.RecentContainer(
            "book", "library-header-recent-book", "山河故人", null, "kw", "recent-book", at(2, 20), "林风",
        )
        show {
            var more by remember { mutableStateOf<OnlineSong?>(null) }
            RecentsPage(listOf(recent, episode), listOf(playlist, book), {}, {}, {}, { more = it })
            more?.let { SongMoreSheet(it, onDismiss = { more = null }) }
        }

        for (size in listOf(landscapePane, portraitTablet)) {
            compose.runOnIdle { viewport.value = size }
            compose.awaitStable("recent-panel")
            val titles = listOf(recent.name, playlist.name, episode.name, book.name)
                .map { compose.onNodeWithText(it, useUnmergedTree = true) }
            val titleBounds = compose.boundsInSameFrame(*titles.toTypedArray())
            titleBounds.drop(1).forEach {
                assertEquals("$size 开启封面后各类标题应对齐", titleBounds.first().left, it.left, 1f)
            }
            val cells = compose.onAllNodesWithTag("recent-time-cell", useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("$size 的四种记录应共用时分列", 4, cells.size)
            val first = cells.first().boundsInRoot
            cells.drop(1).forEach {
                assertEquals("$size 时分列左对齐", first.left, it.boundsInRoot.left, 1f)
                assertEquals("$size 时分列右对齐", first.right, it.boundsInRoot.right, 1f)
            }
            compose.onNodeWithText("EXO · THE POWER OF MUSIC").assertIsDisplayed()
            compose.onNodeWithText("15:13").assertIsDisplayed()
            compose.onNodeWithText("03:42").assertDoesNotExist()
            compose.onAllNodesWithText("歌单", useUnmergedTree = true).assertCountEquals(1)
            compose.onNode(hasText("单曲") and hasAnyAncestor(hasTestTag("recent-tab-list")), useUnmergedTree = true)
                .assertDoesNotExist()
            compose.onNodeWithContentDescription("收藏到我的列表").assertDoesNotExist()
            compose.onNodeWithContentDescription("下一首播放").assertDoesNotExist()
        }
        compose.onNode(hasContentDescription("更多") and hasAnyAncestor(hasText(recent.name))).performClick()
        compose.awaitStable(compose.onNodeWithText("收藏到我的列表"))
        compose.onNodeWithText("收藏到我的列表").assertHasClickAction()
        compose.onNodeWithText("下一首播放").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun tabletRecentsKeepBookProgressAndBothResumeActions() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("melora-progress", 0)
        val id = "tablet-recent-${System.nanoTime()}"
        val now = System.currentTimeMillis()
        val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "$id-26")
            .put("name", "第26集").put("albumName", "海岛来信").put("albumId", id).put("isBookChapter", true)
            .put("bookOrdinal", 26).put("bookTotal", 100).put("playedAt", now))
        val book = UserLibrary.RecentContainer("book", "book_album_$id", "海岛来信", null, "kw", id, now, "林风")
        val originalEnabled = MeloraSettings.rememberProgress.value
        val actions = mutableListOf<String>()
        try {
            MeloraSettings.rememberProgress.value = true
            BookListeningProgress.persist(prefs, chapter, 62_000L, 360_000L, completed = false)
            viewport.value = landscapePane
            show {
                RecentsPage(listOf(chapter), listOf(book), {}, { actions += "打开" },
                    { actions += "节目 ${it.uid}" }, {}, { actions += "整书 ${it.uid}" })
            }
            compose.awaitStable(compose.onNodeWithText("进度 25%"))
            compose.awaitStable(compose.onNodeWithText("海岛来信 · 已听 01:02"))
            compose.onNodeWithText("林风 · 第26集").assertIsDisplayed()
            for (title in listOf(book.name, chapter.name)) {
                compose.onNode(hasContentDescription("继续收听") and hasAnyAncestor(hasText(title)))
                    .assertHasClickAction().performClick()
            }
            compose.onNodeWithText(book.name).performClick()
            compose.runOnIdle { assertEquals(listOf("整书 ${chapter.uid}", "节目 ${chapter.uid}", "打开"), actions) }
        } finally {
            MeloraSettings.rememberProgress.value = originalEnabled
            prefs.edit().apply { prefs.all.keys.filter { it.contains(id) }.forEach(::remove) }.commit()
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
