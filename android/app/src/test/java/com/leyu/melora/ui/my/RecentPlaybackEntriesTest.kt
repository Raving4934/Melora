package com.leyu.melora.ui.my

import com.leyu.melora.playback.RecentCategory
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentPlaybackEntriesTest {
    @Test fun sortsMixedRecordsAndPreservesTheOrderOfUndatedSongs() {
        val songs = listOf(song("older", 3L), song("legacy"), song("newer", 5L), song("negative", -3L))
        val books = listOf(UserLibrary.RecentContainer("book", "42", "作品", null, "kw", "book.42", 4L))
        val entries = recentPlaybackEntries(songs, books)
        assertEquals(listOf(5L, 4L, 3L, 0L, 0L), entries.map { it.timestamp })
        assertEquals(listOf("newer", "older", "legacy", "negative"),
            entries.filterIsInstance<RecentPlaybackEntry.Track>().map { it.song.songmid })
    }

    @Test fun chapterAndBookAreStillSeparateEntriesEvenWithTheSameTime() {
        val chapter = song("chapter", 4L, book = true)
        val book = UserLibrary.RecentContainer("book", "book_album_42", "作品", null, "kw", "book.42", 4L)
        val entries = recentPlaybackEntries(listOf(chapter), listOf(book))
        assertEquals(listOf(RecentCategory.BOOKS, RecentCategory.PROGRAMS), entries.map { it.category })
        assertEquals(recentEntryCount(listOf(chapter), listOf(book)), entries.size)
        assertEquals(entries.size, entries.map { it.key }.distinct().size)
    }

    @Test fun dateGroupsWorkAcrossMonthAndYearBoundariesAndIncludeUnknownDates() {
        val today = LocalDate.of(2027, 1, 1)
        assertEquals(RecentPlaybackDay.Today, recentPlaybackDay(today, today))
        assertEquals(RecentPlaybackDay.Yesterday, recentPlaybackDay(today.minusDays(1), today))
        assertEquals(RecentPlaybackDay.Earlier, recentPlaybackDay(today.minusDays(2), today))
        assertEquals(RecentPlaybackDay.Earlier, recentPlaybackDay(null, today))
    }

    @Test fun equalIdsKeepEveryMusicOccurrenceAndOnlyTheFirstChapter() {
        val songs = listOf(song("42"), song("42", book = true), song("42"), song("42", book = true))
        val entries = recentPlaybackEntries(songs, emptyList())
        assertEquals(listOf("track:kw_42:0", "track:kw_42:1", "track:book:kw:42:42:0"), entries.map { it.key })
        assertEquals(recentEntryCount(songs, emptyList()), entries.size)
    }

    @Test fun bookAliasesMergeButOtherBooksAndLegacyChaptersKeepTheirOwnRows() {
        val chapter = song("42", book = true)
        val alias = song("MUSIC_42", book = true, album = "book_album_42")
        val otherBook = song("42", book = true, album = "88")
        val legacy = song("42", book = true, album = "")
        val songs = listOf(chapter, alias, otherBook, legacy, legacy)
        val entries = recentPlaybackEntries(songs, emptyList())
        assertEquals(listOf("track:book:kw:42:42:0", "track:book:kw:88:42:0", "track:book:kw_42:0"), entries.map { it.key })
        assertEquals(listOf(chapter, otherBook, legacy), entries.filterIsInstance<RecentPlaybackEntry.Track>().map { it.song })
        assertEquals(recentEntryCount(songs, emptyList()), entries.size)
        assertEquals(recentProgramKey(chapter), recentProgramKey(alias))
        assertEquals(3, songs.distinctBy(::recentProgramKey).size)
    }

    private fun song(id: String, time: Long? = null, book: Boolean = false, album: String = "42") = OnlineSong(
        JSONObject().put("source", "kw").put("songmid", id).put("name", id)
            .put("albumId", album).put("isBookChapter", book).apply {
                time?.let { put("playedAt", it) }
            },
    )
}
