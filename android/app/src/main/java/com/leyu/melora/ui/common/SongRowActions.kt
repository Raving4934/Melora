package com.leyu.melora.ui.common

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.tagExtension
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.theme.MeloraAppearance

internal val SongActionWidth = 48.dp

@Composable
internal fun hasWideSongActions(): Boolean =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() >= 520.dp }

/** 先扣掉序号、封面和行内边距，再按实际栏宽与字号决定快捷操作和时长列。 */
@Composable
internal fun SongActionSlot(
    compact: @Composable () -> Unit,
    moreOnly: Boolean = false,
    expanded: @Composable (Dp) -> Unit,
) {
    if (!hasWideSongActions()) {
        compact()
        return
    }
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val required = if (moreOnly) SongActionWidth + 172.dp * scale else SongActionWidth * 3 + 228.dp * scale
    BoxWithConstraints {
        if (maxWidth < required) {
            compact()
        } else {
            val durationWidth = 52.dp * scale + 16.dp
            expanded(if ((moreOnly || isWideSongListWindow()) && maxWidth >= required + durationWidth) durationWidth else 0.dp)
        }
    }
}

@Composable
internal fun SongRowActions(
    selectionMode: Boolean,
    selected: Boolean,
    onMore: (() -> Unit)?,
    onToggle: () -> Unit,
    local: LocalSong?,
    isFavorite: Boolean = false,
    compactWithDuration: Boolean = false,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onDeleteLocal: (() -> Unit)? = null,
    beforeMore: (@Composable () -> Unit)? = null,
    beforeQuickActions: (@Composable () -> Unit)? = null,
    actionsEnabled: () -> Boolean = { true },
    song: () -> OnlineSong,
) {
    val enabled = actionsEnabled()
    val guardedMore = onMore?.let { action -> { if (actionsEnabled()) action() } }
    val compact: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            beforeQuickActions?.invoke()
            if (isFavorite && !selectionMode) {
                Icon(
                    MeloraIcons.HeartFilled, null, Modifier.padding(end = 6.dp).size(14.dp),
                    tint = if (MeloraAppearance.isEInk) AccentRed else AccentRed.copy(alpha = 0.82f),
                )
            }
            beforeMore?.invoke()
            if (onMore != null || selectionMode) SongRowSelectionAction(
                selectionMode, selected, guardedMore, onToggle,
                modifier = if (beforeMore == null) Modifier else Modifier.width(SongActionWidth),
                enabled = enabled,
            )
        }
    }
    if (onMore == null || (compactWithDuration && local == null && !isWideSongListWindow())) {
        compact()
        return
    }
    SongActionSlot(compact, moreOnly = compactWithDuration) { durationWidth ->
        val item = remember(song) { song() }
        val state = LocalSongListState.current
        // 双列曲库和听书沿用各自的完整菜单，避免收起快捷按钮后丢失操作。
        val usePopup = isWideSongListWindow() && !compactWithDuration
        val favorite = isFavorite || item.audioUid in state.favorites.value
        var open by remember(item.audioUid, local?.uri, selectionMode, usePopup, enabled) { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!selectionMode) {
                beforeQuickActions?.invoke()
                if (durationWidth > 0.dp && beforeQuickActions == null) {
                    val duration = remember(item.interval) {
                        val seconds = item.intervalSeconds
                        if (seconds > 0) LocalSong.formatDuration(seconds.toLong()) else "—"
                    }
                    Text(
                        duration,
                        modifier = Modifier.width(durationWidth).padding(end = 16.dp),
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        fontSize = 12.sp, color = TextSub, textAlign = TextAlign.End, maxLines = 1,
                    )
                }
                if (!compactWithDuration) SongQuickActions(item, favorite, actionsEnabled = actionsEnabled)
            }
            beforeMore?.invoke()
            Box {
                val showMore = if (usePopup) ({ if (actionsEnabled()) open = true }) else guardedMore
                SongRowSelectionAction(
                    selectionMode, selected, showMore, onToggle,
                    modifier = Modifier.size(SongActionWidth, 42.dp),
                    horizontalMore = compactWithDuration && local != null,
                    enabled = enabled,
                )
                if (usePopup && !selectionMode && enabled) {
                    val shape = RoundedCornerShape(16.dp)
                    val contentDensity = LocalDensity.current
                    val eInk = MeloraAppearance.isEInk
                    val light = !MeloraAppearance.isDark && !eInk
                    DropdownMenu(
                        expanded = open,
                        onDismissRequest = { open = false },
                        shape = shape,
                        containerColor = if (eInk) CardWhite else androidx.compose.ui.graphics.Color.Transparent,
                        tonalElevation = 0.dp,
                        modifier = Modifier
                            .glassPanel(
                                baseColor = if (light) com.leyu.melora.ui.theme.LightSheetFrost.base else CardWhite,
                                shape = shape,
                                frostTint = if (light) com.leyu.melora.ui.theme.LightSheetFrost.tint else androidx.compose.ui.graphics.Color.Unspecified,
                            )
                            .then(if (eInk) Modifier.border(MeloraAppearance.cardBorder, shape) else Modifier),
                    ) {
                        // Popup 使用独立窗口，菜单内容沿用列表在大屏上的显示比例。
                        CompositionLocalProvider(LocalDensity provides contentDensity) {
                            Column(Modifier.widthIn(min = 188.dp, max = 280.dp)) {
                                SongActions(
                                    item, local, favorite, popup = true,
                                    onRemoveFromPlaylist = onRemoveFromPlaylist, onDeleteLocal = onDeleteLocal,
                                    onAdd = { state.playlistTarget = item },
                                    afterClose = { action ->
                                        open = false
                                        if (actionsEnabled()) action()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 快捷操作的点击行为由行尾与手机抽屉共用。 */
@Composable
private fun SongQuickActions(
    song: OnlineSong,
    favorite: Boolean,
    afterClose: ((() -> Unit) -> Unit)? = null,
    actionsEnabled: () -> Boolean = { true },
) {
    val context = LocalContext.current
    @Composable fun QuickAction(icon: ImageVector, label: String, active: Boolean = false, click: () -> Unit) {
        if (afterClose == null) {
            val enabled = actionsEnabled()
            IconButton(
                onClick = { if (actionsEnabled()) click() },
                enabled = enabled,
                modifier = Modifier.size(SongActionWidth, 42.dp),
            ) {
                val tint = if (!enabled) TextMuted else if (active) AccentRed else TextSub
                Icon(icon, label, tint = tint, modifier = Modifier.size(19.dp))
            }
        } else {
            SheetAction(icon, label, active = active) { afterClose(click) }
        }
    }
    QuickAction(
        MeloraIcons.favorite(favorite),
        if (favorite) "取消收藏" else "收藏到我的列表",
        active = favorite,
    ) { submitLibraryWrite { UserLibrary.toggleFavorite(song) } }
    QuickAction(DuotoneIcons.NextInQueue, "下一首播放") {
        PlaybackController.addToQueueNext(context, UiTrack.fromOnline(song))
    }
}

/** 歌曲抽屉、下载记录和平板菜单共用操作入口。章节菜单由上层单独提供收藏和续听。 */
@Composable
internal fun SongActions(
    song: OnlineSong,
    local: LocalSong?,
    favorite: Boolean,
    downloadAllowed: Boolean = true,
    includeLibraryActions: Boolean = !song.isBookChapter,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onDeleteLocal: (() -> Unit)? = null,
    onAdd: () -> Unit,
    afterClose: (() -> Unit) -> Unit,
    popup: Boolean = false,
) {
    @Composable fun Action(
        icon: ImageVector,
        label: String,
        subtitle: String? = null,
        destructive: Boolean = false,
        opensPicker: Boolean = false,
        showArrow: Boolean = opensPicker,
        click: () -> Unit,
    ) {
        if (popup) {
            DropdownMenuItem(
                text = { Text(label, color = if (destructive) AccentRed else TextMain, fontSize = 14.sp) },
                leadingIcon = { Icon(icon, null, tint = if (destructive) AccentRed else TextSub, modifier = Modifier.size(19.dp)) },
                onClick = { afterClose(click) },
            )
        } else {
            SheetAction(icon, label, subtitle, showArrow = showArrow, destructive = destructive) {
                if (opensPicker) click() else afterClose(click)
            }
        }
    }
    if (includeLibraryActions) {
        if (!popup) SongQuickActions(song, favorite, afterClose)
        Action(DuotoneIcons.PlaylistAdd, "添加到歌单", opensPicker = true, click = onAdd)
    }
    val openSimilar = LocalOpenSimilarSongs.current
    if (openSimilar != null && song.canSeedSimilarSongs()) {
        Action(DuotoneIcons.Song, stringResource(R.string.recommendation_similar_title), showArrow = true) {
            openSimilar(song)
        }
    }
    if (downloadAllowed) {
        val state = LocalSongListState.current
        val upgrade = !song.isBookChapter && local != null
        Action(
            DuotoneIcons.Download,
            if (song.isBookChapter) "下载本集" else if (upgrade) "下载更高音质" else "下载音频",
            if (upgrade) "先检查音质提升，无更优版本不新增记录" else null,
        ) { state.downloadTarget = song to local }
    }
    if (onDeleteLocal != null && local != null && local.tagExtension() != null) {
        val editor = LocalSongListState.current.editor
        Action(DuotoneIcons.Rename, "编辑歌曲信息", "修改音频文件中的标签、歌词和封面") { editor.open(local) }
    }
    if (onRemoveFromPlaylist != null || onDeleteLocal != null) {
        if (popup) HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), color = DividerSoft)
        else SheetActionDivider()
    }
    if (onRemoveFromPlaylist != null) {
        Action(DuotoneIcons.Remove, "从歌单移除", "仅从此歌单列表中移除该歌曲",
            destructive = true, click = onRemoveFromPlaylist)
    }
    if (onDeleteLocal != null) {
        Action(DuotoneIcons.Trash, "永久删除", "从设备中删除该音频文件，无法恢复",
            destructive = true, click = onDeleteLocal)
    }
}
