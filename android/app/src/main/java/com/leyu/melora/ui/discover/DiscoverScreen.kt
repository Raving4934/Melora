package com.leyu.melora.ui.discover

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.leyu.melora.ui.common.collectionQueueId
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Leaderboard
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.FastScrollToTopEffect
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.OnlineSongsPage
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.PullRefreshContainer
import com.leyu.melora.ui.common.RecommendationSongs
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.playOnlinePlaylist
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.withRecommendationArtwork
import com.leyu.melora.ui.theme.MeloraAppearance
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
    primaryHeader: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    FastScrollToTopEffect(scrollToTopRequest, listState)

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
                            runCatchingCancellable { Recommender.discoverAudiobooks(refresh = force) }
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
                ChromeScaffold(
                    modifier = Modifier.fillMaxSize(),
                    expectedTopBarHeight = 64.dp,
                    topBar = primaryHeader,
                ) {
                    PullRefreshContainer(
                        enabled = pullEnabled,
                        refreshing = refreshing,
                        canPull = !listState.canScrollBackward,
                        onRefresh = refresh,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                        ) {
                            val window = LocalWindowInfo.current.containerSize
                            val expanded = with(LocalDensity.current) {
                                usesWideDiscoverLayout(maxWidth, window.width.toDp(), window.height.toDp())
                            }
                            val playlistCardWidth = if (expanded) {
                                (maxWidth - DiscoverPlaylistGap * (DISCOVER_PLAYLIST_COLUMNS - 1)) /
                                    DISCOVER_PLAYLIST_COLUMNS
                            } else DiscoverPlaylistCardWidth
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                                contentPadding = chromeContentPadding(PaddingValues(bottom = 36.dp)),
                            ) {
                                item {
                                    val scroll = if (expanded) Modifier else Modifier.horizontalScroll(rememberScrollState())
                                    Row(
                                        modifier = Modifier.fillMaxWidth().testTag("discover-top-cards")
                                            .then(scroll).padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(DISCOVER_TOP_HORIZONTAL_GAP_DP.dp),
                                    ) {
                                        val recommendation = if (expanded) Modifier.weight(1.2f)
                                            else Modifier.width(DISCOVER_TOP_PRIMARY_CARD_WIDTH_DP.dp)
                                        val shortcutStack = (if (expanded) Modifier.weight(1f)
                                            else Modifier.width(DISCOVER_TOP_STACK_WIDTH_DP.dp))
                                            .height(DISCOVER_TOP_CARD_HEIGHT_DP.dp)
                                        DailyRecommendCard(
                                            modifier = recommendation,
                                            day = dateInfo.day,
                                            month = dateInfo.month,
                                            subtitle = dailySong?.let { "${it.name} · ${it.singer}" }
                                                ?: if (dailyFailed) "加载失败，点开重试" else "暂无推荐，点开重试",
                                            loading = dailyLoading,
                                            artwork = dailyArtwork,
                                            queueId = RecommendationSongs.Daily.queueId,
                                            onPlay = { playSongs(RecommendationSongs.Daily) },
                                            onClick = { openSongs(RecommendationSongs.Daily) },
                                        )

                                        GuessYouLikeCard(
                                            modifier = recommendation,
                                            subtitle = guessSong?.let { "${it.name} · ${it.singer}" }
                                                ?: if (guessFailed) "加载失败，点开重试" else "暂无推荐，点开重试",
                                            loading = guessLoading,
                                            artwork = guessArtwork,
                                            queueId = RecommendationSongs.Guess.queueId,
                                            onPlay = { playSongs(RecommendationSongs.Guess) },
                                            onClick = { openSongs(RecommendationSongs.Guess) },
                                        )

                                        Column(
                                            modifier = shortcutStack,
                                            verticalArrangement = Arrangement.spacedBy(DISCOVER_TOP_STACK_GAP_DP.dp),
                                        ) {
                                            // 上卡：百万热播 (柔和珊瑚红 + 火焰浮印，真实播放量 ≥ 100 万的歌单页)
                                            WatermarkGradientCard(
                                                title = "百万热播",
                                                icon = Icons.Outlined.Whatshot,
                                                gradient = Brush.linearGradient(
                                                    listOf(Color(0xFFD86B68), Color(0xFFBC5352)),
                                                ),
                                                onClick = { millionDetail = Unit },
                                                modifier = Modifier.weight(1f),
                                            )

                                            // 下卡：新歌推荐 (柔和暖琥珀 + 音符浮水印)
                                            WatermarkGradientCard(
                                                title = "新歌推荐",
                                                icon = Icons.Outlined.MusicNote,
                                                gradient = Brush.linearGradient(
                                                    listOf(Color(0xFFA65E19), Color(0xFFD68D3E)),
                                                ),
                                                onClick = { openSongs(RecommendationSongs.New) },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }

                                        Column(
                                            modifier = shortcutStack,
                                            verticalArrangement = Arrangement.spacedBy(DISCOVER_TOP_STACK_GAP_DP.dp),
                                        ) {
                                            // 上卡：歌单广场 (柔和雾紫渐变 + 歌单浮水印)
                                            WatermarkGradientCard(
                                                title = "歌单广场",
                                                icon = Icons.AutoMirrored.Outlined.QueueMusic,
                                                gradient = Brush.linearGradient(
                                                    listOf(Color(0xFF9575B8), Color(0xFF77589C)),
                                                ),
                                                onClick = { onNavigateToTab(3) }, // 跳转歌单
                                                modifier = Modifier.weight(1f),
                                            )

                                            // 下卡：官方榜单 (柔和鼠尾草绿渐变 + 榜单浮水印)
                                            WatermarkGradientCard(
                                                title = "官方榜单",
                                                icon = Icons.Outlined.Leaderboard,
                                                gradient = Brush.linearGradient(
                                                    listOf(Color(0xFF4BA87A), Color(0xFF368B61)),
                                                ),
                                                onClick = { onNavigateToTab(1) }, // 跳转排行榜
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }

                                // 推荐精选歌单
                                item {
                                    Column {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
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
                                                    .clickable { onNavigateToTab(3) }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                            ) {
                                                Text("查看更多", fontSize = 12.sp, color = TextSub)
                                                Icon(
                                                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                                    contentDescription = null,
                                                    tint = TextSub,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }

                                        Spacer(Modifier.height(12.dp))

                                        // 宽屏六列已铺满，避免像素取整产生几像素的可滚动余量。
                                        val playlistScroll = if (expanded && playlists.size <= DISCOVER_PLAYLIST_COLUMNS) {
                                            Modifier
                                        } else Modifier.horizontalScroll(rememberScrollState())
                                        SkeletonCrossfade(
                                            visible = playlists.isEmpty() && playlistsLoading && !refreshing,
                                            skeleton = {
                                                Row(
                                                    modifier = if (expanded) Modifier.fillMaxWidth() else {
                                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                                    },
                                                    horizontalArrangement = Arrangement.spacedBy(DiscoverPlaylistGap),
                                                ) {
                                                    repeat(if (expanded) DISCOVER_PLAYLIST_COLUMNS else 3) {
                                                        SkeletonDiscoverPlaylistCard(playlistCardWidth)
                                                    }
                                                }
                                            },
                                        ) {
                                        if (playlists.isEmpty()) {
                                            ErrorState("暂未获取精选歌单", onRetry = refresh, retrying = refreshing)
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("discover-playlists")
                                                .then(playlistScroll),
                                            horizontalArrangement = Arrangement.spacedBy(DiscoverPlaylistGap),
                                        ) {
                                            playlists.forEach { pl ->
                                                Surface(
                                                    onClick = { openedPlaylist = pl },
                                                    shape = RoundedCornerShape(18.dp),
                                                    color = CardBg,
                                                    shadowElevation = 0.dp,
                                                    border = MeloraAppearance.cardBorder,
                                                    modifier = Modifier.width(playlistCardWidth),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .aspectRatio(1f)
                                                            .clip(RoundedCornerShape(18.dp)),
                                                    ) {
                                                        SongArtwork(pl.img, Modifier.fillMaxSize(), cornerRadius = 18)

                                                        // 底部渐变遮罩：保证白色文字可读
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .fillMaxHeight(0.68f)
                                                                .align(Alignment.BottomCenter)
                                                                .background(
                                                                    Brush.verticalGradient(
                                                                        0f to Color.Transparent,
                                                                        0.42f to Color.Black.copy(alpha = 0.42f),
                                                                        0.76f to Color.Black.copy(alpha = 0.76f),
                                                                        1f to Color.Black.copy(alpha = 0.88f),
                                                                    ),
                                                                ),
                                                        )

                                                        // 播放量角标
                                                        Surface(
                                                            shape = RoundedCornerShape(bottomStart = 8.dp),
                                                            color = Color.Black.copy(alpha = 0.45f),
                                                            modifier = Modifier.align(Alignment.TopEnd),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                Icon(
                                                                    Icons.Outlined.Headphones,
                                                                    contentDescription = null,
                                                                    tint = Color.White,
                                                                    modifier = Modifier.size(10.dp),
                                                                )
                                                                Spacer(Modifier.width(3.dp))
                                                                Text(
                                                                    text = pl.playCountLabel.ifBlank { "—" },
                                                                    fontSize = 9.sp,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    color = Color.White,
                                                                )
                                                            }
                                                        }

                                                        // 播放钮：直放歌单（与歌单页卡片一致，播放态跟随）
                                                        Box(
                                                            modifier = Modifier
                                                                .padding(6.dp)
                                                                .align(Alignment.BottomEnd),
                                                        ) {
                                                            CardPlayButton(
                                                                queueId = collectionQueueId(pl.source, pl.id, pl.isBookAlbum),
                                                                onPlay = { playOnlinePlaylist(context, pl) },
                                                                size = 26.dp,
                                                                iconSize = 16.dp,
                                                                background = Color.Black.copy(alpha = 0.45f),
                                                            )
                                                        }

                                                        // 歌单名叠在封面底部
                                                        Text(
                                                            text = pl.name,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = Color.White,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                            lineHeight = 16.sp,
                                                            modifier = Modifier
                                                                .align(Alignment.BottomStart)
                                                                .fillMaxWidth()
                                                                .padding(start = 8.dp, end = 36.dp, bottom = 8.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        }
                                    }
                                }

                                // --- 3. 畅销听书专区 (一体化白卡) ---
                                item {
                                    Column {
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
                                                    .clickable { onNavigateToTab(4) }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                            ) {
                                                Text("听书广场", fontSize = 12.sp, color = TextSub)
                                                Icon(
                                                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                                    contentDescription = null,
                                                    tint = TextSub,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }

                                        Spacer(Modifier.height(12.dp))

                                        Surface(
                                            shape = RoundedCornerShape(20.dp),
                                            color = CardBg,
                                            shadowElevation = 0.dp,
                                            border = MeloraAppearance.cardBorder,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            SkeletonCrossfade(
                                                visible = audiobooks.isEmpty() && audiobooksLoading && !refreshing,
                                                skeleton = {
                                                    Column {
                                                        repeat(6) { index ->
                                                            Row(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                ShimmerBox(Modifier.size(48.dp), cornerRadius = 8.dp)
                                                                Column(
                                                                    modifier = Modifier
                                                                        .weight(1f)
                                                                        .padding(horizontal = 12.dp),
                                                                ) {
                                                                    ShimmerBox(Modifier.fillMaxWidth(0.52f).height(13.dp), cornerRadius = 6.dp)
                                                                    Spacer(Modifier.height(7.dp))
                                                                    ShimmerBox(Modifier.fillMaxWidth(0.34f).height(11.dp), cornerRadius = 5.dp)
                                                                }
                                                                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                                                    ShimmerBox(Modifier.size(18.dp), cornerRadius = 9.dp)
                                                                }
                                                            }
                                                            if (index < 5) {
                                                                HorizontalDivider(
                                                                    color = DividerSoft,
                                                                    thickness = 0.6.dp,
                                                                    modifier = Modifier.padding(horizontal = 14.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                },
                                            ) {
                                            Column {
                                                if (visibleBooks.isEmpty()) {
                                                    ErrorState("暂未获取听书推荐", onRetry = refresh, retrying = refreshing)
                                                }
                                                visibleBooks.forEachIndexed { index, book ->
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clickable { openedPlaylist = book }
                                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        SongArtwork(book.img, Modifier.size(48.dp), cornerRadius = 8)
                                                        Column(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .padding(horizontal = 12.dp),
                                                        ) {
                                                            Text(
                                                                text = book.name,
                                                                fontSize = 14.sp,
                                                                fontWeight = FontWeight.Medium,
                                                                color = TextMain,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Text(
                                                                text = listOfNotNull(
                                                                    book.author.takeIf { it.isNotBlank() },
                                                                    book.total.takeIf { it > 0 }?.let { "$it 集" },
                                                                ).joinToString(" · ").ifBlank { "有声专辑" },
                                                                fontSize = 12.sp,
                                                                color = TextSub,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.padding(top = 2.dp),
                                                            )
                                                        }
                                                        CardPlayButton(
                                                            queueId = collectionQueueId(book.source, book.id, isBook = true),
                                                            onPlay = { playOnlinePlaylist(context, book) },
                                                            size = 32.dp,
                                                            iconSize = 18.dp,
                                                            background = Color.Transparent,
                                                            tint = BrandBlue,
                                                        )
                                                    }
                                                    if (index < visibleBooks.lastIndex) {
                                                        HorizontalDivider(
                                                            color = DividerSoft,
                                                            thickness = 0.6.dp,
                                                            modifier = Modifier.padding(horizontal = 14.dp),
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
        }
    }
}
