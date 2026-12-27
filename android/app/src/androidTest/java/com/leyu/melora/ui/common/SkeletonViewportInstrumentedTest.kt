package com.leyu.melora.ui.common

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class SkeletonViewportInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val previousAppearance = MeloraAppearance.mode
    private val previousThemeMode = MeloraSettings.themeMode.value
    private val previousInkMode = MeloraSettings.eInkMode.value
    private val previousShowCovers = MeloraSettings.showSongCovers.value

    @After fun restoreSettings() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle {
            MeloraSettings.themeMode.value = previousThemeMode
            MeloraSettings.eInkMode.value = previousInkMode
            MeloraSettings.showSongCovers.value = previousShowCovers
            MeloraAppearance.mode = previousAppearance
        }
    }

    @Test fun portraitGridAddsAThirdRowAndFadesWithinTheViewport() {
        show(340.dp, 480.dp) {
            SkeletonGrid(Modifier.fillMaxSize(), columns = 2, spacing = 10.dp)
        }
        readFrame("catalog-light") { frame ->
            val first = frame.contrast(85, 80, 170)
            val third = frame.contrast(85, 375, 170)
            val fading = frame.contrast(85, 445, 170)
            val edge = frame.contrast(85, 477, 170)
            assertTrue("首排应保留正常骨架对比度", first >= 5)
            assertEquals("第三排未进入渐隐时应与首排同色", first.toFloat(), third.toFloat(), 2f)
            assertTrue("第三排应继续显示并在底部逐步减淡", edge < fading && fading < third)
        }
    }

    @Test fun quickResponseSkipsSkeletonAndSlowResponseKeepsItThroughTheSwap() {
        val loading = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            if (rememberSkeletonVisible("catalog", loading.value)) Box(Modifier.testTag("loading"))
        }
        val placeholder = compose.onNodeWithTag("loading")
        compose.mainClock.advanceTimeBy(80)
        loading.value = false
        compose.mainClock.advanceTimeBy(200)
        placeholder.assertDoesNotExist()
        loading.value = true
        compose.mainClock.advanceTimeBy(260)
        placeholder.assertExists()
        loading.value = false
        compose.mainClock.advanceTimeByFrame()
        placeholder.assertExists()
        compose.mainClock.advanceTimeBy(350)
        placeholder.assertDoesNotExist()
    }

    @Test fun sectionWaitsWithATrueSizePlaceholderAndNeverExposesAnEarlyEmptyState() {
        val loading = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.testTag("section")) {
                SkeletonCrossfade(
                    loading = loading.value,
                    skeleton = { Box(Modifier.height(64.dp).fillMaxSize().testTag("skeleton-frame")) },
                ) {
                    Box(Modifier.height(64.dp).fillMaxSize().testTag("actual-frame"))
                }
            }
        }
        val section = compose.onNodeWithTag("section")
        val skeleton = compose.onNodeWithTag("skeleton-frame")
        val actual = compose.onNodeWithTag("actual-frame")
        compose.mainClock.advanceTimeBy(80)
        val before = section.fetchSemanticsNode().boundsInRoot
        assertTrue(before.height > 0)
        actual.assertDoesNotExist()
        skeleton.assertDoesNotExist()
        loading.value = false
        compose.mainClock.advanceTimeBy(80)
        skeleton.assertDoesNotExist()
        assertEquals(before, actual.fetchSemanticsNode().boundsInRoot)
        loading.value = true
        compose.mainClock.advanceTimeBy(260)
        assertEquals(before, skeleton.fetchSemanticsNode().boundsInRoot)
        loading.value = false
        compose.mainClock.advanceTimeByFrame()
        skeleton.assertExists()
        compose.mainClock.advanceTimeBy(750)
        skeleton.assertDoesNotExist()
        assertEquals(before, actual.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun portraitSongListAddsRowsWithTheSameCoverSize() {
        show(348.dp, 510.dp) { SkeletonSongList(Modifier.fillMaxSize()) }
        readFrame("songs-light") { frame ->
            val withCover = (0 until frame.height).map { frame.pixelContrast(px(37), it, px(4)) >= 3 }
            val rows = withCover.indices.filter { y -> withCover[y] && (y == 0 || !withCover[y - 1]) }
            assertTrue("510dp 的歌曲列表应显示超过六行", rows.size > 6)
            val coverHeight = withCover.drop(rows.first()).takeWhile { it }.size
            val seventhCoverHeight = withCover.drop(rows[6]).takeWhile { it }.size
            assertEquals("补齐的封面应与首行等高", coverHeight.toFloat(), seventhCoverHeight.toFloat(), 1f)
            val fading = frame.contrast(37, 490, 4)
            val edge = frame.contrast(37, 507, 4)
            assertTrue("最后一行应可见并在底部淡出", edge < fading && fading < frame.contrast(37, 29, 4))
        }
    }

    @Test fun landscapeGridPreservesSquareCardsInDarkTheme() {
        show(680.dp, 220.dp, theme = ThemeMode.Dark, fontScale = 1.6f) {
            SkeletonGrid(Modifier.fillMaxSize(), columns = 4, spacing = 10.dp)
        }
        readFrame("catalog-dark-landscape") { frame ->
            // 四列间距共 30dp，首排卡片边长为 162.5dp，中间有 10dp 行距。
            assertTrue("首排应按列宽保持方形", frame.contrast(80, 157, 167) >= 5)
            assertEquals("应保留行间距", 0, frame.contrast(80, 167, 167))
            assertTrue("下一排应从完整方形卡片之后开始", frame.contrast(80, 183, 167) >= 3)
        }
    }

    @Test fun pairedChaptersFadeAtTheVisibleBottomBelowTheHeader() {
        show(800.dp, 480.dp) {
            val state = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize(), state = state, userScrollEnabled = false) {
                item("header") { Spacer(Modifier.height(100.dp)) }
                trackSkeleton(state, chapters = true, numbered = true, columns = 2)
            }
        }
        readFrame("paired-chapters") { frame ->
            // 两列都在序号后的标题区域取样，顶部留给独立的详情头部。
            fun titles(x: Int) = (0 until frame.height).map { frame.pixelContrast(px(x), it, px(4)) }
            val left = titles(80)
            assertEquals("两列章节应等高且同步渐隐", left, titles(480))
            assertTrue("头部不应被占位覆盖", left.take(px(100)).all { it == 0 })
            val rows = left.indices.filter { left[it] > 0 && left[it - 1] == 0 }
            assertTrue("剩余空间应继续铺到第七行", rows.size >= 7)
            val first = left.subList(rows.first(), rows[1]).max()
            val last = left.drop(rows.last()).max()
            assertTrue("渐隐应在可见底边完成", last in 1 until first)
        }
    }

    @Test fun inkGridKeepsTheSameContrastDownToTheBottom() {
        show(340.dp, 480.dp, eInk = true) {
            SkeletonGrid(Modifier.fillMaxSize(), columns = 2, spacing = 10.dp)
        }
        readFrame("catalog-ink") { frame ->
            val first = frame.contrast(85, 80, 170)
            assertTrue("墨水屏骨架应与背景有区分", first >= 5)
            assertEquals("墨水屏末行仍保持完整对比度", first, frame.contrast(85, 477, 170))
        }
    }

    private fun show(
        width: Dp, height: Dp, theme: ThemeMode = ThemeMode.Light, eInk: Boolean = false,
        fontScale: Float = 1f, content: @Composable () -> Unit,
    ) {
        MeloraSettings.themeMode.value = theme
        MeloraSettings.eInkMode.value = eInk
        MeloraSettings.showSongCovers.value = true
        MeloraAppearance.update(theme, systemDark = false, eInk = eInk)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 0.8f, fontScale = fontScale)) {
                MeloraTheme {
                    SongListStateProvider {
                        Box(Modifier.requiredSize(width, height).background(MeloraAppearance.canvas).testTag("skeleton-viewport")) {
                            content()
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun readFrame(name: String, verify: (Bitmap) -> Unit) {
        val frame = compose.onNodeWithTag("skeleton-viewport").captureToImage().asAndroidBitmap()
        try {
            val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            File(cache, "skeleton-$name.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
            verify(frame)
        } finally {
            frame.recycle()
        }
    }

    private fun px(dp: Int) = (dp * 0.8f).roundToInt()

    private fun Bitmap.contrast(x: Int, y: Int, backgroundX: Int): Int = pixelContrast(px(x), px(y), px(backgroundX))

    private fun Bitmap.pixelContrast(x: Int, y: Int, backgroundX: Int): Int {
        val fill = getPixel(x, y)
        val background = getPixel(backgroundX, y)
        return maxOf(
            abs(Color.red(fill) - Color.red(background)),
            abs(Color.green(fill) - Color.green(background)),
            abs(Color.blue(fill) - Color.blue(background)),
        )
    }
}
