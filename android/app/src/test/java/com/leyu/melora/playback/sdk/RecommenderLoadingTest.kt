package com.leyu.melora.playback.sdk

import android.content.Context
import android.content.ContextWrapper
import com.leyu.melora.playback.sdk.Recommender.mixBookCandidates
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecommenderLoadingTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private val testCachePrefix = "recommend.test.loading"

    @After
    fun cleanup() {
        OnlineCache.clear(testCachePrefix)
    }

    private fun book(id: Int, title: String = "作品$id", author: String = "") = OnlinePlaylist(
        JSONObject().put("id", "book_album_$id").put("name", title).put("source", "kw").put("author", author),
    )

    @Test
    fun `one complete section releases both stalled chart and search`() = runBlocking {
        val profile = BookRecommendations(emptyList(), emptyList(), emptyList(), emptyList())
        val books = (1..6).map { book(it) }
        val chart = CompletableDeferred<List<OnlinePlaylist>>()
        val search = CompletableDeferred<List<OnlinePlaylist>>()
        val sections = CompletableDeferred<List<KwBookApi.BookSection>>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            profile.mixBookCandidates(listOf(search), chart, sections, emptySet())
        }
        sections.complete(listOf(KwBookApi.BookSection("id", "专区", books)))
        assertEquals(books, visibleDiscoverBooks(withTimeout(3_000) { result.await() }))
        assertTrue(chart.isCancelled && search.isCancelled)
    }

    @Test
    fun `timely search joins the chart even when another seed and the sections stall`() = runBlocking {
        val profile = BookRecommendations(emptyList(), listOf(book(9, author = "甲主播")), emptyList(), emptyList())
        val ranked = (1..6).map { book(it) }
        val preferred = book(7, author = "甲主播")
        val missing = CompletableDeferred<List<OnlinePlaylist>>()
        val search = CompletableDeferred<List<OnlinePlaylist>>()
        val sections = CompletableDeferred<List<KwBookApi.BookSection>>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            profile.mixBookCandidates(listOf(missing, search), CompletableDeferred(ranked), sections, emptySet())
        }
        search.complete(listOf(preferred))
        val visible = visibleDiscoverBooks(withTimeout(3_000) { result.await() })
        assertEquals(listOf(ranked.first(), preferred) + ranked.drop(1).take(4), visible)
        assertTrue(missing.isCancelled && sections.isCancelled)
    }

    @Test
    fun `book searches retain preference order regardless of response order`() = runBlocking {
        val profile = BookRecommendations(emptyList(), emptyList(), emptyList(), emptyList())
        val first = CompletableDeferred<List<OnlinePlaylist>>()
        val second = CompletableDeferred<List<OnlinePlaylist>>()
        val books = (1..6).map { book(it) }
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            profile.mixBookCandidates(
                listOf(first, second), CompletableDeferred(emptyList()), CompletableDeferred(emptyList()), emptySet(),
            )
        }
        second.complete(books.drop(3))
        first.complete(books.take(3))
        assertEquals(listOf(books[0], books[3], books[1], books[4], books[2], books[5]), result.await())
    }

    @Test
    fun `blocked and duplicate editions cannot start the deadline before the sixth work arrives`() = runBlocking {
        val profile = BookRecommendations(emptyList(), emptyList(), emptyList(), emptyList())
        val books = (1..6).map { book(it) }
        val ranked = books.take(5) + book(7, "作品1（广播剧）") + book(8)
        val sections = CompletableDeferred<List<KwBookApi.BookSection>>()
        try {
            val failure = runCatching { KwBookAvailability.load("8") { throw KwBookUnavailableException(false) } }
            assertTrue(failure.exceptionOrNull() is KwBookUnavailableException)
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                profile.mixBookCandidates(emptyList(), CompletableDeferred(ranked), sections, emptySet())
            }
            assertNull(withTimeoutOrNull(650) { result.await() })
            sections.complete(listOf(KwBookApi.BookSection("id", "专区", listOf(books.last()))))
            assertEquals(books.toSet(), visibleDiscoverBooks(result.await()).toSet())
        } finally {
            KwBookAvailability.clear()
        }
    }

    @Test
    fun `slow sections use the previous shelf when a chart is sufficient`() = runBlocking {
        val profile = BookRecommendations(emptyList(), emptyList(), emptyList(), emptyList())
        val sections = CompletableDeferred<List<KwBookApi.BookSection>>()
        val cached = book(7)
        try {
            OnlineCache.put(KwBookApi.HOME_SECTIONS_KEY, listOf(KwBookApi.BookSection("id", "专区", listOf(cached))))
            val result = withTimeout(3_000) {
                profile.mixBookCandidates(emptyList(), CompletableDeferred((1..6).map { book(it) }), sections, emptySet())
            }
            assertTrue(cached in visibleDiscoverBooks(result))
            assertTrue(sections.isCancelled)
        } finally {
            OnlineCache.clear(KwBookApi.HOME_SECTIONS_KEY)
        }
    }

    @Test
    fun `expired book refresh releases the base request only after its last observer leaves`() = runBlocking {
        Recommender.beginDiscoveryRefresh()
        val started = CompletableDeferred<Job>()
        val refresh = async {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000, true, cancelWhenUnobserved = true) {
                started.complete(currentCoroutineContext().job)
                awaitCancellation()
            }
        }
        val request = withTimeout(3_000) { started.await() }
        val reader = async(start = CoroutineStart.UNDISPATCHED) {
            Recommender.refreshShared(testCachePrefix, 60_000, false, cancelWhenUnobserved = true) { listOf("duplicate") }
        }
        refresh.cancelAndJoin()
        assertTrue(request.isActive)
        assertFalse(reader.isCompleted)
        reader.cancelAndJoin()
        withTimeout(3_000) { request.join() }
        assertTrue(request.isCancelled)
        assertEquals(listOf("fresh"), Recommender.refreshShared(testCachePrefix, 60_000, true, cancelWhenUnobserved = true) {
            listOf("fresh")
        })
    }

    @Test
    fun `new songs restore the saved discovery list and explicit refresh can replace it`() = runBlocking {
        val directory = temporaryFolder.newFolder()
        val context = object : ContextWrapper(null) {
            override fun getCacheDir(): File = directory
            override fun getApplicationContext(): Context = this
        }
        val boardKey = "recommend.base.board-songs.kw\u001f17\u001f1"
        val first = listOf(song("saved-new-song", "original"))
        val replacement = listOf(song("next-new-song", "next"))

        try {
            OnlineCache.put(boardKey, SongPage(first, first.size, 1, 1))
            assertEquals(first.map { it.uid }, Recommender.newSongs(context).map { it.uid })
            OnlineCache.clear(Recommender.DISCOVER_NEW_SONGS_KEY)
            Recommender.beginDiscoveryRefresh()
            Recommender.refreshShared(boardKey, 60_000L, refresh = true) { SongPage(replacement, replacement.size, 1, 1) }

            val displayed = mutableListOf<String>()
            val restored = Recommender.newSongs(context, onCached = { displayed += it.map(OnlineSong::uid) })
            assertEquals(first.map { it.uid }, restored.map { it.uid })
            assertEquals(first.map { it.uid }, displayed)
            assertEquals(replacement.map { it.uid }, Recommender.newSongs(context, refresh = true).map { it.uid })
        } finally {
            OnlineCache.clear(boardKey)
            OnlineCache.clear(Recommender.DISCOVER_NEW_SONGS_KEY)
        }
    }

    @Test
    fun `artist and fallback requests start independently and merge in input order`() = runBlocking {
        val artistSeeds = listOf("artist-a", "artist-b", "artist-c", "artist-d")
        val fallbackBoards = listOf("16", "17", "93")
        val artistStarted = mutableSetOf<String>()
        val boardStarted = mutableSetOf<String>()
        val allArtistsStarted = CompletableDeferred<Unit>()
        val allBoardsStarted = CompletableDeferred<Unit>()
        val releaseArtists = CompletableDeferred<Unit>()
        val releaseBoards = CompletableDeferred<Unit>()

        val result = async {
            Recommender.buildMusicCandidates(
                artistSeeds = artistSeeds,
                fallbackBoards = fallbackBoards,
                known = { Recommender.RecordingIndex() },
                search = { seed ->
                    synchronized(artistStarted) {
                        artistStarted += seed
                        if (artistStarted.size == artistSeeds.size) allArtistsStarted.complete(Unit)
                    }
                    releaseArtists.await()
                    listOf(song("$seed-song", seed))
                },
                board = { board ->
                    synchronized(boardStarted) {
                        boardStarted += board
                        if (boardStarted.size == fallbackBoards.size) allBoardsStarted.complete(Unit)
                    }
                    releaseBoards.await()
                    listOf(song("board-$board", "board-$board"))
                },
                day = 20_000L,
            )
        }

        withTimeout(5_000) { allArtistsStarted.await() }
        assertEquals(artistSeeds.toSet(), artistStarted)
        assertTrue("回退榜不应在歌手请求完成前启动", boardStarted.isEmpty())
        releaseArtists.complete(Unit)

        withTimeout(5_000) { allBoardsStarted.await() }
        assertEquals(fallbackBoards.toSet(), boardStarted)
        releaseBoards.complete(Unit)

        assertEquals(
            artistSeeds.map { "kw_${it}-song" } + fallbackBoards.map { "kw_board-$it" },
            result.await().map { it.uid },
        )
    }

    @Test
    fun `cancellation propagates from candidate orchestration`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val result = async {
            Recommender.buildMusicCandidates(
                artistSeeds = listOf("artist-a", "artist-b"),
                fallbackBoards = emptyList(),
                known = { Recommender.RecordingIndex() },
                search = {
                    started.complete(Unit)
                    release.await()
                    emptyList()
                },
                board = { emptyList() },
                day = 20_000L,
            )
        }

        withTimeout(5_000) { started.await() }
        result.cancelAndJoin()
        assertTrue(result.isCancelled)
    }

    @Test
    fun `guess starts mandatory fallback before daily completes`() = runBlocking {
        val dailyStarted = CompletableDeferred<Unit>()
        val releaseDaily = CompletableDeferred<Unit>()
        val artistStarted = CompletableDeferred<Unit>()
        val releaseArtist = CompletableDeferred<Unit>()
        val fallbackStarted = CompletableDeferred<Unit>()
        val releaseFallback = CompletableDeferred<Unit>()

        val result = async {
            Recommender.buildGuessSongs(
                known = { Recommender.RecordingIndex() },
                fallbackBoards = listOf("16"),
                daily = {
                    dailyStarted.complete(Unit)
                    releaseDaily.await()
                    listOf(song("daily", "daily"))
                },
                artist = {
                    artistStarted.complete(Unit)
                    releaseArtist.await()
                    listOf(song("artist", "artist"))
                },
                board = { board ->
                    fallbackStarted.complete(Unit)
                    releaseFallback.await()
                    listOf(song("board-$board", "board-$board"))
                },
                day = 20_000L,
            )
        }

        withTimeout(5_000) {
            dailyStarted.await()
            artistStarted.await()
        }
        releaseArtist.complete(Unit)
        withTimeout(5_000) { fallbackStarted.await() }
        assertFalse("daily 未完成时不应阻塞已确定必需的回退榜", releaseDaily.isCompleted)

        releaseFallback.complete(Unit)
        releaseDaily.complete(Unit)
        assertEquals(listOf("kw_artist", "kw_board-16"), result.await().map { it.uid })
    }

    @Test
    fun `guess orchestration cancellation reaches daily loader`() = runBlocking {
        val dailyStarted = CompletableDeferred<Unit>()
        val dailyCancelled = CompletableDeferred<Unit>()
        val result = async {
            Recommender.buildGuessSongs(
                known = { Recommender.RecordingIndex() },
                fallbackBoards = emptyList(),
                daily = {
                    dailyStarted.complete(Unit)
                    try {
                        CompletableDeferred<Unit>().await()
                        emptyList()
                    } finally {
                        dailyCancelled.complete(Unit)
                    }
                },
                artist = { emptyList() },
                board = { emptyList() },
                day = 20_000L,
            )
        }

        withTimeout(5_000) { dailyStarted.await() }
        result.cancelAndJoin()
        withTimeout(5_000) { dailyCancelled.await() }
        assertTrue(result.isCancelled)
    }

    @Test
    fun `one discovery refresh generation shares completed force result`() = runBlocking {
        Recommender.beginDiscoveryRefresh()
        var loads = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val first = async {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = true) {
                loads++
                started.complete(Unit)
                release.await()
                listOf("fresh")
            }
        }
        withTimeout(5_000) { started.await() }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = true) {
                loads++
                error("duplicate force load")
            }
        }
        release.complete(Unit)

        assertEquals(listOf("fresh"), first.await())
        assertEquals(listOf("fresh"), second.await())
        assertEquals(listOf("fresh"), Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, true) {
            loads++; error("completed result must be reused within the same generation")
        })
        assertEquals(1, loads)

        Recommender.beginDiscoveryRefresh()
        assertEquals(
            listOf("next"),
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = true) {
                loads++
                listOf("next")
            },
        )
        assertEquals(2, loads)
    }

    @Test
    fun `normal in-flight and force refresh share one stable load`() = runBlocking {
        Recommender.beginDiscoveryRefresh()
        var loads = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val normal = async {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = false) {
                loads++
                started.complete(Unit)
                release.await()
                listOf("fresh")
            }
        }
        withTimeout(5_000) { started.await() }
        val forced = async(start = CoroutineStart.UNDISPATCHED) {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = true) {
                loads++
                error("force must join the normal in-flight load")
            }
        }
        release.complete(Unit)

        assertEquals(listOf("fresh"), normal.await())
        assertEquals(listOf("fresh"), forced.await())
        assertEquals(1, loads)
    }

    @Test
    fun `empty force result keeps old snapshot and can recover without empty wrapper`() = runBlocking {
        OnlineCache.put(testCachePrefix, listOf("old"))
        Recommender.beginDiscoveryRefresh()

        assertTrue(
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = true) {
                emptyList()
            }.isEmpty(),
        )
        assertEquals(listOf("old"), OnlineCache.peek<List<String>>(testCachePrefix))

        assertEquals(
            listOf("recovered"),
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, refresh = true) {
                listOf("recovered")
            },
        )
        assertEquals(listOf("recovered"), OnlineCache.peek<List<String>>(testCachePrefix))
    }

    @Test
    fun `guess uses raw candidates after daily exclusion to fill beyond first thirty`() = runBlocking {
        val daily = (1..30).map { song("daily-$it", "daily-$it") }
        val validAfterDaily = (31..60).map { song("valid-$it", "valid-$it") }
        val result = Recommender.buildGuessSongs(
            known = { Recommender.RecordingIndex() },
            fallbackBoards = listOf("16"),
            daily = { daily },
            artist = { daily + validAfterDaily },
            board = { error("fallback should not be needed") },
            day = 20_000L,
        )

        assertEquals(validAfterDaily.map { it.uid }, result.map { it.uid })
    }

    @Test
    fun `sufficient raw candidates skip fallback requests entirely`() = runBlocking {
        val candidates = (1..40).map { song("valid-$it", "artist-$it") }
        var requests = 0
        val result = Recommender.buildGuessSongs(
            known = { Recommender.RecordingIndex() },
            fallbackBoards = listOf("16", "17", "93"),
            daily = { emptyList() },
            artist = { candidates },
            board = { requests++; emptyList() },
            day = 20_000L,
        )
        assertEquals(candidates.take(30), result)
        assertEquals(0, requests)
    }

    @Test
    fun `daily exclusion triggers fallback before final selection`() = runBlocking {
        val daily = (1..30).map { song("daily-$it", "daily-$it") }
        val kept = listOf(song("kept-1", "kept-1"), song("kept-2", "kept-2"))
        val boards = listOf("93", "17", "16")
        val called = mutableSetOf<String>()
        val result = Recommender.buildGuessSongs(
            known = { Recommender.RecordingIndex() },
            fallbackBoards = boards,
            daily = { daily },
            artist = { daily + kept },
            board = { board ->
                called += board
                (1..10).map { song("$board-$it", "$board-$it") }
            },
            day = 20_000L,
        )
        assertEquals(boards.toSet(), called)
        assertEquals(30, result.size)
        assertEquals(kept, result.take(2))
        assertEquals(boards.flatMap { board -> (1..10).map { "kw_$board-$it" } }.take(20).toSet(),
            result.drop(2).take(20).map { it.uid }.toSet())
        assertTrue(result.drop(22).all { it.songmid.startsWith("16-") })
    }

    @Test
    fun `artist search considers tracks beyond the first eight and preserves exact credited artists`() = runBlocking {
        val candidates = (1..25).map { song("$it", "(G)I-DLE") }
        val unrelated = song("unrelated", "(G)I-DLE Tribute")

        val result = Recommender.buildMusicCandidates(
            artistSeeds = listOf("(G)I-DLE"),
            fallbackBoards = emptyList(),
            known = { Recommender.RecordingIndex(candidates.asSequence().take(8)) },
            search = { listOf(unrelated) + candidates },
            board = { emptyList() },
            day = 20_000L,
        )

        assertEquals(4, result.size)
        assertTrue(result.all { it in candidates.drop(8) })
    }

    @Test
    fun `cold start daily board results stay stable within a day and change membership next day`() = runBlocking {
        val boardSongs = (1..60).map { song("$it", "Artist $it") }
        suspend fun recommendations(day: Long) = Recommender.buildMusicCandidates(
            artistSeeds = emptyList(),
            fallbackBoards = listOf("16"),
            known = { Recommender.RecordingIndex() },
            search = { emptyList() },
            board = { boardSongs },
            day = day,
        )

        val first = recommendations(20_000L)
        assertEquals(30, first.size)
        assertEquals(first, recommendations(20_000L))
        assertNotEquals(first.toSet(), recommendations(20_001L).toSet())
    }

    @Test
    fun `guess prefers unshown tracks then fills from last batch and rejects the daily recording`() = runBlocking {
        val oldArtist = song("old", "Artist")
        val newArtist = song("new-artist", "Artist")
        val newBoard = song("new-board", "Another artist")
        val dailyCopy = song("daily-copy", "Third artist")
        val daily = OnlineSong(JSONObject(dailyCopy.raw.toString()).put("source", "tx"))

        val result = Recommender.buildGuessSongs(
            known = { Recommender.RecordingIndex() },
            fallbackBoards = listOf("16"),
            daily = { listOf(daily) },
            artist = { listOf(oldArtist, newArtist, dailyCopy) },
            board = { listOf(newBoard) },
            previous = listOf(oldArtist),
            day = 20_000L,
        )

        assertEquals(listOf(newArtist, newBoard, oldArtist), result)
    }

    @Test
    fun `consecutive guess refreshes rotate a large pool beyond two alternating batches`() = runBlocking {
        val boardSongs = (1..140).map { song("$it", "Artist $it") }
        suspend fun guess(previous: List<OnlineSong>) = Recommender.buildGuessSongs(
            known = { Recommender.RecordingIndex() },
            fallbackBoards = listOf("93"),
            daily = { emptyList() },
            artist = { emptyList() },
            board = { boardSongs },
            previous = previous,
            day = 20_000L,
        )

        val first = guess(emptyList())
        val second = guess(first)
        val third = guess(second)
        assertEquals(listOf(30, 30, 30), listOf(first.size, second.size, third.size))
        assertTrue(first.intersect(second.toSet()).isEmpty())
        assertTrue(second.intersect(third.toSet()).isEmpty())
        assertNotEquals(first.toSet(), third.toSet())
    }

    @Test
    fun `overlapping refresh generations share the active canonical request`() = runBlocking {
        Recommender.beginDiscoveryRefresh()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val first = async {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, true) {
                calls++; started.complete(Unit); release.await(); listOf("fresh")
            }
        }
        withTimeout(5_000) { started.await() }
        Recommender.beginDiscoveryRefresh()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, true) { calls++; listOf("duplicate") }
        }
        // refreshShared 已同步捕获在途任务，不依赖 IO 调度先后或人为 sleep。
        release.complete(Unit)
        assertEquals(listOf("fresh"), first.await())
        assertEquals(listOf("fresh"), second.await())
        assertEquals(1, calls)
    }

    @Test
    fun `failed force lookup preserves snapshot and allows another attempt`() = runBlocking {
        OnlineCache.put(testCachePrefix, listOf("old"))
        Recommender.beginDiscoveryRefresh()
        val failed = runCatching {
            Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, true) { error("temporary") }
        }
        assertTrue(failed.isFailure)
        assertEquals(listOf("old"), OnlineCache.peek<List<String>>(testCachePrefix))
        assertEquals(listOf("retry"), Recommender.refreshShared<List<String>>(testCachePrefix, 60_000L, true) { listOf("retry") })
    }

    @Test
    fun `clearing search recommendations fences an older lookup that returns after the retry`() = runBlocking {
        val started = CompletableDeferred<Job>()
        val release = CompletableDeferred<Unit>()
        val old = async {
            Recommender.cachedSearch(testCachePrefix) {
                val producer = currentCoroutineContext().job
                withContext(NonCancellable) {
                    started.complete(producer)
                    release.await()
                    listOf("before clear")
                }
            }
        }
        val producer = try {
            val pending = withTimeout(5_000) { started.await() }
            OnlineCache.clear(testCachePrefix)
            assertEquals(listOf("retry"), withTimeout(5_000) {
                Recommender.cachedSearch(testCachePrefix) { listOf("retry") }
            })
            pending
        } finally {
            release.complete(Unit)
        }
        withTimeout(5_000) {
            old.join()
            producer.join()
        }
        assertEquals(listOf("retry"), OnlineCache.peek<List<String>>(testCachePrefix))
        assertTrue(old.isCancelled)
    }

    @Test
    fun `only search recommendation waiter leaving cancels unfinished work`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val lookup = async {
            Recommender.cachedSearch<String>(testCachePrefix) {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        withTimeout(5_000) { started.await() }
        lookup.cancelAndJoin()
        withTimeout(5_000) { stopped.await() }
        assertEquals(listOf("fresh"), Recommender.cachedSearch(testCachePrefix) { listOf("fresh") })
    }

    @Test
    fun `duplicate and wrong type book candidates trigger fallback after final filtering`() = runBlocking {
        val known = (1..3).map { collection("book_album_$it") }
        val fallback = (4..7).map { collection("book_album_$it") }
        var calls = 0
        val selected = Recommender.fillCollectionCards(known + known + collection("ordinary"), books = true) {
            calls++
            listOf(known[0], collection("another-playlist")) + fallback
        }
        assertEquals(known + fallback.take(3), selected)
        assertEquals(1, calls)
    }

    @Test
    fun `identical playlist IDs on different sources count toward the full set`() = runBlocking {
        val known = (1..3).flatMap { listOf(collection("$it", "kw"), collection("$it", "kg")) }
        val selected = Recommender.fillCollectionCards(known + known + collection("book_album_extra"), books = false) {
            error("full selection must not request fallback")
        }
        assertEquals(known, selected)
    }

    @Test
    fun `fallback deduplicates playlists by both source and ID with first result preferred`() = runBlocking {
        val preferred = collection("same", "kw")
        val alternate = collection("same", "tx")
        val fillers = (1..5).map { collection("new-$it") }
        val selected = Recommender.fillCollectionCards(List(6) { preferred }, books = false) {
            listOf(collection("same", "kw"), alternate, alternate) + fillers
        }
        assertEquals(listOf(preferred, alternate) + fillers.take(4), selected)
    }

    private fun collection(id: String, source: String = "kw") =
        OnlinePlaylist(JSONObject().put("id", id).put("source", source).put("name", "item-$id"))

    private fun song(id: String, artist: String) = OnlineSong(
        JSONObject()
            .put("source", "kw")
            .put("songmid", id)
            .put("name", "song-$id")
            .put("interval", "3:40")
            .put("singer", artist),
    )
}
