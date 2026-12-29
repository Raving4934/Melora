package com.leyu.melora.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import java.io.File
import java.nio.file.Files
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import kotlinx.coroutines.flow.MutableStateFlow
import com.leyu.melora.playback.BookAlbumRef
import com.leyu.melora.playback.BookListeningProgress
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.bookCatalogPageCacheKey
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookCatalogNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val id = "catalog-${System.nanoTime()}"
    private val requests = CopyOnWriteArrayList<Int>()
    private val testContext = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)

    @After fun cleanup() {
        OnlineCache.clear("playlistDetail.book.book_album_$id")
        runBlocking { OnlineCache.clearDisk(testContext) }
        testContext.root.deleteRecursively()
    }

    private fun show(
        total: Int = 1500,
        viewport: @Composable (@Composable () -> Unit) -> Unit = { content ->
            Box(Modifier.widthIn(max = 440.dp).fillMaxSize()) { content() }
        },
        standalone: Boolean = false,
        waitForPicker: Boolean = true,
        restoration: StateRestorationTester? = null,
        load: suspend (Int) -> KwBookApi.BookChapters = ::page,
    ) {
        val album = OnlinePlaylist(JSONObject().put("source", "kw").put("id", "book_album_$id")
            .put("name", "目录测试专辑").put("total", total).put("img", "file:///catalog-fixture.jpg"))
        val content: @Composable () -> Unit = {
            CompositionLocalProvider(LocalContext provides testContext) {
                viewport {
                    MeloraTheme {
                        SongListStateProvider {
                            PlaylistDetailContent(
                                album, {}, modifier = Modifier.testTag("catalog-fixture"),
                                loadBookPage = { _, number -> requests += number; load(number) },
                                standalone = standalone,
                            )
                        }
                    }
                }
            }
        }
        if (restoration == null) compose.setContent(content) else restoration.setContent(content)
        compose.waitUntil(5_000) { requests.contains(1) }
        if (waitForPicker) compose.awaitStable(compose.onNodeWithTag("book-chapter-picker-trigger"))
    }

    @Composable
    private fun TabletViewport(content: @Composable () -> Unit, fontScale: Float = 1.65f) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = minOf(1f, constraints.maxWidth / 960f, constraints.maxHeight / 600f).coerceAtLeast(0.1f)
            CompositionLocalProvider(LocalDensity provides Density(scale, fontScale = fontScale)) {
                Box(Modifier.requiredSize(960.dp, 600.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    content()
                }
            }
        }
    }

    private fun queryField(): SemanticsNodeInteraction {
        // 骨架入口沿用真实按钮的标签和尺寸，目录加载完毕后才可点击。
        val picker = compose.onNode(hasTestTag("book-chapter-picker-trigger") and isEnabled())
        compose.awaitStable(picker)
        picker.performClick()
        val drawer = compose.onNodeWithTag("book-chapter-picker")
        compose.awaitStable(drawer)
        val field = compose.onNodeWithTag("book-chapter-query")
        compose.awaitStable(field)
        return field
    }

    private fun jump(query: String) {
        val field = queryField()
        field.performTextReplacement(query)
        field.performImeAction()
    }

    private fun jump(ordinal: Int) = jump(ordinal.toString())

    private fun awaitFullCatalogMatch() {
        // 先等整本目录逐页扫描到末页，再独立验证最后一页处理完成后的界面。
        compose.waitUntil(10_000) { requests.contains(15) }
        compose.awaitStable(compose.onNode(hasTestTag("book-chapter-search-status") and hasText("找到 1 条")))
    }

    private fun awaitChapter(ordinal: Int) {
        val chapter = compose.onNodeWithText("目录第${ordinal}集")
        compose.awaitStable(chapter)
        chapter.assertIsDisplayed()
    }

    @Test fun missingBookOffersOtherVersionsAndKeepsTheOriginalDetailOnReturn() {
        val failure = KwBookUnavailableException(restricted = false)
        val playing = PlaybackController.state.value.current?.uid
        val albumRef = BookAlbumRef("kw", id)
        val directoryCacheKey = albumRef.detailCacheKey
        val page1Key = BookChapterCache.key(albumRef, 1)
        val searchCacheKey = "search:books:kw:目录测试专辑:1"
        val previousSearch = OnlineCache.peek<KwBookApi.BookPage>(searchCacheKey)
        val alternative = OnlinePlaylist(JSONObject().put("source", "kw")
            .put("id", "book_album_alternative-$id").put("kind", "book").put("name", "另一位主播的版本"))
        val original = OnlinePlaylist(JSONObject().put("source", "kw")
            .put("id", "kw:book_album_$id").put("kind", "book").put("name", "已失效的原版"))
        runBlocking {
            val token = checkNotNull(OnlineCache.capturePageSnapshot(page1Key))
            assertTrue(OnlineCache.persist(
                testContext, page1Key, page(1), token,
                System.currentTimeMillis() - 2 * 60 * 60 * 1_000L,
                BookChapterCache.codec(albumRef, 1),
            ))
        }
        OnlineCache.clear(directoryCacheKey)
        OnlineCache.put(searchCacheKey, KwBookApi.BookPage(listOf(original, alternative), hasMore = false))
        try {
            show(waitForPicker = false) { throw failure }
            val search = compose.onNodeWithText("搜索其他版本")
            compose.awaitStable(search)
            compose.onNodeWithText(checkNotNull(failure.message)).assertIsDisplayed()
            compose.onNodeWithText("目录第1集").assertDoesNotExist()
            compose.onNodeWithText(testContext.getString(R.string.catalog_retry)).assertDoesNotExist()
            compose.onNodeWithText(alternative.name).assertDoesNotExist()

            search.performClick()
            compose.awaitStable(compose.onNodeWithText(alternative.name))
            compose.onNodeWithText(original.name).assertDoesNotExist()
            compose.onNodeWithContentDescription("返回原专辑").performClick()

            compose.awaitStable(search)
            assertEquals(listOf(1), requests.toList())
            assertEquals(playing, PlaybackController.state.value.current?.uid)
        } finally {
            OnlineCache.clear(directoryCacheKey)
            if (previousSearch == null) OnlineCache.clear(searchCacheKey)
            else OnlineCache.put(searchCacheKey, previousSearch)
        }
    }

    @Test fun restrictedBookKeepsSearchActionReachableInTabletDetail() {
        val failure = KwBookUnavailableException(restricted = true)
        show(viewport = { TabletViewport(it) }, standalone = true, waitForPicker = false) { throw failure }
        compose.awaitStable(compose.onNodeWithTag("playlist-wide-detail"))
        val list = compose.onNodeWithTag("collection-song-list")
        list.performScrollToNode(hasText("搜索其他版本"))
        compose.onNodeWithText(checkNotNull(failure.message)).assertIsDisplayed()
        compose.onNodeWithText("搜索其他版本").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText(testContext.getString(R.string.catalog_retry)).assertDoesNotExist()
    }

    @Test fun transientBookFailureCanBeRetriedWithoutSuggestingOtherVersions() {
        var attempts = 0
        show(waitForPicker = false) { number ->
            if (attempts++ == 0) error("目录暂时连不上")
            page(number)
        }
        val retry = compose.onNodeWithText(testContext.getString(R.string.catalog_retry))
        compose.awaitStable(retry)
        compose.onNodeWithText("搜索其他版本").assertDoesNotExist()
        retry.performClick()
        awaitChapter(1)
        assertEquals(listOf(1, 1), requests.toList())
    }

    @Test fun jumpingToThousandFetchesOnlyTargetPageAndDoesNotAutoAdvanceAtPageEnd() {
        val playing = PlaybackController.state.value.current?.uid
        show()
        jump(1000)
        awaitChapter(1000)
        compose.awaitStable(compose.onNodeWithText("目录第1000集"))
        if (Build.VERSION.SDK_INT >= 28) {
            val bitmap = compose.onNodeWithTag("catalog-fixture").captureToImage().asAndroidBitmap()
            File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "book-catalog-1000.png")
                .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        assertEquals(listOf(1, 10), requests.toList())
        assertEquals(playing, PlaybackController.state.value.current?.uid)
        compose.onNodeWithText("目录 901–1000").assertExists()
    }

    @Test fun explicitChapterMarkerLocatesEpisodeWithoutPlaying() {
        val playing = PlaybackController.state.value.current?.uid
        show()
        jump("第1000章")
        awaitChapter(1000)

        assertEquals(listOf(1, 10), requests.toList())
        assertEquals(playing, PlaybackController.state.value.current?.uid)
    }

    @Test fun incompleteChapterLookupRetainsTheDirectoryAndCanRetry() {
        var recovered = false
        PlaybackController.consumeMessage()
        try {
            show { number ->
                if (number == 2 && !recovered) KwBookApi.BookChapters(emptyList(), false, page = number)
                else page(number)
            }
            jump(101)
            compose.waitUntil(5_000) { PlaybackController.state.value.message == "目录读取不完整，请重试" }
            compose.onNodeWithText("目录 1–100").assertExists()
            assertEquals(listOf(1, 2), requests.toList())
            compose.runOnIdle { recovered = true }
            val field = queryField()
            field.assertTextContains("101")
            compose.onNodeWithTag("book-chapter-search-status").assertTextEquals("目录读取不完整，请重试")
            compose.onNodeWithText("重试定位").performClick()
            awaitChapter(101)
            compose.onNodeWithText("目录 101–200").assertExists()
            assertEquals(listOf(1, 2, 2), requests.toList())
        } finally {
            PlaybackController.consumeMessage()
        }
    }

    @Test fun locatingAChapterHighlightsOnlyItsRowAndClearsAfterFadeOrPageChange() {
        val playing = PlaybackController.state.value.current?.uid
        val library = UserLibrary.exportSnapshot()
        show()
        val located = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已定位章节")
        val highlighted = compose.onAllNodes(located, useUnmergedTree = true)
        val title = "目录第304集"
        val target = compose.onNodeWithText(title, useUnmergedTree = true)
        val highlightedTitle = compose.onNode(hasText(title) and hasAnyAncestor(located), useUnmergedTree = true)
        val clock = compose.mainClock
        highlighted.assertCountEquals(0)
        try {
            fun startJump() {
                clock.autoAdvance = true
                val field = queryField()
                field.performTextReplacement("304")
                clock.autoAdvance = false
                field.performImeAction()
                compose.waitUntil(5_000) {
                    clock.advanceTimeByFrame()
                    highlightedTitle.isDisplayed()
                }
                highlighted.assertCountEquals(1)
            }

            startJump()
            clock.advanceTimeBy(250)
            highlightedTitle.assertIsDisplayed()
            compose.onNodeWithText("目录第305集", useUnmergedTree = true)
                .assertIsDisplayed().assert(hasAnyAncestor(located).not())
            if (Build.VERSION.SDK_INT >= 28) {
                val bitmap = compose.onNodeWithTag("catalog-fixture").captureToImage().asAndroidBitmap()
                try {
                    File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "book-catalog-location-highlight.png")
                        .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { bitmap.recycle() }
            }
            clock.advanceTimeBy(1_500)
            highlighted.assertCountEquals(0)
            target.assertIsDisplayed()

            startJump()
            val segment = compose.onNodeWithContentDescription("目录 101–200")
            val pickerTag = "book-chapter-picker-trigger"
            val pinnedPicker = compose.onNode(hasTestTag(pickerTag) and hasAnyAncestor(hasTestTag("playlist-pinned-controls")))
            // 高亮断言使用手动时钟。继续推进到旧窗口已离场、吸顶入口完成接管后，再注入真实点击。
            compose.waitUntil(5_000) {
                clock.advanceTimeByFrame()
                compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithTag(pickerTag).fetchSemanticsNodes().size == 1 &&
                    pinnedPicker.isDisplayed()
            }
            compose.awaitStable(pinnedPicker)
            pinnedPicker.performClick()
            compose.waitUntil(5_000) {
                clock.advanceTimeByFrame()
                segment.isDisplayed()
            }
            // 入场期间节点已存在，等面板就位再触发分段的点击语义。
            clock.advanceTimeBy(400)
            segment.performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) {
                clock.advanceTimeByFrame()
                requests.contains(2) &&
                    compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty() &&
                    compose.onNodeWithText("目录第101集").isDisplayed()
            }
            compose.onNodeWithText("目录第101集").assertIsDisplayed()
            highlighted.assertCountEquals(0)
            assertEquals(listOf(1, 4, 2), requests.toList())
            assertEquals(playing, PlaybackController.state.value.current?.uid)
            assertEquals("定位和选集不能改写最近播放", library, UserLibrary.exportSnapshot())
        } finally {
            clock.autoAdvance = true
        }
    }

    @Test fun supersededSlowJumpCannotReplaceNewerChapterWindow() {
        val delayed = CompletableDeferred<KwBookApi.BookChapters>()
        show { number -> if (number == 10) withContext(NonCancellable) { delayed.await() } else page(number) }
        try {
            jump(1000)
            compose.waitUntil(5_000) { requests.contains(10) }
            // 加载时入口保持原字宽，仍允许选择新目标取消旧请求。
            val pendingPicker = compose.onNodeWithTag("book-chapter-picker-trigger")
            compose.awaitStable(pendingPicker)
            pendingPicker.performClick()
            val drawer = compose.onNodeWithTag("book-chapter-picker")
            compose.awaitStable(drawer)
            val field = compose.onNodeWithTag("book-chapter-query")
            compose.awaitStable(field)
            field.performTextReplacement("400")
            field.performImeAction()
            awaitChapter(400)
            delayed.complete(page(10))
            compose.awaitStable(compose.onNodeWithText("目录第400集"))
            compose.onNodeWithText("目录 301–400").assertExists()
            assertEquals(listOf(1, 10, 4), requests.toList())
        } finally { delayed.complete(page(10)) }
    }

    @Test fun initialSkeletonUsesTheSameRowGeometryAndChapterPressAreaHugsItsLabel() {
        val delayed = CompletableDeferred<KwBookApi.BookChapters>()
        try {
            show { delayed.await() }
            val toolbar = compose.onNodeWithTag("book-chapter-toolbar")
            val picker = compose.onNodeWithTag("book-chapter-picker-trigger")
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("track-skeleton", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.awaitStable(toolbar)
            picker.assertIsNotEnabled()
            val loadingRow = toolbar.fetchSemanticsNode().boundsInRoot
            val loadingPicker = picker.fetchSemanticsNode().boundsInRoot
            if (Build.VERSION.SDK_INT >= 28) {
                val bitmap = compose.onNodeWithTag("catalog-fixture").captureToImage().asAndroidBitmap()
                File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "book-actions-skeleton.png")
                    .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            delayed.complete(page(1))
            compose.waitUntil(5_000) { compose.onAllNodesWithText("播放全部").fetchSemanticsNodes().isNotEmpty() }
            compose.awaitStable(toolbar)
            picker.assertIsEnabled()
            val readyRow = toolbar.fetchSemanticsNode().boundsInRoot
            val readyPicker = picker.fetchSemanticsNode().boundsInRoot
            assertEquals("骨架和内容行的顶部应一致", loadingRow.top, readyRow.top, 1f)
            assertEquals("骨架和内容行的高度应一致", loadingRow.height, readyRow.height, 1f)
            assertEquals("章节占位应按真实文字度量", loadingPicker.width, readyPicker.width, 1f)
            val (label, arrow, sort) = compose.boundsInSameFrame(
                compose.onNodeWithText("1–100", substring = true, useUnmergedTree = true),
                compose.onNodeWithTag("book-chapter-picker-arrow", useUnmergedTree = true),
                compose.onNodeWithContentDescription("切换为倒序"),
            )
            assertTrue(readyPicker.left <= label.left && label.right <= arrow.left)
            assertTrue("箭头应位于目录按钮内", arrow.right <= readyPicker.right)
            assertTrue("排序有独立点击区", readyPicker.right <= sort.left)
            assertTrue("目录背景应止于箭头后的内边距", readyPicker.right - arrow.right <= with(compose.density) { 8.dp.toPx() } + 1f)
            if (Build.VERSION.SDK_INT >= 28) {
                val bitmap = compose.onNodeWithTag("catalog-fixture").captureToImage().asAndroidBitmap()
                File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "book-actions-ready.png")
                    .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        } finally { delayed.complete(page(1)) }
    }

    @Test fun fourDigitChapterRangesFitWithTheirArrowAcrossWidthsAndFontScales() {
        val width = mutableStateOf(390.dp)
        val scale = mutableStateOf(1f)
        show(viewport = { content ->
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, scale.value)) {
                Box(Modifier.requiredWidth(width.value)) { content() }
            }
        })
        jump(1150)
        awaitChapter(1150)
        val label = compose.onNodeWithText("1101–1200", substring = true, useUnmergedTree = true)
        val arrow = compose.onNodeWithTag("book-chapter-picker-arrow", useUnmergedTree = true)
        val picker = compose.onNodeWithTag("book-chapter-picker-trigger")
        val sort = compose.onNodeWithContentDescription("切换为倒序")
        val clipped = mutableListOf<String>()
        for (font in listOf(1f, 1.3f, 2f)) {
            for (pane in listOf(320, 354, 355, 360, 390)) {
                compose.runOnIdle { width.value = pane.dp; scale.value = font }
                compose.awaitStable(picker)
                val layouts = mutableListOf<TextLayoutResult>()
                label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                val layout = layouts.single()
                val scenario = "${pane}dp，字号 $font"
                assertEquals(scenario, 1, layout.lineCount)
                if (layout.isLineEllipsized(0) || layout.getLineEnd(0, visibleEnd = true) != layout.layoutInput.text.length ||
                    layout.getLineRight(0) > layout.size.width + 1f) {
                    clipped += "$scenario «${layout.layoutInput.text.text}» 分配 ${layout.size.width}px，行末 ${layout.getLineRight(0)}px，省略 ${layout.isLineEllipsized(0)}"
                }
                val (textRect, arrowRect, pill, sortRect) = compose.boundsInSameFrame(label, arrow, picker, sort)
                assertEquals("箭头宽度：$scenario", with(compose.density) { 14.dp.toPx() }, arrowRect.width, 1f)
                assertTrue(scenario, textRect.right <= arrowRect.left && arrowRect.right <= pill.right && pill.right <= sortRect.left)
                picker.assertContentDescriptionEquals("目录 1101–1200")
                compose.onNode(hasClickAction() and (hasText("播放全部") or hasContentDescription("播放全部"))).assertIsDisplayed()
            }
        }
        assertTrue("章节范围被截断：${clipped.joinToString()}", clipped.isEmpty())
    }

    @Composable
    private fun PhoneViewport(width: Int, height: Int, fontScale: Float, content: @Composable () -> Unit) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = minOf(constraints.maxWidth / width.toFloat(), constraints.maxHeight / height.toFloat())
            val density = Density(scale, fontScale)
            val window = object : WindowInfo by LocalWindowInfo.current {
                override val containerSize = with(density) { IntSize(width.dp.roundToPx(), height.dp.roundToPx()) }
            }
            CompositionLocalProvider(LocalDensity provides density, LocalWindowInfo provides window) {
                Box(Modifier.requiredSize(width.dp, height.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    content()
                }
            }
        }
    }

    @Test fun phoneLandscapeKeepsPlayLastAndLocatesChaptersBelowTheTitle() {
        show(viewport = { PhoneViewport(800, 360, 1f, it) })
        val actions = listOf(
            compose.onNodeWithText("目录测试专辑"),
            compose.onNodeWithTag("book-chapter-picker-trigger"),
            compose.onNodeWithContentDescription("切换为倒序"),
            compose.onNodeWithContentDescription("收藏"),
            compose.onNodeWithContentDescription("批量管理"),
            compose.onNodeWithText("播放全部"),
        )
        val bounds = actions.map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        bounds.zipWithNext().forEach { (left, right) ->
            assertTrue(left.right <= right.left + 1f)
            assertEquals(left.center.y, right.center.y, 4f)
        }
        jump(450)
        awaitChapter(450)
        compose.onNodeWithTag("playlist-pinned-controls").assertDoesNotExist()
        assertEquals(bounds.last().top, actions.last().fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("book-chapter-picker-trigger").assertDoesNotExist()
        compose.onNodeWithText("播放全部").assertDoesNotExist()
    }

    @Test fun narrowLandscapeKeepsChaptersSeparateFromTitleActionsAtLargeFont() {
        show(viewport = { PhoneViewport(540, 360, 1.4f, it) })
        val play = compose.onNodeWithText("播放全部").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val picker = compose.onNodeWithTag("book-chapter-picker-trigger").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val select = compose.onNodeWithContentDescription("批量管理").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(select.right <= play.left && play.bottom < picker.top)
        jump(450)
        awaitChapter(450)
        compose.onNodeWithTag("playlist-pinned-controls").assertIsDisplayed()
    }

    @Test fun singleRowActionsAndSortingKeepTheToolbarAtItsUnpinnedOrPinnedPosition() {
        show(viewport = { PhoneViewport(390, 800, 1f, it) })
        fun switchAndCheck(action: String, range: String) {
            val toolbar = compose.onNodeWithTag("book-chapter-toolbar")
            val before = compose.awaitStable(toolbar)
            compose.onNodeWithContentDescription(action).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(range).fetchSemanticsNodes().isNotEmpty() }
            val after = compose.awaitStable(toolbar)
            assertEquals("排序不能把工具栏顶上去：$action", before.top, after.top, 1f)
            assertEquals(before.bottom, after.bottom, 1f)
        }
        compose.onNodeWithText("上一页").assertDoesNotExist()
        compose.onNodeWithText("下一页").assertDoesNotExist()
        val actions = listOf(
            compose.onNodeWithText("播放全部"),
            compose.onNodeWithTag("book-chapter-picker-trigger"),
            compose.onNodeWithContentDescription("切换为倒序"),
            compose.onNodeWithContentDescription("收藏", useUnmergedTree = true),
            compose.onNodeWithContentDescription("批量管理", useUnmergedTree = true),
        ).map { it.fetchSemanticsNode().boundsInRoot }
        actions.zipWithNext().forEach { (left, right) ->
            assertTrue("播放/选集/排序/收藏/多选按顺序在同一行", left.center.x < right.center.x)
            assertEquals(left.center.y, right.center.y, 4f)
        }
        // 专辑信息仍在屏幕内，排序不得主动收起页头。
        switchAndCheck("切换为倒序", "目录 1401–1500")
        switchAndCheck("切换为正序", "目录 1–100")
        // 用户主动定位后已吸顶，排序也不应令工具栏上下跳动。
        jump(450)
        awaitChapter(450)
        switchAndCheck("切换为倒序", "目录 1401–1500")
        switchAndCheck("切换为正序", "目录 1–100")
    }

    @Test fun locatingCurrentChapterLeavesItsWholeTitleBelowPinnedControls() {
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val original = state.value
        val chapter = page(1).items[2]
        try {
            state.value = original.copy(current = UiTrack.fromOnline(chapter))
            show()
            // 从未吸顶的首屏、远页、倒序各定位一次，实际检查标题相对操作栏的位置。
            fun locateAndCheck() {
                val locate = compose.onNodeWithContentDescription("定位当前播放")
                compose.awaitStable(locate)
                val locateBounds = locate.fetchSemanticsNode().boundsInRoot
                val pageBounds = compose.onNodeWithTag("catalog-fixture").fetchSemanticsNode().boundsInRoot
                assertTrue("定位图标应在列表右下角", locateBounds.center.x > pageBounds.width * .8f &&
                    locateBounds.center.y > pageBounds.top + pageBounds.height * .8f)
                locate.performClick()
                awaitChapter(3)
                val target = compose.onNodeWithText("目录第3集")
                compose.awaitStable(target)
                val targetBounds = target.fetchSemanticsNode().boundsInRoot
                val toolbarBounds = compose.onNodeWithTag("book-chapter-toolbar").fetchSemanticsNode().boundsInRoot
                assertTrue("定位行不能被选集/翻页工具栏遮住: $targetBounds / $toolbarBounds",
                    targetBounds.top >= toolbarBounds.bottom)
                assertEquals(chapter.uid, state.value.current?.uid)
            }
            locateAndCheck()
            if (Build.VERSION.SDK_INT >= 28) {
                val bitmap = compose.onNodeWithTag("catalog-fixture").captureToImage().asAndroidBitmap()
                File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "book-current-located.png")
                    .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            jump(1000)
            awaitChapter(1000)
            locateAndCheck()
            compose.onNodeWithContentDescription("切换为倒序").performClick()
            compose.waitUntil(5_000) { requests.contains(15) }
            compose.awaitStable(compose.onNodeWithContentDescription("切换为正序"))
            locateAndCheck()
        } finally { state.value = original }
    }

    @Test fun wideCatalogKeepsItsBannerHeightWhenMetadataArrives() {
        val delayed = CompletableDeferred<KwBookApi.BookChapters>()
        try {
            show(viewport = { TabletViewport(it, fontScale = 1f) }) { delayed.await() }
            val banner = compose.onNodeWithTag("playlist-detail-banner")
            val before = compose.awaitStable(banner)
            val first = page(1)
            delayed.complete(first.copy(metadata = first.metadata.copy(description = "异步返回的介绍".repeat(20))))
            awaitChapter(1)
            assertEquals(before, compose.awaitStable(banner))
        } finally {
            delayed.complete(page(1))
        }
    }

    @Test fun wideCatalogLocatesTheRightChapterInAPairedRow() {
        show(viewport = { TabletViewport(it, fontScale = 1f) })
        fun checkPair(left: Int) {
            awaitChapter(left + 1)
            val (first, second) = compose.boundsInSameFrame(
                compose.onNodeWithText("目录第${left}集"),
                compose.onNodeWithText("目录第${left + 1}集"),
            )
            assertTrue("顺序应从左到右，$first / $second", first.top == second.top && first.right < second.left)
        }
        checkPair(1)
        jump(326)
        checkPair(325)
        compose.onNodeWithTag("playlist-pinned-controls").assertIsDisplayed()
    }

    @Test fun expandedDetailPinsChapterControlsAndAnchorsTheHighlightedChapter() {
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val original = state.value
        val chapter = page(4).items[24]
        val clock = compose.mainClock
        try {
            state.value = original.copy(current = UiTrack.fromOnline(chapter))
            // 主页面内打开的详情也使用横向封面，不依赖播放器的独立入口。
            show(viewport = { TabletViewport(it) })
            compose.onNodeWithTag("playlist-wide-detail").assertIsDisplayed()
            val toolbar = compose.onNodeWithTag("book-chapter-toolbar")
            val list = compose.onNodeWithTag("collection-song-list")
            val (bannerBounds, initialToolbar) = compose.boundsInSameFrame(
                compose.onNodeWithTag("playlist-detail-banner"), toolbar,
            )
            assertTrue(bannerBounds.bottom <= initialToolbar.top)
            val back = compose.onNodeWithContentDescription("返回")
            assertTrue("返回入口应在封面信息区内", bannerBounds.contains(compose.awaitStable(back).center))
            list.performScrollToIndex(22)
            awaitChapter(23)
            val pinnedToolbar = compose.awaitStable(toolbar)
            assertTrue(pinnedToolbar.top < initialToolbar.top)
            assertTrue("滚动后返回入口随目录栏吸顶", pinnedToolbar.contains(compose.awaitStable(back).center))
            compose.onNodeWithTag("playlist-pinned-controls").assertIsDisplayed()

            val locate = compose.onNodeWithContentDescription("定位当前播放")
            val located = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已定位章节")
            val highlighted = compose.onAllNodes(located, useUnmergedTree = true)
            val target = compose.onNode(
                hasText("目录第325集") and hasAnyAncestor(located),
                useUnmergedTree = true,
            )
            val row = compose.onNode(located, useUnmergedTree = true)
            clock.autoAdvance = false
            locate.performClick()
            compose.waitUntil(5_000) {
                clock.advanceTimeByFrame()
                target.isDisplayed()
            }
            highlighted.assertCountEquals(1)
            val (barBounds, rowBounds) = compose.boundsInSameFrame(toolbar, row)
            assertTrue("定位章必须紧跟吸顶工具栏，工具栏=$barBounds，章节=$rowBounds",
                rowBounds.top in (barBounds.bottom - 1f)..(barBounds.bottom + 16f))
            assertEquals(chapter.uid, state.value.current?.uid)
            clock.autoAdvance = true

            compose.onNodeWithContentDescription("切换为倒序").performClick()
            awaitChapter(1500)
            assertEquals(pinnedToolbar, compose.awaitStable(toolbar))
            jump(1432)
            awaitChapter(1432)
            compose.onNodeWithTag("book-chapter-picker-trigger").assertIsDisplayed()
            assertEquals(chapter.uid, state.value.current?.uid)
        } finally {
            clock.autoAdvance = true
            state.value = original
        }
    }

    @Test fun standaloneTabletAllowsPlaybackButDisablesBatchSelectionWithoutChapters() {
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val original = state.value
        try {
            state.value = original.copy(queueId = collectionQueueId("kw", "book_album_$id", isBook = true), playing = true)
            show(viewport = { TabletViewport(it) }, standalone = true, waitForPicker = false) {
                KwBookApi.BookChapters(emptyList(), false, page = it)
            }
            compose.onNodeWithText("目录读取不完整，请重试").assertIsDisplayed()
            compose.onNodeWithText("暂停播放").performScrollTo().assertIsEnabled()
            compose.onNodeWithContentDescription("批量管理").assertIsNotEnabled()
        } finally { state.value = original }
    }

    @Test fun scrollingPastSegmentAppendsAndEarlierRowsRemainAvailable() {
        show()
        jump(100)
        awaitChapter(100)
        compose.onNodeWithTag("collection-song-list").performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(2) }
        val list = compose.onNodeWithTag("collection-song-list")
        list.performScrollToNode(hasText("目录第101集"))
        awaitChapter(101)
        list.performScrollToIndex(2)
        awaitChapter(1)
        list.performScrollToNode(hasText("目录第200集"))
        awaitChapter(200)
        assertEquals(1, requests.count { it == 2 })
    }

    @Test fun restoringAfterNaturalAppendKeepsTheVisibleChapterInTheSamePlace() {
        val restoration = StateRestorationTester(compose)
        show(restoration = restoration)
        jump(100)
        awaitChapter(100)
        val list = compose.onNodeWithTag("collection-song-list")
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(2) }
        list.performScrollToNode(hasText("目录第1集"))
        awaitChapter(1)
        list.performScrollToNode(hasText("目录第150集"))
        val chapter = compose.onNodeWithText("目录第150集")
        val before = compose.awaitStable(chapter)
        compose.onNodeWithText("目录 101–200").assertExists()

        restoration.emulateSavedInstanceStateRestore()

        val after = compose.awaitStable(chapter)
        chapter.assertIsDisplayed()
        compose.onNodeWithText("目录 101–200").assertExists()
        assertEquals(before.top, after.top, 1f)
        list.performScrollToNode(hasText("目录第1集"))
        awaitChapter(1)
        assertEquals(listOf(1, 2), requests.toList())
    }

    @Test fun diskAnchorWithWarmFirstPageRestoresBothTheHeaderAndPreviousChapters() {
        val restoration = StateRestorationTester(compose)
        show(total = 200, restoration = restoration) { number ->
            val page = twoPageBook(number)
            if (number == 1) page.copy(metadata = page.metadata.copy(description = "第一页的专辑简介")) else page
        }
        jump(100)
        awaitChapter(100)
        val list = compose.onNodeWithTag("collection-song-list")
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(2) }
        list.performScrollToNode(hasText("目录第150集"))
        val chapter = compose.onNodeWithText("目录第150集")
        val before = compose.awaitStable(chapter)
        val album = BookAlbumRef("kw", id)
        compose.runOnIdle {
            OnlineCache.clear(BookChapterCache.key(album, 2))
            assertNotNull(BookChapterCache.peek(album, 1))
            assertNull(BookChapterCache.peek(album, 2))
        }

        restoration.emulateSavedInstanceStateRestore()

        assertEquals(before.top, compose.awaitStable(chapter).top, 1f)
        list.performScrollToIndex(0)
        awaitChapter(1)
        compose.onNodeWithText("第一页的专辑简介", substring = true).assertIsDisplayed()
        assertEquals(listOf(1, 2), requests.toList())
    }

    @Test fun restoringAfterTheAlbumShrinksDoesNotResurrectTheRemovedPage() {
        val restoration = StateRestorationTester(compose)
        show(total = 200, viewport = { PhoneViewport(390, 800, 1f, it) }, restoration = restoration, load = ::twoPageBook)
        showCatalogPageBoundary()
        val shortened = twoPageBook(1).copy(hasMore = false, metadata = KwBookApi.BookMetadata(total = 100))
        compose.runOnIdle { OnlineCache.put(BookChapterCache.key(BookAlbumRef("kw", id), 1), shortened) }

        restoration.emulateSavedInstanceStateRestore()

        awaitChapter(99)
        compose.onNodeWithText("目录第101集").assertDoesNotExist()
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
        assertEquals(listOf(1, 2), requests.toList())
    }

    @Test fun descendingAnchorRestoresWithOnlyTheSavedPageOnDisk() {
        val restoration = StateRestorationTester(compose)
        show(restoration = restoration)
        compose.onNodeWithContentDescription("切换为倒序").performClick()
        compose.waitUntil(5_000) { requests.contains(15) }
        jump(1401)
        awaitChapter(1401)
        val list = compose.onNodeWithTag("collection-song-list")
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(14) }
        list.performScrollToNode(hasText("目录第1350集"))
        val chapter = compose.onNodeWithText("目录第1350集")
        val before = compose.awaitStable(chapter)
        compose.onNodeWithText("目录 1301–1400").assertExists()

        // 进程内缓存尚在时，倒序也应能直接向前滚回已读过的第 15 页。
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(before.top, compose.awaitStable(chapter).top, 1f)
        list.performScrollToNode(hasText("目录第1500集"))
        awaitChapter(1500)
        list.performScrollToNode(hasText("目录第1350集"))
        val beforeColdRestore = compose.awaitStable(chapter)

        // 第 14 页已经落盘。清空进程缓存，验证恢复从锚点页读取磁盘而非重新遍历目录。
        compose.runOnIdle { OnlineCache.clear(BookAlbumRef("kw", id).detailCacheKey) }
        restoration.emulateSavedInstanceStateRestore()

        val after = compose.awaitStable(chapter)
        chapter.assertIsDisplayed()
        compose.onNodeWithText("目录 1301–1400").assertExists()
        compose.onNodeWithContentDescription("切换为正序").assertExists()
        assertEquals(beforeColdRestore.top, after.top, 1f)
        assertEquals(listOf(1, 15, 14), requests.toList())
    }

    @Test fun restoringAcrossACatalogPageBoundaryKeepsAllTheVisiblePositionsWithNoCache() {
        val restoration = StateRestorationTester(compose)
        show(total = 200, viewport = { PhoneViewport(390, 800, 1f, it) }, restoration = restoration, load = ::twoPageBook)
        val chapters = showCatalogPageBoundary()
        val before = compose.boundsInSameFrame(*chapters)
        eraseTestCatalogCache()

        restoration.emulateSavedInstanceStateRestore()

        chapters.forEach { compose.awaitStable(it) }
        val after = compose.boundsInSameFrame(*chapters)
        before.zip(after).forEach { (old, restored) -> assertEquals(old.top, restored.top, 1f) }
        assertEquals(listOf(1, 2, 1, 2), requests.toList())
    }

    @Test fun restoringAcrossABoundaryKeepsTheAnchorPageIfTheNeighborFails() {
        val restoration = StateRestorationTester(compose)
        val failNeighbor = AtomicBoolean()
        show(total = 200, viewport = { PhoneViewport(390, 800, 1f, it) }, restoration = restoration) { number ->
            if (number == 2 && failNeighbor.get()) error("相邻目录暂时不可用")
            twoPageBook(number)
        }
        showCatalogPageBoundary()
        eraseTestCatalogCache()
        failNeighbor.set(true)

        restoration.emulateSavedInstanceStateRestore()

        awaitChapter(99)
        compose.onNodeWithText("目录第101集").assertDoesNotExist()
        assertEquals(listOf(1, 2, 1, 2), requests.toList())
        val more = compose.onNodeWithText("上滑加载更多")
        compose.awaitStable(more)
        failNeighbor.set(false)
        more.performClick()
        val list = compose.onNodeWithTag("collection-song-list")
        list.performScrollToNode(hasText("目录第101集"))
        awaitChapter(101)
        assertEquals(listOf(1, 2, 1, 2, 2), requests.toList())
    }

    @Test fun retryAfterAnUncachedRestoreFailureRequestsTheSavedAnchorPage() {
        val restoration = StateRestorationTester(compose)
        val failAnchor = AtomicBoolean()
        show(total = 200, viewport = { PhoneViewport(390, 800, 1f, it) }, restoration = restoration) { number ->
            if (number == 2 && failAnchor.get()) error("保存的目录暂时不可用")
            twoPageBook(number)
        }
        showCatalogPageBoundary()
        val list = compose.onNodeWithTag("collection-song-list")
        list.performScrollToNode(hasText("目录第150集"))
        val chapter = compose.onNodeWithText("目录第150集")
        val before = compose.awaitStable(chapter)
        eraseTestCatalogCache()
        failAnchor.set(true)

        restoration.emulateSavedInstanceStateRestore()

        val retry = compose.onNodeWithText(testContext.getString(R.string.catalog_retry))
        compose.awaitStable(retry)
        assertEquals(listOf(1, 2, 2), requests.toList())
        failAnchor.set(false)
        retry.performClick()

        val after = compose.awaitStable(chapter)
        assertEquals(before.top, after.top, 1f)
        compose.onNodeWithText("目录 101–200").assertExists()
        assertEquals(listOf(1, 2, 2, 2), requests.toList())
    }

    private fun twoPageBook(number: Int): KwBookApi.BookChapters = page(number).copy(
        hasMore = number < 2,
        metadata = KwBookApi.BookMetadata(total = 200),
    )

    private fun eraseTestCatalogCache() = runBlocking {
        OnlineCache.clearDisk(testContext)
    }

    private fun showCatalogPageBoundary(): Array<SemanticsNodeInteraction> {
        jump(100)
        awaitChapter(100)
        val list = compose.onNodeWithTag("collection-song-list")
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(2) }
        list.performScrollToNode(hasText("目录第101集"))
        val chapters = (99..101).map { compose.onNodeWithText("目录第${it}集") }.toTypedArray()
        // 索引 0、1 是竖屏详情页头，索引 100 对应第 99 集。
        list.performScrollToIndex(100)
        val zeroOffset = compose.awaitStable(chapters.first()).top
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> check(scrollBy(0f, 16f)) }
        chapters.forEach { compose.awaitStable(it) }
        assertTrue(compose.awaitStable(chapters.first()).top < zeroOffset)
        return chapters
    }

    @Test fun laterPageMetadataEnablesAccurateRangesWhenInitialTotalWasUnknown() {
        show(total = 0) { number ->
            page(number).let { if (number == 1) it.copy(metadata = KwBookApi.BookMetadata()) else it }
        }
        compose.onNodeWithContentDescription("切换为倒序").assertIsNotEnabled()
        jump(100)
        awaitChapter(100)
        compose.onNodeWithTag("collection-song-list").performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(2) }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("切换为倒序") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("切换为倒序").assertIsEnabled()
        val picker = compose.onNodeWithTag("book-chapter-picker-trigger")
        picker.performClick()
        compose.onNodeWithText("共 1500 集").assertExists()
    }

    @Test fun descendingScrollAppendsThePreviousSourcePageInDisplayOrder() {
        show()
        compose.onNodeWithContentDescription("切换为倒序").performClick()
        compose.waitUntil(5_000) { requests.contains(15) }
        jump(1401)
        awaitChapter(1401)
        val list = compose.onNodeWithTag("collection-song-list")
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.contains(14) }
        list.performScrollToNode(hasText("目录第1400集"))
        awaitChapter(1400)
        list.performScrollToIndex(2)
        awaitChapter(1500)
    }

    @Test fun staleChapterCoordinateFindsExactUidInsteadOfDifferentChapterAtOldOrdinal() {
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val original = state.value
        val chapter = page(3).items[4].also { it.raw.put("bookOrdinal", 305).put("bookPage", 4) }
        try {
            state.value = original.copy(current = UiTrack.fromOnline(chapter))
            show()
            val locate = compose.onNodeWithContentDescription("定位当前播放")
            compose.awaitStable(locate)
            locate.performClick()
            awaitChapter(205)
            compose.onNodeWithText("目录第305集").assertDoesNotExist()
            assertEquals(listOf(1, 4, 2, 3), requests.toList())
            assertEquals(chapter.uid, state.value.current?.uid)
        } finally { state.value = original }
    }

    @Test fun locateCurrentFindsChapterWhenSavedPageIsPastTheNewCatalogEnd() {
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val original = state.value
        val chapter = page(2).items[5].also { it.raw.put("bookOrdinal", 1006).put("bookPage", 11) }
        try {
            state.value = original.copy(current = UiTrack.fromOnline(chapter))
            show(total = 200) { number ->
                when (number) {
                    1, 2 -> page(number).let { it.copy(hasMore = number == 1, metadata = it.metadata.copy(total = 200)) }
                    else -> KwBookApi.albumPageFromResponse("42", number, JSONObject("""{"code":-1,"msg":"没有此专辑"}"""))
                }
            }
            val locate = compose.onNodeWithContentDescription("定位当前播放")
            compose.awaitStable(locate)
            locate.performClick()
            awaitChapter(106)
            assertEquals(listOf(1, 11, 2), requests.toList())
            assertEquals(chapter.uid, state.value.current?.uid)
        } finally { state.value = original }
    }

    @Test fun legacyChapterWithoutCoordinatesCanStillBeLocatedByUid() {
        @Suppress("UNCHECKED_CAST")
        val state = PlaybackController.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(PlaybackController) as MutableStateFlow<PlayerUiState>
        val original = state.value
        val chapter = page(2).items[5].also { it.raw.remove("bookOrdinal"); it.raw.remove("bookPage") }
        try {
            state.value = original.copy(current = UiTrack.fromOnline(chapter))
            show()
            val locate = compose.onNodeWithContentDescription("定位当前播放")
            compose.awaitStable(locate)
            locate.performClick()
            awaitChapter(106)
            assertEquals(listOf(1, 2), requests.toList())
        } finally { state.value = original }
    }

    @Test fun staleCachedEndPageCannotRemoveRetryAfterFailedAppend() {
        OnlineCache.put(bookCatalogPageCacheKey("playlistDetail.book.book_album_$id", 2),
            page(2).copy(hasMore = false))
        var attempts = 0
        show { number ->
            if (number == 2 && attempts++ == 0) error("fixture network failure")
            page(number)
        }
        jump(100)
        awaitChapter(100)
        val list = compose.onNodeWithTag("collection-song-list")
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { requests.count { it == 2 } == 1 }
        val retry = compose.onNodeWithText("上滑加载更多")
        compose.awaitStable(retry)
        retry.performClick()
        compose.waitUntil(5_000) { requests.count { it == 2 } == 2 }
        list.performScrollToNode(hasText("目录第101集"))
        awaitChapter(101)
        list.performScrollToIndex(2)
        awaitChapter(1)
    }

    @Test fun lateAppendCannotPolluteANewerExplicitJump() {
        val delayed = CompletableDeferred<KwBookApi.BookChapters>()
        show { number -> if (number == 2) withContext(NonCancellable) { delayed.await() } else page(number) }
        try {
            jump(100)
            awaitChapter(100)
            compose.onNodeWithTag("collection-song-list").performTouchInput { swipeUp() }
            compose.waitUntil(5_000) { requests.contains(2) }
            jump(1000)
            awaitChapter(1000)
            delayed.complete(page(2))
            compose.awaitStable(compose.onNodeWithText("目录第1000集"))
            compose.onNodeWithText("目录 901–1000").assertExists()
            compose.onNodeWithText("目录第200集").assertDoesNotExist()
        } finally { delayed.complete(page(2)) }
    }

    @Test fun episodeInputSkipsIntrosAndMidBookBonusInsteadOfUsingDirectoryOrdinal() {
        // 真实书目70703385：前三条是主题曲/预告，第103条为第100集，第104条又插入花絮。
        show(total = 297) { number ->
            page(number).let { source -> source.copy(metadata = KwBookApi.BookMetadata(total = 297),
                items = source.items.map { song ->
                    val ordinal = song.raw.optInt("bookOrdinal")
                    val title = when (ordinal) {
                        1 -> "【鬼吹灯主题曲】磷火"
                        2 -> "全新《鬼吹灯》有声剧-悬疑概念先行预告"
                        3 -> "全新《鬼吹灯》有声剧-剧情预告，精彩抢先听"
                        103 -> "第100集 龙岭迷窟 41 藏宝洞"
                        104 -> "【花絮】胡八一&王胖子唱红歌"
                        105 -> "第101集 龙岭迷窟 42 流沙门"
                        else -> "第${ordinal - if (ordinal < 104) 3 else 4}集"
                    }
                    OnlineSong(JSONObject(song.raw.toString()).put("name", title))
                }) }
        }
        jump(100)
        val hundred = compose.onNodeWithText("第100集 龙岭迷窟 41 藏宝洞")
        compose.awaitStable(hundred)
        hundred.assertIsDisplayed()
        val controls = compose.onNodeWithTag("book-chapter-toolbar").fetchSemanticsNode().boundsInRoot
        assertTrue(hundred.fetchSemanticsNode().boundsInRoot.top >= controls.bottom)
        jump(101)
        compose.awaitStable(compose.onNodeWithText("第101集 龙岭迷窟 42 流沙门"))
        compose.onNodeWithText("第101集 龙岭迷窟 42 流沙门").assertIsDisplayed()
        assertEquals(listOf(1, 2), requests.toList())
    }

    @Test fun selectingAnAlreadyLoadedEpisodeCancelsAnOlderSlowJump() {
        val delayed = CompletableDeferred<KwBookApi.BookChapters>()
        show { number -> if (number == 10) withContext(NonCancellable) { delayed.await() } else page(number) }
        try {
            jump(1000)
            compose.waitUntil(5_000) { requests.contains(10) }
            jump(3)
            awaitChapter(3)
            delayed.complete(page(10))
            compose.awaitStable(compose.onNodeWithText("目录第3集"))
            compose.onNodeWithText("目录第3集").assertIsDisplayed()
            compose.onNodeWithText("目录第1000集").assertDoesNotExist()
        } finally { delayed.complete(page(10)) }
    }

    @Test fun titleSearchFindsBeyondLoadedWindowAndLocatesWithoutPlaying() {
        val playing = PlaybackController.state.value.current?.uid
        show()
        queryField().performTextReplacement("目录第1000集")
        awaitFullCatalogMatch()
        compose.onNode(
            hasText("目录第1000集") and hasAnyAncestor(hasTestTag("book-chapter-search-results")),
        ).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }
        compose.awaitStable(compose.onNodeWithTag("collection-song-list"))
        compose.awaitStable(compose.onNodeWithText("目录第1000集"))
        awaitChapter(1000)
        compose.awaitStable(compose.onNodeWithText("目录第1000集"))
        val chapter = compose.onNodeWithText("目录第1000集").fetchSemanticsNode().boundsInRoot
        val controls = compose.onNodeWithTag("book-chapter-toolbar").fetchSemanticsNode().boundsInRoot
        assertTrue("结果必须露在吸顶操作栏下方", chapter.top >= controls.bottom)
        assertEquals(playing, PlaybackController.state.value.current?.uid)
        assertEquals((1..15).toList(), requests.toList())
        // 重新打开并换关键词，完整目录直接复用，不重复请求。
        queryField().performTextReplacement("目录第1400集")
        compose.awaitStable(compose.onNodeWithText("找到 1 条"))
        compose.onNode(
            hasText("目录第1400集") and hasAnyAncestor(hasTestTag("book-chapter-search-results")),
        ).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }
        compose.awaitStable(compose.onNodeWithText("目录第1400集"))
        awaitChapter(1400)
        assertEquals((1..15).toList(), requests.toList())
        assertEquals(playing, PlaybackController.state.value.current?.uid)
    }

    @Test fun titleSearchFindsAppendedPageAfterCachedEndPageIsInvalidatedWithoutPlaying() {
        val playing = PlaybackController.state.value.current?.uid
        fun catalogPage(pageNumber: Int, hasMore: Boolean, title: String? = null) =
            page(pageNumber).let { source ->
                source.copy(
                    items = title?.let {
                        listOf(OnlineSong(JSONObject(source.items.first().raw.toString()).put("name", it)))
                    } ?: source.items,
                    hasMore = hasMore,
                )
            }
        show(total = 200) { requestedPage ->
            when {
                requestedPage == 1 && requests.count { it == 1 } == 1 -> catalogPage(1, hasMore = false)
                requestedPage == 1 -> catalogPage(1, hasMore = true)
                requestedPage == 2 -> catalogPage(2, hasMore = false, title = "目录新增章节")
                else -> error("unexpected page $requestedPage")
            }
        }
        val detailCacheKey = "playlistDetail.book.book_album_$id"

        // 首次目录快照宣告 page 1 为末页，搜索据此正常结束但找不到未来追加的章节。
        queryField().performTextReplacement("目录新增章节")
        compose.awaitStable(compose.onNodeWithText("未找到匹配章节"))
        assertEquals(listOf(1), requests.toList())
        Espresso.closeSoftKeyboard()
        Espresso.pressBack()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }

        // 同一详情缓存失效后，服务端把旧末页延长为 page 1 -> page 2。
        OnlineCache.clear(detailCacheKey)
        runBlocking { OnlineCache.clearDisk(testContext) }
        queryField().performTextReplacement("目录新增章节")
        compose.waitUntil(5_000) { requests.contains(2) }
        compose.awaitStable(compose.onNodeWithText("找到 1 条"))
        compose.onNode(hasText("目录新增章节") and hasAnyAncestor(hasTestTag("book-chapter-search-results"))).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }
        compose.awaitStable(compose.onNodeWithText("目录新增章节"))

        assertEquals(listOf(1, 1, 2), requests.toList())
        assertEquals(playing, PlaybackController.state.value.current?.uid)
    }

    @Test fun stoppedTitleSearchKeepsPartialResultsAndRetryContinuesFromCachedPages() {
        val delayed = CompletableDeferred<KwBookApi.BookChapters>()
        show { number -> if (number == 3 && requests.count { it == 3 } == 1) delayed.await() else page(number) }
        try {
            queryField().performTextReplacement("目录第1000集")
            compose.waitUntil(5_000) { requests.contains(3) }
            compose.onNodeWithText("未找到匹配章节").assertDoesNotExist()
            compose.onNodeWithText("停止").performClick()
            compose.awaitStable(compose.onNodeWithText("继续查找"))
            compose.onNodeWithText("未找到匹配章节").assertDoesNotExist()
            compose.onNodeWithText("继续查找").performClick()
            awaitFullCatalogMatch()
            assertEquals(1, requests.count { it == 1 })
            assertEquals(1, requests.count { it == 2 })
            compose.onNode(
                hasText("目录第1000集") and hasAnyAncestor(hasTestTag("book-chapter-search-results")),
            ).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }
            awaitChapter(1000)
        } finally { delayed.complete(page(3)) }
    }

    @Test fun titleSearchRetriesARepeatedPageAndKeepsValidatedPages() {
        show(total = 200) { number ->
            when (number) {
                1 -> page(1)
                2 -> if (requests.count { it == 2 } == 1) page(1).copy(page = 2) else page(2).copy(hasMore = false)
                else -> error("unexpected page $number")
            }.let { it.copy(metadata = it.metadata.copy(total = 200)) }
        }
        queryField().performTextReplacement("目录第150集")
        compose.awaitStable(compose.onNodeWithText("目录返回了重复内容，请重试"))
        assertEquals(listOf(1, 2), requests.toList())
        assertNull(OnlineCache.peek<KwBookApi.BookChapters>(
            bookCatalogPageCacheKey("playlistDetail.book.book_album_$id", 2),
        ))

        compose.onNodeWithText("继续查找").performClick()
        compose.awaitStable(compose.onNodeWithText("找到 1 条"))
        val match = compose.onNode(hasText("目录第150集") and hasAnyAncestor(hasTestTag("book-chapter-search-results")))
        match.assertIsDisplayed()
        assertEquals(listOf(1, 2, 2), requests.toList())
    }

    @Test fun mixedTextContainingEpisodeMarkerSearchesTitleInsteadOfGuessingOrdinal() {
        val playing = PlaybackController.state.value.current?.uid
        val title = "仙逆 第1000集 炼制仙卫"
        val targetOrdinal = 1200
        show { number ->
            page(number).let { loaded ->
                if (number != 12) loaded else loaded.copy(items = loaded.items.map { song ->
                    if (song.raw.optInt("bookOrdinal") == targetOrdinal) {
                        OnlineSong(JSONObject(song.raw.toString()).put("name", title))
                    } else song
                })
            }
        }

        queryField().performTextReplacement(title)
        awaitFullCatalogMatch()
        val result = compose.onNode(
            hasText(title) and hasAnyAncestor(hasTestTag("book-chapter-search-results")),
        )
        compose.awaitStable(result)
        result.assertIsDisplayed()
        assertEquals((1..15).toList(), requests.toList())

        result.performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }
        val locatedTitle = compose.onNodeWithText(title)
        compose.awaitStable(locatedTitle)
        locatedTitle.assertIsDisplayed()
        assertEquals(playing, PlaybackController.state.value.current?.uid)
    }

    @Test fun pureNumericChapterTitleCanBeFoundByExplicitTitleSearch() {
        val playing = PlaybackController.state.value.current?.uid
        val title = "2048"
        val targetOrdinal = 1200
        show { number ->
            page(number).let { loaded ->
                if (number != 12) loaded else loaded.copy(items = loaded.items.map { song ->
                    if (song.raw.optInt("bookOrdinal") == targetOrdinal) {
                        OnlineSong(JSONObject(song.raw.toString()).put("name", title))
                    } else song
                })
            }
        }

        queryField().performTextReplacement(title)
        val searchByTitle = compose.onNodeWithText("按章节名查找")
        // 输入法弹出时抽屉会移动。直接触发按钮动作，再等待整本目录搜索完成。
        searchByTitle.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        awaitFullCatalogMatch()

        val result = compose.onNode(
            hasText(title) and hasAnyAncestor(hasTestTag("book-chapter-search-results")),
        )
        compose.awaitStable(result)
        result.performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty()
        }
        val locatedTitle = compose.onNodeWithText(title)
        compose.awaitStable(locatedTitle)
        locatedTitle.assertIsDisplayed()
        assertEquals((1..15).toList(), requests.toList())
        assertEquals(playing, PlaybackController.state.value.current?.uid)
    }

    @Test fun reopeningWithinTtlReusesCachedChapterPageAndPullRefreshesIt() {
        val previousPull = MeloraSettings.pullToRefresh.value
        MeloraSettings.pullToRefresh.value = true
        val visible = mutableStateOf(true)
        var edition = 1
        val album = OnlinePlaylist(JSONObject().put("source", "kw").put("id", "book_album_$id")
            .put("name", "目录测试专辑").put("total", 1500).put("img", "file:///catalog-fixture.jpg"))
        try {
            compose.setContent {
                CompositionLocalProvider(LocalContext provides testContext) {
                    MeloraTheme {
                        SongListStateProvider {
                            if (visible.value) PlaylistDetailContent(
                                album, {}, modifier = Modifier.testTag("catalog-fixture"),
                                loadBookPage = { _, number ->
                                    requests += number
                                    page(number).let { base ->
                                        if (edition == 1) base else base.copy(
                                            items = base.items.map {
                                                OnlineSong(JSONObject(it.raw.toString()).put("name", "刷新后${it.name}"))
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
            awaitChapter(1)
            assertEquals(listOf(1), requests.toList())

            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            OnlineCache.clear("playlistDetail.book.book_album_$id")
            compose.runOnIdle { visible.value = true }
            awaitChapter(1)
            assertEquals(listOf(1), requests.toList())

            edition = 2
            compose.onNodeWithTag("collection-song-list").performTouchInput {
                swipeDown(startY = height * 0.25f, endY = height * 0.9f)
            }
            compose.awaitStable(compose.onNodeWithText("刷新后目录第1集"))
            assertEquals(listOf(1, 1), requests.toList())
        } finally {
            MeloraSettings.pullToRefresh.value = previousPull
        }
    }

    @Test fun openingBookWithSavedProgressLoadsTheResumePageDirectly() = checkResumePage(shrunk = false)

    @Test fun emptySavedPageBeyondNewEndFallsBackToFirstPage() = checkResumePage(shrunk = true)

    @Test fun selectingTitleSearchMatchEndsThePreviousPullAndAllowsAnotherRefresh() {
        val previousPull = MeloraSettings.pullToRefresh.value
        val pendingRefresh = CompletableDeferred<KwBookApi.BookChapters>()
        val firstPage = page(1).let { it.copy(hasMore = false, metadata = it.metadata.copy(total = 100)) }
        MeloraSettings.pullToRefresh.value = true
        try {
            show(total = 100) {
                when (requests.size) {
                    1 -> firstPage
                    2 -> pendingRefresh.await()
                    else -> firstPage.copy(items = firstPage.items.map { song ->
                        OnlineSong(JSONObject(song.raw.toString()).put("name", "再次刷新后${song.name}"))
                    })
                }
            }
            awaitChapter(1)
            val list = compose.onNodeWithTag("collection-song-list")
            fun pull() = list.performTouchInput {
                swipeDown(startY = height * 0.25f, endY = height * 0.9f)
            }
            val refreshing = compose.onNodeWithContentDescription(testContext.getString(R.string.refresh_busy))
            pull()
            compose.waitUntil(5_000) { requests.size == 2 }
            compose.awaitStable(refreshing)

            queryField().performTextReplacement("目录第1集")
            compose.awaitStable(compose.onNodeWithText("找到 1 条"))
            compose.onNode(hasText("目录第1集") and hasAnyAncestor(hasTestTag("book-chapter-search-results"))).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("book-chapter-picker").fetchSemanticsNodes().isEmpty() }
            awaitChapter(1)
            list.performScrollToIndex(0)
            refreshing.assertDoesNotExist()

            pull()
            compose.awaitStable(compose.onNodeWithText("再次刷新后目录第1集"))
            assertEquals(listOf(1, 1, 1), requests.toList())
        } finally {
            pendingRefresh.complete(firstPage)
            MeloraSettings.pullToRefresh.value = previousPull
        }
    }

    private fun checkResumePage(shrunk: Boolean) {
        val previousRemember = MeloraSettings.rememberProgress.value
        val prefs = testContext.getSharedPreferences(BookListeningProgress.PREFS, android.content.Context.MODE_PRIVATE)
        val resumeChapter = page(12).items[49] // ordinal 1150, page 12
        val bookKey = "book:2:kw:$id"
        val uid = resumeChapter.uid
        MeloraSettings.rememberProgress.value = true
        BookListeningProgress.persist(prefs, resumeChapter, positionMs = 45_000L, durationMs = 300_000L, completed = false)
        try {
            val album = OnlinePlaylist(JSONObject().put("source", "kw").put("id", "book_album_$id")
                .put("name", "目录测试专辑").put("total", 1500).put("img", "file:///catalog-fixture.jpg"))
            compose.setContent {
                CompositionLocalProvider(LocalContext provides testContext) {
                    MeloraTheme {
                        SongListStateProvider {
                            PlaylistDetailContent(
                                album, {}, modifier = Modifier.testTag("catalog-fixture"),
                                loadBookPage = { _, number ->
                                    requests += number
                                    if (shrunk && number == 12) KwBookApi.BookChapters(
                                        emptyList(), false, KwBookApi.BookMetadata(total = 900), number,
                                    ) else page(number)
                                },
                            )
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { requests.contains(12) }
            if (shrunk) {
                awaitChapter(1)
                assertEquals(listOf(12, 1), requests.toList())
                return
            }
            awaitChapter(1101)
            compose.onNodeWithTag("collection-song-list").performScrollToNode(hasText("目录第1150集"))
            awaitChapter(1150)
            assertEquals(listOf(12), requests.toList())
        } finally {
            prefs.edit().remove(bookKey).remove("updated:$bookKey")
                .remove(uid).remove("duration:$uid").remove("kind:$uid").remove("completed:$uid").commit()
            MeloraSettings.rememberProgress.value = previousRemember
        }
    }

    private fun page(number: Int) = KwBookApi.BookChapters(
        items = ((number - 1) * 100 + 1..number * 100).map { ordinal -> OnlineSong(JSONObject()
            .put("source", "kw").put("songmid", "$id-$ordinal").put("albumId", id)
            .put("albumName", "目录测试专辑").put("name", "目录第${ordinal}集").put("isBookChapter", true)
            .put("bookPage", number).put("bookOrdinal", ordinal)
            .put("bookPageEnd", ordinal % 100 == 0).put("bookHasMore", number < 15)
            .put("img", "file:///catalog-fixture.jpg")) },
        hasMore = number < 15, metadata = KwBookApi.BookMetadata(total = 1500), page = number,
    )

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root: File = Files.createTempDirectory(base.cacheDir.toPath(), "book-catalog-nav-").toFile()
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
    }
}
