package com.leyu.melora.ui.audiobook

import android.content.Context
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.bookAlbumOf
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.BOOK_RANK_TABS_KEY
import com.leyu.melora.playback.sdk.BookCatalogSnapshot
import com.leyu.melora.playback.sdk.BookShelfTitles
import com.leyu.melora.playback.sdk.bookCatalogTtlMs
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.common.*
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchScreen
import com.leyu.melora.ui.theme.SheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONObject

private val DefaultRanks = listOf(
    KwBookApi.BookRankTab("13", "热播榜", listOf(KwBookApi.BookTag("27", "总榜"))),
    KwBookApi.BookRankTab("20", "VIP会员榜", listOf(KwBookApi.BookTag("128", "总榜"))),
    KwBookApi.BookRankTab("1", "有声小说", listOf(KwBookApi.BookTag("30", "总榜"))),
    KwBookApi.BookRankTab("14", "口碑榜", listOf(KwBookApi.BookTag("28", "总榜"))),
    KwBookApi.BookRankTab("15", "畅销榜", listOf(KwBookApi.BookTag("29", "总榜"))),
)
internal sealed interface BookDetail {
    data class Album(val playlist: OnlinePlaylist) : BookDetail
    class Search : BookDetail
}

internal val BookDetailSaver = listSaver<BookDetail?, String>(
    save = { when (it) {
        null -> emptyList()
        is BookDetail.Search -> listOf("search")
        is BookDetail.Album -> with(it.playlist) { listOf("album", source, id, name, author, img.orEmpty()) }
    } },
    restore = { when (it.firstOrNull()) {
        "search" -> BookDetail.Search()
        "album" -> BookDetail.Album(OnlinePlaylist(JSONObject()
            .put("id", it[2]).put("name", it[3]).put("source", it[1])
            .put("kind", "book").put("author", it[4]).put("img", it[5])))
        else -> null
    } },
)

internal sealed interface BookBrowse {
    data class Rank(val tab: KwBookApi.BookRankTab) : BookBrowse
    data object Library : BookBrowse
    data class Shelf(val title: String) : BookBrowse
}

internal val BookBrowseSaver = listSaver<BookBrowse?, String>(
    save = { page -> when (page) {
        null -> emptyList()
        BookBrowse.Library -> listOf("library")
        is BookBrowse.Shelf -> listOf("shelf", page.title)
        is BookBrowse.Rank -> with(page.tab) { listOf("rank", id, name) + tags.flatMap { listOf(it.id, it.name) } }
    } },
    restore = { saved -> when (saved.firstOrNull()) {
        "library" -> BookBrowse.Library
        "shelf" -> saved.getOrNull(1)?.takeIf { it in BookShelfTitles }?.let { BookBrowse.Shelf(it) }
        "rank" -> if (saved.size >= 5 && saved.size % 2 == 1) BookBrowse.Rank(KwBookApi.BookRankTab(
            saved[1], saved[2], saved.drop(3).chunked(2).map { KwBookApi.BookTag(it[0], it[1]) },
        )) else null
        else -> null
    } },
)

@Composable
fun AudiobooksScreen(
    modifier: Modifier = Modifier,
    scrollToTopRequest: Int = 0,
    reselectRequest: Int = 0,
    primaryHeader: @Composable (onSearch: () -> Unit) -> Unit = {},
) {
    val context = LocalContext.current
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    val recentSongs by UserLibrary.recents.collectAsStateWithLifecycle()
    var ranks by remember {
        mutableStateOf(OnlineCache.peek<List<KwBookApi.BookRankTab>>(BOOK_RANK_TABS_KEY)?.takeIf { it.isNotEmpty() } ?: DefaultRanks)
    }
    var browsePage by rememberSaveable(stateSaver = BookBrowseSaver) { mutableStateOf<BookBrowse?>(null) }
    var detail by rememberSaveable(stateSaver = BookDetailSaver) { mutableStateOf<BookDetail?>(null) }
    var searchCategory by rememberSaveable(stateSaver = enumNameSaver(SearchCategory.entries)) {
        mutableStateOf(SearchCategory.Audiobook)
    }
    val listState = rememberLazyListState()
    OnHomeListReselect(reselectRequest, listState, browsePage != null || detail != null) {
        browsePage = null
        detail = null
    }
    val shelves = remember(context) {
        BookShelves { refresh, onCached -> KwBookApi.homeSections(context, refresh, onCached) }
    }
    val openAlbum: (OnlinePlaylist) -> Unit = { detail = BookDetail.Album(it) }
    val openSearch: () -> Unit = {
        searchCategory = SearchCategory.Audiobook
        detail = BookDetail.Search()
    }
    val openRank: (String) -> Unit = { id ->
        browsePage = BookBrowse.Rank(ranks.firstOrNull { it.id == id } ?: DefaultRanks.first { it.id == id })
    }
    LaunchedEffect(shelves) { shelves.load() }

    val recent = remember(recentSongs) {
        recentSongs.firstNotNullOfOrNull { chapter ->
            if (chapter.isBookChapter) bookAlbumOf(chapter)?.let { it to chapter } else null
        }
    }

    LaunchedEffect(Unit) {
        runCatchingCancellable { OnlineCache.bookRankTabs(context) }.onSuccess {
            if (it.isNotEmpty()) ranks = it
        }
    }
    DetailPageHost(
        target = detail,
        modifier = modifier,
        contentKey = { page ->
            when (page) {
                is BookDetail.Album -> "book:${page.playlist.source}:${page.playlist.id}"
                is BookDetail.Search -> "book-search"
            }
        },
        detail = { page ->
            when (page) {
                is BookDetail.Album -> PlaylistDetailContent(
                    playlist = page.playlist,
                    onBack = { detail = null },
                    emptyHint = "该有声专辑暂无可播放音频",
                )
                is BookDetail.Search -> {
                    BackHandler { detail = null }
                    SearchScreen(
                        category = searchCategory,
                        isDetail = true,
                        onCategoryChange = { searchCategory = it },
                        navigationIcon = {
                            IconButton(onClick = { detail = null }) {
                                Icon(MeloraIcons.Back, "返回听书", tint = TextMain)
                            }
                        },
                    )
                }
            }
        },
    ) {
        DetailPageHost(
            target = browsePage,
            modifier = Modifier.fillMaxSize(),
            contentKey = { when (it) {
                is BookBrowse.Rank -> "rank:${it.tab.id}"
                BookBrowse.Library -> "library"
                is BookBrowse.Shelf -> "shelf:" + it.title
            } },
            detail = { page -> when (page) {
                is BookBrowse.Rank -> RankPage(page.tab, onBack = { browsePage = null }, onOpen = openAlbum)
                BookBrowse.Library -> BookLibraryPage(onBack = { browsePage = null }, onOpen = openAlbum)
                is BookBrowse.Shelf -> BookShelfPage(
                    page.title, shelves, pullEnabled, onBack = { browsePage = null }, onOpen = openAlbum,
                )
            } },
        ) {
            BookHomePage(
                list = listState,
                shelves = shelves,
                pullEnabled = pullEnabled,
                scrollToTopRequest = scrollToTopRequest,
                primaryHeader = { primaryHeader(openSearch) },
                onOpen = openAlbum,
                onShowAll = { browsePage = BookBrowse.Shelf(it) },
            ) {
                BookBento(
                    recent = recent?.first,
                    chapter = recent?.second,
                    onRecent = { recent?.first?.let(openAlbum) },
                    onRecentPlay = { recent?.second?.let { PlaybackController.resumeBook(context, it) } },
                    onLibrary = { browsePage = BookBrowse.Library },
                    onRank = openRank,
                )
            }
        }
    }
}

private enum class BookLoad { Idle, Initial, Refresh, More }

private class BookCatalogGrid(
    val listState: LazyListState,
    private val cacheKey: String?,
    metadataError: String?,
    exclusions: State<Map<String, KwBookAvailability.Block>>,
) {
    var snapshot by mutableStateOf(cacheKey?.let { OnlineCache.peek<BookCatalogSnapshot>(it) } ?: BookCatalogSnapshot())
    private var retainedBooks by mutableStateOf<List<OnlinePlaylist>?>(null)
    // 同一份原始快照负责续页和缓存。打开目录后才确认失效的作品只从可见卡片中移除。
    val visibleBooks by derivedStateOf { KwBookAvailability.visible(retainedBooks ?: snapshot.items, exclusions.value) }
    var loadState by mutableStateOf(if (snapshot.page == 0 && metadataError == null) BookLoad.Initial else BookLoad.Idle)
    var error by mutableStateOf(metadataError)
    var firstPageGeneration by mutableIntStateOf(0)
    var retryOnly by mutableStateOf(false)

    suspend fun load(context: Context, number: Int, loadPage: suspend (Int) -> KwBookApi.BookPage) {
        if (cacheKey == null) return
        val token = OnlineCache.capturePageSnapshot(cacheKey)
        val requestContext = currentCoroutineContext()
        var loaded = snapshot
        var requestedPage = number
        try {
            repeat(MAX_FILTERED_PAGE_SKIPS + 1) {
                requestContext.ensureActive()
                val response = runCatchingCancellable { loadPage(requestedPage) }
                requestContext.ensureActive()
                if (token != null && !OnlineCache.isPageSnapshotCurrent(token, cacheKey)) return
                val result = response.getOrElse { failure ->
                    retryOnly = loaded.hasMore
                    if (loaded.page == 0) error = failure.catalogMessage("听书内容加载失败")
                    else PlaybackController.postMessage(context, failure.catalogMessage("听书内容同步失败"))
                    return
                }
                error = null
                val previous = loaded
                if (requestedPage == 1 && result.items.isEmpty() && !result.hasMore && previous.items.isNotEmpty()) return
                loaded = previous.withPage(result, requestedPage)
                val newItems = if (requestedPage == 1) loaded.items else loaded.items.drop(previous.items.size)
                val hasVisibleItems = KwBookAvailability.visible(newItems).isNotEmpty()
                retryOnly = loaded.hasMore && !hasVisibleItems
                OnlineCache.storeBookPage(context, cacheKey, token, previous, loaded)
                // 只有过滤造成的空页继续查找。跨页重复的作品需要一次新的上滑或点按。
                if (!retryOnly || (result.items.isNotEmpty() && newItems.isEmpty())) return
                if (token != null && !OnlineCache.isPageSnapshotCurrent(token, cacheKey)) return
                requestedPage++
            }
        } finally {
            if (requestContext.isActive && (token == null || OnlineCache.isPageSnapshotCurrent(token, cacheKey))) {
                if (loaded !== snapshot) {
                    if (number == 1) firstPageGeneration++
                    // 刷新先遇到过滤页，后续请求又失败或触达上限时，只保留旧卡片，不混入新游标。
                    retainedBooks = if (retryOnly && KwBookAvailability.visible(loaded.items).isEmpty()) visibleBooks else null
                    snapshot = loaded
                }
            }
            loadState = BookLoad.Idle
        }
    }
}

/** 分类与排序未就绪时 cacheKey 为空，沿用同一过渡与骨架计时，不提前请求作品。 */
@Composable
internal fun BookCatalogContent(
    cacheKey: String?,
    loadPage: suspend (Int) -> KwBookApi.BookPage,
    onOpen: (OnlinePlaylist) -> Unit,
    primaryHeader: @Composable (LazyListState) -> Unit,
    pullEnabled: Boolean = false,
    emptyMessage: String = "暂无相关内容",
    padding: PaddingValues = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp),
    metadataError: String? = null,
    onRetryMetadata: () -> Unit = {},
) {
    val context = LocalContext.current
    val exclusions = KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    val listState = key(cacheKey, metadataError) { rememberLazyListState() }
    val grid = remember(listState) { BookCatalogGrid(listState, cacheKey, metadataError, exclusions) }
    // 请求生命周期只跟当前筛选条件绑定，退场动画不会延长旧请求。
    val scope = key(grid) { rememberCoroutineScope() }
    LaunchedEffect(grid) {
        if (cacheKey == null) return@LaunchedEffect
        KwBookAvailability.prune()
        if (grid.snapshot.page == 0) {
            OnlineCache.hydrateBookPage(context, cacheKey)?.let { grid.snapshot = it }
        }
        val cached = OnlineCache.get<BookCatalogSnapshot>(cacheKey, bookCatalogTtlMs(cacheKey))
        if (cached != null) {
            grid.snapshot = cached
            grid.loadState = BookLoad.Idle
        } else {
            grid.loadState = BookLoad.Initial
            grid.load(context, 1, loadPage)
        }
    }
    fun refresh() {
        if (grid.loadState != BookLoad.Idle) return
        if (cacheKey == null) return onRetryMetadata()
        grid.loadState = BookLoad.Refresh
        scope.launch { grid.load(context, 1, loadPage) }
    }
    fun loadMore() {
        if (grid.loadState != BookLoad.Idle || !grid.snapshot.hasMore) return
        grid.loadState = BookLoad.More
        scope.launch { grid.load(context, grid.snapshot.page + 1, loadPage) }
    }
    val waiting = grid.loadState == BookLoad.Initial && grid.visibleBooks.isEmpty() && grid.error == null
    val skeleton = rememberSkeletonVisible(Unit, waiting)
    ChromeScaffold(
        modifier = Modifier.fillMaxSize(),
        expectedTopBarHeight = chromeTitleHeight(),
        topBar = { primaryHeader(listState) },
    ) {
        PullRefreshContainer(
            scrollState = listState,
            enabled = pullEnabled && cacheKey != null && !waiting && !skeleton,
            refreshing = grid.loadState == BookLoad.Refresh,
            onRefresh = ::refresh,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val direction = LocalLayoutDirection.current
                val width = maxWidth - padding.calculateLeftPadding(direction) - padding.calculateRightPadding(direction)
                val columns = responsiveGridColumns(width, horizontalSpacing = CatalogGridSpacing)
                val contentPadding = chromeContentPadding(padding)
                CatalogGridTransition(grid, waiting, skeleton, columns, contentPadding) { shown, active ->
                    BookGrid(shown, active, columns, contentPadding, emptyMessage, ::refresh, ::loadMore, onOpen)
                }
            }
        }
    }
}

/** 创作者先展示整部作品；选书后复用统一章节详情，返回保留原作品列表位置。 */
@Composable
internal fun BookAuthorPage(author: String, onBack: () -> Unit, standalone: Boolean = false) = key(author) {
    var openedAlbum by rememberSaveable(stateSaver = bookAlbumDetailSaver) { mutableStateOf<OnlinePlaylist?>(null) }
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    DetailPageHost(
        target = openedAlbum,
        contentKey = { "${it.source}:${it.id}" },
        modifier = Modifier.fillMaxSize(),
        detail = { PlaylistDetailContent(it, onBack = { openedAlbum = null }, emptyHint = "暂无可播放章节", standalone = standalone) },
    ) {
        BookCatalogContent(
            cacheKey = "book.author.${author.trim()}",
            loadPage = { KwBookApi.authorAlbums(author, it) },
            onOpen = { openedAlbum = it },
            pullEnabled = pullEnabled,
            emptyMessage = "暂未找到该作者／主播的听书作品",
            padding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            primaryHeader = { listState ->
                val scrollToTop = rememberFastScrollToTop(listState)
                Row(
                    Modifier.fillMaxWidth().background(chromeHeaderColor()).height(chromeTitleHeight())
                        .padding(start = 4.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChromeBackButton(onBack)
                    Column(
                        Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        ChromeTitle(author, fontSize = 18.sp)
                        Text("听书作品", fontSize = 12.sp, color = TextSub)
                    }
                }
            },
        )
    }
}

@Composable
private fun RankPage(tab: KwBookApi.BookRankTab, onBack: () -> Unit, onOpen: (OnlinePlaylist) -> Unit) {
    BackHandler(onBack = onBack)
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    var selectedTag by rememberSaveable(tab.id) { mutableStateOf(tab.tags.first().id) }
    val tag = tab.tags.firstOrNull { it.id == selectedTag } ?: tab.tags.first()
    var showCategories by remember { mutableStateOf(false) }
    val hasCategories = tab.tags.size > 1
    BookCatalogContent(
        cacheKey = "book.rank.${tab.id}.${tag.id}",
        loadPage = { KwBookApi.rank(tab.id, tag.id, it) },
        onOpen = onOpen,
        pullEnabled = pullEnabled,
        padding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
        primaryHeader = { listState ->
            val scrollToTop = rememberFastScrollToTop(listState)
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(chromeHeaderColor())
                    .height(chromeTitleHeight())
                    .padding(start = 4.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChromeBackButton(onBack)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .titleScrollToTop(scrollToTop),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    ChromeTitle(tab.name, fontSize = 18.sp)
                }
                if (hasCategories) {
                    ChromeActionSurface(onClick = { showCategories = true }, shape = RoundedCornerShape(12.dp), modifier = Modifier.height(32.dp)) {
                        Row(Modifier.padding(start = 11.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(tag.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                            Spacer(Modifier.width(3.dp))
                            Icon(MeloraIcons.ChevronDown, "选择${tab.name}分类", tint = TextSub, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        },
    )
    if (showCategories && hasCategories) {
        BookOptionsSheet("${tab.name}分类", tab.tags, tag.id,
            onSelect = { showCategories = false; selectedTag = it }, onDismiss = { showCategories = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BookOptionsSheet(
    title: String, options: List<KwBookApi.BookTag>, selectedId: String,
    onSelect: (String) -> Unit, onDismiss: () -> Unit,
    sorts: List<KwBookApi.BookTag> = emptyList(), selectedSortId: String = "",
    onSelectSort: (String) -> Unit = {},
) {
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        tonalElevation = 0.dp,
        frost = SheetFrost.Category,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MeloraAppearance.textMain,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (sorts.isNotEmpty()) {
                Text("排序方式", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MeloraAppearance.textSub,
                    modifier = Modifier.padding(bottom = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sorts.forEach { sort ->
                        SheetTagChip(sort.name, selectedSortId == sort.id) { closeSheet { onSelectSort(sort.id) } }
                    }
                }
                Text("小说分类", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MeloraAppearance.textSub,
                    modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { item ->
                    SheetTagChip(
                        label = item.name,
                        isSelected = item.id == selectedId,
                    ) { closeSheet { onSelect(item.id) } }
                }
            }
        }
    }
}

@Composable
private fun BookGrid(
    grid: BookCatalogGrid, active: Boolean, columns: Int, padding: PaddingValues, emptyMessage: String,
    onRetry: () -> Unit, onLoadMore: () -> Unit, onOpen: (OnlinePlaylist) -> Unit,
) {
    val playlists = grid.visibleBooks
    val loading = grid.loadState == BookLoad.Initial || grid.loadState == BookLoad.Refresh
    val loadingMore = grid.loadState == BookLoad.More
    val error = grid.error
    val hasMore = grid.snapshot.hasMore
    val footerKey = "more:${grid.snapshot.page}:${playlists.size}"
    // 缓存首屏可同步刷新，完成代次保证相同条目仍能重新补页。
    val pagination = if (!active) Modifier else key(grid.firstPageGeneration) {
        Modifier.loadMoreOnScroll(
            grid.listState, enabled = hasMore && !loading, loading = loadingMore,
            contentCount = playlists.size, footerKey = footerKey, fillViewport = true,
            retryOnly = grid.retryOnly, onLoadMore = onLoadMore,
        )
    }
    LazyColumn(
        state = grid.listState,
        userScrollEnabled = active,
        overscrollEffect = if (active) rememberListEdgeEffect(
            enabled = playlists.isNotEmpty(), hasMore = hasMore || loadingMore,
        ) else null,
        modifier = Modifier.fillMaxSize().then(pagination),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(CatalogGridSpacing),
    ) {
        when {
            error != null && playlists.isEmpty() -> item("error") {
                Box(Modifier.fillMaxWidth().height(360.dp)) {
                    ErrorState(error, Modifier.fillMaxSize(), onRetry = { if (active) onRetry() }, retrying = loading)
                }
            }
            playlists.isEmpty() -> item("empty") {
                Box(Modifier.fillMaxWidth().height(360.dp)) {
                    EmptyState(if (hasMore) "当前页暂无匹配作品" else emptyMessage, Modifier.fillMaxSize())
                }
            }
            else -> playlistGridItems(
                playlists, columns, spacing = CatalogGridSpacing, enabled = active,
                placeholder = MeloraAppearance.skeleton, onOpen = onOpen,
            )
        }
        if (hasMore) item(footerKey) {
            LoadMoreFooter(loading = loadingMore || loading, onLoadMore = if (active) onLoadMore else null)
        } else if (playlists.isNotEmpty() && !loading) item("end") {
            Text("已加载完毕", fontSize = 12.sp, color = TextSub,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
