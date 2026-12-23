package com.leyu.melora.ui.player

import com.leyu.melora.playback.MeloraSettings
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 实际Compose重排：不依赖设备型号，缩窄与展开共用同一播放状态/Pager。 */
@RunWith(AndroidJUnit4::class)
class TabletPlayerInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val viewport = mutableStateOf(DpSize(1000.dp, 700.dp))
    private val immersive = mutableStateOf(false)
    private val fontScale = mutableStateOf(1f)
    private val position = mutableLongStateOf(45_000)
    private var collapsed = false
    private var queueClosed = false

    private fun showPlayer(queueOpen: Boolean = false) {
        compose.setContent {
            // 固定测试密度，使1000dp视口真实放入手机物理窗口，而不是被size约束压成窄屏。
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale.value)) {
                PlayerAppearanceProvider(dark = true) {
                    val lines = (0..20).map { LyricLine(it * 10_000L, "在平板上听见海风，第 $it 句") }
                    Box(Modifier.fillMaxSize()) {
                        FullPlayerPageContent(
                            miniLyricsEnabled = MeloraSettings.miniLyricsEnabled.collectAsStateWithLifecycle().value,
                            state = PlayerUiState(current = UiTrack("tablet-fixture", "夜航：很长的歌曲标题也不能挤掉播放设备按钮", "测试歌手", "海边的夜晚"),
                                positionMs = position.longValue, durationMs = 210_000),
                            sampledPosition = position,
                            immersive = immersive.value, onImmersiveChange = { immersive.value = it },
                            lyricPosition = position, motionEnabled = false,
                            lyricFrame = rememberLyricFrame(lines, position), lyricLines = lines,
                            onOpenQueue = {}, onCloseQueue = { queueClosed = true },
                            queuePagerState = rememberPagerState(initialPage = if (queueOpen) 1 else 0) { 2 },
                            onArtworkPositioned = {}, artworkAlpha = { 1f },
                            playerArtwork = testPlayerArtwork(),
                            coverStyle = PlayerCoverStyle.Default, artworkRotation = { 0f },
                            detailTarget = null, onDetailChange = {},
                            onPageVisualChanged = {},
                            onCollapse = { collapsed = true },
                            modifier = Modifier.size(viewport.value),
                        )
                    }
                }
            }
        }
        // Compose 空闲不代表原生窗口/Insets 已完成布局，先确认控制区真实可见且几何稳定。
        compose.awaitStable("player-transport")
    }

    @Test fun expandedPlayerHasOneCoverAndOneReadingPaneAndCollapseRemainsReachable() {
        showPlayer()
        compose.onNodeWithTag("player-expanded-layout").assertIsDisplayed()
        compose.onNodeWithContentDescription("播放设备").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        compose.onAllNodesWithTag("player-artwork").assertCountEquals(1)
        val cover = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val reader = compose.onNodeWithTag("player-reading-pane").fetchSemanticsNode().boundsInRoot
        assertTrue(cover.right < reader.left)
        compose.onNodeWithTag("player-full-lyrics").assertIsDisplayed()
        val collapse = compose.onNodeWithTag("player-collapse")
        collapse.assertContentDescriptionEquals("收起播放页").assertHasClickAction()
        val (button, info, heading, title) = compose.boundsInSameFrame(
            collapse, compose.onNodeWithTag("player-page-tab-0"), compose.onNodeWithTag("player-heading"),
            compose.onNodeWithText("夜航", substring = true),
        )
        assertEquals(heading.left, title.left, 1f)
        assertEquals(reader.right, button.right, 1f)
        assertEquals(info.center.y, button.center.y, 1f)
        val infoLabel = compose.onNodeWithText("信息", useUnmergedTree = true)
        assertEquals(button.center.y, infoLabel.fetchSemanticsNode().boundsInRoot.center.y, 1.5f)
        assertTrue(info.right < button.left && button.width >= 48f && button.height >= 48f)
        collapse.performTouchInput { click() }
        assertTrue(collapsed)
    }

    @Test fun expandedQueueKeepsSeparateQueueAndPlayerCollapseTargets() {
        showPlayer(queueOpen = true)
        val collapse = compose.onNodeWithTag("player-collapse")
        val closeQueue = compose.onNodeWithText("收起播放队列")
        compose.awaitStable(closeQueue)
        val (button, queue) = compose.boundsInSameFrame(collapse, closeQueue)
        assertTrue(queue.right <= button.left)
        closeQueue.performTouchInput { click() }
        assertTrue(queueClosed)
        assertFalse(collapsed)
        collapse.performTouchInput { click() }
        assertTrue(collapsed)
    }

    @Test fun resizingKeepsTheSelectedLyricsPageAndPlaybackPosition() {
        showPlayer()
        compose.onNodeWithTag("player-page-tab-2").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-tab-2").assertIsSelected()
        compose.runOnIdle { viewport.value = DpSize(390.dp, 700.dp) }
        compose.waitForIdle()
        compose.onNodeWithTag("player-expanded-layout").assertDoesNotExist()
        compose.onNodeWithTag("player-collapse").assertDoesNotExist()
        compose.onNodeWithTag("player-page-2").assertIsDisplayed()
        compose.runOnIdle { viewport.value = DpSize(1000.dp, 700.dp) }
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-tab-2").assertIsSelected()
        assertEquals(45_000L, position.longValue)
    }

    @Test fun expandedReaderHasOnlyLyricsThenInformationAndSwipeReachesInformationDirectly() {
        showPlayer()
        compose.onNodeWithTag("player-page-tab-1").assertDoesNotExist()
        compose.onNodeWithText("封面与歌词").assertDoesNotExist()
        compose.onNodeWithTag("player-page-tab-2").assertIsSelected()
        val lyricsTab = compose.onNodeWithTag("player-page-tab-2")
        val infoTab = compose.onNodeWithTag("player-page-tab-0")
        val (lyrics, info, reader) = compose.boundsInSameFrame(lyricsTab, infoTab, compose.onNodeWithTag("player-reading-pane"))
        assertTrue(lyrics.right <= info.left)
        assertEquals("标签组应居中于右栏", reader.center.x, (lyrics.center.x + info.center.x) / 2, 1f)
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-tab-0").assertIsSelected()
        assertEquals(listOf(lyrics, info), compose.boundsInSameFrame(lyricsTab, infoTab))
        compose.runOnIdle { viewport.value = DpSize(390.dp, 700.dp) }
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-0").assertIsDisplayed()
        compose.runOnIdle { viewport.value = DpSize(1000.dp, 700.dp) }
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-tab-0").assertIsSelected()
        compose.onAllNodesWithTag("player-artwork").assertCountEquals(1)
    }

    @Test fun immersiveKeepsCoverAndLyricsWhileHidingChrome() {
        showPlayer()
        compose.runOnIdle { immersive.value = true }
        compose.waitForIdle()
        compose.onNodeWithTag("player-artwork").assertIsDisplayed()
        compose.onNodeWithTag("player-full-lyrics").assertIsDisplayed()
        compose.onNodeWithTag("player-transport").assertIsNotDisplayed()
        compose.onNodeWithTag("player-artwork").performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("退出沉浸播放").assertIsDisplayed()
    }

    @Test fun lyricSettingsAlignWithTheFiveTransportActions() {
        showPlayer()
        val lyricsNode = compose.onNodeWithContentDescription("展开歌词设置")
        val controlsNode = compose.onNodeWithContentDescription("循环模式")
        compose.awaitStable(lyricsNode)
        compose.awaitStable(controlsNode)
        val (lyrics, controls) = compose.boundsInSameFrame(lyricsNode, controlsNode)
        assertEquals(controls.center.y, lyrics.center.y, 1f)
    }

    @Test fun portraitTabletUsesLargerMiniLyricsAndLeavesNoDeadSpaceAboveTransport() {
        viewport.value = DpSize(640.dp, 780.dp)
        showPlayer()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("在平板上听见海风，第 4 句") and hasAnyAncestor(hasTestTag("player-mini-lyrics")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        assertEquals(24.sp, layouts.single().layoutInput.style.fontSize)
        val preview = compose.onNodeWithTag("player-mini-lyrics").fetchSemanticsNode().boundsInRoot
        val transport = compose.onNodeWithTag("player-transport").fetchSemanticsNode().boundsInRoot
        assertTrue("歌词应延伸到控制区上方，而非固定5行后留下大片空白", transport.top - preview.bottom in 0f..32f)
        compose.runOnIdle { viewport.value = DpSize(390.dp, 700.dp) }
        compose.waitForIdle()
        layouts.clear()
        compose.onNode(hasText("在平板上听见海风，第 4 句") and hasAnyAncestor(hasTestTag("player-mini-lyrics")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        assertEquals("手机仍使用原16sp迷你歌词", 16.sp, layouts.single().layoutInput.style.fontSize)
    }

    @Test fun mediumSplitWindowsKeepCoverAndLyricsCenteredAboveTransport() {
        viewport.value = DpSize(635.dp, 732.dp)
        showPlayer()
        // 实际半屏、约2/3屏及展开断点前，不能混入手机横屏的一行歌词布局。
        for (width in listOf(635, 835, 839, 600, 635)) {
            compose.runOnIdle { viewport.value = DpSize(width.dp, 732.dp) }
            compose.waitForIdle()
            compose.onNodeWithTag("player-expanded-layout").assertDoesNotExist()
            val (cover, page) = compose.boundsInSameFrame(
                compose.onNodeWithTag("player-artwork"), compose.onNodeWithTag("player-page-1"),
            )
            assertEquals("${width}dp分屏的封面应与窗口居中", page.center.x, cover.center.x, 1f)
            val (preview, transport) = compose.boundsInSameFrame(
                compose.onNodeWithTag("player-mini-lyrics"), compose.onNodeWithTag("player-transport"),
            )
            assertEquals("封面和歌词应共用中轴", cover.center.x, preview.center.x, 1f)
            assertTrue("分屏应保留多行歌词，而非28dp单行", preview.height > 100f)
            assertTrue("歌词不能与封面重叠", preview.top >= cover.bottom)
            assertTrue("歌词与控制区之间不能留下大片空白", transport.top - preview.bottom in 0f..32f)
        }
    }

    @Test fun splitResizeAcrossExpandedBreakpointPreservesReaderAndPlayback() {
        viewport.value = DpSize(835.dp, 732.dp)
        showPlayer()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-2").assertIsDisplayed()
        for (width in listOf(840, 1000, 839, 635, 840, 835)) {
            compose.runOnIdle { viewport.value = DpSize(width.dp, 732.dp) }
            compose.waitForIdle()
            if (width >= 840) {
                compose.onNodeWithTag("player-page-tab-2").assertIsSelected()
                compose.onAllNodesWithTag("player-artwork").assertCountEquals(1)
            } else {
                compose.onNodeWithTag("player-expanded-layout").assertDoesNotExist()
                compose.onNodeWithTag("player-page-2").assertIsDisplayed()
            }
            compose.onNodeWithTag("player-transport").assertIsDisplayed()
            assertEquals("重排不应改变播放时间", 45_000L, position.longValue)
        }
    }

    @Test fun enlargedFontsDoNotPushTheTransportOutsideTheWindow() {
        fontScale.value = 1.3f
        showPlayer()
        compose.onNodeWithTag("player-transport").assertIsDisplayed()
        compose.onNodeWithTag("player-collapse").assertIsDisplayed()
        compose.awaitStable("player-artwork")
        val (cover, transport) = compose.boundsInSameFrame(
            compose.onNodeWithTag("player-artwork"), compose.onNodeWithTag("player-transport"),
        )
        assertTrue(cover.bottom <= transport.top)
    }
}

/** 使用真实Sheet手势，验证阅读区边界不把拖动泄漏给播放器。 */
@RunWith(AndroidJUnit4::class)
class TabletPlayerGestureInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun draggingCoverCollapsesButDraggingLyricsAtTheirBoundaryDoesNot() {
        lateinit var backState: PlayerSheetBackState
        compose.setContent {
            backState = rememberPlayerSheetBackState()
            // 手势用例也显式提供横屏平板视口，不依赖运行设备本身的方向/密度。
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.size(1000.dp, 640.dp)) {
                    MeloraTheme {
                        SongListStateProvider {
                            ContinuousPlayerSheet(
                                rememberUpdatedState(PlayerUiState(current = UiTrack("tablet-gesture", "平板手势测试", "测试歌手", "测试专辑"))),
                                Modifier.fillMaxSize(), backState = backState,
                            )
                        }
                    }
                }
            }
        }
        val mini = compose.onAllNodesWithText("平板手势测试", substring = true).onLast()
        compose.awaitStable(mini)
        mini.performClick()
        compose.awaitStable("player-expanded-layout")
        val before = compose.onNodeWithTag("player-expanded-layout").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("player-full-lyrics").performTouchInput {
            swipe(Offset(center.x, height * .15f), Offset(center.x, height * .85f), 220)
        }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("player-expanded-layout").fetchSemanticsNode().boundsInRoot
        assertEquals("歌词到达边缘也不能拖走整张播放页", before.top, after.top, 1f)
        // 真正从封面内下拉到播放器底部；pane比例受刘海/导航栏压缩，不能代表Sheet行程。
        val (artwork, root) = compose.boundsInSameFrame(compose.onNodeWithTag("player-artwork"), compose.onRoot())
        compose.onRoot().performTouchInput {
            val x = artwork.center.x - root.left
            swipe(Offset(x, artwork.top - root.top + artwork.height * .12f), Offset(x, height - 8f), 220)
        }
        compose.waitUntil(5_000) { backState.sheet.settledValue == PlayerSheetAnchor.Collapsed }
        compose.runOnIdle {
            // 内容被刘海/导航栏裁切到视口外时boundsInRoot会返回Rect.Zero；应核对真实Sheet锚点。
            assertEquals(backState.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed), backState.sheet.offset, 1f)
            assertFalse("收起后必须交回系统返回权", backState.ownsBack)
        }
        compose.onNodeWithTag("player-full-lyrics").assertIsNotDisplayed()
        compose.onAllNodesWithText("平板手势测试", substring = true).onLast().assertIsDisplayed()
    }
}
