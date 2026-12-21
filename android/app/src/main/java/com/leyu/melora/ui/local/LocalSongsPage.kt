package com.leyu.melora.ui.local

import com.leyu.melora.ui.common.OnBottomTabReselect
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.LocatePlayingButton
import com.leyu.melora.ui.common.SongBatchActionRow
import com.leyu.melora.ui.common.BatchAction
import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.MeloraAlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.leyu.melora.playback.LocalPlaybackFile
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.local.LocalMediaScanner
import com.leyu.melora.playback.local.LocalMediaScanTasks
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalSongsContent
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.playback.local.sortLocalSongs
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.AddToPlaylistSheet
import com.leyu.melora.ui.common.BadgePill
import com.leyu.melora.ui.common.QualityBadgeHeight
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.SongRowActions
import com.leyu.melora.ui.common.hasWideSongActions
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.ChromeActionSurface
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.common.PlayAllPill
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongPlaybackPrefix
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.rememberLocalSongArtwork
import com.leyu.melora.ui.common.SongSelectionButton
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextMuted
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.currentWindowLayout
import com.leyu.melora.ui.theme.isShortWindow
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

private const val LOCAL_SONGS_QUEUE_ID = "local.songs"
internal const val LOCAL_SEARCH_QUEUE_ID = "local.search"

/** 由主导航持有，切页不重建；歌曲和索引只发布同一份后台计算结果。 */
@Composable
internal fun rememberLocalSongsContent(
    songs: List<LocalSong>,
    sortField: LocalSortField,
    ascending: Boolean,
): LocalSongsContent? = key(songs.isEmpty()) {
    // 清空库立即撤掉旧行；重新入库从未就绪开始，不能短暂复活已删除的行。
    val content by produceState<LocalSongsContent?>(
        if (songs.isEmpty()) LocalSongsContent() else null, songs, sortField, ascending,
    ) {
        value = withContext(Dispatchers.Default) { sortLocalSongs(songs, sortField, ascending) }
    }
    content
}

private val LocalSearchQuerySaver = Saver<TextFieldState, String>(
    save = { it.text.toString() },
    restore = { TextFieldState(initialText = it) },
)

/** 本地列表与搜索共用完整快照；首次排序未完成不冒充空库。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalSongsPage(
    content: LocalSongsContent?,
    deletion: LocalSongDeletionViewModel,
    onOpenDrawer: (() -> Unit)?,
    onBack: (() -> Unit)? = null,
    reselectRequest: Int = 0,
) {
    val context = LocalContext.current

    var searchQuery by rememberSaveable(stateSaver = LocalSearchQuerySaver) { mutableStateOf(TextFieldState()) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }
    var moreSong by remember { mutableStateOf<LocalSong?>(null) }
    var pendingDelete by remember { mutableStateOf<List<LocalDeletionTarget>?>(null) }
    var addToPlaylist by remember { mutableStateOf<List<OnlineSong>?>(null) }
    val selection = remember { SongSelectionState() }
    val listState = rememberLazyGridState()
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    val scanState by LocalMediaScanTasks.state.collectAsStateWithLifecycle()
    var permissionPending by rememberSaveable { mutableStateOf(false) }
    val refreshing = scanState.running || permissionPending
    val deletionStep by deletion.step.collectAsStateWithLifecycle()
    LaunchedEffect(deletionStep) {
        val result = (deletionStep as? LocalDeletionStep.Finished)?.result
        if (result?.cancelled == false) selection.finish()
    }

    fun requestDeleteConfirmation(songsToDelete: List<LocalSong>) {
        if (deletionStep.inProgress || pendingDelete != null) return
        if (songsToDelete.any { it.cue != null }) return
        val uniqueTargets = distinctLocalDeletionTargets(songsToDelete.map(LocalSong::toLocalDeletionTarget))
        if (uniqueTargets.isNotEmpty()) pendingDelete = uniqueTargets
    }

    // 下拉刷新 = 重新扫描本地媒体（含权限申请与元数据补全），免去进设置手动扫描
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionPending = false
        if (granted) {
            LocalMediaScanTasks.request(context)
        } else {
            PlaybackController.postMessage(context, "未获得音频读取权限，无法扫描本地歌曲")
        }
    }
    fun triggerScan() {
        if (permissionPending || LocalMediaScanTasks.state.value.running) return
        val permission = LocalMediaScanner.missingAudioPermission(context)
        if (permission == null) LocalMediaScanTasks.request(context) else {
            permissionPending = true
            permissionLauncher.launch(permission)
        }
    }

    val closeSearch = {
        selection.finish()
        searchOpen = false
        // 退场中的搜索页继续持有原查询，直到离开画面。
        searchQuery = TextFieldState()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // 键盘只压缩列表高度，搜索框与列数不随它切换。
        val layout = currentWindowLayout()
        val inlineSearch = layout.wideContent && maxWidth >= 660.dp * scale
        val columns = if (layout == WindowLayout.Expanded && maxWidth >= 880.dp * scale) 2 else 1
        val singleRow = !inlineSearch && maxWidth >= 304.dp + 116.dp * scale &&
            (layout == WindowLayout.SmallLandscape ||
                with(LocalDensity.current) { isShortWindow(LocalWindowInfo.current.containerSize.height.toDp()) })
        val hasQuery = searchQuery.text.isNotBlank()
        val compactSearch = !inlineSearch && (searchOpen || hasQuery)

        val scrollToTop = rememberFastScrollToTop(listState)
        OnBottomTabReselect(reselectRequest) {
            if (compactSearch || hasQuery || selection.active) {
                listState.requestScrollToItem(0)
                closeSearch()
            } else {
                scrollToTop()
            }
        }
        BackHandler(enabled = compactSearch, onBack = closeSearch)
        BackHandler(enabled = !compactSearch && (selection.active || hasQuery || onBack != null)) {
            when {
                selection.active -> selection.finish()
                hasQuery -> closeSearch()
                else -> onBack?.invoke()
            }
        }

        DetailPageHost(
            target = searchQuery.takeIf { compactSearch },
            modifier = Modifier.fillMaxSize(),
            detail = { query ->
                LocalSearchPage(
                    content = content,
                    queryState = query,
                    onCancel = closeSearch,
                    selection = selection,
                    onOpenSortSheet = { showSortSheet = true },
                    onMore = { moreSong = it },
                    onDeleteSelection = { requestDeleteConfirmation(it) },
                    onAddToPlaylist = { addToPlaylist = it },
                )
            },
        ) {
            LocalSongsListContent(
                content = content,
                selection = selection,
                listState = listState,
                onOpenDrawer = onOpenDrawer,
                onBack = onBack,
                onOpenSearch = { searchOpen = true },
                onOpenSortSheet = { showSortSheet = true },
                onMore = { moreSong = it },
                onDeleteSelection = { requestDeleteConfirmation(it) },
                onAddToPlaylist = { addToPlaylist = it },
                pullEnabled = pullEnabled,
                refreshing = refreshing,
                onRefresh = ::triggerScan,
                inlineQuery = searchQuery.takeIf { inlineSearch },
                columns = columns,
                singleRow = singleRow,
                onClearSearch = {
                    selection.finish()
                    searchOpen = false
                    searchQuery.clearText()
                },
            )
        }
    }

    if (showSortSheet) {
        val sortField by MeloraSettings.localSortField.collectAsStateWithLifecycle()
        val ascending by MeloraSettings.localSortAscending.collectAsStateWithLifecycle()
        LocalSortSheet(
            field = sortField,
            ascending = ascending,
            onFieldChange = MeloraSettings::updateLocalSortField,
            onDirectionChange = MeloraSettings::updateLocalSortAscending,
            onDismiss = { showSortSheet = false },
        )
    }

    moreSong?.let { song ->
        SongMoreSheet(
            song = song.toOnlineSong(),
            localCoverSong = song,
            onDeleteLocal = if (song.cue != null) null else ({
                requestDeleteConfirmation(listOf(song))
                moreSong = null
            }),
            onDismiss = { moreSong = null },
        )
    }

    addToPlaylist?.let { selected ->
        AddToPlaylistSheet(selected, onAdded = selection::finish, onDismiss = { addToPlaylist = null })
    }

    pendingDelete?.let { targets ->
        MeloraAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("永久删除", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextMain) },
            text = { Text("将从设备中删除 ${targets.size} 个音频文件，且无法恢复。", fontSize = 13.sp, color = TextSub) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    deletion.start(targets)
                }) {
                    Text("删除", color = Color(0xFFDC2626), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消", color = TextSub) }
            },
            containerColor = MeloraAppearance.card,
        )
    }
}

internal val LocalListActionsHeight = 48.dp
private val LocalPanelInset = 16.dp
private val LocalPanelShape = RoundedCornerShape(20.dp)

@Composable
internal fun LocalSongsListContent(
    content: LocalSongsContent?,
    selection: SongSelectionState,
    listState: LazyGridState,
    onOpenDrawer: (() -> Unit)?,
    onBack: (() -> Unit)? = null,
    onOpenSearch: () -> Unit,
    onOpenSortSheet: () -> Unit,
    onMore: (LocalSong) -> Unit,
    onDeleteSelection: (List<LocalSong>) -> Unit,
    onAddToPlaylist: (List<OnlineSong>) -> Unit,
    pullEnabled: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    inlineQuery: TextFieldState? = null,
    columns: Int = 1,
    singleRow: Boolean = false,
    onClearSearch: () -> Unit = {},
) {
    val context = LocalContext.current
    val expanded = inlineQuery != null
    val query = inlineQuery?.text?.toString().orEmpty()
    val filtering = query.isNotBlank()
    val songs = rememberLocalSearchResults(content?.songs.orEmpty(), query)
    val hasSongs = songs.isNotEmpty()
    val showActions = !expanded || content?.songs?.isNotEmpty() == true
    // 清空搜索回到原曲库位置，输入新关键词从首条结果开始。
    val grid = if (filtering) rememberLazyGridState() else listState
    LaunchedEffect(grid, query) {
        if (filtering) grid.requestScrollToItem(0)
    }
    if (inlineQuery != null) {
        LaunchedEffect(inlineQuery) {
            snapshotFlow { inlineQuery.text.toString() }.drop(1).collect {
                if (selection.active) selection.finish()
            }
        }
    }
    val scope = rememberCoroutineScope()
    val sourceUids = content?.songUids.orEmpty()
    val sections = if (filtering) emptyMap() else content?.sections.orEmpty()
    val scrollToTop = rememberFastScrollToTop(grid)
    val locateInToolbar = expanded || hasWideSongActions()
    val queueId = if (filtering) LOCAL_SEARCH_QUEUE_ID else LOCAL_SONGS_QUEUE_ID
    // 分组可以从右列开始。整行定位后保留用户选定的分组，滚动时再跟随首列。
    var requestedSection by remember(sections, columns) { mutableStateOf<Int?>(null) }
    if (columns > 1 && sections.isNotEmpty()) {
        LaunchedEffect(grid, sections) {
            snapshotFlow { grid.isScrollInProgress }.collect { scrolling ->
                if (scrolling) requestedSection = null
            }
        }
    }
    val onLocatePlaying: () -> Unit = {
        val playback = PlaybackController.state.value
        val openedFile = playback.localPlaybackFile
        val targetId = if (openedFile != null) openedFile.indexedSongId(songs)
            else playback.current?.let(LocalMediaStore::matchTrack)?.id
        val index = songs.indexOfFirst { it.id == targetId }
        if (index >= 0) {
            requestedSection = null
            scope.launch { grid.animateScrollToItem(index) }
        } else {
            val message = if (filtering) "搜索结果中没有当前播放的歌曲" else "当前没有正在播放的本地歌曲"
            PlaybackController.postMessage(context, message)
        }
    }
    val currentSection by remember(sections, grid, columns) {
        derivedStateOf {
            val selectedAnchor = requestedSection ?: grid.firstVisibleItemIndex
            sections.entries.lastOrNull { it.value <= selectedAnchor }?.key
        }
    }

    val title: @Composable RowScope.() -> Unit = {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(MeloraIcons.Back, contentDescription = "返回", tint = TextMain)
            }
        } else if (onOpenDrawer != null) {
            IconButton(onClick = onOpenDrawer) {
                Icon(MeloraIcons.Menu, contentDescription = "打开侧栏", tint = TextMain)
            }
        }
        if (!expanded || onBack != null || onOpenDrawer != null) Spacer(Modifier.width(12.dp))
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .titleScrollToTop(scrollToTop),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (expanded) {
                Icon(MeloraIcons.Local, null, tint = BrandBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                "本地歌曲",
                fontSize = if (expanded || singleRow) 18.sp else 19.sp,
                fontWeight = if (expanded) FontWeight.SemiBold else FontWeight.Medium,
                color = TextMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if ((expanded || singleRow) && content != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    if (filtering) "${songs.size} 首匹配" else "${songs.size} 首歌曲",
                    color = TextSub,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (inlineQuery != null) {
            Spacer(Modifier.width(16.dp))
            LocalSearchInput(
                queryState = inlineQuery,
                placeholder = "搜索本地歌曲",
                modifier = Modifier.width(280.dp),
                containerColor = MeloraAppearance.card,
                onClear = onClearSearch,
            )
        } else {
            IconButton(onClick = onOpenSearch) {
                Icon(MeloraIcons.Search, contentDescription = "搜索本地歌曲", tint = TextMain)
            }
        }
    }
    val twoRows = showActions && !singleRow
    val titleHeight = if (singleRow) LocalListActionsHeight else 64.dp
    val header: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().background(chromeHeaderColor())) {
            if (!singleRow) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(titleHeight).padding(
                        start = if (expanded && onOpenDrawer == null && onBack == null) LocalPanelInset else 0.5.dp,
                        end = if (expanded) LocalPanelInset else 0.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    content = title,
                )
            }
            if (singleRow || showActions && (hasSongs || expanded)) {
                LocalListHeader(
                    leading = if (singleRow) title else null,
                    songs = songs,
                    selection = selection,
                    onPlayShuffle = {
                        PlaybackController.playQueue(
                            context,
                            songs.shuffled().map { it.toOnlineSong() }.toUiTracks(),
                            0,
                            queueId,
                        )
                    },
                    onOpenSortSheet = onOpenSortSheet,
                    onLocatePlaying = onLocatePlaying.takeIf { locateInToolbar },
                    onPlayAll = if (expanded) ({
                        PlaybackController.playQueue(
                            context, songs.map { it.toOnlineSong() }.toUiTracks(), 0, queueId,
                        )
                    }) else null,
                )
            } else if (twoRows) {
                Spacer(Modifier.height(LocalListActionsHeight))
            }
        }
    }
    val songList: @Composable () -> Unit = {
        PullRefreshContainer(
            scrollState = grid,
            enabled = pullEnabled,
            refreshing = refreshing,
            onRefresh = onRefresh,
        ) {
            LocalSongGrid(
                overscrollEffect = rememberListEdgeEffect(enabled = songs.isNotEmpty()),
                songs = songs,
                state = grid,
                selection = selection,
                columns = columns,
                inPanel = expanded,
                contentPadding = chromeContentPadding(
                    PaddingValues(
                        start = if (expanded) 8.dp else 0.dp,
                        top = if (songs.isEmpty()) 24.dp else if (expanded) 8.dp else 0.dp,
                        end = if (expanded) 28.dp else 0.dp,
                        bottom = if (songs.isEmpty()) 60.dp else 24.dp,
                    ),
                ),
                onSongClick = { index, song ->
                    val track = UiTrack.fromOnline(song.toOnlineSong())
                    if (filtering) PlaybackController.playTrack(context, track) else {
                        PlaybackController.playFromCollection(
                            context, selected = track, startIndex = index, queueId = queueId, sourceUids = sourceUids,
                        ) { trackIndex -> UiTrack.fromOnline(songs[trackIndex].toOnlineSong()) }
                    }
                },
                onMore = onMore,
                onDelete = onDeleteSelection,
                emptyContent = if (content != null) ({
                    if (filtering) Text(
                        "未找到与「$query」相关的歌曲",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        color = TextSub, fontSize = 13.sp, textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    ) else EmptyLocalState(Modifier.fillMaxWidth())
                }) else null,
            )
            if (sections.isNotEmpty()) {
                Box(
                    Modifier.fillMaxSize().padding(
                        top = chromeContentPadding().calculateTopPadding(),
                        end = if (expanded) 8.dp else 0.dp,
                        bottom = if (locateInToolbar) 12.dp else 76.dp,
                    ),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    LocalSongIndex(
                        sections = sections,
                        currentSection = currentSection,
                        // 直接定位而非排队播放滚动动画；快速滑过多个字母只采用最新目标。
                        onSelect = {
                            grid.requestScrollToItem(it - it % columns)
                            if (columns > 1) requestedSection = it
                        },
                    )
                }
            }
            if (!locateInToolbar) {
                LocatePlayingButton(
                    onClick = onLocatePlaying,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 6.5.dp, bottom = 26.dp),
                )
            }
        }
    }

    ChromeScaffold(
        expectedTopBarHeight = titleHeight + (if (twoRows) LocalListActionsHeight else 0.dp),
        hasSecondaryRow = twoRows,
        topBar = header,
        bottomBar = {
            LocalBatchActionsBar(
                selection = selection,
                songs = songs,
                onDelete = onDeleteSelection,
                onAddToPlaylist = onAddToPlaylist,
            )
        },
    ) {
        if (expanded) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(
                        start = LocalPanelInset,
                        end = LocalPanelInset,
                        top = LocalChromeTopInset.current + 8.dp,
                        bottom = 10.dp,
                    )
                    .testTag("local-song-panel")
                    .clip(LocalPanelShape)
                    .background(MeloraAppearance.card)
                    .then(if (MeloraAppearance.isEInk) Modifier.border(MeloraAppearance.cardBorder, LocalPanelShape) else Modifier),
            ) {
                CompositionLocalProvider(LocalChromeTopInset provides 0.dp) { songList() }
            }
        } else {
            songList()
        }
    }
}

@Composable
internal fun LocalSongGrid(
    overscrollEffect: OverscrollEffect?,
    songs: List<LocalSong>,
    state: LazyGridState,
    selection: SongSelectionState,
    contentPadding: PaddingValues,
    onSongClick: (Int, LocalSong) -> Unit,
    onMore: (LocalSong) -> Unit,
    onDelete: (List<LocalSong>) -> Unit,
    columns: Int = 1,
    inPanel: Boolean = false,
    emptyContent: (@Composable () -> Unit)? = null,
) {
    val playingLocalId = rememberPlayingLocalId(songs)
    LazyVerticalGrid(
        overscrollEffect = overscrollEffect,
        columns = GridCells.Fixed(columns),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(if (columns > 1) 12.dp else 0.dp),
    ) {
        if (songs.isEmpty() && emptyContent != null) {
            item(span = { GridItemSpan(maxLineSpan) }) { emptyContent() }
        }
        itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
            LocalSongRow(
                song = song,
                selectionMode = selection.active,
                selected = song.localUid() in selection.selectedUids,
                isCurrent = song.id == playingLocalId,
                onClick = {
                    if (selection.active) selection.toggle(song.localUid()) else onSongClick(index, song)
                },
                onMore = { onMore(song) },
                onDelete = { onDelete(listOf(song)) },
                inPanel = inPanel,
                twoColumns = columns > 1,
            )
        }
    }
}

@Composable
internal fun EmptyLocalState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(DuotoneIcons.Song, contentDescription = null, tint = TextMuted, modifier = Modifier.size(38.dp))
        Spacer(Modifier.height(10.dp))
        Text("还没有本地歌曲", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
        Text(
            "在 设置 → 本地歌曲 中开始扫描设备音频",
            fontSize = 12.sp,
            color = TextSub,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
internal fun LocalListHeader(
    songs: List<LocalSong>,
    selection: SongSelectionState,
    onPlayShuffle: () -> Unit,
    onOpenSortSheet: () -> Unit,
    onLocatePlaying: (() -> Unit)? = null,
    onPlayAll: (() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val onStartSelection: () -> Unit = {
        // 保留筛选条件，收起输入法，把短窗口的空间留给所选歌曲和底部操作。
        focusManager.clearFocus()
        selection.start()
    }
    val expanded = onPlayAll != null
    val hasSongs = songs.isNotEmpty()
    // 批量态与普通态在同一条表头内切换：全选 / 已选中 N 项 / 取消
    if (selection.active && hasSongs) {
        val online = remember(songs) { songs.map { it.toOnlineSong() } }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(LocalListActionsHeight)
                .padding(start = if (expanded) LocalPanelInset else 16.dp, end = if (expanded) LocalPanelInset else 11.5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (selection.allSelected(online)) "取消全选" else "全选",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = BrandBlue,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { selection.toggleAll(online) }
                    .padding(vertical = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                "已选中 ${selection.selectedUids.size} 项",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextMain,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "取消",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = BrandBlue,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { selection.finish() }
                    .padding(vertical = 6.dp),
            )
        }
        return
    }

    val ascending by MeloraSettings.localSortAscending.collectAsStateWithLifecycle()
    val sortDirection = if (ascending) "升序" else "降序"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(LocalListActionsHeight)
            .padding(start = if (expanded) LocalPanelInset else 0.5.dp, end = if (expanded) LocalPanelInset else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke(this)
        if (onPlayAll != null) {
            PlayAllPill(
                filled = true,
                enabled = hasSongs,
                onClick = onPlayAll,
            )
            Spacer(Modifier.width(4.dp))
        }
        IconButton(onClick = onPlayShuffle, enabled = hasSongs, modifier = Modifier.size(LocalListActionsHeight)) {
            Icon(
                imageVector = MeloraIcons.Shuffle,
                contentDescription = "随机播放全部",
                tint = if (!hasSongs) TextMuted else if (expanded) BrandBlue else TextSub,
                modifier = if (expanded) Modifier
                    .size(40.dp)
                    .background(if (hasSongs) MeloraAppearance.tintBlue else MeloraAppearance.softFill, CircleShape)
                    .padding(10.dp) else Modifier.size(20.dp),
            )
        }
        if (leading == null) {
            if (!expanded) Text(songs.size.toString(), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextSub)
            Spacer(Modifier.weight(1f))
        }
        if (expanded) {
            val sortField by MeloraSettings.localSortField.collectAsStateWithLifecycle()
            LocalToolbarAction(
                MeloraIcons.sortAZ(ascending), sortField.label, "排序方式",
                onClick = onOpenSortSheet, dropdown = true,
                modifier = Modifier.semantics { stateDescription = sortDirection },
            )
            LocalToolbarAction(MeloraIcons.MultiSelect, "多选", "批量管理", onClick = onStartSelection, enabled = hasSongs)
            if (onLocatePlaying != null) {
                LocalToolbarAction(MeloraIcons.Locate, "定位", "定位当前播放", onClick = onLocatePlaying)
            }
        } else {
            if (onLocatePlaying != null) {
                IconButton(onClick = onLocatePlaying, modifier = Modifier.size(LocalListActionsHeight)) {
                    Icon(MeloraIcons.Locate, "定位当前播放", tint = TextSub, modifier = Modifier.size(19.dp))
                }
            }
            IconButton(
                onClick = onOpenSortSheet,
                modifier = Modifier.size(LocalListActionsHeight).semantics { stateDescription = sortDirection },
            ) {
                Icon(
                    MeloraIcons.sortAZ(ascending),
                    contentDescription = "排序方式",
                    tint = TextSub,
                    modifier = Modifier.size(20.dp),
                )
            }
            SongSelectionButton(onClick = onStartSelection, modifier = Modifier.size(LocalListActionsHeight), enabled = hasSongs)
        }
    }
}

@Composable
private fun LocalToolbarAction(
    icon: ImageVector,
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dropdown: Boolean = false,
    enabled: Boolean = true,
) {
    val tint = if (enabled) TextSub else TextMuted
    ChromeActionSurface(onClick = onClick, shape = RoundedCornerShape(12.dp), modifier = modifier, enabled = enabled) {
        Row(
            modifier = Modifier.height(LocalListActionsHeight).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, description, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            val labelWidth = if (dropdown) Modifier.width(54.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) else Modifier
            Text(label, modifier = labelWidth, color = tint, fontSize = 13.sp, maxLines = 1)
            if (dropdown) Icon(MeloraIcons.ChevronDown, null, tint = tint, modifier = Modifier.size(14.dp))
        }
    }
}

@Composable
internal fun LocalSongRow(
    song: LocalSong,
    selectionMode: Boolean,
    selected: Boolean,
    isCurrent: Boolean = false,
    onClick: () -> Unit,
    onMore: (() -> Unit)?,
    onDelete: (() -> Unit)? = null,
    inPanel: Boolean = false,
    twoColumns: Boolean = false,
) {
    val shared = LocalSongListState.current
    val showCovers by shared.showCovers
    val playbackCover by remember(isCurrent, shared.currentTrack) {
        derivedStateOf { shared.currentTrack.value?.artwork?.takeIf { isCurrent } }
    }
    val indexGutter = 18.dp
    val wideWindow = twoColumns || hasWideSongActions()
    val verticalPadding = if (inPanel) 7.dp else 8.dp
    val rowModifier = if (inPanel || wideWindow) {
        Modifier
            .fillMaxWidth()
            // 保留字母索引的触摸区，切换排序时行尾操作不左右跳动。
            .padding(start = if (inPanel) 4.dp else 8.dp, end = if (inPanel) 4.dp else indexGutter)
            .clip(RoundedCornerShape(12.dp))
            .then(if (inPanel && isCurrent) Modifier.background(MeloraAppearance.tintBlue) else Modifier)
            .clickable(onClick = onClick)
            .heightIn(min = if (inPanel) 60.dp else 0.dp)
            .padding(start = 8.dp, top = verticalPadding, bottom = verticalPadding)
    } else {
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = indexGutter, top = 8.dp, bottom = 8.dp)
    }
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 与在线列表一致：关闭「显示单曲封面」时整块封面移除，文字左移，左边缘与表头严格对齐
        if (showCovers) {
            LocalSongArtwork(
                song,
                Modifier.size(if (inPanel) 46.dp else 42.dp),
                playbackCover,
                cornerRadius = if (inPanel) 12.dp else 10.dp,
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SongPlaybackPrefix(isCurrent)
                Text(
                    text = song.title,
                    fontSize = 15.sp,
                    fontWeight = if (inPanel) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isCurrent) BrandBlue.copy(alpha = 0.75f) else TextMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 2.dp).heightIn(min = QualityBadgeHeight),
            ) {
                song.qualityBadge?.let {
                    BadgePill(it)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = buildString {
                        song.cue?.let { append("CUE ").append(it.number.toString().padStart(2, '0')) }
                        if (song.artist.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(song.artist)
                        }
                        if (song.album.isNotBlank()) {
                            if (isNotEmpty()) append(" - ")
                            append(song.album)
                        }
                        if (isEmpty()) append(if (wideWindow) "未知歌手" else LocalSong.formatDuration(song.durationMs / 1000))
                    },
                    fontSize = 12.sp,
                    color = if (isCurrent) BrandBlue.copy(alpha = 0.75f) else TextSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SongRowActions(
            selectionMode, selected, onMore, onClick, song,
            onDeleteLocal = onDelete.takeIf { song.cue == null },
            compactWithDuration = twoColumns || !currentWindowLayout().wideContent,
        ) {
            song.toOnlineSong()
        }
    }
}

@Composable
internal fun LocalSongArtwork(
    song: LocalSong,
    modifier: Modifier,
    playbackCover: String? = null,
    cornerRadius: Dp = 10.dp,
) {
    val cover = rememberLocalSongArtwork(song, playbackCover)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(MeloraAppearance.softFill),
        contentAlignment = Alignment.Center,
    ) {
        if (cover != null) key(song.id, song.uri) {
            val context = LocalContext.current
            var displayed by remember { mutableStateOf<Painter?>(null) }
            val model = remember(context, cover) {
                ImageRequest.Builder(context).data(cover).crossfade(false).build()
            }
            AsyncImage(
                model = model,
                placeholder = displayed,
                onSuccess = { displayed = it.painter },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(DuotoneIcons.Song, contentDescription = null, tint = TextMuted, modifier = Modifier.size(18.dp))
        }
    }
}

/** 批量操作条：收藏 / 永久删除 / 添加到歌单 / 播放选中队列。列表页与搜索页共用。 */
@Composable
internal fun LocalBatchActionsBar(
    selection: SongSelectionState,
    songs: List<LocalSong>,
    onDelete: (List<LocalSong>) -> Unit,
    onAddToPlaylist: (List<OnlineSong>) -> Unit,
) {
    if (!selection.active) return
    val context = LocalContext.current
    val selected = remember(selection.selectedUids, songs) {
        songs.filter { it.localUid() in selection.selectedUids }
    }
    var savingFavorites by remember { mutableStateOf(false) }
    val enabled = selected.isNotEmpty() && !savingFavorites
    SongBatchActionRow {
        BatchAction(MeloraIcons.FavoriteOutline, "收藏", enabled) {
            if (savingFavorites) return@BatchAction
            savingFavorites = true
            val requested = selection.selectedUids
            submitLibraryWrite(onCompletion = { result ->
                savingFavorites = false
                result.onSuccess { changed ->
                    val message = if (changed == 0) "所选歌曲已在收藏中" else "已收藏 $changed 首"
                    PlaybackController.postMessage(context, message)
                    if (selection.selectedUids === requested) selection.finish()
                }
            }) {
                UserLibrary.setFavorites(selected.map { it.toOnlineSong() }, favorite = true)
            }
        }
        BatchAction(DuotoneIcons.Trash, "永久删除", enabled && selected.none { it.cue != null }) { onDelete(selected) }
        BatchAction(DuotoneIcons.PlaylistAdd, "添加到歌单", enabled) {
            onAddToPlaylist(selected.map { it.toOnlineSong() })
        }
        BatchAction(MeloraIcons.Queue, "播放选中队列", enabled) {
            PlaybackController.playQueue(context, selected.map { it.toOnlineSong() }.toUiTracks(), 0, "local.selection")
            selection.finish()
        }
    }
}

/** 只高亮播放器选中的那份文件，换源到同曲另一份文件时也要更新。 */
@Composable
internal fun rememberPlayingLocalId(songs: List<LocalSong>): String? {
    val playing by remember {
        PlaybackController.state.map { it.localPlaybackFile }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    return remember(playing, songs) { playing?.indexedSongId(songs) }
}

private fun LocalPlaybackFile.indexedSongId(songs: List<LocalSong>): String? =
    song?.id ?: songs.firstOrNull { it.uri == uri && it.cue == cue }?.id
