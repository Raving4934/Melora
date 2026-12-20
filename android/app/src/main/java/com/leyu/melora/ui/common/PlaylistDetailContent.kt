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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import com.leyu.melora.ui.theme.MeloraAppearance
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.bookCatalogPageCacheKey
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.formatPlayCountLabel
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchScreen
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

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
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回原专辑", tint = TextMain)
                        }
                    },
                    initialQuery = query,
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
            val paneWidth = maxWidth
            val paneHeight = maxHeight
            val twoPane = standalone && paneWidth >= 840.dp && paneHeight >= 480.dp
            val currentTwoPane by rememberUpdatedState(twoPane)
            val largeSinglePane = standalone && !twoPane && paneWidth >= 600.dp && paneHeight >= 480.dp
            val isLargeStandalone = twoPane || largeSinglePane
            val selectionBarModifier = when {
                twoPane -> Modifier.widthIn(max = 1160.dp).padding(horizontal = 16.dp)
                largeSinglePane -> Modifier.widthIn(max = 720.dp)
                else -> Modifier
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
            var activeBookPage by rememberSaveable(detailCacheKey) { mutableIntStateOf(1) }
            var bookDescending by rememberSaveable(detailCacheKey) { mutableStateOf(false) }
            var bookPickerOpen by remember { mutableStateOf(false) }
            var pendingBookUid by remember { mutableStateOf<String?>(null) }
            var highlightedBookChapter by remember { mutableStateOf<BookChapterHighlight?>(null) }
            var bookPageLoading by remember { mutableStateOf(false) }
            var bookRequestJob by remember(detailCacheKey) { mutableStateOf<Job?>(null) }
            val selection = remember { SongSelectionState() }
            // 目录连续展示，缓存仍按原始页保存；detailCacheKey 只存第1页供播放队列续页。
            val initialBookWindow = remember(detailCacheKey) {
                if (!isBook) null else OnlineCache.peek<KwBookApi.BookChapters>(
                    bookCatalogPageCacheKey(detailCacheKey, activeBookPage),
                ) ?: if (activeBookPage == 1) {
                    OnlineCache.peek<KwBookApi.BookChapters>(detailCacheKey)?.takeIf { it.page == 1 }
                } else null
            }
            var bookCatalog by remember(detailCacheKey) {
                mutableStateOf(BookCatalogState(initialBookWindow?.let { mapOf(it.page to it) }.orEmpty()))
            }
            val bookSnapshot = bookCatalog.pages.values.lastOrNull()
            var songSnapshot by remember(detailCacheKey) {
                mutableStateOf(if (!isBook) OnlineCache.peek<SongPage>(detailCacheKey) else null)
            }
            val songs = remember(bookCatalog, songSnapshot) {
                if (isBook) bookCatalog.items else songSnapshot?.list.orEmpty()
            }
            val sourceUids = remember(songs, isBook) {
                if (isBook) emptyList() else songs.map(OnlineSong::audioUid)
            }
            val displaySongs = if (isBook && bookDescending) songs.asReversed() else songs
            val bookTotal = bookSnapshot?.total?.takeIf { isBook && it > 0 }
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
            val activePage = visibleBookPage ?: activeBookPage
            val hasMore = if (isBook) bookCatalog.nextPage(bookDescending) != null else songSnapshot?.hasMore() ?: false
            var loading by remember(detailCacheKey) { mutableStateOf(songs.isEmpty()) }
            var error by remember(detailCacheKey) { mutableStateOf<PlaylistLoadError?>(null) }
            var loadingMore by remember(detailCacheKey) { mutableStateOf(false) }
            val controlBarHeight = PlaylistControlsHeight
            val bookScrollInsetPx = with(LocalDensity.current) { (controlBarHeight + 8.dp).roundToPx() }
            val bookIntro = bookSnapshot?.metadata?.description?.takeIf(String::isNotBlank) ?: playlist.description
            val bookHeat = bookSnapshot?.metadata?.playCount?.takeIf { it > 0 }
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
                val previousMetadata = bookSnapshot?.metadata
                    ?: OnlineCache.peek<KwBookApi.BookChapters>(detailCacheKey)?.metadata
                val advertisedTotal = playlist.total.takeIf { it > 0 }
                val metadata = response.metadata.copy(
                    description = response.metadata.description.ifBlank { previousMetadata?.description.orEmpty() },
                    playCount = response.metadata.playCount.takeIf { it > 0 } ?: previousMetadata?.playCount ?: 0,
                    total = response.metadata.total.takeIf { it > 0 }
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
                val accepted = checkNotNull(nextWindow.pages[requestedPage])
                if (!append) activeBookPage = requestedPage
                directionOnAccept?.let { bookDescending = it }
                OnlineCache.put(bookCatalogPageCacheKey(detailCacheKey, requestedPage), accepted)
                if (requestedPage == 1) OnlineCache.put(detailCacheKey, accepted)
                error = null
                if (!preserveScroll && !append) {
                    pendingBookUid = targetUid
                    if (targetUid == null) {
                        // 排序只替换目录。页头还可见时保留原位置；已吸顶时保持操作栏原位，
                        // 从新窗口首章开始。与数据一起交给下一次布局，避免先跳页再纠正的闪动。
                        if (currentTwoPane) {
                            listState.requestScrollToItem(0)
                        } else {
                            val index = listState.firstVisibleItemIndex
                            listState.requestScrollToItem(
                                index = index.coerceAtMost(1),
                                scrollOffset = if (index <= 1) listState.firstVisibleItemScrollOffset else 0,
                            )
                        }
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
            ) {
                if (!isBook) return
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
                        loading = false
                        return
                    }
                }
                bookPageLoading = true
                loading = bookSnapshot?.items.isNullOrEmpty()
                error = null
                bookRequestJob = scope.launch {
                    try {
                        if (hasTarget) {
                            val found = findBookChapterPage(requestedPage, matches, loadChapters)
                            if (!bookCatalog.isCurrentRequest(generation)) return@launch
                            if (found == null) {
                                val target = targetEpisode?.let { "第 $it 集／章" } ?: "当前章节"
                                PlaybackController.postMessage(context, "未找到$target，已保留原位置")
                            } else {
                                applyBookResponse(generation, found.page, found, found.items.first(matches).uid,
                                    false, directionOnAccept, false)
                            }
                        } else {
                            val windowKey = bookCatalogPageCacheKey(detailCacheKey, requestedPage)
                            // 续载只在新页成功后一次性追加，旧末页缓存不能提前关闭重试入口。
                            val cached = if (append) null else {
                                OnlineCache.peek<KwBookApi.BookChapters>(windowKey)
                                    ?.takeIf { it.page == requestedPage && it.items.isNotEmpty() }
                                    ?: if (requestedPage == 1) OnlineCache.peek<KwBookApi.BookChapters>(detailCacheKey)
                                        ?.takeIf { it.page == 1 && it.items.isNotEmpty() } else null
                            }
                            if (cached != null) {
                                applyBookResponse(generation, requestedPage, cached, null,
                                    preserveScroll, directionOnAccept, append)
                            }
                            val fresh = loadChapters(requestedPage)
                            if (!bookCatalog.isCurrentRequest(generation)) return@launch
                            applyBookResponse(generation, requestedPage, fresh, null,
                                preserveScroll = preserveScroll || cached != null,
                                directionOnAccept = directionOnAccept, append = append)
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
                            bookRequestJob = null
                        }
                    }
                }
            }

            suspend fun loadFirstPage() {
                val previous = songSnapshot
                try {
                    val cached = OnlineCache.get<SongPage>(detailCacheKey, OnlineCache.CATALOG_TTL_MS)
                    val first = cached ?: OnlineCache.refresh(
                        OnlineRepository.playlistEntryPageKey(playlist), OnlineCache.CATALOG_TTL_MS,
                    ) { OnlineRepository.playlistEntryPage(context, playlist) }
                    if (songSnapshot === previous) {
                        songSnapshot = first
                        if (cached == null) OnlineCache.put(detailCacheKey, first)
                    }
                    error = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (empty: OnlineRepository.NoPlayablePlaylist) {
                    if (songSnapshot?.list.isNullOrEmpty()) songSnapshot = empty.snapshot
                    error = null
                } catch (failure: Exception) {
                    if (songSnapshot?.list.isNullOrEmpty()) error = PlaylistLoadError(failure.message ?: "歌单加载失败")
                } finally {
                    loading = false
                }
            }

            LaunchedEffect(detailCacheKey) {
                if (isBook) requestBookPage(activeBookPage, preserveScroll = true) else loadFirstPage()
            }

            val retry: () -> Unit = {
                if (!loading) {
                    loading = true
                    if (isBook) requestBookPage(activeBookPage, preserveScroll = true)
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
                            songSnapshot = previousSongs.append(result, nextPage).also { OnlineCache.put(detailCacheKey, it) }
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
                twoPane,
            ) {
                if (locationUid == null || !bookCatalog.isCurrentRequest(locationGeneration)) return@LaunchedEffect
                val itemIndex = displaySongs.indexOfFirst { it.uid == locationUid }
                if (itemIndex !in displaySongs.indices) {
                    PlaybackController.postMessage(context, "目录中未找到当前章节")
                    pendingBookUid = null
                    return@LaunchedEffect
                }
                // 单栏保留信息和操作栏两项，定位时让开覆盖式吸顶栏。双栏工具栏在列表外。
                val hasInlineHeaders = !twoPane && !selection.active
                listState.scrollToItem(
                    index = itemIndex + if (hasInlineHeaders) 2 else 0,
                    scrollOffset = if (hasInlineHeaders) -bookScrollInsetPx else 0,
                )
                // 滚动可能挂起，更新目录的后续请求不能继承已取消的定位。
                if (!bookCatalog.isCurrentRequest(locationGeneration) || pendingBookUid != locationUid) return@LaunchedEffect
                pendingBookUid = null
                if (listState.layoutInfo.visibleItemsInfo.any { it.key == locationUid }) {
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
                val ordinal = chapter.raw.optInt("bookOrdinal").takeIf { it > 0 }
                val page = ordinal?.let { BookCatalogPaging.pageForOrdinal(it) }
                    ?: chapter.raw.optInt("bookPage").takeIf { it > 0 }
                requestBookPage(page ?: 1, targetUid = chapter.uid)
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
            val showCollapsedTitle by remember(listState) {
                derivedStateOf { listState.firstVisibleItemIndex > 0 }
            }

            ChromeScaffold(
                modifier = Modifier.fillMaxSize(),
                contentSource = controlBarHazeState,
                expectedTopBarHeight = 64.dp,
                topBar = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(chromeHeaderColor()),
                    ) {
                        // 顶栏：普通态（返回 + 标题）⇄ 编辑态（全选 / 已选中 X 项 / 关闭）平滑切换
                        SongSelectionTopBar(selection, songs, modifier = selectionBarModifier) {
                            val topBarRow: @Composable (Modifier, String, androidx.compose.ui.graphics.Color, FontWeight) -> Unit = { barModifier, titleText, titleTint, titleWeight ->
                                Row(
                                    modifier = barModifier.height(64.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(onClick = onBack) {
                                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", tint = TextMain)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .padding(end = 16.dp)
                                            .titleScrollToTop(scrollToTop),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Text(
                                            text = titleText,
                                            fontSize = if (twoPane) 15.sp else 17.sp,
                                            fontWeight = titleWeight,
                                            color = titleTint,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            when {
                                twoPane -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    topBarRow(
                                        Modifier.widthIn(max = 1160.dp).fillMaxWidth().padding(horizontal = 16.dp),
                                        if (isBook) "有声专辑" else "歌单",
                                        TextSub,
                                        FontWeight.Medium,
                                    )
                                }
                                largeSinglePane -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    topBarRow(
                                        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 4.dp),
                                        if (showCollapsedTitle) playlist.name else if (isBook) "有声专辑" else "歌单",
                                        if (showCollapsedTitle) TextMain else TextSub,
                                        if (showCollapsedTitle) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                }
                                else -> topBarRow(
                                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                    playlist.name,
                                    TextMain,
                                    FontWeight.Medium,
                                )
                            }
                        }
                    }
                },
                bottomBar = { SongBatchActionsBar(selection, songs) },
            ) {
                val chromeTopInset = LocalChromeTopInset.current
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
                val paginationFooterKey = "loadMore:${songs.size}"

                fun LazyListScope.playlistSongItems() {
                    itemsIndexed(displaySongs, key = { _, song -> song.uid }) { index, song ->
                        val highlight = highlightedBookChapter?.takeIf { it.uid == song.uid }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(bodyHazeModifier)
                                .bookChapterHighlight(highlight),
                        ) {
                            OnlineSongRow(
                                song = song,
                                isFavorite = song.uid in favoriteUids,
                                onMore = { moreSong = song },
                                selectionMode = selection.active,
                                selected = song.uid in selection.selectedUids,
                                highlightContainer = isLargeStandalone,
                                onClick = {
                                    if (selection.active) {
                                        selection.toggle(song.uid)
                                    } else {
                                        playlist.markCollectionPlayed(playQueueId)
                                        val selected = UiTrack.fromOnline(song)
                                        if (isBook) {
                                            PlaybackController.playTrack(context, selected)
                                        } else {
                                            PlaybackController.playFromCollection(
                                                context,
                                                selected = selected,
                                                startIndex = index,
                                                queueId = playQueueId,
                                                sourceUids = sourceUids,
                                            ) { trackIndex -> UiTrack.fromOnline(songs[trackIndex]) }
                                        }
                                    }
                                },
                            )
                        }
                    }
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

                if (twoPane) {
                    val bookToolbar: @Composable () -> Unit = {
                        if (bookControls != null) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .then(bodyHazeModifier)
                                    .padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
                                    .testTag("book-chapter-toolbar"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "章节目录",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextSub,
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                                BookChapterActions(
                                    bookControls,
                                    bookControls.label,
                                    CollectionActionSpacing.Regular,
                                    placeholder = loading && songs.isEmpty(),
                                )
                            }
                        }
                    }
                    CollectionTwoPane(
                        topInset = chromeTopInset,
                        tagPrefix = "playlist",
                        showcaseHaze = controlBarHazeState.takeIf { blurEnabled },
                        showcase = {
                            CollectionHeroArtwork(
                                image = playlist.img,
                                artist = false,
                                size = 196.dp,
                                cornerRadius = 18,
                            )
                            Spacer(Modifier.height(20.dp))
                            Text(
                                text = playlist.name,
                                fontSize = 22.sp,
                                lineHeight = 28.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextMain,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = header.primary,
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextSub,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (header.secondary.isNotBlank()) {
                                Text(
                                    text = header.secondary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    color = TextMuted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                            Spacer(Modifier.height(22.dp))
                            CollectionShowcaseActions(
                                canPlay = canPlayPlaylist,
                                canSelect = songs.isNotEmpty() && !bookUnavailable,
                                favorite = isFav,
                                favoriteEnabled = true,
                                selectionActive = selection.active,
                                loading = loading && songs.isEmpty(),
                                playLabel = playButton.label,
                                playPause = playButton.pause,
                                onPlay = onPlayButton,
                                onFavorite = { submitLibraryWrite { UserLibrary.toggleFavoritePlaylist(detailPlaylist) } },
                                onSelect = selection::start,
                            )
                        },
                    ) {
                        Box(Modifier.weight(1f).fillMaxHeight().testTag("playlist-tracklist-pane")) {
                            when {
                                loadError != null -> PlaylistLoadErrorState(
                                    loadError,
                                    onRetry = retry,
                                    onSearchVersions = onSearchVersions,
                                    retrying = loading,
                                    modifier = Modifier.fillMaxSize().padding(top = chromeTopInset),
                                )
                                loading && songs.isEmpty() -> Column(
                                    modifier = Modifier.fillMaxSize().padding(top = chromeTopInset + 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    bookToolbar()
                                    SkeletonSongList(modifier = Modifier.weight(1f).then(bodyHazeModifier), rows = 7, rowSpacing = 2.dp, chapters = isBook)
                                }
                                songs.isEmpty() -> EmptyState(emptyHint, Modifier.fillMaxSize().padding(top = chromeTopInset))
                                else -> {
                                    LoadMoreOnScroll(
                                        listState,
                                        enabled = hasMore && pendingBookUid == null,
                                        loading = loadingMore || bookPageLoading,
                                        contentCount = songs.size,
                                        footerKey = paginationFooterKey,
                                        onLoadMore = ::loadMore,
                                    )
                                    Column(
                                        Modifier.fillMaxSize()
                                            .padding(top = if (isBook) chromeTopInset + 10.dp else 0.dp),
                                    ) {
                                        if (isBook && !selection.active) bookToolbar()
                                        LazyColumn(
                                            state = listState,
                                            modifier = Modifier.fillMaxWidth().weight(1f).testTag("collection-song-list"),
                                            contentPadding = if (isBook) PaddingValues(bottom = 28.dp)
                                                else chromeContentPadding(PaddingValues(top = 10.dp, bottom = 28.dp)),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (!isBook && !selection.active) {
                                                item(key = "tracklistHeader") {
                                                    Row(
                                                        Modifier.fillMaxWidth().then(bodyHazeModifier).padding(horizontal = 16.dp, vertical = 6.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text("歌曲列表", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextSub)
                                                        Text(
                                                            "${maxOf(totalCount, songs.size)} 首",
                                                            fontSize = 12.sp,
                                                            color = TextMuted,
                                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                                        )
                                                    }
                                                }
                                            }
                                            playlistSongItems()
                                        }
                                    }
                                    if (isBook && !selection.active) {
                                        LocatePlayingButton(
                                            onClick = ::locateCurrentBookChapter,
                                            enabled = currentBookSong != null && !bookPageLoading,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                                                .padding(end = 6.5.dp, bottom = 26.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // 必须读取本页 ChromeScaffold 提供的累计 inset；函数顶部只能看到父级 inset。
                    val density = LocalDensity.current
                    val chromeTopInsetPx = with(density) { chromeTopInset.roundToPx() }
                    val controlBarPinned by remember(listState, chromeTopInsetPx) {
                        derivedStateOf {
                            !selection.active && listState.playlistControlsPinned(chromeTopInsetPx)
                        }
                    }
                    val dividerAlpha by animateFloatAsState(
                        targetValue = if (controlBarPinned && !blurEnabled) 1f else 0f,
                        animationSpec = tween(durationMillis = 200),
                        label = "stuckDivider",
                    )
                    // 初次加载与真实内容使用同一行布局，避免维护另一套失配的操作栏骨架。
                    val collectionActions: @Composable () -> Unit = {
                        CollectionActionsRow(
                            canPlay = canPlayPlaylist,
                            favorite = isFav,
                            onPlay = onPlayButton,
                            playLabel = playButton.label,
                            playPause = playButton.pause,
                            onFavorite = { submitLibraryWrite { UserLibrary.toggleFavoritePlaylist(detailPlaylist) } },
                            onSelect = selection::start,
                            loading = loading && songs.isEmpty(),
                            modifier = if (isBook) Modifier.testTag("book-chapter-toolbar") else Modifier,
                            bookChapters = bookControls,
                        )
                    }
                    // 同一个操作栏实现只显示在一个位置：原位或覆盖层；原位始终等高占位。
                    val controlBar: @Composable (Boolean) -> Unit = { pinned ->
                        ChromeFloatingBar(
                            state = controlBarHazeState,
                            topOffset = chromeTopInset,
                            height = controlBarHeight,
                            pinned = pinned,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(chromeHeaderColor()),
                            ) {
                                collectionActions()
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(0.6.dp)
                                        .alpha(dividerAlpha)
                                        .background(DividerSoft),
                                )
                            }
                        }
                    }
                    val stageModifier = if (largeSinglePane) {
                        Modifier.widthIn(max = 720.dp).fillMaxWidth().testTag("playlist-large-single-pane")
                    } else {
                        Modifier.fillMaxWidth()
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        when {
                            loadError != null -> PlaylistLoadErrorState(
                                loadError,
                                onRetry = retry,
                                onSearchVersions = onSearchVersions,
                                retrying = loading,
                                modifier = Modifier.then(stageModifier).fillMaxHeight().padding(top = chromeTopInset),
                            )
                            loading && songs.isEmpty() -> Column(
                                modifier = Modifier
                                    .then(stageModifier)
                                    .fillMaxHeight()
                                    .padding(top = chromeTopInset),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (largeSinglePane) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(bodyHazeModifier)
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ShimmerBox(Modifier.size(120.dp), cornerRadius = 16.dp)
                                        Spacer(Modifier.width(20.dp))
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ShimmerBox(Modifier.fillMaxWidth(0.55f).height(20.dp), cornerRadius = 6.dp)
                                            ShimmerBox(Modifier.fillMaxWidth(0.75f).height(14.dp), cornerRadius = 6.dp)
                                            ShimmerBox(Modifier.fillMaxWidth(0.45f).height(12.dp), cornerRadius = 5.dp)
                                        }
                                    }
                                } else {
                                    // 头部骨架：封面 + 两行文字
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(bodyHazeModifier)
                                            .padding(horizontal = 16.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ShimmerBox(Modifier.size(64.dp), cornerRadius = 12.dp)
                                        Spacer(Modifier.width(14.dp))
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                            ShimmerBox(Modifier.fillMaxWidth(0.42f).height(13.dp), cornerRadius = 6.dp)
                                            ShimmerBox(Modifier.fillMaxWidth(0.62f).height(11.dp), cornerRadius = 5.dp)
                                        }
                                    }
                                }
                                Column(Modifier.height(controlBarHeight)) {
                                    collectionActions()
                                    Spacer(Modifier.height(0.6.dp))
                                }
                                SkeletonSongList(
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(bodyHazeModifier),
                                    rows = 7,
                                    rowSpacing = 2.dp,
                                    chapters = isBook,
                                )
                            }
                            songs.isEmpty() -> EmptyState(
                                emptyHint,
                                Modifier.then(stageModifier).fillMaxHeight().padding(top = chromeTopInset),
                            )
                            else -> {
                                LoadMoreOnScroll(listState,
                                    enabled = hasMore && pendingBookUid == null,
                                    contentCount = songs.size,
                                    footerKey = paginationFooterKey,
                                    loading = loadingMore || bookPageLoading, onLoadMore = ::loadMore)
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.then(stageModifier).fillMaxHeight().testTag("collection-song-list"),
                                    contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (!selection.active) {
                                        item(key = "detailHeader") {
                                            if (largeSinglePane) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .then(bodyHazeModifier)
                                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    CollectionHeroArtwork(
                                                        image = playlist.img,
                                                        artist = false,
                                                        size = 120.dp,
                                                        cornerRadius = 16,
                                                    )
                                                    Spacer(Modifier.width(20.dp))
                                                    Column(Modifier.weight(1f)) {
                                                        Text(
                                                            text = playlist.name,
                                                            fontSize = 21.sp,
                                                            lineHeight = 27.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = TextMain,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Spacer(Modifier.height(6.dp))
                                                        Text(
                                                            text = header.primary,
                                                            fontSize = 13.5.sp,
                                                            lineHeight = 19.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = TextSub,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        if (header.secondary.isNotBlank()) {
                                                            Text(
                                                                text = header.secondary,
                                                                fontSize = 12.5.sp,
                                                                lineHeight = 17.sp,
                                                                color = TextMuted,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.padding(top = 4.dp),
                                                            )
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
                                                )
                                            }
                                        }
                                        item(key = "controlBar", contentType = "controls") {
                                            Box(Modifier.fillMaxWidth().height(controlBarHeight)) {
                                                if (!controlBarPinned) controlBar(false)
                                            }
                                        }
                                    }
                                    playlistSongItems()
                                }
                                if (controlBarPinned && !selection.active) {
                                    Box(
                                        Modifier.then(stageModifier).align(Alignment.TopCenter)
                                            .padding(top = chromeTopInset).testTag("playlist-pinned-controls"),
                                    ) {
                                        controlBar(true)
                                    }
                                }
                                if (isBook && !selection.active) {
                                    Box(Modifier.then(stageModifier).fillMaxHeight()) {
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
                        }
                    }
                }
            }

            if (bookPickerOpen && isBook) {
                BookChapterPicker(
                    total = bookTotal,
                    currentPage = activePage,
                    descending = bookDescending,
                    onDismiss = { bookPickerOpen = false },
                    onSelectEpisode = { episode ->
                        requestBookPage(BookCatalogPaging.pageForOrdinal(episode) ?: 1, targetEpisode = episode)
                    },
                    onSelectPage = { page -> requestBookPage(page) },
                    searchPages = { OnlineCache.cachedBookChapterPages(detailCacheKey) },
                    loadSearchPage = loadChapters,
                    detailCacheKey = detailCacheKey,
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
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState())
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
