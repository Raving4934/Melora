package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.UserLibrary
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookRecommendationsTest {
    @Test
    fun `a single shallow play does not replace favorites and repeated listening`() {
        val saved = book(1, "昨夜星辰", "张三（主播）")
        val accidental = chapter(2, 95, "偶然点开", "王五")
        val heard = listOf(chapter(3, 1, "旧日纪事", "李四"), chapter(3, 2, "旧日纪事", "李四"))
        val history = listOf(accidental, accidental) + heard
        val recommendations = recommendations(
            recents = history,
            shelves = listOf(saved),
        )

        assertEquals(listOf("张三", "李四"), recommendations.seeds)
    }

    @Test
    fun `an opened book or late chapter only counts if there is listening evidence`() {
        val opened = UserLibrary.RecentContainer(
            kind = "book", id = "book_album_2", name = "偶然点开", img = null, source = "kw",
            queueId = "playlist.kw.book_album_2", updatedAt = 1L, artist = "王五",
        )
        val lateChapter = chapter(1, 95, "长山", "李四")
        assertTrue(recommendations(recents = listOf(lateChapter), recentBooks = listOf(opened)).seeds.isEmpty())

        val listened = lateChapter.copy(raw = JSONObject(lateChapter.raw.toString()).put("bookListened", true))
        assertEquals(
            listOf("李四"),
            recommendations(recents = listOf(listened), recentBooks = listOf(opened)).seeds,
        )
    }

    @Test
    fun `repeated copies of the same listened chapter do not increase affinity`() {
        val heard = chapter(1, 1, "长山", "李四").apply { raw.put("bookListened", true) }
        val favorite = chapter(2, 2, "故乡", "王五")
        val secondChapter = chapter(1, 2, "长山", "李四").apply { raw.put("bookListened", true) }

        val single = recommendations(recents = listOf(heard, heard), favorites = listOf(favorite))
        assertEquals(listOf("王五", "李四"), single.seeds)
        val multiple = recommendations(recents = listOf(heard, secondChapter), favorites = listOf(favorite))
        assertEquals(listOf("李四", "王五"), multiple.seeds)
    }

    @Test
    fun `known works and editions leave room for search hot and new sections`() {
        val favorite = book(1, "故乡", "张三")
        val duplicateEditions = listOf(book(2, "故乡 · 有声小说"), book(3, "故乡（多人版）"), book(4, "故乡【精品版】"))
        val related = listOf(book(5, "北行"), book(6, "寒山"))
        val search = listOf(book(7, "秋天", "张三"), book(8, "好天气", "张三【主播】"))
        val wrongAuthor = book(9, "不相关", "张三丰")
        val hot = book(10, "长街")
        val explore = book(11, "筑梦")
        val recommendations = recommendations(shelves = listOf(favorite))

        assertEquals(
            listOf(related.first(), hot, search.first(), related.last(), explore, search.last()),
            recommendations.select(
                searches = listOf(duplicateEditions + wrongAuthor + search),
                ranked = duplicateEditions + hot,
                sections = listOf(listOf(favorite) + related, listOf(explore)),
                seen = emptySet(),
                limit = 6,
            ),
        )
    }

    @Test
    fun `cold start interleaves sections and chart and removes catalog aliases`() {
        val first = book(1, "听风")
        val differentTitleSameAlbum = first.copy(raw = JSONObject(first.raw.toString()).put("name", "平台改名"))
        val edition = book(2, "听风（完整版）")
        val hot = book(3, "远山")
        val diverse = book(4, "动物世界")
        val other = book(5, "安静的夜")
        val recommendations = recommendations()

        assertTrue(recommendations.seeds.isEmpty())
        val candidates = recommendations.select(
            searches = emptyList(),
            ranked = listOf(first, edition, hot),
            sections = listOf(listOf(differentTitleSameAlbum, diverse), listOf(edition, other)),
            seen = emptySet(),
            limit = 6,
        )
        assertEquals(listOf(first, diverse, hot, other, edition), candidates)
        assertEquals(listOf(first, diverse, hot, other), visibleDiscoverBooks(candidates, emptyMap()))
    }

    @Test
    fun `fresh items outrank exposures and scarcity can reuse an exposed work once`() {
        val seen = book(1, "看海")
        val variant = book(2, "看海（广播剧）")
        val next = book(3, "冰与火")
        val fresh = book(4, "月下")
        val recommendations = recommendations()

        assertEquals(
            listOf(next, fresh, seen),
            visibleDiscoverBooks(
                recommendations.select(emptyList(), listOf(seen, next), listOf(listOf(variant, fresh)), setOf(seen.id), 6),
                emptyMap(),
            ),
        )
    }

    @Test
    fun `available edition refills the six cards and the original returns when its block expires`() {
        val original = book(1, "看海")
        val variant = book(2, "看海（广播剧）")
        val others = (3..7).map { book(it, "作品$it") }
        val candidates = recommendations().select(
            searches = emptyList(), ranked = listOf(original, variant) + others, sections = emptyList(),
            seen = emptySet(), limit = 18,
        )
        assertEquals(listOf(original) + others + variant, candidates)
        val excluded = mapOf("1" to KwBookAvailability.Block(restricted = false, until = 10_000L))

        assertEquals(others + variant, visibleDiscoverBooks(candidates, excluded, now = 9_999L))
        assertEquals(listOf(original) + others, visibleDiscoverBooks(candidates, excluded, now = 10_000L))
    }

    private fun recommendations(
        recents: List<OnlineSong> = emptyList(),
        shelves: List<OnlinePlaylist> = emptyList(),
        favorites: List<OnlineSong> = emptyList(),
        recentBooks: List<UserLibrary.RecentContainer> = emptyList(),
    ) = BookRecommendations(recents, shelves, favorites, recentBooks)

    private fun book(id: Int, title: String, creator: String = ""): OnlinePlaylist =
        OnlinePlaylist(JSONObject().put("kind", "book").put("source", "kw")
            .put("id", "book_album_$id").put("name", title).put("author", creator))

    private fun chapter(book: Int, ordinal: Int, title: String, creator: String): OnlineSong =
        OnlineSong(JSONObject().put("isBookChapter", true).put("source", "kw")
            .put("songmid", "$book-$ordinal").put("name", "第${ordinal}章")
            .put("albumId", "$book").put("albumName", title).put("singer", creator)
            .put("bookOrdinal", ordinal).put("bookTotal", 100))
}
