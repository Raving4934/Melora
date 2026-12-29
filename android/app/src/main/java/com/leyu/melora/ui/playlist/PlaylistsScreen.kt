package com.leyu.melora.ui.playlist

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.CachedPlaylistPage
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.toCatalogSnapshot
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.playlistGridItems
import com.leyu.melora.ui.common.CatalogGridSpacing
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.findPlaylistDetail
import com.leyu.melora.ui.common.playlistDetailSaver
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.rememberSkeletonVisible
import com.leyu.melora.ui.common.CatalogGridTransition
import com.leyu.melora.ui.common.responsiveGridColumns
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.FastScrollToTopEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.LoadMoreFooter
import com.leyu.melora.ui.common.MAX_FILTERED_PAGE_SKIPS
import com.leyu.melora.ui.common.loadMoreOnScroll
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal enum class PlaylistLoad { Initial, Refresh, More }

/** 同一筛选条件下始终使用同一网格，刷新和续页只更新内容。 */
private class PlaylistGrid(val listState: LazyListState, pageKey: String) {
    val catalog = mutableStateOf(
        OnlineCache.peek<CachedPlaylistPage>(pageKey) ?: CachedPlaylistPage(emptyList(), 0, false),
        referentialEqualityPolicy(),
    )
    val refreshContinuation = mutableStateOf<CachedPlaylistPage?>(null)
    val error = mutableStateOf<String?>(null)
}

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

    fun discardPendingMore() {
        pendingMoreRequest = null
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

    val sort = playlistSorting(selectedPlatform.id, selectedTagId, sortOrder).selected
    val pageKey = "playlists.${selectedPlatform.id}.${sort.id}.$selectedTagId"
    val listState = key(pageKey) { rememberLazyListState() }
    FastScrollToTopEffect(scrollToTopRequest, listState)
    val requests = remember(pageKey) { PlaylistPageRequests() }
    DisposableEffect(requests) { onDispose { requests.close() } }
    val refreshing = requests.active?.kind == PlaylistLoad.Refresh
    val loadingMore = requests.active?.kind == PlaylistLoad.More
    // 秒开优先：内存页先渲染；冷启动按当前页懒读磁盘，过期快照展示后后台静默刷新。
    val grid = remember(listState) { PlaylistGrid(listState, pageKey) }
    var catalog by grid.catalog
    // 刷新后暂时没有新卡片时继续展示旧列表，单独记住已核实的续页位置。
    var refreshContinuation by grid.refreshContinuation
    val playlists = catalog.list
    var openedPlaylist by rememberSaveable(stateSaver = playlistDetailSaver { playlists.findPlaylistDetail(it) }) {
        mutableStateOf<OnlinePlaylist?>(null)
    }
    var loading by remember(pageKey) { mutableStateOf(playlists.isEmpty()) }
    var error by grid.error
    var retryKey by remember(pageKey) { mutableIntStateOf(0) }
    var retryMoreOnSwipe by remember(pageKey) { mutableStateOf(false) }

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
                OnlineCache.get<CachedPlaylistPage>(pageKey, sort.cacheTtlMs)?.let {
                    catalog = it
                    error = null
                    return
                }
            }
            val previous = (refreshContinuation ?: catalog).takeIf { kind == PlaylistLoad.More }
            if (previous?.hasMore == false) return
            if (kind == PlaylistLoad.Initial && catalog.list.isEmpty()) loading = true
            val requestToken = requireNotNull(OnlineCache.capturePageSnapshot(pageKey))
            var result = previous
            var filteredPage = false
            val failure = runCatchingCancellable {
                for (skips in 0..MAX_FILTERED_PAGE_SKIPS) {
                    val requestedPage = (result?.page ?: 0) + 1
                    val response = loadPage(context, selectedPlatform.id, sort.id, selectedTagId, requestedPage)
                    currentCoroutineContext().ensureActive()
                    if (!requests.isCurrent(request) || !OnlineCache.isPageSnapshotCurrent(requestToken, pageKey)) return
                    val snapshot = response.toCatalogSnapshot(requestedPage, result)
                    // hasMore 已校验游标与原始条目数，可见数量不变时只允许有限地跨过过滤页。
                    filteredPage = snapshot.hasMore && snapshot.list.size == (result?.list?.size ?: 0)
                    result = snapshot
                    if (!filteredPage) break
                }
            }.exceptionOrNull()
            if (!requests.isCurrent(request) || !OnlineCache.isPageSnapshotCurrent(requestToken, pageKey)) return
            if (failure != null || filteredPage) requests.discardPendingMore()
            retryMoreOnSwipe = failure != null || filteredPage
            val snapshot = result
            if (snapshot != null && snapshot !== previous) {
                error = null
                if (snapshot.list.isEmpty() && catalog.list.isNotEmpty()) {
                    refreshContinuation = snapshot.takeIf { it.hasMore || previous != null }
                } else {
                    val writtenAtMs = if (previous != null && previous === catalog) {
                        OnlineCache.replaceIfSame(pageKey, previous, snapshot)
                        0L
                    } else {
                        OnlineCache.putPageIfCurrent(requestToken, pageKey, snapshot.takeIf { it.list.isNotEmpty() || it.hasMore })
                            ?: return
                    }
                    catalog = snapshot
                    refreshContinuation = null
                    loading = false
                    if (writtenAtMs > 0L && snapshot.page == 1 && snapshot.list.isNotEmpty()) {
                        OnlineCache.persistPlaylistFirstPage(context, pageKey, snapshot, requestToken, writtenAtMs)
                    }
                }
            }
            if (failure != null) {
                if (catalog.list.isEmpty() && !catalog.hasMore && kind != PlaylistLoad.More) {
                    error = failure.catalogMessage("歌单加载失败")
                } else {
                    PlaybackController.postMessage(context, failure.catalogMessage("歌单同步失败"))
                }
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

    val skeleton = rememberSkeletonVisible(Unit, loading)
    DetailPageHost(
        target = openedPlaylist,
        modifier = modifier,
        contentKey = { playlist -> "${playlist.source}:${playlist.id}" },
        detail = { playlist ->
            val selected = remember(playlists, playlist) { playlists.findPlaylistDetail(playlist) ?: playlist }
            PlaylistDetailContent(
                playlist = selected,
                onBack = { openedPlaylist = null },
            )
        },
    ) {
        ChromeScaffold(
            modifier = Modifier.fillMaxSize(),
            expectedTopBarHeight = chromeTitleHeight(),
            topBar = primaryHeader,
        ) {
            PullRefreshContainer(
                scrollState = listState,
                enabled = pullEnabled && !loading && !skeleton,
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
                    val columns = responsiveGridColumns(maxWidth, horizontalSpacing = CatalogGridSpacing)
                    CatalogGridTransition(grid, loading, skeleton, columns) { shown, active ->
                        val message = shown.error.value
                        if (message != null) {
                            ErrorState(
                                message,
                                onRetry = { if (active) retryKey++ },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = LocalChromeTopInset.current),
                            )
                        } else {
                            val items = shown.catalog.value.list
                            val paging = shown.refreshContinuation.value ?: shown.catalog.value
                            val footerKey = "more:${paging.page}:${items.size}"
                            val pagination = if (!active) Modifier else Modifier.loadMoreOnScroll(
                                shown.listState, paging.hasMore, loadingMore, contentCount = items.size,
                                footerKey = footerKey, fillViewport = true, retryOnly = retryMoreOnSwipe,
                                onLoadMore = ::loadMore,
                            )
                            LazyColumn(
                                overscrollEffect = if (active) rememberListEdgeEffect(hasMore = paging.hasMore || loadingMore) else null,
                                state = shown.listState,
                                userScrollEnabled = active,
                                modifier = Modifier.fillMaxSize().then(pagination),
                                verticalArrangement = Arrangement.spacedBy(CatalogGridSpacing),
                                contentPadding = chromeContentPadding(
                                    PaddingValues(bottom = if (items.isEmpty()) 0.dp else 24.dp),
                                ),
                            ) {
                                // 空态同样由滚动列表接手手势，留在当前分类即可下拉重试。
                                if (items.isEmpty() && !paging.hasMore) {
                                    item(key = "empty") {
                                        EmptyState("该分类暂无歌单", Modifier.fillParentMaxSize())
                                    }
                                } else if (items.isNotEmpty()) {
                                    playlistGridItems(
                                        items, columns, spacing = CatalogGridSpacing, enabled = active,
                                        placeholder = MeloraAppearance.skeleton,
                                    ) { openedPlaylist = it }
                                }
                                if (paging.hasMore) {
                                    item(key = footerKey) {
                                        LoadMoreFooter(
                                            loading = active && loadingMore,
                                            label = if (items.isEmpty()) "暂无可显示的歌单，上滑继续查找" else "上滑加载更多",
                                            onClickLabel = if (items.isEmpty()) "继续查找" else "加载更多",
                                            onLoadMore = if (active) ::loadMore else null,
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
