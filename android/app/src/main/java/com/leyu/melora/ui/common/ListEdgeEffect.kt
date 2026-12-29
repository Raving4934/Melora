package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** 播放器内复用的详情页需要把纵向手势留给播放器面板。 */
internal val LocalListEdgeEnabled = staticCompositionLocalOf { true }

@Composable
internal fun rememberListEdgeEffect(
    enabled: Boolean = true,
    hasMore: Boolean = false,
): OverscrollEffect? {
    val pullController = LocalPullRefreshController.current
    val bounceEnabled = enabled && LocalListEdgeEnabled.current &&
        !MeloraAppearance.isEInk && ValueAnimator.areAnimatorsEnabled()
    if (!bounceEnabled && pullController == null) return null
    val limit = with(LocalDensity.current) { 24.dp.toPx() }
    // 发起和结束刷新都会改变分页状态。只更新底部回弹开关，保留顶部正在使用的位移和动画。
    val bottomEnabled = rememberUpdatedState(!hasMore)
    val effect = remember(limit, bounceEnabled, pullController) {
        ListEdgeEffect(limit, bottomEnabled, bounceEnabled, pullController)
    }
    if (pullController != null) {
        val busy = pullController.busy
        val refreshing = pullController.refreshing
        LaunchedEffect(effect, pullController, busy, refreshing, bounceEnabled) {
            effect.syncBusySpace()
        }
    }
    return effect
}

/** 仅移动列表内容，保留 LazyColumn 的滚动位置、惯性和命中区域；下拉刷新与边缘回弹共用唯一位移状态。 */
private class ListEdgeEffect(
    private val limit: Float,
    private val bottomEnabled: State<Boolean>,
    private val bounceEnabled: Boolean,
    private val pullController: PullRefreshController?,
) : OverscrollEffect {
    private fun acceptsBounce(y: Float) = bounceEnabled && (y > 0f || bottomEnabled.value)
    private var shift by mutableFloatStateOf(0f)
    private var settling: Job? = null
    private var scrollAfterPull: Float? = null

    // 松手后只有视觉层在归位。此时抢占下一次按下会吞掉点击和横滑。
    override val isInProgress: Boolean
        get() {
            if (settling?.isActive == true) return false
            val restingAtBusySpace = pullController?.busy == true && shift == pullController.busySpacePx
            return (shift != 0f && !restingAtBusySpace) || pullController?.isGestureActive() == true
        }

    override val node: Modifier.Node = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints) =
            measurable.measure(constraints).let { child ->
                layout(child.width, child.height) {
                    child.placeWithLayer(0, 0) {
                        translationY = if (bounceEnabled) shift else 0f
                    }
                }
            }

        override fun onDetach() {
            settling?.cancel()
            settling = null
            shift = 0f
            scrollAfterPull = null
            pullController?.cancelSettle()
            pullController?.syncSpace(0f)
        }
    }

    fun syncBusySpace() {
        val controller = pullController ?: return
        if (controller.isGestureActive()) return
        controller.cancelSettle()
        settling?.cancel()
        settling = null
        val target = if (controller.busy && bounceEnabled) controller.busySpacePx else 0f
        if (abs(shift - target) < 0.5f || !node.isAttached) {
            shift = target
            controller.syncSpace(target)
            return
        }
        settling = node.coroutineScope.launch {
            animate(
                initialValue = shift,
                targetValue = target,
                animationSpec = if (target == 0f) tween(190) else spring(dampingRatio = 1f, stiffness = 420f),
            ) { value, _ ->
                shift = value
                controller.syncSpace(value)
            }
        }
    }

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (source != NestedScrollSource.UserInput || delta.y == 0f) return performScroll(delta)
        settling?.cancel()
        settling = null
        pullController?.cancelSettle()
        // 反向拖动时先 1:1 收回已有留白/位移，归零后再把剩余距离无缝交还给列表。
        val previousShift = shift
        val retractingPull = delta.y < 0f && pullController?.isGestureActive() == true
        val release = if (delta.y * shift < 0f) delta.y.sign * minOf(abs(delta.y), abs(shift)) else 0f
        if (release != 0f) {
            shift += release
            pullController?.syncSpace(shift)
        }
        if (retractingPull) {
            pullController.retract(if (previousShift > 0f) shift / previousShift else 0f)
            if (shift == 0f) scrollAfterPull = 0f
        }
        val scroll = performScroll(delta.copy(y = delta.y - release))
        scrollAfterPull = scrollAfterPull?.let { (it - scroll.y).coerceAtLeast(0f) }
        val extra = delta.y - release - scroll.y
        if (extra == 0f) return scroll.copy(y = scroll.y + release)
        // 顶部下拉刷新优先接管；未武装或刷新中则走普通边缘回弹。
        if (extra > 0f && shift >= 0f && pullController != null && !pullController.refreshing) {
            pullController.handledByOverscroll = true
            val nextPullShift = pullController.pullDown(extra)
            if (pullController.isGestureActive() || nextPullShift > 0f) {
                scrollAfterPull = null
                shift = if (bounceEnabled) maxOf(shift, nextPullShift) else 0f
                pullController.syncSpace(shift)
                return Offset(scroll.x, delta.y)
            }
        }
        if (!acceptsBounce(extra)) return scroll.copy(y = scroll.y + release)
        val room = limit - abs(shift)
        val pull = extra * 0.32f
        shift += room * pull / (limit + abs(pull))
        pullController?.syncSpace(shift)
        return Offset(scroll.x, delta.y)
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        val controller = pullController
        val pullActive = controller?.isGestureActive() == true
        if (pullActive || shift > 0f) controller?.release()
        // 速度估算包含收回留白的手指行程。列表接手的距离较短时限制这次惯性。
        val gain = scrollAfterPull?.let { ((it - limit) / limit).coerceIn(0f, 1f) } ?: 1f
        scrollAfterPull = null
        val bouncing = shift != 0f || pullActive
        val fling = when {
            bouncing -> velocity.copy(y = 0f)
            velocity.y < 0f -> velocity.copy(y = velocity.y * gain)
            else -> velocity
        }
        val remaining = (if (bouncing) velocity.y else fling.y) - performFling(fling).y
        if (!node.isAttached) return
        val targetAfterPull = if (controller?.busy == true && bounceEnabled) controller.busySpacePx else 0f
        if (shift == 0f && targetAfterPull == 0f && (abs(remaining) < 1f || !acceptsBounce(remaining))) {
            controller?.syncSpace(0f)
            return
        }
        settling?.cancel()
        val maxSpeed = (limit - abs(shift)).coerceAtLeast(0f) * 24f
        val speed = when {
            pullActive -> 0f
            (shift - targetAfterPull) * remaining < 0f -> 0f
            targetAfterPull != 0f -> 0f
            else -> (remaining * 0.16f).coerceIn(-maxSpeed, maxSpeed)
        }
        settling = node.coroutineScope.launch {
            val spec = if (targetAfterPull == 0f && pullActive) {
                tween<Float>(190)
            } else {
                spring(dampingRatio = 1f, stiffness = 440f, visibilityThreshold = 0.5f)
            }
            animate(shift, targetAfterPull, speed, spec) { value, _ ->
                shift = value
                controller?.syncSpace(value)
            }
        }
    }
}
