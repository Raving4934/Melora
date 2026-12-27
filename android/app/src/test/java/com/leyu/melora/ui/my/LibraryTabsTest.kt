package com.leyu.melora.ui.my

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.bookAlbumSubtitle
import com.leyu.melora.playback.BookResumePoint
import com.leyu.melora.playback.RecentCategory
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.musicOnly
import com.leyu.melora.ui.common.bookAlbumOf
import com.leyu.melora.ui.common.countedTabLabel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryTabsTest {
    @Test
    fun recentStackReservesFinalPositionsOnEntryAndWaitsForNewArtworkBeforeMoving() {
        val covers = listOf("a", "b", "c")
        val initial = RecentCoverStack("1", covers)
        assertFalse(initial.moving)
        assertSame(initial, initial.update("1", covers, emptyList()))
        assertSame(initial, initial.update("1", covers, listOf("c", "a")))
        val next = listOf("d", "a", "b")
        assertSame(initial, initial.update("4", next, covers.reversed()))
        val moved = initial.update("4", next, covers + "d")
        assertTrue(moved.moving)
        assertEquals(next, moved.urls)
        assertSame(moved, moved.update("4", next, next))
        assertTrue(moved.update("2", listOf("b", "d", "a"), next).moving)
    }

    @Test
    fun recentStackDoesNotMoveForLateArtworkSharedCoversOrFailedImages() {
        val initial = RecentCoverStack("1", listOf("a", "b"))
        val shared = initial.update("2", initial.urls, initial.urls)
        assertFalse(shared.moving)
        val filled = listOf("d", "a", "b")
        assertEquals(RecentCoverStack("2", filled), shared.update("2", filled, filled))
        assertEquals(RecentCoverStack("1", listOf("b")), initial.update("1", listOf("b"), listOf("b")))
        assertEquals(RecentCoverStack("1", emptyList()), initial.update("1", emptyList(), initial.urls))
    }

    @Test
    fun recentStackPublishesOnlyCompleteGroupsOnCacheMissAndSameSongUpdates() {
        val empty = RecentCoverStack("1", emptyList())
        val urls = listOf("a", "c", "d")
        assertSame(empty, empty.update("1", urls, listOf("c")))
        val original = empty.update("1", urls, urls)
        assertEquals(RecentCoverStack("1", urls), original)
        val corrected = listOf("thumbnail-a", "b", "c")
        for (firstReady in corrected.take(2)) {
            assertSame(original, original.update("1", corrected, urls + firstReady))
        }
        assertEquals(RecentCoverStack("1", corrected), original.update("1", corrected, corrected))
    }

    @Test
    fun recentStackKeepsOldSlotsUntilReplacementsAreReadyEvenAfterRapidSkips() {
        val initial = RecentCoverStack("1", listOf("a", "b", "c"))
        val corrected = listOf("new-a", "b", "c")
        assertSame(initial, initial.update("1", corrected, initial.urls))
        assertEquals(RecentCoverStack("1", corrected), initial.update("1", corrected, corrected))

        val skipped = listOf("e", "d", "a")
        assertSame(initial, initial.update("5", skipped, initial.urls + "d"))
        assertSame(initial, initial.update("5", skipped, initial.urls + "e"))
        assertEquals(RecentCoverStack("5", skipped, moving = true), initial.update("5", skipped, skipped))
    }

    @Test
    fun recentMusicExcludesChaptersAndStacksThreeDifferentCoversInOrder() {
        fun track(id: Int, image: String, chapter: Boolean = false) = OnlineSong(
            JSONObject().put("source", "kw").put("songmid", id.toString())
                .put("img", image).put("isBookChapter", chapter),
        )
        val chapter = track(1, "https://example.org/book", chapter = true)
        val images = listOf("content://media/1", "file:///2.jpg", "https://example.org/3", "https://example.org/4")
        val songs = listOf(chapter, track(2, images.first()), track(3, "invalid")) +
            images.mapIndexed { index, url -> track(index + 4, url) } + track(8, "https://example.org/5")
        val music = songs.musicOnly()
        assertEquals(7, music.size)
        assertEquals(images.take(3), recentSongCovers(music))
        assertEquals(images.take(2), recentSongCovers(music.take(4)))
        assertEquals(images.take(1), recentSongCovers(music.take(3)))
        assertEquals(images.drop(1), recentSongCovers(music, failed = setOf(images.first())))
        val resolved = "https://example.org/resolved"
        assertEquals(listOf(images[0], resolved, images[1]), recentSongCovers(music, live = listOf(images[0], resolved)))
        assertTrue(recentSongCovers(listOf(chapter).musicOnly()).isEmpty())
    }

    @Test
    fun multiDigitCountsStayInTheSameLabelWithoutDroppingDigits() {
        for (label in listOf("全部", "单曲", "歌单", "专辑", "歌单专辑", "听书", "节目")) {
            for (count in listOf(1, 13, 99, 100, 9999, Int.MAX_VALUE)) {
                val text = countedTabLabel(label, count, Color.Blue)
                assertEquals("$label $count", text.text)
                assertFalse(text.text.contains('\n'))
                assertEquals(1, text.spanStyles.size)
                val countSpan = text.spanStyles.single()
                assertEquals(label.length, countSpan.start)
                assertEquals(text.length, countSpan.end)
                assertEquals(10.sp, countSpan.item.fontSize)
                assertEquals(FontWeight.Bold, countSpan.item.fontWeight)
            }
        }
    }

    @Test
    fun absentOrZeroCountsKeepTheOriginalNoBadgePresentation() {
        for (count in listOf(null, 0, -1)) {
            val text = countedTabLabel("听书", count, Color.Blue)
            assertEquals("听书", text.text)
            assertTrue(text.spanStyles.isEmpty())
        }
    }

    @Test
    fun countColorChangesWithoutChangingLabelOrItsSpanBounds() {
        val selected = countedTabLabel("歌单专辑", 1234, Color.Blue)
        val unselected = countedTabLabel("歌单专辑", 1234, Color.Gray)
        assertEquals(selected.text, unselected.text)
        assertEquals(selected.spanStyles.single().start, unselected.spanStyles.single().start)
        assertEquals(selected.spanStyles.single().end, unselected.spanStyles.single().end)
        assertEquals(Color.Blue, selected.spanStyles.single().item.color)
        assertEquals(Color.Gray, unselected.spanStyles.single().item.color)
    }

    @Test
    fun recentAllCountIncludesBookContainersAsWellAsOtherCategories() {
        val songs = List(16) { id -> OnlineSong(JSONObject().put("source", "kw").put("songmid", id)) }
        val collections = List(13) { id ->
            UserLibrary.RecentContainer("playlist", "p$id", "歌单", null, "kw", "p$id", 1L)
        }
        val book = UserLibrary.RecentContainer("book", "book", "听书", null, "kw", "book", 2L)
        fun counts(songs: List<OnlineSong>, containers: List<UserLibrary.RecentContainer>): List<Int> {
            val categories = recentPlaybackCategories(recentPlaybackEntries(songs, containers))
            return RecentCategory.entries.map { categories[it].orEmpty().size }
        }
        // 16 首单曲、13 个歌单/专辑和 1 本听书，总数应为 30。
        assertEquals(listOf(30, 16, 13, 1, 0), counts(songs, collections + book))
        assertEquals(listOf(1, 0, 0, 1, 0), counts(emptyList(), listOf(book)))
        assertEquals(List(5) { 0 }, counts(emptyList(), emptyList()))
    }

    @Test
    fun homeRecentCountMatchesAllTabCountingEveryChapter() {
        fun track(id: String, book: Boolean = false, album: String = "") = OnlineSong(
            JSONObject().put("source", "kw").put("songmid", id)
                .put("isBookChapter", book).put("albumId", album),
        )
        val songs = listOf(track("1"), track("2"), track("c1", true, "a"), track("c2", true, "a"), track("c3", true))
        val containers = listOf(
            UserLibrary.RecentContainer("playlist", "1", "歌单", null, "kw", "p", 1L),
            UserLibrary.RecentContainer("book", "2", "听书", null, "kw", "b", 2L),
        )
        val categories = recentPlaybackCategories(recentPlaybackEntries(songs, containers))
        assertEquals(categories.getValue(RecentCategory.ALL).size, recentEntryCount(songs, containers))
        assertEquals(0, recentEntryCount(emptyList(), emptyList()))
        assertEquals(2, recentEntryCount(emptyList(), containers))
    }

    @Test
    fun bookAlbumsUseExplicitIdentifiersOrLegacyKindNotTheirDisplayName() {
        fun playlist(id: String, name: String = "示例", kind: String? = null) = OnlinePlaylist(
            JSONObject().put("id", id).put("name", name).put("source", "kw").put("kind", kind),
        )
        assertTrue(playlist("book_album_42").isBookAlbum)
        assertTrue(playlist("42", kind = "book").isBookAlbum)
        assertFalse(playlist("ordinary-playlist", name = "听书专辑精选歌单").isBookAlbum)
    }

    @Test
    fun programsAreChapterTracksAndCanNavigateToTheirContainingBook() {
        val chapter = OnlineSong(JSONObject()
            .put("source", "kw").put("songmid", "chapter-3")
            .put("name", "示例 第三集").put("singer", "主播")
            .put("albumName", "示例").put("albumId", "42")
            .put("isBookChapter", true))
        assertTrue(chapter.isBookChapter)
        val book = requireNotNull(bookAlbumOf(chapter))
        assertEquals("book_album_42", book.id)
        assertEquals("示例", book.name)
        assertTrue(book.isBookAlbum)
        val qqChapter = OnlineSong(JSONObject(chapter.raw.toString()).put("source", "tx").put("albumId", "000HiJZD1F4wUi"))
        val qqBook = requireNotNull(bookAlbumOf(qqChapter))
        assertEquals("000HiJZD1F4wUi", qqBook.id)
        assertEquals("tx", qqBook.source)
        assertTrue(qqBook.isBookAlbum)
        assertFalse(OnlineSong(JSONObject().put("name", "第三集").put("albumId", "42")).isBookChapter)
    }

    @Test fun recentProgramCountUsesChapterUidAcrossBooksAndPlatforms() {
        fun chapter(id: String, source: String, album: String) = OnlineSong(JSONObject()
            .put("source", source).put("songmid", id).put("name", id)
            .put("albumId", album).put("isBookChapter", true))
        val chapters = listOf(
            chapter("a", "kw", "42"),
            chapter("b", "kw", "kw:book_album_42"),
            chapter("a", "wy", "42"),
            chapter("b", "kw", "42"),
        )
        assertEquals(3, recentEntryCount(chapters, emptyList()))
    }

    @Test
    fun musicAlbumIdentityRemainsSeparateByPlatformAndArtist() {
        val album = UserLibrary.FavoriteAlbum("叶惠美", "周杰伦", "kw", null)
        assertNotEquals(album.key, album.copy(source = "tx").key)
        assertNotEquals(album.key, album.copy(artist = "其他歌手").key)
        assertEquals(album.key, album.copy(img = "https://cover.test/album.png").key)
    }
    @Test fun bookSubtitleDoesNotInventAlbumProgressWhenOnlyChapterTimingIsKnown() {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "subtitle-chapter")
            .put("isBookChapter", true))
        val point = BookResumePoint(song, 15_000L, 60_000L, false)
        assertEquals("主播", bookAlbumSubtitle("主播", point))
        assertEquals("主播", bookAlbumSubtitle("主播", point.copy(completed = true)))
        assertEquals("主播", bookAlbumSubtitle("主播", null))
        assertEquals("主播", bookAlbumSubtitle("主播", point.copy(durationMs = 0)))
        assertEquals("未知作者/主播", bookAlbumSubtitle("", null))
    }

    @Test fun recentContainerRetainsBookKindAuthorAndCanonicalIdWhenOpeningDetails() {
        val recent = UserLibrary.RecentContainer("book", "kw:book_album_42", "作品", null, "kw", "book.42", 1L, "主播")
        for (id in listOf("42", "book_album_42", "kw:book_album_42")) {
            val book = playlistFromContainer(recent.copy(id = id))
            assertEquals("book_album_42", book.id)
            assertEquals("主播", book.author)
            assertTrue(book.isBookAlbum)
        }
        val music = playlistFromContainer(recent.copy(kind = "playlist", id = "42"))
        assertEquals("42", music.id)
        assertFalse(music.isBookAlbum)
        val qqBook = playlistFromContainer(recent.copy(source = "tx", id = "000HiJZD1F4wUi"))
        assertEquals("000HiJZD1F4wUi", qqBook.id)
        assertTrue(qqBook.isBookAlbum)
    }

}
