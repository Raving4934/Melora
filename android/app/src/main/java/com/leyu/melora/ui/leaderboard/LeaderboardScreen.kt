package com.leyu.melora.ui.leaderboard

import com.leyu.melora.ui.common.recordContainerPlayback
import com.leyu.melora.ui.common.PlayAllPill
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.LoadMoreOnScroll
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.FastScrollToTopEffect
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.titleScrollToTop

import android.content.Context

import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.playback.sdk.BoardItem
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
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.DividerSoft
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.PlaybackBars
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.ShimmerTextLine
import com.leyu.melora.ui.common.SkeletonPreviewRows
import com.leyu.melora.ui.common.SkeletonSongList
import com.leyu.melora.ui.common.OnlineSongRow
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.SongPlaybackPrefix
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextMuted
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.WithSkeletonPulse
import com.leyu.melora.ui.common.isLoadableArtworkUri
import com.leyu.melora.ui.common.isCurrentListSong
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.runCatchingCancellable
import kotlinx.coroutines.ensureActive

private const val BOARD_SONGS_TTL_MS = 15 * 60 * 1000L
private const val BOARD_PREVIEW_LIMIT = 3
private fun boardPreviewCacheKey(platform: String, boardId: String) = "boardSongsPreview.$platform.$boardId"
private fun boardPageCacheKey(platform: String, boardId: String) = "boardSongsPage.$platform.$boardId"
private fun bookBoardPreviewCacheKey(platform: String, boardId: String) = "boardBooksPreview.$platform.$boardId"

private enum class LeaderboardLoad { Initial, Retry, Refresh }
private class LeaderboardRequest(val kind: LeaderboardLoad)
private data class BoardSelection(val platform: PlatformSource, val board: BoardItem)

/** 详情与播放只使用完整第一页快照，预览使用独立的三首快照，避免内容边界互相污染。 */
private suspend fun loadBoardPage(context: Context, platform: String, boardId: String, page: Int): SongPage {
    if (page > 1) return OnlineRepository.boardSongs(context, platform, boardId, page)
    return OnlineCache.refresh<SongPage>(
        boardPageCacheKey(platform, boardId),
        BOARD_SONGS_TTL_MS,
    ) {
        OnlineRepository.boardSongs(context, platform, boardId, 1)
    }
}

private suspend fun loadBoardPreview(context: Context, platform: String, boardId: String): SongPage {
    OnlineCache.get<SongPage>(boardPageCacheKey(platform, boardId), BOARD_SONGS_TTL_MS)
        ?.let { return it.copy(entries = it.list.take(BOARD_PREVIEW_LIMIT)) }
    return OnlineCache.refresh<SongPage>(boardPreviewCacheKey(platform, boardId), BOARD_SONGS_TTL_MS) {
        OnlineRepository.boardSongs(context, platform, boardId, page = 1, limit = BOARD_PREVIEW_LIMIT)
            .let { it.copy(entries = it.list.take(BOARD_PREVIEW_LIMIT)) }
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
        (OnlineCache.peek<SongPage>(boardPreviewCacheKey(platform, board.bangid))
            ?: OnlineCache.peek<SongPage>(boardPageCacheKey(platform, board.bangid)))
            ?.list.orEmpty().take(BOARD_PREVIEW_LIMIT).map { it.boardPreviewEntry() }
    }

private suspend fun loadBoardPreviewEntries(context: Context, platform: String, board: BoardItem): List<BoardPreviewEntry> =
    if (board.isBookChart(platform)) {
        OnlineCache.refresh<PlaylistPage>(bookBoardPreviewCacheKey(platform, board.bangid), BOARD_SONGS_TTL_MS) {
            OnlineRepository.boardBooks(context, platform, board.bangid, page = 1, limit = BOARD_PREVIEW_LIMIT)
        }.list.map { it.boardPreviewEntry() }
    } else {
        loadBoardPreview(context, platform, board.bangid).list.map { it.boardPreviewEntry() }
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

private val peakGradients = listOf(
    Brush.linearGradient(listOf(Color(0xFF881337), Color(0xFFE11D48))),
    Brush.linearGradient(listOf(Color(0xFF78350F), Color(0xFFD97706))),
    Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF3B82F6))),
)

private val peakBadges = listOf(Color(0xFFE11D48), Color(0xFFD97706), Color(0xFF3B82F6))

private val featuredGradients = listOf(
    Brush.verticalGradient(listOf(Color(0xFF973E48), Color(0xFF713842), Color(0xFF34202A))),
    Brush.verticalGradient(listOf(Color(0xFF6228A0), Color(0xFF4C2A80), Color(0xFF241835))),
    Brush.verticalGradient(listOf(Color(0xFF117498), Color(0xFF185675), Color(0xFF102D43))),
)

private val genreTagColors = listOf(
    Color(0xFF059669), Color(0xFF7C3AED), Color(0xFFDB2777),
    Color(0xFF2563EB), Color(0xFFD97706), Color(0xFF4B5563),
)
private val FeaturedGridTopGap = 12.dp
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
    val coverSize get() = if (this == CompactGrid) 44.dp else 74.dp
    val coverSpacing get() = if (this == CompactGrid) 7.dp else 18.dp
    val sectionsGap get() = 8.dp

    fun headerHeight(density: Density) = with(density) {
        maxOf(coverSize + 12.dp, titleLineHeight.toDp() + playSize + 14.dp)
    }

    fun songHeight(density: Density) = with(density) {
        maxOf(if (this@FeaturedBoardLayout == CompactGrid) 30.dp else 37.dp, 20.sp.toDp() + 8.dp)
    }

    fun cardHeight(density: Density) =
        padding * 2 + if (isGrid) headerHeight(density) + sectionsGap + songHeight(density) * BOARD_PREVIEW_LIMIT else 108.dp
}

internal fun leaderboardFeaturedLayout(availableWidthDp: Float, fontScale: Float = 1f): FeaturedBoardLayout {
    val cardWidth = (availableWidthDp - 2 * FEATURED_BOARD_SPACING_DP) / 3f
    return when {
        cardWidth < FEATURED_BOARD_MIN_CARD_WIDTH_DP * fontScale.coerceAtLeast(1f) -> FeaturedBoardLayout.List
        cardWidth < 248f -> FeaturedBoardLayout.CompactGrid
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
    primaryHeader: @Composable (title: (@Composable () -> Unit)?) -> Unit = { it?.invoke() },
) {
    val context = LocalContext.current
    // 平台切换完全由顶栏"平台筛选"驱动，页面即时跟随设置
    val platformId by MeloraSettings.leaderboardPlatform.collectAsStateWithLifecycle()
    val platform = PlatformSource.musicPlatform(platformId) ?: PlatformSource.Kuwo
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()

    val cacheTtl = 15 * 60 * 1000L
    val boardsKey = "boards.${platform.id}"
    var request by remember(platform.id) { mutableStateOf<LeaderboardRequest?>(LeaderboardRequest(LeaderboardLoad.Initial)) }
    var error by remember(platform.id) { mutableStateOf<String?>(null) }
    val refreshing = request?.kind == LeaderboardLoad.Refresh
    val retrying = request?.kind == LeaderboardLoad.Retry || refreshing
    // 秒开优先：先用已有缓存（哪怕过期）渲染，切换平台不再闪加载，过期数据由后台静默刷新
    var boards by remember(platform.id) {
        mutableStateOf(OnlineCache.peek<List<BoardItem>>(boardsKey).orEmpty())
    }
    var loading by remember(platform.id) { mutableStateOf(boards.isEmpty()) }
    var selectedBoard by remember { mutableStateOf<BoardSelection?>(null) }
    val listState = key(platform.id) { rememberLazyListState() }
    FastScrollToTopEffect(scrollToTopRequest, listState)

    LaunchedEffect(platform.id, request) {
        val current = request ?: return@LaunchedEffect
        try {
            if (current.kind == LeaderboardLoad.Initial && boards.isEmpty()) {
                OnlineCache.hydrateBoardList(context, boardsKey)?.let {
                    ensureActive()
                    if (request !== current) return@LaunchedEffect
                    boards = it
                    loading = false
                }
            }
            val fresh = if (current.kind == LeaderboardLoad.Initial) {
                OnlineCache.get<List<BoardItem>>(boardsKey, cacheTtl)
            } else {
                null
            }
            if (fresh != null) {
                ensureActive()
                boards = fresh
                loading = false
                error = null
                return@LaunchedEffect
            }

            val hasContent = boards.isNotEmpty()
            if (!hasContent && current.kind != LeaderboardLoad.Refresh && error == null) {
                loading = true
            }
            val requestToken = requireNotNull(OnlineCache.capturePageSnapshot(boardsKey))
            val result = runCatchingCancellable {
                OnlineRepository.boards(
                    context,
                    platform.id,
                    background = hasContent,
                )
            }
            ensureActive()
            if (request !== current) return@LaunchedEffect
            result.onSuccess { items ->
                val writtenAtMs = OnlineCache.putPageIfCurrent(requestToken, boardsKey, items.takeIf { it.isNotEmpty() })
                    ?: return@onSuccess
                boards = items
                loading = false
                error = null
                if (writtenAtMs > 0L) {
                    OnlineCache.persistBoardList(
                        context,
                        boardsKey,
                        items,
                        requestToken,
                        writtenAtMs,
                    )
                }
            }.onFailure { failure ->
                ensureActive()
                val message = failure.message ?: "榜单加载失败"
                if (current.kind == LeaderboardLoad.Refresh) {
                    PlaybackController.postMessage(context, failure.message ?: "榜单同步失败")
                } else if (boards.isEmpty()) {
                    error = message
                }
            }
        } finally {
            if (request === current) {
                loading = false
                request = null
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
            // 顶栏与卡片只根据扣除侧栏和内容边距后的实际可用宽度切换。
            val density = LocalDensity.current
            val contentWidth = maxWidth - 32.dp
            val featuredLayout = leaderboardFeaturedLayout(contentWidth.value, density.fontScale)
            val featuredColumns = featuredLayout.columns
            val genreColumns = leaderboardGenreColumnCount(contentWidth.value)
            val grid = featuredLayout.isGrid
            val topGap = if (grid) FeaturedGridTopGap else 0.dp
            val officialTitle = if (grid) "官方榜" else "${sourceAliasDisplay(platform.id, platform.boardLabel)}官方榜"
            val heading: @Composable () -> Unit = {
                LeaderboardSectionHeading(officialTitle, official = true, layout = featuredLayout,
                    modifier = Modifier.testTag("leaderboard-official-header"))
            }
            ChromeScaffold(
                modifier = Modifier.fillMaxSize(),
                expectedTopBarHeight = 64.dp,
                topBar = { primaryHeader(if (grid) heading else null) },
            ) {
                PullRefreshContainer(
                    enabled = pullEnabled,
                    refreshing = refreshing,
                    onRefresh = { if (!refreshing) request = LeaderboardRequest(LeaderboardLoad.Refresh) },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val featuredBoards = boards.take(BOARD_PREVIEW_LIMIT)
                    val featuredRows = featuredBoards.chunked(featuredColumns)
                    val featuredRowKey = { row: List<BoardItem> ->
                        "featured:${platform.id}:${row.joinToString("|") { it.bangid }}"
                    }
                    var previousFeaturedColumns by remember(platform.id) { mutableIntStateOf(featuredColumns) }
                    var savedAnchorBoardId by remember(platform.id) { mutableStateOf<String?>(null) }
                    if (previousFeaturedColumns != featuredColumns) {
                        SideEffect {
                            // 顶部保持顶部；滚动后按榜单身份定位，同时抵消标题移入顶栏时的留白差。
                            val index = listState.firstVisibleItemIndex
                            val offset = listState.firstVisibleItemScrollOffset
                            if (index == 0 && offset == 0) {
                                savedAnchorBoardId = null
                            } else {
                                val firstKey = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
                                val previousRow = featuredBoards.chunked(previousFeaturedColumns)
                                    .firstOrNull { featuredRowKey(it) == firstKey }
                                val anchor = previousRow?.firstOrNull { it.bangid == savedAnchorBoardId } ?: previousRow?.firstOrNull()
                                if (anchor != null) {
                                    savedAnchorBoardId = anchor.bangid
                                    val row = if (grid) 0 else featuredBoards.indexOf(anchor) + 1
                                    val gapDelta = with(density) { FeaturedGridTopGap.roundToPx() } * if (grid) 1 else -1
                                    val maxOffset = with(density) { featuredLayout.cardHeight(this).roundToPx() - 1 }
                                    listState.requestScrollToItem(row, (offset + gapDelta).coerceAtMost(maxOffset))
                                }
                            }
                            previousFeaturedColumns = featuredColumns
                        }
                    }
                    SkeletonCrossfade(
                        visible = loading,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        skeleton = {
                            SkeletonLeaderboard(
                                modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current + topGap),
                                genreColumns = genreColumns,
                                featuredLayout = featuredLayout,
                                officialTitle = officialTitle,
                            )
                        },
                    ) {
                        when {
                            error != null -> ErrorState(
                                error!!,
                                onRetry = { request = LeaderboardRequest(LeaderboardLoad.Retry) },
                                retrying = retrying,
                                modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                            )
                            boards.isEmpty() -> EmptyState("该平台暂无榜单", Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current))
                            else -> LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = chromeContentPadding(PaddingValues(top = topGap, bottom = 24.dp)),
                            ) {
                                if (!grid) item { heading() }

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
                                                    onOpen = { selectedBoard = BoardSelection(platform, board) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                        repeat(featuredColumns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }

                                if (boards.size > BOARD_PREVIEW_LIMIT) {
                                    item {
                                        LeaderboardSectionHeading("更多垂类榜单", official = false, layout = featuredLayout)
                                    }

                                    items(
                                        items = boards.drop(BOARD_PREVIEW_LIMIT).chunked(genreColumns),
                                        key = { rowItems -> rowItems.joinToString("|") { it.id } },
                                    ) { rowItems ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(GENRE_BOARD_SPACING_DP.dp),
                                        ) {
                                            rowItems.forEach { board ->
                                                val tagColor = genreTagColors[(boards.indexOf(board)) % genreTagColors.size]
                                                GenreBoardCard(
                                                    platform = platform.id,
                                                    board = board,
                                                    tagColor = tagColor,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { selectedBoard = BoardSelection(platform, board) },
                                                )
                                            }
                                            repeat(genreColumns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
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
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", tint = TextMain)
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

    ChromeScaffold(expectedTopBarHeight = 64.dp, topBar = {
        BoardDetailHeader(board.name, onBack, scrollToTop) {
            if (songs.isNotEmpty()) {
                PlayAllPill(
                    onClick = {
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
                    },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
    }) {

        when {
            request != null && songs.isEmpty() -> SkeletonSongList(modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current))
            error != null -> ErrorState(error!!, onRetry = { request = 1 }, modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current))
            songs.isEmpty() -> EmptyState("榜单暂无歌曲", Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current))
            else -> {
                LoadMoreOnScroll(
                    listState, enabled = hasMore, loading = request != null, contentCount = songs.size,
                    footerKey = footerKey, fillViewport = true, onLoadMore = ::loadMore,
                )
                val snapshot = songs
                val sourceUids = remember(snapshot) { snapshot.map(OnlineSong::audioUid) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                ) {
                    itemsIndexed(snapshot, key = { _, song -> song.uid }) { index, song ->
                        OnlineSongRow(
                            song = song,
                            showAlbum = true,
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
                    if (hasMore) {
                        item(footerKey) {
                            Row(
                                modifier = Modifier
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
    }

    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}

/** 标准黑胶唱片：深色盘体、同心沟槽、唱标与轴孔。 */
@Composable
private fun VinylDisc(
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f
        drawCircle(color = Color(0xFF17191F), radius = radius)
        listOf(0.88f, 0.73f, 0.58f, 0.43f).forEach { ratio ->
            drawCircle(
                color = Color.White.copy(alpha = 0.08f),
                radius = radius * ratio,
                style = Stroke(width = 0.7.dp.toPx()),
            )
        }
        drawCircle(color = accent.copy(alpha = 0.9f), radius = radius * 0.22f)
        drawCircle(color = Color(0xFF101218), radius = radius * 0.055f)
    }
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
    val shape = RoundedCornerShape(20.dp)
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
            .padding(layout.padding)
        if (layout.isGrid) {
            Column(inner, verticalArrangement = Arrangement.spacedBy(layout.sectionsGap)) {
                Box(Modifier.fillMaxWidth().height(layout.headerHeight(density)), content = header)
                Box(Modifier.fillMaxWidth().height(layout.songHeight(density) * BOARD_PREVIEW_LIMIT)) {
                    previews()
                }
            }
        } else {
            Row(
                modifier = inner.height(108.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(128.dp).fillMaxHeight(), content = header)
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) { previews() }
            }
        }
    }
}

@Composable
private fun LeaderboardSectionHeading(
    title: String,
    official: Boolean,
    layout: FeaturedBoardLayout,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    val grid = layout.isGrid
    val fontSize = if (grid) 20.sp else 17.sp
    val weight = if (grid) FontWeight.SemiBold else FontWeight.Medium
    val iconSize = if (grid) 20.dp else 18.dp
    Row(
        modifier = modifier.fillMaxWidth().padding(top = if (grid && official) 0.dp else 4.dp).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            ShimmerBox(Modifier.size(iconSize), cornerRadius = 6.dp)
        } else {
            Icon(
                if (official) Icons.Outlined.Whatshot else Icons.Outlined.Explore,
                contentDescription = null,
                tint = if (official && !grid && !MeloraAppearance.isEInk) Color(0xFFDC2626) else BrandBlue,
                modifier = Modifier.size(iconSize),
            )
        }
        Spacer(Modifier.width(6.dp))
        if (loading) {
            ShimmerTextLine(title, fontSize, fontWeight = weight, shimmerHeight = 17.dp)
        } else {
            Text(
                title,
                color = TextMain,
                fontSize = fontSize,
                fontWeight = weight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (official) {
            Spacer(Modifier.width(8.dp))
            val subtitle = if (grid) "每日更新" else "官方榜单 · 每日更新"
            val size = if (grid) 12.sp else 11.sp
            val padding = Modifier.padding(top = 2.dp)
            if (loading) {
                ShimmerTextLine(subtitle, size, modifier = padding, shimmerHeight = 10.dp)
            } else {
                Text(
                    subtitle,
                    color = if (grid) TextSub else TextMuted,
                    fontSize = size,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = padding,
                )
            }
        }
    }
}

@Composable
internal fun SkeletonLeaderboard(
    featuredLayout: FeaturedBoardLayout,
    genreColumns: Int,
    modifier: Modifier = Modifier,
    officialTitle: String = if (featuredLayout.isGrid) "官方榜" else "平台官方榜",
) = WithSkeletonPulse {
    Column(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (!featuredLayout.isGrid) LeaderboardSectionHeading(officialTitle, official = true, layout = featuredLayout, loading = true)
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
                                ShimmerBox(Modifier.size(80.dp).align(Alignment.CenterEnd), cornerRadius = 40.dp)
                                ShimmerBox(Modifier.size(88.dp).align(Alignment.CenterStart), cornerRadius = 16.dp)
                            }
                        },
                        previews = { BoardPreviewSkeleton(featuredLayout) },
                    )
                }
            }
        }
        LeaderboardSectionHeading("更多垂类榜单", official = false, layout = featuredLayout, loading = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GENRE_BOARD_SPACING_DP.dp)) {
            repeat(genreColumns) {
                ShimmerBox(Modifier.weight(1f).aspectRatio(1f), cornerRadius = 16.dp)
            }
        }
    }
}

@Composable
private fun BoardPreviewSkeleton(layout: FeaturedBoardLayout, ink: Color? = null) {
    if (!layout.isGrid) {
        SkeletonPreviewRows()
        return
    }
    val height = layout.songHeight(LocalDensity.current)
    WithSkeletonPulse {
        Column(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            repeat(BOARD_PREVIEW_LIMIT) {
                Box(Modifier.fillMaxWidth().height(height)) {
                    ShimmerBox(
                        Modifier.align(Alignment.CenterStart).fillMaxWidth(0.54f).height(11.dp),
                        baseColor = ink?.copy(alpha = 0.12f),
                        highlightColor = ink?.copy(alpha = 0.22f),
                    )
                    ShimmerBox(
                        Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.18f).height(9.dp),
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
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isBookChart = board.isBookChart(platform)
    val boardKey = "$platform:${board.bangid}"
    var entries by remember(boardKey) { mutableStateOf(cachedBoardPreview(platform, board)) }
    var failed by remember(boardKey) { mutableStateOf(false) }
    var loaded by remember(boardKey) { mutableStateOf(false) }
    var attempt by remember(boardKey) { mutableIntStateOf(0) }

    LaunchedEffect(boardKey, attempt) {
        if (entries.isEmpty()) failed = false
        runCatchingCancellable { loadBoardPreviewEntries(context, platform, board) }
            .onSuccess { entries = it.take(BOARD_PREVIEW_LIMIT); loaded = true }
            .onFailure { if (entries.isEmpty()) failed = true }
    }

    val eInk = MeloraAppearance.isEInk
    val useGradient = layout.isGrid && !eInk
    val ink = if (useGradient) Color.White else TextMain
    val secondaryInk = if (useGradient) Color.White.copy(alpha = 0.76f) else TextSub
    val accent = peakBadges[position % peakBadges.size]
    val play: @Composable (Modifier) -> Unit = { buttonModifier ->
        if (!isBookChart) {
            CardPlayButton(
                queueId = "board.$platform.${board.bangid}",
                onPlay = { playBoard(context, platform, board) },
                modifier = buttonModifier,
                size = if (layout.isGrid) layout.playSize else 26.dp,
                iconSize = when (layout) {
                    FeaturedBoardLayout.List -> 16.dp
                    FeaturedBoardLayout.CompactGrid -> 21.dp
                    FeaturedBoardLayout.Grid -> 22.dp
                },
                background = when {
                    useGradient -> Color.White
                    layout.isGrid -> TextMain
                    else -> Color.Black.copy(alpha = 0.45f)
                },
                tint = when {
                    useGradient -> Color(0xFF19212D)
                    layout.isGrid -> CardWhite
                    else -> Color.White
                },
            )
        }
    }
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
                    layout = layout,
                    ink = ink,
                    onOpen = onOpen,
                    play = play,
                )
            } else {
                CompactBoardHeader(
                    title = board.name,
                    cover = board.img ?: entries.firstOrNull()?.artwork,
                    gradient = peakGradients[position % peakGradients.size],
                    accent = accent,
                    isBookChart = isBookChart,
                    onOpen = onOpen,
                    play = play,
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
                            rankInk = if (layout.isGrid) ink else accent,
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
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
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
    gradient: Brush,
    accent: Color,
    isBookChart: Boolean,
    onOpen: () -> Unit,
    play: @Composable (Modifier) -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize().clickable(onClick = onOpen),
        contentAlignment = Alignment.CenterStart,
    ) {
        VinylDisc(accent, Modifier.size(80.dp).align(Alignment.CenterEnd))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color.Transparent,
            shadowElevation = 1.dp,
            modifier = Modifier.size(88.dp).align(Alignment.CenterStart),
        ) {
            Box(Modifier.fillMaxSize().background(gradient)) {
                if (cover != null) {
                    SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = 16)
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.16f)))
                }
                if (isBookChart) {
                    Text(
                        title,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
                play(Modifier.align(Alignment.BottomEnd).padding(7.dp))
            }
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
    val compactGrid = layout == FeaturedBoardLayout.CompactGrid
    val rankWidth = if (layout == FeaturedBoardLayout.Grid) 22.dp else 18.dp
    val songHeight = layout.songHeight(LocalDensity.current)
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (grid) 0.dp else 7.dp),
    ) {
        entries.take(BOARD_PREVIEW_LIMIT).forEachIndexed { index, entry ->
            Row(
                modifier = Modifier.fillMaxWidth()
                    .then(if (grid) Modifier.height(songHeight) else Modifier)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = { onClick(entry) })
                    .padding(vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val current = entry.song?.let { isCurrentListSong(it) } == true
                if (grid && current) {
                    PlaybackBars(
                        advancing = LocalSongListState.current.advancing.value,
                        color = ink,
                        modifier = Modifier.width(rankWidth).padding(end = rankWidth - 14.dp),
                        motionEnabled = !MeloraAppearance.isEInk,
                    )
                } else {
                    Text(
                        text = "${index + 1}",
                        fontSize = if (compactGrid) 12.sp else 14.sp,
                        fontWeight = FontWeight.Black,
                        color = if (index == 0) rankInk else if (grid) secondaryInk else TextMuted,
                        modifier = Modifier.width(rankWidth),
                    )
                }
                if (!grid) SongPlaybackPrefix(current)
                Text(
                    text = entry.name,
                    fontSize = if (layout == FeaturedBoardLayout.Grid) 15.sp else 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(2f, fill = grid),
                )
                if (entry.subtitle.isNotBlank()) {
                    Text(
                        text = if (grid) entry.subtitle else " - ${entry.subtitle}",
                        fontSize = if (layout == FeaturedBoardLayout.Grid) 12.sp else 11.sp,
                        color = secondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = if (grid) TextAlign.End else TextAlign.Start,
                        modifier = if (grid) {
                            Modifier.padding(start = 8.dp)
                                .widthIn(max = if (compactGrid) 50.dp else 90.dp)
                        } else Modifier.weight(1f, fill = false),
                    )
                }
            }
            if (!grid && index < entries.lastIndex) {
                HorizontalDivider(
                    color = DividerSoft,
                    thickness = 0.6.dp,
                    modifier = Modifier.padding(start = rankWidth),
                )
            }
        }
    }
}

// 垂类榜单方卡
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
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = CardWhite,
        shadowElevation = 0.dp,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                // 渐变底常驻：透明榜单封面（酷我 logo）也能正常显示
                .background(
                    Brush.linearGradient(
                        listOf(tagColor.copy(alpha = 0.85f), tagColor.copy(alpha = 0.45f)),
                    ),
                ),
        ) {
            if (!board.img.isNullOrBlank()) {
                SongArtwork(board.img, Modifier.fillMaxSize(), cornerRadius = 16)
            } else {
                Text(
                    text = board.name.take(2),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            // 底部渐变遮罩：兼顾封面通透度与三列紧凑卡片内白字可读性
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.62f)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.42f to Color.Black.copy(alpha = 0.44f),
                            0.76f to Color.Black.copy(alpha = 0.78f),
                            1f to Color.Black.copy(alpha = 0.88f),
                        ),
                    ),
            )

            if (!isBookChart) {
                Box(
                    modifier = Modifier
                        .padding(6.dp)
                        .align(Alignment.BottomEnd),
                ) {
                    CardPlayButton(
                        queueId = "board.$platform.${board.bangid}",
                        onPlay = { playBoard(context, platform, board) },
                        size = 24.dp,
                        iconSize = 14.dp,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = if (isBookChart) 8.dp else 36.dp, bottom = 8.dp),
            ) {
                Text(
                    text = board.name,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 14.sp,
                )
            }
        }
    }
}
