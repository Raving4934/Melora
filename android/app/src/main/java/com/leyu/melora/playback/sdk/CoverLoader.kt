package com.leyu.melora.playback.sdk

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import android.graphics.BitmapFactory
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.decode.DataSource
import coil3.decode.Decoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.leyu.melora.playback.AudioCacheStore
import com.leyu.melora.playback.MAX_EMBEDDED_COVER_BYTES
import com.leyu.melora.playback.readBoundedBytes
import com.leyu.melora.playback.readResponse
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.LinkedHashMap

/** 按曲目共享封面地址，按需补齐缺图或替换读取失败的网络地址。 */
object CoverLoader {
    private const val MAX_CONCURRENT_REQUESTS = 2
    private const val MAX_ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 350L
    internal const val MAX_RESOLVED_ENTRIES = 256
    internal const val COVER_TTL_MS = 30 * 60 * 1000L
    internal const val DISK_COVER_TTL_MS = 7 * 24 * 60 * 60 * 1000L
    internal const val DISK_PREFS_NAME = "melora-cover-urls"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cacheLock = Any()
    private val resolved = CoverAddressCache(
        maxEntries = MAX_RESOLVED_ENTRIES,
        valueTtlMs = COVER_TTL_MS,
        lock = cacheLock,
    )
    private val diskStore = CoverUrlDiskStore(maxEntries = MAX_RESOLVED_ENTRIES, ttlMs = DISK_COVER_TTL_MS)
    private val diskLock = Any()
    @Volatile private var diskPrefs: SharedPreferences? = null
    private var pendingFlush: Long? = null
    private data class Resolution(val url: String?)

    private val requestGate = Semaphore(MAX_CONCURRENT_REQUESTS)
    // 与地址缓存共用锁，保证 clear 的 fence 与缓存清理之间没有新旧代次穿插。
    private val inFlight = SingleFlight<String, Resolution>(scope, cacheLock)

    // 同一批列表项只读一次地址表。磁盘操作统一按 diskLock → cacheLock 排序，
    // 避免首屏并发加载互相覆盖，也让清除和延时写入有确定先后。
    private suspend fun ensureDiskHydrated(context: Context) {
        if (diskPrefs != null) return
        withContext(Dispatchers.IO) {
            synchronized(diskLock) {
                if (diskPrefs != null) return@synchronized
                val prefs = context.getSharedPreferences(DISK_PREFS_NAME, Context.MODE_PRIVATE)
                val loaded = diskStore.loadFrom(prefs.all)
                synchronized(cacheLock) {
                    loaded.forEach { (uid, url) ->
                        if (resolved.peek(uid) == null) resolved.put(uid, url)
                    }
                    diskPrefs = prefs
                }
            }
        }
    }

    /** 调用方持有 cacheLock，补图和失效记录合并写入。 */
    private fun scheduleDiskFlush() {
        val prefs = diskPrefs ?: return
        if (pendingFlush != null) return
        val generation = inFlight.currentGeneration()
        pendingFlush = generation
        scope.launch {
            delay(400L)
            synchronized(diskLock) {
                val snapshot = synchronized(cacheLock) {
                    if (pendingFlush != generation) return@launch
                    pendingFlush = null
                    diskStore.snapshot()
                }
                prefs.edit {
                    clear()
                    snapshot.forEach { (key, value) -> putString(key, value) }
                }
            }
        }
    }

    /** 行退出组合或页面停止收集时一起取消，仍有播放/下载等待者的任务由 SingleFlight 保留。 */
    fun observe(context: Context, song: OnlineSong): Flow<String?> {
        val app = context.applicationContext
        return flow {
            if (song.img == null) ensureDiskHydrated(app)
            emitAll(observe(song) { rejected -> SourceResolver.picFast(app, song, rejected) })
        }
    }

    internal fun observe(song: OnlineSong, lookup: suspend (Set<String>) -> String?): Flow<String?> = flow {
        val uid = song.audioUid
        val advertised = song.img
        coroutineScope {
            if (advertised == null || advertised in resolved.rejectedUrls(uid)) {
                launch { resolveAddress(uid, forList = true, lookup) }
            }
            emitAll(resolved.observe(uid, advertised).distinctUntilChanged())
        }
    }

    fun cachedUrl(song: OnlineSong): String? = resolved.peek(song.audioUid, song.img)

    /** 主动播放、下载、编辑可以绕过列表地址缺失冷却。 */
    suspend fun resolve(context: Context, song: OnlineSong): String? {
        if (song.img != null) cachedUrl(song)?.let { return it }
        val app = context.applicationContext
        ensureDiskHydrated(app)
        return resolveAddress(song.audioUid, forList = false) { rejected -> SourceResolver.picFast(app, song, rejected) }
    }

    /** 仅在图片读取或解码失败后重查。各画面共用候选，已经失败的地址不会立即被重新选入。 */
    internal suspend fun recover(context: Context, song: OnlineSong, failedUrl: String): String? {
        if (!supportsCoverRefresh(failedUrl)) return null
        val app = context.applicationContext
        ensureDiskHydrated(app)
        return recover(song, failedUrl) { rejected -> SourceResolver.picFast(app, song, rejected) }
    }

    internal suspend fun recover(
        song: OnlineSong,
        failedUrl: String,
        lookup: suspend (Set<String>) -> String?,
    ): String? {
        currentCoroutineContext().ensureActive()
        val uid = song.audioUid
        synchronized(cacheLock) {
            resolved.reject(uid, failedUrl)
            if (diskStore.removeIfMatching(uid, failedUrl)) scheduleDiskFlush()
        }
        return resolveAddress(uid, forList = true, lookup)
    }

    internal suspend fun resolveAddress(uid: String, forList: Boolean, lookup: suspend (Set<String>) -> String?): String? {
        currentCoroutineContext().ensureActive()
        val generation = inFlight.currentGeneration()
        return try {
            inFlight.run(uid, generation, cacheHit = {
                if (resolved.needsRefresh(uid, forList)) null else Resolution(resolved.peek(uid))
            }) {
                val url = retryNullable(MAX_ATTEMPTS, RETRY_DELAY_MS) {
                    requestGate.withPermit {
                        currentCoroutineContext().ensureActive()
                        lookup(resolved.rejectedUrls(uid))?.takeIf { supportsCoverRefresh(it) && it !in resolved.rejectedUrls(uid) }
                    }
                }
                val coroutine = currentCoroutineContext()
                synchronized(cacheLock) {
                    coroutine.ensureActive()
                    val current = url?.takeUnless(resolved.rejectedUrls(uid)::contains)
                    if (inFlight.currentGeneration() == generation) {
                        if (current != null) {
                            resolved.put(uid, current)
                            diskStore.put(uid, current)
                            scheduleDiskFlush()
                        } else {
                            resolved.recordMiss(uid)
                        }
                    }
                    Resolution(current)
                }
            }.url ?: resolved.peek(uid)
        } catch (_: FlightFencedException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    internal suspend fun fetchBytes(context: Context, url: String, client: OkHttpClient): ByteArray? {
        val request = Request.Builder().url(url).header("User-Agent", AudioCacheStore.USER_AGENT).build()
        cachedOriginal(context, url)?.let { return it }
        currentCoroutineContext().ensureActive()
        return client.newCall(request).readResponse { response ->
            if (!response.isSuccessful || response.body.contentLength() > MAX_EMBEDDED_COVER_BYTES) null
            else response.body.byteStream().readBoundedBytes(MAX_EMBEDDED_COVER_BYTES)?.takeIf { it.size >= 200 }
        }
    }

    /** 通过 Coil 的只读请求校验缓存响应，保留完整 URL，取原始编码字节，绝不把列表位图写进音频。 */
    @OptIn(ExperimentalCoilApi::class)
    private suspend fun cachedOriginal(context: Context, url: String): ByteArray? {
        var bytes: ByteArray? = null
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(1)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.READ_ONLY)
            .networkCachePolicy(CachePolicy.DISABLED)
            .decoderFactory { result, options, loader ->
                val discard = BlackholeDecoder.Factory().create(result, options, loader)
                Decoder {
                    if (result.dataSource == DataSource.DISK) {
                        val source = result.source.source()
                        if (!source.request(MAX_EMBEDDED_COVER_BYTES + 1L)) {
                            bytes = source.readByteArray().takeIf { it.size >= 200 }
                        }
                    }
                    discard.decode()
                }
            }
            .build()
        if (SingletonImageLoader.get(context).execute(request) !is SuccessResult) return null
        val data = bytes ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        return data.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
    }

    /** 清掉所有已解析地址（含持久化缓存），并让清理前的在途结果失效；活动订阅保留当前画面快照但标记失效。 */
    fun clear(context: Context? = null) {
        synchronized(diskLock) {
            val prefs = diskPrefs ?: context?.applicationContext?.getSharedPreferences(DISK_PREFS_NAME, Context.MODE_PRIVATE)
            synchronized(cacheLock) {
                inFlight.fence()
                resolved.clear()
                diskStore.clear()
                pendingFlush = null
                diskPrefs = prefs
            }
            prefs?.edit { clear() }
        }
    }
}

/** 轻量持久化已解析的 HTTP 封面地址，避免冷启动对 img=null 的推荐/榜单歌曲重新启动 QuickJS 联网查图。 */
internal class CoverUrlDiskStore(
    private val maxEntries: Int,
    private val ttlMs: Long,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val entries = LinkedHashMap<String, Pair<Long, String>>(maxEntries, 0.75f, true)

    internal fun loadFrom(raw: Map<String, *>): Map<String, String> {
        val now = nowMs()
        val result = LinkedHashMap<String, String>()
        raw.entries
            .mapNotNull { (uid, value) ->
                val text = value as? String ?: return@mapNotNull null
                val sep = text.indexOf('|')
                if (sep <= 0) return@mapNotNull null
                val writtenAt = text.substring(0, sep).toLongOrNull() ?: return@mapNotNull null
                val url = text.substring(sep + 1)
                if (!supportsCoverRefresh(url)) return@mapNotNull null
                if (writtenAt < 0 || now < writtenAt || now - writtenAt >= ttlMs) return@mapNotNull null
                Triple(uid, writtenAt, url)
            }
            .sortedBy { it.second }
            .takeLast(maxEntries)
            .forEach { (uid, writtenAt, url) ->
                entries[uid] = writtenAt to url
                result[uid] = url
            }
        return result
    }

    fun put(uid: String, url: String) {
        if (!supportsCoverRefresh(url)) return
        entries[uid] = nowMs() to url
        if (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    // 列表对旧图的失败回调可能晚于播放器补图，不能清掉已经写入的新地址。
    fun removeIfMatching(uid: String, url: String): Boolean {
        if (entries[uid]?.second != url) return false
        entries.remove(uid)
        return true
    }

    fun snapshot(): Map<String, String> = entries.mapValues { (_, pair) -> "${pair.first}|${pair.second}" }

    fun clear() {
        entries.clear()
    }
}

/**
 * 封面地址的进程内有界缓存。
 *
 * 普通过期项不立即删除：peek / observe 仍能提供旧地址，needsRefresh 只负责让下一次请求重查。
 * clear 失效的活动项只保留给当前 collector 作为画面快照，peek / 新订阅不会再读到它。
 * 正在 collect 的流不参与淘汰，否则同一条列表流会被替换成新 StateFlow 而收不到回写。
 */
internal class CoverAddressCache(
    private val maxEntries: Int,
    private val valueTtlMs: Long,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val lock: Any = Any(),
) {
    private data class Address(val url: String? = null, val rejected: Set<String> = emptySet())

    private class Entry {
        val state = MutableStateFlow(Address())
        var expiresAtMs = 0L
        var retryAfterMs = 0L
        var failureExpiresAtMs = 0L
        var activeSubscribers = 0
        var invalidatedByClear = false
    }

    private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(valueTtlMs > 0) { "valueTtlMs must be positive" }
    }

    fun peek(uid: String, advertised: String? = null): String? = synchronized(lock) {
        val entry = entries[uid] ?: return@synchronized advertised
        val rejected = entry.rejectedUrls(nowMs())
        advertised?.takeUnless(rejected::contains)
            ?: entry.state.value.url?.takeUnless { entry.invalidatedByClear || it in rejected }
    }

    fun rejectedUrls(uid: String): Set<String> = synchronized(lock) { entries[uid]?.rejectedUrls(nowMs()).orEmpty() }

    fun reject(uid: String, url: String) = synchronized(lock) {
        val entry = entries.getOrPut(uid) { Entry() }
        val now = nowMs()
        val rejected = entry.rejectedUrls(now)
        if (url !in rejected) {
            if (rejected.isEmpty()) entry.retryAfterMs = 0L
            entry.failureExpiresAtMs = now + RETRY_COOLDOWN_MS
            val recent = if (rejected.size == MAX_FAILED_ADDRESSES) rejected - rejected.first() else rejected
            entry.state.value = entry.state.value.copy(rejected = recent + url)
        }
        trimLocked()
    }

    private fun Entry.rejectedUrls(now: Long): Set<String> {
        val address = state.value
        // 已有替换地址可用时，继续排除失败的目录地址。
        if (address.rejected.isNotEmpty() && failureExpiresAtMs <= now && (address.url == null || address.url in address.rejected)) {
            state.value = address.copy(rejected = emptySet())
        }
        return state.value.rejected
    }

    fun needsRefresh(uid: String, forList: Boolean = false): Boolean = synchronized(lock) {
        val entry = entries[uid] ?: return@synchronized true
        val now = nowMs()
        val rejected = entry.rejectedUrls(now)
        val coolingDown = entry.retryAfterMs > now && (forList || rejected.isNotEmpty())
        if (coolingDown || rejected.size >= MAX_FAILED_ADDRESSES) return@synchronized false
        val url = entry.state.value.url
        entry.invalidatedByClear || url == null || url in rejected || entry.expiresAtMs <= now
    }

    /** 仅对已用尽重试的补图请求冷却，已有画面继续展示。 */
    fun recordMiss(uid: String) = synchronized(lock) {
        val entry = entries.getOrPut(uid) { Entry() }
        entry.retryAfterMs = nowMs() + RETRY_COOLDOWN_MS
        trimLocked()
    }

    fun put(uid: String, url: String) = synchronized(lock) {
        val entry = entries[uid] ?: Entry().also { entries[uid] = it }
        // 新一代结果回写同一个活动 StateFlow，恢复当前画面的实时更新。
        entry.invalidatedByClear = false
        entry.state.value = entry.state.value.copy(url = url)
        entry.retryAfterMs = 0L
        entry.expiresAtMs = nowMs() + valueTtlMs
        trimLocked()
    }

    /**
     * 清空内部状态并标记失效；活动流过滤 null，因此仍保留上一帧画面，重查成功后原流直接切到新图。
     * 没有活动订阅的失效项立即移除，避免 clear 后留下不可用快照。
     */
    fun clear() = synchronized(lock) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            entry.state.value = Address()
            entry.expiresAtMs = 0L
            entry.retryAfterMs = 0L
            entry.failureExpiresAtMs = 0L
            entry.invalidatedByClear = true
            if (entry.activeSubscribers == 0) iterator.remove()
        }
    }

    internal val size: Int
        get() = synchronized(lock) { entries.size }

    fun observe(uid: String, advertised: String? = null): Flow<String?> = flow {
        val (entry, initial) = synchronized(lock) {
            val current = entries[uid] ?: Entry().also { entries[uid] = it }
            current.activeSubscribers++
            trimLocked()
            current to peek(uid, advertised)
        }
        try {
            // 首次值是订阅建立时的 UI 快照；后续过滤 null，clear 只会让缓存失效，不会让已有画面闪空。
            emit(initial)
            emitAll(entry.state.mapNotNull { (url, rejected) ->
                url?.let { advertised?.takeUnless(rejected::contains) ?: it.takeUnless(rejected::contains) }
            })
        } finally {
            synchronized(lock) {
                if (entry.activeSubscribers > 0) entry.activeSubscribers--
                trimLocked()
            }
        }
    }

    private fun trimLocked() {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.activeSubscribers == 0 && entry.invalidatedByClear) iterator.remove()
        }
        while (entries.size > maxEntries) {
            val victim = entries.entries.firstOrNull { it.value.activeSubscribers == 0 } ?: return
            entries.remove(victim.key)
        }
    }

    private companion object {
        const val RETRY_COOLDOWN_MS = 15_000L
        const val MAX_FAILED_ADDRESSES = 2
    }
}

internal suspend fun <T : Any> retryNullable(
    maxAttempts: Int,
    retryDelayMs: Long,
    block: suspend (attempt: Int) -> T?,
): T? {
    require(maxAttempts > 0) { "maxAttempts must be positive" }
    repeat(maxAttempts) { index ->
        val result = try {
            block(index + 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (result != null) return result
        if (index + 1 < maxAttempts && retryDelayMs > 0) delay(retryDelayMs)
    }
    return null
}
