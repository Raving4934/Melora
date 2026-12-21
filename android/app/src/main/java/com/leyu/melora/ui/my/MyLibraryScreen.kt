package com.leyu.melora.ui.my

import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.collectionQueueId
import com.leyu.melora.ui.common.playOnlinePlaylist
import com.leyu.melora.ui.common.MenuIcon
import com.leyu.melora.ui.common.MenuTone
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.isLoadableArtworkUri
import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraSheetHandle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.bookAlbumOf
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.ui.common.chapterTitle
import com.leyu.melora.ui.common.rememberBookAlbumSubtitle
import com.leyu.melora.ui.common.rememberBookResumePoint
import com.leyu.melora.ui.common.chapterHistorySubtitle
import com.leyu.melora.ui.common.rememberSheetDismiss
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import kotlin.math.roundToInt
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.RecommendationSongs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.leyu.melora.R
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.Downloader
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.downloadFailureDiagnostic
import com.leyu.melora.playback.downloadFailureMessage
import com.leyu.melora.playback.isCurrentDownload
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.musicOnly
import com.leyu.melora.playback.sdk.BoardItem
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.coverKind
import com.leyu.melora.ui.common.SongBatchActionsBar
import com.leyu.melora.ui.common.SongSelectionButton
import com.leyu.melora.ui.common.SongSelectionTopBar
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.AddToPlaylistSheet
import com.leyu.melora.ui.common.ChromeActionSurface
import com.leyu.melora.ui.common.PlayAllPill
import com.leyu.melora.ui.common.CollectionPlayIntent
import com.leyu.melora.ui.common.collectionPlayButton
import com.leyu.melora.ui.common.rememberQueuePlayback
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.AccentRed
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.MeloraAlertDialog
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.OnlineSongsPage
import com.leyu.melora.ui.common.OnlineSongRow
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.MediaActionSheet
import com.leyu.melora.ui.common.SheetAction
import com.leyu.melora.ui.common.SheetActionDivider
import com.leyu.melora.ui.common.SongActions
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.SongPlaybackPrefix
import com.leyu.melora.ui.leaderboard.BoardDetailContent
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextTabs
import com.leyu.melora.ui.common.TextMuted
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.isCurrentListSong
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.player.SongsCollection
import com.leyu.melora.ui.player.platformLabel
import com.leyu.melora.ui.player.SongsCollectionPage
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

private sealed interface LibraryDetail {
    data class Playlist(val value: OnlinePlaylist) : LibraryDetail
    data class UserPlaylist(val value: UserLibrary.UserPlaylist) : LibraryDetail
    data class Collection(val value: SongsCollection) : LibraryDetail
    data class Board(val value: BoardItem, val source: String) : LibraryDetail
    data class Container(val value: UserLibrary.RecentContainer) : LibraryDetail
}

// 我的页子页面：目录页点入口后进入的专用页
private enum class MyPage {
    Favorites,
    Recents,
    UserPlaylists,
    Downloads,
}

private val libraryPlayAllPadding = PaddingValues(end = 10.dp, top = 6.dp, bottom = 6.dp)

@Composable
fun MyLibraryScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    onOpenPlayer: () -> Unit = {},
) {
    val context = LocalContext.current
    val hubListState = rememberLazyListState()
    val favoriteSongs by UserLibrary.favorites.collectAsStateWithLifecycle()
    val recentSongs by UserLibrary.recents.collectAsStateWithLifecycle()
    val favoritePlaylists by UserLibrary.favoritePlaylists.collectAsStateWithLifecycle()
    val userPlaylists by UserLibrary.playlists.collectAsStateWithLifecycle()
    val favoriteAlbums by UserLibrary.favoriteAlbums.collectAsStateWithLifecycle()
    val favoriteArtists by UserLibrary.favoriteArtists.collectAsStateWithLifecycle()
    val recentContainers by UserLibrary.recentContainers.collectAsStateWithLifecycle()
    // 收藏集按类型分流：有声专辑进"听书"，其余歌单进"歌单"；音乐专辑单独存储。
    val favoriteBooks = favoritePlaylists.filter { it.isBookAlbum }
    val favoriteCollections = favoritePlaylists.filterNot { it.isBookAlbum }
    // 收藏的歌曲按类型分流：普通单曲 / 听书节目（章节）
    val singleSongs = favoriteSongs.filterNot { it.isBookChapter }
    val favoriteChapters = favoriteSongs.filter { it.isBookChapter }

    var page by rememberSaveable(stateSaver = enumNameSaver<MyPage?>(MyPage.entries)) {
        mutableStateOf<MyPage?>(null)
    }
    var favoritesTab by rememberSaveable { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<LibraryDetail?>(null) }
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }
    val playRecentChapter: (OnlineSong) -> Unit = { song ->
        val alreadyPlayingChapter = PlaybackController.state.value.current?.audioUid == song.audioUid
        PlaybackController.playTrack(context, UiTrack.fromOnline(song))
        if (alreadyPlayingChapter) onOpenPlayer()
    }
    val resumeProgram: (OnlineSong) -> Unit = { song ->
        val current = OnlineSong.from(PlaybackController.state.value.current?.raw)
        val book = song.bookAlbumRef()
        val alreadyListening = book != null && current?.bookAlbumRef() == book
        PlaybackController.resumeBook(context, song)
        if (alreadyListening) onOpenPlayer()
    }
    var showCreateSheet by remember { mutableStateOf(false) }
    var showImportSheet by remember { mutableStateOf(false) }
    var playlistToRename by remember { mutableStateOf<UserLibrary.UserPlaylist?>(null) }
    var playlistToUpdate by remember { mutableStateOf<UserLibrary.UserPlaylist?>(null) }
    var playlistToDelete by remember { mutableStateOf<UserLibrary.UserPlaylist?>(null) }

    fun openAlbum(name: String, artist: String, source: String, img: String?, albumId: String?) {
        detail = LibraryDetail.Collection(SongsCollection(
            title = name,
            subtitle = "专辑 · 收录歌曲",
            keyword = name,
            source = source.ifBlank { "kw" },
            albumName = name,
            artistName = artist.takeIf { it.isNotBlank() },
            artwork = img,
            albumId = albumId,
        ))
    }

    val openContainer: (UserLibrary.RecentContainer) -> Unit = { container ->
        when (container.kind) {
            "board" -> {
                detail = LibraryDetail.Board(BoardItem(
                    id = container.id,
                    name = container.name,
                    bangid = container.id,
                    img = container.img,
                ), container.source)
            }
            "daily", "guess", "new" -> detail = LibraryDetail.Container(container)
            "album" -> openAlbum(container.name, container.artist, container.source, container.img, container.albumId)
            "artist" -> detail = LibraryDetail.Collection(SongsCollection(
                title = container.name,
                subtitle = "歌手 · 全部歌曲",
                keyword = container.name,
                source = container.source.ifBlank { "kw" },
                artistName = container.name,
            ))
            else -> detail = LibraryDetail.Playlist(playlistFromContainer(container))
        }
    }

    if (showCreateSheet) {
        PlaylistEditSheet(
            isRename = false,
            onImport = { showCreateSheet = false; showImportSheet = true },
            onDismiss = { showCreateSheet = false },
            onConfirm = { name ->
                submitLibraryWrite("创建失败，歌单未修改", onCompletion = { result ->
                    result.onSuccess { PlaybackController.postMessage(context, "已创建歌单「$name」") }
                }) { UserLibrary.createPlaylist(name) }
            },
        )
    }

    if (showImportSheet) {
        PlaylistImportSheet(
            onDismiss = { showImportSheet = false },
            onImported = { playlist ->
                showImportSheet = false
                PlaybackController.postMessage(context, "已导入「${playlist.name}」· ${playlist.songs.size} 首")
            },
            onUpdated = { playlist ->
                showImportSheet = false
                PlaybackController.postMessage(context, "已更新「${playlist.name}」· ${playlist.songs.size} 首")
            },
        )
    }

    playlistToUpdate?.let { target ->
        PlaylistUpdateSheet(
            playlist = target,
            onDismiss = { playlistToUpdate = null },
            onUpdated = { updated ->
                playlistToUpdate = null
                PlaybackController.postMessage(context, "已更新「${updated.name}」· ${updated.songs.size} 首")
            },
        )
    }

    playlistToRename?.let { target ->
        PlaylistEditSheet(
            initialName = target.name,
            isRename = true,
            onDismiss = { playlistToRename = null },
            onConfirm = { name ->
                submitLibraryWrite("重命名失败，歌单未修改", onCompletion = { result ->
                    result.onSuccess { PlaybackController.postMessage(context, "已重命名为「$name」") }
                }) { UserLibrary.renamePlaylist(target.id, name) }
            },
        )
    }

    playlistToDelete?.let { target ->
        PlaylistDeleteConfirmSheet(
            playlist = target,
            onDismiss = { playlistToDelete = null },
            onConfirm = {
                playlistToDelete = null
                submitLibraryWrite("删除失败，歌单未修改", onCompletion = { result ->
                    result.onSuccess {
                        if ((detail as? LibraryDetail.UserPlaylist)?.value?.id == target.id) detail = null
                        PlaybackController.postMessage(context, "已删除歌单「${target.name}」")
                    }
                }) { UserLibrary.deletePlaylist(target.id) }
            },
        )
    }

    moreSong?.let { song ->
        SongMoreSheet(song, onDismiss = { moreSong = null },
            onOpenBookAlbum = { detail = LibraryDetail.Playlist(it) },
            onResumeBook = if (page == MyPage.Recents && song.isBookChapter) ({ playRecentChapter(song) }) else null,
            onRemoveRecentProgram = if (page == MyPage.Recents && song.isBookChapter) {
                { submitLibraryWrite { UserLibrary.removeRecentProgram(song) } }
            } else null,
        )
    }

    DetailPageHost(target = detail, modifier = modifier, detail = { target ->
        when (target) {
            is LibraryDetail.Playlist -> PlaylistDetailContent(target.value, onBack = { detail = null })
            is LibraryDetail.UserPlaylist -> UserPlaylistDetail(
                playlist = target.value, onBack = { detail = null }, onRename = { playlistToRename = it },
                onUpdate = { playlistToUpdate = it },
                onDelete = { playlistToDelete = it },
            )
            is LibraryDetail.Collection -> SongsCollectionPage(target.value, onBack = { detail = null })
            is LibraryDetail.Board -> {
                val platform = PlatformSource.musicPlatform(target.source) ?: PlatformSource.Kuwo
                BoardDetailContent(platform = platform, board = target.value, onBack = { detail = null })
            }
            is LibraryDetail.Container -> {
                val container = target.value
                val recommendation = RecommendationSongs.entries.firstOrNull { it.kind == container.kind }
                    ?: RecommendationSongs.New
                OnlineSongsPage(
                    title = container.name, subtitle = "最近播放 · 为你精选", queueId = container.queueId,
                    onBack = { detail = null },
                    container = UserLibrary.PlayContainer(
                        kind = container.kind, id = container.id, name = container.name, img = container.img,
                        source = container.source, queueId = container.queueId,
                    ),
                    fetchSongs = { recommendation.load(context) },
                )
            }
        }
    }) {
        DetailPageHost(target = page, detail = { visiblePage ->
            when (visiblePage) {
                MyPage.Favorites -> FavoritesPage(
                    singleSongs = singleSongs,
                    favoriteCollections = favoriteCollections,
                    favoriteAlbums = favoriteAlbums,
                    favoriteArtists = favoriteArtists,
                    favoriteBooks = favoriteBooks,
                    favoriteChapters = favoriteChapters,
                    tab = favoritesTab,
                    onTabChange = { favoritesTab = it },
                    onBack = { page = null },
                    onOpenPlaylist = { detail = LibraryDetail.Playlist(it) },
                    onOpenAlbum = { openAlbum(it.name, it.artist, it.source, it.img, it.albumId) },
                    onOpenArtist = { artist ->
                        detail = LibraryDetail.Collection(SongsCollection(
                            title = artist.name, subtitle = "歌手 · 全部歌曲", keyword = artist.name,
                            source = artist.source.ifBlank { "kw" }, artistName = artist.name, artwork = artist.img,
                        ))
                    },
                    onMoreSong = { moreSong = it },
                )
                MyPage.Recents -> RecentsPage(
                    recentSongs = recentSongs,
                    recentContainers = recentContainers,
                    onBack = { page = null },
                    onOpenContainer = openContainer,
                    onPlayChapter = playRecentChapter,
                    onMoreSong = { moreSong = it },
                )
                MyPage.UserPlaylists -> UserPlaylistsPage(
                    playlists = userPlaylists,
                    onBack = { page = null },
                    onOpen = { detail = LibraryDetail.UserPlaylist(it) },
                    onCreate = { showCreateSheet = true },
                    onImport = { showImportSheet = true },
                    onRename = { playlistToRename = it },
                    onUpdate = { playlistToUpdate = it },
                    onDelete = { playlistToDelete = it },
                )
                MyPage.Downloads -> DownloadsPage(onBack = { page = null })
            }
        }) {
            ChromeScaffold(
                expectedTopBarHeight = 64.dp,
                topBar = {
                    Row(
                        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onOpenDrawer != null) {
                            IconButton(onClick = onOpenDrawer) {
                                Icon(MeloraIcons.Menu, "打开侧栏", tint = TextMain)
                            }
                        }
                        Box(
                            Modifier.weight(1f).height(64.dp).padding(start = if (onOpenDrawer == null) 12.dp else 4.dp)
                                .titleScrollToTop(rememberFastScrollToTop(hubListState)),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text("我的列表", fontSize = 19.sp, fontWeight = FontWeight.Medium, color = TextMain)
                        }
                        if (onSettings != null) {
                            IconButton(onClick = onSettings) {
                                Icon(MeloraIcons.SettingsOutline, "设置", tint = TextMain)
                            }
                        }
                    }
                },
            ) {
                MyHubPage(
                    modifier = Modifier,
                    favoriteTotal = favoriteSongs.size + favoritePlaylists.size + favoriteAlbums.size + favoriteArtists.size,
                    recentSongs = recentSongs,
                    recentContainers = recentContainers,
                    favoriteCollections = favoriteCollections,
                    favoriteBooks = favoriteBooks,
                    userPlaylists = userPlaylists,
                    onOpenPage = { page = it },
                    onOpenContainer = openContainer,
                    onResumeProgram = resumeProgram,
                    onOpenUserPlaylist = { detail = LibraryDetail.UserPlaylist(it) },
                    onOpenPlaylist = { detail = LibraryDetail.Playlist(it) },
                    onOpenFavoritesTab = { favoritesTab = it; page = MyPage.Favorites },
                    onCreatePlaylist = { showCreateSheet = true },
                    listState = hubListState,
                )
            }
        }
    }
}

// ---------- 目录页 ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MyHubPage(
    modifier: Modifier,
    favoriteTotal: Int,
    recentSongs: List<OnlineSong>,
    recentContainers: List<UserLibrary.RecentContainer>,
    favoriteCollections: List<OnlinePlaylist>,
    favoriteBooks: List<OnlinePlaylist>,
    userPlaylists: List<UserLibrary.UserPlaylist>,
    onOpenPage: (MyPage) -> Unit,
    onOpenContainer: (UserLibrary.RecentContainer) -> Unit,
    onResumeProgram: (OnlineSong) -> Unit,
    onOpenUserPlaylist: (UserLibrary.UserPlaylist) -> Unit,
    onOpenPlaylist: (OnlinePlaylist) -> Unit,
    onOpenFavoritesTab: (Int) -> Unit,
    onCreatePlaylist: () -> Unit,
    listState: LazyListState,
) {
    val context = LocalContext.current
    val downloads by DownloadCenter.records.collectAsStateWithLifecycle()
    // 首页的计数、顺序播放和随机播放都取自「最近播放 → 单曲」。
    val music = remember(recentSongs) { recentSongs.musicOnly() }
    // 最近节目卡：按平台与听书专辑去重，点击续听最后章节。
    val recentPrograms = recentSongs
        .filter { it.isBookChapter }
        .distinctBy { BookListeningProgress.bookIdentity(it) ?: (it.source to it.uid) }
        .take(3)
    val recentTotal = recentEntryCount(recentSongs, recentContainers)
    val containers = recentContainers.take(12)
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    LazyColumn(
        state = listState,
        overscrollEffect = rememberListEdgeEffect(),
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = chromeContentPadding(PaddingValues(top = 6.dp, bottom = 24.dp)),
    ) {
        item("library-shortcuts") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val tablet = maxWidth >= 560.dp
                val horizontal = maxWidth >= 840.dp * scale
                val playlistWeight = if (maxWidth < 224.dp * scale) 1.6f else 1f
                Row(
                    Modifier.fillMaxWidth().testTag("library-shortcuts")
                        .then(if (tablet) Modifier.libraryPanel().padding(vertical = 12.dp) else Modifier),
                    verticalAlignment = Alignment.Top,
                ) {
                    QuickEntry(DuotoneIcons.Heart, MenuTone.Coral, "收藏", favoriteTotal, horizontal) { onOpenFavoritesTab(0) }
                    QuickEntry(DuotoneIcons.History, MenuTone.Royal, "最近", recentTotal, horizontal) { onOpenPage(MyPage.Recents) }
                    QuickEntry(DuotoneIcons.Playlist, MenuTone.Teal, "自建歌单", userPlaylists.size, horizontal,
                        weight = playlistWeight) { onOpenPage(MyPage.UserPlaylists) }
                    QuickEntry(DuotoneIcons.Download, MenuTone.Purple, "下载", downloads.size, horizontal) { onOpenPage(MyPage.Downloads) }
                }
            }
        }

        if (recentTotal > 0) {
            item("library-recent") {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val tablet = maxWidth >= 560.dp
                    val gap = if (tablet) 14.dp else 10.dp
                    val extra = if (music.isEmpty()) 0.dp else if (tablet) 32.dp else 12.dp
                    val minCard = (if (tablet) 128.dp else 104.dp) + 56.dp * (scale - 1f)
                    val columns = ((maxWidth + gap - extra) / (minCard + gap)).toInt().coerceIn(1, 6)
                    val width = ((maxWidth - gap * (columns - 1) - extra) / columns).coerceAtMost(164.dp * scale)
                    val height = width.coerceIn(118.dp + 80.dp * (scale - 1f), 154.dp * scale)
                    Column(Modifier.padding(bottom = if (tablet) 10.dp else 4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("最近播放", Modifier.weight(1f), fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold, color = TextMain)
                            if (music.isNotEmpty()) {
                                IconButton(onClick = {
                                    PlaybackController.playQueue(context, music.shuffled().toUiTracks(), 0)
                                }) {
                                    Icon(MeloraIcons.Shuffle, "随机播放最近单曲", Modifier.size(20.dp), tint = TextSub)
                                }
                            }
                            Row(
                                Modifier.clip(RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button, onClickLabel = "查看全部最近播放") { onOpenPage(MyPage.Recents) }
                                    .heightIn(min = 48.dp).padding(start = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("全部 $recentTotal", fontSize = 13.sp, color = TextSub)
                                Icon(MeloraIcons.ChevronRight, null, Modifier.size(15.dp), tint = TextSub)
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            if (music.isNotEmpty()) {
                                item(key = "recent-songs") {
                                    RecentAggregateCard(
                                        songs = music,
                                        width = width + extra, height = height,
                                        onOpenRecents = { onOpenPage(MyPage.Recents) },
                                        onPlay = { PlaybackController.playQueue(context, music.toUiTracks(), 0) },
                                    )
                                }
                            }
                            itemsIndexed(containers, key = { _, item -> item.key }) { _, container ->
                                // 推荐/榜单类容器本身没有封面或只有品牌色图：优先用容器第一首歌的封面，并回写持久化
                                val derivedSong = remember(container.key, container.img) { containerCoverSong(container) }
                                val derivedCover = rememberOnlineSongCover(derivedSong, enabled = true)
                                val derived = derivedCover ?: derivedSong?.img
                                val preferDerived = container.kind == "daily" || container.kind == "guess" || container.kind == "board"
                                val cover = if (preferDerived) (derived ?: container.img) else (container.img ?: derived)
                                LaunchedEffect(cover) {
                                    if (!cover.isNullOrBlank() && cover != container.img) {
                                        UserLibrary.enqueueWrite {
                                            val current = UserLibrary.recentContainers.value.firstOrNull { it.key == container.key }
                                            if (current != null && current.img == container.img) {
                                                UserLibrary.updateContainerCover(container.key, cover)
                                            }
                                        }
                                    }
                                }
                                RecentContainerCard(
                                    modifier = Modifier.size(width, height),
                                    name = container.name,
                                    label = containerLabel(container.kind),
                                    cover = cover,
                                    coverKind = if (cover != null && cover == derived) CoverKind.Song else container.coverKind,
                                    onClick = { onOpenContainer(container) },
                                )
                            }
                            itemsIndexed(recentPrograms, key = { _, song -> "p:${song.uid}" }) { _, song ->
                                val progress = rememberBookResumePoint(song)
                                val cover = rememberOnlineSongCover(progress.song, enabled = true)
                                RecentContainerCard(
                                    modifier = Modifier.size(width, height),
                                    name = progress.song.albumName.ifBlank { progress.song.name },
                                    label = if (progress.completed) "本集已听完" else if (progress.positionMs > 0) {
                                        "续听 · ${com.leyu.melora.playback.local.LocalSong.formatDuration(progress.positionMs / 1000)}"
                                    } else chapterTitle(progress.song),
                                    cover = cover ?: progress.song.img,
                                    coverKind = CoverKind.Book,
                                    program = true,
                                    onClick = { onResumeProgram(progress.song) },
                                )
                            }
                        }
                    }
                }
            }
        }

        item("library-sections") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gap = if (maxWidth >= 560.dp) 16.dp else 12.dp
                val minWidth = 304.dp * scale
                val columns = ((maxWidth + gap) / (minWidth + gap)).toInt().coerceIn(1, 3)
                val coverSize = when (columns) {
                    3 -> 52.dp
                    2 -> 60.dp
                    else -> 48.dp
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    maxItemsInEachRow = columns,
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    val section = Modifier.weight(1f)
                        .then(if (columns > 1) Modifier.fillMaxRowHeight() else Modifier)
                        .libraryPanel()
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                    CreatedPlaylistPreview(section, coverSize, userPlaylists, onCreatePlaylist, onOpenUserPlaylist) {
                        onOpenPage(MyPage.UserPlaylists)
                    }
                    if (favoriteCollections.isNotEmpty()) {
                        FavoritePreview(section.testTag("library-playlists"), coverSize, "收藏歌单", favoriteCollections, onOpenPlaylist) {
                            onOpenFavoritesTab(1)
                        }
                    }
                    if (favoriteBooks.isNotEmpty()) {
                        FavoritePreview(section.testTag("library-books"), coverSize, "收藏听书", favoriteBooks, onOpenPlaylist) {
                            onOpenFavoritesTab(3)
                        }
                    }
                }
            }
        }
    }
}

private const val LibraryPreviewLimit = 3

@Composable
private fun CreatedPlaylistPreview(
    modifier: Modifier,
    coverSize: Dp,
    playlists: List<UserLibrary.UserPlaylist>,
    onCreatePlaylist: () -> Unit,
    onOpen: (UserLibrary.UserPlaylist) -> Unit,
    onMore: () -> Unit,
) {
    Column(modifier.testTag("library-created")) {
        SectionHeader(
            title = "自建歌单",
            count = playlists.size,
            onMore = onMore,
            trailing = {
                IconButton(onClick = onCreatePlaylist) {
                    Icon(MeloraIcons.Add, "新建歌单", Modifier.size(21.dp), tint = TextSub)
                }
            },
        )
        if (playlists.isEmpty()) {
            PlaylistListRow(
                name = "新建歌单", meta = "创建专属歌单，收藏心动旋律",
                img = null, fallback = MeloraIcons.Add, previewSize = coverSize, onClick = onCreatePlaylist,
            )
        } else {
            playlists.take(LibraryPreviewLimit).forEachIndexed { index, playlist ->
                if (index > 0) PreviewDivider(coverSize)
                val first = playlist.songs.firstOrNull()
                val cover = rememberOnlineSongCover(first, enabled = true)
                PlaylistListRow(
                    name = playlist.name,
                    meta = "${playlist.songs.size} 首歌曲",
                    img = cover ?: first?.img,
                    fallback = DuotoneIcons.Playlist,
                    previewSize = coverSize,
                    onClick = { onOpen(playlist) },
                )
            }
        }
    }
}

@Composable
private fun FavoritePreview(
    modifier: Modifier,
    coverSize: Dp,
    title: String,
    playlists: List<OnlinePlaylist>,
    onOpen: (OnlinePlaylist) -> Unit,
    onMore: () -> Unit,
) {
    Column(modifier) {
        SectionHeader(title, playlists.size, onMore)
        playlists.take(LibraryPreviewLimit).forEachIndexed { index, playlist ->
            if (index > 0) PreviewDivider(coverSize)
            FavoritePlaylistRow(playlist, onOpen, previewSize = coverSize)
        }
    }
}

@Composable
private fun PreviewDivider(coverSize: Dp) {
    Spacer(Modifier.fillMaxWidth().padding(start = coverSize + 12.dp).height(0.6.dp).background(MeloraAppearance.divider))
}

private fun Modifier.libraryPanel(): Modifier {
    val shape = RoundedCornerShape(20.dp)
    return clip(shape).background(CardWhite).border(MeloraAppearance.cardBorder, shape)
}

@Composable
private fun RowScope.QuickEntry(
    icon: ImageVector,
    tone: MenuTone,
    label: String,
    count: Int,
    horizontal: Boolean,
    weight: Float = 1f,
    onClick: () -> Unit,
) {
    val target = Modifier.weight(weight).clip(RoundedCornerShape(14.dp))
        .semantics { stateDescription = count.toString() }
        .clickable(role = Role.Button, onClick = onClick)
    if (horizontal) {
        Row(target.heightIn(min = 56.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            MenuIcon(icon, tone, diameter = 42.dp)
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextMain)
        }
    } else {
        Column(target.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            MenuIcon(icon, tone, diameter = 41.dp)
            Text(label, Modifier.padding(top = 6.dp), fontSize = 13.sp, lineHeight = 19.sp,
                fontWeight = FontWeight.Medium, color = TextMain, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    count: Int,
    onMore: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val showMore = count > LibraryPreviewLimit
    val open = Modifier.clip(RoundedCornerShape(10.dp))
        .clickable(role = Role.Button, onClickLabel = "查看全部$title", onClick = onMore)
        .heightIn(min = 48.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).then(if (showMore) Modifier else open),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false), fontSize = 16.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, color = TextMain)
                Text("$count", Modifier.padding(start = 7.dp), fontSize = 12.sp, color = TextSub)
            }
            if (!showMore && trailing == null) {
                Icon(MeloraIcons.ChevronRight, null, Modifier.size(16.dp), tint = TextSub)
            }
        }
        trailing?.invoke()
        if (showMore) {
            Row(open.padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("更多", fontSize = 12.sp, color = TextSub)
                Icon(MeloraIcons.ChevronRight, null, Modifier.size(15.dp), tint = TextSub)
            }
        }
    }
}

// 只读取最近单曲已有的封面和本地缓存，不为叠放封面发起一批网络请求。
internal fun recentSongCovers(songs: List<OnlineSong>): List<String> = songs.asSequence()
    .mapNotNull(CoverLoader::cachedUrl)
    .filter(::isLoadableArtworkUri)
    .distinct()
    .take(3)
    .toList()

@Composable
private fun RecentAggregateCard(
    songs: List<OnlineSong>,
    width: Dp,
    height: Dp,
    onOpenRecents: () -> Unit,
    onPlay: () -> Unit,
) {
    val covers = remember(songs) { recentSongCovers(songs) }
    val ink = MeloraAppearance.isEInk
    val large = height >= 140.dp
    val background = if (ink) Modifier.libraryPanel() else Modifier.background(
        Brush.linearGradient(listOf(Color(0xFF81ACDA), Color(0xFF28456F))),
    )
    val foreground = if (ink) TextMain else Color.White
    Box(
        Modifier.testTag("library-recent-songs").size(width, height)
            .clip(RoundedCornerShape(17.dp)).then(background)
            .clickable(role = Role.Button, onClick = onOpenRecents),
    ) {
        // 叠放区域不参与测量卡宽，缺图和缓存命中时保持相同的点击区域。
        val side = minOf(height * 0.46f, width * 0.47f)
        val step = side * 0.36f
        val stack = covers.ifEmpty { listOf(rememberOnlineSongCover(songs.first(), enabled = true)) }
        Box(Modifier.align(Alignment.TopCenter).padding(top = height * 0.105f)
            .width(side + step * stack.lastIndex)) {
            for (index in stack.lastIndex downTo 0) {
                SongArtwork(
                    stack[index],
                    Modifier.offset(x = step * index, y = side * (0.04f * index)).size(side)
                        .rotate(if (ink) 0f else -6f + index * 8f)
                        .background(Color(0xFF405D80), RoundedCornerShape(9.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(9.dp)),
                    cornerRadius = 9, crossfade = false,
                )
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 11.dp, end = 43.dp, bottom = 9.dp)) {
            Text("已播歌曲", fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${songs.size} 首", fontSize = 11.sp, lineHeight = 16.sp,
                color = if (ink) TextSub else Color.White.copy(alpha = 0.87f), maxLines = 1)
        }
        Box(
            Modifier.align(Alignment.BottomEnd).size(if (large) 56.dp else 48.dp)
                .clip(CircleShape).clickable(role = Role.Button, onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PlayArrow, "播放全部",
                Modifier.size(if (large) 32.dp else 28.dp).background(foreground, CircleShape).padding(5.dp),
                tint = if (ink) Color.White else Color(0xFF375884))
        }
    }
}

@Composable
private fun RecentContainerCard(
    modifier: Modifier,
    name: String,
    label: String,
    cover: String?,
    coverKind: CoverKind,
    program: Boolean = false,
    onClick: () -> Unit,
) {
    val ink = MeloraAppearance.isEInk
    Box(
        modifier.clip(RoundedCornerShape(17.dp)).background(MeloraAppearance.segmentTrack)
            .then(if (program) Modifier else Modifier.semantics { stateDescription = label })
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = 0, crossfade = false, kind = coverKind)
        val shade = if (ink) Modifier.background(Color.Black) else Modifier.background(
            Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.86f))),
        )
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().then(shade)
            .padding(start = 11.dp, end = 11.dp, top = if (ink) 5.dp else 32.dp, bottom = 10.dp)) {
            Text(name, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                color = Color.White, maxLines = if (program) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (program) Text(label, fontSize = 11.sp, lineHeight = 16.sp,
                color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 最近收听容器类型标签。 */
private fun containerLabel(kind: String): String = when (kind) {
    "book" -> "听书"
    "board" -> "榜单"
    "album" -> "专辑"
    "artist" -> "歌手"
    "daily" -> "每日推荐"
    "guess" -> "猜你喜欢"
    "new" -> "新歌推荐"
    else -> "歌单"
}

private val UserLibrary.RecentContainer.coverKind: CoverKind
    get() = when (kind) {
        "book" -> CoverKind.Book
        "board" -> CoverKind.Board
        "playlist" -> CoverKind.Playlist
        else -> CoverKind.Song
    }

/** 推荐位/榜单类容器的封面兜底：取该容器缓存列表的第一首歌（在线缓存未命中则返回 null）。 */
private fun containerCoverSong(container: UserLibrary.RecentContainer): OnlineSong? = when (container.kind) {
    "board" -> OnlineCache.peek<SongPage>("boardSongsPage.${container.source}.${container.id}")?.list?.firstOrNull()
    else -> RecommendationSongs.entries.firstOrNull { it.kind == container.kind }?.peek()?.firstOrNull()
}

/** 由最近容器恢复真实类型和作者；旧听书裸ID也统一进入章节目录。 */
internal fun playlistFromContainer(container: UserLibrary.RecentContainer): OnlinePlaylist {
    val raw = JSONObject().apply {
        val id = if (container.kind == "book") {
            bookAlbumRef(container.source, container.id)?.playlistId
                ?: canonicalBookId(container.source, container.id)?.let { "book_album_$it" } ?: container.id
        } else container.id
        put("id", id)
        put("kind", container.kind)
        put("author", container.artist)
        put("name", container.name)
        put("source", container.source)
        put("img", container.img ?: "")
    }
    return OnlinePlaylist.from(raw)!!
}

@Composable
private fun PlaylistListRow(
    name: String,
    meta: String,
    img: String?,
    fallback: ImageVector,
    onClick: () -> Unit,
    titlePrefix: @Composable () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
    previewSize: Dp? = null,
    coverKind: CoverKind = CoverKind.Song,
) {
    val preview = previewSize != null
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(
                if (previewSize != null) PaddingValues(vertical = if (previewSize >= 60.dp) 12.dp else 8.dp)
                else PaddingValues(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(previewSize ?: 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (preview) MeloraAppearance.segmentTrack else MeloraAppearance.tintBlue),
            contentAlignment = Alignment.Center,
        ) {
            if (!img.isNullOrBlank() && isLoadableArtworkUri(img)) {
                SongArtwork(img, Modifier.fillMaxSize(), cornerRadius = 10, crossfade = false, kind = coverKind)
            } else {
                Icon(
                    fallback, contentDescription = null,
                    tint = if (preview) TextSub else BrandBlue,
                    modifier = Modifier.size(if (preview) 26.dp else 21.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                titlePrefix()
                Text(
                    name,
                    fontSize = if (preview) 15.sp else 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                meta,
                fontSize = if (preview) 12.sp else 11.sp,
                color = TextSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (trailing != null) trailing() else if (!preview) Icon(
            MeloraIcons.ChevronRight,
            contentDescription = null,
            tint = TextMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

// ---------- 子页框架 ----------

@Composable
private fun SubPageScaffold(
    title: String,
    onBack: () -> Unit,
    onTitleClick: () -> Unit = {},
    expectedTopBarHeight: Dp? = null,
    actions: @Composable () -> Unit = {},
    header: @Composable (@Composable () -> Unit) -> Unit = { it() },
    topBarContent: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    BackHandler(onBack = onBack)
    ChromeScaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeHeaderColor()),
            ) {
                header {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .padding(start = 0.5.dp, end = 0.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack) {
                                Icon(MeloraIcons.Back, contentDescription = "返回", tint = TextMain)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .titleScrollToTop(onTitleClick),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    title,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            actions()
                        }
                        topBarContent()
                    }
                }
            }
        },
        expectedTopBarHeight = expectedTopBarHeight,
        bottomBar = bottomBar,
    ) {
        content()
    }
}

// ---------- 我的收藏子页 ----------

@Composable
internal fun FavoritesPage(
    singleSongs: List<OnlineSong>,
    favoriteCollections: List<OnlinePlaylist>,
    favoriteAlbums: List<UserLibrary.FavoriteAlbum>,
    favoriteArtists: List<UserLibrary.FavoriteArtist>,
    favoriteBooks: List<OnlinePlaylist>,
    favoriteChapters: List<OnlineSong>,
    onBack: () -> Unit,
    onOpenPlaylist: (OnlinePlaylist) -> Unit,
    onOpenAlbum: (UserLibrary.FavoriteAlbum) -> Unit,
    onOpenArtist: (UserLibrary.FavoriteArtist) -> Unit,
    onMoreSong: (OnlineSong) -> Unit,
    tab: Int,
    onTabChange: (Int) -> Unit,
) {
    val context = LocalContext.current
    val selection = remember { SongSelectionState() }
    // 每个收藏分类独立保存滚动位置，切换 Tab 不丢失上下文。
    val listStates = listOf(
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
    )
    val listState = listStates[tab]
    val scrollToTop = rememberFastScrollToTop(listState)
    SubPageScaffold(
        title = "我的收藏",
        onBack = { if (selection.active) selection.finish() else onBack() },
        onTitleClick = scrollToTop,
        header = { normal -> SongSelectionTopBar(selection, singleSongs, normal = normal) },
        topBarContent = {
            TextTabs(
                labels = listOf("单曲", "歌单", "专辑", "听书", "节目", "歌手"),
                modifier = Modifier.widthIn(max = 600.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                counts = listOf(
                    singleSongs.size,
                    favoriteCollections.size,
                    favoriteAlbums.size,
                    favoriteBooks.size,
                    favoriteChapters.size,
                    favoriteArtists.size,
                ),
                selected = tab,
                onSelect = { selection.finish(); onTabChange(it) },
            )
            if (tab == 0 && singleSongs.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayAllPill(modifier = Modifier.heightIn(min = 44.dp), contentPadding = libraryPlayAllPadding) {
                        PlaybackController.playQueue(context, singleSongs.toUiTracks(), 0, "library.favorites")
                    }
                    Spacer(Modifier.weight(1f))
                    SongSelectionButton(onClick = selection::start, modifier = Modifier.size(44.dp))
                }
            }
        },
        bottomBar = { SongBatchActionsBar(selection, singleSongs, removeFavorites = true) },
    ) {
        Box(Modifier.fillMaxSize()) {
                when (tab) {
                    0 -> if (singleSongs.isEmpty()) {
                        EmptyState(
                            "还没有收藏的歌曲\n在歌曲更多菜单中点击收藏",
                            Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                        )
                    } else {
                        val sourceUids = remember(singleSongs) { singleSongs.map(OnlineSong::audioUid) }
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(),
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                        ) {
                            itemsIndexed(singleSongs, key = { index, song -> "${song.uid}:$index" }) { index, song ->
                                OnlineSongRow(
                                    song = song,
                                    showAlbum = true,
                                    isFavorite = true,
                                    selectionMode = selection.active,
                                    selected = song.uid in selection.selectedUids,
                                    onMore = { onMoreSong(song) },
                                    onClick = {
                                        if (selection.active) selection.toggle(song.uid)
                                        else PlaybackController.playFromCollection(
                                            context,
                                            selected = UiTrack.fromOnline(song),
                                            startIndex = index,
                                            queueId = "library.favorites",
                                            sourceUids = sourceUids,
                                        ) { trackIndex -> UiTrack.fromOnline(singleSongs[trackIndex]) }
                                    },
                                )
                            }
                        }
                    }

                    1 -> if (favoriteCollections.isEmpty()) {
                        EmptyState(
                            "还没有收藏的歌单\n在歌单页点击红心收藏",
                            Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                        )
                    } else {
                        PlaylistListColumn(
                            playlists = favoriteCollections,
                            onOpen = onOpenPlaylist,
                            listState = listState,
                        )
                    }

                    2 -> if (favoriteAlbums.isEmpty()) {
                        EmptyState(
                            "还没有收藏的专辑\n在播放页「收录专辑」里点红心收藏",
                            Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                        )
                    } else {
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(),
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = chromeContentPadding(PaddingValues(horizontal = 16.dp, vertical = 6.dp)),
                        ) {
                            items(favoriteAlbums, key = { it.key }) { album ->
                                PlaylistListRow(
                                    name = album.name,
                                    meta = album.artist.ifBlank { "专辑" },
                                    img = album.img,
                                    fallback = DuotoneIcons.Vinyl,
                                    onClick = { onOpenAlbum(album) },
                                )
                            }
                        }
                    }

                    3 -> if (favoriteBooks.isEmpty()) {
                        EmptyState(
                            "还没有收藏的听书\n在听书页点击红心收藏",
                            Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                        )
                    } else {
                        PlaylistListColumn(
                            playlists = favoriteBooks,
                            onOpen = onOpenPlaylist,
                            listState = listState,
                        )
                    }

                    5 -> if (favoriteArtists.isEmpty()) {
                        EmptyState("还没有收藏的歌手\n在艺术家详情页点击红心收藏", Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current))
                    } else {
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(),
                            state = listState,
                            modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = chromeContentPadding(PaddingValues(horizontal = 16.dp, vertical = 6.dp)),
                        ) {
                            items(favoriteArtists, key = { it.key }) { artist ->
                                PlaylistListRow(
                                    name = artist.name, meta = "歌手 · ${platformLabel(artist.source)}", img = artist.img,
                                    fallback = DuotoneIcons.Account,
                                    onClick = { onOpenArtist(artist) },
                                )
                            }
                        }
                    }

                    else -> if (favoriteChapters.isEmpty()) {
                        EmptyState(
                            "还没有收藏的节目\n在章节更多菜单中点击收藏",
                            Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                        )
                    } else {
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(),
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = chromeContentPadding(PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp)),
                        ) {
                            itemsIndexed(favoriteChapters, key = { index, song -> "${song.uid}:$index" }) { _, song ->
                                BookProgramRow(
                                    song = song,
                                    title = song.albumName.ifBlank { song.name },
                                    subtitle = chapterTitle(song),
                                    onClick = { bookAlbumOf(song)?.let(onOpenPlaylist) },
                                    onMore = { onMoreSong(song) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

@Composable
private fun PlaylistListColumn(
    playlists: List<OnlinePlaylist>,
    onOpen: (OnlinePlaylist) -> Unit,
    listState: LazyListState,
) {
    LazyColumn(
        overscrollEffect = rememberListEdgeEffect(),
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = chromeContentPadding(PaddingValues(horizontal = 16.dp, vertical = 6.dp)),
    ) {
        itemsIndexed(playlists, key = { _, item -> "${item.source}_${item.id}" }) { _, playlist ->
            FavoritePlaylistRow(playlist, onOpen)
        }
    }
}

@Composable
private fun FavoritePlaylistRow(
    playlist: OnlinePlaylist,
    onOpen: (OnlinePlaylist) -> Unit,
    previewSize: Dp? = null,
) {
    val preview = previewSize != null
    val meta = if (playlist.isBookAlbum) {
        val subtitle = rememberBookAlbumSubtitle(playlist.source, playlist.id, playlist.author, playlist.total)
        if (preview && playlist.total > 0) "$subtitle · ${playlist.total} 集" else subtitle
    } else listOfNotNull(
        playlist.author.takeIf { it.isNotBlank() },
        playlist.total.takeIf { it > 0 }?.let { "$it 首" },
    ).joinToString(" · ").ifBlank { "歌单" }
    PlaylistListRow(
        name = playlist.name,
        meta = meta,
        img = playlist.img,
        coverKind = playlist.coverKind,
        fallback = when {
            playlist.isBookAlbum -> DuotoneIcons.Headphones
            else -> DuotoneIcons.Playlist
        },
        previewSize = previewSize,
        trailing = if (preview && playlist.isBookAlbum) ({
            val context = LocalContext.current
            CardPlayButton(
                queueId = collectionQueueId(playlist.source, playlist.id, true),
                onPlay = { playOnlinePlaylist(context, playlist) },
                size = 48.dp, iconSize = 20.dp, background = Color.Transparent, tint = BrandBlue,
            )
        }) else null,
        onClick = { onOpen(playlist) },
    )
}

// ---------- 最近播放子页 ----------

private fun recentChapters(songs: List<OnlineSong>): List<OnlineSong> =
    songs.filter { it.isBookChapter }.distinctBy { it.uid }

/** 首页入口采用与最近页「全部」相同口径：单曲、容器和实际收听的章节。 */
internal fun recentEntryCount(songs: List<OnlineSong>, containers: List<UserLibrary.RecentContainer>): Int =
    songs.count { !it.isBookChapter } + containers.size + recentChapters(songs).size

/** 全部数量与四个可见分类相加一致，听书容器不可漏计。 */
internal fun recentTabCounts(songs: Int, collections: Int, books: Int, programs: Int): List<Int> =
    listOf(songs + collections + books + programs, songs, collections, books, programs)

@Composable
internal fun RecentsPage(
    recentSongs: List<OnlineSong>,
    recentContainers: List<UserLibrary.RecentContainer>,
    onBack: () -> Unit,
    onOpenContainer: (UserLibrary.RecentContainer) -> Unit,
    onPlayChapter: (OnlineSong) -> Unit,
    onMoreSong: (OnlineSong) -> Unit,
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // 最近播放的五个分类各自保留滚动位置，切换分类不会重置列表。
    val listStates = listOf(
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
        rememberLazyListState(),
    )
    val listState = listStates[tab]
    val scrollToTop = rememberFastScrollToTop(listState)
    val songs = remember(recentSongs) { recentSongs.musicOnly() }
    val chapters = recentChapters(recentSongs)
    // 容器按类型分流：歌单/榜单/推荐 与 听书专辑
    val collectionContainers = recentContainers.filter { it.kind != "book" }
    val bookContainers = recentContainers.filter { it.kind == "book" }

    val visibleContainers = when (tab) {
        0 -> recentContainers
        2 -> collectionContainers
        3 -> bookContainers
        else -> emptyList()
    }
    val visibleSongs = if (tab == 0 || tab == 1) songs else emptyList()
    val visiblePrograms = if (tab == 0 || tab == 4) chapters else emptyList()

    SubPageScaffold(
        title = "最近播放",
        onBack = onBack,
        onTitleClick = scrollToTop,
        actions = {
            if (recentSongs.isNotEmpty() || recentContainers.isNotEmpty()) {
                Text(
                    "清空",
                    fontSize = 13.sp,
                    color = TextSub,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { submitLibraryWrite { UserLibrary.clearRecents() } }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        },
        topBarContent = {
            TextTabs(
                labels = listOf("全部", "单曲", "歌单专辑", "听书", "节目"),
                counts = recentTabCounts(songs.size, collectionContainers.size, bookContainers.size, chapters.size),
                selected = tab,
                onSelect = { tab = it },
                modifier = Modifier.testTag("recent-tabs"),
            )
        },
    ) {
        // 标题和分类栏高度恒定；摘要属于对应列表，切页时不再触发Scaffold顶栏/正文二次测量。
        if (visibleContainers.isEmpty() && visibleSongs.isEmpty() && visiblePrograms.isEmpty()) {
            EmptyState(
                when (tab) {
                    2 -> "暂无歌单/专辑播放记录"
                    3 -> "暂无听书播放记录"
                    4 -> "暂无节目播放记录"
                    else -> "暂无播放记录"
                },
                Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
            )
        } else key(tab) {
            LazyColumn(
                overscrollEffect = rememberListEdgeEffect(),
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("recent-tab-list"),
                contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
            ) {
                if (tab <= 1) {
                    item(key = "summary", contentType = "section") {
                        RecentSectionTitle(
                            text = if (tab == 0) "最近收听" else "${songs.size} 条记录",
                            leadingIcon = if (tab == 1) DuotoneIcons.History else null,
                            onPlayAll = if (tab == 1) {
                                { PlaybackController.playQueue(context, songs.toUiTracks(), 0) }
                            } else null,
                        )
                    }
                }
                items(visibleContainers, key = { "c:${it.source}:${it.key}" }, contentType = { "container" }) { container ->
                    RecentContainerRow(container, onOpenContainer)
                }
                if (tab == 0 && visibleSongs.isNotEmpty()) {
                    item(key = "songs-section", contentType = "section") { RecentSectionTitle("单曲") }
                }
                itemsIndexed(visibleSongs, key = { index, song -> "s:${song.uid}:$index" }, contentType = { _, _ -> "song" }) { _, song ->
                    OnlineSongRow(
                        song = song,
                        onMore = { onMoreSong(song) },
                        onClick = { PlaybackController.playTrack(context, UiTrack.fromOnline(song)) },
                    )
                }
                if (tab == 0 && visiblePrograms.isNotEmpty()) {
                    item(key = "programs-section", contentType = "section") { RecentSectionTitle("节目") }
                }
                items(visiblePrograms, key = { "b:${it.uid}" }, contentType = { "program" }) { song ->
                    val progress = rememberBookResumePoint(song, chapterOnly = true)
                    BookProgramRow(
                        song = song,
                        title = chapterTitle(song),
                        subtitle = chapterHistorySubtitle(progress),
                        onClick = { onPlayChapter(song) },
                        onMore = { onMoreSong(song) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentSectionTitle(
    text: String,
    leadingIcon: ImageVector? = null,
    onPlayAll: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = "播放记录", tint = TextSub, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, modifier = Modifier.weight(1f), fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, color = TextSub)
        onPlayAll?.let {
            PlayAllPill(contentPadding = libraryPlayAllPadding, onClick = it)
        }
    }
}

/** 全部与分类共用平铺容器行，听书副标题来自作者/主播和已保存的收听进度。 */
@Composable
private fun RecentContainerRow(
    container: UserLibrary.RecentContainer,
    onOpen: (UserLibrary.RecentContainer) -> Unit,
) {
    PlaylistListRow(
        name = container.name,
        meta = if (container.kind == "book") {
            rememberBookAlbumSubtitle(container.source, container.id, container.artist)
        } else containerLabel(container.kind),
        img = container.img,
        coverKind = container.coverKind,
        fallback = if (container.kind == "book") DuotoneIcons.Headphones else DuotoneIcons.Playlist,
        onClick = { onOpen(container) },
    )
}

/** 节目与听书专辑共用行规格；仅保留自己的续听/更多操作。 */
@Composable
private fun BookProgramRow(
    song: OnlineSong,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    val cover = rememberOnlineSongCover(song, enabled = true)
    PlaylistListRow(
        name = title,
        meta = subtitle,
        img = cover ?: song.img,
        coverKind = CoverKind.Book,
        fallback = DuotoneIcons.Headphones,
        onClick = onClick,
        titlePrefix = { SongPlaybackPrefix(isCurrentListSong(song)) },
        trailing = {
            IconButton(onClick = onMore, modifier = Modifier.size(34.dp)) {
                Icon(MeloraIcons.MoreVertical, contentDescription = "更多", tint = TextMuted, modifier = Modifier.size(18.dp))
            }
        },
    )
}

// ---------- 下载记录子页 ----------

@Composable
private fun DownloadsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun pause(id: String) { scope.launch(Dispatchers.IO) { Downloader.pause(context, id) } }
    val records by DownloadCenter.records.collectAsStateWithLifecycle()
    var actionRecordId by remember { mutableStateOf<String?>(null) }
    var addToPlaylistSong by remember { mutableStateOf<OnlineSong?>(null) }
    val listState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(listState)

    val retry: (DownloadCenter.Record) -> Unit = { record ->
        if (record.song != null) {
            if (record.upgradeFrom != null) {
                Downloader.retry(context, record)
            } else {
                PlaybackController.postMessage(context, "开始下载：${record.name}")
                scope.launch {
                    Downloader.retry(context, record).await()
                        .onSuccess { PlaybackController.postMessage(context, it) }
                        .onFailure {
                            val message = downloadFailureMessage(context, it)
                            PlaybackController.postMessage(context, message)
                        }
                }
            }
        }
    }

    SubPageScaffold(
        title = "下载",
        onBack = onBack,
        onTitleClick = scrollToTop,
        expectedTopBarHeight = 64.dp,
        actions = {
            if (records.any { it.status == DownloadCenter.Status.Done || it.status == DownloadCenter.Status.Failed }) {
                Text(
                    "清除记录",
                    fontSize = 13.sp,
                    color = TextSub,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            scope.launch(Dispatchers.IO) {
                                PlaybackController.postMessage(context, if (DownloadCenter.clearFinished())
                                    "已清除结束记录，本地文件仍保留" else "清除记录失败，请检查存储后重试")
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        },
    ) {
        if (records.isEmpty()) {
            EmptyState(
                "暂无下载记录\n在歌曲更多菜单中点击「下载音频」",
                Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
            )
        } else {
            LazyColumn(
                overscrollEffect = rememberListEdgeEffect(),
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = chromeContentPadding(PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp)),
            ) {
                items(records, key = { it.id }) { record ->
                    SwipeToRevealDeleteCard(
                        onDelete = {
                            scope.launch(Dispatchers.IO) {
                                Downloader.delete(context, record)
                                    .onSuccess { PlaybackController.postMessage(context, it) }
                                    .onFailure { PlaybackController.postMessage(context, it.message ?: "删除失败") }
                            }
                        },
                    ) {
                        DownloadRecordCard(
                            record = record,
                            onPause = { pause(record.id) },
                            onResume = { retry(record) },
                            onRetry = { retry(record) },
                            onMore = { actionRecordId = record.id },
                        )
                    }
                }
            }
        }
    }

    records.firstOrNull { it.id == actionRecordId }?.let { record ->
        DownloadRecordSheet(
            record = record,
            onDismiss = { actionRecordId = null },
            onPlay = {
                PlaybackController.playDownloaded(context, record)
                actionRecordId = null
            },
            onPause = {
                pause(record.id)
                actionRecordId = null
            },
            onResume = {
                retry(record)
                actionRecordId = null
            },
            onRetry = {
                retry(record)
                actionRecordId = null
            },
            onDelete = {
                scope.launch(Dispatchers.IO) {
                    Downloader.delete(context, record)
                        .onSuccess { PlaybackController.postMessage(context, it) }
                        .onFailure { PlaybackController.postMessage(context, it.message ?: "删除失败") }
                }
                actionRecordId = null
            },
            onRemoveRecord = {
                scope.launch(Dispatchers.IO) {
                    Downloader.removeRecordOnly(context, record.id)
                        .onSuccess { PlaybackController.postMessage(context, it) }
                        .onFailure { PlaybackController.postMessage(context, it.message ?: "移除记录失败") }
                }
                actionRecordId = null
            },
            onAddToPlaylist = {
                addToPlaylistSong = record.song
                actionRecordId = null
            },
        )
    }

    addToPlaylistSong?.let { song ->
        AddToPlaylistSheet(song) { addToPlaylistSong = null }
    }
}

/** 微信/iOS 风格联动推入滑动容器：卡片与删除按钮整行联动，手势跟手，弹性阻尼 */
@Composable
private fun SwipeToRevealDeleteCard(
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val deleteButtonWidth = 72.dp
    val spacing = 8.dp
    val totalRevealWidth = deleteButtonWidth + spacing
    val totalRevealPx = with(density) { totalRevealWidth.toPx() }
    var offsetX by remember { mutableFloatStateOf(0f) }
    val revealed by remember { derivedStateOf { offsetX < -1f } }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(16.dp)

    fun settle(target: Float) {
        settleJob?.cancel()
        settleJob = scope.launch {
            animate(
                initialValue = offsetX,
                targetValue = target,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            ) { value, _ -> offsetX = value }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds(),
    ) {
        Layout(
            content = {
                // Child 0: 歌曲卡片（占满整个视口宽度）
                Box(
                    modifier = Modifier.clickable(
                        enabled = revealed,
                        onClick = { settle(0f) },
                    ),
                ) {
                    content()
                }

                // Child 1: 红色删除按钮（整行跟随推入）
                Box(
                    modifier = Modifier
                        .width(deleteButtonWidth)
                        .clip(shape)
                        .background(colors.error)
                        .clickable {
                            settleJob?.cancel()
                            offsetX = 0f
                            onDelete()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            DuotoneIcons.Trash,
                            contentDescription = "删除本地文件或下载任务",
                            tint = colors.onError,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "删除",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onError,
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(totalRevealPx, direction) {
                    val tracker = VelocityTracker()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                            val delta = overSlop * direction
                            if (delta >= 0f && offsetX >= 0f) return@awaitHorizontalTouchSlopOrCancellation
                            change.consume()
                            settleJob?.cancel()
                            tracker.resetTracking()
                            tracker.addPosition(down.uptimeMillis, down.position)
                            tracker.addPosition(change.uptimeMillis, change.position)
                            offsetX = (offsetX + delta).coerceIn(-totalRevealPx, 0f)
                        } ?: return@awaitEachGesture
                        val ended = horizontalDrag(drag.id) { change ->
                            val delta = change.positionChange().x * direction
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            offsetX = (offsetX + delta).coerceIn(-totalRevealPx, 0f)
                        }
                        if (ended) {
                            val velocity = tracker.calculateVelocity().x * direction
                            val target = when {
                                velocity < -400f -> -totalRevealPx
                                velocity > 400f -> 0f
                                offsetX < -totalRevealPx * 0.4f -> -totalRevealPx
                                else -> 0f
                            }
                            if (kotlin.math.abs(target - offsetX) < 1f) offsetX = target else settle(target)
                        } else {
                            settle(0f)
                        }
                    }
                },
        ) { measurables, constraints ->
            val cardWidth = constraints.maxWidth
            val deleteWidth = with(density) { deleteButtonWidth.roundToPx() }
            val gap = with(density) { spacing.roundToPx() }

            val cardPlaceable = measurables[0].measure(
                constraints.copy(minWidth = cardWidth, maxWidth = cardWidth),
            )
            val cardHeight = cardPlaceable.height
            val deletePlaceable = measurables[1].measure(
                constraints.copy(
                    minWidth = deleteWidth,
                    maxWidth = deleteWidth,
                    minHeight = cardHeight,
                    maxHeight = cardHeight,
                ),
            )

            layout(cardWidth, cardHeight) {
                val offset = offsetX.roundToInt()
                cardPlaceable.placeRelative(offset, 0)
                deletePlaceable.placeRelative(cardWidth + gap + offset, 0)
            }
        }
    }
}

/** 下载记录卡：整卡不再触发播放，封面只承载暂停、继续与重试快捷操作。 */
@Composable
private fun DownloadRecordCard(
    record: DownloadCenter.Record,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onMore: () -> Unit,
) {
    val resolvedArtwork = rememberOnlineSongCover(record.song, enabled = record.img == null)
    LaunchedEffect(record.id, resolvedArtwork) {
        resolvedArtwork?.let { DownloadCenter.updateArtwork(record.id, it) }
    }
    val artwork = record.img ?: resolvedArtwork

    val shape = RoundedCornerShape(16.dp)
    Surface(
        shape = shape,
        color = CardWhite,
        shadowElevation = 0.dp,
        border = MeloraAppearance.cardBorder,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MeloraAppearance.tintBlue),
                contentAlignment = Alignment.Center,
            ) {
                SongArtwork(artwork, Modifier.fillMaxSize(), cornerRadius = 10)

                // 封面快捷操作遮罩：区分 暂停 / 恢复 / 重试
                when (record.status) {
                    DownloadCenter.Status.Downloading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.38f))
                                .clickable(onClick = onPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Pause,
                                contentDescription = "暂停下载",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    DownloadCenter.Status.Paused -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.45f))
                                .clickable(onClick = onResume),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = "继续下载",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    DownloadCenter.Status.Failed -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.45f))
                                .clickable(onClick = onRetry),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                DuotoneIcons.Reload,
                                contentDescription = "重试下载",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    DownloadCenter.Status.Done -> Unit
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (record.status == DownloadCenter.Status.Failed) {
                        downloadFailureMessage(LocalContext.current, record.detail)
                    } else record.detail,
                    fontSize = 11.sp,
                    color = when (record.status) {
                        DownloadCenter.Status.Failed -> AccentRed
                        DownloadCenter.Status.Paused -> BrandBlue
                        else -> TextSub
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (record.status == DownloadCenter.Status.Downloading) {
                    LinearProgressIndicator(
                        progress = { record.percent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .height(3.dp),
                        color = BrandBlue,
                        trackColor = MeloraAppearance.divider,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            if (record.status == DownloadCenter.Status.Downloading) {
                Text(
                    "${record.percent}%",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = BrandBlue,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            IconButton(onClick = onMore, modifier = Modifier.size(32.dp)) {
                Icon(MeloraIcons.MoreVertical, contentDescription = "更多操作", tint = TextMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** 下载记录操作面板：播放/重试/删除本地文件/移除记录 + 单曲常用操作。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadRecordSheet(
    record: DownloadCenter.Record,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
    onRemoveRecord: () -> Unit,
    onAddToPlaylist: () -> Unit,
) {
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
    val song = record.song
    val isFavorite = song != null && song.uid in favoriteUids
    fun recordPlayback(state: PlayerUiState): Pair<Boolean, Boolean> {
        val current = state.isCurrentDownload(record)
        return current to (current && state.playing)
    }
    val playback = PlaybackController.state
    val initial = remember(record.savedUri) { recordPlayback(playback.value) }
    val updates = remember(record.savedUri) { playback.map(::recordPlayback).distinctUntilChanged() }
    val (isCurrent, isPlaying) = updates.collectAsStateWithLifecycle(initial).value
    val selectedDownloadQuality by MeloraSettings.downloadQuality.collectAsStateWithLifecycle()

    val failed = record.status == DownloadCenter.Status.Failed
    val transferring = record.status == DownloadCenter.Status.Downloading || record.status == DownloadCenter.Status.Paused
    val subtitle = if (failed) downloadFailureMessage(LocalContext.current, record.detail) else record.detail
    MediaActionSheet(
        title = record.name, subtitle = subtitle, cover = song?.img,
        fallback = DuotoneIcons.Download, failed = failed, onDismiss = onDismiss,
    ) { closeSheet ->
        when (record.status) {
            DownloadCenter.Status.Downloading -> SheetAction(DuotoneIcons.Pause, "暂停下载") { closeSheet(onPause) }
            DownloadCenter.Status.Paused -> SheetAction(DuotoneIcons.Playback, "继续下载") { closeSheet(onResume) }
            DownloadCenter.Status.Done -> if (song != null) {
                SheetAction(
                    if (isPlaying) DuotoneIcons.Pause else DuotoneIcons.Playback,
                    if (isPlaying) "暂停播放" else if (isCurrent) "继续播放" else "立即播放",
                ) { closeSheet(onPlay) }
                if (!com.leyu.melora.playback.downloadQualityMatches(record.audioSpec, selectedDownloadQuality)) {
                    SheetAction(DuotoneIcons.Download, "重新下载所选音质", "按下载设置保存，新旧版本分别保留") {
                        closeSheet(onRetry)
                    }
                }
            }
            DownloadCenter.Status.Failed -> if (song != null) {
                SheetAction(DuotoneIcons.Reload, "重试下载") { closeSheet(onRetry) }
            }
        }
        if (failed) {
            val diagnostic = remember(record.detail) { downloadFailureDiagnostic(record.detail) }
            if (diagnostic != null) {
                var expanded by remember(record.id, diagnostic) { mutableStateOf(false) }
                val label = if (expanded) R.string.download_hide_failure_details else R.string.download_show_failure_details
                SheetAction(
                    DuotoneIcons.Info,
                    stringResource(label),
                    subtitle = diagnostic.takeIf { expanded },
                ) { expanded = !expanded }
            }
        }
        if (song != null) {
            SongActions(
                song, null, isFavorite, downloadAllowed = false, includeLibraryActions = true,
                onAdd = { closeSheet(onAddToPlaylist) },
                afterClose = { action -> closeSheet { action(); onDismiss() } },
            )
        }
        if (song != null || transferring) SheetActionDivider()
        if (transferring) {
            SheetAction(
                DuotoneIcons.Trash, "删除下载任务",
                if (record.status == DownloadCenter.Status.Downloading) "停止传输并清理未完成任务" else "清理暂停的下载任务",
                destructive = true,
            ) { closeSheet(onDelete) }
        } else {
            SheetAction(
                DuotoneIcons.Remove, if (failed) "移除失败记录" else "仅移除下载记录",
                if (failed) "仅清理下载列表记录，不触碰本地文件" else "从下载任务列表中清理该记录，保留本地音频文件",
            ) { closeSheet(onRemoveRecord) }
            if (record.hasSavedResource && (record.fileName != null || record.savedUri != null)) {
                SheetAction(
                    DuotoneIcons.Trash, "删除本地文件",
                    if (failed) "删除仍保留的真实音频文件并清理记录" else "删除真实音频文件并同步清理下载记录",
                    destructive = true,
                ) { closeSheet(onDelete) }
            }
        }
    }
}

// ---------- 歌单编辑/新建弹窗 ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistEditSheet(
    initialName: String = "",
    isRename: Boolean = false,
    onImport: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    val focusRequester = remember { FocusRequester() }
    val name = remember(initialName) { TextFieldState(initialText = initialName) }

    val submit = {
        val trimmedName = name.text.trim().toString()
        if (trimmedName.isNotEmpty()) {
            closeSheet {
                onConfirm(trimmedName)
                onDismiss()
            }
        }
    }

    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { MeloraSheetHandle(bottomPadding = 14.dp) },
    ) {
        LaunchedEffect(sheetState) {
            snapshotFlow {
                sheetState.currentValue == SheetValue.Expanded && !sheetState.isAnimationRunning
            }.first { it }
            focusRequester.requestFocus()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            PlaylistSheetHeader(
                icon = if (isRename) DuotoneIcons.Rename else DuotoneIcons.Playlist,
                title = if (isRename) "重命名歌单" else "新建歌单",
                subtitle = if (isRename) "输入新的歌单标题" else "为喜欢的音乐留一个位置",
                onImportClick = onImport.takeUnless { isRename }?.let { onImportClick ->
                    { closeSheet(onImportClick) }
                },
            )
            Spacer(Modifier.height(16.dp))

            // 精致圆角输入胶囊框
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MeloraAppearance.card,
                border = MeloraAppearance.chipBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        state = name,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = TextStyle(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextMain,
                        ),
                        cursorBrush = SolidColor(BrandBlue),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        onKeyboardAction = { submit() },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester),
                        decorator = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (name.text.isEmpty()) {
                                    Text(
                                        text = "歌单名称…",
                                        fontSize = 15.sp,
                                        color = TextSub,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                    if (name.text.isNotEmpty()) {
                        IconButton(
                            onClick = { name.clearText() },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                MeloraIcons.Close,
                                contentDescription = "清空",
                                tint = TextMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // 快捷灵感推荐标签（仅新建时展示）
            if (!isRename) {
                Spacer(Modifier.height(14.dp))
                val suggestions = listOf("我的私藏", "单曲循环", "夜晚微醺", "车载流行", "工作伴听", "宝藏旋律")
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    suggestions.forEach { tag ->
                        Surface(
                            onClick = {
                                name.setTextAndPlaceCursorAtEnd(tag)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = MeloraAppearance.card,
                            border = MeloraAppearance.chipBorder,
                        ) {
                            Text(
                                text = tag,
                                fontSize = 12.sp,
                                color = TextSub,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            PlaylistSheetActions(
                onSecondary = { closeSheet(onDismiss) },
                onConfirm = submit,
                confirmText = if (isRename) "保存修改" else "立即创建",
                confirmEnabled = name.text.isNotBlank(),
            )
        }
    }
}

// ---------- 歌单选项抽屉 ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistMoreSheet(
    playlist: UserLibrary.UserPlaylist,
    onDismiss: () -> Unit,
    onPlayAll: () -> Unit,
    onAddToQueue: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (() -> Unit)? = null,
) {
    MediaActionSheet(
        title = playlist.name, subtitle = "${playlist.songs.size} 首歌曲 · 自建歌单",
        cover = playlist.songs.firstOrNull()?.img, fallback = DuotoneIcons.Playlist, onDismiss = onDismiss,
    ) { closeSheet ->
        if (playlist.songs.isNotEmpty()) {
            SheetAction(DuotoneIcons.Playback, "播放全部") { closeSheet { onDismiss(); onPlayAll() } }
            SheetAction(MeloraIcons.Queue, "添加全部歌曲到播放队列", "追加到队列末尾，不打断当前播放") {
                closeSheet { onDismiss(); onAddToQueue() }
            }
        }
        SheetAction(DuotoneIcons.Rename, "重命名歌单", showArrow = true) {
            closeSheet { onDismiss(); onRename() }
        }
        if (playlist.importSource != null && onUpdate != null) {
            SheetAction(DuotoneIcons.Reload, "从原歌单更新", "先读取完整歌单，预览差异后确认", showArrow = true) {
                closeSheet { onDismiss(); onUpdate() }
            }
        }
        SheetActionDivider()
        SheetAction(DuotoneIcons.Trash, "删除歌单", "彻底删除此歌单及其收录记录", destructive = true) {
            closeSheet { onDismiss(); onDelete() }
        }
    }
}

// ---------- 删除歌单确认弹窗 ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistDeleteConfirmSheet(
    playlist: UserLibrary.UserPlaylist,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { MeloraSheetHandle(color = MeloraAppearance.divider, topPadding = 8.dp, bottomPadding = 4.dp) },
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(DuotoneIcons.Trash, null, tint = AccentRed, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(12.dp))
            Text(
                text = "删除歌单",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = TextMain,
            )
            Text(
                text = "确定要删除歌单「${playlist.name}」吗？\n包含 ${playlist.songs.size} 首歌曲，此操作不可撤销。",
                fontSize = 13.sp,
                color = TextSub,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 6.dp, bottom = 22.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MeloraAppearance.softFill,
                    border = MeloraAppearance.chipBorder,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clickable(onClick = { closeSheet(onDismiss) }),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("取消", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TextSub)
                    }
                }
                Surface(
                    onClick = { closeSheet(onConfirm) },
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("确认删除", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

// ---------- 自建歌单子页 ----------

@Composable
private fun UserPlaylistsPage(
    playlists: List<UserLibrary.UserPlaylist>,
    onBack: () -> Unit,
    onOpen: (UserLibrary.UserPlaylist) -> Unit,
    onCreate: () -> Unit,
    onImport: () -> Unit,
    onRename: (UserLibrary.UserPlaylist) -> Unit,
    onUpdate: (UserLibrary.UserPlaylist) -> Unit,
    onDelete: (UserLibrary.UserPlaylist) -> Unit,
) {
    val context = LocalContext.current
    var moreTarget by remember { mutableStateOf<UserLibrary.UserPlaylist?>(null) }
    val listState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(listState)

    SubPageScaffold(
        title = "自建歌单",
        onBack = onBack,
        onTitleClick = scrollToTop,
        expectedTopBarHeight = 64.dp,
        actions = {
            IconButton(onClick = onImport) {
                Icon(DuotoneIcons.Link, contentDescription = "导入歌单", tint = BrandBlue)
            }
            IconButton(onClick = onCreate) {
                Icon(MeloraIcons.Add, contentDescription = "新建歌单", tint = BrandBlue)
            }
        },
    ) {
        if (playlists.isEmpty()) {
            EmptyState(
                "还没有自建歌单\n可从右上角新建或导入",
                Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
            )
        } else {
            LazyColumn(
                overscrollEffect = rememberListEdgeEffect(),
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = chromeContentPadding(PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp)),
            ) {
                itemsIndexed(playlists, key = { _, item -> item.id }) { _, playlist ->
                    val first = playlist.songs.firstOrNull()
                    val cover = rememberOnlineSongCover(first, enabled = true)
                    Surface(
                        onClick = { onOpen(playlist) },
                        shape = RoundedCornerShape(18.dp),
                        color = CardWhite,
                        shadowElevation = 0.dp,
                        border = MeloraAppearance.cardBorder,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MeloraAppearance.tintBlue),
                                contentAlignment = Alignment.Center,
                            ) {
                                val img = cover ?: first?.img
                                if (!img.isNullOrBlank() && isLoadableArtworkUri(img)) {
                                    SongArtwork(img, Modifier.fillMaxSize(), cornerRadius = 10)
                                } else {
                                    Icon(DuotoneIcons.Playlist, contentDescription = null, tint = BrandBlue, modifier = Modifier.size(21.dp))
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(playlist.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TextMain)
                                Text("${playlist.songs.size} 首歌曲", fontSize = 11.sp, color = TextSub, modifier = Modifier.padding(top = 2.dp))
                            }
                            IconButton(onClick = { moreTarget = playlist }) {
                                Icon(MeloraIcons.MoreVertical, contentDescription = "更多选项", tint = TextMuted, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    moreTarget?.let { target ->
        PlaylistMoreSheet(
            playlist = target,
            onDismiss = { moreTarget = null },
            onPlayAll = {
                if (target.songs.isNotEmpty()) {
                    PlaybackController.playQueue(context, target.songs.toUiTracks(), 0, userPlaylistQueueId(target.id))
                }
            },
            onAddToQueue = { PlaybackController.addToQueue(context, target.songs.toUiTracks()) },
            onRename = { onRename(target) },
            onUpdate = { onUpdate(target) },
            onDelete = { onDelete(target) },
        )
    }
}

// ---------- 自建歌单详情 ----------

/** 自建歌单整单播放的队列身份，供详情页识别“本歌单正在播放”。 */
private fun userPlaylistQueueId(id: String) = "user_playlist.$id"

@Composable
private fun UserPlaylistDetail(
    playlist: UserLibrary.UserPlaylist,
    onBack: () -> Unit,
    onRename: (UserLibrary.UserPlaylist) -> Unit,
    onUpdate: (UserLibrary.UserPlaylist) -> Unit,
    onDelete: (UserLibrary.UserPlaylist) -> Unit,
) {
    val context = LocalContext.current
    val playlists by UserLibrary.playlists.collectAsStateWithLifecycle()
    val current = playlists.firstOrNull { it.id == playlist.id } ?: playlist
    var pendingRemoval by remember(current.id) { mutableStateOf<OnlineSong?>(null) }
    fun removeSong(song: OnlineSong) {
        submitLibraryWrite { UserLibrary.removeFromPlaylist(current.id, song.uid) }
    }
    val songs = current.songs
    val sourceUids = remember(songs) { songs.map(OnlineSong::audioUid) }
    val listState = key(current.id) { rememberLazyListState() }
    val scrollToTop = rememberFastScrollToTop(listState)
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }
    var showMoreMenu by remember { mutableStateOf(false) }
    val queueId = userPlaylistQueueId(current.id)
    val (queueActive, queuePlaying) = rememberQueuePlayback(queueId)
    val playButton = collectionPlayButton(queueActive, queuePlaying, canResume = false, resumeLabel = "继续播放")
    // 系统返回手势先退出二级歌单页，而不是直接退出应用
    BackHandler(onBack = onBack)

    ChromeScaffold(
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
                    Icon(MeloraIcons.Back, contentDescription = "返回", tint = TextMain)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .titleScrollToTop(scrollToTop),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        current.name,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (songs.isNotEmpty()) {
                    ChromeActionSurface(
                        onClick = {
                            if (playButton.intent == CollectionPlayIntent.Toggle) PlaybackController.toggle()
                            else PlaybackController.playQueue(context, songs.toUiTracks(), 0, queueId)
                        },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (playButton.pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = BrandBlue,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                playButton.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = BrandBlue,
                            )
                        }
                    }
                }
                IconButton(onClick = { showMoreMenu = true }) {
                    Icon(MeloraIcons.MoreVertical, contentDescription = "歌单选项", tint = TextMain, modifier = Modifier.size(20.dp))
                }
            }
        },
    ) {
        if (songs.isEmpty()) {
            EmptyState(
                "歌单还是空的\n在歌曲更多菜单中添加到歌单",
                Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
            )
        } else {
            LazyColumn(
                overscrollEffect = rememberListEdgeEffect(),
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
            ) {
                itemsIndexed(songs, key = { index, song -> "${song.uid}:$index" }) { index, song ->
                    OnlineSongRow(
                        song = song,
                        showAlbum = true,
                        onMore = { moreSong = song },
                        onRemoveFromPlaylist = { pendingRemoval = song },
                        onClick = {
                            PlaybackController.playFromCollection(
                                context,
                                selected = UiTrack.fromOnline(song),
                                startIndex = index,
                                queueId = queueId,
                                sourceUids = sourceUids,
                            ) { trackIndex -> UiTrack.fromOnline(songs[trackIndex]) }
                        },
                    )
                }
            }
        }
    }

    if (showMoreMenu) {
        PlaylistMoreSheet(
            playlist = current,
            onDismiss = { showMoreMenu = false },
            onPlayAll = {
                if (songs.isNotEmpty()) {
                    PlaybackController.playQueue(context, songs.toUiTracks(), 0, queueId)
                }
            },
            onAddToQueue = { PlaybackController.addToQueue(context, songs.toUiTracks()) },
            onRename = { onRename(current) },
            onUpdate = { onUpdate(current) },
            onDelete = {
                onDelete(current)
            },
        )
    }

    pendingRemoval?.let { song ->
        MeloraAlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("从歌单移除", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextMain) },
            text = { Text("将《${song.name}》从「${current.name}」移除？", fontSize = 14.sp, color = TextSub) },
            confirmButton = {
                TextButton(onClick = { pendingRemoval = null; removeSong(song) }) { Text("移除", color = AccentRed) }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("取消", color = TextSub) } },
            containerColor = CardWhite,
        )
    }
    moreSong?.let { song ->
        SongMoreSheet(
            song,
            onDismiss = { moreSong = null },
            onRemoveFromPlaylist = { removeSong(song) },
        )
    }
}
