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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.IsolatedSettingsRule
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import kotlinx.coroutines.flow.MutableStateFlow
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.UUID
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
    private val settingsContext = BottomNavigationSettingsContext(
        InstrumentationRegistry.getInstrumentation().targetContext,
    )

    @Before fun loadTestSettings() {
        MeloraSettings.init(settingsContext)
    }

    @After fun disposeAppAndSettings() {
        compose.runOnIdle { visible.value = false }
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
        compose.onNodeWithTag("main-navigation-exit").assertDoesNotExist()
        compose.onNodeWithTag("main-bottom-navigation").assertDoesNotExist()

        compose.runOnIdle { viewport.value = DpSize(800.dp, 1280.dp) }
        compose.awaitStable("main-bottom-navigation")
        item(6).assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("main-navigation-drawer").assertDoesNotExist()
        assertTrue(MeloraSettings.useBottomNavigation.value)
    }

    @Test fun discoverySearchAndLibrarySettingsReturnToTheirTabs() {
        MeloraSettings.updateUseBottomNavigation(true)
        showApp()
        compose.awaitStable("main-bottom-navigation")

        // 只校验入口和页面骨架，搜索或推荐结果无需联网即可验证。
        item(2).performTouchInput { click() }
        val search = compose.onNodeWithContentDescription("搜索")
        compose.awaitStable(search)
        search.performClick()
        val backToDiscovery = compose.onNodeWithContentDescription("返回发现")
        compose.awaitStable(backToDiscovery)
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        backToDiscovery.performClick()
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
        @Suppress("UNCHECKED_CAST")
        val playback = PlaybackController::class.java.getDeclaredField("_state").apply {
            isAccessible = true
        }.get(null) as MutableStateFlow<PlayerUiState>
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
