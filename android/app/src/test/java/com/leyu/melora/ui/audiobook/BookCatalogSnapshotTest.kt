package com.leyu.melora.ui.audiobook

import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BookCatalogSnapshotTest {
    @After fun cleanup() = OnlineCache.clear("book.")
    private fun album(id: String) = OnlinePlaylist(JSONObject().put("id", id).put("source", "kw"))
    private fun page(vararg ids: String, hasMore: Boolean = true, total: Int? = null) =
        KwBookApi.BookPage(ids.map(::album), hasMore, total)

    @Test fun openingAndUpdatingAllFourRanksDoesNotReplaceTheHomeSnapshot() {
        val home = BookCatalogSnapshot().withPage(page("home"), 1)
        OnlineCache.put("book.rank.13.27", home)
        for (id in listOf("20", "14", "1", "15")) {
            val rank = BookCatalogSnapshot().withPage(page(id), 1)
            OnlineCache.put("book.rank.$id.tag", rank.withPage(page("next-$id"), 2))
            assertSame(home, OnlineCache.peek<BookCatalogSnapshot>("book.rank.13.27"))
            assertEquals(listOf(id), rank.items.map { it.id })
        }
    }

    @Test fun reentryRestoresTheCursorAndRemovesOverlappingAlbums() {
        val snapshot = BookCatalogSnapshot().withPage(page("a", "b", total = 100), 1)
            .withPage(page("b", "c", total = 101), 2)
        OnlineCache.put("book.rank.20.128", snapshot)
        val restored = checkNotNull(OnlineCache.get<BookCatalogSnapshot>("book.rank.20.128", 10000))
        assertEquals(listOf("a", "b", "c"), restored.items.map { it.id })
        assertEquals(3, restored.page + 1)
        assertTrue(restored.hasMore)
        assertEquals(101, restored.total)
        assertEquals("已加载 3 / 101 部", restored.countText)
    }

    @Test fun refreshReplacesTheOldPagesWithoutMutatingTheDisplayedSnapshot() {
        val old = BookCatalogSnapshot().withPage(page("old", total = 150), 3)
        val refreshed = old.withPage(page("fresh", hasMore = false, total = 1), 1)
        assertEquals(listOf("old"), old.items.map { it.id })
        assertEquals(listOf("fresh"), refreshed.items.map { it.id })
        assertEquals(1, refreshed.page)
        assertFalse(refreshed.hasMore)
        assertEquals(150, old.total)
        assertEquals(1, refreshed.total)
    }

    @Test fun exhaustionComesFromTheResponseNotTheCachedItemCount() {
        val terminal = BookCatalogSnapshot().withPage(page(*(1..100).map(Int::toString).toTypedArray(), hasMore = false), 2)
        assertFalse(terminal.hasMore)
        val empty = BookCatalogSnapshot().withPage(page(hasMore = false), 1)
        OnlineCache.put("book.rank.14.28", empty)
        assertSame(empty, OnlineCache.peek<BookCatalogSnapshot>("book.rank.14.28"))
        assertFalse(empty.hasMore)
        assertEquals(1, empty.page)
    }

    @Test fun authorWorksAreDeduplicatedAcrossPagesWithoutResettingCursor() {
        val snapshot = BookCatalogSnapshot().withPage(page("book-a", "book-b"), 1)
            .withPage(page("book-b", "book-c"), 2)
        OnlineCache.put("book.author.fixture", snapshot)
        val restored = checkNotNull(OnlineCache.get<BookCatalogSnapshot>("book.author.fixture", 10000))
        assertEquals(listOf("book-a", "book-b", "book-c"), restored.items.map { it.id })
        assertEquals(3, restored.page + 1)
    }

    @Test fun filteredEmptyPageCanContinueWithoutDiscardingEarlierWorks() {
        val first = BookCatalogSnapshot().withPage(page("book-a"), 1)
        val emptyPage = first.withPage(page(hasMore = true), 2)
        assertEquals(listOf("book-a"), emptyPage.items.map { it.id })
        assertEquals(2, emptyPage.page)
        assertTrue(emptyPage.hasMore)
    }

    @Test fun anUnknownTotalIsNotInferredFromTheNumberOfLoadedAuthorWorks() {
        val snapshot = BookCatalogSnapshot().withPage(page("book-a", "book-b"), 1)
        assertNull(snapshot.total)
        assertEquals("已加载 2 部", snapshot.countText)
        assertTrue(snapshot.hasMore)
    }

    @Test fun authorsAndRanksNeverShareTheirCache() {
        val first = BookCatalogSnapshot().withPage(page("a"), 1)
        val second = BookCatalogSnapshot().withPage(page("b"), 2)
        OnlineCache.put("book.author.fixture-a", first)
        OnlineCache.put("book.author.fixture-b", second)
        OnlineCache.put("book.rank.1.30", BookCatalogSnapshot())
        assertSame(first, OnlineCache.peek<BookCatalogSnapshot>("book.author.fixture-a"))
        assertSame(second, OnlineCache.peek<BookCatalogSnapshot>("book.author.fixture-b"))
    }

    @Test fun categoriesUseIndependentCacheEntries() {
        val first = BookCatalogSnapshot().withPage(page("first"), 2)
        val second = BookCatalogSnapshot().withPage(page("second", hasMore = false), 1)
        OnlineCache.put("book.rank.1.30", first)
        OnlineCache.put("book.rank.1.31", second)
        assertSame(first, OnlineCache.peek<BookCatalogSnapshot>("book.rank.1.30"))
        assertSame(second, OnlineCache.peek<BookCatalogSnapshot>("book.rank.1.31"))
    }

    @Test fun failedRankRefreshOrMorePreservesSnapshotCacheAndCursor() {
        val key = "book.rank.13.27"
        val old = BookCatalogSnapshot().withPage(page("old"), 2)
        for (requested in listOf(1, 3)) {
            var shown = old
            OnlineCache.put(key, old)
            val result = runCatching { KwBookApi.rankPageFromResponse(null, requestedPage = requested) }
                .onSuccess { shown = shown.withPage(it, requested); OnlineCache.put(key, shown) }
            assertTrue(result.isFailure)
            assertSame(old, shown)
            assertSame(old, OnlineCache.peek<BookCatalogSnapshot>(key))
            assertEquals(3, shown.page + 1)
            assertTrue(shown.hasMore)
        }
    }

    @Test fun legitimateEmptyRankRefreshMayReplaceAndCacheOldContent() {
        val key = "book.rank.13.27"
        val old = BookCatalogSnapshot().withPage(page("old"), 2)
        val empty = KwBookApi.rankPageFromResponse(
            JSONObject("""{"code":200,"data":{"list":[],"total":0,"pn":1,"rn":50}}"""), requestedPage = 1,
        )
        val refreshed = old.withPage(empty, 1)
        OnlineCache.put(key, refreshed)
        assertTrue(refreshed.items.isEmpty())
        assertFalse(refreshed.hasMore)
        assertEquals(0, refreshed.total)
        assertEquals("已加载 0 / 0 部", refreshed.countText)
        assertSame(refreshed, OnlineCache.peek<BookCatalogSnapshot>(key))
    }
}
