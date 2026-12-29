package com.leyu.melora.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AudioCacheIndexTest {
    @Before
    fun clearResolverBeforeTest() {
        SourceResolver.clearCache()
    }

    @After
    fun clearResolverAfterTest() {
        SourceResolver.clearCache()
    }

    @Test
    fun playbackUsesBestMeasuredCopyWithoutChangingTheDownloadTier() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val track = song("kw", "first")
        fun best(preferred: String, excluded: Set<String> = emptySet()) =
            index.find(track, preferred, online = true, excludedResources = excluded, match = AudioCacheIndex.Match.Playback)
        val low = registerComplete(index, cache, track, "128k", "low")
        val advertised = index.register(track.uid, "flac24bit", resolved(track, "flac24bit", "promise"))
        cache.complete(advertised.key, 100L, 0L to 100L)
        assertSameResource(low, best("flac24bit"))
        val high = registerComplete(index, cache, track, "flac24bit", "high")
        assertSameResource(high, best("flac"))
        assertSameResource(high, best("128k"))
        assertSameResource(high, best("flac24bit"))
        assertSameResource(low, best("flac", setOf("high")))
        assertSameResource(low, index.find(track, "128k", online = true))
        assertNull(index.find(track, "flac", online = true))
        val master = index.register(track.uid, "master", resolved(track, "master", "record").copy(sourceQuality = "master"))
        cache.complete(master.key, 100L, 0L to 100L)
        index.recordObservedQuality("record", "flac24bit")
        assertSameResource(master, best("master"))
        assertSameResource(high, best("flac24bit"))
        assertFalse(cache.cache.isVerifiedUpgrade(high.key, master.key))
        assertFalse(cache.cache.isVerifiedUpgrade(low.key, advertised.key))
        assertTrue(cache.cache.isVerifiedUpgrade(low.key, high.key))
        SourceResolver.rejectResource("high")
        assertFalse(cache.cache.isVerifiedUpgrade(low.key, high.key))
        val other = registerComplete(index, cache, song("kw", "second"), "flac", "other")
        assertFalse(cache.cache.isVerifiedUpgrade(low.key, other.key))
    }

    @Test
    fun upgradeFailureExpiresAtSixHoursAndCannotSurviveClockRollbackOrPreferenceChanges() {
        val request = PlaybackQualityRequest("flac24bit", true, 7L)
        val now = 100_000_000L
        val expiry = now + 6 * 60 * 60_000L
        val metadata = DefaultContentMetadata.EMPTY.copyWithMutationsApplied(request.failureMetadata(now))
        assertTrue(request.recentlyFailed(metadata, now))
        assertTrue(request.recentlyFailed(metadata, expiry - 1))
        assertFalse(request.recentlyFailed(metadata, expiry))
        assertFalse(request.recentlyFailed(metadata, now - 1))
        assertFalse(request.copy(preferred = "flac").recentlyFailed(metadata, now))
        assertFalse(request.copy(allowSwitch = false).recentlyFailed(metadata, now))
        assertFalse(PlaybackQualityRequest("flac24bit", true, 8L).recentlyFailed(metadata, now))
    }

    @Test
    fun upgradeTimeoutBacksOffBrieflyAndConfirmedDowngradeReplacesIt() {
        val request = PlaybackQualityRequest("flac24bit", true, 7L)
        val now = 100_000_000L
        val confirmed = DefaultContentMetadata.EMPTY.copyWithMutationsApplied(request.failureMetadata(now))
        val legacy = confirmed.copyWithMutationsApplied(ContentMetadataMutations()
            .remove(ContentMetadata.KEY_CUSTOM_PREFIX + "melora.upgrade_backoff"))
        assertFalse(request.recentlyFailed(legacy, now + 45_000L))
        val timeout = confirmed.copyWithMutationsApplied(request.failureMetadata(now, timedOut = true))
        assertTrue(request.recentlyFailed(timeout, now + 44_999L))
        assertFalse(request.recentlyFailed(timeout, now + 45_000L))
        assertFalse(request.recentlyFailed(timeout, now - 1L))
        assertFalse(request.copy(allowSwitch = false).recentlyFailed(timeout, now))
        val downgraded = timeout.copyWithMutationsApplied(request.failureMetadata(now))
        assertTrue(request.recentlyFailed(downgraded, now + 45_000L))
        assertFalse(request.recentlyFailed(downgraded, now + 6 * 60 * 60_000L))
    }

    @Test
    fun failedDownloadFallbackUsesOnlyCompleteVerifiedResourcesOfTheSameTrack() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val track = song("wy", "original")
        fun fallback(excluded: Set<String> = emptySet()) =
            index.find(track, "flac24bit", online = true, excludedResources = excluded, match = AudioCacheIndex.Match.VerifiedFallback)
        registerComplete(index, cache, song("kw", "another"), "flac24bit")
        val promised = index.register(track.uid, "flac24bit", resolved(track, "flac24bit", "unverified"))
        cache.complete(promised.key, 100L, 0L to 100L)
        val partial = index.register(track.uid, "flac24bit", resolved(track, "flac24bit", "partial"))
        cache.complete(partial.key, 100L, 0L to 99L)
        index.recordObservedQuality("partial", "flac24bit")
        assertNull(fallback())
        val mp3 = registerComplete(index, cache, track, "320k", "mp3")
        val flac = registerComplete(index, cache, track, "flac", "flac")
        assertSameResource(flac, fallback())
        assertSameResource(mp3, fallback(setOf("flac")))
        SourceResolver.rejectResource("mp3")
        assertNull(fallback(setOf("flac")))
    }

    @Test
    fun registrationIndexesResolvedSongAndCrossPlatformFindReusesOnlyThePhysicalResource() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val requested = song(source = "kw", id = "requested", name = "Wrong requested title")
        val resolvedSong = song(source = "kg", id = "resolved")
        val thirdPlatformCopy = song(source = "wy", id = "third-platform")
        val resolved = resolved(resolvedSong, quality = "320k", resourceId = "lx:fixture:one")

        val resource = index.register(requested.uid, "320k", resolved)
        cache.complete(resource.key, 100L, 0L to 100L)
        index.recordObservedQuality(resolved.resourceId, "320k")
        val keysBeforeLookup = cache.keys()
        val bytesBeforeLookup = cache.cacheSpace()
        val spansBeforeLookup = cache.spanCount()

        assertEquals(resolved.url, resource.sourceUrl)
        assertEquals("320k", resource.actualQuality)
        assertSameResource(resource, index.find(requested, "320k", online = true))
        assertSameResource(resource, index.find(resolvedSong, "320k", online = true))
        assertSameResource(resource, index.find(thirdPlatformCopy, "320k", online = false))
        assertNull(index.find(song("tx", "wrong", name = requested.name), "320k", online = true))

        // 跨 UID 命中只返回原 key，不复制 span，也不为请求曲目创建新 alias。
        assertEquals(keysBeforeLookup, cache.keys())
        assertEquals(bytesBeforeLookup, cache.cacheSpace())
        assertEquals(spansBeforeLookup, cache.spanCount())
        assertEquals(1, cache.physicalKeyCount())
    }

    @Test
    fun titleLookupRejectsAnOutdatedBadgeSnapshotEvenWhenQualityAndUidMatch() = runBlocking {
        val cache = CacheFixture()
        val writer = AudioCacheIndex(cache.cache)
        val track = song("kw", "target")
        val file = registerComplete(writer, cache, track)
        val badges = CachedSongIndex(this)
        badges.load(cache.cache).join()
        assertEquals(track.name, badges.nameOf(file.key, cache.cache.getContentMetadata(file.key)))
        // 列表还没收到合并通知，物理键与音质不变，但录音已更新。
        val renamed = song("kw", "target", name = "Updated")
        writer.register(track.uid, "320k", resolved(renamed), current = file)
        assertNull(badges.nameOf(file.key, cache.cache.getContentMetadata(file.key)))
        val reopened = AudioCacheIndex(cache.cache, badges)
        assertNull(reopened.find(song("kg", "alias"), "320k", online = true))
        assertSameResource(file, reopened.find(song("kg", "alias", name = renamed.name), "320k", online = true))
    }

    @Test
    fun reopeningAndPlayingAnExactHitSkipsUnrelatedRecordingMetadata() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val track = song("kw", "target")
        val file = registerComplete(index, cache, track)
        val unrelated = registerComplete(index, cache, song("kg", "other", name = "Other Song"))
        cache.metadataReads.clear()
        val reopened = AudioCacheIndex(cache.cache)
        assertTrue(reopened.hasCandidate(track))
        assertSameResource(file, reopened.find(track, "320k", online = true, match = AudioCacheIndex.Match.Playback))
        assertFalse(unrelated.key in cache.metadataReads)
        // 在首次跨来源查找前发生的淘汰也要生效。
        cache.evict(unrelated.key)
        reopened.changed(unrelated.key)
        assertFalse(reopened.hasCandidate(song("tx", "other-copy", name = "Other Song")))
        assertSameResource(file, reopened.find(song("tx", "target-copy"), "320k", online = true))
    }

    @Test
    fun hotQueriesRegistrationAndQualityUpdatesOnlyReadTheChangedKeys() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val original = song("kw", "original")
        val old = registerComplete(index, cache, original)
        val target = song("kg", "target", name = "New Song")
        val copy = song("tx", "copy", name = "new-song")
        assertFalse(index.hasCandidate(target))
        cache.metadataReads.clear()
        val new = registerComplete(index, cache, copy)
        // 多个分片回调合并到同一物理键。预解析不做分片检查。
        repeat(10) { index.changed(new.key) }
        assertTrue(index.hasCandidate(target))
        assertTrue(cache.spanChecks.isEmpty())
        assertSameResource(new, index.find(target, "320k", online = true))
        assertFalse(old.key in cache.metadataReads)
        assertEquals(1, cache.keyScans)
        cache.evict(new.key)
        index.changed(new.key)
        assertFalse(index.hasCandidate(target))
        assertFalse(index.hasCandidate(copy))
        index.recordObservedQuality(resourceId(new), "128k")
        assertFalse(new.key in cache.keys())
        assertSameResource(old, index.find(original, "320k", online = true))
        assertEquals(1, cache.keyScans)
    }

    @Test
    fun refreshedRecordingChangesTitleWithoutReusingStaleMetadataOrCompleteness() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val original = song("kg", "cached")
        val first = registerComplete(index, cache, original)
        val other = song("kw", "alias")
        assertTrue(index.hasCandidate(other))
        val renamed = song("kg", "cached", name = "New Song")
        index.register(original.uid, "320k", resolved(renamed), current = first)
        assertFalse(index.hasCandidate(other))
        assertNull(index.find(other, "320k", online = true))
        val target = song("kw", "alias", name = renamed.name)
        assertTrue(index.hasCandidate(target))
        assertSameResource(first, index.find(target, "320k", online = true))
        cache.complete(first.key, 100L, 0L to 50L)
        assertNull(index.find(target, "320k", online = true))
        cache.addSpan(first.key, 50L, 50L)
        assertSameResource(first, index.find(target, "320k", online = true))
        // 即使收到同名同 UID 的元数据修正，也不能保留旧的歌手判断。
        index.register(original.uid, "320k", resolved(song("kg", "cached", name = renamed.name, singer = "Other")),
            current = first)
        assertNull(index.find(target, "320k", online = true))
        assertEquals(1, cache.keyScans)
    }

    @Test
    fun crossUidRequiresSameTierOnlineOrOfflineButOriginalUidKeepsOfflineFallback() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val cachedSong = song(source = "kg", id = "cached", interval = "03:30")
        val requestedCopy = song(source = "kw", id = "requested", interval = "03:31")
        val resource = registerComplete(index, cache, cachedSong, quality = "128k")

        assertSameResource(resource, index.find(cachedSong, "320k", online = false))
        assertNull(index.find(cachedSong, "320k", online = true))
        assertNull(index.find(requestedCopy, "320k", online = false))
        assertNull(index.find(requestedCopy, "320k", online = true))

        // 新的播放策略不放宽跨 UID 匹配。已有同曲异源的实测目标档时也无需联网升级。
        assertNull(index.find(requestedCopy, "320k", online = true, match = AudioCacheIndex.Match.Playback))
        val better = registerComplete(index, cache, requestedCopy, "320k")
        assertSameResource(better, index.find(cachedSong, "320k", online = true, match = AudioCacheIndex.Match.Playback))

        // 同一音质 tier 可以跨 UID 共享，无论当前是否联网。
        val highQualityCache = CacheFixture()
        val highQualityIndex = AudioCacheIndex(highQualityCache.cache)
        val highQualitySong = song(source = "kg", id = "high-quality")
        val highQuality = registerComplete(highQualityIndex, highQualityCache, highQualitySong, quality = "flac24bit")
        assertSameResource(highQuality, highQualityIndex.find(requestedCopy, "hires", online = false))
        assertNull(highQualityIndex.find(requestedCopy, "master", online = true))
        assertNull(highQualityIndex.find(highQualitySong, "master", online = true))
        assertSameResource(highQuality, highQualityIndex.find(highQualitySong, "master", online = false))
    }

    @Test
    fun masterOriginSurvivesMeasuredHiResAndCacheReopenButCannotOverrideMeasuredLossyAudio() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val track = song("wy", "original")
        val copy = song("kg", "matching")
        val candidate = resolved(track, "master").copy(sourceQuality = "master")
        val stored = index.register(track.uid, "master", candidate)
        cache.complete(stored.key, 100L, 0L to 100L)
        index.recordObservedQuality(candidate.resourceId, "flac24bit")
        SourceResolver.clearCache()

        val reopened = AudioCacheIndex(cache.cache)
        for (song in listOf(track, copy)) {
            val hit = reopened.find(song, "master", online = true)
            assertSameResource(stored, hit)
            assertEquals("flac24bit", hit?.actualQuality)
            assertEquals("master", hit?.sourceQuality)
        }
        // 用普通 HR 偏好再次取得同一物理文件，不应丢失它已有的来源证据。
        assertSameResource(stored, reopened.register(track.uid, "flac24bit", candidate.copy(quality = "flac24bit", sourceQuality = null)))
        assertSameResource(stored, reopened.find(track, "master", online = true))
        SourceResolver.confirmQuality(candidate.resourceId, "320k")
        assertNull(reopened.find(track, "master", online = true))
        assertNull(reopened.find(track, "320k", online = true)?.sourceQuality)
    }

    @Test
    fun crossUidRejectsUnknownArtistsWrongArtistsVersionsDurationAndAudiobooks() {
        val target = song(source = "kw", id = "target", interval = "03:30")
        val invalidCandidates = listOf(
            song(source = "kg", id = "unknown-artist", singer = "", interval = "03:30"),
            song(source = "kg", id = "wrong-artist", singer = "Another Artist", interval = "03:30"),
            song(source = "kg", id = "wrong-version", name = "Northern Lights (Live)", interval = "03:30"),
            song(source = "kg", id = "live-album", album = "Live Tour", interval = "03:30"),
            song(source = "kg", id = "radio-edit-album", album = "Blue Hour (Radio Edit)"),
            song(source = "kg", id = "demo-album", album = "Blue Hour (Demo)"),
            song(source = "kg", id = "alternate-take-album", album = "Blue Hour (Alternate Take)"),
            song(source = "kg", id = "unknown-placeholder", singer = "未知歌手", interval = "03:30"),
            song(source = "kg", id = "unknown-duration-same-album", interval = "00:00"),
            // alternativeScore 本身容忍略大的差值；索引跨 UID 规则收紧到双方已知时长最多相差 2 秒。
            song(source = "kg", id = "duration-3s", interval = "03:33"),
            song(source = "kg", id = "book", interval = "03:30", isBookChapter = true),
            song(source = "kg", id = "insufficient-evidence", album = "", interval = "00:00"),
        )

        invalidCandidates.forEach { candidate ->
            val cache = CacheFixture()
            val index = AudioCacheIndex(cache.cache)
            registerComplete(index, cache, candidate)
            assertNull("unexpected cross-source match for ${candidate.songmid}", index.find(target, "320k", online = false))
        }
    }

    @Test
    fun explicitExclusionAndSourceResolverRejectionHideAResource() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val target = song(source = "kw", id = "target")
        val cachedSong = song(source = "kg", id = "cached")
        val resource = registerComplete(index, cache, cachedSong)

        assertSameResource(resource, index.find(target, "320k", online = true))
        assertNull(index.find(target, "320k", online = true, excludedResources = setOf(resourceId(resource))))

        SourceResolver.rejectResource(resourceId(resource))
        assertNull(index.find(target, "320k", online = false))
        assertNull(index.find(target, "320k", online = true))
        assertNull(index.find(song("tx", "next-consumer"), "320k", online = true))
        // 别的消费者已判失败，原 UID 的偏好别名和无别名的离线降档均不能绕过。
        assertNull(index.find(cachedSong, "320k", online = true))
        assertNull(index.find(cachedSong, "flac", online = false))
        assertSameResource(resource, index.register(cachedSong.uid, "flac", resolved(cachedSong)))
        assertNull(index.find(cachedSong, "flac", online = false))
        SourceResolver.clearCache() // 现有失败冷却是临时状态，不持久封禁一份可能恢复的资源。
        assertSameResource(resource, index.find(song("tx", "next-consumer"), "320k", online = true))
        assertSameResource(resource, index.find(cachedSong, "320k", online = true))
        assertSameResource(resource, index.find(cachedSong, "flac", online = false))
    }

    @Test
    fun partialSpansAndHolesAreNotCompleteAndEvictionOrClearRemovesFindResults() {
        val cache = CacheFixture()
        val registeringIndex = AudioCacheIndex(cache.cache)
        val target = song(source = "kw", id = "target")
        val cachedSong = song(source = "kg", id = "cached")
        val resource = registeringIndex.register(cachedSong.uid, "320k", resolved(cachedSong, quality = "128k"))

        registeringIndex.recordObservedQuality(resourceId(resource), "128k")
        cache.setLength(resource.key, 100L)
        cache.addSpan(resource.key, 0L, 40L)
        cache.addSpan(resource.key, 50L, 50L)

        // 索引重建时，不完整物理资源不可命中；但其音质 metadata 仍需恢复给 SourceResolver。
        val resourceId = resourceId(resource)
        SourceResolver.clearCache()
        val index = AudioCacheIndex(cache.cache)
        assertNull(index.find(cachedSong, "320k", online = false))
        assertEquals("128k", SourceResolver.observedQuality(resourceId))
        assertNull(index.find(target, "128k", online = false))

        cache.addSpan(resource.key, 40L, 10L)
        assertSameResource(resource, index.find(target, "128k", online = false))

        cache.evict(resource.key)
        assertNull(index.find(target, "320k", online = false))

        val second = registerComplete(index, cache, cachedSong.copy(raw = JSONObject(cachedSong.raw.toString()).put("songmid", "cached-2")))
        assertNotNull(index.find(target, "320k", online = false))
        cache.clear()
        assertNull(index.find(target, "320k", online = false))
        assertFalse(second.key in cache.keys())
    }

    @Test
    fun legacyOrDamagedMetadataRemainsUsableByItsUidButCannotIdentifyAnotherSong() {
        val target = song(source = "kw", id = "legacy")
        val crossPlatformCopy = song(source = "kg", id = "same-recording")

        listOf(false, true).forEach { damaged ->
            val cache = CacheFixture()
            val index = AudioCacheIndex(cache.cache)
            val key = audioResourceKey(target.uid, "128k", "legacy-source", if (damaged) "damaged-resource" else "old-resource")
            val mutations = ContentMetadataMutations()
                .set(ContentMetadata.KEY_CUSTOM_PREFIX + "melora.source_url", "https://legacy.test/audio.mp3")
                .set(ContentMetadata.KEY_CUSTOM_PREFIX + "melora.source_identity", "legacy-source")
                .set(ContentMetadata.KEY_CUSTOM_PREFIX + "melora.actual_quality", "128k")
                .set(ContentMetadata.KEY_CUSTOM_PREFIX + "melora.verified_quality", "128k")
            if (damaged) mutations.set(ContentMetadata.KEY_CUSTOM_PREFIX + "melora.recording", "{broken-json")
            cache.apply(key, mutations)
            cache.complete(key, 64L, 0L to 64L)

            assertNotNull("same-UID cached resource should survive damaged=$damaged", index.find(target, "320k", online = false))
            assertNull("missing song identity must not enable cross-UID sharing", index.find(crossPlatformCopy, "128k", online = false))
        }
    }

    @Test
    fun observedQualityIsStoredByResourceIdAndSurvivesIndexRecreation() {
        val cache = CacheFixture()
        val firstIndex = AudioCacheIndex(cache.cache)
        val cachedSong = song(source = "kg", id = "cached")
        val target = song(source = "kw", id = "target")
        val resource = registerComplete(firstIndex, cache, cachedSong, quality = "128k", resourceId = "stable-resource-id")

        assertNull(AudioCacheIndex(cache.cache).find(target, "320k", online = true))
        val keysBeforeQualityWrite = cache.keys()
        val writesBeforeQualityWrite = cache.metadataWriteCount
        firstIndex.recordObservedQuality("stable-resource-id", "320k")
        assertEquals(keysBeforeQualityWrite, cache.keys())
        assertEquals(writesBeforeQualityWrite + 1, cache.metadataWriteCount)

        SourceResolver.clearCache()
        val rebuiltIndex = AudioCacheIndex(cache.cache)
        val found = rebuiltIndex.find(target, "320k", online = true)
        assertSameResource(resource, found)
        assertEquals("320k", found?.actualQuality)
    }

    @Test
    fun sameAlbumAndClosestDurationWinAndRepeatedBatchReadsAreIdempotent() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val target = song(source = "kw", id = "target", interval = "03:30")
        val otherAlbum = song(source = "wy", id = "other-album", album = "Different Album", interval = "03:30")
        val sameAlbumFarther = song(source = "kg", id = "same-album-farther", album = "Blue Hour", interval = "03:32")
        val sameAlbumClosest = song(source = "tx", id = "same-album-closest", album = "Blue Hour", interval = "03:31")
        registerComplete(index, cache, otherAlbum, resourceId = "other-album-resource")
        registerComplete(index, cache, sameAlbumFarther, resourceId = "farther-resource")
        val preferred = registerComplete(index, cache, sameAlbumClosest, resourceId = "closest-resource")

        val keysBeforeReads = cache.keys()
        val metadataWritesBeforeReads = cache.metadataWriteCount
        val batch = List(100) { song("kw", "target-$it") }.map { index.find(it, "320k", online = true) }

        batch.forEach { assertSameResource(preferred, it) }
        assertEquals(keysBeforeReads, cache.keys())
        assertEquals(metadataWritesBeforeReads, cache.metadataWriteCount)
    }

    @Test
    fun equalRankChecksCacheKeysInOrderAndStopsAtTheFirstUsableAlias() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val target = song("kw", "target")
        val stored = song("kg", "first")
        val late = registerComplete(index, cache, song("wy", "last"))
        val first = registerComplete(index, cache, stored)
        cache.complete(first.key, 100, 0L to 25L)
        val mirrored = index.register(song("tx", "alias").uid, "320k", resolved(stored))
        cache.complete(mirrored.key, 100, 0L to 100L)

        assertNull(SourceResolver.observedQuality(resourceId(first)))
        // 第一份虽然有洞，仍提供同一物理资源的实测音质。缺少单独实测标记的旧别名随即可以命中。
        assertSameResource(mirrored, index.find(target, "320k", online = true))
        assertEquals(listOf(first.key, mirrored.key), cache.spanChecks)
        assertFalse(late.key in cache.spanChecks)
    }

    @Test
    fun unverifiedQualityCannotBeSharedAndLiveObservationWinsOverStaleDiskValue() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val original = song("kw", "original")
        val target = song("tx", "target")
        val resource = index.register(original.uid, "flac", resolved(original, "flac", "mislabelled"))
        cache.complete(resource.key, 100, 0L to 100L)
        // 原 UID 按原有规则保留；其它 UID 不可信任“声明无损”。
        assertSameResource(resource, index.find(original, "flac", online = true))
        assertNull(index.find(target, "flac", online = true))
        SourceResolver.confirmQuality("mislabelled", "320k")
        assertNull(index.find(target, "flac", online = true))
        assertEquals("320k", index.find(target, "320k", online = true)?.actualQuality)
        index.recordObservedQuality("mislabelled", "320k")
        SourceResolver.clearCache()
        assertSameResource(resource, index.find(target, "320k", online = true))
        // 异步落盘前的新观察值优先，旧 metadata 不得覆盖它。
        SourceResolver.confirmQuality("mislabelled", "128k")
        assertNull(index.find(original, "320k", online = true))
        assertNull(index.find(target, "320k", online = true))
        assertEquals("128k", index.find(target, "128k", online = true)?.actualQuality)
    }

    @Test
    fun unknownRequestDurationOrAudiobookCannotMatchAndOwnResourceHasPriority() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        registerComplete(index, cache, song("kw", "candidate"))
        assertNull(index.find(song("tx", "unknown", interval = "00:00"), "320k", online = true))
        assertNull(index.find(song("tx", "book", isBookChapter = true), "320k", online = true))
        val target = song("tx", "target")
        val own = registerComplete(index, cache, target)
        assertSameResource(own, index.find(target, "320k", online = true))
        // 同一文件重复注册不增加物理key，也不丢失之前的完整片段。
        assertSameResource(own, index.register(target.uid, "320k", resolved(target)))
        assertSameResource(own, index.find(target, "320k", online = true))
    }

    @Test
    fun differentBooksCannotShareAnOfflineFileEvenWithTheSameRidAndUrl() {
        fun chapter(mid: String, album: String) =
            OnlineSong(song("kw", mid, isBookChapter = true).raw.put("albumId", album))
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val a = chapter("123", "11")
        val alias = chapter("MUSIC_123", "kw:book_album_11")
        val b = chapter("123", "22")
        val first = registerComplete(index, cache, a, resourceId = "shared-link")
        for (online in listOf(true, false)) {
            assertNull(index.find(b, "320k", online))
            assertSameResource(first, index.find(alias, "320k", online))
        }
        val refreshed = index.register(alias.uid, "320k", resolved(alias, resourceId = "shared-link"), current = first)
        assertEquals(first.key, refreshed.key)
        assertEquals(alias.uid, refreshed.sourceIdentity)
        val second = registerComplete(index, cache, b, resourceId = "shared-link")
        assertNotEquals(first.key, second.key)
        assertSameResource(refreshed, index.find(a, "320k", online = false))
        assertSameResource(second, index.find(b, "320k", online = false))
    }

    @Test
    fun completeLegacyChapterWithoutAnAlbumCannotBindToAnyBook() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val legacy = song("kw", "123", isBookChapter = true)
        val source = resolved(legacy)
        // 0.3.3 的物理 key 和录音快照都只有平台章节编号。
        val legacyKey = audioResourceKey(legacy.uid, "320k", legacy.uid, source.resourceId)
        val prefix = ContentMetadata.KEY_CUSTOM_PREFIX + "melora."
        cache.apply(legacyKey, ContentMetadataMutations()
            .set(prefix + "source_url", source.url)
            .set(prefix + "source_identity", legacy.uid)
            .set(prefix + "actual_quality", "320k")
            .set(prefix + "recording", legacy.raw.toString()))
        cache.complete(legacyKey, 100L, 0L to 100L)

        val chapters = listOf("11", "22").map { album ->
            OnlineSong(JSONObject(legacy.raw.toString()).put("albumId", album))
        }
        assertNull(index.find(legacy, "320k", online = false))
        assertNull(index.find(song("kw", "123"), "320k", online = false))
        val scopedKeys = chapters.map { chapter ->
            assertNull(index.find(chapter, "320k", online = false))
            assertNull(index.find(chapter, "320k", online = true))
            val resource = index.register(chapter.uid, "320k", source.copy(song = chapter))
            assertNotEquals(legacyKey, resource.key)
            cache.complete(resource.key, 100L, 0L to 100L)
            resource.key
        }
        assertNotEquals(scopedKeys[0], scopedKeys[1])
        val reopened = AudioCacheIndex(cache.cache)
        assertEquals(scopedKeys, chapters.map { reopened.find(it, "320k", online = false)?.key })
        assertNull(reopened.find(song("kw", "123"), "320k", online = false))
    }

    @Test
    fun chapterWithSameUidAsMusicOnlyReusesItsOwnChapterRecording() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val music = song("kw", "75452057")
        val chapter = song("kw", "75452057", isBookChapter = true)
        registerComplete(index, cache, music, resourceId = "music-url")
        for (online in listOf(true, false)) assertNull(index.find(chapter, "320k", online))
        val own = registerComplete(index, cache, chapter, resourceId = "chapter-url")
        assertSameResource(own, index.find(chapter, "320k", online = false))
    }

    @Test
    fun musicNeverUsesChapterBytesEvenWhenTheLastAliasSharesItsUid() {
        val cache = CacheFixture()
        val index = AudioCacheIndex(cache.cache)
        val music = song("kw", "75452057")
        val chapter = song("kw", "75452057", isBookChapter = true)
        registerComplete(index, cache, chapter, resourceId = "chapter")
        for (online in listOf(true, false)) assertNull(index.find(music, "320k", online))
        val studio = registerComplete(index, cache, music, resourceId = "studio")
        val book = registerComplete(index, cache, chapter, resourceId = "chapter")
        for (online in listOf(true, false)) {
            assertSameResource(studio, index.find(music, "320k", online))
            assertSameResource(book, index.find(chapter, "320k", online))
        }
    }

    @Test
    fun sameScriptUrlNeverReusesAnotherContentTypesPhysicalCacheKey() {
        val music = song("kw", "same-number")
        val chapter = song("kw", "same-number", isBookChapter = true)
        val response = LxScriptPool.ScriptResult("320k", "fixture", "https://audio.example/current.mp3")
        for ((first, second) in listOf(music to chapter, chapter to music)) {
            SourceResolver.clearCache()
            val cache = CacheFixture()
            val index = AudioCacheIndex(cache.cache)
            fun register(track: OnlineSong) = index.register(track.uid, "320k",
                requireNotNull(SourceResolver.scriptResolution(track, response)))
            val old = register(first)
            cache.complete(old.key, 100L, 0L to 100L)
            index.recordObservedQuality(resourceId(old), "320k")

            val added = register(second)
            assertEquals(resourceId(old), resourceId(added))
            assertNotEquals(old.key, added.key)
            assertNull(index.find(second, "320k", online = false))
            assertSameResource(old, index.find(first, "320k", online = false))

            cache.complete(added.key, 200L, 0L to 200L)
            assertSameResource(added, register(second))
            assertSameResource(added, index.find(second, "320k", online = false))
            assertSameResource(old, register(first))
            cache.evict(old.key)
            assertSameResource(added, register(second))
            index.recordObservedQuality(resourceId(added), "192k")
            assertSameResource(added, register(second))
            assertEquals(1, cache.physicalKeyCount())
        }
    }

    @Test
    fun explicitEditAndTakeVersionsShareTheExistingResolverRules() {
        val original = song("kw", "original")
        listOf("Radio Edit", "Demo", "Alternate Take").forEach { version ->
            val candidate = song("kg", "candidate", album = "Blue Hour ($version)")
            assertFalse(SourceResolver.sameRecordingVersion(original, candidate))
            assertNull(SourceResolver.alternativeScore(original, candidate))
            val requested = song("tx", "requested", album = candidate.albumName)
            assertTrue(SourceResolver.sameRecordingVersion(requested, candidate))
            val cache = CacheFixture()
            val index = AudioCacheIndex(cache.cache)
            val resource = registerComplete(index, cache, candidate)
            assertSameResource(resource, index.find(requested, "320k", online = true))
        }
    }

    private fun registerComplete(
        index: AudioCacheIndex,
        cache: CacheFixture,
        cachedSong: OnlineSong,
        quality: String = "320k",
        resourceId: String = "resource-${cachedSong.uid}",
    ): AudioCacheResource {
        val resource = index.register(cachedSong.uid, quality, resolved(cachedSong, quality, resourceId))
        cache.complete(resource.key, 100L, 0L to 100L)
        index.recordObservedQuality(resourceId, quality)
        return resource
    }

    private fun resolved(
        song: OnlineSong,
        quality: String = "320k",
        resourceId: String = "resource-${song.uid}",
    ) = SourceResolver.Resolved(
        url = "https://audio.example/${song.source}/${song.songmid}.mp3",
        quality = quality,
        song = song,
        switched = false,
        resourceId = resourceId,
    )

    private fun song(
        source: String,
        id: String,
        name: String = "Northern Lights",
        singer: String = "Mira",
        album: String = "Blue Hour",
        interval: String = "03:30",
        isBookChapter: Boolean = false,
    ): OnlineSong = OnlineSong(
        JSONObject()
            .put("source", source)
            .put("songmid", id)
            .put("name", name)
            .put("singer", singer)
            .put("albumName", album)
            .put("interval", interval)
            .put("isBookChapter", isBookChapter),
    )

    private fun resourceId(resource: AudioCacheResource): String =
        checkNotNull(audioResourceId(resource.key))

    private fun assertSameResource(expected: AudioCacheResource, actual: AudioCacheResource?) {
        assertNotNull(actual)
        assertEquals(expected.key, actual!!.key)
    }

    /** 真实 Media3 metadata mutation；明确模拟连续片段，缺一个字节也不算完整。 */
    private class CacheFixture {
        private val metadata = linkedMapOf<String, DefaultContentMetadata>()
        private val spans = mutableMapOf<String, MutableList<Pair<Long, Long>>>()
        val spanChecks = mutableListOf<String>()
        val metadataReads = mutableListOf<String>()
        var keyScans = 0
            private set
        var metadataWriteCount = 0
            private set

        val cache: Cache = Proxy.newProxyInstance(Cache::class.java.classLoader, arrayOf(Cache::class.java)) { proxy, method, args ->
            val values = args ?: emptyArray()
            when (method.name) {
                "getKeys" -> keys().also { keyScans++ }
                "getContentMetadata" -> {
                    val key = values[0] as String
                    metadataReads += key
                    metadata[key] ?: DefaultContentMetadata.EMPTY
                }
                "applyContentMetadataMutations" -> {
                    apply(values[0] as String, values[1] as ContentMetadataMutations)
                    null
                }
                "isCached" -> {
                    val key = values[0] as String
                    spanChecks += key
                    var cursor = values[1] as Long
                    val end = cursor + (values[2] as Long)
                    for ((position, length) in spans[key].orEmpty().sortedBy { it.first }) {
                        if (position > cursor) break
                        cursor = maxOf(cursor, position + length)
                    }
                    cursor >= end
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === values[0]
                "toString" -> "AudioCacheIndexFixture"
                else -> error("unexpected Cache call: ${method.name}")
            }
        } as Cache

        fun apply(key: String, mutations: ContentMetadataMutations) {
            metadata[key] = (metadata[key] ?: DefaultContentMetadata.EMPTY).copyWithMutationsApplied(mutations)
            metadataWriteCount++
        }

        fun setLength(key: String, length: Long) {
            apply(key, ContentMetadataMutations().apply { ContentMetadataMutations.setContentLength(this, length) })
        }

        fun complete(key: String, length: Long, vararg ranges: Pair<Long, Long>) {
            setLength(key, length)
            spans[key] = ranges.toMutableList()
        }

        fun addSpan(key: String, position: Long, length: Long) {
            spans.getOrPut(key, ::mutableListOf).add(position to length)
        }

        fun evict(key: String) {
            spans.remove(key)
            metadata.remove(key)
        }

        fun clear() = keys().forEach(::evict)
        fun keys(): Set<String> = metadata.keys.toSet()
        fun physicalKeyCount(): Int = spans.count { (_, value) -> value.isNotEmpty() }
        fun spanCount(): Int = spans.values.sumOf { it.size }
        fun cacheSpace(): Long = spans.values.flatten().sumOf { it.second }
    }
}
