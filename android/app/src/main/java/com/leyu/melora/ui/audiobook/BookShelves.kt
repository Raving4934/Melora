package com.leyu.melora.ui.audiobook

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
internal val ShelfGutter = 8.dp

internal val BookShelfTitles = listOf("小编推荐", "新书推荐", "男频热门推荐", "女频热门推荐")

private fun List<BookSection>.byTitle() = filter { it.title in BookShelfTitles && it.items.isNotEmpty() }
    .associate { it.title to it.items }

/** 专区一次返回各栏完整书目。首页和二级页共用快照，接口行号不作为导航标识。 */
internal class BookShelves(
    initial: List<BookSection> = OnlineCache.peek<List<BookSection>>(KwBookApi.HOME_SECTIONS_KEY).orEmpty(),
    private val request: suspend (Boolean) -> List<BookSection> = KwBookApi::homeSections,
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
        val skeletonSince = if (books.isEmpty() && !failed) SystemClock.uptimeMillis() else null
        try {
            val next = runCatchingCancellable { request(refresh).byTitle() }.getOrNull().orEmpty()
            skeletonSince?.let { finishSkeleton(it) }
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
    wideRoot: Boolean = false,
    list: LazyListState = rememberLazyListState(),
    shortcuts: @Composable (searchInCards: Boolean) -> Unit,
) {
    FastScrollToTopEffect(scrollToTopRequest, list)
    val fontScale = LocalDensity.current.fontScale
    val exclusions by KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val paneWidth = maxWidth - safe.calculateLeftPadding(direction) - safe.calculateRightPadding(direction) - ShelfMargin * 2
        val searchInCards = wideRoot && supportsBookSearchCard(paneWidth, fontScale)
        ShelfScaffold(
            shelves, pullEnabled, list, hasContent = shelves.books.isNotEmpty(),
            header = { if (!searchInCards) primaryHeader() },
            margin = ShelfMargin - ShelfGutter,
            topBarHeight = if (searchInCards) 0.dp else 64.dp,
        ) { width, refresh ->
            val columns = bookPreviewColumns(width, fontScale)
            item("bento") { Box(Modifier.padding(horizontal = ShelfGutter)) { shortcuts(searchInCards) } }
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
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = "查看全部$title", onClick = onShowAll)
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
    ShelfScaffold(shelves, pullEnabled, list, hasContent = books.isNotEmpty(), header = {
        Row(
            Modifier.fillMaxWidth().background(chromeHeaderColor()).height(64.dp).padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(MeloraIcons.Back, "返回听书", tint = TextMain) }
            Box(Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop), contentAlignment = Alignment.CenterStart) {
                Text(title, fontSize = 18.sp, color = TextMain, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (books.isNotEmpty()) Text("共 ${books.size} 部", color = TextSub, fontSize = 12.sp)
        }
    }) { width, refresh ->
        val columns = responsiveGridColumns(width, horizontalSpacing = CatalogGridSpacing)
        when {
            books.isNotEmpty() -> items(books.chunked(columns), key = { it.first().id }) { row ->
                BookShelfRow(row, columns, onOpen)
            }
            title in shelves.books -> item("empty") { Text("本栏暂无可用作品", color = TextSub) }
            shelves.failed || shelves.books.isNotEmpty() -> item("error") {
                ErrorState("该栏目暂时不可用", onRetry = refresh, retrying = shelves.refreshing)
            }
            else -> items(2) { BookShelfRow(null, columns, onOpen) }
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
    topBarHeight: Dp = 64.dp,
    content: LazyListScope.(Dp, () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = { scope.launch { shelves.load(refresh = true) } }
    ChromeScaffold(modifier = Modifier.fillMaxSize(), expectedTopBarHeight = topBarHeight, topBar = header) {
        PullRefreshContainer(
            scrollState = list,
            enabled = pullEnabled,
            refreshing = shelves.refreshing && shelves.books.isNotEmpty(),
            onRefresh = refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            val headerless = topBarHeight == 0.dp
            val bodyModifier = Modifier.fillMaxSize().then(
                if (headerless) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                else Modifier,
            )
            BoxWithConstraints(bodyModifier) {
                val width = maxWidth - ShelfMargin * 2
                LazyColumn(
                    overscrollEffect = rememberListEdgeEffect(enabled = hasContent),
                    state = list,
                    modifier = Modifier.fillMaxSize().testTag("book-shelf-list"),
                    contentPadding = chromeContentPadding(
                        PaddingValues(margin, if (headerless) 10.dp else 0.dp, margin, 24.dp),
                    ),
                    verticalArrangement = Arrangement.spacedBy(CatalogGridSpacing),
                ) { content(width, refresh) }
            }
        }
    }
}
