package com.leyu.melora.ui.player

import com.leyu.melora.playback.LyricsUiConfig

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import android.os.SystemClock
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.LyricAlignment
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.lyricWordProgress
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.withSimulatedWords
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsRendererInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test fun batchedWordFillPreservesPixelsAcrossWrappingBidiLigaturesAndSeek() {
        val samples = listOf(
            listOf("游", "天", "地", "寻", "龙", "鳞", " ", "龙", "的", "血", "脉", "蔚", "然", "成", "林"),
            listOf("f", "f", "i", " office ", "A", "V", "a", "t", "a", "r"),
            listOf("مر", "حب", "ا", " ", "با", "لع", "الم"),
            listOf("你好 ", "مرحبا", " 123 ", "world", " 🎵", "e\u0301", "\n", "下一行"),
        )
        val widths = listOf(173, 560)
        val layouts = mutableListOf<Pair<LyricLine, TextLayoutResult>>()
        composeRule.setContent {
            val measurer = rememberTextMeasurer()
            SideEffect {
                if (layouts.isEmpty()) samples.forEach { words -> widths.forEach { width -> (0..1).forEach { timing ->
                    val line = LyricLine(0, words.joinToString(""), words = words.mapIndexed { i, text ->
                        val start = if (timing == 0) i * 100L else (i / 2) * 100L
                        LyricWord(text, start, start + if (timing == 1 && i % 3 == 0) 0L else 100L)
                    })
                    layouts += line to measurer.measure(line.text, TextStyle(fontSize = 27.sp),
                        constraints = Constraints(maxWidth = width), maxLines = 3)
                } } }
            }
        }
        composeRule.runOnIdle {
            var compared = 0
            var maximumDelta = 0
            for ((line, text) in layouts) {
                val runs = wordRuns(line, text)
                for (color in listOf(Color.White, Color(0xFF39261A), Color(0x887CCCDD))) {
                    // 含精确词边界、部分填充、全部完成以及向后seek；不依赖运行设备字体的golden。
                    for (liftPx in listOf(0f, 2.5f)) {
                        for (time in listOf(-1L, 0L, 50L, 100L, 499L, 501L, 1_150L, 9_000L, 250L)) {
                            val expected = renderWordFill(text, runs, time, color, liftPx, reference = true)
                            val actual = renderWordFill(text, runs, time, color, liftPx, reference = false)
                            val oldPixels = IntArray(expected.width * expected.height)
                            val newPixels = IntArray(actual.width * actual.height)
                            expected.asAndroidBitmap().getPixels(oldPixels, 0, expected.width, 0, 0, expected.width, expected.height)
                            actual.asAndroidBitmap().getPixels(newPixels, 0, actual.width, 0, 0, actual.width, actual.height)
                            var maxDelta = 0
                            for (pixel in oldPixels.indices) for (channel in 0..3) {
                                val shift = channel * 8
                                maxDelta = maxOf(maxDelta, abs(((oldPixels[pixel] ushr shift) and 255) -
                                    ((newPixels[pixel] ushr shift) and 255)))
                            }
                            // 同一设备、同一布局逐像素相等，不依赖设备字体或放宽色差阈值。
                            assertTrue("逐词像素变化: ${line.text}, time=$time, color=$color, lift=$liftPx, delta=$maxDelta",
                                maxDelta == 0)
                            maximumDelta = maxOf(maximumDelta, maxDelta)
                            compared++
                        }
                    }
                }
            }
            android.util.Log.i("LyricDrawBenchmark", "pixel comparisons=$compared maxChannelDelta=$maximumDelta (exact match)")
        }
    }

    @Test fun completedWordFillDrawCostIsMeasuredAgainstPerWordReference() {
        lateinit var text: TextLayoutResult
        val line = LyricLine(0, "游天地寻龙鳞龙的血脉蔚然成林这龙鳞却曾经铿锵落地犹如碎冰",
            words = "游天地寻龙鳞龙的血脉蔚然成林这龙鳞却曾经铿锵落地犹如碎冰".mapIndexed { i, c ->
                LyricWord(c.toString(), i * 100L, (i + 1) * 100L)
            })
        composeRule.setContent {
            val measurer = rememberTextMeasurer()
            text = measurer.measure(line.text, TextStyle(fontSize = 27.sp), constraints = Constraints(maxWidth = 640))
        }
        composeRule.runOnIdle {
            val runs = wordRuns(line, text)
            val image = ImageBitmap(text.size.width, text.size.height)
            val canvas = Canvas(image)
            val scope = CanvasDrawScope()
            fun sample(reference: Boolean, time: Long, liftPx: Float): Long {
                val start = System.nanoTime()
                repeat(30) { scope.draw(Density(1f), LayoutDirection.Ltr, canvas,
                    Size(image.width.toFloat(), image.height.toFloat())) {
                    drawRect(Color.Black)
                    if (reference) drawWordFillReference(text, runs, time, Color.White, liftPx)
                    else drawTimedWords(text, runs, time, Color.White, Color.White.copy(alpha = 0.35f), liftPx)
                } }
                return (System.nanoTime() - start) / 30
            }
            for (liftPx in listOf(0f, 2.5f)) {
                for (time in listOf(750L, 1_550L, 9_000L)) {
                    repeat(3) { sample(true, time, liftPx); sample(false, time, liftPx) }
                    val before = mutableListOf<Long>()
                    val after = mutableListOf<Long>()
                    repeat(9) { if (it % 2 == 0) { before += sample(true, time, liftPx); after += sample(false, time, liftPx) }
                        else { after += sample(false, time, liftPx); before += sample(true, time, liftPx) } }
                    // 设备速度/调度不作通过阈值；像素等价是硬门禁，性能数据仅作同设备A/B证据。
                    android.util.Log.i("LyricDrawBenchmark", "words=${line.words.size} lines=${text.lineCount} time=$time lift=$liftPx " +
                        "referenceMedianNs=${before.sorted()[4]} optimizedMedianNs=${after.sorted()[4]}")
                }
            }
        }
    }

    private fun renderWordFill(text: TextLayoutResult, runs: List<Pair<LyricWord, List<GlyphRun>>>,
        time: Long, color: Color, liftPx: Float, reference: Boolean): ImageBitmap {
        val image = ImageBitmap(text.size.width, text.size.height)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image),
            Size(image.width.toFloat(), image.height.toFloat())) {
            if (color.alpha == 1f) drawRect(Color(0xFF61646A))
            val muted = color.copy(alpha = 0.35f)
            if (liftPx == 0f) drawText(text, color = muted)
            if (reference) drawWordFillReference(text, runs, time, color, liftPx)
            else drawTimedWords(text, runs, time, color, muted, liftPx)
        }
        return image
    }

    /** 测试专用逐片绘制oracle：冻结合批前的像素语义，生产只保留一条渲染链路。 */
    private fun DrawScope.drawWordFillReference(text: TextLayoutResult,
        runs: List<Pair<LyricWord, List<GlyphRun>>>, time: Long, color: Color, liftPx: Float) {
        for ((word, segments) in runs) {
            var remaining = segments.sumOf { it.bounds.width.toDouble() }.toFloat() * lyricWordProgress(word, time)
            for (segment in segments) {
                val rect = segment.bounds
                val filled = remaining.coerceIn(0f, rect.width)
                remaining -= rect.width
                translate(top = if (liftPx > 0f) -liftPx * lyricWordLift(word, time) else 0f) {
                    if (liftPx > 0f) {
                        clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                            drawText(text, color = if (filled >= rect.width) color else color.copy(alpha = 0.35f))
                        }
                        if (filled >= rect.width) return@translate
                    }
                    if (filled <= 0f) return@translate
                    val edge = if (segment.rtl) rect.right - filled else rect.left + filled
                    val feather = minOf(8.dp.toPx(), rect.width * 0.2f)
                    val brush = if (segment.rtl) Brush.horizontalGradient(listOf(color.copy(alpha = 0f), color), edge - feather, edge)
                        else Brush.horizontalGradient(listOf(color, color.copy(alpha = 0f)), edge, edge + feather)
                    clipRect(rect.left, rect.top, rect.right, rect.bottom) { drawText(text, brush = brush, alpha = 1f) }
                }
            }
        }
    }

    @Test
    fun delayedPlaybackSamplesAreProjectedBeforeFirstDrawAndEachRefresh() {
        composeRule.mainClock.autoAdvance = false
        val state = mutableStateOf(PlayerUiState(current = UiTrack("clock", "时钟测试", "", ""),
            positionMs = 1_000L, positionSampleRealtimeMs = SystemClock.elapsedRealtime() - 250L,
            positionAdvancing = true, durationMs = 100_000L))
        lateinit var position: State<Long>
        composeRule.setContent { position = rememberLyricPosition(state, visible = true) }
        try {
            composeRule.runOnIdle {
                assertTrue("初次展示不能先画过期采样值: ${position.value}", position.value >= 1_250L)
            }
            repeat(3) { index ->
                val sample = 2_000L + index * 1_000L
                composeRule.runOnIdle {
                    state.value = state.value.copy(positionMs = sample,
                        positionSampleRealtimeMs = SystemClock.elapsedRealtime() - 250L)
                }
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.runOnIdle {
                    assertTrue("刷新锚点不能让已填充文字退回旧采样: ${position.value}", position.value >= sample + 250L)
                }
            }
        } finally { composeRule.mainClock.autoAdvance = true }
    }

    @Test
    fun lyricClockStillReanchorsForPausedSeekBufferingSpeedAndTrackChange() {
        composeRule.mainClock.autoAdvance = false
        val state = mutableStateOf(PlayerUiState(current = UiTrack("clock", "时钟测试", "", ""),
            positionMs = 4_000L, positionSampleRealtimeMs = SystemClock.elapsedRealtime(),
            positionAdvancing = false, durationMs = 100_000L))
        lateinit var position: State<Long>
        composeRule.setContent { position = rememberLyricPosition(state, visible = true) }
        fun publish(next: PlayerUiState, expected: Long, advancing: Boolean = false) {
            composeRule.runOnIdle { state.value = next }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.runOnIdle {
                if (advancing) assertTrue(position.value >= expected) else assertEquals(expected, position.value)
            }
        }
        try {
            publish(state.value.copy(positionMs = 500L, positionSampleRealtimeMs = SystemClock.elapsedRealtime()), 500L)
            publish(state.value.copy(positionMs = 900L, positionAdvancing = true, buffering = true,
                positionSampleRealtimeMs = SystemClock.elapsedRealtime() - 250L), 900L)
            publish(state.value.copy(buffering = false, resolving = true,
                positionSampleRealtimeMs = SystemClock.elapsedRealtime() - 500L), 900L)
            publish(state.value.copy(resolving = false, positionSampleSpeed = 2f,
                positionSampleRealtimeMs = SystemClock.elapsedRealtime() - 250L), 1_400L, advancing = true)
            publish(state.value.copy(current = UiTrack("next", "下一首", "", ""), positionMs = 0L,
                positionAdvancing = false, positionSampleRealtimeMs = SystemClock.elapsedRealtime()), 0L)
        } finally { composeRule.mainClock.autoAdvance = true }
    }

    @Test
    fun miniViewportKeepsFixedHeightAndCentersFirstMiddleAndLastLine() {
        val lines = listOf(
            LyricLine(startMs = 0L, text = "首句"),
            LyricLine(startMs = 2_000L, text = "中句"),
            LyricLine(startMs = 4_000L, text = "尾句"),
        )
        val position = mutableLongStateOf(0L)
        setViewport(
            lines = lines,
            position = position,
            mini = true,
            height = 96.dp,
        )
        composeRule.waitForIdle()

        val firstViewport = viewportBounds()
        val firstLine = textBounds("首句")
        assertEquals("mini focus must be at viewport center", firstViewport.center.y, firstLine.center.y, 2f)
        assertIsDisplayed("首句")

        composeRule.runOnIdle { position.longValue = 2_000L }
        composeRule.waitForIdle()
        val middleViewport = viewportBounds()
        val middleLine = textBounds("中句")
        assertIsDisplayed("中句")

        composeRule.runOnIdle { position.longValue = 4_000L }
        composeRule.waitForIdle()
        val lastViewport = viewportBounds()
        val lastLine = textBounds("尾句")
        assertIsDisplayed("尾句")

        assertEquals("mini viewport top changed while switching lines", firstViewport.top, middleViewport.top, 0.5f)
        assertEquals("mini viewport top changed at the tail", firstViewport.top, lastViewport.top, 0.5f)
        assertEquals("mini viewport height changed while switching lines", firstViewport.height, middleViewport.height, 0.5f)
        assertEquals("mini viewport height changed at the tail", firstViewport.height, lastViewport.height, 0.5f)
        assertEquals("first line was not kept at the mini focus position", firstLine.center.y, middleLine.center.y, 2f)
        assertEquals("last line was not kept at the mini focus position", firstLine.center.y, lastLine.center.y, 2f)
    }

    @Test
    fun fullViewportRendersTranslationAndRomanizationInOrder() {
        val line = LyricLine(
            startMs = 0L,
            text = "主歌词",
            translation = "translated lyric",
            romanization = "zhǔ gē cí",
        )
        setViewport(
            lines = listOf(line),
            position = mutableLongStateOf(0L),
            height = 300.dp,
        )
        composeRule.waitForIdle()

        val lyricBounds = textBounds("主歌词")
        val translationBounds = textBounds("translated lyric")
        val romanizationBounds = textBounds("zhǔ gē cí")

        assertEquals("translated row must be centered as a whole", ordinaryFocusY(), (lyricBounds.top + romanizationBounds.bottom) / 2f, 2f)
        assertIsDisplayed("主歌词")
        assertIsDisplayed("translated lyric")
        assertIsDisplayed("zhǔ gē cí")
        assertTrue("translation must be laid out below the source lyric", translationBounds.top > lyricBounds.bottom)
        assertTrue("romanization must be laid out below the translation", romanizationBounds.top > translationBounds.bottom)
    }

    @Test
    fun singerMetadataDoesNotMoveFullLyricsBetweenSides() {
        val lines = listOf(
            LyricLine(startMs = 0L, text = "左声部", alignment = LyricAlignment.Start),
            LyricLine(startMs = 1_000L, text = "右声部", alignment = LyricAlignment.End),
        )
        setViewport(
            lines = lines,
            position = mutableLongStateOf(0L),
            height = 300.dp,
        )
        composeRule.waitForIdle()

        val viewport = viewportBounds()
        val left = textBounds("左声部")
        val right = textBounds("右声部")

        assertIsDisplayed("左声部")
        assertIsDisplayed("右声部")
        assertEquals("singer metadata must not override page alignment", left.left, right.left, 0.5f)
        assertTrue("duet lines should remain inside the viewport", viewport.contains(left.center) && viewport.contains(right.center))
        saveProof("aligned", composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage())
    }

    @Test
    fun miniKeepsBothSingersAtTheCoverCenter() {
        val lines = listOf(LyricLine(0, "主唱", alignment = LyricAlignment.Start),
            LyricLine(1000, "对唱", alignment = LyricAlignment.End))
        setViewport(lines, mutableLongStateOf(0L), height = 120.dp, mini = true, centered = true)
        composeRule.waitForIdle()
        assertEquals(viewportBounds().center.x, textBounds("主唱").center.x, 0.5f)
        assertEquals(viewportBounds().center.x, textBounds("对唱").center.x, 0.5f)
        val image = composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage()
        val bitmap = image.asAndroidBitmap()
        val background = bitmap.getPixel(0, 0)
        for (label in listOf("主唱", "对唱")) {
            val bounds = textBounds(label)
            var left = bitmap.width
            var right = -1
            val top = (bounds.top - viewportBounds().top).toInt().coerceAtLeast(0)
            val bottom = (bounds.bottom - viewportBounds().top).toInt().coerceAtMost(bitmap.height)
            for (y in top until bottom) for (x in 0 until bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                if (abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(background)) > 20) {
                    left = minOf(left, x); right = maxOf(right, x)
                }
            }
            assertTrue("$label must render visible glyphs", right >= left)
            assertEquals("marquee-enabled active and inactive glyphs must both be centered: $label",
                bitmap.width / 2f, (left + right) / 2f, 8f)
        }
        saveProof("mini-aligned", image)
    }

    @Test
    fun centeredMiniFitsShrunkenLinesBeforeClippingBothPastAndUpcomingText() {
        // 原始宽度都超过 240dp，缩到相邻行的 82% 或外侧行的 75% 后应可完整显示。
        val labels = listOf("田".repeat(18), "目".repeat(17), "当前句", "日".repeat(17), "回".repeat(18))
        val lines = labels.mapIndexed { index, text -> LyricLine(index * 4_000L, text) }
        val position = mutableLongStateOf(9_000L)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f)) {
                PlayerAppearanceProvider(dark = true) {
                    LyricsViewport(lines, position, LyricsUiConfig(fontSizeSp = 16f),
                        modifier = Modifier.size(240.dp, 156.dp).background(Color.Black).testTag(VIEWPORT_TAG),
                        mini = true, centered = true, onLineClick = {})
                }
            }
        }
        val viewport = viewportBounds()
        val image = composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage()
        val bitmap = image.asAndroidBitmap()
        for (index in listOf(0, 1, 3, 4)) {
            val row = textBounds(labels[index])
            val top = (row.top - viewport.top).toInt().coerceAtLeast(0)
            val bottom = (row.bottom - viewport.top).toInt().coerceAtMost(bitmap.height)
            val ink = (0 until bitmap.width).filter { x ->
                (top until bottom).any { y -> android.graphics.Color.blue(bitmap.getPixel(x, y)) > 20 }
            }
            assertTrue("第 $index 行应有可见文字", ink.isNotEmpty())
            assertEquals("第 $index 行应沿封面中线缩放", bitmap.width / 2f, (ink.first() + ink.last()) / 2f, 3f)
            assertTrue("第 $index 行不应截掉首尾：${ink.first()}..${ink.last()}",
                ink.last() - ink.first() > bitmap.width * 0.86f)
        }
        saveProof("mini-long-centered", image)
    }

    @Test
    fun roundedMiniNarrowsLongRowsAndKeepsTheWholeRowTappable() {
        // 连续实心字形让可见边缘由视口和渐隐决定，避免测试受单个字的笔画影响。
        val lines = List(5) { index -> LyricLine(index * 4_000L, "█".repeat(60 + index)) }
        val position = mutableLongStateOf(10_000L)
        val roundness = mutableStateOf(1f)
        val clicked = AtomicInteger(-1)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f)) {
                PlayerAppearanceProvider(dark = true) {
                    LyricsViewport(
                        lines = lines,
                        position = position,
                        config = LyricsUiConfig(fontSizeSp = 16f),
                        modifier = Modifier.size(240.dp, 156.dp).background(Color.Black).testTag(VIEWPORT_TAG),
                        mini = true,
                        centered = true,
                        miniCoverRoundness = roundness,
                        onLineClick = { clicked.set(lines.indexOf(it)) },
                    )
                }
            }
        }

        val viewport = viewportBounds()
        val bitmap = composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage().asAndroidBitmap()
        val fractions = listOf(0.64f, 0.80f, 0.92f, 0.80f, 0.64f)
        for ((index, line) in lines.withIndex()) {
            val row = textBounds(line.text)
            val top = (row.top - viewport.top).toInt().coerceAtLeast(0)
            val bottom = (row.bottom - viewport.top).toInt().coerceAtMost(bitmap.height)
            val visible = (0 until bitmap.width).filter { x ->
                (top until bottom).any { y -> android.graphics.Color.blue(bitmap.getPixel(x, y)) > 12 }
            }
            val maxWidth = bitmap.width * fractions[index]
            val inset = (bitmap.width - maxWidth) / 2f
            assertTrue("第 $index 行应有可见文字", visible.isNotEmpty())
            assertTrue("第 $index 行的字形越过两侧留白：${visible.first()}..${visible.last()}",
                visible.first() >= inset - 2f && visible.last() < bitmap.width - inset + 2f)
            assertEquals("第 $index 行应接近目标宽度，允许两端渐隐",
                maxWidth, (visible.last() - visible.first() + 1).toFloat(), bitmap.width * 0.07f)
        }

        val focusY = textBounds(lines[2].text).center.y - viewport.top
        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { click(Offset(2f, focusY)) }
        assertEquals("歌词留白区仍应响应点击", 2, clicked.get())
    }

    @Test
    fun centeredMiniKeepsLeadingAndTrailingGlyphsDuringImmersiveZoom() {
        // 仅在两端放字，避免首尾被裁掉后，后续字形仍让断言误判为可见。
        fun sample(spaces: Int) = LyricLine(0L, "田" + "　".repeat(spaces) + "田", endMs = 5_000L)
        val line = mutableStateOf(sample(17))
        val position = mutableLongStateOf(100L)
        val roundness = mutableStateOf(1f)
        val progress = mutableStateOf(0f)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f)) {
                PlayerAppearanceProvider(dark = true) {
                    LyricsViewport(listOf(line.value), position, LyricsUiConfig(fontSizeSp = 16f),
                        modifier = Modifier.size(320.dp, 120.dp).background(Color.Black).testTag(VIEWPORT_TAG),
                        mini = true, centered = true, previewProgress = progress.value, onLineClick = {},
                        miniCoverRoundness = roundness)
                }
            }
        }
        fun assertEdgeVisible(start: Boolean, margin: Int = 0) {
            val bitmap = composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage().asAndroidBitmap()
            val columns = (margin until margin + 32).count { inset ->
                val x = if (start) inset else bitmap.width - 1 - inset
                (0 until bitmap.height).any { y -> android.graphics.Color.blue(bitmap.getPixel(x, y)) > 50 }
            }
            assertTrue("迷你和沉浸交接时应保留边缘字形，start=$start, 可见宽度=$columns", columns >= 16)
        }
        // 19 字在整行能放下，在 92% 可视区则要随播放移动。两端各留 480px × 4%。
        assertEdgeVisible(start = true, margin = 19)
        composeRule.runOnIdle { position.longValue = 4_999L }
        assertEdgeVisible(start = false, margin = 19)
        composeRule.runOnIdle {
            line.value = sample(32)
            position.longValue = 100L
            progress.value = 0.35f
        }
        assertEdgeVisible(start = true)
        composeRule.runOnIdle { position.longValue = 4_999L }
        assertEdgeVisible(start = false)
        // 未放大时刚好可容纳的整句，也不能在交接时被从中间撑出边界。
        composeRule.runOnIdle { line.value = sample(18) }
        assertEdgeVisible(start = true)
        assertEdgeVisible(start = false)
    }

    @Test
    fun fullLyricsCenterSettingOverridesSingerMetadata() {
        val lines = listOf(LyricLine(0, "主唱", alignment = LyricAlignment.Start),
            LyricLine(1000, "对唱", alignment = LyricAlignment.End))
        setViewport(lines, mutableLongStateOf(0L), height = 220.dp, config = LyricsUiConfig(isCentered = true))
        composeRule.waitForIdle()
        assertEquals(viewportBounds().center.x, textBounds("主唱").center.x, 0.5f)
        assertEquals(viewportBounds().center.x, textBounds("对唱").center.x, 0.5f)
    }

    @Test
    fun ordinaryLineFillsProgressivelyAndSeekRestoresItsOriginalPixels() {
        val line = LyricLine(0, "微风吹过，花开满山")
        val lines = PlayerLyric("a", "", "", listOf(line), "fixture").withSimulatedWords(4_000).lines
        val now = mutableLongStateOf(0L)
        setViewport(lines, now, height = 180.dp, motionEnabled = false)
        fun snapshot(time: Long): Bitmap {
            composeRule.runOnIdle { now.longValue = time }
            val image = composeRule.onNodeWithText(line.text).captureToImage()
            if (time == 1_900L) saveProof("simulated", image)
            return image.asAndroidBitmap()
        }
        val first = snapshot(0)
        val middle = snapshot(1_900)
        val last = snapshot(3_990)
        assertTrue(!first.sameAs(middle) && !middle.sameAs(last))
        assertTrue(middle.sameAs(snapshot(1_900)))
    }

    @Test
    fun lightWordFillUsesTheSameCoverInkAsPlayerControls() {
        val line = LyricLine(0, "Hello world", words = listOf(LyricWord("Hello", 0, 1000), LyricWord(" world", 1000, 2000)))
        setViewport(listOf(line), mutableLongStateOf(1500L), height = 180.dp, playerDark = false)
        composeRule.waitForIdle()
        val image = composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage()
        val bitmap = image.asAndroidBitmap()
        var dark = 0
        var matchedInk = 0
        val ink = playerColorsFor(false, Color(0xFF3A78FF)).textPrimary.toArgb()
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            val pixel = bitmap.getPixel(x, y)
            val red = android.graphics.Color.red(pixel)
            val green = android.graphics.Color.green(pixel)
            val blue = android.graphics.Color.blue(pixel)
            if (minOf(red, green, blue) < 70) {
                dark++
                if (abs(red - android.graphics.Color.red(ink)) <= 8 &&
                    abs(green - android.graphics.Color.green(ink)) <= 8 &&
                    abs(blue - android.graphics.Color.blue(ink)) <= 8) matchedInk++
            }
        }
        assertTrue("no readable filled glyphs", dark > 50)
        assertTrue("逐字填充必须跟随播放页墨水", matchedInk > 50)
        saveProof("themed-fill-light", image)
    }

    @Test
    fun clickingLyricLineReportsTheExactSeekTarget() {
        val target = LyricLine(startMs = 12_345L, text = "seek target")
        var clicked: LyricLine? = null
        setViewport(
            lines = listOf(target),
            position = mutableLongStateOf(0L),
            height = 180.dp,
            onLineClick = { clicked = it },
        )
        composeRule.waitForIdle()

        composeRule.onNode(hasText(target.text) and hasClickAction()).performClick()
        composeRule.runOnIdle { assertSame("line click must pass the original lyric model", target, clicked) }
    }

    @Test
    fun stationaryRealTouchStillCallsTheLineCallback() {
        verifyStationaryRealTouch(mini = false)
    }

    @Test
    fun miniStationaryRealTouchStillCallsTheEntryCallback() {
        verifyStationaryRealTouch(mini = true)
    }

    @Test
    fun miniLongPressOnlyDimsTheGlyphsAcrossAppearances() {
        val target = LyricLine(0L, "长按")
        val position = mutableLongStateOf(0L)
        val clicks = mutableListOf<LyricLine>()
        val previousAppearance = MeloraAppearance.mode
        try {
            composeRule.setContent {
                PlayerAppearanceProvider(dark = MeloraAppearance.isDark) {
                    LyricsViewport(
                        lines = listOf(target), position = position, config = LyricsUiConfig(fontSizeSp = 16f),
                        modifier = Modifier.size(220.dp, 120.dp).background(LocalPlayerColors.current.background),
                        mini = true, centered = true, motionEnabled = false, onLineClick = { clicks += it },
                    )
                }
            }
            val row = composeRule.onNode(hasText(target.text) and hasClickAction()).assertIsDisplayed()
            for ((theme, eInk) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                composeRule.runOnIdle {
                    MeloraAppearance.update(theme, systemDark = false, eInk = eInk)
                    clicks.clear()
                }
                val bounds = row.fetchSemanticsNode().boundsInRoot
                val idle = row.captureToImage()
                row.performTouchInput { down(centerRight - Offset(4f, 0f)) }
                try {
                    composeRule.mainClock.advanceTimeBy(640)
                    val held = row.captureToImage()
                    val idlePixels = idle.toPixelMap()
                    val heldPixels = held.toPixelMap()
                    val blankX = idle.width * 3 / 4
                    assertEquals(bounds, row.fetchSemanticsNode().boundsInRoot)
                    assertTrue("长按时整列留白应保持原色：$theme, eInk=$eInk", (0 until idle.height).all { y ->
                        idlePixels[blankX, y] == heldPixels[blankX, y]
                    })
                    assertTrue("长按歌词应有文字反馈：$theme, eInk=$eInk", countDifferentPixels(idle, held) > 0)
                    composeRule.runOnIdle { assertTrue(clicks.isEmpty()) }
                } finally {
                    row.performTouchInput { advanceEventTime(640); up() }
                }
                composeRule.runOnIdle { assertEquals(listOf(target), clicks) }
                assertEquals(0, countDifferentPixels(idle, row.captureToImage()))
                row.performClick()
                composeRule.runOnIdle { assertEquals(listOf(target, target), clicks) }
            }
        } finally {
            composeRule.runOnUiThread { MeloraAppearance.mode = previousAppearance }
        }
    }

    @Test
    fun miniLyricShowsKeyboardFocusAndActivatesWithEnter() {
        val previous = LyricLine(0L, "上一句")
        val target = LyricLine(1_000L, "键盘歌词")
        var clicked: LyricLine? = null
        setViewport(listOf(previous, target), mutableLongStateOf(1_200L), height = 180.dp, mini = true,
            motionEnabled = false, onLineClick = { clicked = it })
        val row = composeRule.onNode(hasText(target.text) and hasClickAction()).assertIsDisplayed()
        val host = (row.fetchSemanticsNode().root as ViewRootForTest).view
        val wasInTouchMode = composeRule.runOnUiThread { host.isInTouchMode }
        try {
            composeRule.runOnUiThread { host.requestFocusFromTouch() }
            composeRule.waitUntil(5_000) { composeRule.runOnUiThread { !host.isInTouchMode } }
            composeRule.onNode(hasText(previous.text) and hasClickAction())
                .performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            val idle = row.captureToImage()
            row.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            row.assertIsFocused()
            assertTrue("键盘焦点应提供可见提示", countDifferentPixels(idle, row.captureToImage()) > 0)
            row.performKeyInput { pressKey(Key.Enter) }
            composeRule.runOnIdle { assertSame(target, clicked) }
        } finally {
            if (wasInTouchMode) InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        }
    }

    private fun verifyStationaryRealTouch(mini: Boolean) {
        val target = LyricLine(startMs = 12_345L, text = "真实静止点击")
        var clicked: LyricLine? = null
        setViewport(
            lines = listOf(target),
            position = mutableLongStateOf(0L),
            height = 180.dp,
            mini = mini,
            onLineClick = { clicked = it },
        )
        composeRule.waitForIdle()

        touchLine(target.text)
        assertSame("静止真实触摸必须保留原回调（mini=$mini）", target, clicked)
    }

    @Test
    fun shortVerticalDragsAndSlopCrossingReturnDoNotCallLineCallback() {
        verifyShortVerticalDragsDoNotSeek(immersive = false)
    }

    @Test
    fun immersiveShortVerticalDragsAndSlopCrossingReturnDoNotCallLineCallback() {
        verifyShortVerticalDragsDoNotSeek(immersive = true)
    }

    private fun verifyShortVerticalDragsDoNotSeek(immersive: Boolean) {
        val target = LyricLine(
            startMs = 12_345L,
            text = "短拖目标\n保持触点在同一行",
            translation = "加高点击区域",
        )
        val clicks = mutableListOf<LyricLine>()
        var touchMetrics: TouchMetrics? = null
        setViewport(
            lines = listOf(target),
            position = mutableLongStateOf(0L),
            height = 320.dp,
            immersive = immersive,
            onTouchMetrics = { touchMetrics = it },
            onLineClick = { clicks += it },
        )
        composeRule.waitForIdle()

        val metrics = requireNotNull(touchMetrics)
        val slopPx = metrics.systemTouchSlopDp.value * metrics.density
        val travelPx = slopPx * 1.5f
        assertTrue("测试位移必须超过系统 touchSlop", travelPx > slopPx)
        assertTrue("测试位移必须小于列表 3 倍 touchSlop", travelPx < slopPx * 3f)

        val origin = pointInViewport(target.text)
        for (direction in listOf(-1f, 1f)) {
            composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
                assertEquals(metrics.density, density, 0.01f)
                val distance = metrics.systemTouchSlopDp.value * density * 1.5f
                down(origin)
                moveTo(origin + Offset(0f, direction * distance))
                up()
            }
        }

        // 已越过系统 slop，但尚未达到列表的 3 倍 slop；回到原点再抬手也必须锁存为拖动。
        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
            val distance = metrics.systemTouchSlopDp.value * density * 1.5f
            down(origin)
            moveTo(origin + Offset(0f, distance))
            moveTo(origin)
            up()
        }

        assertTrue("短上下拖动或 slop 后折返不能触发跳播（immersive=$immersive, clicks=$clicks）", clicks.isEmpty())
    }

    @Test
    fun holdingAnActiveBrowsePastThreeSecondsDoesNotRecenter() {
        val lines = (0 until 30).map { LyricLine(it * 1_000L, "held-$it") }
        val position = mutableLongStateOf(0L)
        var touchMetrics: TouchMetrics? = null
        composeRule.mainClock.autoAdvance = false
        var pointerHeld = false
        try {
            setViewport(
                lines = lines,
                position = position,
                height = 320.dp,
                motionEnabled = false,
                onTouchMetrics = { touchMetrics = it },
            )
            composeRule.waitForIdle()

            val metrics = requireNotNull(touchMetrics)
            val initialScroll = verticalScrollValue()
            composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
                val browseDistance = metrics.systemTouchSlopDp.value * density * 4f
                val start = Offset(centerX, centerY)
                val browsed = Offset(centerX, centerY - browseDistance)
                down(start)
                // 以低速越过列表 slop，并在抬手前发送静止样本，避免惯性干扰“浏览停留”测试。
                moveTo(browsed, delayMillis = eventPeriodMillis * 100)
                repeat(4) { moveTo(browsed, delayMillis = eventPeriodMillis * 10) }
                up()
            }

            composeRule.mainClock.advanceTimeByFrame()
            val browseScroll = verticalScrollValue()
            assertTrue("必须先真实拖动列表进入浏览态", abs(browseScroll - initialScroll) > 0.5f)
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals("低速抬手后应已停稳", browseScroll, verticalScrollValue(), 1f)
            val browsedLine = nearestVisibleLine(lines)
            // 比较未缩放的点击行，不把当前句/非当前句的字形缩放误判为列表位移。
            val row = composeRule.onNode(hasText(browsedLine.text) and hasClickAction())
            val beforePlaybackUpdate = row.fetchSemanticsNode().boundsInRoot

            composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { down(Offset(centerX, centerY)) }
            pointerHeld = true
            composeRule.runOnIdle { position.longValue = 20_000L }
            composeRule.mainClock.advanceTimeBy(3_200L)

            assertEquals("按住浏览超过 3 秒时不能被播放焦点抢回", browseScroll, verticalScrollValue(), 1f)
            val afterPlaybackUpdate = row.fetchSemanticsNode().boundsInRoot
            assertEquals(beforePlaybackUpdate.top, afterPlaybackUpdate.top, 1f)
            assertEquals(beforePlaybackUpdate.bottom, afterPlaybackUpdate.bottom, 1f)

            composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { cancel() }
            pointerHeld = false
        } finally {
            if (pointerHeld) {
                val _ = runCatching { composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { cancel() } }
            }
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun tapDuringConfirmedFlingOnlyStopsAndTheNextTapSeeks() {
        val lines = (0 until 60).map { LyricLine(it * 1_000L, "fling-$it") }
        var clicked: LyricLine? = null
        composeRule.mainClock.autoAdvance = false
        try {
            setViewport(
                lines = lines,
                position = mutableLongStateOf(0L),
                height = 320.dp,
                motionEnabled = false,
                onLineClick = { clicked = it },
            )
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
                swipe(Offset(centerX, height * 0.85f), Offset(centerX, height * 0.15f))
            }
            // fling 协程可能在抬手后的下一帧才启动；等待真实连续位移，而非假定前两帧已经移动。
            val samples = mutableListOf(verticalScrollValue())
            var movingFrames = 0
            while (movingFrames < 2 && samples.size <= 10) {
                composeRule.mainClock.advanceTimeByFrame()
                val current = verticalScrollValue()
                movingFrames = if (abs(current - samples.last()) > 0.5f) movingFrames + 1 else 0
                samples += current
            }
            assertTrue("必须确认抬手后连续两帧的真实惯性位移：$samples", movingFrames == 2)

            val lineDuringFling = nearestVisibleLine(lines)
            touchLine(lineDuringFling.text)
            assertEquals("惯性滚动中的第一次触摸只应停住，不能跳播", null, clicked)

            composeRule.mainClock.advanceTimeByFrame()
            val stoppedScroll = verticalScrollValue()
            repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
            assertEquals("第一次触摸后列表应停住", stoppedScroll, verticalScrollValue(), 1f)

            val lineAfterStop = nearestVisibleLine(lines)
            touchLine(lineAfterStop.text)
            assertSame("停住后的下一次明确点击应正常跳播", lineAfterStop, clicked)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun browsingSuppressesClockFollowUntilThreeSecondsThenRecentersCurrentLine() {
        val lines = (0 until 12).map { index ->
            LyricLine(startMs = index * 1_000L, text = "line-$index")
        }
        val position = mutableLongStateOf(0L)
        setViewport(
            lines = lines,
            position = position,
            height = 320.dp,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
            swipe(Offset(centerX, height * 0.85f), Offset(centerX, height * 0.20f), durationMillis = 1_200)
        }
        composeRule.waitForIdle()
        // 屏幕密度和惯性会影响具体可见行，检查真实浏览锚点，不硬编码第7行。
        val browsedLine = requireNotNull(lines.drop(2).firstOrNull { isDisplayed(it.text) }).text
        val targetLine = requireNotNull(lines.drop(1).lastOrNull { !isDisplayed(it.text) })
        assertTrue("drag did not move away from the original focus", !isDisplayed("line-0") ||
            abs(textBounds("line-0").center.y - ordinaryFocusY()) > 20f)
        val beforeTimeAdvance = textBounds(browsedLine)

        composeRule.runOnIdle { position.longValue = targetLine.startMs }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        val duringBrowse = textBounds(browsedLine)

        assertTrue(
            "advancing the lyric clock must not steal the user's browse position",
            abs(beforeTimeAdvance.top - duringBrowse.top) <= 2f &&
                abs(beforeTimeAdvance.bottom - duringBrowse.bottom) <= 2f,
        )
        composeRule.onNodeWithText(browsedLine, useUnmergedTree = true).assertIsDisplayed()
        assertTrue(
            "current line must not steal the browse position before the grace period",
            !isDisplayed(targetLine.text),
        )

        // LaunchedEffect 的 delay 使用 Compose 测试时钟，不以 Thread.sleep 伪造时间推进。
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.waitForIdle()
        assertTrue("returned before the three-second grace period", !isDisplayed(targetLine.text))
        composeRule.mainClock.advanceTimeBy(1_100L)
        composeRule.waitForIdle()
        assertEquals("did not return to the current line", ordinaryFocusY(), textBounds(targetLine.text).center.y, 2f)
    }

    @Test
    fun longChineseEmojiRtlLineIsMeasuredAndDisplayed() {
        val text = "中文歌词 🎵✨ 这是一个需要换行的很长句子，保留表情并混排 שלום עולם مرحبا بالعالم，再继续补充一段没有空格的长文本 1234567890 ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        setViewport(
            lines = listOf(LyricLine(startMs = 0L, text = text)),
            position = mutableLongStateOf(0L),
            height = 320.dp,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        assertTrue("long mixed-script lyric should wrap to more than one visual line", textBounds(text).height > 44f)
    }

    @Test
    fun singleLineFadeOnlyMasksClippedEdges() {
        // 实心字块让边缘亮度只反映遮罩，不依赖某个汉字的笔画位置。
        val line = LyricLine(0L, "█".repeat(20), endMs = 4000L)
        val position = mutableLongStateOf(0L)
        composeRule.setContent {
            Box(Modifier.size(112.dp, 32.dp).background(Color.Black).testTag(HIGHLIGHT_TAG)) {
                TimedLyricText(line, position, true, Color.White, TextStyle(fontSize = 16.sp),
                    Modifier.fillMaxWidth(), maxLines = 1, scrollEndMs = line.endMs)
            }
        }
        composeRule.mainClock.autoAdvance = false
        try {
            fun checkEdges(ms: Long, leftClear: Boolean, rightClear: Boolean) {
                position.longValue = ms
                composeRule.mainClock.advanceTimeBy(100)
                val image = composeRule.onNodeWithTag(HIGHLIGHT_TAG).captureToImage().asAndroidBitmap()
                fun brightness(xs: IntRange) = xs.maxOf { x ->
                    (0 until image.height).maxOf { y -> android.graphics.Color.red(image.getPixel(x, y)) }
                }
                val band = image.width / 28
                assertTrue(brightness(image.width / 3..image.width * 2 / 3) > 200)
                assertEquals("左侧亮度", leftClear, brightness(0 until band) > 150)
                assertEquals("右侧亮度", rightClear, brightness(image.width - band until image.width) > 150)
            }
            checkEdges(150, leftClear = true, rightClear = false)
            checkEdges(2_000, leftClear = false, rightClear = false)
            checkEdges(3_900, leftClear = false, rightClear = true)
            checkEdges(0, leftClear = true, rightClear = false)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun miniLyricGlyphsMoveTogetherAtFractionalPixelOffsets() {
        // 311 dpi 下 12sp 字号是 23.325px。跟踪等距竖线的亮度重心，能区分整行移动和每字单独取整。
        val line = LyricLine(0L, "丨".repeat(24), endMs = 4_000L)
        val position = mutableLongStateOf(2_000L)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(311f / 160f)) {
                Box(Modifier.size(128.dp, 32.dp).background(Color.Black).testTag(HIGHLIGHT_TAG)) {
                    TimedLyricText(line, position, true, Color.White, TextStyle(fontSize = 12.sp, letterSpacing = 0.25.sp),
                        Modifier.fillMaxWidth(), maxLines = 1, scrollEndMs = line.endMs)
                }
            }
        }
        val samples = (0..6).map { step ->
            composeRule.runOnIdle { position.longValue = 2_000L + step * 2L }
            val bitmap = composeRule.onNodeWithTag(HIGHLIGHT_TAG).captureToImage().asAndroidBitmap()
            List(6) { glyph ->
                val center = bitmap.width / 2 + ((glyph - 2.5f) * 23.325f).toInt()
                var weight = 0L
                var moment = 0L
                for (x in center - 9..center + 9) for (y in 0 until bitmap.height) {
                    val ink = android.graphics.Color.red(bitmap.getPixel(x, y))
                    weight += ink
                    moment += x * ink
                }
                assertTrue("字形应可见", weight > 0)
                moment.toFloat() / weight
            }
        }
        val moves = samples.zipWithNext { a, b -> a.zip(b) { x, y -> x - y } }
        assertTrue("每帧整行应同步左移约 0.2px，实测 $moves", moves.flatten().all { it in 0.04f..0.39f })
    }

    @Test
    fun singleLineKeepsTheSungWordInViewAcrossUnevenWordDurations() {
        val text = "█".repeat(12)
        val line = LyricLine(0, text + text, endMs = 6_000,
            words = listOf(LyricWord(text, 0, 1_200), LyricWord(text, 1_200, 6_000)))
        val position = mutableLongStateOf(0L)
        composeRule.setContent {
            Box(Modifier.size(112.dp, 32.dp).background(Color.Black).testTag(HIGHLIGHT_TAG)) {
                TimedLyricText(line, position, true, Color.White, TextStyle(fontSize = 16.sp),
                    Modifier.fillMaxWidth(), maxLines = 1, scrollEndMs = line.endMs)
            }
        }
        for (ms in listOf(1_500L, 3_200L, 1_500L)) {
            composeRule.runOnIdle { position.longValue = ms }
            val bitmap = composeRule.onNodeWithTag(HIGHLIGHT_TAG).captureToImage().asAndroidBitmap()
            fun brightness(x: Int) = (0 until bitmap.height).maxOf { y ->
                android.graphics.Color.red(bitmap.getPixel(x, y))
            }
            assertTrue("已唱的部分应在视口内 $ms", brightness(bitmap.width / 3) > 200)
            assertTrue("未唱的部分应可预读 $ms", brightness(bitmap.width * 3 / 4) in 50..160)
        }
    }

    @Test
    fun timedWordHighlightChangesCapturedPixelsWhenPositionAdvances() {
        val line = LyricLine(
            startMs = 0L,
            text = "hello world",
            words = listOf(
                LyricWord(text = "hello", startMs = 0L, endMs = 1_000L),
                LyricWord(text = " world", startMs = 1_000L, endMs = 2_000L),
            ),
        )
        val position = mutableLongStateOf(0L)
        val compositions = AtomicInteger()
        composeRule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SideEffect { compositions.incrementAndGet() }
                Box(
                    modifier = Modifier
                        .size(width = 280.dp, height = 72.dp)
                        .background(Color.Black),
                ) {
                    TimedLyricText(
                        line = line,
                        position = position,
                        active = true,
                        color = Color.White,
                        style = TextStyle(
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(HIGHLIGHT_TAG)
                            .padding(8.dp),
                        maxLines = 1,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val before = composeRule.onNodeWithTag(HIGHLIGHT_TAG).captureToImage()

        val beforeCompositions = compositions.get()
        composeRule.runOnIdle { position.longValue = 1_500L }
        composeRule.waitForIdle()
        val after = composeRule.onNodeWithTag(HIGHLIGHT_TAG).captureToImage()
        assertEquals("word progress recomposed the host", beforeCompositions, compositions.get())
        val pixels = after.asAndroidBitmap()
        var brightPixels = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width / 2) {
            val pixel = pixels.getPixel(x, y)
            if (android.graphics.Color.red(pixel) > 240 && android.graphics.Color.green(pixel) > 240 &&
                android.graphics.Color.blue(pixel) > 240) brightPixels++
        }
        assertTrue("completed words inherited the dim base text alpha", brightPixels > 50)
        saveProof("fill", after)

        assertTrue(
            "word highlight must change rendered pixels as the manual position advances",
            countDifferentPixels(before, after) > 24,
        )
    }

    @Test fun interludeKeepsFinishedLineAsReadingFocusWithoutEarlyHighlightOrScroll() {
        val lines = listOf(
            LyricLine(0L, "上一句", endMs = 1_000L, words = listOf(LyricWord("上一句", 0L, 1_000L))),
            LyricLine(7_000L, "下一句", endMs = 8_000L),
        )
        val position = mutableLongStateOf(500L)
        setViewport(lines, position, height = 320.dp, motionEnabled = false)
        composeRule.waitForIdle()
        val viewport = viewportBounds()
        val nextBounds = textBounds("下一句")
        fun brightPixels(text: String): Int {
            val image = composeRule.onNodeWithText(text, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            var count = 0
            for (y in 0 until image.height) for (x in 0 until image.width) {
                if (android.graphics.Color.blue(image.getPixel(x, y)) > 210) count++
            }
            return count
        }
        assertTrue(brightPixels("上一句") > 10)
        composeRule.runOnIdle { position.longValue = 2_000L }
        composeRule.onNodeWithTag("lyric-gap-indicator").assertDoesNotExist()
        assertTrue("间奏必须保留一行清晰的阅读焦点", brightPixels("上一句") > 10)
        saveProof("reading-focus", composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage())
        assertEquals(viewport, viewportBounds())
        assertEquals("间奏期间歌词不得被占位内容顶动", nextBounds, textBounds("下一句"))
        composeRule.runOnIdle { position.longValue = 6_999L }
        assertEquals("不能提前点亮下一句", 0, brightPixels("下一句"))
        composeRule.runOnIdle { position.longValue = 7_000L }
        assertTrue(brightPixels("下一句") > 10)
        assertEquals("焦点交接后上一句恢复弱化", 0, brightPixels("上一句"))
        composeRule.runOnIdle { position.longValue = 9_000L }
        composeRule.onNodeWithTag("lyric-gap-indicator").assertDoesNotExist()
        assertTrue("尾奏保留最后一句阅读焦点而非全屏同灰", brightPixels("下一句") > 10)
    }

    @Test
    fun scrollingShowsBrowseGuideAndPlayButtonSeeksAndPlaysCenteredLine() {
        val lines = (0 until 20).map { LyricLine(it * 5_000L, "browse-line-$it") }
        val position = mutableLongStateOf(0L)
        var played: LyricLine? = null
        var clicked: LyricLine? = null
        setViewport(
            lines = lines,
            position = position,
            height = 320.dp,
            motionEnabled = false,
            onLineClick = { clicked = it },
            onPlayLine = { played = it },
        )
        composeRule.waitForIdle()
        val initialLeft = textBounds("browse-line-0").left
        composeRule.onNodeWithTag("lyric-browse-play").assertDoesNotExist()

        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
            swipe(Offset(centerX, height * 0.85f), Offset(centerX, height * 0.25f), durationMillis = 600)
        }
        composeRule.waitForIdle()

        val centered = nearestVisibleLine(lines)
        assertEquals("无框引导条不能改变歌词左边缘对齐", initialLeft, textBounds(centered.text).left, 1f)
        composeRule.onNodeWithTag("lyric-browse-time", useUnmergedTree = true).assertIsDisplayed()
        val guideNode = composeRule.onNodeWithTag("lyric-browse-play", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("引导控件应与焦点线对齐", ordinaryFocusY(), guideNode.fetchSemanticsNode().boundsInRoot.center.y, 2f)
        guideNode.performTouchInput { click(center) }
        composeRule.waitForIdle()

        assertSame("引导条播放按钮必须按居中句发起跳播并起播", centered, played)
        assertEquals("点引导条播放按钮不应重复回调行点击", null, clicked)
        composeRule.onNodeWithTag("lyric-browse-play").assertDoesNotExist()
    }

    @Test
    fun draggingFromBrowseTimeScrollsLyricsWithoutPlaying() {
        val lines = (0 until 40).map { LyricLine(it * 1_000L, "drag-$it") }
        var plays = 0
        setViewport(lines, mutableLongStateOf(0L), height = 320.dp, motionEnabled = false,
            onPlayLine = { plays++ })
        val viewport = composeRule.onNodeWithTag(VIEWPORT_TAG)
        viewport.performTouchInput {
            swipe(Offset(centerX, height * 0.85f), center, durationMillis = 500)
        }
        val guide = composeRule.onNodeWithTag("lyric-browse-play")
        val start = guide.fetchSemanticsNode().boundsInRoot.center - viewportBounds().topLeft
        val before = verticalScrollValue()
        viewport.performTouchInput {
            swipe(start, start - Offset(0f, height * 0.25f), durationMillis = 500)
        }
        assertTrue("时间按钮上的纵向拖动应滚动歌词", verticalScrollValue() > before + 1f)
        assertEquals(0, plays)
        guide.performClick()
        composeRule.runOnIdle { assertEquals("无障碍点击应触发一次播放", 1, plays) }
    }

    @Test
    fun holdingBrowseTimeDuringFlingPlaysTheLineShownOnPress() {
        val lines = (0 until 80).map { LyricLine(it * 1_000L, "hold-$it") }
        val played = mutableListOf<LyricLine>()
        composeRule.mainClock.autoAdvance = false
        try {
            setViewport(lines, mutableLongStateOf(0L), height = 320.dp, motionEnabled = false,
                onPlayLine = { played += it })
            val viewport = composeRule.onNodeWithTag(VIEWPORT_TAG)
            viewport.performTouchInput {
                swipe(Offset(centerX, height * 0.85f), Offset(centerX, height * 0.15f))
            }
            val released = verticalScrollValue()
            repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
            assertTrue("按下前必须有惯性位移", verticalScrollValue() > released + 1f)
            val guide = composeRule.onNodeWithTag("lyric-browse-play")
            val time = composeRule.onNodeWithTag("lyric-browse-time", useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            val expected = lines.single { formatClock(it.startMs) == time }
            val start = guide.fetchSemanticsNode().boundsInRoot.center - viewportBounds().topLeft
            viewport.performTouchInput { down(start) }
            composeRule.mainClock.advanceTimeByFrame()
            val stopped = verticalScrollValue()
            composeRule.mainClock.advanceTimeBy(3_360)
            guide.assertIsDisplayed()
            assertEquals("按住按钮应停止惯性", stopped, verticalScrollValue(), 1f)
            viewport.performTouchInput { up() }
            composeRule.runOnIdle { assertEquals(listOf(expected), played) }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun tappingFocusLineTogglesPlaybackWhileOtherLinesStillSeek() {
        val lines = listOf(
            LyricLine(0L, "focus-first"),
            LyricLine(5_000L, "focus-second"),
        )
        val position = mutableLongStateOf(0L)
        var toggles = 0
        var clicked: LyricLine? = null
        setViewport(
            lines = lines,
            position = position,
            height = 240.dp,
            motionEnabled = false,
            onLineClick = {
                clicked = it
                position.longValue = it.startMs
            },
            onPlayLine = { error("点击歌词行不应触发引导按钮") },
            onTogglePlayback = { toggles++ },
        )
        composeRule.waitForIdle()

        touchLine("focus-first")
        composeRule.waitForIdle()
        assertEquals("点击当前焦点句应切换播放状态", 1, toggles)
        assertEquals("点击当前焦点句不得触发切点定位", null, clicked)
        composeRule.onNodeWithTag("lyric-browse-play").assertDoesNotExist()

        touchLine("focus-second")
        composeRule.waitForIdle()
        assertSame("点击非焦点句应仅定位到该句", lines[1], clicked)
        assertEquals("点击非焦点句不得切换播放状态", 1, toggles)

        touchLine("focus-second")
        composeRule.waitForIdle()
        assertEquals("目标句成为当前焦点后再次点击应切换播放状态", 2, toggles)
    }

    @Test
    fun nonSeekableLyricsNeverShowBrowseGuide() {
        val lines = (0 until 12).map { LyricLine(it * 1_000L, "readonly-$it") }
        var toggles = 0
        setViewport(
            lines = lines,
            position = mutableLongStateOf(0L),
            height = 260.dp,
            motionEnabled = false,
            onTogglePlayback = { toggles++ },
        )
        composeRule.waitForIdle()
        touchLine("readonly-0")
        composeRule.runOnIdle { assertEquals(0, toggles) }

        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput {
            swipe(Offset(centerX, height * 0.8f), Offset(centerX, height * 0.25f), durationMillis = 500)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lyric-browse-time").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric-browse-play").assertDoesNotExist()
    }

    @Test fun miniRetainsReadingFocusDuringSilenceAndHandsOffAtTheNextStart() {
        val lines = listOf(LyricLine(0L, "mini上一句", endMs = 1_000L,
            words = listOf(LyricWord("mini上一句", 0L, 1_000L))), LyricLine(7_000L, "mini下一句", endMs = 8_000L))
        val position = mutableLongStateOf(500L)
        setViewport(lines, position, height = 160.dp, mini = true, motionEnabled = false)
        composeRule.waitForIdle()
        val viewport = viewportBounds()
        val previousBounds = textBounds("mini上一句")
        val nextBounds = textBounds("mini下一句")
        fun brightPixels(text: String): Int {
            val image = composeRule.onNodeWithText(text, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            var count = 0
            for (y in 0 until image.height) for (x in 0 until image.width) {
                // mini沿用封面蓝色墨水，检查蓝通道而非全屏的中性白色。
                if (android.graphics.Color.blue(image.getPixel(x, y)) > 210) count++
            }
            return count
        }
        composeRule.runOnIdle { position.longValue = 2_000L }
        assertTrue("mini间奏保留已唱句而非全灰", brightPixels("mini上一句") > 10)
        assertEquals(viewport, viewportBounds())
        assertEquals(previousBounds, textBounds("mini上一句"))
        assertEquals(nextBounds, textBounds("mini下一句"))
        saveProof("mini-reading-focus", composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage())
        composeRule.runOnIdle { position.longValue = 6_999L }
        assertEquals("mini不能提前点亮下一句", 0, brightPixels("mini下一句"))
        composeRule.runOnIdle { position.longValue = 7_000L }
        assertTrue(brightPixels("mini下一句") > 10)
        assertEquals("交接后上一句恢复弱化", 0, brightPixels("mini上一句"))
        composeRule.runOnIdle { position.longValue = 9_000L }
        assertTrue("mini尾奏保留最后一句", brightPixels("mini下一句") > 10)
        composeRule.runOnIdle { position.longValue = 2_000L }
        assertTrue("回拖后恢复正确阅读焦点", brightPixels("mini上一句") > 10)
        assertEquals(0, brightPixels("mini下一句"))
        composeRule.onNodeWithTag("lyric-gap-indicator").assertDoesNotExist()
    }

    @Test fun miniOutgoingLongLineKeepsItsTailAfterTheNextLineStarts() {
        // 实心句首和点状句尾的像素面积差异足够大，可识别换句时是否闪回句首。
        val text = "█".repeat(80) + ".".repeat(240)
        val lines = listOf(LyricLine(0L, text), LyricLine(4_000L, "下一句"))
        val position = mutableLongStateOf(3_999L)
        setViewport(lines, position, height = 180.dp, mini = true)
        fun inkCoverage(): Float {
            val image = composeRule.onNodeWithText(text, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            val background = android.graphics.Color.blue(image.getPixel(0, 0))
            var ink = 0
            for (y in 0 until image.height) for (x in 0 until image.width) {
                if (abs(android.graphics.Color.blue(image.getPixel(x, y)) - background) > 12) ink++
            }
            return ink.toFloat() / (image.width * image.height)
        }
        val tail = inkCoverage()
        composeRule.runOnIdle { position.longValue = 4_000L }
        val outgoing = inkCoverage()
        assertTrue("换句后句尾仍可见且没有闪回实心字块", outgoing > 0f && outgoing < tail + 0.08f)

        composeRule.runOnIdle { position.longValue = 0L }
        assertTrue("回拖到本句开始时应回到实心句首", inkCoverage() > outgoing + 0.2f)
    }

    @Test fun lightThemeInterludeKeepsOneDarkReadingAnchorInsteadOfUniformGray() {
        setViewport(listOf(LyricLine(0L, "已唱完的焦点句", endMs = 1_000L,
            words = listOf(LyricWord("已唱完的焦点句", 0L, 1_000L))), LyricLine(7_000L, "尚未开唱的下一句", endMs = 8_000L)),
            mutableLongStateOf(2_000L), height = 320.dp, motionEnabled = false, playerDark = false)
        fun darkPixels(text: String): Int {
            val image = composeRule.onNodeWithText(text, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            var count = 0
            for (y in 0 until image.height) for (x in 0 until image.width) {
                if (android.graphics.Color.red(image.getPixel(x, y)) < 70) count++
            }
            return count
        }
        assertTrue("浅色模式的阅读焦点必须清晰", darkPixels("已唱完的焦点句") > 30)
        assertEquals("下一句必须维持非焦点灰色", 0, darkPixels("尚未开唱的下一句"))
        saveProof("reading-focus-light", composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage())
    }

    @Test fun darkLyricsUsePlayerInkAndBlurOnlyNonFocusRows() = verifyThemedDepth(dark = true)

    @Test fun lightLyricsUsePlayerInkAndBlurOnlyNonFocusRows() = verifyThemedDepth(dark = false)

    @Test fun miniKeepsItsSizeAndRenderingWhenFullPageBlurIsToggled() = verifyThemedDepth(dark = true, mini = true)

    private fun verifyThemedDepth(dark: Boolean, mini: Boolean = false) {
        val artwork = Color(0xFFB34B20)
        val colors = playerColorsFor(dark, artwork)
        val config = mutableStateOf(LyricsUiConfig(fontSizeSp = 24f))
        val lines = listOf("远处已唱歌词", "相邻已唱歌词", "当前焦点歌词", "相邻等待歌词", "远处等待歌词")
            .mapIndexed { index, text -> LyricLine(index * 1_000L, text) }
        val position = mutableLongStateOf(2_500L)
        composeRule.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                PlayerAppearanceProvider(dark = dark, artworkColor = artwork) {
                    LyricsViewport(lines, position, config.value,
                        modifier = Modifier.fillMaxWidth().height(480.dp).background(colors.background).testTag(VIEWPORT_TAG),
                        mini = mini, motionEnabled = false, onLineClick = {})
                }
            }
        }
        composeRule.waitForIdle()
        fun image(text: String) = composeRule.onNodeWithText(text, useUnmergedTree = true).captureToImage()
        val focusBefore = image("当前焦点歌词")
        val nextBefore = image("相邻等待歌词")
        val farBefore = image("远处等待歌词")
        val focusBounds = textBounds("当前焦点歌词")
        val nextBounds = textBounds("相邻等待歌词")
        val ink = colors.textPrimary.toArgb()
        val pixels = focusBefore.asAndroidBitmap()
        var inkPixels = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val pixel = pixels.getPixel(x, y)
            if (abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(ink)) <= 8 &&
                abs(android.graphics.Color.green(pixel) - android.graphics.Color.green(ink)) <= 8 &&
                abs(android.graphics.Color.blue(pixel) - android.graphics.Color.blue(ink)) <= 8) inkPixels++
        }
        assertTrue("焦点必须使用播放页封面墨水而非固定黑白", inkPixels > 30)
        if (!mini) assertEquals("焦点只做约12%视觉放大，不重排字号", 1f / 0.88f,
            focusBounds.width / nextBounds.width, 0.01f)
        composeRule.runOnIdle { config.value = config.value.copy(isBlurEnabled = true) }
        assertEquals("虚化不能影响焦点清晰度", 0, countDifferentPixels(focusBefore, image("当前焦点歌词")))
        assertEquals("开关虚化不能挤动歌词", focusBounds, textBounds("当前焦点歌词"))
        assertEquals(nextBounds, textBounds("相邻等待歌词"))
        if (mini) {
            assertEquals(0, countDifferentPixels(nextBefore, image("相邻等待歌词")))
            assertEquals(0, countDifferentPixels(farBefore, image("远处等待歌词")))
        } else {
            assertTrue("邻句应有实际虚化而非仅改灰色", countDifferentPixels(nextBefore, image("相邻等待歌词")) > 30)
            assertTrue("远句也必须进入景深", countDifferentPixels(farBefore, image("远处等待歌词")) > 30)
        }
        saveProof("depth-${if (dark) "dark" else "light"}${if (mini) "-mini" else ""}",
            composeRule.onNodeWithTag(VIEWPORT_TAG).captureToImage())
        composeRule.runOnIdle { config.value = config.value.copy(isBlurEnabled = false) }
        assertEquals("关闭后恢复原清晰文字", 0, countDifferentPixels(nextBefore, image("相邻等待歌词")))
    }

    @Test
    fun largeDocumentKeepsOnlyVisibleRowsComposed() {
        val lines = (0 until 10_000).map { LyricLine(it * 1_000L, "bulk-$it") }
        setViewport(lines, mutableLongStateOf(9_990_000L), height = 320.dp)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("bulk-9990", useUnmergedTree = true).assertIsDisplayed()
        val composed = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size
        assertTrue("virtualization composed $composed lyric rows", composed in 1..40)
    }

    @Test
    fun reducedMotionStillFollowsTheCurrentLine() {
        val lines = (0 until 20).map { LyricLine(it * 1_000L, "reduced-$it") }
        val position = mutableLongStateOf(0L)
        setViewport(lines, position, height = 320.dp, motionEnabled = false)
        composeRule.runOnIdle { position.longValue = 18_000L }
        composeRule.waitForIdle()
        assertEquals(ordinaryFocusY(), textBounds("reduced-18").center.y, 2f)
    }

    private fun saveProof(name: String, image: ImageBitmap) {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "lyrics-proof-$name.png")
        file.outputStream().use { check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun setViewport(
        lines: List<LyricLine>,
        position: State<Long>,
        height: Dp,
        mini: Boolean = false,
        centered: Boolean = false,
        immersive: Boolean = false,
        config: LyricsUiConfig = LyricsUiConfig(),
        motionEnabled: Boolean = true,
        playerDark: Boolean = true,
        onTouchMetrics: ((TouchMetrics) -> Unit)? = null,
        onLineClick: (LyricLine) -> Unit = {},
        onPlayLine: ((LyricLine) -> Unit)? = null,
        onTogglePlayback: (() -> Unit)? = null,
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            val systemTouchSlop = with(density) { LocalViewConfiguration.current.touchSlop.toDp() }
            SideEffect { onTouchMetrics?.invoke(TouchMetrics(systemTouchSlop, density.density)) }
            MaterialTheme(colorScheme = if (playerDark) darkColorScheme() else lightColorScheme()) {
                PlayerAppearanceProvider(dark = playerDark, artworkColor = Color(0xFF3A78FF)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(height)
                        .background(MaterialTheme.colorScheme.background)
                        .testTag(VIEWPORT_TAG),
                ) {
                    LyricsViewport(
                        lines = lines,
                        position = position,
                        config = config,
                        modifier = Modifier.fillMaxSize(),
                        mini = mini,
                        centered = centered,
                        immersive = immersive,
                        motionEnabled = motionEnabled,
                        onLineClick = onLineClick,
                        onPlayLine = onPlayLine,
                        onTogglePlayback = onTogglePlayback,
                    )
                }
                }
            }
        }
    }

    private data class TouchMetrics(val systemTouchSlopDp: Dp, val density: Float)

    private fun viewportBounds(): Rect = composeRule.onNodeWithTag(VIEWPORT_TAG).fetchSemanticsNode().boundsInRoot

    private fun ordinaryFocusY(viewport: Rect = viewportBounds()): Float =
        viewport.top + viewport.height * ORDINARY_LYRICS_FOCUS_FRACTION

    private fun pointInViewport(text: String): Offset {
        val text = textBounds(text)
        val viewport = viewportBounds()
        return Offset(text.center.x - viewport.left, text.center.y - viewport.top)
    }

    private fun nearestVisibleLine(lines: List<LyricLine>): LyricLine {
        val focusY = ordinaryFocusY()
        return requireNotNull(
            lines.filter { isDisplayed(it.text) }
                .minByOrNull { abs(textBounds(it.text).center.y - focusY) },
        )
    }

    private fun verticalScrollValue(): Float = composeRule.onNode(hasScrollAction())
        .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun touchLine(text: String) {
        val point = pointInViewport(text)
        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { click(point) }
    }

    private fun textBounds(text: String): Rect = composeRule
        .onNodeWithText(text, useUnmergedTree = true)
        .fetchSemanticsNode()
        .boundsInRoot

    private fun assertIsDisplayed(text: String) {
        composeRule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun isDisplayed(text: String): Boolean = runCatching {
        composeRule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        true
    }.getOrDefault(false)

    private fun countDifferentPixels(before: ImageBitmap, after: ImageBitmap): Int {
        val beforeBitmap = before.asAndroidBitmap()
        val afterBitmap = after.asAndroidBitmap()
        val width = min(beforeBitmap.width, afterBitmap.width)
        val height = min(beforeBitmap.height, afterBitmap.height)
        var different = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (beforeBitmap.getPixel(x, y) != afterBitmap.getPixel(x, y)) different++
            }
        }
        return different
    }

    private companion object {
        const val VIEWPORT_TAG = "lyrics-viewport"
        const val HIGHLIGHT_TAG = "timed-lyric-highlight"
    }
}
