package com.leyu.melora.ui.player

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlaybackNotice
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.samplePosition
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.LocalGlassBackdrop
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class DockedPlayerTest {
    @get:Rule val compose = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private val lyricFlow = PlaybackController.javaClass.getDeclaredField("_lyric").let {
        it.isAccessible = true
        it.get(PlaybackController) as MutableStateFlow<PlayerLyric?>
    }

    @Test
    fun miniBarKeepsLyricSlotThroughTrackAndDurationChanges() {
        val first = UiTrack("first", "歌曲", "歌手", "专辑")
        val second = UiTrack("second", "I Heart U", "Artist", "Album")
        val playback = mutableStateOf(PlayerUiState(ready = true, current = first))
        fun lyric(track: UiTrack) = PlayerLyric(
            track.uid, track.title, track.artist, listOf(LyricLine(0, track.artist)), "test",
        )
        val original = lyricFlow.value
        try {
            lyricFlow.value = lyric(first)
            compose.setContent { MeloraTheme { SongListStateProvider { ContinuousPlayerSheet(playback) } } }
            val slot = compose.onNodeWithTag("player-mini-lyric", useUnmergedTree = true)
            compose.awaitStable(slot)
            val bounds = slot.getUnclippedBoundsInRoot()
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { playback.value = playback.value.copy(current = second, resolving = true) }
            compose.mainClock.advanceTimeBy(96)
            slot.assertDoesNotExist()
            compose.onNodeWithText("正在解析音源…", useUnmergedTree = true).assertDoesNotExist()
            val placeholders = compose.onAllNodesWithText("暂无歌词", useUnmergedTree = true)
            placeholders.fetchSemanticsNodes().indices.forEach { placeholders[it].assertIsNotDisplayed() }
            compose.runOnIdle {
                playback.value = playback.value.copy(resolving = false, durationMs = 203_000)
                lyricFlow.value = lyric(second)
            }
            compose.mainClock.advanceTimeBy(250)
            assertEquals(bounds, slot.getUnclippedBoundsInRoot())
            compose.runOnIdle { playback.value = playback.value.copy(buffering = true) }
            compose.mainClock.advanceTimeBy(96)
            slot.assertIsDisplayed()
            compose.mainClock.advanceTimeBy(450)
            compose.onNodeWithText("缓冲中…", useUnmergedTree = true).assertIsDisplayed()
            compose.runOnIdle { playback.value = playback.value.copy(buffering = false, playbackFailure = "播放失败") }
            compose.mainClock.advanceTimeBy(48)
            compose.onNodeWithText("播放失败", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
            lyricFlow.value = original
        }
    }

    @Test
    fun miniBarsFollowLongLyricsThroughPauseSeekAndLineChanges() {
        val track = UiTrack("lyric-scroll", "测试歌曲", "测试歌手", "专辑")
        val playback = mutableStateOf(PlayerUiState(ready = true, current = track))
        val long = "从山顶看见灯火沿着远方的河流一直延伸到城市的尽头"
        val lines = listOf(LyricLine(0, long), LyricLine(6_000, long), LyricLine(12_000, "短句"))
        val previous = lyricFlow.value
        val width = mutableStateOf(720.dp)
        val ink = MeloraSettings.eInkMode.value
        val previousAppearance = MeloraAppearance.mode
        try {
            MeloraSettings.eInkMode.value = false
            lyricFlow.value = PlayerLyric(track.uid, track.title, track.artist, lines, "test")
            compose.setContent {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // 在较小的测试设备上缩放夹具，确保大屏分支也实际接收到 720dp。
                    val fixtureDensity = with(LocalDensity.current) {
                        Density(minOf(1f, maxWidth.toPx() / 720f, maxHeight.toPx() / 540f))
                    }
                    CompositionLocalProvider(LocalDensity provides fixtureDensity) {
                        MeloraTheme {
                            SongListStateProvider {
                                Box(Modifier.width(width.value)) { ContinuousPlayerSheet(playback) }
                            }
                        }
                    }
                }
            }
            val area = compose.onNodeWithTag("player-mini-lyric", useUnmergedTree = true)
            compose.awaitStable(area)
            compose.mainClock.autoAdvance = false
            fun frame(waitMs: Long = 160L) = run {
                compose.mainClock.advanceTimeBy(waitMs)
                area.captureToImage().asAndroidBitmap()
            }
            fun at(positionMs: Long, playing: Boolean = true) = run {
                compose.runOnIdle {
                    // 把内容进度交给测试，Compose 时钟只推进布局和绘制。
                    playback.value = playback.value.copy(playing = playing)
                        .samplePosition(positionMs, SystemClock.elapsedRealtime(), advancing = false, reset = true)
                }
                frame()
            }
            val previousButton = compose.onNode(
                hasContentDescription("上一首") and hasAnyAncestor(hasTestTag("player-mini-bar")),
                useUnmergedTree = true,
            )
            for (barWidth in listOf(720.dp, 390.dp)) {
                compose.runOnIdle { width.value = barWidth }
                val start = at(250)
                if (barWidth == 720.dp) previousButton.assertIsDisplayed() else previousButton.assertDoesNotExist()
                compose.onNode(hasText(long) and hasAnyAncestor(hasTestTag("player-mini-bar")), useUnmergedTree = true).assertIsDisplayed()
                val bounds = area.getUnclippedBoundsInRoot()
                assertTrue("$barWidth 固定播放进度时保持句首", start.sameAs(frame(1_800)))

                val middle = at(2_300)
                assertTrue("$barWidth 同一句歌词应随播放进度移动", !start.sameAs(middle))
                val paused = at(2_300, playing = false)
                assertTrue("$barWidth 暂停时保持当前文字", middle.sameAs(paused) && paused.sameAs(frame(1_800)))
                assertTrue("$barWidth 续播时保持当前文字", middle.sameAs(at(2_300)))

                assertTrue("$barWidth 向前拖动应显示后续文字", !middle.sameAs(at(3_700)))
                assertTrue("$barWidth 往回拖到同一断点应恢复同一画面", middle.sameAs(at(2_300)))

                val end = at(5_800)
                assertTrue("$barWidth 句尾应在换句前可见",
                    !end.sameAs(start) && !end.sameAs(middle) && end.sameAs(at(5_980)))
                assertEquals(bounds, area.getUnclippedBoundsInRoot())

                assertTrue("$barWidth 相同歌词换句也应显示句首", start.sameAs(at(6_250)))
                val shortLine = at(12_250)
                compose.onNode(hasText("短句") and hasAnyAncestor(hasTestTag("player-mini-bar")), useUnmergedTree = true).assertIsDisplayed()
                assertTrue("$barWidth 短句应静止", shortLine.sameAs(at(15_000)))
            }
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            val inkLine = at(250)
            assertTrue("墨水屏的长句应静止", inkLine.sameAs(at(4_000)))
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.eInkMode.value = ink
            lyricFlow.value = previous
            compose.waitForIdle()
            MeloraAppearance.mode = previousAppearance
        }
    }

    @Test
    fun standardBarRemainsOpaqueAndKeepsLyricsWithComponentBlur() {
        val originalTheme = MeloraSettings.themeMode.value
        val originalPlayerTheme = MeloraSettings.playerThemeMode.value
        val originalBlurMode = MeloraSettings.componentBlurMode.value
        val track = UiTrack("docked-player-fixture", "测试歌曲", "测试歌手", "测试专辑")
        val playback = mutableStateOf(PlayerUiState(
            ready = true, current = track, queue = listOf(track), currentIndex = 0, positionMs = 57_000L,
        ))
        val warm = Color(0xFFF4542B)
        val cool = Color(0xFF275DF2)
        val songList = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        lateinit var back: PlayerSheetBackState
        var navigationBarHeightPx = 0

        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.playerThemeMode.value = ThemeMode.Dark
            MeloraSettings.componentBlurMode.value = ComponentBlurMode.Off
            compose.setContent {
                MeloraTheme {
                    val source = rememberHazeState()
                    CompositionLocalProvider(LocalSongListState provides songList, LocalGlassBackdrop provides source) {
                        back = rememberPlayerSheetBackState()
                        val navigation = WindowInsets.navigationBars.getBottom(LocalDensity.current)
                        SideEffect { navigationBarHeightPx = navigation }
                        // 本用例断言手机底栏高度与时钟，平板上也要提供手机宽度。
                        Box(Modifier.widthIn(max = 480.dp).fillMaxSize().testTag("docked-player-host")) {
                            Canvas(Modifier.fillMaxSize().hazeSource(source)) {
                                val half = Size(size.width / 2f, size.height)
                                drawRect(warm, size = half)
                                drawRect(cool, topLeft = Offset(half.width, 0f), size = half)
                            }
                            ContinuousPlayerSheet(playback = playback, backState = back)
                        }
                    }
                }
            }

            val host = compose.onNodeWithTag("docked-player-host")
            val bar = compose.onNodeWithTag("player-mini-bar", useUnmergedTree = true)
            compose.awaitStable(bar)
            val hostBounds = host.getUnclippedBoundsInRoot()
            val barBounds = bar.getUnclippedBoundsInRoot()
            val navigation = with(compose.density) { navigationBarHeightPx.toDp() }
            assertEquals(hostBounds.left.value, barBounds.left.value, 1f)
            assertEquals(hostBounds.right.value, barBounds.right.value, 1f)
            assertEquals(hostBounds.bottom.value, barBounds.bottom.value, 1f)
            assertEquals(64f, (barBounds.bottom - barBounds.top - navigation).value, 1.1f)
            compose.onNodeWithText("0:57", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("0:57 / 0:00", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle { playback.value = playback.value.copy(durationMs = 253_000L) }
            compose.onNodeWithText("0:57 / 4:13", useUnmergedTree = true).assertIsDisplayed()
            compose.runOnIdle { playback.value = playback.value.copy(durationMs = 0L) }
            compose.onNodeWithContentDescription("播放").assertIsDisplayed()
            compose.onNodeWithContentDescription("播放队列").assertIsDisplayed()

            fun surfaceColors(): Pair<Color, Color> {
                val offset = compose.runOnIdle { back.sheet.requireOffset() }.roundToInt()
                val pixels = host.captureToImage().toPixelMap()
                val gap = with(compose.density) { 4.dp.roundToPx() }
                return pixels[pixels.width / 4, offset + gap] to pixels[pixels.width * 3 / 4, offset + gap]
            }

            val docked = surfaceColors()
            assertEquals("底栏应遮住下方的冷暖色块", docked.first, docked.second)
            compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.All }
            compose.awaitStable(bar)
            assertEquals("模糊组件设置不改变底栏材质", docked, surfaceColors())
            assertEquals(barBounds, bar.getUnclippedBoundsInRoot())
            verifyTimedLyrics(track, playback)

            compose.onNodeWithTag("player-mini-track").performClick()
            compose.mainClock.advanceTimeUntil(5_000) {
                back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
            }
            val originalOffset = compose.runOnIdle {
                val sheet = back.sheet
                val offset = sheet.requireOffset()
                val travel = sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
                sheet.dispatchRawDelta(travel * 0.88f - offset)
                offset
            }
            assertEquals("收回经过迷你条淡入时，底色应保持一致", docked, surfaceColors())
            compose.runOnIdle { back.sheet.dispatchRawDelta(originalOffset - back.sheet.requireOffset()) }
            Espresso.pressBack()
            compose.mainClock.advanceTimeUntil(5_000) {
                back.sheet.settledValue == PlayerSheetAnchor.Collapsed && back.transition == null
            }
            assertEquals(docked, surfaceColors())
            assertEquals(barBounds, bar.getUnclippedBoundsInRoot())
        } finally {
            MeloraSettings.themeMode.value = originalTheme
            MeloraSettings.playerThemeMode.value = originalPlayerTheme
            MeloraSettings.componentBlurMode.value = originalBlurMode
        }
    }

    private fun verifyTimedLyrics(track: UiTrack, playback: MutableState<PlayerUiState>) {
        val originalLyric = lyricFlow.value
        val originalPlayback = playback.value
        val line = LyricLine(50_000L, "逐字高亮测试", endMs = 52_000L,
            words = listOf(LyricWord("逐字高亮", 50_000L, 51_000L), LyricWord("测试", 51_000L, 52_000L)))
        try {
            compose.runOnIdle {
                lyricFlow.value = PlayerLyric(track.uid, track.title, track.artist, listOf(line), "test")
                playback.value = originalPlayback.samplePosition(50_000L, SystemClock.elapsedRealtime(), advancing = false)
            }
            val lyric = compose.onNode(
                hasText(line.text) and hasAnyAncestor(hasTestTag("player-mini-bar")), useUnmergedTree = true,
            )
            compose.awaitStable(lyric)
            val bounds = lyric.getUnclippedBoundsInRoot()
            compose.runOnIdle {
                playback.value = playback.value.copy(notice = PlaybackNotice("下载失败，自动换源下载不可用"))
            }
            lyric.assertIsDisplayed()
            val before = lyric.captureToImage().toPixelMap()
            compose.runOnIdle {
                playback.value = originalPlayback.samplePosition(51_400L, SystemClock.elapsedRealtime(), advancing = false)
            }
            assertEquals("逐字进度不会改变歌词的尺寸与位置", bounds, lyric.getUnclippedBoundsInRoot())
            val after = lyric.captureToImage().toPixelMap()
            var changedPixels = 0
            for (y in 0 until before.height) for (x in 0 until before.width) {
                if (abs(before[x, y].luminance() - after[x, y].luminance()) > 0.05f) changedPixels++
            }
            assertTrue("同一行歌词应随播放位置逐字高亮，变化像素 $changedPixels", changedPixels > 10)
        } finally {
            compose.runOnIdle {
                lyricFlow.value = originalLyric
                playback.value = originalPlayback
            }
        }
    }
}
