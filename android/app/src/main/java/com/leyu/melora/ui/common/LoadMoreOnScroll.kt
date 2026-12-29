package com.leyu.melora.ui.common

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal data class PaginationSnapshot(
    val scrolling: Boolean,
    val dragGeneration: Int,
    val endedDragGeneration: Int,
    val enabled: Boolean,
    val loading: Boolean,
    val contentCount: Int,
    val totalItems: Int,
    val firstVisibleItem: Int,
    val firstVisibleOffset: Int,
    val lastRowVisible: Boolean,
    val footerVisible: Boolean,
    val shortPageKey: Any?,
)

internal class PaginationTrigger(private val retryShortPageOnDrag: Boolean = true) {
    private var previous: PaginationSnapshot? = null
    private var requestedContentCount: Int? = null
    private var pending = false
    private var lastFilledKey: Any? = null
    private var scrollHasDrag = false
    private var unboundScrollRequest = false

    fun shouldRequest(snapshot: PaginationSnapshot): Boolean {
        val before = previous
        previous = snapshot
        val newDrag = snapshot.dragGeneration != (before?.dragGeneration ?: 0)
        val newScroll = snapshot.scrolling && before?.scrolling != true
        val sameLayoutBatch = before != null && before.totalItems == snapshot.totalItems &&
            before.contentCount == snapshot.contentCount
        val direction = when {
            !sameLayoutBatch -> 0
            snapshot.firstVisibleItem != before.firstVisibleItem -> snapshot.firstVisibleItem.compareTo(before.firstVisibleItem)
            else -> snapshot.firstVisibleOffset.compareTo(before.firstVisibleOffset)
        }

        // 请求已经进入加载，后续手势由 loading 防重。不能让一次无拖动事件的滚动吞掉失败后的重试。
        if (snapshot.loading) unboundScrollRequest = false
        if (newDrag) {
            // Scroll 状态可能先于 SharedFlow 中的 Start 被观察；迟到的 Start 认领同一次请求。
            val claimsScrollRequest = unboundScrollRequest && requestedContentCount == snapshot.contentCount
            if (!snapshot.loading && !claimsScrollRequest) requestedContentCount = null
            scrollHasDrag = true
            unboundScrollRequest = false
        } else if (newScroll && snapshot.endedDragGeneration == snapshot.dragGeneration) {
            // 保留键盘、鼠标和无障碍滚动；它们没有 Drag.Start，也不能靠停滚自动重试。
            scrollHasDrag = false
        }
        if (direction < 0 && !snapshot.footerVisible && !snapshot.loading) {
            requestedContentCount = null
            unboundScrollRequest = false
        }
        // 停滚和页脚测量可能分帧到达。只在同一批的末行保留前进意图，仍须看到对应页脚才发请求。
        pending = when {
            !snapshot.enabled || !snapshot.lastRowVisible || requestedContentCount == snapshot.contentCount -> false
            snapshot.shortPageKey != null && !retryShortPageOnDrag -> false
            direction < 0 -> false
            direction > 0 || snapshot.footerVisible && (newDrag || snapshot.scrolling) -> true
            else -> sameLayoutBatch && pending
        }
        if (!snapshot.enabled || snapshot.loading || !snapshot.footerVisible) return false
        val fillViewport = snapshot.shortPageKey != null && snapshot.shortPageKey != lastFilledKey
        if (!fillViewport && !pending) return false
        requestedContentCount = snapshot.contentCount
        pending = false
        unboundScrollRequest = !fillViewport && !scrollHasDrag
        if (fillViewport) lastFilledKey = snapshot.shortPageKey
        return true
    }
}

/** 当前批次的页脚进入可视区后按滚动意图续页；可选的短列表补页每批只执行一次。 */
@Composable
internal fun LoadMoreOnScroll(
    listState: LazyListState,
    enabled: Boolean,
    loading: Boolean,
    contentCount: Int,
    footerKey: Any,
    fillViewport: Boolean = false,
    retryShortPageOnDrag: Boolean = true,
    onLoadMore: () -> Unit,
) {
    val latestEnabled by rememberUpdatedState(enabled)
    val latestLoading by rememberUpdatedState(loading)
    val latestContentCount by rememberUpdatedState(contentCount)
    val latestLoadMore by rememberUpdatedState(onLoadMore)
    val latestFooterKey by rememberUpdatedState(footerKey)
    val latestFillViewport by rememberUpdatedState(fillViewport)

    LaunchedEffect(listState, retryShortPageOnDrag) {
        var dragGeneration by mutableIntStateOf(0)
        var endedDragGeneration by mutableIntStateOf(0)
        var currentDrag: DragInteraction.Start? = null
        val trigger = PaginationTrigger(retryShortPageOnDrag)
        coroutineScope {
            launch {
                listState.interactionSource.interactions.collect { interaction ->
                    when (interaction) {
                        is DragInteraction.Start -> {
                            currentDrag = interaction
                            dragGeneration++
                        }
                        is DragInteraction.Stop -> if (interaction.start === currentDrag) {
                            endedDragGeneration = dragGeneration
                            currentDrag = null
                        }
                        is DragInteraction.Cancel -> if (interaction.start === currentDrag) {
                            endedDragGeneration = dragGeneration
                            currentDrag = null
                        }
                        else -> Unit
                    }
                }
            }
            snapshotFlow {
                val layout = listState.layoutInfo
                val lastVisible = layout.visibleItemsInfo.lastOrNull()
                val footerVisible = lastVisible?.key == latestFooterKey
                PaginationSnapshot(
                    scrolling = listState.isScrollInProgress,
                    dragGeneration = dragGeneration,
                    endedDragGeneration = endedDragGeneration,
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
                )
            }.collect { snapshot ->
                if (trigger.shouldRequest(snapshot)) latestLoadMore()
            }
        }
    }
}

/** 保持整行触控区域与加载前后高度一致，按压反馈沿用页面链接。 */
@Composable
internal fun LoadMoreFooter(
    loading: Boolean,
    modifier: Modifier = Modifier,
    label: String = "上滑加载更多",
    loadingLabel: String = "正在加载…",
    onLoadMore: () -> Unit,
) {
    Text(
        text = if (loading) loadingLabel else label,
        fontSize = 13.sp,
        color = if (loading) TextSub else BrandBlue,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().pageLink(enabled = !loading, onClick = onLoadMore)
            .padding(horizontal = 12.dp, vertical = 16.dp),
    )
}
