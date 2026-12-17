package com.leyu.melora.ui.common

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.FavoriteBorder

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.leyu.melora.playback.Downloader
import com.leyu.melora.playback.bookAlbumProgressPercent
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.BookResumePoint
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.DownloadCenter
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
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
import com.leyu.melora.ui.theme.LightSheetFrost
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

/** 目录缩略图按行或卡片的尺寸加载，缺少地址时显示音符。 */
@Composable
fun SongArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 10,
    crossfade: Boolean = true,
) {
    if (url.isNullOrBlank() || !isLoadableArtworkUri(url)) {
        val shape = if (cornerRadius >= 500) CircleShape else RoundedCornerShape(cornerRadius.dp)
        Box(
            modifier.clip(shape)
                .background(Brush.linearGradient(listOf(Color(0xFF242730), Color(0xFF14161B))))
                .border(0.8.dp, Color.White.copy(alpha = 0.06f), shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.MusicNote, null, Modifier.fillMaxSize(0.28f), tint = Color.White.copy(alpha = 0.40f))
        }
        return
    }
    val context = LocalContext.current
    val model = remember(url, crossfade, context) {
        if (crossfade) url else ImageRequest.Builder(context).data(url).crossfade(false).build()
    }
    val shape = RoundedCornerShape(cornerRadius.dp)
    val borderModifier = if (cornerRadius > 0) {
        Modifier.border(
            0.5.dp,
            if (MeloraAppearance.isDark) Color(0x14FFFFFF) else Color(0x0F000000),
            shape,
        )
    } else {
        Modifier
    }
    key(url) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape).then(borderModifier),
        )
    }
}

/** 首次请求失败后仅补两次，避免坏链接无限请求；重新进入播放页可重新尝试。 */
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
    val context = LocalContext.current
    // 同一首歌复查期间保留已读到的封面；换文件后从新曲目的索引开始。
    val cover = key(song.id, song.uri) {
        produceState(song.coverUri, song.coverUri, song.modifiedAt, song.sizeBytes) {
            value = withContext(Dispatchers.IO) { LocalTagReader.bestCoverUri(context, song) }
        }.value
    }
    return preferredLocalArtwork(cover, playbackCover)
}

/** 仅订阅当前歌曲的封面状态，避免一张图片回填导致整屏歌曲行重组。 */
@Composable
fun rememberOnlineSongCover(song: OnlineSong?, enabled: Boolean): String? {
    if (song == null || !enabled) return null
    // 目录已给封面时 observe 也只返回常量 flow；不为每行创建一次性生命周期订阅。
    song.img?.let { return it }
    val context = LocalContext.current
    return key(song.audioUid) {
        val cover by remember { CoverLoader.observe(song) }
            .collectAsStateWithLifecycle(initialValue = CoverLoader.cachedUrl(song))
        LaunchedEffect(Unit) { CoverLoader.request(context, song) }
        cover
    }
}

/** 跨页面列表只订阅一份公共状态；State 的读取留在消费行，不让播放进度广播重组。 */
internal class SongListState(
    val localSongs: State<List<LocalSong>>,
    val showCovers: State<Boolean>,
    val currentTrack: State<UiTrack?>,
    val advancing: State<Boolean> = mutableStateOf(false),
    val favorites: State<Set<String>> = mutableStateOf(emptySet()),
) {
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
    val state = remember(songs, covers, currentTrack, advancing, favorites) {
        SongListState(songs, covers, currentTrack, advancing, favorites)
    }
    CompositionLocalProvider(LocalSongListState provides state) {
        content()
        SongActionHost(state)
    }
}

@Composable
internal fun isWideSongListWindow(): Boolean {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { window.width.toDp() >= 600.dp && window.height.toDp() >= 480.dp }
}

@Composable
private fun SongActionHost(state: SongListState) {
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
    highlightContainer: Boolean = false,
    inCard: Boolean = false,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    val shared = LocalSongListState.current
    val showCovers by shared.showCovers
    val localSongs by shared.localSongs
    val matchedLocal = remember(song, localSongs) {
        LocalMediaStore.matchSong(song)
    }
    val showLocalBadge = song.source == LocalSong.SOURCE || matchedLocal != null
    // 本地命中后只显示本地实测徽标；位深未知时保持空白，不能拿网络目录能力冒充实测。
    val qualityBadge = remember(song, matchedLocal) {
        if (matchedLocal != null) matchedLocal.qualityBadge else song.bestQualityBadge
    }
    val artwork = rememberOnlineSongCover(song, enabled = showCovers)
    val highlighted = isCurrent ?: isCurrentListSong(song)
    val rowBg = if (highlightContainer && highlighted) {
        BrandBlue.copy(alpha = if (com.leyu.melora.ui.theme.MeloraAppearance.isDark) 0.16f else 0.08f)
    } else {
        Color.Transparent
    }
    val roundedRow = !inCard && (highlightContainer || isWideSongListWindow())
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
            .padding(start = 16.dp, end = 10.5.dp, top = 8.dp, bottom = 8.dp)
    }
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIndex != null) {
            Text(
                text = "%02d".format(leadingIndex),
                fontSize = 12.5.sp,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
                color = if (highlighted) BrandBlue.copy(alpha = 0.85f) else TextMuted,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.Center,
                modifier = Modifier.width(26.dp).padding(end = 8.dp),
            )
        }
        // 关闭单曲封面时整个封面位移除，文字左移，左边缘与表头严格对齐
        if (showCovers) {
            SongArtwork(artwork, Modifier.size(42.dp), cornerRadius = 10)
            Spacer(Modifier.width(12.dp))
        }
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
                if (showLocalBadge) {
                    LocalBadgePill()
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
                        if (showAlbum && song.albumName.isNotBlank()) append(" · ").append(song.albumName)
                    },
                    fontSize = 12.sp,
                    color = if (highlighted) BrandBlue.copy(alpha = 0.75f) else TextSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SongRowActions(
            selectionMode, selected, onMore, onClick, matchedLocal, isFavorite,
            chapter = song.isBookChapter, onRemoveFromPlaylist = onRemoveFromPlaylist,
        ) { song }
    }
}

internal val SongActionWidth = 48.dp

// 序号、封面先于权重标题测量。按余下空间判断，给标题、音质徽标和歌手留出随字号增长的宽度。
@Composable
internal fun SongActionSlot(count: Int, compact: @Composable () -> Unit, expanded: @Composable () -> Unit) {
    val required = SongActionWidth * count + 228.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    if (with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } < 520.dp) {
        compact()
    } else {
        BoxWithConstraints {
            if (maxWidth >= required) expanded() else compact()
        }
    }
}

@Composable
internal fun SongRowActions(
    selectionMode: Boolean,
    selected: Boolean,
    onMore: (() -> Unit)?,
    onToggle: () -> Unit,
    local: LocalSong?,
    isFavorite: Boolean = false,
    chapter: Boolean = false,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onDeleteLocal: (() -> Unit)? = null,
    song: () -> OnlineSong,
) {
    val compact: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isFavorite) Icon(Icons.Rounded.Favorite, null, tint = AccentRed, modifier = Modifier.size(16.dp))
            if (onMore != null || selectionMode) SongRowSelectionAction(selectionMode, selected, onMore, onToggle)
        }
    }
    if (chapter || onMore == null) {
        if (isFavorite || onMore != null || selectionMode) compact()
        return
    }
    val count = if (onRemoveFromPlaylist != null || onDeleteLocal != null) 5 else 4
    SongActionSlot(count, compact) {
        if (selectionMode) {
            SongRowSelectionAction(true, selected, null, onToggle)
        } else {
            val state = LocalSongListState.current
            val item = remember(song) { song() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SongActions(item, local, isFavorite || item.uid in state.favorites.value,
                    onRemoveFromPlaylist = onRemoveFromPlaylist, onDeleteLocal = onDeleteLocal,
                    onAdd = { state.playlistTarget = item })
            }
        }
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
        CircularProgressIndicator(color = BrandBlue, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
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
                text = if (retrying) "正在重试…" else "点击重试",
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
    return key(context, song.uid, chapterOnly) {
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
internal fun rememberBookAlbumSubtitle(source: String, albumId: String, author: String, total: Int = 0): String {
    val (point, recentChapter) = rememberBookAlbumResumePoint(source, albumId)
    val id = remember(source, albumId) { canonicalBookId(source, albumId) }
    return remember(source, id, author, total, point, recentChapter) {
        val metadata = id?.let { bookAlbumRef(source, it) }?.let {
            OnlineCache.peek<KwBookApi.BookChapters>(it.detailCacheKey)?.metadata
        }
        val resolvedAuthor = listOf(author, point?.song?.singer.orEmpty(), recentChapter?.singer.orEmpty(),
            metadata?.author.orEmpty()).firstOrNull { it.isNotBlank() && !it.equals("null", true) }.orEmpty()
        bookAlbumSubtitle(resolvedAuthor, point, total.takeIf { it > 0 } ?: metadata?.total ?: 0)
    }
}

internal fun bookAlbumSubtitle(author: String, point: BookResumePoint?, total: Int = 0): String {
    val creator = author.trim().ifBlank { "未知作者/主播" }
    val progress = point?.let { bookAlbumProgressPercent(it, total) }?.let { "进度 $it%" }
    return listOfNotNull(creator, progress).joinToString(" · ")
}

internal fun chapterHistorySubtitle(point: BookResumePoint): String {
    val status = if (point.completed) "已听完本集" else if (point.positionMs > 0) {
        "已听 ${LocalSong.formatDuration(point.positionMs / 1000)}"
    } else "继续收听"
    val book = point.song.albumName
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
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    val shared = LocalSongListState.current
    val isFavorite = song.uid in shared.favorites.value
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

    val palette = currentMeloraSheetPalette()
    val dark = palette.isDark
    val sheetTextMain = palette.textMain
    val sheetTextSub = palette.textSub
    val sheetBrand = palette.brand
    val sheetAccent = palette.accent
    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        lightFrostTint = if (!dark) LightSheetFrost.tint else Color.Unspecified,
    ) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
            // 头部：48dp 封面缩略图 + 歌名/歌手与专辑
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SongArtwork(
                    cover ?: song.img,
                    Modifier.size(48.dp),
                    cornerRadius = 12,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SongPlaybackPrefix(isCurrentSong)
                        Text(
                            text = if (isBook) song.albumName.ifBlank { song.name } else song.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = sheetTextMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (isBook) chapterTitle(song) else listOfNotNull(
                            song.singer.takeIf { it.isNotBlank() },
                            song.albumName.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { "未知歌手" },
                        fontSize = 12.sp,
                        color = sheetTextSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (isBook) {
                    SheetAction(Icons.Outlined.PlayArrow, sheetBrand, if (onResumeBook != null) "继续收听" else "播放本集") {
                        closeSheet {
                            onDismiss()
                            if (onResumeBook != null) onResumeBook() else PlaybackController.playTrack(context, UiTrack.fromOnline(song))
                        }
                    }
                    SheetAction(Icons.Outlined.Replay, sheetBrand, "从头播放本集") {
                        closeSheet { onDismiss(); PlaybackController.restartBookChapter(context, song) }
                    }
                    if (book != null && onOpenBookAlbum != null) {
                        SheetAction(Icons.AutoMirrored.Outlined.MenuBook, sheetBrand, "查看专辑", showArrow = true) {
                            closeSheet { onDismiss(); onOpenBookAlbum(book) }
                        }
                    }
                    if (book != null) {
                        SheetAction(
                            icon = if (isBookFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            tint = if (isBookFavorite) sheetAccent else sheetBrand,
                            label = if (isBookFavorite) "取消收藏专辑" else "收藏专辑",
                            destructive = isBookFavorite,
                        ) {
                            closeSheet { submitLibraryWrite { UserLibrary.toggleFavoritePlaylist(book) }; onDismiss() }
                        }
                    }
                    if (onResumeBook == null || isFavorite) {
                        SheetAction(
                            icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            tint = if (isFavorite) sheetAccent else sheetBrand,
                            label = if (isFavorite) "取消收藏本集" else "收藏本集",
                            destructive = isFavorite,
                        ) {
                            closeSheet { submitLibraryWrite { UserLibrary.toggleFavorite(song) }; onDismiss() }
                        }
                    }
                }
                SongActions(
                    song, matchedLocal, isFavorite, downloadAllowed, onRemoveFromPlaylist, onDeleteLocal,
                    onAdd = { closeSheet { showPlaylistPicker = true } },
                    afterClose = { action -> closeSheet { action(); onDismiss() } },
                )
                if (isBook && onRemoveRecentProgram != null) {
                    SheetAction(Icons.Rounded.RemoveCircleOutline, sheetAccent, "移除播放记录", destructive = true) {
                        closeSheet { onRemoveRecentProgram(); onDismiss() }
                    }
                }
            }
        }
    }
}

/** 抽屉和宽行共用同一组操作及可用条件。听书专属操作仍由章节菜单提供。 */
@Composable
private fun SongActions(
    song: OnlineSong,
    local: LocalSong?,
    favorite: Boolean,
    downloadAllowed: Boolean = true,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onDeleteLocal: (() -> Unit)? = null,
    onAdd: () -> Unit,
    afterClose: ((() -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current
    val state = LocalSongListState.current
    val palette = currentMeloraSheetPalette()
    @Composable fun Action(
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        label: String,
        subtitle: String?,
        tint: Color,
        destructive: Boolean = false,
        opensPicker: Boolean = false,
        active: Boolean = false,
        click: () -> Unit,
    ) {
        if (afterClose == null) {
            IconButton(onClick = click, modifier = Modifier.size(SongActionWidth, 36.dp)) {
                Icon(icon, label, tint = if (active) AccentRed else TextSub,
                    modifier = Modifier.size(20.dp))
            }
        } else {
            SheetAction(icon, tint, label, subtitle, showArrow = opensPicker, destructive = destructive) {
                if (opensPicker) click() else afterClose(click)
            }
        }
    }
    if (!song.isBookChapter) {
        Action(
            if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (favorite) "取消收藏" else "收藏到我的列表",
            if (favorite) "从「我的列表」收藏夹中移除" else "保存到「我的列表」收藏夹",
            if (favorite) palette.accent else palette.brand, destructive = favorite, active = favorite,
        ) { submitLibraryWrite { UserLibrary.toggleFavorite(song) } }
        Action(Icons.AutoMirrored.Outlined.PlaylistPlay, "下一首播放", "加入当前播放队列的下一顺位", Color(0xFF0284C7)) {
            PlaybackController.addToQueueNext(context, UiTrack.fromOnline(song))
        }
        Action(Icons.AutoMirrored.Outlined.PlaylistAdd, "添加到歌单", "收录到自建歌单中分类管理",
            Color(0xFF7C3AED), opensPicker = true, click = onAdd)
    }
    if (onRemoveFromPlaylist != null) {
        Action(Icons.Rounded.RemoveCircleOutline, "从歌单移除", "仅从此歌单列表中移除该歌曲",
            palette.accent, destructive = true, click = onRemoveFromPlaylist)
    }
    if (downloadAllowed) {
        Action(
            Icons.Outlined.Download,
            if (song.isBookChapter) "下载本集" else if (local != null) "下载更高音质" else "下载音频",
            if (song.isBookChapter) null else if (local != null) "先检查音质提升，无更优版本不新增记录" else "按下载设置保存",
            Color(0xFF1E88E5),
        ) { state.downloadTarget = song to local }
    }
    if (onDeleteLocal != null) {
        Action(Icons.Outlined.DeleteOutline, "永久删除", "从设备中删除该音频文件，无法恢复",
            palette.accent, destructive = true, click = onDeleteLocal)
    }
}

@Composable
internal fun SheetAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    label: String,
    subtitle: String? = null,
    iconBg: Color? = null,
    showArrow: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val iconBackground = when {
        palette.isEInk -> if (destructive) palette.textMain else palette.softFill
        destructive -> palette.tintRed
        else -> palette.iconWell(iconBg ?: tint.copy(alpha = 0.10f))
    }
    val resolvedIconTint = when {
        palette.isEInk -> if (destructive) palette.card else palette.textMain
        palette.isDark && !destructive -> palette.textMain.copy(alpha = 0.86f)
        else -> tint
    }
    val labelColor = if (destructive) MaterialTheme.colorScheme.error else palette.textMain

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(iconBackground),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = resolvedIconTint, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = labelColor,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        color = if (destructive) palette.textMain else palette.textSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showArrow) {
                Icon(
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.textSub.copy(alpha = 0.40f),
                    modifier = Modifier.size(18.dp),
                )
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
        lightFrostTint = if (!palette.isDark) LightSheetFrost.tint else Color.Unspecified,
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
                            Icons.Outlined.AddCircleOutline,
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
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.tintBlue),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!cover.isNullOrBlank()) {
                            SongArtwork(
                                cover,
                                Modifier.fillMaxSize(),
                                cornerRadius = 10,
                            )
                        } else {
                            Icon(
                                Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = null,
                                tint = palette.brand,
                                modifier = Modifier.size(20.dp),
                            )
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
                        Icons.Outlined.Add,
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
