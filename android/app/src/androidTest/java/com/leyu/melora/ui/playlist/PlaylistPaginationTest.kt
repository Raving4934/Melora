package com.leyu.melora.ui.playlist

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.sdk.CachedPlaylistPage
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.common.LoadMoreFooter
import com.leyu.melora.ui.common.MAX_FILTERED_PAGE_SKIPS
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 在真实歌单主页面滑动；延迟仅由测试控制，不访问在线目录。 */
class PlaylistPaginationTest {
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(testTimeout = 60.seconds))
    private val tag = "pagination-${System.nanoTime()}"
    private val key = "playlists.kw.hot.$tag"
    private val cacheKeys = linkedSetOf(key)
    private val mounted = mutableStateOf(true)
    private val calls = CopyOnWriteArrayList<Int>()
    private val catalogCalls = CopyOnWriteArrayList<PageRequest>()
    private val originalPlatform = MeloraSettings.playlistPlatform.value
    private val originalTag = MeloraSettings.playlistTagId.value
    private val originalTagName = MeloraSettings.playlistTagName.value
    private val originalSort = MeloraSettings.playlistSort.value
    private val context = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
    private val diskMutex = OnlineCache::class.java.getDeclaredField("diskMutex")
        .apply { isAccessible = true }.get(OnlineCache) as Mutex

    @Before fun prepare() {
        MeloraSettings.updatePlaylistPlatform("kw")
        MeloraSettings.updatePlaylistTag(tag, "分页测试")
        MeloraSettings.updatePlaylistSort(0)
    }

    @After fun cleanup() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
        compose.runOnIdle {
            if (PlaybackController.state.value.message == "请求超时，请稍后重试") PlaybackController.consumeMessage()
        }
        MeloraSettings.updatePlaylistPlatform(originalPlatform)
        MeloraSettings.updatePlaylistTag(originalTag, originalTagName)
        MeloraSettings.updatePlaylistSort(originalSort)
        cacheKeys.forEach(OnlineCache::clear)
        runBlocking { diskMutex.withLock { context.root.deleteRecursively() } }
    }

    @Test fun footerKeepsButtonSemanticsAndBoundsWhilePressedAndLoading() {
        val theme = MeloraSettings.themeMode.value
        val ink = MeloraSettings.eInkMode.value
        val loading = mutableStateOf(false)
        try {
            compose.setContent {
                MeloraTheme { LoadMoreFooter(loading.value) { loading.value = true } }
            }
            for ((mode, eInk) in listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)) {
                compose.runOnIdle {
                    MeloraSettings.themeMode.value = mode
                    MeloraSettings.eInkMode.value = eInk
                    loading.value = false
                }
                compose.waitUntil(3_000) {
                    MeloraAppearance.isEInk == eInk && MeloraAppearance.isDark == (mode == ThemeMode.Dark)
                }
                val more = compose.onNodeWithText("上滑加载更多")
                compose.awaitStable(more)
                assertEquals(Role.Button, more.fetchSemanticsNode().config[SemanticsProperties.Role])
                val bounds = more.getUnclippedBoundsInRoot()
                val idle = more.captureToImage().toPixelMap()
                more.performTouchInput { down(center) }
                try {
                    compose.mainClock.advanceTimeBy(300)
                    val held = more.captureToImage().toPixelMap()
                    assertEquals(bounds, more.getUnclippedBoundsInRoot())
                    val x = idle.width / 2
                    assertEquals("普通主题按压不应覆盖文字上方的留白", eInk, idle[x, 4] != held[x, 4])
                    assertTrue("按压应有可见反馈", (0 until idle.height).any { y ->
                        (idle.width / 3 until 2 * idle.width / 3).any { col -> idle[col, y] != held[col, y] }
                    })
                } finally { more.performTouchInput { up() } }
                val busy = compose.onNodeWithText("正在加载…")
                compose.awaitStable(busy)
                assertEquals(bounds, busy.assertIsNotEnabled().getUnclippedBoundsInRoot())
            }
        } finally {
            MeloraSettings.themeMode.value = theme
            MeloraSettings.eInkMode.value = ink
        }
    }

    @Test fun longFooterKeepsItsHeightAndOnlyAnnouncesTheVisibleLabel() {
        val label = "暂无可显示的歌单，上滑继续查找"
        val loading = mutableStateOf(false)
        compose.setContent {
            MeloraTheme {
                val scale = Density(LocalDensity.current.density, fontScale = 1.5f)
                CompositionLocalProvider(LocalDensity provides scale) {
                    Box(Modifier.size(288.dp, 230.dp)) {
                        LoadMoreFooter(loading.value, label = label) { loading.value = true }
                    }
                }
            }
        }
        val more = compose.onNodeWithText(label)
        compose.awaitStable(more)
        val before = more.getUnclippedBoundsInRoot()
        more.performClick()
        val busy = compose.onNodeWithText("正在加载…")
        compose.awaitStable(busy)
        assertEquals(before, busy.assertIsNotEnabled().getUnclippedBoundsInRoot())
        more.assertDoesNotExist()
    }

    @Test fun filteredFirstPagesRetryTheUnconfirmedCursorAndDoNotPersistLaterPages() {
        show { number ->
            when {
                calls.size == 2 -> throw java.net.SocketTimeoutException()
                number < 3 -> filteredPage(number)
                else -> page(number)
            }
        }
        val more = compose.onNodeWithText("暂无可显示的歌单，上滑继续查找")
        compose.awaitStable(more)
        compose.runOnIdle {
            assertEquals(listOf(1, 2), calls.toList())
            assertEquals(1, OnlineCache.peek<CachedPlaylistPage>(key)?.page)
        }
        more.performClick()
        compose.awaitStable(compose.onNodeWithText("测试歌单 25"))
        compose.runOnIdle {
            assertEquals(listOf(1, 2, 2, 3), calls.toList())
            val cached = checkNotNull(OnlineCache.peek<CachedPlaylistPage>(key))
            assertEquals(3, cached.page)
            assertEquals(12, cached.list.size)
            assertTrue(!cached.hasMore)
        }
        assertNull(runBlocking { OnlineCache.hydratePlaylistFirstPage(context, key) })
    }

    @Test fun aFullyFilteredSecondPageAdvancesToTheLastPageWithinTheSameRequest() {
        show { number -> if (number == 2) filteredPage(number) else page(number) }
        compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
        repeat(6) {
            if (calls.size == 1) list().performTouchInput { swipeUp(durationMillis = 220) }
        }
        compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 3 }
        compose.runOnIdle {
            assertEquals(listOf(1, 2, 3), calls.toList())
            val cached = checkNotNull(OnlineCache.peek<CachedPlaylistPage>(key))
            assertEquals(24, cached.list.size)
            assertTrue(!cached.hasMore)
        }
        val disk = checkNotNull(runBlocking { OnlineCache.hydratePlaylistFirstPage(context, key) })
        assertEquals(1, disk.page)
        assertEquals(12, disk.list.size)
    }

    @Test fun anEmptyViewportWaitsAtTheSkipLimitAndCanContinueBySwipingUp() {
        val lastFiltered = MAX_FILTERED_PAGE_SKIPS + 1
        val firstVisible = lastFiltered + 1
        val original = MeloraSettings.pullToRefresh.value
        MeloraSettings.pullToRefresh.value = true
        try {
            show { number ->
                if (number <= lastFiltered) filteredPage(number) else page(number)
            }
            compose.awaitStable(compose.onNodeWithText("暂无可显示的歌单，上滑继续查找"))
            compose.runOnIdle {
                assertEquals((1..lastFiltered).toList(), calls.toList())
                assertEquals(lastFiltered, OnlineCache.peek<CachedPlaylistPage>(key)?.page)
            }
            list().performTouchInput { swipeUp(durationMillis = 220) }
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == firstVisible }
            compose.runOnIdle {
                assertEquals((1..firstVisible).toList(), calls.toList())
                assertEquals(12, OnlineCache.peek<CachedPlaylistPage>(key)?.list?.size)
            }
        } finally {
            MeloraSettings.pullToRefresh.value = original
        }
    }

    @Test fun offlineCatalogHidesTechnicalDetailsAndRetriesPageOne() {
        show { number ->
            if (calls.size == 1) throw java.net.UnknownHostException("fixture.invalid")
            page(number).copy(hasMore = false)
        }
        compose.awaitStable(compose.onNodeWithText("网络连接失败，请检查网络后重试"))
        compose.onNodeWithText(context.getString(R.string.catalog_retry)).performClick()
        compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
        compose.runOnIdle { assertEquals(listOf(1, 1), calls.toList()) }
    }

    @Test fun swipingCachedRowsDuringInitialRefreshLoadsOnePageAfterRefreshFinishes() {
        runBlocking {
            val first = CachedPlaylistPage(page(1).list, page = 1, hasMore = true)
            assertTrue(OnlineCache.persistPlaylistFirstPage(
                context, key, first, checkNotNull(OnlineCache.capturePageSnapshot(key)),
                System.currentTimeMillis() - PlaylistSort.Hot.cacheTtlMs - 60_000,
            ))
        }
        OnlineCache.clear(key)
        val first = CompletableDeferred<PlaylistPage>()
        val second = CompletableDeferred<PlaylistPage>()
        show { number -> when (number) {
            1 -> first.await()
            2 -> second.await()
            else -> error("unexpected page $number")
        } }
        try {
            compose.waitUntil(5_000) { calls == listOf(1) }
            compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
            swipeToFooter()
            repeat(2) { list().performTouchInput { swipeUp(durationMillis = 220) } }
            compose.runOnIdle { assertEquals(listOf(1), calls.toList()) }

            first.complete(page(1))
            compose.waitUntil(5_000) { calls == listOf(1, 2) }
            compose.onNodeWithText("正在加载…").assertIsDisplayed()
            second.complete(page(2))
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 2 }
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle { assertEquals(listOf(1, 2), calls.toList()) }
        } finally {
            first.complete(page(1))
            second.complete(page(2))
        }
    }

    @Test fun swipingVisibleFirstPageWhileItsSnapshotIsWritingDoesNotLosePagination() {
        val first = CompletableDeferred<PlaylistPage>()
        val second = CompletableDeferred<PlaylistPage>()
        show { number -> when (number) {
            1 -> first.await()
            2 -> second.await()
            else -> error("unexpected page $number")
        } }
        var diskLocked = false
        try {
            compose.waitUntil(5_000) { calls == listOf(1) }
            runBlocking { diskMutex.lock() }
            diskLocked = true
            first.complete(page(1))
            compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
            swipeToFooter()
            compose.runOnIdle { assertEquals(listOf(1), calls.toList()) }

            diskMutex.unlock()
            diskLocked = false
            compose.waitUntil(5_000) { calls == listOf(1, 2) }
            second.complete(page(2))
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 2 }
            compose.runOnIdle { assertEquals(listOf(1, 2), calls.toList()) }
        } finally {
            if (diskLocked) diskMutex.unlock()
            first.complete(page(1))
            second.complete(page(2))
        }
    }

    @Test fun aFailedNextPageWaitsForAnotherSwipeAndThenRetriesTheSamePage() {
        runBlocking {
            val first = CachedPlaylistPage(page(1).list, page = 1, hasMore = true)
            assertTrue(OnlineCache.persistPlaylistFirstPage(
                context, key, first, checkNotNull(OnlineCache.capturePageSnapshot(key)),
                System.currentTimeMillis() - 2 * 60 * 60 * 1_000L,
            ))
        }
        val failure = CompletableDeferred<Unit>()
        show { number ->
            check(number == 2)
            if (calls.size == 1) {
                failure.await()
                throw java.net.SocketTimeoutException("fixture page failure")
            }
            page(2).copy(hasMore = false)
        }
        try {
            compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
            swipeToFooter()
            compose.waitUntil(5_000) { calls == listOf(2) }
            repeat(2) { list().performTouchInput { swipeUp(durationMillis = 220) } }
            compose.runOnIdle { assertEquals(listOf(2), calls.toList()) }
            failure.complete(Unit)
            compose.awaitStable(compose.onNodeWithText("上滑加载更多"))
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle { assertEquals(listOf(2), calls.toList()) }

            list().performTouchInput { swipeUp(durationMillis = 220) }
            compose.waitUntil(5_000) { calls == listOf(2, 2) }
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 2 }
            assertEquals(24, OnlineCache.peek<CachedPlaylistPage>(key)?.list?.size)
            assertNull(OnlineCache.get<CachedPlaylistPage>(key, 60 * 60 * 1_000L))
        } finally { failure.complete(Unit) }
    }

    @Test fun anEmptyRefreshKeepsTheVisibleFirstPage() {
        val previous = MeloraSettings.pullToRefresh.value
        MeloraSettings.pullToRefresh.value = true
        val refresh = CompletableDeferred<PlaylistPage>()
        val first = page(1, count = 1).copy(hasMore = false)
        val cached = CachedPlaylistPage(first.list, page = 1, hasMore = false)
        OnlineCache.put(key, cached)
        try {
            show { number ->
                assertEquals(1, number)
                refresh.await()
            }
            val row = compose.onNodeWithText("测试歌单 1")
            compose.awaitStable(row)
            list().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.9f) }
            compose.waitUntil(5_000) { calls == listOf(1) }
            val busy = compose.onNodeWithContentDescription(context.getString(R.string.refresh_busy))
            compose.awaitStable(busy)
            refresh.complete(first.copy(list = emptyList(), total = 0))
            compose.waitUntil(5_000) { !busy.isDisplayed() }
            row.assertIsDisplayed()
            assertEquals(cached, OnlineCache.peek<CachedPlaylistPage>(key))
        } finally {
            refresh.complete(first)
            MeloraSettings.pullToRefresh.value = previous
        }
    }

    @Test fun aFailedFilteredRefreshKeepsTheOldRowsAndRetriesTheUnconfirmedPage() {
        val original = MeloraSettings.pullToRefresh.value
        MeloraSettings.pullToRefresh.value = true
        val cached = CachedPlaylistPage(page(1, count = 1).list, page = 1, hasMore = false)
        OnlineCache.put(key, cached)
        try {
            show { number -> when (number) {
                1 -> filteredPage(1)
                2 -> {
                    if (calls.count { it == 2 } == 1) throw java.net.SocketTimeoutException()
                    page(2).copy(hasMore = false)
                }
                else -> error("unexpected page $number")
            } }
            val oldRow = compose.onNodeWithText("测试歌单 1")
            compose.awaitStable(oldRow)
            list().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.9f) }
            compose.awaitStable(compose.onNodeWithText("上滑加载更多"))
            oldRow.assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(listOf(1, 2), calls.toList())
                assertEquals(cached, OnlineCache.peek<CachedPlaylistPage>(key))
            }

            list().performTouchInput { swipeUp(durationMillis = 220) }
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 2 }
            compose.runOnIdle {
                assertEquals(listOf(1, 2, 2), calls.toList())
                assertEquals(12, OnlineCache.peek<CachedPlaylistPage>(key)?.list?.size)
            }
            oldRow.assertDoesNotExist()
        } finally {
            MeloraSettings.pullToRefresh.value = original
        }
    }

    @Test fun emptyCategoryKeepsItsListAndRefreshesOnlyAfterAnIntentionalPull() {
        val previous = MeloraSettings.pullToRefresh.value
        MeloraSettings.pullToRefresh.value = true
        val refreshed = CompletableDeferred<PlaylistPage>()
        val expected = page(1, count = 1).copy(hasMore = false)
        val empty = compose.onNodeWithText("该分类暂无歌单")
        val busy = compose.onNodeWithContentDescription(context.getString(R.string.refresh_busy))
        try {
            show { number ->
                assertEquals(1, number)
                if (calls.size == 1) expected.copy(list = emptyList(), total = 0) else refreshed.await()
            }
            compose.awaitStable(empty)
            list().performTouchInput {
                swipeDown(startY = height * 0.3f, endY = height * 0.45f)
                swipeUp()
            }
            compose.runOnIdle { assertEquals(listOf(1), calls.toList()) }

            list().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.9f) }
            compose.waitUntil(5_000) { calls == listOf(1, 1) }
            compose.awaitStable(busy)
            empty.assertIsDisplayed()
            list().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.9f) }
            compose.runOnIdle { assertEquals(listOf(1, 1), calls.toList()) }

            refreshed.complete(expected)
            compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
            empty.assertDoesNotExist()
        } finally {
            refreshed.complete(expected)
            MeloraSettings.pullToRefresh.value = previous
        }
    }

    @Test fun aShortFirstPageFillsEachNewBatchUntilTheListCanScroll() {
        show { number -> when (number) {
            1, 2 -> page(number, count = 1)
            3 -> page(number).copy(total = 60, hasMore = true)
            else -> error("unexpected page $number")
        } }

        // 前两页合并后仍只有一行，补页不能只依赖网格行数改变。
        compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 3 }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(listOf(1, 2, 3), calls.toList())
            val snapshot = checkNotNull(OnlineCache.peek<CachedPlaylistPage>(key))
            assertEquals(14, snapshot.list.size)
            assertTrue(snapshot.hasMore)
        }
    }

    @Test fun aFailedShortPageRetriesOnlyAfterAnUpwardSwipe() {
        val original = MeloraSettings.pullToRefresh.value
        MeloraSettings.pullToRefresh.value = true
        try {
            show { number -> when (number) {
                1 -> page(number, count = 1)
                2 -> {
                    if (calls.count { it == 2 } == 1) throw java.net.SocketTimeoutException("fixture page failure")
                    page(number, count = 1)
                }
                3 -> page(number).copy(total = 60, hasMore = true)
                else -> error("unexpected page $number")
            } }

            compose.waitUntil(5_000) { PlaybackController.state.value.message == "请求超时，请稍后重试" }
            compose.awaitStable(compose.onNodeWithText("上滑加载更多"))
            // 先下拉一小段，超过触摸阈值且不到刷新阈值。
            list().performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.39f) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle { assertEquals(listOf(1, 2), calls.toList()) }

            // 短距离上滑只验证重试，避免快速甩动真的滚到第三页末尾。
            list().performTouchInput { swipeUp(startY = height * 0.6f, endY = height * 0.5f, durationMillis = 300) }
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 3 }
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle {
                assertEquals(listOf(1, 2, 2, 3), calls.toList())
                assertEquals(14, OnlineCache.peek<CachedPlaylistPage>(key)?.list?.size)
            }
        } finally {
            MeloraSettings.pullToRefresh.value = original
        }
    }

    @Test fun oneDragCanLoadTwoQuickPagesWithoutLiftingTheFinger() {
        OnlineCache.put(key, CachedPlaylistPage(page(1, count = 6).list, page = 1, hasMore = true))
        show { number -> when (number) {
            2 -> page(number, count = 2)
            3 -> page(number)
            else -> error("unexpected page $number")
        } }
        compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
        compose.runOnIdle { assertTrue(calls.isEmpty()) }

        list().performTouchInput { down(Offset(center.x, height * 0.95f)) }
        try {
            list().performTouchInput {
                moveTo(Offset(center.x, height * 0.35f), delayMillis = 160)
            }
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 2 }
            // 新增一行把当前批次的页脚推到视口外，不能借上一批布局直接请求第三页。
            compose.runOnIdle { assertEquals(listOf(2), calls.toList()) }

            // 不抬手，继续向上拖到新页脚；续页不能依赖另一轮 down/up。
            list().performTouchInput {
                moveTo(Offset(center.x, height * 0.02f), delayMillis = 160)
            }
            compose.waitUntil(5_000) { OnlineCache.peek<CachedPlaylistPage>(key)?.page == 3 }
            compose.runOnIdle {
                assertEquals(listOf(2, 3), calls.toList())
                assertEquals(20, OnlineCache.peek<CachedPlaylistPage>(key)?.list?.size)
            }
        } finally { list().performTouchInput { up() } }
        compose.runOnIdle { assertEquals(listOf(2, 3), calls.toList()) }
    }

    @Test fun everyPlatformCanSwipeThroughFilteredRowsToTheLastPageWithoutTapping() {
        val platforms = listOf("kw", "wy", "kg", "tx", "mg")
        val keys = platforms.associateWith { resetPage(it, playlistSorting(it, tag, 0).selected.id, tag) }
        showCatalog(showFilter = false) { source, _, _, number ->
            val result = page(number, source, "$source 歌单")
            when {
                number != 2 -> result
                source == "mg" -> result.copy(list = page(1, source, "$source 歌单").list + result.list.take(6))
                else -> result.copy(list = result.list.drop(1) + result.list.last())
            }
        }
        for (source in platforms) {
            compose.runOnIdle { MeloraSettings.updatePlaylistPlatform(source) }
            compose.awaitStable(compose.onNodeWithText("$source 歌单 1"))
            val cacheKey = keys.getValue(source)
            fun currentPage() = OnlineCache.peek<CachedPlaylistPage>(cacheKey)?.page ?: 0
            repeat(12) {
                if (currentPage() < 3) list().performTouchInput { swipeUp(durationMillis = 180) }
            }
            compose.waitUntil(5_000) { currentPage() == 3 }
            list().performTouchInput { swipeUp() }
            compose.runOnIdle {
                val last = checkNotNull(OnlineCache.peek<CachedPlaylistPage>(cacheKey))
                assertEquals(if (source == "mg") 30 else 35, last.list.size)
                assertTrue(!last.hasMore)
                assertEquals(listOf(1, 2, 3), catalogCalls.filter { it.source == source }.map { it.page })
            }
        }
    }

    @Test fun slowCategoryChangeNeverExposesTheLightCanvasBetweenTwoDarkCovers() {
        val theme = MeloraSettings.themeMode.value
        val ink = MeloraSettings.eInkMode.value
        val response = CompletableDeferred<PlaylistPage>()
        val nextTag = "$tag-next"
        resetPage("kw", "hot", nextTag)
        // 缺图时的深色封面是确定的，不依赖网络、解码速度或图片缓存。
        fun darkPage(prefix: String) = page(1, prefix = prefix, count = 4).copy(hasMore = false).also {
            it.list.forEach { card -> card.raw.remove("img") }
        }
        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            OnlineCache.put(key, CachedPlaylistPage(darkPage("原分类").list, page = 1, hasMore = false))
            showCatalog(showFilter = false) { _, _, category, number ->
                check(category == nextTag && number == 1)
                response.await()
            }
            val card = compose.onNode(hasText("原分类 1") and hasClickAction())
            compose.awaitStable(card)
            val root = compose.onRoot()
            val (bounds, window) = compose.boundsInSameFrame(card, root)
            val x = (bounds.left + bounds.width * 0.25f - window.left).toInt()
            val y = (bounds.top + bounds.height * 0.25f - window.top).toInt()
            fun checkFrame() {
                val pixel = root.captureToImage().toPixelMap()[x, y]
                assertTrue("切分类时露出了浅色底板 $pixel", maxOf(pixel.red, pixel.green, pixel.blue) < 0.32f)
            }
            checkFrame()
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { MeloraSettings.updatePlaylistTag(nextTag, "下一分类") }
            compose.mainClock.advanceTimeBy(650)
            checkFrame()
            list().assertDoesNotExist()
            response.complete(darkPage("新分类"))
            repeat(10) {
                compose.mainClock.advanceTimeBy(32)
                checkFrame()
            }
            compose.mainClock.autoAdvance = true
            compose.awaitStable(compose.onNode(hasText("新分类 1") and hasClickAction()))
            compose.onNodeWithText("原分类 1", useUnmergedTree = true).assertDoesNotExist()
            assertEquals(listOf(PageRequest("kw", "hot", nextTag, 1)), catalogCalls.toList())
        } finally {
            compose.mainClock.autoAdvance = true
            response.cancel()
            MeloraSettings.themeMode.value = theme
            MeloraSettings.eInkMode.value = ink
        }
    }

    @Test fun retainedCardsIgnoreTapsAndSwipesDuringPlatformSwitch() {
        val first = CachedPlaylistPage(page(1, count = 6).list, page = 1, hasMore = true)
        OnlineCache.put(key, first)
        resetPage("tx", "hot", tag)
        val request = PageRequest("tx", "hot", tag, 1)
        val response = CompletableDeferred<PlaylistPage>()
        val replacement = page(1, "tx", "QQ 歌单", count = 1).copy(hasMore = false)
        showCatalog(showFilter = false) { source, _, _, number ->
            if (source == "tx" && number == 1) response.await() else page(number, source)
        }

        val oldLabel = compose.onNodeWithText("测试歌单 1", useUnmergedTree = true)
        compose.awaitStable(oldLabel)
        val root = compose.onRoot()
        val (oldBounds, viewport, rootBounds) = compose.boundsInSameFrame(oldLabel, list(), root)
        try {
            compose.mainClock.autoAdvance = false
            switchPlatformWithPausedClock("tx")
            compose.waitUntil(5_000) { request in catalogCalls }
            oldLabel.assertIsDisplayed()
            compose.onNodeWithText("测试歌单 1").assertDoesNotExist()
            list().assertDoesNotExist()

            val body = viewport.translate(-rootBounds.topLeft)
            root.performTouchInput {
                click(oldBounds.center - rootBounds.topLeft)
                swipe(
                    Offset(body.center.x, body.top + body.height * 0.9f),
                    Offset(body.center.x, body.top + body.height * 0.2f),
                )
            }
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("collection-song-list", useUnmergedTree = true).assertDoesNotExist()
            assertEquals(oldBounds, compose.boundsInSameFrame(oldLabel.assertIsDisplayed()).single())
        } finally {
            response.complete(replacement)
            compose.mainClock.autoAdvance = true
        }

        compose.awaitStable(compose.onNode(hasText("QQ 歌单 1") and hasClickAction()))
        oldLabel.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(request), catalogCalls.toList())
            assertEquals(first, OnlineCache.peek<CachedPlaylistPage>(key))
        }
    }

    @Test fun rapidPlatformSwitchKeepsTheCachedDestinationWhenThePreviousResponseArrives() {
        OnlineCache.put(key, CachedPlaylistPage(page(1, count = 1).list, page = 1, hasMore = false))
        val pendingKey = resetPage("tx", "hot", tag)
        val destinationKey = resetPage("kg", "hot", tag)
        val cached = CachedPlaylistPage(page(1, "kg", "缓存歌单", count = 1).list, page = 1, hasMore = false)
        OnlineCache.put(destinationKey, cached)
        val request = PageRequest("tx", "hot", tag, 1)
        val response = CompletableDeferred<PlaylistPage>()
        val returned = CompletableDeferred<Unit>()
        val latePage = page(1, "tx", "迟到歌单", count = 1).copy(hasMore = false)
        showCatalog(showFilter = false) { source, _, _, number ->
            check(source == "tx" && number == 1)
            try { withContext(NonCancellable) { response.await() } }
            finally { returned.complete(Unit) }
        }

        try {
            compose.awaitStable(compose.onNodeWithText("测试歌单 1"))
            compose.mainClock.autoAdvance = false
            switchPlatformWithPausedClock("tx")
            compose.waitUntil(5_000) { request in catalogCalls }
            switchPlatformWithPausedClock("kg")
            compose.mainClock.autoAdvance = true

            val destination = compose.onNodeWithText("缓存歌单 1")
            compose.awaitStable(destination)
            response.complete(latePage)
            compose.waitUntil(5_000) { returned.isCompleted }
            destination.assertIsDisplayed()
            compose.onNodeWithText("迟到歌单 1", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(request), catalogCalls.toList())
                assertEquals(cached, OnlineCache.peek<CachedPlaylistPage>(destinationKey))
                assertNull(OnlineCache.peek<CachedPlaylistPage>(pendingKey))
            }
        } finally {
            response.complete(latePage)
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun kugouSortClickStartsPageOneAndRejectsThePreviousSortsLateNextPage() {
        MeloraSettings.updatePlaylistPlatform("kg")
        val hotKey = resetPage("kg", "hot", tag)
        val newKey = resetPage("kg", "new", tag)
        val oldPage = CompletableDeferred<PlaylistPage>()
        val oldFinished = CompletableDeferred<Unit>()
        showCatalog { source, sort, category, number ->
            check(source == "kg" && category == tag)
            if (sort == "hot" && number == 2) {
                try { withContext(NonCancellable) { oldPage.await() } }
                finally { oldFinished.complete(Unit) }
            } else page(number, source, if (sort == "new") "最新歌单" else "热门歌单")
        }
        try {
            compose.awaitStable(compose.onNodeWithText("热门歌单 1"))
            compose.onNodeWithText("最热").assertIsSelected()
            swipeToFooter()
            compose.waitUntil(5_000) { catalogCalls.size == 2 }
            compose.onNodeWithText("最新").performClick()
            compose.awaitStable(compose.onNodeWithText("最新歌单 1"))
            compose.onNodeWithText("最新").assertIsSelected()
            compose.runOnIdle {
                assertEquals(listOf(
                    PageRequest("kg", "hot", tag, 1),
                    PageRequest("kg", "hot", tag, 2),
                    PageRequest("kg", "new", tag, 1),
                ), catalogCalls.toList())
                assertEquals(1, MeloraSettings.playlistSort.value)
            }

            oldPage.complete(page(2, "kg", "热门歌单"))
            compose.waitUntil(5_000) { oldFinished.isCompleted }
            compose.runOnIdle {
                assertEquals(1, OnlineCache.peek<CachedPlaylistPage>(hotKey)?.page)
                val newest = checkNotNull(OnlineCache.peek<CachedPlaylistPage>(newKey))
                assertEquals(1, newest.page)
                assertTrue(newest.list.all { it.name.startsWith("最新歌单") })
            }
            compose.onNodeWithText("最新歌单 1").assertIsDisplayed()
        } finally { oldPage.complete(page(2, "kg", "热门歌单")) }
    }

    @Test fun kuwoCategoryHidesSortingAndReturningToAllRestoresTheNewPreference() {
        MeloraSettings.updatePlaylistTag("", "全部歌单")
        MeloraSettings.updatePlaylistSort(1)
        resetPage("kw", "new", "")
        resetPage("kw", "hot", tag)
        showCatalog { source, sort, _, number ->
            page(number, source, if (sort == "new") "最新歌单" else "分类歌单")
        }

        compose.awaitStable(compose.onNodeWithText("最新歌单 1"))
        compose.onNodeWithText("最新").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle { MeloraSettings.updatePlaylistTag(tag, "分类测试") }
        compose.awaitStable(compose.onNodeWithText("分类歌单 1"))
        compose.onNodeWithText("最新").assertDoesNotExist()
        compose.onNodeWithText("最热").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, MeloraSettings.playlistSort.value)
            MeloraSettings.updatePlaylistTag("", "全部歌单")
        }
        compose.awaitStable(compose.onNodeWithText("最新歌单 1"))
        compose.onNodeWithText("最新").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(PageRequest("kw", "new", "", 1), PageRequest("kw", "hot", tag, 1)), catalogCalls.toList())
            assertEquals(1, MeloraSettings.playlistSort.value)
        }
    }

    @Test fun platformChangesUseTheAvailableDefaultAndKeepTheSavedNewPreference() {
        MeloraSettings.updatePlaylistPlatform("kg")
        MeloraSettings.updatePlaylistTag("", "全部歌单")
        MeloraSettings.updatePlaylistSort(1)
        resetPage("kg", "new", "")
        resetPage("tx", "hot", "")
        resetPage("mg", "recommend", "")
        showCatalog { source, _, _, number -> page(number, source, "$source 歌单") }

        compose.awaitStable(compose.onNodeWithText("kg 歌单 1"))
        for (source in listOf("tx", "mg")) {
            compose.runOnIdle { MeloraSettings.updatePlaylistPlatform(source) }
            compose.awaitStable(compose.onNodeWithText("$source 歌单 1"))
            compose.onNodeWithText("最新").assertDoesNotExist()
            compose.onNodeWithText("最热").assertDoesNotExist()
            compose.runOnIdle { assertEquals(1, MeloraSettings.playlistSort.value) }
        }
        compose.runOnIdle { MeloraSettings.updatePlaylistPlatform("kg") }
        compose.awaitStable(compose.onNodeWithText("kg 歌单 1"))
        compose.onNodeWithText("最新").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(
                PageRequest("kg", "new", "", 1),
                PageRequest("tx", "hot", "", 1),
                PageRequest("mg", "recommend", "", 1),
            ), catalogCalls.toList())
        }
    }

    private fun show(load: suspend (Int) -> PlaylistPage) {
        showCatalog(showFilter = false) { source, sort, category, number ->
            check(source == "kw" && sort == "hot" && category == tag)
            calls += number
            load(number)
        }
    }

    private fun showCatalog(
        showFilter: Boolean = true,
        load: suspend (String, String, String, Int) -> PlaylistPage,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                MeloraTheme {
                    // 固定内容视口，避免不同系统导航栏削减同一次手势能达到的行数。
                    if (mounted.value) Box(
                        Modifier.size(350.dp, 440.dp)
                            .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                    ) {
                        PlaylistsScreen(
                            primaryHeader = { if (showFilter) PlaylistTopBarFilter(onOpenPlatformPicker = {}) },
                            loadPage = { _, source, sort, category, number ->
                                catalogCalls += PageRequest(source, sort, category, number)
                                load(source, sort, category, number)
                            },
                        )
                    }
                }
            }
        }
    }

    private fun list() = compose.onNode(hasScrollToIndexAction())

    private fun switchPlatformWithPausedClock(source: String) {
        compose.runOnIdle { MeloraSettings.updatePlaylistPlatform(source) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
    }

    private fun swipeToFooter() {
        repeat(12) {
            if (compose.onNodeWithText("上滑加载更多").isDisplayed() ||
                compose.onNodeWithText("正在加载…").isDisplayed()) return
            list().performTouchInput { swipeUp(durationMillis = 220) }
        }
        compose.onNodeWithText("上滑加载更多").assertIsDisplayed()
    }

    private fun resetPage(source: String, sort: String, category: String): String =
        "playlists.$source.$sort.$category".also { cacheKeys += it; OnlineCache.clear(it) }

    private data class PageRequest(val source: String, val sort: String, val category: String, val page: Int)

    private fun page(number: Int, source: String = "kw", prefix: String = "测试歌单", count: Int = 12): PlaylistPage = PlaylistPage(
        list = ((number - 1) * 12 + 1..(number - 1) * 12 + count).map { index ->
            OnlinePlaylist(JSONObject().put("source", source).put("id", "$tag-$source-$prefix-$index")
                .put("name", "$prefix $index").put("img", "file:///pagination-fixture.jpg"))
        },
        total = 36, page = number, pageSize = 12, hasMore = number < 3,
    )

    private fun filteredPage(number: Int) = page(number).copy(
        list = emptyList(), total = 144, hasMore = true,
    )

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "playlist-pagination-").toFile()
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
    }
}
