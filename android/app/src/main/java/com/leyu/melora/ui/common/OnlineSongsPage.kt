package com.leyu.melora.ui.common

import dev.chrisbanes.haze.rememberHazeState
import android.content.Context
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.MusicTaste
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal enum class RecommendationSongs(val kind: String, val title: String, val subtitle: String) {
    Daily("daily", "每日推荐", "按你的收藏口味每日精选"),
    Guess("guess", "猜你喜欢", "根据你最近听过的音乐推荐"),
    New("new", "新歌推荐", "近期新歌精选 30 首");

    val queueId: String get() = "discover.$kind"

    fun peek(): List<OnlineSong> = when (this) {
        Daily -> Recommender.peekDaily()
        Guess -> Recommender.peekGuess()
        New -> Recommender.peekNewSongs()
    }.orEmpty()

    suspend fun load(
        context: Context,
        refresh: Boolean = false,
        onCached: (List<OnlineSong>) -> Unit = {},
    ): List<OnlineSong> = when (this) {
        Daily -> Recommender.daily(context, refresh, onCached)
        Guess -> Recommender.guess(context, refresh, onCached)
        New -> Recommender.newSongs(context, refresh, onCached)
    }

    fun container() = UserLibrary.PlayContainer(kind, queueId, title, null, "kw", queueId)
}

internal fun UserLibrary.PlayContainer.withRecommendationArtwork(songs: List<OnlineSong>): UserLibrary.PlayContainer {
    val first = songs.firstOrNull() ?: return this
    return copy(img = CoverLoader.cachedUrl(first) ?: img)
}

/**
 * 推荐歌曲页。固定推荐使用入口提供的同批歌曲，私人漫游可跟随活动播放队列。
 * - 推荐域返回完整列表，不以满30首推断分页，不追加榜单数据
 * - 播放全部/点歌均带 queueId，卡片播放按钮据此跟随播放状态
 */
@Composable
fun OnlineSongsPage(
    title: String,
    subtitle: String,
    queueId: String,
    onBack: () -> Unit,
    container: UserLibrary.PlayContainer? = null,
    initialSongs: List<OnlineSong> = emptyList(),
    emptyMessage: String? = null,
    fetchSongs: suspend () -> List<OnlineSong>,
) {
    val context = LocalContext.current
    val roam = queueId == Recommender.ROAM_QUEUE_ID
    val roamQueue = if (roam) rememberRoamSongs() else emptyList()
    val queuePlayback = if (roam) rememberQueuePlayback(queueId) else null
    val listState = key(queueId) { rememberLazyListState() }
    val scrollToTop = rememberFastScrollToTop(listState)
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
    // 系统返回键先退出本页回到列表，而不是退出应用
    BackHandler(onBack = onBack)

    var songs by remember(queueId) { mutableStateOf(initialSongs.ifEmpty { roamQueue }) }
    var loading by remember(queueId) { mutableStateOf(songs.isEmpty()) }
    var error by remember(queueId) { mutableStateOf<String?>(null) }
    var retryKey by remember(queueId) { mutableIntStateOf(0) }
    var moreSong by remember(queueId) { mutableStateOf<OnlineSong?>(null) }
    val loadError = if (emptyMessage == null) "加载失败" else stringResource(R.string.recommendation_load_failed)

    LaunchedEffect(queueId, retryKey) {
        if (songs.isNotEmpty() || roamQueue.isNotEmpty()) return@LaunchedEffect
        loading = true
        error = null
        runCatchingCancellable { fetchSongs() }
            .onSuccess { songs = it }
            .onFailure { error = it.catalogMessage(loadError) }
        loading = false
    }

    val snapshot = roamQueue.ifEmpty { songs }
    val sourceUids = remember(snapshot) { snapshot.map(OnlineSong::audioUid) }
    val playAll: () -> Unit = {
        if (roam && PlaybackController.state.value.queueId == queueId) {
            PlaybackController.toggle()
        } else {
            PlaybackController.playQueue(
                context, snapshot.toUiTracks(), 0, queueId,
                container?.withRecommendationArtwork(snapshot),
            )
        }
    }
    val playLabel = stringResource(when {
        queuePlayback?.playing == true -> R.string.recommendation_roam_pause
        queuePlayback?.active == true -> R.string.recommendation_roam_resume
        roam -> R.string.recommendation_roam_start
        else -> R.string.recommendation_play_all
    })
    val pause = queuePlayback?.playing == true
    val canPlay = snapshot.isNotEmpty() && queuePlayback?.loading != true
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = usesWideCollectionDetail(maxWidth, maxHeight, LocalDensity.current.fontScale)
        val stage = if (expanded) {
            Modifier.widthIn(max = CollectionDetailMaxWidth).fillMaxWidth()
                .padding(horizontal = CollectionDetailSidePadding)
        } else {
            Modifier.fillMaxWidth()
        }
        val detailSource = rememberHazeState()
        if (snapshot.isNotEmpty() && queueId.tracksRecommendationExposure()) {
            RecommendationExposure(listState, snapshot, expanded, enabled = moreSong == null)
        }
        val count = if (snapshot.isEmpty()) "" else {
            pluralStringResource(R.plurals.playlist_song_count, snapshot.size, snapshot.size)
        }
        ChromeScaffold(
            contentSource = if (expanded) detailSource else null,
            expectedTopBarHeight = if (expanded) 0.dp else chromeTitleHeight(),
            topBar = {
                if (!expanded) Box(Modifier.fillMaxWidth().background(chromeHeaderColor()), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = stage.height(chromeTitleHeight()).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChromeBackButton(onBack)
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ChromeTitle(title, fontWeight = FontWeight.SemiBold)
                            Text(subtitle, fontSize = 11.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (snapshot.isNotEmpty() || emptyMessage != null) {
                            PlayAllPill(
                                onClick = playAll, enabled = canPlay, label = playLabel, pause = pause,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                        }
                    }
                }
            },
        ) {
            CollectionTrackList(
                overscrollEffect = rememberListEdgeEffect(enabled = snapshot.isNotEmpty()),
                title = title,
                source = detailSource,
                onPlay = playAll.takeIf { canPlay },
                state = listState,
                wide = expanded,
                loading = loading && snapshot.isEmpty(),
                count = count,
                playLabel = playLabel,
                playPause = pause,
                onBack = onBack,
                onScrollToTop = scrollToTop,
                modifier = stage.align(Alignment.TopCenter).fillMaxHeight(),
                banner = {
                    CollectionDetailBanner(
                        image = container?.img ?: snapshot.firstOrNull()?.let(CoverLoader::cachedUrl),
                        title = title,
                        section = stringResource(R.string.recommendation_section),
                        contextLine = subtitle,
                        summary = count,
                        description = "",
                        onBack = onBack,
                        modifier = Modifier.testTag("recommendation-detail-banner"),
                    ) {
                        PlayAllPill(
                            onClick = playAll, enabled = canPlay, filled = true,
                            label = playLabel, pause = pause,
                        )
                    }
                },
            ) {
                when {
                    error != null && snapshot.isEmpty() -> item(key = "error") {
                        ErrorState(checkNotNull(error), onRetry = { retryKey++ })
                    }
                    snapshot.isEmpty() -> item(key = "empty") {
                        if (emptyMessage != null) {
                            ErrorState(emptyMessage, onRetry = { retryKey++ })
                        } else {
                            EmptyState("暂无歌曲", if (expanded) Modifier else Modifier.fillParentMaxHeight())
                        }
                    }
                    else -> itemsIndexed(snapshot, key = { _, song -> song.audioUid }) { index, song ->
                        OnlineSongRow(
                            song = song,
                            showAlbum = true,
                            isFavorite = song.audioUid in favoriteUids,
                            onMore = { moreSong = song },
                            onClick = {
                                PlaybackController.playFromCollection(
                                    context,
                                    selected = UiTrack.fromOnline(song),
                                    startIndex = index,
                                    queueId = queueId,
                                    container = container?.withRecommendationArtwork(snapshot),
                                    sourceUids = sourceUids,
                                    sourceMayGrow = roam,
                                ) { trackIndex -> UiTrack.fromOnline(snapshot[trackIndex]) }
                            },
                        )
                    }
                }
            }
        }
    }

    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}

@Composable
private fun rememberRoamSongs(): List<OnlineSong> {
    val queue = remember {
        PlaybackController.state
            .map { state -> state.queue.takeIf { state.queueId == Recommender.ROAM_QUEUE_ID }.orEmpty() }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = PlaybackController.state.value.let { state ->
        state.queue.takeIf { state.queueId == Recommender.ROAM_QUEUE_ID }.orEmpty()
    }).value
    return remember(queue) {
        queue.mapNotNull { OnlineSong.from(it.raw) }.filterNot(OnlineSong::isBookChapter).distinctBy(OnlineSong::audioUid)
    }
}

internal fun String.tracksRecommendationExposure(): Boolean =
    this == RecommendationSongs.Daily.queueId || this == RecommendationSongs.Guess.queueId ||
        this == Recommender.ROAM_QUEUE_ID || startsWith(SIMILAR_SONGS_QUEUE_PREFIX)

@Composable
internal fun RecommendationExposure(
    listState: LazyListState,
    songs: List<OnlineSong>,
    wide: Boolean,
    enabled: Boolean = true,
    onShown: (List<OnlineSong>) -> Unit = MusicTaste::shown,
) {
    val active = enabled && LocalPageActive.current && LocalWindowInfo.current.isWindowFocused
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pinnedHeight = with(LocalDensity.current) { CollectionPinnedControlsHeight.roundToPx() }
    val seen = remember(listState) { hashSetOf<String>() }
    LaunchedEffect(active, lifecycle, pinnedHeight, listState, songs, wide) {
        if (!active) return@LaunchedEffect
        val byUid = songs.associateBy(OnlineSong::audioUid)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val layout = listState.layoutInfo
                val top = if (wide && listState.firstVisibleItemIndex > 0) pinnedHeight else 0
                layout.visibleItemsInfo.mapNotNull { row ->
                    val visible = minOf(row.offset + row.size, layout.viewportEndOffset) - maxOf(row.offset, top)
                    (row.key as? String)?.let(byUid::get)
                        ?.takeIf { row.size > 0 && visible >= row.size - row.size / 4 }
                }
            }.collectLatest { visible ->
                if (visible.isNotEmpty()) {
                    delay(400)
                    val newlyShown = visible.filter { seen.add(it.audioUid) }
                    if (newlyShown.isNotEmpty()) onShown(newlyShown)
                }
            }
        }
    }
}
