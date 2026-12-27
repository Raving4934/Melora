package com.leyu.melora.ui.my

import com.leyu.melora.ui.theme.currentWindowLayout
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.formatCacheBytes
import com.leyu.melora.playback.AudioSpecification
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import java.time.LocalDate
import java.time.Instant
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.ChromeBackButton
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.chromeActionTint
import com.leyu.melora.ui.common.isPhonePortrait
import com.leyu.melora.ui.common.OnHomeListReselect
import com.leyu.melora.ui.common.horizontalEdgeFade
import com.leyu.melora.ui.common.rememberListEdgeEffect
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import com.leyu.melora.ui.common.responsiveGridColumns
import com.leyu.melora.ui.common.CoverPlayButton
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
import com.leyu.melora.ui.common.MeloraSheetActionBar
import com.leyu.melora.ui.common.MeloraSheetHandle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.bookAlbumOf
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.ui.common.chapterTitle
import com.leyu.melora.ui.common.rememberBookAlbumSubtitle
import com.leyu.melora.ui.common.rememberBookAlbumSummary
import com.leyu.melora.ui.common.rememberBookResumePoint
import com.leyu.melora.ui.common.chapterHistorySubtitle
import com.leyu.melora.ui.common.chapterHistoryStatus
import com.leyu.melora.ui.common.rememberSheetDismiss
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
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
import com.leyu.melora.ui.common.findPlaylistDetail
import com.leyu.melora.ui.common.restorePlaylistDetail
import com.leyu.melora.ui.common.savePlaylistDetail
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.RecommendationSongs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.draw.alpha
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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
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
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.leyu.melora.R
import com.leyu.melora.playback.DownloadCenter
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.Downloader
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.LibraryPlaybackSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.RecentCategory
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
import com.leyu.melora.ui.common.CollectionDetailBanner
import com.leyu.melora.ui.common.CollectionDetailMaxWidth
import com.leyu.melora.ui.common.CollectionDetailSidePadding
import com.leyu.melora.ui.common.CollectionSongSearch
import com.leyu.melora.ui.common.DividerSoft
import com.leyu.melora.ui.common.FilteredSongs
import com.leyu.melora.ui.common.SongActionWidth
import com.leyu.melora.ui.common.collectionPanel
import com.leyu.melora.ui.common.usesWideCollectionDetail
import com.leyu.melora.ui.common.SongBatchActionsBar
import com.leyu.melora.ui.common.SongSelectionButton
import com.leyu.melora.ui.common.SongSelectionTopBar
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.AddToPlaylistSheet
import com.leyu.melora.ui.common.useLandscapeDetailActions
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
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.AccentRed
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.MeloraConfirmSheet
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.OnlineSongsPage
import com.leyu.melora.ui.common.OnlineSongRow
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.MediaActionSheet
import com.leyu.melora.ui.common.SheetAction
import com.leyu.melora.ui.common.SheetActionDivider
import com.leyu.melora.ui.common.SongActions
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.CoverImage
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.RecentCoverSnapshot
import com.leyu.melora.ui.common.preferredLocalArtwork
import com.leyu.melora.ui.common.rememberLocalThumbnail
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
import com.leyu.melora.ui.theme.DarkGlass
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

private sealed interface LibraryDetail {
    data class Playlist(val value: OnlinePlaylist) : LibraryDetail
    data class UserPlaylist(val value: UserLibrary.UserPlaylist) : LibraryDetail
    data class Album(val value: UserLibrary.FavoriteAlbum) : LibraryDetail
    data class Artist(val value: UserLibrary.FavoriteArtist) : LibraryDetail
    data class Recent(val value: UserLibrary.RecentContainer) : LibraryDetail
}

private fun LibraryDetail.contentKey(): Any = when (this) {
    is LibraryDetail.Playlist -> listOf("playlist", value.source, value.id, value.isBookAlbum)
    is LibraryDetail.UserPlaylist -> "owned:${value.id}"
    is LibraryDetail.Album -> "album:${value.key}"
    is LibraryDetail.Artist -> "artist:${value.key}"
    is LibraryDetail.Recent -> "recent:${value.key}"
}

/** 自建、收藏及最近记录从已初始化的用户库还原，只保存各条记录的标识。 */
private fun libraryDetailSaver(
    userPlaylists: List<UserLibrary.UserPlaylist>,
    favoritePlaylists: List<OnlinePlaylist>,
    favoriteAlbums: List<UserLibrary.FavoriteAlbum>,
    favoriteArtists: List<UserLibrary.FavoriteArtist>,
    recentContainers: List<UserLibrary.RecentContainer>,
) = listSaver<LibraryDetail?, String>(
    save = { target ->
        when (target) {
            null -> emptyList()
            is LibraryDetail.Playlist -> listOf("playlist", target.value.savePlaylistDetail().toString())
            is LibraryDetail.UserPlaylist -> listOf("owned", target.value.id)
            is LibraryDetail.Album -> listOf("album", target.value.key)
            is LibraryDetail.Artist -> listOf("artist", target.value.key)
            is LibraryDetail.Recent -> listOf("recent", target.value.key)
        }
    },
    restore = restore@{ saved ->
        val key = saved.getOrNull(1) ?: return@restore null
        when (saved.firstOrNull()) {
            "playlist" -> runCatching {
                restorePlaylistDetail(JSONObject(key))?.let { route ->
                    LibraryDetail.Playlist(favoritePlaylists.findPlaylistDetail(route) ?: route)
                }
            }.getOrNull()
            "owned" -> userPlaylists.firstOrNull { it.id == key }?.let { LibraryDetail.UserPlaylist(it) }
            "album" -> favoriteAlbums.firstOrNull { it.key == key }?.let { LibraryDetail.Album(it) }
            "artist" -> favoriteArtists.firstOrNull { it.key == key }?.let { LibraryDetail.Artist(it) }
            "recent" -> recentContainers.firstOrNull { it.key == key }?.let { LibraryDetail.Recent(it) }
            else -> null
        }
    },
)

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
    reselectRequest: Int = 0,
) {
    val context = LocalContext.current
    val hubListState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(hubListState)
    val favoriteSongs by UserLibrary.favorites.collectAsStateWithLifecycle()
    val recentSongs by UserLibrary.recents.collectAsStateWithLifecycle()
    val favoritePlaylists by UserLibrary.favoritePlaylists.collectAsStateWithLifecycle()
    val userPlaylists by UserLibrary.playlists.collectAsStateWithLifecycle()
    val favoriteAlbums by UserLibrary.favoriteAlbums.collectAsStateWithLifecycle()
    val favoriteArtists by UserLibrary.favoriteArtists.collectAsStateWithLifecycle()
    val recentContainers by UserLibrary.recentContainers.collectAsStateWithLifecycle()
    // 收藏集按类型分流：有声专辑进"听书"，其余歌单进"歌单"；音乐专辑单独存储。
    val (favoriteBooks, favoriteCollections) = remember(favoritePlaylists) {
        favoritePlaylists.partition { it.isBookAlbum }
    }
    // 收藏的歌曲按类型分流：普通单曲 / 听书节目（章节）
    val (favoriteChapters, singleSongs) = remember(favoriteSongs) {
        favoriteSongs.partition { it.isBookChapter }
    }

    var page by rememberSaveable(stateSaver = enumNameSaver<MyPage?>(MyPage.entries)) {
        mutableStateOf<MyPage?>(null)
    }
    var favoritesTab by rememberSaveable { mutableIntStateOf(0) }
    var detail by rememberSaveable(stateSaver = libraryDetailSaver(
        userPlaylists, favoritePlaylists, favoriteAlbums, favoriteArtists, recentContainers,
    )) { mutableStateOf<LibraryDetail?>(null) }
    OnHomeListReselect(reselectRequest, hubListState, page != null || detail != null) {
        page = null
        detail = null
    }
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

    val openContainer: (UserLibrary.RecentContainer) -> Unit = { container ->
        detail = LibraryDetail.Recent(container)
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

    DetailPageHost(target = detail, modifier = modifier, contentKey = LibraryDetail::contentKey, detail = { target ->
        when (target) {
            is LibraryDetail.Playlist -> PlaylistDetailContent(target.value, onBack = { detail = null })
            is LibraryDetail.UserPlaylist -> UserPlaylistDetail(
                playlist = target.value, onBack = { detail = null }, onRename = { playlistToRename = it },
                onUpdate = { playlistToUpdate = it },
                onDelete = { playlistToDelete = it },
            )
            is LibraryDetail.Album -> with(target.value) {
                SongsCollectionPage(albumCollection(name, artist, source, img, albumId), onBack = { detail = null })
            }
            is LibraryDetail.Artist -> with(target.value) {
                SongsCollectionPage(artistCollection(name, source, img), onBack = { detail = null })
            }
            is LibraryDetail.Recent -> RecentContainerDetail(target.value, onBack = { detail = null })
        }
    }) {
        DetailPageHost(target = page, contentKey = MyPage::name, detail = { visiblePage ->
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
                    onOpenAlbum = { detail = LibraryDetail.Album(it) },
                    onOpenArtist = { detail = LibraryDetail.Artist(it) },
                    onMoreSong = { moreSong = it },
                )
                MyPage.Recents -> RecentsPage(
                    recentSongs = recentSongs,
                    recentContainers = recentContainers,
                    onBack = { page = null },
                    onOpenContainer = openContainer,
                    onPlayChapter = playRecentChapter,
                    onMoreSong = { moreSong = it },
                    onResumeBook = resumeProgram,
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
            val titleHeight = chromeTitleHeight()
            ChromeScaffold(
                expectedTopBarHeight = titleHeight,
                topBar = {
                    Row(
                        Modifier.fillMaxWidth().height(titleHeight).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onOpenDrawer != null) {
                            IconButton(onClick = onOpenDrawer) {
                                Icon(MeloraIcons.Menu, "打开侧栏", tint = TextMain)
                            }
                        }
                        Box(
                            Modifier.weight(1f).fillMaxHeight().padding(start = if (onOpenDrawer == null) 12.dp else 4.dp)
                                .titleScrollToTop(scrollToTop),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            ChromeTitle("我的列表", primary = true)
                        }
                        if (onSettings != null) {
                            IconButton(onClick = onSettings) {
                                Icon(MeloraIcons.SettingsOutline, "设置", tint = chromeActionTint())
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
    if (music.isEmpty()) {
        val shared = LocalSongListState.current
        SideEffect { shared.recentCovers = null }
    }
    // 最近节目卡：按平台与听书专辑去重，点击续听最后章节。
    val recentPrograms = remember(recentSongs) {
        recentSongs.asSequence()
            .filter { it.isBookChapter }
            .distinctBy(::recentProgramKey)
            .take(3).toList()
    }
    val recentTotal = remember(recentSongs, recentContainers) { recentEntryCount(recentSongs, recentContainers) }
    val containers = remember(recentContainers) { recentContainers.take(12) }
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
                                    .pageLink(onClickLabel = "查看全部最近播放") { onOpenPage(MyPage.Recents) }
                                    .heightIn(min = 48.dp).padding(start = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("全部 $recentTotal", fontSize = 13.sp, color = TextSub)
                                Icon(MeloraIcons.ChevronRight, null, Modifier.size(15.dp), tint = TextSub)
                            }
                        }
                        val recentInk = MeloraAppearance.isEInk
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            if (music.isNotEmpty()) {
                                item(key = "recent-songs") {
                                    RecentAggregateCard(
                                        songs = music,
                                        width = width + extra, height = height,
                                        onOpenRecents = { onOpenPage(MyPage.Recents) },
                                        onPlay = { PlaybackController.playQueue(context, music.toUiTracks(), 0, "library.recents") },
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
                                    modifier = Modifier.size(width, height).animateItem(
                                        fadeInSpec = if (recentInk) null else tween(180),
                                        placementSpec = if (recentInk) null else spring(dampingRatio = 0.9f, stiffness = 420f),
                                        fadeOutSpec = if (recentInk) null else tween(140),
                                    ),
                                    name = container.name,
                                    label = containerLabel(container.kind),
                                    cover = cover,
                                    coverKind = if (cover != null && cover == derived) CoverKind.Song else container.coverKind,
                                    onClick = { onOpenContainer(container) },
                                )
                            }
                            itemsIndexed(recentPrograms, key = { _, song -> recentProgramKey(song) }) { _, song ->
                                val progress = rememberBookResumePoint(song)
                                val cover = rememberOnlineSongCover(progress.song, enabled = true)
                                RecentContainerCard(
                                    modifier = Modifier.size(width, height).animateItem(
                                        fadeInSpec = if (recentInk) null else tween(180),
                                        placementSpec = if (recentInk) null else spring(dampingRatio = 0.9f, stiffness = 420f),
                                        fadeOutSpec = if (recentInk) null else tween(140),
                                    ),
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
                img = null, fallback = MeloraIcons.Add, previewSize = coverSize,
                modifier = Modifier.clickable(onClick = onCreatePlaylist),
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
                    modifier = Modifier.pageLink { onOpen(playlist) },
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
        .pageLink(onClick = onClick)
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
        .pageLink(onClickLabel = "查看全部$title", onClick = onMore)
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

private const val RecentCoverCount = 3

// 最近三首实时补图，每次失败再顺延一首，最多再试一组。其余历史仅复用已有地址。
internal fun recentSongCovers(
    songs: List<OnlineSong>,
    live: List<String?> = emptyList(),
    failed: Set<String> = emptySet(),
): List<String> = songs.asSequence()
    .mapIndexedNotNull { index, song -> if (index < live.size) live[index] else CoverLoader.cachedUrl(song) }
    .filter(::isLoadableArtworkUri)
    .distinct()
    .take(RecentCoverCount * 2)
    .filterNot { it in failed }
    .take(RecentCoverCount)
    .toList()

// 显示中的组合只在整组替换图准备好后切换。只有在本页看到播放记录换歌时才移动。
internal data class RecentCoverStack(
    val firstSong: String,
    val urls: List<String>,
    val moving: Boolean = false,
) {
    fun update(first: String, candidates: List<String>, loaded: Collection<String>): RecentCoverStack {
        if (candidates == urls) return if (first == firstSong) this else RecentCoverStack(first, urls)
        if (candidates.any { it !in urls && it !in loaded }) return this
        return RecentCoverStack(first, candidates, moving = first != firstSong && urls.isNotEmpty())
    }
}

@Composable
private fun RecentSongArtwork(songs: List<OnlineSong>, side: Dp, modifier: Modifier) {
    val shared = LocalSongListState.current
    val ink = MeloraAppearance.isEInk
    val context = LocalContext.current
    val history = remember(songs) { songs.map { it.audioUid } }
    // 只在卡片重新进入组合时恢复。历史已换或有图被淘汰时，不拼接新旧两组残图。
    val restored = remember {
        val saved = shared.recentCovers?.takeIf { it.history == history } ?: return@remember null
        val cache = SingletonImageLoader.get(context).memoryCache
        saved.takeIf { it.keys.values.all { key -> cache?.get(key) != null } }
    }
    val first = history.first()
    val initial = restored?.keys.orEmpty()
    var previous by remember { mutableStateOf(RecentCoverStack(first, initial.keys.toList())) }
    val loaded = remember { mutableStateMapOf<String, MemoryCache.Key?>().apply { putAll(initial) } }
    var failed by remember(songs) { mutableStateOf(emptySet<String>()) }
    val limit = RecentCoverCount + failed.size.coerceAtMost(RecentCoverCount)
    var pendingLocal = false
    val live = songs.take(limit).map { song ->
        key(song.audioUid) {
            if (song.source == LocalSong.SOURCE) {
                val local = remember(song, shared.localSongs.value) { LocalMediaStore.matchSong(song) }
                val playing = shared.currentTrack.value?.takeIf { it.audioUid == song.audioUid }
                if (local == null) playing?.artwork ?: song.img else {
                    val thumbnail = rememberLocalThumbnail(local)
                    if (thumbnail == null) pendingLocal = true
                    preferredLocalArtwork(thumbnail?.url, playing?.artwork)
                }
            } else {
                rememberOnlineSongCover(song, enabled = true) ?: restored?.resolved?.get(song.audioUid)
            }
        }
    }
    // file: 缩略图查完之前不要拿后一首临时顶位，也不要先用播放器原图覆盖缩略图。
    val candidates = if (pendingLocal) previous.urls else remember(songs, live, failed) {
        recentSongCovers(songs, live, failed)
    }
    val stack = if (pendingLocal) previous else previous.update(first, candidates, loaded.keys)
    if (stack != previous) SideEffect { previous = stack }
    // 同一地址重新解码后也要更新缓存键。等待新图时，不能给旧叠图换上新历史的身份。
    if (!pendingLocal && stack.urls == candidates) {
        val keys = stack.urls.mapNotNull { url -> loaded[url]?.let { url to it } }.toMap()
        val snapshot = remember(history, keys, live, candidates) {
            if (keys.isEmpty() || keys.size != candidates.size) null else {
                val resolved = live.mapIndexedNotNull { index, url ->
                    if (url != null && url in keys) history[index] to url else null
                }.toMap()
                RecentCoverSnapshot(history, keys, resolved)
            }
        }
        SideEffect { shared.recentCovers = snapshot }
    }
    val move = stack.moving && !ink
    val moveSpec = if (move) spring<Float>(dampingRatio = 0.88f, stiffness = 360f) else snap<Float>()
    val fadeSpec = if (move) tween<Float>(220) else snap<Float>()
    val shape = RoundedCornerShape(9.dp)
    // 以卡片中心为原点，动画只更新绘制图层，窗口尺寸变化不参与插值。
    Box(modifier.size(side)) {
        if (stack.urls.isEmpty()) {
            // 快速命中时不闪过音符，慢请求或确认无图时才显示原有占位。
            var waiting by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(300)
                waiting = true
            }
            if (waiting || (!pendingLocal && candidates.isEmpty())) {
                SongArtwork(null, Modifier.size(side), cornerRadius = 9)
            }
        }
        for (url in (stack.urls + candidates).distinct().asReversed()) key(url) {
            val index = stack.urls.indexOf(url)
            DisposableEffect(url) { onDispose { loaded.remove(url) } }
            val visible = index >= 0
            val slot = index.coerceAtLeast(0).toFloat()
            val center = stack.urls.lastIndex.coerceAtLeast(0) * 0.5f
            val x = (if (visible) slot else -0.25f) - center
            val tx by animateFloatAsState(x, moveSpec, label = "recentTx")
            val position by animateFloatAsState(slot, moveSpec, label = "recentSlot")
            val rotation = if (ink || !visible) 0f else -6f + slot * 8f
            val rot by animateFloatAsState(rotation, moveSpec, label = "recentRot")
            val layerAlpha by animateFloatAsState(if (visible) 1f else 0f, fadeSpec, label = "recentAlpha")
            val layer = Modifier
                .zIndex(if (visible) (RecentCoverCount - index).toFloat() else -1f)
                .size(side)
                .graphicsLayer {
                    translationX = size.width * 0.36f * (if (move) tx else x)
                    translationY = size.height * 0.04f * (if (move) position else slot)
                    rotationZ = if (move) rot else rotation
                    alpha = if (move) layerAlpha else if (visible) 1f else 0f
                    scaleX = if (move) 0.90f + 0.10f * layerAlpha else 1f
                    scaleY = scaleX
                }
                .then(
                    if (visible) Modifier.background(Color(0xFF405D80), shape)
                        .border(1.dp, Color.White.copy(alpha = 0.35f), shape)
                    else Modifier,
                )
            CoverImage(
                url, CoverKind.Song, layer.clip(shape),
                placeholderKey = initial[url],
                onSuccess = { loaded[url] = it },
                onError = {
                    failed = failed + url
                },
            )
        }
    }
}

@Composable
private fun RecentAggregateCard(
    songs: List<OnlineSong>,
    width: Dp,
    height: Dp,
    onOpenRecents: () -> Unit,
    onPlay: () -> Unit,
) {
    val ink = MeloraAppearance.isEInk
    val background = if (ink) {
        Modifier.libraryPanel()
    } else {
        val colors = if (MeloraAppearance.isDark) {
            listOf(Color(0xFF435B78), Color(0xFF202F43))
        } else {
            listOf(Color(0xFF829FC3), Color(0xFF354F70))
        }
        Modifier.background(Brush.linearGradient(colors))
    }
    val foreground = if (ink) TextMain else Color.White
    Box(
        Modifier.testTag("library-recent-songs").size(width, height)
            .clip(RoundedCornerShape(17.dp)).then(background)
            .pageLink(onClick = onOpenRecents),
    ) {
        // 叠放区域不参与测量卡宽，缺图和缓存命中时保持相同的点击区域。
        val side = minOf(height * 0.46f, width * 0.47f)
        RecentSongArtwork(songs, side, Modifier.align(Alignment.TopCenter).padding(top = height * 0.105f))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 11.dp, end = 43.dp, bottom = 9.dp)) {
            Text("已播歌曲", fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${songs.size} 首", fontSize = 11.sp, lineHeight = 16.sp,
                color = if (ink) TextSub else Color.White.copy(alpha = 0.87f), maxLines = 1)
        }
        CoverPlayButton(queueId = "library.recents", onPlay = onPlay, playLabel = "播放全部")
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
            .then(
                if (program) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.semantics { stateDescription = label }.pageLink(onClick = onClick)
            ),
    ) {
        SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = 0, crossfade = !ink, kind = coverKind)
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

private fun albumCollection(
    name: String,
    artist: String,
    source: String,
    artwork: String?,
    albumId: String?,
) = SongsCollection(
    title = name,
    subtitle = "专辑 · 收录歌曲",
    keyword = name,
    source = source.ifBlank { "kw" },
    albumName = name,
    artistName = artist.takeIf { it.isNotBlank() },
    artwork = artwork,
    albumId = albumId,
)

private fun artistCollection(name: String, source: String, artwork: String?) = SongsCollection(
    title = name,
    subtitle = "歌手 · 全部歌曲",
    keyword = name,
    source = source.ifBlank { "kw" },
    artistName = name,
    artwork = artwork,
)

@Composable
private fun RecentContainerDetail(container: UserLibrary.RecentContainer, onBack: () -> Unit) {
    val recommendation = RecommendationSongs.entries.firstOrNull { it.kind == container.kind }
    if (recommendation != null) {
        val context = LocalContext.current
        OnlineSongsPage(
            title = container.name,
            subtitle = "最近播放 · 为你精选",
            queueId = container.queueId,
            onBack = onBack,
            container = recommendation.container().copy(
                id = container.id,
                name = container.name,
                img = container.img,
                source = container.source,
                queueId = container.queueId,
            ),
            fetchSongs = { recommendation.load(context) },
        )
    } else when (container.kind) {
        "board" -> BoardDetailContent(
            platform = PlatformSource.musicPlatform(container.source) ?: PlatformSource.Kuwo,
            board = BoardItem(id = container.id, name = container.name, bangid = container.id, img = container.img),
            onBack = onBack,
        )
        "album" -> with(container) {
            SongsCollectionPage(albumCollection(name, artist, source, img, albumId), onBack = onBack)
        }
        "artist" -> SongsCollectionPage(artistCollection(container.name, container.source, null), onBack = onBack)
        else -> PlaylistDetailContent(playlistFromContainer(container), onBack = onBack)
    }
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

// 分组仍逐行懒加载，分隔线只从文字起点开始。
private fun Modifier.libraryGroupItem(first: Boolean, last: Boolean): Modifier {
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val group = fillMaxWidth().clip(shape).background(CardWhite)
    if (MeloraAppearance.isEInk) return group.border(MeloraAppearance.cardBorder, shape)
    if (first) return group
    val divider = MeloraAppearance.divider
    return group.drawBehind {
        drawLine(divider, Offset(72.dp.toPx(), 0f), Offset(size.width - 12.dp.toPx(), 0f), 1.2.dp.toPx())
    }
}

@Composable
private fun <T> LibraryItems(
    entries: List<T>,
    state: LazyListState,
    key: (T) -> String,
    covers: Boolean = false,
    item: @Composable (T, Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val shelf = covers && maxWidth >= 600.dp
        val columns = when {
            shelf -> responsiveGridColumns(maxWidth - 32.dp, 180.dp * scale, 20.dp).coerceAtMost(6)
            !covers && maxWidth >= 840.dp * scale -> 2
            else -> 1
        }
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize(),
            overscrollEffect = rememberListEdgeEffect(),
            verticalArrangement = Arrangement.spacedBy(if (shelf) 22.dp else 0.dp),
            contentPadding = chromeContentPadding(PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp)),
        ) {
            items(
                count = (entries.size + columns - 1) / columns,
                key = { key(entries[it * columns]) },
            ) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    repeat(columns) { column ->
                        val index = row * columns + column
                        if (index < entries.size) {
                            val cell = Modifier.weight(1f)
                            Box(if (shelf) cell else cell.libraryGroupItem(row == 0, index + columns >= entries.size)) {
                                item(entries[index], shelf)
                            }
                        } else Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryCover(
    name: String,
    meta: String,
    img: String?,
    fallback: ImageVector,
    modifier: Modifier,
    circle: Boolean = false,
    coverKind: CoverKind = CoverKind.Song,
    play: (@Composable BoxScope.(Boolean) -> Unit)? = null,
) {
    val hasCover = !img.isNullOrBlank() && isLoadableArtworkUri(img)
    Column(
        Modifier.fillMaxWidth().then(modifier),
        horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Box(
            Modifier.fillMaxWidth(if (circle) 0.74f else 1f).aspectRatio(1f)
                .clip(if (circle) CircleShape else RoundedCornerShape(16.dp))
                .background(MeloraAppearance.segmentTrack),
            contentAlignment = Alignment.Center,
        ) {
            if (hasCover) {
                SongArtwork(img, Modifier.fillMaxSize(), cornerRadius = 0, crossfade = false, kind = coverKind)
            } else Icon(fallback, null, Modifier.size(36.dp), tint = TextSub)
            play?.invoke(this, hasCover)
        }
        Spacer(Modifier.height(9.dp))
        Text(name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextMain,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(meta, modifier = Modifier.padding(top = 3.dp), color = TextSub, fontSize = 12.sp,
            maxLines = 1, softWrap = false,
            overflow = if (coverKind == CoverKind.Book) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlaylistListRow(
    name: String,
    meta: String,
    img: String?,
    fallback: ImageVector,
    modifier: Modifier,
    titlePrefix: @Composable () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
    previewSize: Dp? = null,
    coverKind: CoverKind = CoverKind.Song,
    circle: Boolean = false,
    shelf: Boolean = false,
    play: (@Composable BoxScope.(Boolean) -> Unit)? = null,
) {
    if (shelf) {
        LibraryCover(name, meta, img, fallback, modifier, circle, coverKind, play)
        return
    }
    val preview = previewSize != null
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .then(modifier)
            .padding(
                if (previewSize != null) PaddingValues(vertical = if (previewSize >= 60.dp) 12.dp else 8.dp)
                else PaddingValues(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(previewSize ?: 48.dp)
                .clip(if (circle) CircleShape else RoundedCornerShape(10.dp))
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
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                meta,
                fontSize = 12.sp,
                color = TextSub,
                maxLines = 1,
                softWrap = false,
                overflow = if (coverKind == CoverKind.Book) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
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
private fun LibraryTitleBar(
    title: String,
    onBack: () -> Unit,
    onTitleClick: () -> Unit,
    tabs: (@Composable () -> Unit)?,
    actions: @Composable () -> Unit,
    headerHeight: Dp = chromeTitleHeight(),
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Row(
                Modifier.height(headerHeight).padding(start = if (isPhonePortrait()) 4.dp else 0.5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChromeBackButton(onBack)
                Box(
                    Modifier.weight(1f).fillMaxHeight().titleScrollToTop(onTitleClick),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    ChromeTitle(title)
                }
            }
            Box { tabs?.invoke() }
            Spacer(Modifier.width(1.dp).height(16.dp).background(TextMuted.copy(alpha = 0.4f)))
            Row(verticalAlignment = Alignment.CenterVertically) { actions() }
        },
    ) { (heading, categories, rule, tools), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val barHeight = headerHeight.roundToPx()
        val actionsPlaceable = tools.measure(loose.copy(maxHeight = minOf(barHeight, loose.maxHeight)))
        val divider = rule.measure(loose)
        val actionWidth = actionsPlaceable.width
        val gap = if (actionWidth > 0) divider.width else 0
        // 窄屏必定分行，只有可能同行时才额外测量标题和带计数标签的自然尺寸。
        val maxTabWidth = 600.dp.roundToPx()
        val inlineWidth = if (tabs != null && width >= maxTabWidth) {
            val available = width - actionWidth - gap - heading.maxIntrinsicWidth(barHeight) - 32.dp.roundToPx()
            val minTabs = categories.maxIntrinsicWidth(barHeight) + 64.dp.roundToPx()
            if (available >= minTabs && categories.maxIntrinsicHeight(width) <= barHeight) {
                maxOf(480.dp.roundToPx(), minTabs).coerceAtMost(available)
            } else 0
        } else 0
        val inline = inlineWidth > 0
        val tabWidth = when {
            tabs == null -> 0
            inline -> inlineWidth
            else -> minOf(width, maxTabWidth)
        }
        val tabBar = categories.measure(loose.copy(minWidth = tabWidth, maxWidth = tabWidth))
        val titleWidth = width - actionWidth - if (inline) tabWidth + gap else 0
        val titleBar = heading.measure(loose.copy(minWidth = titleWidth, maxWidth = titleWidth))
        val height = titleBar.height + if (inline) 0 else tabBar.height
        layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            titleBar.placeRelative(0, 0)
            if (inline) {
                tabBar.placeRelative(titleWidth, (titleBar.height - tabBar.height) / 2)
                if (gap > 0) divider.placeRelative(titleWidth + tabWidth, (titleBar.height - divider.height) / 2)
            } else {
                tabBar.placeRelative(0, titleBar.height)
            }
            actionsPlaceable.placeRelative(width - actionWidth, (titleBar.height - actionsPlaceable.height) / 2)
        }
    }
}

@Composable
private fun SubPageScaffold(
    title: String,
    onBack: () -> Unit,
    onTitleClick: () -> Unit = {},
    actions: @Composable () -> Unit = {},
    tabs: (@Composable () -> Unit)? = null,
    topBarContent: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    BackHandler(onBack = onBack)
    val titleHeight = chromeTitleHeight()
    ChromeScaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeHeaderColor()),
            ) {
                LibraryTitleBar(title, onBack, onTitleClick, tabs, actions, titleHeight)
                topBarContent()
            }
        },
        expectedTopBarHeight = titleHeight.takeIf { tabs == null },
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
    val selection = remember(tab, singleSongs.isEmpty()) { SongSelectionState() }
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
        tabs = {
            TextTabs(
                labels = listOf("单曲", "歌单", "专辑", "听书", "节目", "歌手"),
                modifier = Modifier.testTag("favorite-tabs"),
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
                onSelect = onTabChange,
            )
        },
        topBarContent = {
            if (tab == 0 && singleSongs.isNotEmpty()) {
                SongSelectionTopBar(selection, singleSongs, inline = true) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(start = 16.dp, end = 6.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayAllPill(
                            modifier = Modifier.heightIn(min = 44.dp),
                            contentPadding = libraryPlayAllPadding,
                        ) {
                            if (!selection.active) {
                                PlaybackController.playQueue(context, singleSongs.toUiTracks(), 0, "library.favorites")
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        SongSelectionButton(onClick = selection::start, modifier = Modifier.size(44.dp))
                    }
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
                        val source = remember(singleSongs) { LibraryPlaybackSource(singleSongs) }
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(),
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = chromeContentPadding(PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp)),
                        ) {
                            itemsIndexed(singleSongs, key = { index, song -> "${song.audioUid}:$index" }) { index, song ->
                                Box(Modifier.libraryGroupItem(index == 0, index == singleSongs.lastIndex)) {
                                    OnlineSongRow(
                                        song = song,
                                        libraryRow = true,
                                        showAlbum = true,
                                        selectionMode = selection.active,
                                        selected = song.audioUid in selection.selectedUids,
                                        onMore = { onMoreSong(song) },
                                        onClick = {
                                            if (selection.active) selection.toggle(song.audioUid)
                                            else PlaybackController.playLibrarySong(context, source, index, "library.favorites")
                                        },
                                    )
                                }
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
                        LibraryItems(favoriteAlbums, listState, { it.key }, covers = true) { album, shelf ->
                            PlaylistListRow(
                                name = album.name,
                                meta = album.artist.ifBlank { "专辑" },
                                img = album.img,
                                fallback = DuotoneIcons.Vinyl,
                                modifier = Modifier.pageLink { onOpenAlbum(album) },
                                shelf = shelf,
                            )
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
                        LibraryItems(favoriteArtists, listState, { it.key }, covers = true) { artist, shelf ->
                            PlaylistListRow(
                                name = artist.name,
                                meta = platformLabel(artist.source),
                                img = artist.img,
                                fallback = DuotoneIcons.Account,
                                modifier = Modifier.pageLink { onOpenArtist(artist) },
                                circle = true,
                                shelf = shelf,
                            )
                        }
                    }

                    else -> if (favoriteChapters.isEmpty()) {
                        EmptyState(
                            "还没有收藏的节目\n在章节更多菜单中点击收藏",
                            Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                        )
                    } else {
                        LibraryItems(favoriteChapters, listState, { it.audioUid }) { song, _ ->
                            val progress = rememberBookResumePoint(song, chapterOnly = true)
                            BookProgramRow(
                                song = song,
                                title = chapterTitle(song),
                                subtitle = if (progress.completed || progress.positionMs > 0) {
                                    chapterHistorySubtitle(progress)
                                } else song.albumName.ifBlank { song.singer },
                                modifier = Modifier.pageLink { bookAlbumOf(song)?.let(onOpenPlaylist) },
                                onMore = { onMoreSong(song) },
                            )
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
    LibraryItems(playlists, listState, { it.source + "_" + it.id }, covers = true) { playlist, shelf ->
        FavoritePlaylistRow(playlist, onOpen, shelf = shelf)
    }
}

@Composable
private fun FavoritePlaylistRow(
    playlist: OnlinePlaylist,
    onOpen: (OnlinePlaylist) -> Unit,
    previewSize: Dp? = null,
    shelf: Boolean = false,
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
        shelf = shelf,
        play = { hasCover ->
            val context = LocalContext.current
            CoverPlayButton(
                queueId = collectionQueueId(playlist.source, playlist.id, playlist.isBookAlbum),
                onPlay = { playOnlinePlaylist(context, playlist) },
                hasCover = hasCover,
            )
        },
        trailing = if (playlist.isBookAlbum) ({
            val context = LocalContext.current
            CardPlayButton(
                queueId = collectionQueueId(playlist.source, playlist.id, true),
                onPlay = { playOnlinePlaylist(context, playlist) },
                size = 48.dp, iconSize = 20.dp, background = Color.Transparent, tint = BrandBlue,
            )
        }) else null,
        modifier = Modifier.pageLink { onOpen(playlist) },
    )
}

// ---------- 最近播放子页 ----------

internal fun recentProgramKey(song: OnlineSong): String =
    BookListeningProgress.bookIdentity(song)?.let { (source, id) -> "p:book:${source.length}:$source:$id" }
        ?: "p:chapter:${song.audioUid}"

private fun recentChapters(songs: List<OnlineSong>): List<OnlineSong> =
    songs.filter { it.isBookChapter }.distinctBy { it.audioUid }

/** 首页入口采用与最近页「全部」相同口径。 */
internal fun recentEntryCount(songs: List<OnlineSong>, containers: List<UserLibrary.RecentContainer>): Int =
    songs.count { !it.isBookChapter } + containers.size + recentChapters(songs).size

private val RecentCategory.label: String
    get() = when (this) {
        RecentCategory.ALL -> "全部"
        RecentCategory.SONGS -> "单曲"
        RecentCategory.COLLECTIONS -> "歌单专辑"
        RecentCategory.BOOKS -> "听书"
        RecentCategory.PROGRAMS -> "节目"
    }

private val recentCategoryLabels = RecentCategory.entries.map { it.label }

internal fun recentPlaybackCategories(entries: List<RecentPlaybackEntry>): Map<RecentCategory, List<RecentPlaybackEntry>> =
    entries.groupBy(RecentPlaybackEntry::category) + (RecentCategory.ALL to entries)

internal sealed interface RecentPlaybackEntry {
    val timestamp: Long
    val key: String
    val category: RecentCategory

    data class Track(val song: OnlineSong, override val key: String) : RecentPlaybackEntry {
        override val timestamp = song.raw.optLong("playedAt").coerceAtLeast(0L)
        override val category = RecentCategory.of(song)
    }

    data class Collection(val container: UserLibrary.RecentContainer) : RecentPlaybackEntry {
        override val timestamp = container.updatedAt.coerceAtLeast(0L)
        override val key = "collection:${container.key}"
        override val category = RecentCategory.of(container)
    }
}

/** 旧记录可能缺少时间，按原列表顺序稳定排在末尾。节目和整书记录仍各有入口。 */
internal fun recentPlaybackEntries(
    songs: List<OnlineSong>,
    containers: List<UserLibrary.RecentContainer>,
): List<RecentPlaybackEntry> {
    val occurrences = mutableMapOf<String, Int>()
    val tracks = (songs.musicOnly() + recentChapters(songs)).map { song ->
        val uid = song.audioUid
        val occurrence = occurrences.getOrDefault(uid, 0)
        occurrences[uid] = occurrence + 1
        RecentPlaybackEntry.Track(song, "track:$uid:$occurrence")
    }
    return (containers.map { RecentPlaybackEntry.Collection(it) } + tracks)
        .sortedByDescending(RecentPlaybackEntry::timestamp)
}

internal enum class RecentPlaybackDay(val label: String) {
    Today("今天"),
    Yesterday("昨天"),
    Earlier("更早"),
}

internal fun recentPlaybackDay(date: LocalDate?, today: LocalDate): RecentPlaybackDay =
    when {
        date == null -> RecentPlaybackDay.Earlier
        date >= today -> RecentPlaybackDay.Today
        date == today.minusDays(1) -> RecentPlaybackDay.Yesterday
        else -> RecentPlaybackDay.Earlier
    }

private val recentPlaybackTimeFormat = DateTimeFormatter.ofPattern("HH:mm")
private val recentPlaybackDateFormat = DateTimeFormatter.ofPattern("M月d日")
private val recentPlaybackYearDateFormat = DateTimeFormatter.ofPattern("uuuu年M月d日")

@Composable
internal fun RecentsPage(
    recentSongs: List<OnlineSong>,
    recentContainers: List<UserLibrary.RecentContainer>,
    onBack: () -> Unit,
    onOpenContainer: (UserLibrary.RecentContainer) -> Unit,
    onPlayChapter: (OnlineSong) -> Unit,
    onMoreSong: (OnlineSong) -> Unit,
    onResumeBook: ((OnlineSong) -> Unit)? = null,
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var pendingClear by rememberSaveable(stateSaver = enumNameSaver<RecentCategory?>(RecentCategory.entries)) {
        mutableStateOf<RecentCategory?>(null)
    }
    val category = RecentCategory.entries[tab]
    val listStates = List(RecentCategory.entries.size) { rememberLazyListState() }
    val listState = listStates[tab]
    val scrollToTop = rememberFastScrollToTop(listState)
    val categories = remember(recentSongs, recentContainers) {
        recentPlaybackCategories(recentPlaybackEntries(recentSongs, recentContainers))
    }
    val counts = remember(categories) { RecentCategory.entries.map { categories[it].orEmpty().size } }
    val visible = categories[category].orEmpty()
    val canClear = visible.isNotEmpty()
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val datedEntries = remember<List<Pair<RecentPlaybackDay?, List<RecentPlaybackEntry>>>>(visible, zone, today, category) {
        if (category == RecentCategory.ALL) {
            visible.groupBy { entry ->
                val date = entry.timestamp.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                recentPlaybackDay(date, today)
            }.toList()
        } else listOf(null to visible)
    }

    val header: @Composable () -> Unit = {
        LibraryTitleBar(
            title = "最近播放",
            onBack = onBack,
            onTitleClick = scrollToTop,
            tabs = {
                TextTabs(
                    labels = recentCategoryLabels,
                    counts = counts,
                    selected = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.testTag("recent-tabs"),
                )
            },
            actions = {
                TextButton(enabled = canClear, onClick = { pendingClear = category }) {
                    Text("清空", color = if (canClear) TextSub else TextMuted, fontSize = 13.sp)
                }
            },
        )
    }
    BackHandler(onBack = onBack)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val panel = usesWideCollectionDetail(maxWidth, maxHeight, fontScale)
        ChromeScaffold(
            expectedTopBarHeight = 0.dp.takeIf { panel },
            topBar = {
                if (!panel) Box(Modifier.fillMaxWidth().background(chromeHeaderColor())) { header() }
            },
        ) {
            val inset = LocalChromeTopInset.current
            val panelModifier = if (panel) {
                Modifier.widthIn(max = CollectionDetailMaxWidth)
                    .padding(start = CollectionDetailSidePadding, end = CollectionDetailSidePadding,
                        top = inset + 6.dp, bottom = 12.dp)
                    .collectionPanel().testTag("recent-panel")
            } else Modifier
            Column(Modifier.align(Alignment.TopCenter).then(panelModifier).fillMaxSize()) {
                if (panel) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { header() }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = 0.6.dp, color = DividerSoft)
                }
                val contentInset = if (panel) 0.dp else inset
                if (visible.isEmpty()) {
                    EmptyState(
                        when (category) {
                            RecentCategory.COLLECTIONS -> "暂无歌单/专辑播放记录"
                            RecentCategory.BOOKS -> "暂无听书播放记录"
                            RecentCategory.PROGRAMS -> "暂无节目播放记录"
                            else -> "暂无播放记录"
                        },
                        Modifier.fillMaxSize().padding(top = contentInset),
                    )
                } else key(tab) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        // 放大字号时优先保留标题宽度，进度回到副标题。
                        val columns = panel && maxWidth >= 680.dp * fontScale
                        val time = maxWidth >= 350.dp * fontScale && (category == RecentCategory.ALL || panel)
                        val splitProgressWidth = (maxWidth * 0.16f).coerceIn(104.dp * fontScale, 176.dp * fontScale)
                        LazyColumn(
                            overscrollEffect = rememberListEdgeEffect(),
                            state = listState,
                            modifier = Modifier.fillMaxSize().testTag("recent-tab-list"),
                            contentPadding = PaddingValues(
                                start = 16.dp, end = 16.dp,
                                top = contentInset + 6.dp, bottom = if (panel) 12.dp else 24.dp,
                            ),
                        ) {
                            if (category == RecentCategory.SONGS) {
                                item(key = "play-all", contentType = "controls") {
                                    Box(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                                        PlayAllPill(
                                            contentPadding = libraryPlayAllPadding,
                                            onClick = {
                                                val tracks = visible.filterIsInstance<RecentPlaybackEntry.Track>()
                                                    .map { it.song }
                                                PlaybackController.playQueue(context, tracks.toUiTracks(), 0, "library.recents")
                                            },
                                        )
                                    }
                                }
                            }
                            datedEntries.forEach { (day, group) ->
                                day?.let {
                                    item(key = "day:$it", contentType = "section") {
                                        Column {
                                            if (panel && it != datedEntries.first().first) {
                                                HorizontalDivider(
                                                    Modifier.padding(top = 8.dp),
                                                    thickness = 0.6.dp, color = DividerSoft,
                                                )
                                            }
                                            Text(
                                                it.label,
                                                modifier = Modifier.padding(
                                                    start = if (panel) 12.dp else 4.dp, top = 10.dp, bottom = 8.dp,
                                                ).semantics { heading() },
                                                color = TextSub,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                                itemsIndexed(group, key = { _, entry -> entry.key }, contentType = { _, entry -> entry.category }) { index, entry ->
                                    val timeCell: (@Composable () -> Unit)? = if (time) {
                                        { RecentPlaybackTime(entry.timestamp, today, zone, columns, fontScale) }
                                    } else null
                                    val details: (@Composable (String, Int?) -> Unit)? = if (columns) {
                                        { status, percent ->
                                            RecentPlaybackDetails(entry, status, percent, splitProgressWidth, fontScale)
                                        }
                                    } else null
                                    val ink = MeloraAppearance.isEInk
                                    val rowModifier = (if (panel) Modifier.fillMaxWidth()
                                    else Modifier.libraryGroupItem(first = index == 0, last = index == group.lastIndex))
                                        .animateItem(
                                            fadeInSpec = if (ink) null else tween(180),
                                            placementSpec = if (ink) null else spring(dampingRatio = 0.9f, stiffness = 420f),
                                            fadeOutSpec = if (ink) null else tween(140),
                                        )
                                    Box(rowModifier) {
                                        when (entry) {
                                            is RecentPlaybackEntry.Track -> if (entry.song.isBookChapter) {
                                                val progress = rememberBookResumePoint(entry.song, chapterOnly = true)
                                                val album = entry.song.albumName.ifBlank { entry.song.singer }
                                                BookProgramRow(
                                                    song = entry.song,
                                                    title = chapterTitle(entry.song),
                                                    subtitle = if (columns) album else chapterHistorySubtitle(progress),
                                                    modifier = Modifier.clickable { onPlayChapter(entry.song) },
                                                    onMore = { onMoreSong(entry.song) },
                                                    trailing = {
                                                        if (details != null) {
                                                            details(chapterHistoryStatus(progress), null)
                                                            RecentPlaybackResume { onPlayChapter(entry.song) }
                                                        }
                                                        timeCell?.invoke()
                                                    },
                                                )
                                            } else {
                                                OnlineSongRow(
                                                    song = entry.song,
                                                    libraryRow = true,
                                                    showAlbum = true,
                                                    onMore = { onMoreSong(entry.song) },
                                                    onClick = { PlaybackController.playTrack(context, UiTrack.fromOnline(entry.song)) },
                                                    beforeMore = timeCell,
                                                    beforeQuickActions = details?.let { showDetails ->
                                                        {
                                                            val seconds = entry.song.intervalSeconds
                                                            showDetails(
                                                                if (seconds > 0) LocalSong.formatDuration(seconds.toLong()) else "—",
                                                                null,
                                                            )
                                                        }
                                                    },
                                                )
                                            }
                                            is RecentPlaybackEntry.Collection -> RecentContainerRow(
                                                container = entry.container,
                                                onOpen = onOpenContainer,
                                                timeCell = timeCell,
                                                details = details,
                                                onResumeBook = onResumeBook,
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
    pendingClear?.let { scope ->
        val all = scope == RecentCategory.ALL
        MeloraConfirmSheet(
            title = if (all) "清空全部播放记录？" else "清空「${scope.label}」播放记录？",
            message = if (all) "将移除单曲、歌单专辑、听书和节目的播放记录。" else "其他分类的播放记录会保留。",
            confirmText = "确认清空",
            confirmEnabled = categories[scope].orEmpty().isNotEmpty(),
            onDismiss = { pendingClear = null },
            onConfirm = {
                pendingClear = null
                submitLibraryWrite("无法清空播放记录，请重试") { UserLibrary.clearRecents(scope) }
            },
        )
    }
}

@Composable
private fun RecentPlaybackTime(
    timestamp: Long,
    today: LocalDate,
    zone: ZoneId,
    wide: Boolean,
    fontScale: Float,
) {
    val date = remember(timestamp, today, zone, wide) {
        timestamp.takeIf { it > 0L }?.let {
            val time = Instant.ofEpochMilli(it).atZone(zone)
            when {
                recentPlaybackDay(time.toLocalDate(), today) != RecentPlaybackDay.Earlier ->
                    time.format(recentPlaybackTimeFormat)
                wide && time.year != today.year -> time.format(recentPlaybackYearDateFormat)
                else -> time.format(recentPlaybackDateFormat)
            }
        }.orEmpty()
    }
    Text(
        date, Modifier.width((if (wide) 84.dp else 54.dp) * fontScale).padding(end = 4.dp)
            .testTag("recent-time-cell"),
        color = TextSub, fontSize = 12.sp, maxLines = 1,
        style = TextStyle(fontFeatureSettings = "tnum"),
        textAlign = TextAlign.End, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun RecentPlaybackDetails(
    entry: RecentPlaybackEntry,
    status: String,
    percent: Int?,
    progressWidth: Dp,
    fontScale: Float,
) {
    val type = when (entry) {
        is RecentPlaybackEntry.Track -> if (entry.song.isBookChapter) "节目" else "单曲"
        is RecentPlaybackEntry.Collection -> containerLabel(entry.container.kind)
    }
    Text(
        type, Modifier.width(65.dp * fontScale).padding(end = 6.dp).testTag("recent-type-cell"),
        color = TextSub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    Row(
        Modifier.width(progressWidth).padding(end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (percent != null && !MeloraAppearance.isEInk) {
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier.weight(1f).height(3.dp),
                color = BrandBlue,
                trackColor = MeloraAppearance.divider,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
        Text(
            status, fontSize = 12.sp, maxLines = 1, color = TextSub,
            style = TextStyle(fontFeatureSettings = "tnum"),
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 音乐的收藏、下一首按钮占两个槽位，节目与整书共用靠右的一个。 */
@Composable
private fun RecentPlaybackResume(onClick: (() -> Unit)? = null) {
    Spacer(Modifier.width(SongActionWidth))
    if (onClick == null) {
        Spacer(Modifier.width(SongActionWidth))
    } else {
        IconButton(onClick = onClick, modifier = Modifier.size(SongActionWidth)) {
            Icon(Icons.Rounded.PlayArrow, "继续收听", tint = TextSub, modifier = Modifier.size(18.dp))
        }
    }
}

/** 全部与分类共用同一行。听书副标题和进度读取同一份本地断点。 */
@Composable
private fun RecentContainerRow(
    container: UserLibrary.RecentContainer,
    onOpen: (UserLibrary.RecentContainer) -> Unit,
    timeCell: (@Composable () -> Unit)?,
    details: (@Composable (String, Int?) -> Unit)?,
    onResumeBook: ((OnlineSong) -> Unit)?,
) {
    val book = if (container.kind == "book") {
        rememberBookAlbumSummary(container.source, container.id, container.artist)
    } else null
    val meta = when {
        book != null && details != null -> listOfNotNull(
            book.creator, book.chapter?.let { chapterTitle(it) },
        ).joinToString(" · ")
        book != null -> book.subtitle
        details != null -> container.artist.ifBlank { containerLabel(container.kind) }
        else -> listOf(containerLabel(container.kind), container.artist).filter(String::isNotBlank).joinToString(" · ")
    }
    PlaylistListRow(
        name = container.name,
        meta = meta,
        img = container.img,
        coverKind = container.coverKind,
        fallback = if (book != null) DuotoneIcons.Headphones else DuotoneIcons.Playlist,
        modifier = Modifier.pageLink { onOpen(container) },
        trailing = if (timeCell != null || details != null) ({
            if (details != null) {
                details(book?.percent?.let { "进度 $it%" }.orEmpty(), book?.percent)
                val chapter = book?.chapter
                RecentPlaybackResume(if (chapter != null && onResumeBook != null) ({ onResumeBook(chapter) }) else null)
            }
            timeCell?.invoke()
            Box(Modifier.size(SongActionWidth), contentAlignment = Alignment.Center) {
                Icon(
                    MeloraIcons.ChevronRight,
                    contentDescription = null,
                    tint = TextMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }) else null,
    )
}

/** 节目与听书专辑共用行规格；仅保留自己的续听/更多操作。 */
@Composable
private fun BookProgramRow(
    song: OnlineSong,
    title: String,
    subtitle: String,
    modifier: Modifier,
    onMore: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cover = rememberOnlineSongCover(song, enabled = true)
    PlaylistListRow(
        name = title,
        meta = subtitle,
        img = cover ?: song.img,
        coverKind = CoverKind.Book,
        fallback = DuotoneIcons.Headphones,
        modifier = modifier,
        titlePrefix = { SongPlaybackPrefix(isCurrentListSong(song)) },
        trailing = {
            trailing?.invoke()
            IconButton(onClick = onMore, modifier = Modifier.size(48.dp)) {
                Icon(MeloraIcons.MoreVertical, contentDescription = "更多", tint = TextMuted, modifier = Modifier.size(18.dp))
            }
        },
    )
}

// ---------- 下载记录子页 ----------

@Composable
internal fun DownloadsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val records by DownloadCenter.records.collectAsStateWithLifecycle()
    val (completed, tasks) = remember(records) { records.partition { it.status == DownloadCenter.Status.Done } }
    val groups = remember(tasks, completed) {
        listOf(
            DownloadGroup("tasks", "下载任务", tasks),
            DownloadGroup("completed", "已完成", completed),
        ).filter { it.records.isNotEmpty() }
    }
    val indexedSongs by LocalMediaStore.songs.collectAsStateWithLifecycle()
    val indexedDownloads = remember(completed, indexedSongs) {
        completed.mapNotNull { record ->
            record.savedUri?.let(LocalMediaStore::findByUri)?.let { record.id to it }
        }.toMap()
    }

    var actionRecordId by remember { mutableStateOf<String?>(null) }
    var addToPlaylistSong by remember { mutableStateOf<OnlineSong?>(null) }

    fun pause(id: String) {
        scope.launch(Dispatchers.IO) { Downloader.pause(context, id) }
    }

    fun delete(record: DownloadCenter.Record) {
        scope.launch(Dispatchers.IO) {
            Downloader.delete(context, record)
                .onSuccess { PlaybackController.postMessage(context, it) }
                .onFailure { PlaybackController.postMessage(context, it.message ?: "删除失败") }
        }
    }

    fun retry(record: DownloadCenter.Record) {
        if (record.song == null) return
        if (record.upgradeFrom != null) {
            Downloader.retry(context, record)
            return
        }
        PlaybackController.postMessage(context, "开始下载：${record.name}")
        scope.launch {
            Downloader.retry(context, record).await()
                .onSuccess { PlaybackController.postMessage(context, it) }
                .onFailure { PlaybackController.postMessage(context, downloadFailureMessage(context, it)) }
        }
    }

    val recordRow: @Composable (DownloadCenter.Record, Boolean, Boolean) -> Unit = { record, first, last ->
        SwipeToRevealDeleteCard(onDelete = { delete(record) }) {
            DownloadRecordRow(
                record = record,
                indexedFile = indexedDownloads[record.id],
                onPause = { pause(record.id) },
                onResume = { retry(record) },
                onRetry = { retry(record) },
                onMore = { actionRecordId = record.id },
                modifier = Modifier.libraryGroupItem(first, last),
            )
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = groups.size == 2 && maxWidth >= 840.dp && currentWindowLayout().hasSidebar
        val history = if (split) groups.drop(1) else groups
        val activeTasks = if (split) groups.take(1) else emptyList()
        val layout = rememberDownloadScrollLayout(groups, split)
        val historyState = layout.primary
        val tasksState = layout.tasks
        val scrollToTop = rememberFastScrollToTop(historyState)
        val scrollTasksToTop = rememberFastScrollToTop(tasksState)
        SubPageScaffold(
            title = "下载",
            onBack = onBack,
            onTitleClick = {
                scrollToTop()
                if (split) scrollTasksToTop()
            },
            actions = {
                if (records.any { it.status.isTerminal }) {
                    Text(
                        "清除记录",
                        fontSize = 13.sp,
                        color = TextSub,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                scope.launch(Dispatchers.IO) {
                                    val cleared = DownloadCenter.clearFinished()
                                    PlaybackController.postMessage(
                                        context,
                                        if (cleared) "已清除结束记录，本地文件仍保留" else "清除记录失败，请检查存储后重试",
                                    )
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            },
        ) {
            when {
                records.isEmpty() -> EmptyState(
                    "暂无下载记录\n在歌曲更多菜单中点击「下载音频」",
                    Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                )
                else -> Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (split) {
                        DownloadRecordList(
                            groups = activeTasks,
                            listState = tasksState,
                            modifier = Modifier.weight(0.42f).fillMaxHeight(),
                            recordRow = recordRow,
                        )
                    }
                    DownloadRecordList(
                        groups = history,
                        listState = historyState,
                        modifier = Modifier.weight(0.58f).fillMaxHeight(),
                        recordRow = recordRow,
                    )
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
                delete(record)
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

private data class DownloadGroup(val key: String, val title: String, val records: List<DownloadCenter.Record>) {
    val headerKey get() = "group-$key"
}

private fun downloadRecordKey(id: String) = "record-$id"

private fun List<DownloadGroup>.indexOfDownloadKey(key: String?): Int? {
    if (key == null) return null
    var groupIndex = 0
    for (group in this) {
        if (group.headerKey == key) return groupIndex
        val row = group.records.indexOfFirst { downloadRecordKey(it.id) == key }
        if (row >= 0) return groupIndex + row + 1
        groupIndex += group.records.size + 1
    }
    return null
}

private data class DownloadScrollAnchor(val key: String? = null, val index: Int = 0, val offset: Int = 0) {
    fun inGroups(groups: List<DownloadGroup>): DownloadScrollAnchor? =
        groups.indexOfDownloadKey(key)?.let { copy(index = it) }

    fun nearby(groups: List<DownloadGroup>) = DownloadScrollAnchor(
        index = index.coerceIn(0, (groups.sumOf { it.records.size + 1 } - 1).coerceAtLeast(0)),
    )
}

private fun LazyListState.downloadAnchor(fallback: DownloadScrollAnchor): DownloadScrollAnchor {
    val key = layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }?.key as? String
    return if (key == null) fallback else DownloadScrollAnchor(key, firstVisibleItemIndex, firstVisibleItemScrollOffset)
}

private data class DownloadScrollSnapshot(
    val primary: DownloadScrollAnchor = DownloadScrollAnchor(),
    val tasks: DownloadScrollAnchor = DownloadScrollAnchor(),
    val split: Boolean,
    val tasksFocused: Boolean = false,
) {
    fun forLayout(groups: List<DownloadGroup>, newSplit: Boolean): DownloadScrollSnapshot {
        if (newSplit) {
            val taskGroups = groups.take(1)
            val history = groups.drop(1)
            val taskFromSingle = if (split) null else primary.inGroups(taskGroups)
            val right = primary.inGroups(history) ?: if (split) primary.nearby(history) else DownloadScrollAnchor()
            val left = taskFromSingle ?: tasks.inGroups(taskGroups) ?: tasks.nearby(taskGroups)
            return DownloadScrollSnapshot(right, left, split = true, tasksFocused = if (split) tasksFocused else taskFromSingle != null)
        }
        val fromTasks = if (split && tasksFocused && groups.size == 2) tasks.inGroups(groups) else null
        val single = fromTasks ?: primary.inGroups(groups) ?: tasks.inGroups(groups) ?: primary.nearby(groups)
        return DownloadScrollSnapshot(single, tasks, split = false)
    }
}

private class DownloadScrollLayout(initial: DownloadScrollSnapshot) {
    val primary = LazyListState(initial.primary.index, initial.primary.offset)
    val tasks = LazyListState(initial.tasks.index, initial.tasks.offset)
    private var lastLayout = initial
    var tasksFocused = initial.tasksFocused
    val split: Boolean get() = lastLayout.split

    fun capture(): DownloadScrollSnapshot = DownloadScrollSnapshot(
        primary = primary.downloadAnchor(lastLayout.primary),
        tasks = tasks.downloadAnchor(lastLayout.tasks),
        split = split,
        tasksFocused = tasksFocused,
    )

    fun resize(groups: List<DownloadGroup>, split: Boolean) {
        lastLayout = capture().forLayout(groups, split)
        tasksFocused = lastLayout.tasksFocused
        primary.requestScrollToItem(lastLayout.primary.index, lastLayout.primary.offset)
        if (split) tasks.requestScrollToItem(lastLayout.tasks.index, lastLayout.tasks.offset)
    }
}

/** 进程重建和实时变宽共用同一个锚点迁移。单列优先回到双栏中最后滚动的那一侧。 */
@Composable
private fun rememberDownloadScrollLayout(groups: List<DownloadGroup>, split: Boolean): DownloadScrollLayout {
    val layout = rememberSaveable(saver = listSaver<DownloadScrollLayout, Any>(
        save = { state ->
            val snapshot = state.capture()
            listOf(
                snapshot.split, snapshot.tasksFocused,
                snapshot.primary.key.orEmpty(), snapshot.primary.index, snapshot.primary.offset,
                snapshot.tasks.key.orEmpty(), snapshot.tasks.index, snapshot.tasks.offset,
            )
        },
        restore = { values ->
            val saved = DownloadScrollSnapshot(
                primary = DownloadScrollAnchor((values[2] as String).takeIf(String::isNotEmpty), values[3] as Int, values[4] as Int),
                tasks = DownloadScrollAnchor((values[5] as String).takeIf(String::isNotEmpty), values[6] as Int, values[7] as Int),
                split = values[0] as Boolean,
                tasksFocused = values[1] as Boolean,
            )
            DownloadScrollLayout(saved.forLayout(groups, split))
        },
    )) { DownloadScrollLayout(DownloadScrollSnapshot(split = split)) }
    if (layout.split != split) SideEffect { layout.resize(groups, split) }
    LaunchedEffect(layout, split) {
        if (!split) return@LaunchedEffect
        snapshotFlow { layout.primary.isScrollInProgress to layout.tasks.isScrollInProgress }.collect { (historyScrolling, tasksScrolling) ->
            if (historyScrolling != tasksScrolling) layout.tasksFocused = tasksScrolling
        }
    }
    return layout
}

@Composable
private fun DownloadRecordList(
    groups: List<DownloadGroup>,
    listState: LazyListState,
    modifier: Modifier,
    recordRow: @Composable (DownloadCenter.Record, Boolean, Boolean) -> Unit,
) {
    LazyColumn(
        overscrollEffect = rememberListEdgeEffect(),
        state = listState,
        modifier = modifier,
        contentPadding = chromeContentPadding(PaddingValues(top = 8.dp, bottom = 24.dp)),
    ) {
        groups.forEachIndexed { index, group ->
            item(key = group.headerKey, contentType = "group") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("downloads-${group.key}")
                        .semantics(mergeDescendants = true) { heading() }
                        .padding(start = 3.dp, top = if (index == 0) 0.dp else 18.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(group.title, color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(group.records.size.toString(), color = TextSub, fontSize = 11.sp)
                }
            }
            itemsIndexed(group.records, key = { _, record -> downloadRecordKey(record.id) }, contentType = { _, _ -> "download" }) { row, record ->
                recordRow(record, row == 0, row == group.records.lastIndex)
            }
        }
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

    val eInk by rememberUpdatedState(MeloraAppearance.isEInk)
    fun settle(target: Float) {
        settleJob?.cancel()
        if (eInk) {
            offsetX = target
            return
        }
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

/** 封面上的快捷操作用于暂停、继续及重试。完整记录操作在行尾菜单中。 */
@Composable
private fun DownloadRecordRow(
    record: DownloadCenter.Record,
    indexedFile: LocalSong?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val song = record.song
    val resolvedArtwork = rememberOnlineSongCover(song, enabled = record.img == null)
    LaunchedEffect(record.id, song?.audioUid, resolvedArtwork) {
        if (song != null && resolvedArtwork != null) DownloadCenter.updateArtwork(record.id, song, resolvedArtwork)
    }
    val artwork = record.img ?: resolvedArtwork
    val percent = record.percent.coerceIn(0, 100)
    val downloading = record.status == DownloadCenter.Status.Downloading
    val subtitle = when (record.status) {
        DownloadCenter.Status.Downloading -> if (percent > 0) "正在下载" else record.detail.ifBlank { "正在下载" }
        DownloadCenter.Status.Paused -> if (percent > 0) "已暂停 · $percent%" else record.detail.ifBlank { "已暂停" }
        DownloadCenter.Status.Failed -> downloadFailureMessage(context, record.detail)
        DownloadCenter.Status.Done -> {
            val artist = record.song?.singer?.takeIf { it.isNotBlank() } ?: indexedFile?.artist?.takeIf { it.isNotBlank() }
            val format = record.audioSpec?.codecLabel ?: indexedFile?.audioSpecification?.codecLabel
                ?: record.fileName?.let { AudioSpecification.fromLocal(null, it, -1, -1).codecLabel }
            val size = indexedFile?.sizeBytes?.takeIf { it > 0 }?.let(::formatCacheBytes)
            listOfNotNull(artist, format, size).joinToString(" · ").ifBlank { "已完成" }
        }
    }
    val shortcut = when (record.status) {
        DownloadCenter.Status.Downloading -> Triple(Icons.Rounded.Pause, "暂停下载", onPause)
        DownloadCenter.Status.Paused -> record.song?.let { Triple(Icons.Rounded.PlayArrow, "继续下载", onResume) }
        DownloadCenter.Status.Failed -> record.song?.let { Triple(DuotoneIcons.Reload, "重试下载", onRetry) }
        DownloadCenter.Status.Done -> null
    }

    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 72.dp)
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(MeloraAppearance.tintBlue),
            contentAlignment = Alignment.Center,
        ) {
            SongArtwork(artwork, Modifier.fillMaxSize(), cornerRadius = 10)
            shortcut?.let { (icon, label, onActivate) ->
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f))
                        .clickable(role = Role.Button, onClick = onActivate),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                record.name,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = TextMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    subtitle,
                    modifier = Modifier.weight(1f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = if (record.status == DownloadCenter.Status.Failed) AccentRed else TextSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (downloading) {
                    Text(
                        "$percent%",
                        modifier = Modifier.padding(start = 6.dp),
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = BrandBlue,
                    )
                }
            }
            if (downloading) {
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
                    color = BrandBlue,
                    trackColor = MeloraAppearance.divider,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        IconButton(onClick = onMore, modifier = Modifier.size(44.dp)) {
            Icon(MeloraIcons.MoreVertical, contentDescription = "更多操作", tint = TextMuted, modifier = Modifier.size(18.dp))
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
    val isFavorite = song != null && song.audioUid in favoriteUids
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
        record.fileName?.takeIf { it.isNotBlank() && it !in subtitle }?.let { filename ->
            Text(filename, color = currentMeloraSheetPalette().textSub, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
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

// ---------- 歌单编辑/新建抽屉 ----------

@Composable
internal fun PlaylistCreateHeader(onImportClick: (() -> Unit)?) {
    val palette = currentMeloraSheetPalette()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.playlist_create_action),
            modifier = Modifier.weight(1f).semantics { heading() },
            fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = palette.textMain,
        )
        if (onImportClick != null) {
            Row(
                Modifier.heightIn(min = 48.dp).pageLink(onClick = onImportClick),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(DuotoneIcons.Link, null, tint = palette.textSub, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.playlist_import_link), color = palette.textSub,
                    fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
private fun PlaylistNameSuggestions(name: TextFieldState) {
    val suggestions = stringArrayResource(R.array.playlist_name_suggestions)
    val palette = currentMeloraSheetPalette()
    val state = rememberLazyListState()
    val fill = when {
        palette.isEInk -> palette.card
        palette.isDark -> DarkGlass.chip
        else -> LightSheetFrost.chip
    }
    val shape = RoundedCornerShape(12.dp)
    val chip = Modifier.background(fill, shape)
        .then(if (palette.isEInk) Modifier.border(palette.chipBorder, shape) else Modifier)
    LazyRow(
        state = state,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag("playlist-name-suggestions")
            .then(if (palette.isEInk) Modifier else Modifier.horizontalEdgeFade(state, 24.dp, Color.Unspecified)),
    ) {
        items(suggestions) { suggestion ->
            // 标签保持轻薄，触控区覆盖整行，横滑取消按压时不留下水波纹。
            Box(
                Modifier.pageLink { name.setTextAndPlaceCursorAtEnd(suggestion) }.heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    suggestion, fontSize = 12.sp, lineHeight = 18.sp, color = palette.titleAction,
                    maxLines = 1, modifier = chip.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
    }
}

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
        dragHandle = { MeloraSheetHandle(bottomPadding = if (isRename) 14.dp else 6.dp) },
    ) {
        val palette = currentMeloraSheetPalette()
        LaunchedEffect(sheetState) {
            snapshotFlow {
                sheetState.currentValue == SheetValue.Expanded && !sheetState.isAnimationRunning
            }.first { it }
            focusRequester.requestFocus()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            if (isRename) {
                PlaylistSheetHeader(DuotoneIcons.Rename, "重命名歌单", "输入新的歌单标题")
                Spacer(Modifier.height(16.dp))
            } else {
                PlaylistCreateHeader(onImport?.let { open -> { closeSheet(open) } })
                Spacer(Modifier.height(6.dp))
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = palette.sheetCard,
                border = palette.chipBorder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        state = name,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = TextStyle(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textMain,
                        ),
                        cursorBrush = SolidColor(palette.brand),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        onKeyboardAction = { submit() },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester),
                        decorator = { innerTextField ->
                            Box(Modifier.fillMaxWidth().heightIn(min = 50.dp), contentAlignment = Alignment.CenterStart) {
                                if (name.text.isEmpty()) {
                                    Text(
                                        text = if (isRename) "歌单名称…" else stringResource(R.string.playlist_name_hint),
                                        fontSize = 15.sp,
                                        color = palette.textSub,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                    if (name.text.isNotEmpty()) {
                        IconButton(onClick = { name.clearText() }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                MeloraIcons.Close,
                                contentDescription = stringResource(R.string.playlist_name_clear),
                                tint = palette.textMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (!isRename) {
                Spacer(Modifier.height(6.dp))
                PlaylistNameSuggestions(name)
            }

            Spacer(Modifier.height(if (isRename) 20.dp else 16.dp))

            PlaylistSheetActions(
                onSecondary = { closeSheet(onDismiss) },
                onConfirm = submit,
                secondaryText = if (isRename) "取消" else stringResource(android.R.string.cancel),
                confirmText = if (isRename) "保存修改" else stringResource(R.string.playlist_create_confirm),
                confirmEnabled = name.text.isNotBlank(),
                primaryWeight = if (isRename) 1.6f else 1f,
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

@Composable
private fun UserPlaylistArtwork(playlist: UserLibrary.UserPlaylist, size: Dp = 48.dp, collage: Boolean = false) {
    val palette = currentMeloraSheetPalette()
    val songs = remember(playlist.songs, collage) {
        if (!collage) emptyList() else playlist.songs.distinctBy { it.img ?: it.audioUid }.take(4)
    }
    val shape = RoundedCornerShape(if (collage) 16.dp else 11.dp)
    Box(
        Modifier.size(size).clip(shape).background(palette.segmentTrack),
        contentAlignment = Alignment.Center,
    ) {
        if (songs.size == 4) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                repeat(2) { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        repeat(2) { column ->
                            val cover = rememberOnlineSongCover(songs[row * 2 + column], enabled = true)
                            SongArtwork(cover, Modifier.weight(1f).fillMaxHeight(), cornerRadius = 0, crossfade = false)
                        }
                    }
                }
            }
        } else {
            val cover = rememberOnlineSongCover(playlist.songs.firstOrNull(), enabled = true)
            if (cover != null && isLoadableArtworkUri(cover)) {
                SongArtwork(cover, Modifier.fillMaxSize(), cornerRadius = if (collage) 0 else 11, crossfade = false)
            } else {
                Icon(DuotoneIcons.Playlist, null, Modifier.size(if (collage) size * 0.5f else 26.dp), tint = palette.textSub)
            }
        }
    }
}

@Composable
private fun playlistSongCount(count: Int): String = if (count == 0) {
    stringResource(R.string.playlist_empty_label)
} else {
    pluralStringResource(R.plurals.playlist_song_count, count, count)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistDeleteConfirmSheet(
    playlist: UserLibrary.UserPlaylist,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    MeloraBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                UserPlaylistArtwork(playlist)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        playlist.name, modifier = Modifier.semantics { heading() },
                        fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = palette.textMain,
                    )
                    Text(playlistSongCount(playlist.songs.size), fontSize = 13.sp, lineHeight = 18.sp, color = palette.textSub)
                }
            }
            Text(
                stringResource(
                    if (playlist.songs.isEmpty()) R.string.playlist_delete_empty_warning else R.string.playlist_delete_warning,
                ),
                modifier = Modifier.padding(top = 16.dp, bottom = 20.dp),
                fontSize = 14.sp, lineHeight = 20.sp, color = palette.textSub,
            )
            MeloraSheetActionBar(
                secondaryText = stringResource(R.string.playlist_delete_cancel),
                onSecondary = { closeSheet(onDismiss) },
                primaryText = stringResource(R.string.playlist_delete_action),
                onPrimary = { closeSheet(onConfirm) },
                minHeight = 48.dp,
                stackWhenLabelsOverflow = true,
                destructivePrimary = true,
            )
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
        actions = {
            IconButton(onClick = onImport) {
                Icon(MeloraIcons.Link, stringResource(R.string.playlist_import_action), Modifier.size(23.dp), tint = TextMain)
            }
            IconButton(onClick = onCreate) {
                Icon(MeloraIcons.Add, stringResource(R.string.playlist_create_action), tint = TextMain)
            }
        },
    ) {
        if (playlists.isEmpty()) {
            EmptyState(
                "还没有自建歌单\n可从右上角新建或导入",
                Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
            )
        } else {
            LibraryItems(playlists, listState, { it.id }) { playlist, _ ->
                Row(
                    modifier = Modifier.fillMaxWidth().pageLink { onOpen(playlist) }
                        .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UserPlaylistArtwork(playlist)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(playlist.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextMain,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(playlistSongCount(playlist.songs.size), fontSize = 12.sp, color = TextSub,
                            modifier = Modifier.padding(top = 2.dp))
                    }
                    IconButton(onClick = { moreTarget = playlist }) {
                        Icon(MeloraIcons.MoreVertical, contentDescription = "更多选项", tint = TextMuted, modifier = Modifier.size(20.dp))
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
internal fun UserPlaylistDetail(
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
        submitLibraryWrite { UserLibrary.removeFromPlaylist(current.id, song.audioUid) }
    }
    val songs = current.songs
    val source = remember(songs) { LibraryPlaybackSource(songs) }
    val listState = key(current.id) { rememberLazyListState() }
    val scrollToTop = rememberFastScrollToTop(listState)
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }
    var showMoreMenu by remember { mutableStateOf(false) }
    val queueId = userPlaylistQueueId(current.id)
    val (queueActive, queuePlaying) = rememberQueuePlayback(queueId)
    val playButton = collectionPlayButton(queueActive, queuePlaying, canResume = false, resumeLabel = "继续播放")
    val playAll = {
        if (playButton.intent == CollectionPlayIntent.Toggle) PlaybackController.toggle()
        else PlaybackController.playQueue(context, songs.toUiTracks(), 0, queueId)
    }
    val currentDensity = LocalDensity.current
    val query = key(current.id) { rememberTextFieldState() }
    val selection = remember(current.id) { SongSelectionState() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = usesWideCollectionDetail(maxWidth, maxHeight, currentDensity.fontScale)
        val titleHeight = chromeTitleHeight()
        val optionsFirst = useLandscapeDetailActions(maxWidth) && songs.isNotEmpty()
        val searching = if (wide) query.text.toString().trim() else ""
        val filtered = remember(songs, searching) { FilteredSongs(songs, searching) }
        val visibleSongs = filtered.items
        val selecting = wide && selection.active
        val goBack = {
            if (selecting) selection.finish() else onBack()
        }
        LaunchedEffect(wide, songs.isEmpty()) {
            if (!wide || songs.isEmpty()) selection.finish()
        }
        BackHandler(onBack = goBack)
        ChromeScaffold(
            expectedTopBarHeight = if (wide) 0.dp else titleHeight,
            topBar = {
                if (!wide) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(titleHeight).background(chromeHeaderColor())
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChromeBackButton(goBack)
                        Box(
                            modifier = Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            ChromeTitle(current.name)
                        }
                        if (optionsFirst) UserPlaylistOptions { showMoreMenu = true }
                        if (songs.isNotEmpty()) {
                            PlayAllPill(
                                modifier = Modifier.padding(end = if (optionsFirst) 8.dp else 4.dp),
                                label = playButton.label, pause = playButton.pause, onClick = playAll,
                            )
                        }
                        if (!optionsFirst) UserPlaylistOptions { showMoreMenu = true }
                    }
                }
            },
            bottomBar = {
                if (wide) SongBatchActionsBar(selection, visibleSongs)
            },
        ) {
            val panel = if (wide) {
                Modifier.widthIn(max = CollectionDetailMaxWidth)
                    .padding(
                        start = CollectionDetailSidePadding, end = CollectionDetailSidePadding,
                        top = LocalChromeTopInset.current + 10.dp, bottom = 12.dp,
                    )
                    .collectionPanel().testTag("user-playlist-panel")
            } else Modifier
            Column(Modifier.align(Alignment.TopCenter).then(panel).fillMaxSize()) {
                if (wide) {
                    CollectionDetailBanner(
                        image = null, title = current.name, section = "自建歌单",
                        contextLine = "我的列表", summary = playlistSongCount(songs.size), description = "",
                        onBack = goBack,
                        artwork = { size -> UserPlaylistArtwork(current, size, collage = true) },
                    ) {
                        UserPlaylistControls(
                            query = query,
                            selection = selection,
                            songs = visibleSongs,
                            playlistEmpty = songs.isEmpty(),
                            playLabel = playButton.label,
                            pause = playButton.pause,
                            onPlay = playAll,
                            onShuffle = {
                                PlaybackController.playQueue(context, songs.shuffled().toUiTracks(), 0, queueId)
                            },
                            onOptions = { showMoreMenu = true },
                        )
                    }
                }
                if (visibleSongs.isEmpty()) {
                    val message = if (songs.isEmpty()) {
                        "歌单还是空的\n在歌曲更多菜单中添加到歌单"
                    } else "没有找到相关歌曲"
                    EmptyState(message, Modifier.fillMaxSize().padding(top = if (wide) 0.dp else LocalChromeTopInset.current))
                } else {
                    LazyColumn(
                        overscrollEffect = rememberListEdgeEffect(),
                        state = listState,
                        modifier = Modifier.fillMaxSize().testTag("user-playlist-tracks"),
                        contentPadding = if (wide) PaddingValues(top = 8.dp, bottom = 12.dp)
                        else chromeContentPadding(PaddingValues(bottom = 24.dp)),
                    ) {
                        itemsIndexed(visibleSongs, key = { index, song -> "${song.audioUid}:${filtered.sourceIndex(index)}" }) { index, song ->
                            val sourceIndex = filtered.sourceIndex(index)
                            OnlineSongRow(
                                song = song,
                                showAlbum = true,
                                leadingIndex = (sourceIndex + 1).takeIf { wide },
                                highlightContainer = wide,
                                selectionMode = selecting,
                                selected = song.audioUid in selection.selectedUids,
                                onMore = { moreSong = song },
                                onRemoveFromPlaylist = { pendingRemoval = song },
                                onClick = {
                                    if (selecting) selection.toggle(song.audioUid)
                                    else PlaybackController.playLibrarySong(context, source, sourceIndex, queueId)
                                },
                            )
                        }
                    }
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
        MeloraConfirmSheet(
            title = "从歌单移除",
            message = "将《${song.name}》从「${current.name}」移除？",
            confirmText = "移除",
            onDismiss = { pendingRemoval = null },
            onConfirm = {
                pendingRemoval = null
                removeSong(song)
            },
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

@Composable
private fun UserPlaylistOptions(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(MeloraIcons.MoreVertical, "歌单选项", tint = TextMain, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun UserPlaylistControls(
    query: TextFieldState,
    selection: SongSelectionState,
    songs: List<OnlineSong>,
    playlistEmpty: Boolean,
    playLabel: String,
    pause: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onOptions: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val inline = maxWidth >= 448.dp + 96.dp * (scale - 1f)
        val hasSecondRow = !inline && !playlistEmpty
        val barHeight = if (hasSecondRow) 92.dp else 48.dp
        val playControls: @Composable () -> Unit = {
            PlayAllPill(
                filled = true, enabled = !playlistEmpty,
                label = playLabel, pause = pause, onClick = onPlay,
            )
            IconButton(onClick = onShuffle, enabled = !playlistEmpty) {
                Icon(
                    MeloraIcons.Shuffle, "随机播放全部",
                    tint = if (playlistEmpty) TextMuted else TextSub, modifier = Modifier.size(20.dp),
                )
            }
            UserPlaylistOptions(onOptions)
        }
        val filterControls: @Composable () -> Unit = {
            CollectionSongSearch(query, Modifier.width(if (inline) 184.dp else 204.dp))
            SongSelectionButton(onClick = selection::start, enabled = songs.isNotEmpty(), modifier = Modifier.size(44.dp))
        }
        Column(
            Modifier.fillMaxWidth().height(barHeight),
            verticalArrangement = Arrangement.Center,
        ) {
            if (selection.active) {
                SongSelectionTopBar(selection, songs, inline = true) {}
            } else {
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    playControls()
                    if (inline && !playlistEmpty) {
                        Spacer(Modifier.weight(1f))
                        filterControls()
                    }
                }
                if (hasSecondRow) {
                    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                        filterControls()
                    }
                }
            }
        }
    }
}
