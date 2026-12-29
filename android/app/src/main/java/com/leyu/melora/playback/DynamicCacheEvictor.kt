package com.leyu.melora.playback

import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.util.LinkedHashMap
import java.io.IOException

/** 可在运行时读取可用额度的按资源 LRU 淘汰器。 */
@androidx.annotation.OptIn(UnstableApi::class)
class DynamicCacheEvictor(
    private val isPlaying: (String) -> Boolean = { false },
    private val isPlaybackFallback: (String) -> Boolean = { false },
    private val onWrite: () -> Unit = {},
    private val onResourceChanged: (Cache, String) -> Unit = { _, _ -> },
    private val maxBytesProvider: () -> Long,
) : CacheEvictor {
    private val sizes = LinkedHashMap<String, Long>()
    private val activeResources = mutableMapOf<String, Int>()
    private val fallbackResources = mutableMapOf<String, Int>()
    @Volatile
    private var currentBytes = 0L
    @Volatile
    private var blocked = false
    private var cache: Cache? = null
    private var initialized = false
    @Volatile
    private var invalidated: Set<String> = emptySet()

    override fun requiresCacheSpanTouches(): Boolean = true
    override fun onCacheInitialized() {
        val target = synchronized(this) { initialized = true; cache } ?: return
        attach(target)
    }

    @Synchronized
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        this.cache = cache
    }

    @Synchronized
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        this.cache = cache
        recordAddedLocked(span.key, span.length)
        // 初始化按磁盘枚举顺序回放分片；收齐真实访问时间后才能决定淘汰谁。
        if (initialized) {
            trimLocked(cache)
            onResourceChanged(cache, span.key)
            onWrite()
        }
    }

    @Synchronized
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        recordRemovedLocked(span.key, span.length)
        if (initialized) onResourceChanged(cache, span.key)
    }

    @Synchronized
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        this.cache = cache
        if (oldSpan.key == newSpan.key) {
            sizes.remove(newSpan.key)?.let { sizes[newSpan.key] = it }
        } else {
            recordRemovedLocked(oldSpan.key, oldSpan.length)
            recordAddedLocked(newSpan.key, newSpan.length)
        }
    }

    /**
     * SimpleCache 的公开方法与 evictor 回调都持有 Cache 实例锁。
     * 外部操作统一按 Cache → Evictor 顺序取锁，禁止反向锁序造成播放服务启动死锁。
     */
    fun attach(cache: Cache) = withCacheLock(cache) {
        initialized = true
        this.cache = cache
        refreshFromCacheLocked(cache)
        trimLocked(cache)
    }

    /** 账本已随分片回调更新。容量变化时仅裁剪，避免重扫目录。 */
    fun trimNow(target: Cache) {
        withCacheLock(target) {
            trimLocked(target)
        }
    }

    @Synchronized
    internal fun retain(key: String, fallback: String? = null) {
        activeResources[key] = (activeResources[key] ?: 0) + 1
        if (fallback != null) fallbackResources[fallback] = (fallbackResources[fallback] ?: 0) + 1
    }

    /** 返回是否可能有先前因保护而无法回收的资源。 */
    @Synchronized
    internal fun release(key: String, fallback: String? = null): Boolean {
        fun drop(holders: MutableMap<String, Int>, id: String): Boolean {
            val count = holders[id] ?: return false
            if (count > 1) holders[id] = count - 1 else holders.remove(id)
            return count == 1 && id in sizes
        }
        val primaryReleased = drop(activeResources, key)
        val fallbackReleased = fallback != null && drop(fallbackResources, fallback)
        return blocked && (primaryReleased || fallbackReleased)
    }

    /** 音频缓冲不参与额度。只在全部可回收空间耗尽时暂停新分片落盘。 */
    internal fun canWrite(requiredBytes: Long = 0L): Boolean {
        val max = maxBytesProvider()
        return max > 0L && requiredBytes in 0L..max && (!blocked || currentBytes < max)
    }

    /** 删除旧版本前，在同一缓存锁内确认更高音质的整曲仍可用。 */
    internal fun discardSuperseded(target: Cache, lowerKey: String, betterKey: String): Boolean =
        withCacheLock(target) {
            // 新整曲已实测后即可替换兜底副本，仍在读旧文件的播放器或下载器除外。
            if (isReading(lowerKey) || !target.isVerifiedUpgrade(lowerKey, betterKey)) return@withCacheLock false
            runCatching { target.removeResource(lowerKey) }
                .onSuccess { onWrite() }
                .onFailure { Log.w("AudioCacheStore", "无法移除已升级曲目的旧音质缓存", it) }
                .isSuccess
        }

    /** 先让后续查询跳过坏资源，最后一个持有者释放后再删除分片。 */
    internal fun invalidate(target: Cache, key: String) = withCacheLock(target) {
        if (key !in sizes) return@withCacheLock
        target.applyContentMetadataMutations(key, ContentMetadataMutations().set(META_PENDING_AUDIO_DISCARD, 1L))
        invalidated = invalidated + key
        onResourceChanged(target, key)
        discardInvalidIfIdleLocked(target, key)
    }

    internal fun isInvalidated(key: String): Boolean = key in invalidated

    internal fun discardInvalidIfIdle(target: Cache, key: String) = withCacheLock(target) {
        discardInvalidIfIdleLocked(target, key)
    }

    private fun discardInvalidIfIdleLocked(target: Cache, key: String) {
        if (key !in invalidated || isReading(key)) return
        runCatching { target.removeResource(key) }
            .onSuccess {
                invalidated = invalidated - key
                onWrite()
            }
            .onFailure { Log.w("AudioCacheStore", "无法移除无效音频缓存", it) }
    }

    /** 主动清理未占用的缓存。播放与下载仍可能跨分片读取，整个资源都需保留。 */
    fun clearAll(target: Cache) {
        withCacheLock(target) {
            val failed = target.keys.filterNot(::isProtected)
                .filter { key -> runCatching { target.removeResource(key) }.isFailure }
            // 部分删除失败后按真实缓存重建账本，不能把仍存在的数据报成0字节。
            refreshFromCacheLocked(target)
            if (failed.isNotEmpty()) throw IOException("${failed.size} 项音频缓存无法删除，请重试")
        }
    }

    @Synchronized
    internal fun recordAdded(key: String, length: Long) = recordAddedLocked(key, length)

    @Synchronized
    internal fun recordRemoved(key: String, length: Long) = recordRemovedLocked(key, length)

    @Synchronized
    internal fun trackedBytes(key: String? = null): Long = if (key == null) currentBytes else sizes[key] ?: 0L

    @Synchronized
    internal fun initializedBytes(): Long? = currentBytes.takeIf { initialized }

    private inline fun <T> withCacheLock(cache: Cache, action: () -> T): T =
        synchronized(cache) {
            synchronized(this, action)
        }

    private fun recordAddedLocked(key: String, length: Long) {
        if (length <= 0) return
        sizes[key] = (sizes.remove(key) ?: 0L) + length
        currentBytes += length
    }

    private fun recordRemovedLocked(key: String, length: Long) {
        val previous = sizes[key] ?: return
        val removed = length.coerceIn(0L, previous)
        val remaining = previous - removed
        if (remaining == 0L) sizes.remove(key) else sizes[key] = remaining
        currentBytes = (currentBytes - removed).coerceAtLeast(0L)
    }

    private fun refreshFromCacheLocked(cache: Cache) {
        sizes.clear()
        currentBytes = 0L
        val invalid = mutableSetOf<String>()
        // 资源任一分片被读过即视为资源最近使用；不能用keys/文件名顺序重建LRU。
        cache.keys.mapNotNull { key ->
            val spans = cache.getCachedSpans(key).filter { it.isCached }
            if (spans.isEmpty()) return@mapNotNull null
            if (cache.getContentMetadata(key).pendingAudioDiscard) invalid.add(key)
            Triple(key, spans.sumOf { it.length }, spans.maxOf { it.lastTouchTimestamp })
        }.sortedBy { it.third }.forEach { (key, bytes, _) -> recordAddedLocked(key, bytes) }
        invalidated = invalid
    }

    private fun trimLocked(cache: Cache) {
        // 初始化时也会回收上次退出前未释放的坏分片。
        invalidated.forEach { discardInvalidIfIdleLocked(cache, it) }
        val max = maxBytesProvider().coerceAtLeast(0L)
        while (currentBytes > max) {
            val key = sizes.keys.firstOrNull { !isProtected(it) } ?: break
            val before = currentBytes
            val removed = runCatching { cache.removeResource(key) }.isSuccess
            // 淘汰失败不能阻断正常播放，也不能丢弃失败资源的大小账本或陷入死循环。
            if (!removed || currentBytes >= before) {
                refreshFromCacheLocked(cache)
                blocked = true
                return
            }
            if (key in invalidated) invalidated = invalidated - key
        }
        blocked = currentBytes >= max && sizes.keys.all(::isProtected)
    }

    private fun isReading(key: String): Boolean = key in activeResources || isPlaying(key)
    private fun isProtected(key: String): Boolean = isReading(key) || key in fallbackResources || isPlaybackFallback(key)
}
