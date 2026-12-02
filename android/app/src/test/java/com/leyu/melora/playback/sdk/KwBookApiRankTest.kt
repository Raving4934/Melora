package com.leyu.melora.playback.sdk

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KwBookApiRankTest {
    @Test fun transportOrDecodeFailureCannotBeSuccessfulEmptyPage() {
        assertThrows(IllegalStateException::class.java) { KwBookApi.rankPageFromResponse(null, requestedPage = 1) }
    }

    @Test fun businessFailureAndMissingRequiredStructureAreErrors() {
        for (response in listOf(
            JSONObject("""{"code":500,"data":{"list":[]}}"""),
            JSONObject("""{"code":200}"""),
            JSONObject("""{"code":200,"data":{}}"""),
            JSONObject("""{"code":200,"data":{"list":null}}"""),
        )) {
            assertThrows(IllegalStateException::class.java) { KwBookApi.rankPageFromResponse(response, requestedPage = 1) }
        }
    }

    @Test fun missingOrMalformedPaginationMetadataIsAnError() {
        for (field in listOf("total", "pn", "rn")) {
            val missing = response().apply { getJSONObject("data").remove(field) }
            assertThrows(IllegalStateException::class.java) { KwBookApi.rankPageFromResponse(missing, requestedPage = 1) }
            for (invalid in listOf(JSONObject.NULL, true, "1", 1.0, 1.5, -1, Int.MAX_VALUE.toLong() + 1, JSONObject(), JSONArray())) {
                val malformed = response().apply { getJSONObject("data").put(field, invalid) }
                assertThrows(IllegalStateException::class.java) {
                    KwBookApi.rankPageFromResponse(malformed, requestedPage = 1)
                }
            }
        }
    }

    @Test fun returnedPageAndPageSizeMustMatchTheRequestContract() {
        for (page in listOf(0, -1)) {
            assertThrows(IllegalArgumentException::class.java) {
                KwBookApi.rankPageFromResponse(response(), requestedPage = page)
            }
        }
        for (page in listOf(0, 2)) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.rankPageFromResponse(response(page = page), requestedPage = 1)
            }
        }
        for (pageSize in listOf(0, 51)) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.rankPageFromResponse(response(pageSize = pageSize), requestedPage = 1)
            }
        }
    }

    @Test fun zeroTotalAndPagesBeyondTheTotalAreLegitimateEmptyResults() {
        for ((total, page) in listOf(0 to 1, 48 to 2)) {
            val result = KwBookApi.rankPageFromResponse(response(total = total, page = page), requestedPage = page)
            assertTrue(result.items.isEmpty())
            assertFalse(result.hasMore)
            assertEquals(total, result.total)
        }
    }

    @Test fun aFullFinalPageDoesNotRequestAnExtraEmptyPage() {
        for (page in listOf(1, 2)) {
            val response = response(rows(50), total = page * 50, page = page).apply {
                // JSONObject 也可能用 Long 保存整数，不能把有效整数当成缺失。
                getJSONObject("data").put("total", page * 50L).put("pn", page.toLong()).put("rn", 50L)
            }
            val result = KwBookApi.rankPageFromResponse(response, requestedPage = page)
            assertEquals(50, result.items.size)
            assertEquals(page * 50, result.total)
            assertFalse(result.hasMore)
        }
    }

    @Test fun theTotalKeepsTheFirstPageOpenAndEndsAPartialSecondPage() {
        val first = KwBookApi.rankPageFromResponse(response(rows(50), total = 75), requestedPage = 1)
        assertTrue(first.hasMore)
        assertEquals(75, first.total)

        val second = KwBookApi.rankPageFromResponse(response(rows(25), total = 75, page = 2), requestedPage = 2)
        assertEquals(25, second.items.size)
        assertEquals(75, second.total)
        assertFalse(second.hasMore)
    }

    @Test fun anExplicitlyReducedPageSizeControlsTheCursor() {
        for ((page, count) in listOf(1 to 20, 2 to 20, 3 to 5)) {
            val result = KwBookApi.rankPageFromResponse(
                response(rows(count), total = 45, page = page, pageSize = 20), requestedPage = page,
            )
            assertEquals(count, result.items.size)
            assertEquals(45, result.total)
            assertEquals(page < 3, result.hasMore)
        }
    }

    @Test fun rowsMustAgreeWithTheDeclaredTotalAndPage() {
        for ((response, page) in listOf(
            response(rows(49), total = 100) to 1,
            response(rows(51), total = 100) to 1,
            response(rows(1), total = 0) to 1,
            response(total = 100, page = 2) to 2,
            response(rows(4), total = 55, page = 2) to 2,
            response(rows(6), total = 55, page = 2) to 2,
            response(rows(1), total = 50, page = 2) to 2,
        )) {
            assertThrows(IllegalStateException::class.java) {
                KwBookApi.rankPageFromResponse(response, requestedPage = page)
            }
        }
    }

    @Test fun aLargePageOffsetCannotOverflowIntoAnotherPage() {
        val result = KwBookApi.rankPageFromResponse(
            response(total = Int.MAX_VALUE, page = Int.MAX_VALUE), requestedPage = Int.MAX_VALUE,
        )
        assertTrue(result.items.isEmpty())
        assertFalse(result.hasMore)
        assertEquals(Int.MAX_VALUE, result.total)
    }

    @Test fun filteringInvalidRowsDoesNotChangeTheRawPaginationBoundary() {
        val invalidRows = JSONArray().apply { repeat(50) { put(JSONObject()) } }
        for (total in listOf(50, 100)) {
            val result = KwBookApi.rankPageFromResponse(response(invalidRows, total = total), requestedPage = 1)
            assertTrue(result.items.isEmpty())
            assertEquals(total > 50, result.hasMore)
            assertEquals(total, result.total)
        }
    }

    @Test fun validRowsKeepTheirIdentityAndDeduplication() {
        val row = JSONObject().put("id", "42").put("name", "节目")
        val result = KwBookApi.rankPageFromResponse(response(JSONArray().put(row).put(row)), requestedPage = 1)
        assertEquals(1, result.items.size)
        assertEquals("book_album_42", result.items.single().id)
        assertEquals(2, result.total)
        assertFalse(result.hasMore)
    }

    private fun rows(count: Int) = JSONArray().apply {
        repeat(count) { put(JSONObject().put("id", it + 1).put("name", "节目 ${it + 1}")) }
    }

    private fun response(rows: JSONArray = JSONArray(), total: Int = rows.length(), page: Int = 1, pageSize: Int = 50) =
        JSONObject().put("code", 200).put("data", JSONObject()
            .put("list", rows).put("total", total).put("pn", page).put("rn", pageSize))
}
