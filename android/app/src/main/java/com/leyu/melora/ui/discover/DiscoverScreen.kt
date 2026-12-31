package com.leyu.melora.ui.discover

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.FeaturedPlaylistsSnapshot
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.visibleDiscoverBooks
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.FastScrollToTopEffect
import com.leyu.melora.ui.common.MediaActionSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.OnHomeListReselect
import com.leyu.melora.ui.common.OnlineSongsPage
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.RecommendationSongs
import com.leyu.melora.ui.common.ShelfGutter
import com.leyu.melora.ui.common.SheetAction
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.common.findPlaylistDetail
import com.leyu.melora.ui.common.playlistDetailSaver
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.withRecommendationArtwork
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private enum class DiscoverShortcutPage { Million, Roam, Featured }
private enum class FeaturedRequest { Load, Refresh, More, Hide }

@Composable
internal fun RoamSongsPage(
    onBack: () -> Unit,
    load: suspend (List<Recommender.RoamPage>) -> Recommender.RoamBatch,
) {
    var pages by remember { mutableStateOf(Recommender.firstRoamPages) }
    OnlineSongsPage(
        title = stringResource(R.string.recommendation_roam_title),
        subtitle = stringResource(R.string.recommendation_roam_summary),
        queueId = Recommender.ROAM_QUEUE_ID,
        onBack = onBack,
        emptyMessage = stringResource(R.string.recommendation_roam_empty),
        fetchSongs = {
            val batch = load(pages)
            // 手动重试从尚未消费的页继续，仅在所有榜单耗尽后重新查询首页。
            pages = batch.remaining.ifEmpty { Recommender.firstRoamPages }
            batch.failure?.let { throw it }
            batch.songs
        },
    )
}

internal data class DiscoverDateInfo(
    val day: String,
    val month: String,
)

/** 日/月必须从同一个时间快照生成，避免午夜边界出现跨日组合。 */
internal fun discoverDateInfo(
    now: Date = Date(),
    timeZone: TimeZone = TimeZone.getDefault(),
): DiscoverDateInfo {
    val formatted = SimpleDateFormat("dd|MMM", Locale.ENGLISH).apply {
        this.timeZone = timeZone
    }.format(now)
    val separator = formatted.indexOf('|')
    return DiscoverDateInfo(
        day = formatted.substring(0, separator),
        month = formatted.substring(separator + 1),
    )
}

@Composable
fun DiscoverScreen(
    modifier: Modifier = Modifier,
    onNavigateToTab: (Int) -> Unit = {},
    scrollToTopRequest: Int = 0,
    reselectRequest: Int = 0,
    wideRoot: Boolean = false,
    primaryHeader: @Composable () -> Unit = {},
    navigationIcon: @Composable () -> Unit = {},
    onSearch: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val featuredListState = rememberLazyListState()
    FastScrollToTopEffect(scrollToTopRequest, listState)
    val scrollToTop = rememberFastScrollToTop(listState)

    var localDate by remember { mutableStateOf(LocalDate.now()) }
    var dateInfo by remember { mutableStateOf(discoverDateInfo()) }

    // 每个推荐位保留最后一次展示的完整列表，加载期间可以继续查看和播放。
    var dailySongs by remember { mutableStateOf(RecommendationSongs.Daily.peek()) }
    var guessSongs by remember { mutableStateOf(RecommendationSongs.Guess.peek()) }
    var newSongs by remember { mutableStateOf(RecommendationSongs.New.peek()) }
    var featured by remember { mutableStateOf(Recommender.peekDiscoverPlaylists()) }
    val playlists = featured?.items.orEmpty().take(Recommender.CARD_LIMIT)
    var featuredRequest by remember { mutableStateOf<FeaturedRequest?>(null) }
    val featuredUpdates = remember { Mutex() }
    var featuredError by remember { mutableStateOf<String?>(null) }
    var featuredRetryMore by remember { mutableStateOf(false) }
    var playlistActions by remember { mutableStateOf<OnlinePlaylist?>(null) }
    var audiobooks by remember { mutableStateOf(Recommender.peekDiscoverAudiobooks().orEmpty()) }
    var dailyLoading by remember { mutableStateOf(dailySongs.isEmpty()) }
    var guessLoading by remember { mutableStateOf(guessSongs.isEmpty()) }
    var dailyFailed by remember { mutableStateOf(false) }
    var guessFailed by remember { mutableStateOf(false) }
    val exclusions by KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    val visibleBooks = remember(audiobooks, exclusions) {
        visibleDiscoverBooks(audiobooks, exclusions)
    }
    var audiobooksLoading by remember { mutableStateOf(audiobooks.isEmpty()) }
    var openedPlaylist by rememberSaveable(stateSaver = playlistDetailSaver { target ->
        featured?.items?.findPlaylistDetail(target) ?: visibleBooks.findPlaylistDetail(target)
            ?: OnlineCache.peek<MillionPlaylistsSnapshot>(MILLION_PLAYLISTS_CACHE_KEY)?.items?.findPlaylistDetail(target)
    }) { mutableStateOf<OnlinePlaylist?>(null) }
    var openedSongsPage by rememberSaveable(stateSaver = enumNameSaver<RecommendationSongs?>(RecommendationSongs.entries)) {
        mutableStateOf<RecommendationSongs?>(null)
    }
    var shortcutPage by rememberSaveable { mutableStateOf<DiscoverShortcutPage?>(null) }
    OnHomeListReselect(
        reselectRequest, listState,
        hasChild = openedPlaylist != null || openedSongsPage != null || shortcutPage != null,
    ) {
        openedPlaylist = null
        openedSongsPage = null
        shortcutPage = null
    }
    var refreshTick by remember { mutableIntStateOf(1) }
    var refreshing by remember { mutableStateOf(false) }
    var resumedOnce by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        localDate = LocalDate.now()
        if (!resumedOnce) {
            resumedOnce = true
        } else if (!refreshing) {
            refreshTick++
        }
    }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val today = LocalDate.now()
                if (today != localDate) {
                    localDate = today
                    refreshTick++
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }

    val refresh = {
        if (!refreshing) {
            localDate = LocalDate.now()
            refreshing = true
            refreshTick++
        }
    }
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    val playlistLoadError = stringResource(R.string.featured_playlists_empty)
    val playlistRetryMessage = stringResource(R.string.featured_playlists_update_failed)

    // 首页刷新和二级页的翻页、换一批及反馈按顺序提交同一份列表。
    suspend fun updateFeatured(
        request: FeaturedRequest,
        load: suspend (FeaturedPlaylistsSnapshot?) -> FeaturedPlaylistsSnapshot?,
    ) {
        featuredUpdates.withLock {
            featuredRequest = request
            featuredError = null
            try {
                runCatchingCancellable { load(featured) }.onSuccess { next ->
                    if (next != null) {
                        // 连续筛空只暂停自动翻页，允许上滑或点页脚从已推进的游标继续。
                        featuredRetryMore = next.hasMore && (next.items.isEmpty() ||
                            request == FeaturedRequest.More && next.items.size == featured?.items?.size)
                        featured = next
                    }
                }.onFailure { failure ->
                    when {
                        request == FeaturedRequest.More -> featuredRetryMore = true
                        featured?.items.isNullOrEmpty() -> featuredError = failure.catalogMessage(playlistLoadError)
                        request != FeaturedRequest.Load ->
                            PlaybackController.postMessage(context, failure.catalogMessage(playlistRetryMessage))
                    }
                }
            } finally {
                featuredRequest = null
            }
        }
    }

    suspend fun loadFeatured(force: Boolean, newRefresh: Boolean = false) {
        updateFeatured(if (force) FeaturedRequest.Refresh else FeaturedRequest.Load) {
            if (newRefresh) Recommender.beginDiscoveryRefresh()
            Recommender.discoverPlaylists(context, refresh = force, onCached = { cached ->
                if (featured == null) featured = cached
            }).takeIf { it.items.isNotEmpty() || featured?.items.isNullOrEmpty() }
        }
    }

    fun loadMoreFeatured() {
        if (featuredRequest == null) scope.launch {
            updateFeatured(FeaturedRequest.More) { current ->
                current?.takeIf { it.hasMore }?.let { Recommender.moreDiscoverPlaylists(context, it) }
            }
        }
    }

    fun showPlaylistActions(playlist: OnlinePlaylist) {
        // 刷新时旧卡片仍可操作。确认隐藏后由 featuredUpdates 串行应用到最新列表。
        playlistActions = playlist
    }

    // 推荐位例外：无论单曲封面开关如何，始终加载卡片封面。
    val dailySong = dailySongs.firstOrNull()
    val guessSong = guessSongs.firstOrNull()
    val dailyArtwork = rememberOnlineSongCover(dailySong, enabled = true)
    val guessArtwork = rememberOnlineSongCover(guessSong, enabled = true)

    fun displayedSongs(recommendation: RecommendationSongs): List<OnlineSong> = when (recommendation) {
        RecommendationSongs.Daily -> dailySongs
        RecommendationSongs.Guess -> guessSongs
        RecommendationSongs.New -> newSongs
    }

    suspend fun loadSongs(
        recommendation: RecommendationSongs,
        force: Boolean = false,
    ): List<OnlineSong> {
        val round = refreshTick
        val started = ZonedDateTime.now()
        fun show(songs: List<OnlineSong>) {
            if (songs.isEmpty() || refreshTick != round || LocalDate.now() != started.toLocalDate()) return
            when (recommendation) {
                RecommendationSongs.Daily -> {
                    dailySongs = songs
                    dateInfo = discoverDateInfo(Date.from(started.toInstant()), TimeZone.getTimeZone(started.zone.id))
                }
                RecommendationSongs.Guess -> guessSongs = songs
                RecommendationSongs.New -> newSongs = songs
            }
        }
        return recommendation.load(context, refresh = force, onCached = ::show).also(::show)
    }

    // 每块独立启动/显示；猜你喜欢的每日池去重依赖由推荐域处理，不在页面串行等待。
    LaunchedEffect(refreshTick) {
        KwBookAvailability.prune()
        val round = refreshTick
        val force = refreshing
        if (force) Recommender.beginDiscoveryRefresh()
        try {
            coroutineScope {
                launch {
                    dailyLoading = dailySongs.isEmpty()
                    dailyFailed = false
                    try {
                        runCatchingCancellable { loadSongs(RecommendationSongs.Daily, force) }
                            .onFailure { dailyFailed = true }
                    } finally { if (refreshTick == round) dailyLoading = false }
                }
                launch {
                    guessLoading = guessSongs.isEmpty()
                    guessFailed = false
                    try {
                        runCatchingCancellable { loadSongs(RecommendationSongs.Guess, force) }
                            .onFailure { guessFailed = true }
                    } finally { if (refreshTick == round) guessLoading = false }
                }
                launch {
                    runCatchingCancellable { loadSongs(RecommendationSongs.New, force) }
                }
                launch {
                    loadFeatured(force)
                }
                launch {
                    audiobooksLoading = audiobooks.isEmpty()
                    fun show(list: List<OnlinePlaylist>) {
                        if (list.isNotEmpty() && refreshTick == round) audiobooks = list
                    }
                    try {
                        runCatchingCancellable {
                            Recommender.discoverAudiobooks(context, refresh = force, onCached = ::show)
                        }.onSuccess(::show)
                    } finally { if (refreshTick == round) audiobooksLoading = false }
                }
            }
        } finally { if (refreshTick == round) refreshing = false }
    }

    fun openSongs(recommendation: RecommendationSongs) {
        openedSongsPage = recommendation
    }

    fun playSongs(card: DiscoverRecommendation) {
        val recommendation = card.type
        val snapshot = card.songs
        val container = recommendation.container()
        if (snapshot.isNotEmpty()) {
            PlaybackController.playQueue(
                context, snapshot.toUiTracks(), 0, recommendation.queueId,
                container.withRecommendationArtwork(snapshot),
            )
        } else {
            PlaybackController.requestQueue<List<OnlineSong>>(
                context, recommendation.queueId, cacheKey = null, songs = { it },
                container = container::withRecommendationArtwork,
            ) { loadSongs(recommendation) }
        }
    }

    fun playGuessSong(snapshot: List<OnlineSong>, song: OnlineSong) {
        val index = snapshot.indexOfFirst { it.audioUid == song.audioUid }
        if (index < 0) return
        val recommendation = RecommendationSongs.Guess
        PlaybackController.playFromCollection(
            context,
            selected = UiTrack.fromOnline(song),
            startIndex = index,
            queueId = recommendation.queueId,
            container = recommendation.container().withRecommendationArtwork(snapshot),
            sourceUids = snapshot.map(OnlineSong::audioUid),
            sourceMayGrow = false,
        ) { trackIndex -> UiTrack.fromOnline(snapshot[trackIndex]) }
    }

    fun openShortcut(shortcut: DiscoverShortcut) {
        when (shortcut) {
            DiscoverShortcut.Million -> shortcutPage = DiscoverShortcutPage.Million
            DiscoverShortcut.New -> openSongs(RecommendationSongs.New)
            DiscoverShortcut.Roam -> shortcutPage = DiscoverShortcutPage.Roam
            DiscoverShortcut.Playlists -> onNavigateToTab(3)
            DiscoverShortcut.Charts -> onNavigateToTab(1)
        }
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
        DetailPageHost(
            target = openedSongsPage,
            modifier = Modifier.fillMaxSize(),
            contentKey = RecommendationSongs::kind,
            detail = { recommendation ->
                OnlineSongsPage(
                    title = recommendation.title,
                    subtitle = recommendation.subtitle,
                    queueId = recommendation.queueId,
                    onBack = { openedSongsPage = null },
                    container = recommendation.container(),
                    initialSongs = displayedSongs(recommendation),
                    fetchSongs = { displayedSongs(recommendation).ifEmpty { loadSongs(recommendation) } },
                )
            },
        ) {
            DetailPageHost(
                target = shortcutPage,
                modifier = Modifier.fillMaxSize(),
                contentKey = DiscoverShortcutPage::name,
                detail = { page ->
                    when (page) {
                        DiscoverShortcutPage.Million -> MillionPlaylistsPage(
                            onBack = { shortcutPage = null },
                            onOpen = { openedPlaylist = it },
                        )
                        DiscoverShortcutPage.Roam -> RoamSongsPage(onBack = { shortcutPage = null }) { pages ->
                            Recommender.roam(context, pages = pages)
                        }
                        DiscoverShortcutPage.Featured -> DiscoverPlaylistsPage(
                            title = stringResource(R.string.featured_playlists_title),
                            entries = featured?.items,
                            emptyMessage = playlistLoadError,
                            error = featuredError,
                            loading = featuredRequest != null,
                            refreshing = featuredRequest == FeaturedRequest.Refresh,
                            retryMore = featuredRetryMore,
                            listState = featuredListState,
                            onBack = { shortcutPage = null },
                            onOpen = { openedPlaylist = it },
                            onActions = ::showPlaylistActions,
                            onRefresh = { force ->
                                if (featuredRequest == null) scope.launch { loadFeatured(force, newRefresh = force) }
                            },
                            onShuffle = {
                                if (featuredRequest == null) scope.launch {
                                    updateFeatured(FeaturedRequest.Refresh) { current ->
                                        current?.let {
                                            val next = Recommender.shuffleDiscoverPlaylists(context, it)
                                            if (next.items != it.items) featuredListState.requestScrollToItem(0)
                                            next
                                        }
                                    }
                                }
                            },
                            onLoadMore = if (featured?.hasMore == true) ::loadMoreFeatured else null,
                        )
                    }
                },
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val density = LocalDensity.current
                    val direction = LocalLayoutDirection.current
                    val safeDrawing = WindowInsets.safeDrawing
                    val window = LocalWindowInfo.current.containerSize
                    val header = with(density) {
                        val horizontalInset = (safeDrawing.getLeft(this, direction) + safeDrawing.getRight(this, direction)).toDp()
                        discoverHeaderLayout(maxWidth - horizontalInset - 32.dp, window.height.toDp(), fontScale)
                    }
                    val shortcutsInBar = header != DiscoverHeaderLayout.Compact
                    ChromeScaffold(
                        modifier = Modifier.fillMaxSize(),
                        expectedTopBarHeight = if (wideRoot && !shortcutsInBar) 0.dp else chromeTitleHeight(),
                        topBar = {
                            if (shortcutsInBar) {
                                DiscoverShortcutBar(
                                    navigationIcon = navigationIcon,
                                    onSearch = onSearch,
                                    onShortcut = ::openShortcut,
                                    onScrollToTop = scrollToTop,
                                )
                            } else if (!wideRoot) primaryHeader()
                        },
                    ) {
                        PullRefreshContainer(
                            scrollState = listState,
                            enabled = pullEnabled,
                            refreshing = refreshing,
                            onRefresh = refresh,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            BoxWithConstraints(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(
                                        if (wideRoot) Modifier.windowInsetsPadding(
                                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                                        ) else Modifier,
                                    )
                                    .padding(horizontal = 16.dp - ShelfGutter),
                            ) {
                                val contentWidth = maxWidth - ShelfGutter * 2
                                val window = LocalWindowInfo.current.containerSize
                                val expanded = with(LocalDensity.current) {
                                    usesWideDiscoverLayout(contentWidth, window.width.toDp(), window.height.toDp(), fontScale)
                                }
                                val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                                val bookColumns = discoverBookColumns(contentWidth, fontScale, wideRoot)
                                val columns = discoverPlaylistColumns(contentWidth, fontScale, expanded)
                                LazyColumn(
                                    overscrollEffect = rememberListEdgeEffect(),
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(20.dp),
                                    contentPadding = chromeContentPadding(
                                        PaddingValues(top = if (wideRoot && !shortcutsInBar) 6.dp else 0.dp, bottom = 36.dp),
                                    ),
                                ) {
                                    item {
                                        Box(Modifier.padding(horizontal = ShelfGutter)) {
                                            val daily = DiscoverRecommendation(
                                                RecommendationSongs.Daily, dailySongs, dailyArtwork, dailyLoading, dailyFailed, dateInfo,
                                            )
                                            val guess = DiscoverRecommendation(
                                                RecommendationSongs.Guess, guessSongs, guessArtwork, guessLoading, guessFailed,
                                            )
                                            if (header == DiscoverHeaderLayout.Tablet) {
                                                DiscoverTabletRecommendations(
                                                    daily = daily,
                                                    guess = guess,
                                                    onOpen = ::openSongs,
                                                    onPlay = ::playSongs,
                                                    onPlayGuessSong = { playGuessSong(guess.songs, it) },
                                                    onToggleFavorite = { song ->
                                                        submitLibraryWrite { UserLibrary.toggleFavorite(song) }
                                                    },
                                                )
                                            } else {
                                                DiscoverHeader(
                                                    availableWidth = contentWidth,
                                                    daily = daily,
                                                    guess = guess,
                                                    onOpen = ::openSongs,
                                                    onPlay = ::playSongs,
                                                    onShortcut = if (shortcutsInBar) null else ::openShortcut,
                                                )
                                            }
                                        }
                                    }

                                    // 精选歌单
                                    item {
                                        Column {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = ShelfGutter),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.featured_playlists_title),
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = TextMain,
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .pageLink { shortcutPage = DiscoverShortcutPage.Featured }
                                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                                ) {
                                                    Text(stringResource(R.string.featured_playlists_more), fontSize = 12.sp, color = TextSub)
                                                    Icon(
                                                        MeloraIcons.ChevronRight,
                                                        contentDescription = null,
                                                        tint = TextSub,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }

                                            Spacer(Modifier.height(12.dp))

                                            SkeletonCrossfade(
                                                loading = featured == null && featuredError == null && !refreshing,
                                                skeleton = { DiscoverPlaylistRow(null, columns) {} },
                                            ) {
                                                if (playlists.isEmpty()) {
                                                    Box(Modifier.padding(horizontal = ShelfGutter)) {
                                                        ErrorState(
                                                            playlistLoadError,
                                                            onRetry = if (featured?.hasMore == true) ::loadMoreFeatured else refresh,
                                                            retrying = refreshing || featuredRequest != null,
                                                        )
                                                    }
                                                } else {
                                                    DiscoverPlaylistRow(playlists, columns, onActions = ::showPlaylistActions) {
                                                        openedPlaylist = it
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // 精选听书专区
                                    item {
                                        Column(Modifier.padding(horizontal = ShelfGutter)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = "精选听书专区",
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = TextMain,
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .pageLink { onNavigateToTab(4) }
                                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                                ) {
                                                    Text("听书广场", fontSize = 12.sp, color = TextSub)
                                                    Icon(
                                                        MeloraIcons.ChevronRight,
                                                        contentDescription = null,
                                                        tint = TextSub,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }

                                            Spacer(Modifier.height(12.dp))

                                            DiscoverAudiobookPanel(
                                                books = visibleBooks,
                                                columns = bookColumns,
                                                loading = audiobooks.isEmpty() && audiobooksLoading && !refreshing,
                                                refreshing = refreshing,
                                                onOpen = { openedPlaylist = it },
                                                onRefresh = refresh,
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
    playlistActions?.let { selected ->
        MediaActionSheet(
            title = selected.name,
            subtitle = selected.author,
            cover = selected.img,
            fallback = DuotoneIcons.Playlist,
            onDismiss = { playlistActions = null },
        ) { close ->
            SheetAction(MeloraIcons.Minus, stringResource(R.string.featured_playlist_hide)) {
                close {
                    playlistActions = null
                    scope.launch {
                        updateFeatured(FeaturedRequest.Hide) { current ->
                            current?.let { Recommender.hideDiscoverPlaylist(context, it, selected) }
                        }
                    }
                }
            }
        }
    }
}
