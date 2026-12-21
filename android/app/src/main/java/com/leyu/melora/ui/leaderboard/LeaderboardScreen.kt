package com.leyu.melora.ui.leaderboard

import com.leyu.melora.ui.theme.currentWindowLayout
import dev.chrisbanes.haze.rememberHazeState
import com.leyu.melora.ui.common.OnHomeListReselect
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.recordContainerPlayback
import com.leyu.melora.ui.common.PlayAllPill
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.CollectionDetailBanner
import com.leyu.melora.ui.common.CollectionTrackList
import com.leyu.melora.ui.common.CollectionDetailMaxWidth
import com.leyu.melora.ui.common.CollectionDetailSidePadding
import com.leyu.melora.ui.common.usesWideCollectionDetail
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.LoadMoreOnScroll
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.FastScrollToTopEffect
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.titleScrollToTop

import android.content.Context
import android.os.SystemClock

import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.loadUntilPlayable
import com.leyu.melora.ui.audiobook.BookCatalogContent
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.CoverPlayButton
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.PlaybackBars
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.pageInput
import com.leyu.melora.ui.common.COVER_SKELETON_DELAY_MS
import com.leyu.melora.ui.common.CoverSkeleton
import com.leyu.melora.ui.common.finishSkeleton
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.ShimmerTextLine
import com.leyu.melora.ui.common.SkeletonSongList
import com.leyu.melora.ui.common.OnlineSongRow
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.WithSkeletonPulse
import com.leyu.melora.ui.common.isLoadableArtworkUri
import com.leyu.melora.ui.common.isCurrentListSong
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.runCatchingCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal const val BOARD_DIRECTORY_TTL_MS = 12 * 60 * 60 * 1000L
internal const val BOARD_PREVIEW_TTL_MS = 30 * 60 * 1000L
private const val BOARD_PREVIEW_LIMIT = 3
private fun boardPreviewCacheKey(platform: String, boardId: String) = "boardSongsPreview.$platform.$boardId"
private fun boardPageCacheKey(platform: String, boardId: String) = "boardSongsPage.$platform.$boardId"
private fun bookBoardPreviewCacheKey(platform: String, boardId: String) = "boardBooksPreview.$platform.$boardId"

private enum class LeaderboardLoad { Initial, Retry, Refresh }
private class LeaderboardRequest(val kind: LeaderboardLoad)
private class LeaderboardPage(val platform: PlatformSource, val listState: LazyListState) {
    val cacheKey = "boards.${platform.id}"
    var boards by mutableStateOf(OnlineCache.peek<List<BoardItem>>(cacheKey).orEmpty())
        private set
    var previews = previewsFor(boards, emptyMap())
        private set
    var request by mutableStateOf<LeaderboardRequest?>(LeaderboardRequest(LeaderboardLoad.Initial))
    var error by mutableStateOf<String?>(null)

    val loading get() = boards.isEmpty() && request?.kind == LeaderboardLoad.Initial
    val refreshing get() = request?.kind == LeaderboardLoad.Refresh

    fun showBoards(items: List<BoardItem>) {
        if (items.isEmpty() && boards.isNotEmpty()) return
        previews = previewsFor(items, previews)
        boards = items
    }

    private fun previewsFor(items: List<BoardItem>, previous: Map<String, BoardPreview>) =
        items.take(BOARD_PREVIEW_LIMIT).associate { board ->
            board.bangid to (previous[board.bangid] ?: BoardPreview(platform.id, board))
        }
}

private data class BoardSelection(val platform: PlatformSource, val board: BoardItem)

/** 详情与播放只使用完整第一页快照，预览使用独立的三首快照，避免内容边界互相污染。 */
private suspend fun loadBoardPage(context: Context, platform: String, boardId: String, page: Int): SongPage {
    if (page > 1) return OnlineRepository.boardSongs(context, platform, boardId, page)
    return OnlineCache.refresh<SongPage>(
        boardPageCacheKey(platform, boardId),
        OnlineCache.CATALOG_TTL_MS,
    ) {
        OnlineRepository.boardSongs(context, platform, boardId, 1)
    }
}

private fun newestBoardSongs(platform: String, boardId: String, ttlMs: Long = Long.MAX_VALUE): SongPage? =
    OnlineCache.newest<SongPage>(boardPreviewCacheKey(platform, boardId), boardPageCacheKey(platform, boardId), ttlMs) {
        it.list.isNotEmpty()
    }

internal suspend fun loadBoardPreview(
    platform: String,
    boardId: String,
    force: Boolean,
    fetch: suspend () -> SongPage,
): SongPage {
    if (!force) newestBoardSongs(platform, boardId, BOARD_PREVIEW_TTL_MS)?.let {
        return it.copy(entries = it.list.take(BOARD_PREVIEW_LIMIT))
    }
    return OnlineCache.refresh<SongPage>(
        boardPreviewCacheKey(platform, boardId),
        BOARD_PREVIEW_TTL_MS,
        force = force,
        cancelWhenUnobserved = true,
        acceptCached = { it.list.isNotEmpty() },
        cacheResult = { it.list.isNotEmpty() },
    ) {
        val page = fetch()
        page.copy(entries = page.list.take(BOARD_PREVIEW_LIMIT))
    }
}

private data class BoardPreviewEntry(
    val name: String,
    val subtitle: String,
    val artwork: String?,
    val song: OnlineSong? = null,
)

private fun OnlineSong.boardPreviewEntry() = BoardPreviewEntry(name, singer, img, song = this)
private fun OnlinePlaylist.boardPreviewEntry() = BoardPreviewEntry(name, author, img)

private fun cachedBoardPreview(platform: String, board: BoardItem): List<BoardPreviewEntry> =
    if (board.isBookChart(platform)) {
        OnlineCache.peek<PlaylistPage>(bookBoardPreviewCacheKey(platform, board.bangid))
            ?.list.orEmpty().map { it.boardPreviewEntry() }
    } else {
        newestBoardSongs(platform, board.bangid)
            ?.list.orEmpty().take(BOARD_PREVIEW_LIMIT).map { it.boardPreviewEntry() }
    }

private suspend fun loadBoardPreviewEntries(
    context: Context,
    platform: String,
    board: BoardItem,
    force: Boolean,
): List<BoardPreviewEntry> =
    if (board.isBookChart(platform)) {
        OnlineCache.refresh<PlaylistPage>(
            bookBoardPreviewCacheKey(platform, board.bangid),
            BOARD_PREVIEW_TTL_MS,
            force = force,
            cancelWhenUnobserved = true,
            acceptCached = { it.list.isNotEmpty() },
            cacheResult = { it.list.isNotEmpty() },
        ) {
            OnlineRepository.boardBooks(context, platform, board.bangid, page = 1, limit = BOARD_PREVIEW_LIMIT)
        }.list.map { it.boardPreviewEntry() }
    } else {
        loadBoardPreview(platform, board.bangid, force) {
            OnlineRepository.boardSongs(context, platform, board.bangid, page = 1, limit = BOARD_PREVIEW_LIMIT)
        }.list.map { it.boardPreviewEntry() }
    }

private class BoardPreview(private val platform: String, private val board: BoardItem) {
    var entries by mutableStateOf(cachedBoardPreview(platform, board))
        private set
    var failed by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    private var request: Any? = null

    suspend fun load(context: Context, force: Boolean = false) {
        if (!force && request != null) return
        val current = Any()
        request = current
        try {
            val started = SystemClock.uptimeMillis()
            if (entries.isEmpty()) failed = false
            val result = runCatchingCancellable { loadBoardPreviewEntries(context, platform, board, force) }
            if (entries.isEmpty()) finishSkeleton(started)
            if (request !== current) return
            result.onSuccess {
                if (it.isNotEmpty() || entries.isEmpty()) entries = it.take(BOARD_PREVIEW_LIMIT)
                loaded = true
            }.onFailure {
                if (entries.isEmpty()) failed = true
            }
        } finally {
            if (request === current) request = null
        }
    }
}

private fun playBoard(context: Context, platform: String, board: BoardItem) {
    val queueId = "board.$platform.${board.bangid}"
    val cacheKey = boardPageCacheKey(platform, board.bangid)
    val cached = OnlineCache.peek<SongPage>(cacheKey)
    recordContainerPlayback(
        UserLibrary.PlayContainer(
            kind = "board",
            id = board.bangid,
            name = board.name,
            img = board.img ?: cached?.list?.firstOrNull()?.img,
            source = platform,
            queueId = queueId,
        ),
    )
    PlaybackController.requestQueue(context, queueId, cacheKey, songs = SongPage::list) {
        OnlineRepository.boardSongs(context, platform, board.bangid, 1)
    }
}

private val peakBadges = listOf(Color(0xFFB93253), Color(0xFFAB5014), Color(0xFF315FBF))
private val peakBadgesDark = listOf(Color(0xFFFF8DA7), Color(0xFFFFB46B), Color(0xFF87B3FF))

private val featuredGradients = listOf(
    Brush.verticalGradient(listOf(Color(0xFF973E48), Color(0xFF713842), Color(0xFF34202A))),
    Brush.verticalGradient(listOf(Color(0xFF6228A0), Color(0xFF4C2A80), Color(0xFF241835))),
    Brush.verticalGradient(listOf(Color(0xFF117498), Color(0xFF185675), Color(0xFF102D43))),
)

private val GenreCoverRadius = 16.dp
private val genreTagColors = listOf(
    Color(0xFF059669), Color(0xFF7C3AED), Color(0xFFDB2777),
    Color(0xFF2563EB), Color(0xFFD97706), Color(0xFF4B5563),
)
private val FeaturedTopGap = 8.dp
private const val LIST_COVER_FRACTION = 0.36f
private const val FEATURED_BOARD_MIN_CARD_WIDTH_DP = 172f
private const val FEATURED_BOARD_SPACING_DP = 12f
private const val GENRE_BOARD_MIN_CARD_WIDTH_DP = 132f
private const val GENRE_BOARD_SPACING_DP = 8f

internal enum class FeaturedBoardLayout(val columns: Int) {
    List(1), CompactGrid(3), Grid(3);

    val isGrid: Boolean get() = this != List
    val padding get() = when (this) {
        List, CompactGrid -> 12.dp
        Grid -> 16.dp
    }
    val titleSize get() = if (this == CompactGrid) 15.sp else 23.sp
    val titleLineHeight get() = if (this == CompactGrid) 21.sp else 29.sp
    val playSize get() = if (this == CompactGrid) 32.dp else 36.dp
    val rowGap get() = if (isGrid) 16.dp else 12.dp
    val coverSize get() = if (this == CompactGrid) 44.dp else 74.dp
    val coverSpacing get() = if (this == CompactGrid) 7.dp else 18.dp
    val sectionsGap get() = 8.dp

    fun headerHeight(density: Density) = with(density) {
        maxOf(coverSize + 12.dp, titleLineHeight.toDp() + playSize + 14.dp)
    }

    fun songHeight(density: Density) = with(density) {
        val minimum = when (this@FeaturedBoardLayout) {
            List -> 40.dp
            CompactGrid -> 30.dp
            Grid -> 37.dp
        }
        maxOf(minimum, 20.sp.toDp() + 8.dp)
    }

    fun cardHeight(density: Density) = songHeight(density) * BOARD_PREVIEW_LIMIT +
        if (isGrid) padding * 2 + headerHeight(density) + sectionsGap else 0.dp
}

internal fun leaderboardFeaturedLayout(
    availableWidthDp: Float,
    fontScale: Float = 1f,
    compact: Boolean = false,
): FeaturedBoardLayout {
    val cardWidth = (availableWidthDp - 2 * FEATURED_BOARD_SPACING_DP) / 3f
    return when {
        cardWidth < FEATURED_BOARD_MIN_CARD_WIDTH_DP * fontScale.coerceAtLeast(1f) -> FeaturedBoardLayout.List
        compact || cardWidth < 248f -> FeaturedBoardLayout.CompactGrid
        else -> FeaturedBoardLayout.Grid
    }
}

internal fun leaderboardGenreColumnCount(availableWidthDp: Float): Int {
    val minCardWidth = GENRE_BOARD_MIN_CARD_WIDTH_DP
    val spacing = GENRE_BOARD_SPACING_DP
    return ((availableWidthDp.coerceAtLeast(0f) + spacing) / (minCardWidth + spacing))
        .toInt()
        .coerceAtLeast(3)
}

@Composable
fun LeaderboardScreen(
    modifier: Modifier = Modifier,
    scrollToTopRequest: Int = 0,
    reselectRequest: Int = 0,
    primaryHeader: @Composable (title: @Composable () -> Unit) -> Unit = { it() },
) {
    val context = LocalContext.current
    // 平台切换完全由顶栏"平台筛选"驱动，页面即时跟随设置
    val platformId by MeloraSettings.leaderboardPlatform.collectAsStateWithLifecycle()
    val platform = PlatformSource.musicPlatform(platformId) ?: PlatformSource.Kuwo
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()

    val listState = key(platform.id) { rememberLazyListState() }
    val page = remember(platform.id) { LeaderboardPage(platform, listState) }
    FastScrollToTopEffect(scrollToTopRequest, listState)
    var selectedBoard by remember { mutableStateOf<BoardSelection?>(null) }

    OnHomeListReselect(reselectRequest, listState, selectedBoard != null) {
        selectedBoard = null
    }

    LaunchedEffect(page, page.request) {
        val current = page.request ?: return@LaunchedEffect
        try {
            if (current.kind == LeaderboardLoad.Initial && page.boards.isEmpty()) {
                OnlineCache.hydrateBoardList(context, page.cacheKey)?.let {
                    ensureActive()
                    if (page.request !== current) return@LaunchedEffect
                    page.showBoards(it)
                }
            }
            val fresh = if (current.kind == LeaderboardLoad.Initial) {
                OnlineCache.get<List<BoardItem>>(page.cacheKey, BOARD_DIRECTORY_TTL_MS)
            } else {
                null
            }
            if (fresh != null) {
                ensureActive()
                page.showBoards(fresh)
                page.error = null
                return@LaunchedEffect
            }

            val hasContent = page.boards.isNotEmpty()
            val requestToken = requireNotNull(OnlineCache.capturePageSnapshot(page.cacheKey))
            val result = runCatchingCancellable {
                OnlineRepository.boards(
                    context,
                    platform.id,
                    background = hasContent,
                )
            }
            ensureActive()
            if (page.request !== current) return@LaunchedEffect
            coroutineScope {
                result.onSuccess { items ->
                    val writtenAtMs = OnlineCache.putPageIfCurrent(
                        requestToken, page.cacheKey, items.takeIf { it.isNotEmpty() },
                    ) ?: return@coroutineScope
                    page.showBoards(items)
                    page.error = null
                    if (writtenAtMs > 0L) launch {
                        OnlineCache.persistBoardList(context, page.cacheKey, items, requestToken, writtenAtMs)
                    }
                }.onFailure { failure ->
                    if (current.kind == LeaderboardLoad.Refresh) {
                        PlaybackController.postMessage(context, failure.message ?: "榜单同步失败")
                    } else if (page.boards.isEmpty()) {
                        page.error = failure.message ?: "榜单加载失败"
                    }
                }
                if (current.kind == LeaderboardLoad.Refresh) {
                    // 在新卡片启动自动加载前登记这次下拉的强刷，三个榜单共享当前页面的作用域。
                    page.previews.values.forEach { preview ->
                        launch(start = CoroutineStart.UNDISPATCHED) { preview.load(context, force = true) }
                    }
                }
            }
        } finally {
            if (page.request === current) {
                page.request = null
            }
        }
    }

    DetailPageHost(
        target = selectedBoard,
        modifier = modifier,
        contentKey = { (source, board) -> "${source.id}:${board.bangid}" },
        detail = { (source, board) ->
            BoardDetailContent(
                platform = source,
                board = board,
                onBack = { selectedBoard = null },
            )
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 先保证三卡宽度，短窗再收紧卡片高度，骨架与内容共用同一布局。
            val density = LocalDensity.current
            val contentWidth = maxWidth - 32.dp
            val featuredLayout = leaderboardFeaturedLayout(
                contentWidth.value, density.fontScale, compact = !currentWindowLayout().wideContent,
            )
            val genreColumns = leaderboardGenreColumnCount(contentWidth.value)
            val coverSize = (contentWidth - GENRE_BOARD_SPACING_DP.dp * (genreColumns - 1)) / genreColumns
            val visible = visibleLeaderboard(page)
            ChromeScaffold(
                modifier = Modifier.fillMaxSize(),
                expectedTopBarHeight = 64.dp,
                topBar = { primaryHeader { LeaderboardTitle(featuredLayout.isGrid) } },
            ) {
                PullRefreshContainer(
                    scrollState = page.listState,
                    enabled = pullEnabled,
                    refreshing = page.refreshing,
                    canPull = visible === page && !page.loading,
                    onRefresh = { if (!page.refreshing) page.request = LeaderboardRequest(LeaderboardLoad.Refresh) },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Crossfade(
                        targetState = visible,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        animationSpec = if (MeloraAppearance.isEInk) snap() else tween(180),
                        label = "leaderboardSwap",
                    ) { shown ->
                        if (shown == null) {
                            SkeletonLeaderboard(
                                modifier = Modifier.fillMaxSize().testTag("leaderboard-loading")
                                    .padding(top = LocalChromeTopInset.current + FeaturedTopGap),
                                genreColumns = genreColumns,
                                featuredLayout = featuredLayout,
                            )
                        } else {
                            // 旧平台只参与退场绘制，不能再接收点击或无障碍操作。
                            Box(Modifier.fillMaxSize().pageInput(shown === page)) {
                                LeaderboardBody(
                                    shown, featuredLayout, genreColumns, coverSize,
                                    overscrollEffect = rememberListEdgeEffect(
                                        enabled = shown === page && !page.loading,
                                    ),
                                ) { board ->
                                    selectedBoard = BoardSelection(shown.platform, board)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 快速命中磁盘时从旧榜直接过渡到新榜。慢请求进入等高占位，连切平台不重置等待时间。 */
@Composable
private fun visibleLeaderboard(page: LeaderboardPage): LeaderboardPage? {
    val ready = page.takeUnless { it.loading }
    var visible by remember { mutableStateOf(ready) }
    val since = remember(visible) { SystemClock.uptimeMillis() }
    LaunchedEffect(ready) {
        if (ready === visible) return@LaunchedEffect
        if (ready == null) delay(COVER_SKELETON_DELAY_MS)
        else if (visible == null) finishSkeleton(since)
        visible = ready
    }
    return visible
}

@Composable
private fun LeaderboardBody(
    page: LeaderboardPage,
    featuredLayout: FeaturedBoardLayout,
    genreColumns: Int,
    coverSize: Dp,
    overscrollEffect: OverscrollEffect?,
    onOpen: (BoardItem) -> Unit,
) {
    val platform = page.platform
    val boards = page.boards
    val previewStates = page.previews
    val error = page.error
    if (boards.isEmpty()) {
        val modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current)
        if (error == null) EmptyState("该平台暂无榜单", modifier)
        else ErrorState(error, onRetry = { page.request = LeaderboardRequest(LeaderboardLoad.Retry) },
            retrying = page.request != null, modifier = modifier)
        return
    }

    val listState = page.listState
    val density = LocalDensity.current
    val featuredColumns = featuredLayout.columns
    val grid = featuredLayout.isGrid
    val featuredBoards = boards.take(BOARD_PREVIEW_LIMIT)
    val featuredRows = featuredBoards.chunked(featuredColumns)
    val featuredRowKey = { row: List<BoardItem> ->
        "featured:${platform.id}:${row.joinToString("|") { it.bangid }}"
    }
    var previousFeaturedColumns by remember { mutableIntStateOf(featuredColumns) }
    var savedAnchorBoardId by remember { mutableStateOf<String?>(null) }
    if (previousFeaturedColumns != featuredColumns) {
        SideEffect {
            // 三列合为同一行时，即使偏移为零，也要记得是哪一张榜单靠着顶栏。
            val index = listState.firstVisibleItemIndex
            val firstKey = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
            val row = featuredBoards.chunked(previousFeaturedColumns)
                .firstOrNull { featuredRowKey(it) == firstKey }
            val anchor = row?.firstOrNull { it.bangid == savedAnchorBoardId } ?: row?.firstOrNull()
            savedAnchorBoardId = if (grid && index > 0) anchor?.bangid else null
            if (anchor != null) {
                val maxOffset = with(density) { featuredLayout.cardHeight(this).roundToPx() - 1 }
                listState.requestScrollToItem(
                    if (grid) 0 else featuredBoards.indexOf(anchor),
                    listState.firstVisibleItemScrollOffset.coerceAtMost(maxOffset),
                )
            }
            previousFeaturedColumns = featuredColumns
        }
    } else if (savedAnchorBoardId != null && listState.isScrollInProgress) {
        // 主动浏览后以新位置为准，回到单列时不再跳回旧榜单。
        SideEffect { savedAnchorBoardId = null }
    }
    val genreRows = remember(boards, genreColumns) { boards.drop(BOARD_PREVIEW_LIMIT).chunked(genreColumns) }
    val coverPx = with(density) { coverSize.roundToPx() }
    if (genreRows.isNotEmpty() && coverPx > 0) {
        PreloadGenreCovers(listState, featuredRows.size + 1, genreRows, coverPx)
    }
    LazyColumn(
        overscrollEffect = overscrollEffect,
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(featuredLayout.rowGap),
        contentPadding = chromeContentPadding(PaddingValues(top = FeaturedTopGap, bottom = 24.dp)),
    ) {
        // 主打三大榜（含实时 Top 3 直读）
        items(
            items = featuredRows,
            key = featuredRowKey,
        ) { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(FEATURED_BOARD_SPACING_DP.dp),
            ) {
                rowItems.forEach { board ->
                    val position = boards.indexOf(board)
                    key(board.bangid) {
                        BoardPeekCard(
                            platform = platform.id,
                            board = board,
                            layout = featuredLayout,
                            position = position,
                            preview = previewStates.getValue(board.bangid),
                            onOpen = { onOpen(board) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                repeat(featuredColumns - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        if (genreRows.isNotEmpty()) {
            item {
                GenreHeading(featuredLayout)
            }

            itemsIndexed(
                items = genreRows,
                key = { _, rowItems -> rowItems.joinToString("|") { it.id } },
            ) { rowIndex, rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(GENRE_BOARD_SPACING_DP.dp),
                ) {
                    rowItems.forEachIndexed { column, board ->
                        val position = BOARD_PREVIEW_LIMIT + rowIndex * genreColumns + column
                        GenreBoardCard(
                            platform = platform.id,
                            board = board,
                            tagColor = genreTagColors[position % genreTagColors.size],
                            modifier = Modifier.weight(1f),
                            onClick = { onOpen(board) },
                        )
                    }
                    repeat(genreColumns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun BoardBookDetailContent(
    platform: PlatformSource,
    board: BoardItem,
    onBack: () -> Unit,
    loadPage: suspend (Context, String, String, Int) -> PlaylistPage = { context, source, id, page ->
        OnlineRepository.boardBooks(context, source, id, page)
    },
    loadChapters: (suspend (String, Int) -> KwBookApi.BookChapters)? = null,
) = key(platform.id, board.bangid) {
    val context = LocalContext.current
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    var opened by remember { mutableStateOf<OnlinePlaylist?>(null) }
    BackHandler(enabled = opened == null, onBack = onBack)
    DetailPageHost(
        target = opened,
        contentKey = { "${it.source}:${it.id}" },
        detail = { playlist ->
            PlaylistDetailContent(
                playlist,
                onBack = { opened = null },
                emptyHint = "该有声专辑暂无可播放章节",
                loadBookPage = loadChapters,
            )
        },
    ) {
        BookCatalogContent(
            cacheKey = "boardBooksPage.${platform.id}.${board.bangid}",
            loadPage = { page ->
                val result = loadPage(context, platform.id, board.bangid, page)
                KwBookApi.BookPage(result.list, result.hasMore == true, result.total)
            },
            onOpen = { opened = it },
            primaryHeader = { listState ->
                BoardDetailHeader(board.name, onBack, rememberFastScrollToTop(listState))
            },
            pullEnabled = pullEnabled,
            emptyMessage = "榜单暂无有声作品",
            padding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 24.dp),
        )
    }
}

@Composable
private fun BoardDetailHeader(
    title: String,
    onBack: () -> Unit,
    scrollToTop: () -> Unit,
    action: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(MeloraIcons.Back, contentDescription = "返回", tint = TextMain)
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        action()
    }
}

// 榜单歌曲详情
@Composable
internal fun BoardDetailContent(
    platform: PlatformSource,
    board: BoardItem,
    onBack: () -> Unit,
    loadPage: suspend (Context, String, String, Int) -> SongPage = ::loadBoardPage,
): Unit = if (board.isBookChart(platform.id)) {
    BoardBookDetailContent(platform, board, onBack)
} else key(platform.id, board.bangid) {
    val context = LocalContext.current
    val queueId = "board.${platform.id}.${board.bangid}"
    val listState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(listState)
    BackHandler(onBack = onBack)
    var page by remember { mutableStateOf(OnlineCache.peek<SongPage>(boardPageCacheKey(platform.id, board.bangid))) }
    var request by remember { mutableStateOf<Int?>(1) }
    var error by remember { mutableStateOf<String?>(null) }
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()

    LaunchedEffect(request) {
        val target = request ?: return@LaunchedEffect
        val previous = page.takeIf { target > 1 }
        error = null
        suspend fun fetch(number: Int) = loadPage(context, platform.id, board.bangid, number)
        try {
            runCatchingCancellable {
                val result = fetch(target)
                val merged = previous?.append(result, target) ?: result.forRequestedPage(target)
                merged.loadUntilPlayable(previous?.list?.size ?: 0, ::fetch)
            }.onSuccess { page = it }.onFailure {
                if (page?.list.isNullOrEmpty()) error = it.message ?: "榜单歌曲加载失败"
                else if (previous != null) PlaybackController.postMessage(context, it.message ?: "加载更多失败")
            }
        } finally {
            request = null
        }
    }

    val songs = page?.list.orEmpty()
    val hasMore = page?.hasMore() == true
    val footerKey = "board-more:${page?.page}:${songs.size}"
    fun loadMore() {
        val latest = page ?: return
        if (request == null && latest.hasMore()) request = latest.page + 1
    }

    val playAll: () -> Unit = {
        recordContainerPlayback(
            UserLibrary.PlayContainer(
                kind = "board",
                id = board.bangid,
                name = board.name,
                img = board.img ?: songs.firstOrNull()?.img,
                source = platform.id,
                queueId = queueId,
            ),
        )
        PlaybackController.playQueue(
            context,
            songs.toUiTracks(),
            0,
            queueId,
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = usesWideCollectionDetail(maxWidth, maxHeight, LocalDensity.current.fontScale)
        val count = page?.total?.takeIf { it > 0 }?.let { "$it 首" }.orEmpty()
        val detailSource = rememberHazeState()
        ChromeScaffold(
            contentSource = if (wide) detailSource else null,
            modifier = if (wide) Modifier.widthIn(max = CollectionDetailMaxWidth).padding(horizontal = CollectionDetailSidePadding) else Modifier,
            expectedTopBarHeight = if (wide) 0.dp else 64.dp,
            topBar = {
                if (!wide) BoardDetailHeader(board.name, onBack, scrollToTop) {
                    if (songs.isNotEmpty()) PlayAllPill(Modifier.padding(end = 8.dp), onClick = playAll)
                }
            },
        ) {
            LoadMoreOnScroll(
                listState, enabled = hasMore && songs.isNotEmpty(), loading = request != null, contentCount = songs.size,
                footerKey = footerKey, fillViewport = true, onLoadMore = ::loadMore,
            )
            val snapshot = songs
            val sourceUids = remember(snapshot) { snapshot.map(OnlineSong::audioUid) }
            val panel = if (wide) Modifier.background(MeloraAppearance.card) else Modifier
            val panelEnd = if (wide) Modifier.clip(RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)).then(panel) else Modifier
            CollectionTrackList(
                overscrollEffect = rememberListEdgeEffect(
                    enabled = snapshot.isNotEmpty(),
                    hasMore = hasMore || request != null,
                ),
                title = board.name,
                source = detailSource,
                onPlay = playAll.takeIf { snapshot.isNotEmpty() },
                state = listState, wide = wide, count = count,
                onBack = onBack, onScrollToTop = scrollToTop,
                modifier = Modifier.fillMaxSize(),
                banner = {
                    CollectionDetailBanner(
                        image = board.img ?: songs.firstOrNull()?.img,
                        title = board.name,
                        section = "排行榜",
                        contextLine = sourceAliasDisplay(platform.id, platform.boardLabel),
                        summary = count,
                        description = "",
                        onBack = onBack,
                        modifier = Modifier.padding(top = 12.dp, bottom = 18.dp).testTag("board-detail-banner"),
                        coverKind = if (board.img != null) CoverKind.Board else CoverKind.Song,
                    ) {
                        PlayAllPill(enabled = songs.isNotEmpty(), filled = true, onClick = playAll)
                    }
                },
            ) {
                if (snapshot.isEmpty()) {
                    item("board-state") {
                        val stateModifier = if (wide) panelEnd else Modifier.fillParentMaxHeight()
                        when {
                            request != null -> SkeletonSongList(modifier = stateModifier)
                            error != null -> ErrorState(error!!, onRetry = { request = 1 }, modifier = stateModifier)
                            else -> EmptyState("榜单暂无歌曲", stateModifier)
                        }
                    }
                }
                itemsIndexed(snapshot, key = { _, song -> song.uid }) { index, song ->
                    Box(if (index == snapshot.lastIndex && !hasMore) panelEnd else panel) {
                        OnlineSongRow(
                            song = song,
                            showAlbum = true,
                            leadingIndex = if (wide) index + 1 else null,
                            highlightContainer = wide,
                            isFavorite = song.uid in favoriteUids,
                            onMore = { moreSong = song },
                            onClick = {
                                recordContainerPlayback(
                                    UserLibrary.PlayContainer(
                                        kind = "board",
                                        id = board.bangid,
                                        name = board.name,
                                        img = board.img ?: snapshot.firstOrNull()?.img,
                                        source = platform.id,
                                        queueId = queueId,
                                    ),
                                )
                                PlaybackController.playFromCollection(
                                    context,
                                    selected = UiTrack.fromOnline(song),
                                    startIndex = index,
                                    queueId = queueId,
                                    sourceUids = sourceUids,
                                ) { trackIndex -> UiTrack.fromOnline(snapshot[trackIndex]) }
                            },
                        )
                    }
                }
                if (hasMore) {
                    item(footerKey) {
                        Row(
                            modifier = panelEnd
                                .fillMaxWidth()
                                .clickable(enabled = request == null, onClick = ::loadMore)
                                .padding(vertical = 16.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(if (request != null) "加载中…" else "加载更多", fontSize = 13.sp, color = BrandBlue)
                        }
                    }
                }
            }
        }
    }

    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}

// 加载态和真实榜单共用卡片外框，拉取预览或补齐封面不会改变垂类榜单的位置。
@Composable
private fun FeaturedBoardFrame(
    layout: FeaturedBoardLayout,
    modifier: Modifier = Modifier,
    brush: Brush? = null,
    header: @Composable BoxScope.() -> Unit,
    previews: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val shape = RoundedCornerShape(if (layout.isGrid) 20.dp else 16.dp)
    Surface(
        shape = shape,
        color = CardWhite,
        border = if (brush == null) MeloraAppearance.cardBorder else null,
        modifier = modifier.fillMaxWidth(),
    ) {
        val inner = Modifier
            .fillMaxWidth()
            .then(if (brush == null) Modifier else Modifier.background(brush).drawWithCache {
                val light = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.19f), Color.Transparent),
                    center = Offset(size.width * 0.56f, size.height * 0.28f),
                    radius = size.width * 0.53f,
                )
                onDrawBehind { drawRect(light) }
            })
            .padding(horizontal = layout.padding)
        if (layout.isGrid) {
            Column(inner.padding(vertical = layout.padding), verticalArrangement = Arrangement.spacedBy(layout.sectionsGap)) {
                Box(Modifier.fillMaxWidth().height(layout.headerHeight(density)), content = header)
                Box(Modifier.fillMaxWidth().height(layout.songHeight(density) * BOARD_PREVIEW_LIMIT)) {
                    previews()
                }
            }
        } else {
            Row(
                modifier = inner.height(layout.cardHeight(density)),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.widthIn(max = 96.dp / LIST_COVER_FRACTION)
                        .fillMaxWidth(LIST_COVER_FRACTION).fillMaxHeight(),
                    content = header,
                )
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) { previews() }
            }
        }
    }
}

@Composable
private fun LeaderboardTitle(wide: Boolean) {
    Row(
        modifier = Modifier.testTag("leaderboard-official-header").semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (wide) {
            Icon(MeloraIcons.Hot, null, tint = BrandBlue, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(if (wide) "官方榜" else "排行榜", color = TextMain, fontSize = if (wide) 18.sp else 19.sp,
            fontWeight = if (wide) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
        Spacer(Modifier.width(8.dp))
        Text("每日更新", color = TextSub, fontSize = if (wide) 13.sp else 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GenreHeading(layout: FeaturedBoardLayout, loading: Boolean = false) {
    val title = "更多垂类榜单"
    val fontSize = if (layout.isGrid) 20.sp else 17.sp
    val weight = if (layout.isGrid) FontWeight.SemiBold else FontWeight.Medium
    val iconSize = if (layout.isGrid) 20.dp else 18.dp
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = if (layout.isGrid) 4.dp else 8.dp).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (loading) {
            ShimmerBox(Modifier.size(iconSize), cornerRadius = 6.dp)
            ShimmerTextLine(title, fontSize, fontWeight = weight, shimmerHeight = 17.dp)
        } else {
            Icon(DuotoneIcons.Compass, null, tint = BrandBlue, modifier = Modifier.size(iconSize))
            Text(
                title,
                color = TextMain,
                fontSize = fontSize,
                fontWeight = weight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SkeletonLeaderboard(
    featuredLayout: FeaturedBoardLayout,
    genreColumns: Int,
    modifier: Modifier = Modifier,
) = WithSkeletonPulse {
    Column(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(featuredLayout.rowGap),
    ) {
        repeat(BOARD_PREVIEW_LIMIT / featuredLayout.columns) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FEATURED_BOARD_SPACING_DP.dp)) {
                repeat(featuredLayout.columns) {
                    FeaturedBoardFrame(
                        layout = featuredLayout,
                        modifier = Modifier.weight(1f),
                        header = {
                            if (featuredLayout.isGrid) {
                                ShimmerBox(
                                    Modifier.align(Alignment.TopStart).fillMaxWidth(0.34f).height(20.dp),
                                )
                                ShimmerBox(
                                    Modifier.align(Alignment.BottomStart).size(featuredLayout.playSize),
                                    cornerRadius = featuredLayout.playSize / 2,
                                )
                                ShimmerBox(
                                    Modifier.align(Alignment.CenterEnd).size(featuredLayout.coverSize),
                                    cornerRadius = 10.dp,
                                )
                            } else {
                                ShimmerBox(Modifier.fillMaxWidth().aspectRatio(1f).align(Alignment.CenterStart), cornerRadius = 12.dp)
                            }
                        },
                        previews = { BoardPreviewSkeleton(featuredLayout) },
                    )
                }
            }
        }
        GenreHeading(featuredLayout, loading = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GENRE_BOARD_SPACING_DP.dp)) {
            repeat(genreColumns) {
                CoverSkeleton(Modifier.weight(1f).aspectRatio(1f), GenreCoverRadius)
            }
        }
    }
}

@Composable
private fun BoardPreviewSkeleton(layout: FeaturedBoardLayout, ink: Color? = null) {
    val height = layout.songHeight(LocalDensity.current)
    WithSkeletonPulse {
        Column(Modifier.fillMaxWidth().testTag("leaderboard-preview-loading").clearAndSetSemantics {}) {
            repeat(BOARD_PREVIEW_LIMIT) {
                Row(
                    Modifier.fillMaxWidth().height(height),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ShimmerBox(
                        Modifier.fillMaxWidth(0.54f).height(11.dp),
                        baseColor = ink?.copy(alpha = 0.12f),
                        highlightColor = ink?.copy(alpha = 0.22f),
                    )
                    ShimmerBox(
                        Modifier.fillMaxWidth(0.42f).height(9.dp),
                        baseColor = ink?.copy(alpha = 0.10f),
                        highlightColor = ink?.copy(alpha = 0.18f),
                    )
                }
            }
        }
    }
}

@Composable
private fun BoardPeekCard(
    platform: String,
    board: BoardItem,
    layout: FeaturedBoardLayout,
    position: Int,
    preview: BoardPreview,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isBookChart = board.isBookChart(platform)
    val entries = preview.entries
    val failed = preview.failed
    val loaded = preview.loaded
    var attempt by remember(preview) { mutableIntStateOf(0) }

    LaunchedEffect(preview, attempt) { preview.load(context) }

    val eInk = MeloraAppearance.isEInk
    val useGradient = layout.isGrid && !eInk
    val ink = if (useGradient) Color.White else TextMain
    val secondaryInk = if (useGradient) Color.White.copy(alpha = 0.76f) else TextSub
    val previewCoverKind = if (isBookChart) CoverKind.Book else CoverKind.Song
    val accent = peakBadges[position % peakBadges.size]
    val queueId = "board.$platform.${board.bangid}"
    val onPlay: () -> Unit = { playBoard(context, platform, board) }
    FeaturedBoardFrame(
        layout = layout,
        modifier = modifier.testTag("leaderboard-featured-${board.bangid}"),
        brush = featuredGradients[position % featuredGradients.size].takeIf { useGradient },
        header = {
            if (layout.isGrid) {
                val covers = entries.take(BOARD_PREVIEW_LIMIT).mapNotNull { entry ->
                    entry.artwork ?: rememberOnlineSongCover(entry.song, enabled = true)
                }.filter(::isLoadableArtworkUri).distinct()
                FeaturedBoardHeader(
                    title = board.name,
                    covers = covers.ifEmpty { listOf(board.img) },
                    coverKind = if (covers.isEmpty()) CoverKind.Board else previewCoverKind,
                    layout = layout,
                    ink = ink,
                    onOpen = onOpen,
                    play = { button ->
                        if (!isBookChart) CardPlayButton(
                            queueId = queueId,
                            onPlay = onPlay,
                            modifier = button,
                            size = layout.playSize,
                            iconSize = if (layout == FeaturedBoardLayout.CompactGrid) 21.dp else 22.dp,
                            background = if (eInk) TextMain else Color.White,
                            tint = if (eInk) CardWhite else Color(0xFF19212D),
                        )
                    },
                )
            } else {
                val previewCover = entries.firstNotNullOfOrNull { it.artwork?.takeIf(::isLoadableArtworkUri) }
                    ?: rememberOnlineSongCover(entries.firstOrNull()?.song, enabled = true)
                CompactBoardHeader(
                    title = board.name,
                    cover = previewCover ?: board.img?.takeIf { loaded || failed },
                    coverKind = if (previewCover == null) CoverKind.Board else previewCoverKind,
                    accent = accent,
                    onOpen = onOpen,
                    play = { if (!isBookChart) CoverPlayButton(queueId, onPlay) },
                )
            }
        },
        previews = {
            Crossfade(
                targetState = when {
                    entries.isNotEmpty() -> 1
                    failed -> 2
                    loaded -> 3
                    else -> 0
                },
                modifier = Modifier.fillMaxSize(),
                animationSpec = if (eInk) snap() else tween(durationMillis = 200),
                label = "peekSwap",
            ) { phase ->
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = if (layout.isGrid && phase == 1) Alignment.TopStart else Alignment.CenterStart,
                ) {
                    when (phase) {
                        1 -> BoardPreviewSongs(
                            entries = entries,
                            layout = layout,
                            ink = ink,
                            secondaryInk = secondaryInk,
                            rankInk = when {
                                layout.isGrid || eInk -> ink
                                MeloraAppearance.isDark -> peakBadgesDark[position % peakBadgesDark.size]
                                else -> accent
                            },
                            onClick = { entry ->
                                val song = entry.song
                                if (song != null) PlaybackController.playTrack(context, UiTrack.fromOnline(song))
                                else onOpen()
                            },
                        )
                        2 -> Box(
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = { attempt++ },
                            ),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = "榜单数据暂不可用，点击重试",
                                fontSize = 12.sp,
                                color = if (useGradient) ink else BrandBlue,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        3 -> Text(
                            text = if (isBookChart) "榜单暂无有声作品" else "榜单暂无歌曲",
                            fontSize = 12.sp,
                            color = secondaryInk,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        else -> BoardPreviewSkeleton(layout, ink.takeIf { useGradient })
                    }
                }
            }
        },
    )
}

@Composable
private fun FeaturedBoardHeader(
    title: String,
    covers: List<String?>,
    coverKind: CoverKind,
    layout: FeaturedBoardLayout,
    ink: Color,
    onOpen: () -> Unit,
    play: @Composable (Modifier) -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val radius = if (layout == FeaturedBoardLayout.CompactGrid) 8 else 11
    val endInset = 6.dp
    val stackWidth = layout.coverSize + layout.coverSpacing * (BOARD_PREVIEW_LIMIT - 1) + endInset * 2
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClickLabel = "查看榜单", onClick = onOpen),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = stackWidth).align(Alignment.TopStart),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    color = ink,
                    fontSize = layout.titleSize,
                    lineHeight = layout.titleLineHeight,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    MeloraIcons.ChevronRight,
                    contentDescription = null,
                    tint = ink.copy(alpha = 0.76f),
                    modifier = Modifier.size(if (layout == FeaturedBoardLayout.CompactGrid) 14.dp else 18.dp),
                )
            }
            covers.indices.reversed().forEach { index ->
                val turning = when {
                    eInk -> 0f
                    covers.size == 1 -> 7f
                    index == 0 -> -9f
                    index == covers.lastIndex -> 9f
                    else -> -1f
                }
                SongArtwork(
                    covers[index],
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .offset(x = -(endInset + layout.coverSpacing * (covers.lastIndex - index)))
                        .rotate(turning)
                        .size(layout.coverSize)
                        .shadow(if (eInk) 0.dp else 5.dp, RoundedCornerShape(radius.dp))
                        .background(ink.copy(alpha = 0.12f), RoundedCornerShape(radius.dp)),
                    cornerRadius = radius,
                    kind = coverKind,
                )
            }
        }
        play(Modifier.align(Alignment.BottomStart).padding(bottom = 4.dp))
    }
}

@Composable
private fun CompactBoardHeader(
    title: String,
    cover: String?,
    coverKind: CoverKind,
    accent: Color,
    onOpen: () -> Unit,
    play: @Composable BoxScope.() -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val color = if (eInk) Color.Black else accent
    val density = LocalDensity.current
    val shade = remember {
        Brush.verticalGradient(
            0f to Color(0xAA101523), 0.36f to Color(0x66101523),
            0.72f to Color(0x10101523), 1f to Color(0x48101523),
        )
    }
    Box(
        modifier = Modifier.fillMaxSize().clickable(role = Role.Button, onClickLabel = "查看榜单", onClick = onOpen),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp)).background(color),
        ) {
            if (cover != null && isLoadableArtworkUri(cover)) {
                SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = 0, crossfade = !eInk, kind = coverKind)
            }
            Box(Modifier.fillMaxSize().background(shade))
            Text(
                title,
                style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading),
                color = Color.White,
                fontSize = with(density) { minOf(15.sp.toDp(), 18.dp).toSp() },
                lineHeight = with(density) { minOf(19.sp.toDp(), 22.dp).toSp() },
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 8.dp, bottom = 32.dp),
            )
            play()
        }
    }
}

@Composable
private fun BoardPreviewSongs(
    entries: List<BoardPreviewEntry>,
    layout: FeaturedBoardLayout,
    ink: Color,
    secondaryInk: Color,
    rankInk: Color,
    onClick: (BoardPreviewEntry) -> Unit,
) {
    val grid = layout.isGrid
    val rankWidth = if (layout == FeaturedBoardLayout.Grid) 22.dp else 18.dp
    val songHeight = layout.songHeight(LocalDensity.current)
    Column(Modifier.fillMaxWidth()) {
        entries.take(BOARD_PREVIEW_LIMIT).forEachIndexed { index, entry ->
            Row(
                modifier = Modifier.fillMaxWidth().height(songHeight)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = { onClick(entry) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val current = entry.song?.let { isCurrentListSong(it) } == true
                if (current) {
                    PlaybackBars(
                        advancing = LocalSongListState.current.advancing.value,
                        color = if (grid) ink else BrandBlue,
                        modifier = Modifier.width(rankWidth).padding(end = rankWidth - 14.dp),
                        motionEnabled = !MeloraAppearance.isEInk,
                    )
                } else {
                    Text(
                        text = "${index + 1}",
                        fontSize = if (layout == FeaturedBoardLayout.Grid) 14.sp else 12.sp,
                        fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Medium,
                        color = if (index == 0) rankInk else secondaryInk,
                        modifier = Modifier.width(rankWidth),
                    )
                }
                Text(
                    text = entry.name,
                    fontSize = if (layout == FeaturedBoardLayout.Grid) 15.sp else 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (current && !grid) BrandBlue else ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (entry.subtitle.isNotBlank()) {
                    Spacer(Modifier.padding(horizontal = 5.dp).size(2.dp).background(secondaryInk, CircleShape))
                    Text(
                        text = entry.subtitle,
                        fontSize = if (layout == FeaturedBoardLayout.Grid) 12.sp else 11.sp,
                        color = secondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // 只限制歌手的最大宽度，短名字省下的空间全部留给歌名。
                        modifier = Modifier.layout { measurable, constraints ->
                            val artist = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth * 3 / 8))
                            layout(artist.width, artist.height) { artist.placeRelative(0, 0) }
                        },
                    )
                }
            }
        }
    }
}

// 用相同的行分组和图片缓存预取接下来的两排，重叠的行继续加载，快滑离开的请求自动取消。
@Composable
private fun PreloadGenreCovers(
    state: LazyListState,
    firstGenreIndex: Int,
    rows: List<List<BoardItem>>,
    sizePx: Int,
) {
    val next by remember(state, firstGenreIndex) {
        derivedStateOf {
            val last = state.layoutInfo.visibleItemsInfo.lastOrNull()
            if (last == null) -1 else last.index + 1 - firstGenreIndex
        }
    }
    if (next !in rows.indices) return
    val context = LocalContext.current
    val urls = rows.subList(next, minOf(next + 2, rows.size)).flatten()
        .mapNotNull { it.img?.takeIf(::isLoadableArtworkUri) }.distinct()
    urls.forEach { url ->
        key(url) {
            LaunchedEffect(context, sizePx) {
                // 先让可见卡片发起请求，略过快速滑动中一闪而过的行。
                delay(60)
                SingletonImageLoader.get(context).execute(
                    ImageRequest.Builder(context).data(url).size(sizePx).scale(Scale.FILL)
                        .precision(Precision.INEXACT).build(),
                )
            }
        }
    }
}

private val genreTitleShade = Brush.verticalGradient(
    0f to Color.Transparent,
    0.42f to Color.Black.copy(alpha = 0.44f),
    0.76f to Color.Black.copy(alpha = 0.78f),
    1f to Color.Black.copy(alpha = 0.88f),
)

// 榜名、底色与播放入口随目录一同显示，透明海报和慢请求都不会露出画布。
@Composable
private fun GenreBoardCard(
    platform: String,
    board: BoardItem,
    tagColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isBookChart = board.isBookChart(platform)
    val ink = MeloraAppearance.isEInk
    val base = if (ink) Color.DarkGray else tagColor
    val background = remember(base) {
        Brush.linearGradient(listOf(base.copy(alpha = 0.85f), base.copy(alpha = 0.45f)))
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(GenreCoverRadius),
        color = CardWhite,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.fillMaxWidth().aspectRatio(1f),
    ) {
        Box(Modifier.fillMaxSize().background(background)) {
            val cover = board.img?.takeIf(::isLoadableArtworkUri)
            if (cover != null) {
                SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = 16, crossfade = !ink, kind = CoverKind.Board)
            } else {
                Text(
                    text = board.name.take(2),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.align(Alignment.Center).clearAndSetSemantics {},
                )
            }
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.62f).align(Alignment.BottomCenter).background(genreTitleShade))
            Text(
                text = board.name,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 14.sp,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(start = 8.dp, end = if (isBookChart) 8.dp else 36.dp, bottom = 8.dp),
            )
            if (!isBookChart) {
                CoverPlayButton(
                    queueId = "board.$platform.${board.bangid}",
                    onPlay = { playBoard(context, platform, board) },
                )
            }
        }
    }
}
