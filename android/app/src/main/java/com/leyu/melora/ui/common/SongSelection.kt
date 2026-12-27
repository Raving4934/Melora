package com.leyu.melora.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.Downloader
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.theme.MeloraAppearance

internal val CompactSongActionSize = 36.dp

/** 在线与本地行尾共用一个进度；每帧只更新图层，文字和封面不随淡入淡出重组。 */
@Composable
internal fun SongRowSelectionAction(
    selectionMode: Boolean,
    selected: Boolean,
    onMore: (() -> Unit)?,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalMore: Boolean = false,
    enabled: Boolean = true,
) {
    val progress = selectionTransition(selectionMode, durationMillis = 180)
    val glyphs: @Composable () -> Unit = {
        if (onMore != null && (!selectionMode || progress != null)) {
            Icon(
                if (horizontalMore) MeloraIcons.More else MeloraIcons.MoreVertical,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(20.dp)
                    .then(if (progress == null) Modifier else Modifier.graphicsLayer { alpha = 1f - progress.value }),
            )
        }
        if (selectionMode || progress != null) {
            val colors = MaterialTheme.colorScheme
            Box(
                Modifier.size(22.dp)
                    .then(if (progress == null) Modifier else Modifier.graphicsLayer { alpha = progress.value })
                    .clip(CircleShape)
                    .background(if (selected) colors.primary else Color.Transparent)
                    .border(1.5.dp, if (selected) colors.primary else TextMuted.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Icon(MeloraIcons.Check, null, tint = colors.onPrimary, modifier = Modifier.size(14.dp))
            }
        }
    }
    // 两个图形只负责绘制，共用一个点击入口；退场中的勾选圈不能挡住“更多”。
    Box(modifier.size(CompactSongActionSize), contentAlignment = Alignment.Center) {
        if (selectionMode || onMore != null) {
            IconButton(
                onClick = { if (selectionMode) onToggle() else onMore?.invoke() },
                enabled = enabled,
                modifier = Modifier.fillMaxSize().semantics {
                    contentDescription = if (selectionMode) "选择歌曲" else "更多"
                    if (selectionMode) {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(selected)
                    }
                },
            ) { glyphs() }
        } else glyphs() // 无操作时保持空位，但不截断父歌曲行的点击。
    }
}

/** 按歌曲身份选择；分页重叠或列表更新时，操作仅作用于当前仍存在的歌曲。 */
@Stable
internal class SongSelectionState {
    var active by mutableStateOf(false)
        private set
    var selectedUids by mutableStateOf<Set<String>>(emptySet())
        private set

    fun start() { selectedUids = emptySet(); active = true }
    fun finish() { active = false; selectedUids = emptySet() }
    fun toggle(uid: String) {
        selectedUids = if (uid in selectedUids) selectedUids - uid else selectedUids + uid
    }
    fun allSelected(songs: List<OnlineSong>): Boolean = songs.isNotEmpty() && songs.all { it.audioUid in selectedUids }

    fun toggleAll(songs: List<OnlineSong>) = toggleAll(songs.mapTo(linkedSetOf()) { it.audioUid })

    fun toggleAll(available: Set<String>) {
        selectedUids = if (selectedUids.containsAll(available)) emptySet() else available
    }
    fun selectedSongs(songs: List<OnlineSong>): List<OnlineSong> =
        songs.filter { it.audioUid in selectedUids }.distinctBy { it.audioUid }
}

@Composable
internal fun SongSelectionTopBar(
    selection: SongSelectionState,
    songs: List<OnlineSong>,
    modifier: Modifier = Modifier,
    inline: Boolean = false,
    normal: @Composable () -> Unit,
) {
    // 收藏页只在播放工具行内切换，两个状态共用同一高度，避免列表随交叉淡化跳动。
    val bar = if (inline) {
        Modifier.fillMaxWidth().height(with(LocalDensity.current) { maxOf(44.dp, 22.sp.toDp() + 12.dp) })
    } else Modifier
    Crossfade(
        targetState = selection.active,
        modifier = bar,
        animationSpec = tween(if (MeloraAppearance.isEInk) 0 else 180),
        label = "batchTopBar",
    ) { batch ->
        if (!batch) {
            normal()
        } else {
            // 三槽位布局：左「全选」与列表内容左缘对齐，标题绝对居中，右关闭与列表内容右缘对齐
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                BoxWithConstraints(modifier.fillMaxWidth().height(chromeTitleHeight())) {
                    // 给两侧各预留「取消全选」的宽度，大字号窄窗也能保持计数居中。
                    val labelSize = with(LocalDensity.current) {
                        val digits = songs.size.toString().length
                        val units = (if (inline) 13f else 14f) + digits * 0.65f
                        minOf(15.sp.toDp(), (maxWidth - 48.dp).coerceAtLeast(1.dp) / units).toSp()
                    }
                    val count = selection.selectedSongs(songs).size
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 16.dp)
                            .sizeIn(minWidth = (maxWidth / 4).coerceIn(48.dp, 88.dp), minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                indication = null, interactionSource = remember { MutableInteractionSource() },
                            ) { selection.toggleAll(songs) }
                            .padding(end = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            if (selection.allSelected(songs)) "取消全选" else "全选",
                            fontSize = labelSize, fontWeight = FontWeight.SemiBold, color = BrandBlue,
                            maxLines = 1, softWrap = false,
                        )
                    }
                    Text(
                        if (inline) "已选 $count 首" else "已选中 $count 项",
                        fontSize = labelSize, fontWeight = FontWeight.SemiBold, color = TextMain,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = if (inline) 6.5.dp else 10.5.dp)
                            .size(if (inline) 44.dp else 36.dp)
                            .clip(CircleShape)
                            .clickable(
                                indication = null, interactionSource = remember { MutableInteractionSource() },
                            ) { selection.finish() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(26.dp).clip(CircleShape).background(MeloraAppearance.softFill),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(MeloraIcons.Close, "退出批量管理", tint = TextSub, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SongSelectionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(34.dp)) {
        Icon(MeloraIcons.MultiSelect, "批量管理", tint = if (enabled) TextSub else TextMuted, modifier = Modifier.size(20.dp))
    }
}

/** 歌单与收藏共用操作条；收藏页只改变第一项的明确操作，不使用 toggle 批量反转。 */
@Composable
internal fun SongBatchActionsBar(
    selection: SongSelectionState,
    songs: List<OnlineSong>,
    removeFavorites: Boolean = false,
) {
    val context = LocalContext.current
    var addToPlaylist by remember { mutableStateOf<List<OnlineSong>?>(null) }
    var savingFavorites by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = selection.active,
        enter = if (MeloraAppearance.isEInk) EnterTransition.None
            else fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 2 },
        exit = if (MeloraAppearance.isEInk) ExitTransition.None
            else fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 2 },
    ) {
        val selected = selection.selectedSongs(songs)
        val enabled = selected.isNotEmpty() && !savingFavorites
        SongBatchActionRow {
            BatchAction(
                MeloraIcons.favorite(removeFavorites),
                if (removeFavorites) "取消收藏" else "收藏", enabled,
            ) {
                if (savingFavorites) return@BatchAction
                savingFavorites = true
                val requested = selection.selectedUids
                submitLibraryWrite(onCompletion = { result ->
                    savingFavorites = false
                    result.onSuccess { changed ->
                        PlaybackController.postMessage(context, when {
                            removeFavorites -> "已取消收藏 $changed 首"
                            changed == 0 -> "所选歌曲已在收藏中"
                            else -> "已收藏 $changed 首"
                        })
                        if (selection.selectedUids === requested) selection.finish()
                    }
                }) {
                    UserLibrary.setFavorites(selected, favorite = !removeFavorites)
                }
            }
            BatchAction(DuotoneIcons.PlaylistAdd, "添加到歌单", enabled) { addToPlaylist = selected }
            BatchAction(MeloraIcons.Queue, "加入播放队列", enabled) {
                PlaybackController.addToQueue(context, selected.map(UiTrack::fromOnline))
                selection.finish()
            }
            BatchAction(DuotoneIcons.Download, "下载", enabled) {
                val count = Downloader.enqueue(context, selected)
                PlaybackController.postMessage(context, "已提交 $count 首下载请求")
                selection.finish()
            }
        }
    }
    addToPlaylist?.let { selected ->
        AddToPlaylistSheet(selected, onAdded = selection::finish, onDismiss = { addToPlaylist = null })
    }
}

@Composable
internal fun SongBatchActionRow(content: @Composable RowScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(chromeHeaderColor())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
    ) {
        HorizontalDivider(color = DividerSoft, thickness = 0.6.dp)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(vertical = 6.dp), content = content)
        }
    }
}

@Composable
internal fun RowScope.BatchAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(
            enabled = enabled, indication = null, interactionSource = remember { MutableInteractionSource() },
        ) { onClick() }.padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = if (enabled) BrandBlue else TextMuted.copy(alpha = 0.45f), modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(
            label, fontSize = 11.sp, fontWeight = FontWeight.Medium,
            color = if (enabled) TextMain else TextMuted.copy(alpha = 0.55f),
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
    }
}
