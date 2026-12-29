package com.leyu.melora.playback.sdk

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.sha256Hex
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class OnlineCacheTest {
    private lateinit var snapshotRoot: File
    private lateinit var snapshotContext: Context

    @Before fun reset() {
        OnlineCache.clear()
        snapshotRoot = Files.createTempDirectory("melora-online-cache-").toFile()
        snapshotContext = SnapshotContext(snapshotRoot)
    }

    @After fun cleanup() {
        OnlineCache.clear()
        runBlocking { OnlineCache.clearDisk(snapshotContext) }
        snapshotRoot.deleteRecursively()
    }

    @Test fun discoveryReusesTodaysDailyAndRotatesOnlyGuessOnRefresh() = runBlocking {
        // 用已缓存的榜单模拟相同上游响应，确保换批来自选曲本身。
        val boards = listOf("16", "17", "93").associateWith { board ->
            (1..75).map { index ->
                OnlineSong(JSONObject().put("source", "kw").put("songmid", "$board-$index")
                    .put("name", "$board song $index").put("singer", "artist $index"))
            }
        }
        suspend fun seedBoards() {
            Recommender.beginDiscoveryRefresh()
            for ((board, songs) in boards) {
                val key = "recommend.base.board-songs.kw\u001f${board}\u001f1"
                Recommender.refreshShared(key, 60_000L, refresh = true) { SongPage(songs, songs.size, 1, 1) }
            }
        }
        seedBoards()
        val daily = Recommender.daily(snapshotContext).map { it.uid }
        val first = Recommender.guess(snapshotContext).map { it.uid }
        assertEquals(30, daily.size)
        assertEquals(30, first.size)
        assertTrue(daily.intersect(first.toSet()).isEmpty())
        assertEquals(first, Recommender.guess(snapshotContext).map { it.uid })

        seedBoards()
        val next = Recommender.guess(snapshotContext, refresh = true).map { it.uid }
        assertEquals(30, next.size)
        assertTrue(next.intersect((daily + first).toSet()).isEmpty())
        assertEquals(next, Recommender.peekGuess()?.map { it.uid })

        OnlineCache.clear()
        assertNull(Recommender.peekDaily())
        assertEquals(daily, Recommender.daily(snapshotContext, refresh = true).map { it.uid })
        assertEquals(daily, Recommender.peekDaily()?.map { it.uid })
    }

    @Test fun manualRefreshCompletesPartialDailyFromDiskAndKeepsTheOriginalOrder() = runBlocking {
        val key = dailyRecommendationCacheKey(LocalDate.now().toEpochDay())
        val original = listOf(recommendedSong("saved-b"), recommendedSong("saved-a"))
        fun ids(songs: List<OnlineSong>) = songs.map(OnlineSong::uid)
        suspend fun seedBoards(candidates: List<OnlineSong>) {
            Recommender.beginDiscoveryRefresh()
            for (board in listOf("16", "17", "93")) {
                val boardKey = "recommend.base.board-songs.kw\u001f${board}\u001f1"
                Recommender.refreshShared(boardKey, 60_000L, refresh = true) { SongPage(candidates, candidates.size, 1, 1) }
            }
        }

        assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, key, original, snapshotToken(key)))
        assertEquals(ids(original), ids(Recommender.daily(snapshotContext)))
        seedBoards(original)
        assertEquals(ids(original), ids(Recommender.daily(snapshotContext, refresh = true)))

        OnlineCache.clear()
        val candidates = (1..60).map { index ->
            OnlineSong(JSONObject().put("source", "kw").put("songmid", "new-$index")
                .put("name", "New song $index").put("singer", "Artist $index"))
        }
        seedBoards(original + candidates)
        val repaired = Recommender.daily(snapshotContext, refresh = true)
        assertEquals(30, repaired.size)
        assertEquals(30, ids(repaired).distinct().size)
        assertEquals(ids(original), ids(repaired.take(original.size)))
        assertEquals(ids(repaired), ids(requireNotNull(Recommender.peekDaily())))
        OnlineCache.clear()
        assertEquals(ids(repaired), ids(Recommender.daily(snapshotContext, refresh = true)))
    }

    @Test fun ttlMissRetainsSnapshotForImmediatePlayback() {
        val queue = listOf("old")
        OnlineCache.put("songs", queue)
        assertSame(queue, OnlineCache.get<List<String>>("songs", Long.MAX_VALUE))
        assertNull(OnlineCache.get<List<String>>("songs", -1))
        assertSame(queue, OnlineCache.peek<List<String>>("songs"))
    }

    @Test fun chapterSearchFindsPagesCachedByOtherWindowsWithoutMixingBooks() {
        val book = "playlistDetail.book.book_album_123"
        val chapters = KwBookApi.BookChapters(emptyList(), true, page = 3)
        OnlineCache.put(bookCatalogPageCacheKey(book, 3), chapters)
        OnlineCache.put(bookCatalogPageCacheKey("${book}4", 4), chapters.copy(page = 4))
        OnlineCache.put(book, chapters.copy(page = 1))

        assertEquals(mapOf(3 to chapters), OnlineCache.cachedBookChapterPages(book))
    }

    @Test fun emptyCatalogResponseKeepsThePreviousCacheAndObservesItsGeneration() {
        val key = "playlists.kw.hot."
        val previous = CachedPlaylistPage(listOf(playlist("1")), page = 1, hasMore = false)
        OnlineCache.put(key, previous)
        val token = snapshotToken(key)

        assertEquals(0L, OnlineCache.putPageIfCurrent(token, key, null))
        assertEquals(previous, OnlineCache.peek<CachedPlaylistPage>(key))
        OnlineCache.clear(key)
        assertNull(OnlineCache.putPageIfCurrent(token, key, null))
        assertNull(OnlineCache.peek<CachedPlaylistPage>(key))
    }

    @Test fun leastRecentlyUsedEntryEvictedAndReplacementDoesNotGrowCache() {
        repeat(OnlineCache.MAX_ENTRIES) { OnlineCache.put("$it", it) }
        assertEquals(0, OnlineCache.peek<Int>("0"))
        OnlineCache.put("0", 42)
        OnlineCache.put("new", 999)
        assertNull(OnlineCache.peek<Int>("1"))
        assertEquals(42, OnlineCache.peek<Int>("0"))
        assertEquals(999, OnlineCache.peek<Int>("new"))
    }

    @Test fun freshHitDoesNotInvokeLoader() = runBlocking {
        OnlineCache.put("songs", listOf("cached"))
        assertEquals(listOf("cached"), OnlineCache.refresh<List<String>>("songs", Long.MAX_VALUE) { error("unexpected fetch") })
    }

    @Test fun pageSnapshotArrivingAfterInitialPeekIsStillAppliedByRefresh() = runBlocking {
        val key = "boardSongsPage.kw.test"
        assertNull(OnlineCache.peek<SongPage>(key))
        val song = OnlineSong(org.json.JSONObject().put("source", "kw").put("songmid", "one"))
        val page = SongPage(listOf(song), 2, 1, 2)
        OnlineCache.put(key, page)
        val loaded = OnlineCache.refresh<SongPage>(key, Long.MAX_VALUE) { error("unexpected fetch") }
        assertSame(page, loaded)
        assertTrue(loaded.hasMore())
        assertEquals(listOf(song), loaded.list)
    }

    @Test fun detailSnapshotsRestoreMergedCursorAndTerminalStateOnReentry() = runBlocking {
        val song = OnlineSong(org.json.JSONObject().put("source", "kw").put("songmid", "song"))
        val songSnapshot = SongPage(
            entries = listOf(song),
            total = 1,
            page = 2,
            allPage = 2,
            snapshotHasMore = false,
            memberUids = listOf("kw_song", "kw_missing-details", null),
        )
        val bookSnapshot = KwBookApi.BookChapters(
            items = listOf(song),
            hasMore = false,
            metadata = KwBookApi.BookMetadata(total = 1),
            page = 2,
        )

        OnlineCache.put("playlistDetail.kw.song", songSnapshot)
        OnlineCache.put("playlistDetail.book.book", bookSnapshot)

        val restoredSongs = OnlineCache.refresh<SongPage>("playlistDetail.kw.song", Long.MAX_VALUE) {
            error("unexpected song reload")
        }
        val restoredBook = OnlineCache.refresh<KwBookApi.BookChapters>("playlistDetail.book.book", Long.MAX_VALUE) {
            error("unexpected book reload")
        }

        assertEquals(2, restoredSongs.page)
        assertFalse(restoredSongs.hasMore())
        assertEquals(songSnapshot.memberUids, restoredSongs.memberUids)
        assertEquals(2, restoredBook.page)
        assertEquals(1, restoredBook.total)
        assertFalse(restoredBook.hasMore)
    }

    @Test fun boardListDiskSnapshotRestoresWithoutRefreshingItsSavedAt() = runBlocking {
        val key = "boards.kw.disk"
        val boards = listOf(BoardItem("1", "热歌榜", "bang-1", "https://img/1"))
        val savedAtMs = System.currentTimeMillis() - OnlineCache.CATALOG_TTL_MS * 2

        assertTrue(
            OnlineCache.persistBoardList(
                snapshotContext,
                key,
                boards,
                snapshotToken(key),
                savedAtMs,
            ),
        )
        OnlineCache.clear(key)

        assertEquals(boards, OnlineCache.hydrateBoardList(snapshotContext, key))
        assertEquals(boards, OnlineCache.peek<List<BoardItem>>(key))
        assertNull(OnlineCache.get<List<BoardItem>>(key, OnlineCache.CATALOG_TTL_MS))
    }

    @Test fun playlistDiskSnapshotRestoresOnlyFirstPageMetadata() = runBlocking {
        val key = "playlists.kw.hot.all"
        val firstPage = CachedPlaylistPage(
            list = listOf(playlist("p1"), playlist("p2")),
            page = 1,
            hasMore = true,
            total = 60,
        )

        assertTrue(
            OnlineCache.persistPlaylistFirstPage(
                snapshotContext,
                key,
                firstPage,
                snapshotToken(key),
            ),
        )
        OnlineCache.clear(key)

        val restored = checkNotNull(OnlineCache.hydratePlaylistFirstPage(snapshotContext, key))
        assertEquals(1, restored.page)
        assertTrue(restored.hasMore)
        assertEquals(60, restored.total)
        assertEquals(listOf("p1", "p2"), restored.list.map(OnlinePlaylist::id))
    }

    @Test fun multiPagePlaylistSnapshotIsRejectedInsteadOfBecomingFirstPage() = runBlocking {
        val key = "playlists.kw.hot.multi"
        val merged = CachedPlaylistPage(
            list = listOf(playlist("p1"), playlist("p2")),
            page = 2,
            hasMore = true,
            total = 60,
        )

        assertFalse(
            OnlineCache.persistPlaylistFirstPage(
                snapshotContext,
                key,
                merged,
                snapshotToken(key),
            ),
        )
        assertNull(OnlineCache.hydratePlaylistFirstPage(snapshotContext, key))
    }

    @Test fun dailyRecommendationRestoresFirstBatchWithPlaybackMetadata() = runBlocking {
        val key = dailyRecommendationCacheKey(LocalDate.now().toEpochDay())
        val songs = listOf(recommendedSong("a"), recommendedSong("b"))
        assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, key, songs, snapshotToken(key)))
        assertFalse(OnlineCache.persistDailyRecommendation(snapshotContext, key, songs.reversed(), snapshotToken(key)))
        OnlineCache.clear()

        val restored = requireNotNull(OnlineCache.hydrateDailyRecommendation(snapshotContext, key, snapshotToken(key)))
        assertEquals(songs.map(OnlineSong::uid), restored.map(OnlineSong::uid))
        assertEquals(songs.map(OnlineSong::name), restored.map(OnlineSong::name))
        assertEquals(listOf("file-a", "file-b"), restored.map {
            it.raw.getJSONObject("_types").getJSONObject("flac").getString("hash")
        })
        assertNull(OnlineCache.hydrateDailyRecommendation(snapshotContext, key, snapshotToken(key)))
        assertSame(restored, OnlineCache.peek<List<OnlineSong>>(key))
    }

    @Test fun dailyRecommendationOnlyAppendsToTheStoredSongOrder() = runBlocking {
        val key = dailyRecommendationCacheKey(LocalDate.now().toEpochDay())
        val full = (1..30).map { recommendedSong(it.toString()) }
        val partial = full.take(3)

        assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, key, partial, snapshotToken(key)))
        assertFalse(OnlineCache.persistDailyRecommendation(snapshotContext, key, partial.take(2), snapshotToken(key)))
        assertFalse(
            OnlineCache.persistDailyRecommendation(snapshotContext, key, partial.reversed() + full[3], snapshotToken(key)),
        )
        assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, key, full, snapshotToken(key)))
        assertFalse(OnlineCache.persistDailyRecommendation(snapshotContext, key, full, snapshotToken(key)))
        assertFalse(OnlineCache.persistDailyRecommendation(snapshotContext, key, full.reversed(), snapshotToken(key)))

        val restored = OnlineCache.hydrateDailyRecommendation(snapshotContext, key, snapshotToken(key))
        assertEquals(full.map(OnlineSong::uid), restored?.map(OnlineSong::uid))
    }

    @Test fun dailyRecommendationReplacesObsoleteOrCorruptSnapshotInOneFile() = runBlocking {
        val day = LocalDate.now().toEpochDay()
        val today = dailyRecommendationCacheKey(day)
        val yesterday = dailyRecommendationCacheKey(day - 1)
        val songs = listOf(recommendedSong("a"))
        assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, today, songs, snapshotToken(today)))
        assertFalse(OnlineCache.persistDailyRecommendation(snapshotContext, yesterday, songs, snapshotToken(yesterday)))
        val directory = snapshotRoot.resolve(SNAPSHOT_DIRECTORY)
        val file = requireNotNull(directory.listFiles()?.single())
        val staleSnapshots = listOf(
            yesterday to songs,
            "$DAILY_RECOMMENDATION_NAMESPACE.v0.$day" to songs,
            today to (songs + songs),
        )
        for ((key, items) in staleSnapshots) {
            file.writeBytes(OnlineCacheSnapshotCodec.encodeDailyRecommendation(key, items, System.currentTimeMillis()))
            OnlineCache.clear()

            assertNull(OnlineCache.hydrateDailyRecommendation(snapshotContext, today, snapshotToken(today)))
            assertFalse(file.exists())
            assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, today, songs, snapshotToken(today)))
            assertEquals(listOf(file), directory.listFiles()?.toList())
        }
    }

    @Test fun clearingDiskFencesPendingDailyRecommendationWrites() = runBlocking {
        val key = dailyRecommendationCacheKey(LocalDate.now().toEpochDay())
        val songs = listOf(recommendedSong("a"))
        val pending = snapshotToken(key)
        assertTrue(OnlineCache.persistDailyRecommendation(snapshotContext, key, songs, pending))

        OnlineCache.clearDisk(snapshotContext)
        assertFalse(OnlineCache.persistDailyRecommendation(snapshotContext, key, songs, pending))
        assertNull(OnlineCache.hydrateDailyRecommendation(snapshotContext, key, snapshotToken(key)))
        assertFalse(snapshotRoot.resolve(SNAPSHOT_DIRECTORY).exists())
    }

    private fun bookSections(name: String) = (BookShelfTitles + "其他推荐").mapIndexed { index, title ->
        val book = OnlinePlaylist(JSONObject().put("source", "kw").put("kind", "book")
            .put("id", "book_album_123").put("name", name).put("author", "作者")
            .put("img", "https://example.org/cover.jpg").put("total", 23))
        KwBookApi.BookSection("book_18_$index", title, listOf(book))
    }

    @Test fun bookShelvesRestoredFromDiskKeepTheirOriginalTwelveHourWindow() = runBlocking {
        val key = KwBookApi.HOME_SECTIONS_KEY
        val writtenAt = System.currentTimeMillis() - 11L * 60 * 60 * 1000
        val sections = bookSections("原书目")
        assertTrue(OnlineCache.persistBookSections(snapshotContext, sections, snapshotToken(key), writtenAt))
        OnlineCache.clear()
        val cached = KwBookApi.homeSections(snapshotContext) { error("11 小时内不应重新请求") }
        assertEquals(sections.map { it.title }, cached.map { it.title })
        val book = cached.first().items.single()
        assertEquals("原书目", book.name)
        assertEquals("https://example.org/cover.jpg", book.img)
        assertEquals(23, book.total)
        assertTrue(book.isBookAlbum)
        assertNull(OnlineCache.get<List<KwBookApi.BookSection>>(key, 10L * 60 * 60 * 1000))
        KwBookApi.homeSections(snapshotContext, refresh = true) { bookSections("手动刷新") }
        OnlineCache.clear()
        val after = KwBookApi.homeSections(snapshotContext) { error("刷新结果应已持久化") }
        assertEquals("手动刷新", after.first().items.single().name)
    }

    @Test fun staleBookShelvesAppearBeforeRequestAndSurviveEmptyOrPartialRefresh() = runBlocking {
        val key = KwBookApi.HOME_SECTIONS_KEY
        val writtenAt = System.currentTimeMillis() - 13L * 60 * 60 * 1000
        assertTrue(OnlineCache.persistBookSections(snapshotContext, bookSections("旧书"), snapshotToken(key), writtenAt))
        for (response in listOf(emptyList(), bookSections("缺栏").drop(1), bookSections("新书"))) {
            OnlineCache.clear()
            var shown: String? = null
            val result = KwBookApi.homeSections(snapshotContext, onCached = {
                shown = it.first().items.single().name
            }) {
                assertEquals("旧书", shown)
                response
            }
            assertSame(response, result)
        }
        OnlineCache.clear()
        val restored = KwBookApi.homeSections(snapshotContext) { error("新书已落盘") }
        assertEquals("新书", restored.first().items.single().name)
    }

    @Test fun invalidBookSnapshotsAreDiscardedAndClearFencesLateWrites() = runBlocking {
        val key = KwBookApi.HOME_SECTIONS_KEY
        val sections = bookSections("完整内容")
        KwBookApi.homeSections(snapshotContext) { sections }
        val file = snapshotRoot.resolve(SNAPSHOT_DIRECTORY).listFiles()!!.single()
        file.writeText(file.readText().replace("book_album_123", "music_123"))
        OnlineCache.clear()
        val token = snapshotToken(key)
        assertNull(OnlineCache.hydrateBookSections(snapshotContext, token))
        assertFalse(file.exists())
        OnlineCache.clearDisk(snapshotContext)
        assertFalse(OnlineCache.persistBookSections(snapshotContext, sections, token, System.currentTimeMillis()))
        assertFalse(file.exists())
    }

    @Test fun firstPagesKeepSeparateClocksAndOnlyMemoryAdvancesTheCursor() = runBlocking {
        val hour = 60L * 60 * 1000
        val rank = "book.rank.13.27"
        val library = "book.library.42.tsScore"
        assertEquals(6 * hour, bookCatalogTtlMs(rank))
        assertEquals(12 * hour, bookCatalogTtlMs(library))
        assertEquals(12 * hour, bookCatalogTtlMs("book.author.fixture"))
        assertEquals(6 * hour, bookCatalogTtlMs("boardBooksPage.tx.42"))
        val keys = listOf(rank, "book.rank.13.29", library, "book.library.42.pubDate", "book.library.0.tsScore", "book.author.fixture", "boardBooksPage.kw.3")
        for (key in keys) {
            val first = BookCatalogSnapshot(bookSections(key).first().items, 1, hasMore = true, total = 28)
            OnlineCache.storeBookPage(snapshotContext, key, snapshotToken(key), BookCatalogSnapshot(), first)
        }
        val files = snapshotRoot.resolve(SNAPSHOT_DIRECTORY).listFiles()!!
        assertEquals(keys.size, files.size)
        val written = System.currentTimeMillis() - 7 * hour
        files.forEach { it.writeText(JSONObject(it.readText()).put("writtenAt", written).toString()) }
        OnlineCache.clear()
        for (key in keys) {
            val first = checkNotNull(OnlineCache.hydrateBookPage(snapshotContext, key))
            assertEquals(key, first.items.single().name)
            assertTrue(first.hasMore)
            assertEquals(28, first.total)
            val second = first.withPage(KwBookApi.BookPage(emptyList(), hasMore = false, total = 28), 2)
            OnlineCache.storeBookPage(snapshotContext, key, snapshotToken(key), first, second)
            assertSame(second, OnlineCache.peek<BookCatalogSnapshot>(key))
            val cached = OnlineCache.get<BookCatalogSnapshot>(key, bookCatalogTtlMs(key))
            if (bookCatalogTtlMs(key) == 6 * hour) assertNull(cached) else assertSame(second, cached)
            OnlineCache.clear(key)
            val restored = checkNotNull(OnlineCache.hydrateBookPage(snapshotContext, key))
            assertEquals(1, restored.page)
            assertTrue(restored.hasMore)
            assertEquals(key, restored.items.single().name)
        }
    }

    @Test fun bookMetadataPersistsSevenDaysWithSortsScopedToCategory() = runBlocking {
        val day = 24L * 60 * 60 * 1000
        assertEquals(7 * day, BOOK_METADATA_TTL)
        val categories = listOf(KwBookApi.BookTag("0", "全部"), KwBookApi.BookTag("42", "都市"))
        val sorts = listOf(KwBookApi.BookTag("tsScore", "综合"), KwBookApi.BookTag("pubDate", "最新"))
        val tabs = listOf(KwBookApi.BookRankTab("13", "热播榜", listOf(KwBookApi.BookTag("27", "总榜"))))
        OnlineCache.bookRankTabs(snapshotContext) { tabs }
        OnlineCache.bookLibraryTags(snapshotContext) { categories }
        OnlineCache.bookLibraryTags(snapshotContext, "0") { sorts }
        OnlineCache.bookLibraryTags(snapshotContext, "42") { sorts.reversed() }
        val files = snapshotRoot.resolve(SNAPSHOT_DIRECTORY).listFiles()!!
        assertEquals(4, files.size)
        fun age(days: Int) {
            OnlineCache.clear()
            files.forEach { it.writeText(JSONObject(it.readText()).put("writtenAt", System.currentTimeMillis() - days * day).toString()) }
        }
        age(6)
        assertEquals(tabs, OnlineCache.bookRankTabs(snapshotContext) { error("榜单分类应命中磁盘") })
        assertEquals(categories, OnlineCache.bookLibraryTags(snapshotContext) { error("分类应命中磁盘") })
        assertEquals(sorts, OnlineCache.bookLibraryTags(snapshotContext, "0") { error("排序应命中磁盘") })
        assertEquals(sorts.reversed(), OnlineCache.bookLibraryTags(snapshotContext, "42") { error("题材独立") })
        age(8)
        assertEquals(sorts, OnlineCache.bookLibraryTags(snapshotContext, "42") { sorts })
        assertEquals(categories.reversed(), OnlineCache.bookLibraryTags(snapshotContext) { categories.reversed() })
        assertEquals(emptyList<KwBookApi.BookRankTab>(), OnlineCache.bookRankTabs(snapshotContext) { emptyList() })
        assertNull(OnlineCache.peek<Any>(BOOK_RANK_TABS_KEY))
    }

    @Test fun bookCachePreservesFilteredPagesAndRejectsInvalidDataOrLateWrites() = runBlocking {
        val key = "book.rank.13.27"
        val first = BookCatalogSnapshot(page = 1, hasMore = true, total = 51)
        val token = snapshotToken(key)
        OnlineCache.storeBookPage(snapshotContext, key, token, BookCatalogSnapshot(), first)
        OnlineCache.clear()
        assertEquals(first, OnlineCache.hydrateBookPage(snapshotContext, key))
        val file = snapshotRoot.resolve(SNAPSHOT_DIRECTORY).listFiles()!!.single()
        file.writeText(JSONObject(file.readText()).put("page", 2).toString())
        OnlineCache.clear()
        assertNull(OnlineCache.hydrateBookPage(snapshotContext, key))
        assertFalse(file.exists())
        val pending = snapshotToken(key)
        OnlineCache.clearDisk(snapshotContext)
        OnlineCache.storeBookPage(snapshotContext, key, pending, BookCatalogSnapshot(), first)
        assertNull(OnlineCache.peek<Any>(key))
        assertFalse(file.exists())
    }

    @Test fun corruptedDiskSnapshotFallsBackToNetwork() = runBlocking {
        val key = "boards.kg.disk"
        assertTrue(
            OnlineCache.persistBoardList(
                snapshotContext,
                key,
                listOf(BoardItem("1", "榜单", "bang-1")),
                snapshotToken(key),
            ),
        )
        OnlineCache.clear(key)
        val snapshotFile = checkNotNull(snapshotRoot.resolve(SNAPSHOT_DIRECTORY).listFiles()?.single())
        snapshotFile.writeText("not-json")

        assertNull(OnlineCache.hydrateBoardList(snapshotContext, key))
        assertFalse(snapshotFile.exists())
    }

    @Test fun clearBlocksLatePageResponseFromMemoryAndDisk() = runBlocking {
        val key = "boards.kw.clear-race"
        val token = checkNotNull(OnlineCache.capturePageSnapshot(key))
        val response = CompletableDeferred<List<BoardItem>>()
        val oldRequest = async {
            val boards = response.await()
            val writtenAtMs = OnlineCache.putPageIfCurrent(token, key, boards)
            val saved = OnlineCache.persistBoardList(
                snapshotContext,
                key,
                boards,
                token,
                System.currentTimeMillis(),
            )
            writtenAtMs to saved
        }

        OnlineCache.clearDisk(snapshotContext)
        response.complete(listOf(BoardItem("old", "旧榜单", "old-bangid")))

        val (writtenAtMs, saved) = oldRequest.await()
        assertNull(writtenAtMs)
        assertFalse(saved)
        assertNull(OnlineCache.peek<List<BoardItem>>(key))
        assertFalse(snapshotRoot.resolve(SNAPSHOT_DIRECTORY).exists())
    }

    @Test fun clearDiskRemovesSnapshotsWithoutLeavingOldFiles() = runBlocking {
        val key = "boards.wy.disk"
        assertTrue(
            OnlineCache.persistBoardList(
                snapshotContext,
                key,
                listOf(BoardItem("1", "榜单", "bang-1")),
                snapshotToken(key),
            ),
        )

        OnlineCache.clear()
        OnlineCache.clearDisk(snapshotContext)

        assertFalse(snapshotRoot.resolve("online-cache-v1").exists())
        assertNull(OnlineCache.hydrateBoardList(snapshotContext, key))
    }

    @Test fun diskEvictionProtectsRecentHomeSnapshotsAheadOfDetailPages() = runBlocking {
        val now = System.currentTimeMillis()
        val homeKeys = (0 until 32).map { index -> "discover.home.slot$index" }
        val detailKeys = (0 until 110).map { index -> "playlistSongs.kw.detail$index" }
        val sampleSongs = listOf(recommendedSong("song-1"))
        val samplePage = SongPage(sampleSongs, total = 10, page = 1, allPage = 2)

        homeKeys.forEachIndexed { index, key ->
            val token = snapshotToken(key)
            val savedAt = now - 60_000L - (32 - index) * 1_000L
            assertTrue(OnlineCache.persist(snapshotContext, key, sampleSongs, token, savedAt, songListCodec))
        }
        detailKeys.forEachIndexed { index, key ->
            val token = snapshotToken(key)
            val savedAt = now - (110 - index) * 10L
            assertTrue(OnlineCache.persist(snapshotContext, key, samplePage, token, savedAt, songPageCodec))
        }

        val directory = snapshotRoot.resolve(SNAPSHOT_DIRECTORY)
        val files = directory.listFiles()!!.filter { it.extension == "json" }
        assertEquals(ONLINE_CACHE_SNAPSHOT_MAX_ENTRIES, files.size)
        OnlineCache.clear()
        for (key in homeKeys) {
            assertNotNull("home snapshot must survive detail churn: $key",
                OnlineCache.hydrate(snapshotContext, key, songListCodec))
        }
        assertNull("oldest detail should be evicted first",
            OnlineCache.hydrate(snapshotContext, detailKeys.first(), songPageCodec))
        assertNotNull("newest detail should remain cached",
            OnlineCache.hydrate(snapshotContext, detailKeys.last(), songPageCodec))
    }

    @Test fun trimDiskRetainsPriorityHomeSnapshotBeforeNewerDetailSnapshot() = runBlocking {
        val now = System.currentTimeMillis()
        val homeKey = "search.home.hot.Song.kw"
        val detailKey = "playlistSongs.kw.large-detail"
        val homeWords = listOf("热搜词")
        val detailPage = SongPage((1..20).map { recommendedSong("s$it") }, total = 20, page = 1, allPage = 1)
        assertTrue(OnlineCache.persist(snapshotContext, homeKey, homeWords, snapshotToken(homeKey), now - 30_000L, wordListCodec))
        assertTrue(OnlineCache.persist(snapshotContext, detailKey, detailPage, snapshotToken(detailKey), now, songPageCodec))

        val dir = snapshotRoot.resolve(SNAPSHOT_DIRECTORY)
        val homeSize = dir.listFiles()!!.single { !it.name.startsWith("detail-") }.length()
        assertEquals(homeSize, OnlineCache.trimDisk(snapshotContext, homeSize))
        OnlineCache.clear()
        assertEquals(homeWords, OnlineCache.hydrate(snapshotContext, homeKey, wordListCodec))
        assertNull(OnlineCache.hydrate(snapshotContext, detailKey, songPageCodec))
    }

    @Test fun songPageCodecAndPlaylistWindowPreserveFreshnessAndRejectStaleAppends() = runBlocking {
        val songs = listOf(recommendedSong("a"), recommendedSong("b"))
        val page = SongPage(
            entries = songs,
            total = 40,
            page = 2,
            allPage = 4,
            snapshotHasMore = true,
            playlistName = "测试歌单",
            playlistCover = "https://example.test/cover.jpg",
            pageSize = 20,
            rawCount = 2,
            receivedCount = 22,
            memberUids = listOf("kw_a", null, "kw_b"),
        )
        val encoded = songPageCodec.encode(page)
        val decoded = requireNotNull(songPageCodec.decode(encoded))
        assertEquals(songs.map(OnlineSong::uid), decoded.list.map(OnlineSong::uid))
        assertEquals(2, decoded.page)
        assertEquals(40, decoded.total)
        assertEquals(4, decoded.allPage)
        assertEquals(20, decoded.pageSize)
        assertEquals(2, decoded.rawCount)
        assertEquals(22, decoded.receivedCount)
        assertTrue(decoded.hasMore())
        assertEquals("测试歌单", decoded.playlistName)
        assertEquals("https://example.test/cover.jpg", decoded.playlistCover)
        assertEquals(listOf("kw_a", null, "kw_b"), decoded.memberUids)
        assertNull(songPageCodec.decode(encoded.put("received", 0)))
        assertNull(songPageCodec.decode(JSONObject().put("items", org.json.JSONArray())))

        val entryKey = "playlistSongs.kw.window-test"
        val detailKey = "playlistDetail.kw.window-test"
        val first = SongPage(listOf(recommendedSong("1")), total = 2, page = 1, allPage = 2)
        val writtenAt = System.currentTimeMillis() - PLAYLIST_DETAIL_TTL_MS - 60_000L
        assertTrue(OnlineCache.persist(snapshotContext, entryKey, first, snapshotToken(entryKey), writtenAt, songPageCodec))
        OnlineCache.clear(entryKey)
        val hydrated = requireNotNull(OnlineCache.hydrate(snapshotContext, entryKey, songPageCodec))
        OnlineCache.rememberPlaylistWindow(entryKey, detailKey, hydrated)
        val appended = hydrated.append(SongPage(listOf(recommendedSong("2")), total = 2, page = 2, allPage = 2), 2)
        assertTrue(OnlineCache.replaceIfSame(detailKey, hydrated, appended))
        assertEquals(listOf("kw_1", "kw_2"), OnlineCache.peek<SongPage>(detailKey)?.list?.map(OnlineSong::uid))
        assertNull(OnlineCache.get<SongPage>(detailKey, PLAYLIST_DETAIL_TTL_MS))

        val replacement = SongPage(listOf(recommendedSong("3")), total = 1, page = 1, allPage = 1)
        OnlineCache.put(detailKey, replacement)
        assertFalse(OnlineCache.replaceIfSame(detailKey, appended, hydrated))
        assertSame(replacement, OnlineCache.peek<SongPage>(detailKey))
    }

    @Test fun futureTimestampedDiskSnapshotAndEntryAreNotTreatedAsFresh() = runBlocking {
        val key = "discover.home.clock-skew"
        val songs = listOf(recommendedSong("skew-1"))
        val future = System.currentTimeMillis() + 60_000L
        val encoded = OnlineCacheSnapshotCodec.encodePage(key, songListCodec, songs, future)
        assertNull(OnlineCacheSnapshotCodec.decodePage(key, songListCodec, encoded, System.currentTimeMillis()))

        val staleKey = "search.home.hot.Song.kw"
        val words = listOf("未来时间")
        val file = snapshotRoot.resolve(SNAPSHOT_DIRECTORY).apply { mkdirs() }
            .resolve("${staleKey.sha256Hex()}.json")
        file.writeBytes(OnlineCacheSnapshotCodec.encodePage(staleKey, wordListCodec, words, future))
        assertNull(OnlineCache.hydrate(snapshotContext, staleKey, wordListCodec))
    }

    @Test fun staleRefreshIsSingleFlightAndDoesNotMutatePlayingSnapshot() = runBlocking {
        val snapshot = listOf("old")
        OnlineCache.put("songs", snapshot)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async { OnlineCache.refresh("songs", -1) { started.complete(Unit); release.await(); listOf("new") } }
        started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            OnlineCache.refresh<List<String>>("songs", -1) { error("duplicate request") }
        }
        assertSame(snapshot, OnlineCache.peek<List<String>>("songs"))
        release.complete(Unit)
        assertEquals(listOf("new"), first.await())
        assertEquals(listOf("new"), second.await())
        assertEquals(listOf("old"), snapshot)
        assertEquals(listOf("new"), OnlineCache.get<List<String>>("songs", Long.MAX_VALUE))
    }

    @Test fun unobservedDefaultRefreshContinuesAndCachesItsResult() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val request = async {
            OnlineCache.refresh<List<String>>("background-refresh", 1_000) {
                started.complete(Unit)
                release.await()
                listOf("cached-after-cancel")
            }
        }
        withTimeout(2_000) { started.await() }
        val pending = requireNotNull(OnlineCache.pendingRefresh<List<String>>("background-refresh"))

        request.cancelAndJoin()
        assertTrue("default refresh should remain alive without waiters", pending.isActive)
        release.complete(Unit)

        assertEquals(listOf("cached-after-cancel"), pending.await())
        assertEquals(listOf("cached-after-cancel"), OnlineCache.peek<List<String>>("background-refresh"))
    }

    @Test fun cancellingOneWaiterDoesNotCancelSharedRefresh() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async {
            OnlineCache.refresh("songs", 1000, cancelWhenUnobserved = true) {
                started.complete(Unit)
                release.await()
                listOf("new")
            }
        }
        started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            OnlineCache.refresh<List<String>>("songs", 1000, cancelWhenUnobserved = true) {
                error("duplicate request")
            }
        }
        first.cancelAndJoin()
        release.complete(Unit)
        assertEquals(listOf("new"), second.await())
    }

    @Test fun cancellingLastOptedInWaiterRetiresRefreshAndAllowsRetry() = runBlocking {
        val key = "resolver:matches:cancel-retry"
        val started = CompletableDeferred<Unit>()
        val loaderCancelled = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var searchCalls = 0

        val abandoned = async(start = CoroutineStart.UNDISPATCHED) {
            OnlineCache.refresh<List<String>>(key, 1_000, cancelWhenUnobserved = true) {
                searchCalls++
                started.complete(Unit)
                try {
                    never.await()
                    listOf("retired")
                } finally {
                    loaderCancelled.complete(Unit)
                }
            }
        }
        withTimeout(2_000) { started.await() }
        assertNotNull(OnlineCache.pendingRefresh<List<String>>(key))

        abandoned.cancelAndJoin()
        withTimeout(2_000) { loaderCancelled.await() }
        assertNull(OnlineCache.pendingRefresh<List<String>>(key))

        val recovered = OnlineCache.refresh<List<String>>(key, 1_000, cancelWhenUnobserved = true) {
            searchCalls++
            listOf("recovered")
        }
        assertEquals(listOf("recovered"), recovered)
        assertEquals(2, searchCalls)
    }

    @Test fun replacedRefreshStillStopsOnLastWaiterCancellationOrCacheClear() = runBlocking {
        for (clear in listOf(false, true)) {
            val key = "resolver:matches:replaced-$clear"
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val response = CompletableDeferred<List<String>>()
            val old = async {
                OnlineCache.refresh(key, 1_000, cancelWhenUnobserved = true) {
                    try { started.complete(Unit); response.await() }
                    finally { stopped.complete(Unit) }
                }
            }
            try {
                withTimeout(5_000) { started.await() }
                assertEquals(listOf("new"), OnlineCache.refresh(key, 1_000, force = true) { listOf("new") })
                assertTrue("force preserves existing readers", old.isActive)
                if (clear) OnlineCache.clear(key) else old.cancelAndJoin()
                withTimeout(5_000) { stopped.await(); old.join() }
                assertTrue(old.isCancelled)
                assertEquals(if (clear) null else listOf("new"), OnlineCache.peek<List<String>>(key))
            } finally { response.complete(listOf("late")); old.cancelAndJoin() }
        }
    }

    @Test fun forcedRefreshIsKeyScopedAndRetiredSameKeyResultCannotOverwriteReplacement() = runBlocking {
        OnlineCache.put("a", listOf("a-old"))
        OnlineCache.put("b", listOf("b-old"))

        val oldAStarted = CompletableDeferred<Unit>()
        val releaseOldA = CompletableDeferred<Unit>()
        val oldALoaderFinished = CompletableDeferred<Unit>()
        val bStarted = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()
        val forcedAStarted = CompletableDeferred<Unit>()
        val releaseForcedA = CompletableDeferred<Unit>()
        try {
            val oldA = async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    OnlineCache.refresh<List<String>>("a", -1) {
                        oldAStarted.complete(Unit)
                        withContext(NonCancellable) {
                            try {
                                releaseOldA.await()
                                listOf("a-late")
                            } finally {
                                oldALoaderFinished.complete(Unit)
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    emptyList()
                }
            }
            withTimeout(2_000) { oldAStarted.await() }

            val b = async(start = CoroutineStart.UNDISPATCHED) {
                OnlineCache.refresh<List<String>>("b", -1) {
                    bStarted.complete(Unit)
                    releaseB.await()
                    listOf("b-new")
                }
            }
            withTimeout(2_000) { bStarted.await() }

            val forcedA = async(start = CoroutineStart.UNDISPATCHED) {
                OnlineCache.refresh<List<String>>("a", Long.MAX_VALUE, force = true) {
                    forcedAStarted.complete(Unit)
                    releaseForcedA.await()
                    listOf("a-new")
                }
            }
            withTimeout(2_000) { forcedAStarted.await() }

            // 强刷绕过新鲜TTL，但新结果提交前原缓存仍可读；不同key的请求和缓存保持不变。
            assertEquals(listOf("a-old"), OnlineCache.peek<List<String>>("a"))
            assertEquals(listOf("b-old"), OnlineCache.peek<List<String>>("b"))
            assertTrue(b.isActive)

            releaseForcedA.complete(Unit)
            assertEquals(listOf("a-new"), forcedA.await())
            assertEquals(listOf("a-new"), OnlineCache.peek<List<String>>("a"))
            assertTrue("refreshing a must not cancel the in-flight b refresh", b.isActive)

            releaseB.complete(Unit)
            assertEquals(listOf("b-new"), b.await())
            releaseOldA.complete(Unit)
            withTimeout(2_000) { oldALoaderFinished.await() }
            assertEquals(listOf("a-late"), withTimeout(2_000) { oldA.await() })

            assertEquals(listOf("a-new"), OnlineCache.peek<List<String>>("a"))
            assertEquals(listOf("b-new"), OnlineCache.peek<List<String>>("b"))
        } finally {
            releaseForcedA.complete(Unit)
            releaseB.complete(Unit)
            releaseOldA.complete(Unit)
        }
    }

    @Test fun clearCancelsFetchAndPreventsLateRepopulation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val result = async { OnlineCache.refresh("songs", 1000) { started.complete(Unit); release.await(); listOf("old") } }
        started.await()
        OnlineCache.clear()
        OnlineCache.put("songs", listOf("after-clear"))
        release.complete(Unit)
        result.join()
        assertTrue(result.isCancelled)
        assertEquals(listOf("after-clear"), OnlineCache.peek<List<String>>("songs"))
    }

    @Test fun pageWriteDuringRefreshWinsOverLateResponse() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val result = async { OnlineCache.refresh("songs", -1) { started.complete(Unit); release.await(); listOf("late") } }
        started.await()
        OnlineCache.put("songs", listOf("page-refresh"))
        release.complete(Unit)
        result.await()
        assertEquals(listOf("page-refresh"), OnlineCache.peek<List<String>>("songs"))
    }

    @Test fun failedAndEmptyRefreshKeepOldValueAndAllowRetry() = runBlocking {
        OnlineCache.put("songs", listOf("old"))
        val failure = runCatching { OnlineCache.refresh<List<String>>("songs", -1) { error("offline") } }
        assertTrue(failure.isFailure)
        assertEquals(listOf("old"), OnlineCache.peek<List<String>>("songs"))
        assertTrue(OnlineCache.refresh("songs", -1) { emptyList<String>() }.isEmpty())
        assertEquals(listOf("old"), OnlineCache.peek<List<String>>("songs"))
        assertEquals(listOf("recovered"), OnlineCache.refresh("songs", -1) { listOf("recovered") })
    }
    @Test fun prefixClearOnlyCancelsMatchingRequestsAndKeepsPageCaches() = runBlocking {
        OnlineCache.put("resolver:matches:old", listOf("old"))
        OnlineCache.put("catalog:board", listOf("visible"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val matching = async {
            OnlineCache.refresh("resolver:matches:pending", 1000) {
                started.complete(Unit)
                release.await()
                listOf("late")
            }
        }
        started.await()
        OnlineCache.clear("resolver:matches:")
        release.complete(Unit)
        matching.join()
        assertTrue(matching.isCancelled)
        assertNull(OnlineCache.peek<List<String>>("resolver:matches:old"))
        assertNull(OnlineCache.peek<List<String>>("resolver:matches:pending"))
        assertEquals(listOf("visible"), OnlineCache.get<List<String>>("catalog:board", Long.MAX_VALUE))
        assertEquals(listOf("fresh"), OnlineCache.refresh("resolver:matches:pending", 1000) { listOf("fresh") })
    }

    @Test fun clearingLyricsReturnsNoCandidateAndKeepsItsCallerAlive() = runBlocking {
        withTimeout(3_000) {
            val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "fenced-lyric"))
            val key = "${SourceResolver.LYRIC_LOOKUP_PREFIX}${song.uid}"
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<OnlineLyric>()
            val producer = async {
                OnlineCache.refresh(key, 1000) {
                    started.complete(Unit)
                    reply.await()
                }
            }
            started.await()
            val request = async(start = CoroutineStart.UNDISPATCHED) {
                SourceResolver.lyric(snapshotContext, song)
            }
            OnlineCache.put("catalog:unrelated", "retained")
            OnlineCache.clear(SourceResolver.LYRIC_LOOKUP_PREFIX)

            assertNull(request.await())
            producer.join()
            assertTrue(producer.isCancelled)
            assertNull(OnlineCache.peek<OnlineLyric>(key))
            assertEquals("retained", OnlineCache.peek<String>("catalog:unrelated"))
        }
    }

    @Test fun cancellingLyricCallerDoesNotStopAnotherWaiterOrResumeCancelledWork() = runBlocking {
        withTimeout(3_000) {
            val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "cancelled-lyric"))
            val key = "${SourceResolver.LYRIC_LOOKUP_PREFIX}${song.uid}"
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<OnlineLyric>()
            val remainingWaiter = async {
                OnlineCache.refresh(key, 1000, cancelWhenUnobserved = true) {
                    started.complete(Unit)
                    reply.await()
                }
            }
            started.await()
            val resumed = CompletableDeferred<Unit>()
            val request = async(start = CoroutineStart.UNDISPATCHED) {
                SourceResolver.lyric(snapshotContext, song)
                resumed.complete(Unit)
            }

            request.cancelAndJoin()
            val expected = OnlineLyric("[00:00]找到歌词", source = song.source, song = song)
            reply.complete(expected)
            assertTrue(request.isCancelled)
            assertFalse(resumed.isCompleted)
            assertEquals(expected, remainingWaiter.await())
        }
    }

}


private fun snapshotToken(key: String): PageSnapshotToken =
    requireNotNull(OnlineCache.capturePageSnapshot(key))


private fun playlist(id: String): OnlinePlaylist = OnlinePlaylist(
    org.json.JSONObject()
        .put("id", id)
        .put("name", "歌单 $id")
        .put("source", "kw")
        .put("author", "作者")
        .put("play_count", "100")
)

private fun recommendedSong(id: String): OnlineSong = OnlineSong(
    JSONObject()
        .put("source", "kw")
        .put("songmid", id)
        .put("name", "推荐歌曲 $id")
        .put("_types", JSONObject().put("flac", JSONObject().put("hash", "file-$id"))),
)

private class SnapshotContext(private val root: File) : ContextWrapper(null) {
    override fun getCacheDir(): File = root
    override fun getApplicationContext(): Context = this
}
