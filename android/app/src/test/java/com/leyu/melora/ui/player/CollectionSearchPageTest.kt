package com.leyu.melora.ui.player

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionSearchPageTest {
    private val song = OnlineSong(JSONObject().put("source", "wy").put("songmid", "1").put("name", "测试"))

    @Test fun threeFilteredPagesLeaveNextPageAvailable() = runBlocking {
        val requested = mutableListOf<Int>()
        val first = collectMatchingSongPage(1, { false }) {
            requested += it
            SongPage(emptyList(), total = 0, page = 1, allPage = 4, rawCount = 30)
        }
        assertTrue(first.songs.isEmpty())
        assertEquals(4, first.nextPage)

        val second = collectMatchingSongPage(checkNotNull(first.nextPage), { true }) {
            requested += it
            SongPage(listOf(song), total = 0, page = 1, allPage = 4)
        }
        assertEquals(listOf(1, 2, 3, 4), requested)
        assertEquals(listOf(song), second.songs)
        assertNull(second.nextPage)
    }

    @Test fun suppliedTotalStopsOnTheLastPageEvenIfEveryRowIsFiltered() = runBlocking {
        val requested = mutableListOf<Int>()
        val last = collectMatchingSongPage(1, { false }) {
            requested += it
            SongPage(emptyList(), total = 31, page = 1, allPage = 0, rawCount = if (it == 1) 30 else 1)
        }
        assertEquals(listOf(1, 2), requested)
        assertTrue(last.songs.isEmpty())
        assertNull(last.nextPage)
    }
}
