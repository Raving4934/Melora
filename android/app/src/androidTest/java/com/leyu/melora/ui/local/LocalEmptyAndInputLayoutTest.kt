package com.leyu.melora.ui.local

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import com.leyu.melora.ui.common.PlaylistControlsHeight
import com.leyu.melora.ui.common.ChromeFloatingBar
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.LocalChromeStartBleed
import com.leyu.melora.ui.common.LocalChromeTopInset
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurDefaults
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.theme.componentBlurSupported
import com.leyu.melora.playback.ThemeMode
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.filters.SdkSuppress
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.local.LocalMediaIoCoordinator
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalSongsContent
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.theme.MeloraAppearance
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.assertTextContains
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class LocalEmptyAndInputLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val previousBlur = MeloraSettings.componentBlurMode.value
    private val previousTheme = MeloraSettings.themeMode.value
    private val shared = SongListState(mutableStateOf(emptyList<LocalSong>()), mutableStateOf(false), mutableStateOf(null))
    @After fun restore() {
        MeloraSettings.componentBlurMode.value = previousBlur
        MeloraSettings.themeMode.value = previousTheme
    }

    @Test fun refreshingLocalArtworkKeepsThePaintedCoverUntilTheNewFileIsRead() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "local-artwork-refresh").toFile()
        try {
            val coverFile = File(directory, "cover.png")
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.RED)
                coverFile.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val audio = File(directory, "song.mp3")
            val replacement = File(directory, "replacement.mp3")
            for (file in listOf(audio, replacement)) {
                InstrumentationRegistry.getInstrumentation().context.assets.open("audio/fixture-128.mp3").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            }
            val original = LocalSong(
                id = directory.name, uri = Uri.fromFile(audio).toString(), title = "歌曲",
                artist = "", album = "", durationMs = 0L, sizeBytes = audio.length(), mimeType = "audio/mpeg",
                sampleRate = 0, bitrate = 0, modifiedAt = audio.lastModified(), addedAt = audio.lastModified(),
                folder = directory.absolutePath, coverUri = Uri.fromFile(coverFile).toString(),
            )
            val song = mutableStateOf(original)
            compose.setContent {
                MeloraTheme {
                    LocalSongArtwork(song.value, Modifier.requiredSize(48.dp).testTag("refreshing-local-cover"))
                }
            }
            val cover = compose.onNodeWithTag("refreshing-local-cover")
            fun displaysCover(): Boolean {
                val pixels = cover.captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                return center.red > 0.9f && center.green < 0.1f && center.blue < 0.1f
            }
            for (file in listOf(audio, replacement)) {
                compose.runOnIdle { song.value = original }
                compose.waitUntil(5_000) { displaysCover() }
                val media = Uri.fromFile(file)
                val writing = CountDownLatch(1)
                val finishWrite = CountDownLatch(1)
                val writer = launch(Dispatchers.Default) {
                    LocalMediaIoCoordinator.withWrite(context, media) {
                        writing.countDown()
                        check(finishWrite.await(15, TimeUnit.SECONDS))
                    }
                }
                try {
                    assertTrue(writing.await(5, TimeUnit.SECONDS))
                    compose.runOnIdle {
                        song.value = original.copy(
                            uri = media.toString(), modifiedAt = original.modifiedAt + 1, coverUri = null,
                        )
                    }
                    if (file == audio) {
                        assertTrue("刷新同一首歌时应保留已显示的封面", displaysCover())
                    } else {
                        assertFalse("换成不同文件时应清除旧封面", displaysCover())
                    }
                } finally {
                    finishWrite.countDown()
                }
                writer.join()
                compose.waitUntil(5_000) { !displaysCover() }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private data class StripeSample(val mean: Float, val contrast: Float)
    private data class ChromeFadeSamples(
        val rowTop: StripeSample,
        val fadeStart: StripeSample,
        val fadeMiddle: StripeSample,
        val fadeEnd: StripeSample,
        val bodyStart: StripeSample,
        val bodyMiddle: StripeSample,
        val restored: StripeSample,
    )

    private fun stripeSample(image: PixelMap, fixture: DpRect, rootY: Float): StripeSample {
        val y = ((rootY - fixture.top.value) * image.height / (fixture.bottom.value - fixture.top.value))
            .roundToInt().coerceIn(0, image.height - 1)
        val values = (image.width * 3 / 10 until image.width * 7 / 10).map { x ->
            val color = image[x, y]
            color.red * 0.2126f + color.green * 0.7152f + color.blue * 0.0722f
        }
        val mean = values.average().toFloat()
        val contrast = sqrt(values.sumOf { ((it - mean) * (it - mean)).toDouble() } / values.size).toFloat()
        return StripeSample(mean, contrast)
    }

    private fun regionContrast(image: PixelMap, fixture: DpRect, region: DpRect, rootY: Float): Float {
        val scaleX = image.width / (fixture.right.value - fixture.left.value)
        val scaleY = image.height / (fixture.bottom.value - fixture.top.value)
        val left = ((region.left.value - fixture.left.value) * scaleX).roundToInt().coerceIn(0, image.width - 1)
        val right = ((region.right.value - fixture.left.value) * scaleX).roundToInt().coerceIn(left + 1, image.width)
        val y = ((rootY - fixture.top.value) * scaleY).roundToInt().coerceIn(0, image.height - 1)
        val values = (left until right).map { x ->
            val color = image[x, y]
            color.red * 0.2126f + color.green * 0.7152f + color.blue * 0.0722f
        }
        val mean = values.average().toFloat()
        return sqrt(values.sumOf { ((it - mean) * (it - mean)).toDouble() } / values.size).toFloat()
    }

    private fun meanPixelDifference(first: PixelMap, second: PixelMap, fixture: DpRect, region: DpRect): Float {
        require(first.width == second.width && first.height == second.height)
        val scaleX = first.width / (fixture.right.value - fixture.left.value)
        val scaleY = first.height / (fixture.bottom.value - fixture.top.value)
        val left = ((region.left.value - fixture.left.value) * scaleX).roundToInt().coerceIn(0, first.width - 1)
        val right = ((region.right.value - fixture.left.value) * scaleX).roundToInt().coerceIn(left + 1, first.width)
        val top = ((region.top.value - fixture.top.value) * scaleY).roundToInt().coerceIn(0, first.height - 1)
        val bottom = ((region.bottom.value - fixture.top.value) * scaleY).roundToInt().coerceIn(top + 1, first.height)
        var difference = 0f
        var channelCount = 0
        for (y in top until bottom) for (x in left until right) {
            val before = first[x, y]
            val after = second[x, y]
            difference += abs(before.red - after.red) + abs(before.green - after.green) + abs(before.blue - after.blue)
            channelCount += 3
        }
        return difference / channelCount
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @androidx.compose.runtime.Composable
    private fun StripeSource(source: HazeState) {
        Box(Modifier.fillMaxSize().hazeSource(source).drawBehind {
            val stripeWidth = 2.dp.toPx()
            var x = 0f
            var index = 0
            while (x < size.width) {
                val width = minOf(stripeWidth, size.width - x)
                drawRect(
                    color = if (index++ % 2 == 0) Color.Black else Color.White,
                    topLeft = Offset(x, 0f), size = Size(width, size.height),
                )
                x += width
            }
        })
    }

    private fun awaitChromeFade(
        boundaryY: Float,
        label: String,
        fixtureTag: String = "stripe-fixture",
    ): ChromeFadeSamples {
        var latest: ChromeFadeSamples? = null
        compose.waitUntil(5_000) {
            val fixtureNode = compose.onNodeWithTag(fixtureTag)
            val image = fixtureNode.captureToImage().toPixelMap()
            val bounds = fixtureNode.getUnclippedBoundsInRoot()
            fun at(offset: Float) = stripeSample(image, bounds, boundaryY + offset)
            ChromeFadeSamples(
                rowTop = at(-42f), fadeStart = at(-26f), fadeMiddle = at(-14f), fadeEnd = at(-2f),
                bodyStart = at(2f), bodyMiddle = at(14f), restored = at(38f),
            ).also { latest = it }.let {
                it.restored.contrast > 0.2f && it.rowTop.contrast < it.restored.contrast * 0.3f &&
                    it.fadeStart.contrast < it.fadeMiddle.contrast &&
                    it.fadeMiddle.contrast < it.fadeEnd.contrast &&
                    it.bodyStart.contrast > it.restored.contrast * 0.8f
            }
        }
        val samples = checkNotNull(latest) { "$label: 未捕获到条纹像素" }
        val baseline = samples.restored.contrast
        assertTrue("$label: 双行材质上部应保持模糊，samples=$samples", samples.rowTop.contrast < baseline * 0.3f)
        assertTrue("$label: 栏内渐隐起点应仍充分模糊，samples=$samples", samples.fadeStart.contrast < baseline * 0.3f)
        assertTrue("$label: 栏内末28dp应逐步恢复条纹对比度，samples=$samples",
            samples.fadeStart.contrast < samples.fadeMiddle.contrast && samples.fadeMiddle.contrast < samples.fadeEnd.contrast)
        assertTrue("$label: 栏内渐隐末端应接近清晰正文，samples=$samples", samples.fadeEnd.contrast > baseline * 0.75f)
        assertTrue("$label: 渐隐末端到边界下不能出现硬线，samples=$samples",
            abs(samples.fadeEnd.contrast - samples.bodyStart.contrast) < baseline * 0.18f)
        assertTrue("$label: 材质边界下正文应立即恢复清晰，samples=$samples", samples.bodyStart.contrast > baseline * 0.8f)
        assertTrue("$label: 边界下正文不应继续渐隐，samples=$samples", samples.bodyMiddle.contrast > baseline * 0.8f)
        assertTrue("$label: 边界下正文应保持原始清晰度，samples=$samples",
            abs(samples.bodyStart.contrast - baseline) < baseline * 0.2f &&
                abs(samples.bodyMiddle.contrast - baseline) < baseline * 0.2f)
        return samples
    }

    @Test fun searchRouteAndQueryRestoreTogetherAndReopeningStartsEmpty() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MeloraTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    Box(Modifier.widthIn(max = 390.dp)) {
                        LocalSongsPage(content = LocalSongsContent(), deletion = rememberLocalSongDeletion(), onOpenDrawer = {})
                    }
                }
            }
        }
        val open = compose.onNodeWithContentDescription("搜索本地歌曲")
        compose.awaitStable(open)
        open.performClick()
        compose.awaitStable(compose.onNode(hasSetTextAction()))
        compose.onNode(hasSetTextAction()).performTextInput("恢复关键词")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction()).assertTextContains("恢复关键词")
        val cancel = compose.onNodeWithText("取消")
        compose.awaitStable(cancel)
        cancel.performClick()
        compose.awaitStable(open)
        open.performClick()
        compose.awaitStable(compose.onNodeWithText("在 0 首歌曲中搜索"))
    }

    @Test fun openingSearchBeforeSortFinishesNeverReportsAnEmptyLibrary() {
        val content = mutableStateOf<LocalSongsContent?>(null)
        compose.setContent {
            MeloraTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    Box(Modifier.widthIn(max = 390.dp)) {
                        LocalSongsPage(content = content.value, deletion = rememberLocalSongDeletion(), onOpenDrawer = {})
                    }
                }
            }
        }
        compose.onNodeWithText("还没有本地歌曲").assertDoesNotExist()
        compose.onNodeWithContentDescription("搜索本地歌曲").performClick()
        compose.onNodeWithText("在 0 首歌曲中搜索").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("测试")
        compose.onNodeWithText("未找到与「测试」相关的歌曲").assertDoesNotExist()
        compose.runOnIdle { content.value = LocalSongsContent() }
        compose.onNodeWithText("未找到与「测试」相关的歌曲").assertIsDisplayed()
    }

    @Test fun emptyStateIsBelowTheWholeFixedHeaderWithAndWithoutBlur() {
        lateinit var list: LazyGridState
        var minimumPadding = 0
        compose.setContent {
            list = rememberLazyGridState()
            minimumPadding = with(LocalDensity.current) { (112.dp + 24.dp).roundToPx() }
            MeloraTheme {
                CompositionLocalProvider(LocalSongListState provides shared) {
                    LocalSongsListContent(
                        content = LocalSongsContent(),
                        selection = SongSelectionState(), listState = list,
                        onOpenDrawer = {}, onOpenSearch = {}, onOpenSortSheet = {}, onMore = {},
                        onDeleteSelection = {}, onAddToPlaylist = {}, pullEnabled = true,
                        refreshing = false, onRefresh = {},
                    )
                }
            }
        }
        for (blur in listOf(false, true)) {
            compose.runOnIdle { MeloraSettings.componentBlurMode.value = if (blur) ComponentBlurMode.Header else ComponentBlurMode.Off }
            compose.onNodeWithText("还没有本地歌曲").assertIsDisplayed()
            compose.runOnIdle {
                assertTrue("空态不能绘制到固定栏背后", list.layoutInfo.beforeContentPadding >= minimumPadding)
            }
        }
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @Test fun chromeBlurUpdatesSourceClearsRemovedContentAndKeepsLayoutWhenToggled() {
        val sourceColor = mutableStateOf(Color.Red)
        val showSource = mutableStateOf(true)
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        compose.setContent {
            val source = rememberHazeState()
            MeloraTheme {
                ChromeScaffold(
                    modifier = Modifier.requiredSize(240.dp, 300.dp),
                    containerColor = Color.White, headerColor = Color.White,
                    contentSource = source, expectedTopBarHeight = 100.dp,
                    topBar = { Box(Modifier.fillMaxWidth().height(100.dp).testTag("blur-header")) },
                ) {
                    if (showSource.value) Box(Modifier.fillMaxSize().hazeSource(source).background(sourceColor.value))
                }
            }
        }
        val header = compose.onNodeWithTag("blur-header")
        fun awaitColor(predicate: (Color) -> Boolean) = compose.waitUntil(5_000) {
            val pixels = header.captureToImage().toPixelMap()
            predicate(pixels[pixels.width / 2, pixels.height * 3 / 5])
        }
        fun awaitWhite() = awaitColor { it.red > 0.95f && it.green > 0.95f && it.blue > 0.95f }
        val supportsBlur = componentBlurSupported && HazeBlurDefaults.isBlurEnabledByDefault()
        if (supportsBlur) awaitColor { it.red > it.blue + 0.15f } else awaitWhite()
        val bounds = header.getUnclippedBoundsInRoot()
        compose.runOnIdle { sourceColor.value = Color.Blue }
        if (supportsBlur) awaitColor { it.blue > it.red + 0.15f } else awaitWhite()
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Off }
        awaitWhite()
        assertEquals(bounds, header.getUnclippedBoundsInRoot())
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        if (supportsBlur) awaitColor { it.blue > it.red + 0.15f } else awaitWhite()
        assertEquals(bounds, header.getUnclippedBoundsInRoot())
        compose.runOnIdle { showSource.value = false }
        awaitWhite()
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @SdkSuppress(minSdkVersion = 33)
    @Test fun paddedListSamplesUnderTheHeaderAndReturnsToAStableBlankTop() {
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        compose.setContent {
            MeloraTheme {
                val list = rememberLazyListState()
                ChromeScaffold(
                    modifier = Modifier.requiredSize(240.dp, 300.dp),
                    containerColor = Color.White, headerColor = Color.White,
                    topBar = { Box(Modifier.fillMaxWidth().height(100.dp).testTag("header")) },
                ) {
                    LazyColumn(
                        state = list, modifier = Modifier.fillMaxSize().testTag("padded-list"),
                        contentPadding = chromeContentPadding(PaddingValues(top = 6.dp)),
                    ) {
                        items(20) { Box(Modifier.fillMaxWidth().height(72.dp).background(Color.Red)) }
                    }
                }
            }
        }
        val header = compose.onNodeWithTag("header")
        val list = compose.onNodeWithTag("padded-list")
        val bounds = header.getUnclippedBoundsInRoot()
        fun checkHeader(scrolled: Boolean) {
            val tinted = scrolled && componentBlurSupported && HazeBlurDefaults.isBlurEnabledByDefault()
            compose.waitUntil(5_000) {
                val pixels = header.captureToImage().toPixelMap()
                val color = pixels[pixels.width / 2, pixels.height * 3 / 5]
                if (tinted) color.red > color.blue + 0.15f else color.blue > 0.95f
            }
            assertEquals(bounds, header.getUnclippedBoundsInRoot())
        }
        checkHeader(false)
        list.performScrollToIndex(4)
        checkHeader(true)
        list.performScrollToIndex(0)
        checkHeader(false)
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @SdkSuppress(minSdkVersion = 33)
    @Test fun mergedSecondaryRowFadesInsideHeaderWithoutCoveringBody() {
        val clicks = mutableStateOf(0)
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Off }
        compose.setContent {
            val source = rememberHazeState()
            val canvas = MeloraAppearance.canvas
            MeloraTheme {
                Box(Modifier.fillMaxSize().testTag("stripe-fixture")) {
                    ChromeScaffold(
                        modifier = Modifier.fillMaxSize(), containerColor = canvas, headerColor = canvas,
                        contentSource = source, expectedTopBarHeight = 110.dp, hasSecondaryRow = true,
                        topBar = {
                            Column(Modifier.fillMaxWidth().testTag("merged-header")) {
                                Box(Modifier.fillMaxWidth().height(64.dp))
                                Box(Modifier.fillMaxWidth().height(46.dp))
                            }
                        },
                    ) {
                        val topInset = LocalChromeTopInset.current
                        Box(Modifier.fillMaxSize()) {
                            StripeSource(source)
                            Button(
                                onClick = { clicks.value++ },
                                modifier = Modifier.align(androidx.compose.ui.Alignment.TopEnd)
                                    .offset(y = topInset - 1.dp).requiredSize(36.dp).testTag("merged-tail-button"),
                                contentPadding = PaddingValues(0.dp),
                            ) { Text("+") }
                        }
                    }
                }
            }
        }
        val header = compose.onNodeWithTag("merged-header")
        for (dark in listOf(false, true)) {
            compose.runOnIdle {
                MeloraSettings.themeMode.value = if (dark) ThemeMode.Dark else ThemeMode.Light
                MeloraSettings.componentBlurMode.value = ComponentBlurMode.Off
            }
            compose.waitForIdle()
            val bounds = header.getUnclippedBoundsInRoot()
            compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
            awaitChromeFade(bounds.bottom.value, "合并双行 dark=$dark")
            assertEquals("模糊开关不能改变双行标题栏布局", bounds, header.getUnclippedBoundsInRoot())
            compose.onNodeWithTag("merged-tail-button").performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(if (dark) 2 else 1, clicks.value) }
        }
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @SdkSuppress(minSdkVersion = 33)
    @Test fun firstChromePaddedSongRowStaysSharpInPlaceAndHeaderStaysBlurredAfterScroll() {
        lateinit var list: LazyListState
        compose.runOnIdle {
            MeloraSettings.componentBlurMode.value = ComponentBlurMode.Off
            MeloraSettings.themeMode.value = ThemeMode.Light
        }
        compose.setContent {
            list = rememberLazyListState()
            val source = rememberHazeState()
            val canvas = MeloraAppearance.canvas
            MeloraTheme {
                Box(Modifier.fillMaxSize().testTag("local-row-fixture")) {
                    ChromeScaffold(
                        modifier = Modifier.fillMaxSize(), containerColor = canvas, headerColor = canvas,
                        contentSource = source, expectedTopBarHeight = 110.dp, hasSecondaryRow = true,
                        topBar = {
                            Column(Modifier.fillMaxWidth().height(110.dp).testTag("local-row-header")) {
                                Box(Modifier.fillMaxWidth().height(64.dp)) {
                                    Text("本地歌曲", Modifier.offset(x = 16.dp, y = 20.dp))
                                    Button(
                                        onClick = {},
                                        modifier = Modifier.align(androidx.compose.ui.Alignment.CenterEnd)
                                            .offset(x = (-12).dp).requiredSize(40.dp).testTag("local-row-control"),
                                        contentPadding = PaddingValues(0.dp),
                                    ) { Text("⋯") }
                                }
                                Box(Modifier.fillMaxWidth().height(46.dp))
                            }
                        },
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            StripeSource(source)
                            LazyColumn(
                                state = list,
                                modifier = Modifier.fillMaxSize().testTag("local-song-list"),
                                contentPadding = chromeContentPadding(),
                            ) {
                                items(20, key = { it }) { index ->
                                    if (index == 0) {
                                        Box(Modifier.fillMaxWidth().height(88.dp).testTag("first-song-row")) {
                                            Box(
                                                Modifier.offset(x = 16.dp, y = 4.dp).requiredSize(56.dp)
                                                    .drawBehind {
                                                        val stripeWidth = 2.dp.toPx()
                                                        var x = 0f
                                                        var stripe = 0
                                                        while (x < size.width) {
                                                            val width = minOf(stripeWidth, size.width - x)
                                                            drawRect(
                                                                if (stripe++ % 2 == 0) Color.Black else Color.White,
                                                                topLeft = Offset(x, 0f), size = Size(width, size.height),
                                                            )
                                                            x += width
                                                        }
                                                    }
                                                    .testTag("first-song-cover"),
                                            )
                                            Text(
                                                "首行测试歌曲",
                                                Modifier.offset(x = 88.dp, y = 12.dp).testTag("first-song-title"),
                                            )
                                        }
                                    } else {
                                        Box(Modifier.fillMaxWidth().height(88.dp)) {
                                            Text("测试歌曲 $index", Modifier.offset(x = 88.dp, y = 12.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val fixture = compose.onNodeWithTag("local-row-fixture")
        val header = compose.onNodeWithTag("local-row-header")
        val control = compose.onNodeWithTag("local-row-control")
        val listNode = compose.onNodeWithTag("local-song-list")
        val firstRow = compose.onNodeWithTag("first-song-row")
        val cover = compose.onNodeWithTag("first-song-cover")
        val title = compose.onNodeWithTag("first-song-title")
        compose.waitForIdle()

        val fixtureBounds = fixture.getUnclippedBoundsInRoot()
        val headerBounds = header.getUnclippedBoundsInRoot()
        val rowBounds = firstRow.getUnclippedBoundsInRoot()
        assertTrue("chromeContentPadding 首行应紧接双行标题栏: header=$headerBounds row=$rowBounds",
            abs(rowBounds.top.value - headerBounds.bottom.value) < 2f)
        val positionsBefore = listOf(
            headerBounds, control.getUnclippedBoundsInRoot(), listNode.getUnclippedBoundsInRoot(), rowBounds,
            cover.getUnclippedBoundsInRoot(), title.getUnclippedBoundsInRoot(),
        )
        val coverBounds = cover.getUnclippedBoundsInRoot()
        val titleBounds = title.getUnclippedBoundsInRoot()
        val titleSampleY = titleBounds.top.value + (titleBounds.bottom.value - titleBounds.top.value) / 2f
        val before = fixture.captureToImage().toPixelMap()
        assertTrue("模糊开关前首行封面应清晰",
            regionContrast(before, fixtureBounds, coverBounds, coverBounds.top.value + 12f) > 0.3f)
        assertTrue("模糊开关前首行标题应清晰",
            regionContrast(before, fixtureBounds, titleBounds, titleSampleY) > 0.2f)

        fun awaitHeaderBlur() = compose.waitUntil(5_000) {
            val sample = stripeSample(fixture.captureToImage().toPixelMap(), fixtureBounds, headerBounds.bottom.value - 42f)
            sample.contrast < 0.12f && sample.mean in 0.05f..0.95f
        }
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        awaitHeaderBlur()
        val after = fixture.captureToImage().toPixelMap()
        val positionsAfter = listOf(
            header.getUnclippedBoundsInRoot(), control.getUnclippedBoundsInRoot(), listNode.getUnclippedBoundsInRoot(),
            firstRow.getUnclippedBoundsInRoot(), cover.getUnclippedBoundsInRoot(), title.getUnclippedBoundsInRoot(),
        )
        assertEquals("开关模糊不能移动标题栏、控件或首行", positionsBefore, positionsAfter)
        assertTrue("模糊开关不能改变根截图中的首行封面像素",
            meanPixelDifference(before, after, fixtureBounds, coverBounds) < 0.005f)
        assertTrue("模糊开关不能改变根截图中的首行标题像素",
            meanPixelDifference(before, after, fixtureBounds, titleBounds) < 0.005f)
        assertTrue("模糊开关后首行封面仍应清晰",
            regionContrast(after, fixtureBounds, coverBounds, coverBounds.top.value + 12f) > 0.3f)
        assertTrue("模糊开关后首行标题仍应清晰",
            regionContrast(after, fixtureBounds, titleBounds, titleSampleY) > 0.2f)

        listNode.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { list.firstVisibleItemIndex > 0 }
        awaitHeaderBlur()
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @SdkSuppress(minSdkVersion = 33)
    @Test fun pinnedFloatingRowFadesInsideWithoutChangingLayoutOrBlockingClicks() {
        val pinned = mutableStateOf(false)
        val clicks = mutableStateOf(0)
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        compose.setContent {
            val source = rememberHazeState()
            val canvas = MeloraAppearance.canvas
            MeloraTheme {
                Box(Modifier.fillMaxSize().testTag("stripe-fixture")) {
                    ChromeScaffold(
                        modifier = Modifier.fillMaxSize(), containerColor = canvas, headerColor = canvas,
                        contentSource = source, expectedTopBarHeight = 64.dp,
                        topBar = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("fixed-header")) },
                    ) {
                        val topInset = LocalChromeTopInset.current
                        Box(Modifier.fillMaxSize()) {
                            StripeSource(source)
                            Button(
                                onClick = { clicks.value++ },
                                modifier = Modifier.align(androidx.compose.ui.Alignment.TopEnd)
                                    .offset(y = topInset + PlaylistControlsHeight - 1.dp).requiredSize(36.dp).testTag("floating-tail-button"),
                                contentPadding = PaddingValues(0.dp),
                            ) { Text("+") }
                            ChromeFloatingBar(
                                state = source, topOffset = topInset, height = PlaylistControlsHeight, pinned = pinned.value,
                                modifier = Modifier.fillMaxWidth().offset(y = topInset).testTag("floating-chrome-bar"),
                            ) {}
                        }
                    }
                }
            }
        }
        val header = compose.onNodeWithTag("fixed-header")
        val bar = compose.onNodeWithTag("floating-chrome-bar")
        for (dark in listOf(false, true)) {
            compose.runOnIdle {
                MeloraSettings.themeMode.value = if (dark) ThemeMode.Dark else ThemeMode.Light
                pinned.value = false
            }
            compose.waitForIdle()
            val headerBounds = header.getUnclippedBoundsInRoot()
            val barBounds = bar.getUnclippedBoundsInRoot()
            assertTrue("独立吸顶栏应紧接主标题栏", abs(barBounds.top.value - headerBounds.bottom.value) < 1f)
            compose.runOnIdle { pinned.value = true }
            awaitChromeFade(barBounds.bottom.value, "吸顶操作栏 dark=$dark")
            val fixture = compose.onNodeWithTag("stripe-fixture")
            val pixels = fixture.captureToImage().toPixelMap()
            val fixtureBounds = fixture.getUnclippedBoundsInRoot()
            val above = stripeSample(pixels, fixtureBounds, barBounds.top.value - 1f)
            val below = stripeSample(pixels, fixtureBounds, barBounds.top.value + 1f)
            assertTrue("两行材质交界不能出现色差横线，dark=$dark: $above / $below", abs(above.mean - below.mean) < 0.015f)
            assertEquals("pinned 切换不能移动主标题栏", headerBounds, header.getUnclippedBoundsInRoot())
            assertEquals("pinned 切换不能移动操作栏", barBounds, bar.getUnclippedBoundsInRoot())
            compose.onNodeWithTag("floating-tail-button").performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(if (dark) 2 else 1, clicks.value) }
            compose.runOnIdle { pinned.value = false }
            compose.waitForIdle()
            assertEquals("取消吸顶不能改变占位尺寸", barBounds, bar.getUnclippedBoundsInRoot())
        }
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @SdkSuppress(minSdkVersion = 33)
    @Test fun singleRowChromeKeepsItsOriginalFadeAndDoesNotGrowATail() {
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        compose.setContent {
            val source = rememberHazeState()
            val canvas = MeloraAppearance.canvas
            MeloraTheme {
                Box(Modifier.fillMaxSize().testTag("stripe-fixture")) {
                    ChromeScaffold(
                        modifier = Modifier.fillMaxSize(), containerColor = canvas, headerColor = canvas,
                        contentSource = source, expectedTopBarHeight = 64.dp,
                        topBar = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("single-header")) },
                    ) { StripeSource(source) }
                }
            }
        }
        val header = compose.onNodeWithTag("single-header")
        for (dark in listOf(false, true)) {
            compose.runOnIdle { MeloraSettings.themeMode.value = if (dark) ThemeMode.Dark else ThemeMode.Light }
            compose.waitForIdle()
            val bounds = header.getUnclippedBoundsInRoot()
            var samples: List<StripeSample>? = null
            compose.waitUntil(5_000) {
                val fixtureNode = compose.onNodeWithTag("stripe-fixture")
                val image = fixtureNode.captureToImage().toPixelMap()
                val fixture = fixtureNode.getUnclippedBoundsInRoot()
                val values = listOf(
                    stripeSample(image, fixture, bounds.top.value + 8f),
                    stripeSample(image, fixture, bounds.top.value + 44f),
                    stripeSample(image, fixture, bounds.bottom.value - 4f),
                    stripeSample(image, fixture, bounds.bottom.value + 8f),
                    stripeSample(image, fixture, bounds.bottom.value + 24f),
                    stripeSample(image, fixture, bounds.bottom.value + 30f),
                )
                samples = values
                values.last().contrast > 0.2f && values[0].contrast < values.last().contrast * 0.3f &&
                    values[2].contrast > values.last().contrast * 0.65f
            }
            val pixels = checkNotNull(samples)
            val baseline = pixels.last().contrast
            assertTrue("单行栏原渐变应从约60%处开始淡出，dark=$dark: $pixels", pixels[1].contrast < baseline * 0.8f)
            assertTrue("单行栏下沿应恢复原清晰图案，dark=$dark: $pixels", pixels[2].contrast > baseline * 0.65f)
            assertTrue("单行栏下方不得扩绘双行尾巴，dark=$dark: $pixels", abs(pixels[3].contrast - baseline) < baseline * 0.2f)
            assertTrue("单行栏下方图案应持续清晰，dark=$dark: $pixels", abs(pixels[4].contrast - baseline) < baseline * 0.2f)
            assertEquals(bounds, header.getUnclippedBoundsInRoot())
        }
    }

    @OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
    @SdkSuppress(minSdkVersion = 33)
    @Test fun startBleedRendersBlurOutsideThePaneThroughTheNestedPageHost() {
        assumeTrue("需要设备支持真实模糊像素", HazeBlurDefaults.isBlurEnabledByDefault())
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val bleed = mutableStateOf(0.dp)
        val canvas = Color(0xFF202020)
        compose.runOnIdle { MeloraSettings.componentBlurMode.value = ComponentBlurMode.Header }
        compose.setContent {
            val source = rememberHazeState()
            MeloraTheme {
                CompositionLocalProvider(
                    LocalChromeStartBleed provides bleed.value,
                    LocalLayoutDirection provides direction.value,
                ) {
                    Box(Modifier.requiredSize(256.dp, 320.dp).background(canvas).testTag("bleed-fixture")) {
                        ChromeScaffold(
                            modifier = Modifier.offset(x = 8.dp).requiredSize(240.dp, 300.dp),
                            containerColor = canvas,
                            expectedTopBarHeight = 0.dp,
                        ) {
                            DetailPageHost<String>(target = null, detail = {}) {
                                ChromeScaffold(
                                    modifier = Modifier.fillMaxSize(),
                                    containerColor = canvas, headerColor = canvas,
                                    contentSource = source, expectedTopBarHeight = 64.dp,
                                    bottomBar = { Box(Modifier.fillMaxWidth().height(24.dp).testTag("bleed-footer")) },
                                    topBar = {
                                        Box(Modifier.fillMaxWidth().height(64.dp).testTag("bleed-header"))
                                    },
                                ) {
                                    val topInset = LocalChromeTopInset.current
                                    Box(Modifier.fillMaxSize().hazeSource(source).drawBehind {
                                        val bandHeight = 2.dp.toPx()
                                        var y = 0f
                                        var band = 0
                                        while (y < size.height) {
                                            val height = minOf(bandHeight, size.height - y)
                                            drawRect(
                                                if (band++ % 2 == 0) Color.Red else Color.Blue,
                                                topLeft = Offset(0f, y), size = Size(size.width, height),
                                            )
                                            y += height
                                        }
                                    }) {
                                        Box(
                                            Modifier.offset(y = topInset).fillMaxWidth().height(40.dp)
                                                .testTag("bleed-body-anchor"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val fixture = compose.onNodeWithTag("bleed-fixture")
        val header = compose.onNodeWithTag("bleed-header")
        for (rtl in listOf(false, true)) {
            compose.runOnIdle {
                direction.value = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                bleed.value = 0.dp
            }
            compose.waitForIdle()
            val anchors = listOf("bleed-header", "bleed-body-anchor", "bleed-footer")
            val originalBounds = anchors.map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
            compose.runOnIdle { bleed.value = 8.dp }
            compose.waitForIdle()
            assertEquals("背景外绘不能移动标题、正文和底栏", originalBounds,
                anchors.map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() })
            val headerBounds = header.getUnclippedBoundsInRoot()
            val fixtureBounds = fixture.getUnclippedBoundsInRoot()
            // 在完整模糊区比较横向接缝，不能把单行底部原有的正文透出混入边缘断言。
            val y = headerBounds.top.value + (headerBounds.bottom.value - headerBounds.top.value) * 0.25f
            val start = if (rtl) headerBounds.right.value else headerBounds.left.value
            val outward = if (rtl) 1f else -1f
            fun column(image: PixelMap, rootX: Float) = ((rootX - fixtureBounds.left.value) * image.width /
                (fixtureBounds.right.value - fixtureBounds.left.value)).toInt().coerceIn(0, image.width - 1)
            fun row(image: PixelMap) = ((y - fixtureBounds.top.value) * image.height /
                (fixtureBounds.bottom.value - fixtureBounds.top.value)).toInt().coerceIn(0, image.height - 1)
            fun pixel(image: PixelMap, rootX: Float): Color = image[column(image, rootX), row(image)]
            fun colorDistance(first: Color, second: Color) = maxOf(
                abs(first.red - second.red), abs(first.green - second.green), abs(first.blue - second.blue),
            )
            var latest: PixelMap? = null
            compose.waitUntil(5_000) {
                val image = fixture.captureToImage().toPixelMap().also { latest = it }
                val inside = pixel(image, start - outward * 16f)
                inside.red > inside.green + 0.08f && inside.blue > inside.green + 0.08f
            }
            val image = checkNotNull(latest)
            val side = if (rtl) "RTL" else "LTR"
            val outside = listOf(7.5f, 6f, 4f, 2f, 1f).map { pixel(image, start + outward * it) }
            val distances = outside.map { colorDistance(it, canvas) }
            val afterBoundary = pixel(image, start - outward)
            val inside = pixel(image, start - outward * 16f)
            assertTrue("$side: 最外沿保持画布色，samples=$outside", distances.first() < 0.10f)
            val channelTolerance = 2f / 255f
            assertTrue(
                "$side: 外绘应从画布色逐渐过渡到模糊色，samples=$outside",
                distances.zipWithNext().all { (from, to) -> to + channelTolerance >= from } &&
                    distances[2] > distances.first() + channelTolerance &&
                    distances.last() > distances[2] + channelTolerance,
            )
            assertTrue(
                "$side: 边界外侧应有真实模糊色，samples=$outside",
                outside.takeLast(2).all {
                    val distance = colorDistance(it, canvas)
                    distance > 0.04f && distance < colorDistance(inside, canvas) &&
                        it.red > it.green + 0.03f && it.blue > it.green + 0.03f
                },
            )
            val edge = column(image, start + outward * 8f)
            val inner = column(image, start - outward)
            val yPixel = row(image)
            assertTrue(
                "$side: 外绘到 pane 内侧之间不能出现白边",
                (minOf(edge, inner)..maxOf(edge, inner)).all { colorDistance(image[it, yPixel], Color.White) > 0.12f },
            )
            assertTrue(
                "$side: 外绘跨原 pane 边界不能突变，外侧=${outside.last()}，内侧=$afterBoundary",
                colorDistance(outside.last(), afterBoundary) < 0.15f,
            )
        }
    }

    @Test fun emptyCursorAndPlaceholderShareTheSameVerticalCenterAtDifferentFontScales() {
        val scale = mutableStateOf(1f)
        var tolerance = 0f
        compose.setContent {
            val density = LocalDensity.current
            tolerance = density.density
            MeloraTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, scale.value),
                    LocalSongListState provides shared,
                ) {
                    LocalSearchPage(
                        content = LocalSongsContent(), queryState = rememberTextFieldState(), onCancel = {},
                        selection = SongSelectionState(), onOpenSortSheet = {}, onMore = {},
                        onDeleteSelection = {}, onAddToPlaylist = {},
                    )
                }
            }
        }
        for (fontScale in listOf(1f, 1.4f)) {
            compose.runOnIdle { scale.value = fontScale }
            val field = compose.onNode(hasSetTextAction())
            val hint = compose.onNodeWithText("在 0 首歌曲中搜索", useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            assertTrue("搜索框应提供真实文字布局", layouts.isNotEmpty())
            val cursorY = field.fetchSemanticsNode().boundsInRoot.top + layouts.single().getCursorRect(0).center.y
            val hintY = hint.fetchSemanticsNode().boundsInRoot.center.y
            assertTrue("fontScale=$fontScale cursor=$cursorY hint=$hintY", abs(cursorY - hintY) <= tolerance)
        }
    }
}
