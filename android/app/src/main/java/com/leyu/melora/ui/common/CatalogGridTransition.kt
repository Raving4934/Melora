package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.leyu.melora.ui.theme.MeloraAppearance

/** 仅筛选条件变更时更换网格实例。正在退场的网格仅用于绘制，不再交互或请求续页。 */
@Composable
internal fun <T : Any> CatalogGridTransition(
    grid: T,
    loading: Boolean,
    skeleton: Boolean,
    columns: Int,
    skeletonPadding: PaddingValues = chromeContentPadding(),
    content: @Composable (T, Boolean) -> Unit,
) {
    // 快速命中时保留上一屏直至新内容就绪。连续切换共享骨架计时，避免反复闪烁。
    var previous by remember { mutableStateOf<T?>(null) }
    val target = when {
        !loading -> grid
        skeleton -> null
        else -> previous ?: return
    }
    SideEffect { previous = target }
    val motion = !MeloraAppearance.isEInk && ValueAnimator.areAnimatorsEnabled()
    AnimatedContent(
        targetState = target,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            // 先让新网格的可见封面开始解码，再淡出旧网格，减少中间帧露底。
            if (motion) {
                (fadeIn(tween(150, delayMillis = 30)) togetherWith fadeOut(tween(80, delayMillis = 100))).using(null)
            } else {
                (EnterTransition.None togetherWith ExitTransition.None).using(null)
            }
        },
        label = "catalogGrid",
    ) { shown ->
        if (shown != null) {
            val active = shown === grid && !loading && !skeleton
            Box(Modifier.fillMaxSize().pageInput(active)) { content(shown, active) }
        }
    }
    // 骨架最短展示时间内就开始加载真实首屏，沿用卡片本身的图片请求。
    AnimatedVisibility(
        visible = skeleton,
        enter = if (motion) fadeIn(tween(140)) else EnterTransition.None,
        exit = if (motion) fadeOut(tween(150)) else ExitTransition.None,
    ) {
        SkeletonGrid(
            columns = columns,
            spacing = CatalogGridSpacing,
            modifier = Modifier.fillMaxSize().background(MeloraAppearance.canvas).padding(skeletonPadding),
        )
    }
}
