package com.leyu.melora.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.IsolatedSettingsRule
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import kotlinx.coroutines.flow.MutableStateFlow
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BottomNavigationInstrumentedTest {
    @get:Rule(order = 0) val isolatedSettings: TestRule = IsolatedSettingsRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private val viewport = mutableStateOf(DpSize(390.dp, 780.dp))
    private val visible = mutableStateOf(true)
    private val previousAppearance = MeloraAppearance.mode
    private val settingsContext = BottomNavigationSettingsContext(
        InstrumentationRegistry.getInstrumentation().targetContext,
    )

    @Before fun loadTestSettings() {
        MeloraSettings.init(settingsContext)
    }

    @After fun disposeAppAndSettings() {
        compose.runOnIdle {
            visible.value = false
            MeloraAppearance.mode = previousAppearance
        }
        compose.waitForIdle()
        settingsContext.cleanup()
    }

    @Test fun bottomNavigationIsOptInAndAppliesWhileTheAppIsOpen() {
        val bottom = compose.onNodeWithTag("main-bottom-navigation")
        val drawerButton = compose.onNodeWithContentDescription("打开侧栏")
        val localSearch = compose.onNodeWithContentDescription("搜索本地歌曲")

        assertFalse(MeloraSettings.useBottomNavigation.value)
        showApp()
        compose.awaitStable(drawerButton)
        bottom.assertDoesNotExist()
        drawerButton.performClick()
        compose.awaitStable(compose.onNodeWithText("乐屿 Melora"))
        compose.onNodeWithTag("main-navigation-item-5").assertIsSelected()

        compose.runOnIdle { MeloraSettings.updateUseBottomNavigation(true) }
        compose.awaitStable(bottom)
        item(5).assertIsSelected()
        localSearch.assertIsDisplayed()
        drawerButton.assertDoesNotExist()

        compose.runOnIdle { MeloraSettings.updateUseBottomNavigation(false) }
        compose.awaitStable(drawerButton)
        bottom.assertDoesNotExist()
        localSearch.assertIsDisplayed()
    }

    @Test fun portraitShowsFiveDestinationsAndKeepsTheSelectionAcrossWindowSizes() {
        val destinations = listOf(2 to "发现", 1 to "排行", 4 to "听书", 5 to "本地", 6 to "我的")
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        compose.awaitStable("main-bottom-navigation")

        compose.onAllNodes(hasAnyAncestor(hasTestTag("main-bottom-navigation")) and hasClickAction())
            .assertCountEquals(destinations.size)
        for ((tab, label) in destinations) {
            val item = item(tab).assertIsDisplayed().assertHasClickAction().assertTextEquals(label)
            if (tab == 5) item.assertIsSelected() else item.assertIsNotSelected()
        }
        val bounds = compose.boundsInSameFrame(*destinations.map { item(it.first) }.toTypedArray())
        assertTrue("五个导航项应按约定次序排列", bounds.zipWithNext().all { (a, b) -> a.right <= b.left })

        item(6).performTouchInput { click() }
        item(6).assertIsSelected()

        compose.runOnIdle { viewport.value = DpSize(780.dp, 390.dp) }
        compose.awaitStable(compose.onNodeWithContentDescription("打开侧栏"))
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()

        compose.runOnIdle { viewport.value = DpSize(1280.dp, 800.dp) }
        compose.awaitStable("main-navigation-drawer")
        compose.onNodeWithTag("main-navigation-item-6").assertIsSelected()
        compose.onNodeWithTag("main-navigation-exit").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()

        compose.runOnIdle { viewport.value = DpSize(800.dp, 1280.dp) }
        compose.awaitStable("main-bottom-navigation")
        item(6).assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("main-navigation-drawer").assertDoesNotExist()
        assertTrue(MeloraSettings.useBottomNavigation.value)
    }

    @Test fun phonePortraitTitlesKeepAlignedAtEachNavigationLevel() {
        val contentTag = "main-navigation-content"
        val content = compose.onNodeWithTag(contentTag)
        val pageHeading = hasAnyAncestor(hasTestTag(contentTag)) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

        fun checkTitle(label: String, size: TextUnit, navigationLabel: String? = null): Float {
            val title = compose.onNode(pageHeading and hasText(label), useUnmergedTree = true)
            compose.awaitStable(title)
            val layouts = mutableListOf<TextLayoutResult>()
            title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            assertEquals("$label 标题字号", size, layout.layoutInput.style.fontSize)
            assertEquals("$label 标题字重", FontWeight.Medium, layout.layoutInput.style.fontWeight)
            assertFalse("$label 标题应完整显示", layout.isLineEllipsized(0))

            val density = layout.layoutInput.density.density
            val (page, heading) = compose.boundsInSameFrame(content, title)
            val expectedStart = if (navigationLabel == null) 16f else 56f
            assertEquals("$label 标题左缘", expectedStart * density, heading.left - page.left, 1f)
            if (navigationLabel != null) {
                val navigation = compose.onNodeWithContentDescription(navigationLabel)
                    .assertIsDisplayed().assertHasClickAction().assertTouchHeightIsEqualTo(48.dp)
                val (titleBounds, button) = compose.boundsInSameFrame(title, navigation)
                assertEquals("$label 标题与导航按钮的中线", titleBounds.center.y, button.center.y, 1f)
            }
            return heading.center.y
        }

        showApp()
        val center = checkTitle("本地歌曲", 19.sp, "打开侧栏")
        compose.runOnIdle { MeloraSettings.updateUseBottomNavigation(true) }
        compose.awaitStable("main-bottom-navigation")
        assertEquals(center, checkTitle("本地歌曲", 19.sp), 1f)

        item(2).performClick()
        assertEquals(center, checkTitle("发现", 19.sp), 1f)
        compose.onNodeWithContentDescription("搜索").performClick()
        assertEquals(center, checkTitle("搜索", 18.sp, "返回发现"), 1f)
        compose.onNodeWithContentDescription("返回发现").performClick()

        item(6).performClick()
        assertEquals(center, checkTitle("我的列表", 19.sp), 1f)
        compose.onNodeWithContentDescription("设置").performClick()
        assertEquals(center, checkTitle("设置", 18.sp, "返回我的"), 1f)
        compose.onNodeWithText("基本设置").performClick()
        assertEquals(center, checkTitle("基本设置", 18.sp, "返回"), 1f)
    }

    @Test fun landscapeSidebarsRespectExitPreferenceEvenWithBottomNavigationEnabled() {
        val exit = compose.onNodeWithTag("main-navigation-exit")
        MeloraSettings.updateShowExit(true)
        showBottomNavigation()
        exit.assertDoesNotExist()

        // 横屏抽屉在高度足够时固定退出入口，短窗口才需要滚动。
        compose.runOnIdle { viewport.value = DpSize(780.dp, 390.dp) }
        val open = compose.onNodeWithContentDescription("打开侧栏")
        compose.awaitStable(open)
        open.performClick()
        compose.awaitStable(compose.onNodeWithText("乐屿 Melora"))
        if (!exit.isDisplayed()) exit.performScrollTo()
        compose.awaitStable(exit)
        exit.assertTextEquals("退出乐屿").assertHasClickAction()

        compose.runOnIdle {
            MeloraSettings.themeMode.value = ThemeMode.Dark
            viewport.value = DpSize(900.dp, 540.dp)
        }
        compose.awaitStable("main-navigation-drawer")
        exit.performScrollTo()
        compose.awaitStable(exit)
        compose.runOnIdle { MeloraSettings.updateShowExit(false) }
        exit.assertDoesNotExist()

        compose.runOnIdle {
            MeloraSettings.reloadAfterRestore()
            MeloraSettings.eInkMode.value = true
            viewport.value = DpSize(1280.dp, 800.dp)
        }
        compose.awaitStable("main-navigation-drawer")
        exit.assertDoesNotExist()
        compose.runOnIdle { MeloraSettings.updateShowExit(true) }
        compose.awaitStable(exit)
        compose.runOnIdle { viewport.value = DpSize(390.dp, 780.dp) }
        compose.awaitStable("main-bottom-navigation")
        exit.assertDoesNotExist()
        assertTrue(MeloraSettings.showExitButton.value)
    }

    @Test fun discoverySearchAndLibrarySettingsReturnToTheirTabs() {
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        compose.awaitStable("main-bottom-navigation")

        // 只校验入口和页面骨架，搜索或推荐结果无需联网即可验证。
        item(2).performTouchInput { click() }
        val search = compose.onNodeWithContentDescription("搜索")
        compose.awaitStable(search)
        // 切到横屏后仅侧栏提供搜索，即使底栏偏好仍为开启状态。
        compose.runOnIdle { viewport.value = DpSize(1280.dp, 800.dp) }
        compose.awaitStable("discover-shortcut-bar")
        search.assertDoesNotExist()
        compose.runOnIdle { viewport.value = DpSize(800.dp, 1120.dp) }
        compose.awaitStable("main-bottom-navigation")
        compose.awaitStable(search)
        search.performClick()
        val backToDiscovery = compose.onNodeWithContentDescription("返回发现")
        compose.awaitStable(backToDiscovery)
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        backToDiscovery.performClick()
        compose.awaitStable(search)
        compose.runOnIdle { viewport.value = DpSize(390.dp, 780.dp) }
        compose.awaitStable(search)
        item(2).assertIsSelected()

        item(6).performTouchInput { click() }
        val settings = compose.onNodeWithContentDescription("设置")
        compose.awaitStable(settings)
        compose.onNodeWithText("退出乐屿").assertDoesNotExist()
        val (title, button) = compose.boundsInSameFrame(compose.onNodeWithText("我的列表"), settings)
        assertTrue("设置入口应在我的标题栏右侧", title.right <= button.left && title.center.y in button.top..button.bottom)
        settings.performClick()
        val backToLibrary = compose.onNodeWithContentDescription("返回我的")
        compose.awaitStable(backToLibrary)
        compose.onNodeWithText("基本设置").assertIsDisplayed()
        backToLibrary.performClick()
        compose.awaitStable(settings)
        item(6).assertIsSelected()

        settings.performClick()
        compose.awaitStable(backToLibrary)
        Espresso.pressBack()
        compose.awaitStable(settings)
        item(6).assertIsSelected()
    }

    @Test fun discoverySearchToolbarBackSurvivesCompactLandscape() {
        showBottomNavigation()
        item(2).performClick()
        val search = compose.onNodeWithContentDescription("搜索")
        val back = compose.onNodeWithContentDescription("返回发现")
        compose.awaitStable(search)
        search.performClick()
        compose.awaitStable(back)

        compose.runOnIdle { viewport.value = DpSize(780.dp, 390.dp) }
        compose.awaitStable(back)
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()
        back.performClick()
        val cards = compose.awaitStable("discover-top-cards")
        val shortcut = compose.onNodeWithTag("discover-private-mix")
        assertTrue(compose.awaitStable(shortcut).bottom <= cards.top)
        shortcut.assertIsDisplayed().assertHasClickAction()
        compose.onNode(hasTestTag("discover-private-mix") and hasAnyAncestor(hasTestTag("discover-shortcut-bar")))
            .assertIsDisplayed()
        back.assertDoesNotExist()
    }

    @Test fun librarySettingsSystemBackSurvivesExpandedLandscape() {
        showBottomNavigation()
        item(6).performClick()
        val settings = compose.onNodeWithContentDescription("设置")
        val back = compose.onNodeWithContentDescription("返回我的")
        compose.awaitStable(settings)
        settings.performClick()
        compose.awaitStable(back)

        compose.runOnIdle { viewport.value = DpSize(1280.dp, 800.dp) }
        compose.awaitStable("main-navigation-drawer")
        compose.awaitStable(back)
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()
        Espresso.pressBack()
        compose.awaitStable("library-shortcuts")
        compose.onNodeWithTag("main-navigation-item-6").assertIsSelected()
        back.assertDoesNotExist()

        compose.onNodeWithTag("main-navigation-item-7").performScrollTo().performClick()
        compose.awaitStable("settings-tabs")
        back.assertDoesNotExist()
    }

    @Test fun titleActionsSlideBothWaysWithoutMovingNavigation() {
        org.junit.Assume.assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        val nav = compose.onNodeWithTag("main-bottom-navigation")
        val dock = compose.awaitStable(nav)
        fun checkTransition(tab: Int, action: String, back: String) {
            item(tab).performClick()
            val enter = compose.onNodeWithContentDescription(action)
            val exit = compose.onNodeWithContentDescription(back)
            val original = compose.awaitStable(enter)
            compose.mainClock.autoAdvance = false
            try {
                enter.performClick()
                compose.mainClock.advanceTimeBy(112)
                val (incoming, duringEnter) = compose.boundsInSameFrame(exit, nav)
                compose.mainClock.advanceTimeBy(360)
                val front = compose.boundsInSameFrame(exit).single()
                assertTrue("$action 应从右侧进入", incoming.left > front.left && incoming.right <= dock.right)
                assertEquals(dock, duringEnter)

                exit.performClick()
                compose.mainClock.advanceTimeBy(176)
                val (returning, duringReturn) = compose.boundsInSameFrame(enter, nav)
                assertTrue("$action 返回时底页应向右归位", returning.right in 1f..(original.right - 1f))
                assertEquals(dock, duringReturn)
                compose.mainClock.advanceTimeBy(360)
                assertEquals(original, compose.boundsInSameFrame(enter).single())
                item(tab).assertIsSelected()
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
        checkTransition(2, "搜索", "返回发现")
        checkTransition(6, "设置", "返回我的")
    }

    @Test fun bottomTabFadeKeepsThePageAndDockInPlaceFromTheFirstFrame() {
        org.junit.Assume.assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        val playback = playbackState()
        val previous = playback.value
        val track = UiTrack("nav-fade", "播放中的歌曲", "歌手", "专辑")
        try {
            playback.value = PlayerUiState(ready = true, current = track, queue = listOf(track), currentIndex = 0)
            showBottomNavigation()
            val dock = arrayOf(
                compose.onNodeWithTag("main-bottom-navigation"),
                compose.onNodeWithTag("player-mini-track"),
                compose.onNodeWithTag("player-mini-cover", useUnmergedTree = true),
            )
            val title = compose.onNodeWithText("我的列表")
            val shortcuts = compose.onNodeWithTag("library-shortcuts")
            val dockBefore = compose.boundsInSameFrame(*dock)
            compose.mainClock.autoAdvance = false
            try {
                item(6).performSemanticsAction(SemanticsActions.OnClick)
                compose.mainClock.advanceTimeByFrame()
                val first = compose.boundsInSameFrame(title, shortcuts, *dock)
                compose.mainClock.advanceTimeBy(64)
                val middle = compose.boundsInSameFrame(title, shortcuts, *dock)
                compose.mainClock.advanceTimeBy(320)
                val settled = compose.boundsInSameFrame(title, shortcuts, *dock)
                assertEquals("淡入首帧的标题和页面位置", settled, first)
                assertEquals("淡入中段的标题和页面位置", settled, middle)
                assertEquals("底栏、播放条和封面的位置应保持一致", dockBefore, settled.drop(2))
                item(6).assertIsSelected()
            } finally {
                compose.mainClock.autoAdvance = true
            }
        } finally {
            compose.runOnIdle { playback.value = previous }
        }
    }

    @Test fun rapidBottomTabTapsKeepOnlyTheLastNewHome() {
        showBottomNavigation()
        item(6).performClick()
        val settings = compose.onNodeWithContentDescription("设置")
        compose.awaitStable(settings)
        settings.performClick()
        val back = compose.onNodeWithContentDescription("返回我的")
        compose.awaitStable(back)

        compose.mainClock.autoAdvance = false
        try {
            for (tab in listOf(5, 2, 6)) {
                item(tab).performSemanticsAction(SemanticsActions.OnClick)
                compose.mainClock.advanceTimeByFrame()
                item(tab).assertIsSelected()
            }
            settings.assertIsDisplayed()
            back.assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.awaitStable("library-shortcuts")
        item(6).assertIsSelected()
        compose.onNodeWithContentDescription("搜索本地歌曲").assertDoesNotExist()
        compose.onNodeWithTag("discover-top-cards").assertDoesNotExist()
        back.assertDoesNotExist()
    }

    @Test fun switchingTabsWhileSettingsIsOpenDiscardsTheChildPage() {
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        compose.awaitStable("main-bottom-navigation")
        item(6).performClick()
        val settings = compose.onNodeWithContentDescription("设置")
        compose.awaitStable(settings)
        settings.performClick()
        val basic = compose.onNodeWithText("基本设置")
        compose.awaitStable(basic)
        basic.performClick()
        compose.awaitStable(compose.onNodeWithText("使用底部导航栏"))
        item(5).performClick()
        compose.awaitStable(compose.onNodeWithContentDescription("搜索本地歌曲"))
        item(6).performClick()
        compose.awaitStable(settings)
        settings.performClick()
        compose.awaitStable(basic)
        compose.onNodeWithContentDescription("返回我的").assertIsDisplayed()
    }

    @Test fun discoveryCatalogSurvivesWindowResizeButClosesWhenSwitchingTabs() {
        showBottomNavigation()
        item(2).performClick()
        val home = compose.onNodeWithTag("discover-top-cards")
        val back = compose.onNodeWithContentDescription("返回发现")
        fun openCatalog(entry: String) {
            compose.awaitStable(home)
            compose.onNode(hasText(entry) and hasAnyAncestor(hasTestTag("discover-top-cards")))
                .performScrollTo().assertIsDisplayed().performClick()
            compose.awaitStable(back)
            item(2).assertIsSelected()
        }

        openCatalog("歌单广场")
        compose.runOnIdle { viewport.value = DpSize(780.dp, 390.dp) }
        compose.awaitStable(back)
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()
        compose.runOnIdle { viewport.value = DpSize(390.dp, 780.dp) }
        compose.awaitStable("main-bottom-navigation")
        back.assertIsDisplayed()

        item(5).performClick()
        item(5).assertIsSelected()
        item(2).performClick()
        compose.awaitStable(home)
        back.assertDoesNotExist()

        openCatalog("官方榜单")
        item(2).performTouchInput { click() }
        val homeTop = compose.awaitStable(home).top
        back.assertDoesNotExist()

        val audiobookShortcut = compose.onNodeWithText("听书广场")
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasTestTag("discover-top-cards")))
            .performScrollToNode(hasText("听书广场"))
        compose.awaitStable(audiobookShortcut)
        audiobookShortcut.performClick()
        compose.awaitStable(back)
        compose.onNode(hasTestTag("book-shortcut-library") and hasClickAction()).performScrollTo().performClick()
        val bookBack = compose.onNodeWithContentDescription("返回听书")
        compose.awaitStable(bookBack)
        item(2).performClick()
        assertEquals(homeTop, compose.awaitStable(home).top, 1f)
        back.assertDoesNotExist()
        bookBack.assertDoesNotExist()
    }

    @Test fun audiobooksReturnToTheHomePageFromLibraryOrSearch() {
        showBottomNavigation()
        item(4).performClick()
        val search = compose.onNodeWithContentDescription("搜索听书")
        val back = compose.onNodeWithContentDescription("返回听书")
        compose.awaitStable(search)
        compose.onNode(hasTestTag("book-shortcut-library") and hasClickAction()).performScrollTo().performClick()
        compose.awaitStable(back)

        item(5).performClick()
        item(4).performClick()
        compose.awaitStable(search)
        back.assertDoesNotExist()
        item(4).assertIsSelected()

        search.performClick()
        compose.awaitStable(back)
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        item(4).performTouchInput { click() }
        compose.awaitStable(search)
        back.assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun localSearchHintNeverReversesWhenKeyboardOvertakesTheDock() {
        val playback = playbackState()
        val previous = playback.value
        val song = UiTrack("ime-layout", "测试", "歌手", "")
        try {
            playback.value = PlayerUiState(ready = true)
            MeloraSettings.updateUseBottomNavigation(false)
            showApp()
            val search = compose.onNodeWithContentDescription("搜索本地歌曲")
            compose.awaitStable(search)
            search.performClick()
            val hint = compose.onNodeWithText("输入关键词搜索本地歌曲")
            val body = compose.onNodeWithTag("main-navigation-content")
            compose.awaitStable(hint)
            val view = (body.fetchSemanticsNode().root as ViewRootForTest).view
            val nav = WindowInsetsCompat.Type.navigationBars()
            val ime = WindowInsetsCompat.Type.ime()
            val navHeight = 32
            fun frame(height: Int, visible: Boolean): List<Rect> {
                compose.runOnIdle {
                    val insets = WindowInsetsCompat.Builder()
                        .setInsets(nav, Insets.of(0, 0, 0, navHeight)).setVisible(nav, true)
                        .setInsets(ime, Insets.of(0, 0, 0, height)).setVisible(ime, visible)
                        .build()
                    ViewCompat.dispatchApplyWindowInsets(view, insets)
                }
                return compose.boundsInSameFrame(body, hint)
            }

            val screen = frame(0, false).first().bottom + navHeight
            for (bottomMode in listOf(false, true)) {
                compose.runOnIdle {
                    MeloraSettings.updateUseBottomNavigation(bottomMode)
                    playback.value = PlayerUiState(ready = true, current = song, queue = listOf(song), currentIndex = 0)
                }
                compose.awaitStable(hint)
                val (page, prompt) = frame(0, false)
                val dock = (screen - page.bottom).toInt()
                assertTrue(dock > navHeight)
                // IME 可见标志可能先于首帧或末帧变更。按实际高度接管，收起应原路返回。
                for (height in listOf(0, dock / 2, dock, dock + 40, dock + 120, dock + 40, dock / 2, 0)) {
                    val (content, label) = frame(height, true)
                    val lift = (height - dock).coerceAtLeast(0)
                    assertEquals("底栏=$bottomMode 键盘=$height", page.bottom - lift, content.bottom, 1f)
                    assertEquals("搜索提示应跟随可见区域居中", prompt.top - lift / 2f, label.top, 1f)
                }
                assertEquals(prompt, frame(0, false).last())
            }
        } finally {
            compose.runOnIdle { playback.value = previous }
        }
    }

    @Test fun localSearchClosesOnSwitchAndReselect() {
        showBottomNavigation()
        val search = compose.onNodeWithContentDescription("搜索本地歌曲")
        val input = compose.onNode(hasSetTextAction())
        compose.awaitStable(search)
        search.performClick()
        compose.awaitStable(input)
        item(6).performClick()
        item(5).performClick()
        compose.awaitStable(search)
        input.assertDoesNotExist()

        search.performClick()
        compose.awaitStable(input)
        item(5).performClick()
        compose.awaitStable(search)
        input.assertDoesNotExist()
    }

    @Test fun reselectLeaderboardClosesBoardDetail() {
        val old = OnlineCache.peek<List<BoardItem>>("boards.kw")
        val id = "nav-${System.nanoTime()}"
        val board = BoardItem(id = id, name = "回归测试榜", bangid = id)
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("name", "测试歌曲"))
        val page = SongPage(listOf(song), total = 1, page = 1, allPage = 1)
        try {
            MeloraSettings.leaderboardPlatform.value = "kw"
            MeloraSettings.eInkMode.value = true
            OnlineCache.put("boards.kw", listOf(board))
            OnlineCache.put("boardSongsPage.kw.$id", page)
            showBottomNavigation()
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            item(1).performClick()
            val entry = compose.onNode(hasText(board.name) and hasClickAction())
            compose.awaitStable(entry)
            // 封面右下角有独立播放热区，明确执行榜单入口自身的点击动作。
            entry.performSemanticsAction(SemanticsActions.OnClick)
            val back = compose.onNodeWithContentDescription("返回")
            compose.awaitStable(back)
            item(1).performClick()
            compose.awaitStable(entry)
            back.assertDoesNotExist()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            OnlineCache.clear("boardSongsPage.kw.$id")
            if (old == null) OnlineCache.clear("boards.kw") else OnlineCache.put("boards.kw", old)
        }
    }

    @Test fun librarySwitchAndReselectCloseThePlaylistStack() {
        val playlist = UserLibrary.UserPlaylist("bottom-nav-fixture", "测试自建歌单", emptyList())
        val previousPlaylists = UserLibrary.playlists.value
        UserLibrary.playlists.value = listOf(playlist)
        try {
            MeloraSettings.themeMode.value = ThemeMode.Dark
            showBottomNavigation()
            compose.waitUntil(5_000) { MeloraAppearance.isDark }
            item(6).performClick()
            val home = compose.onNodeWithTag("library-shortcuts")
            val playlistRow = compose.onNode(hasText(playlist.name) and hasClickAction())
            val importAction = compose.onNodeWithContentDescription(settingsContext.getString(R.string.playlist_import_action))
            val detail = compose.onNodeWithText("歌单还是空的", substring = true)
            fun openPlaylists() {
                compose.awaitStable(home)
                compose.onNode(hasText("自建歌单") and hasAnyAncestor(hasTestTag("library-shortcuts"))).performClick()
                compose.awaitStable(importAction)
            }

            openPlaylists()
            playlistRow.performClick()
            compose.awaitStable(detail)
            item(5).performClick()
            item(6).performClick()
            compose.awaitStable(home)
            detail.assertDoesNotExist()
            importAction.assertDoesNotExist()

            openPlaylists()
            item(6).performTouchInput { click() }
            compose.awaitStable(home)
            importAction.assertDoesNotExist()
        } finally {
            compose.runOnIdle { UserLibrary.playlists.value = previousPlaylists }
        }
    }

    @Test fun libraryTabStartsAtTopOnSwitchAndOnlyAnimatesReselectOnHome() {
        val previousPlaylists = UserLibrary.playlists.value
        val previousFavorites = UserLibrary.favoritePlaylists.value
        UserLibrary.playlists.value = List(3) { index ->
            UserLibrary.UserPlaylist("bottom-nav-playlist-$index", "自建歌单 ${index + 1}", emptyList())
        }
        UserLibrary.favoritePlaylists.value = listOf("playlist", "book").flatMap { kind ->
            List(3) { index ->
                OnlinePlaylist(JSONObject().put("id", "$kind-bottom-nav-$index").put("source", "kw")
                    .put("name", "测试收藏 $kind ${index + 1}").put("kind", kind).put("author", "测试作者"))
            }
        }
        try {
            viewport.value = DpSize(390.dp, 540.dp)
            showBottomNavigation()
            item(6).performClick()
            val shortcuts = compose.onNodeWithTag("library-shortcuts")
            val savedBook = compose.onNodeWithText("测试收藏 book 1")
            val initial = compose.awaitStable(shortcuts)
            fun scrollBelowShortcuts(): Float {
                savedBook.performScrollTo()
                val top = compose.awaitStable(savedBook).top
                assertFalse(shortcuts.isDisplayed())
                return top
            }

            scrollBelowShortcuts()
            item(5).performClick()
            item(5).assertIsSelected()
            compose.mainClock.autoAdvance = false
            try {
                item(6).performClick()
                compose.mainClock.advanceTimeByFrame()
                item(6).assertIsSelected()
                shortcuts.assertIsDisplayed()
                assertEquals("切回我的首帧应在顶部", initial.top, compose.boundsInSameFrame(shortcuts).single().top, 1f)
            } finally {
                compose.mainClock.autoAdvance = true
            }

            val playlist = compose.onNodeWithText("自建歌单 3")
            val emptyPlaylist = compose.onNodeWithText("歌单还是空的", substring = true)
            val playlistTop = compose.awaitStable(playlist).top
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
            val scrolledPlaylistTop = compose.awaitStable(playlist.performScrollTo()).top
            assertTrue(scrolledPlaylistTop < playlistTop)
            playlist.performClick()
            compose.awaitStable(emptyPlaylist)
            compose.onNodeWithContentDescription("返回").performClick()
            assertEquals(scrolledPlaylistTop, compose.awaitStable(playlist).top, 1f)

            playlist.performClick()
            compose.awaitStable(emptyPlaylist)
            item(6).performClick()
            assertEquals(initial.top, compose.awaitStable(shortcuts).top, 1f)
            emptyPlaylist.assertDoesNotExist()

            val beforeReselect = scrollBelowShortcuts()
            compose.mainClock.autoAdvance = false
            try {
                item(6).performClick()
                compose.mainClock.advanceTimeByFrame()
                assertEquals("首页回顶应从当前位置开始", beforeReselect, compose.boundsInSameFrame(savedBook).single().top, 1f)
            } finally {
                compose.mainClock.autoAdvance = true
            }
            assertEquals(initial.top, compose.awaitStable(shortcuts).top, 1f)
        } finally {
            compose.runOnIdle {
                UserLibrary.playlists.value = previousPlaylists
                UserLibrary.favoritePlaylists.value = previousFavorites
            }
        }
    }

    @Test fun switchingFromBottomSettingsToLibraryOnlyClosesTheDrawer() {
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        compose.awaitStable("main-bottom-navigation")
        item(6).performClick()
        val settings = compose.onNodeWithContentDescription("设置")
        compose.awaitStable(settings)
        settings.performClick()
        val basic = compose.onNodeWithText("基本设置")
        compose.awaitStable(basic)
        basic.performClick()
        val toggle = compose.onNodeWithContentDescription("使用底部导航栏")
        compose.awaitStable(toggle)
        toggle.performClick()
        compose.awaitStable(toggle)
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()

        val content = compose.onNodeWithTag("main-navigation-content")
        val library = compose.onNodeWithTag("main-navigation-item-6")
        content.performTouchInput { swipeRight() }
        compose.awaitStable(library)
        compose.onNodeWithTag("main-navigation-item-7").assertIsSelected()
        compose.mainClock.autoAdvance = false
        try {
            library.performClick()
            // 在抽屉收回途中检查，等待动画结束会漏掉设置页向右滑出的第二层转场。
            compose.mainClock.advanceTimeBy(96)
            compose.onNodeWithContentDescription("使用底部导航栏", useUnmergedTree = true).assertDoesNotExist()
            library.assertIsSelected()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.awaitStable(compose.onNodeWithContentDescription("打开侧栏"))
        compose.waitUntil(5_000) { !compose.onNodeWithText("乐屿 Melora").isDisplayed() }
    }

    @Test fun raisedCoverKeepsItsSlotAcrossTracksAndFullscreenPlayback() {
        val playback = playbackState()
        val previous = playback.value
        val first = UiTrack("dock-first", "凌晨四点的海岸线", "The Tides", "日落收藏家")
        val second = UiTrack("dock-next", "下一首", "歌手", "")
        try {
            MeloraSettings.updateUseBottomNavigation(true)
            playback.value = PlayerUiState(
                ready = true, current = first, queue = listOf(first, second), currentIndex = 0,
                positionMs = 60_000, durationMs = 180_000,
            )
            showApp()
            val cover = compose.onNodeWithTag("player-mini-cover", useUnmergedTree = true)
            val body = compose.onNodeWithTag("main-navigation-content")
            val nav = compose.onNodeWithTag("main-bottom-navigation")
            val mini = compose.onNodeWithTag("player-mini-track")
            compose.awaitStable(cover)
            val initial = compose.boundsInSameFrame(body, cover, mini, nav)
            val (page, art, info, bottom) = initial
            assertEquals("仅封面上探的 8dp 与内容重叠", 8f / 54f, (page.bottom - art.top) / art.height, 0.02f)
            assertEquals("内容应贴到播放条可见上沿", 1f, (bottom.top - page.bottom) / art.height, 0.02f)
            assertTrue("封面顶部也应能点击", info.top <= art.top)
            assertEquals(8f / 54f, (bottom.top - art.bottom) / art.height, 0.02f)
            compose.runOnIdle {
                playback.value = playback.value.copy(current = second, currentIndex = 1, positionMs = 0, durationMs = 0)
            }
            compose.awaitStable(cover)
            assertEquals(initial, compose.boundsInSameFrame(body, cover, mini, nav))
            mini.performTouchInput { click(androidx.compose.ui.geometry.Offset(art.width / 2, art.height / 10)) }
            compose.awaitStable("player-heading")
            item(5).assertDoesNotExist()
            Espresso.pressBack()
            compose.awaitStable(nav)
            assertEquals(initial, compose.boundsInSameFrame(body, cover, mini, nav))
            compose.runOnIdle { playback.value = PlayerUiState(ready = true) }
            compose.awaitStable(nav)
            mini.assertDoesNotExist()
            assertEquals(bottom.top, compose.boundsInSameFrame(body, nav).first().bottom, 1f)
        } finally {
            compose.runOnIdle { playback.value = previous }
        }
    }

    private fun item(tab: Int) = compose.onNodeWithTag("bottom-navigation-item-$tab")

    @Suppress("UNCHECKED_CAST")
    private fun playbackState(): MutableStateFlow<PlayerUiState> =
        PlaybackController::class.java.getDeclaredField("_state").apply {
            isAccessible = true
        }.get(null) as MutableStateFlow<PlayerUiState>

    private fun showBottomNavigation() {
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        compose.awaitStable("main-bottom-navigation")
    }

    private fun showApp() {
        compose.setContent {
            if (visible.value) NavigationHost()
        }
    }

    @Composable
    private fun NavigationHost() {
        val host = LocalWindowInfo.current
        val size = viewport.value
        val density = Density(
            minOf(host.containerSize.width / size.width.value, host.containerSize.height / size.height.value),
        )
        val window = remember(host, size, density) {
            object : WindowInfo by host {
                override val containerSize = with(density) {
                    IntSize(size.width.roundToPx(), size.height.roundToPx())
                }
            }
        }
        CompositionLocalProvider(LocalWindowInfo provides window, LocalDensity provides density) {
            MeloraTheme { SongListStateProvider { MeloraApp(Modifier.size(size), initialTab = 5) } }
        }
    }

    /** 通过真实设置入口初始化，同时使用本用例专属的偏好文件。 */
    private class BottomNavigationSettingsContext(base: Context) : ContextWrapper(base) {
        private val prefix = "bottom-navigation-tests.${UUID.randomUUID()}."
        private val files = mutableMapOf<String, SharedPreferences>()

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val testName = prefix + name
            return files.getOrPut(testName) { super.getSharedPreferences(testName, mode) }
        }

        fun cleanup() {
            for ((name, prefs) in files) {
                check(prefs.edit().commit())
                super.deleteSharedPreferences(name)
            }
        }
    }
}
