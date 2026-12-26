package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.common.RecommendationSongs
import com.leyu.melora.ui.common.withRecommendationArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.json.JSONObject
import org.junit.Test

class CoverLoaderTest {
    @Test fun missingChapterArtworkDoesNotInheritSongArtworkWithTheSameNumber() = runBlocking {
        val music = OnlineSong(JSONObject().put("source", "kw").put("songmid", "shared-artwork"))
        val chapter = OnlineSong(JSONObject(music.raw.toString()).put("isBookChapter", true))
        val cache = CoverLoader.javaClass.getDeclaredField("resolved").apply { isAccessible = true }
            .get(CoverLoader) as CoverAddressCache
        try {
            cache.put(music.audioUid, "music-cover")
            assertNull(CoverLoader.cachedUrl(chapter))
            cache.put(chapter.audioUid, "chapter-cover")
            assertEquals("chapter-cover", CoverLoader.observe(chapter) { error("缓存应命中") }.first())
            assertEquals("music-cover", CoverLoader.cachedUrl(music))
        } finally {
            CoverLoader.clear()
        }
    }

    @Test fun advertisedCoverFailureSharesOneReplacementWithBothWaitingConsumers() = runBlocking {
        val advertised = "https://example.com/old.jpg"
        val replacement = "https://example.com/new.jpg"
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "expired-cover").put("img", advertised))
        val observations = mutableListOf<String?>()
        val observing = CompletableDeferred<Unit>()
        val row = async(start = CoroutineStart.UNDISPATCHED) {
            CoverLoader.observe(song) { error("有效目录封面不需要额外请求") }.take(2).collect {
                observations += it
                observing.complete(Unit)
            }
        }
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        try {
            withTimeout(5_000) {
                observing.await()
                assertEquals(advertised, CoverLoader.cachedUrl(song))
                val player = async {
                    CoverLoader.recover(song, advertised) { rejected ->
                        assertEquals(setOf(advertised), rejected)
                        started.complete(Unit)
                        release.await()
                        replacement
                    }
                }
                started.await()
                val duplicate = async(start = CoroutineStart.UNDISPATCHED) {
                    CoverLoader.recover(song, advertised) { error("列表和播放器应合并查图") }
                }
                release.complete(Unit)
                assertEquals(replacement, player.await())
                assertEquals(replacement, duplicate.await())
                row.await()
                assertEquals(listOf(advertised, replacement), observations)
                assertEquals(replacement, CoverLoader.cachedUrl(song))
                assertEquals(replacement, UiTrack.fromOnline(song).artwork)
                assertEquals(advertised, song.img)
                assertEquals(replacement, CoverLoader.recover(song, advertised) { error("迟到的旧地址失败不能清掉新封面") })
                val newerCatalog = OnlineSong(JSONObject(song.raw.toString()).put("img", "https://example.com/latest.jpg"))
                assertEquals(newerCatalog.img, CoverLoader.cachedUrl(newerCatalog))
                assertEquals(newerCatalog.img, UiTrack.fromOnline(newerCatalog).artwork)
                val newerRow = async(start = CoroutineStart.UNDISPATCHED) {
                    CoverLoader.observe(newerCatalog) { error("新目录封面不应触发解析") }.drop(1).first()
                }
                assertEquals(replacement, CoverLoader.recover(newerCatalog, checkNotNull(newerCatalog.img)) {
                    error("已有可用替换地址时无需重查")
                })
                assertEquals(replacement, newerRow.await())
            }
        } finally {
            release.complete(Unit)
            row.cancelAndJoin()
            CoverLoader.clear()
        }
    }

    @Test fun rejectedAddressCannotWinRevalidationOrLoopAfterAnEmptyRetry() = runBlocking {
        val url = "https://example.com/expired.jpg"
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "failed-cover").put("img", url))
        var attempts = 0
        try {
            assertNull(CoverLoader.recover(song, url) { rejected ->
                attempts++
                assertTrue(url in rejected)
                url
            })
            assertEquals(2, attempts)
            assertNull(CoverLoader.cachedUrl(song))
            val container = RecommendationSongs.Daily.container().copy(img = "https://example.com/fallback.jpg")
            assertEquals(container.img, container.withRecommendationArtwork(listOf(song)).img)
            assertNull(CoverLoader.recover(song, url) { error("失败冷却应阻止重复解析") })
            assertNull(CoverLoader.observe(song) { error("新订阅不能捡回坏图") }.first())
        } finally {
            CoverLoader.clear()
        }
    }

    @Test fun addressFailureCooldownExpiresWithoutPermanentlyDisablingTheOriginal() {
        var now = 10L
        val cache = CoverAddressCache(4, 60_000L, nowMs = { now })
        cache.put("song", "original")
        cache.reject("song", "original")
        assertNull(cache.peek("song"))
        assertTrue(cache.needsRefresh("song", forList = true))
        cache.put("song", "replacement")
        now += 60_000
        assertTrue(cache.needsRefresh("song", forList = true))
        assertEquals("replacement", cache.peek("song", "original"))
        cache.reject("song", "replacement")
        assertFalse(cache.needsRefresh("song", forList = false))
        now += 15_000
        assertTrue(cache.rejectedUrls("song").isEmpty())
        assertEquals("replacement", cache.peek("song"))
    }

    @Test fun listMissExpiresAndDoesNotBlockExplicitRequestsOrHideStaleCover() {
        var now = 100L
        val cache = CoverAddressCache(2, 100, nowMs = { now })
        cache.put("a", "old")
        now += 101
        cache.recordMiss("a")
        assertEquals("old", cache.peek("a"))
        assertFalse(cache.needsRefresh("a", forList = true))
        assertTrue(cache.needsRefresh("a"))
        now += 15_000
        assertTrue(cache.needsRefresh("a", forList = true))
        cache.recordMiss("b")
        cache.clear()
        assertTrue(cache.needsRefresh("b", forList = true))
        repeat(20) { cache.recordMiss("miss-$it") }
        assertEquals(2, cache.size)
    }

    @Test fun leavingTheListCancelsPendingLookupWithoutPoisoningNextVisit() = runBlocking {
        val song = OnlineSong(JSONObject().put("source", "kg").put("songmid", "leave"))
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val collector = launch {
            CoverLoader.observe(song) {
                started.complete(Unit)
                try { kotlinx.coroutines.awaitCancellation() } finally { stopped.complete(Unit) }
            }.collect { }
        }
        try {
            withTimeout(5_000) {
                started.await()
                collector.cancelAndJoin()
                stopped.await()
                val url = "https://example.com/new.jpg"
                assertEquals(url, CoverLoader.observe(song) { url }.first { it != null })
            }
        } finally {
            collector.cancelAndJoin()
            CoverLoader.clear()
        }
    }

    @Test fun cancelledQueuedRowsNeverReachTheProvider() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val entered = List(2) { CompletableDeferred<Unit>() }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        try {
            withTimeout(5_000) {
                val busy = entered.mapIndexed { index, signal ->
                    async {
                        CoverLoader.resolveAddress("busy-$index", true) {
                            signal.complete(Unit)
                            release.await()
                            "https://example.com/$index"
                        }
                    }
                }
                entered.forEach { it.await() }
                val skipped = List(24) { index ->
                    async(start = CoroutineStart.UNDISPATCHED) {
                        CoverLoader.resolveAddress("skipped-$index", true) {
                            calls.incrementAndGet()
                            "https://example.com/skipped"
                        }
                    }
                }
                skipped.forEach { it.cancelAndJoin() }
                release.complete(Unit)
                busy.forEach { it.await() }
                val visible = "https://example.com/visible"
                assertEquals(visible, CoverLoader.resolveAddress("visible", true) { visible })
                assertEquals(0, calls.get())
            }
        } finally {
            release.complete(Unit)
            CoverLoader.clear()
        }
    }

    @Test fun downloadKeepsRunningWhenItsRowDisappears() = runBlocking {
        val song = OnlineSong(JSONObject().put("source", "kg").put("songmid", "shared"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<String>()
        val row = launch {
            CoverLoader.observe(song) { started.complete(Unit); release.await() }.collect { }
        }
        try {
            withTimeout(5_000) {
                started.await()
                val download = async(start = CoroutineStart.UNDISPATCHED) {
                    CoverLoader.resolveAddress(song.audioUid, false) { "https://example.com/duplicate" }
                }
                row.cancelAndJoin()
                val url = "https://example.com/shared.jpg"
                release.complete(url)
                assertEquals(url, download.await())
                assertEquals(url, CoverLoader.cachedUrl(song))
            }
        } finally {
            row.cancelAndJoin()
            CoverLoader.clear()
        }
    }

    @Test fun repeatedMissOnlyThrottlesRows() = runBlocking {
        var calls = 0
        val uid = "kw_cooldown"
        try {
            repeat(3) {
                assertNull(CoverLoader.resolveAddress(uid, true) { calls++; null })
            }
            assertEquals(2, calls)
            val url = "https://example.com/recovered"
            assertEquals(url, CoverLoader.resolveAddress(uid, false) { url })
            assertEquals(url, CoverLoader.resolveAddress(uid, true) { "https://example.com/unexpected" })
        } finally {
            CoverLoader.clear()
        }
    }

    @Test
    fun boundedCacheEvictsOldInactiveEntries() {
        val cache = CoverAddressCache(maxEntries = 3, valueTtlMs = 1_000, nowMs = { 0L })

        repeat(3) { index -> cache.put("song-$index", "https://example.com/$index") }
        cache.put("song-new", "https://example.com/new")

        assertEquals(3, cache.size)
        assertNull(cache.peek("song-0"))
        assertEquals("https://example.com/new", cache.peek("song-new"))
    }

    @Test
    fun diskStoreRoundTripsExpiresAndBoundsEntries() {
        var now = 1_000L
        val store = CoverUrlDiskStore(maxEntries = 2, ttlMs = 10_000L, nowMs = { now })
        store.put("a", "https://example.com/a.jpg")
        now = 2_000L
        store.put("b", "https://example.com/b.jpg")
        now = 3_000L
        store.put("c", "https://example.com/c.jpg")
        val saved = store.snapshot()
        assertEquals(2, saved.size)
        assertNull(saved["a"])

        val reloaded = CoverUrlDiskStore(maxEntries = 2, ttlMs = 10_000L, nowMs = { 12_500L })
        val loaded = reloaded.loadFrom(saved + mapOf("bad" to "no-pipe", "ftp" to "100|ftp://x"))
        // "b" written at 2000 expired at 12500 (age 10500 >= 10000); "c" written at 3000 still valid.
        assertEquals(mapOf("c" to "https://example.com/c.jpg"), loaded)

        reloaded.clear()
        assertTrue(reloaded.snapshot().isEmpty())
    }

    @Test
    fun failedCoverIsNotRestoredFromDiskAndLateFailureKeepsItsReplacement() {
        val store = CoverUrlDiskStore(2, 10_000L) { 100L }
        val old = "https://example.org/old"
        val current = "https://example.org/current"
        store.put("song", old)
        assertTrue(store.removeIfMatching("song", old))
        assertTrue(store.snapshot().isEmpty())
        assertFalse(store.removeIfMatching("song", old))
        store.put("song", current)
        assertFalse(store.removeIfMatching("song", old))
        val restarted = CoverUrlDiskStore(2, 10_000L) { 200L }
        assertEquals(mapOf("song" to current), restarted.loadFrom(store.snapshot()))
    }

    @Test
    fun activeSubscriptionSurvivesEvictionAndContinuesReceivingUpdates() = runBlocking {
        val cache = CoverAddressCache(maxEntries = 2, valueTtlMs = 1_000, nowMs = { 0L })
        cache.put("active", "https://example.com/old")
        val values = mutableListOf<String?>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.observe("active").collect { values += it }
        }
        try {
            cache.put("other-1", "https://example.com/one")
            cache.put("other-2", "https://example.com/two")
            cache.put("active", "https://example.com/new")
            yield()

            assertEquals(2, cache.size)
            assertEquals("https://example.com/new", cache.peek("active"))
            assertTrue(values.contains("https://example.com/new"))
        } finally {
            collector.cancel()
            collector.join()
        }
    }

    @Test
    fun clearKeepsOldAndNewCollectorsUntilSameUrlIsResolvedAgain() = runBlocking {
        val cache = CoverAddressCache(maxEntries = 2, valueTtlMs = 1_000, nowMs = { 0L })
        val url = "https://example.com/same-url"
        cache.put("song", url)
        val oldValues = mutableListOf<String?>()
        val oldCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.observe("song").collect { oldValues += it }
        }
        val newValues = mutableListOf<String?>()
        var newCollector: kotlinx.coroutines.Job? = null
        try {
            cache.clear()
            assertEquals(url, oldValues.last())
            assertNull(cache.peek("song"))
            assertTrue(cache.needsRefresh("song"))

            newCollector = launch(start = CoroutineStart.UNDISPATCHED) {
                cache.observe("song").collect { newValues += it }
            }
            assertNull(newValues.first())

            // clear 后即使解析重新得到完全相同的 URL，也必须从 null -> url 发射给新旧 collector。
            cache.put("song", url)
            yield()
            assertEquals(url, oldValues.last())
            assertEquals(url, newValues.last())
            assertFalse(cache.needsRefresh("song"))
        } finally {
            newCollector?.cancel()
            newCollector?.join()
            oldCollector.cancel()
            oldCollector.join()
        }
    }

    @Test
    fun flowCreatedBeforeClearDoesNotReRegisterClearedSnapshotWhenCollectedLater() = runBlocking {
        val cache = CoverAddressCache(maxEntries = 2, valueTtlMs = 1_000, nowMs = { 0L })
        cache.put("song", "https://example.com/old")
        val flow = cache.observe("song")
        cache.clear()

        val values = mutableListOf<String?>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            flow.collect { values += it }
        }
        try {
            assertEquals(listOf(null), values)
            assertNull(cache.peek("song"))
        } finally {
            collector.cancel()
            collector.join()
        }
    }

    @Test
    fun releasingLastCollectorRemovesClearedSnapshot() = runBlocking {
        val cache = CoverAddressCache(maxEntries = 2, valueTtlMs = 1_000, nowMs = { 0L })
        cache.put("song", "https://example.com/old")
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.observe("song").collect { }
        }

        cache.clear()
        collector.cancel()
        collector.join()

        assertEquals(0, cache.size)
        assertNull(cache.peek("song"))
    }

    @Test
    fun expiredAddressRemainsReadableAndFailedRefreshDoesNotMakePermanentMiss() {
        var now = 0L
        val cache = CoverAddressCache(maxEntries = 2, valueTtlMs = 100, nowMs = { now })
        cache.put("song", "https://example.com/old")

        assertFalse(cache.needsRefresh("song"))
        now = 101
        assertEquals("https://example.com/old", cache.peek("song"))
        assertTrue(cache.needsRefresh("song"))

        // 失败不写入空值/失败标记，下一次请求仍可重新尝试。
        assertTrue(cache.needsRefresh("song"))
        cache.put("song", "https://example.com/fresh")
        assertFalse(cache.needsRefresh("song"))
    }

    @Test
    fun failedSingleFlightCanRetryBecauseFailureIsNotCached() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val flight = SingleFlight<String, String>(scope)
            var calls = 0
            val failure = runCatching {
                flight.run("song") {
                    calls++
                    error("temporary")
                }
            }
            assertTrue(failure.isFailure)
            assertEquals("recovered", flight.run("song") {
                calls++
                "recovered"
            })
            assertEquals(2, calls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearFencesLateResolutionSoItCannotRepopulateAddressCache() = runBlocking {
        val lock = Any()
        val cache = CoverAddressCache(maxEntries = 2, valueTtlMs = 1_000, nowMs = { 0L }, lock = lock)
        cache.put("song", "https://example.com/before-clear")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val flight = SingleFlight<String, String>(scope, lock)
            val generation = flight.currentGeneration()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val retired = async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    flight.run("song", generation) {
                        started.complete(Unit)
                        try {
                            release.await()
                        } finally {
                            // 模拟解析协程在取消竞态中仍走到回写点；代次检查必须拒绝它。
                            withContext(NonCancellable) {
                                synchronized(lock) {
                                    if (flight.currentGeneration() == generation) {
                                        cache.put("song", "https://example.com/late")
                                    }
                                }
                            }
                        }
                        "late"
                    }
                } catch (_: CancellationException) {
                    // fence 会取消清理前的 waiter。
                }
            }

            started.await()
            synchronized(lock) {
                flight.fence()
                cache.clear()
            }
            release.complete(Unit)
            retired.await()

            assertNull(cache.peek("song"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retriesTransientNullAndReturnsSecondResult() = runBlocking {
        val attempts = mutableListOf<Int>()

        val result = retryNullable(maxAttempts = 2, retryDelayMs = 0) { attempt ->
            attempts += attempt
            if (attempt == 2) "https://example.com/cover.jpg" else null
        }

        assertEquals("https://example.com/cover.jpg", result)
        assertEquals(listOf(1, 2), attempts)
    }

    @Test
    fun stopsAfterFirstSuccessfulResult() = runBlocking {
        var calls = 0

        val result = retryNullable(maxAttempts = 3, retryDelayMs = 0) {
            calls++
            "cover"
        }

        assertEquals("cover", result)
        assertEquals(1, calls)
    }

    @Test
    fun returnsNullAfterBoundedFailures() = runBlocking {
        var calls = 0

        val result = retryNullable<String>(maxAttempts = 2, retryDelayMs = 0) {
            calls++
            error("temporary failure")
        }

        assertNull(result)
        assertEquals(2, calls)
    }

    @Test
    fun propagatesCancellationWithoutRetrying() {
        var calls = 0

        assertThrows(CancellationException::class.java) {
            runBlocking {
                retryNullable<String>(maxAttempts = 2, retryDelayMs = 0) {
                    calls++
                    throw CancellationException("cancelled")
                }
            }
        }
        assertEquals(1, calls)
    }
}
