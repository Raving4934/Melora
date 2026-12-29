package com.leyu.melora.ui.playlist

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.Tag
import com.leyu.melora.playback.sdk.TagInfo
import com.leyu.melora.ui.MainPageHeader
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.catalogPlatformsFit
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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

    @Test fun catalogTabsKeepTheirOrderAndSeparateSelectionAcrossResize() {
        val originalBoard = MeloraSettings.leaderboardPlatform.value
        val tab = mutableStateOf(3)
        val labels = listOf("盒子音乐", "小狗音乐", "企鹅音乐", "小云音乐", "咕咕音乐")
        val choices = labels.map { compose.onNodeWithText(it) }
        try {
            MeloraSettings.updatePlaylistTag("pop", "流行")
            MeloraSettings.updateLeaderboardPlatform("kw")
            showHeader(800, tab = tab)
            labels.forEach(::assertSingleLine)
            assertSingleLine("歌单广场")
            assertInlineSort()
            compose.onNodeWithContentDescription("切换平台").assertDoesNotExist()
            val texts = listOf("歌单广场", "最热", "最新", "流行") + labels
            val centers = compose.boundsInSameFrame(
                *texts.map { compose.onNodeWithText(it, useUnmergedTree = true) }.toTypedArray(),
            ).map { it.center.y }
            assertTrue("顶栏文字未对齐：$centers", centers.max() - centers.min() <= 1f)
            val positions = compose.boundsInSameFrame(*choices.toTypedArray())
            assertTrue(positions.zipWithNext().all { (left, right) -> left.right <= right.left })
            val filters = arrayOf(
                compose.onNodeWithText("歌单广场", useUnmergedTree = true),
                compose.onNodeWithText("最热"), compose.onNodeWithText("最新"),
                compose.onNodeWithContentDescription("选择歌单分类"), choices.first(),
            )
            val bounds = compose.boundsInSameFrame(*filters)
            assertTrue(bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
            val (heading, sort, _, category, firstPlatform) = bounds
            assertTrue(sort.left - heading.right > firstPlatform.left - category.right)
            compose.runOnIdle { MeloraSettings.updatePlaylistTag("pop", "适合在初秋傍晚长途旅行时收听的华语民谣歌单") }
            assertEquals(bounds, compose.boundsInSameFrame(*filters))
            choices[1].assertIsSelected().performClick()
            compose.runOnIdle { assertEquals("pop", MeloraSettings.playlistTagId.value) }
            choices[3].performClick()
            choices[3].assertIsSelected()
            assertEquals("wy", MeloraSettings.playlistPlatform.value)
            assertEquals("", MeloraSettings.playlistTagId.value)
            assertEquals(positions, compose.boundsInSameFrame(*choices.toTypedArray()))
            compose.runOnIdle { tab.value = 1 }
            assertSingleLine("排行榜")
            val (title, update, platform) = compose.boundsInSameFrame(
                compose.onNodeWithText("排行榜", useUnmergedTree = true),
                compose.onNodeWithText("每日更新", useUnmergedTree = true),
                choices.first(),
            )
            val boardLabel = compose.onNodeWithText(labels.first(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertEquals(title.center.y, boardLabel.center.y, 1.5f)
            assertEquals(update.center.y, boardLabel.center.y, 1.5f)
            assertTrue(title.right <= update.left && update.right < platform.left)
            assertTrue(update.left - title.right < title.width)
            choices[0].assertIsSelected()
            assertEquals(positions, compose.boundsInSameFrame(*choices.toTypedArray()))
            choices[2].performClick()
            choices[2].assertIsSelected()
            assertEquals("tx", MeloraSettings.leaderboardPlatform.value)
            assertEquals("wy", MeloraSettings.playlistPlatform.value)
            resize(800, 1.5f)
            compose.onNodeWithContentDescription("切换平台").assertIsDisplayed().performClick()
            choices[2].assertIsSelected()
            resize(800, 1f)
            compose.onNodeWithText("每日更新").assertIsDisplayed()
            choices[2].assertIsSelected()
            resize(480, 1f)
            compose.onNodeWithContentDescription("切换平台").assertIsDisplayed()
        } finally {
            MeloraSettings.updateLeaderboardPlatform(originalBoard)
        }
    }

    @Test fun platformPickerFadeRetainsLayoutAndCancelsTouchOnTheExitingPicker() {
        assertPlatformPickerFade(3, "歌单") { MeloraSettings.playlistPlatform.value }
    }

    @Test fun leaderboardPlatformPickerFadeRetainsLayoutAndCancelsTouchOnTheExitingPicker() {
        val originalBoard = MeloraSettings.leaderboardPlatform.value
        try {
            MeloraSettings.updateLeaderboardPlatform("kg")
            assertPlatformPickerFade(1, "排行榜") { MeloraSettings.leaderboardPlatform.value }
        } finally {
            MeloraSettings.updateLeaderboardPlatform(originalBoard)
        }
    }

    private fun assertPlatformPickerFade(tab: Int, titleLabel: String, selectedPlatform: () -> String) {
        assumeTrue(ValueAnimator.areAnimatorsEnabled() && !MeloraSettings.eInkMode.value)
        var navigationClicks = 0
        showHeader(tab = mutableStateOf(tab), navigationIcon = {
            IconButton(onClick = { navigationClicks++ }) {
                Icon(MeloraIcons.Menu, "打开侧栏")
            }
        })
        val navigation = compose.onNodeWithContentDescription("打开侧栏")
        val title = compose.onNodeWithText(titleLabel, useUnmergedTree = true)
        val filter = compose.onNodeWithContentDescription("切换平台")
        val picker = compose.onNodeWithTag("catalog-platforms")
        val marker = compose.onNodeWithTag("after-catalog-header")
        val original = compose.boundsInSameFrame(navigation, title, filter, marker)

        compose.mainClock.autoAdvance = false
        try {
            filter.performClick()
            compose.mainClock.advanceTimeBy(64)
            navigation.assertDoesNotExist()
            filter.assertDoesNotExist()
            compose.onNodeWithContentDescription("切换平台", useUnmergedTree = true).assertExists()
            val enteringBounds = compose.boundsInSameFrame(picker, marker)
            compose.mainClock.advanceTimeBy(200)
            assertEquals(enteringBounds, compose.boundsInSameFrame(picker.assertIsDisplayed(), marker))
            assertEquals(original.last(), enteringBounds.last())

            compose.onNodeWithText("企鹅音乐").performTouchInput { down(center) }
            pressBack()
            compose.mainClock.advanceTimeBy(64)
            picker.assertDoesNotExist()
            compose.onNodeWithTag("catalog-platforms", useUnmergedTree = true).assertExists()
            compose.onRoot().performTouchInput { up() }
            assertEquals("kg", selectedPlatform())
            assertEquals(original, compose.boundsInSameFrame(navigation, title, filter, marker))

            navigation.performTouchInput { click() }
            compose.runOnIdle { assertEquals(1, navigationClicks) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun showHeader(
        widthDp: Int = 380,
        scale: Float = 1f,
        tab: State<Int> = mutableStateOf(3),
        navigationIcon: @Composable () -> Unit = { Box(Modifier.size(48.dp)) },
    ) {
        width.value = widthDp.dp
        fontScale.floatValue = scale
        compose.setContent {
            MeloraTheme {
                BoxWithConstraints {
                    val density = minOf(LocalDensity.current.density, constraints.maxWidth / maxOf(380, widthDp).toFloat())
                    CompositionLocalProvider(LocalDensity provides Density(density, fontScale.floatValue)) {
                        Column(Modifier.width(width.value)) {
                            MainPageHeader(
                                tab = tab.value,
                                wide = catalogPlatformsFit(width.value, fontScale.floatValue),
                                onTitleClick = {},
                                navigationIcon = navigationIcon,
                            )
                            Spacer(Modifier.size(1.dp).testTag("after-catalog-header"))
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
