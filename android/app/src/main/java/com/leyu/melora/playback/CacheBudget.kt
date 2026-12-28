package com.leyu.melora.playback

import android.content.Context
import android.os.StatFs
import android.util.Log
import coil3.SingletonImageLoader
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.local.Mp3SeekCache
import com.leyu.melora.playback.sdk.OnlineCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val CACHE_MIB = 1024L * 1024

internal data class CacheLimits(
    val totalBytes: Long,
    val imageBytes: Long,
    val localCoverBytes: Long,
    val thumbnailBytes: Long,
    val lyricBytes: Long,
    val pageBytes: Long,
) {
    val mp3IndexBytes: Long get() = minOf(8 * CACHE_MIB, totalBytes / 128)

    // 各类上限只防止小文件过度增长。未用空间全部可由音频使用。
    fun audioAllowance(otherUsed: Long, audioUsed: Long, freeSpace: Long): Long {
        val available = if (totalBytes == Long.MAX_VALUE) Long.MAX_VALUE else (totalBytes - otherUsed).coerceAtLeast(0)
        val spare = freeSpace - 256 * CACHE_MIB
        return minOf(available, audioUsed + spare).coerceAtLeast(0)
    }
}

internal fun cacheLimits(mb: Int): CacheLimits {
    val size = if (mb == 0) 10240 else mb.coerceIn(1, 10240)
    // 按 1、5、10 GiB 三个档位连续插值，小于 1 GiB 的自定义额度等比缩放。
    fun cap(small: Long, medium: Long, large: Long) = when {
        size <= 1024 -> small * CACHE_MIB * size / 1024
        size <= 5120 -> small * CACHE_MIB + (medium - small) * CACHE_MIB * (size - 1024) / 4096
        else -> medium * CACHE_MIB + (large - medium) * CACHE_MIB * (size - 5120) / 5120
    }
    val local = cap(64, 176, 256)
    return CacheLimits(
        totalBytes = if (mb == 0) Long.MAX_VALUE else mb * CACHE_MIB,
        imageBytes = cap(160, 768, 1024),
        localCoverBytes = local - local / 3,
        thumbnailBytes = local / 3,
        lyricBytes = cap(24, 64, 96),
        pageBytes = cap(8, 16, 32),
    )
}

/** 各存储只通知容量变化，不在缓存锁内跨目录统计、等待其他存储或执行清理。 */
internal object CacheBudget {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val mutex = Mutex()
    private val usage = MutableStateFlow<Long?>(null)
    val usedBytes = usage.asStateFlow()

    @Volatile var limits = cacheLimits(1024)
        private set
    @Volatile var audioBytes = Long.MAX_VALUE
        private set

    fun start(context: Context, initialDelayMs: Long = 0L): Job {
        val app = context.applicationContext
        limits = cacheLimits(MeloraSettings.maxCacheMb.value)
        audioBytes = limits.totalBytes
        return scope.launch {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            reconcile(app)
            for (event in changes) {
                delay(800)
                changes.tryReceive()
                reconcile(app)
            }
        }
    }

    fun changed() {
        CacheManager.invalidateCachedStats()
        changes.trySend(Unit)
    }

    fun applyLimit(context: Context): Job {
        val app = context.applicationContext
        return scope.launch { reconcile(app, reportFailure = true) }
    }

    private suspend fun reconcile(context: Context, reportFailure: Boolean = false) = mutex.withLock {
        val budget = cacheLimits(MeloraSettings.maxCacheMb.value)
        limits = budget
        audioBytes = minOf(audioBytes, budget.totalBytes)
        try {
            val disk = SingletonImageLoader.get(context).diskCache
            val images = (disk as? BudgetImageCache)?.trimTo(budget.imageBytes) ?: disk?.size ?: 0L
            val local = LocalTagReader.trimDisk(context, budget.localCoverBytes, budget.thumbnailBytes)
            val lyrics = LyricRepository.trimDisk(context, budget.lyricBytes)
            val pages = OnlineCache.trimDisk(context, budget.pageBytes)
            val mp3Indices = Mp3SeekCache.trimDisk(context, budget.mp3IndexBytes)
            val other = local + lyrics + pages + mp3Indices
            val audio = AudioCacheStore.trackedBytes() ?: if (context.cacheDir.resolve(AudioCacheStore.AUDIO_DIR).exists()) {
                AudioCacheStore.trimBudget(context)
            } else 0L
            val free = StatFs(context.cacheDir.absolutePath).availableBytes
            // 缩容时正在解码的封面会延后回收，不为这部分即将释放的字节重复淘汰音频。
            val charge = minOf(images, budget.imageBytes) + other
            audioBytes = budget.audioAllowance(charge, audio, free)
            val retained = if (audio > 0 && audio >= audioBytes) AudioCacheStore.trimBudget(context) else audio
            usage.value = images + other + retained
            if (reportFailure || retained != audio) CacheManager.invalidateCachedStats()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("CacheBudget", "缓存整理失败", error)
            if (reportFailure) PlaybackController.postMessage(context, "缓存上限已保存，暂时无法整理缓存")
        }
    }
}
