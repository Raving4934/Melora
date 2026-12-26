package com.leyu.melora.playback.sdk

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.BookAlbumRef
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookChapterCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var context: Context
    private val album = BookAlbumRef("kw", "chapter-cache-fixture")

    @Before fun setUp() {
        OnlineCache.clear()
        KwBookAvailability.clear()
        val root = temp.newFolder()
        context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = root
        }
    }

    @After fun tearDown() {
        OnlineCache.clear()
        KwBookAvailability.clear()
        runBlocking { OnlineCache.clearDisk(context) }
    }

    @Test fun explicitCompletionOnlyMatchesStartOrEndTags() {
        val accepted = listOf(
            "【已完结】三体",
            "三体【已完结】",
            "（已完结）三体",
            "三体（已完结）",
            "(已完结)三体",
            "三体(已完结)",
            "[已完结]三体",
            "三体[已完结]",
            "  三体（已完结）  ",
        )
        accepted.forEach { title ->
            assertTrue("expected completed: $title", BookChapterCache.explicitCompletion(title))
        }
        val rejected = listOf(
            "三体",
            "三体【已完结】番外篇",
            "关于已完结的故事",
            "已完结",
            "三体（完结）",
            "",
        )
        rejected.forEach { title ->
            assertFalse("expected ongoing: $title", BookChapterCache.explicitCompletion(title))
        }
    }

    @Test fun ttlSeparatesOngoingHistoricalAndCompletedPages() {
        val hour = 60L * 60 * 1000
        val week = 7L * 24 * hour

        assertEquals(hour, BookChapterCache.ttlMs(chapters(page = 1, count = 100, hasMore = true, total = 3000)))
        assertEquals(week, BookChapterCache.ttlMs(chapters(page = 2, count = 100, hasMore = true, total = 3000)))
        assertEquals(hour, BookChapterCache.ttlMs(chapters(page = 30, count = 100, hasMore = false, total = 3000)))
        assertEquals(hour, BookChapterCache.ttlMs(chapters(page = 2, count = 80, hasMore = true, total = 3000)))
        assertEquals(hour, BookChapterCache.ttlMs(chapters(page = 2, count = 100, hasMore = true, total = 200)))
        assertEquals(hour, BookChapterCache.ttlMs(chapters(page = 2, count = 100, hasMore = false, total = 3000)))

        assertEquals(week, BookChapterCache.ttlMs(chapters(page = 1, count = 100, hasMore = true, total = 250, completed = true)))
        assertEquals(week, BookChapterCache.ttlMs(chapters(page = 3, count = 50, hasMore = false, total = 250, completed = true)))
        assertEquals(hour, BookChapterCache.ttlMs(chapters(page = 1, count = 100, hasMore = true, total = 0, completed = true)))

        val txAlbum = BookAlbumRef("tx", "unknown-completion")
        val txOngoing = chapters(page = 1, count = 100, hasMore = true, total = 500, albumRef = txAlbum, completed = false)
        assertEquals(hour, BookChapterCache.ttlMs(txOngoing))
    }

    @Test fun coldRestartReusesFreshDiskPageAndRevalidatesExpiredPage() = runBlocking {
        val hour = 60L * 60 * 1000
        val freshPage = chapters(page = 1, count = 10, hasMore = true, total = 50, prefix = "fresh")
        val saved = BookChapterCache.load(context, album, page = 1) { freshPage }
        assertEquals(freshPage.items.map(OnlineSong::uid), saved.items.map(OnlineSong::uid))

        OnlineCache.clear(album.detailCacheKey)
        assertNull(BookChapterCache.peek(album, 1))
        var cachedShown: KwBookApi.BookChapters? = null
        val restored = BookChapterCache.load(context, album, page = 1, onCached = { cachedShown = it }) {
            error("fresh disk snapshot must not fetch")
        }
        assertNotNull(cachedShown)
        assertEquals(freshPage.items.map(OnlineSong::uid), restored.items.map(OnlineSong::uid))

        OnlineCache.clearDisk(context)
        val key = BookChapterCache.key(album, 1)
        OnlineCache.clearDisk(context)
        val token = checkNotNull(OnlineCache.capturePageSnapshot(key))
        val staleWrittenAt = System.currentTimeMillis() - hour - 60_000L
        assertTrue(OnlineCache.persist(context, key, freshPage, token, staleWrittenAt, BookChapterCache.codec(album, 1)))
        OnlineCache.clear(album.detailCacheKey)

        var staleShown: KwBookApi.BookChapters? = null
        val updated = chapters(page = 1, count = 10, hasMore = true, total = 55, prefix = "updated")
        val refreshed = BookChapterCache.load(context, album, page = 1, onCached = { staleShown = it }) {
            assertEquals(freshPage.items.map(OnlineSong::uid), staleShown?.items?.map(OnlineSong::uid))
            updated
        }
        assertEquals(updated.items.map(OnlineSong::uid), refreshed.items.map(OnlineSong::uid))
        OnlineCache.clear(album.detailCacheKey)
        val persistedUpdated = BookChapterCache.load(context, album, page = 1) {
            error("updated disk snapshot must be reused")
        }
        assertEquals(updated.items.map(OnlineSong::uid), persistedUpdated.items.map(OnlineSong::uid))
    }

    @Test fun expiredPageFailureKeepsDiskSnapshotAndForceRefreshReplacesFreshCache() = runBlocking {
        val hour = 60L * 60 * 1000
        val oldPage = chapters(page = 1, count = 5, hasMore = false, total = 5, prefix = "old")
        val key = BookChapterCache.key(album, 1)
        val token = checkNotNull(OnlineCache.capturePageSnapshot(key))
        assertTrue(OnlineCache.persist(
            context, key, oldPage, token,
            System.currentTimeMillis() - hour - 60_000L,
            BookChapterCache.codec(album, 1),
        ))

        var shown: KwBookApi.BookChapters? = null
        val failure = runCatching {
            BookChapterCache.load(context, album, page = 1, onCached = { shown = it }) {
                throw IOException("offline")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(oldPage.items.map(OnlineSong::uid), shown?.items?.map(OnlineSong::uid))

        OnlineCache.clear(album.detailCacheKey)
        val recovered = chapters(page = 1, count = 6, hasMore = false, total = 6, prefix = "recovered")
        val fetched = BookChapterCache.load(context, album, page = 1) { recovered }
        assertEquals(recovered.items.map(OnlineSong::uid), fetched.items.map(OnlineSong::uid))

        val forced = chapters(page = 1, count = 7, hasMore = false, total = 7, prefix = "forced")
        val afterForce = BookChapterCache.load(context, album, page = 1, force = true) { forced }
        assertEquals(forced.items.map(OnlineSong::uid), afterForce.items.map(OnlineSong::uid))
        assertSame(afterForce, BookChapterCache.peek(album, 1))
    }

    @Test fun unavailableAlbumAndClearDiskFenceBookChapterCache() = runBlocking {
        val first = chapters(page = 1, count = 4, hasMore = false, total = 4)
        BookChapterCache.load(context, album, page = 1) { first }
        assertNotNull(BookChapterCache.peek(album, 1))

        val blocked = runCatching {
            KwBookAvailability.load(album.id) { throw KwBookUnavailableException(restricted = false) }
        }.exceptionOrNull()
        assertTrue(blocked is KwBookUnavailableException)
        assertNull(BookChapterCache.peek(album, 1))
        val denied = runCatching {
            BookChapterCache.load(context, album, page = 1) { error("unavailable album must not fetch") }
        }.exceptionOrNull()
        assertTrue(denied is KwBookUnavailableException)

        KwBookAvailability.clear()
        val started = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<KwBookApi.BookChapters>()
        val late = async {
            BookChapterCache.load(context, album, page = 2) {
                started.complete(Unit)
                reply.await()
            }
        }
        withTimeout(5_000) { started.await() }
        OnlineCache.clearDisk(context)
        reply.complete(chapters(page = 2, count = 4, hasMore = false, total = 8, prefix = "late"))
        late.join()
        assertTrue(late.isCancelled)
        assertNull(BookChapterCache.peek(album, 2))
    }

    @Test fun emptyWindowOnlyFallsPastTheEndWhenTheTotalConfirmsIt() = runBlocking {
        for (total in listOf(0, 100, 150)) {
            val failure = runCatching {
                BookChapterCache.load(context, album, page = 2) {
                    chapters(page = 2, count = 0, hasMore = false, total = total)
                }
            }.exceptionOrNull()
            if (total == 100) assertTrue(failure is KwBookPageUnavailableException)
            else assertEquals("目录读取不完整，请重试", failure?.message)
            assertNull(BookChapterCache.peek(album, 2))
        }
        val recovered = chapters(page = 2, count = 50, hasMore = false, total = 150)
        assertSame(recovered, BookChapterCache.load(context, album, page = 2) { recovered })
    }

    private fun chapters(
        page: Int,
        count: Int,
        hasMore: Boolean,
        total: Int,
        prefix: String = "ch",
        completed: Boolean = false,
        albumRef: BookAlbumRef = album,
    ): KwBookApi.BookChapters {
        val start = (page - 1) * BOOK_CATALOG_PAGE_SIZE + 1
        val items = (0 until count).map { offset ->
            val ordinal = start + offset
            OnlineSong(JSONObject()
                .put("source", albumRef.source)
                .put("songmid", "$prefix-$ordinal")
                .put("name", "第${ordinal}集")
                .put("albumId", albumRef.id)
                .put("albumName", if (completed) "测试专辑【已完结】" else "测试专辑")
                .put("isBookChapter", true)
                .put("bookOrdinal", ordinal)
                .put("bookPage", page))
        }
        return KwBookApi.BookChapters(
            items = items,
            hasMore = hasMore,
            metadata = KwBookApi.BookMetadata(total = total, author = "主播", completed = completed),
            page = page,
        )
    }
}
