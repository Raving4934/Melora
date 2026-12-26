package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

private val RefreshThreshold = 96.dp
private val MaxPullSpace = 48.dp
private val BusyRefreshSpace = 38.dp
private const val PullResistance = 0.5f
private const val BeatStart = 0.22f

/** 与列表 Overscroll 共用唯一位移和进度状态机，反向拖动时先 1:1 收回留白再滚动列表。 */
internal class PullRefreshController(
    val scrollState: ScrollableState,
    var thresholdPx: Float,
    var maxSpacePx: Float,
    var busySpacePx: Float,
    var motionEnabled: Boolean,
    var haptics: HapticFeedback,
    var onRefresh: () -> Unit,
) {
    var enabled by mutableStateOf(false)
    var canPull by mutableStateOf(true)
    var refreshing by mutableStateOf(false)

    val progress = mutableFloatStateOf(0f)
    val spacePx = mutableFloatStateOf(0f)
    var hadPullProgress by mutableStateOf(false)
    var handledByOverscroll = false

    private var armed = false
    private var ticked = false
    private var rawPullPx = 0f
    private var settling: Job? = null

    val busy: Boolean
        get() = enabled && refreshing && !scrollState.canScrollBackward

    fun isGestureActive(): Boolean = rawPullPx > 0f

    fun armForGesture() {
        armed = enabled && canPull && !refreshing && !scrollState.canScrollBackward
        if (armed) {
            ticked = false
            rawPullPx = 0f
            progress.floatValue = 0f
            hadPullProgress = false
            handledByOverscroll = false
        }
    }

    fun disarm() {
        armed = false
    }

    /** 消耗顶部下拉过滚增量并同步视觉留白；若动画关闭（E-Ink 等）则不移动列表内容。 */
    fun pullDown(extraY: Float): Float {
        if (!armed || !enabled || !canPull || refreshing) return 0f
        settling?.cancel()
        settling = null
        rawPullPx = (rawPullPx + extraY * PullResistance).coerceAtMost(thresholdPx)
        val fraction = rawPullPx / thresholdPx
        updateProgress(fraction)
        if (!ticked && fraction >= 1f) {
            ticked = true
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        return if (motionEnabled) maxSpacePx * fraction else 0f
    }

    fun retract(remainingFraction: Float) {
        rawPullPx *= remainingFraction
        updateProgress(rawPullPx / thresholdPx)
    }

    private fun updateProgress(fraction: Float) {
        progress.floatValue = ((fraction - BeatStart) / (1f - BeatStart)).coerceIn(0f, 1f)
        hadPullProgress = progress.floatValue > 0f
    }

    /** 返回释放后应停留的视觉留白（刷新中为 38dp，否则 0）。 */
    fun release(): Float {
        val shouldRefresh = armed && enabled && canPull && !refreshing && (rawPullPx / thresholdPx) >= 1f
        armed = false
        rawPullPx = 0f
        ticked = false
        progress.floatValue = 0f
        // 忙态以调用方实际接手请求为准。首刷或续页拒绝这次刷新时仍须收回留白。
        if (shouldRefresh) onRefresh()
        return if (busy && motionEnabled) busySpacePx else 0f
    }

    fun cancelGesture() {
        armed = false
        rawPullPx = 0f
        ticked = false
        progress.floatValue = 0f
        hadPullProgress = false
        handledByOverscroll = false
    }

    fun syncSpace(shiftPx: Float) {
        spacePx.floatValue = when {
            !enabled -> 0f
            motionEnabled -> maxOf(0f, shiftPx)
            else -> if (busy) busySpacePx else 0f
        }
        if (spacePx.floatValue == 0f && !isGestureActive() && !busy) hadPullProgress = false
    }

    fun animateSpaceTo(scope: kotlinx.coroutines.CoroutineScope, target: Float) {
        settling?.cancel()
        val currentShift = spacePx.floatValue
        if (!motionEnabled || abs(currentShift - target) < 0.5f) {
            syncSpace(target)
            return
        }
        settling = scope.launch {
            animate(
                initialValue = currentShift,
                targetValue = target,
                animationSpec = if (target == 0f) tween(190) else spring(dampingRatio = 1f, stiffness = 420f),
            ) { value, _ -> syncSpace(value) }
        }
    }

    fun cancelSettle() {
        settling?.cancel()
        settling = null
    }
}

internal val LocalPullRefreshController = compositionLocalOf<PullRefreshController?> { null }

/** 仅在按下瞬间根据滚动位置与方向决定是否允许本次下拉刷新；位移、回退和释放由列表 Overscroll 统一接管。 */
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
    val latestRefresh by rememberUpdatedState(onRefresh)
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val motion = !MeloraAppearance.isEInk && ValueAnimator.areAnimatorsEnabled()
    val thresholdPx = with(density) { RefreshThreshold.toPx() }
    val maxSpacePx = with(density) { MaxPullSpace.toPx() }
    val busySpacePx = with(density) { BusyRefreshSpace.toPx() }
    val controller = remember(scrollState) {
        PullRefreshController(
            scrollState = scrollState,
            thresholdPx = thresholdPx,
            maxSpacePx = maxSpacePx,
            busySpacePx = busySpacePx,
            motionEnabled = motion,
            haptics = haptics,
            onRefresh = { latestRefresh() },
        )
    }
    controller.thresholdPx = thresholdPx
    controller.maxSpacePx = maxSpacePx
    controller.busySpacePx = busySpacePx
    controller.motionEnabled = motion
    controller.haptics = haptics
    controller.onRefresh = { latestRefresh() }
    controller.enabled = enabled
    controller.canPull = canPull
    controller.refreshing = refreshing

    val gestureScope = androidx.compose.runtime.rememberCoroutineScope()
    val gesture = if (!enabled || !canPull || refreshing) Modifier else Modifier.pointerInput(controller) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (scrollState.canScrollBackward || scrollState.isScrollInProgress) return@awaitEachGesture
            var decided = false
            var liftedNormally = false
            var lastY = down.position.y
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id) break
                    val delta = change.position - down.position
                    val stepY = change.position.y - lastY
                    lastY = change.position.y
                    if (!decided) {
                        if (!change.pressed) break
                        if (delta.getDistance() <= slop) continue
                        if (delta.y <= abs(delta.x)) {
                            controller.disarm()
                            break
                        }
                        decided = true
                        controller.armForGesture()
                    }
                    if (!change.pressed) {
                        liftedNormally = change.changedToUp()
                        break
                    }
                    // 内容不足一屏时 Compose 不回调 OverscrollEffect，由本循环处理下拉。
                    val useDirectFallback = !controller.handledByOverscroll &&
                        !scrollState.canScrollBackward && !scrollState.canScrollForward
                    if (useDirectFallback && stepY != 0f) {
                        if (stepY > 0f) {
                            val shift = controller.pullDown(stepY)
                            if (controller.motionEnabled) controller.syncSpace(shift)
                        } else if (controller.isGestureActive()) {
                            val space = controller.spacePx.floatValue
                            val remaining = (space + stepY).coerceAtLeast(0f)
                            controller.retract(if (space > 0f) remaining / space else 0f)
                            if (controller.motionEnabled) controller.syncSpace(remaining)
                        }
                    }
                }
            } finally {
                if (liftedNormally) {
                    if (!controller.handledByOverscroll) {
                        val target = controller.release()
                        controller.animateSpaceTo(gestureScope, target)
                    }
                } else {
                    controller.cancelGesture()
                }
            }
        }
    }
    Box(modifier.fillMaxSize().then(gesture)) {
        RefreshContent(controller, content)
    }
}

@Composable
private fun BoxScope.RefreshContent(
    controller: PullRefreshController,
    content: @Composable BoxScope.() -> Unit,
) {
    val enabled = controller.enabled
    val motion = controller.motionEnabled
    val busy = controller.busy
    val pull = if (enabled) controller.progress.floatValue else 0f
    // 无动效模式（E-Ink 等）不移动列表，仅按 busy 状态显示顶条留白。
    LaunchedEffect(controller, enabled, motion, busy) {
        if (!motion) controller.syncSpace(0f)
    }
    CompositionLocalProvider(LocalPullRefreshController provides if (enabled) controller else null) {
        content()
    }
    val space = controller.spacePx.floatValue
    // 刷新中继续上滑时，节拍不盖在已滚入的内容上；轻微回弹尚未达到节拍起点时不挂载语义节点。
    val showBeats = busy || pull > 0f || (space > 0f && controller.hadPullProgress)
    if (!enabled || (controller.refreshing && !busy) || !showBeats) return
    RefreshBeats(
        pull, busy, motion, controller.spacePx,
        Modifier.align(Alignment.TopCenter).padding(top = LocalChromeTopInset.current),
    )
}

@Composable
private fun RefreshBeats(
    pull: Float,
    busy: Boolean,
    motion: Boolean,
    space: androidx.compose.runtime.FloatState,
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
                if (motion) translationY = (space.floatValue - size.height) / 2f
                alpha = if (!motion) 1f else ((space.floatValue - 10.dp.toPx()) / 16.dp.toPx()).coerceIn(0f, 1f)
            }
            .semantics {
                contentDescription = label
                progressBarRangeInfo = if (busy) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(pull, 0f..1f)
            },
    ) {
        // 五个圆点随拖动舒展成波形。松手后只在这块画布内推进节拍。
        val time = phase?.value ?: 0f
        val strength = if (busy) 1f else if (!motion) pull else ((space.floatValue - 18.dp.toPx()) / 30.dp.toPx()).coerceIn(0f, 1f)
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
