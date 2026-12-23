package com.leyu.melora.ui.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performClick
import com.leyu.melora.ui.awaitStable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SearchRecommendationLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowSearchKeepsTitleAndAllCategoriesOnOneLine() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                MeloraTheme {
                    Box(Modifier.size(320.dp, 240.dp)) {
                        SearchTopBar(
                            { Box(Modifier.size(48.dp)) }, SearchCategory.Song, {}, {},
                            inlineHeader = false, titleHeight = 56.dp,
                        ) {}
                    }
                }
            }
        }
        val labels = listOf("搜索") + SearchCategory.entries.map { it.label }
        val bounds = labels.map { label ->
            val node = compose.onNodeWithText(label, useUnmergedTree = true)
            val rect = compose.awaitStable(node)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            assertEquals(label, 1, layout.lineCount)
            // 语义段落可能占满父约束，直接检查实际可见字符及排版后的边界。
            assertFalse(label, layout.isLineEllipsized(0))
            assertEquals(label, label.length, layout.getLineEnd(0, visibleEnd = true))
            val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
            assertTrue("$label 行宽 $lineWidth，区域 $rect", lineWidth <= rect.width + 1f)
            assertTrue("$label 行高 ${layout.multiParagraph.height}，区域 $rect", layout.multiParagraph.height <= rect.height + 1f)
            rect
        }
        bounds.zipWithNext().forEach { (left, right) -> assertTrue(left.right < right.left) }
    }

    @Test fun expandedSearchKeepsTabsBesideTheFieldAsSuggestionsOpen() {
        val suggestions = mutableStateOf(emptyList<String>())
        val category = mutableStateOf(SearchCategory.Song)
        var scrolled = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(0.5f)) {
                MeloraTheme {
                    Box(Modifier.size(850.dp, 380.dp)) {
                        SearchTopBar(
                            {}, category.value, { category.value = it }, { scrolled = true },
                            inlineHeader = true, titleHeight = 64.dp, panel = true,
                        ) {
                            SearchInputSection(
                                category.value, rememberTextFieldState(), PlatformSource.All, false, suggestions.value,
                                onSubmit = {}, onClear = {}, onPlatformMenuExpandedChange = {}, onPlatformChange = {},
                                panel = true,
                            )
                        }
                    }
                }
            }
        }
        val title = compose.awaitStable(compose.onNodeWithText("搜索"))
        val field = compose.onNode(hasSetTextAction())
        val input = compose.awaitStable(field)
        val tab = compose.onNodeWithText("听书")
        val before = compose.awaitStable(tab)
        assertEquals(input.center.y, before.center.y, 1.5f)
        assertTrue(title.right < before.left)
        assertFalse(before.right > input.left)
        compose.runOnIdle { suggestions.value = listOf("第一条联想", "第二条联想") }
        compose.awaitStable(compose.onNodeWithText("第二条联想"))
        assertEquals(before, compose.awaitStable(tab))
        assertEquals(input, compose.awaitStable(field))
        tab.performClick()
        compose.runOnIdle { assertEquals(SearchCategory.Audiobook, category.value) }
        tab.performClick()
        compose.runOnIdle { assertEquals(true, scrolled) }
    }

    @Test fun fourHotWordsBalanceColumnsAndReflowAtLargeFontScale() {
        val words = listOf("独家首发", "儿歌大全", "动漫", "洗脑电音播放列表和主题精选")
        val platform = mutableStateOf(PlatformSource.Kugou)
        val fontScale = mutableStateOf(1f)
        val listState = LazyListState()
        var submitted: String? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(0.6f, fontScale.value)) {
                MeloraTheme {
                    Box(Modifier.size(340.dp, 420.dp)) {
                        SearchIdleContent(
                            listState = listState,
                            category = SearchCategory.Song,
                            selectedPlatform = platform.value,
                            searchHistory = listOf("周杰伦"),
                            hotWords = words,
                            hotLoading = false,
                            hotPlaylists = emptyList(),
                            hotPlaylistsLoading = false,
                            recommendSongs = emptyList(),
                            recommendLoading = false,
                            recommendedCollections = emptyList(),
                            favoriteUids = emptySet(),
                            onSubmit = { submitted = it },
                            onOpenPlaylist = {},
                            onMoreSong = {},
                            onPlaySong = {},
                        )
                    }
                }
            }
        }
        val items = words.map { compose.onNodeWithText(it) }
        val (first, second, third, fourth) = items.map { compose.awaitStable(it) }
        assertEquals(first.center.y, third.center.y, 1.5f)
        assertEquals(second.center.y, fourth.center.y, 1.5f)
        assertTrue(third.left > first.right)
        assertTrue(second.top > first.top)
        compose.onNodeWithText("TOP 6").assertDoesNotExist()

        compose.runOnIdle {
            platform.value = PlatformSource.All
            fontScale.value = 1.5f
        }
        compose.onNodeWithText("多平台实时热搜").assertIsDisplayed()
        compose.onNodeWithText("聚合 6").assertDoesNotExist()
        val singleColumn = items.map { compose.awaitStable(it) }
        singleColumn.zipWithNext().forEach { (above, below) ->
            assertEquals(above.left, below.left, 1.5f)
            assertTrue(below.top > above.top)
        }
        items.last().performClick()
        compose.runOnIdle { assertEquals(words.last(), submitted) }
        compose.onNodeWithText("周杰伦").performClick()
        compose.runOnIdle { assertEquals("周杰伦", submitted) }
    }

    @Test fun collectionRecommendationsAppendOnlyTheRowsActuallyAvailable() {
        val six = (1..6).map { OnlinePlaylist(JSONObject().put("id", it.toString()).put("name", "推荐 $it")) }
        val listState = LazyListState()
        val results = mutableStateOf(emptyList<OnlinePlaylist>())
        val category = mutableStateOf(SearchCategory.Playlist)
        compose.setContent {
            MeloraTheme {
                Box(Modifier.size(340.dp, 310.dp)) {
                    SearchIdleContent(
                        listState = listState, category = category.value,
                        selectedPlatform = PlatformSource.All, searchHistory = listOf("周杰伦"),
                        hotWords = emptyList(), hotLoading = false, hotPlaylists = emptyList(), hotPlaylistsLoading = false,
                        recommendSongs = emptyList(), recommendLoading = false, recommendedCollections = results.value,
                        favoriteUids = emptySet(), onSubmit = {}, onOpenPlaylist = {}, onMoreSong = {}, onPlaySong = {},
                    )
                }
            }
        }
        val history = compose.onNodeWithText("周杰伦")
        val top = history.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        for (kind in listOf(SearchCategory.Playlist, SearchCategory.Audiobook)) {
            compose.runOnIdle {
                category.value = kind
                results.value = emptyList()
            }
            compose.onNodeWithText("猜你喜欢").assertDoesNotExist()
            compose.runOnIdle { assertFalse(listState.canScrollForward) }
            compose.runOnIdle { results.value = six.take(2) }
            compose.onNodeWithText("推荐 2").assertIsDisplayed()
            compose.onNodeWithText("推荐 3").assertDoesNotExist()
            compose.runOnIdle { results.value = six }
            compose.onNodeWithText("推荐 6").assertExists()
            assertEquals(top, history.fetchSemanticsNode().boundsInRoot.top, 0f)
        }
    }
}
