package com.leyu.melora.playback.sdk

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class KwBookAvailabilityTest {
    @After fun cleanup() = KwBookAvailability.clear()

    private fun item(source: String, id: String) = OnlinePlaylist(JSONObject()
        .put("id", "book_album_$id").put("source", source).put("kind", "book").put("name", "同名作品"))

    @Test fun explicitErrorsApplyToOnlyOneVersionAcrossPagesUntilExpiry() = runBlocking {
        val original = listOf(item("kw", "42"), item("kw", "43"), item("tx", "42"))
        var calls = 0
        for (page in listOf(1, 2)) {
            val error = runCatching {
                KwBookAvailability.load("42") {
                    calls++
                    KwBookApi.albumPageFromResponse("42", page, JSONObject("""{"code":-1,"msg":"没有此专辑"}"""))
                }
            }.exceptionOrNull()
            assertFalse((error as KwBookUnavailableException).restricted)
        }
        assertEquals(1, calls)
        assertEquals(original.drop(1), KwBookAvailability.visible(original))
        val deadline = KwBookAvailability.exclusions.value.getValue("42").until
        assertEquals(original, KwBookAvailability.visible(original, now = deadline))
        OnlineCache.clear(KwBookApi.HOME_SECTIONS_KEY)
        assertEquals(original, KwBookAvailability.visible(original))
    }

    @Test fun onlyDefinitiveCatalogFailuresHideAnAlbum() = runBlocking {
        val pastEnd = runCatching {
            KwBookAvailability.load("42") {
                KwBookApi.albumPageFromResponse("42", 11, JSONObject("""{"code":-1,"msg":"没有此专辑"}"""))
            }
        }.exceptionOrNull()
        assertTrue(pastEnd is KwBookPageUnavailableException)
        assertTrue(KwBookAvailability.exclusions.value.isEmpty())
        for (response in listOf(
            JSONObject("""{"code":2001,"msg":"应版权方要求，仅限酷我客户端","data":{"albumid":43}}"""),
            null, JSONObject("""{"msg":"没有此专辑"}"""), JSONObject("""{"code":-1,"msg":"服务繁忙"}"""),
            JSONObject("""{"code":2001,"msg":"请求失败"}"""), JSONObject("""{"code":429,"msg":"没有此专辑"}"""),
            JSONObject("""{"code":200,"data":{"albumid":43,"musicList":[]}}"""),
        )) {
            val error = runCatching {
                KwBookAvailability.load("42") { KwBookApi.albumPageFromResponse("42", 1, response) }
            }.exceptionOrNull()
            assertTrue(error is IllegalStateException && error !is KwBookUnavailableException)
            assertTrue(KwBookAvailability.exclusions.value.isEmpty())
        }
        val restricted = JSONObject("""{"code":2001,"msg":"应版权方要求，该资源仅限新版酷我APP内收听哦",
            "data":{"albumid":42,"musicList":[{"rid":"chapter-1","name":"第一章"}]}}""")
        val error = runCatching {
            KwBookAvailability.load("42") { KwBookApi.albumPageFromResponse("42", 1, restricted) }
        }.exceptionOrNull()
        assertTrue((error as KwBookUnavailableException).restricted)
        assertTrue(KwBookAvailability.visible(listOf(item("kw", "42"))).isEmpty())
    }
}
