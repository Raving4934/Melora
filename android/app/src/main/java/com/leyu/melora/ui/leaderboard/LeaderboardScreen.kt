package com.leyu.melora.ui.leaderboard

import com.leyu.melora.ui.theme.currentWindowLayout
import dev.chrisbanes.haze.rememberHazeState
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.ChromeBackButton
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.OnHomeListReselect
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.PlayAllPill
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.CollectionDetailBanner
import com.leyu.melora.ui.common.CollectionSongSearch
import com.leyu.melora.ui.common.FilteredSongs
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.SongSelectionTopBar
import com.leyu.melora.ui.common.SongSelectionButton
import com.leyu.melora.ui.common.SongBatchActionsBar
import androidx.compose.foundation.text.input.rememberTextFieldState
import com.leyu.melora.ui.common.CollectionTrackList
import com.leyu.melora.ui.common.CollectionDetailMaxWidth
import com.leyu.melora.ui.common.CollectionDetailSidePadding
import com.leyu.melora.ui.common.usesWideCollectionDetail
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.LoadMoreFooter
import com.leyu.melora.ui.common.MAX_FILTERED_PAGE_SKIPS
import com.leyu.melora.ui.common.loadMoreOnScroll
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
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.leyu.melora.playback.sdk.catalogMessage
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
import com.leyu.melora.playback.sdk.playlistListCodec
import com.leyu.melora.playback.sdk.songPageCodec
import com.leyu.melora.ui.audiobook.BookCatalogContent
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.bookAlbumDetailSaver
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.CoverPlayButton
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.PlaybackBars
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.pageInput
import com.leyu.melora.ui.common.rememberSkeletonVisible
import com.leyu.melora.ui.common.CoverSkeleton
import com.leyu.melora.ui.common.finishSkeleton
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.ShimmerTextLine
import com.leyu.melora.ui.common.SkeletonRows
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
private fun boardPageCacheKey(platform: String, boardId: String) = "boardSongsPage.$platform.$boardId"
private fun bookBoardPreviewCacheKey(platform: String, boardId: String) = "boardBooksPreview.$platform.$boardId"

private enum class LeaderboardLoad { Initial, Retry, Refresh }
private class LeaderboardRequest(val kind: LeaderboardLoad)
private fun boardDirectoryCacheKey(platform: PlatformSource) = "boards.${platform.id}"

private class LeaderboardPage(val platform: PlatformSource, val listState: LazyListState) {
    val cacheKey = boardDirectoryCacheKey(platform)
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

private val BoardSelectionSaver = listSaver<BoardSelection?, String>(
    save = { target ->
        target?.let { listOf(it.platform.id, it.board.bangid, it.board.name.take(256)) }.orEmpty()
    },
    restore = { fields ->
        val platform = PlatformSource.musicPlatform(fields.getOrNull(0))
        val bangid = fields.getOrNull(1)
        val name = fields.getOrNull(2)
        if (platform == null || bangid.isNullOrBlank() || name.isNullOrBlank()) null
        else {
            val board = OnlineCache.peek<List<BoardItem>>(boardDirectoryCacheKey(platform))
                ?.firstOrNull { it.bangid == bangid }
                ?: BoardItem(id = bangid, name = name, bangid = bangid)
            BoardSelection(platform, board)
        }
    },
)

/** 榜单保存完整的首批可播结果。预览、快捷播放及详情沿用同一份快照。 */
internal suspend fun loadBoardFirstPage(
    context: Context,
    platform: String,
    boardId: String,
    force: Boolean = false,
    onCached: (SongPage) -> Unit = {},
    fetch: suspend (Int) -> SongPage,
): SongPage = OnlineCache.refreshPage(
    context, boardPageCacheKey(platform, boardId), BOARD_PREVIEW_TTL_MS, songPageCodec,
    force = force,
    cancelWhenUnobserved = true,
    acceptCached = { it.list.isNotEmpty() },
    cacheResult = { it.list.isNotEmpty() },
    onCached = onCached,
) { firstPlayableBoardPage(fetch) }

private suspend fun firstPlayableBoardPage(fetch: suspend (Int) -> SongPage): SongPage =
    fetch(1).forRequestedPage(1).loadUntilPlayable(maxSkips = MAX_FILTERED_PAGE_SKIPS, fetch = fetch)

private data class BoardPreviewEntry(
    val name: String,
    val subtitle: String,
    val artwork: String?,
    val song: OnlineSong? = null,
)

private fun OnlineSong.boardPreviewEntry() = BoardPreviewEntry(name, singer, img, song = this)
private fun OnlinePlaylist.boardPreviewEntry() = BoardPreviewEntry(name, author, img)
private fun SongPage.previewEntries() = list.take(BOARD_PREVIEW_LIMIT).map(OnlineSong::boardPreviewEntry)

private fun cachedBoardPreview(platform: String, board: BoardItem): List<BoardPreviewEntry> =
    if (board.isBookChart(platform)) {
        OnlineCache.peek<List<OnlinePlaylist>>(bookBoardPreviewCacheKey(platform, board.bangid))
            .orEmpty().take(BOARD_PREVIEW_LIMIT).map(OnlinePlaylist::boardPreviewEntry)
    } else {
        OnlineCache.peek<SongPage>(boardPageCacheKey(platform, board.bangid))?.previewEntries().orEmpty()
    }

private suspend fun loadBoardPreviewEntries(
    context: Context,
    platform: String,
    board: BoardItem,
    force: Boolean,
    onCached: (List<BoardPreviewEntry>) -> Unit,
): List<BoardPreviewEntry> =
    if (board.isBookChart(platform)) {
        OnlineCache.refreshPage(
            context, bookBoardPreviewCacheKey(platform, board.bangid), BOARD_PREVIEW_TTL_MS, playlistListCodec,
            force = force,
            cancelWhenUnobserved = true,
            onCached = { onCached(it.map(OnlinePlaylist::boardPreviewEntry)) },
        ) {
            OnlineRepository.boardBooks(context, platform, board.bangid, page = 1, limit = BOARD_PREVIEW_LIMIT)
                .list.take(BOARD_PREVIEW_LIMIT)
        }.map(OnlinePlaylist::boardPreviewEntry)
    } else {
        loadBoardFirstPage(context, platform, board.bangid, force, onCached = { onCached(it.previewEntries()) }) {
            OnlineRepository.boardSongs(context, platform, board.bangid, page = it)
        }.previewEntries()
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
            val result = runCatchingCancellable {
                loadBoardPreviewEntries(context, platform, board, force) { cached ->
                    if (request === current && entries.isEmpty()) entries = cached
                }
            }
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

private fun BoardItem.playContainer(platform: String, artwork: String?): UserLibrary.PlayContainer =
    UserLibrary.PlayContainer(
        kind = "board",
        id = bangid,
        name = name,
        img = img ?: artwork,
        source = platform,
        queueId = "board.$platform.$bangid",
    )

internal fun playBoard(
    context: Context,
    platform: String,
    board: BoardItem,
    loadPage: suspend (Int) -> SongPage = { OnlineRepository.boardSongs(context, platform, board.bangid, it) },
) {
    val queueId = "board.$platform.${board.bangid}"
    PlaybackController.requestQueue(
        context, queueId, boardPageCacheKey(platform, board.bangid), songs = SongPage::list,
        container = { songs -> board.playContainer(platform, songs.firstOrNull()?.img) },
        cacheTtlMs = BOARD_PREVIEW_TTL_MS, codec = songPageCodec,
    ) { firstPlayableBoardPage(loadPage) }
}

private val peakBadges = listOf(Color(0xFFB93253), Color(0xFFAB5014), Color(0xFF315FBF))
private val peakBadgesDark = listOf(Color(0xFFFF8DA7), Color(0xFFFFB46B), Color(0xFF87B3FF))

private val featuredDiscColor = Brush.radialGradient(
    listOf(Color(0xFF262A35), Color(0xFF171A21), Color(0xFF0E1118)),
)

private val GenreCoverRadius = 16.dp
private val genreTagColors = listOf(
    Color(0xFF059669), Color(0xFF7C3AED), Color(0xFFDB2777),
    Color(0xFF2563EB), Color(0xFFD97706), Color(0xFF4B5563),
)
private val FeaturedTopGap = 8.dp
private const val LIST_COVER_FRACTION = 0.36f
private const val FEATURED_BOARD_MIN_CARD_WIDTH_DP = 172f
private const val FEATURED_BOARD_COLUMN_RESERVE_DP = 8f
private const val GENRE_BOARD_MIN_CARD_WIDTH_DP = 132f
private const val GENRE_BOARD_SPACING_DP = 8f

internal enum class FeaturedBoardLayout(val columns: Int) {
    List(1), CompactGrid(3), Grid(3);

    val isGrid: Boolean get() = this != List
    val padding get() = when (this) {
        List, CompactGrid -> 12.dp
        Grid -> 16.dp
    }
    val titleSize get() = if (this == CompactGrid) 14.sp else 17.sp
    val titleLineHeight get() = if (this == CompactGrid) 18.sp else 22.sp
    val playSize get() = if (this == CompactGrid) 30.dp else 32.dp
    val rowGap get() = if (isGrid) 16.dp else 12.dp
    val coverSize get() = if (this == CompactGrid) 40.dp else 54.dp
    val discInset get() = if (this == CompactGrid) 9.dp else 14.dp
    val sectionsGap get() = 8.dp

    fun headerHeight(density: Density) = with(density) {
        maxOf(48.dp, coverSize, titleLineHeight.toDp() * 2)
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
    val cardWidth = availableWidthDp / 3f - FEATURED_BOARD_COLUMN_RESERVE_DP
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
    isDetail: Boolean = false,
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
    var selectedBoard by rememberSaveable(stateSaver = BoardSelectionSaver) { mutableStateOf<BoardSelection?>(null) }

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
                        PlaybackController.postMessage(context, failure.catalogMessage("榜单同步失败"))
                    } else if (page.boards.isEmpty()) {
                        page.error = failure.catalogMessage("榜单加载失败")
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
            // 首屏先画等高卡片，切平台时先保留旧榜。仅慢请求显示骨架，连切不重置计时。
            val skeleton = rememberSkeletonVisible(null, page.loading)
            var previous by remember { mutableStateOf<LeaderboardPage?>(null) }
            val visible = when {
                skeleton -> null
                page.loading -> previous
                else -> page
            }
            SideEffect { previous = visible }
            ChromeScaffold(
                modifier = Modifier.fillMaxSize(),
                expectedTopBarHeight = chromeTitleHeight(),
                topBar = { primaryHeader { LeaderboardTitle(isDetail) } },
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
                                showDetails = skeleton,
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
            FeaturedBoardRow(featuredLayout, rowItems.size) { index, modifier ->
                val board = rowItems[index]
                key(board.bangid) {
                    BoardPeekCard(
                        platform = platform.id,
                        board = board,
                        layout = featuredLayout,
                        position = boards.indexOf(board),
                        preview = previewStates.getValue(board.bangid),
                        onOpen = { onOpen(board) },
                        modifier = modifier,
                    )
                }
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
    var opened by rememberSaveable(stateSaver = bookAlbumDetailSaver) { mutableStateOf<OnlinePlaylist?>(null) }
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
        modifier = Modifier.fillMaxWidth().height(chromeTitleHeight()).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeBackButton(onBack)
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
            verticalArrangement = Arrangement.Center,
        ) {
            ChromeTitle(title)
        }
        action()
    }
}

private data class BoardDetailRequest(val page: Int, val force: Boolean = false)

// 榜单歌曲详情
@Composable
internal fun BoardDetailContent(
    platform: PlatformSource,
    board: BoardItem,
    onBack: () -> Unit,
    loadPage: suspend (Context, String, String, Int) -> SongPage = { context, source, id, page ->
        OnlineRepository.boardSongs(context, source, id, page)
    },
): Unit = if (board.isBookChart(platform.id)) {
    BoardBookDetailContent(platform, board, onBack)
} else key(platform.id, board.bangid) {
    val context = LocalContext.current
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    val queueId = "board.${platform.id}.${board.bangid}"
    val listState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(listState)
    val selection = remember { SongSelectionState() }
    val query = rememberTextFieldState()
    BackHandler { if (selection.active) selection.finish() else onBack() }
    var page by remember { mutableStateOf(OnlineCache.peek<SongPage>(boardPageCacheKey(platform.id, board.bangid))) }
    var request by remember { mutableStateOf<BoardDetailRequest?>(BoardDetailRequest(1)) }
    var retryOnly by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()

    LaunchedEffect(request) {
        val current = request ?: return@LaunchedEffect
        val target = current.page
        val previous = page.takeIf { target > 1 }
        error = null
        suspend fun fetch(number: Int) = loadPage(context, platform.id, board.bangid, number)
        try {
            runCatchingCancellable {
                if (target == 1) {
                    loadBoardFirstPage(context, platform.id, board.bangid, force = current.force, onCached = { cached ->
                        if (page?.list.isNullOrEmpty()) page = cached
                    }, fetch = ::fetch)
                } else {
                    val result = fetch(target)
                    val merged = previous?.append(result, target) ?: result.forRequestedPage(target)
                    merged.loadUntilPlayable(
                        shownCount = previous?.list?.size ?: 0,
                        maxSkips = MAX_FILTERED_PAGE_SKIPS,
                        onFilteredPage = { page = it },
                        fetch = ::fetch,
                    )
                }
            }.onSuccess {
                retryOnly = previous != null && it.hasMore() && it.list.size == previous.list.size
                if (it.list.isNotEmpty() || page?.list.isNullOrEmpty()) page = it
            }.onFailure {
                if (previous != null) retryOnly = true
                if (page?.list.isNullOrEmpty()) error = it.catalogMessage("榜单歌曲加载失败")
                else if (previous != null) PlaybackController.postMessage(context, it.catalogMessage("加载更多失败"))
                else if (current.force) PlaybackController.postMessage(context, it.catalogMessage("榜单同步失败"))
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
        if (request == null && latest.hasMore()) request = BoardDetailRequest(latest.page + 1)
    }

    fun playBoard(tracks: List<OnlineSong>) {
        PlaybackController.playQueue(
            context,
            tracks.toUiTracks(),
            0,
            queueId,
            container = board.playContainer(platform.id, songs.firstOrNull()?.img),
        )
    }
    val playAll = { playBoard(songs) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val tablet = usesWideCollectionDetail(maxWidth, maxHeight, LocalDensity.current.fontScale)
        val wide = tablet && !selection.active
        val filter = if (tablet) query.text.toString().trim() else ""
        val filtered = remember(filter, songs) { FilteredSongs(songs, filter) }
        val results = filtered.items
        LaunchedEffect(filter) { if (filter.isNotEmpty()) listState.scrollToItem(0) }
        val count = page?.total?.takeIf { it > 0 }?.let { "$it 首" }.orEmpty()
        val detailSource = rememberHazeState()
        val stage = if (tablet) Modifier.widthIn(max = CollectionDetailMaxWidth)
            .fillMaxWidth().padding(horizontal = CollectionDetailSidePadding) else Modifier.fillMaxWidth()
        ChromeScaffold(
            contentSource = if (wide) detailSource else null,
            expectedTopBarHeight = if (wide) 0.dp else chromeTitleHeight(),
            topBar = {
                if (selection.active) SongSelectionTopBar(selection, results, modifier = stage) {}
                else if (!wide) BoardDetailHeader(board.name, onBack, scrollToTop) {
                    if (songs.isNotEmpty()) PlayAllPill(Modifier.padding(end = 8.dp), onClick = playAll)
                }
            },
            bottomBar = { SongBatchActionsBar(selection, results) },
        ) {
            val pagination = Modifier.loadMoreOnScroll(
                listState, enabled = hasMore && songs.isNotEmpty(), loading = request != null, contentCount = songs.size,
                footerKey = footerKey, fillViewport = filter.isEmpty(), retryOnly = retryOnly, onLoadMore = ::loadMore,
            )
            val snapshot = songs
            val sourceUids = remember(snapshot) { snapshot.map(OnlineSong::audioUid) }
            PullRefreshContainer(
                scrollState = listState,
                enabled = pullEnabled,
                refreshing = request?.force == true,
                canPull = request == null && !selection.active && error == null && songs.isNotEmpty(),
                onRefresh = { if (request == null) request = BoardDetailRequest(1, force = true) },
            ) {
                CollectionTrackList(
                    overscrollEffect = rememberListEdgeEffect(
                        enabled = snapshot.isNotEmpty(),
                        hasMore = hasMore || request != null,
                    ),
                    title = board.name,
                    source = detailSource,
                    onPlay = playAll.takeIf { snapshot.isNotEmpty() },
                    state = listState, wide = wide, count = count,
                    loading = snapshot.isEmpty() && request != null,
                    numbered = tablet,
                    onBack = onBack, onScrollToTop = scrollToTop,
                    modifier = stage.align(Alignment.TopCenter).fillMaxHeight().then(pagination),
                    banner = {
                        CollectionDetailBanner(
                            image = board.img ?: songs.firstOrNull()?.img,
                            title = board.name,
                            section = "排行榜",
                            contextLine = sourceAliasDisplay(platform.id, platform.boardLabel),
                            summary = count,
                            description = "",
                            onBack = onBack,
                            modifier = Modifier.testTag("board-detail-banner"),
                            compact = true,
                            coverKind = if (board.img != null) CoverKind.Board else CoverKind.Song,
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                PlayAllPill(enabled = songs.isNotEmpty(), filled = true, onClick = playAll)
                                IconButton(onClick = { playBoard(songs.shuffled()) }, enabled = songs.isNotEmpty()) {
                                    Icon(MeloraIcons.Shuffle, "随机播放", tint = TextSub, modifier = Modifier.size(19.dp))
                                }
                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                    CollectionSongSearch(query, scrollingHeader = listState)
                                }
                                SongSelectionButton(selection::start, Modifier.padding(start = 8.dp), enabled = results.isNotEmpty())
                            }
                        }
                    },
                ) {
                    if (snapshot.isEmpty()) {
                        item("board-state") {
                            val stateModifier = if (wide) Modifier else Modifier.fillParentMaxHeight()
                            if (error != null) {
                                ErrorState(error!!, onRetry = { request = BoardDetailRequest(1) }, modifier = stateModifier)
                            } else {
                                EmptyState("榜单暂无歌曲", stateModifier)
                            }
                        }
                    }
                    if (snapshot.isNotEmpty() && results.isEmpty()) item { EmptyState("没有匹配的歌曲") }
                    itemsIndexed(results, key = { _, song -> song.audioUid }) { resultIndex, song ->
                        val index = filtered.sourceIndex(resultIndex)
                        OnlineSongRow(
                            song = song,
                            showAlbum = true,
                            leadingIndex = if (tablet) index + 1 else null,
                            ranked = tablet,
                            selectionMode = selection.active,
                            selected = song.audioUid in selection.selectedUids,
                            highlightContainer = wide,
                            isFavorite = song.audioUid in favoriteUids,
                            onMore = { moreSong = song },
                            onClick = play@{
                                if (selection.active) {
                                    selection.toggle(song.audioUid)
                                    return@play
                                }
                                PlaybackController.playFromCollection(
                                    context,
                                    selected = UiTrack.fromOnline(song),
                                    startIndex = index,
                                    queueId = queueId,
                                    container = board.playContainer(platform.id, snapshot.firstOrNull()?.img),
                                    sourceUids = sourceUids,
                                ) { trackIndex -> UiTrack.fromOnline(snapshot[trackIndex]) }
                            },
                        )
                    }
                    if (hasMore) {
                        item(footerKey) {
                            LoadMoreFooter(
                                loading = request != null, label = "加载更多", loadingLabel = "加载中…", onLoadMore = ::loadMore,
                            )
                        }
                    }
                }
            }
        }
    }

    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}

// 大屏把主榜收进同一张卡片，加载态和实际内容共用分栏与高度。
@Composable
private fun FeaturedBoardRow(
    layout: FeaturedBoardLayout,
    count: Int,
    content: @Composable (Int, Modifier) -> Unit,
) {
    if (!layout.isGrid) {
        content(0, Modifier)
        return
    }
    val dividerHeight = layout.cardHeight(LocalDensity.current) - layout.padding * 2
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("leaderboard-featured-panel"),
        shape = RoundedCornerShape(20.dp),
        color = CardWhite,
        border = MeloraAppearance.cardBorder,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            repeat(count) { index ->
                if (index > 0) {
                    Spacer(Modifier.size(1.dp, dividerHeight).background(MeloraAppearance.divider))
                }
                content(index, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FeaturedBoardFrame(
    layout: FeaturedBoardLayout,
    modifier: Modifier = Modifier,
    header: @Composable BoxScope.() -> Unit,
    previews: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    if (layout.isGrid) {
        Column(
            modifier.padding(layout.padding),
            verticalArrangement = Arrangement.spacedBy(layout.sectionsGap),
        ) {
            Box(Modifier.fillMaxWidth().height(layout.headerHeight(density)), content = header)
            Box(Modifier.fillMaxWidth().height(layout.songHeight(density) * BOARD_PREVIEW_LIMIT)) { previews() }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = CardWhite,
            border = MeloraAppearance.cardBorder,
            modifier = modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(layout.cardHeight(density)).padding(horizontal = layout.padding),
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
private fun LeaderboardTitle(isDetail: Boolean) {
    ChromeTitle("排行榜", Modifier.testTag("leaderboard-official-header"), primary = !isDetail, fontSize = 19.sp)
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
    showDetails: Boolean = true,
) = WithSkeletonPulse {
    Column(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(featuredLayout.rowGap),
    ) {
        repeat(BOARD_PREVIEW_LIMIT / featuredLayout.columns) {
            FeaturedBoardRow(featuredLayout, featuredLayout.columns) { _, cell ->
                FeaturedBoardFrame(
                    layout = featuredLayout,
                    modifier = cell,
                    header = {
                        if (!showDetails) return@FeaturedBoardFrame
                        if (featuredLayout.isGrid) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ShimmerBox(
                                    Modifier.size(featuredLayout.coverSize + featuredLayout.discInset, featuredLayout.coverSize),
                                    cornerRadius = 10.dp,
                                )
                                Box(Modifier.weight(1f)) {
                                    ShimmerBox(Modifier.fillMaxWidth(0.72f).height(17.dp))
                                }
                                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    ShimmerBox(Modifier.size(featuredLayout.playSize), cornerRadius = featuredLayout.playSize / 2)
                                }
                            }
                        } else {
                            ShimmerBox(Modifier.fillMaxWidth().aspectRatio(1f).align(Alignment.CenterStart), cornerRadius = 12.dp)
                        }
                    },
                    previews = { if (showDetails) BoardPreviewSkeleton(featuredLayout) },
                )
            }
        }
        if (!showDetails) return@Column
        GenreHeading(featuredLayout, loading = true)
        SkeletonRows(modifier = Modifier.weight(1f), spacing = featuredLayout.rowGap) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GENRE_BOARD_SPACING_DP.dp)) {
                repeat(genreColumns) { column ->
                    CoverSkeleton(
                        Modifier.weight(1f).aspectRatio(1f).testTag("leaderboard-genre-skeleton-${row * genreColumns + column}"),
                        GenreCoverRadius,
                    )
                }
            }
        }
    }
}

@Composable
private fun BoardPreviewSkeleton(layout: FeaturedBoardLayout) {
    val height = layout.songHeight(LocalDensity.current)
    WithSkeletonPulse {
        Column(Modifier.fillMaxWidth().testTag("leaderboard-preview-loading").clearAndSetSemantics {}) {
            repeat(BOARD_PREVIEW_LIMIT) {
                Row(
                    Modifier.fillMaxWidth().height(height),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (layout.isGrid) ShimmerBox(Modifier.size(8.dp, 11.dp))
                    ShimmerBox(Modifier.fillMaxWidth(0.54f).height(11.dp))
                    ShimmerBox(Modifier.fillMaxWidth(0.42f).height(9.dp))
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
    val previewCoverKind = if (isBookChart) CoverKind.Book else CoverKind.Song
    val accent = peakBadges[position % peakBadges.size]
    val previewCover = entries.firstNotNullOfOrNull { it.artwork?.takeIf(::isLoadableArtworkUri) }
        ?: rememberOnlineSongCover(entries.firstOrNull()?.song, enabled = true)
    val queueId = "board.$platform.${board.bangid}"
    val onPlay: () -> Unit = { playBoard(context, platform, board) }
    FeaturedBoardFrame(
        layout = layout,
        modifier = modifier.testTag("leaderboard-featured-${board.bangid}"),
        header = {
            if (layout.isGrid) {
                FeaturedBoardHeader(
                    title = board.name,
                    cover = previewCover ?: board.img,
                    coverKind = if (previewCover == null) CoverKind.Board else previewCoverKind,
                    layout = layout,
                    onOpen = onOpen,
                    play = {
                        if (!isBookChart) CardPlayButton(
                            queueId = queueId,
                            onPlay = onPlay,
                            faceModifier = Modifier.size(48.dp).wrapContentSize(),
                            size = layout.playSize,
                            iconSize = 18.dp,
                            background = if (eInk) TextMain else TextSub.copy(alpha = 0.10f),
                            tint = if (eInk) CardWhite else TextMain,
                        )
                    },
                )
            } else {
                CompactBoardHeader(
                    title = board.name,
                    cover = previewCover ?: board.img,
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
                            position = position,
                            onOpen = onOpen,
                            onPlay = { PlaybackController.playTrack(context, UiTrack.fromOnline(it)) },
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
                                color = BrandBlue,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        3 -> Text(
                            text = if (isBookChart) "榜单暂无有声作品" else "榜单暂无歌曲",
                            fontSize = 12.sp,
                            color = TextSub,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        else -> BoardPreviewSkeleton(layout)
                    }
                }
            }
        },
    )
}

@Composable
private fun FeaturedBoardHeader(
    title: String,
    cover: String?,
    coverKind: CoverKind,
    layout: FeaturedBoardLayout,
    onOpen: () -> Unit,
    play: @Composable () -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val coverShape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).fillMaxHeight().clip(coverShape)
                .pageLink(onClickLabel = "查看榜单", onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(layout.coverSize + layout.discInset, layout.coverSize)) {
                Canvas(Modifier.align(Alignment.CenterEnd).size(layout.coverSize - 4.dp)) {
                    val radius = size.minDimension / 2
                    if (eInk) {
                        drawCircle(Color.Black)
                    } else {
                        drawCircle(featuredDiscColor)
                        for (groove in 1..5) {
                            drawCircle(
                                Color.White.copy(alpha = 0.11f),
                                radius = radius * (0.30f + groove * 0.12f),
                                style = Stroke(width = 0.6.dp.toPx()),
                            )
                        }
                    }
                }
                Box(Modifier.size(layout.coverSize).clip(coverShape).background(TextSub.copy(alpha = 0.12f))) {
                    Icon(
                        DuotoneIcons.Chart, null,
                        tint = TextSub, modifier = Modifier.align(Alignment.Center).size(17.dp),
                    )
                    if (cover != null && isLoadableArtworkUri(cover)) {
                        SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = 10, crossfade = !eInk, kind = coverKind)
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                title,
                color = TextMain,
                fontSize = layout.titleSize,
                lineHeight = layout.titleLineHeight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (layout == FeaturedBoardLayout.Grid) {
                Spacer(Modifier.width(3.dp))
                Icon(MeloraIcons.ChevronRight, null, tint = TextSub, modifier = Modifier.size(14.dp))
            }
        }
        play()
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
        modifier = Modifier.fillMaxSize().pageLink(onClickLabel = "查看榜单", onClick = onOpen),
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
    position: Int,
    onOpen: () -> Unit,
    onPlay: (OnlineSong) -> Unit,
) {
    val grid = layout.isGrid
    val eInk = MeloraAppearance.isEInk
    val rankColors = if (MeloraAppearance.isDark) peakBadgesDark else peakBadges
    val rankWidth = if (layout == FeaturedBoardLayout.Grid) 22.dp else 18.dp
    val songHeight = layout.songHeight(LocalDensity.current)
    Column(Modifier.fillMaxWidth()) {
        entries.take(BOARD_PREVIEW_LIMIT).forEachIndexed { index, entry ->
            val action = if (entry.song == null) Modifier.pageLink(onClick = onOpen)
                else Modifier.clickable(role = Role.Button) { onPlay(entry.song) }
            Row(
                modifier = Modifier.fillMaxWidth().height(songHeight)
                    .clip(RoundedCornerShape(8.dp))
                    .then(action),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val current = entry.song?.let { isCurrentListSong(it) } == true
                if (current) {
                    PlaybackBars(
                        advancing = LocalSongListState.current.advancing.value,
                        color = BrandBlue,
                        modifier = Modifier.width(rankWidth).padding(end = rankWidth - 14.dp),
                        motionEnabled = !MeloraAppearance.isEInk,
                    )
                } else {
                    Text(
                        text = "${index + 1}",
                        fontSize = if (layout == FeaturedBoardLayout.Grid) 14.sp else 12.sp,
                        fontWeight = if (grid || index == 0) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            eInk -> if (grid || index == 0) TextMain else TextSub
                            grid -> rankColors[index]
                            index == 0 -> rankColors[position % rankColors.size]
                            else -> TextSub
                        },
                        modifier = Modifier.width(rankWidth),
                    )
                }
                Text(
                    text = entry.name,
                    fontSize = if (layout == FeaturedBoardLayout.Grid) 15.sp else 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (current) BrandBlue else TextMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (entry.subtitle.isNotBlank()) {
                    Spacer(Modifier.padding(horizontal = 5.dp).size(2.dp).background(TextSub, CircleShape))
                    Text(
                        text = entry.subtitle,
                        fontSize = if (layout == FeaturedBoardLayout.Grid) 12.sp else 11.sp,
                        color = TextSub,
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
        shape = RoundedCornerShape(GenreCoverRadius),
        color = CardWhite,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.fillMaxWidth().aspectRatio(1f),
    ) {
        Box(Modifier.fillMaxSize().pageLink(onClick = onClick).background(background)) {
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
