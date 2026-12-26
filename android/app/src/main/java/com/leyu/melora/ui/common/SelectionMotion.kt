package com.leyu.melora.ui.common

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import com.leyu.melora.ui.theme.MeloraAppearance

/** 首次显示和静止时直接画目标态。仅在选中状态切换期间创建动画，快速反向时沿用当前进度。 */
@Composable
internal fun selectionTransition(selected: Boolean, durationMillis: Int): State<Float>? {
    if (MeloraAppearance.isEInk) return null
    val state = remember { MutableTransitionState(selected) }
    state.targetState = selected
    if (state.isIdle) return null
    return rememberTransition(state, label = "selection").animateFloat(
        transitionSpec = { tween(durationMillis) },
        label = "selectionProgress",
    ) { if (it) 1f else 0f }
}
