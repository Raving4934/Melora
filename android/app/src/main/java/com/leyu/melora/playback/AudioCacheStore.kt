@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.leyu.melora.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.playback.sdk.qualityBadgeForCapabilities
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.nio.channels.spi.AbstractInterruptibleChannel
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Protocol
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** 只拒绝明确的网页/API 响应；缺失 MIME、通用二进制和媒体清单仍交给解复用器。 */
internal fun isNonAudioResponseContentType(contentType: String?): Boolean {
    val mime = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
    return mime == "text/html" || mime == "application/xhtml+xml" || mime == "application/json" ||
        mime == "text/json" || mime.endsWith("+json")
}

internal const val AUDIO_TRANSFER_BUFFER_BYTES = 64 * 1024

internal data class PlaybackCandidateProbe(
    val spec: AudioSpecification? = null,
    val durationMs: Long? = null,
    val invalid: Boolean = false,
)

private const val META_PREFIX = ContentMetadata.KEY_CUSTOM_PREFIX + "melora."
private const val META_SOURCE_URL = META_PREFIX + "source_url"
private const val META_SOURCE_IDENTITY = META_PREFIX + "source_identity"
private const val META_ACTUAL_QUALITY = META_PREFIX + "actual_quality"
private const val META_SOURCE_QUALITY = META_PREFIX + "source_quality"
private const val META_VERIFIED_QUALITY = META_PREFIX + "verified_quality"
private const val META_ALIAS_RESOURCE = META_PREFIX + "alias_resource"
private const val META_RECORDING = META_PREFIX + "recording"
private const val META_UPGRADE_TARGET = META_PREFIX + "upgrade_target"
private const val META_UPGRADE_FAILED_AT = META_PREFIX + "upgrade_failed_at"
private const val META_UPGRADE_BACKOFF = META_PREFIX + "upgrade_backoff"
private const val UPGRADE_TIMEOUT_BACKOFF_MS = 45_000L
internal const val META_PENDING_AUDIO_DISCARD = META_PREFIX + "pending_discard"

internal val ContentMetadata.pendingAudioDiscard: Boolean
    get() = get(META_PENDING_AUDIO_DISCARD, 0L) != 0L

/**
 * 播放与下载共用的唯一音频缓存入口。
 *
 * MediaItem 仍沿用历史 `melora://song/<uid>?q=<preferred>` 逻辑 URI；真正落盘时改用
 * “曲目 uid + 实际音质 + 实际音源 + 媒体文件身份”物理 key，禁止跨编码或文件拼接分片。
 */
object AudioCacheStore {
    private const val TAG = "AudioCacheStore"
    internal const val AUDIO_DIR = "audio_cache"
    private const val CACHE_FRAGMENT_BYTES = 1024L * 1024L
    internal const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36"

    // 歌曲列表订阅缓存状态时无需初始化网络客户端。
    internal val mediaHttpClient by lazy {
        sharedNetworkClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followSslRedirects(true)
            // 保留原媒体上游的HTTP/1.1行为，与脚本宿主一致，避免顺带改变CDN协议协商。
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()
    }

    internal suspend fun probePlaybackCandidate(url: String, verifyAvailability: Boolean = true): PlaybackCandidateProbe? {
        val prefix = probeHttpAudioPrefix(url, 450L, verifyAvailability)
        when (prefix.availability) {
            PrefixAvailability.INVALID -> return PlaybackCandidateProbe(invalid = true)
            PrefixAvailability.INCONCLUSIVE -> return null
            // melora:// 按渐进式音频读取，不能播放 HLS 清单。
            PrefixAvailability.PLAYLIST -> return if (verifyAvailability) PlaybackCandidateProbe(invalid = true) else null
            PrefixAvailability.RESPONDED -> Unit
        }
        val spec = prefix.spec ?: return PlaybackCandidateProbe()
        // 无完整时长证据时，MP3 前缀码率可能只代表首帧。
        val measured = if (spec.mimeType == "audio/mpeg" && prefix.durationMs == null) spec.copy(bitrate = -1) else spec
        return PlaybackCandidateProbe(measured, prefix.durationMs)
    }

    private val initLock = Any()
    private val metadataLock = Any()
    private val prefetchLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val songIndex = CachedSongIndex(scope) { target -> evictor?.takeIf { target === cache } }
    internal val cachedSongs = songIndex.songs

    @Volatile
    private var cache: SimpleCache? = null

    @Volatile
    private var evictor: DynamicCacheEvictor? = null

    private data class PlayingResources(val primary: String?, val fallback: String?)

    @Volatile
    private var playing = PlayingResources(null, null)

    private var prefetchJob: Job? = null
    private var prefetchKey: String? = null

    /** ExoPlayer 使用：先完成虚拟地址解析，再让共享 CacheDataSource 按物理 key 读写。 */
    fun playbackDataSourceFactory(context: Context): DataSource.Factory {
        val appContext = context.applicationContext
        val sharedCache = obtainCache(appContext)
        val upstream = mediaUpstreamFactory(appContext)
        val cacheFactory = readThroughFactory(
            cache = sharedCache,
            upstream = upstream,
            blockOnCache = false,
        )
        return MeloraDataSourceFactory(appContext) { cacheFactory.createDataSource().protectResource(upstream) }
    }

    /**
     * 下载入口。优先使用“该偏好音质上次解析出的完整实际资源”；未完整命中时才解析网络，
     * 然后继续复用同一实际音质、同一音源的部分 span。
     */
    internal suspend fun openForDownload(
        context: Context,
        song: OnlineSong,
        preferredQuality: String,
        allowSwitch: Boolean,
        excludedResources: Set<String> = emptySet(),
        resolveTimeoutMs: Long? = null,
        excludedUrls: Set<String> = emptySet(),
        rejectedCacheKey: String? = null,
    ): CachedAudioInput {
        val appContext = context.applicationContext
        val online = NetworkState.isConnected(appContext) && LxScriptPool.hasEnabledScripts(appContext)
        if (rejectedCacheKey == null || allowSwitch) {
            val cached = cacheIndex(appContext).find(song, preferredQuality, online, excludedResources,
                excludedKey = rejectedCacheKey)
            if (cached != null) openComplete(appContext, cached)?.let { return it }
        }
        if (rejectedCacheKey != null && !online) throw SourceResolver.DownloadUnavailable("没有其他可用的音频缓存")

        val resolve = suspend {
            SourceResolver.resolve(
                context = appContext,
                song = song,
                preferredQuality = preferredQuality,
                allowSwitch = allowSwitch,
                purpose = SourceResolver.Purpose.DOWNLOAD,
                excludedResources = excludedResources,
                excludedUrls = excludedUrls,
                requiredResourceId = if (allowSwitch) null else rejectedCacheKey?.let(::audioResourceId),
            )
        }
        val resolved = if (resolveTimeoutMs == null) {
            resolve()
        } else {
            require(resolveTimeoutMs > 0L)
            withTimeoutOrNull(resolveTimeoutMs) { resolve() }
                ?: throw SourceResolver.DownloadUnavailable("自动换源解析超时，已停止重试")
        }
        val resource = registerResolved(appContext, song.uid, preferredQuality, resolved)
        // 被播放器占用的坏缓存不能删除，也不能让 CacheDataSource 再拼入旧分片。
        val bypassRejectedCache = resource.key == rejectedCacheKey
        if (!bypassRejectedCache && !resource.bypassesCache) {
            openComplete(appContext, resource)?.let { return it }
        }
        return openReadThrough(appContext, resource, bypassRejectedCache)
    }

    internal fun discardInvalidDownload(song: OnlineSong, input: CachedAudioInput) {
        input.requestUrl?.let(SourceResolver::invalidateUrl)
        val key = input.resourceKey
        // 跨曲目复用时，时长不匹配不能证明原曲目的缓存有问题。
        if (!key.startsWith("$AUDIO_RESOURCE_PREFIX${song.audioUid}?")) return
        if (input.bypassesCache) return
        val target = cache ?: return
        runCatching { evictor?.invalidate(target, key) }
            .onFailure { Log.w(TAG, "无效音频缓存暂时无法移除", it) }
    }

    /** 网络候选耗尽才尝试同曲的实测缓存。只读完整资源，不再发起网络传输。 */
    internal suspend fun openDownloadFallback(
        context: Context, song: OnlineSong, preferredQuality: String, excludedResources: Set<String>,
    ): CachedAudioInput? {
        val resource = cacheIndex(context).find(song, preferredQuality, online = true,
            excludedResources = excludedResources, match = AudioCacheIndex.Match.VerifiedFallback) ?: return null
        return openComplete(context, resource)
    }

    /** 供播放解析器在联网前查询完整的新缓存；同时兼容旧版本的完整逻辑 key。 */
    internal fun cachedPlaybackResource(
        context: Context,
        song: OnlineSong,
        preferredQuality: String,
        excludedResources: Set<String> = emptySet(),
    ): AudioCacheResource? {
        val appContext = context.applicationContext
        val online = NetworkState.isConnected(appContext) && LxScriptPool.hasEnabledScripts(appContext)
        cacheIndex(appContext).find(song, preferredQuality, online, excludedResources,
            match = AudioCacheIndex.Match.Playback)?.let { return it }

        if (online || song.isBookChapter) return null
        val legacyKey = audioCacheKey(song.uid, preferredQuality)
        return legacyPlaybackResource(appContext, legacyKey, preferredQuality)
    }

    internal fun shouldUpgrade(context: Context, key: String, request: PlaybackQualityRequest): Boolean =
        !request.recentlyFailed(obtainCache(context).getContentMetadata(key)) &&
            NetworkState.isConnected(context) && LxScriptPool.hasEnabledScripts(context)

    /** 失败记录跟随音频分片淘汰，不单独积累曲目目录。断网、换配置和旧播放期不计失败。 */
    internal fun rememberDowngrade(
        context: Context, key: String, request: PlaybackQualityRequest, timedOut: Boolean = false,
    ) {
        if (!request.isCurrent(context) || !NetworkState.isConnected(context) ||
            !LxScriptPool.hasEnabledScripts(context)) return
        val target = obtainCache(context)
        synchronized(target) {
            val metadata = target.getContentMetadata(key)
            if (metadata.pendingAudioDiscard || metadata.string(META_SOURCE_IDENTITY) == null) return
            runCatching {
                target.applyContentMetadataMutations(key, request.failureMetadata(timedOut = timedOut))
            }.onFailure { Log.d(TAG, "无法记录音质升级结果", it) }
        }
    }

    /** 首次解析与同一文件刷新签名共用一次登记，刷新始终沿用已选的物理资源。 */
    internal fun registerResolved(
        context: Context,
        uid: String,
        preferredQuality: String,
        resolved: SourceResolver.Resolved,
        current: AudioCacheResource? = null,
    ): AudioCacheResource = synchronized(metadataLock) {
        cacheIndex(context.applicationContext).register(uid, preferredQuality, resolved, current)
    }

    /** 普通歌曲形成有效播放记录后，在非计费网络后台补齐当前实际资源。 */
    internal fun prefetchCurrent(context: Context, resource: AudioCacheResource) {
        val appContext = context.applicationContext
        if (resource.bypassesCache || CacheBudget.audioBytes == 0L || evictor?.canWrite() == false ||
            !NetworkState.isUnmetered(appContext)) return
        synchronized(prefetchLock) {
            if (prefetchKey == resource.key && prefetchJob?.isActive == true) return
            val previous = prefetchJob
            previous?.cancel()
            prefetchKey = resource.key
            prefetchJob = scope.launch(start = CoroutineStart.LAZY) {
                previous?.join()
                try {
                    if (!isComplete(appContext, resource.key) && NetworkState.isUnmetered(appContext)) {
                        cacheWhole(appContext, resource)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    // 智能补齐属于体验优化，失败不得影响当前播放。
                    Log.d(TAG, "后台补齐失败：${resource.sourceIdentity}", error)
                }
            }.also { it.start() }
        }
    }

    /** 切歌、停止或清空队列时立即停止上一首的后台补齐。 */
    fun cancelPrefetch() {
        synchronized(prefetchLock) {
            prefetchJob?.cancel()
            // 保留已取消任务的引用；下一首会先 join，确认旧 CacheWriter 完全退出。
            prefetchKey = null
        }
    }

    /** 跨 Range 重开、暂停时也保留回退副本，切歌或停止后交回 LRU。 */
    internal fun protectPlayingResource(key: String?, fallbackKey: String? = null) {
        val previous = playing
        if (previous.primary == key && previous.fallback == fallbackKey) return
        playing = PlayingResources(key, fallbackKey)
        val tracker = evictor
        val target = cache
        val old = previous.primary
        if (old != null && old != key && target != null && tracker != null) {
            if (tracker.isInvalidated(old)) scope.launch { tracker.discardInvalidIfIdle(target, old) }
            songIndex.changed(target, old)
        }
        if (evictor?.canWrite() == false) CacheBudget.changed()
    }

    /** 供共享额度的后台整理使用。 */
    internal fun trackedBytes(): Long? = evictor?.initializedBytes()

    internal fun trimBudget(context: Context): Long {
        val target = obtainCache(context.applicationContext)
        target.checkInitialization()
        val tracker = checkNotNull(evictor)
        tracker.trimNow(target)
        return tracker.trackedBytes()
    }

    /** 等待后台补齐完全退出后，清理播放与下载未占用的缓存资源。 */
    suspend fun clearAll(context: Context) {
        val appContext = context.applicationContext
        val sharedCache = obtainCache(appContext)
        val jobs = synchronized(prefetchLock) {
            listOfNotNull(prefetchJob).also {
                prefetchJob?.cancel()
                prefetchJob = null
                prefetchKey = null
            }
        }
        jobs.joinAll()
        // 直接传已取得的实例，不依赖异步attach是否已完成。
        checkNotNull(evictor).clearAll(sharedCache)
        synchronized(metadataLock) { index = null }
        CacheBudget.changed()
    }

    /** 播放解析后的真实 URL 与物理 key。 */
    internal fun applyToDataSpec(
        resource: AudioCacheResource,
        dataSpec: DataSpec,
        customData: Any? = dataSpec.customData,
    ): DataSpec = dataSpec.buildUpon()
        .setCustomData(customData)
        .setUri(resource.sourceUrl?.toUri() ?: "cache://melora/audio".toUri())
        .setKey(resource.key)
        .setFlags(dataSpec.flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
        .build()

    /** 首次识别实际音轨后落盘；只改元信息，物理文件/片段key保持稳定。 */
    internal fun recordObservedQuality(context: Context, resourceId: String, quality: String) {
        synchronized(metadataLock) {
            cacheIndex(context.applicationContext).recordObservedQuality(resourceId, quality)
        }
    }

    private fun legacyPlaybackResource(
        context: Context,
        legacyKey: String,
        preferredQuality: String,
    ): AudioCacheResource? {
        if (!isComplete(context, legacyKey)) return null
        val metadata = obtainCache(context).getContentMetadata(legacyKey)
        return AudioCacheResource(
            key = legacyKey,
            sourceUrl = metadata.sourceUrl(),
            sourceIdentity = "legacy",
            actualQuality = preferredQuality,
        )
    }

    private suspend fun openComplete(context: Context, resource: AudioCacheResource): CachedAudioInput? {
        val sharedCache = obtainCache(context)
        val dataSource = CacheDataSource.Factory()
            .setCache(sharedCache)
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .createDataSource()
        val release = retainResource(resource.key)
        var opened = false
        return try {
            val metadata = sharedCache.getContentMetadata(resource.key)
            val length = ContentMetadata.getContentLength(metadata)
            if (metadata.pendingAudioDiscard || length <= 0L || !sharedCache.isCached(resource.key, 0L, length)) return null
            val complete = resource.withMetadata(metadata)
            val dataSpec = DataSpec.Builder()
                .setUri(complete.sourceUrl?.toUri() ?: "cache://melora/audio".toUri())
                .setKey(complete.key)
                .setLength(length)
                .build()
            runInterruptible {
                dataSource.openAsInput(dataSpec, complete, completeCacheHit = true, onClose = release)
            }.also { opened = true }
        } catch (error: Throwable) {
            val _ = runCatching { dataSource.close() }
            if (error is CancellationException) throw error
            null
        } finally {
            if (!opened) release()
        }
    }

    private suspend fun openReadThrough(
        context: Context, resource: AudioCacheResource, bypassRejectedCache: Boolean,
    ): CachedAudioInput {
        val sourceUrl = requireNotNull(resource.sourceUrl) { "音频地址为空" }
        val sharedCache = obtainCache(context)
        val dataSpec = DataSpec.Builder()
            .setUri(sourceUrl)
            .setKey(resource.key)
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
        val release = synchronized(sharedCache) {
            val bypass = resource.bypassesCache || sharedCache.getContentMetadata(resource.key).pendingAudioDiscard ||
                (bypassRejectedCache && sharedCache.getCachedSpans(resource.key).isNotEmpty())
            if (bypass) null else retainResource(resource.key)
        }
        // 独立子 Job 在父任务取消时立即结束，唤醒阻塞的 HTTP；流关闭时解除父子关系。
        val transfer = Job(currentCoroutineContext()[Job])
        var dataSource: DataSource? = null
        return try {
            val upstream = mediaUpstreamFactory(context, tagDownloadFailures = true, transfer = transfer)
            val source = if (release == null) upstream.createDataSource()
                else readThroughFactory(sharedCache, upstream).createDataSource()
            dataSource = source
            runInterruptible {
                source.openAsInput(dataSpec, resource, completeCacheHit = false, bypassesCache = release == null) {
                    transfer.complete()
                    release?.invoke()
                }
            }
        } catch (error: Throwable) {
            try {
                transfer.cancel()
                runCatching { dataSource?.close() }.exceptionOrNull()?.let(error::addSuppressed)
            } finally {
                release?.invoke()
            }
            throw error
        }
    }

    private suspend fun cacheWhole(context: Context, resource: AudioCacheResource) {
        val sourceUrl = requireNotNull(resource.sourceUrl)
        val sharedCache = obtainCache(context)
        val tracker = checkNotNull(evictor)
        val dataSpec = DataSpec.Builder()
            .setUri(sourceUrl)
            .setKey(resource.key)
            .setCustomData(resource)
            .setFlags(
                DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION or
                    DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED,
            )
            .build()
        val transfer = Job(currentCoroutineContext()[Job])
        lateinit var writer: CacheWriter
        val dataSource = readThroughFactory(
            sharedCache,
            mediaUpstreamFactory(context, transfer = transfer),
            onCacheFull = { writer.cancel() },
        ).createDataSourceForDownloading()
        writer = CacheWriter(
            dataSource,
            dataSpec,
            null,
            CacheWriter.ProgressListener { _, _, _ ->
                if (!tracker.canWrite() || !NetworkState.isUnmetered(context)) writer.cancel()
            },
        )
        val networkManager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                transfer.cancel()
                writer.cancel()
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                    transfer.cancel()
                    writer.cancel()
                }
            }
        }
        val release = retainResource(resource.key, resource.upgradeFallbackKey)
        try {
            val _ = runCatching { networkManager?.registerDefaultNetworkCallback(callback) }
            if (sharedCache.getContentMetadata(resource.key).pendingAudioDiscard ||
                !tracker.canWrite() || !NetworkState.isUnmetered(context)) return
            runInterruptible { writer.cache() }
        } finally {
            try {
                transfer.complete()
                writer.cancel()
                val _ = runCatching { networkManager?.unregisterNetworkCallback(callback) }
            } finally {
                release()
            }
        }
    }

    internal fun isComplete(context: Context, key: String): Boolean {
        val sharedCache = obtainCache(context)
        val metadata = sharedCache.getContentMetadata(key)
        if (metadata.pendingAudioDiscard) return false
        val length = ContentMetadata.getContentLength(metadata)
        return length > 0L && sharedCache.isCached(key, 0L, length)
    }

    @Volatile
    private var index: AudioCacheIndex? = null

    private fun resourceChanged(target: Cache, key: String) {
        index?.takeIf { it.cache === target }?.changed(key)
        songIndex.changed(target, key)
    }

    internal fun hasPlaybackCandidate(context: Context, song: OnlineSong): Boolean =
        cacheIndex(context).hasCandidate(song)

    private fun cacheIndex(context: Context): AudioCacheIndex = synchronized(metadataLock) {
        val current = obtainCache(context)
        index?.takeIf { it.cache === current } ?: AudioCacheIndex(current, songIndex).also { index = it }
    }

    private fun obtainCache(context: Context): SimpleCache {
        cache?.let { return it }
        synchronized(initLock) {
            cache?.let { return it }
            val dynamicEvictor = DynamicCacheEvictor(
                isPlaying = { playing.primary == it },
                isPlaybackFallback = { playing.fallback == it },
                onWrite = CacheBudget::changed,
                onResourceChanged = ::resourceChanged,
            ) { CacheBudget.audioBytes }
            val created = SimpleCache(
                File(context.cacheDir, AUDIO_DIR),
                dynamicEvictor,
                StandaloneDatabaseProvider(context),
            )
            evictor = dynamicEvictor
            cache = created
            songIndex.load(created)
            // LRU账本由SimpleCache初始化线程在onCacheInitialized统一重建，不另起重复扫描。
            return created
        }
    }

    private fun readThroughFactory(
        cache: SimpleCache,
        upstream: DataSource.Factory,
        blockOnCache: Boolean = true,
        onCacheFull: () -> Unit = {},
    ): CacheDataSource.Factory {
        val tracker = checkNotNull(evictor)
        val sink = CacheDataSink.Factory()
            .setCache(cache)
            .setFragmentSize(CACHE_FRAGMENT_BYTES)
            .setBufferSize(AUDIO_TRANSFER_BUFFER_BYTES)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setCacheWriteDataSinkFactory { AudioCacheSink(sink.createDataSink(), tracker, onCacheFull) }
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(cacheDataSourceFlags(blockOnCache))
    }

    private fun retainResource(key: String, fallbackKey: String? = null): () -> Unit {
        val tracker = checkNotNull(evictor)
        tracker.retain(key, fallbackKey)
        return {
            if (tracker.release(key, fallbackKey)) CacheBudget.changed()
            // 未知长度的流可能在最后一个分片写完后才补写总长度。
            cache?.let { target ->
                if (tracker.isInvalidated(key)) tracker.discardInvalidIfIdle(target, key)
                resourceChanged(target, key)
            }
        }
    }

    /** 已选中的缓存保留到流关闭；新解析命中待清理资源时直读上游。 */
    private fun DataSource.protectResource(upstream: DataSource.Factory): DataSource {
        val cached = this
        return object : DataSource {
            private val listeners = linkedSetOf<TransferListener>()
            private val direct = lazy(LazyThreadSafetyMode.NONE) {
                upstream.createDataSource().also { source -> listeners.forEach(source::addTransferListener) }
            }
            private var source = cached
            private var release: (() -> Unit)? = null

            override fun addTransferListener(transferListener: TransferListener) {
                if (!listeners.add(transferListener)) return
                cached.addTransferListener(transferListener)
                if (direct.isInitialized()) direct.value.addTransferListener(transferListener)
            }

            override fun getUri() = source.uri

            override fun getResponseHeaders() = source.responseHeaders

            override fun open(dataSpec: DataSpec): Long {
                val resource = (dataSpec.customData as? TrackRegistry.Resolution)?.cacheResource
                source = if (resource?.bypassesCache == true) {
                    release = resource.upgradeFallbackKey?.let { retainResource(it) }
                    direct.value
                } else {
                    release = dataSpec.key?.let { retainResource(it, resource?.upgradeFallbackKey) }
                    cached
                }
                return source.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int) = source.read(buffer, offset, length)

            override fun close() {
                try {
                    source.close()
                } finally {
                    val held = release
                    release = null
                    held?.invoke()
                }
            }
        }
    }

    private fun mediaUpstreamFactory(
        context: Context,
        tagDownloadFailures: Boolean = false,
        transfer: Job? = null,
    ): DataSource.Factory {
        // 所有媒体网络读取走同一个边界：完整缓存被清理/淘汰后也不能绕过脚本使用历史直链。
        return DataSource.Factory {
            var playbackRead: PlaybackRead? = null
            val calls = Call.Factory { request ->
                mediaHttpClient.newCall(request).also { call ->
                    if (transfer != null) transfer.invokeOnCompletion { call.cancel() }
                    else playbackRead = PlaybackRead(call)
                }
            }
            val upstream = OkHttpDataSource.Factory(calls)
                .setUserAgent(USER_AGENT)
                .setContentTypePredicate { !isNonAudioResponseContentType(it) }
                .createDataSource()
            object : DataSource by upstream {
                private var resourceId: String? = null
                private var requestUrl: String? = null

                override fun getResponseHeaders() = upstream.responseHeaders

                override fun open(dataSpec: DataSpec): Long {
                    if (!LxScriptPool.hasEnabledScripts(context)) {
                        throw java.io.IOException(SourceResolver.NO_SOURCE_MESSAGE)
                    }
                    val id = audioResourceId(dataSpec.key.orEmpty())
                    if (id == null || !id.startsWith("lx:")) {
                        throw java.io.IOException("缓存资源已失效，请重新播放以通过当前音源解析")
                    }
                    resourceId = id
                    if (!tagDownloadFailures) return upstream.open(dataSpec)
                    requestUrl = dataSpec.uri.toString()
                    return try { upstream.open(dataSpec) }
                    catch (failure: IOException) { throw DownloadHttpTransferFailure(id, failure, requestUrl) }
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    playbackRead?.let { return it.read(upstream, buffer, offset, length) }
                    if (!tagDownloadFailures) return upstream.read(buffer, offset, length)
                    return try { upstream.read(buffer, offset, length) }
                    catch (failure: IOException) {
                        throw DownloadHttpTransferFailure(requireNotNull(resourceId), failure, requestUrl)
                    }
                }

                override fun close() {
                    playbackRead = null
                    upstream.close()
                }
            }
        }
    }

    // Media3 取消加载时会中断读取线程。响应头到达后，阻塞的正文读取也须立即释放对应的连接。
    private class PlaybackRead(private val call: Call) : AbstractInterruptibleChannel() {
        override fun implCloseChannel() = call.cancel()

        fun read(source: DataSource, buffer: ByteArray, offset: Int, length: Int): Int {
            var completed = false
            begin()
            try {
                return source.read(buffer, offset, length).also { completed = it > 0 }
            } finally {
                end(completed)
            }
        }
    }

    private fun DataSource.openAsInput(
        dataSpec: DataSpec,
        resource: AudioCacheResource,
        completeCacheHit: Boolean,
        bypassesCache: Boolean = false,
        onClose: () -> Unit,
    ): CachedAudioInput {
        val length = open(dataSpec)
        return CachedAudioInput(
            stream = OpenedDataSourceInputStream(this, onClose),
            resourceKey = resource.key,
            sourceIdentity = resource.sourceIdentity,
            actualQuality = resource.actualQuality,
            sourceQuality = resource.sourceQuality,
            contentLength = length.takeIf { it > 0L },
            completeCacheHit = completeCacheHit,
            bypassesCache = bypassesCache,
            // 完整缓存可能源自旧响应，不能因为本地数据损坏而排除现在的网络地址。
            requestUrl = if (completeCacheHit) null else dataSpec.uri.toString(),
        )
    }

    private fun AudioCacheResource.withMetadata(metadata: ContentMetadata): AudioCacheResource {
        val quality = SourceResolver.observedQuality(audioResourceId(key)) ?: metadata.string(META_VERIFIED_QUALITY) ?: actualQuality
        return copy(
            sourceUrl = metadata.string(META_SOURCE_URL) ?: sourceUrl ?: metadata.sourceUrl(),
            sourceIdentity = metadata.string(META_SOURCE_IDENTITY) ?: sourceIdentity,
            actualQuality = quality,
            sourceQuality = SourceResolver.verifiedSourceQuality(quality, sourceQuality ?: metadata.string(META_SOURCE_QUALITY)),
        )
    }

    private fun ContentMetadata.sourceUrl(): String? =
        string(META_SOURCE_URL) ?: ContentMetadata.getRedirectedUri(this)?.toString()
}

private fun ContentMetadata.string(key: String): String? =
    get(key, "")?.takeIf { it.isNotBlank() }

private fun ContentMetadata.recordingJson(): JSONObject? = string(META_RECORDING)?.let { json ->
    runCatching { JSONObject(json) }.getOrNull()
}

private fun ContentMetadata.recording(): OnlineSong? = OnlineSong.from(recordingJson())

/** 未记录类型的旧缓存沿用原 UID 规则，损坏的元数据不用于听书。 */
private fun ContentMetadata.matchesRecordingKind(chapter: Boolean): Boolean {
    val recording = string(META_RECORDING) ?: return true
    return runCatching { JSONObject(recording).optBoolean("isBookChapter", chapter) }.getOrDefault(false) == chapter
}

/** 索引与音频共用 Media3 元数据存储；无额外数据库、音频副本或跨来源分片合并。 */
internal class AudioCacheIndex(val cache: Cache, private val songs: CachedSongIndex? = null) {
    // 只索引物理键，不长期持有每首歌的 JSON。分片通知发生在 SimpleCache 锁内，
    // 回调只记脏键，不反向获取索引锁。实际查找仍以最新元数据和完整分片为准。
    private val dirty = HashSet<String>()
    private val byUid = HashMap<String, MutableList<String>>()
    private val titles = LinkedHashMap<String, String>()
    private var initialized = false
    private val byResource = lazy(LazyThreadSafetyMode.NONE) {
        val groups = HashMap<String, MutableList<String>>()
        for (key in titles.keys) audioResourceId(key)?.let { groups.update(it, key, true) }
        groups
    }
    private val byTitle = lazy(LazyThreadSafetyMode.NONE) {
        val groups = HashMap<String, MutableList<String>>()
        for (entry in titles.entries) {
            val title = cache.getContentMetadata(entry.key).recordingTitle(entry.key)
            if (title.isEmpty()) continue
            entry.setValue(title)
            groups.update(title, entry.key, true)
        }
        groups
    }

    fun changed(key: String) {
        if (key.startsWith(AUDIO_RESOURCE_PREFIX)) synchronized(dirty) { dirty.add(key) }
    }

    private fun ContentMetadata.recordingTitle(key: String): String {
        val name = songs?.nameOf(key, this) ?: recording()?.takeUnless { it.isBookChapter }?.name
        return SourceResolver.recordingTextKey(name)
    }

    // 同 UID 命中和听书不需要标题，音质回写才需要资源 ID。首次只按物理键归组。
    private fun refresh() {
        val keys = if (!initialized) {
            synchronized(dirty) { dirty.clear() }
            cache.keys
        } else synchronized(dirty) {
            if (dirty.isEmpty()) return
            dirty.toList().also { dirty.clear() }
        }
        for (key in keys) {
            if (!key.startsWith(AUDIO_RESOURCE_PREFIX)) continue
            val metadata = if (initialized) cache.getContentMetadata(key) else null
            val present = metadata == null || metadata.string(META_SOURCE_IDENTITY) != null
            val before = titles[key]
            val wasPresent = before != null
            if (present != wasPresent) {
                val end = key.lastIndexOf("?q=")
                if (end <= AUDIO_RESOURCE_PREFIX.length) continue
                byUid.update(key.substring(AUDIO_RESOURCE_PREFIX.length, end), key, present)
                if (byResource.isInitialized()) audioResourceId(key)?.let { byResource.value.update(it, key, present) }
            }
            val title = if (present && byTitle.isInitialized()) metadata?.recordingTitle(key).orEmpty() else ""
            if (present && before == title) continue
            if (!before.isNullOrEmpty()) byTitle.value.update(before, key, false)
            if (title.isNotEmpty()) byTitle.value.update(title, key, true)
            if (present) titles[key] = title else titles.remove(key)
        }
        initialized = true
    }

    private fun MutableMap<String, MutableList<String>>.update(group: String, key: String, add: Boolean) {
        if (add) getOrPut(group) { ArrayList(1) }.add(key)
        else get(group)?.let { keys ->
            keys.remove(key)
            if (keys.isEmpty()) remove(group)
        }
    }

    /** 预热只排除可能复用的录音，不在这里做完整性检查或发起升档。 */
    @Synchronized
    fun hasCandidate(song: OnlineSong): Boolean {
        refresh()
        return song.audioUid in byUid || (!song.isBookChapter && song.intervalSeconds > 0 &&
            SourceResolver.recordingTextKey(song.name) in byTitle.value)
    }

    private fun newResource(uid: String, resolved: SourceResolver.Resolved): AudioCacheResource {
        val quality = SourceResolver.observedQuality(resolved.resourceId) ?: resolved.quality
        val chapter = resolved.song.isBookChapter
        refresh()
        val keys = byUid[uid].orEmpty()
        // 实测规格可能修正源的错标，但同一文件的物理 key 不变。
        val verifiedKey = keys.firstOrNull { key ->
            audioResourceId(key) == resolved.resourceId &&
                cache.getContentMetadata(key).let { metadata ->
                    metadata.string(META_VERIFIED_QUALITY) == quality && metadata.matchesRecordingKind(chapter)
                }
        }
        val key = verifiedKey ?: run {
            val original = audioResourceKey(uid, quality, resolved.song.audioUid, resolved.resourceId)
            val scoped = "$original&book=$chapter"
            // 同号、同 URL 的两种内容不可共享片段。分流后即使原 key 被淘汰也继续用当前 key。
            if (scoped in keys || !cache.getContentMetadata(original).matchesRecordingKind(chapter)) scoped else original
        }
        val sourceQuality = SourceResolver.verifiedSourceQuality(
            quality, resolved.sourceQuality ?: cache.getContentMetadata(key).string(META_SOURCE_QUALITY),
        )
        return AudioCacheResource(key, resolved.url, resolved.song.uid, quality, sourceQuality)
    }

    @Synchronized
    fun register(
        uid: String, preferredQuality: String, resolved: SourceResolver.Resolved, current: AudioCacheResource? = null,
    ): AudioCacheResource {
        // 首次 open 失败释放写锁时，SimpleCache 会连同无分片的条目删除元数据。
        // 歌曲允许换源，章节只能来自原书。旧版按裸编号保存的音频无法证明所属书。
        val requested = if (resolved.song.isBookChapter) resolved.song.audioUid else uid
        val resource = current?.copy(sourceUrl = resolved.url, sourceIdentity = resolved.song.uid)
            ?: newResource(requested, resolved)
        if (resource.bypassesCache) return resource
        val metadata = ContentMetadataMutations()
            .set(META_SOURCE_URL, resolved.url)
            .set(META_SOURCE_IDENTITY, resource.sourceIdentity)
            .set(META_ACTUAL_QUALITY, resource.actualQuality)
            .apply { if (resource.sourceQuality != null) set(META_SOURCE_QUALITY, resource.sourceQuality) else remove(META_SOURCE_QUALITY) }
            .set(META_RECORDING, JSONObject().apply {
                // 保存实际文件对应的录音，而不是请求曲目；旧元数据缺失不推测回填。
                val song = resolved.song
                put("source", song.source)
                put("songmid", song.songmid)
                put("name", song.name)
                put("singer", song.singer)
                put("albumName", song.albumName)
                put("interval", song.interval)
                put("isBookChapter", song.isBookChapter)
                if (song.isBookChapter) put("albumId", song.albumId)
            }.toString())
        synchronized(cache) {
            if (cache.getContentMetadata(resource.key).pendingAudioDiscard) {
                // 刷新既有流的 URL 仍使用同一资源，新流不接触其分片。
                return if (current == null) resource.copy(bypassesCache = true) else resource
            }
            runCatching {
                cache.applyContentMetadataMutations(resource.key, metadata)
                changed(resource.key)
                songs?.changed(cache, resource.key)
                if (current == null) cache.applyContentMetadataMutations(audioCacheKey(requested, preferredQuality),
                    ContentMetadataMutations().remove(META_VERIFIED_QUALITY).set(META_ALIAS_RESOURCE, resource.key))
            }.onFailure { Log.d("AudioCacheStore", "缓存元数据写入失败：${resource.key}", it) }
        }
        return resource
    }

    enum class Match { Requested, VerifiedFallback, Playback }

    @Synchronized
    fun find(
        song: OnlineSong,
        preferredQuality: String,
        online: Boolean,
        excludedResources: Set<String> = emptySet(),
        match: Match = Match.Requested,
        excludedKey: String? = null,
    ): AudioCacheResource? {
        val playback = match == Match.Playback && !song.isBookChapter
        val verifiedFallback = match == Match.VerifiedFallback
        refresh()
        val ownKeys = byUid[song.audioUid].orEmpty()
        // 原 UID 的不完整资源也要恢复实测音质，避免后续网络解析重新相信源的错标。
        ownKeys.forEach { key ->
            val metadata = cache.getContentMetadata(key)
            if (!metadata.pendingAudioDiscard && key != excludedKey) restoreVerifiedQuality(audioResourceId(key), metadata)
        }
        val alias = cache.getContentMetadata(audioCacheKey(song.audioUid, preferredQuality)).string(META_ALIAS_RESOURCE)
        fun resource(key: String, crossSource: Boolean): AudioCacheResource? {
            if (key == excludedKey) return null
            val metadata = cache.getContentMetadata(key)
            if (metadata.pendingAudioDiscard) return null
            val id = audioResourceId(key)
            if (id in excludedResources || SourceResolver.isRejected(id)) return null
            val source = metadata.string(META_SOURCE_IDENTITY) ?: return null
            if (song.isBookChapter) {
                val actual = metadata.recording() ?: return null
                if (actual.audioUid != song.audioUid || actual.uid != source) return null
            }
            // 同平台的歌曲与章节可能共用编号。旧缓存无类型标记时保持原有命中规则。
            if (!crossSource && !metadata.matchesRecordingKind(song.isBookChapter)) return null
            if (crossSource && id == null) return null
            val verified = restoreVerifiedQuality(id, metadata)
            // 不把源声明的“无损/320k”扩散给其它曲目；须有解码器或文件探测的实测证据。
            if ((crossSource || verifiedFallback) && verified == null) return null
            val quality = verified ?: metadata.string(META_ACTUAL_QUALITY) ?: return null
            val sourceQuality = SourceResolver.verifiedSourceQuality(quality, metadata.string(META_SOURCE_QUALITY))
            // 原 UID 保留离线降级行为；跨曲目复用即使离线也不能把低音质当成请求音质。
            if ((crossSource || (online && !playback && !verifiedFallback)) &&
                !SourceResolver.sameQualityTier(preferredQuality, sourceQuality ?: quality)) return null
            val length = ContentMetadata.getContentLength(metadata)
            if (length <= 0L || !cache.isCached(key, 0L, length)) return null
            return AudioCacheResource(key, metadata.string(META_SOURCE_URL), source, quality, sourceQuality)
        }
        val ownFallback = if (verifiedFallback || playback) {
            // 优先实测最高档。同档区分母带与普通 HR，偏好别名只用于同档决胜。
            val best = ownKeys.asSequence().mapNotNull { resource(it, crossSource = false) }
                .maxWithOrNull(compareBy<AudioCacheResource> { SourceResolver.observedQuality(audioResourceId(it.key)) != null }
                    .thenBy { SourceResolver.qualityRank(it.actualQuality) }
                    .thenBy { (preferredQuality == "master") == (it.sourceQuality == "master") }
                    .thenBy { it.key == alias })
            if (verifiedFallback || best != null && SourceResolver.qualitySatisfies(preferredQuality, best.effectiveQuality)) {
                return best
            }
            best
        } else {
            // 下载和章节仍按所选档位命中，离线允许原 UID 的其它档位。
            var sameTierFallback: AudioCacheResource? = null
            var offlineFallback: AudioCacheResource? = null
            for (key in (listOfNotNull(alias) + ownKeys).distinct()) {
                val hit = resource(key, crossSource = false) ?: continue
                if (SourceResolver.sameQualityTier(preferredQuality, hit.effectiveQuality)) {
                    if (hit.sourceQuality == null || hit.sourceQuality == preferredQuality) return hit
                    if (sameTierFallback == null) sameTierFallback = hit
                } else if (offlineFallback == null) offlineFallback = hit
            }
            (sameTierFallback ?: offlineFallback)?.let { return it }
            null
        }
        if (song.isBookChapter || song.intervalSeconds <= 0) return ownFallback
        // 线性建堆，依次探测最高优先级的完整资源，保持跨别名的音质回填顺序。
        val matches = byTitle.value[SourceResolver.recordingTextKey(song.name)] ?: return ownFallback
        val candidates = PriorityQueue(matches.mapNotNull { key ->
            if (key in ownKeys) return@mapNotNull null
            val candidate = cache.getContentMetadata(key).recording() ?: return@mapNotNull null
            val delta = kotlin.math.abs(song.intervalSeconds.toLong() - candidate.intervalSeconds.toLong())
            if (candidate.intervalSeconds <= 0 || delta > 2) return@mapNotNull null
            val score = SourceResolver.alternativeScore(song, candidate) ?: return@mapNotNull null
            Candidate(key, score, delta)
        })
        while (candidates.isNotEmpty()) {
            resource(candidates.remove().key, crossSource = true)?.let { return it }
        }
        return ownFallback
    }

    private data class Candidate(val key: String, val score: Int, val durationDelta: Long) : Comparable<Candidate> {
        override fun compareTo(other: Candidate): Int = byRank.compare(this, other)

        companion object {
            private val byRank = compareByDescending(Candidate::score).thenBy(Candidate::durationDelta).thenBy(Candidate::key)
        }
    }

    private fun restoreVerifiedQuality(id: String?, metadata: ContentMetadata): String? =
        SourceResolver.observedQuality(id) ?: metadata.string(META_VERIFIED_QUALITY)?.also { quality ->
            if (id != null && SourceResolver.observedQuality(id) == null) SourceResolver.confirmQuality(id, quality)
        }

    /** 复用后请求 UID 已不同；实测音质属于资源本身，须同步所有指向它的物理条目。 */
    @Synchronized
    fun recordObservedQuality(resourceId: String, quality: String) {
        refresh()
        byResource.value[resourceId].orEmpty().forEach { key ->
            synchronized(cache) {
                val metadata = cache.getContentMetadata(key)
                if (!metadata.pendingAudioDiscard && metadata.string(META_SOURCE_IDENTITY) != null) {
                    cache.applyContentMetadataMutations(key, ContentMetadataMutations()
                        .set(META_VERIFIED_QUALITY, quality).set(META_ACTUAL_QUALITY, quality))
                    songs?.changed(cache, key)
                }
            }
        }
    }
}

private fun songCacheUid(key: String): String? {
    if (!key.startsWith(AUDIO_RESOURCE_PREFIX)) return null
    return key.removePrefix(AUDIO_RESOURCE_PREFIX).substringBefore("?q=", "")
        .takeIf { it.isNotBlank() && !it.startsWith("book:") }
}

/** 调用方持有缓存锁。只回收同一普通歌曲、两边均完整且已实测的不同音质版本。 */
internal fun Cache.isVerifiedUpgrade(lowerKey: String, betterKey: String): Boolean {
    val uid = songCacheUid(lowerKey) ?: return false
    if (uid != songCacheUid(betterKey)) return false
    fun rank(key: String): Int? {
        val id = audioResourceId(key) ?: return null
        val metadata = getContentMetadata(key)
        val quality = metadata.string(META_VERIFIED_QUALITY) ?: return null
        val length = ContentMetadata.getContentLength(metadata)
        // 旧记录可以继续读取，但不能以缺失或损坏的类型信息为依据删除另一个文件。
        val recording = metadata.string(META_RECORDING) ?: return null
        if (runCatching { JSONObject(recording).optBoolean("isBookChapter", true) }.getOrDefault(true)) return null
        if (metadata.pendingAudioDiscard || metadata.string(META_SOURCE_IDENTITY) == null ||
            length <= 0 || !isCached(key, 0, length) ||
            SourceResolver.isRejected(id) || (SourceResolver.observedQuality(id) ?: quality) != quality) return null
        return SourceResolver.qualityRank(quality).takeIf { it >= 0 }
    }
    return (rank(betterKey) ?: return false) > (rank(lowerKey) ?: return false)
}

/** 列表只展示这首歌自己完整落盘的版本。对外发布的快照不包含 URL 和录音信息。 */
internal class CachedSongIndex(
    private val scope: CoroutineScope,
    private val tracker: (Cache) -> DynamicCacheEvictor? = { null },
) {
    internal data class Entry(val uid: String, val quality: AudioQualityBadge?, val rank: Int)

    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val pending = HashSet<String>()
    // 列表扫描时已解析过录音。复用同一份不可变元数据的曲名，旧快照不参与判断。
    private data class CompleteFile(val entry: Entry, val metadata: ContentMetadata, val name: String)
    private val complete = ConcurrentHashMap<String, CompleteFile>()
    private val deferredRemoval = HashMap<String, String>()
    private val snapshot = MutableStateFlow<Map<String, Entry>>(emptyMap())
    val songs = snapshot.asStateFlow()

    fun nameOf(key: String, metadata: ContentMetadata): String? =
        complete[key]?.takeIf { it.metadata === metadata }?.name

    fun load(cache: Cache) = scope.launch(worker) {
        complete.clear()
        deferredRemoval.clear()
        update(cache, cache.keys, initial = true)
    }

    // 分片回调在 Media3 锁内执行。只合并物理键，清空和淘汰也按实际剩余分片复核。
    fun changed(cache: Cache, key: String) {
        if (!key.startsWith(AUDIO_RESOURCE_PREFIX)) return
        synchronized(pending) {
            if (!pending.add(key) || pending.size > 1) return
        }
        scope.launch(worker) {
            delay(80)
            val keys = synchronized(pending) { pending.toList().also { pending.clear() } }
            update(cache, keys)
        }
    }

    private fun update(cache: Cache, keys: Collection<String>, initial: Boolean = false) {
        var modified = initial
        for (key in keys) {
            if (!key.startsWith(AUDIO_RESOURCE_PREFIX)) continue
            val file = read(cache, key)
            val old = if (file == null) complete.remove(key) else complete.put(key, file)
            if (file?.entry != old?.entry) modified = true
        }
        val evictor = tracker(cache)
        if (modified) {
            val best = HashMap<String, Entry>(complete.size)
            deferredRemoval.clear()
            for (file in complete.values) {
                val entry = file.entry
                val other = best[entry.uid]
                if (other == null || entry.rank > other.rank) best[entry.uid] = entry
            }
            snapshot.value = best
            if (evictor != null && best.size < complete.size) {
                val winners = HashMap<String, String>()
                for ((key, file) in complete) {
                    val entry = file.entry
                    if (entry === best[entry.uid]) winners[entry.uid] = key
                }
                for ((key, file) in complete) {
                    val entry = file.entry
                    if (entry.rank >= 0 && entry.rank < best.getValue(entry.uid).rank) {
                        deferredRemoval[key] = winners.getValue(entry.uid)
                    }
                }
            }
        }
        // 播放或下载占用的旧版本等到释放后再尝试，不在分片回调内递归删除。
        if (evictor != null && deferredRemoval.isNotEmpty()) {
            deferredRemoval.entries.removeAll { (lower, better) ->
                (modified || lower in keys) && evictor.discardSuperseded(cache, lower, better)
            }
        }
    }

    private fun read(cache: Cache, key: String): CompleteFile? {
        val uid = songCacheUid(key) ?: return null
        val metadata = cache.getContentMetadata(key)
        val length = ContentMetadata.getContentLength(metadata)
        if (metadata.pendingAudioDiscard || length <= 0 || !cache.isCached(key, 0, length) ||
            metadata.string(META_SOURCE_IDENTITY) == null) return null
        val recording = metadata.recordingJson()
        if (recording?.optBoolean("isBookChapter") == true) return null
        val verified = metadata.string(META_VERIFIED_QUALITY)
        val quality = verified?.let { qualityBadgeForCapabilities(listOf(it)) }
        val entry = Entry(uid, quality, verified?.let(SourceResolver::qualityRank) ?: -1)
        return CompleteFile(entry, metadata, recording?.optString("name").orEmpty())
    }
}

internal data class PlaybackQualityRequest(
    val preferred: String,
    val allowSwitch: Boolean = MeloraSettings.autoSwitchSource.value,
    private val revision: Long = MeloraSettings.playbackRevision,
) {
    private val target get() = "$preferred|$allowSwitch|$revision"

    fun isCurrent(context: Context) = this == PlaybackQualityRequest(NetworkState.playQuality(context))

    fun recentlyFailed(metadata: ContentMetadata, now: Long = System.currentTimeMillis()): Boolean {
        if (metadata.string(META_UPGRADE_TARGET) != target) return false
        // 旧缓存没有记录失败类型，允许它尽早重新确认一次。
        val backoff = metadata.get(META_UPGRADE_BACKOFF, UPGRADE_TIMEOUT_BACKOFF_MS)
        return now - metadata.get(META_UPGRADE_FAILED_AT, 0L) in 0L until backoff
    }

    // 升档时限只限制本次起播等待，短暂退避防止连续点播反复卡住。
    fun failureMetadata(now: Long = System.currentTimeMillis(), timedOut: Boolean = false) = ContentMetadataMutations()
        .set(META_UPGRADE_TARGET, target)
        .set(META_UPGRADE_FAILED_AT, now)
        .set(META_UPGRADE_BACKOFF, if (timedOut) UPGRADE_TIMEOUT_BACKOFF_MS else TimeUnit.HOURS.toMillis(6))
}

internal data class AudioCacheResource(
    val key: String,
    val sourceUrl: String?,
    val sourceIdentity: String,
    val actualQuality: String,
    val sourceQuality: String? = null,
    val bypassesCache: Boolean = false,
    val upgradeFallbackKey: String? = null,
) {
    val effectiveQuality: String get() = SourceResolver.effectiveQuality(actualQuality, sourceQuality)
}

internal data class CachedAudioInput(
    val stream: InputStream,
    val resourceKey: String,
    val sourceIdentity: String,
    val actualQuality: String,
    val contentLength: Long?,
    val completeCacheHit: Boolean,
    val requestUrl: String?,
    val sourceQuality: String? = null,
    val bypassesCache: Boolean = false,
)

/** 仅包裹 HTTP upstream 的 open/read IOException；缓存 sink 与目标存储故障不会获得此标记。 */
internal class DownloadHttpTransferFailure(
    val resourceId: String,
    cause: IOException,
    val requestUrl: String? = null,
) : IOException(cause.message ?: "HTTP 音频传输失败", cause) {
    val expired = cause is HttpDataSource.InvalidResponseCodeException && cause.indicatesExpiredMediaUrl()
}

private class OpenedDataSourceInputStream(
    private val dataSource: DataSource,
    private val onClose: () -> Unit,
) : InputStream() {
    private val singleByte = ByteArray(1)
    private var closed = false

    override fun read(): Int {
        val read = read(singleByte, 0, 1)
        return if (read == -1) -1 else singleByte[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        dataSource.read(buffer, offset, length)

    override fun close() {
        if (closed) return
        closed = true
        try { dataSource.close() } finally { onClose() }
    }
}

/** 额度耗尽时结束当前磁盘分片，让数据源继续向播放器或下载器传输。 */
internal class AudioCacheSink(
    private val sink: DataSink,
    private val tracker: DynamicCacheEvictor,
    private val onFull: () -> Unit = {},
) : DataSink {
    private var opened = false
    private var reservedEnd = 0L

    override fun open(dataSpec: DataSpec) {
        val fallback = when (val data = dataSpec.customData) {
            is TrackRegistry.Resolution -> data.upgradeFallbackKey
            is AudioCacheResource -> data.upgradeFallbackKey
            else -> null
        }
        // 升档时两份文件要同时容纳。按绝对偏移预留，避免 Range 重开和后台补齐重复计入已写分片。
        reservedEnd = if (fallback == null) 0L else tracker.trackedBytes(fallback) + dataSpec.position
        if (!canFit(dataSpec.length.coerceAtLeast(1L))) {
            onFull()
            return
        }
        opened = true
        sink.open(dataSpec)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!opened) return
        if (canFit(length.toLong())) {
            sink.write(buffer, offset, length)
            if (reservedEnd != 0L) reservedEnd += length
        } else {
            onFull()
            close()
        }
    }

    // 未知总长或中途下调额度时，只停落盘，不打断上游读取。
    private fun canFit(length: Long) = tracker.canWrite(if (reservedEnd == 0L) 0L else reservedEnd + length)

    override fun close() {
        if (!opened) return
        opened = false
        sink.close()
    }
}

/** 前台播放不能等待后台 CacheWriter 的 hole lock；下载/补齐则必须阻塞以复用已有分片。 */
internal fun cacheDataSourceFlags(blockOnCache: Boolean): Int =
    CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR or
        if (blockOnCache) CacheDataSource.FLAG_BLOCK_ON_CACHE else 0

/** 历史兼容的逻辑播放 URI。 */
internal fun audioCacheKey(uid: String, quality: String): String =
    "melora://song/$uid?q=$quality"

private const val AUDIO_RESOURCE_PREFIX = "melora://audio/"

/** 实际落盘 key：即使同一歌曲/档位，编码或上游文件不同也绝不混写。 */
internal fun audioResourceKey(uid: String, actualQuality: String, sourceIdentity: String, resourceId: String): String {
    val encodedSource = URLEncoder.encode(sourceIdentity, Charsets.UTF_8.name())
    val encodedResource = URLEncoder.encode(resourceId, Charsets.UTF_8.name())
    return "$AUDIO_RESOURCE_PREFIX$uid?q=$actualQuality&src=$encodedSource&res=$encodedResource"
}

/** 复用既有 key 中的解析器身份，不改磁盘结构；旧缓存缺失身份时保持未知。 */
internal fun audioResourceId(key: String): String? =
    key.substringAfter("&res=", "").substringBefore('&').takeIf { it.isNotBlank() }?.let { encoded ->
        runCatching { java.net.URLDecoder.decode(encoded, Charsets.UTF_8.name()) }.getOrNull()
    }
