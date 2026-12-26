package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import java.io.InterruptedIOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TrackRegistryTest {
    @Before
    fun setUp() = TrackRegistry.clear()

    @After
    fun tearDown() = TrackRegistry.clear()

    @Test
    fun mixedQueueRetainsBothKindsOfMediaWithTheSamePlatformId() {
        val music = UiTrack.fromOnline(onlineSong("kw", "42", "歌曲", null))
        val chapter = UiTrack.fromOnline(OnlineSong(JSONObject(music.raw.toString())
            .put("isBookChapter", true).put("name", "章节")))
        TrackRegistry.registerAll(listOf(music, chapter))
        val chapterSlot = slot(chapter.audioUid)
        chapterSlot.publish(chapterSlot.startPeriod(), TrackRegistry.Resolution("128k", "lx:chapter"))
        assertSame(music, TrackRegistry.get(music.audioUid))
        assertSame(chapter, TrackRegistry.get(chapter.audioUid))
        assertNull(slot(music.audioUid).resolution)
        assertEquals("lx:chapter", chapterSlot.resolution?.resourceId)
        assertEquals(1, singleTrackQueueTarget(2, 0, chapter.audioUid) { listOf(music, chapter)[it].audioUid }.index)
    }

    @Test
    fun resolvedNotificationKeepsOriginalSongIdentityForConsumers() {
        val original = onlineSong("wy", "original", "Original", "https://cover/original.jpg")
        TrackRegistry.register(UiTrack.fromOnline(original))

        // 解析完成只发布音质/解析器身份，不应替换用户歌曲快照。
        val slot = slot(original.uid)
        slot.publish(slot.startPeriod(), TrackRegistry.Resolution("320k", "lx:script:stream"))

        assertOriginalIdentity(original)
    }

    @Test
    fun artworkUpdateOnlyChangesArtworkAndKeepsOriginalSongIdentity() {
        val original = onlineSong("wy", "original", "Original", null)
        val track = UiTrack.fromOnline(original)
        TrackRegistry.register(track)

        TrackRegistry.updateArtwork(track, "https://cover/resolved.jpg")

        val stored = requireNotNull(TrackRegistry.get(original.uid))
        assertEquals("https://cover/resolved.jpg", stored.artwork)
        assertEquals(original.uid, stored.uid)
        assertEquals(original.source, stored.source)
        assertEquals(original.name, stored.title)
        assertEquals(original.singer, stored.artist)
        assertEquals(original.albumName, stored.album)
        assertSame(original.raw, stored.raw)

        // 收藏与下载均从 track.raw 读取 OnlineSong，必须仍使用原平台 UID。
        val consumerSong = requireNotNull(OnlineSong.from(stored.raw))
        assertEquals(original.uid, consumerSong.uid)
    }

    @Test
    fun cachedResolutionReplacesQualityAndSourceTogether() {
        val original = onlineSong("wy", "original", "Original", null)
        TrackRegistry.register(UiTrack.fromOnline(original))
        val slot = slot(original.uid)
        val period = slot.startPeriod()
        slot.publish(period, TrackRegistry.Resolution("320k", "lx:script:old"))
        val cachedKey = audioResourceKey(original.uid, "flac", "kw_123", "fixture:flac:file")
        slot.publish(period, TrackRegistry.Resolution("flac", audioResourceId(cachedKey)))
        assertEquals(TrackRegistry.Resolution("flac", "fixture:flac:file"), slot.resolution)
        assertOriginalIdentity(original)
    }

    @Test
    fun legacyCacheDoesNotInheritPreviousResolver() {
        val slot = slot("kw_1")
        val period = slot.startPeriod()
        slot.publish(period, TrackRegistry.Resolution("320k", "lx:script:old"))
        slot.publish(period, TrackRegistry.Resolution("128k", audioResourceId(audioCacheKey("kw_1", "128k"))))
        assertEquals(TrackRegistry.Resolution("128k", null), slot.resolution)
    }

    @Test
    fun retryAndClearRemoveResolutionWithoutReplacingTrack() {
        val original = onlineSong("wy", "original", "Original", null)
        TrackRegistry.register(UiTrack.fromOnline(original))
        val key = key(original.uid, 1)
        val slot = TrackRegistry.registerSlot(key)
        val period = slot.startPeriod()
        slot.publish(period, TrackRegistry.Resolution("320k", "lx:script:old"))
        assertTrue(slot.reselect(checkNotNull(slot.resolution)))
        assertNull(slot.resolution)
        assertOriginalIdentity(original)
        slot.publish(slot.startPeriod(), TrackRegistry.Resolution("flac", "lx:script:new"))
        TrackRegistry.clear()
        assertNull(TrackRegistry.slot(key))
        assertNull(TrackRegistry.get(original.uid))
    }

    @Test
    fun lateResolutionFromRetiredOccurrenceCannotChangeTheLiveDuplicate() {
        val track = UiTrack.fromOnline(onlineSong("wy", "original", "Original", null))
        val uid = track.uid
        TrackRegistry.register(track)
        val key = key(uid, 1)
        val retired = TrackRegistry.registerSlot(key)
        val live = slot(uid, 2)
        val retiredPeriod = retired.startPeriod()
        retired.publish(retiredPeriod, TrackRegistry.Resolution("320k", "lx:script:old"))
        live.publish(live.startPeriod(), TrackRegistry.Resolution("flac", "lx:script:new"))

        TrackRegistry.forgetSlots(setOf(key))
        assertSame(track, TrackRegistry.get(uid))
        assertNull(TrackRegistry.slot(key))

        val changes = mutableListOf<String>()
        val listener: (String) -> Unit = { changes.add(it) }
        TrackRegistry.onResolved(listener)
        try {
            assertThrows(InterruptedIOException::class.java) {
                retired.publish(retiredPeriod, TrackRegistry.Resolution("128k", "lx:script:late"))
            }
            assertFalse(retired.reselect(checkNotNull(retired.resolution)))
            assertEquals(emptyList<String>(), changes)
            assertEquals("lx:script:new", live.resolution?.resourceId)
        } finally {
            TrackRegistry.removeResolvedListener(listener)
        }
    }

    @Test
    fun resolvingAndClearingNextOccurrenceDoesNotChangeTheCurrentResource() {
        val uid = "kw_reload"
        val current = slot(uid)
        val next = slot(uid, 2)
        val playing = TrackRegistry.Resolution("320k", "lx:fixture:playing", fromCompleteCache = true)
        current.publish(current.startPeriod(), playing)
        val nextPeriod = next.startPeriod()
        next.publish(nextPeriod, TrackRegistry.Resolution("flac", "lx:fixture:next", fromCompleteCache = true))
        val changes = mutableListOf<TrackRegistry.Resolution?>()
        val listener: (String) -> Unit = { if (it == uid) changes += next.resolution }
        TrackRegistry.onResolved(listener)
        try {
            assertSame(playing, current.resolution)
            next.publish(nextPeriod, null)
            next.publish(nextPeriod, null)
            assertEquals(listOf<TrackRegistry.Resolution?>(null), changes)
            assertSame(playing, current.resolution)
            next.publish(nextPeriod, TrackRegistry.Resolution("128k", "lx:fixture:new"))
            assertEquals(2, changes.size)
            assertEquals(false, changes.last()?.fromCompleteCache)
        } finally {
            TrackRegistry.removeResolvedListener(listener)
        }
    }

    @Test
    fun lateSelectionInTheSameSlotCannotOverwriteTheNewPeriod() {
        val slot = slot("kw_fixture")
        val old = slot.startPeriod()
        val replacement = slot.startPeriod()
        val current = TrackRegistry.Resolution("flac", "lx:fixture:new")
        slot.publish(replacement, current)

        assertThrows(InterruptedIOException::class.java) {
            slot.publish(old, TrackRegistry.Resolution("128k", "lx:fixture:late"))
        }
        assertThrows(InterruptedIOException::class.java) { slot.requirePeriod(old) }
        assertSame(current, slot.resolution)
    }

    @Test
    fun queuedRecoveryCanOnlyBeUsedByTheNewPeriodAndSurvivesThatPeriodsRetries() {
        val slot = slot("kw_fixture")
        val old = slot.startPeriod()
        val precreated = TrackRegistry.createPeriodId()
        val retry = TrackRegistry.NextSource.Retry(setOf("lx:fixture:failed"), emptySet())

        val failed = TrackRegistry.Resolution("320k", "lx:fixture:failed")
        slot.publish(old, failed)
        val current = failed.copy()
        slot.publish(old, current)
        assertFalse(slot.reselect(failed, retry))
        assertSame(current, slot.resolution)
        assertTrue(slot.reselect(current, retry))
        assertThrows(InterruptedIOException::class.java) { slot.beginPeriod(old) }
        assertThrows(InterruptedIOException::class.java) { slot.beginPeriod(precreated) }
        val next = TrackRegistry.createPeriodId()
        assertSame(retry, slot.beginPeriod(next))
        assertSame(retry, slot.beginPeriod(next))

        val later = TrackRegistry.createPeriodId()
        assertNull(slot.beginPeriod(later))
        assertThrows(InterruptedIOException::class.java) { slot.publish(next, null) }
    }

    private fun TrackRegistry.Slot.startPeriod(): Long = TrackRegistry.createPeriodId().also { beginPeriod(it) }

    private fun key(uid: String, occurrence: Int) = PlaybackSlotKey(uid, "melora://song/$uid?play=$occurrence")

    private fun slot(uid: String, occurrence: Int = 1) = TrackRegistry.registerSlot(key(uid, occurrence))

    private fun assertOriginalIdentity(original: OnlineSong) {
        val stored = requireNotNull(TrackRegistry.get(original.uid))
        assertEquals(original.uid, stored.uid)
        assertEquals(original.source, stored.source)
        assertEquals(original.name, stored.title)
        assertEquals(original.singer, stored.artist)
        assertEquals(original.albumName, stored.album)
        assertSame(original.raw, stored.raw)
        assertEquals(original.uid, requireNotNull(OnlineSong.from(stored.raw)).uid)
    }

    private fun onlineSong(source: String, songmid: String, name: String, img: String?): OnlineSong =
        OnlineSong(
            JSONObject()
                .put("source", source)
                .put("songmid", songmid)
                .put("name", name)
                .put("singer", "Singer")
                .put("albumName", "Album")
                .put("img", img),
        )
}
