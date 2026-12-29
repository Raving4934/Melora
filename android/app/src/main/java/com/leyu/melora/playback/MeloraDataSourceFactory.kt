package com.leyu.melora.playback

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.leyu.melora.playback.local.CueTrack
import com.leyu.melora.playback.local.LocalMediaIoCoordinator
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalPlaybackDataSource
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

internal data class PlaybackSlotKey(val uid: String, val uri: String)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun MediaItem.playbackSlotKey() = PlaybackSlotKey(mediaId, localConfiguration?.uri?.toString().orEmpty())

/** 曲目注册表：MediaItem 的 melora:// 虚拟 URI 与真实曲目信息之间的桥梁。 */
object TrackRegistry {
    private val entries = ConcurrentHashMap<String, Entry>()
    private val nextPlaybackId = AtomicLong()
    private val periodIds = AtomicLong()

    internal fun createPeriodId(): Long = periodIds.incrementAndGet()

    class NetworkPlayback internal constructor(
        internal val confirmation: LxScriptPool.PlaybackConfirmation,
    ) {
        @Volatile internal var firstNetworkByteMs: Long? = null
    }

    internal data class Resolution(
        val quality: String,
        val resourceId: String?,
        val requestedQuality: String? = null,
        val platform: String? = null,
        @Volatile var fromCompleteCache: Boolean = false,
        val localFile: LocalSong? = null,
        val downloadUri: String? = null,
        val sourceQuality: String? = null,
        internal val networkPlayback: NetworkPlayback? = null,
        val cacheResource: AudioCacheResource? = null,
        val localUri: String? = downloadUri ?: localFile?.uri,
        val cue: Boolean = false,
        val qualityRequest: PlaybackQualityRequest? = null,
        val upgradeTimedOut: Boolean = false,
    ) {
        val upgradeFallbackKey get() = cacheResource?.upgradeFallbackKey
        @Volatile var decodedSource: AudioSpecification? = null
    }
    private class Entry {
        @Volatile var track: UiTrack? = null
        @Volatile var localArtwork: Pair<String, String>? = null
        val slots = ConcurrentHashMap<String, Slot>()
    }

    internal sealed interface NextSource {
        fun isCurrent(): Boolean = true

        data class Alternative(val quality: String, val source: SourceResolver.Resolved, val generation: Long) : NextSource {
            override fun isCurrent() = generation == SourceResolver.cacheGeneration && !SourceResolver.isRejected(source.resourceId)
        }

        data object SkipLocal : NextSource
        data class Retry(val resources: Set<String>, val urls: Set<String>) : NextSource
    }

    internal class Slot(private val key: PlaybackSlotKey) {
        @Volatile var resolution: Resolution? = null
            private set
        @Volatile var excludedLocalUris = emptySet<String>()
            private set

        private var activePeriod = 0L
        private var firstAllowedPeriod = 0L
        private var sourcePlan: NextSource? = null

        @Synchronized
        fun beginPeriod(period: Long): NextSource? {
            if (period < maxOf(activePeriod, firstAllowedPeriod) || slot(key) !== this) throw retiredPeriod()
            // 已开期的重试留下原条件，新期只采用自己预约的换源。
            if (period > activePeriod && activePeriod >= firstAllowedPeriod) sourcePlan = null
            activePeriod = period
            return sourcePlan?.takeIf(NextSource::isCurrent)
        }

        /** 断网暂停的是同一次换源。重建播放期时保留已排除的资源和仍适用的候选。 */
        @Synchronized
        fun resumeSourcePlan(expected: Resolution?, alternativeQuality: String?): Boolean {
            if (slot(key) !== this || resolution !== expected) return false
            val plan = sourcePlan ?: return true
            if (plan.isCurrent() && (plan !is NextSource.Alternative || plan.quality == alternativeQuality)) {
                firstAllowedPeriod = periodIds.get() + 1
            } else sourcePlan = null
            return true
        }

        @Synchronized
        fun requirePeriod(period: Long) {
            if (activePeriod != period || period < firstAllowedPeriod || slot(key) !== this) throw retiredPeriod()
        }

        fun publish(period: Long, value: Resolution?) {
            synchronized(this) {
                requirePeriod(period)
                if (resolution === value) return
                resolution = value
            }
            notifyResolution()
        }

        /** 本地检查、网络候选都可能晚到。核对同一次打开，再一次性撤销旧读取并安排新来源。 */
        fun reselect(expected: Resolution, next: NextSource? = null): Boolean {
            val uri = if (next === NextSource.SkipLocal) expected.localUri ?: return false else null
            val alias = uri?.let { LocalMediaStore.findByUri(it)?.uri }
            synchronized(this) {
                if (slot(key) !== this || resolution !== expected || next?.isCurrent() == false) return false
                if (uri != null) excludedLocalUris = excludedLocalUris + listOfNotNull(uri, alias)
                firstAllowedPeriod = periodIds.get() + 1
                sourcePlan = next
                resolution = null
            }
            notifyResolution()
            return true
        }

        /** 查询与真正开流之间整曲可能被清理。只修正同一播放期，不覆盖下一项或新的 seek。 */
        fun markNetworkRead(expected: Resolution) {
            synchronized(this) {
                if (resolution !== expected || !expected.fromCompleteCache) return
                expected.fromCompleteCache = false
            }
            notifyResolution()
        }

        private fun notifyResolution() {
            if (slot(key) === this) resolvedListeners.forEach { it(key.uid) }
        }

        private fun retiredPeriod() = InterruptedIOException("播放期已替换")

        @Synchronized
        fun resetLocalFailures() { excludedLocalUris = emptySet() }
    }

    private val resolvedListeners = CopyOnWriteArrayList<(String) -> Unit>()
    private val artworkListeners = CopyOnWriteArrayList<(String, String) -> Unit>()

    fun register(track: UiTrack) {
        // 下载地址属于具体播放条目。重复出现的同一歌曲仍共享目录资料。
        entries.computeIfAbsent(track.audioUid) { Entry() }.track =
            if (track.downloadUri == null) track else track.copy(downloadUri = null)
    }

    fun registerAll(list: List<UiTrack>) {
        list.forEach { register(it) }
    }

    internal fun registerSlot(key: PlaybackSlotKey): Slot =
        entries.computeIfAbsent(key.uid) { Entry() }.slots.computeIfAbsent(key.uri) { Slot(key) }

    internal fun slot(key: PlaybackSlotKey): Slot? = entries[key.uid]?.slots?.get(key.uri)

    internal fun slot(uid: String, itemUri: Uri?): Slot? =
        itemUri?.let { slot(PlaybackSlotKey(uid, it.toString())) }

    fun get(uid: String): UiTrack? = entries[uid]?.track

    @androidx.annotation.OptIn(UnstableApi::class)
    internal fun get(item: MediaItem): UiTrack? = get(item.mediaId)?.let { track ->
        item.downloadedAudioUri()?.let { track.copy(downloadUri = it) } ?: track
    }

    fun clear() = entries.clear()

    internal fun forget(uids: Collection<String>) {
        uids.forEach { entries.remove(it) }
    }

    internal fun forgetSlots(keys: Collection<PlaybackSlotKey>) {
        keys.forEach { entries[it.uid]?.slots?.remove(it.uri) }
    }

    internal fun resolved(uid: String, itemUri: Uri?): Resolution? = slot(uid, itemUri)?.resolution

    internal fun cacheResourceFor(uid: String, itemUri: Uri?): AudioCacheResource? =
        resolved(uid, itemUri)?.takeUnless { it.fromCompleteCache }?.cacheResource

    fun onResolved(listener: (String) -> Unit) {
        resolvedListeners.add(listener)
    }

    fun removeResolvedListener(listener: (String) -> Unit) {
        resolvedListeners.remove(listener)
    }

    fun onArtwork(listener: (String, String) -> Unit) {
        artworkListeners.add(listener)
    }

    fun removeArtworkListener(listener: (String, String) -> Unit) {
        artworkListeners.remove(listener)
    }

    /** 解析期间允许更新其他资料。已有新图或曲目已离队时丢弃过期结果。 */
    internal fun updateArtwork(expected: UiTrack, url: String): String? {
        val uid = expected.audioUid
        val entry = entries[uid] ?: return null
        val track = entry.track ?: return null
        if (track.artwork != expected.artwork) return null
        if (track.artwork == url) return url
        entry.track = track.copy(artwork = url)
        if (entries[uid] !== entry) return null
        artworkListeners.forEach { it(uid, url) }
        return url
    }

    internal fun localArtwork(uid: String, localUri: String?): String? =
        entries[uid]?.localArtwork?.takeIf { it.first == localUri }?.second

    internal fun updateLocalArtwork(uid: String, localUri: String, url: String?) {
        val entry = entries[uid] ?: return
        val previous = entry.localArtwork
        if (url == null && previous?.first != localUri) return
        val updated = url?.let { localUri to it }
        if (previous == updated) return
        entry.localArtwork = updated
        if (entries[uid] === entry) artworkListeners.forEach { it(uid, url ?: entry.track?.artwork.orEmpty()) }
    }

    // 队列可以重复出现同一首歌，每次建项单独标记，以区分实际播放与另一项预读。
    fun songUri(uid: String, downloadUri: String? = null): Uri =
        Uri.Builder().scheme("melora").authority("song").appendPath(uid)
            .appendQueryParameter("play", nextPlaybackId.incrementAndGet().toString())
            .apply { if (downloadUri != null) appendQueryParameter("download", downloadUri) }
            .build().also { registerSlot(PlaybackSlotKey(uid, it.toString())) }

    val LOCAL_RESOURCE_IDS = setOf("local", "localmedia")
}

internal fun Uri.downloadedAudioUri(): String? =
    if (scheme == "melora" && authority == "song" && encodedQuery?.contains("&download=") == true) getQueryParameter("download")
        ?.takeIf { it.startsWith("file:") || it.startsWith("content:") } else null

@androidx.annotation.OptIn(UnstableApi::class)
internal fun MediaItem.downloadedAudioUri(): String? = localConfiguration?.uri?.downloadedAudioUri()

/** Media3 每个 ProgressiveMediaPeriod 新建数据源，重开时沿用 seekMap 所属的文件。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackResourceSelection(
    private val select: (Uri, Long) -> TrackRegistry.Resolution,
    private val refreshUrl: (Uri, Long, TrackRegistry.Resolution) -> TrackRegistry.Resolution?,
) {
    private class Selection(val uri: Uri, var resolution: TrackRegistry.Resolution) {
        var refreshed = false
    }

    private val period = TrackRegistry.createPeriodId()
    private var selected: Selection? = null

    fun resolve(spec: DataSpec): DataSpec {
        val uri = spec.uri
        if (uri.scheme != "melora") return spec
        val resolution = (selected?.takeIf { it.uri == uri }
            ?: Selection(uri, select(uri, period)).also { selected = it }).resolution
        return resolution.cacheResource?.let { AudioCacheStore.applyToDataSpec(it, spec, resolution) }
            ?: spec.buildUpon().setUri(checkNotNull(resolution.localUri).toUri()).setKey(null).setCustomData(resolution).build()
    }

    fun refresh(spec: DataSpec): Boolean {
        val current = selected?.takeIf { it.uri == spec.uri && !it.refreshed } ?: return false
        val currentKey = current.resolution.cacheResource?.key ?: return false
        current.refreshed = true
        val refreshed = refreshUrl(current.uri, period, current.resolution) ?: return false
        if (refreshed.cacheResource?.key != currentKey) return false
        current.resolution = refreshed
        return true
    }
}

/**
 * 播放数据源工厂：把 melora:// 虚拟地址在打开时解析为真实流媒体地址。
 * 运行于 ExoPlayer 加载线程，脚本解析与跨平台换源在 SourceResolver 内完成。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MeloraDataSourceFactory(context: Context, base: DataSource.Factory) : DataSource.Factory {
    private val appContext = context.applicationContext
    private val baseFactory = base

    override fun createDataSource(): DataSource {
        val selection = PlaybackResourceSelection(::selectResource, ::refreshResource)
        // 本地文件读租约覆盖 open 到 close，网络读取继续走同一缓存。
        val upstream = LocalMediaIoCoordinator.wrap(
            LocalPlaybackDataSource(appContext, DefaultDataSource(appContext, baseFactory.createDataSource())),
            appContext,
        )
        return PlaybackDataDiagnostics(upstream, resolve = selection::resolve, refresh = selection::refresh)
    }

    private fun selectResource(uri: Uri, period: Long): TrackRegistry.Resolution {
        val uid = uri.pathSegments.lastOrNull() ?: throw IOException("无效曲目地址")
        val track = TrackRegistry.get(uid) ?: throw IOException("曲目信息缺失")
        val slot = TrackRegistry.slot(uid, uri) ?: throw IOException("播放条目已失效")
        val next = slot.beginPeriod(period)
        val resolution = try {
            select(slot, uri, track, period, next)
        } catch (failure: SourceResolver.PlaybackUnavailable) {
            // 断网时可能连首个播放地址都没有解析到，此时播放槽还没有资源标识。
            if (NetworkState.isConnected(appContext)) throw failure
            throw DataSourceException(failure, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        slot.publish(period, resolution)
        return resolution
    }

    private fun select(
        slot: TrackRegistry.Slot,
        uri: Uri,
        track: UiTrack,
        period: Long,
        next: TrackRegistry.NextSource?,
    ): TrackRegistry.Resolution {
        uri.downloadedAudioUri()?.let { chosen ->
            return resolvedDownload(chosen, DownloadCenter.savedFile(track.audioUid, chosen)?.sourceQuality)
        }

        // 纯本地曲目由 ID 明确指定，不能因同名/同 UID 下载记录或网络解析跨版本。
        if (track.source == LocalSong.SOURCE) {
            val local = LocalMediaStore.matchTrack(track)
            val localUri = track.explicitLocalResourceUri(local)
                ?: throw FileNotFoundException("本地文件不存在或索引已失效")
            val cue = if (local != null) local.cue else CueTrack.fromJson(track.raw)
            return TrackRegistry.Resolution(local?.playbackQuality ?: "local", "localmedia",
                localFile = local, localUri = localUri, cue = cue != null)
        }

        val song = OnlineSong.from(track.raw) ?: throw IOException("曲目信息缺失")
        if (next is TrackRegistry.NextSource.Alternative) return resolvedNetwork(slot, period, song, next.quality, next.source)
        val retry = next as? TrackRegistry.NextSource.Retry
        val excluded = slot.excludedLocalUris
        fun isExcluded(address: String?): Boolean =
            address != null && (address in excluded || LocalMediaStore.findByUri(address)?.uri in excluded)
        val savedDownload = DownloadCenter.saved(song.audioUid)?.takeUnless { isExcluded(it.savedUri) }
        val localMatch = LocalMediaStore.matchSong(song, excluded)
        // 本地文件优先；已有下载则需要实测规格证明本地版本更好。
        val preferLocalMatch = localMatch != null &&
            savedDownload?.audioSpec?.let { LocalMediaStore.isHigherQuality(localMatch, it) } == true
        if (savedDownload != null && !preferLocalMatch) {
            val local = Downloader.downloadedUri(appContext, savedDownload)
            if (local == null) {
                val message = "本地文件不存在或目录权限已失效"
                slot.requirePeriod(period)
                DownloadCenter.failed(savedDownload.id, message, expectedSaved = savedDownload)
                // 只有可定位的原地址才能让错误处理区分永久删除与暂时失权。
                savedDownload.savedUri?.let { previousUri ->
                    slot.publish(period, TrackRegistry.Resolution("local", "local", downloadUri = previousUri))
                    throw FileNotFoundException("$message，请检查下载目录")
                }
            } else if (!isExcluded(local.toString())) {
                val originalQuality = savedDownload.sourceQuality.takeIf { local.toString() == savedDownload.savedUri }
                return resolvedDownload(local.toString(), originalQuality)
            }
        }
        if (localMatch != null) {
            return TrackRegistry.Resolution(localMatch.playbackQuality, "localmedia", localFile = localMatch)
        }
        val request = PlaybackQualityRequest(NetworkState.playQuality(appContext))
        val rejected = retry?.resources.orEmpty()
        fun cached() = AudioCacheStore.cachedPlaybackResource(appContext, song, request.preferred, rejected)
        val fallback = cached()
        if (fallback != null && (song.isBookChapter || retry != null ||
                SourceResolver.qualitySatisfies(request.preferred, fallback.effectiveQuality) ||
                !AudioCacheStore.shouldUpgrade(appContext, fallback.key, request))) {
            return fallback.cachedResolution(request.preferred)
        }

        // 只有真正开始网络解析时才撤销历史结果，避免缓存直读闪现“正在解析”。
        slot.publish(period, null)
        suspend fun resolve(baseline: String?) = SourceResolver.resolve(
            context = appContext,
            song = song,
            preferredQuality = request.preferred,
            allowSwitch = request.allowSwitch,
            excludedResources = rejected,
            excludedUrls = retry?.urls.orEmpty(),
            upgradeFrom = baseline,
        )
        if (fallback != null) {
            var timedOut = false
            val better = try {
                runBlocking { resolve(fallback.effectiveQuality) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (interrupted: InterruptedException) {
                throw interrupted
            } catch (failure: Exception) {
                timedOut = failure is SourceResolver.UpgradeTimedOut
                null
            }
            slot.requirePeriod(period)
            if (better != null) {
                return resolvedNetwork(slot, period, song, request.preferred, better, request, fallback.key)
            }
            // 升级期间可能清空或淘汰缓存，也可能有更高档文件刚刚补齐。
            cached()?.let { current ->
                slot.requirePeriod(period)
                if (!SourceResolver.qualitySatisfies(request.preferred, current.effectiveQuality)) {
                    AudioCacheStore.rememberDowngrade(appContext, current.key, request, timedOut)
                }
                return current.cachedResolution(request.preferred)
            }
        }
        val resolved = runBlocking { resolve(null) }
        return resolvedNetwork(slot, period, song, request.preferred, resolved, request.takeUnless { song.isBookChapter })
    }

    private fun AudioCacheResource.cachedResolution(preferred: String) = TrackRegistry.Resolution(
        actualQuality, audioResourceId(key), preferred, sourceIdentity.substringBefore('_'),
        fromCompleteCache = true, sourceQuality = sourceQuality, cacheResource = this,
    )

    private fun refreshResource(uri: Uri, period: Long, current: TrackRegistry.Resolution): TrackRegistry.Resolution? {
        // 升级链接已过期时交给新播放期回退整曲，不能把另一个文件接在当前字节偏移上。
        if (current.upgradeFallbackKey?.let { AudioCacheStore.isComplete(appContext, it) } == true) return null
        val uid = uri.lastPathSegment ?: return null
        val slot = TrackRegistry.slot(uid, uri) ?: return null
        val resource = current.cacheResource ?: return null
        val url = resource.sourceUrl ?: return null
        val id = current.resourceId?.takeIf { it.startsWith("lx:") } ?: return null
        val song = OnlineSong.from(TrackRegistry.get(uid)?.raw) ?: return null
        slot.requirePeriod(period)
        SourceResolver.invalidateUrl(url)
        val preferred = current.requestedQuality ?: resource.sourceQuality ?: resource.actualQuality
        val source = runBlocking {
            recoverableOrNull {
                SourceResolver.resolve(
                    appContext, song, preferred,
                    allowSwitch = MeloraSettings.autoSwitchSource.value,
                    excludedUrls = setOf(url),
                    requiredResourceId = id,
                )
            }
        } ?: return null
        slot.requirePeriod(period)
        val refreshed = current.copy(
            cacheResource = AudioCacheStore.registerResolved(appContext, song.uid, preferred, source, current = resource),
            fromCompleteCache = false,
            networkPlayback = current.networkPlayback ?: source.playbackConfirmation?.let { TrackRegistry.NetworkPlayback(it) },
        )
        slot.publish(period, refreshed)
        return refreshed
    }

    private fun resolvedNetwork(
        slot: TrackRegistry.Slot,
        period: Long,
        song: OnlineSong,
        preferredQuality: String,
        resolved: SourceResolver.Resolved,
        request: PlaybackQualityRequest? = null,
        fallbackKey: String? = null,
    ): TrackRegistry.Resolution {
        slot.requirePeriod(period)
        val resource = AudioCacheStore.registerResolved(appContext, song.uid, preferredQuality, resolved)
        if (!resource.bypassesCache && AudioCacheStore.isComplete(appContext, resource.key)) {
            return resource.cachedResolution(preferredQuality)
        }
        return TrackRegistry.Resolution(
            resource.actualQuality, resolved.resourceId, preferredQuality, resolved.song.source,
            sourceQuality = resource.sourceQuality,
            networkPlayback = resolved.playbackConfirmation?.let { TrackRegistry.NetworkPlayback(it) },
            cacheResource = if (fallbackKey == null) resource else resource.copy(upgradeFallbackKey = fallbackKey),
            qualityRequest = request,
            upgradeTimedOut = resolved.upgradeTimedOut,
        )
    }

    private fun resolvedDownload(uri: String, sourceQuality: String?) = TrackRegistry.Resolution(
        "local", "local", localFile = LocalMediaStore.findByUri(uri), downloadUri = uri, sourceQuality = sourceQuality,
    )
}
