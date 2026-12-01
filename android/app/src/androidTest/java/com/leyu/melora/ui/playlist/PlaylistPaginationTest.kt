package com.leyu.melora.ui.playlist

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.CachedPlaylistPage
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.PlaylistPage
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 在真实歌单主页面滑动；延迟仅由测试控制，不访问在线目录。 */
class PlaylistPaginationTest {
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(testTimeout = 60.seconds))
    private val tag = "pagination-${System.nanoTime()}"
    private val key = "playlists.kw.hot.$tag"
    private val mounted = mutableStateOf(true)
    private val calls = CopyOnWriteArrayList<Int>()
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
            if (PlaybackController.state.value.message == "fixture page failure") PlaybackController.consumeMessage()
        }
        MeloraSettings.updatePlaylistPlatform(originalPlatform)
        MeloraSettings.updatePlaylistTag(originalTag, originalTagName)
        MeloraSettings.updatePlaylistSort(originalSort)
        OnlineCache.clear(key)
        runBlocking { diskMutex.withLock { context.root.deleteRecursively() } }
    }

    @Test fun swipingCachedRowsDuringInitialRefreshLoadsOnePageAfterRefreshFinishes() {
        runBlocking {
            val first = CachedPlaylistPage(page(1).list, page = 1, hasMore = true)
            assertTrue(OnlineCache.persistPlaylistFirstPage(
                context, key, first, checkNotNull(OnlineCache.capturePageSnapshot(key)),
                System.currentTimeMillis() - OnlineCache.CATALOG_TTL_MS - 60_000,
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
        OnlineCache.put(key, CachedPlaylistPage(page(1).list, page = 1, hasMore = true))
        val failure = CompletableDeferred<Unit>()
        show { number ->
            check(number == 2)
            if (calls.size == 1) {
                failure.await()
                throw IOException("fixture page failure")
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
        } finally { failure.complete(Unit) }
    }

    private fun show(load: suspend (Int) -> PlaylistPage) {
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                MeloraTheme {
                    if (mounted.value) Box(Modifier.size(350.dp, 440.dp)) {
                        PlaylistsScreen(loadPage = { _, source, sort, category, number ->
                            check(source == "kw" && sort == "hot" && category == tag)
                            calls += number
                            load(number)
                        })
                    }
                }
            }
        }
    }

    private fun list() = compose.onNode(hasScrollToIndexAction())

    private fun swipeToFooter() {
        repeat(12) {
            if (compose.onNodeWithText("上滑加载更多").isDisplayed() ||
                compose.onNodeWithText("正在加载…").isDisplayed()) return
            list().performTouchInput { swipeUp(durationMillis = 220) }
        }
        compose.onNodeWithText("上滑加载更多").assertIsDisplayed()
    }

    private fun page(number: Int): PlaylistPage = PlaylistPage(
        list = ((number - 1) * 12 + 1..number * 12).map { index ->
            OnlinePlaylist(JSONObject().put("source", "kw").put("id", "$tag-$index")
                .put("name", "测试歌单 $index").put("img", "file:///pagination-fixture.jpg"))
        },
        total = 36, page = number, pageSize = 12, hasMore = number < 3,
    )

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "playlist-pagination-").toFile()
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
    }
}
