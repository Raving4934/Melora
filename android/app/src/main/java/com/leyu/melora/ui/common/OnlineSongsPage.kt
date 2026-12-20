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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.ui.theme.MeloraAppearance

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

    suspend fun load(context: Context, refresh: Boolean = false): List<OnlineSong> = when (this) {
        Daily -> Recommender.daily(context, refresh)
        Guess -> Recommender.guess(context, refresh)
        New -> Recommender.newSongs(context, refresh)
    }

    fun container() = UserLibrary.PlayContainer(kind, queueId, title, null, "kw", queueId)
}

internal fun UserLibrary.PlayContainer.withRecommendationArtwork(songs: List<OnlineSong>): UserLibrary.PlayContainer {
    val first = songs.firstOrNull() ?: return this
    return copy(img = CoverLoader.cachedUrl(first) ?: first.img ?: img)
}

/**
 * 固定推荐歌曲页（每日推荐/猜你喜欢/新歌推荐）：
 * - 打开时使用入口提供的同一批歌曲，缺少数据才向推荐器加载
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
    fetchSongs: suspend () -> List<OnlineSong>,
) {
    val context = LocalContext.current
    val listState = key(queueId) { rememberLazyListState() }
    val scrollToTop = rememberFastScrollToTop(listState)
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
    // 系统返回键先退出本页回到列表，而不是退出应用
    BackHandler(onBack = onBack)

    var songs by remember(queueId) { mutableStateOf(initialSongs) }
    var loading by remember(queueId) { mutableStateOf(songs.isEmpty()) }
    var error by remember(queueId) { mutableStateOf<String?>(null) }
    var retryKey by remember(queueId) { mutableIntStateOf(0) }
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }

    LaunchedEffect(queueId, retryKey) {
        if (songs.isNotEmpty()) return@LaunchedEffect
        loading = true
        error = null
        runCatchingCancellable { fetchSongs() }
            .onSuccess { songs = it }
            .onFailure { error = it.message ?: "加载失败" }
        loading = false
    }

    val snapshot = songs
    val sourceUids = remember(snapshot) { snapshot.map(OnlineSong::audioUid) }
    val playAll: () -> Unit = {
        PlaybackController.playQueue(
            context, snapshot.toUiTracks(), 0, queueId,
            container?.withRecommendationArtwork(snapshot),
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = usesWideCollectionDetail(maxWidth, maxHeight, LocalDensity.current.fontScale)
        val stage = if (expanded) {
            Modifier.widthIn(max = CollectionDetailMaxWidth).fillMaxWidth()
                .padding(horizontal = CollectionDetailSidePadding)
        } else {
            Modifier.fillMaxWidth()
        }
        val detailSource = rememberHazeState()
        ChromeScaffold(
            contentSource = if (expanded) detailSource else null,
            expectedTopBarHeight = if (expanded) 0.dp else 64.dp,
            topBar = {
                if (!expanded) Box(Modifier.fillMaxWidth().background(chromeHeaderColor()), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = stage.height(64.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", tint = TextMain)
                        }
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextMain,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(subtitle, fontSize = 11.sp, color = TextMuted, maxLines = 1)
                        }
                        if (snapshot.isNotEmpty()) {
                            PlayAllPill(onClick = playAll, modifier = Modifier.padding(end = 8.dp))
                        }
                    }
                }
            },
        ) {
            val panel = if (expanded) Modifier.background(MeloraAppearance.card) else Modifier
            val panelEnd = if (expanded) {
                Modifier.clip(RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)).then(panel)
            } else Modifier
            CollectionTrackList(
                title = title,
                source = detailSource,
                onPlay = playAll.takeIf { snapshot.isNotEmpty() },
                state = listState,
                wide = expanded,
                count = snapshot.size.takeIf { it > 0 }?.let { "$it 首" }.orEmpty(),
                onBack = onBack,
                onScrollToTop = scrollToTop,
                modifier = stage.align(Alignment.TopCenter).fillMaxHeight(),
                banner = {
                    CollectionDetailBanner(
                        image = container?.img ?: snapshot.firstOrNull()?.let(CoverLoader::cachedUrl),
                        title = title,
                        section = "发现",
                        contextLine = subtitle,
                        summary = snapshot.size.takeIf { it > 0 }?.let { "$it 首歌曲" }.orEmpty(),
                        description = "",
                        onBack = onBack,
                        modifier = Modifier.padding(top = 12.dp, bottom = 18.dp).testTag("recommendation-detail-banner"),
                    ) {
                        PlayAllPill(onClick = playAll, enabled = snapshot.isNotEmpty(), filled = true)
                    }
                },
            ) {
                when {
                    loading -> item(key = "loading") { SkeletonSongList(modifier = panelEnd) }
                    error != null -> item(key = "error") {
                        ErrorState(checkNotNull(error), modifier = panelEnd, onRetry = { retryKey++ })
                    }
                    snapshot.isEmpty() -> item(key = "empty") {
                        EmptyState(
                            "暂无歌曲",
                            panelEnd.then(if (expanded) Modifier else Modifier.fillParentMaxHeight()),
                        )
                    }
                    else -> itemsIndexed(snapshot, key = { _, song -> song.uid }) { index, song ->
                        Box(Modifier.then(if (index == snapshot.lastIndex) panelEnd else panel)) {
                            OnlineSongRow(
                                song = song,
                                showAlbum = true,
                                isFavorite = song.uid in favoriteUids,
                                onMore = { moreSong = song },
                                onClick = {
                                    PlaybackController.playFromCollection(
                                        context,
                                        selected = UiTrack.fromOnline(song),
                                        startIndex = index,
                                        queueId = queueId,
                                        container = container?.withRecommendationArtwork(snapshot),
                                        sourceUids = sourceUids,
                                        sourceMayGrow = false,
                                    ) { trackIndex -> UiTrack.fromOnline(snapshot[trackIndex]) }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}
