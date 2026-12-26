package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PlaybackArtworkTest {
    @Before
    fun setUp() = TrackRegistry.clear()

    @After
    fun tearDown() = TrackRegistry.clear()

    @Test
    fun selectedFileCoverDoesNotReplaceTheCatalogueArtworkOrLeakToAnotherCopy() {
        val track = UiTrack("kw_1", "Same title", "Artist", "", artwork = "https://cover.example/catalogue.jpg")
        TrackRegistry.register(track)
        val download = "content://download/1"
        val media = "file:///Music/same-title.flac"
        TrackRegistry.updateLocalArtwork(track.uid, download, "file:///covers/download.img")
        assertEquals("file:///covers/download.img", TrackRegistry.localArtwork(track.uid, download))
        assertNull(TrackRegistry.localArtwork(track.uid, media))
        assertNull(TrackRegistry.localArtwork(track.uid, null))
        assertSame(track, TrackRegistry.get(track.uid))

        TrackRegistry.updateLocalArtwork(track.uid, media, "file:///covers/media.img")
        TrackRegistry.updateLocalArtwork(track.uid, download, null)
        assertEquals("file:///covers/media.img", TrackRegistry.localArtwork(track.uid, media))
        assertNull(TrackRegistry.localArtwork(track.uid, download))
    }

    @Test
    fun artworkResolutionWritesBackToRegisteredTrackAndKeepsOriginalUid() = runBlocking {
        val raw = JSONObject()
            .put("source", "wy")
            .put("songmid", "song-1")
            .put("name", "Original")
            .put("singer", "Singer")
            .put("albumName", "Album")
        val song = OnlineSong(raw)
        val track = UiTrack.fromOnline(song)
        TrackRegistry.register(track)

        assertEquals(
            "https://cover.example/song-1.jpg",
            PlaybackController.resolveAndUpdateArtwork(track) { "https://cover.example/song-1.jpg" },
        )

        val stored = requireNotNull(TrackRegistry.get(track.uid))
        assertEquals("https://cover.example/song-1.jpg", stored.artwork)
        assertEquals(track.uid, stored.uid)
        assertSame(raw, stored.raw)
        assertEquals(track.title, stored.title)
        assertEquals(track.artist, stored.artist)
    }

    @Test
    fun lateSongArtworkCannotOverwriteTheChapterWithTheSameNumber() = runBlocking {
        val raw = JSONObject().put("source", "kw").put("songmid", "42").put("name", "歌")
        val music = UiTrack.fromOnline(OnlineSong(raw))
        val chapter = UiTrack.fromOnline(OnlineSong(JSONObject(raw.toString()).put("isBookChapter", true)))
        TrackRegistry.register(music)
        assertEquals("https://cover.example/music.jpg", PlaybackController.resolveAndUpdateArtwork(music) {
            TrackRegistry.register(chapter)
            "https://cover.example/music.jpg"
        })
        assertSame(chapter, TrackRegistry.get(chapter.audioUid))
        assertEquals("https://cover.example/music.jpg", TrackRegistry.get(music.audioUid)?.artwork)
    }

    @Test fun lateReplacementCannotOverwriteANewerCoverForTheSameSong() = runBlocking {
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "late-art")
            .put("img", "https://cover.example/expired.jpg"))
        val track = UiTrack.fromOnline(song)
        TrackRegistry.register(track)
        val newer = "https://cover.example/newer.jpg"
        assertNull(PlaybackController.resolveAndUpdateArtwork(track) {
            TrackRegistry.updateArtwork(track, newer)
            "https://cover.example/late.jpg"
        })
        assertEquals(newer, TrackRegistry.get(track.audioUid)?.artwork)
    }

    @Test
    fun repeatedFailedRequestsDoNotPermanentlyDisableTheSameTrack() = runBlocking {
        val raw = JSONObject()
            .put("source", "wy")
            .put("songmid", "song-retry")
            .put("name", "Retry")
            .put("singer", "Singer")
            .put("albumName", "Album")
        val track = UiTrack.fromOnline(OnlineSong(raw))
        TrackRegistry.register(track)
        var requests = 0
        val resolve: suspend (OnlineSong) -> String? = {
            requests++
            if (requests < 3) null else "https://cover.example/recovered.jpg"
        }

        assertNull(PlaybackController.resolveAndUpdateArtwork(track, resolve))
        assertNull(PlaybackController.resolveAndUpdateArtwork(track, resolve))
        assertEquals(
            "https://cover.example/recovered.jpg",
            PlaybackController.resolveAndUpdateArtwork(track, resolve),
        )

        assertEquals(3, requests)
        assertEquals(
            "https://cover.example/recovered.jpg",
            requireNotNull(TrackRegistry.get(track.uid)).artwork,
        )
    }

    @Test
    fun failedArtworkResolutionDoesNotOverwriteRegisteredTrack() = runBlocking {
        val raw = JSONObject()
            .put("source", "wy")
            .put("songmid", "song-2")
            .put("name", "Original")
            .put("singer", "Singer")
            .put("albumName", "Album")
        val track = UiTrack.fromOnline(OnlineSong(raw))
        TrackRegistry.register(track)

        assertNull(PlaybackController.resolveAndUpdateArtwork(track) { null })

        val stored = requireNotNull(TrackRegistry.get(track.uid))
        assertNull(stored.artwork)
        assertEquals(track.uid, stored.uid)
        assertSame(raw, stored.raw)
    }
}
