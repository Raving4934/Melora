package com.leyu.melora.ui.player

import com.leyu.melora.ui.theme.MeloraAppearance

import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MeloraConfirmSheet
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.PlayMode
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.ui.common.PlaybackBars
import com.leyu.melora.ui.common.SongArtwork
import kotlin.math.abs

/** 视口外有内容时显示渐隐区。当前曲目静止贴顶后恢复完整对比度。 */
@Composable
private fun Modifier.queueEdgeFade(
    state: LazyListState,
    currentRow: Int,
    motionEnabled: Boolean,
    fadeHeight: Dp = 20.dp,
): Modifier {
    if (MeloraAppearance.isEInk) return this
    val currentAligned by remember(state, currentRow) {
        derivedStateOf {
            !state.isScrollInProgress && state.firstVisibleItemIndex == currentRow &&
                state.firstVisibleItemScrollOffset == 0
        }
    }
    val topOpacity = animateFloatAsState(
        targetValue = if (currentAligned) 0f else 1f,
        animationSpec = if (motionEnabled) tween(140) else snap(),
        label = "queueTopFade",
    )
    return graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val fadePx = fadeHeight.toPx().coerceAtMost(size.height * 0.25f)
            val topBrush = Brush.verticalGradient(
                0f to Color.Black,
                1f to Color.Transparent,
                startY = 0f,
                endY = fadePx,
            )
            val bottomBrush = Brush.verticalGradient(
                0f to Color.Transparent,
                1f to Color.Black,
                startY = size.height - fadePx,
                endY = size.height,
            )
            onDrawWithContent {
                drawContent()
                val info = state.layoutInfo
                val items = info.visibleItemsInfo
                if (items.isEmpty() || fadePx <= 0f) return@onDrawWithContent
                val first = items.first()
                val topAlpha = topOpacity.value * if (first.index > 0) {
                    1f
                } else {
                    ((info.viewportStartOffset - first.offset) / fadePx).coerceIn(0f, 1f)
                }
                if (topAlpha > 0.001f) {
                    drawRect(
                        brush = topBrush,
                        topLeft = Offset.Zero,
                        size = Size(size.width, fadePx),
                        alpha = topAlpha,
                        blendMode = BlendMode.DstOut,
                    )
                }
                val last = items.last()
                val hasMoreBelow = last.index < info.totalItemsCount - 1
                val overflowBelow = (last.offset + last.size - info.viewportEndOffset).coerceAtLeast(0)
                val bottomAlpha = when {
                    hasMoreBelow -> 1f
                    else -> (overflowBelow / fadePx).coerceIn(0f, 1f)
                }
                if (bottomAlpha > 0.001f) {
                    drawRect(
                        brush = bottomBrush,
                        topLeft = Offset(0f, size.height - fadePx),
                        size = Size(size.width, fadePx),
                        alpha = bottomAlpha,
                        blendMode = BlendMode.DstOut,
                    )
                }
            }
        }
}

// 表头和单曲行共享右侧操作槽，清除文字与移除图标中心保持同轴。
private val QueueContentInset = 14.dp
private val QueueActionSize = 48.dp

// VerticalPager Page 1: 播放队列页
@Composable
fun QueuePageContent(
    state: PlayerUiState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 18.dp,
    isVisible: Boolean = true,
    motionEnabled: Boolean = true,
    onSelect: (Int) -> Unit = PlaybackController::jumpTo,
    onRemove: (Int) -> Unit = PlaybackController::removeFromQueue,
    besideTransport: Boolean = false,
    expanded: Boolean = false,
    compactHeader: Boolean = false,
    dockActions: Boolean = false,
) {
    val current = state.current
    var queueToClear by rememberSaveable { mutableStateOf<Pair<String?, Long>?>(null) }
    val order = state.queueOrder
    val currentRow = remember(order, state.currentIndex) { order.indexOf(state.currentIndex) }
    // 身份来自原队列中的歌曲及重复次数，不随随机显示顺序/前面其他歌曲的删除改变。
    val rowKeys = remember(state.queue) {
        val occurrences = mutableMapOf<String, Int>()
        state.queue.map { track ->
            val occurrence = occurrences.getOrDefault(track.audioUid, 0)
            occurrences[track.audioUid] = occurrence + 1
            "${track.audioUid}:$occurrence"
        }
    }
    val currentRowKey = rowKeys.getOrNull(state.currentIndex)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentRow.coerceAtLeast(0))
    val latestCurrentRow by rememberUpdatedState(currentRow)
    var followCurrent by remember(state.queueId) { mutableStateOf(true) }
    var followedRow by remember(state.queueId) { mutableStateOf<Int?>(null) }
    LaunchedEffect(listState, state.queueId) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) followCurrent = false
            else if ((interaction is DragInteraction.Stop || interaction is DragInteraction.Cancel) &&
                listState.firstVisibleItemIndex == latestCurrentRow && listState.firstVisibleItemScrollOffset == 0
            ) {
                // 当前项处未实际浏览的边界手势不关闭跟随；回看其他歌曲后仍保留用户位置。
                followCurrent = true
            }
        }
    }
    LaunchedEffect(isVisible, state.queueId) {
        if (isVisible) followCurrent = true
    }

    val showTrackCard = !besideTransport && !compactHeader
    val position = "${(currentRow + 1).coerceAtLeast(0)} / ${state.queue.size}"
    @Composable
    fun CloseQueue() {
        IconButton(onClick = onClose, modifier = Modifier.size(QueueActionSize)) {
            Icon(MeloraIcons.ChevronDown, contentDescription = "收起播放队列", tint = FullPlayerTextMuted)
        }
    }
    @Composable
    fun ClearQueue() {
        TextButton(
            onClick = { queueToClear = state.queueId to state.queueRevision },
            enabled = state.queue.isNotEmpty(),
            modifier = Modifier.size(QueueActionSize),
            contentPadding = PaddingValues(0.dp),
        ) {
            Text(
                text = "清除",
                style = if (compactHeader) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                color = if (state.queue.isEmpty()) FullPlayerTextMuted.copy(alpha = 0.4f) else FullPlayerTextMuted,
                maxLines = 1,
            )
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = horizontalPadding),
    ) {
        // 顶部返回提示
        if (showTrackCard) Text(
            text = "收起播放队列",
            style = MaterialTheme.typography.labelSmall,
            color = FullPlayerTextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                // 宽屏外层已经避开状态栏，右上角另有独立的收起播放页按钮。
                .padding(horizontal = if (expanded) QueueActionSize else 0.dp)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onClose,
                )
                .padding(vertical = if (expanded) 24.dp else 12.dp),
        )

        // 当前播放曲目卡片
        if (current != null && showTrackCard) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = FullPlayerCardSurface,
                border = if (MeloraAppearance.isEInk) MeloraAppearance.cardBorder else null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AnimatedContent(
                    targetState = current,
                    contentKey = { it.audioUid },
                    transitionSpec = {
                        (fadeIn(if (motionEnabled) tween(180) else snap()) togetherWith
                            fadeOut(if (motionEnabled) tween(120) else snap())).using(null)
                    },
                    label = "queueCurrentTrack",
                ) { displayed ->
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SongArtwork(displayed.artwork, Modifier.size(46.dp), cornerRadius = 8)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp),
                        ) {
                            Text(
                                text = displayed.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = FullPlayerTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOfNotNull(displayed.artist, displayed.album.takeIf { !it.isNullOrBlank() })
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = FullPlayerTextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        if (showTrackCard) Spacer(Modifier.height(14.dp))

        // 单栏短窗不再重复当前曲卡片。窄栏标题与计数上下排，给收起和清除各留 48dp。
        if (!dockActions) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (compactHeader) 0.dp else QueueContentInset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (compactHeader) CloseQueue() else {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        if (besideTransport) CloseQueue()
                        Text(
                            position, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = FullPlayerTextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Column(if (compactHeader) Modifier.weight(1f) else Modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "播放队列", style = MaterialTheme.typography.titleMedium,
                        color = FullPlayerTextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (compactHeader) Text(position, style = MaterialTheme.typography.bodySmall,
                        color = FullPlayerTextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (compactHeader) ClearQueue() else Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    ClearQueue()
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        // 末项的布局至少占满可视高度，歌曲行本身仍自然测量、置顶且只响应自身范围的点击。
        // 留白在同一次测量内确定，不把行高回写为列表padding，最后一首靠顶后也不能继续空滚。
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewportHeight = maxHeight
            // 极矮的横屏仍可从共享播放栏收起队列，余下操作移到侧边，曲目列表独占整栏高度。
            if (dockActions) {
                Column(
                    Modifier.align(Alignment.CenterEnd).width(QueueActionSize).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ClearQueue()
                    Text(
                        position, modifier = Modifier.semantics { contentDescription = "播放队列，$position" },
                        style = MaterialTheme.typography.bodySmall, color = FullPlayerTextMuted, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val list = Modifier.fillMaxSize().padding(end = if (dockActions) QueueActionSize + 4.dp else 0.dp)
            LaunchedEffect(isVisible, state.queueId, followCurrent, currentRow, currentRowKey, order, motionEnabled, maxHeight) {
                if (!isVisible || currentRow < 0) {
                    followedRow = null
                    return@LaunchedEffect
                }
                if (!followCurrent) return@LaunchedEffect
                val alreadyAligned = listState.firstVisibleItemIndex == currentRow &&
                    listState.firstVisibleItemScrollOffset == 0 &&
                    listState.layoutInfo.visibleItemsInfo.any { it.index == currentRow && it.key == currentRowKey }
                if (alreadyAligned) {
                    // 边界拖动结束只恢复跟随；无变化的requestScrollToItem也会取消fling，
                    // 不能在此打断列表释放overscroll的流程。核对key以免数据变化时误认旧锚点。
                    followedRow = currentRow
                    return@LaunchedEffect
                }
                val animate = motionEnabled && followedRow != null && followedRow != currentRow &&
                    abs(currentRow - listState.firstVisibleItemIndex) <= 3
                followedRow = currentRow
                // 新目标会取消上一段跟随；用户拖动由列表滚动互斥和followCurrent共同接管。
                if (animate) listState.animateScrollToItem(currentRow)
                else listState.requestScrollToItem(currentRow)
            }
            if (state.queue.isEmpty()) {
                Box(
                    modifier = list,
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "播放队列为空",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = FullPlayerTextMuted,
                        )
                        Text(
                            text = "去发现更多好音乐吧",
                            fontSize = 13.sp,
                            color = FullPlayerTextMuted.copy(alpha = 0.6f),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = list.queueEdgeFade(listState, currentRow, motionEnabled)
                        .testTag("playback-queue-list"),
                ) {
                    items(order, key = { rowKeys[it] }) { index ->
                        val track = state.queue[index]
                        val isCurrent = index == state.currentIndex
                        val selectionColor by animateColorAsState(
                            if (isCurrent) LocalPlayerColors.current.queueSelected else Color.Transparent,
                            if (motionEnabled) tween(160) else snap(), label = "queueSelection",
                        )
                        Box(
                            modifier = Modifier.fillMaxWidth()
                                .then(if (index == order.lastOrNull()) Modifier.heightIn(min = viewportHeight) else Modifier)
                                .animateItem(
                                    fadeInSpec = if (motionEnabled) tween(140) else null,
                                    placementSpec = if (motionEnabled) spring(dampingRatio = 1f, stiffness = 550f) else null,
                                    fadeOutSpec = if (motionEnabled) tween(100) else null,
                                ),
                        ) {
                            Surface(
                                onClick = { onSelect(index) },
                                shape = RoundedCornerShape(14.dp),
                                color = selectionColor,
                                modifier = Modifier.fillMaxWidth()
                                    .testTag("queue-track-$index")
                                    .semantics { selected = isCurrent },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = if (dockActions) 4.dp else QueueContentInset, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val titleColor = FullPlayerTextPrimary
                                            if (isCurrent) {
                                                PlaybackBars(
                                                    advancing = state.positionAdvancing,
                                                    color = titleColor,
                                                    motionEnabled = isVisible && motionEnabled,
                                                )
                                            }
                                            Text(
                                                text = track.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = titleColor,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = track.artist,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = FullPlayerTextMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemove(index) },
                                        modifier = Modifier.size(QueueActionSize).testTag("queue-remove-$index"),
                                    ) {
                                        Icon(
                                            MeloraIcons.Minus,
                                            contentDescription = "移除",
                                            tint = FullPlayerTextMuted,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!dockActions) Spacer(Modifier.height(10.dp))

        // 底部循环模式胶囊
        if (!besideTransport) Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Surface(
                onClick = { PlaybackController.cycleMode() },
                shape = RoundedCornerShape(20.dp),
                color = FullPlayerCardSurface,
                border = if (MeloraAppearance.isEInk) MeloraAppearance.cardBorder else null,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = state.mode.controlIcon,
                        contentDescription = null,
                        tint = FullPlayerTextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = when (state.mode) {
                            PlayMode.List -> "列表循环模式"
                            PlayMode.Single -> "单曲循环模式"
                            PlayMode.Shuffle -> "随机播放模式"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = FullPlayerTextPrimary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }

    // 清空播放队列二次确认抽屉
    queueToClear?.let { (queueId, revision) ->
        WithMeloraSheetTheme(darkTheme = LocalPlayerColors.current.isDark) {
            MeloraConfirmSheet(
                title = "清空播放队列",
                message = "清空后将移除队列中的全部歌曲并停止当前播放。",
                confirmText = "清空",
                onDismiss = { queueToClear = null },
                onConfirm = {
                    queueToClear = null
                    PlaybackController.clearQueueIfCurrent(queueId, revision)
                },
            )
        }
    }
}
