package com.leyu.melora.ui.playlist

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.CachedPlaylistPage
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.toCatalogSnapshot
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.playback.sdk.TagInfo
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.SkeletonGrid
import com.leyu.melora.ui.common.responsiveGridColumns
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.FastScrollToTopEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.ui.common.OnlinePlaylistCard
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.LoadMoreOnScroll
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.runCatchingCancellable
import kotlinx.coroutines.launch
import com.leyu.melora.ui.theme.MeloraAppearance

internal enum class PlaylistLoad { Initial, Refresh, More }

/** 首刷、刷新与续页共用一条请求链；筛选离场后旧响应不再有提交资格。 */
internal class PlaylistPageRequests {
    class Request(val kind: PlaylistLoad)

    var active by mutableStateOf<Request?>(null)
        private set
    private var pendingMoreRequest by mutableStateOf<Request?>(null)
    private var closed = false

    val pendingMore: Boolean get() = pendingMoreRequest != null
    val readyMore: Request? get() = pendingMoreRequest.takeIf { active == null }

    /** 首刷或刷新期间保留一次续页意图；正在续页时不再排队。 */
    fun requestMore() {
        if (closed || active?.kind == PlaylistLoad.More || pendingMore) return
        pendingMoreRequest = Request(PlaylistLoad.More)
    }

    fun begin(kind: PlaylistLoad): Request? {
        if (closed || active != null) return null
        val request = if (kind == PlaylistLoad.More) pendingMoreRequest ?: Request(kind) else Request(kind)
        active = request
        if (kind == PlaylistLoad.More) pendingMoreRequest = null
        return request
    }

    fun isCurrent(request: Request): Boolean = !closed && active === request

    fun finish(request: Request) {
        if (active === request) active = null
    }

    fun close() {
        closed = true
        active = null
        pendingMoreRequest = null
    }
}

// 歌单页：左侧最热/最新切换，右侧分类（底部弹窗）+ 平台筛选，主体双列歌单网格
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlaylistsScreen(
    modifier: Modifier = Modifier,
    scrollToTopRequest: Int = 0,
    primaryHeader: @Composable () -> Unit = {},
    loadPage: suspend (Context, String, String, String, Int) -> PlaylistPage = { context, source, sort, tag, page ->
        OnlineRepository.playlists(context, source, sort, tag, page)
    },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 平台 / 分类 / 排序全部由顶栏筛选驱动（设置即状态）
    val platformId by MeloraSettings.playlistPlatform.collectAsStateWithLifecycle()
    val selectedPlatform = PlatformSource.musicPlatform(platformId) ?: PlatformSource.Kuwo
    val selectedTagId by MeloraSettings.playlistTagId.collectAsStateWithLifecycle()
    val sortOrder by MeloraSettings.playlistSort.collectAsStateWithLifecycle()
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    var openedPlaylist by remember { mutableStateOf<OnlinePlaylist?>(null) }

    val sortId = playlistSorting(selectedPlatform.id, selectedTagId, sortOrder).selected.id
    val pageKey = "playlists.${selectedPlatform.id}.$sortId.$selectedTagId"
    val listState = key(pageKey) { rememberLazyListState() }
    FastScrollToTopEffect(scrollToTopRequest, listState)
    val requests = remember(pageKey) { PlaylistPageRequests() }
    DisposableEffect(requests) { onDispose { requests.close() } }
    val refreshing = requests.active?.kind == PlaylistLoad.Refresh
    val loadingMore = requests.active?.kind == PlaylistLoad.More
    // 秒开优先：内存页先渲染；冷启动按当前页懒读磁盘，过期快照展示后后台静默刷新。
    var catalog by remember(pageKey) {
        mutableStateOf(OnlineCache.peek<CachedPlaylistPage>(pageKey) ?: CachedPlaylistPage(emptyList(), 0, false))
    }
    val playlists = catalog.list
    val hasMore = catalog.hasMore
    var loading by remember(pageKey) { mutableStateOf(playlists.isEmpty()) }
    var error by remember(pageKey) { mutableStateOf<String?>(null) }
    var retryKey by remember(pageKey) { mutableIntStateOf(0) }

    suspend fun load(kind: PlaylistLoad) {
        val request = requests.begin(kind) ?: return
        try {
            if (kind == PlaylistLoad.Initial && retryKey == 0) {
                if (catalog.list.isEmpty()) {
                    val restored = OnlineCache.hydratePlaylistFirstPage(context, pageKey)
                    if (!requests.isCurrent(request)) return
                    if (restored != null) {
                        catalog = restored
                        loading = false
                    }
                }
                OnlineCache.get<CachedPlaylistPage>(pageKey, OnlineCache.CATALOG_TTL_MS)?.let {
                    catalog = it
                    error = null
                    return
                }
            }
            if (kind == PlaylistLoad.More && !catalog.hasMore) return
            if (catalog.list.isEmpty()) loading = true
            error = null
            val previous = catalog.takeIf { kind == PlaylistLoad.More }
            val requestedPage = (previous?.page ?: 0) + 1
            val requestToken = requireNotNull(OnlineCache.capturePageSnapshot(pageKey))
            runCatchingCancellable {
                loadPage(context, selectedPlatform.id, sortId, selectedTagId, requestedPage)
            }.onSuccess { result ->
                if (!requests.isCurrent(request)) return@onSuccess
                val snapshot = result.toCatalogSnapshot(requestedPage, previous)
                val writtenAtMs = OnlineCache.putPageIfCurrent(requestToken, pageKey, snapshot.takeIf { it.list.isNotEmpty() })
                    ?: return@onSuccess
                catalog = snapshot
                loading = false
                if (requestedPage == 1 && writtenAtMs > 0L) {
                    OnlineCache.persistPlaylistFirstPage(context, pageKey, snapshot, requestToken, writtenAtMs)
                }
            }.onFailure {
                if (!requests.isCurrent(request)) return@onFailure
                if (catalog.list.isEmpty()) error = it.message ?: "歌单加载失败"
                else PlaybackController.postMessage(context, it.message ?: "歌单同步失败")
            }
        } finally {
            if (requests.isCurrent(request)) loading = false
            requests.finish(request)
        }
    }

    LaunchedEffect(pageKey, retryKey) { load(PlaylistLoad.Initial) }
    LaunchedEffect(requests) {
        // 用意图身份区分相邻续页，避免等待请求时把 false -> true 合并成同一个值。
        snapshotFlow { requests.readyMore }.collect { request ->
            if (request != null) load(PlaylistLoad.More)
        }
    }

    fun loadMore() {
        requests.requestMore()
    }

    DetailPageHost(
        target = openedPlaylist,
        modifier = modifier,
        contentKey = { playlist -> "${playlist.source}:${playlist.id}" },
        detail = { playlist ->
            PlaylistDetailContent(
                playlist = playlist,
                onBack = { openedPlaylist = null },
            )
        },
    ) {
        ChromeScaffold(
            modifier = Modifier.fillMaxSize(),
            expectedTopBarHeight = 64.dp,
            topBar = primaryHeader,
        ) {
            PullRefreshContainer(
                enabled = pullEnabled,
                refreshing = refreshing,
                onRefresh = {
                    scope.launch { load(PlaylistLoad.Refresh) }
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp),
                ) {
                    val columns = responsiveGridColumns(maxWidth)
                    SkeletonCrossfade(
                        visible = loading,
                        modifier = Modifier.fillMaxSize(),
                        skeleton = {
                            SkeletonGrid(
                                columns = columns,
                                cards = columns * 2,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = LocalChromeTopInset.current),
                            )
                        },
                    ) {
                        when {
                            error != null -> ErrorState(
                                error!!,
                                onRetry = { retryKey++ },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = LocalChromeTopInset.current),
                            )
                            playlists.isEmpty() -> EmptyState(
                                "该分类暂无歌单",
                                Modifier
                                    .fillMaxSize()
                                    .padding(top = LocalChromeTopInset.current),
                            )
                            else -> {
                                val footerKey = "more:${playlists.size}"
                                LoadMoreOnScroll(
                                    listState, hasMore, loadingMore, contentCount = playlists.size,
                                    footerKey = footerKey, fillViewport = true, onLoadMore = ::loadMore,
                                )
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                                ) {
                                    val rows = playlists.chunked(columns)
                                    items(
                                        count = rows.size,
                                        key = { rowIndex -> rows[rowIndex].joinToString("|") { "${it.source}:${it.id}" } },
                                    ) { rowIndex ->
                                        val rowItems = rows[rowIndex]
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            rowItems.forEach { playlist ->
                                                OnlinePlaylistCard(
                                                    playlist = playlist,
                                                    onClick = { openedPlaylist = playlist },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            repeat(columns - rowItems.size) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                if (hasMore) {
                                    item(key = footerKey) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 16.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                if (loadingMore) "正在加载…" else "上滑加载更多",
                                                fontSize = 13.sp,
                                                color = BrandBlue,
                                                modifier = Modifier.clickable(enabled = !loadingMore) { loadMore() },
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
        }
    }
}
