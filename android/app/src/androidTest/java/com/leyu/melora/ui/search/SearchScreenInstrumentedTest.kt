package com.leyu.melora.ui.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.LibraryDatabase
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.SourceAlias
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.bindLibraryDatabase
import com.leyu.melora.playback.readLibraryFixture
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.swipeDownFromContent
import com.leyu.melora.ui.common.LocalChromeSystemTopInset
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SearchScreenInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val keyword = "search-fixture-${System.nanoTime()}"
    private val platform = PlatformSource.Kuwo.id
    private val previousPlatform = MeloraSettings.searchPlatform.value
    private val previousCache = mutableMapOf<String, Any?>()
    private val restoration = StateRestorationTester(compose)
    private lateinit var libraryFile: File
    private var libraryBinding: AutoCloseable? = null

    @Before fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking { UserLibrary.enqueueWrite {}.await() }
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "search-library").toFile()
        libraryFile = directory.resolve(LibraryDatabase.NAME)
        libraryBinding = bindLibraryDatabase(libraryFile)
        MeloraSettings.updateSearchPlatform(platform)
        seedIdlePanels(platform)
    }

    @After fun cleanup() {
        OnlineCache.clear("search:songs:$platform:$keyword")
        for ((key, value) in previousCache) {
            if (value == null) OnlineCache.clear(key) else OnlineCache.put(key, value)
        }
        MeloraSettings.updateSearchPlatform(previousPlatform)
        try {
            runBlocking { UserLibrary.enqueueWrite {}.await() }
            libraryBinding?.close()
        } finally {
            if (::libraryFile.isInitialized) libraryFile.parentFile?.deleteRecursively()
        }
    }

    @Test fun sameKeywordUsesTheActiveCategoryAndPlaylistPlatformForSuggestions() {
        val tencent = PlatformSource.Tencent.id
        seedIdlePanels(tencent)
        MeloraSettings.updateSearchPlatform(tencent)
        val song = "企鹅歌曲联想 - 演唱者"
        val tencentPlaylist = "企鹅歌单联想"
        val kuwoPlaylist = "酷我歌单联想"
        val book = "酷我听书联想"
        putFixture("search:tips:$tencent:$keyword", listOf(song))
        cachePlaylistSearch(tencent, keyword, tencentPlaylist)
        cachePlaylistSearch(platform, keyword, kuwoPlaylist)
        cacheBookSearch(keyword, book)

        showSearch()
        val field = compose.onNode(hasSetTextAction())
        field.performClick().performTextReplacement(keyword)
        compose.awaitStable(compose.onNodeWithText(song))

        compose.onNodeWithText(SearchCategory.Playlist.label).performClick()
        compose.awaitStable(compose.onNodeWithText(tencentPlaylist))
        compose.onNodeWithText(song).assertDoesNotExist()

        compose.onNodeWithText(SearchCategory.Audiobook.label).performClick()
        compose.awaitStable(compose.onNodeWithText(book))
        compose.onNodeWithText(tencentPlaylist).assertDoesNotExist()
        compose.onNodeWithContentDescription("选择平台").assertDoesNotExist()
        field.assertTextContains(keyword)

        compose.onNodeWithText(SearchCategory.Playlist.label).performClick()
        compose.awaitStable(compose.onNodeWithText(tencentPlaylist))
        compose.onNodeWithContentDescription("选择平台").performClick()
        val kuwoLabel = SourceAlias.displayMusic(platform, PlatformSource.Kuwo.label)
        compose.onNode(hasAnyAncestor(isPopup()) and hasText(kuwoLabel) and hasClickAction()).performClick()
        compose.awaitStable(compose.onNodeWithText(kuwoPlaylist))
        compose.onNodeWithText(tencentPlaylist).assertDoesNotExist()
        compose.onNodeWithText(book).assertDoesNotExist()
    }

    @Test fun delayedSongSuggestionsCannotReplaceSuggestionsAfterEditingAndSwitchingCategory() {
        val oldKey = "search:tips:$platform:$keyword"
        val newKeyword = "$keyword-new"
        val delayedSong = "迟到的歌曲联想 - 演唱者"
        val newSong = "新输入的歌曲联想 - 演唱者"
        val newBook = "新输入的有声专辑"
        putFixture("search:tips:$platform:$newKeyword", listOf(newSong))
        cacheBookSearch(newKeyword, newBook)
        val release = CompletableDeferred<Unit>()
        val oldRequest = CoroutineScope(Dispatchers.Default).async {
            OnlineCache.refresh<List<String>>(oldKey, -1) {
                release.await()
                listOf(delayedSong)
            }
        }
        try {
            compose.waitUntil(5_000) { OnlineCache.pendingRefresh<List<String>>(oldKey) != null }
            showSearch()
            val field = compose.onNode(hasSetTextAction())
            field.performClick().performTextReplacement(keyword)
            compose.mainClock.advanceTimeBy(500)

            field.performTextReplacement(newKeyword)
            compose.awaitStable(compose.onNodeWithText(newSong))
            compose.onNodeWithText(SearchCategory.Audiobook.label).performClick()
            compose.awaitStable(compose.onNodeWithText(newBook))
            release.complete(Unit)
            runBlocking { withTimeout(5_000) { oldRequest.await() } }

            compose.onNodeWithText(newBook).assertIsDisplayed()
            compose.onNodeWithText(delayedSong).assertDoesNotExist()
            compose.onNodeWithText(newSong).assertDoesNotExist()
            field.assertTextContains(newKeyword)
        } finally {
            release.complete(Unit)
            runBlocking { withTimeout(5_000) { oldRequest.await() } }
            OnlineCache.clear(oldKey)
        }
    }

    @Test fun tappingPlaylistSuggestionSubmitsItsNameInsidePlaylistSearch() {
        val name = "用于提交的歌单联想-$keyword"
        val result = "提交后返回的歌单"
        cachePlaylistSearch(platform, keyword, name)
        cachePlaylistSearch(platform, name, result)
        showSearch(SearchCategory.Playlist)
        val field = compose.onNode(hasSetTextAction())
        field.performClick().performTextReplacement(keyword)

        val suggestion = compose.onNodeWithText(name)
        compose.awaitStable(suggestion)
        suggestion.performClick()
        compose.awaitStable(compose.onNodeWithText(result))
        field.assertTextContains(name)
        compose.waitUntil(5_000) { UserLibrary.searchHistory.value.firstOrNull() == name }
        compose.runOnIdle { assertEquals(name, UserLibrary.searchHistory.value.firstOrNull()) }
        assertEquals(name, readLibraryFixture(libraryFile).getJSONArray("searchHistory").getString(0))
    }

    @Test fun emptyPlaylistSuggestionsStillAllowKeyboardSearch() {
        val song = "只在歌曲页出现的联想"
        putFixture("search:tips:$platform:$keyword", listOf(song))
        cachePlaylistSearch(platform, keyword)
        showSearch(SearchCategory.Playlist)
        val field = compose.onNode(hasSetTextAction())
        field.performClick().performTextReplacement(keyword)
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(song).assertDoesNotExist()

        field.performImeAction()
        compose.awaitStable(compose.onNodeWithText("没有找到「$keyword」相关歌单"))
        field.assertTextContains(keyword)
    }

    @Test fun phoneLandscapeSearchKeepsInputInTheHeaderWithLessHeight() {
        val viewport = mutableStateOf(IntSize(740, 390))
        val availableHeight = mutableStateOf<Int?>(null)
        val fontScale = mutableStateOf(1f)
        val viewportDensity = 0.45f
        val statusBarHeight = 24.dp
        val suggestions = (1..8).map { "横屏搜索联想 $it" }
        val result = "横屏联想提交后的结果"
        putFixture("search:tips:$platform:$keyword", suggestions)
        cachePage(1, result, query = suggestions.last(), allPages = 1)

        compose.setContent {
            val hostWindow = LocalWindowInfo.current
            val density = Density(viewportDensity, fontScale.value)
            val size = viewport.value
            val window = object : WindowInfo by hostWindow {
                override val containerSize = with(density) {
                    IntSize(size.width.dp.roundToPx(), size.height.dp.roundToPx())
                }
            }
            // 状态栏也按模拟窗口的密度布局，避免宿主的物理像素挤压键盘上方的标题栏。
            CompositionLocalProvider(
                LocalDensity provides density,
                LocalWindowInfo provides window,
                LocalChromeSystemTopInset provides statusBarHeight,
            ) {
                InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                    MeloraTheme {
                        SongListStateProvider {
                            Box(Modifier.size(size.width.dp, (availableHeight.value ?: size.height).dp)) {
                                SearchScreen(SearchCategory.Song, {}, { Box(Modifier.size(48.dp)) })
                            }
                        }
                    }
                }
            }
        }

        val field = compose.onNode(hasSetTextAction())
        val title = compose.onNode(hasText("搜索") and hasClickAction())
        val tab = compose.onNodeWithText(SearchCategory.Audiobook.label)
        val tabBounds = compose.awaitStable(tab)
        val fieldBounds = compose.awaitStable(field)
        val label = compose.onNodeWithText(SearchCategory.Audiobook.label, useUnmergedTree = true)
        val titleBounds = compose.awaitStable(title)
        assertEquals(statusBarHeight.value * viewportDensity, titleBounds.top, 1f)
        assertEquals(48f * viewportDensity, titleBounds.height, 1f)
        assertEquals(label.fetchSemanticsNode().boundsInRoot.center.y, fieldBounds.center.y, 1.5f)
        assertEquals(tabBounds.center.y, fieldBounds.center.y, 1.5f)
        assertTrue(tabBounds.right < fieldBounds.left)

        // 横屏继续变宽时，搜索框整体靠右，分类和输入宽度不变。
        compose.runOnIdle { viewport.value = IntSize(850, 390) }
        val wideField = compose.awaitStable(field)
        assertEquals(fieldBounds.width, wideField.width, 1f)
        assertEquals(110f * viewportDensity, wideField.right - fieldBounds.right, 1f)
        assertEquals(tabBounds, compose.awaitStable(tab))

        field.performClick().performTextReplacement(keyword)
        compose.awaitStable(compose.onNodeWithText(suggestions.first()))
        val fieldWithQuery = compose.awaitStable(field)
        // 模拟键盘使内容高度缩小，窗口宽高及当前输入会话保持原状。
        compose.runOnIdle { availableHeight.value = 180 }
        assertEquals(fieldWithQuery, compose.awaitStable(field))
        assertEquals(tabBounds, compose.awaitStable(tab))
        field.assertIsFocused()
        compose.onNodeWithText(suggestions.last()).performScrollTo().assertIsDisplayed().performClick()
        field.assertTextContains(suggestions.last())

        compose.runOnIdle { availableHeight.value = null }
        compose.awaitStable(compose.onNodeWithText(result))
        compose.runOnIdle {
            viewport.value = IntSize(740, 390)
            fontScale.value = 2f
        }
        assertTrue(compose.awaitStable(field).top > compose.awaitStable(tab).bottom)

        compose.runOnIdle {
            fontScale.value = 1f
            viewport.value = IntSize(520, 340)
        }
        assertTrue(compose.awaitStable(field).top > compose.awaitStable(tab).bottom)
        compose.runOnIdle { viewport.value = IntSize(390, 740) }
        assertEquals(56f * viewportDensity, compose.awaitStable(title).height, 1f)
        assertTrue(compose.awaitStable(field).top > compose.awaitStable(tab).bottom)
    }

    @Test fun tabletSearchReflowsIdleSectionsAndKeepsResultsFullWidth() {
        val history = listOf("搜索记录")
        val recommendation = "平板推荐歌曲"
        val result = "平板搜索结果"
        val landscape = IntSize(1060, 760)
        val viewport = mutableStateOf(landscape)
        UserLibrary.searchHistory.value = history
        putFixture(
            searchRecommendationKey(SearchCategory.Song, platform, searchIntentKey(history)),
            songPage(1, listOf(recommendation), query = "tablet-recommendation", allPages = 1).list,
        )
        cachePage(1, result, allPages = 1)

        compose.setContent {
            val hostWindow = LocalWindowInfo.current
            val density = Density(0.45f)
            val size = viewport.value
            val window = object : WindowInfo by hostWindow {
                override val containerSize = with(density) {
                    IntSize(size.width.dp.roundToPx(), size.height.dp.roundToPx())
                }
            }
            CompositionLocalProvider(
                LocalDensity provides density,
                LocalWindowInfo provides window,
                LocalChromeSystemTopInset provides 24.dp,
            ) {
                MeloraTheme {
                    SongListStateProvider {
                        Box(Modifier.size(size.width.dp, size.height.dp)) {
                            SearchScreen(SearchCategory.Song, {}, {})
                        }
                    }
                }
            }
        }

        val historyHeader = compose.onNodeWithText("搜索历史")
        val recommendedHeader = compose.onNodeWithText("猜你喜欢")
        val hotWord = compose.onNodeWithText(keyword)
        val historyWide = compose.awaitStable(historyHeader)
        val recommendWide = compose.awaitStable(recommendedHeader)
        assertTrue(recommendWide.left > historyWide.right)
        assertEquals(historyWide.center.y, recommendWide.center.y, 2f)

        compose.runOnIdle { viewport.value = IntSize(800, 1120) }
        val historyTall = compose.awaitStable(historyHeader)
        val recommendTall = compose.awaitStable(recommendedHeader)
        assertEquals(historyTall.left, recommendTall.left, 2f)
        assertTrue(recommendTall.top > compose.awaitStable(hotWord).bottom)

        compose.runOnIdle { viewport.value = landscape }
        compose.awaitStable(hotWord)
        hotWord.performClick()
        val firstResult = compose.onNode(hasText(result) and hasClickAction())
        val bounds = compose.awaitStable(firstResult)
        assertTrue(bounds.left < recommendWide.left)
        assertTrue(bounds.width > landscape.width * 0.45f * 0.8f)
        recommendedHeader.assertDoesNotExist()
    }

    @Test fun failedNextPageKeepsRowsAndRetryAppendsTheSamePage() = verifyFailedNextPageRetry(bySwipe = false)

    @Test fun failedNextPageKeepsRowsAndSwipeAppendsTheSamePage() = verifyFailedNextPageRetry(bySwipe = true)

    private fun verifyFailedNextPageRetry(bySwipe: Boolean) {
        val titles = (1..30).map { "已加载的歌曲 $it" }
        cachePage(1, *titles.toTypedArray())
        val release = CompletableDeferred<Unit>()
        val failedPage = holdNextPage {
            release.await()
            throw IOException("测试分页网络中断")
        }
        try {
            openSearch()
            compose.awaitStable(compose.onNodeWithText(titles.first()))
            swipeUntilVisible("正在加载…")
            compose.runOnIdle { release.complete(Unit) }

            val retry = compose.onNodeWithText("加载失败，点击重试")
            compose.awaitStable(retry)
            compose.onNodeWithText(titles.last()).assertIsDisplayed()
            cachePage(2, "恢复加载的歌曲")
            if (bySwipe) resultsList().performTouchInput { swipeUp(durationMillis = 220) }
            else retry.performClick()
            swipeUntilVisible("恢复加载的歌曲")
            resultsList().performScrollToIndex(0)
            compose.onNodeWithText(titles.first()).assertIsDisplayed()
            compose.onNodeWithText("加载失败，点击重试").assertDoesNotExist()
        } finally {
            release.complete(Unit)
            runBlocking { withTimeout(5_000) { failedPage.await() } }
        }
    }

    @Test fun swipingUpRetriesTheBrokenPageAfterAFilteredFirstPage() {
        cachePage(1)
        val release = CompletableDeferred<Unit>()
        val failedPage = holdNextPage {
            release.await()
            throw IOException("测试分页网络中断")
        }
        try {
            openSearch()
            compose.awaitStable(compose.onNodeWithText("正在加载…"))
            compose.runOnIdle { release.complete(Unit) }

            val retry = compose.onNode(hasText("加载失败，点击重试") and hasClickAction())
            compose.awaitStable(retry)
            cachePage(2, "第二页恢复后的歌曲")
            compose.mainClock.advanceTimeBy(1_000)
            retry.assertIsDisplayed()

            compose.swipeDownFromContent(resultsList(), retry, durationMillis = 250)
            retry.assertIsDisplayed()
            resultsList().performTouchInput { swipeUp(durationMillis = 250) }
            compose.awaitStable(compose.onNodeWithText("第二页恢复后的歌曲"))
            retry.assertDoesNotExist()
            resultsList().performTouchInput { swipeUp() }
            compose.onNodeWithText("正在加载…").assertDoesNotExist()
        } finally {
            release.complete(Unit)
            runBlocking { withTimeout(5_000) { failedPage.await() } }
        }
    }

    @Test fun filteredFirstPageAutomaticallyContinuesAfterRecreation() {
        cachePage(1)
        cachePage(2, "下一页匹配歌曲")
        openSearch()
        compose.awaitStable(compose.onNodeWithText("下一页匹配歌曲"))

        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction()).assertTextContains(keyword)
        compose.awaitStable(compose.onNodeWithText("下一页匹配歌曲"))
    }

    @Test fun clearingTheFieldReturnsToIdleAndForgetsSubmittedResultsOnRestore() {
        cachePage(1, "清空前的歌曲", allPages = 1)
        restoration.setContent {
            MeloraTheme {
                SongListStateProvider {
                    SearchScreen(SearchCategory.Song, {}, {}, initialQuery = keyword)
                }
            }
        }
        val result = compose.onNodeWithText("清空前的歌曲")
        compose.awaitStable(result)
        compose.onNode(hasSetTextAction()).performTextReplacement("")
        compose.awaitStable(compose.onNodeWithText(keyword))
        result.assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(compose.onNodeWithText(keyword))
        result.assertDoesNotExist()
    }

    @Test fun clickingTheEmptySongFooterContinuesAfterAFilteredPage() {
        cachePage(1, allPages = 3)
        cachePage(2, allPages = 3)
        cachePage(3, "第三页匹配歌曲", allPages = 3)
        openSearch()
        val more = compose.onNode(hasText("当前页暂无匹配内容，点击继续查找") and hasClickAction())
        compose.awaitStable(more)
        more.performClick()
        compose.awaitStable(compose.onNodeWithText("第三页匹配歌曲"))
        more.assertDoesNotExist()
    }

    @Test fun swipingPastConsecutiveFilteredPagesFindsTheNextMatch() {
        cachePage(1, allPages = 3)
        cachePage(2, allPages = 3)
        cachePage(3, "第三页匹配歌曲", allPages = 3)
        openSearch()
        compose.awaitStable(compose.onNodeWithText("当前页暂无匹配内容，点击继续查找"))
        compose.onNodeWithText("第三页匹配歌曲").assertDoesNotExist()
        resultsList().performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("第三页匹配歌曲"))
    }

    @Test fun newKeywordCancelsThePreviousShortResultsPage() {
        val newKeyword = "$keyword-new"
        cachePage(1, "旧关键词结果")
        cachePage(1, "新关键词结果", query = newKeyword, allPages = 1)
        val release = CompletableDeferred<Unit>()
        val oldPage = holdNextPage {
            release.await()
            songPage(2, listOf("旧关键词的迟到结果"))
        }
        try {
            openSearch()
            compose.awaitStable(compose.onNodeWithText("正在加载…"))
            compose.onNodeWithText("旧关键词结果").assertIsDisplayed()

            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement(newKeyword)
            search.performImeAction()
            compose.awaitStable(compose.onNodeWithText("新关键词结果"))
            release.complete(Unit)
            runBlocking { withTimeout(5_000) { oldPage.await().getOrThrow() } }

            compose.onNodeWithText("新关键词结果").assertIsDisplayed()
            compose.onNodeWithText("旧关键词的迟到结果").assertDoesNotExist()
            compose.onNodeWithText("正在加载…").assertDoesNotExist()
        } finally {
            release.complete(Unit)
            runBlocking { withTimeout(5_000) { oldPage.await() } }
        }
    }

    @Test fun playlistGridLoadsOnScrollAndStopsAtTheLastPage() {
        val pages = showPlaylists(1..24)
        compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
        resultsList().performTouchInput { swipeUp(endY = centerY, durationMillis = 650) }
        compose.runOnIdle { assertEquals(emptyList<Int>(), pages.requests) }

        swipeUntilVisible("正在加载…")
        repeat(2) { resultsList().performTouchInput { swipeUp(durationMillis = 160) } }
        compose.onNodeWithText("测试歌单 24").assertIsDisplayed()
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(2), pages.requests)
            pages.complete(SearchResults(2, playlists = (25..28).map(::playlist), hasMore = false))
        }

        swipeUntilVisible("测试歌单 28")
        resultsList().performTouchInput { swipeUp() }
        compose.onNodeWithText("测试歌单 28").assertIsDisplayed()
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(2), pages.requests)
            assertFalse(pages.list.canScrollForward)
        }
    }

    @Test fun shortPlaylistGridWaitsForASwipeAfterADuplicatePage() {
        val pages = showPlaylists(1..1)
        val loading = compose.onNodeWithText("正在加载…")
        val first = compose.onNodeWithText("测试歌单 1")
        compose.awaitStable(loading)
        compose.runOnIdle {
            assertEquals(listOf(2), pages.requests)
            pages.complete(SearchResults(2, playlists = listOf(playlist(1)), hasMore = true))
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onAllNodesWithText("测试歌单 1").assertCountEquals(1)
        loading.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(2), pages.requests) }

        resultsList().performTouchInput { swipeUp() }
        compose.awaitStable(loading)
        compose.runOnIdle {
            assertEquals(listOf(2, 3), pages.requests)
            pages.complete(SearchResults(3, playlists = listOf(playlist(2)), hasMore = false))
        }
        compose.awaitStable(compose.onNodeWithText("测试歌单 2"))
        first.assertIsDisplayed()
        resultsList().performTouchInput { swipeUp() }
        loading.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(2, 3), pages.requests) }
    }

    @Test fun emptyPlaylistPageFillsOnceAndThenAllowsExplicitContinuation() {
        val pages = showPlaylists(IntRange.EMPTY)
        val loading = compose.onNodeWithText("正在加载…")
        compose.awaitStable(loading)
        compose.runOnIdle {
            assertEquals(listOf(2), pages.requests)
            pages.complete(SearchResults(page = 2, hasMore = true))
        }

        val continueSearch = compose.onNode(hasText("当前页暂无可显示的歌单，点击继续查找") and hasClickAction())
        compose.awaitStable(continueSearch)
        compose.mainClock.advanceTimeBy(1_500)
        compose.runOnIdle { assertEquals(listOf(2), pages.requests) }

        continueSearch.performClick()
        compose.awaitStable(loading)
        compose.runOnIdle {
            assertEquals(listOf(2, 3), pages.requests)
            pages.complete(SearchResults(page = 3, playlists = listOf(playlist(41)), hasMore = false))
        }
        compose.awaitStable(compose.onNodeWithText("测试歌单 41"))
        continueSearch.assertDoesNotExist()
        loading.assertDoesNotExist()
    }

    @Test fun shortPlaylistGridAllowsKeyboardContinuationAfterAFilteredPage() {
        val pages = showPlaylists(1..1)
        val loading = compose.onNodeWithText("正在加载…")
        compose.awaitStable(loading)
        compose.runOnIdle {
            assertEquals(listOf(2), pages.requests)
            pages.complete(SearchResults(page = 2, hasMore = true))
        }
        val more = compose.onNode(hasText("继续查找") and hasClickAction())
        compose.awaitStable(more)
        compose.mainClock.advanceTimeBy(1_500)
        compose.runOnIdle {
            assertEquals(listOf(2), pages.requests)
            assertFalse(pages.list.canScrollBackward)
            assertFalse(pages.list.canScrollForward)
        }

        val host = (more.fetchSemanticsNode().root as ViewRootForTest).view
        val wasInTouchMode = compose.runOnUiThread { host.isInTouchMode }
        try {
            compose.runOnUiThread { host.requestFocusFromTouch() }
            compose.waitUntil(5_000) { compose.runOnUiThread { !host.isInTouchMode } }
            more.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            more.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
            compose.awaitStable(loading)
            compose.onNodeWithText("测试歌单 1").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(listOf(2, 3), pages.requests)
                pages.complete(SearchResults(page = 3, playlists = listOf(playlist(2)), hasMore = false))
            }
            compose.awaitStable(compose.onNodeWithText("测试歌单 2"))
            more.assertDoesNotExist()
            loading.assertDoesNotExist()
        } finally {
            if (wasInTouchMode) InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        }
    }

    private fun showPlaylists(firstPage: IntRange): PlaylistPages {
        val pages = PlaylistPages(firstPage.map(::playlist))
        compose.setContent {
            MeloraTheme {
                SongListStateProvider {
                    Box(Modifier.size(350.dp, 440.dp)) {
                        SearchResultsContent(
                            listState = pages.list,
                            category = SearchCategory.Playlist,
                            submitted = keyword,
                            selectedPlatform = PlatformSource.Kuwo,
                            results = pages.results.value,
                            loading = pages.loading.value,
                            error = null,
                            favoriteUids = emptySet(),
                            onLoadPage = pages::requestNext,
                            onOpenPlaylist = {},
                            onMoreSong = {},
                            onPlaySong = {},
                        )
                    }
                }
            }
        }
        return pages
    }

    private class PlaylistPages(firstPage: List<OnlinePlaylist>) {
        val results = mutableStateOf(SearchResults(1, playlists = firstPage, hasMore = true))
        val loading = mutableStateOf(false)
        val list = LazyListState()
        val requests = mutableListOf<Int>()

        fun requestNext() {
            requests += results.value.page + 1
            loading.value = true
        }

        fun complete(page: SearchResults) {
            results.value = results.value.withPage(page)
            loading.value = false
        }
    }

    private fun openSearch() {
        showSearch()
        compose.awaitStable(compose.onNodeWithText(keyword))
        compose.onNodeWithText(keyword).performClick()
    }

    private fun showSearch(initialCategory: SearchCategory = SearchCategory.Song) {
        val category = mutableStateOf(initialCategory)
        restoration.setContent {
            MeloraTheme {
                SongListStateProvider {
                    SearchScreen(category.value, { category.value = it }, {})
                }
            }
        }
    }

    private fun seedIdlePanels(source: String) {
        val intent = searchIntentKey(UserLibrary.searchHistory.value)
        putFixture(searchHotKey(SearchCategory.Song, source), listOf(keyword))
        putFixture(searchHotKey(SearchCategory.Audiobook, PlatformSource.Kuwo.id), emptyList<String>())
        putFixture(searchHotPlaylistKey(source), emptyList<OnlinePlaylist>())
        putFixture(searchRecommendationKey(SearchCategory.Song, source, intent), emptyList<OnlineSong>())
        putFixture(searchRecommendationKey(SearchCategory.Playlist, source, intent), emptyList<OnlinePlaylist>())
        putFixture(SEARCH_BOOK_RECOMMENDATION_KEY, emptyList<OnlinePlaylist>())
    }

    private fun putFixture(key: String, value: Any) {
        if (!previousCache.containsKey(key)) previousCache[key] = OnlineCache.peek<Any>(key)
        OnlineCache.put(key, value)
    }

    private fun cachePlaylistSearch(source: String, query: String, vararg names: String) {
        val items = names.mapIndexed { index, name -> collection(source, "suggestion-$index", name) }
        putFixture("search:playlists:$source:$query:1", PlaylistPage(items, items.size, page = 1))
    }

    private fun cacheBookSearch(query: String, title: String) {
        val item = collection(platform, "book_album_suggestion", title)
        putFixture("search:books:$platform:$query:1", KwBookApi.BookPage(listOf(item), hasMore = false))
    }

    private fun collection(source: String, id: String, name: String): OnlinePlaylist {
        return OnlinePlaylist(JSONObject().put("source", source).put("id", id).put("name", name))
    }

    private fun resultsList() = compose.onNode(hasScrollToIndexAction())

    private fun swipeUntilVisible(text: String) {
        val row = compose.onNodeWithText(text)
        val list = resultsList()
        repeat(16) {
            if (row.isDisplayed()) return
            list.performTouchInput { swipeUp(durationMillis = 220) }
        }
        row.assertIsDisplayed()
    }

    private fun holdNextPage(load: suspend () -> SongPage) =
        CoroutineScope(Dispatchers.Default).async {
            runCatching { OnlineCache.refresh(songSearchCacheKey(platform, keyword, 2), -1, load = load) }
        }.also {
            compose.waitUntil(5_000) {
                OnlineCache.pendingRefresh<SongPage>(songSearchCacheKey(platform, keyword, 2)) != null
            }
        }

    private fun cachePage(number: Int, vararg titles: String, query: String = keyword, allPages: Int = 2) {
        OnlineCache.put(songSearchCacheKey(platform, query, number), songPage(number, titles.toList(), query, allPages))
    }

    private fun songPage(number: Int, titles: List<String>, query: String = keyword, allPages: Int = 2): SongPage {
        val songs = titles.mapIndexed { index, title ->
            OnlineSong(JSONObject().put("source", platform).put("songmid", "$query-$number-$index").put("name", title))
        }
        return SongPage(songs, total = 0, page = number, allPage = allPages, rawCount = songs.size.coerceAtLeast(1))
    }

    private fun playlist(index: Int) = collection(platform, index.toString(), "测试歌单 $index")
}
