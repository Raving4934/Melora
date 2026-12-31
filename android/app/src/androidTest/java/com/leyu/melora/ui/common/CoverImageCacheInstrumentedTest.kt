package com.leyu.melora.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.leyu.melora.CoverCacheLifecycle
import com.leyu.melora.MeloraApplication
import com.leyu.melora.playback.BudgetImageCache
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.CoverRefresh
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sharedNetworkClient
import com.leyu.melora.ui.discover.DiscoverPlaylistRow
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 用实际生产加载器/列表封面与真实 HTTP 计数区分下载、磁盘解码和内存命中。 */
@OptIn(DelicateCoilApi::class)
@RunWith(AndroidJUnit4::class)
class CoverImageCacheInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun memoryDiskAndReopenedLoaderDoNotDownloadStableUrlsAgain(): Unit = runBlocking {
        Fixture(context).use { fixture ->
            val urls = (0 until 16).map { fixture.server.url(it) }
            suspend fun load(url: String): DataSource {
                val result = fixture.loader.execute(ImageRequest.Builder(context).data(url).size(84).build())
                assertTrue("图片必须加载成功：$result", result is SuccessResult)
                return (result as SuccessResult).dataSource
            }
            for (url in urls) assertEquals(DataSource.NETWORK, load(url))
            assertEquals(16, fixture.server.requests.get())
            Log.i(TAG, "first-pass requests=16 bytes=${fixture.server.bytes.get()}")
            for (url in urls) assertEquals(DataSource.MEMORY_CACHE, load(url))
            assertEquals(16, fixture.server.requests.get())
            fixture.loader.memoryCache!!.clear()
            for (url in urls) assertEquals(DataSource.DISK, load(url))
            assertEquals(16, fixture.server.requests.get())
            fixture.reopen()
            for (url in urls) assertEquals(DataSource.DISK, load(url))
            assertEquals(16, fixture.server.requests.get())
            Log.i(TAG, "repeat=MEMORY_CACHE; memory-cleared=DISK; reopened=DISK; extra-http=0")
            assertEquals(DataSource.NETWORK, load(urls.first() + "?token=changed"))
            assertEquals(17, fixture.server.requests.get())
            Log.i(TAG, "changed-url-same-bytes=NETWORK; extra-http=1 (URL cache key)")
        }
    }

    @Test fun hiddenUiShrinksCacheAndRestartRestoresBudgetWithoutRedownloading(): Unit = runBlocking {
        Fixture(context).use { fixture ->
            val request = ImageRequest.Builder(context).data(fixture.server.url(1)).size(84).build()
            val first = fixture.loader.execute(request) as SuccessResult
            assertEquals(DataSource.NETWORK, first.dataSource)
            val cache = checkNotNull(fixture.loader.memoryCache)
            val foreground = cache.maxSize
            val scenario = compose.activityRule.scenario
            val previous = SingletonImageLoader.get(context)
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                scenario.onActivity { it.lifecycle.addObserver(CoverCacheLifecycle) }
                repeat(2) {
                    scenario.moveToState(Lifecycle.State.STARTED)
                    assertEquals("可见但失焦时不缩减缓存", foreground, cache.maxSize)
                    scenario.moveToState(Lifecycle.State.CREATED)
                    assertEquals(foreground / 8, cache.maxSize)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    assertEquals(foreground, cache.maxSize)
                    val resumed = fixture.loader.execute(request) as SuccessResult
                    assertEquals(DataSource.MEMORY_CACHE, resumed.dataSource)
                }
            } finally {
                SingletonImageLoader.setUnsafe(previous)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { it.lifecycle.removeObserver(CoverCacheLifecycle) }
            }
            assertEquals(1, fixture.server.requests.get())
        }
    }

    @Test fun concurrentSizesDownloadOnceAndEmbeddedCoverUsesOriginalBytes(): Unit = runBlocking {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            val url = fixture.server.url(1)
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                val results = List(6) { i ->
                    async(Dispatchers.IO) {
                        fixture.loader.execute(ImageRequest.Builder(context).data(url)
                            .size(if (i % 2 == 0) 24 else 64).build())
                    }
                }.awaitAll()
                assertTrue(results.all { it is SuccessResult })
                assertEquals(1, fixture.server.requests.get())
                fixture.loader.memoryCache!!.clear()
                assertArrayEquals(fixture.server.png, CoverLoader.fetchBytes(context, url, sharedNetworkClient))
                assertEquals(1, fixture.server.requests.get())
                // 身份参数变化时即使返回的图片相同，也不使用另一个 URL 的缓存。
                assertArrayEquals(fixture.server.png,
                    CoverLoader.fetchBytes(context, "$url?token=other", sharedNetworkClient))
                assertEquals(2, fixture.server.requests.get())
                fixture.loader.diskCache!!.clear()
                assertArrayEquals(fixture.server.png, CoverLoader.fetchBytes(context, url, sharedNetworkClient))
                assertEquals(3, fixture.server.requests.get())
            } finally {
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    @Test fun eachCoverKindRefreshesAfterItsOwnIntervalFromTheWriteTime(): Unit = runBlocking {
        Fixture(context).use { fixture ->
            val intervals = mapOf(
                CoverKind.Board to TimeUnit.HOURS.toMillis(12),
                CoverKind.Playlist to TimeUnit.DAYS.toMillis(7),
                CoverKind.Song to TimeUnit.DAYS.toMillis(90),
                CoverKind.Book to TimeUnit.DAYS.toMillis(90),
            )
            intervals.entries.forEachIndexed { index, (kind, interval) ->
                val url = fixture.server.url(index)
                val request = ImageRequest.Builder(context).data(url).size(64).build()
                assertEquals(DataSource.NETWORK, fixture.load(request).dataSource)
                fixture.loader.memoryCache!!.clear()
                val cached = fixture.load(request)
                assertEquals(DataSource.DISK, cached.dataSource)

                var now = System.currentTimeMillis()
                val refresh = CoverRefresh { now }
                fixture.setCoverWriteTime(url, now - interval + TimeUnit.MINUTES.toMillis(1))
                val before = fixture.server.requests.get()
                assertFalse("$kind 尚未过期", refresh.refreshIfStale(fixture.loader, cached, kind))
                assertEquals(before, fixture.server.requests.get())

                now += TimeUnit.MINUTES.toMillis(2)
                assertTrue("$kind 超过更新周期后应重新下载", refresh.refreshIfStale(fixture.loader, cached, kind))
                val updated = fixture.load(request)
                assertEquals(DataSource.DISK, updated.dataSource)
                assertFalse(refresh.refreshIfStale(fixture.loader, updated, kind))
                assertEquals(before + 1, fixture.server.requests.get())
            }
        }
    }

    @Test fun delayedRefreshSharesOneDownloadAndKeepsOldBytesUntilReplacement(): Unit = runBlocking {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                val url = fixture.server.url(1)
                val requests = listOf(24, 64).map { size ->
                    ImageRequest.Builder(context).data(url).size(size)
                        .memoryCacheKeyExtra("test-size", size.toString()).build()
                }
                requests.forEach { fixture.load(it) }
                fixture.setCoverWriteTime(url, System.currentTimeMillis() - TimeUnit.HOURS.toMillis(13))
                val cached = requests.map { fixture.load(it) }
                cached.forEach { assertEquals(DataSource.MEMORY_CACHE, it.dataSource) }
                assertEquals(1, fixture.server.requests.get())

                val newPng = fixture.server.replacementPng
                val received = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                fixture.server.response = ImageServer.Response(newPng, beforeSend = {
                    received.complete(Unit)
                    if (!release.await(8, TimeUnit.SECONDS)) {
                        throw java.net.SocketTimeoutException("测试未释放封面响应")
                    }
                })
                val refresh = CoverRefresh()
                val checks = List(6) { index ->
                    async {
                        refresh.refreshIfStale(fixture.loader, cached[index % cached.size], CoverKind.Board)
                    }
                }
                try {
                    withTimeout(5_000) { received.await() }
                    requests.forEach { assertEquals(DataSource.MEMORY_CACHE, fixture.load(it).dataSource) }
                    assertArrayEquals(fixture.server.png, CoverLoader.fetchBytes(context, url, sharedNetworkClient))
                } finally {
                    release.countDown()
                }
                assertTrue(withTimeout(10_000) { checks.awaitAll() }.any { it })
                requests.forEach { assertEquals(DataSource.DISK, fixture.load(it).dataSource) }
                assertArrayEquals(newPng, CoverLoader.fetchBytes(context, url, sharedNetworkClient))
                fixture.reopen()
                val cachedAfterRestart = fixture.load(requests.last())
                assertEquals(DataSource.DISK, cachedAfterRestart.dataSource)
                assertFalse(CoverRefresh().refreshIfStale(fixture.loader, cachedAfterRestart, CoverKind.Board))
                assertEquals("并发校验只下载一次新图", 2, fixture.server.requests.get())
            } finally {
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    @Test fun corruptImageAndHttpErrorKeepTheOriginalCover(): Unit = runBlocking {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                val failures = listOf(
                    ImageServer.Response(ByteArray(512) { it.toByte() }),
                    ImageServer.Response(byteArrayOf(), status = "503 Service Unavailable"),
                )
                failures.forEachIndexed { index, failure ->
                    val url = fixture.server.url(index)
                    val request = ImageRequest.Builder(context).data(url).size(64).build()
                    fixture.server.response = ImageServer.Response(fixture.server.png)
                    fixture.load(request)
                    fixture.setCoverWriteTime(url, System.currentTimeMillis() - TimeUnit.HOURS.toMillis(13))
                    val cached = fixture.load(request)

                    val refresh = CoverRefresh()
                    val before = fixture.server.requests.get()
                    fixture.server.response = failure
                    assertFalse(refresh.refreshIfStale(fixture.loader, cached, CoverKind.Board))
                    assertEquals(DataSource.MEMORY_CACHE, fixture.load(request).dataSource)
                    fixture.loader.memoryCache!!.clear()
                    val fromDisk = fixture.load(request)
                    assertEquals(DataSource.DISK, fromDisk.dataSource)
                    assertArrayEquals(fixture.server.png, CoverLoader.fetchBytes(context, url, sharedNetworkClient))
                    assertFalse("失败后应先冷却", refresh.refreshIfStale(fixture.loader, fromDisk, CoverKind.Board))
                    assertEquals(before + 1, fixture.server.requests.get())
                }
            } finally {
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    @Test fun failedFeaturedCoverRecoversInPlaceWithoutReloadingItsNeighbors() {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            val server = fixture.server
            val urls = List(3) { server.url(it) }
            val entries = urls.mapIndexed { i, url ->
                OnlinePlaylist(JSONObject().put("source", "kw").put("id", "p$i")
                    .put("name", "歌单$i").put("img", url))
            }
            var opened: OnlinePlaylist? = null
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                runBlocking {
                    for (url in listOf(urls.first(), urls.last())) {
                        fixture.load(ImageRequest.Builder(context).data(url).size(128).build())
                    }
                }
                server.response = ImageServer.Response(byteArrayOf(), "503 Unavailable") {
                    server.response = ImageServer.Response("not a png".toByteArray()) {
                        server.response = ImageServer.Response(server.replacementPng)
                    }
                }
                compose.setContent { MeloraTheme { DiscoverPlaylistRow(entries, 3) { opened = it } } }
                val row = compose.onNodeWithTag("discover-playlists")
                val bounds = row.fetchSemanticsNode().boundsInRoot
                compose.waitUntil(8_000) { urls[1] in fixture.loaded }
                compose.waitUntil(3_000) {
                    val pixels = row.captureToImage().toPixelMap()
                    val middle = pixels[pixels.width / 2, pixels.width / 12]
                    middle.red > 0.7f && middle.blue < 0.25f
                }
                assertEquals(bounds, row.fetchSemanticsNode().boundsInRoot)
                compose.onNodeWithText("歌单1").performClick()
                compose.runOnIdle { assertEquals(entries[1], opened) }
                fixture.loader.memoryCache!!.clear()
                runBlocking {
                    val saved = fixture.load(ImageRequest.Builder(context).data(urls[1]).size(64).build())
                    assertEquals(DataSource.DISK, saved.dataSource)
                }
                assertEquals("左右各一次，中间失败两次后成功", 5, server.requests.get())
            } finally {
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    @Test fun catalogCoverStopsOnNotFoundBoundsTemporaryFailuresAndResetsForNewUrl() {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            val server = fixture.server
            val url = mutableStateOf(server.url(1))
            val failed = AtomicInteger()
            val appearance = MeloraAppearance.mode
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                server.response = ImageServer.Response(byteArrayOf(), "404 Not Found")
                compose.runOnUiThread { MeloraAppearance.update(ThemeMode.Dark, systemDark = true, eInk = false) }
                compose.setContent {
                    Row {
                        SongArtwork(url.value, Modifier.size(72.dp).testTag("cover"), kind = CoverKind.Playlist,
                            onError = { failed.incrementAndGet() })
                        SongArtwork(null, Modifier.size(72.dp).testTag("missing"), kind = CoverKind.Playlist)
                    }
                }
                val cover = compose.onNodeWithTag("cover")
                compose.waitUntil(5_000) { failed.get() == 1 }
                assertEquals("失效地址不重复下载", 1, server.requests.get())
                val size = cover.fetchSemanticsNode().size
                for ((mode, eInk) in listOf(ThemeMode.Dark to false, ThemeMode.Light to false, ThemeMode.Light to true)) {
                    compose.runOnIdle { MeloraAppearance.update(mode, systemDark = false, eInk = eInk) }
                    val pixels = cover.captureToImage().toPixelMap()
                    val expected = compose.onNodeWithTag("missing").captureToImage().toPixelMap()
                    assertEquals("失效后应显示歌单占位图", expected[expected.width / 4, expected.height / 4],
                        pixels[pixels.width / 4, pixels.height / 4])
                    assertEquals(size, cover.fetchSemanticsNode().size)
                }
                server.response = ImageServer.Response(byteArrayOf(), "503 Unavailable")
                compose.runOnIdle { url.value = server.url(2) }
                compose.waitUntil(8_000) { failed.get() == 2 }
                assertEquals("临时失败仅补两次，最终只回调一次", 4, server.requests.get())
                // 第三张在 503 后的补图等待期被换掉，不得再下载旧地址或回调旧错误。
                compose.mainClock.autoAdvance = false
                compose.runOnIdle { url.value = server.url(3) }
                compose.mainClock.advanceTimeBy(64)
                compose.waitUntil(5_000) { server.url(3) in fixture.errors }
                server.response = ImageServer.Response(server.png)
                compose.runOnIdle { url.value = server.url(4) }
                compose.mainClock.advanceTimeBy(3_000)
                compose.mainClock.autoAdvance = true
                compose.waitUntil(5_000) { url.value in fixture.loaded }
                assertEquals(6, server.requests.get())
                assertEquals(2, failed.get())
                assertEquals(size, cover.fetchSemanticsNode().size)
            } finally {
                compose.mainClock.autoAdvance = true
                compose.runOnUiThread { MeloraAppearance.mode = appearance }
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    @Test fun switchingBetweenLocalAndNetworkArtworkKeepsCallbacksAndSize() {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            val file = File.createTempFile("row-cover", ".png", context.cacheDir)
            val local = file.toURI().toString()
            val url = mutableStateOf(local)
            val loaded = AtomicInteger()
            val failed = AtomicInteger()
            try {
                file.writeBytes(fixture.server.png)
                SingletonImageLoader.setUnsafe(fixture.loader)
                compose.setContent {
                    CoverImage(
                        url.value, CoverKind.Song, Modifier.size(48.dp).testTag("cover"),
                        onSuccess = { loaded.incrementAndGet() }, onError = { failed.incrementAndGet() },
                    )
                }
                compose.waitUntil(5_000) { loaded.get() == 1 }
                val cover = compose.onNodeWithTag("cover")
                val size = cover.fetchSemanticsNode().size
                assertEquals(0, fixture.server.requests.get())
                compose.runOnIdle { url.value = "$local-missing" }
                compose.waitUntil(5_000) { failed.get() == 1 }
                assertEquals(size, cover.fetchSemanticsNode().size)
                compose.runOnIdle { url.value = fixture.server.url(92) }
                compose.waitUntil(5_000) { loaded.get() == 2 }
                compose.runOnIdle { url.value = local }
                compose.waitUntil(5_000) { loaded.get() == 3 }
                assertEquals(size, cover.fetchSemanticsNode().size)
                assertEquals(1, fixture.server.requests.get())
                assertEquals(1, failed.get())
            } finally {
                SingletonImageLoader.setUnsafe(previous)
                file.delete()
            }
        }
    }

    @Test fun visibleBookRetainsItsOldImageUntilValidatedReplacementArrives() {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            val release = CountDownLatch(1)
            val visible = mutableStateOf(true)
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                val url = fixture.server.url(90)
                runBlocking { fixture.load(ImageRequest.Builder(context).data(url).size(64).build()) }
                fixture.setCoverWriteTime(url, System.currentTimeMillis() - TimeUnit.DAYS.toMillis(91))
                fixture.server.response = ImageServer.Response(fixture.server.replacementPng, beforeSend = {
                    if (!release.await(10, TimeUnit.SECONDS)) throw java.net.SocketTimeoutException()
                })
                compose.setContent {
                    if (visible.value) CoverImage(url, CoverKind.Book, Modifier.size(64.dp).testTag("book"))
                }
                val book = compose.onNodeWithTag("book")
                fun oldImageVisible(): Boolean {
                    val pixels = book.captureToImage().toPixelMap()
                    val sample = pixels[pixels.width / 2, pixels.height / 4]
                    return sample.blue > sample.red
                }
                compose.waitUntil(5_000) { fixture.server.requests.get() == 2 }
                assertTrue("刷新期间保留原蓝色封面", oldImageVisible())
                release.countDown()
                compose.waitUntil(5_000) {
                    val pixels = book.captureToImage().toPixelMap()
                    val sample = pixels[pixels.width / 2, pixels.height / 4]
                    sample.red > 0.7f && sample.blue < 0.25f
                }
                assertEquals(2, fixture.server.requests.get())
            } finally {
                release.countDown()
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    @Test fun scrollingRealArtworkRowsBackAndForthReusesCachedImages() {
        Fixture(context).use { fixture ->
            val previous = SingletonImageLoader.get(context)
            val visible = mutableStateOf(true)
            try {
                SingletonImageLoader.setUnsafe(fixture.loader)
                compose.setContent {
                    MeloraTheme {
                        if (visible.value) LazyColumn(Modifier.height(260.dp).testTag("covers")) {
                            items((0 until 24).toList(), key = { it }) { index ->
                                Row(Modifier.height(60.dp)) {
                                    SongArtwork(fixture.server.url(index), Modifier.size(42.dp))
                                    Text("测试歌曲 $index")
                                }
                            }
                        }
                    }
                }
                fun visit(indices: IntProgression) {
                    for (index in indices) {
                        compose.onNodeWithTag("covers").performScrollToIndex(index)
                        compose.waitUntil(10_000) { fixture.loaded.contains(fixture.server.url(index)) }
                    }
                    compose.waitForIdle()
                }
                visit(0 until 24)
                val before = fixture.server.requests.get()
                fixture.results.clear()
                visit(23 downTo 0)
                assertEquals("回滚已加载列表不应重新下载", before, fixture.server.requests.get())
                compose.waitUntil(10_000) { fixture.results.any { it.second == DataSource.MEMORY_CACHE } }
                val memory = fixture.results.count { it.second == DataSource.MEMORY_CACHE }
                assertTrue("必须实际观察到列表内存命中", memory > 0)
                // 重走列表并强制释放位图缓存，检验重新解码不等于重新下载。
                fixture.loader.memoryCache!!.clear()
                fixture.results.clear()
                visit(0 until 24)
                assertEquals("释放位图后仍应命中磁盘", before, fixture.server.requests.get())
                compose.waitUntil(10_000) { fixture.results.any { it.second == DataSource.DISK } }
                Log.i(TAG, "scroll first-http=$before; reverse-extra=0; cleared-memory-extra=0; memory-hits=$memory disk-hits=${fixture.results.count { it.second == DataSource.DISK }}")
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                SingletonImageLoader.setUnsafe(previous)
            }
        }
    }

    private class Fixture(private val context: Context) : Closeable {
        val server = ImageServer()
        private val directory = File(context.cacheDir, "cover-test-${System.nanoTime()}").apply { mkdirs() }
        val results = CopyOnWriteArrayList<Pair<String, DataSource>>()
        val loaded = ConcurrentHashMap.newKeySet<String>()
        val errors = ConcurrentHashMap.newKeySet<String>()
        var loader = createLoader()
            private set
        private fun createLoader(): ImageLoader = MeloraApplication().newImageLoader(context).newBuilder()
            // 仅隔离测试存储位置；网络组件、缓存策略和淡入均来自生产工厂。
            .diskCache(BudgetImageCache(directory))
            .eventListener(object : EventListener() {
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    errors.add(request.data.toString())
                }
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    results.add(request.data.toString() to result.dataSource)
                    loaded.add(request.data.toString())
                }
            }).build()

        suspend fun load(request: ImageRequest): SuccessResult {
            val result = loader.execute(request)
            check(result is SuccessResult) { "图片加载失败：$result" }
            return result
        }

        fun setCoverWriteTime(url: String, writtenAt: Long) {
            val response = checkNotNull(loader.diskCache?.openSnapshot(url))
            val file = response.use { File(it.data.toString()) }
            assertTrue(file.setLastModified(writtenAt))
        }

        fun reopen() {
            loader.shutdown()
            loader.diskCache!!.shutdown()
            loader = createLoader()
        }
        override fun close() {
            loader.shutdown()
            loader.diskCache!!.shutdown()
            server.close()
            check(directory.deleteRecursively())
        }
    }

    internal class ImageServer : Closeable {
        data class Response(
            val body: ByteArray,
            val status: String = "200 OK",
            val beforeSend: () -> Unit = {},
        )

        private val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val requests = AtomicInteger()
        val bytes = AtomicInteger()
        val png = renderPng(0xff4679ab.toInt())
        val replacementPng = renderPng(0xffdc721a.toInt())
        @Volatile var response = Response(png)

        fun renderPng(color: Int) = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            // 防止高压缩率的纯色小图低于写入音频要求的 200 字节下限。
            for (i in 0 until 64) bitmap.setPixel(i, i, 0xff000000.toInt() or (i * 19137))
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
        private val worker = thread(isDaemon = true, name = "cover-cache-http") {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader()
                        reader.readLine() ?: return@use
                        while (!reader.readLine().isNullOrEmpty()) { }
                        requests.incrementAndGet()
                        val reply = response
                        reply.beforeSend()
                        val output = socket.getOutputStream()
                        output.write(("HTTP/1.1 ${reply.status}\r\nContent-Type: image/png\r\n" +
                            "Content-Length: ${reply.body.size}\r\nCache-Control: max-age=3600\r\n" +
                            "Connection: close\r\n\r\n").toByteArray())
                        output.write(reply.body)
                        output.flush()
                        bytes.addAndGet(reply.body.size)
                    }
                } catch (error: java.io.IOException) {
                    if (!server.isClosed) Log.w(TAG, "fixture connection ended", error)
                }
            }
        }
        fun url(index: Int): String = "http://127.0.0.1:${server.localPort}/cover-$index.png"
        override fun close() { server.close(); worker.join(6_000) }
    }
    private companion object { const val TAG = "CoverCacheProbe" }
}
