package com.leyu.melora.ui.common

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import com.leyu.melora.playback.BookResumePoint
import androidx.compose.foundation.shape.RoundedCornerShape
import com.leyu.melora.ui.theme.MeloraAppearance
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.sdk.KwBookPageUnavailableException
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.formatPlayCountLabel
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PLAYLIST_DETAIL_TTL_MS
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.songPageCodec
import com.leyu.melora.playback.sdk.coverKind
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchScreen
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

internal fun BookResumePoint.chapterProgressLabel(): String? = when {
    completed -> "已听完"
    durationMs > 0 && positionMs > 0 -> "已听 " + (positionMs.toDouble() / durationMs * 100).toInt().coerceIn(0, 99) + "%"
    else -> null
}

internal val PlaylistControlsHeight = 50.6.dp

private class BookChapterHighlight(val uid: String) {
    val opacity = Animatable(1f)
}

@Composable
private fun Modifier.bookChapterHighlight(highlight: BookChapterHighlight?): Modifier {
    if (highlight == null) return this
    val fill = BrandBlue.copy(alpha = if (MeloraAppearance.isDark) 0.20f else 0.13f)
    return drawBehind {
        val inset = minOf(8.dp.toPx(), size.width / 4f)
        drawRoundRect(
            color = fill.copy(alpha = fill.alpha * highlight.opacity.value),
            topLeft = Offset(inset, 0f),
            size = Size(size.width - inset * 2, size.height),
            cornerRadius = CornerRadius(12.dp.toPx()),
        )
    }.semantics { stateDescription = "已定位章节" }
}

/** 使用自然流中的占位项定位；不再读取已被 native stickyHeader 平移后的坐标。 */
internal fun shouldPinPlaylistControls(firstVisibleIndex: Int, controlBarTop: Int?, headerBottom: Int): Boolean =
    controlBarTop?.let { it <= headerBottom } ?: (firstVisibleIndex > 1)

internal fun LazyListState.playlistControlsPinned(headerBottom: Int): Boolean {
    val first = firstVisibleItemIndex
    if (first == 0 && firstVisibleItemScrollOffset == 0) return false
    val layout = layoutInfo
    val top = layout.visibleItemsInfo.firstOrNull { it.key == "controlBar" }
        ?.let { it.offset - layout.viewportStartOffset }
    return shouldPinPlaylistControls(first, top, headerBottom)
}

internal fun restoreBookAlbumDetail(raw: JSONObject): OnlinePlaylist? =
    OnlinePlaylist.from(raw)?.takeIf { it.isBookAlbum && bookAlbumRef(it.source, it.id) != null }

internal val bookAlbumDetailSaver = Saver<OnlinePlaylist?, String>(
    save = { it?.raw?.toString() },
    restore = { runCatching { restoreBookAlbumDetail(JSONObject(it)) }.getOrNull() },
)

/**
 * 通用歌单/专辑详情：头部信息 + 播放全部 + 歌曲列表。
 * 由搜索、歌单、听书、发现页共用，避免多份实现。
 */
@Composable
fun PlaylistDetailContent(
    playlist: OnlinePlaylist,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    emptyHint: String = "歌单暂无可播放歌曲",
    loadBookPage: (suspend (String, Int) -> KwBookApi.BookChapters)? = null,
    standalone: Boolean = false,
) {
    val book = if (playlist.isBookAlbum && playlist.source == "kw") bookAlbumRef(playlist.source, playlist.id) else null
    val keyword = playlist.name.trim()
    if (book == null || keyword.isEmpty()) {
        PlaylistDetailPage(playlist, onBack, modifier, emptyHint, loadBookPage, standalone)
        return
    }
    key(book.id) {
        var searchingVersions by rememberSaveable { mutableStateOf(false) }
        DetailPageHost(
            target = keyword.takeIf { searchingVersions },
            modifier = modifier,
            detail = { query ->
                val onClose = { searchingVersions = false }
                BackHandler(onBack = onClose)
                var category by rememberSaveable { mutableStateOf(SearchCategory.Audiobook) }
                SearchScreen(
                    category = category,
                    onCategoryChange = { category = it },
                    navigationIcon = {
                        IconButton(onClick = onClose) {
                            Icon(MeloraIcons.Back, contentDescription = "返回原专辑", tint = TextMain)
                        }
                    },
                    initialQuery = query,
                    isDetail = true,
                    excludedKuwoBookId = book.id,
                )
            },
        ) {
            PlaylistDetailPage(
                playlist, onBack, Modifier, emptyHint, loadBookPage, standalone,
                onSearchVersions = { searchingVersions = true },
            )
        }
    }
}

@OptIn(ExperimentalHazeApi::class)
@Composable
private fun PlaylistDetailPage(
    playlist: OnlinePlaylist,
    onBack: () -> Unit,
    modifier: Modifier,
    emptyHint: String,
    loadBookPage: (suspend (String, Int) -> KwBookApi.BookChapters)?,
    standalone: Boolean,
    onSearchVersions: (() -> Unit)? = null,
) {
    // 同 ID 跨平台不是同一详情；同时重建状态并取消旧页面的分页协程。
    key(playlist.source, playlist.id, playlist.isBookAlbum) {
        BoxWithConstraints(modifier.fillMaxSize()) {
            val expanded = usesWideCollectionDetail(maxWidth, maxHeight, LocalDensity.current.fontScale)
            val stageModifier = if (expanded) {
                Modifier.widthIn(max = CollectionDetailMaxWidth).fillMaxWidth()
                    .padding(horizontal = CollectionDetailSidePadding)
            } else {
                Modifier.fillMaxWidth()
            }

            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            val listState = rememberLazyListState()
            val scrollToTop = rememberFastScrollToTop(listState)
            val controlBarHazeState = rememberHazeState()
            val blurEnabled = componentHeadersBlurred()
            val bodyHazeModifier = if (blurEnabled) {
                Modifier.hazeSource(controlBarHazeState)
            } else {
                Modifier
            }
            val isBook = playlist.isBookAlbum
            val book = remember(playlist.source, playlist.id, isBook) {
                if (isBook) bookAlbumRef(playlist.source, playlist.id) else null
            }
            val detailCacheKey = book?.detailCacheKey ?: "playlistDetail.${playlist.source}.${playlist.id}"
            val loadChapters: suspend (Int) -> KwBookApi.BookChapters = { page ->
                loadBookPage?.invoke(playlist.id, page) ?: OnlineRepository.bookChapters(
                    context, playlist.source, checkNotNull(book) { "此平台暂未接入听书目录" }.id, page,
                )
            }
            var activeBookPage by rememberSaveable(detailCacheKey) { mutableIntStateOf(0) }
            val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
            var bookDescending by rememberSaveable(detailCacheKey) { mutableStateOf(false) }
            var bookPickerOpen by remember { mutableStateOf(false) }
            var pendingBookUid by remember { mutableStateOf<String?>(null) }
            var highlightedBookChapter by remember { mutableStateOf<BookChapterHighlight?>(null) }
            var bookPageLoading by remember { mutableStateOf(false) }
            var refreshingBook by remember { mutableStateOf(false) }
            var refreshingSongs by remember(detailCacheKey) { mutableStateOf(false) }
            var bookRequestJob by remember(detailCacheKey) { mutableStateOf<Job?>(null) }
            val selection = remember { SongSelectionState() }
            // 目录连续展示；每个上游分页只存一份快照。
            val initialBookWindow = remember(detailCacheKey) {
                if (activeBookPage > 0 || !MeloraSettings.rememberProgress.value) {
                    book?.let { BookChapterCache.peek(it, activeBookPage.coerceAtLeast(1)) }
                } else null
            }
            var bookCatalog by remember(detailCacheKey) {
                mutableStateOf(BookCatalogState(initialBookWindow?.let { mapOf(it.page to it) }.orEmpty()))
            }
            var bookMetadata by remember(detailCacheKey) { mutableStateOf(initialBookWindow?.metadata) }
            val entryKey = OnlineRepository.playlistEntryPageKey(playlist)
            fun playlistWindow(ttlMs: Long) = OnlineCache.newest<SongPage>(detailCacheKey, entryKey, ttlMs) {
                it.list.isNotEmpty()
            }
            var songSnapshot by remember(detailCacheKey) {
                mutableStateOf(if (!isBook) playlistWindow(Long.MAX_VALUE) else null)
            }
            val songs = remember(bookCatalog, songSnapshot) {
                if (isBook) bookCatalog.items else songSnapshot?.list.orEmpty()
            }
            val sourceUids = remember(songs, isBook) {
                if (isBook) emptyList() else songs.map(OnlineSong::audioUid)
            }
            val query = rememberTextFieldState()
            val filter = if (expanded && !isBook) query.text.toString().trim() else ""
            val filtered = remember(songs, filter) { FilteredSongs(songs, filter) }
            val displaySongs = remember(filtered, bookDescending) {
                if (isBook && bookDescending) songs.asReversed() else filtered.items
            }
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = if (isBook && expanded && maxWidth >= 932.dp * fontScale) 2 else 1
            val showChapterResume = maxWidth >= 790.dp * fontScale
            val inlineBookTools = isBook && expanded && maxWidth >= 740.dp * fontScale
            LaunchedEffect(filter) {
                if (filter.isNotEmpty()) listState.scrollToItem(0)
            }
            val bookTotal = bookMetadata?.total?.takeIf { isBook && it > 0 }
            val totalCount = if (isBook) bookTotal ?: songs.size
                else songSnapshot?.total?.takeIf { it > 0 } ?: songs.size
            val chapterPages = remember(bookCatalog) {
                bookCatalog.pages.toSortedMap().flatMap { (page, data) -> data.items.map { it.uid to page } }
                    .distinctBy { it.first }.toMap()
            }
            val visibleBookPage by remember(isBook, chapterPages, listState) {
                derivedStateOf {
                    if (!isBook || chapterPages.isEmpty()) null
                    else listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { chapterPages[it.key] }
                }
            }
            val activePage = visibleBookPage ?: activeBookPage.coerceAtLeast(1)
            val hasMore = if (isBook) bookCatalog.nextPage(bookDescending) != null else songSnapshot?.hasMore() ?: false
            var loading by remember(detailCacheKey) { mutableStateOf(songs.isEmpty()) }
            var error by remember(detailCacheKey) { mutableStateOf<PlaylistLoadError?>(null) }
            var loadingMore by remember(detailCacheKey) { mutableStateOf(false) }
            val titleActions = useLandscapeDetailActions(maxWidth)
            // 为目录范围、排序和标题同时留位。翻页时不根据当前目录文字长度切换布局。
            val chapterToolsWidth = 188.dp + 110.dp * (fontScale - 1f)
            val separateChapterBar = titleActions && isBook && maxWidth < chapterToolsWidth + 380.dp + 156.dp * (fontScale - 1f)
            val listToolbar = !titleActions || separateChapterBar
            val controlBarHeight = when {
                !listToolbar -> 0.dp
                expanded -> 54.dp
                else -> PlaylistControlsHeight
            }
            val bookScrollInsetPx = with(LocalDensity.current) { (controlBarHeight + 8.dp).roundToPx() }
            val bookIntro = bookMetadata?.description?.takeIf(String::isNotBlank) ?: playlist.description
            val bookHeat = bookMetadata?.playCount?.takeIf { it > 0 }
                ?.let { formatPlayCountLabel(it.toString()) } ?: playlist.playCountLabel
            val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
            val initialTrack = remember { PlaybackController.state.value.current }
            val currentTrack by remember {
                PlaybackController.state.map { it.current }
                    .distinctUntilChanged { old, new ->
                        old?.audioUid == new?.audioUid && old?.source == new?.source &&
                            old?.raw?.optString("albumId") == new?.raw?.optString("albumId")
                    }
            }.collectAsStateWithLifecycle(initialValue = initialTrack)
            val currentBookSong = remember(
                currentTrack?.audioUid,
                currentTrack?.source,
                currentTrack?.raw?.optString("albumId"),
                playlist.source,
                playlist.id,
            ) {
                OnlineSong.from(currentTrack?.raw)?.takeIf { book != null && it.bookAlbumRef() == book }
            }
            var moreSong by remember { mutableStateOf<OnlineSong?>(null) }

            fun beginBookRequest(append: Boolean = false): Long {
                val (requestState, generation) = bookCatalog.beginRequest()
                bookCatalog = requestState
                bookRequestJob?.cancel()
                if (!append) {
                    pendingBookUid = null
                    highlightedBookChapter = null
                }
                return generation
            }

            fun applyBookResponse(
                generation: Long,
                requestedPage: Int,
                response: KwBookApi.BookChapters,
                targetUid: String?,
                preserveScroll: Boolean,
                directionOnAccept: Boolean?,
                append: Boolean,
            ) {
                if (!bookCatalog.isCurrentRequest(generation)) return
                if (response.items.isEmpty()) {
                    if (bookCatalog.pages.values.all { it.items.isEmpty() }) {
                        error = PlaylistLoadError("听书目录加载失败，请重试")
                    } else {
                        PlaybackController.postMessage(context, "目录加载失败，已保留当前章节")
                    }
                    return
                }
                val previousMetadata = bookMetadata
                    ?: book?.let { BookChapterCache.peek(it, 1)?.metadata }
                val advertisedTotal = playlist.total.takeIf { it > 0 }
                val metadata = response.metadata.copy(
                    description = response.metadata.description.ifBlank { previousMetadata?.description.orEmpty() },
                    playCount = response.metadata.playCount.takeIf { it > 0 } ?: previousMetadata?.playCount ?: 0,
                    total = response.metadata.total.takeIf { it > 0 }?.let {
                        if (response.hasMore && requestedPage > 1) maxOf(it, previousMetadata?.total ?: 0) else it
                    }
                        ?: previousMetadata?.total?.takeIf { it > 0 }
                        ?: advertisedTotal ?: 0,
                    author = response.metadata.author.ifBlank { previousMetadata?.author.orEmpty() },
                    artwork = response.metadata.artwork ?: previousMetadata?.artwork,
                    releaseDate = response.metadata.releaseDate.ifBlank { previousMetadata?.releaseDate.orEmpty() },
                    language = response.metadata.language.ifBlank { previousMetadata?.language.orEmpty() },
                )
                val enriched = response.copy(page = requestedPage, metadata = metadata)
                val nextWindow = bookCatalog.accept(generation, requestedPage, enriched, append)
                if (nextWindow === bookCatalog) {
                    PlaybackController.postMessage(context, "目录返回了重复内容，请稍后重试")
                    return
                }
                bookCatalog = nextWindow
                bookMetadata = metadata
                if (!append) activeBookPage = requestedPage
                directionOnAccept?.let { bookDescending = it }
                error = null
                if (!preserveScroll && !append) {
                    pendingBookUid = targetUid
                    if (targetUid == null) {
                        // 排序只替换目录。页头还可见时保留原位置；已吸顶时保持操作栏原位，
                        // 从新窗口首章开始。与数据一起交给下一次布局，避免先跳页再纠正的闪动。
                        val index = listState.firstVisibleItemIndex
                        listState.requestScrollToItem(
                            index = index.coerceAtMost(1),
                            scrollOffset = if (index <= 1) listState.firstVisibleItemScrollOffset else 0,
                        )
                    }
                }
            }

            fun requestBookPage(
                requestedPage: Int,
                targetEpisode: Int? = null,
                targetUid: String? = null,
                preserveScroll: Boolean = false,
                directionOnAccept: Boolean? = null,
                append: Boolean = false,
                refresh: Boolean = false,
                fallbackToFirst: Boolean = false,
            ) {
                if (!isBook) return
                if (book == null) {
                    loading = false
                    error = PlaylistLoadError("此平台暂未接入听书目录")
                    return
                }
                val hasTarget = targetUid != null || targetEpisode != null
                val matches: (OnlineSong) -> Boolean = { song ->
                    if (targetUid != null) song.uid == targetUid else bookEpisodeNumber(song.name) == targetEpisode
                }
                val generation = beginBookRequest(append)
                if (hasTarget) {
                    val loaded = songs.firstOrNull(matches)
                    if (loaded != null) {
                        pendingBookUid = loaded.uid
                        bookRequestJob = null
                        bookPageLoading = false
                        refreshingBook = false
                        loading = false
                        return
                    }
                }
                bookPageLoading = true
                refreshingBook = refresh
                loading = songs.isEmpty()
                error = null
                bookRequestJob = scope.launch {
                    try {
                        if (hasTarget) {
                            val found = findBookChapterPage(requestedPage, matches) { page, validate ->
                                BookChapterCache.load(context, book, page, validate = validate) { loadChapters(page) }
                            }
                            if (!bookCatalog.isCurrentRequest(generation)) return@launch
                            if (found == null) {
                                val target = targetEpisode?.let { "第 $it 集／章" } ?: "当前章节"
                                PlaybackController.postMessage(context, "未找到$target，已保留原位置")
                            } else {
                                applyBookResponse(generation, found.page, found, found.items.first(matches).uid,
                                    false, directionOnAccept, false)
                            }
                        } else {
                            var preview: KwBookApi.BookChapters? = null
                            val seen = if (append) songs.mapTo(hashSetOf(), OnlineSong::uid) else emptySet()
                            suspend fun loadWindow(page: Int): KwBookApi.BookChapters {
                                val knownTotal = maxOf(bookTotal ?: 0, BookChapterCache.peek(book, 1)?.total ?: 0)
                                return BookChapterCache.load(
                                    context, book, page,
                                    force = refresh,
                                    acceptCached = { it.hasMore || knownTotal.toLong() <= page.toLong() * BookCatalogPaging.PAGE_SIZE },
                                    validate = { result ->
                                        check(!append || result.items.any { it.uid !in seen }) { "目录返回了重复内容，请稍后重试" }
                                    },
                                    onCached = { cached ->
                                        // 续载只在新页可用后追加，旧末页缓存不能提前关闭重试入口。
                                        if (!append && !refresh) {
                                            preview = cached
                                            applyBookResponse(generation, page, cached, null, preserveScroll, directionOnAccept, false)
                                        }
                                    },
                                ) { loadChapters(page) }
                            }
                            val fresh = try {
                                loadWindow(requestedPage)
                            } catch (unavailable: KwBookPageUnavailableException) {
                                if (!fallbackToFirst || requestedPage == 1) throw unavailable
                                loadWindow(1)
                            }
                            if (!bookCatalog.isCurrentRequest(generation)) return@launch
                            if (fresh !== preview) {
                                applyBookResponse(generation, fresh.page, fresh, null,
                                    preserveScroll = preserveScroll || preview != null,
                                    directionOnAccept = directionOnAccept, append = append || refresh && fresh.page in bookCatalog.pages)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (bookCatalog.isCurrentRequest(generation)) {
                            val unavailable = failure is KwBookUnavailableException
                            if (unavailable) {
                                bookPickerOpen = false
                                selection.finish()
                            }
                            if (unavailable || bookCatalog.pages.values.all { it.items.isEmpty() }) {
                                error = PlaylistLoadError(failure.message ?: "听书目录加载失败", unavailable)
                            } else {
                                PlaybackController.postMessage(context, failure.message ?: "目录加载失败，已保留当前章节")
                            }
                        }
                    } finally {
                        if (bookCatalog.isCurrentRequest(generation)) {
                            loading = false
                            bookPageLoading = false
                            refreshingBook = false
                            bookRequestJob = null
                        }
                    }
                }
            }

            suspend fun loadFirstPage(force: Boolean = false) {
                if (force && refreshingSongs) return
                if (force) refreshingSongs = true
                var previous = songSnapshot
                try {
                    val first = (if (force) null else playlistWindow(PLAYLIST_DETAIL_TTL_MS)) ?: OnlineCache.refreshPage(
                        context, entryKey, PLAYLIST_DETAIL_TTL_MS, songPageCodec,
                        force = force,
                        acceptCached = { it.list.isNotEmpty() },
                        onCached = { restored ->
                            if (songSnapshot == null && restored.list.isNotEmpty()) {
                                previous = restored
                                songSnapshot = restored
                                OnlineCache.rememberPlaylistWindow(entryKey, detailCacheKey, restored)
                            }
                        },
                    ) { OnlineRepository.playlistEntryPage(context, playlist) }
                    if (force || songSnapshot === previous) {
                        songSnapshot = first
                        OnlineCache.rememberPlaylistWindow(entryKey, detailCacheKey, first)
                    }
                    error = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (empty: OnlineRepository.NoPlayablePlaylist) {
                    if (songSnapshot?.list.isNullOrEmpty()) songSnapshot = empty.snapshot
                    error = null
                } catch (failure: Exception) {
                    if (songSnapshot?.list.isNullOrEmpty()) {
                        error = PlaylistLoadError(failure.message ?: "歌单加载失败")
                    } else if (force) {
                        PlaybackController.postMessage(context, failure.message ?: "歌单同步失败")
                    }
                } finally {
                    loading = false
                    refreshingSongs = false
                }
            }

            LaunchedEffect(detailCacheKey) {
                if (isBook) {
                    val savedPage = if (activeBookPage == 0 && book != null && MeloraSettings.rememberProgress.value) {
                        withContext(Dispatchers.IO) {
                            BookListeningProgress.readAlbum(context, book.source, book.id)?.song?.let(::knownBookPage)
                        }
                    } else null
                    requestBookPage(savedPage ?: activeBookPage.coerceAtLeast(1), preserveScroll = true,
                        fallbackToFirst = savedPage != null)
                } else loadFirstPage()
            }

            val retry: () -> Unit = {
                if (!loading) {
                    loading = true
                    if (isBook) requestBookPage(activeBookPage.coerceAtLeast(1), preserveScroll = true, refresh = true)
                    else scope.launch { loadFirstPage() }
                }
            }

            fun loadMore() {
                if (isBook) {
                    if (!bookPageLoading && pendingBookUid == null) {
                        bookCatalog.nextPage(bookDescending)?.let { requestBookPage(it, append = true) }
                    }
                    return
                }
                if (loadingMore) return
                val previousSongs = songSnapshot ?: return
                if (!previousSongs.hasMore()) return
                loadingMore = true
                scope.launch {
                    try {
                        val nextPage = previousSongs.page + 1
                        runCatchingCancellable {
                            OnlineRepository.playlistSongs(context, playlist.source, playlist.id, nextPage)
                        }.onSuccess { result ->
                            if (songSnapshot !== previousSongs) return@onSuccess
                            songSnapshot = previousSongs.append(result, nextPage).also {
                                OnlineCache.replaceIfSame(detailCacheKey, previousSongs, it)
                            }
                        }.onFailure { PlaybackController.postMessage(context, it.message ?: "加载更多失败") }
                    } finally {
                        loadingMore = false
                    }
                }
            }

            val locationUid = pendingBookUid
            val locationGeneration = bookCatalog.requestGeneration
            LaunchedEffect(
                bookCatalog,
                locationUid,
                selection.active,
                bookDescending,
                bookScrollInsetPx,
                columns,
            ) {
                if (locationUid == null || !bookCatalog.isCurrentRequest(locationGeneration)) return@LaunchedEffect
                val itemIndex = displaySongs.indexOfFirst { it.uid == locationUid }
                if (itemIndex !in displaySongs.indices) {
                    PlaybackController.postMessage(context, "目录中未找到当前章节")
                    pendingBookUid = null
                    return@LaunchedEffect
                }
                // 横屏操作合入标题栏时，列表头只剩资料卡。
                val hasInlineHeaders = !selection.active
                listState.scrollToItem(
                    index = itemIndex / columns + when {
                        !hasInlineHeaders -> 0
                        listToolbar -> 2
                        else -> 1
                    },
                    scrollOffset = if (hasInlineHeaders) -bookScrollInsetPx else 0,
                )
                // 滚动可能挂起，更新目录的后续请求不能继承已取消的定位。
                if (!bookCatalog.isCurrentRequest(locationGeneration) || pendingBookUid != locationUid) return@LaunchedEffect
                pendingBookUid = null
                val rowKey = displaySongs[itemIndex / columns * columns].uid
                if (listState.layoutInfo.visibleItemsInfo.any { it.key == rowKey }) {
                    highlightedBookChapter = BookChapterHighlight(locationUid)
                }
            }
            LaunchedEffect(highlightedBookChapter) {
                val highlight = highlightedBookChapter ?: return@LaunchedEffect
                delay(1_050)
                highlight.opacity.animateTo(0f, tween(400))
                if (highlightedBookChapter === highlight) highlightedBookChapter = null
            }

            fun locateCurrentBookChapter() {
                val chapter = currentBookSong ?: return
                requestBookPage(knownBookPage(chapter) ?: 1, targetUid = chapter.uid)
            }

            BackHandler { if (selection.active) selection.finish() else onBack() }
            val favoritePlaylists by UserLibrary.favoritePlaylists.collectAsStateWithLifecycle()
            val detailPlaylist = remember(playlist, bookIntro, bookHeat) {
                if (!isBook) playlist else OnlinePlaylist(JSONObject(playlist.raw.toString()).apply {
                    put("description", bookIntro)
                    put("play_count", bookHeat)
                })
            }
            val isFav = favoritePlaylists.any { "${it.source}_${it.id}" == "${playlist.source}_${playlist.id}" }
            // 与 playBook/卡片按钮同一队列身份；听书有断点时续听，不再跳回第一章。
            val playQueueId = remember(playlist.source, playlist.id, isBook) {
                collectionQueueId(playlist.source, playlist.id, isBook)
            }
            val playAll: () -> Unit = {
                if (isBook) {
                    // 目录窗口可能在第1000章附近，播放全部仍从本书第一页开始，不能拿当前窗口冒充整本。
                    PlaybackController.playBook(context, detailPlaylist)
                } else {
                    playlist.markCollectionPlayed(playQueueId)
                    PlaybackController.playQueue(context, songs.toUiTracks(), 0, playQueueId)
                }
            }
            val (queueActive, queuePlaying) = rememberQueuePlayback(playQueueId)
            val resumePoint = if (isBook) rememberBookAlbumResumePoint(playlist.source, playlist.id).first else null
            val playButton = collectionPlayButton(queueActive, queuePlaying, resumePoint != null,
                resumeLabel = if (isBook) "继续收听" else "继续播放")
            val onPlayButton: () -> Unit = {
                when (playButton.intent) {
                    CollectionPlayIntent.Toggle -> PlaybackController.toggle()
                    CollectionPlayIntent.Resume -> resumePoint?.let { PlaybackController.resumeBook(context, it.song) }
                    CollectionPlayIntent.PlayAll -> playAll()
                }
            }

            val header = if (isBook) {
                bookHeaderCopy(bookIntro, playlist.author, bookHeat)
            } else {
                CollectionHeaderCopy(
                    primary = playlist.author.ifBlank { "乐屿精选" },
                    secondary = "${maxOf(totalCount, songs.size)} 首歌曲 · 播放量 ${playlist.playCountLabel.ifBlank { "—" }}",
                    primaryMaxLines = 1,
                )
            }

            val bookControls = if (isBook) BookChapterControls(
                page = activePage,
                total = bookTotal ?: playlist.total.takeIf { it > 0 },
                descending = bookDescending,
                loading = bookPageLoading,
                onPick = { bookPickerOpen = true },
                onToggleDirection = {
                    val descending = !bookDescending
                    BookCatalogPaging.pageForDirection(1, bookTotal, descending)?.let { page ->
                        requestBookPage(page, directionOnAccept = descending)
                    }
                },
            ) else null
            val loadError = error
            val bookUnavailable = loadError?.bookUnavailable == true
            val canPlayPlaylist = if (bookUnavailable) {
                playButton.intent == CollectionPlayIntent.Toggle && queuePlaying
            } else {
                songs.isNotEmpty() || playButton.intent != CollectionPlayIntent.PlayAll
            }
            val showHeader = !selection.active && (expanded || loadError == null && (loading || songs.isNotEmpty()))
            val onFavorite: () -> Unit = { submitLibraryWrite { UserLibrary.toggleFavoritePlaylist(detailPlaylist) } }
            val readyToSelect = displaySongs.isNotEmpty() && loadError == null
            val initialLoading = loading && songs.isEmpty()

            ChromeScaffold(
                modifier = Modifier.fillMaxSize(),
                contentSource = controlBarHazeState,
                expectedTopBarHeight = if (expanded && !selection.active) 0.dp else chromeTitleHeight(),
                topBar = {
                    if (!expanded || selection.active) {
                        SongSelectionTopBar(selection, displaySongs, modifier = stageModifier) {
                            Row(
                                modifier = Modifier.fillMaxWidth().height(chromeTitleHeight())
                                    .background(chromeHeaderColor()).padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ChromeBackButton(onBack)
                                Box(
                                    modifier = Modifier.weight(1f).fillMaxHeight().padding(end = 16.dp)
                                        .titleScrollToTop(scrollToTop),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    ChromeTitle(playlist.name)
                                }
                                if (titleActions && loadError == null && (loading || songs.isNotEmpty())) {
                                    if (bookControls != null && !separateChapterBar) {
                                        Row(
                                            Modifier.width(chapterToolsWidth).testTag("book-chapter-toolbar"),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            BookChapterActions(
                                                bookControls, bookControls.label, CollectionActionSpacing.Regular,
                                                placeholder = initialLoading, alignEnd = true,
                                            )
                                        }
                                    }
                                    LandscapeDetailActions(
                                        canPlay = canPlayPlaylist, favorite = isFav, onFavorite = onFavorite,
                                        onSelect = selection::start, onPlay = onPlayButton, playLabel = playButton.label,
                                        pause = playButton.pause, loading = initialLoading, selectionEnabled = readyToSelect,
                                    )
                                }
                            }
                        }
                    }
                },
                bottomBar = { SongBatchActionsBar(selection, displaySongs) },
            ) {
                val chromeTopInset = LocalChromeTopInset.current
                val paginationFooterKey = "loadMore:${songs.size}"
                val cardRows = expanded && !selection.active
                @Composable
                fun track(index: Int, modifier: Modifier) {
                    val song = displaySongs[index]
                    val number = when {
                        !expanded -> null
                        isBook -> song.raw.optInt("bookOrdinal").takeIf { it > 0 } ?: index + 1
                        else -> filtered.sourceIndex(index) + 1
                    }
                    Box(modifier.bookChapterHighlight(highlightedBookChapter?.takeIf { it.uid == song.uid })) {
                        OnlineSongRow(
                            song = song,
                            leadingIndex = number,
                            isFavorite = song.uid in favoriteUids,
                            onMore = { moreSong = song },
                            selectionMode = selection.active,
                            selected = song.uid in selection.selectedUids,
                            showAlbum = expanded && !isBook,
                            highlightContainer = expanded,
                            onClick = {
                                if (selection.active) {
                                    selection.toggle(song.uid)
                                } else {
                                    playlist.markCollectionPlayed(playQueueId)
                                    val selected = UiTrack.fromOnline(song)
                                    if (isBook) PlaybackController.playTrack(context, selected)
                                    else PlaybackController.playFromCollection(
                                        context,
                                        selected = selected,
                                        startIndex = filtered.sourceIndex(index),
                                        queueId = playQueueId,
                                        sourceUids = sourceUids,
                                    ) { trackIndex -> UiTrack.fromOnline(songs[trackIndex]) }
                                }
                            },
                        )
                    }
                }

                fun LazyListScope.playlistSongItems() {
                    // 每行首章作为稳定锚点，倒序、选集和定位仍按原始章节 UID 工作。
                    items(
                        count = (displaySongs.size + columns - 1) / columns,
                        key = { displaySongs[it * columns].uid },
                    ) { row ->
                        if (columns == 1) track(row, Modifier.fillMaxWidth().then(bodyHazeModifier))
                        else Row(Modifier.fillMaxWidth().then(bodyHazeModifier)) {
                            track(row * 2, Modifier.weight(1f))
                            if (row * 2 + 1 < displaySongs.size) track(row * 2 + 1, Modifier.weight(1f))
                            else Spacer(Modifier.weight(1f))
                        }
                    }
                    if (displaySongs.isEmpty()) item { EmptyState("没有匹配的歌曲") }
                    if (hasMore) {
                        item(key = paginationFooterKey) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(bodyHazeModifier)
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (loadingMore || bookPageLoading) {
                                    Text("正在加载…", fontSize = 13.sp, color = TextMuted)
                                } else {
                                    Text(
                                        text = "上滑加载更多",
                                        fontSize = 13.sp,
                                        color = BrandBlue,
                                        modifier = Modifier
                                            .clickable { loadMore() }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // 读取本页的 inset，吸顶工具栏与状态栏及返回栏共用坐标。
                val chromeTopInsetPx = if (cardRows) 0 else with(LocalDensity.current) { chromeTopInset.roundToPx() }
                val controlBarPinned by remember(listState, chromeTopInsetPx, showHeader, listToolbar) {
                    derivedStateOf { listToolbar && showHeader && listState.playlistControlsPinned(chromeTopInsetPx) }
                }
                val dividerAlpha by animateFloatAsState(
                    targetValue = if (controlBarPinned && !blurEnabled) 1f else 0f,
                    animationSpec = tween(durationMillis = 200),
                    label = "stuckDivider",
                )
                val count = maxOf(totalCount.takeIf { it > 0 } ?: playlist.total, songs.size)
                val countLabel = if (count > 0) if (isBook) "$count 章" else "$count 首" else ""
                val collectionDescription = if (isBook) bookIntro else playlist.description
                val collectionHeat = if (isBook) bookHeat else playlist.playCountLabel
                val platform = PlatformSource.musicPlatform(playlist.source)
                val sourceLabel = platform?.let { sourceAliasDisplayMusic(it.id, it.officialLabel.orEmpty()) }.orEmpty()
                val collectionContext = listOf(
                    sourceLabel, collectionHeat.takeIf(String::isNotBlank)?.let { "$it 次播放" }.orEmpty(),
                ).filter(String::isNotBlank).joinToString("  ·  ")
                val author = if (isBook) bookMetadata?.author.orEmpty().ifBlank { playlist.author } else playlist.author
                val collectionSummary = listOf(
                    if (isBook && author.isNotBlank()) "演播：$author" else author,
                    if (count > 0) (if (isBook) "共 $count 集" else "$count 首歌曲") else "",
                ).filter(String::isNotBlank).joinToString("  ·  ")
                val chapterTools: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                    if (bookControls != null && loadError == null) {
                        BookChapterActions(
                            bookControls, bookControls.label, CollectionActionSpacing.Regular,
                            placeholder = loading && songs.isEmpty(), alignEnd = true,
                        )
                        LocatePlayingButton(
                            onClick = ::locateCurrentBookChapter,
                            enabled = currentBookSong != null && !bookPageLoading,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    } else Spacer(Modifier.weight(1f))
                    SongSelectionButton(selection::start, enabled = readyToSelect)
                }

                val controlBar: @Composable (Boolean) -> Unit = { pinned ->
                    ChromeFloatingBar(
                        state = controlBarHazeState,
                        topOffset = chromeTopInset + if (expanded) 10.dp else 0.dp,
                        height = controlBarHeight,
                        pinned = pinned,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (expanded) {
                            Column(Modifier.fillMaxSize()) {
                                CollectionDetailListHeader(
                                    title = if (pinned) playlist.name else "章节目录",
                                    count = if (pinned) countLabel else "",
                                    onBack = if (pinned) onBack else null,
                                    onScrollToTop = scrollToTop,
                                    modifier = Modifier.weight(1f)
                                        .then(if (isBook) Modifier.testTag("book-chapter-toolbar") else Modifier),
                                ) {
                                    if (isBook) chapterTools()
                                    else {
                                        Spacer(Modifier.weight(1f))
                                        PlayAllPill(
                                            enabled = canPlayPlaylist, label = playButton.label, pause = playButton.pause,
                                            filled = true, onClick = onPlayButton,
                                        )
                                        SongSelectionButton(selection::start, enabled = readyToSelect)
                                    }
                                }
                                HorizontalDivider(thickness = 0.6.dp, color = DividerSoft)
                            }
                        } else if (separateChapterBar && bookControls != null) {
                            Row(
                                Modifier.fillMaxSize().background(chromeHeaderColor())
                                    .padding(horizontal = 8.dp).testTag("book-chapter-toolbar"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BookChapterActions(
                                    bookControls, bookControls.label, CollectionActionSpacing.Regular,
                                    placeholder = initialLoading,
                                )
                            }
                        } else {
                            Column(Modifier.fillMaxWidth().background(chromeHeaderColor())) {
                                CollectionActionsRow(
                                    canPlay = canPlayPlaylist,
                                    favorite = isFav,
                                    onPlay = onPlayButton,
                                    playLabel = playButton.label,
                                    playPause = playButton.pause,
                                    onFavorite = onFavorite,
                                    onSelect = selection::start,
                                    loading = initialLoading,
                                    modifier = if (isBook) Modifier.testTag("book-chapter-toolbar") else Modifier,
                                    bookChapters = bookControls,
                                )
                                HorizontalDivider(
                                    modifier = Modifier.alpha(dividerAlpha),
                                    thickness = 0.6.dp,
                                    color = DividerSoft,
                                )
                            }
                        }
                    }
                }

                if (loadError == null && songs.isNotEmpty()) {
                    LoadMoreOnScroll(
                        listState,
                        enabled = hasMore && pendingBookUid == null,
                        contentCount = songs.size,
                        footerKey = paginationFooterKey,
                        loading = loadingMore || bookPageLoading,
                        onLoadMore = ::loadMore,
                    )
                }
                PullRefreshContainer(
                    scrollState = listState,
                    enabled = pullEnabled,
                    refreshing = if (isBook) refreshingBook else refreshingSongs,
                    canPull = !(if (isBook) bookPageLoading else loading || loadingMore || refreshingSongs) &&
                        !selection.active && loadError == null && songs.isNotEmpty(),
                    onRefresh = {
                        if (isBook) requestBookPage(activePage, preserveScroll = true, refresh = true)
                        else scope.launch { loadFirstPage(force = true) }
                    },
                    modifier = if (expanded) Modifier.testTag("playlist-wide-detail") else Modifier,
                ) {
                    LazyColumn(
                        overscrollEffect = rememberListEdgeEffect(
                            enabled = readyToSelect && !loading && (!bookPageLoading || refreshingBook) && pendingBookUid == null,
                            hasMore = hasMore || loadingMore,
                        ),
                        state = listState,
                        modifier = stageModifier.fillMaxHeight().align(Alignment.TopCenter)
                            .then(if (cardRows) Modifier.padding(top = chromeTopInset + 10.dp, bottom = 12.dp)
                                .collectionPanel() else Modifier)
                            .testTag("collection-song-list"),
                        contentPadding = PaddingValues(top = if (cardRows) 0.dp else chromeTopInset, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(if (expanded) 0.dp else 2.dp),
                    ) {
                        if (showHeader) {
                            item(key = "detailHeader") {
                                if (expanded) {
                                    CollectionDetailBanner(
                                        image = bookMetadata?.artwork ?: playlist.img,
                                        title = playlist.name,
                                        section = if (isBook) "听书" else "歌单",
                                        contextLine = collectionContext,
                                        onBack = onBack,
                                        summary = collectionSummary,
                                        description = collectionDescription,
                                        modifier = bodyHazeModifier
                                            .testTag("playlist-detail-banner"),
                                        reserveDescription = isBook,
                                        coverKind = playlist.coverKind,
                                    ) {
                                        CollectionBannerActions(
                                            enabled = canPlayPlaylist && !(loading && songs.isEmpty()),
                                            playLabel = playButton.label,
                                            pause = playButton.pause,
                                            onPlay = onPlayButton,
                                            favorite = isFav,
                                            favoriteLabel = if (isBook) "收藏专辑" else "收藏歌单",
                                            allowFavorite = !loading || songs.isNotEmpty(),
                                            onFavorite = onFavorite,
                                            book = isBook,
                                        ) {
                                            if (inlineBookTools) {
                                                if (showChapterResume) {
                                                    val ordinal = resumePoint?.song?.raw?.optInt("bookOrdinal") ?: 0
                                                    if (ordinal > 0) Text(
                                                        listOfNotNull("第 ${ordinal} 集", resumePoint?.chapterProgressLabel()).joinToString(" · "),
                                                        maxLines = 1, fontSize = 12.sp, color = TextSub,
                                                    )
                                                }
                                                Row(
                                                    Modifier.weight(1f).testTag("book-chapter-toolbar"),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    content = chapterTools,
                                                )
                                            } else if (!isBook) {
                                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                                    CollectionSongSearch(query, scrollingHeader = listState)
                                                }
                                                SongSelectionButton(selection::start, enabled = readyToSelect)
                                            }
                                        }
                                    }
                                } else {
                                    CollectionInfoHeader(
                                        image = playlist.img,
                                        primary = header.primary,
                                        secondary = header.secondary,
                                        primaryMaxLines = header.primaryMaxLines,
                                        modifier = bodyHazeModifier,
                                        coverKind = playlist.coverKind,
                                    )
                                }
                            }
                            if (listToolbar) item(key = "controlBar", contentType = "controls") {
                                if (expanded && (!isBook || inlineBookTools)) {
                                    Spacer(Modifier.height(8.dp))
                                } else {
                                    Box(Modifier.fillMaxWidth().height(controlBarHeight)) {
                                        if (!controlBarPinned) controlBar(false)
                                    }
                                }
                            }
                        }
                        when {
                            loadError != null -> item(key = "detailError") {
                                PlaylistLoadErrorState(
                                    loadError,
                                    onRetry = retry,
                                    onSearchVersions = onSearchVersions,
                                    retrying = loading,
                                    modifier = bodyHazeModifier,
                                )
                            }
                            loading && songs.isEmpty() -> item(key = "detailSkeleton") {
                                SkeletonSongList(
                                    modifier = bodyHazeModifier,
                                    rows = 7,
                                    rowSpacing = if (expanded) 0.dp else 2.dp,
                                    chapters = isBook,
                                )
                            }
                            songs.isEmpty() -> item(key = "detailEmpty") {
                                EmptyState(
                                    emptyHint,
                                    if (expanded) Modifier else Modifier.fillParentMaxHeight(),
                                )
                            }
                            else -> playlistSongItems()
                        }
                    }
                    if (controlBarPinned) {
                        Box(
                            stageModifier.align(Alignment.TopCenter)
                                .padding(top = chromeTopInset + if (expanded) 10.dp else 0.dp)
                                .then(if (expanded) Modifier.clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) else Modifier)
                                .testTag("playlist-pinned-controls"),
                        ) {
                            controlBar(true)
                        }
                    }
                    if (isBook && !expanded && !selection.active && loadError == null && songs.isNotEmpty()) {
                        LocatePlayingButton(
                            onClick = ::locateCurrentBookChapter,
                            enabled = currentBookSong != null && !bookPageLoading,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .then(
                                    if (standalone) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                                    else Modifier
                                )
                                .padding(end = 6.5.dp, bottom = 26.dp),
                        )
                    }
                }
            }

            if (bookPickerOpen && book != null) {
                BookChapterPicker(
                    total = bookTotal,
                    currentPage = activePage,
                    descending = bookDescending,
                    onDismiss = { bookPickerOpen = false },
                    onSelectEpisode = { episode ->
                        requestBookPage(BookCatalogPaging.pageForOrdinal(episode) ?: 1, targetEpisode = episode)
                    },
                    onSelectPage = { page -> requestBookPage(page) },
                    searchPages = {
                        BookChapterCache.checkAvailable(book)
                        OnlineCache.cachedBookChapterPages(detailCacheKey)
                    },
                    loadSearchPage = { page, validate ->
                        BookChapterCache.load(context, book, page, validate = validate) { loadChapters(page) }
                    },
                    onSelectChapter = { match ->
                        val generation = beginBookRequest()
                        bookRequestJob = null
                        bookPageLoading = false
                        loading = false
                        // 搜索命中的原始页直接接回同一目录链路，不按集数猜页、不重复请求、不播放。
                        applyBookResponse(generation, match.page.page, match.page, match.song.uid,
                            preserveScroll = false, directionOnAccept = null, append = false)
                    },
                    onLocateCurrent = if (currentBookSong != null && !bookPageLoading) ::locateCurrentBookChapter else null,
                )
            }
            moreSong?.let { song ->
                SongMoreSheet(song) { moreSong = null }
            }
        }
    }
}

private data class PlaylistLoadError(val message: String, val bookUnavailable: Boolean = false)

private fun knownBookPage(chapter: OnlineSong): Int? =
    BookCatalogPaging.pageForOrdinal(chapter.raw.optInt("bookOrdinal"))
        ?: chapter.raw.optInt("bookPage").takeIf { it > 0 }

@Composable
private fun PlaylistLoadErrorState(
    error: PlaylistLoadError,
    modifier: Modifier,
    onRetry: () -> Unit,
    retrying: Boolean,
    onSearchVersions: (() -> Unit)?,
) {
    if (!error.bookUnavailable) {
        ErrorState(error.message, modifier, onRetry, retrying)
        return
    }
    Column(
        modifier = modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = error.message,
            modifier = Modifier.widthIn(max = 420.dp),
            textAlign = TextAlign.Center,
            fontSize = 13.sp,
            color = TextSub,
        )
        if (onSearchVersions != null) {
            TextButton(onClick = onSearchVersions) {
                Text("搜索其他版本", color = BrandBlue, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
