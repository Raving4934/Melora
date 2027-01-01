package com.leyu.melora.ui.player

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsetsController
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.LyricRepository
import com.leyu.melora.playback.LyricSourceMode
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.LyricsUiConfig
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.withSimulatedWords
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.SystemBarsAppearance
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImmersivePlayerInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val portrait = DpSize(360.dp, 640.dp)

    private fun textLayout(text: String, substring: Boolean = false): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, substring = substring, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single()
    }
    private val immersive = mutableStateOf(false)
    private lateinit var view: View

    private fun showPlayer(
        motionEnabled: Boolean = false,
        compact: Boolean = false,
        viewport: DpSize? = null,
        observeCoverStyle: Boolean = false,
        artworkStyle: PlayerCoverStyle = PlayerCoverStyle.Default,
        artworkUrl: String? = null,
        linesOverride: androidx.compose.runtime.State<List<LyricLine>>? = null,
        positionMs: Long = 2_000L,
        playerVisible: androidx.compose.runtime.State<Boolean>? = null,
        simulateSystemBars: Boolean = false,
        positionOverride: State<Long>? = null,
        playing: State<Boolean>? = null,
        onSeek: (Long) -> Unit = { PlaybackController.seekTo(it) },
    ) {
        val position = positionOverride ?: mutableLongStateOf(positionMs)
        val defaultLines = listOf(LyricLine(0, "慢慢听见海风"), LyricLine(5_000, "灯火落在远方"))
        compose.setContent {
            if (playerVisible?.value == false) return@setContent
            val lines = linesOverride?.value ?: defaultLines
            val coverStyle = if (observeCoverStyle) {
                MeloraSettings.playerCoverStyle.collectAsState().value
            } else {
                artworkStyle
            }
            view = LocalView.current
            if (!simulateSystemBars) {
                SystemBarsAppearance(darkStatusIcons = false, forceHideStatusBar = immersive.value)
            }
            val player: @Composable () -> Unit = {
                PlayerAppearanceProvider(dark = true) {
                    FullPlayerPageContent(
                        miniLyricsEnabled = MeloraSettings.miniLyricsEnabled.collectAsStateWithLifecycle().value,
                        state = PlayerUiState(
                            current = UiTrack("immersive-test", "晚风与海", "测试歌手", "测试专辑", artwork = artworkUrl),
                            playing = playing?.value ?: false,
                            durationMs = 180_000,
                        ),
                        sampledPosition = position,
                        immersive = immersive.value, onImmersiveChange = { immersive.value = it },
                        lyricPosition = position, motionEnabled = motionEnabled,
                        lyricFrame = rememberLyricFrame(lines, position), lyricLines = lines,
                        onOpenQueue = {}, onCloseQueue = {}, queuePagerState = rememberPagerState { 2 },
                        onArtworkPositioned = {}, artworkAlpha = { 1f },
                        playerArtwork = testPlayerArtwork(artworkUrl),
                        coverStyle = coverStyle, artworkRotation = { 0f },
                        diffusionEnabled = MeloraSettings.playerCoverDiffusion.collectAsStateWithLifecycle().value,
                        detailTarget = null, onDetailChange = {},
                        onPageVisualChanged = {},
                        onSeek = onSeek,
                        modifier = if (compact) Modifier.fillMaxWidth().height(340.dp)
                            else Modifier.fillMaxSize().testTag("immersive-test-viewport"),
                    )
                }
            }
            // 让视口按宿主可用空间缩放，避免把高密度系统栏的像素直接当成 dp。
            if (viewport == null) player() else DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(viewport), player)
        }
    }

    @Test
    fun longPressCoverPickerEntersImmersionAndBackRestoresNormalPlayer() {
        showPlayer()
        compose.waitUntil(5_000) {
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.statusBars()) ==
                !MeloraSettings.hideStatusBar.value
        }
        compose.awaitStable("player-pages")
        val normal = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
        compose.onNodeWithTag("player-cover-immersive").performScrollTo().also { compose.awaitStable(it) }.performClick()
        compose.waitUntil(5_000) { immersive.value }
        compose.runOnIdle { assertTrue(immersive.value) }
        compose.waitUntil(5_000) {
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.statusBars()) == false
        }
        compose.awaitStable("player-pages")
        val enlarged = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
        assertTrue("隐藏栏位应释放给正文", enlarged.height > normal.height + 100f)
        compose.onNodeWithTag("player-heading").assertDoesNotExist()
        compose.onNodeWithTag("player-transport").assertDoesNotExist()
        Espresso.pressBack()
        compose.runOnIdle { assertFalse(immersive.value) }
        // 退出状态已提交不等于系统栏 Insets 已恢复并完成布局；仍要求原高度及 1px 精度。
        compose.waitUntil(5_000) {
            val restored = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.statusBars()) ==
                !MeloraSettings.hideStatusBar.value && kotlin.math.abs(normal.height - restored.height) <= 1f
        }
        assertEquals(normal.height, compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot.height, 1f)
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun windowResizeReappliesUnchangedPlayerBarColors() {
        val width = mutableStateOf(1280)
        lateinit var activity: Activity
        compose.setContent {
            activity = LocalContext.current as Activity
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width.value }
            CompositionLocalProvider(LocalConfiguration provides config) {
                SystemBarsAppearance(darkStatusIcons = false)
            }
        }
        compose.runOnIdle {
            val window = activity.window
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            // 模拟窗口配置变化时宿主重置系统栏，播放页仍为同一张深色封面。
            bars.isAppearanceLightStatusBars = true
            bars.isAppearanceLightNavigationBars = true
            width.value = 800
        }
        compose.runOnIdle {
            val window = activity.window
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            assertFalse(bars.isAppearanceLightStatusBars)
            assertFalse(bars.isAppearanceLightNavigationBars)
        }
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test
    fun immersiveNavigationAllowsBackWhileSystemBarsAreHidden() {
        showPlayer()
        compose.runOnIdle { immersive.value = true }
        compose.waitUntil(5_000) {
            val insets = ViewCompat.getRootWindowInsets(view)
            insets != null && !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
        }
        compose.runOnIdle {
            assertEquals(WindowInsetsController.BEHAVIOR_DEFAULT, view.windowInsetsController?.systemBarsBehavior)
        }
        Espresso.pressBack()
        compose.runOnIdle { assertFalse(immersive.value) }
        compose.waitUntil(5_000) {
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.navigationBars()) == true
        }
    }

    @Test
    fun selectingCoverFromLongPressPersistsAndReopensSelectedWithoutEnteringImmersion() {
        val original = MeloraSettings.playerCoverStyle.value
        val originalDiffusion = MeloraSettings.playerCoverDiffusion.value
        val selectedStyle = if (original == PlayerCoverStyle.LiquidPlanet) {
            PlayerCoverStyle.FluidGlow
        } else PlayerCoverStyle.LiquidPlanet
        val selectedTag = "player-cover-${selectedStyle.storageValue}"
        try {
            showPlayer(observeCoverStyle = true)
            compose.awaitStable("player-artwork")
            compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            compose.runOnIdle { assertFalse(immersive.value) }
            compose.revealCover(selectedStyle).assertIsDisplayed().performClick()
            // 选择在抽屉退场后的 onHidden 回调提交，Compose 空闲不等于该回调已执行。
            compose.waitUntil(5_000) { MeloraSettings.playerCoverStyle.value == selectedStyle }
            compose.runOnIdle {
                assertEquals(selectedStyle, MeloraSettings.playerCoverStyle.value)
                assertFalse(immersive.value)
            }
            compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
            compose.onNodeWithTag("player-artwork").assertIsDisplayed()
            compose.onNodeWithTag("player-transport").assertIsDisplayed()

            compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            compose.onNodeWithTag(selectedTag).assertIsDisplayed().assertIsSelected()
            compose.runOnIdle { assertFalse(immersive.value) }
        } finally {
            MeloraSettings.updatePlayerCoverStyle(original, originalDiffusion)
        }
    }

    @Test
    fun selectingThemeUsesHostSetterKeepsPickerAndReopensWithThemeSelected() {
        val originalThemeMode = MeloraSettings.playerThemeMode.value
        val originalCoverStyle = MeloraSettings.playerCoverStyle.value
        val selectedThemeMode = ThemeMode.entries.first { it != originalThemeMode }
        val themeTag = "player-cover-theme-${selectedThemeMode.storageValue}"
        val coverTag = "player-cover-${originalCoverStyle.storageValue}"
        try {
            showPlayer(observeCoverStyle = true)
            compose.awaitStable("player-artwork")
            compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            compose.onNodeWithTag(coverTag).assertIsSelected()

            compose.onNodeWithTag(themeTag).performClick()
            compose.runOnIdle {
                assertEquals(selectedThemeMode, MeloraSettings.playerThemeMode.value)
                assertEquals(originalCoverStyle, MeloraSettings.playerCoverStyle.value)
                assertFalse(immersive.value)
            }
            compose.awaitStable("player-cover-picker")
            compose.onNodeWithTag(themeTag).assertIsSelected()
            compose.onNodeWithTag(coverTag).assertIsSelected()

            compose.onNodeWithTag("player-cover-cancel").performScrollTo().also { compose.awaitStable(it) }.performClick()
            compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
            // Dialog语义消失不代表宿主窗口已恢复获焦与布局；长按前核对真实窗口状态。
            compose.waitUntil(5_000) { view.hasWindowFocus() }
            compose.awaitStable("player-artwork")
            compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            compose.onNodeWithTag(themeTag).assertIsSelected()
            compose.onNodeWithTag(coverTag).assertIsSelected()
            compose.runOnIdle { assertFalse(immersive.value) }
        } finally {
            MeloraSettings.updatePlayerThemeMode(originalThemeMode)
        }
    }

    @Test
    fun choosingCoverWhileImmersedDoesNotExitImmersion() {
        val original = MeloraSettings.playerCoverStyle.value
        val originalDiffusion = MeloraSettings.playerCoverDiffusion.value
        try {
            MeloraSettings.updatePlayerCoverStyle(PlayerCoverStyle.Default)
            showPlayer(observeCoverStyle = true)
            compose.runOnIdle { immersive.value = true }
            compose.awaitStable("player-artwork")
            compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            compose.revealCover(PlayerCoverStyle.Vinyl).performTouchInput { longClick() }
            compose.waitUntil(5_000) { MeloraSettings.playerCoverDiffusion.value }
            compose.runOnIdle {
                assertEquals(PlayerCoverStyle.Vinyl, MeloraSettings.playerCoverStyle.value)
                assertTrue(immersive.value)
            }
            compose.awaitStable("player-artwork")
            compose.onNodeWithTag("player-artwork").performTouchInput { longClick() }
            compose.awaitStable("player-cover-picker")
            compose.revealCover(PlayerCoverStyle.Vinyl).assertIsDisplayed().assertIsSelected().performClick()
            compose.waitUntil(5_000) { !MeloraSettings.playerCoverDiffusion.value }
            compose.runOnIdle {
                assertEquals(PlayerCoverStyle.Vinyl, MeloraSettings.playerCoverStyle.value)
                assertTrue(immersive.value)
            }
            compose.onNodeWithTag("player-cover-picker").assertDoesNotExist()
            compose.onNodeWithTag("player-transport").assertDoesNotExist()
        } finally {
            MeloraSettings.updatePlayerCoverStyle(original, originalDiffusion)
        }
    }

    @Test
    fun coverControlsHideAfterThreeSecondsAndRepeatedTapRestartsTimeout() {
        showPlayer()
        compose.runOnIdle { immersive.value = true }
        val artwork = compose.onNodeWithTag("player-artwork")
        compose.awaitStable(artwork)
        fun tapExposedArtwork() = artwork.performTouchInput { click(percentOffset(0.5f, 0.2f)) }
        tapExposedArtwork()
        val controls = compose.onNodeWithTag("immersive-playback-controls").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            compose.mainClock.advanceTimeBy(2_000)
            tapExposedArtwork()
            compose.mainClock.advanceTimeBy(2_000)
            controls.assertIsDisplayed()
            compose.mainClock.advanceTimeBy(1_300)
            controls.assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        tapExposedArtwork()
        compose.onNodeWithContentDescription("退出沉浸播放").performClick()
        compose.runOnIdle { assertFalse(immersive.value) }
    }

    @Test
    fun fluidImmersiveTimeFollowsPauseAndCoverControlsWithoutMovingLyricsOrSeeking() {
        val originalCoverStyle = MeloraSettings.playerCoverStyle.value
        val originalDiffusion = MeloraSettings.playerCoverDiffusion.value
        val position = mutableLongStateOf(2_000L)
        val playing = mutableStateOf(true)
        val seekRequests = mutableListOf<Long>()
        try {
            MeloraSettings.updatePlayerCoverStyle(PlayerCoverStyle.FluidGlow)
            showPlayer(
                viewport = portrait, observeCoverStyle = true, simulateSystemBars = true,
                positionOverride = position, playing = playing, onSeek = { seekRequests.add(it) },
            )
            compose.onNodeWithTag("player-seek-slider", useUnmergedTree = true).assertIsDisplayed()
            compose.runOnIdle { immersive.value = true }
            val artwork = compose.onNodeWithTag("player-artwork")
            val lyric = compose.onNodeWithText("慢慢听见海风", useUnmergedTree = true)
            val controls = compose.onNodeWithTag("immersive-playback-controls")
            val initialTime = compose.onNodeWithText("00:02 / 03:00", useUnmergedTree = true)
            val updatedTime = compose.onNodeWithText("00:03 / 03:00", useUnmergedTree = true)
            compose.awaitStable(artwork)
            compose.mainClock.autoAdvance = false
            for (style in listOf(PlayerCoverStyle.FluidGlow, PlayerCoverStyle.LiquidPlanet)) {
                compose.runOnIdle {
                    MeloraSettings.updatePlayerCoverStyle(style)
                    position.longValue = 2_000L
                    playing.value = true
                }
                compose.mainClock.advanceTimeBy(500L)
                initialTime.assertDoesNotExist()
                lyric.assertIsDisplayed()
                val originalLayout = compose.boundsInSameFrame(artwork, lyric)

                artwork.performTouchInput { click(percentOffset(0.5f, 0.84f)) }
                compose.mainClock.advanceTimeBy(500L)
                controls.assertIsDisplayed()
                initialTime.assertIsDisplayed()
                assertEquals(originalLayout, compose.boundsInSameFrame(artwork, lyric))
                compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                    .assertCountEquals(0)

                compose.mainClock.advanceTimeBy(3_000L)
                controls.assertDoesNotExist()
                initialTime.assertDoesNotExist()
                compose.runOnIdle { position.longValue = 3_000L }
                compose.mainClock.advanceTimeBy(500L)
                updatedTime.assertDoesNotExist()

                compose.runOnIdle { playing.value = false }
                compose.mainClock.advanceTimeBy(500L)
                updatedTime.assertIsDisplayed()
                controls.assertDoesNotExist()
                assertEquals(originalLayout, compose.boundsInSameFrame(artwork, lyric))
                compose.runOnIdle { assertTrue(seekRequests.isEmpty()) }
            }
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.updatePlayerCoverStyle(originalCoverStyle, originalDiffusion)
        }
    }

    @Test
    fun originalCoversKeepImmersiveTimeVisibleDuringPlayback() {
        val originalCoverStyle = MeloraSettings.playerCoverStyle.value
        val originalDiffusion = MeloraSettings.playerCoverDiffusion.value
        try {
            showPlayer(
                viewport = portrait, observeCoverStyle = true, simulateSystemBars = true,
                playing = mutableStateOf(true),
            )
            compose.runOnIdle { immersive.value = true }
            compose.awaitStable("player-artwork")
            val time = compose.onNodeWithText("00:02 / 03:00", useUnmergedTree = true)
            for (style in listOf(PlayerCoverStyle.Default, PlayerCoverStyle.Circle, PlayerCoverStyle.Vinyl)) {
                compose.runOnIdle { MeloraSettings.updatePlayerCoverStyle(style) }
                time.assertIsDisplayed()
            }
        } finally {
            MeloraSettings.updatePlayerCoverStyle(originalCoverStyle, originalDiffusion)
        }
    }

    @Test
    fun allThreePagesStayReachableAndLeavingCoverClearsTemporaryControls() {
        showPlayer(viewport = portrait)
        compose.runOnIdle { immersive.value = true }
        compose.onNodeWithTag("player-artwork").performClick()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("immersive-playback-controls").assertDoesNotExist()
        compose.runOnIdle { assertTrue(immersive.value) }
        compose.onNodeWithTag("player-pages").performTouchInput { swipeRight() }
        compose.onNodeWithTag("player-artwork").assertIsDisplayed()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeRight() }
        compose.runOnIdle { assertTrue(immersive.value) }
        compose.onNodeWithTag("immersive-track-notes").assertIsDisplayed()
        compose.onNodeWithTag("player-transport").assertDoesNotExist()
    }

    @Test
    fun immersiveOverridesStatusBarSettingWithoutPersistingIt() {
        val original = MeloraSettings.hideStatusBar.value
        try {
            MeloraSettings.hideStatusBar.value = false
            showPlayer()
            compose.runOnIdle { immersive.value = true }
            compose.waitUntil(5_000) {
                ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.statusBars()) == false
            }
            assertFalse(MeloraSettings.hideStatusBar.value)
            compose.runOnIdle { immersive.value = false }
            compose.waitUntil(5_000) {
                ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
            }
        } finally { MeloraSettings.hideStatusBar.value = original }
    }

    @Test
    fun entryCanReverseMidFlightWithoutReplacingArtworkOrLeavingLayoutOffset() {
        showPlayer(motionEnabled = true, viewport = portrait)
        // 冻结Compose时钟前先等原生窗口完成首帧布局，否则比较的是两个不同宿主尺寸。
        compose.awaitStable("player-pages")
        compose.awaitStable("player-artwork")
        val original = compose.onNodeWithTag("player-artwork").fetchSemanticsNode()
        val originalCenter = original.boundsInRoot.center
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { immersive.value = true }
        compose.mainClock.advanceTimeBy(160)
        val during = compose.onNodeWithTag("player-artwork").fetchSemanticsNode()
        assertEquals("封面必须沿用同一节点", original.id, during.id)
        val duringCenter = during.boundsInRoot.center
        assertTrue("进入沉浸时封面应上移: original=$originalCenter during=$duringCenter", duringCenter.y < originalCenter.y)
        compose.runOnIdle { immersive.value = false }
        compose.mainClock.advanceTimeBy(1_600)
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) {
            kotlin.math.abs(compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot.center.y - originalCenter.y) < 2f
        }
        val restored = compose.onNodeWithTag("player-artwork").fetchSemanticsNode()
        assertEquals(original.id, restored.id)
        assertEquals(originalCenter.x, restored.boundsInRoot.center.x, 1f)
    }

    // API 30 起可以独立设置系统栏的当前内距和忽略可见性的内距。
    private fun dispatchPlayerBars(statusVisible: Boolean, navigationVisible: Boolean = statusVisible, imeBottom: Int = 0) {
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        val statusInsets = Insets.of(0, 24, 0, 0)
        val navigationInsets = Insets.of(0, 0, 0, 48)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(status, if (statusVisible) statusInsets else Insets.NONE)
            .setInsets(navigation, if (navigationVisible) navigationInsets else Insets.NONE)
            .setInsetsIgnoringVisibility(status, statusInsets)
            .setInsetsIgnoringVisibility(navigation, navigationInsets)
            .setVisible(status, statusVisible)
            .setVisible(navigation, navigationVisible)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imeBottom))
            .setVisible(WindowInsetsCompat.Type.ime(), imeBottom > 0)
            .build()
        ViewCompat.dispatchApplyWindowInsets(view, insets)
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun hiddenStatusBarKeepsPortraitPlayerStillOnFocusReturn() =
        verifyTransientStatusBar(DpSize(360.dp, 780.dp))

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun hiddenStatusBarKeepsLandscapePlayerStillOnFocusReturn() =
        verifyTransientStatusBar(DpSize(780.dp, 360.dp))

    private fun verifyTransientStatusBar(viewport: DpSize) {
        val original = MeloraSettings.hideStatusBar.value
        try {
            MeloraSettings.hideStatusBar.value = true
            showPlayer(motionEnabled = true, viewport = viewport, simulateSystemBars = true)
            compose.runOnIdle { dispatchPlayerBars(statusVisible = false, navigationVisible = true) }
            compose.awaitStable("player-artwork")
            val nodes = listOf("player-heading", "player-artwork", "player-pages", "player-transport")
                .map { compose.onNodeWithTag(it) }.toTypedArray()
            val initial = compose.boundsInSameFrame(*nodes)
            compose.mainClock.autoAdvance = false
            // 从带键盘的窗口切回播放器，状态栏、输入法和导航栏可能分批恢复。
            for ((status, navigation, ime) in listOf(Triple(true, true, 160), Triple(false, false, 0), Triple(false, true, 0))) {
                compose.runOnIdle { dispatchPlayerBars(status, navigation, ime) }
                repeat(20) {
                    compose.mainClock.advanceTimeByFrame()
                    assertEquals("系统栏不应挤动播放页，状态栏=$status，导航栏=$navigation，帧=$it",
                        initial, compose.boundsInSameFrame(*nodes))
                }
            }
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.hideStatusBar.value = original
        }
    }

    private fun withSimulatedPortraitPlayer(
        playerVisible: State<Boolean>? = null,
        verify: (SemanticsNodeInteraction) -> Unit,
    ) {
        val originalMiniLyrics = MeloraSettings.miniLyricsEnabled.value
        val originalHideStatusBar = MeloraSettings.hideStatusBar.value
        try {
            MeloraSettings.miniLyricsEnabled.value = true
            MeloraSettings.hideStatusBar.value = false
            showPlayer(
                motionEnabled = true, viewport = portrait,
                simulateSystemBars = true, playerVisible = playerVisible,
            )
            compose.runOnIdle { dispatchPlayerBars(statusVisible = true) }
            verify(compose.onNodeWithTag("player-artwork"))
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.miniLyricsEnabled.value = originalMiniLyrics
            MeloraSettings.hideStatusBar.value = originalHideStatusBar
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun portraitArtworkMovesUpWhenNavigationInsetsClearAndRestoresAfterReversal() =
        withSimulatedPortraitPlayer { cover ->
            val original = compose.awaitStable(cover).center

            compose.mainClock.autoAdvance = false
            compose.runOnIdle {
                immersive.value = true
                dispatchPlayerBars(statusVisible = false)
            }
            repeat(2) {
                compose.mainClock.advanceTimeByFrame()
                val early = compose.boundsInSameFrame(cover).single().center
                assertTrue("系统栏消失时封面向下跳动，原位置=$original，当前位置=$early", early.y <= original.y + 1f)
            }
            compose.mainClock.advanceTimeBy(128)
            val during = compose.boundsInSameFrame(cover).single().center
            assertTrue("进入沉浸 160ms 时封面应上移，原位置=$original，当前位置=$during", during.y < original.y)

            compose.runOnIdle {
                immersive.value = false
                dispatchPlayerBars(statusVisible = true)
            }
            compose.mainClock.advanceTimeBy(1_600)
            val restored = compose.boundsInSameFrame(cover).single().center
            assertEquals(original.x, restored.x, 1f)
            assertEquals(original.y, restored.y, 1f)
        }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun portraitPosterDoesNotPushLyricsAtTheEndOfImmersion() {
        val original = MeloraSettings.miniLyricsEnabled.value
        try {
            MeloraSettings.miniLyricsEnabled.value = false
            showPlayer(motionEnabled = true, viewport = DpSize(360.dp, 780.dp), simulateSystemBars = true)
            val heading = compose.onNodeWithTag("player-poster-heading")
            val focus = compose.onNodeWithText("慢慢听见海风", useUnmergedTree = true)
            val normal = compose.awaitStable(heading)
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { immersive.value = true }
            compose.mainClock.advanceTimeBy(144)
            val frames = List(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.boundsInSameFrame(focus).single()
            }
            assertTrue("歌词淡入时就应在最终位置，轨迹=$frames",
                frames.all { !it.isEmpty && abs(it.center.y - frames.last().center.y) <= 3f })
            compose.runOnIdle { immersive.value = false }
            compose.mainClock.advanceTimeBy(64)
            assertEquals("收起时应保持正文字号", frames.last().height,
                compose.boundsInSameFrame(focus).single().height, 1f)
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag("player-mini-lyrics").assertDoesNotExist()
            assertEquals(normal, compose.boundsInSameFrame(heading).single())
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.miniLyricsEnabled.value = original
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun portraitPreviewResizesTheCurrentLineContinuouslyInBothDirections() =
        withSimulatedPortraitPlayer {
            val focus = compose.onNodeWithText("慢慢听见海风", useUnmergedTree = true)
            val normal = compose.awaitStable(focus).height
            val step = with(focus.fetchSemanticsNode().layoutInfo.density) { 6.dp.toPx() }
            compose.mainClock.autoAdvance = false
            for (enter in listOf(true, false)) {
                val initial = compose.boundsInSameFrame(focus).single().height
                compose.runOnIdle { immersive.value = enter }
                val heights = listOf(initial) + List(36) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.boundsInSameFrame(focus).single().height
                }
                assertTrue("当前句字号突变，进入=$enter，高度=$heights",
                    heights.zipWithNext().all { (a, b) -> abs(a - b) <= step })
                compose.mainClock.advanceTimeBy(1_000)
                val end = compose.boundsInSameFrame(focus).single().height
                if (enter) assertTrue(end > normal) else assertEquals(normal, end, 1f)
            }
        }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun portraitLyricFocusReturnsWithoutDippingBelowItsNormalPosition() =
        verifyPortraitLyricReturn(DpSize(360.dp, 780.dp))

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun largePortraitLyricFocusReturnsWithoutOvershoot() =
        verifyPortraitLyricReturn(DpSize(640.dp, 900.dp))

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun vinylPortraitLyricFocusReturnsWithoutOvershoot() =
        verifyPortraitLyricReturn(DpSize(360.dp, 780.dp), PlayerCoverStyle.Vinyl)

    private fun verifyPortraitLyricReturn(
        viewport: DpSize,
        style: PlayerCoverStyle = PlayerCoverStyle.Circle,
    ) {
        val originalMiniLyrics = MeloraSettings.miniLyricsEnabled.value
        val originalHideStatusBar = MeloraSettings.hideStatusBar.value
        val activeText = "沿着海边走过那条长街一路听见远方的灯火与潮声"
        val lines = List(20) { index ->
            LyricLine(index * 5_000L, if (index == 8) activeText else "夜航第 ${index + 1} 句")
        }
        try {
            MeloraSettings.miniLyricsEnabled.value = true
            MeloraSettings.hideStatusBar.value = true
            showPlayer(
                motionEnabled = true,
                viewport = viewport,
                artworkStyle = style,
                linesOverride = mutableStateOf(lines),
                positionMs = 42_000L,
                simulateSystemBars = true,
            )
            val focus = compose.onNodeWithText(activeText, useUnmergedTree = true)
            compose.runOnIdle { dispatchPlayerBars(statusVisible = false, navigationVisible = true) }
            val normalY = compose.awaitStable(focus).center.y
            compose.mainClock.autoAdvance = false
            fun transition(enter: Boolean, start: Float): Float {
                val label = if (enter) "进入" else "退出"
                compose.runOnIdle {
                    immersive.value = enter
                    if (enter) dispatchPlayerBars(statusVisible = false)
                }
                val during = List(36) { frameIndex ->
                    if (!enter && frameIndex == 7) {
                        compose.runOnIdle { dispatchPlayerBars(statusVisible = false, navigationVisible = true) }
                    }
                    compose.mainClock.advanceTimeByFrame()
                    val bounds = compose.boundsInSameFrame(focus).single()
                    assertFalse("${label}沉浸第 ${frameIndex + 1} 帧丢失当前歌词", bounds.isEmpty)
                    bounds.center.y
                }
                compose.mainClock.advanceTimeBy(1_000)
                val end = compose.boundsInSameFrame(focus).single().center.y
                val trajectory = listOf(start) + during + end
                val direction = if (end >= start) 1f else -1f
                var furthest = 0f
                for (y in trajectory) {
                    val travelled = (y - start) * direction
                    assertTrue("${label}时当前句不应折返，轨迹=$trajectory", travelled >= furthest - 4f)
                    furthest = maxOf(travelled, furthest)
                }
                val maximumStep = maxOf(5f, abs(end - start) * 0.24f)
                assertTrue("${label}时当前句不能突然跳位，轨迹=$trajectory",
                    trajectory.zipWithNext().all { (before, after) -> abs(before - after) <= maximumStep })
                return end
            }
            val immersiveY = transition(enter = true, start = normalY)
            assertEquals(normalY, transition(enter = false, start = immersiveY), 1f)
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.miniLyricsEnabled.value = originalMiniLyrics
            MeloraSettings.hideStatusBar.value = originalHideStatusBar
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun portraitExitAfterImmersiveLayoutRecreationDoesNotOvershoot() {
        val visible = mutableStateOf(true)
        withSimulatedPortraitPlayer(playerVisible = visible) { cover ->
            val normal = compose.awaitStable(cover).center
            compose.runOnIdle { visible.value = false }
            cover.assertDoesNotExist()
            // 保留宿主的沉浸状态，让重新创建的竖屏播放器直接从沉浸布局开始。
            compose.runOnIdle {
                immersive.value = true
                visible.value = true
            }
            cover.assertExists()
            compose.runOnIdle { dispatchPlayerBars(statusVisible = false) }
            val start = compose.awaitStable(cover).center
            assertTrue("沉浸封面应在普通位置上方，沉浸位置=$start，普通位置=$normal", start.y < normal.y)

            compose.mainClock.autoAdvance = false
            compose.runOnIdle {
                immersive.value = false
                dispatchPlayerBars(statusVisible = true)
            }
            repeat(24) {
                compose.mainClock.advanceTimeByFrame()
                val during = compose.boundsInSameFrame(cover).single().center
                assertTrue("退出时封面越过普通位置，普通位置=$normal，当前位置=$during", during.y <= normal.y + 1f)
            }
            compose.mainClock.advanceTimeBy(1_600)
            val restored = compose.boundsInSameFrame(cover).single().center
            assertEquals(normal.x, restored.x, 1f)
            assertEquals(normal.y, restored.y, 1f)
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun immersiveCoverAndFullLyricsKeepTheirFocusAcrossTransientInsets() =
        withSimulatedPortraitPlayer { cover ->
            compose.runOnIdle {
                immersive.value = true
                dispatchPlayerBars(statusVisible = false, navigationVisible = true)
            }
            val pages = compose.onNodeWithTag("player-pages")
            val focus = compose.onNodeWithText("慢慢听见海风", useUnmergedTree = true)
            fun verifyStable(vararg nodes: SemanticsNodeInteraction) {
                compose.awaitStable(nodes.first())
                val initial = compose.boundsInSameFrame(*nodes)
                compose.mainClock.autoAdvance = false
                for ((bars, ime) in listOf(false to 0, true to 200, true to 0, false to 0)) {
                    compose.runOnIdle { dispatchPlayerBars(statusVisible = bars, imeBottom = ime) }
                    for (step in listOf(16L, 96L, 600L)) {
                        compose.mainClock.advanceTimeBy(step)
                        assertEquals("临时系统栏或键盘不应移动歌词，bars=$bars ime=$ime step=$step",
                            initial, compose.boundsInSameFrame(*nodes))
                    }
                }
                compose.mainClock.autoAdvance = true
            }
            verifyStable(cover, pages, focus)
            compose.runOnIdle { dispatchPlayerBars(statusVisible = true) }
            pages.performTouchInput { swipeLeft() }
            verifyStable(compose.onNodeWithTag("player-full-lyrics"), pages, focus)
        }

    @Test
    fun shortViewportDoesNotSqueezeExitOrPlaybackButtonsInsideSmallArtwork() {
        showPlayer(compact = true)
        compose.runOnIdle { immersive.value = true }
        compose.onNodeWithTag("player-artwork").performClick()
        val buttons = listOf("上一首", "播放", "下一首", "退出沉浸播放")
            .map { compose.onNodeWithContentDescription(it).assertIsDisplayed() }
        val bounds = compose.boundsInSameFrame(*buttons.toTypedArray())
        assertTrue("控制按钮应同时可见，实际位置=$bounds", bounds.none { it.isEmpty })
        buttons.last().performTouchInput { click(center) }
        compose.runOnIdle { assertFalse(immersive.value) }
    }

    @Test
    fun immersiveNotesKeepFullMetadataAndExistingAlbumArtistCallbacks() {
        val track = UiTrack("notes", "这是一个需要完整展示而不能截断的长歌曲名字", "测试歌手", "完整专辑名字")
        val specification = AudioSpecification("audio/flac", 192_000, 4_812_000, bitDepth = 24)
        val clicked = mutableListOf<String>()
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                ImmersiveTrackNotes(track, "网易云音乐", specification, "播放源：缓存",
                    { clicked += "album:$it" }, { clicked += "artist:$it" },
                    onOpenAudioSignal = { clicked += "signal" })
            }
        }
        compose.onNodeWithText(track.title).assertIsDisplayed()
        compose.onNodeWithTag("immersive-artist").performScrollTo().performClick()
        compose.onNodeWithTag("immersive-album").performScrollTo().performClick()
        compose.onNodeWithText("HI-RES").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("24-bit · 192 kHz · FLAC · 4,812 kbps").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("音源档位：母带").assertDoesNotExist()
        assertEquals(listOf("artist:${track.artist}", "album:${track.album}", "signal"), clicked)
    }

    @Test
    fun portraitImmersionDoesNotComposeTheTitleWatermark() {
        showPlayer(viewport = portrait)
        compose.runOnIdle { immersive.value = true }
        compose.onNodeWithTag("immersive-title-watermark").assertDoesNotExist()
    }

    @Test
    fun landscapeKeepsWatermarkOnlyInImmersiveMode() {
        showPlayer(viewport = DpSize(720.dp, 360.dp))
        compose.onNodeWithTag("immersive-title-watermark").assertDoesNotExist()
        compose.runOnIdle { immersive.value = true }
        compose.onNodeWithTag("immersive-title-watermark").assertExists()
        compose.runOnIdle { immersive.value = false }
        compose.onNodeWithTag("immersive-title-watermark").assertDoesNotExist()
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun phoneLandscapeArtworkStaysOnTheLeftDuringImmersiveTransitions() =
        verifyLandscapeTransition(DpSize(720.dp, 360.dp), PlayerCoverStyle.Default, "player-compact-tab-0")

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun expandedLandscapeArtworkStaysOnTheLeftDuringImmersiveTransitions() =
        verifyLandscapeTransition(DpSize(1000.dp, 640.dp), PlayerCoverStyle.Circle, "player-page-tab-0")

    private fun verifyLandscapeTransition(viewport: DpSize, style: PlayerCoverStyle, informationTab: String) {
        val originalHideStatusBar = MeloraSettings.hideStatusBar.value
        val sourceColor = Color(0xFFE92768)
        val artworkFile = File.createTempFile(
            "landscape-artwork-", ".png", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        )
        try {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(sourceColor.toArgb())
                artworkFile.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            MeloraSettings.hideStatusBar.value = false
            showPlayer(
                motionEnabled = true, viewport = viewport, artworkStyle = style,
                artworkUrl = artworkFile.toURI().toString(), simulateSystemBars = true,
            )
            compose.runOnIdle { dispatchPlayerBars(statusVisible = true) }
            val tab = compose.onNodeWithTag(informationTab)
            compose.awaitStable(tab)
            tab.performClick()
            compose.awaitStable("player-page-0")
            tab.assertIsSelected()
            val cover = compose.onNodeWithTag("player-artwork")
            val coverPage = compose.onNodeWithTag("player-page-1")
            val viewportBounds = compose.awaitStable("immersive-test-viewport")
            val normal = compose.awaitStable(cover)
            val transport = compose.onNodeWithTag("player-transport")
            val initialTransport = compose.awaitStable(transport)
            compose.waitUntil(5_000) { coversSameColor(coverPixel(cover), sourceColor) }
            val normalArtworkId = cover.fetchSemanticsNode().id

            compose.mainClock.autoAdvance = false
            compose.runOnIdle {
                immersive.value = true
                dispatchPlayerBars(statusVisible = false, navigationVisible = true)
            }
            val entering = captureLandscapeFrames(cover, sourceColor) {
                dispatchPlayerBars(statusVisible = false)
            }
            val full = settleLandscapeCover(cover)
            assertLandscapeHandoff("进入沉浸", normal, full, entering, viewportBounds.center.x)
            coverPage.assertIsDisplayed()
            compose.onAllNodesWithTag("player-artwork").assertCountEquals(1)
            assertEquals(normalArtworkId, cover.fetchSemanticsNode().id)
            transport.assertIsNotDisplayed()

            // 用界面按钮触发退出，之后立即恢复系统栏，验证反向路径。
            cover.performClick()
            compose.mainClock.advanceTimeBy(160)
            compose.onNodeWithContentDescription("退出沉浸播放").assertIsDisplayed().performClick()
            compose.runOnIdle { dispatchPlayerBars(statusVisible = true) }
            val exiting = captureLandscapeFrames(cover, sourceColor)
            val restored = settleLandscapeCover(cover)
            assertLandscapeHandoff("退出沉浸", full, restored, exiting, viewportBounds.center.x)
            assertEquals(normal.center.x, restored.center.x, 2f)
            assertEquals(normal.center.y, restored.center.y, 2f)
            assertEquals(normal.width, restored.width, 2f)
            assertEquals(normalArtworkId, cover.fetchSemanticsNode().id)
            assertEquals(initialTransport.center.y, compose.awaitStable(transport).center.y, 2f)
            tab.assertIsSelected()
        } finally {
            compose.mainClock.autoAdvance = true
            MeloraSettings.hideStatusBar.value = originalHideStatusBar
            artworkFile.delete()
        }
    }

    private fun captureLandscapeFrames(
        cover: SemanticsNodeInteraction,
        sourceColor: Color,
        onNavigationChanged: (() -> Unit)? = null,
    ): List<Rect> = List(24) { index ->
        if (index == 8 && onNavigationChanged != null) compose.runOnIdle(onNavigationChanged)
        compose.mainClock.advanceTimeByFrame()
        if (index < 4) {
            val pixel = coverPixel(cover)
            assertTrue("第 ${index + 1} 帧应继续显示源图，实际颜色=$pixel", coversSameColor(pixel, sourceColor))
        }
        compose.boundsInSameFrame(cover).single()
    }

    private fun coverPixel(cover: SemanticsNodeInteraction): Color {
        val image = cover.captureToImage()
        // 取上方三分之一的像素，避开沉浸态封面中央的播放按钮。
        return image.toPixelMap(image.width / 2, image.height / 3, width = 1, height = 1)[0, 0]
    }

    private fun coversSameColor(actual: Color, expected: Color): Boolean =
        maxOf(abs(actual.red - expected.red), abs(actual.green - expected.green), abs(actual.blue - expected.blue)) < 0.04f

    private fun settleLandscapeCover(cover: SemanticsNodeInteraction): Rect {
        compose.mainClock.advanceTimeBy(1_000)
        return compose.boundsInSameFrame(cover).single()
    }

    private fun assertLandscapeHandoff(label: String, start: Rect, end: Rect, frames: List<Rect>, viewportCenterX: Float) {
        val track = listOf(start) + frames + end
        assertTrue("$label 时封面应保持可见且位于左栏，轨迹=$track",
            track.all { !it.isEmpty && it.center.x < viewportCenterX })
        val sizeChange = abs(end.width - start.width)
        val centerChange = (end.center - start.center).getDistance()
        val allowedStep = maxOf(5f, centerChange * 0.32f)
        val allowedResize = maxOf(5f, sizeChange * 0.32f)
        assertTrue("$label 时封面不应在相邻帧之间跳位或突变大小，轨迹=$track",
            track.zipWithNext().all { (previous, next) ->
                (next.center - previous.center).getDistance() <= allowedStep &&
                    abs(next.width - previous.width) <= allowedResize
            })
        val interior = (minOf(start.width, end.width) + 3f)..(maxOf(start.width, end.width) - 3f)
        assertTrue("$label 应包含介于起始和结束尺寸之间的动画帧，轨迹=$track",
            frames.any { it.width in interior })
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun expandedLandscapeKeepsImmersivePagesReachableAfterTransition() {
        showPlayer(motionEnabled = true, viewport = DpSize(1000.dp, 640.dp), simulateSystemBars = true)
        compose.awaitStable("player-artwork")
        compose.runOnIdle {
            immersive.value = true
            dispatchPlayerBars(statusVisible = false)
        }
        val cover = compose.onNodeWithTag("player-artwork")
        compose.awaitStable(cover)
        val pages = compose.onNodeWithTag("player-pages")
        pages.performTouchInput { swipeLeft() }
        compose.awaitStable("player-page-2")
        compose.onNodeWithTag("player-stage-lyrics", useUnmergedTree = true).assertIsDisplayed()
        pages.performTouchInput { swipeRight() }
        compose.awaitStable(cover)
        pages.performTouchInput { swipeRight() }
        compose.awaitStable("immersive-track-notes")
        pages.performTouchInput { swipeLeft() }
        compose.awaitStable(cover)
        cover.performClick()
        compose.awaitStable(compose.onNodeWithContentDescription("退出沉浸播放"))
    }

    @Test
    fun miniControlsDispatchExistingPlaybackActionsAndExit() {
        val actions = mutableListOf<String>()
        compose.setContent {
            PlayerAppearanceProvider(dark = false) {
                Box(Modifier.fillMaxSize()) {
                    ImmersivePlaybackControls(false, { actions += "previous" }, { actions += "toggle" },
                        { actions += "next" }, { actions += "exit" })
                }
            }
        }
        val controls = listOf(
            "上一首" to "previous", "播放" to "toggle", "下一首" to "next", "退出沉浸播放" to "exit",
        )
        controls.forEachIndexed { index, (label, _) ->
            compose.onNodeWithContentDescription(label).assertIsDisplayed().performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(controls.take(index + 1).map { it.second }, actions) }
        }
    }

    @Test fun desktopLyricShortcutTogglesWithoutChangingToolbarGeometry() {
        val enabled = mutableStateOf(false)
        val requests = mutableListOf<Boolean>()
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                LyricsToolsPanel(true, emptyList(), LyricsUiConfig(), {}, {}, enabled.value) {
                    requests += it
                    enabled.value = it
                }
            }
        }
        val off = compose.onNodeWithContentDescription("开启桌面歌词")
        off.assertIsDisplayed().assertIsNotSelected()
        val before = off.fetchSemanticsNode().boundsInRoot
        off.performClick()
        val on = compose.onNodeWithContentDescription("关闭桌面歌词")
        on.assertIsDisplayed().assertIsSelected()
        assertEquals(before, on.fetchSemanticsNode().boundsInRoot)
        on.performClick()
        compose.onNodeWithContentDescription("开启桌面歌词").assertIsNotSelected()
        compose.runOnIdle { assertEquals(listOf(true, false), requests) }
    }

    @Test fun lyricFormatButtonsKeepTheirBoundsAcrossSelectionAndInkMode() {
        val previousInk = MeloraAppearance.isEInk
        val config = mutableStateOf(LyricsUiConfig(isWordLiftEnabled = false))
        val dark = mutableStateOf(false)
        val lines = listOf(LyricLine(0, "晨光", words = listOf(LyricWord("晨光", 0, 1_500))))
        try {
            MeloraAppearance.isEInk = false
            compose.setContent {
                PlayerAppearanceProvider(dark = dark.value) {
                    Box(Modifier.background(LocalPlayerColors.current.background).testTag("lyric-tools")) {
                        LyricsToolsPanel(true, lines, config.value, { config.value = it }, {}, false, {})
                    }
                }
            }
            val controls = listOf("居中对齐", "加粗歌词", "虚化非当前歌词", "逐字微浮起")
                .map { compose.onNodeWithContentDescription(it) }
            val toolbar = compose.onNodeWithTag("lyric-tools")
            fun capture(name: String) {
                if (android.os.Build.VERSION.SDK_INT < 28) return
                val bitmap = toolbar.captureToImage().asAndroidBitmap()
                File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "lyric-tools-$name.png")
                    .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            compose.awaitStable(toolbar)
            fun bounds() = compose.boundsInSameFrame(*controls.toTypedArray())
            val initial = bounds()
            controls.forEach { it.assertIsEnabled().assertIsNotSelected().performClick().assertIsSelected() }
            assertEquals(initial, bounds())
            capture("light")
            compose.runOnIdle { dark.value = true }
            controls.take(2).forEach { it.performClick().assertIsNotSelected() }
            assertEquals(initial, bounds())
            capture("dark")
            compose.runOnIdle { MeloraAppearance.isEInk = true }
            controls.take(2).forEach { it.assertIsEnabled() }
            controls.drop(2).forEach { it.assertIsNotEnabled().assertIsNotSelected() }
            assertEquals(initial, bounds())
            capture("ink")
        } finally {
            MeloraAppearance.isEInk = previousInk
        }
    }

    @Test fun wordLiftFollowsRealTimingsWithoutChangingTheSavedPreference() {
        val original = MeloraSettings.playerLyrics.value
        val previousInk = MeloraAppearance.isEInk
        val plain = listOf(LyricLine(0, "晨光"), LyricLine(3_000, "海风"))
        val simulated = PlayerLyric("a", "", "", plain, "fixture").withSimulatedWords(6_000).lines
        val mixed = listOf(simulated.first(), plain.last().copy(words = listOf(LyricWord("海风", 3_000, 6_000))))
        val lines = mutableStateOf(simulated)
        try {
            MeloraAppearance.isEInk = false
            MeloraSettings.playerLyrics.value = original.copy(isWordLiftEnabled = true)
            showPlayer(viewport = portrait, linesOverride = lines, motionEnabled = true)
            compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
            compose.onNodeWithContentDescription("展开歌词设置").performClick()
            val lift = compose.onNodeWithContentDescription("逐字微浮起").performScrollTo()
            lift.assertIsDisplayed().assertIsNotEnabled().assertIsNotSelected()
            val before = lift.fetchSemanticsNode().boundsInRoot
            assertEquals("需要原始逐字时间", lift.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            lift.performTouchInput { click(center) }
            compose.runOnIdle {
                assertTrue(MeloraSettings.playerLyrics.value.isWordLiftEnabled)
                lines.value = mixed
            }
            lift.assertIsEnabled().assertIsSelected()
            assertEquals(before, lift.fetchSemanticsNode().boundsInRoot)
            compose.runOnIdle { MeloraAppearance.isEInk = true }
            lift.assertIsNotEnabled().assertIsNotSelected()
            assertEquals("墨水屏模式下关闭", lift.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            compose.runOnIdle { MeloraAppearance.isEInk = false }
            lift.assertIsSelected().performClick().assertIsNotSelected()
            compose.runOnIdle { lines.value = plain }
            lift.assertIsNotEnabled()
            compose.runOnIdle { lines.value = mixed }
            lift.assertIsEnabled().assertIsNotSelected()
        } finally {
            MeloraAppearance.isEInk = previousInk
            MeloraSettings.updatePlayerLyrics(original)
        }
    }

    @Test fun desktopLyricShortcutReflectsSharedSettingsWithoutMovingPlayerContent() {
        val original = MeloraSettings.showDesktopLyrics.value
        try {
            MeloraSettings.showDesktopLyrics.value = false
            showPlayer(viewport = portrait)
            compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
            val before = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
            val ink = DarkPlayerColors.textPrimary
            assertEquals(ink.copy(alpha = 0.85f), textLayout("词").layoutInput.style.color)
            compose.onNodeWithContentDescription("展开歌词设置").performClick()
            assertEquals(ink, textLayout("词").layoutInput.style.color)
            compose.onNodeWithContentDescription("开启桌面歌词").assertIsDisplayed().assertIsNotSelected()
            compose.runOnIdle { MeloraSettings.showDesktopLyrics.value = true }
            compose.onNodeWithContentDescription("关闭桌面歌词").assertIsSelected()
            assertEquals(before, compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithContentDescription("收起歌词设置").performClick()
            compose.onNodeWithContentDescription("展开歌词设置").assertIsDisplayed()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription("关闭桌面歌词").fetchSemanticsNodes().isEmpty()
            }
        } finally { MeloraSettings.showDesktopLyrics.value = original }
    }

    @Test fun lyricFontPreferenceSurvivesPlayerDisposalAndKeepsOtherOptions() {
        val original = MeloraSettings.playerLyrics.value
        val visible = mutableStateOf(true)
        try {
            MeloraSettings.updatePlayerLyrics(LyricsUiConfig(22f, true, true, true))
            showPlayer(viewport = portrait, playerVisible = visible)
            compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
            compose.onNodeWithContentDescription("展开歌词设置").performClick()
            compose.onNodeWithContentDescription("增大字号，当前22sp").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(LyricsUiConfig(24f, true, true, true), MeloraSettings.playerLyrics.value) }
            compose.runOnIdle { visible.value = false }
            compose.onNodeWithTag("player-pages").assertDoesNotExist()
            compose.runOnIdle { visible.value = true }
            compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
            compose.onNodeWithContentDescription("展开歌词设置").performClick()
            compose.onNodeWithContentDescription("增大字号，当前24sp").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("重置字号，恢复22sp").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(LyricsUiConfig(22f, true, true, true), MeloraSettings.playerLyrics.value) }
        } finally { MeloraSettings.updatePlayerLyrics(original) }
    }

    @Test fun lyricSourceMenuKeepsTheExistingPageGeometryAndCannotWriteAnOnlineTrack() {
        showPlayer(viewport = portrait)
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        val before = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("展开歌词设置").performClick()
        val after = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
        assertEquals(before.height, after.height, 1f)
        compose.onNodeWithContentDescription("歌词来源与写入").performClick()
        val sheet = compose.onNodeWithTag("lyrics-source-sheet").assertIsDisplayed()
        compose.onNodeWithTag("lyrics-source-write").assertDoesNotExist()
        compose.onAllNodesWithText("晚风与海 · 测试歌手").assertCountEquals(1)
        compose.onNodeWithTag("lyrics-source-confirm-write").assertDoesNotExist()
        val sheetView = (sheet.fetchSemanticsNode().root as ViewRootForTest).view
        compose.waitUntil("歌词来源窗口获得焦点", 5_000) {
            compose.runOnUiThread { sheetView.hasWindowFocus() }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil("返回键关闭歌词来源窗口", 5_000) {
            compose.onAllNodesWithTag("lyrics-source-sheet").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("player-pages").assertIsDisplayed()
        compose.runOnIdle { assertFalse(immersive.value) }
    }

    @Test fun matchedWordsStaySelectedWhenTheMixedLyricSheetReopensBeforePlayback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "mixed-sheet").put("name", "测试"))
        val track = UiTrack.fromOnline(song)
        val file = LocalPlaybackFile(File(context.cacheDir, "mixed-sheet.mp3").toURI().toString(), null)
        val key = SourceResolver.LYRIC_LOOKUP_PREFIX + track.audioUid
        OnlineCache.put(key, OnlineLyric("[00:01]甲\n[00:02]乙", lxlyric = "[00:01]<0,500>甲", source = song.source, song = song))
        val visible = mutableStateOf(true)
        val matched = compose.onNodeWithTag("lyrics-source-matched")
        fun awaitSelection(node: SemanticsNodeInteraction) = compose.waitUntil("等待歌词选择落盘", 5_000) {
            runCatching { node.assertIsSelected().assertIsEnabled() }.isSuccess
        }
        try {
            compose.setContent {
                if (visible.value) PlayerAppearanceProvider(dark = true) { LyricsSourceSheet(track, file) {} }
            }
            compose.waitUntil("等待混合逐字候选", 5_000) { runCatching { matched.assertIsEnabled() }.isSuccess }
            val auto = compose.onNodeWithTag("lyrics-source-auto")
            auto.assertIsSelected()
            matched.performClick()
            awaitSelection(matched)
            compose.runOnIdle { visible.value = false }
            matched.assertDoesNotExist()
            compose.runOnIdle { visible.value = true }
            awaitSelection(matched)
            auto.performClick()
            awaitSelection(auto)
        } finally {
            runBlocking { LyricRepository.chooseSource(context, track.audioUid, LyricSourceMode.Auto) }
            OnlineCache.clear(key)
        }
    }

    @Test fun lyricCandidateSummaryHasOneIdentityAndStableTextMetricsAtLargeFontScale() {
        val track = UiTrack("summary", "晚风与海", "测试歌手", "专辑")
        val candidate = mutableStateOf<PlayerLyric?>(null)
        val loading = mutableStateOf(true)
        val fontScale = mutableStateOf(1f)
        val longTitle = "很长的歌曲名称".repeat(12)
        val match = PlayerLyric(track.uid, track.title, track.artist,
            listOf(LyricLine(0, "不应重复显示的歌词署名", words = listOf(LyricWord("不应重复显示的歌词署名", 0, 1000)))), "kw")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                Box(Modifier.requiredSize(280.dp, 120.dp)) {
                    PlayerAppearanceProvider(dark = false) { LyricsCandidateSummary(track, candidate.value, loading.value) }
                }
            }
        }
        val height = compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot.height
        compose.onAllNodesWithText("晚风与海 · 测试歌手").assertCountEquals(1)
        compose.runOnIdle { candidate.value = match; loading.value = false }
        compose.onAllNodesWithText("晚风与海 · 测试歌手").assertCountEquals(1)
        compose.onNodeWithText("不应重复显示的歌词署名").assertDoesNotExist()
        compose.onNodeWithText("逐字歌词", substring = true).assertIsDisplayed()
        assertEquals(height, compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot.height, 1f)

        compose.runOnIdle { candidate.value = match.copy(title = longTitle) }
        compose.waitForIdle()
        assertEquals(height, compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot.height, 1f)
        val titleLayout = textLayout(longTitle, substring = true)
        assertEquals("long title must use the full two-line budget", 2, titleLayout.lineCount)
        assertTrue("long title should ellipsize instead of clipping the second line", titleLayout.isLineEllipsized(1))
        compose.onNodeWithText("逐字歌词", substring = true).assertIsDisplayed()

        compose.runOnIdle { fontScale.value = 1.6f }
        compose.waitForIdle()
        val largeTitle = textLayout(longTitle, substring = true)
        assertEquals("large-font title must retain two lines: size=${largeTitle.size} input=${largeTitle.layoutInput.style} density=${largeTitle.layoutInput.density} constraints=${largeTitle.layoutInput.constraints} lineHeight=${largeTitle.getLineBottom(0)} bounds=${compose.onNodeWithText(longTitle, substring = true).fetchSemanticsNode().boundsInRoot}", 2, largeTitle.lineCount)
        val largeFontHeight = compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot.height
        val longTitleBounds = compose.onNodeWithText(longTitle, substring = true).fetchSemanticsNode().boundsInRoot
        val status = compose.onNodeWithText("逐字歌词", substring = true).assertIsDisplayed()
        val statusBounds = status.fetchSemanticsNode().boundsInRoot
        val summaryBounds = compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot
        assertTrue("status row must follow the full two-line title", statusBounds.top >= longTitleBounds.bottom)
        assertTrue("status row must fit inside the summary", statusBounds.bottom <= summaryBounds.bottom + 1f)
        val statusLayout = textLayout("逐字歌词", substring = true)
        assertFalse("status row must not be vertically clipped", statusLayout.didOverflowHeight)
        assertFalse("normal source status should not ellipsize", statusLayout.isLineEllipsized(0))
        // Compose 的整像素测量可能比字形浮点宽度少一个舍入像素。
        assertTrue("status glyphs must fit the measured row", statusLayout.getLineRight(0) <= statusLayout.size.width + 1f)

        compose.runOnIdle { candidate.value = null }
        compose.waitForIdle()
        compose.onNodeWithText("暂未找到匹配，保留原有歌词").assertIsDisplayed()
        assertEquals(largeFontHeight, compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot.height, 1f)
        val emptyStatusBounds = compose.onNodeWithText("暂未找到匹配，保留原有歌词").fetchSemanticsNode().boundsInRoot
        val emptySummaryBounds = compose.onNodeWithTag("lyrics-source-candidate").fetchSemanticsNode().boundsInRoot
        assertTrue("large-font status text must remain inside the summary", emptyStatusBounds.bottom <= emptySummaryBounds.bottom + 1f)
        val emptyLayout = textLayout("暂未找到匹配，保留原有歌词")
        assertEquals(1, emptyLayout.lineCount)
        assertFalse("large-font status must not be vertically clipped", emptyLayout.didOverflowHeight)
        assertTrue("narrow status must fit or use its explicit ellipsis contract",
            emptyLayout.isLineEllipsized(0) || emptyLayout.getLineRight(0) <= emptyLayout.size.width + 1f)
    }

    @Test fun backgroundWordEnrichmentDoesNotRecreateTheLyricsViewport() {
        val lines = mutableStateOf(listOf(LyricLine(0, "慢慢听见海风"), LyricLine(5000, "灯火落在远方")))
        showPlayer(viewport = portrait, linesOverride = lines)
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        val before = compose.onNodeWithTag("player-full-lyrics").fetchSemanticsNode()
        compose.runOnIdle {
            lines.value = lines.value.map { line -> line.copy(endMs = line.startMs + 5000,
                words = listOf(com.leyu.melora.playback.LyricWord(line.text, line.startMs, line.startMs + 5000))) }
        }
        val after = compose.onNodeWithTag("player-full-lyrics").fetchSemanticsNode()
        assertEquals(before.id, after.id)
        assertEquals(before.boundsInRoot.height, after.boundsInRoot.height, 1f)
    }
}
