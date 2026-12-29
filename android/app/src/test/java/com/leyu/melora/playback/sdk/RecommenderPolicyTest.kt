package com.leyu.melora.playback.sdk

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
