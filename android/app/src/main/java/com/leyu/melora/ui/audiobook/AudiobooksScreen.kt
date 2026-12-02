package com.leyu.melora.ui.audiobook

import com.leyu.melora.ui.common.bookAlbumOf
import com.leyu.melora.ui.common.collectionQueueId
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.*
import com.leyu.melora.ui.discover.WatermarkGradientCard
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchScreen
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.os.SystemClock
import org.json.JSONObject

internal const val BOOK_METADATA_TTL = 24 * 60 * 60 * 1000L
private const val LIST_TTL = 15 * 60 * 1000L
private val DefaultRanks = listOf(
    KwBookApi.BookRankTab("13", "热播榜", listOf(KwBookApi.BookTag("27", "总榜"))),
    KwBookApi.BookRankTab("20", "VIP会员榜", listOf(KwBookApi.BookTag("128", "总榜"))),
    KwBookApi.BookRankTab("1", "有声小说", listOf(KwBookApi.BookTag("30", "总榜"))),
    KwBookApi.BookRankTab("14", "口碑榜", listOf(KwBookApi.BookTag("28", "总榜"))),
    KwBookApi.BookRankTab("15", "畅销榜", listOf(KwBookApi.BookTag("29", "总榜"))),
)
private data class Shortcut(
    val tabId: String,
    val label: String,
    val icon: ImageVector,
    val colors: List<Color>,
    val titleBreakAfter: Int? = null,
)
private val Shortcuts = listOf(
    Shortcut("20", "VIP会员榜", Icons.Outlined.WorkspacePremium, listOf(Color(0xFFA65E19), Color(0xFFD68D3E)), titleBreakAfter = "VIP".length),
    Shortcut("14", "口碑榜", Icons.Outlined.StarOutline, listOf(Color(0xFF9575B8), Color(0xFF77589C))),
    Shortcut("1", "有声小说榜", Icons.Outlined.AutoStories, listOf(Color(0xFF5A8EC9), Color(0xFF4172AD)), titleBreakAfter = "有声".length),
    Shortcut("15", "畅销榜", Icons.AutoMirrored.Outlined.TrendingUp, listOf(Color(0xFFD86B68), Color(0xFFBC5352))),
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
}

internal val BookBrowseSaver = listSaver<BookBrowse?, String>(
    save = { page -> when (page) {
        null -> emptyList()
        BookBrowse.Library -> listOf("library")
        is BookBrowse.Rank -> with(page.tab) { listOf("rank", id, name) + tags.flatMap { listOf(it.id, it.name) } }
    } },
    restore = { saved -> when (saved.firstOrNull()) {
        "library" -> BookBrowse.Library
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
    primaryHeader: @Composable (onSearch: () -> Unit) -> Unit = {},
) {
    val context = LocalContext.current
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    val recentSongs by UserLibrary.recents.collectAsStateWithLifecycle()
    var ranks by remember {
        mutableStateOf(OnlineCache.peek<List<KwBookApi.BookRankTab>>("book.ranks")?.takeIf { it.isNotEmpty() } ?: DefaultRanks)
    }
    var browsePage by rememberSaveable(stateSaver = BookBrowseSaver) { mutableStateOf<BookBrowse?>(null) }
    var detail by rememberSaveable(stateSaver = BookDetailSaver) { mutableStateOf<BookDetail?>(null) }
    val recentChapter = remember(recentSongs) { recentSongs.firstOrNull(OnlineSong::isBookChapter) }
    val recentPlaylist = remember(recentChapter) { recentChapter?.let(::bookAlbumOf) }

    LaunchedEffect(Unit) {
        val cached = OnlineCache.get<List<KwBookApi.BookRankTab>>("book.ranks", BOOK_METADATA_TTL)
        if (!cached.isNullOrEmpty()) ranks = cached else runCatchingCancellable { KwBookApi.ranks() }.onSuccess {
            if (it.isNotEmpty()) { ranks = it; OnlineCache.put("book.ranks", it) }
        }
    }
    DetailPageHost(
        target = detail,
        modifier = modifier,
        contentKey = { page ->
            when (page) {
                is BookDetail.Album -> "book:${page.playlist.source}:${page.playlist.id}"
                is BookDetail.Search -> page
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
                    var category by remember { mutableStateOf(SearchCategory.Audiobook) }
                    SearchScreen(
                        category = category,
                        onCategoryChange = { category = it },
                        navigationIcon = {
                            IconButton(onClick = { detail = null }) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回听书", tint = TextMain)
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
            } },
            detail = { page -> when (page) {
                is BookBrowse.Rank -> RankPage(page.tab, onBack = { browsePage = null }, onOpen = { detail = BookDetail.Album(it) })
                BookBrowse.Library -> BookLibraryPage(onBack = { browsePage = null }, onOpen = { detail = BookDetail.Album(it) })
            } },
        ) {
            // 首页始终展示热播榜；打开其他榜单不能换掉仍参与过渡的首页数据。
            val homeTab = ranks.firstOrNull { it.id == "13" } ?: DefaultRanks.first()
            BookCatalogContent(
                cacheKey = "book.rank.${homeTab.id}.${homeTab.tags.first().id}",
                loadPage = { KwBookApi.rank(homeTab.id, homeTab.tags.first().id, it) },
                scrollToTopRequest = scrollToTopRequest,
                pullEnabled = pullEnabled,
                primaryHeader = { primaryHeader { detail = BookDetail.Search() } },
                onOpen = { detail = BookDetail.Album(it) },
            ) { snapshot ->
                item("bento") {
                    BookBento(
                        recent = recentPlaylist,
                        chapter = recentChapter,
                        onRecent = {
                            if (recentPlaylist == null) PlaybackController.postMessage(context, "暂无最近收听记录")
                            else detail = BookDetail.Album(recentPlaylist)
                        },
                        onRecentPlay = { recentChapter?.let { PlaybackController.playTrack(context, UiTrack.fromOnline(it)) } },
                        onLibrary = { browsePage = BookBrowse.Library },
                        onRank = { id -> browsePage = BookBrowse.Rank(ranks.firstOrNull { it.id == id } ?: DefaultRanks.first { it.id == id }) },
                    )
                }
                item("hot-title") { SectionTitle(snapshot.items.size) }
            }
        }
    }
}

/** 缓存数据与分页游标一起恢复，不能把已翻页的列表当成第一页。 */
internal data class BookCatalogSnapshot(
    val items: List<OnlinePlaylist> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val total: Int? = null,
) {
    fun withPage(result: KwBookApi.BookPage, number: Int) = BookCatalogSnapshot(
        items = (if (number == 1) result.items else items + result.items).distinctBy(OnlinePlaylist::id),
        page = number,
        hasMore = result.hasMore,
        total = result.total,
    )
}

private enum class BookLoad { Idle, Initial, Refresh, More }

/** 首页、榜单与创作者作品各自持有状态，共用加载/分页/卡片渲染链路。 */
@Composable
internal fun BookCatalogContent(
    cacheKey: String,
    loadPage: suspend (Int) -> KwBookApi.BookPage,
    onOpen: (OnlinePlaylist) -> Unit,
    primaryHeader: @Composable (LazyListState) -> Unit,
    scrollToTopRequest: Int = 0,
    pullEnabled: Boolean = false,
    emptyMessage: String = "暂无相关内容",
    padding: PaddingValues = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp),
    before: LazyListScope.(BookCatalogSnapshot) -> Unit = {},
) = key(cacheKey) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var snapshot by remember { mutableStateOf(OnlineCache.peek<BookCatalogSnapshot>(cacheKey) ?: BookCatalogSnapshot()) }
    var loadState by remember { mutableStateOf(if (snapshot.page == 0) BookLoad.Initial else BookLoad.Idle) }
    var error by remember { mutableStateOf<String?>(null) }
    var firstPageGeneration by remember { mutableIntStateOf(0) }
    FastScrollToTopEffect(scrollToTopRequest, listState)

    suspend fun load(number: Int) {
        val skeletonSince = if (loadState in setOf(BookLoad.Initial, BookLoad.Refresh) && snapshot.items.isEmpty() && error == null) SystemClock.uptimeMillis() else null
        try {
            val result = runCatchingCancellable { loadPage(number) }
            // 首次空白页骨架至少完整显示300ms；缓存刷新不延迟、不清空已有卡片。
            skeletonSince?.let { delay((300L - (SystemClock.uptimeMillis() - it)).coerceAtLeast(0L)) }
            currentCoroutineContext().ensureActive()
            result.onSuccess {
                    error = null
                    snapshot = snapshot.withPage(it, number)
                    if (number == 1) firstPageGeneration++
                    OnlineCache.put(cacheKey, snapshot)
                }
                .onFailure {
                    if (snapshot.items.isEmpty()) error = it.message ?: "听书内容加载失败"
                    else PlaybackController.postMessage(context, it.message ?: "听书内容同步失败")
                }
        } finally {
            loadState = BookLoad.Idle
        }
    }
    fun refresh() {
        if (loadState != BookLoad.Idle) return
        loadState = BookLoad.Refresh
        scope.launch { load(1) }
    }
    fun loadMore() {
        if (loadState != BookLoad.Idle || !snapshot.hasMore) return
        loadState = BookLoad.More
        scope.launch { load(snapshot.page + 1) }
    }
    LaunchedEffect(Unit) {
        val cached = OnlineCache.get<BookCatalogSnapshot>(cacheKey, LIST_TTL)
        if (cached != null) { snapshot = cached; loadState = BookLoad.Idle } else {
            loadState = BookLoad.Initial
            load(1)
        }
    }
    ChromeScaffold(
        modifier = Modifier.fillMaxSize(),
        expectedTopBarHeight = 64.dp,
        topBar = { primaryHeader(listState) },
    ) {
        PullRefreshContainer(enabled = pullEnabled, refreshing = loadState == BookLoad.Refresh, onRefresh = ::refresh, modifier = Modifier.fillMaxSize()) {
            BookGrid(listState, snapshot.items, loadState == BookLoad.Initial || loadState == BookLoad.Refresh, error, snapshot.hasMore, loadState == BookLoad.More,
                ::refresh, ::loadMore, onOpen, firstPageGeneration, pullEnabled, padding = padding, emptyMessage = emptyMessage) { before(snapshot) }
        }
    }
}

/** 创作者先展示整部作品；选书后复用统一章节详情，返回保留原作品列表位置。 */
@Composable
internal fun BookAuthorPage(author: String, onBack: () -> Unit, standalone: Boolean = false) = key(author) {
    var openedAlbum by remember { mutableStateOf<OnlinePlaylist?>(null) }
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
                    Modifier.fillMaxWidth().background(chromeHeaderColor()).height(64.dp)
                        .padding(start = 4.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = TextMain) }
                    Column(
                        Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(author, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = TextMain,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("听书作品", fontSize = 12.sp, color = TextSub)
                    }
                }
            },
        )
    }
}

@Composable
private fun SectionTitle(count: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text("热播榜", fontSize = 19.sp, fontWeight = FontWeight.Medium, color = TextMain)
        if (count > 0) Text("$count 部", fontSize = 11.sp, color = TextSub)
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
                    .height(64.dp)
                    .padding(start = 4.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = TextMain) }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .titleScrollToTop(scrollToTop),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(tab.name, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (hasCategories) {
                    ChromeActionSurface(onClick = { showCategories = true }, shape = RoundedCornerShape(12.dp), modifier = Modifier.height(32.dp)) {
                        Row(Modifier.padding(start = 11.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(tag.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                            Spacer(Modifier.width(3.dp))
                            Icon(Icons.Rounded.KeyboardArrowDown, "选择${tab.name}分类", tint = TextSub, modifier = Modifier.size(15.dp))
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
        lightFrostTint = LightSheetFrost.categoryTint,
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

internal fun bookBentoColumns(width: Dp, shortestWindowSide: Dp): Int {
    val columns = responsiveGridColumns(width, horizontalSpacing = CatalogGridSpacing)
    return when {
        columns >= 5 -> 5
        columns >= 3 && shortestWindowSide >= 600.dp -> 3
        else -> 0 // 窄屏保留紧凑的最近收听封面，快捷入口平分余宽。
    }
}

@Composable
internal fun BookBento(
    recent: OnlinePlaylist?, chapter: OnlineSong?,
    onRecent: () -> Unit, onRecentPlay: () -> Unit, onLibrary: () -> Unit, onRank: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val spacing = CatalogGridSpacing
        val density = LocalDensity.current
        val window = LocalWindowInfo.current.containerSize
        val shortestSide = with(density) { minOf(window.width, window.height).toDp() }
        val columns = bookBentoColumns(maxWidth, shortestSide)
        val singleRow = columns == 5
        val recentWidth = if (columns > 0) (maxWidth - spacing * (columns - 1)) / columns else minOf(138.dp, maxWidth)
        val height = (if (singleRow) 144.dp else 190.dp) * maxOf(1f, density.fontScale)
        Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            RecentCard(recent, chapter, onRecent, onRecentPlay, Modifier.width(recentWidth))
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                Shortcuts.chunked(if (singleRow) Shortcuts.size else 2).forEach { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        row.forEach { shortcut ->
                            val split = shortcut.tabId == "15"
                            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                                WatermarkGradientCard(
                                    title = shortcut.label, icon = shortcut.icon,
                                    gradient = Brush.linearGradient(shortcut.colors),
                                    onClick = { onRank(shortcut.tabId) }, modifier = Modifier.weight(1f),
                                    compact = split,
                                    titleMaxLines = if (split) 1 else 2,
                                    titleBreakAfter = shortcut.titleBreakAfter,
                                )
                                if (split) {
                                    WatermarkGradientCard(
                                        title = "分类书库", icon = Icons.Outlined.AutoStories,
                                        gradient = Brush.linearGradient(listOf(Color(0xFF5E6EAD), Color(0xFF46558E))),
                                        onClick = onLibrary, modifier = Modifier.weight(1f), compact = true,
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

@Composable
private fun RecentCard(
    playlist: OnlinePlaylist?, chapter: OnlineSong?, onClick: () -> Unit, onPlay: () -> Unit, modifier: Modifier = Modifier,
) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MeloraAppearance.card, border = MeloraAppearance.cardBorder, modifier = modifier.fillMaxHeight()) {
        Box(Modifier.fillMaxSize()) {
            if (playlist?.img != null) SongArtwork(playlist.img, Modifier.fillMaxSize(), 20)
            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF5B4BCE), Color(0xFF312E81))))) {
                Icon(Icons.Outlined.Headphones, null, tint = Color.White.copy(alpha = .25f), modifier = Modifier.align(Alignment.Center).size(66.dp))
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Color.Black.copy(0.10f),
                0.38f to Color.Black.copy(0.28f),
                0.70f to Color.Black.copy(0.78f),
                1f to Color.Black.copy(0.92f),
            )))
            Surface(shape = RoundedCornerShape(10.dp), color = Color.Black.copy(.42f), modifier = Modifier.align(Alignment.TopStart).padding(10.dp)) {
                Text("最近收听", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
            }
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 12.dp, end = if (playlist == null) 12.dp else 48.dp, bottom = 12.dp)) {
                Text(playlist?.name ?: "暂无收听记录", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(chapter?.displayName() ?: if (playlist == null) "从热播榜发现好节目" else "继续上次的节目", fontSize = 11.sp, color = Color.White.copy(.78f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
            }
            if (playlist != null) {
                CardPlayButton(
                    queueId = collectionQueueId(playlist.source, playlist.id, isBook = true),
                    onPlay = onPlay,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                    size = 32.dp,
                    iconSize = 20.dp,
                )
            }
        }
    }
}

@Composable
private fun BookGrid(
    state: LazyListState, playlists: List<OnlinePlaylist>, loading: Boolean, error: String?, hasMore: Boolean, loadingMore: Boolean,
    onRetry: () -> Unit, onLoadMore: () -> Unit, onOpen: (OnlinePlaylist) -> Unit, firstPageGeneration: Int, pullEnabled: Boolean,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
    emptyMessage: String = "暂无相关内容", before: LazyListScope.() -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val direction = LocalLayoutDirection.current
        val contentWidth = maxWidth - padding.calculateLeftPadding(direction) - padding.calculateRightPadding(direction)
        val columns = responsiveGridColumns(contentWidth, horizontalSpacing = CatalogGridSpacing)
        val footerKey = "more:${playlists.size}"
        // 缓存首屏可同步刷新，完成代次保证相同条目仍能重新补页。
        if (playlists.isNotEmpty() && !loading) key(firstPageGeneration) {
            LoadMoreOnScroll(
                state, hasMore, loadingMore, contentCount = playlists.size,
                footerKey = footerKey, fillViewport = true, retryShortPageOnDrag = !pullEnabled, onLoadMore = onLoadMore,
            )
        }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = chromeContentPadding(padding), verticalArrangement = Arrangement.spacedBy(CatalogGridSpacing)) {
            before()
            when {
                error != null && playlists.isEmpty() -> item("error") { Box(Modifier.fillMaxWidth().height(360.dp)) { ErrorState(error, modifier = Modifier.fillMaxSize(), onRetry = onRetry, retrying = loading) } }
                loading && playlists.isEmpty() -> item("loading") { SkeletonGrid(columns = columns, spacing = CatalogGridSpacing) }
                playlists.isEmpty() -> item("empty") { Box(Modifier.fillMaxWidth().height(360.dp)) { EmptyState(if (hasMore) "当前页暂无匹配作品，点击下方继续加载" else emptyMessage, Modifier.fillMaxSize()) } }
                else -> playlistGridItems(playlists, columns, spacing = CatalogGridSpacing, onOpen = onOpen)
            }
            if (hasMore) item(footerKey) {
                Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                    if (loadingMore) CircularProgressIndicator(Modifier.size(18.dp), color = BrandBlue, strokeWidth = 1.7.dp)
                    else Text("点击加载更多", fontSize = 13.sp, color = BrandBlue, modifier = Modifier.clickable(onClick = onLoadMore).padding(8.dp))
                }
            } else if (playlists.isNotEmpty() && !loading) item("end") {
                Text("已加载完毕", fontSize = 12.sp, color = TextSub,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

private fun OnlineSong.displayName(): String = name.removePrefix(albumName).trim().ifBlank { name }
