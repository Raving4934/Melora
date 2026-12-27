package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.sdk.BookShelfTitles
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.KwBookApi.BookSection
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.common.*
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private val ShelfMargin = 16.dp

private fun List<BookSection>.byTitle() = filter { it.title in BookShelfTitles && it.items.isNotEmpty() }
    .associate { it.title to it.items }

/** 专区一次返回各栏完整书目。首页和二级页共用快照，接口行号不作为导航标识。 */
internal class BookShelves(
    initial: List<BookSection> = OnlineCache.peek<List<BookSection>>(KwBookApi.HOME_SECTIONS_KEY).orEmpty(),
    private val request: suspend (Boolean, suspend (List<BookSection>) -> Unit) -> List<BookSection>,
) {
    var books by mutableStateOf(initial.byTitle())
        private set
    private var loading = false
    var refreshing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    suspend fun load(refresh: Boolean = false) {
        if (loading) return
        loading = true
        KwBookAvailability.prune()
        refreshing = refresh
        try {
            val next = runCatchingCancellable {
                request(refresh) { cached ->
                    // 命中磁盘快照直接展示，不等待骨架屏最小停留时间。
                    if (books.isEmpty()) books = cached.byTitle()
                }.byTitle()
            }.getOrNull().orEmpty()
            currentCoroutineContext().ensureActive()
            // 上游偶尔漏栏，保留该栏已有书目，不能用其他榜单或栏目代替。
            if (next.isNotEmpty()) books = books + next
            failed = next.isEmpty()
        } finally {
            refreshing = false
            loading = false
        }
    }
}

// 按内容区净宽排一行，窄窗和放大字体时优先保证每本书的标题、播放按钮有足够空间。
internal fun bookPreviewColumns(width: Dp, fontScale: Float): Int {
    val scale = fontScale.coerceAtLeast(1f)
    val gap = CatalogGridSpacing
    val minimum = if (width >= 88.dp * scale * 3 + gap * 2) 3 else 2
    return ((width + gap) / (146.dp * scale + gap)).roundToInt().coerceIn(minimum, 8)
}

@Composable
internal fun BookHomePage(
    shelves: BookShelves,
    pullEnabled: Boolean,
    scrollToTopRequest: Int,
    primaryHeader: @Composable () -> Unit,
    onOpen: (OnlinePlaylist) -> Unit,
    onShowAll: (String) -> Unit,
    list: LazyListState = rememberLazyListState(),
    shortcuts: @Composable () -> Unit,
) {
    FastScrollToTopEffect(scrollToTopRequest, list)
    val fontScale = LocalDensity.current.fontScale
    val exclusions by KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    ShelfScaffold(
        shelves, pullEnabled, list, hasContent = shelves.books.isNotEmpty(),
        header = primaryHeader,
        margin = ShelfMargin - ShelfGutter,
    ) { width, refresh ->
        val columns = bookPreviewColumns(width, fontScale)
        item("bento") { Box(Modifier.padding(horizontal = ShelfGutter)) { shortcuts() } }
        if (shelves.failed && shelves.books.isEmpty()) {
            item("error") { ErrorState("听书推荐加载失败", onRetry = refresh, retrying = shelves.refreshing) }
        } else {
            BookShelfTitles.forEach { title ->
                val books = shelves.books[title]?.let { KwBookAvailability.visible(it, exclusions) }
                item(title, contentType = "book-shelf") {
                    Column(Modifier.fillMaxWidth().testTag("book-shelf-$title")) {
                        ShelfHeading(title, !books.isNullOrEmpty()) { onShowAll(title) }
                        when {
                            books != null && books.isEmpty() -> Text(
                                "本栏暂无可用作品", Modifier.padding(horizontal = ShelfGutter), color = TextSub,
                            )
                            books != null || shelves.books.isEmpty() -> BookShelfRow(books, columns, onOpen, title)
                            else -> ErrorState("该栏目暂时不可用", onRetry = refresh, retrying = shelves.refreshing)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfHeading(title: String, enabled: Boolean, onShowAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ShelfGutter).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, Modifier.weight(1f, fill = false).semantics { heading() },
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextMain,
        )
        Row(
            Modifier.clip(RoundedCornerShape(10.dp))
                .pageLink(enabled = enabled, onClickLabel = "查看全部$title", onClick = onShowAll)
                .heightIn(min = 48.dp).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("查看全部", color = if (enabled) TextSub else TextMuted, fontSize = 12.sp)
            Icon(MeloraIcons.ChevronRight, null, Modifier.size(13.dp), tint = if (enabled) TextSub else TextMuted)
        }
    }
}

@Composable
internal fun BookShelfPage(
    title: String,
    shelves: BookShelves,
    pullEnabled: Boolean,
    onBack: () -> Unit,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    PageBackHandler(onBack = onBack)
    val list = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(list)
    val exclusions by KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    val books = KwBookAvailability.visible(shelves.books[title].orEmpty(), exclusions)
    val waiting = shelves.books.isEmpty() && !shelves.failed
    val skeleton = rememberSkeletonVisible(title, waiting)
    ShelfScaffold(shelves, pullEnabled, list, hasContent = books.isNotEmpty(), header = {
        Row(
            Modifier.fillMaxWidth().background(chromeHeaderColor()).height(chromeTitleHeight()).padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeBackButton(onBack, "返回听书")
            Box(Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop), contentAlignment = Alignment.CenterStart) {
                ChromeTitle(title, fontSize = 18.sp)
            }
            if (books.isNotEmpty()) Text("共 ${books.size} 部", color = TextSub, fontSize = 12.sp)
        }
    }) { width, refresh ->
        val columns = responsiveGridColumns(width, horizontalSpacing = CatalogGridSpacing)
        when {
            skeleton -> item("loading") {
                SkeletonRows(Modifier.fillParentMaxHeight(), spacing = CatalogGridSpacing) {
                    BookShelfRow(null, columns, onOpen)
                }
            }
            books.isNotEmpty() -> items(books.chunked(columns), key = { it.first().id }) { row ->
                BookShelfRow(row, columns, onOpen)
            }
            title in shelves.books -> item("empty") { Text("本栏暂无可用作品", color = TextSub) }
            shelves.failed || shelves.books.isNotEmpty() -> item("error") {
                ErrorState("该栏目暂时不可用", onRetry = refresh, retrying = shelves.refreshing)
            }
        }
    }
}

@Composable
private fun ShelfScaffold(
    shelves: BookShelves,
    pullEnabled: Boolean,
    list: LazyListState,
    hasContent: Boolean,
    header: @Composable () -> Unit,
    margin: Dp = ShelfMargin,
    content: LazyListScope.(Dp, () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = { scope.launch { shelves.load(refresh = true) } }
    ChromeScaffold(modifier = Modifier.fillMaxSize(), expectedTopBarHeight = chromeTitleHeight(), topBar = header) {
        PullRefreshContainer(
            scrollState = list,
            enabled = pullEnabled,
            refreshing = shelves.refreshing && shelves.books.isNotEmpty(),
            onRefresh = refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val width = maxWidth - ShelfMargin * 2
                LazyColumn(
                    overscrollEffect = rememberListEdgeEffect(enabled = hasContent),
                    state = list,
                    modifier = Modifier.fillMaxSize().testTag("book-shelf-list"),
                    contentPadding = chromeContentPadding(
                        PaddingValues(margin, 0.dp, margin, 24.dp),
                    ),
                    verticalArrangement = Arrangement.spacedBy(CatalogGridSpacing),
                ) { content(width, refresh) }
            }
        }
    }
}
