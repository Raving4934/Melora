package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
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
    if (!enabled || !LocalListEdgeEnabled.current ||
        MeloraAppearance.isEInk || !ValueAnimator.areAnimatorsEnabled()
    ) return null
    val limit = with(LocalDensity.current) { 24.dp.toPx() }
    val refreshSpace = LocalRefreshSpace.current
    return remember(limit, hasMore, refreshSpace) {
        ListEdgeEffect(limit, bottom = !hasMore, refreshSpace = refreshSpace)
    }
}

/** 仅移动列表内容，保留 LazyColumn 的滚动位置、惯性和命中区域。 */
private class ListEdgeEffect(
    private val limit: Float,
    private val bottom: Boolean,
    private val refreshSpace: State<Float>?,
) : OverscrollEffect {
    private fun accepts(y: Float) = y > 0f || bottom
    private var shift by mutableFloatStateOf(0f)
    private var settling: Job? = null
    // 松手后只有视觉层在归位。此时抢占下一次按下会吞掉点击和横滑。
    override val isInProgress get() = shift != 0f && settling?.isActive != true
    override val node: Modifier.Node = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints) =
            measurable.measure(constraints).let { child ->
                layout(child.width, child.height) {
                    child.placeWithLayer(0, 0) {
                        val gap = refreshSpace?.value ?: 0f
                        translationY = if (gap > 0f) maxOf(shift, gap) else shift
                    }
                }
            }

        override fun onDetach() {
            shift = 0f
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
        // 反向拖动时先收回已有位移，同一帧剩余的距离交还列表。
        val release = if (delta.y * shift < 0f) delta.y.sign * minOf(abs(delta.y), abs(shift)) else 0f
        shift += release
        val scroll = performScroll(delta.copy(y = delta.y - release))
        val extra = delta.y - release - scroll.y
        // 还有下一页时保留底部的剩余滚动量。
        if (extra == 0f || !accepts(extra)) return scroll.copy(y = scroll.y + release)
        val room = limit - abs(shift)
        val pull = extra * 0.32f
        shift += room * pull / (limit + abs(pull))
        return Offset(scroll.x, delta.y)
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        val fling = if (shift != 0f) velocity.copy(y = 0f) else velocity
        val remaining = velocity.y - performFling(fling).y
        if (!node.isAttached || (shift == 0f && (abs(remaining) < 1f || !accepts(remaining)))) return
        // 仅将撞到边界后的剩余速度带入回弹，避免快速甩动超出位移上限。
        val maxSpeed = (limit - abs(shift)) * 24f
        val speed = if (shift * remaining < 0f) 0f else (remaining * 0.16f).coerceIn(-maxSpeed, maxSpeed)
        settling?.cancel()
        settling = node.coroutineScope.launch {
            animate(shift, 0f, speed, spring(dampingRatio = 1f, stiffness = 440f, visibilityThreshold = 0.5f)) { value, _ ->
                shift = value
            }
        }
    }
}
