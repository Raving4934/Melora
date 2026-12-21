package com.leyu.melora.ui.common

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val SmoothTopWindowItems = 3

/** 远距离回顶先瞬移到顶部附近，避免 animateScrollToItem 跨越大量 item 时低帧且耗时。 */
internal fun fastScrollAnchor(firstVisibleItemIndex: Int): Int? =
    if (firstVisibleItemIndex > SmoothTopWindowItems) SmoothTopWindowItems else null

private suspend fun ScrollableState.fastScrollToTop(
    visibleIndex: () -> Int,
    scrollTo: suspend (Int) -> Unit,
    animateToTop: suspend () -> Unit,
) {
    if (!canScrollBackward) return
    // 先以最高优先级抢占手势/fling，避免第一次点击只负责取消惯性、第二次才真正回顶。
    scroll(MutatePriority.PreventUserInput) { }
    fastScrollAnchor(visibleIndex())?.let { scrollTo(it) }
    animateToTop()
}

internal suspend fun LazyListState.fastScrollToTop() =
    fastScrollToTop({ firstVisibleItemIndex }, { scrollToItem(it) }, { animateScrollToItem(0) })

private class ScrollToTopLaunchState(var job: Job? = null)

@Composable
internal fun rememberFastScrollToTop(listState: LazyListState): () -> Unit =
    rememberScrollToTop(listState) { listState.fastScrollToTop() }

@Composable
internal fun rememberFastScrollToTop(gridState: LazyGridState): () -> Unit =
    rememberScrollToTop(gridState) {
        gridState.fastScrollToTop(
            { gridState.firstVisibleItemIndex },
            { gridState.scrollToItem(it) },
            { gridState.animateScrollToItem(0) },
        )
    }

/** 双击后立即抢占当前 fling；重复触发只保留最后一个回顶任务。 */
@Composable
private fun rememberScrollToTop(state: ScrollableState, action: suspend () -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val launchState = remember(state) { ScrollToTopLaunchState() }
    return remember(state, scope, launchState) {
        {
            launchState.job?.cancel()
            launchState.job = scope.launch(start = CoroutineStart.UNDISPATCHED) { action() }
        }
    }
}

/** 只消费本次点击，重建页面时不重放之前的回顶请求。 */
@Composable
internal fun OnBottomTabReselect(request: Int, action: suspend () -> Unit) {
    val initial = remember { request }
    LaunchedEffect(request) {
        if (request != initial) action()
    }
}

/** 只有正在浏览首页时才播放回顶动画。退出详情、上层目录或标题栏推入页时直接露出顶部。 */
@Composable
internal fun OnHomeListReselect(
    request: Int,
    listState: LazyListState,
    hasChild: Boolean,
    closeChildren: () -> Unit,
) {
    val onHome = LocalPageActive.current && !hasChild
    OnBottomTabReselect(request) {
        if (onHome) {
            listState.fastScrollToTop()
        } else {
            listState.requestScrollToItem(0)
            closeChildren()
        }
    }
}

/** 外部标题栏通过单调递增 request 驱动当前页面回顶。 */
@Composable
internal fun FastScrollToTopEffect(request: Int, listState: LazyListState) {
    val active = LocalPageActive.current
    LaunchedEffect(request, listState) {
        if (active && request > 0) listState.fastScrollToTop()
    }
}

/** 标题区域消费单击以阻断穿透；只有双击才回到列表顶部。 */
@Composable
internal fun Modifier.titleScrollToTop(onDoubleClick: () -> Unit): Modifier = combinedClickable(
    interactionSource = remember { MutableInteractionSource() },
    indication = null,
    onClick = {},
    onDoubleClick = onDoubleClick,
)
