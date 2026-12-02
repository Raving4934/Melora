package com.leyu.melora.ui.common

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
    val footerVisible: Boolean,
    val shortPageKey: Any?,
)

internal class PaginationTrigger(private val retryShortPageOnDrag: Boolean = true) {
    private var previous: PaginationSnapshot? = null
    private var requestedContentCount: Int? = null
    private var pendingContentCount: Int? = null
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
        val movedForward = sameLayoutBatch &&
            (snapshot.firstVisibleItem > before.firstVisibleItem ||
                snapshot.firstVisibleItem == before.firstVisibleItem && snapshot.firstVisibleOffset > before.firstVisibleOffset)
        val movedBackward = sameLayoutBatch &&
            (snapshot.firstVisibleItem < before.firstVisibleItem ||
                snapshot.firstVisibleItem == before.firstVisibleItem && snapshot.firstVisibleOffset < before.firstVisibleOffset)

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
        if (movedBackward && !snapshot.footerVisible && !snapshot.loading) {
            requestedContentCount = null
            unboundScrollRequest = false
        }
        if (!snapshot.enabled || !snapshot.footerVisible || before?.contentCount != snapshot.contentCount) {
            pendingContentCount = null
        }
        // 必须是这一批数据的实测页脚，不能把新 contentCount 与上一批的 layout 拼在一起。
        if (!snapshot.enabled || !snapshot.footerVisible) return false
        if (snapshot.shortPageKey != null && !retryShortPageOnDrag) {
            pendingContentCount = null
        } else if ((newDrag || snapshot.scrolling || movedForward) && requestedContentCount != snapshot.contentCount) {
            pendingContentCount = snapshot.contentCount
        }
        if (snapshot.loading) return false
        val fillViewport = snapshot.shortPageKey != null && snapshot.shortPageKey != lastFilledKey
        if (!fillViewport && pendingContentCount != snapshot.contentCount) return false
        requestedContentCount = snapshot.contentCount
        pendingContentCount = null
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
