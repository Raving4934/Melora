package com.leyu.melora.playback.sdk

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class KwBookApiChapterFailureTest {
    private val key = "playlistDetail.book.book_album_failure-fixture"
    private val restriction = "应版权方要求，该资源仅限新版酷我APP内收听哦"

    @After fun cleanup() = OnlineCache.clear(key)

    @Test fun restrictedResponseCannotBecomeSuccessEvenWithValidChapters() {
        val failure = assertThrows(IllegalStateException::class.java) {
            KwBookApi.albumPageFromResponse("42", 1, restrictedResponse())
        }
        assertEquals(restriction, failure.message)
    }

    @Test fun upstreamMessageIsPlainBoundedTextWithAFallback() {
        val failure = assertThrows(IllegalStateException::class.java) {
            KwBookApi.albumPageFromResponse("42", 1, restrictedResponse()
                .put("msg", "\u0000<b>限制</b>\u202e\n" + "说明".repeat(100)))
        }
        val message = checkNotNull(failure.message)
        assertEquals(160, message.length)
        assertTrue(message.startsWith("限制 说明"))
        assertFalse(message.contains('<') || message.contains('\u202e') || message.any(Char::isISOControl))

        for (msg in listOf(JSONObject.NULL, JSONObject(), " <br>\n ")) {
            val fallback = assertThrows(IllegalStateException::class.java) {
                KwBookApi.albumPageFromResponse("42", 1, restrictedResponse().put("msg", msg))
            }
            assertEquals("听书目录响应失败，请重试", fallback.message)
        }
    }

    @Test fun transportMalformedAndWrongAlbumResponsesAreErrors() {
        val oversized = validResponse().apply {
            getJSONObject("data").put("musicList", JSONArray().apply { repeat(101) { put(JSONObject()) } })
        }
        for (response in listOf(
            null,
            JSONObject("""{"code":500} """),
            JSONObject("""{"code":200} """),
            JSONObject("""{"code":200,"data":{}}"""),
            JSONObject("""{"code":200,"data":{"musicList":null}}"""),
            validResponse().apply { getJSONObject("data").put("albumid", "other") },
            oversized,
        )) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.albumPageFromResponse("42", 1, response)
            }
        }
    }

    @Test fun onlyAnExplicitEmptyCatalogOrAnExhaustedPageCanBeEmpty() {
        for ((total, number) in listOf(0 to 1, 1 to 2)) {
            val response = validResponse().apply { getJSONObject("data").put("total", total).put("musicList", JSONArray()) }
            val page = KwBookApi.albumPageFromResponse("42", number, response)
            assertTrue(page.items.isEmpty())
            assertFalse(page.hasMore)
            assertEquals(total, page.total)
        }
    }

    @Test fun missingExpectedChaptersAndEntirelyInvalidRowsAreErrors() {
        val missing = validResponse().apply { getJSONObject("data").put("total", 101).put("musicList", JSONArray()) }
        for (number in listOf(1, 2)) {
            assertThrows(IllegalStateException::class.java) { KwBookApi.albumPageFromResponse("42", number, missing) }
        }
        val invalid = validResponse().apply { getJSONObject("data").put("musicList", JSONArray().put(JSONObject())) }
        assertThrows(IllegalStateException::class.java) { KwBookApi.albumPageFromResponse("42", 1, invalid) }

        // 仍允许真实目录的部分有效条目，不把目录查找改成严格整页条数校验。
        val partial = validResponse().apply {
            getJSONObject("data").put("total", 101).getJSONArray("musicList").put(JSONObject())
        }
        val page = KwBookApi.albumPageFromResponse("42", 1, partial)
        assertEquals(1, page.items.size)
        assertTrue(page.hasMore)
    }

    @Test fun restrictedDetailsDoNotPopulateAColdPlaybackCache() = runBlocking {
        val failure = runCatching {
            OnlineCache.refresh(key, OnlineCache.CATALOG_TTL_MS) {
                KwBookApi.albumPageFromResponse("42", 1, restrictedResponse())
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(restriction, failure?.message)
        assertNull(OnlineCache.peek<KwBookApi.BookChapters>(key))
    }

    @Test fun failedRefreshKeepsThePreviousPlayableCatalog() = runBlocking {
        val previous = KwBookApi.albumPageFromResponse("42", 1, validResponse())
        OnlineCache.put(key, previous)
        val failure = runCatching {
            OnlineCache.refresh(key, OnlineCache.CATALOG_TTL_MS, force = true) {
                KwBookApi.albumPageFromResponse("42", 1, restrictedResponse())
            }
        }.exceptionOrNull()
        assertEquals(restriction, failure?.message)
        assertSame(previous, OnlineCache.peek<KwBookApi.BookChapters>(key))
        assertEquals("chapter-1", previous.items.single().raw.optString("rid"))
    }

    private fun restrictedResponse() = validResponse().put("code", 2001).put("msg", restriction)

    private fun validResponse() = JSONObject().put("code", 200).put("data", JSONObject()
        .put("albumid", "42").put("album", "测试有声专辑").put("total", 1)
        .put("musicList", JSONArray().put(JSONObject().put("rid", "chapter-1").put("name", "第一章"))))
}
