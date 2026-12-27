package com.leyu.melora.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.ui.theme.MeloraAppearance
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

@OptIn(DelicateCoilApi::class)
class PlayerArtworkHandoffTest {
    private val motionScale = mutableFloatStateOf(1f)
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = object : MotionDurationScale {
        override val scaleFactor: Float get() = motionScale.floatValue
    }))

    private val underlay = Color(0xFFCEF7D3)
    private val first = Cover("https://artwork-handoff.invalid/first")
    private val next = Cover("https://artwork-handoff.invalid/next")
    private val local = Cover("file:///artwork-handoff/local.png")
    private val covers = listOf(first, next, local).associateBy(Cover::url)
    private data class Track(val uid: String, val artwork: String?)
    private val track = mutableStateOf(Track("first", first.url))
    private val mounted = mutableStateOf(false)
    private val retriesEnabled = mutableStateOf(true)
    private lateinit var originalLoader: ImageLoader
    private lateinit var fixtureLoader: ImageLoader

    @Before fun useControlledCoverRequests() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        originalLoader = SingletonImageLoader.get(context)
        fixtureLoader = ImageLoader.Builder(context)
            .components { add(CoverFetcher(covers)) }
            .eventListener(object : EventListener() {
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    covers[request.data.toString()]?.failures?.incrementAndGet()
                }
            })
            .build()
        SingletonImageLoader.setUnsafe(fixtureLoader)
        first.result.complete(Color.Red)
    }

    @After fun restoreCoverRequests() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        SingletonImageLoader.setUnsafe(originalLoader)
        fixtureLoader.shutdown()
    }

    @Test fun miniCoverShadowFollowsSheetProgressWhenArtworkIsPresent() {
        val sheetProgress = mutableFloatStateOf(0f)
        val style = mutableStateOf(PlayerCoverStyle.Default)
        val background = mutableStateOf(Color.White)
        val artwork = PlayerArtwork { 0f }
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.Red.toArgb())
        }.asImage()
        compose.setContent {
            Box(Modifier.testTag("dock").background(background.value).padding(10.dp)) {
                NowPlayingArtwork(
                    artwork,
                    style.value,
                    Modifier.size(54.dp),
                    cornerRadius = 11,
                    miniShadowAlpha = { playerMiniShadowAlpha(sheetProgress.floatValue) },
                )
            }
        }
        fun shadowDepthAt(progress: Float): Float {
            compose.runOnIdle { sheetProgress.floatValue = progress }
            val dock = compose.onNodeWithTag("dock").captureToImage()
            // 按实际 padding 的取整确定封面下沿，暗色下单个像素的半影可能量化为零。
            val top = dock.height - with(compose.density) { 10.dp.roundToPx() }
            val xs = dock.width / 3 until dock.width * 2 / 3
            val ys = top until top + with(compose.density) { 4.dp.roundToPx() }
            val pixels = dock.toPixelMap()
            val backgroundRed = pixels[0, 0].red
            var depth = 0f
            for (y in ys) for (x in xs) depth += backgroundRed - pixels[x, y].red
            return depth / (xs.count() * ys.count())
        }
        val originalEInk = MeloraAppearance.isEInk
        try {
            compose.runOnIdle { MeloraAppearance.isEInk = false }
            assertTrue("缺图占位不应投影", shadowDepthAt(0f) <= 0f)
            compose.runOnIdle { artwork.show(image) }
            for (color in listOf(Color.White, Color(0xFF303030))) {
                compose.runOnIdle { background.value = color }
                for (target in PlayerCoverStyle.entries) {
                    compose.runOnIdle { style.value = target }
                    compose.waitForIdle()
                    val collapsed = shadowDepthAt(0f)
                    val fading = shadowDepthAt(0.1f)
                    val hidden = shadowDepthAt(0.2f)
                    val returning = shadowDepthAt(0.1f)
                    assertTrue(
                        "$target 在 $color 背景上的投影应逐渐淡出：$collapsed, $fading, $hidden",
                        collapsed > fading && fading > hidden && hidden <= 0f,
                    )
                    assertTrue("$target 反向拖动时应恢复同样的半影", abs(returning - fading) <= 1f / 255f)
                }
            }
            compose.runOnIdle {
                background.value = Color.White
                MeloraAppearance.isEInk = true
            }
            assertTrue("墨水屏不应投影", shadowDepthAt(0f) <= 0f)
        } finally {
            compose.runOnIdle { MeloraAppearance.isEInk = originalEInk }
        }
    }

    @Test fun fastCoverBlendsFromThePreviousLabelWithoutAnEmptyFrame() {
        show()
        select("next", next.url)
        awaitRequests(next)
        compose.mainClock.advanceTimeByFrame()
        assertColor(Color.Red, label())

        next.result.complete(Color.Blue)
        val frames = collectUntil { near(it, Color.Blue) }
        assertTrue("两张标签应有可见的混合帧：$frames", frames.any { it.red > 0.1f && it.blue > 0.1f })
        assertTrue("等待和淡入期间标签应始终有实心底图：$frames",
            frames.all { it.red + it.blue > 0.85f && it.green < 0.08f })
    }

    @Test fun emptyAddressBeforeEmbeddedArtworkKeepsTheLastCover() {
        show(style = PlayerCoverStyle.Default)
        select("next", null)
        compose.mainClock.advanceTimeBy(144)
        assertColor(Color.Red, label())
        select("next", local.url)
        awaitRequests(local)
        local.result.complete(Color.Green)
        val frames = collectUntil { near(it, Color.Green) }
        assertTrue("空地址回填只能在新旧两张图之间交接：$frames",
            frames.all { it.blue < 0.05f && it.green + it.red > 0.9f })
    }

    @Test fun rapidSkipsAcrossEmptyAddressesOnlyBlendTheLastCircle() {
        show(style = PlayerCoverStyle.Circle)
        select("next", next.url)
        awaitRequests(next)
        select("skip", "")
        compose.mainClock.advanceTimeBy(64)
        next.result.complete(Color.Blue)
        select("local", null)
        compose.mainClock.advanceTimeBy(80)
        assertColor(Color.Red, label())
        select("local", local.url)
        awaitRequests(local)
        local.result.complete(Color.Green)
        val frames = collectUntil { near(it, Color.Green) }
        assertTrue("跳过的封面和播放器底色都不应闪现：$frames", frames.all { it.blue < 0.05f })
    }

    @Test fun missingThenPendingAddressCannotExtendTheFadeDeadline() {
        show(style = PlayerCoverStyle.Default)
        select("skip", null)
        compose.mainClock.advanceTimeBy(240)
        assertColor(Color.Red, label())
        select("next", next.url)
        compose.mainClock.advanceTimeBy(168)
        val mixed = label()
        assertTrue("等待窗口末尾应柔和淡出：$mixed", mixed.green in 0.01f..0.85f)
        compose.mainClock.advanceTimeBy(96)
        assertTrue("旧封面应已退出", label().green > 0.85f)
        next.result.complete(Color.Blue)
        collectUntil { near(it, Color.Blue) }
    }

    @Test fun coverArrivingDuringReleaseBlendsFromTheVisibleFrame() {
        show(style = PlayerCoverStyle.Circle)
        select("next", next.url)
        compose.mainClock.advanceTimeBy(400)
        val mixed = label()
        assertTrue("旧图应已开始淡出：$mixed", mixed.green in 0.01f..0.85f)
        next.result.complete(Color.Blue)
        val frames = collectUntil { near(it, Color.Blue) }
        assertTrue("新图接入时不应跳回完整旧图：$frames", frames.all { it.blue >= mixed.blue - 0.05f })
    }

    @Test fun missingArtworkLeavesOnlyTheNoteOverTheParentColor() {
        show(initial = Track("missing", null), style = PlayerCoverStyle.Default)
        compose.mainClock.advanceTimeBy(800)
        val pixels = compose.onNodeWithTag("cover").captureToImage().toPixelMap()
        for (x in listOf(10, 30, 70, 90)) {
            for (y in listOf(10, 50, 90)) {
                assertColor(underlay, pixels[pixels.width * x / 100, pixels.height * y / 100])
            }
        }
        assertTrue("确认缺图后中央应显示音符", (40..60).any { x ->
            (40..60).any { y -> pixels[pixels.width * x / 100, pixels.height * y / 100].green < 0.65f }
        })
    }

    @Test fun confirmedMissingCoverHandoffsToTheNoteAtLowAndZeroScale() {
        show(style = PlayerCoverStyle.Default)
        fun notePixel(): Color {
            val image = compose.onNodeWithTag("cover").captureToImage()
            // 音符左侧的实心圆，定位于 28% 图标内部。
            return image.toPixelMap(
                (image.width * 0.381f).toInt(), (image.height * 0.579f).toInt(),
                width = 1, height = 1,
            )[0, 0]
        }
        for (scale in listOf(0.5f, 0.25f, 0f)) {
            compose.runOnIdle { motionScale.floatValue = scale }
            compose.mainClock.advanceTimeByFrame()
            select("missing-$scale", null)
            compose.mainClock.advanceTimeBy(320)
            assertColor(Color.Red, notePixel())
            val samples = List(15) {
                compose.mainClock.advanceTimeByFrame()
                notePixel()
            }
            val note = samples.last()
            assertTrue("scale $scale must show the note", note.green < underlay.green - 0.15f)
            assertTrue("scale $scale left a blank frame before showing the note: $samples",
                samples.all { it.green < underlay.green - 0.12f })
            if (scale == 0f) {
                assertTrue("zero scale should switch directly", samples.all { near(it, Color.Red) || near(it, note) })
            }
            select("first", first.url)
            collectUntil { near(it, Color.Red) }
        }
    }

    @Test fun slowCoverReleasesThePreviousTrackWhileTheNewRequestIsStillPending() {
        show(initial = Track("missing", null), style = PlayerCoverStyle.Default)
        val placeholder = label()
        select("first", first.url)
        collectUntil { near(it, Color.Red) }
        select("next", next.url)
        awaitRequests(next)
        compose.mainClock.advanceTimeBy(1_000)
        assertColor(placeholder, label())
        next.result.complete(Color.Blue)
        collectUntil { near(it, Color.Blue) }
    }

    @Test fun skippingAnotherPendingTrackDoesNotRestartTheHold() {
        show(initial = Track("missing", null), style = PlayerCoverStyle.Circle)
        val placeholder = label()
        select("first", first.url)
        collectUntil { near(it, Color.Red) }
        select("next", next.url)
        awaitRequests(next)
        compose.mainClock.advanceTimeBy(260)
        assertColor(Color.Red, label())
        select("local", local.url)
        awaitRequests(local)
        compose.mainClock.advanceTimeBy(240)
        assertColor(placeholder, label())
        local.result.complete(Color.Green)
        collectUntil { near(it, Color.Green) }
    }

    @Test fun rapidSkipOnlyShowsTheLatestCoverEvenIfTheAbandonedRequestFinishes() {
        show(initial = Track("missing", null))
        val placeholder = label()
        select("first", first.url)
        collectUntil { near(it, Color.Red) }
        select("next", next.url)
        awaitRequests(next)
        // 等待旧封面的保留窗口结束，此时被跳过曲目的封面请求仍未完成。
        compose.mainClock.advanceTimeBy(500)
        assertColor(placeholder, label())
        select("local", local.url)
        compose.mainClock.advanceTimeByFrame()
        next.result.complete(Color.Blue)
        compose.waitUntil(8_000) {
            compose.mainClock.advanceTimeByFrame()
            assertColor(placeholder, label())
            local.requests.get() > 0
        }
        local.result.complete(Color.Green)
        val frames = collectUntil { near(it, Color.Green) }
        assertTrue("跳过的蓝色封面不应重新出现：$frames", frames.all { it.blue < 0.25f })
    }

    @Test fun replacingAnArtworkDuringItsFadeKeepsTheVisibleBlend() {
        show()
        select("next", next.url)
        awaitRequests(next)
        next.result.complete(Color.Blue)
        val mixed = collectUntil { it.blue in 0.25f..0.75f }.last()

        // 播放器可以先取得在线图，再为同一首歌回填实际播放文件的内嵌封面。
        select("next", local.url)
        val pending = collectUntil { local.requests.get() > 0 && near(it, Color.Blue) }
        assertTrue("换地址后已进入画面的蓝色不能跳回红色：$mixed，$pending",
            pending.all { it.blue >= mixed.blue - 0.05f })
        compose.mainClock.advanceTimeBy(1_000)
        assertColor(Color.Blue, label())
        local.result.complete(Color.Green)
        val finalFade = collectUntil { near(it, Color.Green) }
        assertTrue("蓝色底图应连续过渡到绿色：$finalFade",
            finalFade.all { it.red < 0.08f && it.blue + it.green > 0.85f })
    }

    @Test fun skippingWhileACoverIsBlendingHandsOffToTheLatestCoverImmediately() {
        show(style = PlayerCoverStyle.Default)
        compose.runOnIdle { motionScale.floatValue = 5f }
        select("next", next.url)
        awaitRequests(next)
        next.result.complete(Color.Blue)
        val mixed = collectUntil { it.blue in 0.25f..0.5f }.last()

        select("third", local.url)
        awaitRequests(local)
        compose.mainClock.advanceTimeBy(64)
        val waiting = label()
        assertTrue("切歌应停留在已经混合的封面：$mixed，$waiting", abs(waiting.blue - mixed.blue) < 0.08f)

        // 慢放只用于捕捉并冻结红蓝混合帧。新图按正常速度逐帧检查，避免在软件渲染上放大截图开销。
        compose.runOnIdle { motionScale.floatValue = 1f }
        local.result.complete(Color.Green)
        val frames = collectUntil { near(it, Color.Green) }
        val takeover = frames.first { it.green > 0.1f }
        assertTrue("绿色封面要在旧淡入完成前出现：$takeover", takeover.red > 0.2f && takeover.blue > 0.1f)
        assertTrue("旧图保留到新图接管，期间无空帧：$frames", frames.all {
            minOf(it.red, it.blue, it.green) < 0.72f
        })
    }

    @Test fun sharedAlbumCoverBelongsToTheNewTrackDuringItsLocalArtworkLookup() {
        show(style = PlayerCoverStyle.Default)
        select("next", first.url)
        compose.mainClock.advanceTimeBy(500)
        assertColor(Color.Red, label())
        select("next", local.url)
        awaitRequests(local)
        compose.mainClock.advanceTimeBy(1_000)
        assertColor(Color.Red, label())
        local.result.complete(Color.Green)
        collectUntil { near(it, Color.Green) }
    }

    @Test fun missingArtworkAndExhaustedRetriesUseThePlaceholder() {
        val failedUrl = AtomicReference<String?>()
        show(initial = Track("missing", null), onLoadFailure = { failedUrl.set(it) })
        val placeholder = label()

        select("first", first.url)
        collectUntil { near(it, Color.Red) }
        select("next", next.url)
        awaitRequests(next)
        next.result.completeExceptionally(IOException("Fixture image failed"))
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            next.failures.get() > 0
        }
        // 旧图先退出，当前曲目的两次重试仍会照常执行。
        collectUntil { near(it, placeholder) }
        assertTrue(next.requests.get() < 3)
        assertNull(failedUrl.get())
        awaitRequests(next, count = 3)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            failedUrl.get() != null
        }
        assertEquals(next.url, failedUrl.get())
        assertColor(placeholder, label())

        select("first", first.url)
        collectUntil { near(it, Color.Red) }
        select("missing", null)
        collectUntil { near(it, placeholder) }
    }

    @Test fun failedReplacementShowsThePlaceholderAndCanRetryWhenEnabled() {
        retriesEnabled.value = false
        show(initial = Track("missing", null), style = PlayerCoverStyle.Default)
        val placeholder = label()
        select("first", first.url)
        collectUntil { near(it, Color.Red) }
        select("first", next.url)
        awaitRequests(next)
        next.result.completeExceptionally(IOException("Fixture image failed"))
        collectUntil { near(it, placeholder) }
        assertTrue(next.requests.get() == 1)

        compose.runOnIdle { retriesEnabled.value = true }
        awaitRequests(next, count = 3)
    }

    private fun show(
        initial: Track = track.value,
        style: PlayerCoverStyle = PlayerCoverStyle.Vinyl,
        onLoadFailure: suspend (String) -> Unit = {},
    ) {
        track.value = initial
        mounted.value = true
        compose.setContent {
            if (mounted.value) {
                val requested = track.value
                val record = if (style == PlayerCoverStyle.Vinyl) {
                    rememberVinylRecordChange(requested.uid, requested.artwork, enabled = true)
                } else null
                val artwork = rememberPlayerArtwork(
                    requested.artwork, requested.uid,
                    sizePx = with(LocalDensity.current) { 176.dp.roundToPx() },
                    retryOnError = retriesEnabled.value, motionEnabled = true,
                    darkness = { 0f }, recordChange = record, onLoadFailure = onLoadFailure,
                )
                NowPlayingArtwork(
                    artwork, style,
                    Modifier.size(176.dp).background(underlay).testTag("cover"),
                    recordChange = record,
                )
            }
        }
        compose.waitForIdle()
        if (initial.artwork == first.url) compose.waitUntil(5_000) { near(label(), Color.Red) }
        compose.mainClock.advanceTimeBy(320)
        compose.mainClock.autoAdvance = false
    }

    private fun select(uid: String, url: String?) {
        compose.runOnIdle { track.value = Track(uid, url) }
    }

    private fun awaitRequests(cover: Cover, count: Int = 1) {
        compose.waitUntil(8_000) {
            compose.mainClock.advanceTimeByFrame()
            cover.requests.get() >= count
        }
    }

    private fun collectUntil(condition: (Color) -> Boolean): List<Color> {
        val frames = mutableListOf<Color>()
        compose.waitUntil(8_000) {
            compose.mainClock.advanceTimeByFrame()
            val pixel = label()
            frames += pixel
            condition(pixel)
        }
        return frames
    }

    private fun label(): Color {
        val image = compose.onNodeWithTag("cover").captureToImage()
        // 在封面区域内取样，避开中央的缺图图案。
        return image.toPixelMap(image.width / 2, (image.height * 0.59f).toInt(), width = 1, height = 1)[0, 0]
    }

    private fun assertColor(expected: Color, actual: Color) {
        assertTrue("期望 $expected，实际 $actual", near(actual, expected))
    }

    private fun near(actual: Color, expected: Color): Boolean =
        abs(actual.red - expected.red) < 0.04f && abs(actual.green - expected.green) < 0.04f &&
            abs(actual.blue - expected.blue) < 0.04f

    private class Cover(val url: String) {
        val requests = AtomicInteger()
        val failures = AtomicInteger()
        val result = CompletableDeferred<Color>()
    }

    private class CoverFetcher(private val covers: Map<String, Cover>) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val cover = covers[data.toString()] ?: return null
            return object : Fetcher {
                override suspend fun fetch(): FetchResult {
                    cover.requests.incrementAndGet()
                    val color = cover.result.await()
                    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(color.toArgb())
                    return ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK)
                }
            }
        }
    }
}
