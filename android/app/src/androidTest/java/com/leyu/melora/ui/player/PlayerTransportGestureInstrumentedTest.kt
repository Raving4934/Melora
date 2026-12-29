package com.leyu.melora.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONObject
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 在真实播放器里保持触点并替换状态，记录 UI 命令，不启动服务或修改用户播放。 */
@RunWith(AndroidJUnit4::class)
class PlayerTransportGestureInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val first = UiTrack("gesture-a", "手势歌曲 A", "测试歌手", "测试专辑")
    private val second = UiTrack("gesture-b", "手势歌曲 B", "测试歌手", "测试专辑")
    private val state = mutableStateOf(PlayerUiState())
    private val seeks = mutableListOf<Pair<String?, Long>>()
    private val skips = mutableListOf<String>()
    private lateinit var back: PlayerSheetBackState
    private lateinit var density: Density
    private var touchSlop = 0f
    private val navigationHeight = mutableStateOf(0.dp)

    private fun playing(track: UiTrack, durationMs: Long = 120_000, positionMs: Long = 12_000) =
        PlayerUiState(
            ready = true, current = track, queue = listOf(first, second),
            currentIndex = if (track.uid == first.uid) 0 else 1,
            durationMs = durationMs, positionMs = positionMs,
        )

    private fun show(expanded: Boolean = false) {
        state.value = playing(first)
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        compose.setContent {
            density = LocalDensity.current
            touchSlop = LocalViewConfiguration.current.touchSlop
            CompositionLocalProvider(LocalSongListState provides shared) {
                MeloraTheme {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        // 与已有导航测试相同的竖屏容器，避免设备宽屏改变被测入口。
                        Box(Modifier.size(minOf(maxWidth, 480.dp, maxHeight * 0.65f), minOf(maxHeight, 800.dp))) {
                            // 与 MeloraApp 一致：空队列卸载播放器和返回状态。
                            if (state.value.current != null) {
                                back = rememberPlayerSheetBackState()
                                ContinuousPlayerSheet(
                                    playback = state,
                                    modifier = Modifier.fillMaxSize(),
                                    backState = back,
                                    navigationHeight = navigationHeight.value,
                                    onSeek = { seeks += state.value.current?.uid to it },
                                    onPrevious = { skips += "${state.value.current?.uid}:previous" },
                                    onNext = { skips += "${state.value.current?.uid}:next" },
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.awaitStable(mini())
        if (expanded) {
            mini().performClick()
            awaitExpanded()
        }
    }

    private fun mini() = compose.onNodeWithTag("player-mini-track")
    private fun miniLeft() = mini().fetchSemanticsNode().positionInRoot.x
    private fun slider() = compose.onNodeWithTag("player-seek-slider")
    private fun sliderValue() = slider().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun awaitExpanded() {
        compose.mainClock.advanceTimeUntil(5_000) {
            back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
        }
        compose.awaitStable("player-heading")
        compose.awaitStable(slider())
    }

    private fun beginSeek(): Float {
        val bounds = slider().fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput {
            down(Offset(bounds.left + bounds.width * 0.2f, bounds.center.y))
            moveTo(Offset(bounds.left + bounds.width * 0.7f, bounds.center.y), delayMillis = 300)
        }
        val preview = sliderValue()
        assertTrue("必须已进入真实 Slider 拖动预览", preview > state.value.durationMs * 0.5f)
        return preview
    }

    private fun assertFreshSeekTargets(track: UiTrack) {
        val preview = beginSeek()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(listOf(track.uid to preview.toLong()), seeks)
        }
    }

    private fun withScreenProtection(theme: ThemeMode, test: () -> Unit) {
        val awake = MeloraSettings.keepScreenAwake.value
        val protect = MeloraSettings.screenProtection.value
        val hide = MeloraSettings.hideStatusBar.value
        val mode = MeloraSettings.playerThemeMode.value
        val ink = MeloraSettings.eInkMode.value
        try {
            MeloraSettings.keepScreenAwake.value = true
            MeloraSettings.screenProtection.value = true
            MeloraSettings.hideStatusBar.value = false
            MeloraSettings.playerThemeMode.value = theme
            MeloraSettings.eInkMode.value = false
            show(expanded = true)
            test()
        } finally {
            MeloraSettings.keepScreenAwake.value = awake
            MeloraSettings.screenProtection.value = protect
            MeloraSettings.hideStatusBar.value = hide
            MeloraSettings.playerThemeMode.value = mode
            MeloraSettings.eInkMode.value = ink
        }
    }

    private fun awaitBars(statusVisible: Boolean) {
        val view = (slider().fetchSemanticsNode().root as ViewRootForTest).view
        compose.waitUntil("状态栏可见性应为 $statusVisible，导航栏保持可见", 5_000) {
            val insets = ViewCompat.getRootWindowInsets(view)
            insets?.isVisible(WindowInsetsCompat.Type.statusBars()) == statusVisible &&
                insets.isVisible(WindowInsetsCompat.Type.navigationBars())
        }
    }

    // 取进度条区域的亮度，校验实际绘制，包含深色主题下的亮色滑块。
    private fun sliderBrightness(): Float {
        val pixels = slider().captureToImage().toPixelMap()
        var sum = 0f
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            sum += pixels[x, y].green
        }
        return sum / (pixels.width * pixels.height)
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun idleDimmingSurvivesSongChangeAndFirstSeekRestoresPlayer() = withScreenProtection(ThemeMode.Light) {
        awaitBars(true)
        val artwork = compose.awaitStable("player-artwork")
        compose.mainClock.advanceTimeBy(120_000)
        compose.runOnIdle { state.value = playing(second) }
        compose.mainClock.advanceTimeBy(50_000)
        awaitBars(true)
        val normal = sliderBrightness()
        compose.mainClock.advanceTimeBy(20_000)
        awaitBars(false)
        val dim = sliderBrightness()
        assertTrue("首次渐暗 $normal -> $dim", dim < normal * 0.9f)
        assertEquals(artwork, compose.awaitStable("player-artwork"))
        compose.mainClock.advanceTimeBy(420_000)
        val deep = sliderBrightness()
        assertTrue("二次渐暗 $dim -> $deep", deep < dim * 0.9f)
        assertEquals(artwork.translate(Offset(2f, 0f)), compose.awaitStable("player-artwork"))
        assertFreshSeekTargets(second)
        awaitBars(true)
        assertEquals(artwork, compose.awaitStable("player-artwork"))
        assertEquals(normal, sliderBrightness(), 0.05f)
    }

    @Test fun pixelShiftMovesPlayerTogetherInPhysicalPixelsAndStopsOnTouch() = withScreenProtection(ThemeMode.Dark) {
        val tags = listOf("player-heading", "player-artwork", "player-seek-slider", "player-transport")
        fun positions() = tags.map { compose.onNodeWithTag(it).fetchSemanticsNode().positionInRoot }
        val original = positions()
        compose.mainClock.advanceTimeBy(590_000)
        assertEquals(original, positions())
        compose.mainClock.advanceTimeBy(20_000)
        val steps = mutableSetOf<Offset>()
        repeat(8) {
            val current = positions()
            val shift = current.first() - original.first()
            assertTrue(shift != Offset.Zero && shift.x in -2f..2f && shift.y in -2f..2f)
            assertTrue("偏移应按整像素停留", shift.x % 1f == 0f && shift.y % 1f == 0f)
            assertEquals(original.map { it + shift }, current)
            steps += shift
            compose.mainClock.advanceTimeBy(120_000)
        }
        assertEquals(8, steps.size)
        assertEquals(original.map { it + steps.first() }, positions())
        // 在下次偏移期间按住，不能让旧计时在归位后再次推动界面。
        compose.mainClock.advanceTimeBy(110_000)
        slider().performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(original, positions())
        compose.mainClock.advanceTimeBy(610_000)
        assertEquals(original, positions())
        compose.onRoot().performTouchInput { up() }
    }

    @Test fun immersiveLyricsShiftAndFirstSwipeReturnsToCenteredArtwork() = withScreenProtection(ThemeMode.Light) {
        compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
        val immersion = compose.onNodeWithTag("player-cover-immersive").performScrollTo()
        compose.awaitStable(immersion)
        immersion.performClick()
        val pages = compose.onNodeWithTag("player-pages")
        val view = (pages.fetchSemanticsNode().root as ViewRootForTest).view
        compose.waitUntil("封面选择器关闭，播放窗口重新获焦", 5_000) {
            compose.runOnUiThread { view.hasWindowFocus() }
        }
        compose.awaitStable("player-pages")
        compose.onNodeWithTag("player-transport").assertDoesNotExist()
        val cover = compose.awaitStable("player-artwork")
        pages.performTouchInput { swipeLeft() }
        val lyrics = compose.onNodeWithTag("player-full-lyrics")
        compose.awaitStable(lyrics)
        val start = lyrics.fetchSemanticsNode().positionInRoot
        compose.mainClock.advanceTimeBy(610_000)
        compose.awaitStable(lyrics)
        assertEquals(start + Offset(2f, 0f), lyrics.fetchSemanticsNode().positionInRoot)
        compose.mainClock.advanceTimeBy(120_000)
        assertEquals(start + Offset(2f, 2f), lyrics.fetchSemanticsNode().positionInRoot)
        pages.performTouchInput { swipeRight() }
        assertEquals(cover, compose.awaitStable("player-artwork"))
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun protectionRequiresKeepAwakeAndHonorsEInkAndStatusPreference() = withScreenProtection(ThemeMode.Dark) {
        compose.runOnIdle { MeloraSettings.keepScreenAwake.value = false }
        compose.mainClock.advanceTimeBy(190_000)
        awaitBars(true)
        val normal = sliderBrightness()
        compose.runOnIdle {
            MeloraSettings.keepScreenAwake.value = true
            MeloraSettings.screenProtection.value = false
        }
        compose.mainClock.advanceTimeBy(190_000)
        awaitBars(true)
        assertEquals(normal, sliderBrightness(), 0.01f)
        compose.runOnIdle { MeloraSettings.screenProtection.value = true }
        compose.mainClock.advanceTimeBy(190_000)
        awaitBars(false)
        assertTrue(sliderBrightness() < normal * 0.9f)
        compose.runOnIdle { MeloraSettings.eInkMode.value = true }
        val inkPosition = compose.awaitStable("player-artwork")
        compose.mainClock.advanceTimeBy(610_000)
        awaitBars(true)
        assertEquals(inkPosition, compose.awaitStable("player-artwork"))
        compose.runOnIdle {
            MeloraSettings.eInkMode.value = false
            MeloraSettings.hideStatusBar.value = true
        }
        compose.mainClock.advanceTimeBy(190_000)
        assertFreshSeekTargets(first)
        awaitBars(false)
        assertEquals(normal, sliderBrightness(), 0.05f)
    }

    private fun replaceTrackWhileSeeking(durationMs: Long) {
        show(expanded = true)
        beginSeek()
        compose.runOnIdle { state.value = playing(second, durationMs = durationMs, positionMs = 7_000) }
        assertEquals("新曲目必须立即清除旧预览", 7_000f, sliderValue(), 1f)
        // 不能只重置外部 dragging：旧触点继续 MOVE 也不能重启新 Slider 的内部拖动。
        compose.onRoot().performTouchInput { moveBy(Offset(6f, 0f)); up() }
        compose.runOnIdle { assertTrue("旧触点不能向新曲目提交 seek: $seeks", seeks.isEmpty()) }
        assertEquals(7_000f, sliderValue(), 1f)
        assertFreshSeekTargets(second)
    }

    private fun chapter(album: String, mid: String = "123") = UiTrack.fromOnline(OnlineSong(JSONObject()
        .put("source", "kw").put("songmid", mid).put("albumId", album).put("isBookChapter", true)
        .put("img", "file:///nonexistent/gesture-cover.jpg").put("name", "章节 $mid")))

    @Test fun heldSeekKeepsTheSameBookAliasButCancelsOnAnotherBookWithTheSameChapterNumber() {
        val original = chapter("11")
        val alias = chapter("book_album_11", "MUSIC_123")
        val other = chapter("22")
        show(expanded = true)
        fun switch(track: UiTrack) {
            compose.runOnIdle {
                state.value = playing(track, positionMs = 7_000).copy(currentIndex = 0, queue = listOf(track))
            }
        }
        switch(original)
        val preview = beginSeek()
        switch(alias)
        assertEquals("同书同章节别名应保留手势", preview, sliderValue(), 1f)
        switch(original)
        assertEquals(preview, sliderValue(), 1f)
        switch(other)
        assertEquals(7_000f, sliderValue(), 1f)
        compose.onRoot().performTouchInput { moveBy(Offset(6f, 0f)); up() }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }
        assertFreshSeekTargets(other)
    }

    @Test fun seekTrackReplacementWithSameDurationCancelsGestureAndPreview() {
        replaceTrackWhileSeeking(durationMs = 120_000)
    }

    @Test fun seekTrackReplacementWithShorterDurationCancelsGestureAndPreview() {
        replaceTrackWhileSeeking(durationMs = 30_000)
    }

    @Test fun seekTrackReplacementAwayAndBackDoesNotReviveOldTouch() {
        show(expanded = true)
        beginSeek()
        compose.runOnIdle { state.value = playing(second, positionMs = 7_000) }
        assertEquals(7_000f, sliderValue(), 1f)
        compose.runOnIdle { state.value = playing(first, positionMs = 3_000) }
        assertEquals(3_000f, sliderValue(), 1f)
        compose.onRoot().performTouchInput { moveBy(Offset(6f, 0f)); up() }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }
        assertFreshSeekTargets(first)
    }

    @Test fun seekSameTrackSamplesAndMetadataPreserveHeldPreviewAndCommitOnce() {
        show(expanded = true)
        val preview = beginSeek()
        compose.runOnIdle {
            state.value = state.value.copy(current = first.copy(title = "更新后的标题"), positionMs = 2_000)
        }
        assertEquals("同一 uid 的播放采样和元数据不能取消用户拖动", preview, sliderValue(), 1f)
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(first.uid to preview.toLong()), seeks) }
        assertEquals(2_000f, sliderValue(), 1f)
    }

    @Test fun seekSameTrackDurationCorrectionKeepsTheHeldGesture() {
        show(expanded = true)
        val preview = beginSeek()
        compose.runOnIdle { state.value = state.value.copy(durationMs = 240_000) }
        val corrected = sliderValue()
        assertEquals(preview * 2f, corrected, 2f)
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(first.uid to corrected.toLong()), seeks) }
    }

    @Test fun seekClearingQueueWhileHeldDoesNotCommit() {
        show(expanded = true)
        beginSeek()
        compose.runOnIdle { state.value = PlayerUiState(ready = true) }
        slider().assertDoesNotExist()
        compose.onRoot().performTouchInput { moveBy(Offset(6f, 0f)); up() }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }
    }

    private fun assertThumbExpands(dx: Int, initialDx: Int = 0) {
        show()
        val bounds = mini().fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.left + bounds.width * (if (dx < 0) 0.72f else 0.28f), bounds.center.y)
        val unit = with(density) { 1.dp.toPx() }
        compose.onRoot().performTouchInput {
            down(start)
            if (initialDx != 0) moveTo(start + Offset(initialDx * unit, -5 * unit), delayMillis = 16)
            repeat(10) {
                val fraction = (it + 1) / 10f
                val x = initialDx + fraction * (dx - initialDx)
                moveTo(start + Offset(x * unit, -140 * unit * fraction), delayMillis = 12)
            }
            up()
        }
        compose.runOnIdle { assertTrue("斜向上滑误切歌 $skips", skips.isEmpty()) }
        awaitExpanded()
    }

    @Test fun miniFastDiagonalExpandsWithoutSkipping() = assertThumbExpands(-43)
    @Test fun miniLeftThumbArcExpandsWithoutSkippingAboveBottomNavigation() {
        navigationHeight.value = 56.dp
        assertThumbExpands(74, 15)
    }
    @Test fun miniRightThumbArcExpandsWithoutSkipping() = assertThumbExpands(-74, -15)

    @Test fun interruptedExpansionAfterHidingNavigationSettlesThroughNewTravel() {
        navigationHeight.value = 56.dp
        show()
        val oldEnd = back.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
        compose.runOnIdle { navigationHeight.value = 0.dp }
        compose.awaitStable(mini())
        val end = back.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
        assertTrue(end > oldEnd)
        val start = mini().fetchSemanticsNode().boundsInRoot.center
        val host = compose.onRoot()
        compose.mainClock.autoAdvance = false
        try {
            host.performTouchInput {
                down(start)
                repeat(7) { moveTo(start - Offset(0f, (it + 1) * end * 0.038f), delayMillis = 12) }
                up()
            }
            // 展开尚未吸附时反向下滑，手势由面板直接接管。
            compose.mainClock.advanceTimeBy(385)
            host.performTouchInput {
                val from = Offset(start.x, end * 0.65f)
                down(from)
                repeat(6) { moveTo(from + Offset(0f, (it + 1) * end * 0.03f), delayMillis = 11) }
                up()
            }
            val path = List(45) {
                compose.mainClock.advanceTimeByFrame()
                back.sheet.offset
            }
            assertEquals(end, path.last(), 1f)
            // 初次测量时系统栏可能尚未就绪，旧行程的截断点不一定恰好等于 oldEnd。
            val landing = with(density) { 8.dp.toPx() }
            assertTrue("收起跳过了最后 8dp，实际轨迹 $path", path.any { it > end - landing && it < end - 1f })
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun beginMiniSwipe(direction: Int, distanceDp: Float = 80f) {
        val bounds = mini().fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.left + bounds.width * (if (direction < 0) 0.85f else 0.15f), bounds.center.y)
        val distance = with(density) { distanceDp.dp.toPx() } + touchSlop
        val end = start + Offset(direction * distance, 0f)
        compose.onRoot().performTouchInput {
            down(start)
            moveTo(end, delayMillis = 500)
            // 连续静止采样使松手速度为零；松手仍须按位移判断，不能当成取消。
            repeat(4) { moveTo(end, delayMillis = 100) }
        }
        compose.waitForIdle()
    }

    private fun assertMiniReset(originalLeft: Float) {
        compose.mainClock.advanceTimeBy(2_000)
        compose.awaitStable(mini())
        assertEquals("迷你条和共享封面端点必须复位", originalLeft, miniLeft(), 1f)
    }

    private fun cancelMiniSwipe(direction: Int) {
        show()
        val originalLeft = miniLeft()
        beginMiniSwipe(direction)
        assertTrue("取消前必须已越过实际切歌位移阈值",
            direction * (miniLeft() - originalLeft) > with(density) { 56.dp.toPx() })
        compose.onRoot().performTouchInput { cancel() }
        assertMiniReset(originalLeft)
        compose.runOnIdle { assertTrue("ACTION_CANCEL 不能切歌: $skips", skips.isEmpty()) }
        // 取消后的下一次正常手势只能产生一条命令。
        beginMiniSwipe(direction)
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(listOf("${first.uid}:${if (direction < 0) "next" else "previous"}"), skips)
        }
    }

    @Test fun miniSwipeCancelBeyondNextThresholdDoesNotSkip() {
        cancelMiniSwipe(direction = -1)
    }

    @Test fun miniSwipeCancelBeyondPreviousThresholdDoesNotSkip() {
        cancelMiniSwipe(direction = 1)
    }

    private fun releaseSlowMiniSwipe(direction: Int) {
        show()
        val originalLeft = miniLeft()
        beginMiniSwipe(direction)
        assertTrue("正常松手前必须已越过实际切歌位移阈值",
            direction * (miniLeft() - originalLeft) > with(density) { 56.dp.toPx() })
        compose.onRoot().performTouchInput { up() }
        assertMiniReset(originalLeft)
        compose.runOnIdle {
            assertEquals(listOf("${first.uid}:${if (direction < 0) "next" else "previous"}"), skips)
        }
    }

    @Test fun miniSwipeZeroVelocityReleaseBeyondNextThresholdSkipsExactlyOnce() {
        releaseSlowMiniSwipe(direction = -1)
    }

    @Test fun miniSwipeZeroVelocityReleaseBeyondPreviousThresholdSkipsExactlyOnce() {
        releaseSlowMiniSwipe(direction = 1)
    }

    @Test fun miniSwipeZeroVelocityReleaseBelowThresholdOnlyResets() {
        show()
        val originalLeft = miniLeft()
        beginMiniSwipe(direction = 1, distanceDp = 24f)
        compose.onRoot().performTouchInput { up() }
        assertMiniReset(originalLeft)
        compose.runOnIdle { assertTrue(skips.isEmpty()) }
    }

    @Test fun inlineSliderStaysInPlaceAcrossMinuteDigitChanges() {
        val position = mutableStateOf(599_999L)
        compose.setContent {
            PlayerSeekBar(
                trackUid = "long", position = position, durationMs = 7_200_000L, onSeek = {},
                activeColor = Color.White, inactiveColor = Color.Gray, clockColor = Color.White,
                clockSize = 12.sp, layout = PlayerSeekLayout.Mini,
            )
        }
        val slider = compose.onNodeWithTag("player-mini-seek-slider")
        val initial = compose.awaitStable(slider)
        for (value in listOf(600_000L, 5_999_999L, 6_000_000L)) {
            compose.runOnIdle { position.value = value }
            assertEquals(initial, compose.boundsInSameFrame(slider).single())
        }
    }

    @Test fun interruptedReboundDoesNotCountTowardsANewSkip() {
        show()
        val left = miniLeft()
        compose.mainClock.autoAdvance = false
        try {
            beginMiniSwipe(direction = 1, distanceDp = 42f)
            compose.onRoot().performTouchInput { up() }
            val start = mini().fetchSemanticsNode().boundsInRoot.center
            val end = start + Offset(with(density) { 32.dp.toPx() } + touchSlop, 0f)
            compose.onRoot().performTouchInput {
                down(start)
                moveTo(end, delayMillis = 8)
                repeat(3) { moveTo(end, delayMillis = 100) }
            }
            compose.mainClock.advanceTimeByFrame()
            val displacement = miniLeft() - left
            assertTrue("第二次拖动应接住回弹，实际偏移 $displacement px",
                displacement > with(density) { 56.dp.toPx() })
            compose.onRoot().performTouchInput { up() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        assertMiniReset(left)
        compose.runOnIdle { assertTrue(skips.isEmpty()) }
    }

    @Test fun miniSwipeFastFlingBelowDistanceThresholdStillSkips() {
        show()
        val bounds = mini().fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.left + bounds.width * 0.85f, bounds.center.y)
        val end = start - Offset(with(density) { 40.dp.toPx() }, 0f)
        compose.onRoot().performTouchInput {
            swipeWithVelocity(start, end, endVelocity = with(density) { 600.dp.toPx() })
        }
        compose.runOnIdle { assertEquals(listOf("${first.uid}:next"), skips) }
    }

    @Test fun miniSwipeBecomingInactiveDuringExpansionDoesNotSkip() {
        show()
        beginMiniSwipe(direction = 1)
        compose.runOnIdle { back.requestExpand() }
        awaitExpanded()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertTrue("迷你条退场必须取消而非提交手势", skips.isEmpty()) }
    }

    @Test fun miniSwipeTrackReplacementCancelsOldTouchAndResetsPreview() {
        show()
        val originalLeft = miniLeft()
        beginMiniSwipe(direction = 1)
        compose.runOnIdle { state.value = playing(second) }
        assertEquals(originalLeft, miniLeft(), 1f)
        compose.onRoot().performTouchInput { moveBy(Offset(6f, 0f)); up() }
        compose.runOnIdle { assertTrue(skips.isEmpty()) }
        beginMiniSwipe(direction = -1)
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf("${second.uid}:next"), skips) }
    }

    @Test fun miniTapStillExpandsWithoutSkipping() {
        show()
        mini().performTouchInput { click() }
        awaitExpanded()
        compose.runOnIdle { assertTrue(skips.isEmpty()) }
    }

    @Test fun closingMiniQueueThenSwipingUpOpensPlayback() {
        show()
        val queue = compose.onNodeWithContentDescription("播放队列")
        repeat(2) { attempt ->
            compose.awaitStable(queue)
            queue.performClick()
            compose.mainClock.advanceTimeUntil(5_000) { back.transition == null }
            val close = compose.onNodeWithText("收起播放队列")
            compose.awaitStable(close)
            if (attempt == 0) androidx.test.espresso.Espresso.pressBack() else close.performClick()
            awaitCollapsed()
            swipeMiniUp()
            compose.onNodeWithTag("player-page-1").assertIsDisplayed()
            androidx.test.espresso.Espresso.pressBack()
            awaitCollapsed()
        }
    }

    private fun awaitCollapsed() {
        compose.mainClock.advanceTimeUntil(5_000) {
            back.sheet.settledValue == PlayerSheetAnchor.Collapsed && back.transition == null
        }
        compose.awaitStable(mini())
    }

    @Test fun miniVerticalSwipeStillExpandsWithoutSkipping() {
        show()
        swipeMiniUp()
    }

    private fun swipeMiniUp() {
        val bounds = mini().fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput {
            swipe(bounds.center, Offset(bounds.center.x, height * 0.2f), durationMillis = 500)
        }
        awaitExpanded()
        compose.runOnIdle { assertTrue(skips.isEmpty()) }
    }
}
