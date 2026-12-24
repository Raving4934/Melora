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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.FastScrollToTopEffect
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.OnHomeListReselect
import com.leyu.melora.ui.common.OnlineSongsPage
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.RecommendationSongs
import com.leyu.melora.ui.common.ShelfGutter
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.chromeContentPadding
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

private const val CACHE_TTL = 15 * 60 * 1000L

internal data class DiscoverDateInfo(
    val day: String,
    val month: String,
)

private data class DiscoverSongs(
    val recommendation: RecommendationSongs,
    val snapshot: List<OnlineSong>,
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
    val listState = rememberLazyListState()
    FastScrollToTopEffect(scrollToTopRequest, listState)
    val scrollToTop = rememberFastScrollToTop(listState)

    var localDate by remember { mutableStateOf(LocalDate.now()) }
    var dateInfo by remember { mutableStateOf(discoverDateInfo()) }

    // 每个推荐位保留最后一次展示的完整列表，加载期间可以继续查看和播放。
    var dailySongs by remember { mutableStateOf(RecommendationSongs.Daily.peek()) }
    var guessSongs by remember { mutableStateOf(RecommendationSongs.Guess.peek()) }
    var newSongs by remember { mutableStateOf(RecommendationSongs.New.peek()) }
    var playlists by remember { mutableStateOf(OnlineCache.peek<List<OnlinePlaylist>>("discover.playlists").orEmpty()) }
    var audiobooks by remember { mutableStateOf(OnlineCache.peek<List<OnlinePlaylist>>("discover.books").orEmpty()) }
    var dailyLoading by remember { mutableStateOf(dailySongs.isEmpty()) }
    var guessLoading by remember { mutableStateOf(guessSongs.isEmpty()) }
    var dailyFailed by remember { mutableStateOf(false) }
    var guessFailed by remember { mutableStateOf(false) }
    var playlistsLoading by remember { mutableStateOf(playlists.isEmpty()) }
    val exclusions by KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    val visibleBooks = remember(audiobooks, exclusions) { KwBookAvailability.visible(audiobooks, exclusions) }
    var audiobooksLoading by remember { mutableStateOf(audiobooks.isEmpty()) }
    var openedPlaylist by remember { mutableStateOf<OnlinePlaylist?>(null) }
    var openedSongsPage by remember { mutableStateOf<DiscoverSongs?>(null) }
    var millionDetail by remember { mutableStateOf<Unit?>(null) }
    OnHomeListReselect(
        reselectRequest, listState,
        hasChild = openedPlaylist != null || openedSongsPage != null || millionDetail != null,
    ) {
        openedPlaylist = null
        openedSongsPage = null
        millionDetail = null
    }
    var refreshTick by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        localDate = LocalDate.now()
        if (!refreshing) refreshTick++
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
        val songs = recommendation.load(context, refresh = force)
        if (songs.isNotEmpty() && refreshTick == round && LocalDate.now() == started.toLocalDate()) {
            when (recommendation) {
                RecommendationSongs.Daily -> {
                    dailySongs = songs
                    dateInfo = discoverDateInfo(Date.from(started.toInstant()), TimeZone.getTimeZone(started.zone.id))
                }
                RecommendationSongs.Guess -> guessSongs = songs
                RecommendationSongs.New -> newSongs = songs
            }
        }
        return songs
    }

    // 每块独立启动/显示；猜你喜欢的每日池去重依赖由推荐域处理，不在页面串行等待。
    LaunchedEffect(refreshTick) {
        val round = refreshTick
        if (round == 0) return@LaunchedEffect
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
                    val fresh = OnlineCache.get<List<OnlinePlaylist>>("discover.playlists", CACHE_TTL)
                    if (!force && !fresh.isNullOrEmpty()) {
                        playlists = fresh
                        playlistsLoading = false
                    } else {
                        playlistsLoading = playlists.isEmpty()
                        try {
                            runCatchingCancellable { Recommender.discoverPlaylists(context, refresh = force) }
                                .onSuccess { list ->
                                    if (list.isNotEmpty()) {
                                        playlists = list
                                        OnlineCache.put("discover.playlists", list)
                                    }
                                }
                        } finally { if (refreshTick == round) playlistsLoading = false }
                    }
                }
                launch {
                    val fresh = OnlineCache.get<List<OnlinePlaylist>>("discover.books", CACHE_TTL)
                    if (!force && !fresh.isNullOrEmpty()) {
                        audiobooks = fresh
                        audiobooksLoading = false
                    } else {
                        audiobooksLoading = audiobooks.isEmpty()
                        try {
                            runCatchingCancellable { Recommender.discoverAudiobooks(context, refresh = force) }
                                .onSuccess { list ->
                                    if (list.isNotEmpty()) {
                                        audiobooks = list
                                        OnlineCache.put("discover.books", list)
                                    }
                                }
                        } finally { if (refreshTick == round) audiobooksLoading = false }
                    }
                }
            }
        } finally { if (refreshTick == round) refreshing = false }
    }

    fun openSongs(recommendation: RecommendationSongs) {
        openedSongsPage = DiscoverSongs(recommendation, displayedSongs(recommendation))
    }

    fun playSongs(recommendation: RecommendationSongs) {
        val snapshot = displayedSongs(recommendation)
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

    fun playGuessSong(song: OnlineSong) {
        val snapshot = guessSongs
        val index = snapshot.indexOfFirst { it.uid == song.uid }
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
            DiscoverShortcut.Million -> millionDetail = Unit
            DiscoverShortcut.New -> openSongs(RecommendationSongs.New)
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
            contentKey = { it.recommendation },
            detail = { target ->
                val recommendation = target.recommendation
                OnlineSongsPage(
                    title = recommendation.title,
                    subtitle = recommendation.subtitle,
                    queueId = recommendation.queueId,
                    onBack = { openedSongsPage = null },
                    container = recommendation.container(),
                    initialSongs = target.snapshot,
                    fetchSongs = { displayedSongs(recommendation).ifEmpty { loadSongs(recommendation) } },
                )
            },
        ) {
            DetailPageHost(
                target = millionDetail,
                modifier = Modifier.fillMaxSize(),
                detail = { _ ->
                    MillionPlaylistsPage(
                        onBack = { millionDetail = null },
                        onOpen = { openedPlaylist = it },
                    )
                },
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val density = LocalDensity.current
                    val direction = LocalLayoutDirection.current
                    val safeDrawing = WindowInsets.safeDrawing
                    val window = LocalWindowInfo.current.containerSize
                    val tabletHeader = with(density) {
                        val horizontalInset = (safeDrawing.getLeft(this, direction) + safeDrawing.getRight(this, direction)).toDp()
                        usesTabletDiscoverHeader(maxWidth - horizontalInset - 32.dp, window.height.toDp(), fontScale)
                    }
                    ChromeScaffold(
                        modifier = Modifier.fillMaxSize(),
                        expectedTopBarHeight = if (wideRoot && !tabletHeader) 0.dp else chromeTitleHeight(),
                        topBar = {
                            if (tabletHeader) {
                                DiscoverTabletBar(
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
                                        PaddingValues(top = if (wideRoot && !tabletHeader) 6.dp else 0.dp, bottom = 36.dp),
                                    ),
                                ) {
                                    item {
                                        Box(Modifier.padding(horizontal = ShelfGutter)) {
                                            val daily = DiscoverRecommendation(
                                                RecommendationSongs.Daily, dailySong, dailyArtwork, dailyLoading, dailyFailed, dateInfo,
                                            )
                                            val guess = DiscoverRecommendation(
                                                RecommendationSongs.Guess, guessSong, guessArtwork, guessLoading, guessFailed,
                                            )
                                            if (tabletHeader) {
                                                DiscoverTabletRecommendations(
                                                    daily = daily,
                                                    guess = guess,
                                                    guessSongs = guessSongs,
                                                    onOpen = ::openSongs,
                                                    onPlay = ::playSongs,
                                                    onPlayGuessSong = ::playGuessSong,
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
                                                    onShortcut = ::openShortcut,
                                                )
                                            }
                                        }
                                    }

                                    // 推荐精选歌单
                                    item {
                                        Column {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = ShelfGutter),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = "推荐精选歌单",
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = TextMain,
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .pageLink { onNavigateToTab(3) }
                                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                                ) {
                                                    Text("查看更多", fontSize = 12.sp, color = TextSub)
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
                                                visible = playlists.isEmpty() && playlistsLoading && !refreshing,
                                                skeleton = { DiscoverPlaylistRow(null, columns) {} },
                                            ) {
                                                if (playlists.isEmpty()) {
                                                    Box(Modifier.padding(horizontal = ShelfGutter)) {
                                                        ErrorState("暂未获取精选歌单", onRetry = refresh, retrying = refreshing)
                                                    }
                                                } else {
                                                    DiscoverPlaylistRow(playlists, columns) { openedPlaylist = it }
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
}
