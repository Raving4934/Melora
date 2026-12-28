package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.leyu.melora.playback.local.LOCAL_COVER_CACHE_DIR
import com.leyu.melora.playback.local.Mp3SeekCache
import com.leyu.melora.playback.sdk.SNAPSHOT_DIRECTORY
import com.leyu.melora.releaseAudioCacheFixture
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(DelicateCoilApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CacheBudgetInstrumentedTest {
    @Test fun existingAudioBorrowsUnusedSpaceAndYieldsItAfterPlayback() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "quota-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir() = root
        }
        val previous = SingletonImageLoader.get(base)
        val previousLimit = MeloraSettings.maxCacheMb.value
        val images = BudgetImageCache(root.resolve(CacheManager.IMAGE_DIR))
        val loader = ImageLoader.Builder(base).diskCache(images).build()
        val audio = root.resolve(AudioCacheStore.AUDIO_DIR)
        val db = StandaloneDatabaseProvider(context)
        var observer: Job? = null
        suspend fun awaitUsage(bytes: Long) = withTimeout<Unit>(8000L) {
            CacheBudget.usedBytes.first { it == bytes }
        }
        releaseAudioCacheFixture()
        try {
            SingletonImageLoader.setUnsafe(loader)
            val cache = SimpleCache(audio, DynamicCacheEvictor { Long.MAX_VALUE }, db)
            try {
                cache.checkInitialization()
                val hole = checkNotNull(cache.startReadWriteNonBlocking("current", 0, 4 * CACHE_MIB))
                val file = cache.startFile("current", 0, 4 * CACHE_MIB)
                RandomAccessFile(file, "rw").use { it.setLength(4 * CACHE_MIB) }
                cache.commitFile(file, 4 * CACHE_MIB)
                cache.releaseHoleSpan(hole)
            } finally { cache.release() }

            MeloraSettings.maxCacheMb.value = 4
            AudioCacheStore.protectPlayingResource("current")
            observer = CacheBudget.start(context)
            awaitUsage(4 * CACHE_MIB)
            assertEquals(4 * CACHE_MIB, CacheBudget.audioBytes)
            assertEquals(4 * CACHE_MIB, AudioCacheStore.trackedBytes())

            val editor = checkNotNull(images.openEditor("art"))
            editor.data.toFile().writeBytes(ByteArray(1024))
            editor.commit()
            fun fixture(path: String, bytes: Int = 1024): File {
                val file = root.resolve(path)
                file.parentFile!!.mkdirs()
                file.writeBytes(ByteArray(bytes))
                return file
            }
            fixture("$LOCAL_COVER_CACHE_DIR/art.img")
            fixture("$LOCAL_COVER_CACHE_DIR/thumbs/art.img")
            fixture("lyrics/${"a".repeat(64)}.json")
            fixture("$SNAPSHOT_DIRECTORY/page.json")
            fixture("outside.tmp")
            awaitUsage(4 * CACHE_MIB + 5120)
            assertEquals(4 * CACHE_MIB - 5120, CacheBudget.audioBytes)
            assertEquals(4 * CACHE_MIB + 5120, CacheBudget.usedBytes.value)

            AudioCacheStore.protectPlayingResource(null)
            awaitUsage(5120)
            assertEquals(0L, AudioCacheStore.trackedBytes())
            assertEquals(5120L, CacheBudget.usedBytes.value)
            CacheManager.clearImages(context)
            awaitUsage(2048)
            assertEquals(4 * CACHE_MIB - 2048, CacheBudget.audioBytes)
            assertEquals(2048L, CacheBudget.usedBytes.value)
            assertTrue(root.resolve("outside.tmp").exists())

            val beforeIndex = CacheManager.stats(context)
            val oldIndex = fixture("${Mp3SeekCache.DIRECTORY}/${"a".repeat(64)}.idx", 32 * 1024)
            assertTrue(oldIndex.setLastModified(1_000L))
            val recentIndex = fixture("${Mp3SeekCache.DIRECTORY}/${"b".repeat(64)}.idx")
            CacheBudget.changed()

            awaitUsage(3072)
            assertFalse(oldIndex.exists())
            assertTrue(recentIndex.exists())
            assertEquals(4 * CACHE_MIB - 3072, CacheBudget.audioBytes)
            assertEquals(beforeIndex.copy(audioBytes = beforeIndex.audioBytes + 1024), CacheManager.stats(context))

            CacheManager.clearAudio(context)
            awaitUsage(2048)
            assertFalse(recentIndex.exists())
            assertEquals(4 * CACHE_MIB - 2048, CacheBudget.audioBytes)
            assertTrue(root.resolve("outside.tmp").exists())
        } finally {
            observer?.cancelAndJoin()
            AudioCacheStore.protectPlayingResource(null)
            MeloraSettings.maxCacheMb.value = previousLimit
            CacheBudget.applyLimit(context).join()
            releaseAudioCacheFixture()
            SimpleCache.delete(audio, db)
            db.close()
            SingletonImageLoader.setUnsafe(previous)
            loader.shutdown()
            images.shutdown()
            root.deleteRecursively()
        }
    }
}
