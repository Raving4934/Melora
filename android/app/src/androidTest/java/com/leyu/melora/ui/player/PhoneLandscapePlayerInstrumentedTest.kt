package com.leyu.melora.ui.player

import androidx.compose.runtime.rememberUpdatedState
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.HostOrientationFixture
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneLandscapePlayerInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val tracks = listOf("夜航", "没有一朵花生来就是花", "日出前", "归途").mapIndexed { index, title ->
        UiTrack("phone-landscape-$index", title, "林屿", "一封海边的信")
    }
    private val sharedActionLabels =
        listOf("循环模式", "音效设置", "上一首", "暂停", "下一首", "播放队列", "更多操作")
    private var state by mutableStateOf(
        PlayerUiState(
            ready = true, current = tracks.first(), queue = tracks,
            currentIndex = 0, positionMs = 24_000L, durationMs = 120_000L, playing = true,
            audioSpec = AudioSpecification("audio/flac", 192_000, 4_812_000, bitDepth = 24),
        )
    )
    private val seeks = mutableListOf<Long>()
    private var nextClicks = 0
    private lateinit var back: PlayerSheetBackState
    private val hostOrientation = HostOrientationFixture(compose)

    @Suppress("UNCHECKED_CAST")
    private val lyricFlow = PlaybackController.javaClass.getDeclaredField("_lyric").apply { isAccessible = true }
        .get(PlaybackController) as MutableStateFlow<PlayerLyric?>
    private val originalLyrics = lyricFlow.value
    private val originalKeepAwake = MeloraSettings.keepScreenAwake.value
    private val originalMiniLyrics = MeloraSettings.miniLyricsEnabled.value
    private val originalCoverStyle = MeloraSettings.playerCoverStyle.value
    private val originalHideStatusBar = MeloraSettings.hideStatusBar.value

    @After
    fun restoreFixture() {
        try {
            hostOrientation.restore()
        } finally {
            lyricFlow.value = originalLyrics
            MeloraSettings.keepScreenAwake.value = originalKeepAwake
            MeloraSettings.miniLyricsEnabled.value = originalMiniLyrics
            MeloraSettings.playerCoverStyle.value = originalCoverStyle
            MeloraSettings.hideStatusBar.value = originalHideStatusBar
        }
    }

    private fun hostShortSideDp(): Float = compose.activity.run {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            minOf(bounds.width(), bounds.height()) / resources.displayMetrics.density
        } else {
            resources.configuration.smallestScreenWidthDp.toFloat()
        }
    }

    private fun showPlayer(
        landscape: Boolean = true,
        viewport: DpSize? = null,
        carMode: Boolean = false,
        simulateHiddenBars: Boolean = false,
        fontScale: Float? = null,
    ) {
        val shortSide = hostShortSideDp()
        if (viewport == null) {
            assumeTrue("该用例验证真实手机屏幕", shortSide > 0f && shortSide < 600f)
        } else if (landscape && !carMode && !simulateHiddenBars) {
            assumeTrue("该用例验证平板的低高度窗口", shortSide >= 600f)
        }
        if (viewport == null || simulateHiddenBars || (!landscape && shortSide < 600f)) {
            // 只旋转测试 Activity，保留手机的真实比例、刘海和系统栏设置。
            val expected = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            hostOrientation.request(expected)
        }

        val track = tracks.first()
        lyricFlow.value = PlayerLyric(
            track.uid, track.title, track.artist,
            listOf("远处的船亮起灯", "潮声沿着岸边慢慢退去", "把风的声音写进这封信", "我等天光落在海面")
                .mapIndexed { index, line -> LyricLine(index * 12_000L, line) },
            "fixture",
        )
        MeloraSettings.miniLyricsEnabled.value = true
        MeloraSettings.playerCoverStyle.value = PlayerCoverStyle.Default
        if (simulateHiddenBars) MeloraSettings.hideStatusBar.value = true
        compose.setContent {
            val configuration = LocalConfiguration.current
            val uiConfiguration = if (carMode) Configuration(configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_CAR
            } else configuration
            val player: @Composable () -> Unit = {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalConfiguration provides uiConfiguration,
                    LocalDensity provides (fontScale?.let { Density(density.density, it) } ?: density),
                ) {
                    MeloraTheme {
                        SongListStateProvider {
                            back = rememberPlayerSheetBackState()
                            val modifier = Modifier.fillMaxSize()
                            ContinuousPlayerSheet(
                                playback = rememberUpdatedState(state),
                                modifier = if (landscape && viewport != null) modifier.consumeWindowInsets(WindowInsets.safeDrawing) else modifier,
                                backState = back,
                                onSeek = { seeks += it },
                                onNext = { nextClicks++ },
                            )
                        }
                    }
                }
            }
            if (viewport == null) player() else DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(viewport), player)
        }
        val mini = compose.onNodeWithTag("player-mini-track")
        compose.awaitStable(mini)
        mini.performClick()
        compose.mainClock.advanceTimeUntil(5_000) {
            back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
        }
        if (simulateHiddenBars) {
            // 固定局部视口的内距，避免宿主系统栏吞掉短窗的可用高度。
            val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
            val bars = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val insets = WindowInsetsCompat.Builder().setInsets(bars, Insets.NONE).setVisible(bars, false).build()
            compose.runOnIdle { ViewCompat.dispatchApplyWindowInsets(view, insets) }
        }
        compose.awaitStable("player-seek-slider")
    }

    private fun tab(page: Int) = compose.onNodeWithTag("player-compact-tab-$page")

    private fun playerControl(label: String) =
        compose.onNode(hasContentDescription(label) and hasAnyAncestor(
            hasTestTag("player-compact-controls") or hasTestTag("player-compact-shared-transport"),
        ))

    private fun deviceButton() = playerControl(compose.activity.getString(R.string.audio_signal_device))

    private fun playerTitle(title: String) =
        compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("player-heading")), useUnmergedTree = true)

    private fun SemanticsNodeInteraction.titleLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single()
    }

    private fun selectLongTitle() = playerTitle(tracks[1].title).also { title ->
        compose.runOnIdle { state = state.copy(current = tracks[1], currentIndex = 1) }
        compose.awaitStable(title)
    }

    private fun leftControlBounds() = compose.boundsInSameFrame(
        compose.onNodeWithTag("player-artwork"),
        compose.onNodeWithTag("player-heading"),
        compose.onNodeWithTag("player-seek-slider"),
        playerControl("暂停"),
        playerControl("下一首"),
        deviceButton(),
    )

    private fun selectTab(page: Int) {
        tab(page).assertIsDisplayed().performClick()
        compose.awaitStable("player-page-$page")
        tab(page).assertIsSelected()
    }

    @Test
    fun readingPaneDragKeepsTheControlsAndTabsStill() {
        showPlayer()
        val pages = compose.onNodeWithTag("player-pages")
        val before = leftControlBounds() + compose.boundsInSameFrame(tab(2), tab(0), pages)
        pages.performTouchInput {
            down(center)
            moveTo(percentOffset(0.37f, 0.5f), 160)
        }
        try {
            val lyrics = compose.onNodeWithTag("player-page-2")
            val info = compose.onNodeWithTag("player-page-0")
            val (reader, outgoing, incoming) = compose.boundsInSameFrame(pages, lyrics, info)
            assertTrue(outgoing.width < reader.width && incoming.width > 0)
            assertEquals(before, leftControlBounds() + compose.boundsInSameFrame(tab(2), tab(0), pages))
            capture("reading-drag")
        } finally {
            pages.performTouchInput { advanceEventTime(160); up() }
        }
        compose.awaitStable("player-page-2")
        tab(2).assertIsSelected()
    }

    @Test
    fun phoneLandscapeTabsAndPagingKeepPlaybackControlsInPlace() {
        showPlayer()
        compose.onNodeWithTag("player-phone-landscape").assertIsDisplayed()
        tab(2).assertIsSelected()
        tab(0).assertIsDisplayed()
        tab(1).assertDoesNotExist()
        val (lyricsTab, infoTab, reader) = compose.boundsInSameFrame(tab(2), tab(0), compose.onNodeWithTag("player-pages"))
        val (cover, lyrics, controls) = compose.boundsInSameFrame(
            compose.onNodeWithTag("player-artwork"),
            compose.onNodeWithTag("player-full-lyrics"),
            compose.onNodeWithTag("player-compact-controls"),
        )
        assertTrue(lyricsTab.right <= infoTab.left)
        assertEquals("歌词标签应和正文左边缘对齐", lyrics.left, lyricsTab.left, 1f)
        assertEquals("歌词视口保留左右内边距", reader.center.x, lyrics.center.x, 1f)
        assertTrue("封面与控制区应常驻左侧，歌词位于右侧", controls.right <= lyrics.left && cover.right < lyrics.left)
        assertTrue("歌词应位于标签下方", lyrics.top >= lyricsTab.bottom)
        val before = leftControlBounds()
        capture("cover")

        selectTab(0)
        capture("info-tap")
        assertEquals(listOf(lyricsTab, infoTab), compose.boundsInSameFrame(tab(2), tab(0)))
        val audioInfo = compose.onNodeWithText("音频信息")
        if (!audioInfo.isDisplayed()) audioInfo.performScrollTo()
        audioInfo.assertIsDisplayed()
        val format = "FLAC · 24 bit · 192 kHz"
        compose.onNode(hasText(format) or hasContentDescription(format), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        assertEquals(before, leftControlBounds())
        selectTab(2)
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft(durationMillis = 420L) }
        compose.awaitStable("player-page-0")
        tab(0).assertIsSelected()
        capture("info")
        compose.onNodeWithTag("player-pages").performTouchInput { swipeRight(durationMillis = 420L) }
        compose.awaitStable("player-full-lyrics")
        tab(2).assertIsSelected()
        assertEquals(before, leftControlBounds())
        capture("lyrics")
    }

    @Test
    fun landscapeLyricsToolsStayInTheHeaderWithoutChangingPlayerBounds() {
        val original = MeloraSettings.playerLyrics.value
        try {
            MeloraSettings.playerLyrics.value = original.copy(isCentered = false)
            showPlayer(viewport = DpSize(780.dp, 380.dp), simulateHiddenBars = true)
            val settings = compose.onNodeWithContentDescription("展开歌词设置").assertHasClickAction()
            val lyrics = compose.onNodeWithTag("player-full-lyrics")
            val cover = compose.onNodeWithTag("player-artwork")
            val more = playerControl("更多操作")
            val bounds = compose.boundsInSameFrame(
                tab(2), tab(0), settings, lyrics, more, cover,
            )
            val (lyricsTab, info, button, viewport, bottomAction) = bounds
            val artwork = bounds.last()
            assertTrue("封面顶部应落在标签栏高度内", artwork.top in lyricsTab.top..lyricsTab.bottom)
            assertTrue("歌词设置应位于右栏顶栏末端", button.left >= info.right && button.bottom <= viewport.top)
            val inset = with(settings.fetchSemanticsNode().layoutInfo.density) { 20.dp.roundToPx() }
            assertEquals("只内收歌词工具，正文保留原宽度", viewport.right - inset, button.right, 1f)
            assertEquals("歌词视口与底部操作按钮同高", bottomAction.bottom, viewport.bottom, 1f)

            val before = leftControlBounds() + compose.boundsInSameFrame(lyrics, tab(2), tab(0))
            settings.performClick()
            compose.onNodeWithContentDescription("歌词来源与写入").assertIsDisplayed()
            val center = compose.onNodeWithContentDescription("居中对齐")
            center.performScrollTo().performClick()
            compose.runOnIdle { assertTrue(MeloraSettings.playerLyrics.value.isCentered) }
            assertEquals(before, leftControlBounds() + compose.boundsInSameFrame(lyrics, tab(2), tab(0)))
            capture("lyrics-tools")

            compose.onNodeWithContentDescription("收起歌词设置").performClick()
            selectTab(0)
            settings.assertDoesNotExist()
            selectTab(2)
            settings.assertIsDisplayed()
        } finally {
            MeloraSettings.updatePlayerLyrics(original)
        }
    }

    @Test
    fun narrowLandscapeKeepsLyricsSettingsAtTheTopWithoutMovingLyrics() {
        showPlayer(viewport = DpSize(380.dp, 280.dp), simulateHiddenBars = true)
        val settings = compose.onNodeWithContentDescription("展开歌词设置").assertIsDisplayed()
        val lyrics = compose.onNodeWithTag("player-full-lyrics")
        val (button, info, viewport) = compose.boundsInSameFrame(settings, tab(0), lyrics)
        assertTrue("设置按钮应位于阅读栏标题行的右边", button.left >= info.right && button.bottom <= viewport.top)
        assertEquals(info.center.y, button.center.y, 1f)
        settings.performClick()
        val source = compose.onNodeWithContentDescription("歌词来源与写入")
        if (!source.isDisplayed()) source.performScrollTo()
        source.assertIsDisplayed().assertHasClickAction()
        assertEquals(viewport, compose.boundsInSameFrame(lyrics).single())
    }

    @Test
    fun phoneLandscapeQueueLeavesTheRightSideInteractiveAndReturnsToLyrics() {
        MeloraSettings.keepScreenAwake.value = true
        showPlayer()
        val open = playerControl("播放队列")
        if (!open.isDisplayed()) open.performScrollTo()
        compose.awaitStable(open)
        val before = leftControlBounds()
        assertScreenAwake()
        open.assertIsDisplayed().performClick()
        compose.awaitStable("playback-queue-list")
        val (queue, controls) = compose.boundsInSameFrame(
            compose.onNodeWithTag("playback-queue-list"),
            compose.onNodeWithTag("player-compact-controls"),
        )
        assertTrue("队列列表应位于左侧封面与播放控制右侧", controls.right <= queue.left)
        assertEquals(before, leftControlBounds())
        playerControl("暂停").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        assertScreenAwake()
        capture("queue")

        playerControl("下一首").performTouchInput { click() }
        compose.onNodeWithTag("player-seek-slider").performTouchInput {
            swipe(Offset(width * 0.25f, center.y), Offset(width * 0.75f, center.y), durationMillis = 420L)
        }
        compose.runOnIdle {
            assertEquals(1, nextClicks)
            assertEquals(1, seeks.size)
            assertTrue("拖动应提交接近四分之三处的进度：$seeks", seeks.single() in 75_000L..105_000L)
        }
        compose.onNodeWithTag("playback-queue-list").assertIsDisplayed()
        playerControl("收起播放队列").performClick()
        compose.awaitStable("player-full-lyrics")
        tab(2).assertIsSelected()
        assertEquals(before, leftControlBounds())

        open.performClick()
        compose.awaitStable("playback-queue-list")
        Espresso.pressBack()
        compose.awaitStable("player-full-lyrics")
        tab(2).assertIsSelected()
        compose.onNodeWithTag("playback-queue-list").assertIsNotDisplayed()
    }

    @Test
    fun letterboxedLyricsAtTheTopDoNotCollapseButTheCoverStillDoes() {
        showPlayer(viewport = DpSize(720.dp, 360.dp), carMode = true)
        val lyrics = compose.onNodeWithTag("player-full-lyrics")
        val lyricList = compose.onNode(
            hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("player-full-lyrics")),
            useUnmergedTree = true,
        )
        lyricList.performScrollToIndex(0)
        lyrics.performTouchInput {
            swipeDown(startY = height * 0.12f, endY = height * 0.93f, durationMillis = 300L)
        }
        compose.runOnIdle {
            assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue)
            assertEquals(0f, back.sheet.offset, 1f)
        }
        lyrics.assertIsDisplayed()

        compose.onNodeWithTag("player-compact-controls").performTouchInput {
            swipeDown(startY = height * 0.12f, endY = height * 0.93f, durationMillis = 300L)
        }
        compose.mainClock.advanceTimeUntil(5_000) { back.sheet.settledValue == PlayerSheetAnchor.Collapsed }
    }

    @Test
    fun nearSquareLandscapeSharesTheTransportBelowBothPanes() {
        showPlayer(viewport = DpSize(400.dp, 300.dp), simulateHiddenBars = true)
        val shared = compose.onNodeWithTag("player-compact-shared-transport").assertIsDisplayed()
        val cover = compose.onNodeWithTag("player-artwork")
        val heading = compose.onNodeWithTag("player-heading")
        val reading = compose.onNodeWithTag("player-compact-content")
        val seek = compose.onNodeWithTag("player-seek-slider").assertIsDisplayed()
        val device = deviceButton().assertIsEnabled().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.awaitStable(cover)
        val frame = compose.boundsInSameFrame(
            cover, heading, reading, seek, shared, device,
        )
        val (artwork, metadata, pane, slider, bar) = frame
        val output = frame.last()
        val density = device.fetchSemanticsNode().layoutInfo.density
        assertTrue("封面应至少保留 96dp", artwork.width >= with(density) { 96.dp.roundToPx() })
        assertTrue("左侧封面与标题上下排列，和阅读区分栏", artwork.bottom <= metadata.top && metadata.right <= pane.left)
        assertTrue("进度条应在两栏下方并横跨两栏", maxOf(metadata.bottom, pane.bottom) <= slider.top &&
            slider.left < pane.left && slider.right > pane.left)
        assertTrue("整排播放键应位于进度条下方", slider.bottom <= bar.top)
        val minimumHit = with(density) { 48.dp.roundToPx() }
        assertTrue("播放设备图标的触控区应至少为 48dp", output.width >= minimumHit && output.height >= minimumHit)
        compose.onNodeWithText(compose.activity.getString(R.string.audio_signal_device), useUnmergedTree = true)
            .assertDoesNotExist()

        val controls = sharedActionLabels.map { label ->
            compose.onNode(hasContentDescription(label) and hasAnyAncestor(hasTestTag("player-compact-shared-transport")))
                .assertIsDisplayed().assertHasClickAction()
        }
        val actions = compose.boundsInSameFrame(*controls.toTypedArray())
        actions.zipWithNext().forEach { (left, right) ->
            assertTrue("相邻播放键不能重叠", left.right <= right.left)
            assertEquals(left.center.y, right.center.y, 1f)
        }
        assertEquals("主播放键应居中", bar.center.x, actions[3].center.x, 1f)
        capture("near-square")

        val before = leftControlBounds()
        playerControl("播放队列").performTouchInput { click() }
        val queue = compose.onNodeWithTag("playback-queue-list")
        compose.awaitStable(queue)
        val (list, rightPane) = compose.boundsInSameFrame(queue, reading)
        assertTrue("队列应限制在右栏，不盖住底部控制", list.left >= rightPane.left && list.bottom <= bar.top)
        assertEquals(before, leftControlBounds())
        seek.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(90_000f)) }
        compose.runOnIdle { assertEquals(listOf(90_000L), seeks) }
        playerControl("收起播放队列").performClick()
        compose.awaitStable("player-full-lyrics")
        tab(2).assertIsSelected()

        // 外部直链没有歌曲菜单项，依然可通过更多操作进入定时与倍速。
        playerControl("更多操作").performClick()
        assertTimerSettingsReachable()
    }

    @Test
    fun narrowLandscapeKeepsAllControlsAndTimerMenuReachableWithLargeText() {
        val track = tracks.first()
        val song = JSONObject().put("source", "wy").put("songmid", "compact-fixture")
            .put("name", track.title).put("singer", track.artist).put("albumName", track.album)
        state = state.copy(current = track.copy(raw = song))
        showPlayer(viewport = DpSize(440.dp, 320.dp), simulateHiddenBars = true, fontScale = 1.8f)
        val title = playerTitle(track.title)
        compose.awaitStable(title)
        val actions = sharedActionLabels.map(::playerControl) + deviceButton()
        actions.forEach { action ->
            if (!action.isDisplayed()) action.performScrollTo()
            val bounds = compose.awaitStable(action)
            action.assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            val size = action.fetchSemanticsNode().size
            assertEquals("按钮应能完整显示", size.height.toFloat(), bounds.height, 1f)
            assertEquals("按钮应能完整显示", size.width.toFloat(), bounds.width, 1f)
        }

        val more = playerControl("更多操作")
        if (!more.isDisplayed()) more.performScrollTo()
        more.performClick()
        val timer = compose.onNodeWithText(compose.activity.getString(R.string.player_timer_and_speed))
        timer.performScrollTo()
        compose.awaitStable(timer)
        timer.assertHasClickAction().performClick()
        assertTimerSettingsReachable()
    }

    private fun assertTimerSettingsReachable() {
        compose.awaitStable(compose.onNodeWithText("睡眠与播放设置"))
        for (label in listOf("播放倍速", "睡眠定时")) {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun playbackDeviceSitsBelowMetadataWithoutTakingTitleWidth() {
        showPlayer(viewport = DpSize(820.dp, 390.dp), simulateHiddenBars = true)
        val device = deviceButton().assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val (cover, title, subtitle, button, slider) = compose.boundsInSameFrame(
            compose.onNodeWithTag("player-artwork"), playerTitle(tracks.first().title),
            playerTitle("林屿 · 一封海边的信"), device, compose.onNodeWithTag("player-seek-slider"),
        )
        val minimumHit = with(device.fetchSemanticsNode().layoutInfo.density) { 48.dp.roundToPx() }
        assertTrue(cover.right < title.left && title.bottom <= subtitle.top)
        assertEquals(title.left, button.left, 1f)
        assertTrue(subtitle.bottom <= button.top && button.bottom <= slider.top)
        assertTrue(button.width >= minimumHit && button.height >= minimumHit)
        val before = leftControlBounds()
        selectLongTitle()
        assertEquals(before, leftControlBounds())
    }

    @Test
    fun landscapeDeviceAndTabsKeepPressFeedbackOnContent() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val originalTheme = MeloraSettings.themeMode.value
        val originalPlayerTheme = MeloraSettings.playerThemeMode.value
        val originalInk = MeloraSettings.eInkMode.value
        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.playerThemeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            showPlayer(viewport = DpSize(780.dp, 380.dp), simulateHiddenBars = true)
            val lyrics = tab(2)
            val info = tab(0)
            val controls = listOf(
                Triple("device", Role.Button, deviceButton()),
                Triple("lyrics", Role.Tab, lyrics),
                Triple("info", Role.Tab, info),
            )

            for ((theme, ink) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = theme
                    MeloraSettings.playerThemeMode.value = theme
                    MeloraSettings.eInkMode.value = ink
                }
                compose.waitUntil(5_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark)
                }
                compose.mainClock.advanceTimeBy(640)
                for ((name, role, control) in controls) {
                    control.assertIsEnabled().assertHasClickAction()
                        .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, role))
                    val bounds = compose.awaitStable(control)
                    val idle = control.captureToImage().toPixelMap()
                    control.performTouchInput { down(center) }
                    try {
                        compose.mainClock.advanceTimeBy(640)
                        val held = control.captureToImage().toPixelMap()
                        assertEquals(bounds, compose.boundsInSameFrame(control).single())
                        assertEquals("按住 $name 时，触控区内的上方留白应保持原色",
                            idle[idle.width / 2, idle.height / 4], held[idle.width / 2, idle.height / 4])
                        assertTrue("$name 的文字或图标应提供按压反馈", (0 until idle.height).any { y ->
                            (0 until idle.width).any { x -> idle[x, y] != held[x, y] }
                        })
                        if (theme == ThemeMode.Light && !ink && name != "info") capture("press-$name")
                    } finally {
                        control.performTouchInput { cancel() }
                    }
                    val released = control.captureToImage().toPixelMap()
                    assertTrue("取消按压后 $name 应恢复原样", (0 until idle.height).all { y ->
                        (0 until idle.width).all { x -> idle[x, y] == released[x, y] }
                    })
                }
                lyrics.assertIsSelected()
                info.assertIsNotSelected()
            }
            selectTab(0)
            selectTab(2)
        } finally {
            MeloraSettings.themeMode.value = originalTheme
            MeloraSettings.playerThemeMode.value = originalPlayerTheme
            MeloraSettings.eInkMode.value = originalInk
        }
    }

    @Test
    fun largeTextKeepsTheDeviceAndTransportReachableInAShortWindow() {
        showPlayer(viewport = DpSize(560.dp, 300.dp), simulateHiddenBars = true, fontScale = 1.8f)
        for (action in listOf(deviceButton(), playerControl("暂停"), playerControl("更多操作"))) {
            action.performScrollTo()
            val bounds = compose.awaitStable(action)
            action.assertIsEnabled().assertHasClickAction()
            assertEquals(action.fetchSemanticsNode().size.height.toFloat(), bounds.height, 1f)
        }
    }

    @Test
    fun compactLandscapeShowsTheWholeLongTitle() {
        showPlayer(viewport = DpSize(720.dp, 360.dp), simulateHiddenBars = true)
        val text = selectLongTitle().titleLayout()
        assertEquals("并排封面旁的长歌名应显示两行", 2, text.lineCount)
        assertFalse("歌名结尾应完整可见", text.isLineEllipsized(1))
        assertEquals(tracks[1].title.length, text.getLineEnd(1, visibleEnd = true))
        assertTrue("普通歌名保留原有样式", text.layoutInput.text.spanStyles.isEmpty())

        val before = leftControlBounds()
        val title = "一曲相思浓 (DJ阿诺版)"
        compose.runOnIdle { state = state.copy(current = tracks[2].copy(title = title), currentIndex = 2) }
        val suffixedTitle = playerTitle(title)
        compose.awaitStable(suffixedTitle)
        val version = suffixedTitle.titleLayout()
        assertEquals("版本名应整体换行", title.indexOf('('), version.getLineStart(1))
        assertFalse(version.isLineEllipsized(1))
        val span = version.layoutInput.text.spanStyles.single()
        assertEquals(title.indexOf('('), span.start)
        assertEquals(title.length, span.end)
        assertEquals(16.sp, span.item.fontSize)

        val short = "夏 (Live)"
        compose.runOnIdle { state = state.copy(current = tracks[0].copy(title = short), currentIndex = 0) }
        val shortTitle = playerTitle(short)
        compose.awaitStable(shortTitle)
        assertEquals("能放下一行时无需拆分版本名", 1, shortTitle.titleLayout().lineCount)
        assertEquals(before, leftControlBounds())
    }

    @Test
    fun shortWideLandscapeShowsTheWholeBottomRowWithoutScrolling() {
        showPlayer(viewport = DpSize(760.dp, 280.dp), simulateHiddenBars = true)
        assertBottomRowVisible()
    }

    @Test
    fun largerClockKeepsTheBottomRowFullyVisible() {
        showPlayer(viewport = DpSize(680.dp, 340.dp), simulateHiddenBars = true, fontScale = 1.8f)
        assertBottomRowVisible()
    }

    @Test
    fun narrowSplitKeepsFiveActionsOnOneLine() {
        showPlayer(viewport = DpSize(500.dp, 320.dp), simulateHiddenBars = true)
        compose.onNodeWithTag("player-compact-shared-transport").assertDoesNotExist()
        assertBottomRowVisible()
    }

    private fun assertBottomRowVisible() {
        val more = playerControl("更多操作")
        val visibleBounds = compose.awaitStable(more)
        assertEquals("更多操作按钮应完整可见", more.fetchSemanticsNode().size.height.toFloat(), visibleBounds.height, 1f)
        val (first, last) = compose.boundsInSameFrame(playerControl("循环模式"), more)
        assertEquals(first.center.y, last.center.y, 1f)
    }

    @Test
    fun nearSquareLandscapeKeepsControlsStillWithALongTitle() {
        showPlayer(viewport = DpSize(460.dp, 380.dp), simulateHiddenBars = true)
        val slider = compose.onNodeWithTag("player-seek-slider")
        val pause = playerControl("暂停")
        val next = playerControl("下一首")
        val cover = compose.onNodeWithTag("player-artwork")
        val before = compose.boundsInSameFrame(cover, slider, pause, next)
        val radio = "Jealousy (Dance Radio)"
        compose.runOnIdle {
            state = state.copy(current = tracks[2].copy(title = radio, artist = "French Kiss"), currentIndex = 2)
        }
        val shortTitle = playerTitle("Jealousy")
        compose.awaitStable(shortTitle)
        shortTitle.assert(hasContentDescription(radio))
        val subtitle = playerTitle("French Kiss · Dance Radio")
        assertFalse("歌手和版本应在常规字号下完整可见", subtitle.titleLayout().isLineEllipsized(0))
        assertEquals(before, compose.boundsInSameFrame(cover, slider, pause, next))
        val longTitle = "Jealousy (Extended Club Radio Version)"
        compose.runOnIdle { state = state.copy(current = tracks[1].copy(title = longTitle), currentIndex = 1) }
        val title = playerTitle(longTitle)
        compose.awaitStable(title)
        assertEquals(longTitle, title.titleLayout().layoutInput.text.text)
        assertEquals("切换长短歌名时封面、进度条和播放键应留在原位", before, compose.boundsInSameFrame(cover, slider, pause, next))
        capture("near-square-long-title")
    }

    @Test
    fun phonePortraitKeepsArtworkBetweenHeadingAndTransport() {
        showPlayer(landscape = false)
        assertPortraitArtworkOrder()
    }

    @Test
    fun shortPortraitKeepsArtworkBetweenHeadingAndTransport() {
        showPlayer(landscape = false, viewport = DpSize(360.dp, 540.dp))
        assertPortraitArtworkOrder()
    }

    @Test
    fun letterboxedPortraitKeepsArtworkAndMiniLyricsReachable() {
        showPlayer(landscape = false, viewport = DpSize(338.dp, 450.dp))
        assertPortraitArtworkOrder()
        val lyrics = compose.onNodeWithTag("player-mini-lyrics").assertIsDisplayed()
        val (cover, preview, transport) = compose.boundsInSameFrame(
            compose.onNodeWithTag("player-artwork"), lyrics, compose.onNodeWithTag("player-transport"),
        )
        assertTrue(cover.bottom <= preview.top && preview.bottom <= transport.top)
    }

    private fun assertPortraitArtworkOrder() {
        compose.onNodeWithTag("player-phone-landscape").assertDoesNotExist()
        val artwork = compose.onNodeWithTag("player-artwork")
        try {
            compose.awaitStable(artwork)
        } catch (failure: ComposeTimeoutException) {
            val tree = compose.onRoot().printToString()
            throw AssertionError("竖屏封面未稳定显示\n$tree", failure)
        }
        val headingTag = hasTestTag("player-heading")
        compose.awaitStable(compose.onNode(headingTag))
        val (heading, title, cover, transport) = compose.boundsInSameFrame(
            compose.onNode(headingTag).assertIsDisplayed(),
            compose.onNode(hasText(tracks.first().title) and hasAnyAncestor(headingTag)).assertIsDisplayed(),
            artwork.assertIsDisplayed(),
            compose.onNodeWithTag("player-transport").assertIsDisplayed(),
        )
        // 标题容器已经包含底部留白，短窗的封面可以贴着容器边缘。
        assertTrue(
            "标题应在封面上方，标题容器=$heading，文字=$title，封面=$cover",
            heading.bottom <= cover.top && title.bottom < cover.top,
        )
        assertTrue("封面应在控制区上方，封面=$cover，控制区=$transport", cover.bottom < transport.top)
    }

    @Test
    fun tabletShortWindowKeepsQueueInTheExistingRightPane() {
        showPlayer(viewport = DpSize(800.dp, 440.dp))
        assertQueueReplacesOnlyRightPane()
    }

    @Test
    fun carShortWindowKeepsQueueInTheExistingRightPane() {
        showPlayer(viewport = DpSize(800.dp, 440.dp), carMode = true)
        assertQueueReplacesOnlyRightPane()
    }

    private fun assertScreenAwake() {
        compose.runOnUiThread {
            assertTrue(compose.activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
        }
    }

    private fun assertQueueReplacesOnlyRightPane() {
        compose.onNodeWithTag("player-phone-landscape").assertIsDisplayed()
        val cover = compose.onNodeWithTag("player-artwork").assertIsDisplayed()
        val seek = compose.onNodeWithTag("player-seek-slider").assertIsDisplayed()
        val controls = compose.onNodeWithTag("player-compact-controls").assertIsDisplayed()
        val lyrics = compose.onNodeWithTag("player-full-lyrics").assertIsDisplayed()
        val (controlsBounds, lyricsBounds) = compose.boundsInSameFrame(controls, lyrics)
        assertTrue("封面与控制区应常驻左侧，歌词位于右侧", controlsBounds.right <= lyricsBounds.left)
        val openQueue = playerControl("播放队列")
        openQueue.assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeUntil(5_000) { back.transition == null }
        val header = compose.onNode(hasText("播放队列") and hasAnyAncestor(hasTestTag("player-compact-content")))
        val close = compose.onNode(
            hasContentDescription("收起播放队列") and hasAnyAncestor(hasTestTag("player-compact-content")),
        )
        val queue = compose.onNodeWithTag("playback-queue-list")
        try {
            compose.awaitStable(header)
            compose.awaitStable(queue)
        } catch (failure: ComposeTimeoutException) {
            val tree = compose.onRoot().printToString()
            throw AssertionError("短窗未完整显示队列的表头与列表，转场=${back.transition}\n$tree", failure)
        }
        close.assertIsDisplayed().assertHasClickAction()
        val (artwork, leftControls, heading, list) = compose.boundsInSameFrame(cover, controls, header, queue)
        assertTrue(
            "短窗应保留右侧队列，封面=$artwork，左栏=$leftControls，表头=$heading，队列=$list",
            leftControls.right <= heading.left && leftControls.right <= list.left && heading.bottom < list.top,
        )
        seek.assertIsDisplayed()
        cover.assertIsDisplayed()
    }

    private fun capture(page: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val image = compose.onNodeWithTag("player-phone-landscape").captureToImage().asAndroidBitmap()
        try {
            val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            File(cache, "phone-landscape-$page.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }
}
