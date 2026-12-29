package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MusicTasteTest {
    private fun track(id: Int) = OnlineSong(JSONObject().put("source", "kw").put("songmid", id).put("singer", "歌手"))

    @Test fun oneSessionCountsOnceAndRepeatsAreCappedAndDecay() {
        val song = track(1)
        var rows = MusicTaste.update(emptyList(), song, 1, 3.0)
        assertSame(rows, MusicTaste.update(rows, song, 1, 3.0))
        repeat(50) { rows = MusicTaste.update(rows, song, it + 2L, 3.0) }
        val item = rows.single()
        assertEquals(10.0, item.longTerm, 0.0)
        assertEquals(6.0, item.shortTerm, 0.0)
        assertEquals(3.0, item.shortAt(item.started + 2 * 86_400_000), 1e-8)
        assertEquals(5.0, item.longAt(item.started + 45L * 86_400_000), 1e-8)
        val skipped = MusicTaste.update(rows, song, item.started + 3 * 86_400_000, -4.0).single()
        assertTrue(skipped.longTerm > 0 && skipped.shortTerm < 0)
    }

    @Test fun storesOnlyBoundedAggregatesAndRoundTrips() {
        var rows = listOf(MusicSignal("seen", seen = 100))
        repeat(600) { rows = MusicTaste.update(rows, track(it), it + 1L, 1.0) }
        assertEquals(513, rows.size)
        assertEquals("kw_599", rows.first().uid)
        assertEquals("seen", rows.last().uid)
        assertEquals(rows, MusicTaste.decode(JSONArray(rows.map(MusicSignal::toJson))))
        assertTrue(MusicTaste.decode(null).isEmpty())
    }
}
