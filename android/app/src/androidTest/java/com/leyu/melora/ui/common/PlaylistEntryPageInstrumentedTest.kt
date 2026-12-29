package com.leyu.melora.ui.common

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PLAYLIST_DETAIL_TTL_MS
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.songPageCodec
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlaylistEntryPageInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val testContext = FixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
    private val playlist = OnlinePlaylist(JSONObject()
        .put("source", "kw").put("id", "playlist-entry-${System.nanoTime()}")
        .put("name", "首屏测试歌单").put("img", "file:///catalog-test.jpg"))
    private val entryKey = OnlineRepository.playlistEntryPageKey(playlist)
    private val detailKey = "playlistDetail.${playlist.source}.${playlist.id}"

    @After fun cleanup() {
        OnlineCache.clear(entryKey)
        OnlineCache.clear(detailKey)
        runBlocking { OnlineCache.clearDisk(testContext) }
        testContext.root.deleteRecursively()
    }

    @Test fun detailsCanUseThePageAlreadyFetchedForCardPlayback() {
        val firstPlayable = page(2, song("second", "第二页首个可播歌曲"))
        OnlineCache.put(entryKey, firstPlayable)
        show()
        compose.awaitStable(compose.onNodeWithText("第二页首个可播歌曲"))
        assertSame(firstPlayable, OnlineCache.peek<SongPage>(detailKey))
    }

    @Test fun openingDetailsKeepsPreviouslyLoadedRowsAndDoesNotExpandTheCardQueue() {
        val first = song("first", "首段测试歌曲")
        val firstPlayable = page(1, first)
        val loaded = page(2, first, song("second", "之前浏览加载的歌曲"))
        OnlineCache.put(entryKey, firstPlayable)
        OnlineCache.put(detailKey, loaded)
        show()
        val laterSong = compose.onNodeWithText("之前浏览加载的歌曲")
        compose.awaitStable(laterSong)
        laterSong.assertIsDisplayed()
        assertSame(firstPlayable, OnlineCache.peek<SongPage>(entryKey))
        assertSame(loaded, OnlineCache.peek<SongPage>(detailKey))
    }

    @Test fun filteredPageIsRememberedWhenTheNextRequestFails() {
        val requests = CopyOnWriteArrayList<Int>()
        val first = firstPage("歌单续页").copy(total = 36, allPage = 3)
        showWithLoader(mutableStateOf(true)) { number ->
            requests += number
            when (number) {
                1 -> first
                2 -> SongPage(emptyList(), total = 36, page = 2, allPage = 3, rawCount = 12)
                3 -> {
                    if (requests.count { it == 3 } == 1) throw java.net.SocketTimeoutException()
                    SongPage(listOf(first.list.last(), song("end", "末页唯一新曲")), total = 36, page = 3, allPage = 3)
                }
                else -> error("不应请求第 $number 页")
            }
        }
        val list = compose.onNodeWithTag("collection-song-list")
        compose.awaitStable(compose.onNodeWithText("歌单续页 1"))
        repeat(8) {
            if (requests.lastOrNull() != 3) {
                list.performTouchInput { swipeUp(durationMillis = 240) }
                compose.waitForIdle()
            }
        }
        assertEquals(listOf(1, 2, 3), requests.toList())
        compose.awaitStable(compose.onNodeWithText("上滑加载更多"))
        compose.runOnIdle {
            assertEquals(2, OnlineCache.peek<SongPage>(detailKey)?.page)
            PlaybackController.consumeMessage()
        }
        list.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { OnlineCache.peek<SongPage>(detailKey)?.page == 3 }
        list.performTouchInput { swipeUp() }
        compose.awaitStable(compose.onNodeWithText("末页唯一新曲"))
        compose.runOnIdle {
            assertEquals(listOf(1, 2, 3, 3), requests.toList())
            assertEquals(13, OnlineCache.peek<SongPage>(detailKey)?.list?.size)
            assertEquals(1, OnlineCache.peek<SongPage>(entryKey)?.page)
        }
        compose.onNodeWithText("上滑加载更多").assertDoesNotExist()
    }

    @Test fun coldStartRestoresPersistedFirstPageFromDisk() {
        val persisted = page(1, song("disk-song", "磁盘恢复的歌单曲目"))
        runBlocking {
            val token = checkNotNull(OnlineCache.capturePageSnapshot(entryKey))
            assertTrue(OnlineCache.persist(testContext, entryKey, persisted, token, System.currentTimeMillis(), songPageCodec))
        }
        OnlineCache.clear(entryKey)
        OnlineCache.clear(detailKey)
        show()
        compose.awaitStable(compose.onNodeWithText("磁盘恢复的歌单曲目"))
    }

    @Test fun automaticReplyCannotDismissAnInFlightManualRefresh() {
        checkRefreshReplacement(releaseAutomaticFirst = true)
    }

    @Test fun lateAutomaticFailureCannotReplaceASuccessfulManualRefresh() {
        checkRefreshReplacement(releaseAutomaticFirst = false)
    }

    @Test fun leavingDetailsCancelsTheUnobservedRequestAndKeepsTheCachedRows() = runBlocking {
        val cached = seedExpiredPage()
        val visible = mutableStateOf(true)
        val requested = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<SongPage>()
        showWithLoader(visible) { page ->
            check(page == 1)
            withContext(NonCancellable) {
                requested.complete(Unit)
                reply.await()
            }
        }
        try {
            compose.waitUntil(5_000) { requested.isCompleted }
            val flight = checkNotNull(OnlineCache.pendingRefresh<SongPage>(entryKey))
            compose.runOnIdle { visible.value = false }
            compose.waitUntil(5_000) { OnlineCache.pendingRefresh<SongPage>(entryKey) == null }
            reply.complete(firstPage("离页后返回"))
            withTimeout(5_000) { flight.join() }
            assertTrue(flight.isCancelled)
            assertSame(cached, OnlineCache.peek<SongPage>(entryKey))
            assertNull(OnlineCache.peek<SongPage>(detailKey))
        } finally {
            reply.complete(firstPage("离页后返回"))
        }
    }

    private fun checkRefreshReplacement(releaseAutomaticFirst: Boolean) = runBlocking {
        val cached = seedExpiredPage()
        val pullBefore = MeloraSettings.pullToRefresh.value
        val calls = AtomicInteger()
        val replies = List(2) { CompletableDeferred<SongPage>() }
        val visible = mutableStateOf(true)
        MeloraSettings.pullToRefresh.value = true
        PlaybackController.consumeMessage()
        try {
            showWithLoader(visible) { page ->
                check(page == 1)
                val reply = replies[calls.getAndIncrement()]
                withContext(NonCancellable) { reply.await() }
            }
            compose.awaitStable(compose.onNodeWithText("过期缓存 1"))
            compose.waitUntil(5_000) { calls.get() == 1 }
            // 卡片或另一处详情可能仍在等待自动请求。模拟一个共享读取者，让迟到的响应实际返回。
            val automatic = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching {
                    OnlineCache.refresh<SongPage>(entryKey, PLAYLIST_DETAIL_TTL_MS) {
                        error("已有自动请求，应当合并读取")
                    }
                }
            }

            pullToRefresh()
            val refreshing = compose.onNodeWithContentDescription(testContext.getString(R.string.refresh_busy))
            compose.waitUntil(5_000) { refreshing.isDisplayed() && calls.get() == 2 }
            if (releaseAutomaticFirst) {
                replies[0].complete(firstPage("迟到的自动请求"))
                val stale = withTimeout(5_000) { automatic.await().getOrThrow() }
                assertEquals("迟到的自动请求 1", stale.list.first().name)
                refreshing.assertIsDisplayed()
                compose.onNodeWithText("过期缓存 1").assertIsDisplayed()
                compose.onNodeWithText("迟到的自动请求 1").assertDoesNotExist()
                assertSame(cached, OnlineCache.peek<SongPage>(entryKey))
            }

            val manual = firstPage("手动刷新")
            replies[1].complete(manual)
            compose.awaitStable(compose.onNodeWithText("手动刷新 1"))
            compose.waitUntil(5_000) { !refreshing.isDisplayed() }
            if (!releaseAutomaticFirst) {
                replies[0].completeExceptionally(IllegalStateException("迟到的自动请求失败"))
                val failure = withTimeout(5_000) { automatic.await().exceptionOrNull() }
                assertEquals("迟到的自动请求失败", failure?.message)
            }
            assertSame(manual, OnlineCache.peek<SongPage>(entryKey))
            assertSame(manual, OnlineCache.peek<SongPage>(detailKey))
            compose.onNodeWithText("手动刷新 1").assertIsDisplayed()
            compose.onNodeWithText("过期缓存 1").assertDoesNotExist()
            assertNull(PlaybackController.state.value.message)
            assertEquals(2, calls.get())
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            replies.forEach { it.complete(firstPage("测试收尾")) }
            MeloraSettings.pullToRefresh.value = pullBefore
            PlaybackController.consumeMessage()
        }
    }

    private suspend fun seedExpiredPage(): SongPage {
        val token = checkNotNull(OnlineCache.capturePageSnapshot(entryKey))
        assertTrue(OnlineCache.persist(
            testContext, entryKey, firstPage("过期缓存"), token,
            System.currentTimeMillis() - PLAYLIST_DETAIL_TTL_MS - 1_000L, songPageCodec,
        ))
        val hydrated = checkNotNull(OnlineCache.hydrate(testContext, entryKey, songPageCodec))
        assertNull(OnlineCache.get<SongPage>(entryKey, PLAYLIST_DETAIL_TTL_MS))
        return hydrated
    }

    private fun firstPage(label: String): SongPage {
        val songs = (1..12).map { song("$label-$it", "$label $it") }
        return SongPage(songs, total = songs.size, page = 1, allPage = 1)
    }

    private fun showWithLoader(
        visible: State<Boolean>,
        load: suspend (Int) -> SongPage,
    ) = compose.setContent {
        if (visible.value) CompositionLocalProvider(LocalContext provides testContext) {
            MeloraTheme {
                Box(Modifier.size(350.dp, 480.dp)) {
                    SongListStateProvider {
                        PlaylistDetailPage(
                            playlist, onBack = {}, modifier = Modifier, emptyHint = "暂无歌曲",
                            loadBookPage = null, standalone = false,
                            loadPlaylistPage = { _, _, page -> load(page) },
                        )
                    }
                }
            }
        }
    }

    private fun pullToRefresh() {
        val list = compose.onNodeWithTag("collection-song-list")
        val bounds = compose.awaitStable(list)
        val axis = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals("下拉应从列表顶端开始，范围 $bounds", 0f, compose.runOnIdle { axis.value() }, 0.1f)
        list.performTouchInput {
            down(Offset(center.x, height * 0.25f))
            repeat(14) { moveBy(Offset(0f, height * 0.05f), 20L) }
        }
        try {
            compose.onNodeWithContentDescription(testContext.getString(R.string.refresh_release)).assertExists()
        } finally {
            list.performTouchInput { advanceEventTime(160L); up() }
        }
    }

    private fun show() = compose.setContent {
        CompositionLocalProvider(LocalContext provides testContext) {
            MeloraTheme { SongListStateProvider { PlaylistDetailContent(playlist, onBack = {}) } }
        }
    }

    private fun page(number: Int, vararg songs: OnlineSong) =
        SongPage(songs.toList(), total = 2, page = number, allPage = 2)

    private fun song(id: String, name: String) = OnlineSong(JSONObject()
        .put("source", playlist.source).put("songmid", id).put("name", name)
        .put("img", "file:///catalog-song.jpg"))

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        val root: File = Files.createTempDirectory(base.cacheDir.toPath(), "playlist-entry-").toFile()
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
    }
}
