package com.leyu.melora.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/** 一次请求最多额外跨过的整页不可用结果。达到上限后由用户继续。 */
internal const val MAX_FILTERED_PAGE_SKIPS = 3

internal data class PaginationSnapshot(
    val scrollingForward: Boolean,
    val upwardSwipe: Int,
    val enabled: Boolean,
    val loading: Boolean,
    val contentCount: Int,
    val totalItems: Int,
    val firstVisibleItem: Int,
    val firstVisibleOffset: Int,
    val lastRowVisible: Boolean,
    val footerVisible: Boolean,
    val shortPageKey: Any?,
    val retryOnly: Boolean = false,
)

internal class PaginationTrigger {
    private var previous: PaginationSnapshot? = null
    private var requestedContentCount: Int? = null
    private var pending = false
    private var retryArmed = false
    private var lastFilledKey: Any? = null

    fun shouldRequest(snapshot: PaginationSnapshot): Boolean {
        val before = previous
        previous = snapshot
        val newSwipe = snapshot.upwardSwipe != (before?.upwardSwipe ?: 0)
        val sameLayoutBatch = before != null && before.totalItems == snapshot.totalItems &&
            before.contentCount == snapshot.contentCount
        val direction = when {
            !sameLayoutBatch -> 0
            snapshot.firstVisibleItem != before.firstVisibleItem -> snapshot.firstVisibleItem.compareTo(before.firstVisibleItem)
            else -> snapshot.firstVisibleOffset.compareTo(before.firstVisibleOffset)
        }

        if (!snapshot.loading && (newSwipe || direction < 0 && !snapshot.footerVisible)) {
            requestedContentCount = null
        }
        // 失败或连续过滤后，上一轮惯性和页脚重排不能触发重试。
        if (!snapshot.enabled || !snapshot.retryOnly || snapshot.loading || direction < 0) retryArmed = false
        else if (newSwipe) retryArmed = true

        // 停滚和页脚测量可能分帧到达。只在同一批的末行保留前进意图。
        pending = when {
            !snapshot.enabled || !snapshot.lastRowVisible || requestedContentCount == snapshot.contentCount -> false
            snapshot.retryOnly && !retryArmed -> false
            direction < 0 -> false
            direction > 0 || snapshot.footerVisible && (newSwipe || snapshot.scrollingForward) -> true
            else -> sameLayoutBatch && pending
        }
        if (!snapshot.enabled || snapshot.loading || !snapshot.footerVisible) return false
        val fillViewport = !snapshot.retryOnly && snapshot.shortPageKey != null && snapshot.shortPageKey != lastFilledKey
        if (!fillViewport && !pending) return false
        requestedContentCount = snapshot.contentCount
        pending = false
        retryArmed = false
        if (fillViewport) lastFilledKey = snapshot.shortPageKey
        return true
    }
}

/** 只观察手势方向，不消费列表、下拉刷新或页脚的点击事件。短列表在边界也能上滑。 */
@Composable
internal fun Modifier.loadMoreOnScroll(
    listState: LazyListState,
    enabled: Boolean,
    loading: Boolean,
    contentCount: Int,
    footerKey: Any,
    fillViewport: Boolean = false,
    retryOnly: Boolean = false,
    onLoadMore: () -> Unit,
): Modifier {
    val latestEnabled by rememberUpdatedState(enabled)
    val latestLoading by rememberUpdatedState(loading)
    val latestContentCount by rememberUpdatedState(contentCount)
    val latestLoadMore by rememberUpdatedState(onLoadMore)
    val latestFooterKey by rememberUpdatedState(footerKey)
    val latestFillViewport by rememberUpdatedState(fillViewport)
    val latestRetryOnly by rememberUpdatedState(retryOnly)
    val upwardSwipe = remember(listState) { mutableIntStateOf(0) }

    LaunchedEffect(listState) {
        val trigger = PaginationTrigger()
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()
            val footerVisible = lastVisible?.key == latestFooterKey
            PaginationSnapshot(
                scrollingForward = listState.isScrollInProgress && listState.lastScrolledForward && listState.canScrollBackward,
                upwardSwipe = upwardSwipe.intValue,
                enabled = latestEnabled,
                loading = latestLoading,
                contentCount = latestContentCount,
                totalItems = layout.totalItemsCount,
                firstVisibleItem = listState.firstVisibleItemIndex,
                firstVisibleOffset = listState.firstVisibleItemScrollOffset,
                lastRowVisible = footerVisible || lastVisible?.index == layout.totalItemsCount - 2,
                footerVisible = footerVisible,
                shortPageKey = latestFooterKey.takeIf {
                    latestFillViewport && footerVisible && latestEnabled && !latestLoading &&
                        !listState.canScrollForward && !listState.canScrollBackward
                },
                retryOnly = latestRetryOnly,
            )
        }.collect { snapshot ->
            if (trigger.shouldRequest(snapshot)) latestLoadMore()
        }
    }
    return pointerInput(upwardSwipe) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!latestEnabled) return@awaitEachGesture
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                if (change.id != down.id || !change.pressed) break
                val delta = change.position - down.position
                if (delta.getDistance() <= slop) continue
                // 在列表处理滚动之前只认一次方向，避免下拉回弹和迟到的 Drag.Start 变成新请求。
                if (-delta.y > abs(delta.x)) upwardSwipe.intValue++
                break
            }
        }
    }
}

/** 同时为长提示和加载文案保留高度，隐藏的占位文字不参与绘制或无障碍朗读。 */
@Composable
internal fun LoadMoreFooter(
    loading: Boolean,
    modifier: Modifier = Modifier,
    label: String = "上滑加载更多",
    loadingLabel: String = "正在加载…",
    onClickLabel: String? = null,
    reservationLabel: String = label,
    onLoadMore: (() -> Unit)?,
) {
    val text = if (loading) loadingLabel else label
    val action = if (onLoadMore == null) Modifier else Modifier.pageLink(
        enabled = !loading, onClickLabel = onClickLabel, onClick = onLoadMore,
    )
    Box(
        modifier.fillMaxWidth().then(action).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (reservationLabel != text && reservationLabel.isNotEmpty()) {
            Text(reservationLabel, fontSize = 13.sp, modifier = Modifier.clearAndSetSemantics {}.drawWithContent {})
        }
        if (text.isNotEmpty()) {
            Text(text, fontSize = 13.sp, color = if (loading) TextSub else BrandBlue, textAlign = TextAlign.Center)
        }
    }
}
