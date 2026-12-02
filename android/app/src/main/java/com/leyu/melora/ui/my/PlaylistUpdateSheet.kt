package com.leyu.melora.ui.my

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.PlaylistSyncPreview
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.PlaylistImportProgress
import com.leyu.melora.playback.sdk.PlaylistImportResult
import com.leyu.melora.playback.sdk.PlaylistImporter
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraSheetHandle
import com.leyu.melora.ui.common.MeloraSheetList
import com.leyu.melora.ui.common.MeloraWaitingIndicator
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.theme.DarkGlass
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.MeloraThemePalette
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistUpdateSheet(
    playlist: UserLibrary.UserPlaylist,
    onDismiss: () -> Unit,
    onUpdated: (UserLibrary.UserPlaylist) -> Unit,
    currentPlaylist: () -> UserLibrary.UserPlaylist? = { UserLibrary.playlists.value.firstOrNull { it.id == playlist.id } },
    readPlaylist: suspend (Context, String, (PlaylistImportProgress) -> Unit) -> PlaylistImportResult = PlaylistImporter::load,
    commit: suspend (PlaylistSyncPreview) -> UserLibrary.UserPlaylist = UserLibrary::commitPlaylistSync,
) {
    val context = LocalContext.current
    val currentProvider by rememberUpdatedState(currentPlaylist)
    val reader by rememberUpdatedState(readPlaylist)
    val committer by rememberUpdatedState(commit)
    val controller = remember(playlist.id) {
        PlaylistUpdateController({ currentProvider() }, { input, progress -> reader(context, input, progress) }, { committer(it) })
    }
    val sheet = rememberMeloraBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { !controller.state.value.saving })
    val closeSheet = rememberSheetDismiss(sheet)
    MeloraBottomSheet(onDismissRequest = onDismiss, sheetState = sheet,
        dragHandle = { MeloraSheetHandle(bottomPadding = 14.dp) }) {
        PlaylistUpdateContent(playlist, controller,
            onDismiss = { closeSheet(onDismiss) },
            onUpdated = { updated -> closeSheet { onUpdated(updated) } })
    }
}

/** 独立更新入口和导入后的更新共用正文，窗体与退场由各自宿主统一管理。 */
@Composable
internal fun PlaylistUpdateContent(
    playlist: UserLibrary.UserPlaylist,
    controller: PlaylistUpdateController,
    onDismiss: () -> Unit,
    onUpdated: (UserLibrary.UserPlaylist) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = currentMeloraSheetPalette()
    val state by controller.state.collectAsStateWithLifecycle()
    var sourceExpanded by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val source = playlist.importSource
    val dismiss = { if (!controller.state.value.saving) { job?.cancel(); onDismiss() } }
    fun read() {
        if (job?.isActive == true) return
        job = scope.launch { controller.read() }
    }
    val actions = playlistUpdateActions(state, canRead = source != null)
    val preview = state.preview
    val contentState = rememberLazyListState()
    LaunchedEffect(state.loading, state.saving, preview, state.error) {
        // A retry/save can finish while the user is at the end of a long diff.
        // Bring the new status (especially a failure) back into view.
        contentState.scrollToItem(0)
    }
    fun act(action: PlaylistUpdateAction) {
        when (action) {
            PlaylistUpdateAction.DISMISS -> dismiss()
            PlaylistUpdateAction.READ -> read()
            PlaylistUpdateAction.CONFIRM -> if (job?.isActive != true) {
                job = scope.launch { controller.confirm()?.let(onUpdated) }
            }
        }
    }

    val heroBg = when {
        palette.isEInk -> Color.White
        palette.isDark -> DarkGlass.card
        else -> Color.White
    }
    val heroBorder = when {
        palette.isEInk -> palette.cardBorder
        palette.isDark -> BorderStroke(0.6.dp, DarkGlass.border)
        else -> BorderStroke(0.6.dp, Color(0x140F172A))
    }
    val amberBg = when {
        palette.isEInk -> Color.White
        palette.isDark -> Color(0x14FBBF24)
        else -> Color(0xFFFFFBEB)
    }
    val amberIconBg = when {
        palette.isEInk -> Color.White
        palette.isDark -> Color(0x24FBBF24)
        else -> Color(0xFFFEF3C7)
    }
    val amberBorder = when {
        palette.isEInk -> palette.cardBorder
        palette.isDark -> BorderStroke(0.6.dp, Color(0x38FBBF24))
        else -> BorderStroke(0.6.dp, Color(0x47F59E0B))
    }
    val amberFg = when {
        palette.isEInk -> Color.Black
        palette.isDark -> Color(0xFFFBBF24)
        else -> Color(0xFFB45309)
    }
    val amberTitleFg = when {
        palette.isEInk -> Color.Black
        palette.isDark -> Color(0xFFFDE68A)
        else -> Color(0xFF92400E)
    }
    val errorBg = when {
        palette.isEInk -> Color.White
        palette.isDark -> palette.accent.copy(alpha = 0.12f)
        else -> Color(0xFFFEF2F2)
    }
    val errorIconBg = when {
        palette.isEInk -> Color.White
        palette.isDark -> palette.accent.copy(alpha = 0.22f)
        else -> palette.tintRed
    }
    val softCardBg = when {
        palette.isEInk -> Color.White
        palette.isDark -> DarkGlass.card
        else -> LightSheetFrost.card
    }
    val softCardBorder = when {
        palette.isEInk -> palette.cardBorder
        palette.isDark -> BorderStroke(0.6.dp, DarkGlass.border)
        else -> LightSheetFrost.cardBorder
    }

    // 固定标题与操作区，正文独立滚动；状态卡保留最小高度，避免读取/完成时跳位。
    MeloraSheetList(
        modifier = Modifier.fillMaxWidth().imePadding().heightIn(max = 600.dp)
            .padding(horizontal = 20.dp)
            .semantics { paneTitle = "从原歌单更新" }
            .testTag("playlist-sync-sheet"),
        listModifier = Modifier.testTag("playlist-sync-content"),
        state = contentState,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 4.dp),
        header = {
            PlaylistSheetHeader(Icons.Outlined.Refresh, "从原歌单更新",
                "先预览变化，再确认保存")
            Spacer(Modifier.height(14.dp))
        },
        actions = {
            PlaylistSheetActions(
                onSecondary = { act(actions.secondary) }, onConfirm = { act(actions.primary) },
                confirmText = actions.primaryLabel, confirmEnabled = actions.primaryEnabled,
                secondaryEnabled = actions.secondaryEnabled, secondaryText = actions.secondaryLabel,
                submitTag = "playlist-sync-submit",
                secondaryWeight = 1f,
                primaryWeight = 1f,
                modifier = Modifier.padding(top = 14.dp, bottom = 16.dp).testTag("playlist-sync-actions"),
            )
        },
    ) {
        item("playlist") {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = heroBg,
                border = heroBorder,
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("playlist-sync-summary"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val artworkShape = RoundedCornerShape(10.dp)
                        SongArtwork(
                            playlist.songs.firstOrNull()?.img,
                            modifier = Modifier.size(48.dp)
                                .clip(artworkShape)
                                .border(0.5.dp, palette.chipBorderColor, artworkShape),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                playlist.name,
                                color = palette.textMain,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val platform = if (source == null) "本地歌单" else sourceAliasDisplay(source.source, source.platformName)
                            Text(
                                "$platform · ${playlist.songs.size} 首",
                                color = palette.textSub,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    HorizontalDivider(
                        thickness = 0.6.dp,
                        color = palette.divider,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )

                    val statusBg = if (state.error != null) errorBg else Color.Transparent
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(statusBg)
                            .heightIn(min = 104.dp)
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .then(if (preview != null) Modifier.testTag("playlist-sync-preview") else Modifier),
                        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    ) {
                        when {
                            state.busy -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier.playlistIconWell(palette, palette.iconWell(palette.tintBlue)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        MeloraWaitingIndicator(Modifier.size(16.dp), color = palette.brand, strokeWidth = 2.dp)
                                    }
                                    Text(
                                        if (state.saving) "正在保存更新" else "正在对比原歌单",
                                        color = palette.textMain,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Text(
                                    if (state.saving) "请稍候，保存完成后自动关闭。" else state.progress?.let {
                                        "第 ${it.page} 页 · 已读取 ${it.loaded}${it.total?.let { total -> " / $total" }.orEmpty()} 首"
                                    } ?: "读取完成后会展示变化，不会直接修改本地歌单。",
                                    color = palette.textSub,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                            state.error != null -> {
                                StatusHeading(
                                    palette = palette,
                                    icon = Icons.Rounded.ErrorOutline,
                                    iconBg = errorIconBg,
                                    iconTint = palette.accent,
                                    title = "暂未完成更新",
                                )
                                Text(
                                    state.error!!,
                                    color = palette.accent,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    modifier = Modifier.testTag("playlist-sync-error"),
                                )
                            }
                            preview == null -> {
                                StatusHeading(
                                    palette = palette,
                                    icon = Icons.Outlined.Sync,
                                    iconBg = palette.iconWell(palette.tintBlue),
                                    iconTint = palette.brand,
                                    title = "查看这次有哪些变化",
                                )
                                Text(
                                    "读取原歌单，预览新增和移除的歌曲，再决定是否更新。",
                                    color = palette.textSub,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                            !preview.hasChanges && preview.isPartial -> {
                                StatusHeading(
                                    palette = palette,
                                    icon = Icons.Rounded.WarningAmber,
                                    iconBg = amberIconBg,
                                    iconTint = amberFg,
                                    title = "部分更新 · 暂无可保存变化",
                                )
                                Text(
                                    "已读取内容无变化，仍有信息未读全，可重新读取确认。",
                                    color = palette.textSub,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                            !preview.hasChanges -> {
                                StatusHeading(
                                    palette = palette,
                                    icon = Icons.Rounded.CheckCircle,
                                    iconBg = palette.iconWell(palette.tintBlue),
                                    iconTint = palette.brand,
                                    title = "歌单已是最新",
                                )
                                Text(
                                    "与原歌单一致，无需更新。",
                                    color = palette.textSub,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                            else -> {
                                StatusHeading(
                                    palette = palette,
                                    icon = if (preview.isPartial) Icons.Rounded.WarningAmber else Icons.Outlined.Sync,
                                    iconBg = if (preview.isPartial) amberIconBg else palette.iconWell(palette.tintBlue),
                                    iconTint = if (preview.isPartial) amberFg else palette.brand,
                                    title = "${if (preview.isPartial) "部分更新预览" else "更新预览"} · 更新后 ${preview.updated.songs.size} 首",
                                )
                                val addedPillBg = when {
                                    palette.isEInk -> Color.White
                                    palette.isDark -> DarkGlass.selectedFill
                                    else -> Color(0xFFEFF4FE)
                                }
                                val removedActive = preview.removed.isNotEmpty()
                                val removedPillBg = when {
                                    palette.isEInk -> Color.White
                                    !removedActive -> palette.softFill
                                    palette.isDark -> palette.accent.copy(alpha = 0.16f)
                                    else -> Color(0xFFFEF2F2)
                                }
                                ChangeCounts {
                                    StatPill(
                                        text = "新增 ${preview.added.size} 首",
                                        bg = addedPillBg,
                                        fg = if (palette.isEInk) Color.Black else palette.brand,
                                        border = if (palette.isEInk) palette.chipBorder else null,
                                    )
                                    StatPill(
                                        text = "移除 ${preview.removed.size} 首",
                                        bg = removedPillBg,
                                        fg = when {
                                            palette.isEInk -> Color.Black
                                            removedActive -> palette.accent
                                            else -> palette.textSub
                                        },
                                        border = if (palette.isEInk) palette.chipBorder else null,
                                    )
                                }
                                if (preview.added.isEmpty() && preview.removed.isEmpty()) {
                                    Text(
                                        if (preview.sourceOrderApplied) "歌曲数量未变，将更新顺序、歌曲信息或来源记录。"
                                        else "歌曲数量未变，将保存已读取的歌曲信息或更新记录。",
                                        color = palette.textSub,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (preview?.isPartial == true) {
            item("partial-note") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = amberBg,
                    border = amberBorder,
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth().testTag("playlist-sync-partial-note"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            tint = amberFg,
                            modifier = Modifier.padding(top = 2.dp).size(16.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            preview.warning?.let {
                                Text(
                                    it,
                                    color = amberTitleFg,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    lineHeight = 18.sp,
                                )
                            }
                            Text(
                                if (preview.deletionsDeferred && preview.sourceOrderApplied) {
                                    "歌曲列表已读完，但部分歌曲无法识别。已识别歌曲按原歌单顺序排列，其他旧歌保留在后面，本次不移除旧歌。"
                                } else if (preview.deletionsDeferred) {
                                    "原歌单尚未读全，本次保留旧歌和现有顺序，只添加已读取的新歌并更新已有信息。"
                                } else {
                                    "歌曲名单已读全。缺少信息的旧歌保留原信息，移除操作仅依据已确认的歌曲名单。"
                                },
                                color = palette.textSub,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }
        }
        if (preview?.firstBinding == true) {
            item("binding-note") {
                val infoBg = when {
                    palette.isEInk -> Color.White
                    palette.isDark -> DarkGlass.card
                    else -> Color(0xFFEFF4FE)
                }
                val infoBorder = when {
                    palette.isEInk -> palette.cardBorder
                    palette.isDark -> BorderStroke(0.6.dp, DarkGlass.border)
                    else -> BorderStroke(0.6.dp, palette.brand.copy(alpha = 0.16f))
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = infoBg,
                    border = infoBorder,
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            tint = palette.brand,
                            modifier = Modifier.padding(top = 2.dp).size(16.dp),
                        )
                        Text(
                            "首次更新保留全部现有歌曲，仅合并原歌单内容，不推断历史删除记录。",
                            color = palette.textSub,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        if (source != null) {
            item("source") {
                UpdateDisclosure(
                    title = "来源详情",
                    expanded = sourceExpanded,
                    onToggle = { sourceExpanded = !sourceExpanded },
                    palette = palette,
                    bg = softCardBg,
                    border = softCardBorder,
                ) {
                    SelectionContainer {
                        Text(source.value, color = palette.textSub, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Surface(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("歌单来源", source.value))
                            },
                            shape = CircleShape,
                            color = if (palette.isEInk) Color.White else palette.softFill,
                            border = if (palette.isEInk) palette.chipBorder else null,
                            modifier = Modifier.heightIn(min = 36.dp).semantics { role = Role.Button },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    tint = palette.brand,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    "复制链接",
                                    color = palette.brand,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }
        item("rules") {
            Text(
                PLAYLIST_UPDATE_RULES,
                color = palette.textSub,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 4.dp).testTag("playlist-sync-rules-detail"),
            )
        }
        if (preview != null) {
            if (preview.added.isNotEmpty()) {
                item("added-heading") {
                    UpdateGroupHeading("新增 · ${preview.added.size} 首", palette.brand, palette)
                }
                itemsIndexed(preview.added, key = { _, song -> "add:${song.uid}" }) { index, song ->
                    UpdateDiffSongRow(
                        prefix = "+",
                        song = song,
                        palette = palette,
                        showDivider = index > 0,
                    )
                }
            }
            if (preview.removed.isNotEmpty()) {
                item("removed-heading") {
                    UpdateGroupHeading("移除 · ${preview.removed.size} 首", palette.accent, palette)
                }
                itemsIndexed(preview.removed, key = { _, song -> "remove:${song.uid}" }) { index, song ->
                    UpdateDiffSongRow(
                        prefix = "−",
                        song = song,
                        palette = palette,
                        showDivider = index > 0,
                    )
                }
            }
        }
    }
}

private fun Modifier.playlistIconWell(palette: MeloraThemePalette, bg: Color): Modifier {
    val shape = RoundedCornerShape(9.dp)
    val base = size(28.dp).clip(shape).background(bg)
    return if (palette.isEInk) base.border(0.9.dp, Color.Black, shape) else base
}

@Composable
private fun StatusHeading(
    palette: MeloraThemePalette,
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.playlistIconWell(palette, iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(16.dp))
        }
        Text(
            title,
            color = palette.textMain,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ChangeCounts(content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxWidth().padding(top = 2.dp)) { counts, constraints ->
        val width = constraints.maxWidth
        val gap = 8.dp.roundToPx()
        val half = ((width - gap) / 2).coerceAtLeast(0)
        // 使用胶囊本身的宽度（含内边距），随系统字号和实际位数决定是否并排。
        val stacked = counts.any { it.maxIntrinsicWidth(Constraints.Infinity) > half }
        val (added, removed) = counts.map {
            it.measure(Constraints.fixedWidth(if (stacked) width else half))
        }
        val height = if (stacked) added.height + gap + removed.height else maxOf(added.height, removed.height)
        layout(width, height) {
            added.placeRelative(0, 0)
            if (stacked) removed.placeRelative(0, added.height + gap)
            else removed.placeRelative(width - removed.width, 0)
        }
    }
}

@Composable
private fun StatPill(
    text: String,
    bg: Color,
    fg: Color,
    border: BorderStroke?,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = border,
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = fg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun UpdateDisclosure(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    palette: MeloraThemePalette,
    bg: Color,
    border: BorderStroke,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = border,
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Link, null, tint = palette.textSub, modifier = Modifier.size(16.dp))
                Text(title, color = palette.textMain, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    null,
                    tint = palette.textSub,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                HorizontalDivider(
                    thickness = 0.6.dp,
                    color = palette.divider,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
                Column(Modifier.fillMaxWidth().padding(14.dp), content = content)
            }
        }
    }
}

@Composable
private fun UpdateGroupHeading(title: String, color: Color, palette: MeloraThemePalette) {
    Surface(
        color = if (palette.isEInk) Color.White else palette.softFill,
        border = if (palette.isEInk) palette.chipBorder else null,
        shape = RoundedCornerShape(10.dp),
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(color))
            Text(title, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun UpdateDiffSongRow(
    prefix: String,
    song: com.leyu.melora.playback.sdk.OnlineSong,
    palette: MeloraThemePalette,
    showDivider: Boolean,
) {
    Column(Modifier.fillMaxWidth()) {
        if (showDivider) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = palette.divider,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                "$prefix ${song.name}",
                color = palette.textMain,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (song.singer.isBlank()) song.source else "${song.singer} · ${song.source}",
                color = palette.textSub,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
