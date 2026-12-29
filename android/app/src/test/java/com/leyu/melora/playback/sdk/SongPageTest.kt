package com.leyu.melora.playback.sdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SongPageTest {
    @Test fun appendedSnapshotsKeepRawMemberOrderDuplicatesAndUnknownSlotsAcrossCacheBranches() {
        val first = page(1, 1..1, total = 6, all = 2, raw = 3, size = 3)
            .copy(memberUids = listOf("kg_1", null, "kg_1"))
        val next = page(2, 2..2, total = 6, all = 2, raw = 3, size = 3)
            .copy(memberUids = listOf("kg_2", "kg_2", null))
        val merged = first.append(next, 2)
        assertEquals(listOf("kg_1", null, "kg_1", "kg_2", "kg_2", null), merged.memberUids)
        assertEquals(6, merged.receivedCount)
        assertEquals(3, merged.rawCount)
        assertEquals(listOf("kg_1", "kg_2"), merged.list.map { it.uid })
        assertEquals(listOf("kg_1", null, "kg_1"), first.memberUids)
        val branch = first.append(next.copy(memberUids = listOf("kg_3", null, null)), 2)
        assertEquals(listOf("kg_1", null, "kg_1", "kg_3", null, null), branch.memberUids)
        assertEquals(merged.memberUids, merged.copy(playlistCover = "cover").memberUids)
    }

    @Test fun appendingPageWithoutMemberEvidenceKeepsItsRawDeficitVisible() {
        val first = page(1, 1..1, total = 3, all = 2, raw = 2, size = 2)
        val next = page(2, 3..3, total = 3, all = 2, size = 2).copy(memberUids = listOf("kg_3"))
        val merged = first.append(next, 2)
        assertEquals(listOf("kg_1", null, "kg_3"), merged.memberUids)
        assertEquals(3, merged.receivedCount)
        assertNull(first.memberUids)
    }

    @Test fun chapterPagesKeepOtherAlbumsAndMusicWithoutDuplicatingTheSameAlias() {
        fun song(album: String? = null, mid: String = "123") = OnlineSong(JSONObject().put("source", "kw")
            .put("songmid", mid).put("isBookChapter", album != null).put("albumId", album))
        val music = song()
        val a = song("11")
        val b = song("22")
        val alias = song("kw:book_album_11", "MUSIC_123")
        val first = SongPage(listOf(music, a), total = 4, page = 1, allPage = 2,
            memberUids = listOf(music.uid, a.uid))
        val next = SongPage(listOf(alias, b), total = 4, page = 2, allPage = 2)
        val merged = first.append(next, 2)
        assertEquals(listOf(music, a, b), merged.list)
        assertEquals(listOf("kw_123", "kw_123", "kw_MUSIC_123", "kw_123"), merged.memberUids)
        assertEquals(4, merged.receivedCount)
        assertFalse(merged.hasMore())
    }

    @Test fun firstPageKeepsFirstVersionPerSourceAndCountsEveryReceivedRecord() {
        fun song(source: String, title: String) = OnlineSong(
            JSONObject().put("source", source).put("songmid", "395119045").put("name", title),
        )
        val first = song("kg", "首条记录")
        val alias = song("kg", "另一种标题")
        val otherSource = song("kw", "首条记录")
        val page = SongPage(listOf(first, alias, otherSource), total = 4, page = 1, allPage = 0)

        assertEquals(listOf(first, otherSource), page.list)
        assertEquals(3, page.rawCount)
        assertTrue(page.hasMore())

        val next = SongPage(listOf(alias), total = 4, page = 2, allPage = 0)
        val merged = page.append(next, 2)
        assertEquals(listOf(first, otherSource), merged.list)
        assertEquals(4, merged.receivedCount)
        assertFalse(merged.hasMore())
    }

    @Test fun filteredMiddlePageKeepsCursorAndLaterPlayableSongs() {
        val first = page(1, 1..30, total = 75, all = 3)
        val second = first.append(page(2, IntRange.EMPTY, total = 75, all = 3, raw = 30), 2)
        assertEquals(2, second.page)
        assertEquals(60, second.receivedCount)
        assertEquals(30, second.list.size)
        assertTrue(second.hasMore())
        val last = second.append(page(3, 61..75, total = 75, all = 3), 3)
        assertEquals((1..30).toList() + (61..75).toList(), last.list.map { it.songmid.toInt() })
        assertEquals(75, last.receivedCount)
        assertEquals(15, last.rawCount)
        assertFalse(last.hasMore())
    }

    @Test fun totalUsesReceivedEntriesNotFilteredOrDeduplicatedRows() {
        val first = page(1, 1..2, total = 8, raw = 4, size = 4)
        val last = first.append(page(2, 3..4, total = 8, raw = 4, size = 4), 2)
        assertEquals(4, last.list.size)
        assertEquals(8, last.receivedCount)
        assertFalse(last.hasMore())
        assertEquals(4, last.pageSize)
    }

    @Test fun unknownTotalUsesRawPageSizeIncludingFullyFilteredPages() {
        val first = page(1, 1..2, raw = 4, size = 4)
        val filtered = first.append(page(2, IntRange.EMPTY, raw = 4, size = 4), 2)
        assertTrue(filtered.hasMore())
        val partial = filtered.append(page(3, 9..9, raw = 1, size = 4), 3)
        assertFalse(partial.hasMore())
        assertEquals(9, partial.receivedCount)
    }

    @Test fun repeatedNonEmptyPageStillStopsWithAndWithoutTotals() {
        for (all in listOf(0, 10)) {
            val first = page(1, 1..30, all = all)
            val repeated = first.append(page(2, 1..30, all = all), 2)
            assertEquals(30, repeated.list.size)
            assertFalse(repeated.hasMore())
        }
    }

    @Test fun rawEmptyPageStopsEvenWhenMetadataClaimsMore() {
        val first = page(1, 1..30, total = 90, all = 3)
        val stopped = first.append(page(2, IntRange.EMPTY, total = 90, all = 3), 2)
        assertFalse(stopped.hasMore())
        assertEquals(first.list, stopped.list)
    }

    @Test fun cachedPageCanBranchWithoutSharingNewRowsOrDedupState() {
        val cached = page(1, 1..30, all = 6).append(page(2, 21..50, all = 6), 2)
        val firstBranch = cached.append(page(3, 41..70, all = 6), 3)
        val secondBranch = cached.append(page(3, 61..90, all = 6), 3)
        val continued = secondBranch.append(page(4, 51..70, all = 6), 4)

        fun SongPage.ids() = list.map { it.songmid.toInt() }
        assertEquals((1..50).toList(), cached.ids())
        assertEquals((1..70).toList(), firstBranch.ids())
        assertEquals((1..50).toList() + (61..90).toList(), secondBranch.ids())
        assertEquals(secondBranch.ids() + (51..60).toList(), continued.ids())
        assertSame(cached.list, cached.copy(playlistCover = "cover").list)
    }

    @Test fun firstFilteredPagesAreReadBeforeTheEmptyViewCanTerminatePaging() = runBlocking {
        val calls = mutableListOf<Int>()
        val first = page(1, IntRange.EMPTY, total = 9, all = 3, raw = 3, size = 3)
            .forRequestedPage(1)
        val playable = first.loadUntilPlayable { requested ->
            calls += requested
            if (requested == 2) page(1, IntRange.EMPTY, total = 9, all = 3, raw = 3, size = 3)
            else page(1, 7..9, total = 9, all = 3, size = 3)
        }
        assertEquals(listOf(2, 3), calls)
        assertEquals(3, playable.page)
        assertEquals(9, playable.receivedCount)
        assertEquals(listOf("7", "8", "9"), playable.list.map { it.songmid })
        assertFalse(playable.hasMore())
    }

    @Test fun fullyUnavailableFiniteCatalogEndsWithoutCallingPastItsLastPage() = runBlocking {
        var calls = 0
        val result = page(1, IntRange.EMPTY, total = 6, all = 2, raw = 3, size = 3)
            .loadUntilPlayable { calls++; page(2, IntRange.EMPTY, total = 6, all = 2, raw = 3, size = 3) }
        assertEquals(1, calls)
        assertTrue(result.list.isEmpty())
        assertFalse(result.hasMore())
    }

    @Test fun filteringDuringPaginationPreservesTheCursorAndStopsEvenWithKnownTotals() = runBlocking {
        val first = page(1, 1..3, total = 24, all = 8, size = 3)
        fun filtered(n: Int) = page(n, IntRange.EMPTY, total = 24, all = 8, raw = 3, size = 3)
        val calls = mutableListOf<Int>()
        val confirmed = mutableListOf<Int>()
        val next = first.append(filtered(2), 2).loadUntilPlayable(
            shownCount = first.list.size, maxSkips = 3, onFilteredPage = { confirmed += it.page },
        ) { number ->
            calls += number
            filtered(number)
        }
        assertEquals(listOf(3, 4, 5), calls)
        assertEquals(listOf(2, 3, 4), confirmed)
        assertEquals(5, next.page)
        assertTrue(next.hasMore())
        assertEquals(first.list, next.list)
        assertEquals(15, next.receivedCount)
    }

    @Test fun missingTotalsCannotCauseUnboundedFilteredRequests() = runBlocking {
        var calls = 0
        val failure = runCatching {
            page(1, IntRange.EMPTY, raw = 3, size = 3).loadUntilPlayable { requested ->
                calls++
                page(requested, IntRange.EMPTY, raw = 3, size = 3)
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(500, calls)
    }

    @Test fun filteredFirstPageReadHonorsCancellationBeforeAnotherFetch() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                page(1, IntRange.EMPTY, raw = 3, size = 3).loadUntilPlayable { requested ->
                    calls++
                    currentCoroutineContext().cancel()
                    page(requested, IntRange.EMPTY, raw = 3, size = 3)
                }
            }
        }
        assertEquals(1, calls)
    }

    private fun page(number: Int, ids: IntRange, total: Int = 0, all: Int = 0,
        raw: Int = ids.count(), size: Int = 30) = SongPage(
        entries = ids.map { OnlineSong(JSONObject().put("source", "kg").put("songmid", "$it").put("name", "$it")) },
        total = total, page = number, allPage = all, rawCount = raw, pageSize = size,
    )
}
