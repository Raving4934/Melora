package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.leyu.melora.R
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

private val RefreshThreshold = 96.dp
private const val PullResistance = 0.5f
private const val BeatStart = 0.22f

/** 只观察按下时已经在顶部的下拉。列表自己处理滚动、回弹和横向手势。 */
@Composable
fun PullRefreshContainer(
    scrollState: ScrollableState,
    enabled: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    canPull: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val refresh by rememberUpdatedState(onRefresh)
    val haptics = LocalHapticFeedback.current
    val progress = remember(scrollState) { mutableFloatStateOf(0f) }
    val gesture = if (!enabled || !canPull || refreshing) Modifier else Modifier.pointerInput(scrollState, haptics) {
        val threshold = RefreshThreshold.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (scrollState.canScrollBackward || scrollState.isScrollInProgress) return@awaitEachGesture
            var vertical = false
            var ticked = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || scrollState.canScrollBackward) break
                    val delta = change.position - down.position
                    if (!vertical) {
                        if (!change.pressed) break
                        if (delta.getDistance() <= slop) continue
                        if (delta.y <= abs(delta.x)) break
                        vertical = true
                    }
                    // 保留原有的半速阻尼。只响应列表实际接手的拖动，忽略长按、横向卡片等。
                    if (!scrollState.isScrollInProgress) {
                        if (!change.pressed) break
                        continue
                    }
                    val fraction = (delta.y - slop) * PullResistance / threshold
                    if (fraction <= 0f) break
                    if (!change.pressed && !change.changedToUp()) break
                    if (!ticked && fraction >= 1f) {
                        ticked = true
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    if (!change.pressed) {
                        if (fraction >= 1f) refresh()
                        break
                    }
                    progress.floatValue = ((fraction - BeatStart) / (1f - BeatStart)).coerceIn(0f, 1f)
                }
            } finally {
                progress.floatValue = 0f
            }
        }
    }
    Box(modifier.fillMaxSize().then(gesture)) {
        RefreshContent(scrollState, enabled, progress, refreshing, content)
    }
}

// 与列表共享同一段留白，避免额外平移 A–Z 索引、定位按钮或标题栏。
internal val LocalRefreshSpace = compositionLocalOf<State<Float>?> { null }

@Composable
private fun BoxScope.RefreshContent(
    scrollState: ScrollableState,
    enabled: Boolean,
    progress: FloatState,
    refreshing: Boolean,
    content: @Composable BoxScope.() -> Unit,
) {
    val motion = !MeloraAppearance.isEInk && ValueAnimator.areAnimatorsEnabled()
    val pull = if (enabled) progress.floatValue else 0f
    val busy = enabled && refreshing && !scrollState.canScrollBackward
    val density = LocalDensity.current
    val space = animateFloatAsState(
        targetValue = with(density) {
            when {
                busy -> 38.dp.toPx()
                pull > 0f -> (12f + 36f * pull).dp.toPx()
                else -> 0f
            }
        },
        animationSpec = if (!motion || pull > 0f) snap() else tween(190),
        label = "refreshSpace",
    )
    CompositionLocalProvider(LocalRefreshSpace provides if (enabled) space else null) { content() }
    // 刷新中继续上滑时，列表平滑归位，节拍不盖在已滚入的内容上。
    if (!enabled || (refreshing && !busy) || (!busy && pull == 0f && space.value <= 0f)) return
    RefreshBeats(
        pull, busy, motion, space,
        Modifier.align(Alignment.TopCenter).padding(top = LocalChromeTopInset.current),
    )
}

@Composable
private fun RefreshBeats(
    pull: Float,
    busy: Boolean,
    motion: Boolean,
    space: State<Float>,
    modifier: Modifier,
) {
    val phase = if (busy && motion && LocalPageActive.current) {
        rememberInfiniteTransition(label = "refreshBeats").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1_050, easing = LinearEasing)),
            label = "beatPhase",
        )
    } else null
    val label = stringResource(when {
        busy -> R.string.refresh_busy
        pull >= 1f -> R.string.refresh_release
        else -> R.string.refresh_pull
    })
    val color = MeloraAppearance.brand
    val canvas = MeloraAppearance.canvas
    Canvas(
        modifier.size(40.dp, if (motion) 24.dp else 8.dp)
            .graphicsLayer {
                if (motion) translationY = (space.value - size.height) / 2f
                alpha = ((space.value - 10.dp.toPx()) / 16.dp.toPx()).coerceIn(0f, 1f)
            }
            .semantics {
                contentDescription = label
                progressBarRangeInfo = if (busy) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(pull, 0f..1f)
            },
    ) {
        // 五个圆点随拖动舒展成波形。松手后只在这块画布内推进节拍。
        val time = phase?.value ?: 0f
        val strength = if (busy) 1f else ((space.value - 18.dp.toPx()) / 30.dp.toPx()).coerceIn(0f, 1f)
        val stroke = if (motion) 4.dp.toPx() else 3.dp.toPx()
        for (i in -2..2) {
            val beat = (0.5 + 0.5 * cos(2.0 * PI * (time - i * 0.16))).toFloat()
            val rise = strength * beat * beat
            val x = center.x + i * 8.dp.toPx()
            val y = if (motion) center.y - (rise - 0.5f) * 2.dp.toPx() else center.y
            val half = rise * if (motion) 7.dp.toPx() else 2.dp.toPx()
            val start = Offset(x, y - half)
            val end = Offset(x, y + half)
            if (!motion) drawLine(canvas, start, end, stroke + 2.dp.toPx(), StrokeCap.Round)
            drawLine(color, start, end, stroke, StrokeCap.Round, alpha = 0.60f + 0.4f * beat)
        }
    }
}
