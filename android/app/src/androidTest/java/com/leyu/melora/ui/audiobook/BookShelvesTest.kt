package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BookShelvesTest {
    @get:Rule val compose = createComposeRule()
    private val visible = mutableStateOf(true)
    private val ranksKey = "book.ranks"
    private val rankKey = "book.rank.13.27"
    private val albumKey = "playlistDetail.book.book_album_home1"
    private val titles = listOf("小编推荐", "新书推荐", "男频热门推荐", "女频热门推荐")
    private val sections = titles.mapIndexed { i, label ->
        KwBookApi.BookSection("section-$i", label, (1..10).map { n ->
            val id = i * 10 + n
            OnlinePlaylist(JSONObject().put("id", "book_album_home$id").put("name", "作品$id")
                .put("source", "kw").put("kind", "book"))
        })
    }
    private val backups = listOf(KwBookApi.HOME_SECTIONS_KEY, ranksKey, rankKey, albumKey)
        .associateWith { OnlineCache.peek<Any>(it) }

    @After fun cleanup() {
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        KwBookAvailability.clear()
        backups.forEach { (key, data) -> if (data == null) OnlineCache.clear(key) else OnlineCache.put(key, data) }
    }

    private fun cacheShelves() {
        OnlineCache.put(KwBookApi.HOME_SECTIONS_KEY, sections.reversed())
        OnlineCache.put(ranksKey, listOf(KwBookApi.BookRankTab("13", "热播榜", listOf(KwBookApi.BookTag("27", "总榜")))))
        OnlineCache.put(rankKey, BookCatalogSnapshot(listOf(sections.last().items.last()), 1))
    }

    private fun show() {
        cacheShelves()
        compose.setContent {
            if (visible.value) MeloraTheme {
                SongListStateProvider {
                    AudiobooksScreen(Modifier.requiredWidth(360.dp), primaryHeader = { Text("听书") })
                }
            }
        }
        compose.awaitStable(compose.onNodeWithText("作品1"))
    }

    @Test fun wideHomeKeepsSearchAndLibraryInTheSecondRowAndRestoresToolbarWhenNeeded() {
        cacheShelves()
        val width = mutableStateOf(1040.dp)
        val font = mutableStateOf(1f)
        compose.setContent {
            if (visible.value) {
                val widthPx = LocalWindowInfo.current.containerSize.width.toFloat()
                CompositionLocalProvider(LocalDensity provides Density(widthPx / 1120f, font.value)) {
                    MeloraTheme {
                        SongListStateProvider {
                            AudiobooksScreen(
                                modifier = Modifier.requiredWidth(width.value),
                                wideRoot = true,
                                primaryHeader = { onSearch ->
                                    TextButton(onClick = onSearch, modifier = Modifier.height(64.dp)) {
                                        Text("标题栏搜索")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        val search = compose.onNodeWithTag("book-shortcut-search")
        val library = compose.onNodeWithTag("book-shortcut-library")
        val firstRank = compose.onNodeWithTag("book-shortcut-13")
        val lastRank = compose.onNodeWithTag("book-shortcut-1")
        val recent = compose.onNodeWithTag("book-recent")
        val toolbar = compose.onNodeWithText("标题栏搜索")
        compose.awaitStable(search)
        toolbar.assertDoesNotExist()
        val bounds = compose.boundsInSameFrame(recent, firstRank, lastRank, library, search)
        assertEquals(bounds[0].top, bounds[1].top, 1f)
        assertTrue(bounds[2].bottom < bounds[3].top)
        assertEquals(bounds[2].left, bounds[3].left, 1f)
        assertEquals(bounds[3].top, bounds[4].top, 1f)
        assertEquals(bounds[2].right, bounds[4].right, 2f)
        assertEquals(bounds[0].bottom, bounds[4].bottom, 2f)

        search.performClick()
        val back = compose.onNodeWithContentDescription("返回听书")
        compose.awaitStable(back)
        back.performClick()
        compose.awaitStable(search)

        compose.runOnIdle { width.value = 560.dp }
        compose.awaitStable(toolbar)
        search.assertDoesNotExist()
        compose.runOnIdle { width.value = 1040.dp; font.value = 1.8f }
        compose.awaitStable(toolbar)
        search.assertDoesNotExist()
    }

    @Test fun hotRankIsAnIndependentShortcutAndEachShelfOpensItsOwnFullList() {
        show()
        compose.onNodeWithText("作品40").assertDoesNotExist()
        compose.onNodeWithText("热播榜").performClick()
        compose.awaitStable(compose.onNodeWithText("作品40"))
        compose.onNodeWithContentDescription("返回").performClick()
        compose.awaitStable(compose.onNodeWithText("作品1"))
        for ((i, title) in titles.withIndex()) {
            val shelf = hasTestTag("book-shelf-$title")
            val list = compose.onNodeWithTag("book-shelf-list")
            list.performScrollToNode(shelf)
            val header = compose.onNodeWithText(title)
            val before = compose.awaitStable(header)
            val more = compose.onNode(hasAnyAncestor(shelf) and hasText("查看全部"))
            val button = compose.awaitStable(more)
            assertTrue(button.left > before.right)
            compose.onNodeWithText("作品" + (i * 10 + 3)).assertExists()
            val row = compose.onNodeWithTag("book-row-$title")
            val last = "作品" + (i * 10 + 10)
            compose.onNodeWithText(last).assertDoesNotExist()
            row.performScrollToIndex(9)
            compose.awaitStable(compose.onNodeWithText(last))
            more.performClick()
            compose.awaitStable(compose.onNodeWithText("共 10 部"))
            compose.onNodeWithText("作品" + (i * 10 + 1)).assertIsDisplayed()
            compose.onNodeWithTag("book-shelf-list").performScrollToNode(hasText(last))
            compose.awaitStable(compose.onNodeWithText(last))
            compose.onNodeWithContentDescription("返回听书").performClick()
            compose.awaitStable(more)
            compose.onNodeWithText(last).assertIsDisplayed()
            assertEquals(before.top, compose.awaitStable(header).top, 1f)
        }
    }

    @Test fun horizontalSwipesStayInTheirOwnShelfAndCanReturnToTheFirstBook() {
        show()
        val row = compose.onNodeWithTag("book-row-小编推荐")
        val next = compose.onNodeWithText("作品11")
        val before = compose.awaitStable(next)
        val start = compose.awaitStable(compose.onNodeWithText("作品1"))
        val scroll = row.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
        row.performTouchInput { swipeLeft(durationMillis = 660) }
        compose.waitForIdle()
        assertTrue("横滑应展示后续作品", scroll.value() > 0f)
        compose.onNodeWithText("作品1").assertIsNotDisplayed()
        val firstVisible = sections.first().items.map { compose.onNodeWithText(it.name) }.first { it.isDisplayed() }
        assertEquals("停稳后卡片贴齐原来的左边距", start.left, compose.awaitStable(firstVisible).left, 1f)
        assertEquals(before, compose.awaitStable(next))
        row.performTouchInput { swipeRight(durationMillis = 300) }
        assertEquals(start, compose.awaitStable(compose.onNodeWithText("作品1")))
    }

    @Test fun unavailableBookIsReplacedOnHomeAndRemovedFromAllWithoutChangingCache() {
        show()
        val first = compose.onNodeWithText("作品1")
        val before = compose.awaitStable(first)
        runBlocking {
            val failure = runCatching {
                KwBookAvailability.load("home2") { throw KwBookUnavailableException(false) }
            }.exceptionOrNull()
            assertTrue(failure is KwBookUnavailableException)
        }
        compose.awaitStable(compose.onNodeWithText("作品4"))
        compose.onNodeWithText("作品2").assertDoesNotExist()
        assertEquals(before, compose.awaitStable(first))
        compose.onNode(hasText("查看全部") and hasAnyAncestor(hasTestTag("book-shelf-小编推荐"))).performClick()
        compose.awaitStable(compose.onNodeWithText("共 9 部"))
        compose.onNodeWithText("作品2").assertDoesNotExist()
        compose.onNodeWithText("作品3").assertIsDisplayed()
        KwBookAvailability.clear()
        compose.awaitStable(compose.onNodeWithText("共 10 部"))
        compose.onNodeWithText("作品2").assertIsDisplayed()
    }

    @Test fun openingAnAlbumFromAllBooksAndBackingUpRestoresTheShelfThenHome() {
        val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "fixture-home")
            .put("name", "首页测试章节").put("albumId", "home1").put("isBookChapter", true).put("albumName", "作品1"))
        OnlineCache.put(albumKey, KwBookApi.BookChapters(listOf(chapter), false))
        show()
        compose.onNode(hasText("查看全部") and hasAnyAncestor(hasTestTag("book-shelf-小编推荐"))).performClick()
        compose.awaitStable(compose.onNodeWithText("共 10 部"))
        compose.onNodeWithText("作品1").performClick()
        compose.awaitStable(compose.onNodeWithText("首页测试章节"))
        compose.onNodeWithContentDescription("返回").performClick()
        compose.awaitStable(compose.onNodeWithText("共 10 部"))
        compose.onNodeWithContentDescription("返回听书").performClick()
        compose.awaitStable(compose.onNodeWithText("最近收听"))
    }

    @Test fun recentCardAndContinueButtonKeepSeparateActionsAfterResizing() {
        val width = mutableStateOf(288)
        val book = sections.first().items.first()
        val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "fixture-resume")
            .put("name", "作品1 第27集").put("albumName", book.name).put("isBookChapter", true))
        var opened = 0
        var resumed = 0
        compose.setContent {
            if (visible.value) CompositionLocalProvider(LocalDensity provides Density(0.8f)) {
                MeloraTheme {
                    Box(Modifier.requiredWidth(width.value.dp)) {
                        BookBento(book, chapter, { opened++ }, { resumed++ }, {}, {})
                    }
                }
            }
        }
        for (pane in listOf(288, 768, 1040)) {
            compose.runOnIdle { width.value = pane }
            compose.awaitStable(compose.onNodeWithText("第27集"))
            compose.onNodeWithText(book.name).performClick()
            compose.onNodeWithContentDescription("播放").performClick()
        }
        compose.runOnIdle {
            assertEquals(3, opened)
            assertEquals(3, resumed)
        }
    }

    @Test fun resizingChangesThePreviewCountAndKeepsTheRemainingCardsInTheSameRow() {
        val width = mutableStateOf(360)
        val font = mutableStateOf(1f)
        val state = BookShelves(sections)
        compose.setContent {
            if (visible.value) CompositionLocalProvider(LocalDensity provides Density(0.8f, font.value)) {
                MeloraTheme {
                    Box(Modifier.requiredWidth(width.value.dp)) {
                        BookHomePage(state, false, 0, {}, {}, {}) {}
                    }
                }
            }
        }
        for ((pane, scale, count) in listOf(Triple(360, 1f, 3), Triple(800, 1f, 5), Triple(1072, 1f, 7), Triple(360, 1.6f, 2))) {
            compose.runOnIdle { width.value = pane; font.value = scale }
            val first = compose.awaitStable(compose.onNodeWithText("作品1"))
            val last = compose.awaitStable(compose.onNodeWithText("作品$count"))
            assertEquals(first.top, last.top, 1f)
            assertEquals(first.width, last.width, 1f)
            compose.onNodeWithText("作品" + (count + 1)).assertDoesNotExist()
        }
    }

    @Test fun shelfCoversKeepTheirGeometryAndSeparateTitleFromPlayAfterLoading() {
        val firstShelf = sections.first()
        val shortBook = firstShelf.items.first()
        val longBook = OnlinePlaylist(JSONObject(firstShelf.items[1].raw.toString())
            .put("name", "这是一部需要换行的长书名".repeat(6)))
        val loadedSections = listOf(firstShelf.copy(items = listOf(shortBook, longBook) + firstShelf.items.drop(2))) +
            sections.drop(1)
        val response = CompletableDeferred<List<KwBookApi.BookSection>>()
        val shelves = BookShelves(initial = emptyList()) { response.await() }
        val sizes = listOf(360 to 1f, 640 to 1f, 360 to 1.6f, 246 to 1.8f)
        val viewport = mutableStateOf(sizes.first())
        val density = 0.5f
        var opened: OnlinePlaylist? = null
        compose.setContent {
            if (visible.value) {
                val (width, fontScale) = viewport.value
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                    MeloraTheme {
                        Box(Modifier.requiredWidth(width.dp)) {
                            LaunchedEffect(shelves) { shelves.load() }
                            BookHomePage(shelves, false, 0, {}, { opened = it }, {}) {}
                        }
                    }
                }
            }
        }

        val shelf = compose.onNodeWithTag("book-shelf-${firstShelf.title}")
        val pending = sizes.map { size ->
            compose.runOnIdle { viewport.value = size }
            compose.awaitStable(shelf)
        }
        response.complete(loadedSections)
        sizes.forEachIndexed { index, size ->
            compose.runOnIdle { viewport.value = size }
            compose.awaitStable(compose.onNodeWithText(shortBook.name))
            val shelfBounds = compose.boundsInSameFrame(shelf).single()
            assertEquals("$size：推荐栏加载前后位置与高度一致", pending[index], shelfBounds)

            val (shortCover, longCover) = listOf(shortBook, longBook).map { book ->
                val card = hasText(book.name) and hasClickAction()
                val cover = compose.onNodeWithTag("book-cover-${book.id}", useUnmergedTree = true)
                val title = compose.onNodeWithText(book.name, useUnmergedTree = true)
                val play = compose.onNode(hasAnyAncestor(card) and hasContentDescription("播放") and hasClickAction())
                val (cardBounds, coverBounds, titleBounds, playBounds) =
                    compose.boundsInSameFrame(compose.onNode(card), cover, title, play)
                assertEquals(coverBounds, cardBounds)
                assertEquals(coverBounds.width, coverBounds.height, 1f)
                assertTrue("$size：书名应位于封面底部", titleBounds.center.y >= coverBounds.center.y)
                assertTrue(titleBounds.left >= coverBounds.left && titleBounds.right <= coverBounds.right)
                assertTrue(titleBounds.top >= coverBounds.top && titleBounds.bottom <= coverBounds.bottom)
                assertEquals(48f * density, playBounds.width, 1f)
                assertEquals(48f * density, playBounds.height, 1f)
                assertTrue(playBounds.left >= coverBounds.left && playBounds.right <= coverBounds.right)
                assertTrue(playBounds.top >= coverBounds.top && playBounds.bottom <= coverBounds.bottom)
                assertTrue("$size：书名和播放触控区不能相交", !titleBounds.overlaps(playBounds))

                val textLayouts = mutableListOf<TextLayoutResult>()
                title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(textLayouts)) }
                val lines = textLayouts.single().lineCount
                assertTrue("$size：书名最多显示两行", lines in 1..2)
                if (book == longBook && size.second == 1f) assertEquals(2, lines)
                coverBounds
            }
            assertEquals(shortCover.top, longCover.top, 1f)
            assertEquals("$size：长短书名不改变卡片高度", shortCover.height, longCover.height, 1f)
        }
        compose.onNode(hasText(shortBook.name) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(shortBook.id, opened?.id) }
    }

    @Test fun failedOrPartialRefreshPreservesPreviouslyShownBooks() = runBlocking {
        var response = emptyList<KwBookApi.BookSection>()
        val state = BookShelves(sections) { force -> check(force); response }
        state.load(refresh = true)
        assertTrue(state.failed)
        assertEquals(sections.last().items, state.books[titles.last()])
        response = listOf(sections.first().copy(items = sections.first().items.reversed()))
        state.load(refresh = true)
        assertFalse(state.failed)
        assertEquals("作品10", state.books.getValue(titles.first()).first().name)
        assertEquals(sections.last().items, state.books[titles.last()])
    }
}
