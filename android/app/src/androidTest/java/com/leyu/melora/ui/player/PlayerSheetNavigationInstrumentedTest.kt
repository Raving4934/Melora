package com.leyu.melora.ui.player

import androidx.compose.runtime.rememberUpdatedState
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.Size
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.SoundTuning
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.LyricLine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.LocalGlassBackdrop
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.theme.MeloraTheme
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerSheetNavigationInstrumentedTest {
    private val motionScale = mutableFloatStateOf(1f)

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = motionScale.floatValue
        },
    ))
    private val restoration = StateRestorationTester(compose)
    private lateinit var back: PlayerSheetBackState
    private var touchSlop = 0f
    private val track = UiTrack("navigation-test", "返回测试歌曲", "测试歌手", "测试专辑")

    @Suppress("UNCHECKED_CAST")
    private val lyricFlow = PlaybackController.javaClass.getDeclaredField("_lyric").let {
        it.isAccessible = true
        it.get(PlaybackController) as MutableStateFlow<PlayerLyric?>
    }
    private val originalLyric = lyricFlow.value

    @After fun restoreLyrics() { lyricFlow.value = originalLyric }

    private fun supplyLyrics(count: Int = 80) {
        lyricFlow.value = PlayerLyric(track.uid, track.title, track.artist.orEmpty(),
            List(count) { LyricLine(it * 2_000L, "测试歌词第 $it 行") }, "test")
    }

    private fun show(
        viewport: DpSize? = null,
        forcePortrait: Boolean = false,
        queueSize: Int = 1,
        currentIndex: Int = 0,
        glassSheets: Boolean = false,
        artwork: String? = track.artwork,
        bottomMode: Boolean = false,
    ) {
        val currentTrack = track.copy(artwork = artwork)
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        restoration.setContent {
            val viewConfiguration = LocalViewConfiguration.current
            SideEffect { touchSlop = viewConfiguration.touchSlop }
            val glassSource = if (glassSheets) rememberHazeState() else null
            CompositionLocalProvider(
                LocalSongListState provides shared,
                LocalGlassBackdrop provides glassSource,
                LocalDensity provides if (viewport != null) Density(1f) else LocalDensity.current,
            ) {
                back = rememberPlayerSheetBackState()
                MeloraTheme {
                    val backdrop = if (glassSource == null) Modifier else Modifier.hazeSource(glassSource)
                    BoxWithConstraints(Modifier.fillMaxSize().then(backdrop)) {
                        val hostModifier = if (forcePortrait) {
                            Modifier.size(
                                minOf(maxWidth, 480.dp, maxHeight * 0.65f),
                                minOf(maxHeight, 800.dp),
                            )
                        } else {
                            Modifier.fillMaxSize()
                        }
                        Box(hostModifier.testTag("player-test-host")) {
                            Box(Modifier.fillMaxSize().background(Color.Magenta).testTag("player-test-underlay"))
                            ContinuousPlayerSheet(
                                rememberUpdatedState(PlayerUiState(ready = true, current = currentTrack, queue = List(queueSize) { if (it == currentIndex) currentTrack else track.copy(uid = "queue-$it", title = "队列歌曲 $it") }, currentIndex = currentIndex)),
                                modifier = if (viewport != null) Modifier.requiredSize(viewport) else Modifier.fillMaxSize(),
                                backState = back,
                                navigationHeight = if (bottomMode) 56.dp else 0.dp,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun miniTrack() = compose.onNodeWithTag("player-mini-track").also {
        compose.awaitStable(it)
        it.assert(hasText(track.title, substring = true)).assertHasClickAction()
    }

    private fun expand() {
        miniTrack().performClick()
        // 点击后的首轮布局和分页滚动需要 Android 主线程先处理，再推进动画时钟。
        compose.waitForIdle()
        compose.mainClock.advanceTimeUntil(5_000) {
            back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
        }
        compose.awaitStable("player-heading")
    }

    private fun openQueue() {
        val button = compose.onNodeWithContentDescription("播放队列")
        compose.awaitStable(button)
        button.performClick()
        compose.mainClock.advanceTimeUntil(5_000) { back.transition == null }
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
    }

    private fun assertCollapsed() {
        compose.mainClock.advanceTimeUntil(5_000) { back.sheet.settledValue == PlayerSheetAnchor.Collapsed && !back.ownsBack }
    }

    private fun pressBackDuringQueueOpening() {
        val queue = compose.onNodeWithContentDescription("播放队列")
        compose.awaitStable(queue)
        compose.mainClock.autoAdvance = false
        try {
            queue.performClick()
            compose.mainClock.advanceTimeBy(32)
            compose.runOnIdle { assertEquals(PlayerSheetTransition.OpenQueue, back.transition) }
            Espresso.pressBack()
            compose.mainClock.advanceTimeBy(2_500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun navigateToPage(page: Int) {
        val pager = compose.onNodeWithTag("player-pages")
        when (page) {
            0 -> pager.performTouchInput { swipeRight() }
            2 -> pager.performTouchInput { swipeLeft() }
        }
        compose.awaitStable("player-page-$page")
    }

    private fun dragWithSmallDownStart(from: Int, to: Int) {
        val pager = compose.onNodeWithTag("player-pages")
        val horizontalSign = if (to > from) -1f else 1f
        pager.performTouchInput {
            val start = Offset(width * if (to > from) 0.8f else 0.2f, height * 0.28f)
            down(start)
            // 按设备触摸容差注入同一条轨迹，跨过旧的纵向门槛后才进入明确横向。
            moveTo(start + Offset(horizontalSign * 0.25f, 2f) * touchSlop, delayMillis = 32)
            for (step in 1..4) {
                val delta = Offset(horizontalSign * 2.5f * step, 2f + 0.8f * step)
                moveTo(start + delta * touchSlop, delayMillis = 16)
            }
            val horizontalRemainder = width * 0.65f - 10f * touchSlop
            repeat(8) { index ->
                val extraX = horizontalRemainder * ((index + 1) / 8f)
                moveTo(
                    start + Offset(horizontalSign * (10f * touchSlop + extraX), 5.2f * touchSlop + 0.1f * extraX),
                    delayMillis = 16,
                )
            }
            up()
        }
    }

    private fun assertPagerSettledOn(page: Int) {
        val pagerBounds = compose.onNodeWithTag("player-pages").fetchSemanticsNode().boundsInRoot
        val pageBounds = compose.onNodeWithTag("player-page-$page").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "page $page should settle at the pager start: page=$pageBounds pager=$pagerBounds",
            abs(pageBounds.left - pagerBounds.left) < 1f,
        )
    }

    @Test fun externalResumeRequestUsesTheSameExpansionAndBackTransition() {
        show()
        repeat(2) {
            compose.runOnIdle { back.requestExpand() }
            compose.mainClock.advanceTimeUntil(5_000) {
                back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
            }
            compose.onNodeWithTag("player-heading").assertIsDisplayed()
            Espresso.pressBack()
            assertCollapsed()
        }
    }

    @Test fun partialCollapseKeepsTheUnderlyingPageCoveredFromEveryPlayerPage() {
        show(forcePortrait = true)
        expand()

        val pager = compose.onNodeWithTag("player-pages")
        pager.performTouchInput { swipeRight() }
        compose.awaitStable("player-page-0")
        assertPanelOpaqueAndRestorePage(0)

        pager.performTouchInput { swipeLeft() }
        compose.awaitStable("player-page-1")
        assertPanelOpaqueAndRestorePage(1)

        pager.performTouchInput { swipeLeft() }
        compose.awaitStable("player-page-2")
        assertPanelOpaqueAndRestorePage(2)
    }

    private fun assertPanelOpaqueAndRestorePage(page: Int) {
        val originalOffset = floatArrayOf(Float.NaN)
        compose.runOnIdle {
            val sheet = back.sheet
            val expanded = sheet.anchors.positionOf(PlayerSheetAnchor.Expanded)
            val collapsed = sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
            val offset = sheet.offset
            assertTrue("sheet anchors must be initialized", expanded.isFinite() && collapsed.isFinite())
            assertTrue("sheet must be settled at expanded anchor", abs(offset - expanded) < 1f)
            originalOffset[0] = offset
            assertTrue("sheet must not already be animating", !sheet.isAnimationRunning)

            val partialOffset = expanded + (collapsed - expanded) * 0.4f
            sheet.dispatchRawDelta(partialOffset - offset)
            assertTrue("raw delta must place sheet at 40% collapse", abs(sheet.offset - partialOffset) < 1f)
            assertTrue("raw delta must remain static", !sheet.isAnimationRunning)
        }
        compose.waitForIdle()

        assertPanelDoesNotRevealUnderlay(page)

        compose.runOnIdle {
            val sheet = back.sheet
            sheet.dispatchRawDelta(originalOffset[0] - sheet.offset)
            assertTrue("restored sheet must not animate", !sheet.isAnimationRunning)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("player-page-$page").assertIsDisplayed()
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
    }

    private fun assertPanelDoesNotRevealUnderlay(page: Int) {
        val offset = floatArrayOf(Float.NaN)
        compose.runOnIdle { offset[0] = back.sheet.offset }
        val pixels = compose.onNodeWithTag("player-test-host").captureToImage().toPixelMap()
        val sampleYs = listOf(0.70f, 0.82f).map { fraction ->
            maxOf((pixels.height * fraction).toInt(), offset[0].toInt() + 12)
                .coerceIn(0, pixels.height - 1)
        }
        listOf(0.90f, 0.96f).forEach { xFraction ->
            val x = (pixels.width * xFraction).toInt().coerceIn(0, pixels.width - 1)
            sampleYs.forEach { y -> assertNotMagenta(page, pixels[x, y], x, y) }
        }
    }

    private fun assertNotMagenta(page: Int, actual: Color, x: Int, y: Int) {
        val magenta = Color.Magenta
        assertTrue(
            "page $page player panel must stay opaque at ($x,$y), got $actual",
            abs(actual.red - magenta.red) >= 0.08f ||
                abs(actual.green - magenta.green) >= 0.08f ||
                abs(actual.blue - magenta.blue) >= 0.08f ||
                abs(actual.alpha - magenta.alpha) >= 0.08f,
        )
    }

    @Test fun sharedCoverKeepsItsShadowWhenHandingOffToBottomBar() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val cover = File.createTempFile("dock", ".png", cache)
        val originalTheme = MeloraSettings.themeMode.value
        val originalEInk = MeloraSettings.eInkMode.value
        val originalStyle = MeloraSettings.playerCoverStyle.value
        try {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.Red.toArgb()) }
            cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            MeloraSettings.playerCoverStyle.value = PlayerCoverStyle.Default
            show(forcePortrait = true, bottomMode = true, artwork = cover.toURI().toString())
            val mini = compose.onNodeWithTag("player-mini-cover", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            compose.waitUntil(8_000) { artworkColorSampler(mini)(0.5f, 0.5f) == Color.Red }
            expand()
            val full = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
            fun depth(progress: Float): Float {
                compose.runOnIdle {
                    val sheet = back.sheet
                    val travel = sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
                    sheet.dispatchRawDelta(travel * (1f - progress) - sheet.offset)
                }
                val bounds = playerArtworkBounds(mini, full, progress)
                val sample = artworkColorSampler(bounds)
                // 在封面底边下 2dp 取样，同一行左侧的空白作为底色。
                val y = 1f + with(compose.density) { 2.dp.toPx() } / bounds.height
                return sample(-0.22f, y).red - sample(0.5f, y).red
            }
            val before = depth(0.002f)
            val dock = depth(0f)
            assertTrue("落位前应已投影：$before，落位后：$dock", dock > 0f && before > dock * 0.7f)
            assertEquals("交接前后的阴影深度应接近", dock, before, 0.035f)
            assertEquals("反向拖动应保留同样的阴影", before, depth(0.002f), 0.01f)
        } finally {
            MeloraSettings.themeMode.value = originalTheme
            MeloraSettings.eInkMode.value = originalEInk
            MeloraSettings.playerCoverStyle.value = originalStyle
            cover.delete()
        }
    }

    private fun backdropAt(progress: Float): Color {
        val top = compose.runOnIdle {
            val sheet = back.sheet
            val travel = sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
            sheet.dispatchRawDelta(travel * (1f - progress) - sheet.offset)
            sheet.offset.toInt()
        }
        compose.waitForIdle()
        val pixels = compose.onNodeWithTag("player-test-host").captureToImage().toPixelMap()
        return pixels[pixels.width / 2, top + 10]
    }

    @Test fun lightMiniBarDarkensAsItExpandsIntoTheDarkPlayer() {
        val originalAppTheme = MeloraSettings.themeMode.value
        val originalPlayerTheme = MeloraSettings.playerThemeMode.value
        val originalEInk = MeloraSettings.eInkMode.value
        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.playerThemeMode.value = ThemeMode.Dark
            MeloraSettings.eInkMode.value = false
            show(forcePortrait = true, bottomMode = true, artwork = null)
            miniTrack()

            val mini = backdropAt(0.06f)
            val early = backdropAt(PlayerMiniFadeEnd)
            val rising = backdropAt(0.30f)
            val halfway = backdropAt(0.50f)
            val dark = backdropAt(PlayerContentFadeStart)
            assertTrue("应为浅色迷你条和深色播放页", mini.luminance() > 0.8f && dark.luminance() < 0.1f)
            assertTrue("迷你控件退场时应已变暗：$mini → $early", mini.luminance() - early.luminance() > 0.15f)
            assertTrue("面板升起时应逐渐接近深色：$early → $rising → $dark",
                dark.luminance() < rising.luminance() && rising.luminance() < early.luminance())
            assertTrue("展开一半时应已呈现深色底板", colorDistance(halfway, dark) < 0.03f)
            assertTrue("反向拖动不应改变同一位置的底色", colorDistance(early, backdropAt(PlayerMiniFadeEnd)) < 0.01f)
        } finally {
            MeloraSettings.themeMode.value = originalAppTheme
            MeloraSettings.playerThemeMode.value = originalPlayerTheme
            MeloraSettings.eInkMode.value = originalEInk
        }
    }

    @Test fun backdropBlendsDuringDragAndRetracesWhenReversed() {
        val originalAppTheme = MeloraSettings.themeMode.value
        val originalPlayerTheme = MeloraSettings.playerThemeMode.value
        try {
            MeloraSettings.themeMode.value = ThemeMode.Dark
            MeloraSettings.playerThemeMode.value = ThemeMode.Light
            show(forcePortrait = true)
            expand()

            val light = backdropAt(0.8f)
            val halfway = backdropAt(0.48f)
            val mini = backdropAt(0.16f)
            assertTrue("Expected a light player and dark mini bar", light.red - mini.red > 0.6f)
            assertTrue("Backdrop must blend before the mini controls appear",
                halfway.red in (mini.red + 0.15f)..(light.red - 0.15f))
            assertEquals("The mini bar should already have its final background",
                mini, backdropAt(0.06f))
            assertEquals("The same drag position must reproduce the same color",
                halfway.red, backdropAt(0.48f).red, 0.01f)
        } finally {
            MeloraSettings.themeMode.value = originalAppTheme
            MeloraSettings.playerThemeMode.value = originalPlayerTheme
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test fun pendingCoverStaysVisibleThroughExpansionAndRetriesOnceForBothEndpoints() {
        val originalAppTheme = MeloraSettings.themeMode.value
        val originalPlayerTheme = MeloraSettings.playerThemeMode.value
        val originalCoverStyle = MeloraSettings.playerCoverStyle.value
        val originalEInk = MeloraSettings.eInkMode.value
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalLoader = SingletonImageLoader.get(context)
        val artwork = "https://sheet-artwork.invalid/pending.png"
        val foregroundRequests = AtomicInteger()
        val releaseRequests = CompletableDeferred<Unit>()
        val loader = ImageLoader.Builder(context).components {
            add(object : Fetcher.Factory<Uri> {
                override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
                    if (data.toString() != artwork) return null
                    return object : Fetcher {
                        override suspend fun fetch(): ImageFetchResult {
                            // 背景使用独立的小图，不参与封面断言和重试计数。
                            if (options.size == Size(128, 128)) throw IOException("No fixture backdrop")
                            val attempt = foregroundRequests.incrementAndGet()
                            releaseRequests.await()
                            if (attempt == 1) throw IOException("Retry the foreground artwork")
                            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(Color.Green.toArgb())
                            return ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK)
                        }
                    }
                }
            })
        }.build()

        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.playerThemeMode.value = ThemeMode.Light
            MeloraSettings.playerCoverStyle.value = PlayerCoverStyle.Default
            MeloraSettings.eInkMode.value = false
            SingletonImageLoader.setUnsafe(loader)
            show(forcePortrait = true, artwork = artwork)
            compose.waitUntil(8_000) { foregroundRequests.get() > 0 }

            val miniCover = miniArtworkBounds()
            assertLightArtworkPlaceholder("迷你条", miniCover)

            expand()
            val fullCover = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
            compose.runOnIdle {
                val sheet = back.sheet
                val travel = sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
                sheet.dispatchRawDelta(travel * 0.5f - sheet.offset)
            }
            assertLightArtworkPlaceholder("展开中", playerArtworkBounds(miniCover, fullCover, 0.5f))

            compose.runOnIdle { back.sheet.dispatchRawDelta(-back.sheet.offset) }
            assertLightArtworkPlaceholder("全屏", fullCover)
            assertEquals("初次加载只提交一次前景请求", 1, foregroundRequests.get())

            releaseRequests.complete(Unit)
            compose.waitUntil(8_000) { artworkColorSampler(fullCover)(0.5f, 0.5f) == Color.Green }
            Espresso.pressBack()
            assertCollapsed()
            assertEquals(Color.Green, artworkColorSampler(miniCover)(0.5f, 0.5f))
            expand()
            assertEquals(Color.Green, artworkColorSampler(fullCover)(0.5f, 0.5f))
            assertEquals("重试成功后两端继续共用前景图", 2, foregroundRequests.get())
        } finally {
            SingletonImageLoader.setUnsafe(originalLoader)
            loader.shutdown()
            MeloraSettings.themeMode.value = originalAppTheme
            MeloraSettings.playerThemeMode.value = originalPlayerTheme
            MeloraSettings.playerCoverStyle.value = originalCoverStyle
            MeloraSettings.eInkMode.value = originalEInk
        }
    }

    @Test fun missingCoverInLightAppAndDarkPlayerHasContrast() = assertMissingCoverContrast(ThemeMode.Light, ThemeMode.Dark)

    @Test fun missingCoverInDarkAppAndLightPlayerHasContrast() = assertMissingCoverContrast(ThemeMode.Dark, ThemeMode.Light)

    @Test fun missingCircleCoverStaysMonochromeInInkMode() =
        assertMissingCoverContrast(ThemeMode.Light, ThemeMode.Light, eInk = true)

    private fun assertMissingCoverContrast(app: ThemeMode, player: ThemeMode, eInk: Boolean = false) {
        val originalApp = MeloraSettings.themeMode.value
        val originalPlayer = MeloraSettings.playerThemeMode.value
        val originalStyle = MeloraSettings.playerCoverStyle.value
        val originalEInk = MeloraSettings.eInkMode.value
        try {
            MeloraSettings.themeMode.value = app
            MeloraSettings.playerThemeMode.value = player
            MeloraSettings.playerCoverStyle.value = if (eInk) PlayerCoverStyle.Circle else PlayerCoverStyle.Default
            MeloraSettings.eInkMode.value = eInk
            show(forcePortrait = true, artwork = null)
            compose.mainClock.advanceTimeBy(750)
            fun check(bounds: Rect, theme: ThemeMode) {
                val sample = artworkColorSampler(bounds)
                val background = sample(0.32f, 0.5f)
                // 同一高度横跨封面左缘，缺图时不应有底板或边框。
                val outside = sample(-0.02f, 0.5f)
                for (x in listOf(0f, 1f / bounds.width, 0.05f, 0.18f)) {
                    val inside = sample(x, 0.5f)
                    assertEquals("缺图时应透出页面底色", outside.luminance(), inside.luminance(), 0.04f)
                }
                if (eInk) {
                    assertEquals(background.red, background.green, 0.01f)
                    assertEquals(background.green, background.blue, 0.01f)
                }
                val surface = background.luminance()
                assertEquals("封面背景应匹配 $theme", theme == ThemeMode.Light, surface > 0.5f)
                val contrast = (38..62 step 2).maxOf { y ->
                    (38..62 step 2).maxOf { x ->
                        val ink = sample(x / 100f, y / 100f).luminance()
                        (maxOf(ink, surface) + 0.05f) / (minOf(ink, surface) + 0.05f)
                    }
                }
                assertTrue("$theme 音符对比度 $contrast，应至少为 3:1", contrast >= 3f)
            }
            check(miniArtworkBounds(), app)
            expand()
            check(compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot, player)
            if (InstrumentationRegistry.getArguments().getString("artworkScreenshots") == "true") {
                val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
                val name = if (eInk) "ink" else player.storageValue
                val bitmap = compose.onNodeWithTag("player-test-host").captureToImage().asAndroidBitmap()
                File(cache, "artwork-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            Espresso.pressBack()
            assertCollapsed()
            check(miniArtworkBounds(), app)
        } finally {
            MeloraSettings.themeMode.value = originalApp
            MeloraSettings.playerThemeMode.value = originalPlayer
            MeloraSettings.playerCoverStyle.value = originalStyle
            MeloraSettings.eInkMode.value = originalEInk
        }
    }

    private fun miniArtworkBounds(): Rect {
        val row = compose.onNodeWithTag("player-mini-track", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val side = with(compose.density) { 46.dp.roundToPx().toFloat() }
        val top = row.center.y - side / 2f
        return Rect(row.left, top, row.left + side, top + side)
    }

    private fun artworkColorSampler(bounds: Rect): (Float, Float) -> Color {
        val host = compose.onNodeWithTag("player-test-host")
        val local = bounds.translate(-host.fetchSemanticsNode().boundsInRoot.topLeft)
        val pixels = host.captureToImage().toPixelMap()
        return { x, y ->
            pixels[(local.left + local.width * x).roundToInt(), (local.top + local.height * y).roundToInt()]
        }
    }

    private fun assertLightArtworkPlaceholder(stage: String, bounds: Rect) {
        val sample = artworkColorSampler(bounds)
        val surface = sample(0.24f, 0.28f).luminance()
        val center = (36..64 step 4).minOf { y ->
            (36..64 step 4).minOf { x -> sample(x / 100f, y / 100f).luminance() }
        }
        assertTrue("$stage 加载时应透出浅色背景，底色亮度 $surface，中心 $center",
            surface > 0.7f && center > 0.7f && abs(surface - center) < 0.15f)
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun darkPlayerEffectSheetUsesMistBlueWithLightAppTheme() =
        verifyPlayerEffectSheet(ThemeMode.Dark)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun lightPlayerEffectSheetUsesPlanBFrostWithDarkAppTheme() =
        verifyPlayerEffectSheet(ThemeMode.Light)

    private fun verifyPlayerEffectSheet(theme: ThemeMode) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalBlur = MeloraSettings.componentBlurMode.value
        val originalAppTheme = MeloraSettings.themeMode.value
        val originalPlayerTheme = MeloraSettings.playerThemeMode.value
        val originalPreset = MeloraSettings.soundTuning.value
        val dark = theme == ThemeMode.Dark
        try {
            MeloraSettings.componentBlurMode.value = ComponentBlurMode.All
            MeloraSettings.themeMode.value = if (dark) ThemeMode.Light else ThemeMode.Dark
            MeloraSettings.playerThemeMode.value = theme
            MeloraSettings.soundTuning.value = SoundTuning(tone = "pop")
            show(glassSheets = true)
            expand()

            compose.onNode(
                hasContentDescription("音效设置") or hasContentDescription("音效已开启"),
            ).performClick()
            val dialog = compose.onNode(isDialog())
            val title = compose.onNodeWithText(context.getString(R.string.dsp_tone_title))
            val pop = compose.onNode(hasText(context.getString(R.string.dsp_tone_pop)) and hasClickAction())
            val vocal = compose.onNode(hasText(context.getString(R.string.dsp_tone_vocal)) and hasClickAction())
            // 抽屉有独立窗口，等待标题可见且稳定后再取样。
            compose.awaitStable(title)
            pop.assertIsSelected()
            vocal.assertIsNotSelected()

            val selectedIcon = compose.onNodeWithTag("tone-icon-pop", useUnmergedTree = true)
            val inactiveIcon = compose.onNodeWithTag("tone-icon-vocal", useUnmergedTree = true)
            val (root, selected, inactive) = compose.boundsInSameFrame(dialog, selectedIcon, inactiveIcon)
            val screenshot = dialog.captureToImage()
            val cache = context.cacheDir
            val filename = if (dark) "dark-player-eq.png" else "light-plan-b-player-eq.png"
            File(cache, filename).outputStream().use {
                screenshot.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val pixels = screenshot.toPixelMap()
            val inset = with(compose.density) { 6.dp.roundToPx() }
            val left = (selected.left - root.left).roundToInt()
            val y = (selected.center.y - root.top).roundToInt()
            val panel = pixels[left - inset, y]
            val actual = pixels[left + inset, y]
            val selectedTint = if (dark) Color(0xFF72A0FF).copy(alpha = 0.20f) else Color(0xFF3567E8).copy(alpha = 0.12f)
            val expected = selectedTint.compositeOver(panel)
            if (dark) {
                assertTrue("浅色应用中的深色播放器应使用深色调音抽屉，实测 $panel",
                    maxOf(panel.red, panel.green, panel.blue) < 0.24f)
            } else {
                val frost = Color(0xFFF6F7FA).copy(alpha = 0.58f)
                val scrim = Color(0xFF0F172A).copy(alpha = 0.10f)
                val darkest = frost.compositeOver(scrim.compositeOver(Color.Black))
                val lightest = frost.compositeOver(scrim.compositeOver(Color.White))
                assertTrue("深色应用中的浅色播放器应使用方案 B 雾面，实测 $panel",
                    panel.red in (darkest.red - 0.015f)..(lightest.red + 0.015f) &&
                        panel.green in (darkest.green - 0.015f)..(lightest.green + 0.015f) &&
                        panel.blue in (darkest.blue - 0.015f)..(lightest.blue + 0.015f))
                assertEquals("浅色调音抽屉遮罩", 0.10f, pixels[pixels.width / 2, pixels.height / 8].alpha, 0.015f)
            }
            assertTrue("已选音效预设填充，预期 $expected，实测 $actual",
                colorDistance(actual, expected) < if (dark) 0.04f else 0.027f)
            val inactiveX = (inactive.left - root.left).roundToInt()
            val inactiveY = (inactive.center.y - root.top).roundToInt()
            val inactiveFill = pixels[inactiveX + inset, inactiveY]
            val inactiveBackdrop = pixels[inactiveX - inset, inactiveY]
            assertTrue("未选音色预设应透出抽屉底色，底色 $inactiveBackdrop，实测 $inactiveFill",
                colorDistance(inactiveFill, inactiveBackdrop) < 0.016f)

            vocal.performClick()
            compose.waitUntil(5_000) { MeloraSettings.soundTuning.value.tone == "vocal" }
            vocal.assertIsSelected()
            pop.assertIsNotSelected()
            val off = compose.onNode(hasText(context.getString(R.string.dsp_tone_off)) and hasClickAction())
            compose.awaitStable(off)
            off.performClick()
            compose.waitUntil(5_000) { MeloraSettings.soundTuning.value.tone == AudioEffects.OFF }
            vocal.assertIsNotSelected()
            Espresso.pressBack()
            dialog.assertDoesNotExist()
        } finally {
            MeloraSettings.componentBlurMode.value = originalBlur
            MeloraSettings.updateSoundTuning(originalPreset)
            MeloraSettings.playerThemeMode.value = originalPlayerTheme
            MeloraSettings.themeMode.value = originalAppTheme
        }
    }

    private fun colorDistance(a: Color, b: Color) =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    @Test fun tappingMiniKeepsFadingControlsAlignedWithTheRisingSheet() {
        show(forcePortrait = true)
        val mini = compose.onNodeWithTag("player-mini-track")
        compose.awaitStable(mini)
        val slider = compose.onNodeWithTag("player-seek-slider", useUnmergedTree = true)
        val sliderCentersInSheet = mutableListOf<Float>()
        compose.mainClock.autoAdvance = false
        try {
            mini.performClick()
            repeat(32) {
                compose.mainClock.advanceTimeByFrame()
                val offset = compose.runOnIdle { back.sheet.requireOffset() }
                val progress = playerSheetProgress(offset, back.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed))
                if (progress in 0.84f..0.99f) {
                    sliderCentersInSheet += compose.boundsInSameFrame(slider).single().center.y - offset
                }
            }
            compose.mainClock.advanceTimeBy(1_500)
            val finalY = compose.boundsInSameFrame(slider).single().center.y
            assertTrue("应采到多个淡入帧，实际=$sliderCentersInSheet", sliderCentersInSheet.size >= 3)
            for (y in sliderCentersInSheet) assertEquals("进度条应随面板同步滑入", finalY, y, 1f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun miniExpandAndSystemBackKeepTheMovingPanelOpaque() {
        show(forcePortrait = true)
        val mini = miniTrack()
        compose.mainClock.autoAdvance = false
        try {
            val sheet = back.sheet
            val collapsed = sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
            val expanded = sheet.anchors.positionOf(PlayerSheetAnchor.Expanded)
            assertTrue("sheet anchors must be initialized", collapsed.isFinite() && expanded.isFinite())
            compose.runOnIdle { assertEquals(PlayerSheetAnchor.Collapsed, sheet.settledValue) }

            mini.performClick()
            compose.mainClock.advanceTimeBy(96)
            var offset = floatArrayOf(Float.NaN)
            var animating = false
            compose.runOnIdle {
                offset[0] = sheet.offset
                animating = sheet.isAnimationRunning
            }
            assertTrue("Mini-to-player must be moving", animating && abs(offset[0] - collapsed) > 1f)
            assertTrue("expansion sample must be between anchors", offset[0] > expanded + 1f && offset[0] < collapsed - 1f)
            assertPanelDoesNotRevealUnderlay(1)

            compose.mainClock.advanceTimeBy(2_000)
            compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, sheet.settledValue) }

            val beforeBack = floatArrayOf(Float.NaN)
            compose.runOnIdle { beforeBack[0] = sheet.offset }
            Espresso.pressBack()
            compose.mainClock.advanceTimeBy(96)
            compose.runOnIdle {
                offset[0] = sheet.offset
                animating = sheet.isAnimationRunning
            }
            assertTrue("system Back must start a moving return animation", animating && abs(offset[0] - beforeBack[0]) > 1f)
            assertTrue("return sample must be between anchors", offset[0] > expanded + 1f && offset[0] < collapsed - 1f)
            assertPanelDoesNotRevealUnderlay(1)

            compose.mainClock.advanceTimeBy(2_000)
            compose.runOnIdle {
                assertEquals(PlayerSheetAnchor.Collapsed, sheet.settledValue)
                assertTrue("system Back must finish at Mini", abs(sheet.offset - collapsed) < 1f)
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun firstBackDuringExpansionReturnsToMini() {
        show(forcePortrait = true)
        val mini = miniTrack()
        compose.mainClock.autoAdvance = false
        try {
            mini.performClick()
            compose.mainClock.advanceTimeBy(96)
            compose.runOnIdle {
                assertEquals(PlayerSheetTransition.Expand, back.transition)
                assertTrue("the sheet must still be opening at 96ms", back.sheet.isAnimationRunning)
            }
            Espresso.pressBack()
            compose.runOnIdle { assertEquals(PlayerSheetTransition.Collapse, back.transition) }
            Espresso.pressBack() // 同一退出过程重复Back不能穿透到Activity。
            compose.mainClock.advanceTimeBy(2_500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        assertCollapsed()
    }

    @Test fun firstBackDuringMiniQueueOpeningReturnsToMini() {
        show(forcePortrait = true)
        pressBackDuringQueueOpening()
        assertCollapsed()
    }

    @Test fun firstBackDuringFullPlayerQueueOpeningReturnsToSourcePage() {
        show(forcePortrait = true)
        expand()
        navigateToPage(0)

        pressBackDuringQueueOpening()

        compose.awaitStable("player-page-0")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        assertPagerSettledOn(0)
    }

    @Test fun stationaryTouchDuringBackDoesNotCancelCollapse() {
        show(forcePortrait = true)
        expand()
        compose.mainClock.autoAdvance = false
        try {
            Espresso.pressBack()
            compose.mainClock.advanceTimeBy(32)
            val offset = floatArrayOf(Float.NaN)
            compose.runOnIdle {
                assertEquals(PlayerSheetTransition.Collapse, back.transition)
                assertTrue("the return animation must still be running at 32ms", back.sheet.isAnimationRunning)
                offset[0] = back.sheet.offset
            }
            compose.onNodeWithTag("player-test-host").performTouchInput {
                down(Offset(width * 0.5f, (offset[0] + 90f).coerceAtMost(height - 30f)))
                advanceEventTime(80)
                up()
            }
            compose.mainClock.advanceTimeBy(2_500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        assertCollapsed()
    }

    @Test fun horizontalSwipeDuringExpansionDoesNotCollapseTheSheet() {
        show(forcePortrait = true)
        val mini = miniTrack()
        compose.mainClock.autoAdvance = false
        try {
            mini.performClick()
            compose.mainClock.advanceTimeBy(64)
            val offset = floatArrayOf(Float.NaN)
            compose.runOnIdle {
                assertEquals(PlayerSheetTransition.Expand, back.transition)
                assertTrue("the sheet must still be opening at 64ms", back.sheet.isAnimationRunning)
                offset[0] = back.sheet.offset
            }
            compose.onNodeWithTag("player-test-host").performTouchInput {
                val y = offset[0] + 90f
                swipe(Offset(width * 0.8f, y), Offset(width * 0.2f, y), durationMillis = 300)
            }
            compose.mainClock.advanceTimeBy(2_500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.mainClock.advanceTimeUntil(5_000) {
            back.sheet.settledValue == PlayerSheetAnchor.Expanded && back.transition == null
        }
    }

    @Test fun downStartedHorizontalSwipeFromInformationPageKeepsSheetExpanded() {
        show(forcePortrait = true)
        expand()
        navigateToPage(0)

        dragWithSmallDownStart(from = 0, to = 1)

        compose.awaitStable("player-page-1")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        assertPagerSettledOn(1)
    }

    @Test fun downStartedHorizontalSwipeFromCoverPageKeepsSheetExpanded() {
        show(forcePortrait = true)
        expand()
        navigateToPage(1)

        dragWithSmallDownStart(from = 1, to = 0)

        compose.awaitStable("player-page-0")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        assertPagerSettledOn(0)
    }

    @Test fun lyricsPageDownStartedSwipeKeepsItsCollapseProtection() {
        show(forcePortrait = true)
        expand()
        navigateToPage(2)
        compose.awaitStable("player-full-lyrics")

        dragWithSmallDownStart(from = 2, to = 1)

        compose.awaitStable("player-page-1")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        assertPagerSettledOn(1)
    }

    @Test fun ambiguousSwipeThatTurnsDownCollapsesThePlayer() {
        show(forcePortrait = true)
        expand()
        val host = compose.onNodeWithTag("player-test-host")
        host.performTouchInput {
            val start = Offset(center.x, height * 0.2f)
            down(start)
            moveTo(start + Offset(2.9f, 3.3f) * touchSlop, delayMillis = 32)
        }
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }

        host.performTouchInput {
            repeat(12) { index ->
                val fraction = (index + 1) / 12f
                val y = height * 0.2f + 3.3f * touchSlop
                moveTo(Offset(center.x + 2.9f * touchSlop, y + (height * 0.85f - y) * fraction), delayMillis = 32)
            }
            up()
        }
        assertCollapsed()
    }

    @Test fun backWhileVerticalDragIsHeldStillCompletesCollapse() {
        show(forcePortrait = true)
        expand()
        val host = compose.onNodeWithTag("player-test-host")
        host.performTouchInput {
            down(Offset(center.x, height * 0.2f))
            moveTo(Offset(center.x, height * 0.4f), delayMillis = 160)
        }
        Espresso.pressBack()
        host.performTouchInput { up() }
        assertCollapsed()
    }

    @Test fun deliberateDownwardDragStillCollapsesThePlayer() {
        show(forcePortrait = true)
        expand()
        compose.onNodeWithTag("player-test-host").performTouchInput {
            swipe(Offset(center.x, height * 0.2f), Offset(center.x, height * 0.85f), 650)
        }
        assertCollapsed()
    }

    @Test fun coverDragFollowsTheFingerAtNormalMotionScale() = assertCoverDragFollowsTheFinger(1f)

    @Test fun coverDragFollowsTheFingerAtHalfMotionScale() = assertCoverDragFollowsTheFinger(0.5f)

    @Test fun coverDragFollowsTheFingerAtQuarterMotionScale() = assertCoverDragFollowsTheFinger(0.25f)

    @Test fun coverDragFollowsTheFingerAndSettlesWithMotionDisabled() = assertCoverDragFollowsTheFinger(0f)

    @Test fun lastMovementOnReleaseCountsOnlyForAnActiveDrag() {
        motionScale.floatValue = 0f
        show(forcePortrait = true)
        expand()
        val host = compose.onNodeWithTag("player-test-host")
        val bounds = host.fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.width * 0.5f, bounds.height * 0.27f)
        val mid = start + Offset(0f, bounds.height * 0.18f)
        for (finishDrag in listOf(false, true)) {
            host.performTouchInput {
                down(start)
                moveTo(mid, delayMillis = 120)
            }
            compose.runOnIdle {
                val travel = back.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
                assertTrue(back.sheet.offset in 1f..(travel * 0.35f))
            }
            host.performTouchInput {
                advanceEventTime(160)
                // 模拟系统在最后一帧没有单独发 MOVE，直接在新位置抬手。
                if (finishDrag) updatePointerTo(0, Offset(start.x, bounds.height * 0.86f))
                up()
            }
            if (finishDrag) assertCollapsed() else compose.runOnIdle {
                assertEquals(0f, back.sheet.offset, 1f)
            }
        }
    }

    private fun assertCoverDragFollowsTheFinger(scale: Float) {
        motionScale.floatValue = scale
        show(forcePortrait = true)
        expand()
        compose.awaitStable("player-page-1")
        val host = compose.onNodeWithTag("player-test-host")
        val bounds = host.fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.width * 0.5f, bounds.height * 0.27f)
        val end = Offset(start.x, bounds.height * 0.86f)
        val collapsedOffset = compose.runOnIdle {
            back.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
        }
        var offset = 0f
        try {
            host.performTouchInput { down(start) }
            try {
                // 分帧推进，确保手指仍按住时内层翻页可以实际重组。
                repeat(16) { step ->
                    val delta = (end.y - start.y) * ((step + 1) / 16f)
                    host.performTouchInput {
                        moveTo(start + Offset(0f, delta), delayMillis = 24)
                    }
                    compose.mainClock.advanceTimeByFrame()
                    val next = compose.runOnIdle { back.sheet.offset }
                    assertTrue(
                        "播放器应跟随拖动，倍率=$scale，第 ${step + 1} 段，面板 $offset → $next，触点 $delta",
                        next >= offset - 1f && next <= delta + 1f,
                    )
                    offset = next
                }
                assertTrue("松手前播放器应跟随手指移动过收起阈值，倍率=$scale，$offset/$collapsedOffset",
                    offset > collapsedOffset * 0.4f)
                compose.mainClock.advanceTimeBy(96L)
                compose.runOnIdle {
                    assertEquals("按住时播放器应停在拖动的位置，倍率=$scale", offset, back.sheet.offset, 1f)
                }
            } finally {
                if (scale == 0f) compose.mainClock.autoAdvance = false
                host.performTouchInput {
                    advanceEventTime(160L)
                    up()
                }
            }
            if (scale == 0f) {
                compose.mainClock.advanceTimeBy(96L)
                compose.runOnIdle {
                    assertEquals("关闭动效时松手应直接收起", PlayerSheetAnchor.Collapsed, back.sheet.settledValue)
                    assertEquals(collapsedOffset, back.sheet.offset, 1f)
                }
            }
            assertCollapsed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun upwardQueueSwipeStillReturnsToPlayerWithOneBack() {
        show(forcePortrait = true)
        expand()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
        Espresso.pressBack()
        compose.awaitStable("player-page-1")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        assertPagerSettledOn(1)
    }

    /** 每段拖动之间实际重组/绘制，不能把整条手势在同一帧一次性注入。 */
    private fun dragQueueAcrossFrames(upward: Boolean) {
        val host = compose.onNodeWithTag("player-test-host")
        val bounds = host.fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.width * 0.9f, bounds.height * if (upward) 0.8f else 0.15f)
        val end = Offset(start.x, bounds.height * if (upward) 0.1f else 0.9f)
        host.performTouchInput { down(start) }
        repeat(16) { step ->
            val fraction = (step + 1) / 16f
            host.performTouchInput { moveTo(start + (end - start) * fraction, delayMillis = 24) }
            compose.waitForIdle()
        }
        host.performTouchInput { up() }
        compose.waitForIdle()
    }

    @Test fun informationPageQueueRoundTripAcrossFramesKeepsPlayerExpanded() {
        show(forcePortrait = true)
        expand()
        navigateToPage(0)
        repeat(3) {
            dragQueueAcrossFrames(upward = true)
            compose.onNodeWithText("收起播放队列").assertIsDisplayed()
            dragQueueAcrossFrames(upward = false)
            compose.onNodeWithTag("player-page-0").assertIsDisplayed()
            compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
        }
    }

    @Test fun coverPageQueueRoundTripAcrossFramesKeepsPlayerExpanded() {
        show(forcePortrait = true)
        expand()
        repeat(3) {
            dragQueueAcrossFrames(upward = true)
            compose.onNodeWithText("收起播放队列").assertIsDisplayed()
            dragQueueAcrossFrames(upward = false)
            compose.onNodeWithTag("player-page-1").assertIsDisplayed()
            compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
        }
    }

    @Test fun queueListDownwardSwipeSettlesFullyBackToPlayer() {
        show(forcePortrait = true)
        expand()
        val headingTop = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top
        openQueue()
        compose.onNodeWithTag("player-test-host").performTouchInput {
            swipe(Offset(width * 0.4f, height * 0.45f), Offset(width * 0.4f, height * 0.95f), 400)
        }
        compose.waitForIdle()
        val heading = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot
        assertEquals("list handoff must return the full player to its original position", headingTop, heading.top, 1f)
        compose.onNodeWithTag("player-page-1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
        Espresso.pressBack()
        assertCollapsed()
    }

    @Test fun queueOpenedAtDistantCurrentTrackBrowsesPreviousSongsBeforeReturningAtTheRealTop() {
        show(forcePortrait = true, queueSize = 589, currentIndex = 330)
        expand()
        val headingTop = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top
        openQueue()
        val list = compose.onNodeWithTag("playback-queue-list")
        val current = compose.onNodeWithTag("queue-track-330").assertIsDisplayed().assertIsSelected()
        compose.awaitStable(current)
        val rowHeight = current.fetchSemanticsNode().boundsInRoot.height
        val scrollRange = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val initialScroll = compose.runOnIdle { scrollRange.value() }
        list.performTouchInput {
            down(Offset(width * 0.4f, height * 0.2f))
            repeat(12) { moveBy(Offset(0f, rowHeight / 8f), delayMillis = 32) }
            // 用真实拖动确认前一首，不让松手惯性把它继续滑出视口。
            advanceEventTime(160)
            up()
        }
        compose.awaitStable(list)
        compose.onNodeWithTag("queue-track-329").assertIsDisplayed()
        compose.onNodeWithText("收起播放队列").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue("当前项在中段时下拉应先浏览之前歌曲", scrollRange.value() < initialScroll)
            assertEquals(0f, back.sheet.offset, 1f)
        }

        list.performScrollToIndex(0)
        compose.awaitStable("queue-track-0")
        list.performTouchInput {
            swipe(Offset(width * 0.4f, height * 0.15f), Offset(width * 0.4f, height * 0.85f), 400)
        }
        compose.awaitStable("player-page-1")
        compose.onNodeWithTag("player-page-1").assertIsDisplayed()
        val heading = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot
        assertEquals("只有列表真实顶部的下拉才交回播放器", headingTop, heading.top, 1f)
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
    }

    @Test fun informationContentUpwardSwipeSettlesFullyIntoQueue() {
        show(forcePortrait = true)
        expand()
        navigateToPage(0)
        openQueue()
        val queueTop = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top
        Espresso.pressBack()
        compose.awaitStable("player-page-0")
        compose.onNodeWithTag("player-page-0").performTouchInput { swipeUp() }
        compose.waitForIdle()
        val queue = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot
        assertEquals("content handoff must settle queue exactly like the queue button", queueTop, queue.top, 1f)
    }

    @Test fun lyricsPageQueueSwipeFromControlsReturnsToLyrics() {
        supplyLyrics()
        show(forcePortrait = true)
        expand()
        navigateToPage(2)
        compose.onNodeWithTag("player-transport").performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
        dragQueueAcrossFrames(upward = false)
        compose.onNodeWithTag("player-page-2").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
    }

    @Test fun lyricsAtEndCanHandUpwardGestureToQueue() {
        supplyLyrics(count = 3)
        show(forcePortrait = true)
        expand()
        navigateToPage(2)
        compose.onNodeWithTag("player-full-lyrics").performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
        Espresso.pressBack()
        compose.awaitStable("player-page-2")
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
    }

    @Test fun longQueueScrollStaysInQueueUntilItsTopThenReturnsToPlayer() {
        show(forcePortrait = true, queueSize = 80)
        expand()
        openQueue()
        val host = compose.onNodeWithTag("player-test-host")
        val list = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher("80-row queue") {
            it.config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount == 80
        })
        compose.awaitStable(list)
        list.performTouchInput {
            swipe(Offset(width * 0.4f, height * 0.85f), Offset(width * 0.4f, height * 0.2f), 700)
        }
        compose.onNodeWithText("收起播放队列").assertIsDisplayed()
        assertTrue("queue list must actually scroll", list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
        list.performScrollToIndex(0)
        compose.waitForIdle()
        // 明确到达列表顶部再执行一次下滑，不能把已经返回播放页后的第二次下拉当作队列手势。
        host.performTouchInput {
            swipe(Offset(width * 0.4f, height * 0.4f), Offset(width * 0.4f, height * 0.95f), 400)
        }
        compose.awaitStable("player-page-1")
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
    }

    @Test fun listFlingDuringMiniQueueExpansionCannotInterruptSheetArrival() {
        show(forcePortrait = true, queueSize = 80)
        val button = compose.onNodeWithContentDescription("播放队列")
        compose.awaitStable(button)
        compose.mainClock.autoAdvance = false
        try {
            button.performClick()
            val collapsed = back.sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
            compose.mainClock.advanceTimeUntil(2_500) {
                back.transition == PlayerSheetTransition.OpenQueue && back.sheet.offset in 1f..(collapsed - 1f)
            }
            compose.onNodeWithTag("player-test-host").performTouchInput {
                swipe(Offset(width * 0.4f, height * 0.55f), Offset(width * 0.4f, height * 0.9f), 240)
            }
            compose.mainClock.advanceTimeBy(2_500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
        Espresso.pressBack()
        assertCollapsed()
    }

    private fun queueList() = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher("200-row queue") {
        it.config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount == 200
    })

    /** 允许回到任一端，但松手后不能停在两个页面之间，更不能收起整个播放器。 */
    private fun assertQueueOrPlayerSettled(playerTop: Float, queueTop: Float) {
        compose.runOnIdle { assertEquals("queue gestures must not collapse sheet", 0f, back.sheet.offset, 1f) }
        val heading = runCatching { compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top }.getOrNull()
        val queue = runCatching { compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top }.getOrNull()
        assertTrue("page must reach one endpoint: heading=$heading expected=$playerTop queue=$queue expected=$queueTop",
            (heading != null && abs(heading - playerTop) < 1f) || (queue != null && abs(queue - queueTop) < 1f))
    }

    @Test fun queueListFlingThenHeaderDragAlwaysSettles() {
        show(forcePortrait = true, queueSize = 200)
        expand()
        val playerTop = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top
        openQueue()
        val queueTop = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top
        val host = compose.onNodeWithTag("player-test-host")
        compose.mainClock.autoAdvance = false
        try {
            host.performTouchInput { swipe(Offset(width * 0.4f, height * 0.8f), Offset(width * 0.4f, height * 0.4f), 150) }
            compose.mainClock.advanceTimeBy(32)
            host.performTouchInput { swipe(Offset(width * 0.4f, height * 0.14f), Offset(width * 0.4f, height * 0.65f), 450) }
            compose.mainClock.advanceTimeBy(3_000)
        } finally { compose.mainClock.autoAdvance = true }
        assertQueueOrPlayerSettled(playerTop, queueTop)
    }

    @Test fun partialQueueRegrabInsideScrolledListAlwaysSettles() {
        show(forcePortrait = true, queueSize = 200)
        expand()
        val playerTop = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top
        openQueue()
        val queueTop = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top
        queueList().performScrollToIndex(15)
        val host = compose.onNodeWithTag("player-test-host")
        compose.mainClock.autoAdvance = false
        try {
            host.performTouchInput { swipe(Offset(width * 0.4f, height * 0.14f), Offset(width * 0.4f, height * 0.4f), 500) }
            compose.mainClock.advanceTimeBy(32)
            // 页仍在回弹，下一次触摸落在已滚到中段的队列列表。
            host.performTouchInput {
                down(Offset(width * 0.4f, height * 0.75f))
                moveBy(Offset(0f, -height * 0.12f), delayMillis = 150)
            }
            compose.mainClock.advanceTimeBy(160)
            host.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(3_000)
        } finally { compose.mainClock.autoAdvance = true }
        assertQueueOrPlayerSettled(playerTop, queueTop)
    }

    @Test fun interruptedQueueReturnDoesNotFlingAnAlreadyScrolledList() {
        show(forcePortrait = true, queueSize = 200)
        expand()
        val playerTop = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top
        openQueue()
        val queueTop = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top
        queueList().performScrollToIndex(15)
        val host = compose.onNodeWithTag("player-test-host")
        compose.mainClock.autoAdvance = false
        try {
            host.performTouchInput { swipe(Offset(width * 0.4f, height * 0.14f), Offset(width * 0.4f, height * 0.45f), 350) }
            compose.mainClock.advanceTimeBy(16)
            host.performTouchInput {
                down(Offset(width * 0.4f, height * 0.78f))
                moveBy(Offset(0f, height * 0.10f), delayMillis = 100)
                up()
            }
            compose.mainClock.advanceTimeBy(3_000)
        } finally { compose.mainClock.autoAdvance = true }
        assertQueueOrPlayerSettled(playerTop, queueTop)
    }

    @Test fun reversingNestedQueueDragDoesNotLeavePagerWaitingForListFling() {
        show(forcePortrait = true, queueSize = 200)
        expand()
        val playerTop = compose.onNodeWithTag("player-heading").fetchSemanticsNode().boundsInRoot.top
        openQueue()
        val queueTop = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top
        val listOffset = queueList().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val host = compose.onNodeWithTag("player-test-host")
        compose.mainClock.autoAdvance = false
        try {
            // 列表顶部下拖令父页部分露出，同一次手势短距离反向松手。
            host.performTouchInput {
                down(Offset(width * 0.4f, height * 0.42f))
                repeat(12) { moveBy(Offset(0f, height * 0.025f), delayMillis = 16) }
            }
            compose.mainClock.advanceTimeByFrame()
            val during = compose.onNodeWithText("收起播放队列").fetchSemanticsNode().boundsInRoot.top
            assertTrue("must really drag pager off its anchor: $during > $queueTop", during > queueTop + 100f)
            host.performTouchInput {
                repeat(5) { moveBy(Offset(0f, -height * 0.02f), delayMillis = 16) }
                up()
            }
            compose.mainClock.advanceTimeBy(1_000)
            val offsetAfter = queueList().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertEquals("partial-page release must not fling the queue list", listOffset, offsetAfter, 1f)
            assertQueueOrPlayerSettled(playerTop, queueTop)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun backDuringNestedQueueSnapReturnsOnceWithoutReopening() {
        show(forcePortrait = true, queueSize = 200)
        expand()
        openQueue()
        val host = compose.onNodeWithTag("player-test-host")
        compose.mainClock.autoAdvance = false
        try {
            host.performTouchInput {
                down(Offset(width * 0.4f, height * 0.42f))
                repeat(12) { moveBy(Offset(0f, height * 0.025f), delayMillis = 16) }
            }
            compose.mainClock.advanceTimeByFrame()
            host.performTouchInput {
                repeat(5) { moveBy(Offset(0f, -height * 0.02f), delayMillis = 16) }
                up()
            }
            compose.mainClock.advanceTimeBy(32)
            Espresso.pressBack()
            compose.mainClock.advanceTimeBy(2_000)
        } finally { compose.mainClock.autoAdvance = true }
        compose.onNodeWithTag("player-page-1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0f, back.sheet.offset, 1f) }
        Espresso.pressBack()
        assertCollapsed()
    }

    @Test fun verticalLyricsBrowseDoesNotCollapseOrTurnPages() {
        supplyLyrics()
        show(forcePortrait = true)
        expand()
        navigateToPage(2)
        compose.onNodeWithTag("player-full-lyrics").performTouchInput { swipeUp() }
        compose.awaitStable("player-page-2")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        assertPagerSettledOn(2)
    }

    @Test fun miniQueueBackAndHeaderCloseReturnToTheUnderlyingPage() {
        show(forcePortrait = true)
        openQueue()
        Espresso.pressBack()
        assertCollapsed()
        openQueue()
        compose.onNodeWithText("收起播放队列").performClick()
        assertCollapsed()
        // 从 Mini 封面重新展开必须回播放内容，不能残留上次队列页面。
        expand()
        compose.onNodeWithTag("player-page-1").assertIsDisplayed()
    }

    @Test fun queueOpenedFromFullPlayerReturnsToThatPlayerBeforeCollapsing() {
        show(forcePortrait = true)
        expand()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeRight() }
        compose.awaitStable("player-page-0")
        openQueue()
        Espresso.pressBack()
        compose.awaitStable("player-page-0")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        Espresso.pressBack()
        assertCollapsed()
    }

    @Test fun miniQueueKeepsItsReturnOriginAfterStateRestoration() {
        show()
        openQueue()
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
        Espresso.pressBack()
        assertCollapsed()
    }

    @Test fun queueOpenedFromLyricsReturnsToLyricsNotCover() {
        show(forcePortrait = true)
        expand()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        compose.awaitStable("player-page-2")
        openQueue()
        Espresso.pressBack()
        compose.awaitStable("player-page-2")
        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, back.sheet.settledValue) }
        Espresso.pressBack()
        assertCollapsed()
    }

    @Test fun lyricsBackCollapsesInOneStepRatherThanReturningToCover() {
        show(forcePortrait = true)
        expand()
        navigateToPage(2)
        Espresso.pressBack()
        assertCollapsed()
        expand()
        compose.onNodeWithTag("player-page-2").assertIsDisplayed()
    }

    @Test fun informationBackCollapsesInOneStepAndReopensOnCover() {
        show(forcePortrait = true)
        expand()
        navigateToPage(0)
        Espresso.pressBack()
        assertCollapsed()
        // 在点开迷你条之前就应完成复位，避免展开时才从信息页横滑到封面。
        compose.onNodeWithTag("player-page-1", useUnmergedTree = true).assertExists()
        expand()
        compose.onNodeWithTag("player-page-1").assertIsDisplayed()
        assertPagerSettledOn(1)
    }

    @Test fun informationDragResetsOnlyAfterReachingMini() {
        show(forcePortrait = true, bottomMode = true)
        expand()
        navigateToPage(0)
        val host = compose.onNodeWithTag("player-test-host")
        host.performTouchInput {
            down(Offset(center.x, height * 0.2f))
            moveTo(Offset(center.x, height * 0.32f), delayMillis = 120)
        }
        compose.runOnIdle { assertTrue(back.sheet.offset > 0f) }
        host.performTouchInput {
            advanceEventTime(160)
            up()
        }
        compose.awaitStable("player-page-0")
        assertPagerSettledOn(0)
        host.performTouchInput {
            swipe(Offset(center.x, height * 0.2f), Offset(center.x, height * 0.85f), 650)
        }
        assertCollapsed()
        expand()
        compose.onNodeWithTag("player-page-1").assertIsDisplayed()
    }

    @Test fun expandedInformationBackDoesNotNavigateToHiddenLyricsFirst() {
        assertInformationReopensOnLyrics(DpSize(900.dp, 600.dp), "player-page-tab-")
    }

    @Test fun compactInformationReopensOnLyricsWithMotionDisabled() {
        motionScale.floatValue = 0f
        assertInformationReopensOnLyrics(DpSize(720.dp, 360.dp), "player-compact-tab-")
    }

    private fun assertInformationReopensOnLyrics(viewport: DpSize, tabPrefix: String) {
        show(viewport = viewport)
        expand()
        compose.onNodeWithTag("${tabPrefix}0").performClick()
        compose.awaitStable("player-page-0")
        Espresso.pressBack()
        assertCollapsed()
        expand()
        compose.onNodeWithTag("${tabPrefix}2").assertIsSelected()
        compose.onNodeWithTag("player-page-2").assertIsDisplayed()
    }
}
