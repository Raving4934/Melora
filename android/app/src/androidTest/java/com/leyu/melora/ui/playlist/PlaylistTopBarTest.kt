package com.leyu.melora.ui.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.Tag
import com.leyu.melora.playback.sdk.TagInfo
import com.leyu.melora.ui.MainPageHeader
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class PlaylistTopBarTest {
    @get:Rule val compose = createComposeRule()

    private val originalPlatform = MeloraSettings.playlistPlatform.value
    private val originalTagId = MeloraSettings.playlistTagId.value
    private val originalTagName = MeloraSettings.playlistTagName.value
    private val originalSort = MeloraSettings.playlistSort.value
    private val originalAliases = MeloraSettings.sourceAliasEnabled.value
    private val width = mutableStateOf(380.dp)
    private val fontScale = mutableFloatStateOf(1f)

    @Before fun prepare() {
        MeloraSettings.updatePlaylistPlatform("kg")
        MeloraSettings.updatePlaylistTag("", "全部歌单")
        MeloraSettings.updatePlaylistSort(0)
        MeloraSettings.updateSourceAlias(true)
    }

    @After fun restore() {
        MeloraSettings.updatePlaylistPlatform(originalPlatform)
        MeloraSettings.updatePlaylistTag(originalTagId, originalTagName)
        MeloraSettings.updatePlaylistSort(originalSort)
        MeloraSettings.updateSourceAlias(originalAliases)
    }

    @Test fun titleFitsAsFiltersAdaptToWidthAndFontScale() {
        showHeader()
        assertSingleLine("歌单")
        assertSingleLine("全部歌单")
        assertSingleLine("小狗音乐")
        assertInlineSort()

        resize(320, 1f)
        assertSingleLine("歌单")
        assertSingleLine("全部")
        assertSingleLine("小狗")
        assertInlineSort()

        resize(320, 1.6f)
        assertSingleLine("歌单")
        assertCollapsedSort()

        resize(280, 2f)
        assertSingleLine("歌单")
        assertCollapsedSort()
        for (label in listOf("选择歌单分类", "切换平台")) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed().assertHasClickAction()
        }
    }

    @Test fun collapsedSortWorksAndLongCategoryKeepsOtherControlsStationary() {
        val category = Tag("playlist-top-bar-fixture", "适合在初秋傍晚长途旅行时收听的华语民谣歌单")
        val cacheKey = "playlistTags.kg"
        val previousTags = OnlineCache.peek<TagInfo>(cacheKey)
        OnlineCache.put(cacheKey, TagInfo(listOf(category), emptyList()))
        try {
            showHeader(320, 1.6f)
            val sort = compose.onNodeWithContentDescription("歌单排序")
            val categoryFilter = compose.onNodeWithContentDescription("选择歌单分类")
            val platform = compose.onNodeWithContentDescription("切换平台")
            val title = compose.onNodeWithText("歌单", useUnmergedTree = true)
            val originalBounds = compose.boundsInSameFrame(title, sort, categoryFilter, platform)

            sort.performTouchInput { click() }
            compose.onNodeWithText("最新").assertIsDisplayed().performClick()
            compose.onNodeWithText("最新").assertIsDisplayed()
            assertEquals(1, MeloraSettings.playlistSort.value)
            assertEquals(originalBounds, compose.boundsInSameFrame(title, sort, categoryFilter, platform))

            categoryFilter.performTouchInput { click() }
            compose.onNode(hasText(category.name) and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) {
                MeloraSettings.playlistTagId.value == category.id &&
                    compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(originalBounds, compose.boundsInSameFrame(title, sort, categoryFilter, platform))
            assertSingleLine("歌单")
        } finally {
            if (previousTags == null) OnlineCache.clear(cacheKey) else OnlineCache.put(cacheKey, previousTags)
        }
    }

    private fun showHeader(widthDp: Int = 380, scale: Float = 1f) {
        width.value = widthDp.dp
        fontScale.floatValue = scale
        compose.setContent {
            MeloraTheme {
                BoxWithConstraints {
                    val density = minOf(LocalDensity.current.density, constraints.maxWidth / 380f)
                    CompositionLocalProvider(LocalDensity provides Density(density, fontScale.floatValue)) {
                        Box(Modifier.width(width.value)) {
                            MainPageHeader(
                                tab = 3,
                                onTitleClick = {},
                                navigationIcon = { Box(Modifier.size(48.dp)) },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun resize(widthDp: Int, scale: Float) {
        compose.runOnIdle {
            width.value = widthDp.dp
            fontScale.floatValue = scale
        }
    }

    private fun assertSingleLine(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val layout = layouts.single()
        assertEquals(label, 1, layout.lineCount)
        // 语义树中的段落可能与父约束等宽，按实际行末位置检查文字是否被裁掉。
        assertFalse(label, layout.isLineEllipsized(0))
        assertTrue(label, layout.getLineRight(0) <= layout.size.width + 1f)
        assertTrue(label, layout.multiParagraph.height <= layout.size.height + 1f)
        assertEquals(label, label.length, layout.getLineEnd(0, visibleEnd = true))
    }

    private fun assertInlineSort() {
        compose.onNodeWithText("最热").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("最新").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription("歌单排序").assertDoesNotExist()
    }

    private fun assertCollapsedSort() {
        compose.onNodeWithContentDescription("歌单排序").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("最新").assertDoesNotExist()
    }
}
