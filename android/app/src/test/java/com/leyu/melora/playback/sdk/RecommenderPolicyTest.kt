package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.MusicSignal
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RecommenderPolicyTest {
    @Test
    fun `song diversification excludes chapters known tracks and duplicate ids`() {
        val candidates = listOf(
            song("1", "A"),
            song("2", "A"),
            song("3", "B", isBook = true),
            song("4", "C"),
            song("4", "C"),
            song("5", "D"),
        )

        val result = Recommender.diversifySongs(candidates, excluded = Recommender.RecordingIndex(sequenceOf(song("5", "D"))), limit = 6, perArtist = 1)

        assertEquals(listOf("kw_1", "kw_4", "kw_2"), result.map { it.uid })
        assertFalse(result.any { it.isBookChapter })
    }

    @Test
    fun `known recordings and duplicates across platforms are skipped while other versions remain`() {
        val known = song("known", "歌手与乐队", source = "tx", name = "同一首歌")
        val original = song("original", "歌手与乐队", name = "同一首歌")
        val live = song("live", "歌手与乐队", album = "现场版", name = "同一首歌")
        val cover = song("cover", "其他歌手", name = "同一首歌")
        val duplicate = song("duplicate", "其他歌手", source = "wy", name = "同一首歌")

        val result = Recommender.diversifySongs(listOf(original, live, cover, duplicate), Recommender.RecordingIndex(sequenceOf(known)), limit = 6)

        assertEquals(listOf(live, cover), result)
    }

    @Test
    fun `favorite index survives a playback update and changes with the favorite snapshot`() {
        val favorite = song("favorite", "歌手", source = "tx", name = "同一首歌")
        var reads = 0
        val favorites = object : AbstractList<OnlineSong>() {
            override val size = 1
            override fun get(index: Int): OnlineSong = favorite.also { reads++ }
        }
        val alternative = song("alternative", "歌手", name = "同一首，歌")
        val oldRecent = song("old", "A")
        val newRecent = song("new", "B")
        val chapter = song("old", "A", isBook = true)
        val candidates = listOf(alternative, oldRecent, newRecent)
        val known = Recommender.KnownRecordings()
        fun select(favorites: List<OnlineSong>, recents: List<OnlineSong>) =
            Recommender.diversifySongs(candidates, known.capture(favorites, recents), limit = 6)

        val first = known.capture(favorites, listOf(oldRecent))
        assertEquals(listOf(oldRecent), select(favorites, listOf(newRecent, chapter)))
        assertEquals(1, reads)
        assertEquals(listOf(alternative, oldRecent), select(emptyList(), listOf(newRecent)))
        assertEquals(listOf(newRecent), Recommender.diversifySongs(candidates, first, limit = 6))
    }

    @Test
    fun `chapters do not consume the capped music affinity slots`() {
        val chapters = List(80) { song("book-$it", "Book $it", isBook = true) }
        val input = chapters + listOf(song("song", "Song Artist"))
        assertEquals(listOf("Song Artist"), Recommender.artistSeeds(input, chapters, 4, 1))
    }

    @Test
    fun `artist affinity combines matching credits and preserves names with brackets`() {
        val seeds = Recommender.artistSeeds(
            favorites = listOf(song("1", "(G)I-DLE"), song("2", "Second Artist ft. Guest")),
            recents = listOf(song("3", "（Ｇ）Ｉ－ＤＬＥ"), song("4", "群星")),
            favoriteWeight = 4,
            recentWeight = 1,
            affinities = listOf("Favorite Artist" to 2.0),
        )

        assertEquals(listOf("Favorite Artist", "(G)I-DLE", "Second Artist", "Guest"), seeds)
    }

    @Test
    fun `daily seed rotation keeps the three strongest preferences and changes one query`() {
        val favorites = (1..8).map { song("$it", "Artist $it") }

        val first = Recommender.artistSeeds(favorites, emptyList(), 4, 1, day = 20_000L)
        val second = Recommender.artistSeeds(favorites, emptyList(), 4, 1, day = 20_001L)

        assertEquals(listOf("Artist 1", "Artist 2", "Artist 3", "Artist 4"), first)
        assertEquals(listOf("Artist 1", "Artist 2", "Artist 3", "Artist 5"), second)
    }

    @Test
    fun `round robin aggregation preserves platform diversity and removes duplicates`() {
        val result = roundRobinDistinct(
            groups = listOf(listOf("a", "b", "c"), listOf("x", "b", "z"), listOf("m")),
            limit = 6,
            key = { it },
        )

        assertEquals(listOf("a", "x", "m", "b", "c", "z"), result)
    }

    @Test fun historyAndRecentReactionsChangeOrderWithoutChangingThePool() {
        val now = 90L * 86_400_000
        val weekend = now - 7L * 86_400_000
        val signals = listOf(
            MusicSignal("old", "旧爱", weekend, 9.0, 6.0),
            MusicSignal("fresh", "新欢", now, 3.0, 3.0),
            MusicSignal("skip", "快跳", now, -4.0, -4.0),
            MusicSignal("kw_seen", seen = now),
        )
        val daily = MusicProfile(true, signals, emptyList(), now)
        val guess = MusicProfile(false, signals, emptyList(), now)
        val pool = listOf(song("seen","其他"), song("skip","快跳"), song("new","新欢"), song("old","旧爱"), song("x","探索"))
        assertEquals(listOf("old","new","x","skip","seen"), daily.rank(pool).map { it.songmid })
        assertEquals(listOf("new","old","x","skip","seen"), guess.rank(pool).map { it.songmid })
        assertEquals(listOf("新欢","旧爱"), Recommender.artistSeeds(emptyList(), emptyList(),1,4,profile=guess))
        assertEquals("x", MusicProfile(false, emptyList(), listOf("探索"), now).rank(pool).first().songmid)
        assertEquals(pool, MusicProfile(true, emptyList(), emptyList(), now).rank(pool))
    }

    @Test fun novelSlotsNeverDuplicateOrDropCandidates() {
        val profile = MusicProfile(false, listOf(MusicSignal("a", "A", 1L, 4.0, 4.0)), emptyList(), 1L)
        for (n in 0..18) {
            val songs = (0..18).map { song("s$it", if (it < n) "A" else "B") }
            val ranked = profile.rank(songs)
            assertEquals(songs.size, ranked.size)
            assertEquals(songs.toSet(), ranked.toSet())
            if (n in 5..18) assertEquals("B", ranked[4].singer)
        }
    }

    @Test fun roamConsumesKnownPoolBeforeLoadingAnotherPageAndBlocksTheQueue() = runBlocking {
        val pool = (0..30).map { song("s$it", "Artist $it") }
        val excluded = Recommender.RecordingIndex(sequenceOf(pool[0]))
        val first = Recommender.buildRoam(pool, pool.take(3), excluded) { error("unexpected load") }
        assertEquals(pool.drop(3).take(12), first.songs)
        assertEquals(Recommender.firstRoamPages, first.remaining)
        val second = Recommender.buildRoam(pool.take(8), first.songs, excluded) {
            SongPage(pool + song("book", "artist", true), 32, 1, 1)
        }
        assertEquals(12, second.songs.size)
        assertTrue(second.songs.none { it in first.songs || it == pool.first() || it.isBookChapter })
    }

    @Test fun roamFallsBackWhenTheFirstChartIsFilteredAndPreservesFailedCursors() = runBlocking {
        val known = song("known", "A")
        val calls = mutableListOf<String>()
        val batch = Recommender.buildRoam(emptyList(), emptyList(), Recommender.RecordingIndex(sequenceOf(known))) {
            calls += it.board
            when (it.board) {
                "93" -> SongPage(listOf(known, song("chapter", "B", true)), 2, 1, 1)
                "17" -> throw IOException("offline")
                else -> SongPage(listOf(song("fresh", "C")), 1, 1, 1)
            }
        }
        assertEquals(listOf("93", "17", "16"), calls)
        assertEquals("fresh", batch.songs.single().songmid)
        assertEquals(listOf(Recommender.RoamPage("17")), batch.remaining)
        assertEquals(null, batch.failure)
    }

    @Test fun roamPagesCountRawRowsThroughBlockedAndDuplicateEntriesAndStopAtTheEnd() = runBlocking {
        val blocked = song("blocked", "A")
        val fresh = song("fresh", "B")
        val last = song("last", "C")
        val calls = mutableListOf<Pair<Int, Int>>()
        var pages = listOf(Recommender.RoamPage("93"))
        val selected = mutableListOf<OnlineSong>()
        repeat(3) {
            val batch = Recommender.buildRoam(emptyList(), selected, Recommender.RecordingIndex(), setOf(blocked.uid), pages) {
                calls += it.page to it.received
                when (it.page) {
                    1 -> SongPage(listOf(blocked, blocked), 7, 1, 0, rawCount = 3)
                    2 -> SongPage(listOf(fresh, fresh), 7, 1, 0, rawCount = 3)
                    3 -> SongPage(listOf(last), 7, 1, 0)
                    else -> error("past end")
                }
            }
            pages = batch.remaining
            selected.addAll(batch.songs)
        }
        assertEquals(listOf(1 to 0, 2 to 3, 3 to 6), calls)
        assertEquals(listOf(fresh, last), selected)
        assertTrue(pages.isEmpty())
    }

    @Test fun artistLimitReachedInPoolDefersTheWholePageButStillTriesOtherBoards() = runBlocking {
        val pool = listOf(song("one", "A"), song("two", "A"))
        val deferred = listOf(song("three", "A"), song("four", "A"))
        val other = song("five", "B")
        val calls = mutableListOf<String>()
        val first = Recommender.buildRoam(pool, emptyList(), Recommender.RecordingIndex()) {
            calls += it.board
            when (it.board) {
                "93" -> SongPage(deferred, 2, 1, 1)
                "17" -> SongPage(listOf(other), 1, 1, 1)
                else -> error("unexpected board")
            }
        }
        assertEquals(listOf("93", "17"), calls)
        assertEquals(pool + other, first.songs)
        assertEquals(listOf(Recommender.RoamPage("93"), Recommender.RoamPage("16")), first.remaining)
        val next = Recommender.buildRoam(pool, first.songs, Recommender.RecordingIndex(), pages = first.remaining) {
            assertEquals(Recommender.RoamPage("93"), it)
            SongPage(deferred, 2, 1, 1)
        }
        assertEquals(deferred.toSet(), next.songs.toSet())
        assertEquals(listOf(Recommender.RoamPage("16")), next.remaining)
    }

    @Test fun roamRevisitsABoardWhenOnlyArtistLimitsPreventedConsumption() = runBlocking {
        val tracks = (1..5).map { song("piece$it", "Artist") }
        val selected = mutableListOf<OnlineSong>()
        var pages = listOf(Recommender.RoamPage("93"))
        for (size in listOf(2, 2, 1)) {
            val batch = Recommender.buildRoam(emptyList(), selected, Recommender.RecordingIndex(), pages = pages) {
                SongPage(tracks, 5, 1, 1)
            }
            assertEquals(size, batch.songs.size)
            selected.addAll(batch.songs)
            pages = batch.remaining
        }
        assertEquals(tracks.toSet(), selected.toSet())
        assertTrue(pages.isEmpty())
    }

    @Test fun roamCancellationNeverTriggersAnotherBoard() = runBlocking {
        val cancel = CancellationException("left")
        var calls = 0
        val roam = runCatching {
            Recommender.buildRoam(emptyList(), emptyList(), Recommender.RecordingIndex()) {
                calls++
                throw cancel
            }
        }
        assertEquals(1, calls)
        assertTrue(roam.exceptionOrNull() is CancellationException)
    }

    private fun song(
        id: String,
        artist: String,
        isBook: Boolean = false,
        source: String = "kw",
        name: String = "song-$id",
        album: String = "",
    ) = OnlineSong(
        JSONObject()
            .put("source", source)
            .put("songmid", id)
            .put("name", name)
            .put("albumName", album)
            .put("singer", artist)
            .put("interval", "3:40")
            .put("isBookChapter", isBook),
    )
}
