package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlin.math.roundToInt

/** 离场页与不可见底页保留列表位置，但不能争抢返回或点击。 */
internal val LocalPageActive = compositionLocalOf { true }
/** 仅常驻侧栏旁的内容区使用短转场，独立的全屏播放层仍可整页推入。 */
internal val LocalPaneNavigation = compositionLocalOf { false }
/** 页面接管返回或发生导航时，废弃根页面的旧退出确认。 */
internal val LocalResetRootBack = compositionLocalOf<() -> Unit> { {} }
private val PageEnterEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val PageReturnEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

internal fun pageMotionSpec(entering: Boolean, inPane: Boolean) = tween<Float>(
    durationMillis = when {
        inPane -> if (entering) 220 else 180
        entering -> 280
        else -> 300
    },
    easing = if (entering || inPane) PageEnterEasing else PageReturnEasing,
)

/** 只在交接处短暂交叉淡化。详情自带不透明底色，底页无需提前退到全透明。 */
internal fun panePageAlpha(progress: Float, detail: Boolean): Float {
    val blend = ((progress - 0.2f) / 0.6f).coerceIn(0f, 1f)
    return if (detail) blend else 1f - blend
}

/** 两页共享整数像素位移；页边始终相接，避免各自取整产生细缝或重叠。 */
internal fun pageTranslationX(progress: Float, width: Float, detail: Boolean): Float =
    (if (detail) width else 0f) - (progress.coerceIn(0f, 1f) * width).roundToInt()

internal fun pageReturnInProgress(targetExists: Boolean, retainedExists: Boolean): Boolean =
    !targetExists && retainedExists

@Composable
internal fun PageBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val active = enabled && LocalPageActive.current
    val resetRootBack = LocalResetRootBack.current
    SideEffect { if (active) resetRootBack() }
    BackHandler(enabled = active) {
        resetRootBack()
        onBack()
    }
}

internal fun Modifier.pageInput(active: Boolean): Modifier = if (active) this else
    clearAndSetSemantics { }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

/** 底页和详情共用一个进度，返回结束前保留详情。 */
@Composable
internal fun <T : Any> DetailPageHost(
    target: T?,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any = { it },
    animateTransition: Boolean = true,
    onCoveredChange: (Boolean) -> Unit = {},
    detailBackground: Color = MeloraAppearance.canvas,
    detail: @Composable (T) -> Unit,
    content: @Composable () -> Unit,
) {
    val parentActive = LocalPageActive.current
    val inPane = LocalPaneNavigation.current
    val animate = animateTransition && !MeloraAppearance.isEInk
    val startBleed = LocalChromeStartBleed.current
    val viewportShape = remember(startBleed) {
        object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                val outset = with(density) { startBleed.toPx() }
                return Outline.Rectangle(Rect(
                    left = if (layoutDirection == LayoutDirection.Ltr) -outset else 0f,
                    top = 0f,
                    right = size.width + if (layoutDirection == LayoutDirection.Rtl) outset else 0f,
                    bottom = size.height,
                ))
            }
        }
    }
    val viewportOutsets = remember(startBleed) { LayerOutsets(horizontal = startBleed, vertical = 0.dp) }
    val progress = remember(inPane) { Animatable(if (target == null) 0f else 1f) }
    var retained by remember(progress) { mutableStateOf(target) }
    var returning by remember(progress) { mutableStateOf(false) }
    // 同一页可沿原轨迹折返。不同页等旧页退出，期间只取最新目标，不重启退场。
    val waiting = returning && animate && target != null && retained?.let(contentKey) != contentKey(target)
    val next = if (waiting) null else target
    val entering = next != null
    SideEffect {
        if (next != null) retained = next
        returning = !entering && retained != null
    }
    LaunchedEffect(entering, progress, animate) {
        // 推入完成才暂停底页的绘制时钟，返回开始前就恢复。
        if (!entering) onCoveredChange(false)
        val destination = if (entering) 1f else 0f
        if (progress.value != destination) {
            if (!animate || !ValueAnimator.areAnimatorsEnabled()) progress.snapTo(destination)
            else progress.animateTo(destination, pageMotionSpec(entering, inPane))
        }
        if (entering) {
            onCoveredChange(true)
        } else {
            retained = null
            returning = false
        }
    }
    fun Modifier.pageLayer(detail: Boolean) = fillMaxSize().graphicsLayer {
        val fraction = progress.value
        if (inPane) {
            alpha = panePageAlpha(fraction, detail)
            translationX = if (detail) 24.dp.toPx() * (1f - alpha) else 0f
        } else {
            translationX = pageTranslationX(fraction, size.width, detail)
            alpha = if (translationX <= -size.width || translationX >= size.width) 0f else 1f
        }
        // 转场时裁在内容区内，停稳后允许标题栏的模糊材质延伸到留白。
        shape = if (fraction == 0f || fraction == 1f) viewportShape else RectangleShape
        clip = true
        outsets = viewportOutsets
    }
    val visible = next ?: retained
    Box(modifier.fillMaxSize().graphicsLayer {
        shape = viewportShape
        clip = true
        outsets = viewportOutsets
    }) {
        val baseActive = parentActive && target == null
        CompositionLocalProvider(LocalPageActive provides baseActive) {
            Box(Modifier.pageLayer(detail = false).pageInput(baseActive)) { content() }
        }
        if (visible != null) key(contentKey(visible)) {
            val active = parentActive && entering
            CompositionLocalProvider(LocalPageActive provides active) {
                Box(Modifier.pageLayer(detail = true).background(detailBackground).pageInput(active)) {
                    detail(visible)
                }
            }
        }
    }
    // 返回途中重复Back只消费本次退场，不穿透到底页退出Activity。
    PageBackHandler(enabled = pageReturnInProgress(entering, visible != null)) { }
}
