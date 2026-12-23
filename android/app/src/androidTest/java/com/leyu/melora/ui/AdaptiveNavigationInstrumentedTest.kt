package com.leyu.melora.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.sdk.OnlineSong
import kotlinx.coroutines.flow.MutableStateFlow
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.LocalChromeStartBleed
import com.leyu.melora.ui.common.LocalPaneNavigation
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class AdaptiveNavigationInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val landscape = DpSize(1280.dp, 800.dp)
    private val portrait = DpSize(800.dp, 1280.dp)
    private val viewport = mutableStateOf(landscape)
    private val previousAutoPlay = MeloraSettings.autoPlayOnStart.value
    private val previousExit = MeloraSettings.showExitButton.value

    @After fun restoreSettings() {
        MeloraSettings.autoPlayOnStart.value = previousAutoPlay
        MeloraSettings.showExitButton.value = previousExit
    }

    // 同一测试宿主里真实改变窗口比例和内容约束，不依赖设备当前的横竖方向。
    @Composable
    private fun NavigationHost() {
        val host = LocalWindowInfo.current
        val size = viewport.value
        val density = Density(
            minOf(host.containerSize.width / size.width.value, host.containerSize.height / size.height.value),
            1f,
        )
        val window = remember(host, size, density) {
            object : WindowInfo by host {
                override val containerSize = with(density) { IntSize(size.width.roundToPx(), size.height.roundToPx()) }
            }
        }
        CompositionLocalProvider(LocalWindowInfo provides window, LocalDensity provides density) {
            MeloraTheme { SongListStateProvider { MeloraApp(Modifier.size(size), initialTab = 5) } }
        }
    }

    private fun showApp() {
        MeloraSettings.autoPlayOnStart.value = false
        compose.setContent { NavigationHost() }
        compose.awaitStable("main-navigation-content")
    }

    @Test fun startupUiDoesNotSelectRecentsBeforeTheControllerRestores() {
        // 仅替换测试进程中的状态，不连接播放服务、不读取正式应用的数据。
        @Suppress("UNCHECKED_CAST")
        val playback = PlaybackController::class.java.getDeclaredField("_state").apply {
            isAccessible = true
        }.get(null) as MutableStateFlow<PlayerUiState>
        val previousPlayback = playback.value
        val pendingField = PlaybackController::class.java.getDeclaredField("pendingPlayback").apply { isAccessible = true }
        val previousPending = pendingField.get(null)
        val previousRecents = UserLibrary.recents.value
        val previousDesktop = MeloraSettings.showDesktopLyrics.value
        val autoStart = mutableStateOf(false)
        val visible = mutableStateOf(true)
        try {
            playback.value = PlayerUiState()
            UserLibrary.recents.value = listOf(OnlineSong(JSONObject()
                .put("source", "kw").put("songmid", "startup-recent").put("name", "最近播放")))
            MeloraSettings.showDesktopLyrics.value = false
            MeloraSettings.autoPlayOnStart.value = false
            compose.setContent {
                if (visible.value) key(autoStart.value) {
                    MeloraTheme { SongListStateProvider { MeloraApp(initialTab = 7) } }
                }
            }
            compose.waitForIdle()
            val regularSubscribers = playback.subscriptionCount.value
            compose.runOnIdle {
                MeloraSettings.autoPlayOnStart.value = true
                autoStart.value = true
            }
            compose.waitForIdle()
            // 自动恢复由控制器的真实连接结果驱动，重建 UI 不能新增等待或待播意图。
            assertEquals(regularSubscribers, playback.subscriptionCount.value)
            assertSame(previousPending, pendingField.get(null))
            assertTrue(PlaybackController.state.value.queue.isEmpty())
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            playback.value = previousPlayback
            UserLibrary.recents.value = previousRecents
            MeloraSettings.showDesktopLyrics.value = previousDesktop
        }
    }

    @Test fun fullAppPlayerBackKeepsRootPageAndNavigationAcrossRepeatedExpansions() {
        @Suppress("UNCHECKED_CAST")
        val playback = PlaybackController::class.java.getDeclaredField("_state").apply {
            isAccessible = true
        }.get(null) as MutableStateFlow<PlayerUiState>
        val previousPlayback = playback.value
        val previousRecents = UserLibrary.recents.value
        val previousAutoPlay = MeloraSettings.autoPlayOnStart.value
        val previousDesktopLyrics = MeloraSettings.showDesktopLyrics.value
        val visible = mutableStateOf(true)
        val track = UiTrack("adaptive-navigation-regression", "导航回归歌曲", "测试歌手", "测试专辑")

        try {
            playback.value = PlayerUiState(
                ready = true,
                current = track,
                queue = listOf(track),
                currentIndex = 0,
                playing = false,
                durationMs = 180_000,
            )
            UserLibrary.recents.value = emptyList()
            MeloraSettings.autoPlayOnStart.value = false
            MeloraSettings.showDesktopLyrics.value = false
            compose.setContent {
                if (visible.value) NavigationHost()
            }
            compose.awaitStable("main-navigation-content")
            compose.onNodeWithText("乐屿 Melora").assertIsDisplayed()
            compose.onNodeWithText("沉浸式音乐 & 听书").assertIsDisplayed()
            compose.onNodeWithTag("main-navigation-item-5").assertIsSelected()

            compose.runOnIdle { viewport.value = portrait }
            compose.awaitStable(compose.onNodeWithContentDescription("打开侧栏"))
            val content = compose.onNodeWithTag("main-navigation-content")
            val bar = compose.onNodeWithTag("player-mini-bar", useUnmergedTree = true)
            compose.awaitStable(bar)
            val (body, player) = compose.boundsInSameFrame(content, bar)
            assertEquals("竖屏收起侧栏后应给大屏播放条留足空间", player.top, body.bottom, 1f)
            assertEquals("内容应与全宽底栏对齐", player.width, body.width, 1f)
            compose.runOnIdle { viewport.value = landscape }
            compose.awaitStable("main-navigation-drawer")
            assertSame(track, playback.value.current)

            repeat(2) {
                val mini = compose.onAllNodesWithText(track.title, substring = true).onLast()
                compose.awaitStable(mini)
                mini.performClick()
                compose.awaitStable("player-heading")

                Espresso.pressBack()
                compose.awaitStable(mini)
                compose.onNodeWithTag("main-navigation-content").assertIsDisplayed()
                compose.onNodeWithText("乐屿 Melora").assertIsDisplayed()
                compose.onNodeWithTag("main-navigation-item-5").assertIsSelected()
            }

            compose.onNodeWithTag("main-navigation-item-7").performScrollTo().performClick()
            compose.onNodeWithTag("main-navigation-item-7").assertIsSelected()
            compose.onNodeWithTag("main-navigation-item-5").performScrollTo().performClick()
            compose.onNodeWithTag("main-navigation-item-5").assertIsSelected()
            compose.onNodeWithText("乐屿 Melora").assertIsDisplayed()
        } finally {
            try {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            } finally {
                playback.value = previousPlayback
                UserLibrary.recents.value = previousRecents
                MeloraSettings.autoPlayOnStart.value = previousAutoPlay
                MeloraSettings.showDesktopLyrics.value = previousDesktopLyrics
            }
        }
    }

    @Test fun navigationKeepsSelectionAcrossCompactAndExpandedWindows() {
        val drawer = compose.onNodeWithTag("main-navigation-drawer")
        val brand = compose.onNodeWithText("乐屿 Melora")
        val openDrawer = compose.onNodeWithContentDescription("打开侧栏")
        val settings = compose.onNodeWithTag("main-navigation-item-7")
        val basicTab = compose.onNode(hasText("基本") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        val basicEntry = compose.onNodeWithText("基本设置")

        fun awaitExpandedDrawer() {
            compose.awaitStable(drawer)
            drawer.assertIsDisplayed()
            compose.awaitStable(brand)
            compose.onNodeWithText("沉浸式音乐 & 听书").assertIsDisplayed()
            openDrawer.assertDoesNotExist()
        }

        showApp()
        awaitExpandedDrawer()
        settings.performScrollTo()
        compose.awaitStable(settings)
        val local = compose.onNodeWithTag("main-navigation-item-5")
        val before = compose.boundsInSameFrame(local, settings)
        settings.performClick()
        compose.awaitStable(basicTab)
        basicTab.assertIsSelected()
        settings.assertIsSelected()
        local.assertIsNotSelected()
        assertEquals("切换选中项不应移动导航行", before, compose.boundsInSameFrame(local, settings))

        // 平板竖屏释放侧栏，侧滑与返回仍作用于抽屉。
        compose.runOnIdle { viewport.value = portrait }
        compose.awaitStable(openDrawer)
        drawer.assertDoesNotExist()
        compose.onNodeWithTag("main-navigation-content").performTouchInput { swipeRight() }
        compose.awaitStable(brand)
        settings.assertIsSelected()
        Espresso.pressBack()
        compose.waitUntil(5_000) { !brand.isDisplayed() }
        compose.awaitStable(basicTab)
        basicTab.assertIsSelected()

        compose.runOnIdle { viewport.value = DpSize(390.dp, 780.dp) }
        compose.awaitStable(openDrawer)
        drawer.assertDoesNotExist()
        openDrawer.assertIsDisplayed()
        openDrawer.performClick()
        compose.awaitStable(brand)
        compose.onNodeWithText("沉浸式音乐 & 听书").assertIsDisplayed()
        settings.performScrollTo()
        compose.awaitStable(settings)
        settings.assertIsSelected()
        settings.performClick()
        compose.waitUntil(5_000) { !brand.isDisplayed() }
        compose.awaitStable(basicEntry)

        compose.runOnIdle { viewport.value = landscape }
        awaitExpandedDrawer()
        settings.performScrollTo()
        compose.awaitStable(settings)
        settings.assertIsSelected()
        compose.awaitStable(basicTab)
        basicTab.assertIsSelected()
    }

    @Test fun floatingWindowRetainsNavigationAndSplitScreenUsesOneRow() {
        viewport.value = DpSize(960.dp, 600.dp)
        showApp()
        val drawer = compose.onNodeWithTag("main-navigation-drawer")
        val menu = compose.onNodeWithContentDescription("打开侧栏")
        val search = compose.onNodeWithContentDescription("搜索本地歌曲")
        val sort = compose.onNodeWithContentDescription("排序方式")
        val batch = compose.onNodeWithContentDescription("批量管理")
        for (size in listOf(viewport.value, DpSize(792.dp, 410.dp), landscape)) {
            compose.runOnIdle { viewport.value = size }
            if (size.height < 480.dp) {
                compose.awaitStable(menu)
                drawer.assertDoesNotExist()
            } else {
                compose.awaitStable(drawer)
                menu.assertDoesNotExist()
            }
            if (size == landscape) {
                compose.awaitStable("local-song-panel")
                compose.onNode(hasSetTextAction()).assertIsDisplayed()
            } else {
                compose.awaitStable(sort)
                compose.onNodeWithTag("local-song-panel").assertDoesNotExist()
                compose.onNode(hasSetTextAction()).assertDoesNotExist()
                val (first, middle, last) = compose.boundsInSameFrame(search, sort, batch)
                assertEquals(first.center.y, middle.center.y, 1f)
                assertEquals(first.center.y, last.center.y, 1f)
                assertTrue(first.right <= middle.left && middle.right <= last.left)
            }
        }
    }

    @Test fun drawerKeepsItsPositionWhenTheSystemTemporarilyShowsTheStatusBar() {
        val previousHideStatusBar = MeloraSettings.hideStatusBar.value
        val activity = compose.activity
        val window = activity.window
        val statusBars = WindowInsetsCompat.Type.statusBars()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val brand = compose.onNodeWithText("乐屿 Melora")
        val firstItem = compose.onNodeWithTag("main-navigation-item-0")

        fun awaitStatusBar(visible: Boolean) {
            compose.waitUntil(5_000) {
                compose.runOnUiThread {
                    val insets = ViewCompat.getRootWindowInsets(window.decorView)
                    insets != null && insets.isVisible(statusBars) == visible &&
                        (insets.getInsets(statusBars).top > 0) == visible
                }
            }
        }

        try {
            viewport.value = DpSize(390.dp, 780.dp)
            MeloraSettings.hideStatusBar.value = true
            compose.runOnUiThread { activity.enableEdgeToEdge() }
            showApp()
            awaitStatusBar(visible = false)
            compose.onNodeWithContentDescription("打开侧栏").performClick()
            compose.awaitStable(brand)
            firstItem.assertIsDisplayed()
            val initial = compose.boundsInSameFrame(brand, firstItem)

            // 模拟切往最近任务再返回时系统临时显示状态栏，期间用户设置保持隐藏。
            for (visible in listOf(true, false)) {
                compose.runOnUiThread {
                    if (visible) controller.show(statusBars) else controller.hide(statusBars)
                }
                awaitStatusBar(visible)
                compose.awaitStable(brand)
                val current = compose.boundsInSameFrame(brand, firstItem)
                assertEquals("品牌卡片不应随状态栏移动", initial[0].top, current[0].top, 1f)
                assertEquals("导航项不应随状态栏移动", initial[1].top, current[1].top, 1f)
            }
        } finally {
            compose.runOnUiThread {
                MeloraSettings.hideStatusBar.value = previousHideStatusBar
                if (previousHideStatusBar) controller.hide(statusBars) else controller.show(statusBars)
            }
        }
    }

    @Test fun compactDrawerKeepsBrandAndLastItemReachable() {
        viewport.value = DpSize(300.dp, 220.dp)
        MeloraSettings.showExitButton.value = true
        showApp()
        compose.onNodeWithContentDescription("打开侧栏").performClick()
        compose.awaitStable(compose.onNodeWithText("乐屿 Melora"))
        compose.onNodeWithText("沉浸式音乐 & 听书").assertDoesNotExist()
        val settings = compose.onNodeWithTag("main-navigation-item-7")
        val exit = compose.onNodeWithTag("main-navigation-exit")
        exit.performScrollTo()
        compose.awaitStable(exit)
        settings.performScrollTo()
        compose.awaitStable(settings)
        settings.performClick()
        compose.awaitStable(compose.onNodeWithText("基本设置"))
    }

    @Test fun configuredExitActionRemainsReachableInTheDrawer() {
        MeloraSettings.showExitButton.value = true
        showApp()
        compose.onNodeWithTag("main-navigation-exit")
            .assertIsDisplayed().assertTextEquals("退出乐屿").assertHasClickAction()
        compose.runOnIdle { MeloraSettings.showExitButton.value = false }
        compose.onNodeWithTag("main-navigation-exit").assertDoesNotExist()
    }

    @Test fun returningDetailKeepsItsContentUntilExitAndOnlyOpensTheLatestRequest() {
        org.junit.Assume.assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        val target = mutableStateOf<String?>("first")
        val shown = mutableListOf<String>()
        compose.setContent {
            DetailPageHost(target.value, detail = { page ->
                DisposableEffect(page) {
                    shown.add(page)
                    onDispose { }
                }
                Box(Modifier.fillMaxSize().testTag(page))
            }) {}
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            target.value = null
            compose.mainClock.advanceTimeBy(112)
            target.value = "second"
            compose.mainClock.advanceTimeBy(48)
            target.value = "third"
            compose.mainClock.advanceTimeBy(48)
            compose.runOnUiThread { assertEquals(listOf("first"), shown) }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithTag("third").assertIsDisplayed()
            compose.runOnUiThread { assertEquals(listOf("first", "third"), shown) }

            // 返回途中点回同一项，直接折返且不重建页面。
            target.value = null
            compose.mainClock.advanceTimeBy(112)
            target.value = "third"
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithTag("third").assertIsDisplayed()
            compose.runOnUiThread { assertEquals(listOf("first", "third"), shown) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun paneTransitionKeepsBaseStillAndReversesInsideThePane() {
        val target = mutableStateOf<String?>(null)
        compose.setContent {
            CompositionLocalProvider(
                LocalPaneNavigation provides true,
                LocalChromeStartBleed provides 8.dp,
                LocalDensity provides Density(1f),
            ) {
                Box(Modifier.size(280.dp, 80.dp).background(Color.Green).testTag("fixture")) {
                    Box(Modifier.padding(start = 40.dp).fillMaxSize().background(Color.Black)) {
                        DetailPageHost(target.value, detail = {
                            Box(Modifier.fillMaxSize().background(Color.Blue).testTag("detail"))
                        }) {
                            Box(Modifier.size(40.dp, 80.dp).background(Color.Red).testTag("base"))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            fun sampleFrames(count: Int) {
                repeat(count) {
                    compose.mainClock.advanceTimeByFrame()
                    val pixels = compose.onNodeWithTag("fixture").captureToImage().toPixelMap()
                    assertTrue("侧栏留白不能被推页覆盖", pixels[38, 40].green > 0.95f)
                    // 避开详情左缘移动的 24dp，检查底页色块右边缘始终在原位。
                    val inside = pixels[79, 40]
                    assertEquals("底页原地淡出", pixels[64, 40].red, inside.red, 0.02f)
                    assertTrue("底页不能向右移动", pixels[80, 40].red < 0.02f)
                    assertTrue("交接时不能闪空", inside.red + inside.blue >= 0.74f)
                    assertTrue("详情位移不得超过 24dp", pixels[279, 40].blue - pixels[64, 40].blue < 0.02f)
                }
            }
            target.value = "first"
            sampleFrames(7)
            target.value = null
            sampleFrames(3)
            target.value = "second"
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithTag("detail").assertIsDisplayed()
            target.value = null
            sampleFrames(8)
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithTag("detail").assertDoesNotExist()
            compose.onNodeWithTag("base").assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun eInkNavigationItemsUseNeutralColorsInBothDrawerLayouts() {
        val previousTheme = MeloraSettings.themeMode.value
        val previousEInk = MeloraSettings.eInkMode.value
        val search = compose.onNodeWithTag("main-navigation-item-0")
        val local = compose.onNodeWithTag("main-navigation-item-5")
        val exit = compose.onNodeWithTag("main-navigation-exit")

        fun iconColorDifference(item: SemanticsNodeInteraction, drawer: Boolean = true): Float {
            if (item !== exit) item.performScrollTo()
            compose.awaitStable(item)
            val pixels = item.captureToImage().toPixelMap()
            if (drawer) {
                val background = when {
                    item !== local -> MeloraAppearance.card
                    MeloraAppearance.isEInk -> MeloraAppearance.segmentTrack
                    MeloraAppearance.isDark -> MeloraAppearance.tintBlue
                    else -> MeloraAppearance.softFill
                }
                assertEquals("各主题只为选中项显示整行底色", background.toArgb(),
                    pixels[pixels.width * 9 / 10, pixels.height / 2].toArgb())
            }
            // 普通主题只测左侧图标，避免选中标题的品牌色掩盖线稿丢色。墨水屏检查整行。
            val end = when {
                MeloraAppearance.isEInk -> pixels.width
                drawer -> pixels.width * 3 / 10
                else -> minOf(pixels.height, pixels.width)
            }
            var difference = 0f
            for (y in 0 until pixels.height) {
                for (x in 0 until end) {
                    val pixel = pixels[x, y]
                    val brightest = maxOf(pixel.red, pixel.green, pixel.blue)
                    val darkest = minOf(pixel.red, pixel.green, pixel.blue)
                    difference = maxOf(difference, brightest - darkest)
                }
            }
            return difference
        }

        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            MeloraSettings.showExitButton.value = true
            showApp()
            assertTrue("浅色退出图标应保留分类色", iconColorDifference(exit) > 0.20f)
            assertTrue("浅色未选中入口应保留分类色", iconColorDifference(search) > 0.20f)
            assertTrue("浅色选中入口保留分类色", iconColorDifference(local) > 0.20f)
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Dark }
            compose.waitUntil(5_000) { MeloraAppearance.isDark }
            assertTrue("深色选中入口保留分类色", iconColorDifference(local) > 0.20f)
            assertTrue("深色退出图标应保留分类色", iconColorDifference(exit) > 0.20f)
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Light }
            compose.waitUntil(5_000) { !MeloraAppearance.isDark }

            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            local.assertIsSelected()
            assertTrue("常驻侧栏中未选中项应为灰阶", iconColorDifference(search) < 0.02f)
            assertTrue("常驻侧栏中选中项应为灰阶", iconColorDifference(local) < 0.02f)
            assertTrue("常驻侧栏中退出按钮应为灰阶", iconColorDifference(exit) < 0.02f)

            compose.runOnIdle { viewport.value = portrait }
            val openDrawer = compose.onNodeWithContentDescription("打开侧栏")
            compose.awaitStable(openDrawer)
            openDrawer.performClick()
            compose.awaitStable(compose.onNodeWithText("乐屿 Melora"))
            local.assertIsSelected()
            assertTrue("竖屏侧栏中未选中项应为灰阶", iconColorDifference(search) < 0.02f)
            assertTrue("竖屏侧栏中选中项应为灰阶", iconColorDifference(local) < 0.02f)
            assertTrue("竖屏侧栏中退出按钮应为灰阶", iconColorDifference(exit) < 0.02f)

            compose.runOnIdle { MeloraSettings.eInkMode.value = false }
            compose.waitUntil(5_000) { !MeloraAppearance.isEInk }
            assertTrue("退出墨水屏后选中项恢复分类色", iconColorDifference(local) > 0.20f)
            assertTrue("退出墨水屏后未选中项恢复分类色", iconColorDifference(search) > 0.20f)

            // 手机的分类入口保留彩色图标，平板标题栏使用纯文字页签。
            compose.runOnIdle { viewport.value = DpSize(390.dp, 800.dp) }
            compose.awaitStable(compose.onNodeWithText("乐屿 Melora"))
            compose.onNodeWithTag("main-navigation-item-7").performScrollTo().performClick()
            val basic = compose.onNodeWithText("基本设置")
            compose.awaitStable(basic)
            assertTrue("设置首页使用分类色", iconColorDifference(basic, drawer = false) > 0.20f)
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Dark }
            compose.waitUntil(5_000) { MeloraAppearance.isDark }
            assertTrue("深色设置首页使用分类色", iconColorDifference(basic, drawer = false) > 0.20f)
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            assertTrue("墨水屏设置入口应为灰阶", iconColorDifference(basic, drawer = false) < 0.02f)
        } finally {
            MeloraSettings.eInkMode.value = previousEInk
            MeloraSettings.themeMode.value = previousTheme
        }
    }
}
