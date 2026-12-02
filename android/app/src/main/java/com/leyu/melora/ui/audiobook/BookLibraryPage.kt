package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.common.*
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
    val pullEnabled by MeloraSettings.pullToRefresh.collectAsStateWithLifecycle()
    var selectedCategory by rememberSaveable { mutableStateOf("0") }
    var selectedSort by rememberSaveable { mutableStateOf("") }
    var metadata by remember(selectedCategory) { mutableStateOf<LibraryMetadata?>(null) }
    var error by remember(selectedCategory) { mutableStateOf<String?>(null) }
    var loading by remember(selectedCategory) { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedCategory, retry) {
        error = null
        loading = true
        try {
            runCatchingCancellable {
                val categoryKey = "book.library.categories"
                val categories = OnlineCache.get<List<KwBookApi.BookTag>>(categoryKey, BOOK_METADATA_TTL)
                    ?.takeIf { it.isNotEmpty() }
                    ?: loadCategories().also {
                        currentCoroutineContext().ensureActive()
                        check(it.isNotEmpty()) { "听书分类读取失败，请重试" }
                        OnlineCache.put(categoryKey, it)
                    }
                val category = categories.firstOrNull { it.id == selectedCategory }
                    ?: checkNotNull(categories.firstOrNull()) { "听书分类读取失败，请重试" }
                // 排序读取失败时仍可选择其他题材；不同题材的元数据不会混用。
                metadata = LibraryMetadata(categories, category)
                val sortKey = "book.library.sorts.${category.id}"
                val sorts = OnlineCache.get<List<KwBookApi.BookTag>>(sortKey, BOOK_METADATA_TTL)
                    ?.takeIf { it.isNotEmpty() }
                    ?: loadSorts(category.id).also {
                        currentCoroutineContext().ensureActive()
                        check(it.isNotEmpty()) { "听书排序读取失败，请重试" }
                        OnlineCache.put(sortKey, it)
                    }
                LibraryMetadata(categories, category, sorts)
            }.onSuccess { metadata = it }
                .onFailure { error = it.message ?: "听书分类读取失败，请重试" }
        } finally {
            loading = false
        }
    }

    val current = metadata
    // 保留用户选择；某题材不支持该排序时只对当前题材使用官方首选项。
    val sort = current?.sorts?.firstOrNull { it.id == selectedSort } ?: current?.sorts?.firstOrNull()
    val header: @Composable (LazyListState?) -> Unit = { listState ->
        BookLibraryHeader(
            category = current?.category?.name ?: "选择分类", sort = sort?.name ?: "排序",
            categoryEnabled = current != null, sortEnabled = sort != null, listState = listState,
            onBack = onBack, onCategory = { picker = "category" }, onSort = { picker = "sort" },
        )
    }
    if (current != null && sort != null) {
        BookCatalogContent(
            cacheKey = "book.library.${current.category.id}.${sort.id}",
            loadPage = { loadBooks(current.category.id, sort.id, it) },
            onOpen = onOpen,
            primaryHeader = { header(it) },
            headerHeight = 112.dp,
            pullEnabled = pullEnabled,
            emptyMessage = "这个分类暂无作品",
            padding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
        ) { snapshot ->
            if (snapshot.page > 0) item("library-count") {
                Text(snapshot.countText, fontSize = 11.sp, color = TextSub)
            }
        }
    } else {
        ChromeScaffold(expectedTopBarHeight = 112.dp, topBar = { header(null) }) {
            Box(Modifier.fillMaxSize().padding(chromeContentPadding(PaddingValues(16.dp))), contentAlignment = Alignment.Center) {
                if (error != null) ErrorState(checkNotNull(error), onRetry = { retry++ }, retrying = loading)
                else CircularProgressIndicator(Modifier.size(24.dp), color = BrandBlue, strokeWidth = 2.dp)
            }
        }
    }
    if (picker != null && current != null) {
        val choosingCategory = picker == "category"
        BookOptionsSheet(
            title = if (choosingCategory) "小说分类" else "作品排序",
            options = if (choosingCategory) current.categories else current.sorts,
            selectedId = if (choosingCategory) current.category.id else sort?.id.orEmpty(),
            onSelect = { id ->
                picker = null
                if (choosingCategory) selectedCategory = id else selectedSort = id
            },
            onDismiss = { picker = null },
        )
    }
}

@Composable
private fun BookLibraryHeader(
    category: String, sort: String, categoryEnabled: Boolean, sortEnabled: Boolean, listState: LazyListState?,
    onBack: () -> Unit, onCategory: () -> Unit, onSort: () -> Unit,
) {
    val titleModifier = listState?.let { Modifier.titleScrollToTop(rememberFastScrollToTop(it)) } ?: Modifier
    Column(Modifier.fillMaxWidth().background(chromeHeaderColor())) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回听书", tint = TextMain) }
            Box(Modifier.weight(1f).fillMaxHeight().then(titleModifier), contentAlignment = Alignment.CenterStart) {
                Text("分类书库", fontSize = 18.sp, fontWeight = FontWeight.Medium, color = TextMain)
            }
        }
        Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LibraryChoice(category, "选择听书分类", categoryEnabled, onCategory, Modifier.weight(1f))
            LibraryChoice(sort, "选择听书排序", sortEnabled, onSort, Modifier.weight(1f))
        }
    }
}

@Composable
private fun LibraryChoice(label: String, description: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    ChromeActionSurface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxHeight().semantics { contentDescription = description },
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextMain,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = TextSub, modifier = Modifier.size(18.dp))
        }
    }
}
