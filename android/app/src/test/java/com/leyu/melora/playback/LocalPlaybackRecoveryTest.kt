package com.leyu.melora.playback

import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaybackRecoveryTest {
    @After fun reset() = LocalMediaStore.clear()

    @Test fun retryExcludesOnlyFailedFilesFromTheSameQueueItem() {
        val originalItem = "melora://song/kw_fixture?play=1"
        val repeatedItem = "melora://song/kw_fixture?play=2"
        val primary = localSong("high", "file:///Music/fixture.flac", 700_000).copy(mimeType = "audio/flac", bitDepth = 24)
        val alternative = localSong("low", "file:///Music/fixture.mp3", 128_000)
        LocalMediaStore.replaceAll(listOf(primary, alternative))
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "fixture")
            .put("name", "Fixture").put("singer", "Fixture Artist").put("interval", "00:20"))
        val entry = TrackRegistry.Entry()

        assertEquals(primary, LocalMediaStore.matchSong(song))
        entry.rejectLocalUri(originalItem, primary.uri)
        assertEquals(alternative, LocalMediaStore.matchSong(song, entry.excludedLocalUris(originalItem)))
        entry.rejectLocalUri(originalItem, alternative.uri)
        assertNull(LocalMediaStore.matchSong(song, entry.excludedLocalUris(originalItem)))
        assertEquals(primary, LocalMediaStore.matchSong(song, entry.excludedLocalUris(repeatedItem)))
        assertEquals(listOf(primary, alternative), LocalMediaStore.songs.value)

        entry.resetLocalFailures(originalItem)
        assertTrue(entry.excludedLocalUris(originalItem).isEmpty())
    }

    @Test fun rejectedMediaStorePathAlsoExcludesTheIndexedAlias() {
        val canonical = localSong("ms_123", "content://media/external/audio/media/123", 128_000)
        LocalMediaStore.replaceAll(listOf(canonical))
        val item = "melora://song/kw_fixture?play=1"
        val alias = "content://media/external_primary/audio/media/123"
        val entry = TrackRegistry.Entry()

        entry.rejectLocalUri(item, alias)

        assertEquals(setOf(alias, canonical.uri), entry.excludedLocalUris(item))
    }

    private fun localSong(id: String, uri: String, bitrate: Int) = LocalSong(
        id, uri, "Fixture", "Fixture Artist", "Fixture Album",
        20_000L, 320_000L, "audio/mpeg", 44_100, bitrate, 1L, 1L, folder = "Music",
    )
}
