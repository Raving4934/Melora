package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.*
import com.leyu.melora.ui.common.PageBackHandler as BackHandler

private data class LibraryMetadata(
    val categories: List<KwBookApi.BookTag>,
    val category: KwBookApi.BookTag,
    val sorts: List<KwBookApi.BookTag> = emptyList(),
)

/** 分类和排序来自官方目录；作品分页、刷新、缓存及详情复用同一听书链路。 */
@Composable
internal fun BookLibraryPage(
    onBack: () -> Unit,
    onOpen: (OnlinePlaylist) -> Unit,
    loadCategories: suspend () -> List<KwBookApi.BookTag> = KwBookApi::libraryCategories,
    loadSorts: suspend (String) -> List<KwBookApi.BookTag> = KwBookApi::librarySorts,
    loadBooks: suspend (String, String, Int) -> KwBookApi.BookPage = KwBookApi::libraryBooks,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    var selectedCategory by rememberSaveable { mutableStateOf("0") }
    var selectedSort by rememberSaveable { mutableStateOf("") }
    var metadata by remember { mutableStateOf<LibraryMetadata?>(null) }
    var error by remember(selectedCategory) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    // 打开时固定本次可选项，后台排序到达后在下次打开时展示。
    var filterOptions by remember { mutableStateOf<LibraryMetadata?>(null) }

    LaunchedEffect(selectedCategory, retry) {
        error = null
        runCatchingCancellable {
            val categories = OnlineCache.bookLibraryTags(context, load = loadCategories)
            val category = categories.firstOrNull { it.id == selectedCategory }
                ?: checkNotNull(categories.firstOrNull()) { "听书分类读取失败，请重试" }
            // 排序读取失败时仍可选择其他题材；不同题材的元数据不会混用。
            metadata = LibraryMetadata(categories, category)
            val sorts = OnlineCache.bookLibraryTags(context, category.id) { loadSorts(category.id) }
            check(sorts.isNotEmpty()) { "听书排序读取失败，请重试" }
            LibraryMetadata(categories, category, sorts)
        }.onSuccess { metadata = it }
            .onFailure { error = it.catalogMessage("听书分类读取失败，请重试") }
    }

    val current = metadata
    // 保留用户选择；某题材不支持该排序时只对当前题材使用官方首选项。
    val sort = current?.sorts?.firstOrNull { it.id == selectedSort } ?: current?.sorts?.firstOrNull()
    BookCatalogContent(
        cacheKey = if (current != null && sort != null) "book.library.${current.category.id}.${sort.id}" else null,
        loadPage = { loadBooks(checkNotNull(current).category.id, checkNotNull(sort).id, it) },
        onOpen = onOpen,
        primaryHeader = { listState ->
            BookLibraryHeader(
                category = current?.category?.name ?: "分类", enabled = current != null,
                expanded = filterOptions != null, listState = listState,
                onBack = onBack, onFilters = { filterOptions = current },
            )
        },
        pullEnabled = pullEnabled,
        emptyMessage = "这个分类暂无作品",
        padding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
        metadataError = error,
        onRetryMetadata = { retry++ },
    )
    filterOptions?.let { options ->
        BookOptionsSheet(
            title = if (options.sorts.isEmpty()) "小说分类" else "分类与排序",
            options = options.categories, selectedId = options.category.id,
            onSelect = { id ->
                filterOptions = null
                if (id != selectedCategory) {
                    // 直接换成新分类名，等待新排序时仍可继续切换分类。
                    metadata = LibraryMetadata(options.categories, options.categories.first { it.id == id })
                    selectedCategory = id
                }
            },
            onDismiss = { filterOptions = null },
            sorts = options.sorts, selectedSortId = sort?.id.orEmpty(),
            onSelectSort = { filterOptions = null; selectedSort = it },
        )
    }
}

@Composable
private fun BookLibraryHeader(
    category: String, enabled: Boolean, expanded: Boolean, listState: LazyListState,
    onBack: () -> Unit, onFilters: () -> Unit,
) {
    val scrollToTop = rememberFastScrollToTop(listState)
    Row(
        Modifier.fillMaxWidth().background(chromeHeaderColor()).height(chromeTitleHeight()).padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeBackButton(onBack, "返回听书")
        Box(Modifier.weight(1f).fillMaxHeight().titleScrollToTop(scrollToTop), contentAlignment = Alignment.CenterStart) {
            ChromeTitle("分类书库", fontSize = 18.sp)
        }
        ChromeActionSurface(
            onClick = onFilters, enabled = enabled, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp).semantics { contentDescription = "选择听书分类和排序" },
        ) {
            Row(Modifier.fillMaxHeight().padding(start = 11.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(category, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextMain,
                    modifier = Modifier.widthIn(max = 86.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(3.dp))
                Icon(MeloraIcons.ChevronDown, null, tint = TextSub,
                    modifier = Modifier.size(15.dp).graphicsLayer { rotationZ = if (expanded) 180f else 0f })
            }
        }
    }
}
