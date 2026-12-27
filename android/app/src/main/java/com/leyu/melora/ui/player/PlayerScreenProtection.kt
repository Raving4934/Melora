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
import androidx.compose.runtime.rememberUpdatedState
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
    val touches: Channel<Boolean>,
    val shade: State<Float>,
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
    val dimmed = target > 0f
    return remember(dimmed, touches, shade, contentShift) {
        PlayerScreenProtection(dimmed, touches, shade, contentShift)
    }
}

// 手指离开展开端点时护屏立即停用。卸载父级 pointerInput 会同时取消信息页和 Pager 的拖动，
// 因此只切换事件接收端，按住、抬起和滚轮都在原命中路径上透传。
@Composable
internal fun Modifier.playerScreenProtection(protection: PlayerScreenProtection?): Modifier {
    val current by rememberUpdatedState(protection)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                when (event.type) {
                    PointerEventType.Press, PointerEventType.Release, PointerEventType.Scroll ->
                        current?.touches?.trySend(event.changes.any { it.pressed })
                }
            }
        }
    }.onPreviewKeyEvent {
        current?.touches?.trySend(false)
        false
    }.drawWithContent {
        drawContent()
        val alpha = current?.shade?.value ?: 0f
        if (alpha > 0f) drawRect(Color.Black, alpha = alpha)
    }
}
