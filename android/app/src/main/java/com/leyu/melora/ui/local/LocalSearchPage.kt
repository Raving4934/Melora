package com.leyu.melora.ui.local

import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.SheetActionDivider
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack


import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalSongsContent
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextMuted
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.currentMeloraSheetPalette

/** 本地搜索页：搜索框 + 结果列表；排序与列表页共用。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalSearchPage(
    content: LocalSongsContent?,
    queryState: TextFieldState,
    onCancel: () -> Unit,
    selection: SongSelectionState,
    onOpenSortSheet: () -> Unit,
    onMore: (LocalSong) -> Unit,
    onDeleteSelection: (List<LocalSong>) -> Unit,
    onAddToPlaylist: (List<OnlineSong>) -> Unit,
) {
    val songs = content?.songs.orEmpty()
    val context = LocalContext.current
    val playingLocalId = rememberPlayingLocalId(songs)
    val listState = rememberLazyListState()
    val query = queryState.text.toString()
    val filtered = remember(songs, query) { if (query.isBlank()) songs else songs.filter { it.matches(query) } }

    val hasActions = query.isNotBlank() && filtered.isNotEmpty()
    ChromeScaffold(
        expectedTopBarHeight = if (hasActions) 64.dp + LocalListActionsHeight else 64.dp,
        hasSecondaryRow = hasActions,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeHeaderColor()),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(21.dp))
                            .background(MeloraAppearance.softFill)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Search, contentDescription = null, tint = TextSub, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        val inputStyle = LocalTextStyle.current.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = TextMain,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        )
                        BasicTextField(
                            state = queryState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = inputStyle,
                            cursorBrush = SolidColor(BrandBlue),
                            modifier = Modifier.weight(1f),
                            decorator = { field ->
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                    if (query.isEmpty()) {
                                        Text(
                                            if (content == null) "搜索本地歌曲" else "在 ${songs.size} 首歌曲中搜索",
                                            style = inputStyle.copy(color = TextSub),
                                            maxLines = 1,
                                        )
                                    }
                                    field()
                                }
                            },
                        )
                        if (query.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(MeloraAppearance.chipBorderColor)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) { queryState.clearText() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "清空", tint = TextSub, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "取消",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = BrandBlue,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onCancel() }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    )
                }
                if (hasActions) {
                    LocalListHeader(
                        count = filtered.size,
                        songs = filtered,
                        selection = selection,
                        onPlayShuffle = {
                            PlaybackController.playQueue(
                                context,
                                filtered.shuffled().map { it.toOnlineSong() }.toUiTracks(),
                                0,
                                "local.search",
                            )
                        },
                        onOpenSortSheet = onOpenSortSheet,
                        onStartSelection = { selection.start() },
                    )
                }
            }
        },
        bottomBar = {
            LocalBatchActionsBar(
                selection = selection,
                songs = filtered,
                onDelete = onDeleteSelection,
                onAddToPlaylist = onAddToPlaylist,
            )
        },
    ) {
        when {
            content == null -> Box(Modifier.fillMaxSize())
            query.isBlank() -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Outlined.Inbox,
                        contentDescription = null,
                        tint = TextMuted.copy(alpha = 0.7f),
                        modifier = Modifier.size(56.dp),
                    )
                    Text(
                        "输入关键词搜索本地歌曲",
                        fontSize = 12.sp,
                        color = TextMuted,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
            filtered.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("未找到与「$query」相关的歌曲", fontSize = 13.sp, color = TextSub)
                }
            }
            else -> {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        // 与本地歌曲页完全一致的列表内边距；字母索引条悬浮覆盖，不挤占行宽
                        contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                    ) {
                        itemsIndexed(filtered, key = { _, song -> song.id }) { index, song ->
                            LocalSongRow(
                                song = song,
                                selectionMode = selection.active,
                                selected = song.localUid() in selection.selectedUids,
                                isCurrent = song.id == playingLocalId,
                                onClick = {
                                    if (selection.active) {
                                        selection.toggle(song.localUid())
                                    } else {
                                        PlaybackController.playTrack(context, UiTrack.fromOnline(song.toOnlineSong()))
                                    }
                                },
                                onMore = { onMore(song) },
                                onDelete = { onDeleteSelection(listOf(song)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private val LocalSortField.icon: ImageVector
    get() = when (this) {
        LocalSortField.FileName -> MeloraIcons.FileName
        LocalSortField.Artist -> MeloraIcons.Account
        LocalSortField.Year -> MeloraIcons.Calendar
        LocalSortField.Size -> MeloraIcons.Local
        LocalSortField.ModifiedAt -> MeloraIcons.History
        LocalSortField.AddedAt -> MeloraIcons.Clock
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LocalSortSheet(
    field: LocalSortField,
    ascending: Boolean,
    onFieldChange: (LocalSortField) -> Unit,
    onDirectionChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    val palette = currentMeloraSheetPalette()
    MeloraBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 8.dp, bottom = 12.dp),
        ) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SheetActionTitle(icon = null, title = "排序方式")
                Box {
                    Box(
                        Modifier.matchParentSize().padding(vertical = 5.dp)
                            .background(palette.segmentTrack.copy(alpha = if (palette.isEInk) 1f else 0.66f), CircleShape),
                    )
                    Row(Modifier.selectableGroup().padding(horizontal = 3.dp)) {
                        SortDirectionSegment(MeloraIcons.Ascending, "升序", ascending) { onDirectionChange(true) }
                        SortDirectionSegment(MeloraIcons.Descending, "降序", !ascending) { onDirectionChange(false) }
                    }
                }
            }
            SheetActionDivider()
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                LocalSortField.entries.forEach { option ->
                    val selected = field == option
                    val tint = if (selected) palette.brand else palette.textMain
                    Surface(
                        selected = selected,
                        onClick = {
                            closeSheet {
                                onFieldChange(option)
                                onDismiss()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = Color.Transparent,
                        border = if (selected && palette.isEInk) BorderStroke(1.dp, palette.textMain) else null,
                        modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton },
                    ) {
                        Row(
                            Modifier.heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(option.icon, null, Modifier.size(22.dp),
                                tint = if (selected) tint else palette.textSub)
                            Text(option.label, Modifier.weight(1f), fontSize = 15.sp,
                                fontWeight = FontWeight.Medium, color = tint)
                            Box(Modifier.size(20.dp)) {
                                if (selected) Icon(MeloraIcons.Check, "已选", Modifier.fillMaxSize(), tint = tint)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortDirectionSegment(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = currentMeloraSheetPalette()
    val tint = when {
        !selected -> palette.textSub
        palette.isEInk -> Color.White
        else -> palette.brand
    }
    val thumb = when {
        !selected -> Color.Transparent
        palette.isEInk -> Color.Black
        else -> palette.segmentThumb
    }
    // 外层保留 48dp 触区，按压和焦点反馈只绘制在内层胶囊中。
    val interactions = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .selectable(
                selected = selected,
                interactionSource = interactions,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(vertical = 8.dp)
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            .background(thumb)
            .indication(interactions, LocalIndication.current)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(15.dp), tint = tint)
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}
