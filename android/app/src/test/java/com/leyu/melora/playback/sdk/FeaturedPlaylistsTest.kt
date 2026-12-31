package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.MusicSignal
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.sdk.Recommender.fetchWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FeaturedPlaylistsTest {
    private val interests = PlaylistInterests(listOf("常听"), listOf("近期"), listOf("私藏通勤曲"), listOf("私人关键词"))
    private fun card(id: Int, name: String = "曲集$id", source: String = "kw") =
        OnlinePlaylist(JSONObject().put("id", "$id").put("source", source).put("name", name))

    @Test fun queriesRotateAndKeepPrivateTextLocal() {
        val queries = interests.queries(1)
        assertEquals(listOf("常听", "近期", "通勤"), queries.map { it.keyword }.filter(String::isNotEmpty))
        val cold = PlaylistInterests(emptyList(), emptyList(), emptyList(), emptyList())
        val rotated = (0L..4L).flatMap { cold.queries(it) }
        assertTrue(rotated.all { it.keyword.isEmpty() })
        assertEquals(PlatformSource.musicIds.toSet(), rotated.map { it.source }.toSet())
        val profile = MusicProfile(false, listOf(MusicSignal("skip", "误触", 1L, -4.0, -4.0),
            MusicSignal("kept", "近期", 1L, 3.0, 3.0)), emptyList(), 1L)
        assertEquals(listOf("近期"), Recommender.artistSeeds(emptyList(), emptyList(), 0, 0, profile = profile))
    }

    @Test fun aSingleArtistCannotCrowdOutOtherInterestsOrDiscovery() {
        val groups = interests.queries(1).mapIndexed { i, query ->
            query to List(20) { card(it, query.keyword.ifEmpty { "精选$i" } + "-名曲$it", query.source) }
        }
        val sorted = interests.rank(groups, emptySet(), emptyList(), emptySet())
        val home = sorted.take(6)
        for (term in listOf("常听", "近期", "通勤")) assertEquals(1, home.count { it.name.startsWith(term) })
        assertTrue(home.groupingBy { it.source }.eachCount().values.max() <= 2)
        val refreshed = interests.rank(groups, emptySet(), emptyList(), home.mapTo(hashSetOf()) { it.featuredId })
        assertTrue(refreshed.take(6).none { it in home })
    }

    @Test fun deduplicatesEditionsAndRejectsForeignHiddenOrPreviouslyDisplayedCards() {
        val page = listOf(card(1), card(2), card(3, "民谣第2期"), card(4, "民谣第3期"),
            card(5, source = "tx"), card(6).apply { raw.put("kind", "book") }, card(7), card(7),
            card(8, "民谣歌单第4期"), card(9, "民谣歌单 第 5 期"))
        val result = interests.rank(listOf(FeaturedQuery("kw") to page), setOf("kw:2"), listOf(card(1)), emptySet())
        assertEquals(listOf("3", "7"), result.map { it.id })
    }

    @Test fun rawCursorHonorsTotalsExplicitEndRepeatAndOversizedSlidingPages() {
        val query = FeaturedQuery("kw")
        val first = PlaylistPage(listOf(card(1)), 45, 1, pageSize = 20, rawCount = 20)
        val second = requireNotNull(query.advance(first, 1))
        val last = requireNotNull(second.advance(first.copy(total = 0, page = 2), 1))
        assertEquals(3, last.page)
        assertNull(last.advance(first.copy(total = 0, page = 3), 1))
        assertNull(query.advance(first.copy(hasMore = false), 1))
        assertNull(second.advance(first, 1))
        assertNull(second.advance(first.copy(page = 2, hasMore = true), 0))
        assertNull(second.advance(PlaylistPage(List(125) { card(it) }, 99999, 2, 30, hasMore = true), 5))
        assertNull(query.advance(first.copy(total = 0, rawCount = 1), 1))
    }

    @Test fun filteredPageAdvancesOnceAndSourceFailureDoesNotDiscardResults() = runBlocking {
        val queries = listOf(FeaturedQuery("tx"), FeaturedQuery("kw"))
        val calls = mutableListOf<Int>()
        var failures = 0
        val page = interests.fetchWindow(queries, emptyList(), setOf("kw:1"), emptySet()) {
            if (it.source == "tx") {
                failures++
                error("source offline")
            }
            calls += it.page
            PlaylistPage(listOf(card(it.page)), 2, it.page, 1)
        }
        assertEquals(listOf(1, 2), calls)
        assertEquals("2", page.items.single().id)
        assertEquals(1, failures)
        assertTrue(page.hasMore)
        val restored = requireNotNull(featuredPlaylistsCodec.decode(featuredPlaylistsCodec.encode(page)))
        assertEquals(listOf(queries.first()), restored.queries)
        val recovered = interests.fetchWindow(restored.queries, restored.items, emptySet(), emptySet()) {
            PlaylistPage(listOf(card(3, source = it.source)), 1, it.page, 1)
        }
        assertEquals(listOf("kw:2", "tx:3"), recovered.items.map { it.featuredId })
        assertFalse(recovered.hasMore)
        val repeated = interests.fetchWindow(queries.takeLast(1), page.items, emptySet(), emptySet()) {
            PlaylistPage(page.items, 999, it.page, 1, hasMore = true)
        }
        assertFalse(repeated.hasMore)
        val cancelled = runCatching {
            interests.fetchWindow(queries, emptyList(), emptySet(), emptySet()) { throw CancellationException() }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }

    @Test fun twoFilteredPagesPauseAtTheNextRawPageWithoutLosingTheTail() = runBlocking {
        val calls = mutableListOf<Int>()
        val previous = List(20) { card(it, "音乐类别${it}号") }
        fun page(q: FeaturedQuery): PlaylistPage {
            calls += q.page
            val rows = List(20) {
                card(q.page * 20 + it, if (q.page < 4) "音乐类别${it}号第${q.page}期" else "新主题$it")
            }
            return PlaylistPage(rows, 80, q.page, pageSize = 20, hasMore = q.page < 4)
        }
        val start = listOf(FeaturedQuery("kw", page = 2, total = 80))
        val paused = interests.fetchWindow(start, previous, emptySet(), emptySet(), ::page)
        assertEquals(listOf(2, 3), calls)
        assertEquals(previous, paused.items)
        assertTrue(paused.hasMore)
        assertEquals(4, paused.queries.single().page)
        val last = interests.fetchWindow(paused.queries, paused.items, emptySet(), emptySet(), ::page)
        assertEquals(listOf(2, 3, 4), calls)
        assertEquals(40, last.items.size)
        assertFalse(last.hasMore)
        assertTrue(last.queries.isEmpty())
    }

    @Test fun failedContinuationKeepsOnlyUnfinishedSourcesAtTheirActualPage() = runBlocking {
        val start = listOf(FeaturedQuery("kw", page = 2), FeaturedQuery("tx", page = 3))
        val previous = listOf(card(1))
        val paused = interests.fetchWindow(start, previous, setOf("kw:2"), emptySet()) {
            if (it.source == "tx" || it.page == 3) error("offline")
            PlaylistPage(listOf(card(2)), 4, it.page, 1)
        }
        assertTrue(paused.hasMore)
        assertEquals(previous, paused.items)
        assertEquals(setOf(FeaturedQuery("kw", page = 3, total = 4), start.last()), paused.queries.toSet())
        val failure = runCatching {
            interests.fetchWindow(paused.queries, previous, emptySet(), emptySet()) { error("offline") }
        }
        assertTrue(failure.isFailure)
    }

    @Test fun firstWindowRoundTripsAndRotationAndHidingPreserveAllRemainingCards() {
        val cards = List(54) { card(it) }
        val queries = listOf(FeaturedQuery("kw", "常听", 2, 104))
        val first = FeaturedPlaylistsSnapshot(emptyList(), 0, true, cards, queries).nextWindow()
        val encoded = featuredPlaylistsCodec.encode(first)
        val restored = requireNotNull(featuredPlaylistsCodec.decode(encoded))
        assertEquals(queries, restored.queries)
        assertEquals(first.day, restored.day)
        assertEquals(24, restored.items.size)
        val hidden = restored.without(setOf("kw:0", "kw:27"))
        assertEquals("24", hidden.items.last().id)
        val changed = hidden.rotate()
        assertTrue(changed.items.take(6).none { it in hidden.items })
        val all = changed.nextWindow().nextWindow()
        assertEquals(52, all.items.size)
        assertEquals((cards.map { it.id } - "0" - "27").sorted(), all.items.map { it.id }.sorted())
        assertTrue(all.hasMore)
        assertNull(featuredPlaylistsCodec.decode(encoded.put("size", 999)))
    }
}
