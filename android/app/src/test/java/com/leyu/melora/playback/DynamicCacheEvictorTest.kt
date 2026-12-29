package com.leyu.melora.playback

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicCacheEvictorTest {
    @Test
    fun failedClearRetainsActualByteAccountingAndStillClearsOtherResources() {
        val evictor = DynamicCacheEvictor { Long.MAX_VALUE }
        val cache = fakeCache(evictor, linkedMapOf("locked" to 100L, "normal" to 200L), "locked")
        evictor.attach(cache)
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { evictor.clearAll(cache) }
        assertEquals(setOf("locked"), cache.keys)
        assertEquals(100L, evictor.trackedBytes())
        assertEquals(100L, evictor.trackedBytes("locked"))
    }

    @Test
    fun coldCleanupDoesNotDependOnAsynchronousAttach() {
        val evictor = DynamicCacheEvictor { Long.MAX_VALUE }
        val cache = fakeCache(evictor, linkedMapOf("normal" to 200L), "unused")
        // 尚未attach，不得把清理静默当成no-op。
        evictor.clearAll(cache)
        assertEquals(emptySet<String>(), cache.keys)
        assertEquals(0L, evictor.trackedBytes())
    }

    @Test
    fun failedAutomaticTrimDoesNotHideBytesOrLoopForever() {
        val evictor = DynamicCacheEvictor { 64L * 1024 * 1024 }
        val cache = fakeCache(evictor, linkedMapOf("locked" to 100L * 1024 * 1024), "locked")
        evictor.attach(cache)
        assertEquals(100L * 1024 * 1024, evictor.trackedBytes())
    }

    @Test
    fun attachEvictsOldestResourceNotFirstEnumeratedKey() {
        val evictor = DynamicCacheEvictor { 64L * 1024 * 1024 }
        val cache = fakeCache(evictor, linkedMapOf("recent" to 40L * 1024 * 1024,
            "old" to 40L * 1024 * 1024), "unused", mapOf("recent" to 20L, "old" to 10L))
        evictor.attach(cache)
        assertEquals(setOf("recent"), cache.keys)
    }

    @Test
    fun loweringLimitPreservesTheMostRecentlyTouchedResource() {
        var limit = Long.MAX_VALUE
        val evictor = DynamicCacheEvictor { limit }
        val timestamps = mutableMapOf("first" to 10L, "second" to 20L)
        val cache = fakeCache(evictor, linkedMapOf("first" to 40L * 1024 * 1024,
            "second" to 40L * 1024 * 1024), "unused", timestamps)
        evictor.attach(cache)
        val old = cache.getCachedSpans("first").first()
        timestamps["first"] = 30L
        evictor.onSpanTouched(cache, old, cache.getCachedSpans("first").first())
        limit = 64L * 1024 * 1024
        evictor.trimNow(cache)
        assertEquals(setOf("first"), cache.keys)
    }

    @Test
    fun unlimitedKeepsEveryResourceAndZeroDisablesAudioDiskWrites() {
        val mib = 1024L * 1024
        var limit = Long.MAX_VALUE
        val evictor = DynamicCacheEvictor { limit }
        val cache = fakeCache(evictor, linkedMapOf("old" to 100 * mib, "recent" to 4 * mib), "unused")
        evictor.attach(cache)
        assertEquals(setOf("old", "recent"), cache.keys)
        assertEquals(104 * mib, evictor.trackedBytes())

        limit = 8 * mib
        evictor.trimNow(cache)
        assertEquals(setOf("recent"), cache.keys)
        assertEquals(4 * mib, evictor.trackedBytes())

        limit = 0L
        evictor.trimNow(cache)
        assertEquals(emptySet<String>(), cache.keys)
        assertFalse(evictor.canWrite())
    }

    @Test
    fun shrinkingLimitSkipsPlaybackAndDownloadUntilBothRelease() {
        var playing: String? = "playing"
        var limit = Long.MAX_VALUE
        val evictor = DynamicCacheEvictor(isPlaying = { it == playing }) { limit }
        val cache = fakeCache(evictor, linkedMapOf("playing" to 100L, "download" to 200L, "idle" to 80L), "unused")
        evictor.attach(cache)
        evictor.retain("download")
        evictor.retain("download")

        limit = 100L
        evictor.trimNow(cache)
        assertEquals(setOf("playing", "download"), cache.keys)
        assertFalse(evictor.canWrite())
        assertFalse(evictor.release("download"))
        evictor.trimNow(cache)
        assertEquals(setOf("playing", "download"), cache.keys)
        assertTrue(evictor.release("download"))
        evictor.trimNow(cache)
        assertEquals(setOf("playing"), cache.keys)
        assertFalse(evictor.canWrite())

        playing = null
        evictor.trimNow(cache)
        assertTrue(evictor.canWrite())
        limit = 0
        evictor.trimNow(cache)
        assertEquals(emptySet<String>(), cache.keys)
    }

    @Test
    fun upgradeRetainsItsFallbackAcrossFillAndReopenButNotAfterPlayback() {
        var fallback: String? = null
        var limit = Long.MAX_VALUE
        val evictor = DynamicCacheEvictor(isPlaybackFallback = { it == fallback }) { limit }
        val cache = fakeCache(evictor, linkedMapOf("low" to 80L, "idle" to 100L), "unused")
        evictor.attach(cache)
        evictor.retain("high", "low")
        evictor.retain("high", "low")
        limit = 80L
        evictor.trimNow(cache)
        assertEquals(setOf("low"), cache.keys)
        assertFalse(evictor.release("high", "low"))
        evictor.clearAll(cache)
        assertEquals(setOf("low"), cache.keys)
        fallback = "low"
        assertTrue(evictor.release("high", "low"))
        evictor.clearAll(cache)
        assertEquals(setOf("low"), cache.keys)
        fallback = null
        evictor.clearAll(cache)
        assertTrue(cache.keys.isEmpty())
        assertTrue(evictor.canWrite())
    }

    @Test
    fun qualityUpgradeReclaimsOnlyTheUnoccupiedLowerQualityCopy() {
        var playing: String? = null
        val evictor = DynamicCacheEvictor(isPlaying = { it == playing }) { Long.MAX_VALUE }
        val sizes = linkedMapOf("unrelated" to 20L)
        val cache = fakeCache(evictor, sizes, "unused")
        val index = AudioCacheIndex(cache)
        val song = OnlineSong(JSONObject().put("source", "kw").put("songmid", "upgrade-fixture").put("name", "Fixture")
            .put("singer", "Fixture Artist").put("albumName", "Fixture Album").put("interval", "03:30"))
        fun cacheResource(quality: String, bytes: Long): String {
            val id = "lx:eviction-fixture:$quality"
            val resource = index.register(song.uid, quality,
                SourceResolver.Resolved("https://fixture.invalid/$quality", quality, song, false, id))
            sizes[resource.key] = bytes
            index.recordObservedQuality(id, quality)
            return resource.key
        }
        val lowerKey = cacheResource("128k", 100L)
        val betterKey = cacheResource("flac", 199L)
        fun setLength(key: String, bytes: Long) {
            cache.applyContentMetadataMutations(key, ContentMetadataMutations().apply {
                ContentMetadataMutations.setContentLength(this, bytes)
            })
        }
        setLength(lowerKey, 100L)
        setLength(betterKey, 200L)
        evictor.attach(cache)
        evictor.retain(betterKey, lowerKey)

        assertFalse(evictor.discardSuperseded(cache, lowerKey, betterKey))
        assertEquals(319L, evictor.trackedBytes())
        setLength(betterKey, 199L)

        playing = lowerKey
        assertFalse(evictor.discardSuperseded(cache, lowerKey, betterKey))
        playing = null
        evictor.retain(lowerKey)
        assertFalse(evictor.discardSuperseded(cache, lowerKey, betterKey))
        assertFalse(cache.getContentMetadata(lowerKey).pendingAudioDiscard)
        assertEquals(100L, evictor.trackedBytes(lowerKey))
        evictor.release(lowerKey)

        assertTrue(evictor.discardSuperseded(cache, lowerKey, betterKey))
        evictor.release(betterKey, lowerKey)
        assertFalse(cache.isCached(lowerKey, 0L, 100L))
        assertTrue(cache.isCached(betterKey, 0L, 199L))
        assertEquals(219L, evictor.trackedBytes())
    }

    @Test
    fun initializationWaitsForAllTimestampsBeforeEvicting() {
        val evictor = DynamicCacheEvictor { 64L * 1024 * 1024 }
        val cache = fakeCache(evictor, linkedMapOf("recent" to 40L * 1024 * 1024,
            "old" to 40L * 1024 * 1024), "unused", mapOf("recent" to 20L, "old" to 10L))
        // SimpleCache按文件枚举顺序回放onSpanAdded，不代表真实最近使用顺序。
        cache.keys.toList().forEach { key -> evictor.onSpanAdded(cache, cache.getCachedSpans(key).first()) }
        evictor.onCacheInitialized()
        assertEquals(setOf("recent"), cache.keys)
    }

    private fun fakeCache(evictor: DynamicCacheEvictor, sizes: LinkedHashMap<String, Long>, locked: String, timestamps: Map<String, Long> = emptyMap()): Cache {
        val type = Cache::class.java
        val metadata = mutableMapOf<String, DefaultContentMetadata>()
        fun span(key: String) = androidx.media3.datasource.cache.CacheSpan(key, 0, sizes.getValue(key), timestamps[key] ?: 1, java.io.File("$key.cache"))
        return java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "getKeys" -> sizes.keys + metadata.keys
                "getContentMetadata" -> metadata[args!![0] as String] ?: DefaultContentMetadata.EMPTY
                "applyContentMetadataMutations" -> {
                    val key = args!![0] as String
                    metadata[key] = (metadata[key] ?: DefaultContentMetadata.EMPTY)
                        .copyWithMutationsApplied(args[1] as ContentMetadataMutations)
                    null
                }
                "isCached" -> {
                    val (key, position, length) = args!!
                    (position as Long) + (length as Long) <= (sizes[key as String] ?: 0L)
                }
                "getCachedSpans" -> java.util.TreeSet<androidx.media3.datasource.cache.CacheSpan>().apply {
                    val key = args!![0] as String
                    if (key in sizes) add(span(key))
                }
                "removeResource" -> {
                    val key = args!![0] as String
                    if (key == locked) throw java.io.IOException("locked")
                    sizes[key]?.let { evictor.onSpanRemoved(proxy as Cache, span(key)) }
                    sizes.remove(key)
                    metadata.remove(key)
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args!![0]
                "toString" -> "FixtureCache"
                else -> error("unexpected cache call: ${method.name}")
            }
        } as Cache
    }

    @Test
    fun multipleSpansOfOneResourceAreAccumulatedAndRemovedIndividually() {
        val evictor = DynamicCacheEvictor { Long.MAX_VALUE }

        evictor.recordAdded("song", 100)
        evictor.recordAdded("song", 250)
        evictor.recordAdded("other", 50)
        assertEquals(350, evictor.trackedBytes("song"))
        assertEquals(400, evictor.trackedBytes())

        evictor.recordRemoved("song", 100)
        assertEquals(250, evictor.trackedBytes("song"))
        assertEquals(300, evictor.trackedBytes())

        evictor.recordRemoved("song", 999)
        assertEquals(0, evictor.trackedBytes("song"))
        assertEquals(50, evictor.trackedBytes())
    }
}
