package com.leyu.melora.playback

import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.OnlineSong
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaybackRecoveryTest {
    @After fun reset() {
        LocalMediaStore.clear()
        TrackRegistry.clear()
    }

    @Test fun retryExcludesOnlyFailedFilesFromTheSameQueueItem() {
        val originalItem = "melora://song/kw_fixture?play=1"
        val repeatedItem = "melora://song/kw_fixture?play=2"
        val primary = localSong("high", "file:///Music/fixture.flac", 700_000).copy(mimeType = "audio/flac", bitDepth = 24)
        val alternative = localSong("low", "file:///Music/fixture.mp3", 128_000)
        LocalMediaStore.replaceAll(listOf(primary, alternative))
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "fixture")
            .put("name", "Fixture").put("singer", "Fixture Artist").put("interval", "00:20"))
        val original = TrackRegistry.registerSlot(PlaybackSlotKey(song.audioUid, originalItem))
        val repeated = TrackRegistry.registerSlot(PlaybackSlotKey(song.audioUid, repeatedItem))

        assertEquals(primary, LocalMediaStore.matchSong(song))
        assertTrue(original.reselect(original.openLocal(primary.uri), TrackRegistry.NextSource.SkipLocal))
        assertEquals(alternative, LocalMediaStore.matchSong(song, original.excludedLocalUris))
        assertTrue(original.reselect(original.openLocal(alternative.uri), TrackRegistry.NextSource.SkipLocal))
        assertTrue(repeated.reselect(repeated.openLocal(alternative.uri), TrackRegistry.NextSource.SkipLocal))
        assertNull(LocalMediaStore.matchSong(song, original.excludedLocalUris))
        assertEquals(primary, LocalMediaStore.matchSong(song, repeated.excludedLocalUris))
        assertEquals(listOf(primary, alternative), LocalMediaStore.songs.value)

        original.resetLocalFailures()
        assertTrue(original.excludedLocalUris.isEmpty())
        assertEquals(setOf(alternative.uri), repeated.excludedLocalUris)
    }

    @Test fun rejectedMediaStorePathAlsoExcludesTheIndexedAlias() {
        val canonical = localSong("ms_123", "content://media/external/audio/media/123", 128_000)
        LocalMediaStore.replaceAll(listOf(canonical))
        val item = "melora://song/kw_fixture?play=1"
        val alias = "content://media/external_primary/audio/media/123"
        val slot = TrackRegistry.registerSlot(PlaybackSlotKey("kw_fixture", item))

        assertTrue(slot.reselect(slot.openLocal(alias), TrackRegistry.NextSource.SkipLocal))

        assertEquals(setOf(alias, canonical.uri), slot.excludedLocalUris)
    }

    @Test fun lateFailureCannotExcludeOrRetireTheSameFileOpenedAgain() {
        val key = PlaybackSlotKey("kw_fixture", "melora://song/kw_fixture?play=1")
        val slot = TrackRegistry.registerSlot(key)
        val failed = slot.openLocal("file:///Music/song.flac")
        val playing = slot.openLocal(checkNotNull(failed.localUri))

        assertFalse(slot.reselect(failed, TrackRegistry.NextSource.SkipLocal))
        assertSame(playing, slot.resolution)
        assertTrue(slot.excludedLocalUris.isEmpty())
        assertTrue(slot.reselect(playing, TrackRegistry.NextSource.SkipLocal))
        assertNull(slot.resolution)
        assertEquals(setOf(playing.localUri), slot.excludedLocalUris)
    }

    private fun TrackRegistry.Slot.openLocal(uri: String): TrackRegistry.Resolution {
        val period = TrackRegistry.createPeriodId()
        beginPeriod(period)
        return TrackRegistry.Resolution("local", "local", localUri = uri).also { publish(period, it) }
    }

    private fun localSong(id: String, uri: String, bitrate: Int) = LocalSong(
        id, uri, "Fixture", "Fixture Artist", "Fixture Album",
        20_000L, 320_000L, "audio/mpeg", 44_100, bitrate, 1L, 1L, folder = "Music",
    )
}
