package com.leyu.melora.ui.discover

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.coverKind
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.CoverPlayButton
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.CatalogGridSpacing
import com.leyu.melora.ui.common.CatalogShelfRow
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.LoadMoreOnScroll
import com.leyu.melora.ui.common.LoadingState
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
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
    onOpen: (OnlinePlaylist) -> Unit,
) {
    CatalogShelfRow(playlists, columns, Modifier.testTag("discover-playlists")) { playlist, cell ->
        DiscoverPlaylistCard(playlist, cell, onOpen)
    }
}

@Composable
private fun DiscoverPlaylistCard(playlist: OnlinePlaylist?, cell: Modifier, onOpen: (OnlinePlaylist) -> Unit) {
    val context = LocalContext.current
    val click = if (playlist == null) Modifier else Modifier.clickable(role = Role.Button) { onOpen(playlist) }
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
            visible = loading,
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
                                .then(if (book == null) Modifier else Modifier.clickable { onOpen(book) })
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

internal const val MILLION_PLAYLISTS_CACHE_KEY = "discover.million.playlists"

/** 一份快照同时保存内容与游标，重入后不能拿第N页的列表配第1页游标。 */
internal data class MillionPlaylistsSnapshot(
    val items: List<OnlinePlaylist>,
    val page: Int,
    val hasMore: Boolean,
)

internal fun millionPlaylistsSnapshot(
    previous: MillionPlaylistsSnapshot?,
    received: List<OnlinePlaylist>,
    page: Int,
): MillionPlaylistsSnapshot {
    val eligible = received.filter { it.playNum >= 1_000_000L }
    return MillionPlaylistsSnapshot(
        items = if (previous == null) eligible else (previous.items + eligible).distinctBy { "${it.source}_${it.id}" },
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
    val listState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(listState)
    BackHandler(onBack = onBack)
    var snapshot by remember {
        mutableStateOf(OnlineCache.peek<MillionPlaylistsSnapshot>(MILLION_PLAYLISTS_CACHE_KEY))
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val items = snapshot?.items.orEmpty()
    val hasMore = snapshot?.hasMore == true

    fun load(targetPage: Int, append: Boolean) {
        if (loading || (append && (!hasMore || targetPage > 6))) return
        loading = true
        error = null
        scope.launch {
            try {
                runCatchingCancellable {
                    OnlineRepository.playlists(context, "kw", "hot", "", targetPage).list
                }.onSuccess { list ->
                    snapshot = millionPlaylistsSnapshot(if (append) snapshot else null, list, targetPage)
                    OnlineCache.put(MILLION_PLAYLISTS_CACHE_KEY, checkNotNull(snapshot))
                    error = null
                }.onFailure { if (items.isEmpty()) error = it.message ?: "加载失败" }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        val fresh = OnlineCache.get<MillionPlaylistsSnapshot>(MILLION_PLAYLISTS_CACHE_KEY, OnlineCache.CATALOG_TTL_MS)
        if (fresh != null) snapshot = fresh else load(1, append = false)
    }
    // 不让短请求在推页途中闪出整屏骨架；慢请求才出现反馈，不延迟网络与内容交付。
    var showLoading by remember { mutableStateOf(false) }
    val waitingForFirstPage = snapshot == null && error == null
    LaunchedEffect(waitingForFirstPage) {
        showLoading = false
        if (waitingForFirstPage) {
            delay(300)
            showLoading = true
        }
    }
    val contentAlpha = animateFloatAsState(
        targetValue = if (snapshot == null) 0f else 1f,
        animationSpec = tween(180),
        label = "millionFirstContent",
    )

    ChromeScaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MeloraAppearance.canvas,
        expectedTopBarHeight = 64.dp,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .background(chromeHeaderColor())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        MeloraIcons.Back,
                        contentDescription = "返回",
                        tint = MeloraAppearance.textMain,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(64.dp)
                        .titleScrollToTop(scrollToTop),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("百万热播", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("真实播放量 ≥ 100 万的平台歌单", fontSize = 11.sp, color = TextSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            when {
                waitingForFirstPage -> if (showLoading) LoadingState(
                    text = "正在加载歌单…",
                    modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                )
                error != null && items.isEmpty() -> ErrorState(
                    error!!,
                    onRetry = { load(1, append = false) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = LocalChromeTopInset.current),
                )
                items.isEmpty() -> EmptyState(
                    "暂时没有百万播放量级歌单",
                    Modifier
                        .fillMaxSize()
                        .padding(top = LocalChromeTopInset.current),
                )
                else -> {
                    val footerKey = "more:${items.size}"
                    LoadMoreOnScroll(
                        listState = listState,
                        enabled = hasMore,
                        loading = loading,
                        contentCount = items.size,
                        footerKey = footerKey,
                        onLoadMore = { load(checkNotNull(snapshot).page + 1, append = true) },
                    )
                    LazyColumn(
                        overscrollEffect = rememberListEdgeEffect(hasMore = hasMore || loading),
                        state = listState,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha.value },
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                    ) {
                        playlistGridItems(items, columns, onOpen = onOpen)
                        if (hasMore) {
                            item(key = footerKey) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (loading) "正在加载…" else "上滑加载更多",
                                        fontSize = 13.sp,
                                        color = BrandBlue,
                                        modifier = Modifier.clickable(enabled = !loading) {
                                            load(checkNotNull(snapshot).page + 1, append = true)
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
}
