package com.leyu.melora.ui.discover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.OnlinePlaylistCard
import com.leyu.melora.ui.common.RecommendationSongs
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoverCardsTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val mixTitle get() = context.getString(R.string.recommendation_roam_title)
    private val shortcutLabels get() = listOf("百万热播", "新歌推荐", mixTitle, "歌单广场", "官方榜单")

    @Test fun shortcutsAreVisibleWithoutSwipingAndKeepTheirActionsInAllThemes() {
        val theme = MeloraSettings.themeMode.value
        val ink = MeloraSettings.eInkMode.value
        val width = mutableStateOf(288.dp)
        val actions = mutableListOf<String>()
        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            compose.setContent {
                DiscoverHeaderFixture(
                    width = width.value,
                    onOpen = { actions += it.kind },
                    onPlay = { actions += "play" },
                    onShortcut = { actions += it.name },
                )
            }
            assertShortcutRow(equalWidths = true)
            // 真实触摸独立播放热区时，父卡片不能同时打开详情。
            compose.onAllNodesWithContentDescription("播放")[0].performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(listOf("play"), actions) }
            (listOf("每日推荐", "猜你喜欢") + shortcutLabels).forEach {
                compose.onNodeWithText(it).assertIsDisplayed().performClick()
            }
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Dark }
            compose.onNodeWithText("歌单广场").performClick()
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.onNodeWithText("官方榜单").performClick()
            compose.runOnIdle {
                assertEquals(
                    listOf("play", "daily", "guess", "Million", "New", "Roam", "Playlists", "Charts", "Playlists", "Charts"),
                    actions,
                )
                width.value = 358.dp
            }
            assertShortcutRow(equalWidths = true)
            compose.onNodeWithTag("discover-private-mix").performTouchInput { click(center) }
            compose.runOnIdle {
                assertEquals(2, actions.count { it == "Roam" })
                width.value = 250.dp
            }
            val buttons = shortcutLabels.map { compose.onNodeWithText(it).assertIsDisplayed() }
            val wrapped = compose.boundsInSameFrame(*buttons.toTypedArray())
            assertEquals(wrapped[0].top, wrapped[2].top, 1f)
            assertTrue(wrapped[2].bottom <= wrapped[3].top)
            assertEquals(wrapped[3].top, wrapped[4].top, 1f)
            assertEquals(wrapped[1].center.x, (wrapped[3].left + wrapped[4].right) / 2f, 1f)
            shortcutLabels.forEach { assertShortcutLabelFits(it, singleLine = true) }
        } finally {
            MeloraSettings.eInkMode.value = ink
            MeloraSettings.themeMode.value = theme
        }
    }

    @Test fun privateMixHasAnIndependentActionAtLargeTextSizesAcrossThemes() {
        val theme = MeloraSettings.themeMode.value
        val ink = MeloraSettings.eInkMode.value
        val actions = mutableListOf<DiscoverShortcut>()
        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            compose.setContent {
                DiscoverHeaderFixture(width = 250.dp, fontScale = 1.8f, onShortcut = { actions += it })
            }
            shortcutLabels.forEach { label ->
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHasClickAction()
            }
            val mix = compose.onNodeWithTag("discover-private-mix").performScrollTo()
            val bounds = compose.awaitStable(mix)
            assertShortcutLabelFits(mixTitle, singleLine = false)
            mix.assertHasClickAction().performTouchInput { click(center) }
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Dark }
            assertEquals(bounds, compose.awaitStable(mix))
            mix.performTouchInput { click(center) }
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            assertEquals(bounds, compose.awaitStable(mix))
            mix.performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(List(3) { DiscoverShortcut.Roam }, actions) }
        } finally {
            MeloraSettings.eInkMode.value = ink
            MeloraSettings.themeMode.value = theme
        }
    }

    @Test fun tabletTopBarAndSongActionsStayReachableAfterRecommendationsLoad() {
        val loaded = mutableStateOf(false)
        val songs = (1..3).map { index ->
            OnlineSong(JSONObject().put("source", "kw").put("songmid", "test_discover_$index")
                .put("name", "推荐歌曲 $index").put("singer", "演唱者").put("interval", "03:25")
                .put("img", "android.resource://android/drawable/ic_menu_gallery"))
        }
        val actions = mutableListOf<String>()
        compose.setContent {
            val widthPx = LocalWindowInfo.current.containerSize.width.toFloat()
            CompositionLocalProvider(LocalDensity provides Density(widthPx / 760f)) {
                MeloraTheme {
                    Column(Modifier.width(736.dp)) {
                        DiscoverShortcutBar(
                            navigationIcon = {},
                            onSearch = { actions += "search" },
                            onShortcut = { actions += it.name },
                            onScrollToTop = {},
                        )
                        DiscoverTabletRecommendations(
                            daily = DiscoverRecommendation(
                                RecommendationSongs.Daily, emptyList(), null, loading = true, failed = false,
                            ),
                            guess = DiscoverRecommendation(
                                RecommendationSongs.Guess, if (loaded.value) songs else emptyList(), null,
                                loading = !loaded.value, failed = false,
                            ),
                            onOpen = { actions += it.kind },
                            onPlay = {
                                assertEquals(songs, it.songs)
                                actions += "play_${it.type.kind}"
                            },
                            onPlayGuessSong = { actions += "song_${it.songmid}" },
                            onToggleFavorite = { actions += "favorite_${it.songmid}" },
                        )
                    }
                }
            }
        }

        val panel = compose.onNodeWithTag("discover-top-cards")
        val pending = compose.awaitStable(panel)
        compose.runOnIdle { loaded.value = true }
        assertEquals(pending, compose.awaitStable(panel))
        assertShortcutRow(equalWidths = false)
        shortcutLabels.forEach { label ->
            compose.onNodeWithText(label).performTouchInput { click(center) }
        }
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNodeWithText("每日推荐").performClick()
        compose.onNodeWithText("猜你喜欢").performClick()
        compose.onAllNodesWithText("播放全部")[1].assertIsDisplayed().performClick()
        compose.onNodeWithText("推荐歌曲 2", substring = true).assertHasClickAction().performClick()
        compose.onAllNodesWithContentDescription("收藏到我的列表")[1].performClick()
        compose.onNodeWithText("推荐歌曲 3", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(
                listOf("Million", "New", "Roam", "Playlists", "Charts", "search", "daily", "guess",
                    "play_guess", "song_test_discover_2", "favorite_test_discover_2"),
                actions,
            )
        }
    }

    @Test fun playlistShelfKeepsItsHeightAndSnapsToTheSameInsetAtBothEnds() {
        val entries = List(9) { i ->
            OnlinePlaylist(JSONObject().put("source", "kw").put("id", "p$i").put("name", "歌单$i"))
        }
        val loaded = mutableStateOf(false)
        var opened: OnlinePlaylist? = null
        compose.setContent {
            MeloraTheme {
                Box(Modifier.width(304.dp)) {
                    DiscoverPlaylistRow(if (loaded.value) entries else null, 3) { opened = it }
                }
            }
        }
        val row = compose.onNodeWithTag("discover-playlists")
        val pending = compose.awaitStable(row)
        compose.runOnIdle { loaded.value = true }
        assertEquals(pending, compose.awaitStable(row))
        val first = compose.awaitStable(compose.onNodeWithText("歌单0"))
        val third = compose.awaitStable(compose.onNodeWithText("歌单2"))
        row.performTouchInput { swipeLeft(durationMillis = 660) }
        compose.waitForIdle()
        compose.onNodeWithText("歌单0").assertIsNotDisplayed()
        val visible = entries.map { compose.onNodeWithText(it.name) }.first { it.isDisplayed() }
        assertEquals(first.left, compose.awaitStable(visible).left, 1f)
        row.performScrollToIndex(entries.lastIndex)
        val last = compose.onNodeWithText("歌单8")
        assertEquals(third.left, compose.awaitStable(last).left, 2f)
        // 小卡片的几何中心可能落在独立的播放热区，点击标题才是打开歌单。
        compose.onNodeWithText("歌单8", useUnmergedTree = true).performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(entries.last().id, opened?.id) }
    }

    @Test fun squarePlaylistKeepsMetadataAccessibleAndBookKeepsVisibleEpisodeCount() {
        val book = mutableStateOf(false)
        var opens = 0
        compose.setContent {
            MeloraTheme {
                val item = OnlinePlaylist(JSONObject().put("source", "kw").put("id", "sample")
                    .put("name", "夜航").put("author", "小岛").put("total", 32)
                    .put("kind", if (book.value) "book" else "playlist"))
                OnlinePlaylistCard(item, { opens++ }, Modifier.width(160.dp))
            }
        }
        compose.onNodeWithText("小岛 · 32 首").assertDoesNotExist()
        compose.onNodeWithContentDescription("夜航 · 小岛 · 32 首").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("播放").assertHasClickAction()
        compose.runOnIdle { assertEquals(1, opens); book.value = true }
        compose.onNodeWithText("小岛 · 32 集").assertIsDisplayed()
    }

    private fun assertShortcutRow(equalWidths: Boolean) {
        val buttons = shortcutLabels.map { label ->
            compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()
        }
        val bounds = compose.boundsInSameFrame(*buttons.toTypedArray())
        val mix = bounds[2]
        assertEquals(mix, compose.awaitStable("discover-private-mix"))
        assertTrue(bounds.all { kotlin.math.abs(it.center.y - mix.center.y) <= 1f })
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
        if (equalWidths) {
            assertEquals((bounds.first().left + bounds.last().right) / 2f, mix.center.x, 1f)
        }
        shortcutLabels.forEach { assertShortcutLabelFits(it, singleLine = true) }
    }

    private fun assertShortcutLabelFits(label: String, singleLine: Boolean) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val layout = layouts.single()
        if (singleLine) assertEquals(label, 1, layout.lineCount)
        // 自适应宽度的 Text 可复用更宽的段落，按实际每行边界和末字判断截断。
        assertTrue(label, !layout.didOverflowHeight)
        repeat(layout.lineCount) { line ->
            assertTrue(label, !layout.isLineEllipsized(line))
            assertTrue(label, layout.getLineLeft(line) >= -1f && layout.getLineRight(line) <= layout.size.width + 1f)
        }
        assertEquals(label, label.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    @Composable
    private fun DiscoverHeaderFixture(
        width: Dp,
        fontScale: Float = 1f,
        onOpen: (RecommendationSongs) -> Unit = {},
        onPlay: (DiscoverRecommendation) -> Unit = {},
        onShortcut: (DiscoverShortcut) -> Unit,
    ) {
        val window = LocalWindowInfo.current.containerSize
        val density = minOf(window.width / (width.value + 32f), window.height / 600f)
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
            MeloraTheme {
                Box(Modifier.width(width).verticalScroll(rememberScrollState())) {
                    DiscoverHeader(
                        availableWidth = width,
                        daily = DiscoverRecommendation(
                            RecommendationSongs.Daily, emptyList(), null, loading = true, failed = false,
                            date = DiscoverDateInfo("31", "Dec"),
                        ),
                        guess = DiscoverRecommendation(
                            RecommendationSongs.Guess, emptyList(), null, loading = false, failed = true,
                        ),
                        onOpen = onOpen,
                        onPlay = onPlay,
                        onShortcut = onShortcut,
                    )
                }
            }
        }
    }
}
