package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.performScrollTo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实书库与共用选择面板；只注入公开目录数据，不请求线上书库。 */
@RunWith(AndroidJUnit4::class)
class BookLibraryNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val mounted = mutableStateOf(true)
    private val categoryCalls = CopyOnWriteArrayList<Unit>()
    private val sortCalls = CopyOnWriteArrayList<String>()
    private val bookCalls = CopyOnWriteArrayList<BookRequest>()
    private val categories = listOf(
        KwBookApi.BookTag("0", "全部"),
        KwBookApi.BookTag("42", "都市传说"),
        KwBookApi.BookTag("1550", "悬疑推理"),
    )
    private val sorts = listOf(
        KwBookApi.BookTag("tsScore", "综合排序"),
        KwBookApi.BookTag("pubDate", "最新上架"),
    )

    @Before fun prepare() { OnlineCache.clear("book.library.") }

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        OnlineCache.clear("book.library.")
    }

    @Test fun recentCardFillsLeftColumnAndLibraryIsBelowBestsellers() = checkShortcutLayout(390)

    @Test fun wideCatalogAlignsFiveColumnsAcrossThePane() = checkShortcutLayout(1040)

    @Test fun narrowTabletAlignsThreeShortcutColumns() = checkShortcutLayout(560)

    @Test fun portraitTabletAlignsThreeColumnsAcrossThePane() = checkShortcutLayout(800 - 32)

    private fun checkShortcutLayout(widthDp: Int) {
        val wide = widthDp == 1040
        val tablet = widthDp == 560 || widthDp == 768
        var libraryOpened = false
        var expectedHeightPx = 0f
        compose.setContent {
            val width = widthDp.dp
            val window = LocalWindowInfo.current.containerSize
            val density = Density(if (tablet) minOf(window.width, window.height) / 800f else window.width / width.value)
            CompositionLocalProvider(LocalDensity provides density) {
                MeloraTheme {
                    expectedHeightPx = with(density) { (if (wide) 144.dp else 190.dp).toPx() }
                    Box(Modifier.size(width, 240.dp).testTag("book-pane")) {
                        BookBento(null, null, {}, {}, { libraryOpened = true }, {})
                    }
                }
            }
        }
        val recent = compose.awaitStable(compose.onNodeWithText("最近收听"))
        val best = compose.awaitStable(compose.onNodeWithText("畅销榜"))
        val library = compose.onNodeWithText("分类书库")
        val bounds = compose.awaitStable(library)
        val vip = compose.awaitStable(compose.onNodeWithText("VIP会员榜"))
        val reputation = compose.awaitStable(compose.onNodeWithText("口碑榜"))
        val novels = compose.awaitStable(compose.onNodeWithText("有声小说榜"))
        assertEquals(expectedHeightPx, recent.height, 1f)
        assertEquals(vip.top, reputation.top, 1f)
        assertEquals(vip.bottom, reputation.bottom, 1f)
        assertEquals(vip.width, reputation.width, 2f)
        if (wide) {
            val columns = listOf(recent, vip, reputation, novels, best)
            columns.zipWithNext().forEach { (left, right) ->
                assertTrue(left.right < right.left)
                assertEquals(left.width, right.width, 2f)
                assertEquals(left.top, right.top, 1f)
            }
            assertEquals(recent.bottom, vip.bottom, 1f)
        } else {
            if (tablet) {
                assertEquals(recent.width, vip.width, 2f)
                assertEquals(vip.left - recent.right, reputation.left - vip.right, 2f)
                assertEquals(compose.onNodeWithTag("book-pane").fetchSemanticsNode().boundsInRoot.right, reputation.right, 2f)
            }
            assertEquals(novels.top, best.top, 1f)
            assertEquals(vip.left, novels.left, 1f)
        }
        assertEquals(novels.bottom, bounds.bottom, 1f)
        assertEquals(best.height, bounds.height, 1f)
        assertTrue(recent.right <= best.left && recent.top <= best.top)
        assertEquals(best.left, bounds.left, 1f)
        assertTrue(best.bottom <= bounds.top)
        assertEquals(recent.bottom, bounds.bottom, 1f)
        library.performClick()
        compose.runOnIdle { assertTrue(libraryOpened) }
    }

    @Test fun categoryAndSortChangesStartTheirOwnPagesAndRestoreTheirOwnCachedCursor() {
        show()
        awaitBook("0", "tsScore")
        loadNextPage("0", "tsScore", 2)

        choose("最新上架")
        awaitBook("0", "pubDate")
        assertSnapshot("0", "pubDate", 1)
        compose.onNodeWithText(bookName("0", "tsScore", 1)).assertDoesNotExist()
        loadNextPage("0", "pubDate", 2)

        choose("都市传说")
        awaitBook("42", "pubDate")
        compose.onNodeWithText("最新上架").assertDoesNotExist()
        choose("最新上架", alreadySelected = true)
        compose.onNodeWithText(bookName("0", "pubDate", 1)).assertDoesNotExist()
        assertSnapshot("42", "pubDate", 1)

        // 返回已看过的组合复用自己的两页；后续请求必须从它的第 3 页继续。
        choose("全部")
        awaitBook("0", "pubDate")
        assertSnapshot("0", "pubDate", 2)
        choose("综合排序")
        awaitBook("0", "tsScore")
        assertSnapshot("0", "tsScore", 2)
        loadNextPage("0", "tsScore", 3)

        compose.runOnIdle {
            assertEquals(listOf(
                BookRequest("0", "tsScore", 1), BookRequest("0", "tsScore", 2),
                BookRequest("0", "pubDate", 1), BookRequest("0", "pubDate", 2),
                BookRequest("42", "pubDate", 1), BookRequest("0", "tsScore", 3),
            ), bookCalls.toList())
            assertEquals(listOf("0", "42"), sortCalls.toList())
            assertEquals(1, categoryCalls.size)
        }
        assertSnapshot("0", "pubDate", 2)
        assertSnapshot("42", "pubDate", 1)
    }

    @Test fun lastCategoryRemainsReachableInShortSheetWithLargeText() {
        var selected = ""
        val options = (1..24).map { KwBookApi.BookTag("$it", "分类 $it") }
        compose.setContent {
            val density = LocalWindowInfo.current.containerSize.height / 220f
            CompositionLocalProvider(LocalDensity provides Density(density, 1.4f)) {
                MeloraTheme {
                    BookOptionsSheet("分类与排序", options, "", { selected = it }, {}, sorts, "tsScore")
                }
            }
        }
        val last = compose.onNodeWithText("分类 24")
        last.performScrollTo()
        compose.awaitStable(last)
        last.performClick()
        compose.waitUntil(5_000) { selected == "24" }
    }

    @Test fun loadingSortsKeepsOpenCategoryChoicesStableUntilReopened() {
        val pendingSorts = CompletableDeferred<List<KwBookApi.BookTag>>()
        show(loadSorts = { pendingSorts.await() })
        val button = compose.onNodeWithContentDescription("选择听书分类和排序")
        compose.waitUntil(5_000) { sortCalls.contains("0") }
        button.performClick()
        val choice = compose.onNode(hasText("都市传说") and hasAnyAncestor(isDialog()))
        val bounds = compose.awaitStable(choice)

        pendingSorts.complete(sorts)
        compose.waitUntil(5_000) { bookCalls.contains(BookRequest("0", "tsScore", 1)) }
        compose.onNodeWithText("最新上架").assertDoesNotExist()
        assertEquals(bounds, compose.awaitStable(choice))
        choice.performClick()
        awaitBook("42", "tsScore")
        choose("最新上架")
        awaitBook("42", "pubDate")
    }

    @Test fun lateCategoryMetadataAndBookPageCannotReplaceTheNewCategoryOrRefillCancelledCaches() {
        val oldBooks = CompletableDeferred<KwBookApi.BookPage>()
        val oldSorts = CompletableDeferred<List<KwBookApi.BookTag>>()
        val booksReturned = CompletableDeferred<Unit>()
        val sortsReturned = CompletableDeferred<Unit>()
        show(
            loadSorts = { category ->
                if (category == "42") {
                    try { withContext(NonCancellable) { oldSorts.await() } }
                    finally { sortsReturned.complete(Unit) }
                } else sorts
            },
            loadBooks = { request ->
                if (request == BookRequest("0", "tsScore", 2)) {
                    try { withContext(NonCancellable) { oldBooks.await() } }
                    finally { booksReturned.complete(Unit) }
                } else page(request)
            },
        )
        try {
            awaitBook("0", "tsScore")
            requestNextPage("0", "tsScore", 2)

            // A 的下一页和 B 的排序元数据均在途时，再切到 C。
            choose("都市传说")
            compose.waitUntil(5_000) { sortCalls.contains("42") }
            choose("悬疑推理")
            awaitBook("1550", "tsScore")

            oldSorts.complete(sorts.reversed())
            compose.waitUntil(5_000) { sortsReturned.isCompleted }
            compose.waitForIdle()
            compose.onNodeWithText("悬疑推理").assertIsDisplayed()
            compose.onNodeWithText("综合排序").assertDoesNotExist()
            choose("综合排序", alreadySelected = true)
            assertNull(OnlineCache.peek<List<KwBookApi.BookTag>>("book.library.sorts.42"))

            oldBooks.complete(page(BookRequest("0", "tsScore", 2)))
            compose.waitUntil(5_000) { booksReturned.isCompleted }
            compose.waitForIdle()
            awaitBook("1550", "tsScore")
            assertSnapshot("1550", "tsScore", 1)
            assertSnapshot("0", "tsScore", 1)
            compose.onNodeWithText(bookName("0", "tsScore", 21)).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(
                    BookRequest("0", "tsScore", 1), BookRequest("0", "tsScore", 2),
                    BookRequest("1550", "tsScore", 1),
                ), bookCalls.toList())
                assertEquals(listOf("0", "42", "1550"), sortCalls.toList())
            }
        } finally {
            oldSorts.complete(sorts)
            oldBooks.complete(page(BookRequest("0", "tsScore", 2)))
        }
    }

    private fun show(
        loadSorts: suspend (String) -> List<KwBookApi.BookTag> = { sorts },
        loadBooks: suspend (BookRequest) -> KwBookApi.BookPage = { page(it) },
    ) {
        compose.setContent {
            MeloraTheme {
                if (mounted.value) Box(Modifier.size(360.dp, 600.dp)) {
                    BookLibraryPage(
                        onBack = {}, onOpen = {},
                        loadCategories = { categoryCalls += Unit; categories },
                        loadSorts = { category -> sortCalls += category; loadSorts(category) },
                        loadBooks = { category, sort, number ->
                            val request = BookRequest(category, sort, number)
                            bookCalls += request
                            loadBooks(request)
                        },
                    )
                }
            }
        }
    }

    private fun choose(label: String, alreadySelected: Boolean = false) {
        val button = compose.onNodeWithContentDescription("选择听书分类和排序")
        compose.awaitStable(button)
        button.performClick()
        val option = compose.onNode(hasText(label) and hasAnyAncestor(isDialog()))
        compose.awaitStable(option)
        if (alreadySelected) option.assertIsSelected()
        option.performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.awaitStable(compose.onNodeWithContentDescription("选择听书分类和排序"))
    }

    private fun awaitBook(category: String, sort: String) {
        compose.awaitStable(compose.onNodeWithText(bookName(category, sort, 1)))
    }

    private fun requestNextPage(category: String, sort: String, number: Int) {
        val request = BookRequest(category, sort, number)
        // 新页到达会移动页脚；收到本次续页请求后即停止手势，不追着新页脚滚动。
        repeat(20) {
            if (bookCalls.contains(request)) return
            compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp(durationMillis = 400) }
            compose.waitForIdle()
        }
        assertTrue("上滑应请求 $request，实际请求：$bookCalls", bookCalls.contains(request))
    }

    private fun loadNextPage(category: String, sort: String, number: Int) {
        requestNextPage(category, sort, number)
        compose.waitUntil(5_000) { OnlineCache.peek<BookCatalogSnapshot>(cacheKey(category, sort))?.page == number }
        assertSnapshot(category, sort, number)
    }

    private fun assertSnapshot(category: String, sort: String, number: Int) {
        compose.runOnIdle {
            val snapshot = checkNotNull(OnlineCache.peek<BookCatalogSnapshot>(cacheKey(category, sort)))
            assertEquals(number, snapshot.page)
            assertEquals((1..number * 20).map { bookName(category, sort, it) }, snapshot.items.map(OnlinePlaylist::name))
        }
    }

    private fun page(request: BookRequest) = KwBookApi.BookPage(
        items = ((request.page - 1) * 20 + 1..request.page * 20).map { number ->
            OnlinePlaylist(JSONObject().put("source", "kw").put("kind", "book")
                .put("id", "book_album_${request.category}_${request.sort}_$number")
                .put("name", bookName(request.category, request.sort, number)))
        },
        hasMore = request.page < 3, total = 60,
    )

    private fun cacheKey(category: String, sort: String) = "book.library.$category.$sort"

    private fun bookName(category: String, sort: String, number: Int): String {
        val categoryName = categories.first { it.id == category }.name
        val sortName = sorts.first { it.id == sort }.name
        return "$categoryName$sortName 作品 $number"
    }

    private data class BookRequest(val category: String, val sort: String, val page: Int)
}
