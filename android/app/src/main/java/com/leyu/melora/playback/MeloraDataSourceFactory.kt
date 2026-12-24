package com.leyu.melora.playback

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.leyu.melora.playback.local.LocalMediaIoCoordinator
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalPlaybackDataSource
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking

/** 曲目注册表：MediaItem 的 melora:// 虚拟 URI 与真实曲目信息之间的桥梁。 */
object TrackRegistry {
    private val entries = ConcurrentHashMap<String, Entry>()
    private val nextPlaybackId = AtomicLong()

    class NetworkPlayback internal constructor(
        internal val itemUri: Uri,
        internal val confirmation: LxScriptPool.PlaybackConfirmation,
    ) {
        @Volatile internal var firstNetworkByteMs: Long? = null
    }

    internal data class Resolution(
        val quality: String,
        val resourceId: String?,
        val requestedQuality: String? = null,
        val platform: String? = null,
        val fromCompleteCache: Boolean = false,
        val localFile: LocalSong? = null,
        val downloadUri: String? = null,
        val sourceQuality: String? = null,
        internal val networkPlayback: NetworkPlayback? = null,
        val cacheResource: AudioCacheResource? = null,
        val itemUri: Uri? = null,
    ) {
        val localUri: String? get() = downloadUri ?: localFile?.uri
        @Volatile var decodedSource: AudioSpecification? = null
    }
    internal class Entry {
        @Volatile var track: UiTrack? = null
        @Volatile var localArtwork: Pair<String, String>? = null
        val resolution = AtomicReference<Resolution?>()
        private val localFailures = AtomicReference<Pair<String, Set<String>>?>()

        fun excludedLocalUris(itemUri: String): Set<String> =
            localFailures.get()?.takeIf { it.first == itemUri }?.second.orEmpty()

        fun rejectLocalUri(itemUri: String, uri: String) {
            val alias = LocalMediaStore.findByUri(uri)?.uri
            val _ = localFailures.updateAndGet { previous ->
                itemUri to (previous?.takeIf { it.first == itemUri }?.second.orEmpty() + listOfNotNull(uri, alias))
            }
        }

        fun resetLocalFailures(itemUri: String) {
            val _ = localFailures.updateAndGet { it?.takeUnless { it.first == itemUri } }
        }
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

    internal fun entry(uid: String): Entry? = entries[uid]

    fun get(uid: String): UiTrack? = entry(uid)?.track

    @androidx.annotation.OptIn(UnstableApi::class)
    internal fun get(item: MediaItem): UiTrack? = get(item.mediaId)?.let { track ->
        item.downloadedAudioUri()?.let { track.copy(downloadUri = it) } ?: track
    }

    fun clear() = entries.clear()

    internal fun forget(uids: Collection<String>) {
        uids.forEach { entries.remove(it) }
    }

    internal fun resolved(uid: String): Resolution? = entry(uid)?.resolution?.get()

    internal fun resolved(uid: String, itemUri: Uri?): Resolution? =
        resolved(uid)?.takeIf { it.itemUri == null || it.itemUri == itemUri }

    internal fun cacheResourceFor(uid: String, itemUri: Uri?): AudioCacheResource? =
        itemUri?.let { current -> resolved(uid, current)?.takeUnless { it.fromCompleteCache }?.cacheResource }

    /** 本地资源（下载文件或本地媒体文件）：播放层据此跳过网络预取/重试。 */
    fun isLocalResource(uid: String): Boolean = resolved(uid)?.resourceId in LOCAL_RESOURCE_IDS

    fun clearResolved(uid: String) {
        entry(uid)?.let { clearResolved(uid, it) }
    }

    internal fun clearResolved(uid: String, entry: Entry) {
        if (entry.resolution.getAndSet(null) != null && entries[uid] === entry) resolvedListeners.forEach { it(uid) }
    }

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

    fun updateArtwork(uid: String, url: String) {
        val entry = entry(uid) ?: return
        val track = entry.track ?: return
        if (track.artwork == url) return
        entry.track = track.copy(artwork = url)
        if (entries[uid] === entry) artworkListeners.forEach { it(uid, url) }
    }

    internal fun localArtwork(uid: String, localUri: String?): String? =
        entry(uid)?.localArtwork?.takeIf { it.first == localUri }?.second

    internal fun updateLocalArtwork(uid: String, localUri: String, url: String?) {
        val entry = entry(uid) ?: return
        val previous = entry.localArtwork
        if (url == null && previous?.first != localUri) return
        val updated = url?.let { localUri to it }
        if (previous == updated) return
        entry.localArtwork = updated
        if (entries[uid] === entry) artworkListeners.forEach { it(uid, url ?: entry.track?.artwork.orEmpty()) }
    }

    internal fun notifyResolved(
        uid: String, quality: String, resourceId: String?, requestedQuality: String? = null,
        platform: String? = null, fromCompleteCache: Boolean = false, localFile: LocalSong? = null,
        downloadUri: String? = null, sourceQuality: String? = null, networkPlayback: NetworkPlayback? = null,
        cacheResource: AudioCacheResource? = null, itemUri: Uri? = null,
        entry: Entry = entries.computeIfAbsent(uid) { Entry() },
    ): Resolution {
        val resolved = Resolution(quality, resourceId, requestedQuality, platform, fromCompleteCache,
            localFile, downloadUri, sourceQuality, networkPlayback, cacheResource, itemUri)
        entry.resolution.set(resolved)
        if (entries[uid] === entry) resolvedListeners.forEach { it(uid) }
        return resolved
    }

    // 队列可以重复出现同一首歌，每次建项单独标记，以区分实际播放与另一项预读。
    fun songUri(uid: String, downloadUri: String? = null): Uri =
        Uri.Builder().scheme("melora").authority("song").appendPath(uid)
            .appendQueryParameter("play", nextPlaybackId.incrementAndGet().toString())
            .apply { if (downloadUri != null) appendQueryParameter("download", downloadUri) }
            .build()

    val LOCAL_RESOURCE_IDS = setOf("local", "localmedia")
}

internal fun Uri.downloadedAudioUri(): String? =
    if (scheme == "melora" && authority == "song" && encodedQuery?.contains("&download=") == true) getQueryParameter("download")
        ?.takeIf { it.startsWith("file:") || it.startsWith("content:") } else null

@androidx.annotation.OptIn(UnstableApi::class)
internal fun MediaItem.downloadedAudioUri(): String? = localConfiguration?.uri?.downloadedAudioUri()

/**
 * 播放数据源工厂：把 melora:// 虚拟地址在打开时解析为真实流媒体地址。
 * 运行于 ExoPlayer 加载线程，脚本解析与跨平台换源在 SourceResolver 内完成。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MeloraDataSourceFactory(context: Context, base: DataSource.Factory) : DataSource.Factory {
    private val appContext = context.applicationContext
    private val baseFactory = base

    override fun createDataSource(): DataSource {
        lateinit var diagnostics: PlaybackDataDiagnostics
        val resolving = ResolvingDataSource(
            // 本地 file/content 读租约覆盖 open→close；http 仍直接走网络缓存链路。
            LocalMediaIoCoordinator.wrap(
                LocalPlaybackDataSource(appContext, DefaultDataSource(appContext, baseFactory.createDataSource())),
                appContext,
            ),
        ) { dataSpec -> resolve(dataSpec).also(diagnostics::resolved) }
        diagnostics = PlaybackDataDiagnostics(resolving)
        return diagnostics
    }

    private fun resolve(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (uri.scheme != "melora") return dataSpec
        val uid = uri.pathSegments.lastOrNull() ?: throw IOException("无效曲目地址")
        val entry = TrackRegistry.entry(uid) ?: throw IOException("曲目信息缺失")
        val track = entry.track ?: throw IOException("曲目信息缺失")

        uri.downloadedAudioUri()?.let { chosen ->
            return resolvedDownload(dataSpec, uid, entry, chosen.toUri(), DownloadCenter.savedFile(uid, chosen)?.sourceQuality)
        }

        // 纯本地曲目由 ID 明确指定，不能因同名/同 UID 下载记录或网络解析跨版本。
        if (track.source == LocalSong.SOURCE) {
            val local = LocalMediaStore.matchTrack(track)
            val localUri = track.explicitLocalResourceUri(local)
                ?: throw FileNotFoundException("本地文件不存在或索引已失效")
            val resolution = TrackRegistry.notifyResolved(uid, local?.playbackQuality ?: "local", "localmedia",
                localFile = local, itemUri = uri, entry = entry)
            return dataSpec.buildUpon().setUri(localUri.toUri()).setKey(null).setCustomData(resolution).build()
        }

        val song = OnlineSong.from(track.raw) ?: throw IOException("曲目信息缺失")
        val excluded = entry.excludedLocalUris(uri.toString())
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
                DownloadCenter.failed(savedDownload.id, message, expectedSaved = savedDownload)
                // 只有可定位的原地址才能让错误处理区分永久删除与暂时失权。
                savedDownload.savedUri?.let { previousUri ->
                    TrackRegistry.notifyResolved(uid, "local", "local", downloadUri = previousUri, itemUri = uri, entry = entry)
                    throw FileNotFoundException("$message，请检查下载目录")
                }
            } else if (!isExcluded(local.toString())) {
                val originalQuality = savedDownload.sourceQuality.takeIf { local.toString() == savedDownload.savedUri }
                return resolvedDownload(dataSpec, uid, entry, local, originalQuality)
            }
        }
        if (localMatch != null) {
            val resolution = TrackRegistry.notifyResolved(uid, localMatch.playbackQuality, "localmedia", localFile = localMatch, itemUri = uri, entry = entry)
            return dataSpec.buildUpon().setUri(localMatch.uri.toUri()).setKey(null).setCustomData(resolution).build()
        }
        // 兼容旧队列的q参数，但不再让它覆盖用户当前设置。
        val preferredQuality = NetworkState.playQuality(appContext)

        AudioCacheStore.cachedPlaybackResource(appContext, song, preferredQuality)?.let { cached ->
            TrackRegistry.notifyResolved(uid, cached.actualQuality, audioResourceId(cached.key), preferredQuality,
                cached.sourceIdentity.substringBefore('_'), fromCompleteCache = true, sourceQuality = cached.sourceQuality,
                cacheResource = cached, itemUri = uri, entry = entry)
            return AudioCacheStore.applyToDataSpec(cached, dataSpec)
        }

        // 确认本次未命中缓存后再撤销历史结果；不在切歌时清空已预加载的来源。
        // 先通知 UI 进入解析态，慢源等待期间不能继续显示上次的“缓存”。
        TrackRegistry.clearResolved(uid, entry)
        val resolved = runBlocking {
            SourceResolver.resolve(
                context = appContext,
                song = song,
                preferredQuality = preferredQuality,
                allowSwitch = MeloraSettings.autoSwitchSource.value,
            )
        }
        val resource = AudioCacheStore.registerResolved(appContext, song.uid, preferredQuality, resolved)
        val playback = resolved.playbackConfirmation?.let { TrackRegistry.NetworkPlayback(uri, it) }
        TrackRegistry.notifyResolved(uid, resource.actualQuality, resolved.resourceId, preferredQuality,
            resolved.song.source, sourceQuality = resource.sourceQuality, networkPlayback = playback,
            cacheResource = resource, itemUri = uri, entry = entry)
        val spec = AudioCacheStore.applyToDataSpec(resource, dataSpec)
        return if (playback == null) spec else spec.buildUpon().setCustomData(playback).build()
    }

    private fun resolvedDownload(
        spec: DataSpec, uid: String, entry: TrackRegistry.Entry, uri: Uri, sourceQuality: String?,
    ): DataSpec {
        val address = uri.toString()
        val resolution = TrackRegistry.notifyResolved(uid, "local", "local", localFile = LocalMediaStore.findByUri(address),
            downloadUri = address, sourceQuality = sourceQuality, itemUri = spec.uri, entry = entry)
        return spec.buildUpon().setUri(uri).setKey(null).setCustomData(resolution).build()
    }
}
