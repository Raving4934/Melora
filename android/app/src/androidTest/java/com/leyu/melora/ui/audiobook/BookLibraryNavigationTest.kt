package com.leyu.melora.ui.audiobook

import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.sdk.BookCatalogSnapshot
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraTheme
import java.nio.file.Files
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
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = Files.createTempDirectory(base.cacheDir.toPath(), "book-library-").toFile()
    private val context = object : ContextWrapper(base) {
        override fun getApplicationContext() = this
        override fun getCacheDir() = root
    }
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
        root.deleteRecursively()
    }

    @Test fun phoneShowsRecentAboveOneRowOfSixShortcuts() = checkShortcutLayout(360, 6)

    @Test fun mediumPaneKeepsOneRowOfSixShortcuts() = checkShortcutLayout(560, 6)

    @Test fun narrowPhoneKeepsOneRowOfSixShortcutsWithoutHistory() =
        checkShortcutLayout(288, 6, withRecent = false)

    @Test fun expandedPaneUsesOneRowOfSixFullLabelsWithoutHistory() =
        checkShortcutLayout(1040, 6, withRecent = false, fullNames = true)

    @Test fun expandedPaneShowsTwoShortcutRowsBesideRecent() =
        checkShortcutLayout(1040, 3, besideRecent = true)

    @Test fun portraitTabletShowsTwoShortcutRowsBesideRecent() =
        checkShortcutLayout(768, 3, besideRecent = true)

    @Test fun narrowPaneWithLargeTextWrapsShortcutsWithoutClippingLabels() =
        checkShortcutLayout(246, 2, fontScale = 1.8f)

    private fun checkShortcutLayout(
        widthDp: Int,
        columns: Int,
        besideRecent: Boolean = false,
        fontScale: Float = 1f,
        withRecent: Boolean = true,
        fullNames: Boolean = besideRecent,
    ) {
        val book = if (withRecent) {
            OnlinePlaylist(JSONObject().put("id", "book_album_recent_layout").put("name", "续听作品")
                .put("source", "kw").put("kind", "book"))
        } else null
        var libraryOpened = false
        val openedRanks = mutableListOf<String>()
        compose.setContent {
            val window = LocalWindowInfo.current.containerSize
            val density = minOf(window.width.toFloat() / widthDp, window.height / 440f)
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MeloraTheme {
                    Box(Modifier.size(widthDp.dp, 440.dp).testTag("book-pane")) {
                        BookBento(book, null, {}, {}, { libraryOpened = true }, { openedRanks += it })
                    }
                }
            }
        }
        val ids = listOf("13", "20", "1", "14", "15", "library")
        val unifiedCard = hasTestTag("book-bento")
        val bento = compose.onNode(unifiedCard)
        val recentCard = compose.onNode(hasTestTag("book-recent") and hasAnyAncestor(unifiedCard))
        val pane = compose.onNodeWithTag("book-pane")
        val shortcuts = ids.map { id ->
            compose.onNode(hasTestTag("book-shortcut-$id") and hasAnyAncestor(unifiedCard)).assertIsDisplayed()
        }
        compose.awaitStable(bento)
        val bounds = compose.boundsInSameFrame(pane, bento, *shortcuts.toTypedArray())
        val paneBounds = bounds[0]
        val cardBounds = bounds[1]
        val rows = bounds.drop(2).chunked(columns)
        assertEquals(paneBounds.left, cardBounds.left, 2f)
        assertEquals(paneBounds.right, cardBounds.right, 2f)
        if (withRecent) {
            val recent = compose.awaitStable(recentCard)
            assertTrue(recent.left >= cardBounds.left)
            assertTrue(recent.right <= cardBounds.right)
            if (besideRecent) {
                assertTrue(recent.right <= rows.first().first().left)
                assertTrue(recent.top < rows.last().last().bottom)
                assertTrue(recent.bottom > rows.first().first().top)
            } else {
                assertTrue(recent.bottom <= rows.first().first().top)
            }
        } else {
            compose.onNodeWithTag("book-recent").assertDoesNotExist()
        }
        rows.forEach { row ->
            assertTrue(row.first().left >= cardBounds.left)
            assertTrue(row.last().right <= cardBounds.right)
            row.zipWithNext().forEach { (left, right) ->
                assertTrue(left.right <= right.left)
                assertEquals(left.width, right.width, 2f)
                assertEquals(left.top, right.top, 1f)
                assertEquals(left.bottom, right.bottom, 1f)
            }
        }
        rows.zipWithNext().forEach { (previous, next) ->
            previous.zip(next).forEach { (top, bottom) ->
                assertTrue(top.bottom <= bottom.top)
                assertEquals(top.left, bottom.left, 1f)
                assertEquals(top.right, bottom.right, 1f)
            }
        }
        val fullLabels = listOf("热播榜", "VIP会员榜", "有声小说榜", "口碑榜", "畅销榜", "分类书库")
        val labels = if (fullNames) fullLabels else listOf("热播榜", "会员榜", "小说榜", "口碑榜", "畅销榜", "书库")
        labels.forEachIndexed { index, label ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            assertTrue("$label（${widthDp}dp，字体 ${fontScale} 倍）应完整显示，布局 ${layout.size}，内容 ${layout.multiParagraph.width} × ${layout.multiParagraph.height}", !layout.hasVisualOverflow)
            assertTrue(label, (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
            val fullLabel = fullLabels[index]
            if (label != fullLabel) {
                val semantics = shortcuts[index].fetchSemanticsNode().config
                assertEquals(listOf(fullLabel), semantics[SemanticsProperties.ContentDescription])
            }
        }
        shortcuts.forEach { it.performClick() }
        compose.runOnIdle {
            assertEquals(ids.dropLast(1), openedRanks)
            assertTrue(libraryOpened)
        }
    }

    @Test fun reopeningAfterMemoryClearRestoresOnlyFirstPageAndFiltersFromDisk() {
        show()
        awaitBook("0", "tsScore")
        loadNextPage("0", "tsScore", 2)
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        OnlineCache.clear("book.library.")
        assertEquals(listOf(1, 2), bookCalls.map { it.page })
        bookCalls.clear()
        compose.runOnIdle { mounted.value = true }
        awaitBook("0", "tsScore")
        assertSnapshot("0", "tsScore", 1)
        loadNextPage("0", "tsScore", 2)
        compose.runOnIdle {
            assertEquals(1, categoryCalls.size)
            assertEquals(listOf("0"), sortCalls.toList())
            assertEquals(listOf(2), bookCalls.map { it.page })
        }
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

    @Test fun failedSortsRetryTheSelectedCategoryWithoutRequestingTheOldBooks() {
        show(loadSorts = { category ->
            if (category == "42" && sortCalls.count { it == category } == 1) error("timeout")
            sorts
        })
        awaitBook("0", "tsScore")
        choose("都市传说")
        compose.awaitStable(compose.onNodeWithText("请求超时，请稍后重试"))
        compose.onNodeWithText("都市传说").assertIsDisplayed()
        compose.onNodeWithText(bookName("0", "tsScore", 1)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.catalog_retry)).performClick()
        awaitBook("42", "tsScore")
        assertEquals(listOf("0", "42", "42"), sortCalls.toList())
        assertEquals(listOf(BookRequest("0", "tsScore", 1), BookRequest("42", "tsScore", 1)), bookCalls.toList())
    }

    @Test fun categoryKeepsOldCardsVisibleButInactiveWhileTheNewSortsLoad() {
        val pendingSorts = CompletableDeferred<List<KwBookApi.BookTag>>()
        val opened = mutableListOf<String>()
        show(
            loadSorts = { if (it == "42") pendingSorts.await() else sorts },
            onOpen = { opened += it.name },
        )

        val oldName = bookName("0", "tsScore", 1)
        val oldLabel = compose.onNodeWithText(oldName, useUnmergedTree = true)
        val list = compose.onNode(hasScrollToIndexAction())
        val root = compose.onRoot()
        compose.awaitStable(compose.onNode(hasText(oldName) and hasClickAction()))
        val (oldBounds, viewport, rootBounds) = compose.boundsInSameFrame(oldLabel, list, root)
        val option = openOption("都市传说")

        try {
            compose.mainClock.autoAdvance = false
            option.performClick()
            compose.waitUntil(5_000) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
            compose.waitUntil(5_000) { "42" in sortCalls }
            compose.mainClock.advanceTimeByFrame()

            oldLabel.assertIsDisplayed()
            compose.onNodeWithText(oldName).assertDoesNotExist()
            list.assertDoesNotExist()
            val body = viewport.translate(-rootBounds.topLeft)
            root.performTouchInput {
                click(oldBounds.center - rootBounds.topLeft)
                swipe(
                    Offset(body.center.x, body.top + body.height * 0.85f),
                    Offset(body.center.x, body.top + body.height * 0.25f),
                )
            }
            compose.mainClock.advanceTimeByFrame()
            assertEquals(oldBounds, compose.boundsInSameFrame(oldLabel.assertIsDisplayed()).single())
            compose.runOnIdle {
                assertTrue(opened.isEmpty())
                assertEquals(listOf(BookRequest("0", "tsScore", 1)), bookCalls.toList())
            }
        } finally {
            pendingSorts.complete(sorts)
            compose.mainClock.autoAdvance = true
        }

        val newName = bookName("42", "tsScore", 1)
        val replacement = compose.onNode(hasText(newName) and hasClickAction())
        compose.awaitStable(replacement)
        oldLabel.assertDoesNotExist()
        replacement.performClick()
        compose.runOnIdle { assertEquals(listOf(newName), opened) }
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
        onOpen: (OnlinePlaylist) -> Unit = {},
    ) {
        compose.setContent {
            MeloraTheme {
                if (mounted.value) CompositionLocalProvider(LocalContext provides context) {
                    Box(Modifier.size(360.dp, 600.dp)) {
                        BookLibraryPage(
                            onBack = {}, onOpen = onOpen,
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
    }

    private fun choose(label: String, alreadySelected: Boolean = false) {
        val option = openOption(label)
        if (alreadySelected) option.assertIsSelected()
        option.performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.awaitStable(compose.onNodeWithContentDescription("选择听书分类和排序"))
    }

    private fun openOption(label: String): SemanticsNodeInteraction {
        val button = compose.onNodeWithContentDescription("选择听书分类和排序")
        compose.awaitStable(button)
        button.performClick()
        val option = compose.onNode(hasText(label) and hasAnyAncestor(isDialog()))
        compose.awaitStable(option)
        return option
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
