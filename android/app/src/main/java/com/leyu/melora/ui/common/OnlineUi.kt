package com.leyu.melora.ui.common

import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.currentWindowLayout
import androidx.lifecycle.viewmodel.compose.viewModel
import com.leyu.melora.ui.local.LocalMetadataEditor
import com.leyu.melora.ui.local.MetadataEditorModel
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.painter.Painter
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.network.HttpException
import coil3.request.CachePolicy
import com.leyu.melora.R
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.CoverRefresh
import com.leyu.melora.playback.sdk.supportsCoverRefresh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.leyu.melora.playback.Downloader
import com.leyu.melora.playback.bookAlbumProgressPercent
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.BookResumePoint
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.AudioCacheStore
import com.leyu.melora.playback.AudioQualityBadge
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.CachedSongIndex
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.OnlinePlaylist
import org.json.JSONObject
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.leyu.melora.ui.theme.SheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.currentMeloraSheetPalette

val CanvasBackground: Color get() = MeloraAppearance.canvas
val CardWhite: Color get() = MeloraAppearance.card
val TextMain: Color get() = MeloraAppearance.textMain
val TextSub: Color get() = MeloraAppearance.textSub
val TextMuted: Color get() = MeloraAppearance.textMuted
val BrandBlue: Color get() = MeloraAppearance.brand
val DividerSoft: Color get() = MeloraAppearance.divider
val AccentRed: Color get() = MeloraAppearance.accent

fun List<OnlineSong>.toUiTracks(): List<UiTrack> = map(UiTrack::fromOnline)

/** Coil 可加载的 scheme：http(s)、file、content、android.resource。 */
internal fun isLoadableArtworkUri(url: String): Boolean {
    val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase()
    return scheme == "http" || scheme == "https" ||
        scheme == "file" || scheme == "content" ||
        scheme == "android.resource"
}

/** 目录缩略图按行或卡片的尺寸加载，缺少地址时按内容类型占位。 */
@Composable
fun SongArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 10,
    crossfade: Boolean = true,
    kind: CoverKind = CoverKind.Song,
    onSuccess: (MemoryCache.Key?) -> Unit = {},
    onError: () -> Unit = {},
) {
    val missing = if (kind != CoverKind.Song) remember(url, kind) { mutableStateOf(false) } else null
    if (url.isNullOrBlank() || !isLoadableArtworkUri(url) || missing?.value == true) {
        val shape = if (cornerRadius >= 500) CircleShape else RoundedCornerShape(cornerRadius.dp)
        Box(
            modifier.clip(shape)
                .background(Brush.linearGradient(listOf(Color(0xFF242730), Color(0xFF14161B))))
                .border(0.8.dp, Color.White.copy(alpha = 0.06f), shape),
            contentAlignment = Alignment.Center,
        ) {
            val fallback = when (kind) {
                CoverKind.Song -> DuotoneIcons.Song
                CoverKind.Book -> DuotoneIcons.Headphones
                CoverKind.Playlist -> DuotoneIcons.Playlist
                CoverKind.Board -> DuotoneIcons.Chart
            }
            Icon(fallback, null, Modifier.fillMaxSize(0.28f), tint = Color.White.copy(alpha = 0.40f))
        }
        return
    }
    val shape = RoundedCornerShape(cornerRadius.dp)
    val borderModifier = if (cornerRadius > 0) {
        Modifier.border(
            0.5.dp,
            if (currentMeloraSheetPalette().isDark) Color(0x14FFFFFF) else Color(0x0F000000),
            shape,
        )
    } else {
        Modifier
    }
    CoverImage(url, kind, modifier.clip(shape).then(borderModifier), crossfade = crossfade, onSuccess = onSuccess) {
        missing?.value = true
        onError()
    }
}

private class CoverRequestState(val scope: CoroutineScope) {
    var replaced by mutableStateOf(false)
    var previous by mutableStateOf<Painter?>(null)
    var attempt by mutableIntStateOf(0)
        private set

    fun retry(error: Throwable): Boolean {
        if (error !is Exception || error is CancellationException) return false
        val wait = artworkRetryDelayMs(attempt) ?: return false
        if (error is HttpException && error.response.code != 408 && error.response.code !in 500..599) return false
        val next = attempt + 1
        scope.launch {
            delay(wait)
            attempt = next
        }
        return true
    }
}

/** 第一次命中仍直接绘制。后台已验证替换时，旧图留到新图解码后再释放。 */
@Composable
internal fun CoverImage(
    url: String,
    kind: CoverKind,
    modifier: Modifier,
    contentDescription: String? = null,
    crossfade: Boolean = false,
    placeholderKey: MemoryCache.Key? = null,
    onSuccess: (MemoryCache.Key?) -> Unit = {},
    onError: () -> Unit = {},
) = key(url, kind) {
    val context = LocalContext.current
    // 本地缩略图无需网络复查，也不需要为列表中的每一行保留替换状态和协程。
    val refresh = if (supportsCoverRefresh(url)) {
        val scope = rememberCoroutineScope()
        remember(scope) { CoverRequestState(scope) }
    } else null
    val attempt = if (refresh == null || refresh.replaced) 0 else refresh.attempt
    // 首次响应可能在解码失败前已经写盘。补图跳过坏的磁盘副本，仍复用内存并回写同一缓存键。
    val retry = attempt > 0
    val model = remember(context, crossfade, placeholderKey, retry) {
        if (crossfade && placeholderKey == null && !retry) url else ImageRequest.Builder(context).data(url)
            .placeholderMemoryCacheKey(placeholderKey).apply {
                if (!crossfade) crossfade(false)
                if (retry) diskCachePolicy(CachePolicy.WRITE_ONLY)
            }.build()
    }
    key(refresh?.replaced, attempt) {
        AsyncImage(
            model = model,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
            placeholder = refresh?.previous,
            error = refresh?.previous,
            onSuccess = { state ->
                onSuccess(state.result.memoryCacheKey)
                refresh?.previous = null
                if (refresh != null && !refresh.replaced) refresh.scope.launch {
                    if (CoverRefresh.shared.refreshIfStale(SingletonImageLoader.get(context), state.result, kind)) {
                        refresh.previous = state.painter
                        refresh.replaced = true
                    }
                }
            },
            onError = { state ->
                // 单曲已有独立的封面地址恢复逻辑。目录卡片仅在首次无图时补取，复查失败仍保留旧图。
                if (refresh?.previous != null) return@AsyncImage
                if (kind != CoverKind.Song && refresh?.retry(state.result.throwable) == true) return@AsyncImage
                onError()
            },
        )
    }
}

/** 首次请求失败后仅补两次，避免坏链接无限请求。 */
internal fun artworkRetryDelayMs(attempt: Int): Long? = when (attempt) {
    0 -> 600L
    1 -> 1_800L
    else -> null
}

internal fun preferredLocalArtwork(indexedCover: String?, playbackCover: String?): String? =
    indexedCover?.takeIf { it.isNotBlank() } ?: playbackCover?.takeIf { it.isNotBlank() }

@Composable
internal fun rememberLocalSongArtwork(song: LocalSong?, playbackCover: String?): String? {
    if (song == null) return playbackCover
    return preferredLocalArtwork(rememberLocalThumbnail(song)?.url, playbackCover)
}

// null 表示还在查缩略图，LocalThumbnail(null) 表示确认缺图，叠图需区分两者。
internal data class LocalThumbnail(val url: String?)

@Composable
internal fun rememberLocalThumbnail(song: LocalSong): LocalThumbnail? {
    val context = LocalContext.current
    // 同一首歌复查期间保留已读到的封面；换文件后从新曲目的索引开始。
    return key(song.id, song.uri) {
        val initial = remember(song.coverUri) {
            song.coverUri?.takeUnless { it.isBlank() || it.startsWith("file:") }?.let(::LocalThumbnail)
        }
        produceState(initial, song.coverUri, song.modifiedAt, song.sizeBytes, song.tagEditId) {
            value = initial ?: LocalThumbnail(withContext(Dispatchers.IO) { LocalTagReader.listCoverUri(context, song) })
        }.value
    }
}

/** 仅订阅当前歌曲的封面状态，避免一张图片回填导致整屏歌曲行重组。 */
@Composable
fun rememberOnlineSongCover(song: OnlineSong?, enabled: Boolean): String? {
    if (song == null || !enabled) return null
    val context = LocalContext.current
    return key(song.audioUid, song.img) {
        val cover by remember(context) { CoverLoader.observe(context, song) }
            .collectAsStateWithLifecycle(initialValue = CoverLoader.cachedUrl(song))
        cover
    }
}

/** 只保存已播卡片的顺序和 Coil 键，不额外持有位图，缓存清理和内存回收仍由 Coil 管理。 */
internal data class RecentCoverSnapshot(
    val history: List<String>,
    val keys: Map<String, MemoryCache.Key>,
    val resolved: Map<String, String>,
)

/** 跨页面列表只订阅一份公共状态；State 的读取留在消费行，不让播放进度广播重组。 */
internal class SongListState(
    val localSongs: State<List<LocalSong>>,
    val showCovers: State<Boolean>,
    val currentTrack: State<UiTrack?>,
    val advancing: State<Boolean> = mutableStateOf(false),
    val favorites: State<Set<String>> = mutableStateOf(emptySet()),
    val editor: MetadataEditorModel = MetadataEditorModel(),
    val cachedSongs: State<Map<String, CachedSongIndex.Entry>> = mutableStateOf(emptyMap()),
    val savedSongs: State<Map<String, AudioSpecification?>> = mutableStateOf(emptyMap()),
) {
    var recentCovers: RecentCoverSnapshot? = null

    // 列表项会在滚出屏幕或分屏重排时卸载，权限回调和歌单选择由列表宿主持有。
    var playlistTarget by mutableStateOf<OnlineSong?>(null)
    var downloadTarget by mutableStateOf<Pair<OnlineSong, LocalSong?>?>(null)
}

internal val LocalSongListState = staticCompositionLocalOf<SongListState> {
    error("SongListStateProvider is required")
}

@Composable
internal fun SongListStateProvider(content: @Composable () -> Unit) {
    val songs = LocalMediaStore.songs.collectAsStateWithLifecycle()
    val covers = MeloraSettings.showSongCovers.collectAsStateWithLifecycle()
    val (initialTrack, initiallyAdvancing) = remember {
        PlaybackController.state.value.let { it.current to it.positionAdvancing }
    }
    val currentTrack = remember {
        PlaybackController.state.map { it.current }.distinctUntilChanged { old, new ->
            old?.audioUid == new?.audioUid && old?.artwork == new?.artwork
        }
    }.collectAsStateWithLifecycle(initialValue = initialTrack)
    val advancing = remember { PlaybackController.state.map { it.positionAdvancing }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = initiallyAdvancing)
    val favorites = UserLibrary.favoriteUids.collectAsStateWithLifecycle()
    val cached = AudioCacheStore.cachedSongs.collectAsStateWithLifecycle()
    val downloads = DownloadCenter.records.collectAsStateWithLifecycle()
    val saved = remember(downloads) {
        derivedStateOf(structuralEqualityPolicy()) {
            downloads.value.asSequence().filter { it.hasSavedAddress }.associate { it.id to it.audioSpec }
        }
    }
    val editor: MetadataEditorModel = viewModel()
    val state = remember(songs, covers, currentTrack, advancing, favorites, editor, cached, saved) {
        SongListState(songs, covers, currentTrack, advancing, favorites, editor, cached, saved)
    }
    CompositionLocalProvider(LocalSongListState provides state) {
        content()
        SongActionHost(state)
    }
}

@Composable
internal fun isWideSongListWindow(): Boolean = currentWindowLayout() != WindowLayout.Compact

@Composable
private fun SongActionHost(state: SongListState) {
    state.editor.song?.let { LocalMetadataEditor(it, state.editor) }
    state.playlistTarget?.let { song -> AddToPlaylistSheet(song) { state.playlistTarget = null } }
    val (song, local) = state.downloadTarget ?: return
    val context = LocalContext.current
    val permission = when {
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> Manifest.permission.WRITE_EXTERNAL_STORAGE
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> Manifest.permission.POST_NOTIFICATIONS
        else -> null
    }
    fun start(granted: Boolean) {
        state.downloadTarget = null
        when {
            !granted && permission == Manifest.permission.WRITE_EXTERNAL_STORAGE ->
                PlaybackController.postMessage(context, "未获得存储权限，无法下载")
            local != null && !song.isBookChapter -> Downloader.upgrade(context, song, local)
            else -> {
                PlaybackController.postMessage(context, "开始下载：${song.name}")
                Downloader.enqueue(context, song)
            }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), ::start)
    LaunchedEffect(song) {
        if (permission != null && ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
            launcher.launch(permission)
        } else start(true)
    }
}

private data class SongStorageBadge(val label: String, val quality: AudioQualityBadge?)

/** 通用在线歌曲行。 */
@Composable
fun OnlineSongRow(
    song: OnlineSong,
    showAlbum: Boolean = false,
    subtitlePrefix: String? = null,
    isFavorite: Boolean = false,
    // 传 null（默认）时自动读取当前播放曲目，所有列表统一获得正在播放强调色
    isCurrent: Boolean? = null,
    onMore: (() -> Unit)? = null,
    onClick: () -> Unit,
    // 批量选择模式：右侧 ⋯ 平滑切换为圆形勾选框（行点击由调用方改为切换选中）
    selectionMode: Boolean = false,
    selected: Boolean = false,
    platformDotColor: Color? = null,
    leadingIndex: Int? = null,
    ranked: Boolean = false,
    highlightContainer: Boolean = false,
    inCard: Boolean = false,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    beforeMore: (@Composable () -> Unit)? = null,
    libraryRow: Boolean = false,
    compactActions: Boolean = false,
) {
    val shared = LocalSongListState.current
    val showCovers by shared.showCovers
    val localSongs by shared.localSongs
    val matchedLocal = remember(song, localSongs) {
        LocalMediaStore.matchSong(song)
    }
    val storage by remember(shared, song, matchedLocal) {
        val uid = song.audioUid
        derivedStateOf(structuralEqualityPolicy()) {
            val saved = shared.savedSongs.value
            val spec = saved[uid]
            when {
                song.source == LocalSong.SOURCE ->
                    SongStorageBadge("本地", if (matchedLocal != null) matchedLocal.qualityBadge else song.bestQualityBadge)
                song.isBookChapter -> null
                matchedLocal != null && (uid !in saved || spec != null && LocalMediaStore.isHigherQuality(matchedLocal, spec)) ->
                    SongStorageBadge("本地", matchedLocal.qualityBadge)
                uid in saved -> SongStorageBadge("本地", spec?.qualityBadge)
                else -> shared.cachedSongs.value[uid]?.let { SongStorageBadge("缓存", it.quality) }
            }
        }
    }
    // 文件音质未知时只标来源，不用在线目录的最高档位冒充实测结果。
    val qualityBadge = if (storage == null) remember(song) { song.bestQualityBadge } else storage?.quality
    val chapter = song.isBookChapter && leadingIndex != null
    val showArt = showCovers && !chapter
    val artwork = if (showArt && song.source == LocalSong.SOURCE && matchedLocal != null) {
        rememberLocalSongArtwork(matchedLocal, null)
    } else rememberOnlineSongCover(song, enabled = showArt)
    val highlighted = isCurrent ?: isCurrentListSong(song)
    val rowBg = if (highlightContainer && highlighted) {
        BrandBlue.copy(alpha = if (com.leyu.melora.ui.theme.MeloraAppearance.isDark) 0.16f else 0.08f)
    } else {
        Color.Transparent
    }
    val roundedRow = !libraryRow && !inCard && (highlightContainer || isWideSongListWindow())
    val rowModifier = if (roundedRow) {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 2.5.dp, top = 8.dp, bottom = 8.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(onClick = onClick)
            .then(if (libraryRow) Modifier.heightIn(min = 72.dp) else Modifier)
            .padding(start = if (libraryRow) 12.dp else 16.dp, end = if (libraryRow) 8.dp else 10.5.dp, top = 8.dp, bottom = 8.dp)
    }
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIndex != null) {
            Text(
                text = if (ranked) leadingIndex.toString() else leadingIndex.toString().padStart(2, '0'),
                fontSize = if (ranked) 15.sp else 13.sp,
                fontWeight = if (highlighted || ranked) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    ranked && leadingIndex == 1 -> MeloraAppearance.accent
                    ranked && leadingIndex == 2 && !MeloraAppearance.isEInk -> Color(0xFFE28A31)
                    ranked && leadingIndex == 3 || highlighted -> BrandBlue
                    else -> TextSub
                },
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.widthIn(min = if (chapter) 44.dp else 36.dp).padding(end = 8.dp),
            )
        }
        // 关闭单曲封面时整个封面位移除，文字左移，左边缘与表头严格对齐
        if (showArt) {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            SongArtwork(artwork, Modifier.size(if (libraryRow || leadingIndex != null) 48.dp else 42.dp), cornerRadius = 10,
                onError = { scope.launch { PlaybackController.recoverArtwork(context, song, artwork) } },
            )
            Spacer(Modifier.width(12.dp))
        }
        val metadata: @Composable RowScope.(Boolean) -> Unit = { albumColumn ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SongPlaybackPrefix(highlighted)
                    Text(
                        text = song.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (highlighted) BrandBlue.copy(alpha = 0.75f) else TextMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    platformDotColor?.let { color ->
                        Spacer(Modifier.width(5.dp))
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(color.copy(alpha = 0.72f)),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp).heightIn(min = QualityBadgeHeight),
                ) {
                    storage?.let {
                        SongStorageBadgePill(it.label)
                        Spacer(Modifier.width(6.dp))
                    }
                    qualityBadge?.let { quality ->
                        BadgePill(quality)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = buildString {
                            subtitlePrefix?.let { append(it).append(" · ") }
                            append(song.singer)
                            if (showAlbum && !albumColumn && song.albumName.isNotBlank()) append(" · ").append(song.albumName)
                        },
                        fontSize = 12.sp,
                        color = if (highlighted) BrandBlue.copy(alpha = 0.75f) else TextSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (albumColumn) {
                Text(
                    text = song.albumName,
                    fontSize = 13.sp,
                    color = TextSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.62f).padding(end = 16.dp),
                )
            }
        }
        if (chapter) {
            val point = rememberBookResumePoint(song, chapterOnly = true)
            Text(song.name, Modifier.weight(1f).padding(end = 10.dp),
                color = if (highlighted) BrandBlue else TextMain, fontSize = 14.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!selectionMode) point.chapterProgressLabel()?.let { progress ->
                Text(progress, Modifier.padding(end = 12.dp), fontSize = 12.sp,
                    color = if (highlighted) BrandBlue else TextSub, maxLines = 1)
            }
        } else if (!compactActions && !song.isBookChapter && isWideSongListWindow()) {
            // 操作区、封面和序号扣除后再分栏，空专辑也占同样的列宽。
            BoxWithConstraints(Modifier.weight(1f)) {
                val split = maxWidth >= 460.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { metadata(split) }
            }
        } else {
            metadata(false)
        }
        SongRowActions(
            selectionMode, selected, onMore, onClick, matchedLocal, isFavorite,
            compactWithDuration = song.isBookChapter, onRemoveFromPlaylist = onRemoveFromPlaylist,
            beforeMore = beforeMore,
            compactActions = compactActions,
        ) { song }
    }
}

/** 多选歌曲加入歌单（单曲调用方保持原签名）。 */
@Composable
fun AddToPlaylistSheet(song: OnlineSong, onDismiss: () -> Unit) =
    AddToPlaylistSheet(listOf(song), onDismiss = onDismiss)

@Composable
fun LoadingState(modifier: Modifier = Modifier, text: String = "加载中…") {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MeloraWaitingIndicator(color = BrandBlue, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
        Text(text, fontSize = 13.sp, color = TextMuted, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    val mutedColor = currentMeloraSheetPalette().textMuted
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 13.sp, color = mutedColor)
    }
}

@Composable
fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retrying: Boolean = false,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, fontSize = 13.sp, color = TextSub)
        if (onRetry != null) {
            Text(
                text = stringResource(if (retrying) R.string.catalog_retrying else R.string.catalog_retry),
                fontSize = 13.sp,
                color = if (retrying) TextMuted else BrandBlue,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(top = 10.dp)
                    .clickable(
                        enabled = !retrying,
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = onRetry,
                    ),
            )
        }
    }
}

/** 章节显示名：去掉专辑名前缀，保留"第xx集 标题"。 */
internal fun chapterTitle(song: OnlineSong): String =
    song.name.removePrefix(song.albumName).trim().ifBlank { song.name }

/** 由章节歌曲反推有声专辑实体，供点击进入节目页复用。 */
internal fun bookAlbumOf(song: OnlineSong): OnlinePlaylist? {
    val albumId = canonicalBookId(song.source, song.albumId) ?: return null
    val raw = JSONObject().apply {
        put("id", bookAlbumRef(song.source, albumId)?.playlistId ?: "book_album_$albumId")
        put("kind", "book")
        put("name", song.albumName.ifBlank { song.name })
        put("source", song.source)
        put("author", song.singer)
        put("img", song.img ?: "")
        put("description", song.raw.optString("description"))
        put("play_count", song.raw.optString("play_count"))
    }
    return OnlinePlaylist.from(raw)
}

@Composable
internal fun rememberBookResumePoint(song: OnlineSong, chapterOnly: Boolean = false): BookResumePoint {
    val context = LocalContext.current
    val revision by BookListeningProgress.updates.collectAsStateWithLifecycle()
    val enabled by MeloraSettings.rememberProgress.collectAsStateWithLifecycle()
    val initial = remember(song) { BookResumePoint(song, 0L, song.intervalSeconds * 1_000L, false) }
    if (!enabled) return initial
    return key(context, song.audioUid, chapterOnly) {
        produceState(initial, song, revision) {
            value = withContext(Dispatchers.IO) {
                if (chapterOnly) BookListeningProgress.readChapter(context, song) else BookListeningProgress.read(context, song)
            }
        }.value
    }
}

/** 整书续听点：专辑断点优先，旧记录回退到最近收听章节；只读本地数据，不发网络请求。 */
@Composable
internal fun rememberBookAlbumResumePoint(source: String, albumId: String): Pair<BookResumePoint?, OnlineSong?> {
    val context = LocalContext.current
    val revision by BookListeningProgress.updates.collectAsStateWithLifecycle()
    val enabled by MeloraSettings.rememberProgress.collectAsStateWithLifecycle()
    val recents by UserLibrary.recents.collectAsStateWithLifecycle()
    val id = remember(source, albumId) { canonicalBookId(source, albumId) }
    val recentChapter = remember(source, id, recents) {
        if (id == null) null else recents.firstOrNull { BookListeningProgress.bookIdentity(it) == (source to id) }
    }
    if (!enabled || id == null) return null to recentChapter
    val point = key(context, source, id) {
        produceState<BookResumePoint?>(null, revision, recentChapter) {
            value = withContext(Dispatchers.IO) {
                BookListeningProgress.readAlbum(context, source, id)
                    ?: recentChapter?.let { BookListeningProgress.read(context, it) }
            }
        }.value
    }
    return point to recentChapter
}

/** 最近与收藏听书只读已有元数据/断点，不为展示卡片发起网络请求。 */
@Composable
internal fun rememberBookAlbumSummary(source: String, albumId: String, author: String, total: Int = 0): BookAlbumSummary {
    val (point, recentChapter) = rememberBookAlbumResumePoint(source, albumId)
    val id = remember(source, albumId) { canonicalBookId(source, albumId) }
    return remember(source, id, author, total, point, recentChapter) {
        val metadata = id?.let { bookAlbumRef(source, it) }?.let {
            BookChapterCache.peek(it, 1)?.metadata
        }
        val resolvedAuthor = listOf(author, point?.song?.singer.orEmpty(), recentChapter?.singer.orEmpty(),
            metadata?.author.orEmpty()).firstOrNull { it.isNotBlank() && !it.equals("null", true) }.orEmpty()
        val totalChapters = total.takeIf { it > 0 } ?: metadata?.total ?: 0
        BookAlbumSummary(
            creator = resolvedAuthor.trim().ifBlank { "未知作者/主播" },
            percent = point?.let { bookAlbumProgressPercent(it, totalChapters) },
            chapter = point?.song ?: recentChapter,
        )
    }
}

internal data class BookAlbumSummary(val creator: String, val percent: Int?, val chapter: OnlineSong?) {
    val subtitle: String get() = listOfNotNull(creator, percent?.let { "进度 $it%" }).joinToString(" · ")
}

@Composable
internal fun rememberBookAlbumSubtitle(source: String, albumId: String, author: String, total: Int = 0): String =
    rememberBookAlbumSummary(source, albumId, author, total).subtitle

internal fun bookAlbumSubtitle(author: String, point: BookResumePoint?, total: Int = 0): String {
    val creator = author.trim().ifBlank { "未知作者/主播" }
    return BookAlbumSummary(creator, point?.let { bookAlbumProgressPercent(it, total) }, point?.song).subtitle
}

internal fun chapterHistorySubtitle(point: BookResumePoint, fallback: String = ""): String {
    val status = when {
        point.completed -> "已听完本集"
        point.positionMs > 0 -> "已听 ${LocalSong.formatDuration(point.positionMs / 1000)}"
        else -> "继续收听"
    }
    val book = point.song.albumName.ifBlank { fallback }
    return if (book.isBlank()) status else "$book · $status"
}

/** 歌曲更多操作面板：收藏 / 下一首播放 / 添加到歌单 / 下载；歌单内额外提供"从歌单移除"。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongMoreSheet(
    song: OnlineSong,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    // 本地歌曲复用同一抽屉：检查并下载更高音质，并追加「永久删除」
    allowDownload: Boolean = true,
    onDeleteLocal: (() -> Unit)? = null,
    localCoverSong: com.leyu.melora.playback.local.LocalSong? = null,
    onOpenBookAlbum: ((OnlinePlaylist) -> Unit)? = null,
    onRemoveRecentProgram: (() -> Unit)? = null,
    onResumeBook: (() -> Unit)? = null,
    onTimerSettings: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val shared = LocalSongListState.current
    val isFavorite = song.audioUid in shared.favorites.value
    val isBook = song.isBookChapter
    val book = remember(song) { if (isBook) bookAlbumOf(song) else null }
    val favoriteBooks by UserLibrary.favoritePlaylists.collectAsStateWithLifecycle()
    val isBookFavorite = book != null && favoriteBooks.any { it.id == book.id && it.source == book.source }
    // 本地索引、播放器与抽屉只使用一条实时链路：当前歌曲先复用播放器已解析封面，
    // 文件内嵌封面/本地缓存就绪后再无闪烁地接管，避免抽屉保留点击瞬间的陈旧 LocalSong 快照。
    val localSongs by shared.localSongs
    val currentTrack by shared.currentTrack
    val explicitLocalId = localCoverSong?.id
    val matchedLocal = remember(song, explicitLocalId, localSongs) {
        explicitLocalId?.let { id -> localSongs.firstOrNull { it.id == id } }
            ?: LocalMediaStore.matchSong(song)
    }
    val currentLocalId = remember(currentTrack?.audioUid, currentTrack?.artwork, localSongs) {
        currentTrack?.let(LocalMediaStore::matchTrack)?.id
    }
    val isCurrentSong = currentTrack?.audioUid == song.audioUid ||
        (song.source == LocalSong.SOURCE && currentLocalId == song.songmid)
    val playbackCover = currentTrack?.artwork?.takeIf {
        currentTrack?.audioUid == song.audioUid || (matchedLocal != null && currentLocalId == matchedLocal.id)
    }
    val localCover = rememberLocalSongArtwork(matchedLocal, playbackCover)
    val onlineCover = rememberOnlineSongCover(song, enabled = matchedLocal == null)
    val cover = localCover ?: onlineCover
    // 已有低音质本地文件不能挡住升级入口，是否重复由下载器依据真实规格判断。
    val downloadAllowed = allowDownload && (!isBook || (matchedLocal == null && DownloadCenter.saved(song.audioUid) == null))
    var showPlaylistPicker by remember { mutableStateOf(false) }
    if (showPlaylistPicker) {
        AddToPlaylistSheet(song) { showPlaylistPicker = false; onDismiss() }
        return
    }

    MediaActionSheet(
        title = if (isBook) song.albumName.ifBlank { song.name } else song.name,
        subtitle = if (isBook) chapterTitle(song) else listOfNotNull(
            song.singer.takeIf { it.isNotBlank() },
            song.albumName.takeIf { it.isNotBlank() },
        ).joinToString(" · ").ifBlank { "未知歌手" },
        cover = cover ?: song.img,
        fallback = if (isBook) DuotoneIcons.Headphones else DuotoneIcons.Song,
        playing = isCurrentSong,
        share = remember(song, matchedLocal) { song.shareTarget(matchedLocal) },
        onDismiss = onDismiss,
    ) { closeSheet ->
        if (onTimerSettings != null) {
            SheetAction(DuotoneIcons.Timer, stringResource(R.string.player_timer_and_speed), showArrow = true) {
                closeSheet { onDismiss(); onTimerSettings() }
            }
        }
        if (isBook) {
            SheetAction(DuotoneIcons.Playback, if (onResumeBook != null) "继续收听" else "播放本集") {
                closeSheet {
                    onDismiss()
                    if (onResumeBook != null) onResumeBook() else PlaybackController.playTrack(context, UiTrack.fromOnline(song))
                }
            }
            SheetAction(DuotoneIcons.Replay, "从头播放本集") {
                closeSheet { onDismiss(); PlaybackController.restartBookChapter(context, song) }
            }
            if (book != null && onOpenBookAlbum != null) {
                SheetAction(DuotoneIcons.Book, "查看专辑", showArrow = true) {
                    closeSheet { onDismiss(); onOpenBookAlbum(book) }
                }
            }
            if (book != null) {
                SheetAction(
                    icon = MeloraIcons.favorite(isBookFavorite),
                    label = if (isBookFavorite) "取消收藏专辑" else "收藏专辑",
                    active = isBookFavorite,
                ) {
                    closeSheet { submitLibraryWrite { UserLibrary.toggleFavoritePlaylist(book) }; onDismiss() }
                }
            }
            if (onResumeBook == null || isFavorite) {
                SheetAction(
                    icon = MeloraIcons.favorite(isFavorite),
                    label = if (isFavorite) "取消收藏本集" else "收藏本集",
                    active = isFavorite,
                ) {
                    closeSheet { submitLibraryWrite { UserLibrary.toggleFavorite(song) }; onDismiss() }
                }
            }
        }
        SongActions(
            song, matchedLocal, isFavorite,
            downloadAllowed = downloadAllowed,
            onRemoveFromPlaylist = onRemoveFromPlaylist,
            onDeleteLocal = onDeleteLocal,
            onAdd = { closeSheet { showPlaylistPicker = true } },
            afterClose = { action -> closeSheet { action(); onDismiss() } },
        )
        if (isBook && onRemoveRecentProgram != null) {
            SheetActionDivider()
            SheetAction(DuotoneIcons.Remove, "移除播放记录", destructive = true) {
                closeSheet { onRemoveRecentProgram(); onDismiss() }
            }
        }
    }
}

private enum class PlaylistAddition { Ready, Writing, Added, Dismissed }

/** 选择/新建歌单（支持多选批量加入）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    songs: List<OnlineSong>,
    onAdded: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    if (songs.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val newName = remember { TextFieldState() }
    var addition by remember { mutableStateOf(PlaylistAddition.Ready) }
    val sheetState = rememberMeloraBottomSheetState(
        confirmValueChange = { it != SheetValue.Hidden || addition != PlaylistAddition.Writing },
    )
    val closeSheet = rememberSheetDismiss(sheetState)
    val dismiss: () -> Unit = {
        if (addition != PlaylistAddition.Writing && addition != PlaylistAddition.Dismissed) {
            addition = PlaylistAddition.Dismissed
            onDismiss()
        }
    }
    val playlists by UserLibrary.playlists.collectAsStateWithLifecycle()
    val addSongs: (UserLibrary.UserPlaylist?) -> Unit = { playlist ->
        if (addition == PlaylistAddition.Ready && sheetState.targetValue != SheetValue.Hidden &&
            (playlist != null || newName.text.isNotBlank())
        ) {
            val name = newName.text.trim().toString()
            addition = PlaylistAddition.Writing
            val write = UserLibrary.enqueueWrite {
                if (playlist == null) {
                    UserLibrary.createPlaylist(name, songs)
                    songs.size
                } else {
                    UserLibrary.addToPlaylist(playlist.id, songs)
                }
            }
            scope.launch {
                try {
                    runCatchingCancellable { write.await() }.onSuccess { newCount ->
                        PlaybackController.postMessage(context, when {
                            playlist == null -> if (songs.size == 1) "已创建歌单「$name」并添加" else "已创建歌单「$name」并添加 ${songs.size} 首"
                            newCount == null -> "歌单已不存在，请重试"
                            newCount == 0 -> "已在歌单「${playlist.name}」中"
                            songs.size == 1 -> "已添加到歌单「${playlist.name}」"
                            else -> "已添加 $newCount 首到歌单「${playlist.name}」"
                        })
                        if (newCount != null) {
                            // 返回手势可能接管退场，写入成功时就结束上游多选。
                            addition = PlaylistAddition.Added
                            onAdded()
                            closeSheet(dismiss)
                        }
                    }.onFailure {
                        PlaybackController.postMessage(
                            context,
                            if (playlist == null) "创建失败，歌单未修改" else "添加失败，歌单未修改",
                        )
                    }
                } finally {
                    if (addition == PlaylistAddition.Writing) addition = PlaylistAddition.Ready
                }
            }
        }
    }

    val canAdd = addition == PlaylistAddition.Ready
    val palette = currentMeloraSheetPalette()
    MeloraBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        frost = SheetFrost.Standard,
        dragHandle = { MeloraSheetHandle(topPadding = 8.dp, bottomPadding = 4.dp) },
    ) {
        MeloraSheetList(
            modifier = Modifier.fillMaxWidth().imePadding().heightIn(max = 470.dp).padding(bottom = 24.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
            // 输入框始终属于同一个懒加载项，打开键盘时保留输入焦点。
            pinControls = false,
            header = {
                Text(
                    "添加到歌单",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textMain,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )

                // 精致新建栏：浅色圆角胶囊底 + 嵌入式 BasicTextField + 创建按钮
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = palette.softFill,
                    border = palette.chipBorder,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                        .heightIn(min = 44.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val hintColor = if (canAdd) palette.textSub else palette.textMuted
                        Icon(
                            MeloraIcons.Add,
                            contentDescription = null,
                            tint = hintColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        BasicTextField(
                            state = newName,
                            enabled = canAdd,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = TextStyle(
                                fontSize = 14.sp,
                                color = palette.textMain,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 18.sp,
                            ),
                            cursorBrush = SolidColor(palette.brand),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            onKeyboardAction = { addSongs(null) },
                            modifier = Modifier.weight(1f),
                            decorator = { innerTextField ->
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (newName.text.isEmpty()) {
                                        Text(
                                            "新建歌单名称…",
                                            fontSize = 13.sp,
                                            color = hintColor,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                        if (newName.text.isNotBlank()) {
                            Surface(
                                onClick = { addSongs(null) },
                                enabled = canAdd,
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primary,
                            ) {
                                Text(
                                    "创建并添加",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }

                if (playlists.isNotEmpty()) {
                    Text(
                        text = "我的歌单 (${playlists.size})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSub,
                        modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 4.dp),
                    )
                }
            },
        ) {
            items(playlists, key = { it.id }) { playlist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = canAdd) {
                            addSongs(playlist)
                        }
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val cover = playlist.songs.firstOrNull()?.img
                    if (cover != null && isLoadableArtworkUri(cover)) {
                        SongArtwork(cover, Modifier.size(42.dp), cornerRadius = 10)
                    } else {
                        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                            Icon(DuotoneIcons.Playlist, null, Modifier.size(23.dp), tint = palette.textSub)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = playlist.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${playlist.songs.size} 首歌曲",
                            fontSize = 11.sp,
                            color = palette.textSub,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Icon(
                        MeloraIcons.Add,
                        contentDescription = "添加到歌单",
                        tint = palette.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (playlists.isEmpty()) {
                item("empty") { EmptyState("还没有歌单，在上方输入名称创建吧") }
            }
        }
    }
}
