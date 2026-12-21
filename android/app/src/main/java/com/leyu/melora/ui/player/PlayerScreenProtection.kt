package com.leyu.melora.ui.player

import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow

private const val FirstDimMs = 3 * 60_000L
private const val DeepDimMs = 10 * 60_000L
private const val ShiftIntervalMs = 2 * 60_000L
private const val RestoreMs = 140

// 物理像素，沿方形边缘依次移动，每一步只改变一个方向，停留时对齐整像素。
private val ShiftPath = listOf(
    Offset(2f, 0f), Offset(2f, 2f), Offset(0f, 2f), Offset(-2f, 2f),
    Offset(-2f, 0f), Offset(-2f, -2f), Offset(0f, -2f), Offset(2f, -2f),
)

internal class PlayerScreenProtection(
    val dimmed: Boolean,
    val modifier: Modifier,
    val contentShift: State<Offset>,
)

@Composable
internal fun rememberPlayerScreenProtection(keepAwake: Boolean, dimWhenIdle: Boolean): PlayerScreenProtection? {
    if (!keepAwake || !LocalWindowInfo.current.isWindowFocused) return null
    val window = LocalActivity.current?.window ?: return null
    // 迷你条与全屏页共用宿主 View。只在全屏页持有窗口标记，收起或退后台时主动释放。
    LifecycleResumeEffect(window) {
        window.addFlags(FLAG_KEEP_SCREEN_ON)
        onPauseOrDispose { window.clearFlags(FLAG_KEEP_SCREEN_ON) }
    }

    if (!dimWhenIdle) return null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return null

    // 仅监听人工操作。切歌、歌词滚动和进度更新都不影响静置计时。
    val touches = remember { Channel<Boolean>(Channel.CONFLATED) }
    var target by remember { mutableFloatStateOf(0f) }
    var shiftTarget by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(touches) {
        touches.receiveAsFlow().onStart { emit(false) }.collectLatest { pressed ->
            target = 0f
            shiftTarget = Offset.Zero
            if (pressed) return@collectLatest
            delay(FirstDimMs)
            target = 0.18f
            delay(DeepDimMs - FirstDimMs)
            target = 0.36f
            while (true) {
                for (position in ShiftPath) {
                    shiftTarget = position
                    delay(ShiftIntervalMs)
                }
            }
        }
    }
    val shade = animateFloatAsState(
        targetValue = target,
        animationSpec = tween(if (target == 0f) RestoreMs else 5_000),
        label = "playerScreenProtection",
    )
    val contentShift = animateOffsetAsState(
        targetValue = shiftTarget,
        animationSpec = tween(if (shiftTarget == Offset.Zero) RestoreMs else 1_200),
        label = "playerPixelShift",
    )
    val modifier = remember(touches, shade) {
        Modifier.pointerInput(touches) {
            awaitPointerEventScope {
                while (true) {
                    // 在子控件消费前观察，按住时暂停计时，首个点击或拖动仍交给原控件。
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Press, PointerEventType.Release, PointerEventType.Scroll ->
                            touches.trySend(event.changes.any { it.pressed })
                    }
                }
            }
        }.onPreviewKeyEvent {
            touches.trySend(false)
            false
        }.drawWithContent {
            drawContent()
            // 仅在播放层绘制，保留歌词对比度，不改变窗口亮度或布局。
            if (shade.value > 0f) drawRect(Color.Black, alpha = shade.value)
        }
    }
    val dimmed = target > 0f
    return remember(dimmed, modifier, contentShift) { PlayerScreenProtection(dimmed, modifier, contentShift) }
}
