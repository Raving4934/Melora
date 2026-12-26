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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.LinkedHashMap

/** 列表封面懒加载：为目录接口未携带封面的歌曲（如酷我/酷狗搜索）按需补齐图片地址。 */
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

    /** 调用方持有 cacheLock，多个补图合并写入一次。 */
    private fun persistUrl(uid: String, url: String, generation: Long) {
        val prefs = diskPrefs ?: return
        diskStore.put(uid, url)
        if (pendingFlush != null) return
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
        song.img?.let { return flowOf(it) }
        val app = context.applicationContext
        return flow {
            ensureDiskHydrated(app)
            emitAll(observe(song) { SourceResolver.picFast(app, song) })
        }
    }

    internal fun observe(song: OnlineSong, lookup: suspend () -> String?): Flow<String?> {
        song.img?.let { return flowOf(it) }
        val uid = song.audioUid
        return flow {
            coroutineScope {
                launch { resolveAddress(uid, forList = true, lookup) }
                emitAll(resolved.observe(uid))
            }
        }
    }

    fun cachedUrl(song: OnlineSong): String? = song.img ?: resolved.peek(song.audioUid)

    /** 主动播放、下载、编辑可以绕过列表失败冷却。 */
    suspend fun resolve(context: Context, song: OnlineSong): String? {
        song.img?.let { return it }
        val app = context.applicationContext
        ensureDiskHydrated(app)
        return resolveAddress(song.audioUid, forList = false) { SourceResolver.picFast(app, song) }
    }

    internal suspend fun resolveAddress(uid: String, forList: Boolean, lookup: suspend () -> String?): String? {
        currentCoroutineContext().ensureActive()
        val generation = inFlight.currentGeneration()
        return try {
            inFlight.run(uid, generation, cacheHit = {
                if (resolved.needsRefresh(uid, forList)) null else Resolution(resolved.peek(uid))
            }) {
                val url = retryNullable(MAX_ATTEMPTS, RETRY_DELAY_MS) {
                    // 重试间隔释放名额，避免两张坏图挡住后面的整屏封面。
                    requestGate.withPermit {
                        currentCoroutineContext().ensureActive()
                        lookup()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    }
                }
                val coroutine = currentCoroutineContext()
                synchronized(cacheLock) {
                    coroutine.ensureActive()
                    if (inFlight.currentGeneration() == generation) {
                        if (url != null) {
                            resolved.put(uid, url)
                            persistUrl(uid, url, generation)
                        } else {
                            resolved.recordMiss(uid)
                        }
                    }
                }
                Resolution(url)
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
                if (!url.startsWith("http://") && !url.startsWith("https://")) return@mapNotNull null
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
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        entries[uid] = nowMs() to url
        while (entries.size > maxEntries) {
            val it = entries.entries.iterator()
            if (it.hasNext()) { val _ = it.next(); it.remove() } else break
        }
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
    private class Entry {
        val state = MutableStateFlow<String?>(null)
        var expiresAtMs = 0L
        var retryAfterMs = 0L
        var activeSubscribers = 0
        var invalidatedByClear = false
    }

    private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(valueTtlMs > 0) { "valueTtlMs must be positive" }
    }

    fun peek(uid: String): String? = synchronized(lock) {
        val entry = entries[uid] ?: return@synchronized null
        entry.state.value?.takeUnless { entry.invalidatedByClear }
    }

    fun needsRefresh(uid: String, forList: Boolean = false): Boolean = synchronized(lock) {
        val entry = entries[uid] ?: return@synchronized true
        val now = nowMs()
        if (forList && entry.retryAfterMs > now) return@synchronized false
        entry.invalidatedByClear || entry.state.value == null || entry.expiresAtMs <= now
    }

    /** 仅对已用尽重试的补图请求冷却 15 秒，旧地址仍可展示。 */
    fun recordMiss(uid: String) = synchronized(lock) {
        val entry = entries.getOrPut(uid) { Entry() }
        entry.retryAfterMs = nowMs() + 15_000L
        trimLocked()
    }

    fun put(uid: String, url: String) = synchronized(lock) {
        val entry = entries[uid] ?: Entry().also { entries[uid] = it }
        // 新一代结果回写同一个活动 StateFlow，恢复当前画面的实时更新。
        entry.invalidatedByClear = false
        entry.state.value = url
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
            entry.state.value = null
            entry.expiresAtMs = 0L
            entry.retryAfterMs = 0L
            entry.invalidatedByClear = true
            if (entry.activeSubscribers == 0) iterator.remove()
        }
    }

    internal val size: Int
        get() = synchronized(lock) { entries.size }

    fun observe(uid: String): Flow<String?> = flow {
        val (entry, initial) = synchronized(lock) {
            val current = entries[uid] ?: Entry().also { entries[uid] = it }
            current.activeSubscribers++
            trimLocked()
            current to current.state.value
        }
        try {
            // 首次值是订阅建立时的 UI 快照；后续过滤 null，clear 只会让缓存失效，不会让已有画面闪空。
            emit(initial)
            emitAll(entry.state.filterNotNull())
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
