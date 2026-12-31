package com.leyu.melora.ui.discover

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.PageCodec
import com.leyu.melora.playback.sdk.coverKind
import com.leyu.melora.playback.sdk.playlistListCodec
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.ChromeBackButton
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.CoverPlayButton
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.CatalogGridSpacing
import com.leyu.melora.ui.common.CatalogShelfRow
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.LoadMoreFooter
import com.leyu.melora.ui.common.loadMoreOnScroll
import com.leyu.melora.ui.common.LoadingState
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.collectionQueueId
import com.leyu.melora.ui.common.playOnlinePlaylist
import com.leyu.melora.ui.common.playlistGridItems
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.responsiveGridColumns
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.windowLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val TextMain: Color get() = MeloraAppearance.textMain
internal val TextSub: Color get() = MeloraAppearance.textSub
internal val CardBg: Color get() = MeloraAppearance.card
internal val BrandBlue: Color get() = MeloraAppearance.brand
internal val DividerSoft: Color get() = MeloraAppearance.divider

internal const val DISCOVER_PLAYLIST_COLUMNS = 6
internal val DiscoverPlaylistCardWidth = 136.dp

internal fun usesWideDiscoverLayout(contentWidth: Dp, windowWidth: Dp, windowHeight: Dp, fontScale: Float = 1f): Boolean =
    windowLayout(windowWidth, windowHeight) == WindowLayout.Expanded &&
        contentWidth >= DiscoverPlaylistCardWidth * DISCOVER_PLAYLIST_COLUMNS * fontScale.coerceAtLeast(1f) +
            CatalogGridSpacing * (DISCOVER_PLAYLIST_COLUMNS - 1)

internal fun discoverBookColumns(contentWidth: Dp, fontScale: Float, wideRoot: Boolean): Int =
    if (wideRoot && contentWidth >= 640.dp * fontScale.coerceAtLeast(1f)) 2 else 1

internal fun discoverPlaylistColumns(width: Dp, fontScale: Float, expanded: Boolean): Int {
    if (expanded) return DISCOVER_PLAYLIST_COLUMNS
    val available = width / fontScale.coerceAtLeast(1f)
    return when {
        available < 260.dp -> 2
        available < 520.dp -> 3
        available < 680.dp -> 4
        else -> 5
    }
}

@Composable
internal fun DiscoverPlaylistRow(
    playlists: List<OnlinePlaylist>?,
    columns: Int,
    onActions: ((OnlinePlaylist) -> Unit)? = null,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    CatalogShelfRow(playlists, columns, Modifier.testTag("discover-playlists")) { playlist, cell ->
        val context = LocalContext.current
        val click = if (playlist == null) Modifier else Modifier.pageLink(
            onClick = { onOpen(playlist) },
            onLongClick = onActions?.let { action -> { action(playlist) } },
            onLongClickLabel = if (onActions != null) stringResource(R.string.featured_playlist_actions) else null,
        )
        Column(cell.then(click), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))) {
                if (playlist == null) {
                    ShimmerBox(Modifier.fillMaxSize(), cornerRadius = 12.dp)
                } else {
                    SongArtwork(playlist.img, Modifier.fillMaxSize(), cornerRadius = 12, kind = playlist.coverKind)
                    CoverPlayButton(
                        queueId = collectionQueueId(playlist.source, playlist.id, playlist.isBookAlbum),
                        onPlay = { playOnlinePlaylist(context, playlist) },
                    )
                }
            }
            Text(
                playlist?.name.orEmpty(), fontSize = 13.sp, lineHeight = 19.sp,
                fontWeight = FontWeight.Medium, color = TextMain,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun DiscoverAudiobookPanel(
    books: List<OnlinePlaylist>,
    columns: Int,
    loading: Boolean,
    refreshing: Boolean,
    onOpen: (OnlinePlaylist) -> Unit,
    onRefresh: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = CardBg,
        border = MeloraAppearance.cardBorder,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SkeletonCrossfade(
            loading = loading,
            skeleton = { DiscoverAudiobookRows(List(6) { null }, columns, onOpen) },
        ) {
            if (books.isEmpty()) {
                ErrorState("暂未获取听书推荐", onRetry = onRefresh, retrying = refreshing)
            } else {
                DiscoverAudiobookRows(books, columns, onOpen)
            }
        }
    }
}

@Composable
private fun DiscoverAudiobookRows(
    books: List<OnlinePlaylist?>,
    columns: Int,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    val context = LocalContext.current
    val height = with(LocalDensity.current) { maxOf(48.dp, 20.sp.toDp() + 16.sp.toDp() + 2.dp) }
    val rows = books.chunked(columns)
    Column {
        rows.forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEachIndexed { columnIndex, book ->
                    key(book?.source, book?.id ?: columnIndex) {
                        Row(
                            modifier = Modifier.weight(1f)
                                .then(if (book == null) Modifier else Modifier.pageLink { onOpen(book) })
                                .padding(horizontal = 14.dp, vertical = 11.dp)
                                .heightIn(min = height),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (book == null) {
                                ShimmerBox(Modifier.size(48.dp), cornerRadius = 8.dp)
                            } else {
                                SongArtwork(book.img, Modifier.size(48.dp), cornerRadius = 8, kind = book.coverKind)
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                if (book == null) {
                                    ShimmerBox(Modifier.fillMaxWidth(0.52f).height(13.dp), cornerRadius = 6.dp)
                                    Spacer(Modifier.height(7.dp))
                                    ShimmerBox(Modifier.fillMaxWidth(0.34f).height(11.dp), cornerRadius = 5.dp)
                                } else {
                                    Text(
                                        book.name, fontSize = 14.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.Medium, color = TextMain,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        listOfNotNull(
                                            book.author.takeIf { it.isNotBlank() },
                                            book.total.takeIf { it > 0 }?.let { "$it 集" },
                                        ).joinToString(" · ").ifBlank { "有声专辑" },
                                        modifier = Modifier.padding(top = 2.dp),
                                        fontSize = 12.sp, lineHeight = 16.sp, color = TextSub,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (book == null) {
                                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                    ShimmerBox(Modifier.size(18.dp), cornerRadius = 9.dp)
                                }
                            } else {
                                CardPlayButton(
                                    queueId = collectionQueueId(book.source, book.id, isBook = true),
                                    onPlay = { playOnlinePlaylist(context, book) },
                                    size = 32.dp,
                                    iconSize = 18.dp,
                                    background = Color.Transparent,
                                    tint = BrandBlue,
                                )
                            }
                        }
                    }
                }
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
            if (rowIndex < rows.lastIndex) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = DividerSoft, thickness = 0.6.dp)
            }
        }
    }
}

internal const val MILLION_PLAYLISTS_CACHE_KEY = "discover.home.million"
internal const val MILLION_PLAYLISTS_TTL_MS = 6 * 60 * 60_000L

/** 一份快照同时保存内容与游标，重入后不能拿第N页的列表配第1页游标。 */
internal data class MillionPlaylistsSnapshot(
    val items: List<OnlinePlaylist>,
    val page: Int,
    val hasMore: Boolean,
)

internal val millionPlaylistsCodec = PageCodec<MillionPlaylistsSnapshot>(
    kind = "million_playlists",
    encode = { snapshot ->
        require(snapshot.page == 1 && snapshot.items.isNotEmpty())
        playlistListCodec.encode(snapshot.items).put("hasMore", snapshot.hasMore)
    },
    decode = { payload ->
        val items = playlistListCodec.decode(payload)?.takeIf { it.isNotEmpty() }
        val hasMore = payload.opt("hasMore") as? Boolean
        if (items == null || hasMore == null || items.any { it.playNum < 1_000_000L }) null
        else MillionPlaylistsSnapshot(items.distinctBy { it.source to it.id }, page = 1, hasMore = hasMore)
    },
)

internal fun millionPlaylistsSnapshot(
    previous: MillionPlaylistsSnapshot?,
    received: List<OnlinePlaylist>,
    page: Int,
): MillionPlaylistsSnapshot {
    val eligible = received.filter { it.playNum >= 1_000_000L }
    return MillionPlaylistsSnapshot(
        items = (previous?.items.orEmpty() + eligible).distinctBy { it.source to it.id },
        page = page,
        hasMore = eligible.isNotEmpty() && page < 6,
    )
}

// 百万热播：保留原百万门槛及6页上限；热重入不清空，过期时保留内容刷新。
@Composable
internal fun MillionPlaylistsPage(
    onBack: () -> Unit,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember {
        mutableStateOf(OnlineCache.peek<MillionPlaylistsSnapshot>(MILLION_PLAYLISTS_CACHE_KEY))
    }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val hasMore = snapshot?.hasMore == true

    fun load(targetPage: Int, force: Boolean = false) {
        val previous = snapshot
        if (loading || (targetPage > 1 && (previous?.hasMore != true || targetPage > 6))) return
        loading = true
        if (force) refreshing = true
        error = null
        scope.launch {
            try {
                runCatchingCancellable {
                    if (targetPage == 1) {
                        OnlineCache.refreshPage(
                            context, MILLION_PLAYLISTS_CACHE_KEY, MILLION_PLAYLISTS_TTL_MS, millionPlaylistsCodec,
                            force = force,
                            cancelWhenUnobserved = true, cacheResult = { it.items.isNotEmpty() },
                            onCached = { snapshot = it },
                        ) {
                            val list = OnlineRepository.playlists(context, "kw", "hot", "", 1).list
                            millionPlaylistsSnapshot(null, list, 1)
                        }
                    } else {
                        val token = checkNotNull(OnlineCache.capturePageSnapshot(MILLION_PLAYLISTS_CACHE_KEY))
                        val list = OnlineRepository.playlists(context, "kw", "hot", "", targetPage).list
                        if (!OnlineCache.isPageSnapshotCurrent(token, MILLION_PLAYLISTS_CACHE_KEY)) null
                        else millionPlaylistsSnapshot(previous, list, targetPage).also { next ->
                            // 续页只扩充内存列表，首页时间和磁盘文件都保持原样。
                            OnlineCache.replaceIfSame(MILLION_PLAYLISTS_CACHE_KEY, checkNotNull(previous), next)
                        }
                    }
                }.onSuccess { next ->
                    if (next != null && (targetPage > 1 || next.items.isNotEmpty() || snapshot == null)) snapshot = next
                }.onFailure {
                    if (snapshot?.items.isNullOrEmpty()) error = it.catalogMessage("加载失败")
                    else if (force) PlaybackController.postMessage(context, it.catalogMessage("歌单同步失败"))
                }
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        load(1)
    }
    DiscoverPlaylistsPage(
        title = "百万热播",
        subtitle = "真实播放量 ≥ 100 万的平台歌单",
        entries = snapshot?.items,
        emptyMessage = "暂时没有百万播放量级歌单",
        error = error,
        loading = loading,
        refreshing = refreshing,
        onBack = onBack,
        onOpen = onOpen,
        onRefresh = { force -> load(1, force) },
        onLoadMore = if (hasMore) ({ load(checkNotNull(snapshot).page + 1) }) else null,
    )
}

@Composable
internal fun DiscoverPlaylistsPage(
    title: String,
    entries: List<OnlinePlaylist>?,
    emptyMessage: String,
    error: String?,
    loading: Boolean,
    refreshing: Boolean,
    onBack: () -> Unit,
    onOpen: (OnlinePlaylist) -> Unit,
    onRefresh: (Boolean) -> Unit,
    onLoadMore: (() -> Unit)?,
    subtitle: String? = null,
    onShuffle: (() -> Unit)? = null,
    onActions: ((OnlinePlaylist) -> Unit)? = null,
    retryMore: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
) {
    val scrollToTop = rememberFastScrollToTop(listState)
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    val active = LocalPageActive.current
    BackHandler(onBack = onBack)
    val items = entries.orEmpty()
    val hasMore = onLoadMore != null
    // 不让短请求在推页途中闪出整屏骨架；慢请求才出现反馈，不延迟网络与内容交付。
    var showLoading by remember { mutableStateOf(false) }
    val waitingForFirstPage = entries == null && error == null
    LaunchedEffect(waitingForFirstPage) {
        showLoading = false
        if (waitingForFirstPage) {
            delay(300)
            showLoading = true
        }
    }
    val contentAlpha = animateFloatAsState(
        targetValue = if (entries == null) 0f else 1f,
        animationSpec = tween(if (MeloraAppearance.isEInk) 0 else 180),
        label = "discoverPlaylistsContent",
    )

    ChromeScaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MeloraAppearance.canvas,
        expectedTopBarHeight = chromeTitleHeight(),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(chromeTitleHeight())
                    .background(chromeHeaderColor())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChromeBackButton(onBack)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(chromeTitleHeight())
                        .titleScrollToTop(scrollToTop),
                    verticalArrangement = Arrangement.Center,
                ) {
                    ChromeTitle(title)
                    if (subtitle != null) {
                        Text(subtitle, fontSize = 11.sp, color = TextSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (onShuffle != null) {
                    val enabled = !loading && items.isNotEmpty()
                    Box(
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(max = 140.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .pageLink(enabled = enabled, onClick = onShuffle)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.featured_playlists_shuffle),
                            fontSize = 13.sp, color = if (enabled) BrandBlue else TextSub,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            val columns = responsiveGridColumns(maxWidth)
            val emptyBody = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current)
            when {
                waitingForFirstPage -> if (showLoading) LoadingState(
                    text = stringResource(R.string.recommendation_playlists_loading),
                    modifier = emptyBody,
                )
                items.isEmpty() && !hasMore && (error != null || onShuffle != null) -> ErrorState(
                    error ?: emptyMessage,
                    onRetry = { onRefresh(onShuffle != null) },
                    retrying = loading,
                    modifier = emptyBody,
                )
                items.isEmpty() && !hasMore -> EmptyState(emptyMessage, emptyBody)
                else -> {
                    val footerKey = "more:${items.size}"
                    val pagination = Modifier.loadMoreOnScroll(
                        listState = listState,
                        enabled = active && hasMore,
                        loading = loading,
                        contentCount = items.size,
                        footerKey = footerKey,
                        fillViewport = items.isEmpty(),
                        retryOnly = retryMore,
                        onLoadMore = { onLoadMore?.invoke() },
                    )
                    PullRefreshContainer(
                        scrollState = listState,
                        enabled = pullEnabled,
                        refreshing = refreshing,
                        canPull = active && !loading,
                        onRefresh = { onRefresh(true) },
                    ) {
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(hasMore = hasMore || loading),
                            state = listState,
                            modifier = Modifier.fillMaxSize().then(pagination).graphicsLayer { alpha = contentAlpha.value },
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                        ) {
                            playlistGridItems(items, columns, onActions = onActions, onOpen = onOpen)
                            if (items.isEmpty()) {
                                item(key = "empty") { EmptyState(emptyMessage) }
                            }
                            if (onLoadMore != null) {
                                item(key = footerKey) {
                                    val more = stringResource(R.string.catalog_load_more)
                                    LoadMoreFooter(
                                        loading, label = if (retryMore) stringResource(R.string.catalog_retry) else more,
                                        loadingLabel = stringResource(R.string.catalog_loading_more),
                                        reservationLabel = more, onLoadMore = onLoadMore,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
