package com.leyu.melora.ui.player

import com.leyu.melora.playback.LyricsUiConfig
import com.leyu.melora.playback.PLAIN_LRC_INTERLUDE_LEAD_MS
import com.leyu.melora.playback.PLAIN_LRC_INTERLUDE_MIN_SPAN_MS

import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.leyu.melora.playback.*
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 同一时钟供三个展示入口读取；时间只在 draw 或时间线边界派生中消费。 */
@Composable
internal fun rememberLyricPosition(
    playback: State<PlayerUiState>,
    visible: Boolean,
    eInkTimeline: LyricTimeline? = null,
): State<Long> {
    val trackUid = remember(playback) { derivedStateOf { playback.value.current?.audioUid } }.value
    val position = remember(trackUid) {
        mutableLongStateOf(lyricPositionAt(playback.value, SystemClock.elapsedRealtime()))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(playback, trackUid, visible, eInkTimeline, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val samples = snapshotFlow { playback.value.takeIf { it.current?.audioUid == trackUid } }
            if (visible && eInkTimeline != null) {
                // Seek 和句界变化都能立即唤醒墨水屏路径，无需逐帧时钟。
                samples.collectLatest { sample ->
                    if (sample == null) return@collectLatest
                    while (isActive) {
                        val nowMs = SystemClock.elapsedRealtime()
                        position.longValue = lyricPositionAt(sample, nowMs)
                        delay(eInkLyricRefreshDelay(eInkTimeline, sample, nowMs) ?: break)
                    }
                }
                return@repeatOnLifecycle
            }
            if (visible) launch {
                snapshotFlow { playback.value.let { it.current?.audioUid == trackUid && it.lyricClockRunning } }
                    .collectLatest { advancing ->
                        if (!advancing) return@collectLatest
                        while (isActive) withFrameNanos {
                            val sample = playback.value
                            if (sample.current?.audioUid == trackUid) {
                                position.longValue = lyricPositionAt(sample, SystemClock.elapsedRealtime())
                            }
                        }
                    }
            }
            // 采样变化只校正位置，逐帧任务继续使用同一生命周期和最新样本。
            samples.collect { sample ->
                if (sample != null) position.longValue = lyricPositionAt(sample, SystemClock.elapsedRealtime())
            }
        }
    }
    return position
}

@Composable
internal fun rememberLyricFrame(
    lines: List<LyricLine>,
    position: State<Long>,
    timeline: LyricTimeline = remember(lines) { LyricTimeline(lines) },
): State<LyricFrame> = remember(timeline, position) {
    derivedStateOf(structuralEqualityPolicy()) { timeline.at(position.value) }
}

/** 墨水屏只在句界、间奏开始或进度走到下一整秒时唤醒。 */
internal fun eInkLyricRefreshDelay(timeline: LyricTimeline, state: PlayerUiState, nowMs: Long): Long? {
    if (!state.lyricClockRunning) return null
    val positionMs = lyricPositionAt(state, nowMs)
    val durationMs = state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
    if (positionMs >= durationMs) return null
    val nextSecond = positionMs + minOf(1_000L - positionMs % 1_000L, durationMs - positionMs)
    val interlude = lyricInterludeForFrame(timeline.lines, timeline.at(positionMs))
    val next = minOf(
        nextSecond,
        timeline.nextBoundaryAfter(positionMs) ?: Long.MAX_VALUE,
        interlude?.startMs?.takeIf { it > positionMs } ?: Long.MAX_VALUE,
    )
    return state.lyricDelayUntil(next, nowMs)
}

/** 底栏只跟随主唱。和声、同时间戳的译文不能提前截断当前句。 */
internal fun nextLeadStart(lines: List<LyricLine>, index: Int): Long? {
    for (i in index + 1..lines.lastIndex) {
        if (!lines[i].isBackground && lines[i].startMs > lines[index].startMs) return lines[i].startMs
    }
    return null
}

internal fun LyricLine.scrollEndMs(nextStart: Long?, durationMs: Long = 0): Long {
    val boundary = minOf(nextStart ?: Long.MAX_VALUE, durationMs.takeIf { it > startMs } ?: Long.MAX_VALUE)
    val timedEnd = simulatedWords.lastOrNull()?.endMs
        ?: endMs?.takeIf { it > startMs } ?: words.lastOrNull()?.endMs?.takeIf { it > startMs }
    if (timedEnd != null) return minOf(timedEnd, boundary)
    // 普通 LRC 的长间奏和末句没有演唱结束时间，沿用间奏判断的阅读窗口。
    return if (boundary - startMs >= PLAIN_LRC_INTERLUDE_MIN_SPAN_MS) startMs + PLAIN_LRC_INTERLUDE_LEAD_MS
        else boundary
}

/** 匀速段两端各平滑一小段，等价于对线性进度做对称时间平均，拖动时无需历史状态。 */
private fun smoothRange(x: Float, length: Float, radius: Float): Float {
    if (x <= -radius) return 0f
    if (x >= length + radius) return length
    fun ramp(v: Float) = when {
        v <= -radius -> 0f
        v >= radius -> v
        else -> (v + radius) * (v + radius) / (4f * radius)
    }
    return ramp(x) - ramp(x - length)
}

/** 逐词进度按实测字宽累加，避免每个字都重新起步。时序缺失或与换句重叠时改按整句走。 */
internal class LyricScroll(
    private val line: LyricLine,
    private val endMs: Long,
    runs: List<Pair<LyricWord, List<GlyphRun>>>,
) {
    private val words = line.displayWords
    private val widths = if (runs.isNotEmpty() && runs.size == words.size &&
        words.all { it.endMs > it.startMs && it.endMs <= endMs } &&
        words.sumOf { it.text.length } == line.text.length
    ) FloatArray(runs.size) { i -> runs[i].second.sumOf { it.bounds.width.toDouble() }.toFloat() } else null

    fun offset(timeMs: Long, viewport: Float, distance: Float): Float {
        if (distance <= 0f || timeMs <= line.startMs) return 0f
        if (timeMs >= endMs) return distance
        val span = (endMs - line.startMs).toFloat()
        if (widths == null) {
            val head = minOf(320f, span * 0.10f)
            val tail = minOf(400f, span * 0.12f)
            val ease = minOf(140f, span * 0.08f)
            val travel = span - head - tail - 2 * ease
            return distance * (smoothRange((timeMs - line.startMs) - head - ease, travel, ease) / travel)
        }
        var sung = 0f
        // 平滑窗口不能跨到句外，否则很短的首词或尾词会让画面在句界跳一下。
        val radius = minOf(120L, timeMs - line.startMs, endMs - timeMs).toFloat()
        for (i in widths.indices) {
            val word = words[i]
            val duration = (word.endMs - word.startMs).toFloat()
            sung += widths[i] * (smoothRange((timeMs - word.startMs).toFloat(), duration, radius) / duration)
        }
        // 唱到的字略偏视口右侧，留出后续几个字供预读。只滚一次，末尾停住。
        return smoothRange(sung - viewport * 0.56f, distance, viewport * 0.16f)
    }
}

private const val OuterMiniWidth = 0.64f

@Composable
private fun Modifier.followLyric(
    line: LyricLine,
    endMs: Long,
    position: State<Long>,
    runs: List<Pair<LyricWord, List<GlyphRun>>>,
    miniScale: (() -> Float)?,
    centerFraction: State<Float>?,
    miniWidth: (() -> Float)?,
    textLayout: TextLayoutResult?,
): Modifier {
    val measured = textLayout?.takeIf { miniScale != null && it.lineCount > 0 }
    val glyphLeft = measured?.getLineLeft(0) ?: 0f
    val glyphWidth = (measured?.getLineRight(0) ?: 0f) - glyphLeft
    val scrollWidth = remember { mutableFloatStateOf(0f) }
    val scrollTime by remember(position, line.startMs, endMs) {
        derivedStateOf(structuralEqualityPolicy()) {
            position.value.coerceIn(line.startMs, maxOf(line.startMs, endMs))
        }
    }
    val content = Modifier.layout { measurable, constraints ->
        // 只放开最大宽度，保留整行对齐和无障碍边界。刚好能铺满原行的歌词也可能越过圆形留白。
        val text = measurable.measure(constraints.copy(maxWidth = Constraints.Infinity))
        val width = minOf(text.width, constraints.maxWidth)
        val movingWidth = when {
            text.width > width -> text.width.toFloat()
            miniWidth != null && glyphWidth > width * OuterMiniWidth -> glyphWidth
            else -> 0f
        }
        scrollWidth.floatValue = movingWidth
        layout(width, text.height) {
            // 可能横移的字形先固定在像素层上。异常长的单行不申请超宽 GPU 纹理。
            if (movingWidth > 0f && text.width <= 4096) {
                text.placeWithLayer(0, 0) { compositingStrategy = CompositingStrategy.Offscreen }
            } else text.place(0, 0)
        }
    }
    return graphicsLayer {
        clip = true
        val longLine = scrollWidth.floatValue > 0f
        compositingStrategy = if (longLine) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        if (miniScale != null) {
            val zoom = if (longLine) 1f else miniScale()
            scaleX = if (zoom > 1f) minOf(zoom, size.width / glyphWidth.coerceAtLeast(1f)) else zoom
            scaleY = scaleX
            transformOrigin = TransformOrigin((centerFraction?.value ?: 0f) * 0.5f, 0.5f)
        }
    }.drawWithCache {
        val width = scrollWidth.floatValue
        if (width <= 0f) return@drawWithCache onDrawWithContent { drawContent() }
        val scroll = LyricScroll(line, endMs, runs)
        val edge = minOf((if (miniScale != null) 22.dp else 14.dp).toPx(), size.width / 4f)
        // 迷你歌词滑出约半个字符就要柔化断边，不能等整段渐变移出后才遮住残字。
        val fadeRate = if (miniScale != null) (edge / 6.dp.toPx()).coerceAtLeast(1f) else 1f
        val left = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, edge)
        val right = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - edge, size.width)
        onDrawWithContent {
            val center = centerFraction?.value ?: 0f
            val zoom = miniScale?.invoke() ?: 1f
            // 沉浸交接放大时，原本能放下的整句不要从中间撑出边界。
            val factor = if (zoom > 1f && width <= size.width) minOf(zoom, size.width / width.coerceAtLeast(1f)) else zoom
            val inset = size.width * (1f - (miniWidth?.invoke() ?: 1f)) / 2f
            val viewport = size.width * (factor + (1f - factor) * center).coerceAtMost(1f) - 2f * inset
            val extra = width * factor - viewport
            // 原行内已经居中的字形，横移时以实际句首为起点，避免在刚溢出时突然偏向一侧。
            val alignment = when {
                width >= size.width -> 0.5f
                glyphLeft > 0f -> 1f - center / 2f
                else -> center / 2f
            }
            val origin = (size.width - width).coerceAtLeast(0f) * alignment
            val hiddenLeft = if (extra > 0f) {
                val offset = scroll.offset(scrollTime, viewport / factor, extra / factor) * factor
                if (layoutDirection == LayoutDirection.Rtl) extra - offset else offset
            } else extra * alignment
            withTransform({
                clipRect(left = inset, right = inset + viewport)
                translate(left = inset - hiddenLeft - origin * factor)
                scale(factor, factor, pivot = Offset(0f, size.height / 2f))
            }) { this@onDrawWithContent.drawContent() }
            // 仅遮住仍有字在视口外的一端，完整显示时保留首尾字形。
            if (extra <= 0f) return@onDrawWithContent
            if (hiddenLeft > 0f) translate(left = inset + minOf(0f, hiddenLeft * fadeRate - edge)) {
                drawRect(left, blendMode = BlendMode.DstIn)
            }
            val hiddenRight = extra - hiddenLeft
            if (hiddenRight > 0f) translate(left = inset + viewport - size.width + maxOf(0f, edge - hiddenRight * fadeRate)) {
                drawRect(right, blendMode = BlendMode.DstIn)
            }
        }
    }.then(content)
}

/** 模拟时间只用于高亮，微浮起需要覆盖整行的原始逐字时间。 */
internal val LyricLine.supportsWordLift: Boolean
    get() = words.isNotEmpty() && words.sumOf { it.text.length } == text.length

/** 文字仍由 Text 提供测量及无障碍语义；逐词高亮仅重绘，不每帧布局/重组。 */
@Composable
internal fun TimedLyricText(
    line: LyricLine,
    position: State<Long>,
    active: Boolean,
    color: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    mutedColor: Color? = null,
    inactiveAlpha: Float = 0.36f,
    scrollEndMs: Long? = null,
    centerFraction: State<Float>? = null,
    miniScale: (() -> Float)? = null,
    miniWidth: (() -> Float)? = null,
    liftEnabled: Boolean = false,
) {
    val eInk = MeloraAppearance.isEInk
    var layout by remember(line.text, style) { mutableStateOf<TextLayoutResult?>(null) }
    val runs = remember(eInk, line, layout) { if (eInk) emptyList() else layout?.let { wordRuns(line, it) }.orEmpty() }
    val wordLiftEnabled = liftEnabled && runs.isNotEmpty() && line.supportsWordLift
    val liftInProgress = remember(wordLiftEnabled, line, position) {
        if (wordLiftEnabled) {
            val end = line.words.maxOf { it.endMs } + LYRIC_WORD_LIFT_SETTLE_MS
            derivedStateOf(structuralEqualityPolicy()) { position.value in line.startMs until end }
        } else null
    }
    val alignment = if (centerFraction != null) Modifier.drawWithContent {
        // 仅移动字形，保持整行点击区域和无障碍边界。
        val text = layout
        val shift = if (text != null && text.lineCount > 0) {
            val left = text.getLineLeft(0)
            val width = text.getLineRight(0) - left
            if (width < size.width) ((size.width - width) * 0.5f - left) * centerFraction.value else 0f
        } else 0f
        translate(left = shift) { this@drawWithContent.drawContent() }
    } else Modifier
    Text(
        text = line.text,
        style = style,
        color = when {
            eInk -> if (active) color else color.copy(alpha = EInkContextAlpha)
            active && line.displayWords.isEmpty() -> color
            mutedColor != null -> mutedColor
            else -> color.copy(alpha = if (active) 0.4f else inactiveAlpha)
        },
        maxLines = maxLines,
        overflow = if (scrollEndMs != null && !eInk) TextOverflow.Clip else TextOverflow.Ellipsis,
        onTextLayout = { if (!eInk || centerFraction != null) layout = it },
        modifier = modifier
            .then(if (scrollEndMs != null && !eInk)
                Modifier.followLyric(line, scrollEndMs, position, runs, miniScale, centerFraction, miniWidth, layout) else Modifier)
            .then(alignment)
            .then(if (eInk) Modifier else Modifier.drawWithContent {
                val currentLayout = layout
                if (liftInProgress?.value == true && currentLayout != null) {
                    val baseMuted = mutedColor ?: color.copy(alpha = if (active) 0.4f else inactiveAlpha)
                    val maxLiftPx = (style.fontSize.value * 0.10f).coerceIn(1.6f, 3.0f).dp.toPx()
                    drawTimedWords(currentLayout, runs, position.value, if (active) color else baseMuted,
                        mutedColor = baseMuted, maxLiftPx = maxLiftPx)
                } else {
                    drawContent()
                    if (active && runs.isNotEmpty()) currentLayout?.let { drawTimedWords(it, runs, position.value, color) }
                }
            }),
    )
}

private const val LYRIC_WORD_LIFT_SETTLE_MS = 420L

/** 长词可停留在最高点，短词从实际达到的高度开始回落。 */
internal fun lyricWordLift(word: LyricWord, positionMs: Long): Float {
    val durationMs = word.endMs - word.startMs
    if (durationMs <= 0L || positionMs <= word.startMs) return 0f
    val riseMs = durationMs.coerceIn(100L, 240L)
    val riseT = ((minOf(positionMs, word.endMs) - word.startMs).toFloat() / riseMs).coerceAtMost(1f)
    val remaining = 1f - riseT
    val height = 1f - remaining * remaining * remaining
    if (positionMs <= word.endMs) return height
    val settleT = ((positionMs - word.endMs).toFloat() / LYRIC_WORD_LIFT_SETTLE_MS).coerceAtMost(1f)
    val smooth = settleT * settleT * (3f - 2f * settleT)
    return height * (1f - smooth)
}

/** 单色只在字形内填充；透明端保持同一 RGB，避免黑色透明端混出脏边。 */
internal fun DrawScope.drawTimedWords(
    text: TextLayoutResult,
    runs: List<Pair<LyricWord, List<GlyphRun>>>,
    time: Long,
    color: Color,
    mutedColor: Color = Color.Unspecified,
    maxLiftPx: Float = 0f,
) {
    fun drawGradient(rect: Rect, rtl: Boolean, filled: Float) {
        val edge = if (rtl) rect.right - filled else rect.left + filled
        val feather = minOf(8.dp.toPx(), rect.width * 0.2f)
        val brush = if (rtl) Brush.horizontalGradient(listOf(color.copy(alpha = 0f), color), edge - feather, edge)
            else Brush.horizontalGradient(listOf(color, color.copy(alpha = 0f)), edge, edge + feather)
        clipRect(rect.left, rect.top, rect.right, rect.bottom) { drawText(text, brush = brush, alpha = 1f) }
    }
    val lifted = maxLiftPx > 0f && mutedColor != Color.Unspecified
    var pending: GlyphRun? = null
    var left = 0f
    var right = 0f
    var pendingColor = color
    var pendingY = 0f

    fun flush() {
        val span = pending ?: return
        val rect = span.bounds
        if (lifted) {
            translate(top = pendingY) {
                clipRect(left, rect.top, right, rect.bottom) { drawText(text, color = pendingColor) }
            }
        } else {
            drawGradient(Rect(left, rect.top, right, rect.bottom), span.rtl, right - left)
        }
        pending = null
    }

    for ((word, segments) in runs) {
        val progress = if (lifted && color == mutedColor) 0f else lyricWordProgress(word, time)
        if (progress == 0f && !lifted) continue
        val y = if (lifted) -maxLiftPx * lyricWordLift(word, time) else 0f
        var remaining = segments.sumOf { it.bounds.width.toDouble() }.toFloat() * progress
        for (segment in segments) {
            val rect = segment.bounds
            val filled = remaining.coerceIn(0f, rect.width)
            remaining -= rect.width
            if (filled == 0f && !lifted) continue
            if (filled > 0f && filled < rect.width) {
                flush()
                translate(top = y) {
                    if (lifted) clipRect(rect.left, rect.top, rect.right, rect.bottom) { drawText(text, color = mutedColor) }
                    drawGradient(rect, segment.rtl, filled)
                }
                continue
            }

            // 仅合并同色、同位移且严密相接的字形，换行、方向切换和重叠连字保留原绘制顺序。
            val ink = if (filled == 0f) mutedColor else color
            val previous = pending?.bounds
            if (previous != null && pendingColor == ink && pendingY == y && pending?.rtl == segment.rtl &&
                previous.top == rect.top && previous.bottom == rect.bottom &&
                (right == rect.left || rect.right == left)) {
                left = minOf(left, rect.left)
                right = maxOf(right, rect.right)
            } else {
                flush()
                pending = segment
                left = rect.left
                right = rect.right
                pendingColor = ink
                pendingY = y
            }
        }
    }
    flush()
}

internal data class GlyphRun(val bounds: Rect, val rtl: Boolean)

/** 按布局中的视觉行及方向合并字形框，保持换行、连字和 RTL 方向；仅布局变化时计算。 */
internal fun wordRuns(line: LyricLine, layout: TextLayoutResult): List<Pair<LyricWord, List<GlyphRun>>> {
    var offset = 0
    return line.displayWords.map { word ->
        val start = offset
        offset += word.text.length
        val segments = mutableListOf<GlyphRun>()
        var visualLine = -1
        for (index in start until offset.coerceAtMost(line.text.length)) {
            if (line.text[index].isLowSurrogate()) continue
            val row = layout.getLineForOffset(index)
            if (row >= layout.lineCount || index >= layout.getLineEnd(row, visibleEnd = true)) continue
            val box = layout.getBoundingBox(index)
            if (box.width <= 0f) continue
            val rtl = layout.getBidiRunDirection(index) == ResolvedTextDirection.Rtl
            val previous = segments.lastOrNull()
            if (previous != null && row == visualLine && previous.rtl == rtl) {
                segments[segments.lastIndex] = GlyphRun(Rect(
                    minOf(previous.bounds.left, box.left), minOf(previous.bounds.top, box.top),
                    maxOf(previous.bounds.right, box.right), maxOf(previous.bounds.bottom, box.bottom),
                ), rtl)
            } else segments.add(GlyphRun(box, rtl))
            visualLine = row
        }
        word to segments
    }
}

private const val IMMERSIVE_LYRICS_FONT_SIZE_SP = 30f
private const val IMMERSIVE_LYRICS_LINE_HEIGHT_MULTIPLIER = 1.22f
private const val IMMERSIVE_LYRICS_SPACING_MULTIPLIER = 0.44f
internal const val ORDINARY_LYRICS_FOCUS_FRACTION = 0.42f
private const val INTERLUDE_MIN_DURATION_MS = 4_000L
private const val EInkContextAlpha = 0.66f

internal data class LyricInterlude(
    val anchorIndex: Int,
    val beforeFirst: Boolean,
    val startMs: Long,
    val endMs: Long,
)

internal data class InterludeDotVisual(val alpha: Float, val scale: Float)

private val EInkInterludeDots = List(3) { InterludeDotVisual(alpha = EInkContextAlpha, scale = 1f) }

internal fun lyricInterludeForFrame(lines: List<LyricLine>, frame: LyricFrame): LyricInterlude? {
    if (lines.isEmpty()) return null
    if (frame.focusIndex < 0 && frame.activeIndices.isEmpty() && lines[0].startMs >= INTERLUDE_MIN_DURATION_MS) {
        return LyricInterlude(anchorIndex = 0, beforeFirst = true, startMs = 0L, endMs = lines[0].startMs)
    }
    if (frame.focusIndex !in 0 until lines.lastIndex) return null
    val nextStart = lines[frame.focusIndex + 1].startMs
    if (frame.activeIndices.isEmpty()) {
        val gapStart = (maxOf(0, frame.focusIndex - 4)..frame.focusIndex).mapNotNull { lines[it].endMs }.maxOrNull()
        if (gapStart != null && nextStart - gapStart >= INTERLUDE_MIN_DURATION_MS) {
            return LyricInterlude(anchorIndex = frame.focusIndex, beforeFirst = false, startMs = gapStart, endMs = nextStart)
        }
    }
    val current = lines[frame.focusIndex]
    if (current.endMs == null && nextStart - current.startMs >= PLAIN_LRC_INTERLUDE_MIN_SPAN_MS) {
        return LyricInterlude(
            anchorIndex = frame.focusIndex,
            beforeFirst = false,
            startMs = current.startMs + PLAIN_LRC_INTERLUDE_LEAD_MS,
            endMs = nextStart,
        )
    }
    return null
}

internal fun interludeDotVisuals(
    interlude: LyricInterlude,
    positionMs: Long,
    motionEnabled: Boolean,
    eInk: Boolean = false,
): List<InterludeDotVisual>? {
    val duration = interlude.endMs - interlude.startMs
    if (duration <= 0L || positionMs !in interlude.startMs until interlude.endMs) return null
    if (eInk) return EInkInterludeDots
    val elapsed = positionMs - interlude.startMs
    val remaining = interlude.endMs - positionMs
    val fadeMs = minOf(360f, duration * 0.25f)
    val envelope = if (motionEnabled) minOf(elapsed / fadeMs, remaining / fadeMs).coerceIn(0f, 1f) else 1f
    val progress = (elapsed.toFloat() / duration).coerceIn(0f, 1f)
    val exitScale = if (motionEnabled && remaining < fadeMs) 0.72f + 0.28f * (remaining / fadeMs) else 1f
    return List(3) { index ->
        val segProgress = ((progress - index / 3f) * 3f).coerceIn(0f, 1f)
        val wave = if (motionEnabled) kotlin.math.sin((elapsed / 1_600.0) * 2.0 * Math.PI - index * 0.75).toFloat() else 0f
        val activeBoost = if (segProgress > 0f && segProgress < 1f) 1f else 0.45f
        val alpha = ((0.22f + 0.64f * segProgress + 0.08f * wave * activeBoost) * envelope).coerceIn(0f, 1f)
        val scale = (0.86f + 0.16f * segProgress + 0.10f * wave * activeBoost) * exitScale
        InterludeDotVisual(alpha = alpha, scale = scale)
    }
}

/**
 * 统一歌词视口上下缓冲，主歌词页和沉浸页共用同一离屏 alpha mask。
 * 调用方只需把它放在视口尺寸 modifier 之后；不要再叠加另一层 DstIn mask。
 */
@Composable
internal fun Modifier.lyricViewportFade(edgeFraction: Float = 0.12f): Modifier =
    if (MeloraAppearance.isEInk) this
    else graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val fade = edgeFraction.coerceIn(0f, 0.45f)
            val brush = Brush.verticalGradient(
                0f to Color.Transparent,
                fade to Color.Black,
                (1f - fade) to Color.Black,
                1f to Color.Transparent,
            )
            onDrawWithContent {
                drawContent()
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
        }

private fun immersiveLyricsScale(distance: Int): Float = when (distance) {
    0 -> 1f
    1 -> 0.82f
    else -> 0.72f
}

private fun immersiveLyricsAlpha(distance: Int): Float = when (distance) {
    0 -> 1f
    1 -> 0.76f
    else -> 0.50f
}

internal fun ordinaryLyricsAlpha(distance: Int, past: Boolean): Float = when (distance) {
    0 -> 1f
    1 -> if (past) 0.31f else 0.38f
    2 -> if (past) 0.23f else 0.29f
    else -> if (past) 0.18f else 0.23f
}

internal fun lyricsBlurRadiusDp(distance: Int, immersive: Boolean): Float = when (distance) {
    0 -> 0f
    1 -> if (immersive) 1.4f else 1.3f
    else -> if (immersive) 5f else 3.25f
}

@Composable
private fun visibleLyricInterlude(
    interlude: LyricInterlude?,
    position: State<Long>,
    eInk: Boolean,
): LyricInterlude? {
    if (!eInk || interlude == null) return interlude
    return remember(interlude, position) {
        derivedStateOf(structuralEqualityPolicy()) {
            interlude.takeIf { position.value in it.startMs until it.endMs }
        }
    }.value
}

internal data class LyricViewportItemMetrics(val index: Int, val offset: Int, val size: Int)

/** 返回最贴近焦点线（offset = 0）的可见歌词索引；空列表返回 null。 */
internal fun browseFocusedLyricIndex(items: List<LyricViewportItemMetrics>): Int? =
    items.minByOrNull { kotlin.math.abs(it.offset + it.size / 2) }?.index

// 句子过渡与逐字进度使用同一实际时间，关闭动效时跳到目标值。
@Composable
private fun lyricAnimatedFloat(target: Float, animate: Boolean, spec: AnimationSpec<Float>): State<Float> {
    val value = remember { Animatable(target) }
    LaunchedEffect(value, target, animate, spec) {
        if (value.value == target) return@LaunchedEffect
        if (animate) withContext(MusicMotionScale) { value.animateTo(target, spec) }
        else value.snapTo(target)
    }
    return value.asState()
}

/** 全屏与封面 mini 共用同一列表和行渲染。mini 固定视口、不接受拖动，只响应点击进入全屏。 */
@Composable
internal fun LyricsViewport(
    lines: List<LyricLine>,
    position: State<Long>,
    config: LyricsUiConfig,
    modifier: Modifier = Modifier,
    mini: Boolean = false,
    centered: Boolean = false,
    onLineClick: ((LyricLine) -> Unit)?,
    frameState: State<LyricFrame> = rememberLyricFrame(lines, position),
    motionEnabled: Boolean = true,
    immersive: Boolean = false,
    onPlayLine: ((LyricLine) -> Unit)? = null,
    onTogglePlayback: (() -> Unit)? = null,
    previewProgress: Float = 0f,
    miniCoverRoundness: State<Float>? = null,
) {
    val frame by frameState
    val density = LocalDensity.current
    val baseStyle = LocalTextStyle.current
    // 歌词与标题、控件使用同一封面墨水；弱化只调透明度，不叠加中性灰。
    val ink = FullPlayerTextPrimary
    val eInk = MeloraAppearance.isEInk
    val animate = rememberPlayerMotionScale() > 0f && motionEnabled && !eInk
    val seekable = !mini && onPlayLine != null
    val immersiveMode = immersive && !mini
    val forceCenter = immersive || centered || config.isCentered
    val morphing = previewProgress > 0f && previewProgress < 1f
    // 在沉浸正文切换前展开至整宽，避免换行时两侧再跳一次。
    val taper = (1f - previewProgress / 0.35f).coerceIn(0f, 1f)
    // 预览先向中线靠拢，交接时与沉浸正文保持同一视觉字号。
    val miniCenter = animateFloatAsState(if (centered || config.isCentered) 1f else 0f,
        if (mini && animate) PlayerCoverMorphSpec else snap(), label = "miniLyricAlignment")
    val centerFraction = if (morphing && mini) rememberUpdatedState(maxOf(miniCenter.value, previewProgress * 2f))
        else miniCenter
    val alignment = if (forceCenter) Alignment.CenterHorizontally else Alignment.Start
    val fontSize = when {
        mini -> config.fontSizeSp.coerceIn(12f, 26f)
        immersive -> IMMERSIVE_LYRICS_FONT_SIZE_SP
        else -> config.fontSizeSp
    }
    val textScale = if (morphing) {
        val start = config.fontSizeSp
        (start + (IMMERSIVE_LYRICS_FONT_SIZE_SP - start) * previewProgress * previewProgress) / fontSize
    } else 1f
    val lineHeightMultiplier = if (immersiveMode) IMMERSIVE_LYRICS_LINE_HEIGHT_MULTIPLIER else 1.3f
    val miniLineHeight = maxOf(24f, fontSize * 1.5f).sp
    val style = baseStyle.copy(fontSize = fontSize.sp, lineHeight = if (mini) miniLineHeight else (fontSize * lineHeightMultiplier).sp,
        fontWeight = when {
            immersive && !mini -> FontWeight.Bold
            config.isBold -> FontWeight.Bold
            else -> FontWeight.Medium
        },
        lineBreak = if (mini) LineBreak.Simple else LineBreak.Heading,
        textAlign = if (forceCenter && !mini) TextAlign.Center else TextAlign.Start)
    val subStyle = baseStyle.copy(fontSize = (fontSize * 0.68f).sp, lineHeight = (fontSize * 0.95f).sp, textAlign = style.textAlign)
    val measurer = rememberTextMeasurer(cacheSize = 32)
    BoxWithConstraints(modifier.clipToBounds()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val index = frame.focusIndex.coerceAtLeast(0)
        val focusedLine = lines.getOrNull(index)
        // 只有长句或附带译文的当前行需要重新分行，与沉浸实际使用的平衡换行保持一致，在交接点柔和淡出淡入。
        val handoffDistance = kotlin.math.abs(2f * previewProgress - 1f)
        val reflows = morphing && focusedLine != null && handoffDistance < 0.4f && remember(focusedLine, width, baseStyle, measurer) {
            focusedLine.translation != null || focusedLine.romanization != null || measurer.measure(
                focusedLine.text,
                baseStyle.copy(
                    fontSize = IMMERSIVE_LYRICS_FONT_SIZE_SP.sp,
                    fontWeight = FontWeight.Bold,
                    lineBreak = LineBreak.Heading,
                ),
                constraints = Constraints(maxWidth = width),
            ).lineCount > 1
        }
        val offset = when {
            focusedLine == null -> 0
            mini -> with(density) { miniLineHeight.roundToPx() / 2 }
            else -> remember(focusedLine, width, style, subStyle, density, measurer) {
                val bounds = Constraints(maxWidth = width)
                val main = measurer.measure(focusedLine.text, style, constraints = bounds).size.height
                val subtitles = listOfNotNull(focusedLine.translation, focusedLine.romanization).sumOf {
                    measurer.measure(it, subStyle, constraints = bounds).size.height + with(density) { 3.dp.roundToPx() }
                }
                (main + subtitles) / 2
            }
        }
        // 单行预览与多行正文的行高不同，第一帧就用新排版定位到同一句。
        val list = key(mini) { rememberLazyListState(index, offset) }
        var followedIndex by remember(list) { mutableIntStateOf(index) }
        var browsing by remember(list) { mutableStateOf(false) }
        var showBrowseGuide by remember(list) { mutableStateOf(false) }
        var touching by remember(list) { mutableStateOf(false) }
        var tapEligible by remember(list) { mutableStateOf(true) }
        LaunchedEffect(browsing, touching) {
            if (browsing && !touching) snapshotFlow { list.isScrollInProgress }.distinctUntilChanged().collectLatest { moving ->
                if (!moving) {
                    delay(3_000)
                    browsing = false
                    showBrowseGuide = false
                }
            }
        }
        LaunchedEffect(seekable) {
            if (!seekable) showBrowseGuide = false
        }
        LaunchedEffect(list, index, browsing, touching, offset, animate, focusedLine != null) {
            if (browsing || touching || focusedLine == null) {
                followedIndex = -1
                return@LaunchedEffect
            }
            val followWithMotion = animate && followedIndex != index
            followedIndex = index
            if (!followWithMotion) {
                list.requestScrollToItem(index, offset)
                return@LaunchedEffect
            }
            withContext(MusicMotionScale) {
                val target = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                if (target != null) {
                    list.animateScrollBy((target.offset + offset).toFloat(), spring(dampingRatio = 0.86f, stiffness = 160f))
                } else {
                    list.animateScrollToItem(index, offset)
                }
            }
        }
        val viewConfiguration = LocalViewConfiguration.current
        val tapSlop = viewConfiguration.touchSlop
        val verticalViewConfiguration = rememberPlayerVerticalViewConfiguration()
        val focusFraction = if (!mini && !immersiveMode) ORDINARY_LYRICS_FOCUS_FRACTION else 0.5f
        val browseIndex by remember(list, seekable) {
            derivedStateOf {
                if (!showBrowseGuide || !seekable) null
                else browseFocusedLyricIndex(
                    list.layoutInfo.visibleItemsInfo.map {
                        LyricViewportItemMetrics(it.index, it.offset, it.size)
                    },
                )
            }
        }
        val browseLine = browseIndex?.let(lines::getOrNull)
        val showGuide = browseLine != null
        val displayedLine by rememberUpdatedState(browseLine)
        val playLine by rememberUpdatedState(onPlayLine)
        var guideBounds by remember(list) { mutableStateOf(Rect.Zero) }
        fun playFrom(line: LyricLine) {
            playLine?.invoke(line)
            browsing = false
            showBrowseGuide = false
        }
        val focusYPx = (height * focusFraction).roundToInt()
        val enter = if (animate) fadeIn(tween(150)) else EnterTransition.None
        val exit = if (animate) fadeOut(tween(220)) else ExitTransition.None
        val rowSpacingDp = when {
            mini -> 3.dp
            immersiveMode -> (fontSize * IMMERSIVE_LYRICS_SPACING_MULTIPLIER).dp
            else -> maxOf(14f, fontSize * 0.66f).dp
        }
        val interlude = visibleLyricInterlude(
            remember(lines, frame, mini) { if (mini) null else lyricInterludeForFrame(lines, frame) },
            position,
            eInk,
        )
        if (seekable && height > 0) {
            AnimatedVisibility(
                visible = showGuide,
                enter = enter,
                exit = exit,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 68.dp)
                    .offset { IntOffset(0, focusYPx.coerceIn(0, (height - 1).coerceAtLeast(0))) },
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(if (eInk) 0.8.dp else 0.6.dp)
                        .then(
                            if (eInk) Modifier.background(Color.Black.copy(alpha = 0.20f))
                            else Modifier.background(
                                Brush.horizontalGradient(
                                    0f to Color.Transparent,
                                    0.10f to ink.copy(alpha = 0.14f),
                                    0.85f to ink.copy(alpha = 0.14f),
                                    1f to Color.Transparent,
                                ),
                            ),
                        ),
                )
            }
        }
        CompositionLocalProvider(LocalViewConfiguration provides verticalViewConfiguration) {
            LazyColumn(
                state = list,
                userScrollEnabled = !mini,
                contentPadding = PaddingValues(
                    top = with(density) { (height * focusFraction).toDp() },
                    bottom = with(density) { (height * (1f - focusFraction)).toDp() },
                ),
                verticalArrangement = Arrangement.spacedBy(rowSpacingDp),
                modifier = Modifier.fillMaxSize().pointerInput(list, mini, seekable, tapSlop) {
                    if (mini) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // 时间按钮与歌词共用列表触摸路径；按下即锁定该句，列表自身负责停止惯性。
                        val pressedLine = displayedLine?.takeIf { guideBounds.contains(down.position) }
                        tapEligible = pressedLine == null && !list.isScrollInProgress
                        var moved = false
                        touching = true
                        browsing = true
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                // 一旦越过点击容差，本次触摸即使折返也不能跳播；不消费事件，以保留惯性与父层切页。
                                val change = event.changes.first()
                                val delta = change.position - down.position
                                if (event.changes.size != 1 || change.id != down.id || delta.getDistance() > tapSlop) {
                                    moved = true
                                    tapEligible = false
                                    if (seekable && kotlin.math.abs(delta.y) > maxOf(tapSlop, kotlin.math.abs(delta.x))) {
                                        showBrowseGuide = true
                                    }
                                }
                                if (pressedLine != null && !moved && !change.pressed && !change.isConsumed) {
                                    change.consume()
                                    playFrom(pressedLine)
                                }
                                // 行点击在 Main 阶段执行，必须等 Final 后才能释放本次触摸资格。
                                awaitPointerEvent(PointerEventPass.Final)
                            } while (event.changes.any { it.pressed })
                        } finally {
                            touching = false
                            tapEligible = true
                        }
                    }
                },
            ) {
                itemsIndexed(lines, key = { index, _ -> index }) { index, line ->
                    CompositionLocalProvider(LocalViewConfiguration provides viewConfiguration) {
                        val active = index in frame.activeIndices
                        // 间奏保留已唱句的阅读焦点，不改变真实演唱区间或逐字时间。
                        val emphasized = active || (frame.activeIndices.isEmpty() && index == frame.focusIndex)
                        val browseFocused = showBrowseGuide && browseIndex == index
                        val distance = kotlin.math.abs(index - frame.focusIndex)
                        val immersiveRow = immersiveMode
                        // 对唱/背景声部可能同时在演唱，正在唱的行都应清晰，不能只照亮焦点索引。
                        val depthDistance = if (emphasized) 0 else distance
                        val scale = lyricAnimatedFloat(
                            if (immersiveRow) immersiveLyricsScale(depthDistance)
                            else if (mini) when (distance) { 0 -> 1f; 1 -> 0.82f; else -> 0.75f }
                            else if (emphasized) 1f else 0.88f,
                            animate, spring(dampingRatio = 0.9f, stiffness = 300f),
                        )
                        val depthEnabled = !eInk && !mini && (immersiveRow || config.isBlurEnabled)
                        val blurRadius = lyricAnimatedFloat(
                            if (depthEnabled && !browseFocused) lyricsBlurRadiusDp(depthDistance, immersiveRow) else 0f,
                            animate, tween(180),
                        )
                        val depthAlpha = lyricAnimatedFloat(
                            when {
                                mini || eInk -> 1f
                                browseFocused -> 0.94f
                                immersiveRow -> immersiveLyricsAlpha(depthDistance)
                                else -> ordinaryLyricsAlpha(depthDistance, index < frame.focusIndex)
                            },
                            animate, tween(200),
                        )
                        val muted = ink.copy(
                            alpha = when {
                                emphasized -> 0.42f
                                immersiveRow -> 0.48f
                                else -> 1f
                            },
                        )
                        val rowInterlude = interlude?.takeIf { it.anchorIndex == index }
                        val zoom = if (mini && reflows) minOf(textScale, 1.10f) else textScale
                        val rowScale = { scale.value * zoom }
                        val miniScale = if (mini && animate) rowScale else null
                        val miniWidth: (() -> Float)? = if (miniScale != null && miniCoverRoundness != null) {
                            val fraction = lyricAnimatedFloat(
                                when (distance) { 0 -> 0.92f; 1 -> 0.80f; else -> OuterMiniWidth },
                                animate, spring(dampingRatio = 0.9f, stiffness = 300f),
                            )
                            val widthForCover = { 1f - (1f - fraction.value) * miniCoverRoundness.value * taper }
                            widthForCover
                        } else null
                        Column(Modifier.fillMaxWidth().then(
                            if (rowInterlude != null) Modifier.drawWithContent {
                                drawContent()
                                val spacingPx = rowSpacingDp.toPx()
                                val centerY = if (rowInterlude.beforeFirst) -spacingPx * 0.65f else size.height + spacingPx * 0.5f
                                drawInterludeDots(
                                    interlude = rowInterlude,
                                    positionMs = if (eInk) rowInterlude.startMs else position.value,
                                    motionEnabled = animate,
                                    ink = ink,
                                    centered = alignment == Alignment.CenterHorizontally,
                                    baseRadiusDp = if (immersiveRow) 3.5f else 3.2f,
                                    centerY = centerY,
                                    eInk = eInk,
                                )
                            } else Modifier
                        ).clickable(
                            enabled = onLineClick != null,
                            interactionSource = null,
                            indication = if (mini) LocalIndication.current else null,
                        ) {
                            if (mini) {
                                onLineClick?.invoke(line)
                            } else if (tapEligible) {
                                if (seekable && !showBrowseGuide && index == frame.focusIndex && onTogglePlayback != null) {
                                    onTogglePlayback()
                                } else {
                                    onLineClick?.invoke(line)
                                }
                                browsing = false
                                showBrowseGuide = false
                            }
                        }, horizontalAlignment = alignment) {
                            Column(Modifier.fillMaxWidth()
                                .graphicsLayer {
                                    alpha = if (eInk) 1f else (if (line.isBackground) 0.78f else 1f) * depthAlpha.value
                                    if (distance != 0) alpha *= handoffDistance
                                    else if (reflows) alpha *= ((handoffDistance - 0.04f) / 0.36f).coerceIn(0f, 1f)
                                    scaleX = if (miniScale == null) rowScale() else 1f
                                    scaleY = scaleX
                                    val originX = when {
                                        mini -> centerFraction.value * 0.5f
                                        alignment == Alignment.CenterHorizontally -> 0.5f
                                        else -> 0f
                                    }
                                    transformOrigin = TransformOrigin(originX, 0.5f)
                                    val radiusPx = blurRadius.value * density.density
                                    renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radiusPx > 0f)
                                        BlurEffect(radiusX = radiusPx, radiusY = radiusPx) else null
                                }) {
                                TimedLyricText(line, position, emphasized, ink, style,
                                    modifier = if (mini) Modifier.fillMaxWidth().height(with(density) { miniLineHeight.toDp() }) else Modifier.fillMaxWidth(),
                                    maxLines = if (mini) 1 else Int.MAX_VALUE,
                                    mutedColor = if (mini) null else muted,
                                    // 换句后保留原排版，已经唱完的行随纵向滚动从句尾离场。
                                    scrollEndMs = if (miniScale != null)
                                        line.scrollEndMs(nextLeadStart(lines, index)) else null,
                                    centerFraction = if (mini) centerFraction else null,
                                    miniScale = miniScale,
                                    miniWidth = miniWidth,
                                    inactiveAlpha = if (distance == 1) 0.47f else 0.27f,
                                    liftEnabled = !mini && animate && config.isWordLiftEnabled)
                                if (!mini) for (text in listOfNotNull(line.translation, line.romanization)) Text(
                                    text, style = subStyle,
                                    color = ink.copy(alpha = when {
                                        emphasized -> 0.72f
                                        eInk -> EInkContextAlpha
                                        immersiveRow -> 0.48f
                                        else -> 0.80f
                                    }),
                                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (seekable && height > 0) {
            val guideHeight = 48.dp
            val guideHeightPx = with(density) { guideHeight.roundToPx() }
            val guideTopPx = (focusYPx - guideHeightPx / 2).coerceIn(0, (height - guideHeightPx).coerceAtLeast(0))
            AnimatedVisibility(
                visible = showGuide,
                enter = enter,
                exit = exit,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, guideTopPx) }
                    .onGloballyPositioned { guideBounds = it.boundsInParent() },
            ) {
                val line = browseLine ?: return@AnimatedVisibility
                val timeText = formatClock(line.startMs)
                Row(
                    modifier = Modifier
                        .height(guideHeight).widthIn(min = 48.dp)
                        .onKeyEvent { event ->
                            when (event.key) {
                                Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                                    if (event.type == KeyEventType.KeyUp) playFrom(line)
                                    true
                                }
                                else -> false
                            }
                        }
                        .focusable()
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "从 $timeText 播放"
                            onClick { playFrom(line); true }
                        }
                        .testTag("lyric-browse-play"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                ) {
                    Text(
                        text = timeText,
                        color = if (eInk) Color.Black else ink.copy(alpha = 0.62f),
                        fontSize = 11.sp,
                        lineHeight = 11.sp,
                        fontWeight = FontWeight.Medium,
                        style = baseStyle.copy(
                            fontFeatureSettings = "tnum",
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                            lineHeightStyle = LineHeightStyle(
                                alignment = LineHeightStyle.Alignment.Center,
                                trim = LineHeightStyle.Trim.Both,
                            ),
                        ),
                        maxLines = 1,
                        modifier = Modifier.testTag("lyric-browse-time"),
                    )
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = if (eInk) Color.Black else ink.copy(alpha = 0.88f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawInterludeDots(
    interlude: LyricInterlude,
    positionMs: Long,
    motionEnabled: Boolean,
    ink: Color,
    centered: Boolean,
    baseRadiusDp: Float,
    centerY: Float,
    eInk: Boolean = false,
) {
    val dots = interludeDotVisuals(interlude, positionMs, motionEnabled, eInk) ?: return
    val baseRadius = baseRadiusDp.dp.toPx()
    val step = baseRadius * 3.5f
    val startX = if (centered) size.width * 0.5f - step else baseRadius + 1.dp.toPx()
    dots.forEachIndexed { dotIndex, dot ->
        drawCircle(
            color = ink.copy(alpha = dot.alpha),
            radius = baseRadius * dot.scale,
            center = Offset(startX + dotIndex * step, centerY),
        )
    }
}

internal fun stageHeroFontSizeSp(textLength: Int, widthDp: Float): Float = when {
    widthDp >= 960f && textLength <= 10 -> 54f
    widthDp >= 960f && textLength <= 18 -> 46f
    widthDp >= 960f -> 38f
    textLength <= 10 && widthDp >= 700f -> 44f
    textLength <= 18 -> 38f
    else -> 32f
}

internal fun eInkStageHeroFontSizeSp(textLength: Int, widthDp: Float, heightDp: Float): Float = when {
    widthDp >= 960f && heightDp >= 520f && textLength <= 10 -> 48f
    widthDp >= 960f && heightDp >= 520f && textLength <= 18 -> 40f
    widthDp >= 960f && heightDp >= 520f -> 34f
    heightDp < 420f && textLength <= 10 -> 36f
    heightDp < 420f && textLength <= 18 -> 30f
    heightDp < 420f -> 25f
    widthDp >= 700f && textLength <= 10 -> 42f
    textLength <= 18 -> 34f
    else -> 28f
}

internal fun stageLineProgress(lines: List<LyricLine>, index: Int, positionMs: Long, durationMs: Long): Float {
    val line = lines.getOrNull(index) ?: return 0f
    val endMs = line.endMs
        ?: lines.getOrNull(index + 1)?.startMs
        ?: durationMs.takeIf { it > line.startMs }
        ?: (line.startMs + 4_000L)
    val span = (endMs - line.startMs).coerceAtLeast(1L)
    return ((positionMs - line.startMs).toFloat() / span).coerceIn(0f, 1f)
}

private fun Modifier.horizontalWingFade(leftEdge: Boolean): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val brush = Brush.horizontalGradient(
                if (leftEdge) listOf(Color.Black, Color.Black, Color.Transparent)
                else listOf(Color.Transparent, Color.Black, Color.Black),
            )
            onDrawWithContent {
                drawContent()
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
        }

private fun DrawScope.drawStageStardust(
    progress: Float,
    positionMs: Long,
    ink: Color,
    isDark: Boolean,
    fadeAlpha: Float,
) {
    if (fadeAlpha <= 0f) return
    val count = 15
    for (i in 0 until count) {
        val u = (i + 0.5f) / count
        val x = size.width * (0.18f + 0.64f * u)
        val archY = size.height * (0.86f - 0.64f * kotlin.math.sin(Math.PI * u).toFloat())
        val proximity = (1f - kotlin.math.abs(u - progress) / 0.28f).coerceIn(0f, 1f)
        val twinkle = 0.55f + 0.45f * kotlin.math.sin((positionMs / 520.0) + i * 1.45).toFloat()
        val baseAlpha = if (isDark) (0.06f + 0.58f * proximity) else (0.04f + 0.28f * proximity)
        val alpha = (baseAlpha * twinkle * fadeAlpha).coerceIn(0f, 1f)
        val radius = ((0.9f + 1.3f * proximity) * (0.85f + 0.15f * twinkle)).dp.toPx()
        drawCircle(color = ink.copy(alpha = alpha * 0.28f), radius = radius * 2.4f, center = Offset(x, archY))
        drawCircle(color = ink.copy(alpha = alpha), radius = radius, center = Offset(x, archY))
    }
}

/** 横屏沉浸第3页：纯粹文字剧场（衬线主次焦距 + 单行跨边流字 + 星尘微光弧线）。 */
@Composable
internal fun ImmersiveStageLyrics(
    track: UiTrack?,
    durationMs: Long,
    playing: Boolean,
    isVisible: Boolean,
    lines: List<LyricLine>,
    position: State<Long>,
    frameState: State<LyricFrame>,
    config: LyricsUiConfig,
    motionEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (MeloraAppearance.isEInk) {
        EInkStageLyrics(
            track = track,
            durationMs = durationMs,
            lines = lines,
            position = position,
            frameState = frameState,
            modifier = modifier,
        )
        return
    }
    val frame by frameState
    val colors = LocalPlayerColors.current
    val isDark = colors.isDark
    val motionScale = rememberPlayerMotionScale()
    val animate = motionEnabled && motionScale > 0f
    // AnimatedContent 由窗口时钟驱动。补偿正倍率，保持与歌曲相同的换句节奏。
    fun stageDuration(ms: Int): Int = (ms / motionScale).roundToInt()
    val ink = FullPlayerTextPrimary
    val baseStyle = LocalTextStyle.current
    val displayIndex = frame.focusIndex.coerceAtLeast(0)
    val heroEmphasized = displayIndex in frame.activeIndices || (frame.activeIndices.isEmpty() && frame.focusIndex == displayIndex)
    val interlude = remember(lines, frame) { lyricInterludeForFrame(lines, frame) }
    val prevText = lines.getOrNull(displayIndex - 1)?.text?.takeIf { it.isNotBlank() }
    val nextText = lines.getOrNull(displayIndex + 1)?.text?.takeIf { it.isNotBlank() }
    val stardustAlpha by lyricAnimatedFloat(
        target = if (animate && heroEmphasized && (playing || isVisible)) 1f else 0f,
        animate = animate,
        spec = tween(300),
    )
    BoxWithConstraints(modifier.clipToBounds()) {
        val stageWidth = maxWidth
        val largeStage = stageWidth >= 960.dp
        // 1. 柔和剧场聚光暗角：只收束视觉焦点到中央舞台带，不加边框卡片。
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0.00f to if (isDark) Color.Black.copy(alpha = 0.34f) else ink.copy(alpha = 0.04f),
                    0.22f to Color.Transparent,
                    0.78f to Color.Transparent,
                    1.00f to if (isDark) Color.Black.copy(alpha = 0.38f) else ink.copy(alpha = 0.045f),
                ),
            ),
        )
        if (isDark) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        0.0f to ink.copy(alpha = 0.06f),
                        0.72f to Color.Transparent,
                    ),
                ),
            )
        }

        // 2. 左右跨边流动单行衬线大字（禁折行 + 向屏幕外自然延伸 + 语义隔离）。
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(0.29f)
                .clipToBounds()
                .horizontalWingFade(leftEdge = true)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.CenterEnd,
        ) {
            AnimatedContent(
                targetState = prevText,
                transitionSpec = {
                    if (animate) {
                        (slideInHorizontally(tween(stageDuration(620), easing = FastOutSlowInEasing)) { it / 3 } +
                            fadeIn(tween(stageDuration(500)))) togetherWith
                            (slideOutHorizontally(tween(stageDuration(480), easing = FastOutSlowInEasing)) { -it / 2 } +
                                fadeOut(tween(stageDuration(400))))
                    } else {
                        (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    }
                },
                label = "stageLeftWing",
            ) { wing ->
                if (wing != null) {
                    Text(
                        text = wing,
                        style = baseStyle.copy(
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            fontSize = if (largeStage) 108.sp else 86.sp,
                            lineHeight = if (largeStage) 118.sp else 94.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = ink.copy(alpha = if (isDark) 0.19f else 0.14f),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Visible,
                        modifier = Modifier
                            .wrapContentWidth(unbounded = true, align = Alignment.End)
                            .offset(x = (-10).dp)
                            .graphicsLayer {
                                val blurPx = 1.6.dp.toPx()
                                renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    BlurEffect(radiusX = blurPx, radiusY = blurPx)
                                } else null
                            },
                    )
                } else {
                    Spacer(Modifier.fillMaxWidth())
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxWidth(0.30f)
                .clipToBounds()
                .horizontalWingFade(leftEdge = false)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.CenterStart,
        ) {
            AnimatedContent(
                targetState = nextText,
                transitionSpec = {
                    if (animate) {
                        (slideInHorizontally(tween(stageDuration(620), easing = FastOutSlowInEasing)) { it / 2 } +
                            fadeIn(tween(stageDuration(500)))) togetherWith
                            (slideOutHorizontally(tween(stageDuration(480), easing = FastOutSlowInEasing)) { -it / 3 } +
                                fadeOut(tween(stageDuration(400))))
                    } else {
                        (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    }
                },
                label = "stageRightWing",
            ) { wing ->
                if (wing != null) {
                    val tail = lines.getOrNull(displayIndex + 2)?.text?.takeIf { it.isNotBlank() }
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = wing,
                            style = baseStyle.copy(
                                fontFamily = FontFamily.Serif,
                                fontSize = if (largeStage) 114.sp else 90.sp,
                                lineHeight = if (largeStage) 124.sp else 98.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = ink.copy(alpha = if (isDark) 0.21f else 0.15f),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Visible,
                            modifier = Modifier
                                .wrapContentWidth(unbounded = true, align = Alignment.Start)
                                .offset(x = 12.dp)
                                .graphicsLayer {
                                    val blurPx = 1.4.dp.toPx()
                                    renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        BlurEffect(radiusX = blurPx, radiusY = blurPx)
                                    } else null
                                },
                        )
                        if (tail != null) {
                            Text(
                                text = tail,
                                style = baseStyle.copy(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Italic,
                                    fontSize = if (largeStage) 72.sp else 60.sp,
                                    lineHeight = if (largeStage) 80.sp else 66.sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                                color = ink.copy(alpha = if (isDark) 0.11f else 0.08f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Visible,
                                modifier = Modifier
                                    .wrapContentWidth(unbounded = true, align = Alignment.Start)
                                    .offset(x = 32.dp, y = (-12).dp)
                                    .graphicsLayer {
                                        val blurPx = 2.6.dp.toPx()
                                        renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                            BlurEffect(radiusX = blurPx, radiusY = blurPx)
                                        } else null
                                    },
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.fillMaxWidth())
                }
            }
        }

        // 3. 顶部与底部极淡画展落款
        val trackLabel = listOfNotNull(
            track?.title?.takeIf { it.isNotBlank() },
            track?.artist?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        if (trackLabel.isNotEmpty()) {
            Text(
                text = trackLabel,
                style = baseStyle.copy(
                    fontSize = if (largeStage) 12.sp else 11.sp,
                    letterSpacing = 2.sp,
                    textAlign = TextAlign.Center,
                ),
                color = ink.copy(alpha = 0.34f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (largeStage) 24.dp else 18.dp, start = 32.dp, end = 32.dp),
            )
        }
        StageTrackTime(
            position = position,
            durationMs = durationMs,
            style = baseStyle.copy(
                fontSize = if (largeStage) 12.sp else 11.sp,
                fontFeatureSettings = "tnum",
                textAlign = TextAlign.Center,
            ),
            color = ink.copy(alpha = 0.32f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (largeStage) 20.dp else 14.dp),
        )

        // 4. 中央衬线双行剧场聚焦 + 跟随声线的微光星尘弧线
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.76f)
                .widthIn(max = if (largeStage) 820.dp else 680.dp)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Canvas(Modifier.fillMaxWidth().height(26.dp)) {
                if (interlude != null && interlude.beforeFirst) {
                    drawInterludeDots(
                        interlude = interlude,
                        positionMs = position.value,
                        motionEnabled = animate,
                        ink = ink,
                        centered = true,
                        baseRadiusDp = 3.5f,
                        centerY = size.height * 0.5f,
                    )
                } else if (stardustAlpha > 0f && animate) {
                    val progress = stageLineProgress(lines, displayIndex, position.value, durationMs)
                    drawStageStardust(
                        progress = progress,
                        positionMs = position.value,
                        ink = ink,
                        isDark = isDark,
                        fadeAlpha = stardustAlpha,
                    )
                }
            }
            AnimatedContent(
                targetState = displayIndex,
                transitionSpec = {
                    if (animate) {
                        (slideInVertically(tween(stageDuration(420), easing = FastOutSlowInEasing)) { it / 3 } +
                            scaleIn(tween(stageDuration(420), easing = FastOutSlowInEasing), initialScale = 0.88f) +
                            fadeIn(tween(stageDuration(340)))) togetherWith
                            (slideOutVertically(tween(stageDuration(280), easing = FastOutSlowInEasing)) { -it / 3 } +
                                scaleOut(tween(stageDuration(280)), targetScale = 0.94f) +
                                fadeOut(tween(stageDuration(220))))
                    } else {
                        (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    }
                },
                label = "stageHeroLine",
            ) { index ->
                val line = lines.getOrNull(index)
                if (line != null) {
                    val active = index in frame.activeIndices
                    val emphasized = active || (frame.activeIndices.isEmpty() && index == frame.focusIndex)
                    val heroFontSp = stageHeroFontSizeSp(line.text.length, stageWidth.value)
                    val heroStyle = baseStyle.copy(
                        fontFamily = FontFamily.Serif,
                        fontSize = heroFontSp.sp,
                        lineHeight = (heroFontSp * 1.26f).sp,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.Bold,
                        lineBreak = LineBreak.Heading,
                        textAlign = TextAlign.Center,
                        shadow = if (isDark) Shadow(ink.copy(alpha = 0.34f), Offset.Zero, 20f) else null,
                    )
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        TimedLyricText(
                            line = line,
                            position = position,
                            active = emphasized,
                            color = ink,
                            style = heroStyle,
                            modifier = Modifier.fillMaxWidth(),
                            mutedColor = ink.copy(alpha = if (emphasized) 0.38f else 0.32f),
                            liftEnabled = animate && config.isWordLiftEnabled,
                        )
                        for (subText in listOfNotNull(line.translation, line.romanization)) {
                            Text(
                                text = subText,
                                style = baseStyle.copy(
                                    fontFamily = FontFamily.Serif,
                                    fontSize = if (largeStage) 17.sp else 15.sp,
                                    lineHeight = if (largeStage) 24.sp else 21.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                color = ink.copy(alpha = 0.66f),
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
            Box(
                Modifier.fillMaxWidth().height(22.dp).drawWithContent {
                    val midInterlude = interlude?.takeIf { !it.beforeFirst && it.anchorIndex == displayIndex }
                    if (midInterlude != null) {
                        drawInterludeDots(
                            interlude = midInterlude,
                            positionMs = position.value,
                            motionEnabled = animate,
                            ink = ink,
                            centered = true,
                            baseRadiusDp = 3.5f,
                            centerY = size.height * 0.5f,
                        )
                    }
                },
            )
            AnimatedContent(
                targetState = displayIndex + 1,
                transitionSpec = {
                    if (animate) {
                        (slideInVertically(tween(stageDuration(360), easing = FastOutSlowInEasing)) { it / 2 } +
                            fadeIn(tween(stageDuration(300)))) togetherWith
                            (slideOutVertically(tween(stageDuration(240), easing = FastOutSlowInEasing)) { -it / 2 } +
                                fadeOut(tween(stageDuration(200))))
                    } else {
                        (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    }
                },
                label = "stageNextLine",
            ) { nextIndex ->
                val preview = lines.getOrNull(nextIndex)?.text
                if (preview != null) {
                    Text(
                        text = preview,
                        style = baseStyle.copy(
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            fontSize = if (largeStage) 19.sp else 16.sp,
                            lineHeight = if (largeStage) 26.sp else 22.sp,
                            letterSpacing = 0.5.sp,
                            textAlign = TextAlign.Center,
                        ),
                        color = ink.copy(alpha = 0.48f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Spacer(Modifier.height(if (largeStage) 26.dp else 22.dp))
                }
            }
        }
    }
}

/** 墨水屏横屏沉浸优先显示当前原词和译文，空间充足时再显示前后句。 */
@Composable
private fun EInkStageLyrics(
    track: UiTrack?,
    durationMs: Long,
    lines: List<LyricLine>,
    position: State<Long>,
    frameState: State<LyricFrame>,
    modifier: Modifier = Modifier,
) {
    val frame by frameState
    val baseStyle = LocalTextStyle.current
    val displayIndex = frame.focusIndex.coerceAtLeast(0)
    val current = lines.getOrNull(displayIndex)
    val interlude = visibleLyricInterlude(
        remember(lines, frame) { lyricInterludeForFrame(lines, frame) },
        position,
        eInk = true,
    )

    BoxWithConstraints(modifier.background(Color.White).clipToBounds()) {
        val stageWidth = maxWidth
        val stageHeight = maxHeight
        val largeStage = stageWidth >= 960.dp && stageHeight >= 520.dp
        val shortStage = stageHeight < 260.dp
        val lyricStyle = baseStyle.copy(fontFamily = FontFamily.Serif, textAlign = TextAlign.Center)
        Column(
            modifier = Modifier.fillMaxSize().padding(
                horizontal = if (largeStage) 48.dp else if (shortStage) 16.dp else 32.dp,
                vertical = if (largeStage) 24.dp else if (shortStage) 8.dp else 16.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val trackLabel = listOfNotNull(
                track?.title?.takeIf { it.isNotBlank() },
                track?.artist?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (!shortStage && trackLabel.isNotEmpty()) {
                Text(
                    text = trackLabel,
                    style = lyricStyle.copy(fontSize = if (largeStage) 13.sp else 12.sp, letterSpacing = 1.8.sp),
                    color = Color.Black.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(if (largeStage) 12.dp else 8.dp))
                Box(Modifier.fillMaxWidth(0.76f).height(0.75.dp).background(Color.Black.copy(alpha = 0.25f)))
            }

            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(0.88f),
                contentAlignment = Alignment.Center,
            ) {
                BoxWithConstraints(Modifier.widthIn(max = if (largeStage) 760.dp else 620.dp).fillMaxSize()) {
                    val heroSp = eInkStageHeroFontSizeSp(current?.text?.length ?: 0, stageWidth.value, stageHeight.value)
                    val heroStyle = lyricStyle.copy(
                        fontSize = heroSp.sp,
                        lineHeight = (heroSp * 1.28f).sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = FontWeight.Bold,
                        lineBreak = LineBreak.Heading,
                    )
                    val translationStyle = lyricStyle.copy(
                        fontSize = if (largeStage) 16.sp else 14.sp,
                        lineHeight = if (largeStage) 22.sp else 20.sp,
                    )
                    val previewStyle = lyricStyle.copy(
                        fontSize = if (largeStage) 17.sp else 15.sp,
                        lineHeight = if (largeStage) 24.sp else 21.sp,
                    )
                    val measurer = rememberTextMeasurer()
                    val density = LocalDensity.current
                    val textConstraints = Constraints(maxWidth = constraints.maxWidth)
                    val annotations = remember(current) {
                        listOfNotNull(current?.translation, current?.romanization).filter { it.isNotBlank() }
                    }
                    val currentHeight = remember(current?.text, annotations, measurer, textConstraints, heroStyle, translationStyle) {
                        val primaryHeight = current?.text?.let {
                            measurer.measure(it, heroStyle, constraints = textConstraints).size.height
                        } ?: 0
                        val annotationGapPx = with(density) { 6.dp.roundToPx() }
                        primaryHeight + annotations.sumOf {
                            measurer.measure(it, translationStyle, constraints = textConstraints).size.height + annotationGapPx
                        }
                    }
                    val gap = if (largeStage) 20.dp else 14.dp
                    val previewHeight = with(density) { previewStyle.lineHeight.toDp() }
                    val previewAndGaps = with(density) { ((previewHeight + gap) * 2 + 8.dp).roundToPx() }
                    val showContext = currentHeight + previewAndGaps <= constraints.maxHeight

                    // 新句从首行开始。极长的原词和副文仍可在固定的阅读区内手动滚动。
                    val scroll = key(displayIndex) { rememberScrollState() }
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (showContext) {
                            EInkStagePreview(lines.getOrNull(displayIndex - 1)?.text, previewStyle, previewHeight)
                        }
                        val before = interlude?.takeIf { it.beforeFirst }
                        if (showContext || before != null) EInkStageInterludeSlot(before, gap)

                        if (current != null) Text(current.text, color = Color.Black, style = heroStyle, modifier = Modifier.fillMaxWidth())
                        for (annotation in annotations) {
                            Text(
                                text = annotation,
                                style = translationStyle,
                                color = Color.Black.copy(alpha = 0.72f),
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            )
                        }

                        val after = interlude?.takeUnless { it.beforeFirst }
                        if (showContext || after != null) EInkStageInterludeSlot(after, gap)
                        if (showContext) {
                            EInkStagePreview(lines.getOrNull(displayIndex + 1)?.text, previewStyle, previewHeight)
                        }
                    }
                }
            }

            EInkStageProgress(position, durationMs, baseStyle, largeStage)
        }
    }
}

@Composable
private fun EInkStagePreview(text: String?, style: TextStyle, height: Dp) {
    if (text.isNullOrBlank()) {
        Spacer(Modifier.height(height))
    } else {
        Text(
            text = text,
            style = style,
            color = Color.Black.copy(alpha = EInkContextAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun EInkStageInterludeSlot(interlude: LyricInterlude?, height: Dp) {
    Canvas(Modifier.fillMaxWidth().height(height)) {
        if (interlude != null) drawInterludeDots(
            interlude = interlude,
            positionMs = interlude.startMs,
            motionEnabled = false,
            ink = Color.Black,
            centered = true,
            baseRadiusDp = 3.2f,
            centerY = size.height * 0.5f,
            eInk = true,
        )
    }
}

@Composable
private fun EInkStageProgress(position: State<Long>, durationMs: Long, baseStyle: TextStyle, largeStage: Boolean) {
    if (durationMs > 0L) {
        val progress = rememberImmersiveProgress(position, durationMs)
        Canvas(Modifier.fillMaxWidth(0.64f).height(2.dp)) {
            drawRect(Color.Black.copy(alpha = 0.16f))
            drawRect(Color.Black, size = size.copy(width = size.width * progress.value))
        }
        Spacer(Modifier.height(8.dp))
    }
    StageTrackTime(
        position = position,
        durationMs = durationMs,
        style = baseStyle.copy(
            fontSize = if (largeStage) 13.sp else 12.sp,
            fontFeatureSettings = "tnum",
            textAlign = TextAlign.Center,
        ),
        color = Color.Black.copy(alpha = 0.72f),
    )
}

@Composable
private fun StageTrackTime(
    position: State<Long>,
    durationMs: Long,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val seconds by remember(position) { derivedStateOf { position.value / 1_000L } }
    val elapsed = formatClock(seconds * 1_000L)
    Text(
        text = if (durationMs > 0L) "$elapsed / ${formatClock(durationMs)}" else elapsed,
        style = style,
        color = color,
        modifier = modifier,
        maxLines = 1,
    )
}
