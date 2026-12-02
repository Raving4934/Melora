package com.leyu.melora.playback.sdk

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KwBookApiLibraryTest {
    @Test fun requestsUseTheRealNovelCatalogAndOneBasedPages() {
        for ((index, sort) in listOf("tsScore", "pubDate", "playCnt").withIndex()) {
            val category = if (index == 0) "0" else "1550"
            val page = index + 1
            val url = KwBookApi.libraryBooksUrl(category, sort, page).toHttpUrl()
            assertEquals("https", url.scheme)
            assertEquals("tingshu.kuwo.cn", url.host)
            assertEquals("/v2/api/search/filter/kw/albums", url.encodedPath)
            assertEquals("2", url.queryParameter("categoryId"))
            assertEquals(category, url.queryParameter("classifyId"))
            assertEquals(sort, url.queryParameter("sortType"))
            assertEquals("", url.queryParameter("filterType"))
            assertEquals("20", url.queryParameter("rn"))
            assertEquals(page.toString(), url.queryParameter("pn"))
            assertEquals("1", url.queryParameter("appType"))
            assertEquals("0", url.queryParameter("loginUid"))
            assertEquals("0", url.queryParameter("loginSid"))
        }
    }

    @Test fun categoriesAddTheRealAllEntryAndKeepTheOfficialOrder() {
        val tags = KwBookApi.libraryCategoriesFromResponse(response(JSONArray("""[
            {"id":42,"name":"都市传说"},
            {"id":1550,"name":"<b>悬疑推理</b>"},
            {"id":42,"name":"重复分类"},
            {"id":0,"name":"全部"}
        ]""")))
        assertEquals(listOf("0", "42", "1550"), tags.map { it.id })
        assertEquals(listOf("全部", "都市传说", "悬疑推理"), tags.map { it.name })
    }

    @Test fun sortingUsesTheOfficialNamesAndTags() {
        val tags = KwBookApi.librarySortsFromResponse(response(JSONObject("""{
            "sortFilter":[
                {"name":"综合排序","tag":"tsScore"},
                {"name":"最新上架","tag":"pubDate"},
                {"name":"按总播放","tag":"playCnt"}
            ],
            "filters":[{"name":"细分类暂不接入","data":[]}]
        }""")))
        assertEquals(listOf("tsScore", "pubDate", "playCnt"), tags.map { it.id })
        assertEquals(listOf("综合排序", "最新上架", "按总播放"), tags.map { it.name })
    }

    @Test fun failedOrMissingMetadataCannotBecomeInventedDefaults() {
        for (body in listOf(null, JSONObject("""{"code":500}"""), JSONObject("""{"code":200}"""),
            response(JSONObject()), response(JSONArray()))) {
            for (parse in listOf(KwBookApi::libraryCategoriesFromResponse, KwBookApi::librarySortsFromResponse)) {
                assertThrows(IllegalStateException::class.java) { val _ = parse(body) }
            }
        }
    }

    @Test fun malformedMetadataRowsRejectTheResponse() {
        for (row in listOf(
            JSONObject("""{"id":"42","name":"分类"}"""),
            JSONObject("""{"id":-1,"name":"分类"}"""),
            JSONObject("""{"id":42,"name":true}"""),
            JSONObject("""{"id":42,"name":" "}"""),
        )) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.libraryCategoriesFromResponse(response(JSONArray().put(row)))
            }
        }
        for (rows in listOf(JSONArray(), JSONArray().put(JSONObject()),
            JSONArray("""[{"name":"综合排序","tag":1}]"""),
            JSONArray("""[{"name":" ","tag":"tsScore"}]"""))) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.librarySortsFromResponse(response(JSONObject().put("sortFilter", rows)))
            }
        }
    }

    @Test fun albumsReuseBookIdentityAndKeepThePromotionalTitleAsDescription() {
        val row = JSONObject("""{
            "albumId":422176,"albumName":"<b>奇闻事件簿</b>",
            "title":"1000个毛骨悚然的恐怖故事",
            "coverImg":"http://img4.kuwo.cn/star/albumcover/500/book.jpg",
            "artistName":"莫大人&amp;浅浅","songTotal":2393,"playCnt":124783200,"vip":1
        }""")
        val page = KwBookApi.libraryPageFromResponse(albums(JSONArray().put(row), total = 1), requestedPage = 1)
        val book = page.items.single()
        assertEquals("book_album_422176", book.id)
        assertEquals("kw", book.source)
        assertTrue(book.isBookAlbum)
        assertEquals("奇闻事件簿", book.name)
        assertEquals("1000个毛骨悚然的恐怖故事", book.raw.optString("description"))
        assertEquals("莫大人&浅浅", book.author)
        assertEquals("https://img4.kuwo.cn/star/albumcover/500/book.jpg", book.img)
        assertEquals(2393, book.total)
        assertEquals(1, page.total)
        assertFalse(page.hasMore)
    }

    @Test fun theRequestedPageAndTotalHandleFullPartialAndBeyondEndPages() {
        for ((page, count) in listOf(1 to 20, 2 to 20, 3 to 8, 4 to 0)) {
            // 真实书库只返回 total/data，没有 pn/rn 回显。
            val result = KwBookApi.libraryPageFromResponse(albums(rows(count), total = 48), requestedPage = page)
            assertEquals(count, result.items.size)
            assertEquals(48, result.total)
            assertEquals(page < 3, result.hasMore)
        }
        val exact = KwBookApi.libraryPageFromResponse(albums(rows(20), total = 20), requestedPage = 1)
        assertFalse(exact.hasMore)
        val empty = KwBookApi.libraryPageFromResponse(albums(JSONArray(), total = 0), requestedPage = 1)
        assertTrue(empty.items.isEmpty())
        assertFalse(empty.hasMore)
    }

    @Test fun failedAndMalformedPagesCannotBecomeSuccessfulEmptyCatalogs() {
        for (body in listOf(null, JSONObject("""{"code":500,"data":{"total":0,"data":[]}}"""),
            JSONObject("""{"code":200}"""), response(JSONArray()), response(JSONObject().put("total", 0)),
            response(JSONObject().put("total", 0).put("data", JSONObject())))) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.libraryPageFromResponse(body, requestedPage = 1)
            }
        }
        val missingTotal = albums(JSONArray(), total = 0).apply { getJSONObject("data").remove("total") }
        assertThrows(IllegalStateException::class.java) { KwBookApi.libraryPageFromResponse(missingTotal, requestedPage = 1) }
        for (total in listOf(JSONObject.NULL, "0", 0.0, true, -1, Int.MAX_VALUE.toLong() + 1)) {
            val body = albums(JSONArray(), total = 0).apply { getJSONObject("data").put("total", total) }
            assertThrows(IllegalStateException::class.java) { KwBookApi.libraryPageFromResponse(body, requestedPage = 1) }
        }
    }

    @Test fun rawPageLengthMustAgreeWithTheRequestedOffsetAndTotal() {
        for ((page, count) in listOf(1 to 19, 1 to 21, 3 to 7, 3 to 9, 4 to 1)) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.libraryPageFromResponse(albums(rows(count), total = 48), requestedPage = page)
            }
        }
    }

    @Test fun filteringAndDeduplicationDoNotChangeTheCatalogCursor() {
        val invalid = JSONArray().apply {
            repeat(20) { put(JSONObject().put("albumId", it + 1).put("title", "不是书名")) }
        }
        val filtered = KwBookApi.libraryPageFromResponse(albums(invalid, total = 48), requestedPage = 1)
        assertTrue(filtered.items.isEmpty())
        assertTrue(filtered.hasMore)
        assertEquals(48, filtered.total)

        val duplicate = rows(1).getJSONObject(0)
        val duplicates = JSONArray().apply { repeat(20) { put(duplicate) } }
        val unique = KwBookApi.libraryPageFromResponse(albums(duplicates, total = 48), requestedPage = 1)
        assertEquals(1, unique.items.size)
        assertTrue(unique.hasMore)
        assertEquals(48, unique.total)
    }

    @Test fun invalidAndVeryLargePagesCannotWrapTheCursor() {
        for (page in listOf(0, -1)) {
            assertThrows(IllegalArgumentException::class.java) { KwBookApi.libraryBooksUrl("0", "tsScore", page) }
            assertThrows(IllegalArgumentException::class.java) {
                KwBookApi.libraryPageFromResponse(albums(JSONArray(), total = 0), requestedPage = page)
            }
        }
        val result = KwBookApi.libraryPageFromResponse(albums(JSONArray(), total = Int.MAX_VALUE), requestedPage = Int.MAX_VALUE)
        assertTrue(result.items.isEmpty())
        assertFalse(result.hasMore)
        assertEquals(Int.MAX_VALUE, result.total)
    }

    private fun response(data: Any) = JSONObject().put("code", 200).put("data", data)

    private fun albums(rows: JSONArray, total: Int) = response(JSONObject().put("total", total).put("data", rows))

    private fun rows(count: Int) = JSONArray().apply {
        repeat(count) { put(JSONObject().put("albumId", it + 1).put("albumName", "作品 ${it + 1}")) }
    }
}
