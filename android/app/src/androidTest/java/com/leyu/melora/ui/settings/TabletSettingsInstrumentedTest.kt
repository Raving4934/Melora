package com.leyu.melora.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.LocalChromeSystemTopInset
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TabletSettingsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val viewport = mutableStateOf(DpSize(1040.dp, 800.dp))
    private val tabs get() = compose.onNodeWithTag("settings-tabs")
    private val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val verticalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private fun tab(label: String) = compose.onNode(tabRole and hasText(label))

    @Test
    fun tabletCategoriesOpenTheirFormsWithoutMovingTheHeader() {
        compose.setContent { SettingsTestViewport(viewport.value) { SettingsMasterScreen() } }
        compose.awaitStable(tabs)
        tab("基本").assertIsSelected()
        compose.onNodeWithText("用户界面").assertIsDisplayed()
        val header = compose.onNodeWithText("设置")
        val headerBounds = compose.boundsInSameFrame(header, tabs)
        val basic = compose.onNodeWithText("基本", useUnmergedTree = true)
        assertEquals(headerBounds.first().center.y, basic.fetchSemanticsNode().boundsInRoot.center.y, 1.5f)
        compose.onAllNodes(tabRole).assertCountEquals(9)

        for ((label, section) in listOf(
            "音源" to "音源行为",
            "播放" to "播放行为",
            "下载" to "存储位置",
            "桌面歌词" to "窗口与行为",
            "本地" to "本地媒体库",
            "同步" to "WebDav设置",
            "其他" to "显示适配",
            "关于" to "常见问题",
            "基本" to "用户界面",
        )) {
            val entry = tab(label)
            if (!entry.isDisplayed()) entry.performScrollTo()
            entry.assertHasClickAction().performClick()
            compose.awaitStable(compose.onNodeWithText(section))
            entry.assertIsSelected()
            assertEquals("切换$label 分类后标题与页签位置保持一致", headerBounds, compose.boundsInSameFrame(header, tabs))
        }
    }

    @Test
    fun basicFormReflowsFromTwoColumnsToOneWhileKeepingOneVerticalScroll() {
        compose.setContent { SettingsTestViewport(viewport.value) { SettingsMasterScreen() } }
        val interfaceSettings = compose.onNodeWithText("用户界面")
        val playerSettings = compose.onNodeWithText("播放界面")
        compose.awaitStable(playerSettings)
        val (left, right) = compose.boundsInSameFrame(interfaceSettings, playerSettings)
        assertEquals("横屏两组从同一高度开始", left.top, right.top, 1f)
        assertTrue("播放界面在用户界面右侧", left.right <= right.left)
        compose.onAllNodes(verticalScroll).assertCountEquals(1)

        compose.runOnIdle { viewport.value = DpSize(800.dp, 1280.dp) }
        compose.awaitStable(interfaceSettings)
        val (above, below) = compose.boundsInSameFrame(interfaceSettings, playerSettings)
        assertEquals("竖屏两组使用相同左边距", above.left, below.left, 1f)
        assertTrue("竖屏按顺序展示两组表单", above.bottom <= below.top)
        compose.onAllNodes(verticalScroll).assertCountEquals(1)
        tab("基本").assertIsSelected()
    }

    @Test
    fun lyricControlsStayAlignedAndBothColumnsScrollTogether() {
        val singleLine = MeloraSettings.singleLineLyric.value
        val fontSize = MeloraSettings.lyricFontSize.value
        try {
            compose.setContent { SettingsTestViewport(DpSize(1040.dp, 540.dp)) { SettingsMasterScreen() } }
            tab("桌面歌词").performClick()
            val appearance = compose.onNodeWithText("外观")
            val window = compose.onNodeWithText("窗口与行为")
            val sliders = compose.onNodeWithText("字体与排版")
            compose.awaitStable(window)
            val before = compose.boundsInSameFrame(window, sliders, appearance)
            compose.onNodeWithText("实时预览").assertDoesNotExist()
            assertEquals("窗口与字体设置从同一高度开始", before[0].top, before[1].top, 1f)
            assertTrue("字体设置位于右栏", before[0].right < before[1].left)
            assertEquals("外观紧随窗口设置", before[0].left, before[2].left, 1f)
            assertTrue(before[0].bottom < before[2].top)
            compose.runOnIdle {
                MeloraSettings.singleLineLyric.value = !singleLine
                MeloraSettings.lyricFontSize.value = MeloraSettings.DESKTOP_LYRIC_FONT_SIZE.endInclusive
            }
            compose.waitForIdle()
            assertEquals(before, compose.boundsInSameFrame(window, sliders, appearance))
            compose.onNodeWithText("歌词垂直对齐").performScrollTo().assertIsDisplayed()
            appearance.assertIsDisplayed()
            assertTrue(compose.boundsInSameFrame(appearance).first().top < before[2].top)
            tab("桌面歌词").assertIsSelected().assertIsDisplayed()
        } finally {
            MeloraSettings.singleLineLyric.value = singleLine
            MeloraSettings.lyricFontSize.value = fontSize
        }
    }

    @Test
    fun selectedCategorySurvivesRecreationAndShortWindowAndRetainsLibraryBack() {
        val restoration = StateRestorationTester(compose)
        var returned = false
        restoration.setContent {
            SettingsTestViewport(viewport.value) { SettingsMasterScreen(onBackToLibrary = { returned = true }) }
        }
        val download = tab("下载")
        val storage = compose.onNodeWithText("存储位置")
        download.performClick()
        compose.awaitStable(storage)
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(download)
        download.assertIsSelected()
        storage.assertIsDisplayed()

        compose.runOnIdle { viewport.value = DpSize(800.dp, 410.dp) }
        compose.awaitStable(compose.onNodeWithContentDescription("返回"))
        tabs.assertDoesNotExist()
        storage.assertIsDisplayed()

        compose.runOnIdle { viewport.value = DpSize(800.dp, 1280.dp) }
        compose.awaitStable(download)
        download.assertIsSelected()
        storage.assertIsDisplayed()
        compose.onNodeWithContentDescription("返回我的").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue("平板标题栏可返回我的页面", returned) }
    }

    @Test
    fun lastCategoryStaysReachableOnNarrowTabletWithLargeText() {
        compose.setContent {
            SettingsTestViewport(DpSize(640.dp, 930.dp), fontScale = 1.6f) {
                SettingsMasterScreen(onOpenDrawer = {})
            }
        }
        compose.awaitStable(tabs)
        compose.onNodeWithContentDescription("打开侧栏").assertIsDisplayed().assertHasClickAction()
        val about = tab("关于")
        if (!about.isDisplayed()) about.performScrollTo()
        about.assertIsDisplayed().performClick()
        compose.awaitStable(compose.onNodeWithText("常见问题"))
        about.assertIsSelected()
    }
}

/** 用真实布局约束与窗口信息模拟设备尺寸，测试不依赖模拟器的实际方向。 */
@Composable
internal fun SettingsTestViewport(
    size: DpSize,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val host = LocalWindowInfo.current
        val density = Density(
            minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value),
            fontScale,
        )
        val window = remember(host, size, density) {
            object : WindowInfo by host {
                override val containerSize = with(density) {
                    IntSize(size.width.roundToPx(), size.height.roundToPx())
                }
            }
        }
        CompositionLocalProvider(
            LocalDensity provides density,
            LocalWindowInfo provides window,
            LocalChromeSystemTopInset provides 24.dp,
        ) {
            MeloraTheme {
                Box(Modifier.requiredSize(size).consumeWindowInsets(WindowInsets.safeDrawing)) { content() }
            }
        }
    }
}
