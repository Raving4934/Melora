package com.leyu.melora.playback

import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.leyu.melora.playback.PlaybackNotice.Kind
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.LocalFilePresence
import com.leyu.melora.playback.local.LOCAL_AUDIO_UNAVAILABLE_MESSAGE
import com.leyu.melora.playback.local.canReadLocalAudio
import com.leyu.melora.playback.local.localFilePresence
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.SessionResult
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.BookChapterCache
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.KwBookUnavailableException
import com.leyu.melora.playback.sdk.PageCodec
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.CueTrack
import com.leyu.melora.playback.local.LocalTagFiller
import com.leyu.melora.playback.local.deferLocalLookup
import com.leyu.melora.playback.local.LocalTagReader
import com.leyu.melora.playback.sdk.SourceResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onEmpty
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONObject

/**
 * 播放层唯一入口（在线版）。
 *
 * 队列交给 Media3 管理（保留通知栏上下首/系统媒体控制能力），实际流媒体地址通过
 * melora:// 虚拟 URI + ResolvingDataSource 在播放时按需解析（音源脚本 + 跨平台换源）。
 */
object PlaybackController {
    private const val TAG = "PlaybackController"
    private const val MANUAL_QUEUE_INSERTION = "com.leyu.melora.playback.manualQueueInsertion"
    private const val ROAMING_QUEUE_APPEND = "com.leyu.melora.playback.roamingQueueAppend"
    private const val KEY_MANUAL_QUEUE_ITEM = "addedByHand"

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var appContext: Context? = null
    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(disconnected: MediaController) {
            if (controller !== disconnected) return
            releaseController()
        }
    }
    private var pendingPlayback: PendingPlaybackSelection? = null
    private val startupPlayback = PlaybackStartup()
    private var playbackPreflight: Job? = null
    private var urlPrefetchJob: Job? = null
    private var urlPrefetchUid: String? = null
    private var confirmedAudio: Pair<String, String>? = null
    private var registryListenersAttached = false
    private var positionJob: Job? = null
    private var localQueueCheck: Job? = null
    private var localQueueObserver: ContentObserver? = null
    private var editingQueue = false
    private class PresentationTimeline(player: Player) {
        val owner = WeakReference(player)
        var queueIdentity = Any()
        var writing: PresentationChange? = null
        var written: PresentationChange? = null
    }

    private class PresentationChange(
        val fromIndex: Int,
        val items: List<MediaItem>,
        val previous: List<PlaybackWindow>,
        val size: Int,
    ) {
        fun matches(timeline: Timeline, verifyWindows: Boolean): Boolean {
            if (timeline.windowCount != size) return false
            val window = Timeline.Window()
            return items.indices.all { offset ->
                timeline.getWindow(fromIndex + offset, window)
                window.mediaItem === items[offset] &&
                    (!verifyWindows || previous[offset].isSameItem(PlaybackWindow(window.uid, window.mediaItem)))
            }
        }
    }

    private var presentationTimeline: PresentationTimeline? = null
    private var manualQueueInsertion = 0L

    private val MediaItem.manualInsertion: Long
        get() = requestMetadata.extras?.getLong(MANUAL_QUEUE_INSERTION) ?: 0L

    private class PendingContainerHistory(
        val container: UserLibrary.PlayContainer,
        private val selectedUid: String,
        private val selectedInsertion: Long,
        private val sourceUids: List<String>,
    ) {
        private var continuedChapterUids: MutableSet<String>? = null
        private var lastUnrelatedUid: String? = null

        fun addChapters(chapters: List<OnlineSong>) {
            val known = continuedChapterUids ?: hashSetOf<String>().also { continuedChapterUids = it }
            chapters.mapTo(known, OnlineSong::audioUid)
        }

        fun includes(uid: String, insertion: Long): Boolean {
            if (insertion != 0L && insertion != selectedInsertion) return false
            if (uid == selectedUid || continuedChapterUids?.contains(uid) == true) return true
            if (uid == lastUnrelatedUid) return false
            if (uid in sourceUids) return true
            lastUnrelatedUid = uid
            return false
        }
    }
    private var pendingContainerHistory: PendingContainerHistory? = null
    private val recentPlaybackTracker = RecentPlaybackTracker()
    private val rebufferRecovery = RebufferRecovery()
    private var recoveryJob: Job? = null
    private var waitingForNetwork = false
    internal var recoveryGeneration = 0L
        private set
    private var queueLoadJob: Job? = null
    private var bookQueue: BookPlaybackQueue? = null
    private var musicRoaming: MusicRoaming? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()
    private val _lyric = MutableStateFlow<PlayerLyric?>(null)
    val lyric: StateFlow<PlayerLyric?> = _lyric.asStateFlow()
    private val _lyricPublication = MutableStateFlow<LyricPublication?>(null)
    internal val lyricPublication = _lyricPublication.asStateFlow()

    /**
     * 确保当前在线曲目的封面走统一解析链路并回写播放元数据。
     * 在途请求由 artworkJob 合并；每次解析的限流、singleflight、重试和脚本兜底由 CoverLoader 负责。
     */
    fun ensureCurrentArtwork() {
        val snapshot = _state.value
        val track = snapshot.current
        val local = snapshot.localPlaybackFile
        val source = track?.let { it.audioUid to local?.uri }
        if (artworkSource != source) {
            artworkJob?.cancel()
            artworkJob = null
            artworkSource = source
        }
        if (track == null || (!track.isOnline && local == null)) return
        val context = appContext ?: return
        if (artworkJob?.isActive == true) return

        artworkJob = scope.launch {
            if (local != null) {
                val localCover = withContext(Dispatchers.IO) { LocalTagReader.bestCoverUri(context, local) }
                TrackRegistry.updateLocalArtwork(track.audioUid, local.uri, localCover)
                if (localCover != null || (!track.isBookChapter && local.song.deferLocalLookup(context, LocalFillFields.COVER))) return@launch
            }
            if (TrackRegistry.get(track.audioUid)?.artwork?.let(LocalTagReader::isUsableCoverUri) == true) return@launch
            recoverableOrNull {
                resolveAndUpdateArtwork(track) { song -> CoverLoader.resolve(context, song) }
            }
        }
    }

    private var lyricJob: Job? = null
    private var lyricPrefetchJob: Job? = null
    private var lyricPrefetchUid: String? = null
    private var artworkJob: Job? = null
    private var artworkSource: Pair<String, String?>? = null
    private val errorRecovery = PlaybackErrorRecovery()
    // 最近一次已加载详情/歌词的曲目，publish 时据此检测曲目变化
    private var detailUid: String? = null
    private var detailLocalUri: String? = null
    private var consecutiveErrors = 0
    // 队列持久化：避免同一队列反复写盘
    private data class QueueOwner(val bookId: String?, val queueId: String?, val next: Int?)
    private data class SavedQueueSelection(
        val keys: PlaybackQueueKeys, val slot: PlaybackSlotKey, val index: Int,
        val checkpointId: String, val owner: QueueOwner, val published: List<UiTrack>? = null,
    ) {
        fun matches(player: Player) = player.currentMediaItemIndex == index && player.currentMediaItem?.playbackSlotKey() == slot
    }
    private var lastSavedQueue: SavedQueueSelection? = null
    private var pinnedNext: NextTrackPin? = null
    private val pendingNextTracks = mutableMapOf<Any, String>()
    private data class RoamingAppend(val id: Long, val items: List<MediaItem>)
    private var roamingAppendId = 0L
    private var pendingRoamingAppend: RoamingAppend? = null
    internal val sleepTimer = PlaybackSleepTimer(scope, onStopRequested = ::cancelPendingPlayback)
    private var collectionSource: CollectionQueueSource? = null
    // 确认抽屉可随 Activity 恢复，进程重建后的队列不能从相同的初始版本开始。
    private var queueRevision = System.nanoTime()
    // 当前队列来源标识（卡片播放按钮据此显示播放/暂停）
    private var currentQueueId: String? = null
        set(value) {
            field = value
            invalidateQueueConfirmation()
            musicRoaming?.reset()
            pendingRoamingAppend = null
            collectionSource = null
            pinnedNext = null
            pendingContainerHistory = null
        }
    val sleepRemaining: StateFlow<Int?> = sleepTimer.remaining

    fun init(context: Context) = connect(context, allowAutoPlay = true)

    private fun connect(context: Context, allowAutoPlay: Boolean) {
        if (controllerFuture != null) return
        val application = context.applicationContext
        appContext = application
        if (localQueueObserver == null) {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { checkLocalQueue(application) }
            }
            val _ = runCatching {
                application.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
                localQueueObserver = observer
            }
        }
        if (!registryListenersAttached) {
            TrackRegistry.onResolved { scope.launch { runPlaybackMaintenance("发布音源解析结果") { publish() } } }
            TrackRegistry.onArtwork { uid, _ -> scope.launch {
                if (_state.value.queue.any { it.audioUid == uid }) {
                    runPlaybackMaintenance("发布播放封面") { publish(refreshOrder = false) }
                }
            } }
            registryListenersAttached = true
        }
        val token = SessionToken(application, ComponentName(application, PlaybackService::class.java))
        startupPlayback.beginConnection(allowAutoPlay)
        val future = MediaController.Builder(application, token)
            .setConnectionHints(PlaybackSessionCallback.appControllerHints())
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                // 退出可能发生在连接完成前，已释放的请求不能随后恢复并自动播放。
                if (controllerFuture !== future) return@addListener
                try {
                    val player = future.get()
                    controller = player
                    attach(player)
                    val pending = pendingPlayback
                    pendingPlayback = null
                    when {
                        pending == null -> restoreInitialQueue(player, application)
                        pending.tracks.isEmpty() -> restoreQueue(player, autoPlay = false)
                        pending.insertSingle -> playTrackNow(pending.tracks.single())
                        pending.collectionUids != null -> playCollectionNow(
                            pending.tracks[pending.index], pending.index, pending.queueId,
                            pending.collectionUids, pending.sourceMayGrow, pending.tracks::get,
                        )
                        else -> playQueueNow(pending.tracks, pending.index, pending.queueId, pending.startPositionMs)
                    }
                    if (pending != null && pending.tracks.isNotEmpty()) {
                        confirmContainerSelection(
                            player, pending.container, pending.tracks[pending.index.coerceIn(pending.tracks.indices)].audioUid,
                        )
                    }
                    applyMusicPlayMode()
                    if (currentQueueId == Recommender.ROAM_QUEUE_ID) musicRoaming?.check()
                    checkLocalQueue(application)
                } catch (error: Exception) {
                    val connected = controller != null
                    reportPlaybackFailure(if (connected) "恢复播放状态" else "连接播放服务", error)
                    if (controllerFuture === future) {
                        releaseController()
                        showMessage(
                            if (connected) "恢复播放状态失败，请重试" else "播放服务连接失败，请重试",
                        )
                    }
                }
            },
            MoreExecutors.directExecutor(),
        )
    }

    private fun restoreInitialQueue(player: Player, context: Context) {
        val result = startupPlayback.restore(
            autoPlay = MeloraSettings.autoPlayOnStart.value,
            hasPendingPlayback = { playbackPreflight?.isActive == true || queueLoadJob?.isActive == true || pendingPlayback != null },
            restoreQueue = { restoreQueue(player, autoPlay = it) },
            playRecents = { playQueue(context, UserLibrary.recents.value.map(UiTrack::fromOnline)) },
        )
        if (result == QueueRestoreResult.Unavailable) {
            showMessage("上次播放队列无法读取，请重新选择歌曲")
        }
    }

    private suspend fun loadBookWindow(
        album: BookAlbumRef,
        page: Int,
        force: Boolean,
        validate: (KwBookApi.BookChapters) -> Unit,
    ): KwBookApi.BookChapters {
        val context = checkNotNull(appContext)
        return BookChapterCache.load(context, album, page, force = force, validate = validate) {
            OnlineRepository.bookChapters(context, album.source, album.id, page)
        }
    }

    private fun attach(player: MediaController) {
        invalidateQueueConfirmation()
        val roaming = MusicRoaming(
            player, scope,
            knownUids = { collectionSource?.knownUids.orEmpty() },
            load = { previous, blocked, pages -> Recommender.roam(checkNotNull(appContext), previous, blocked, pages) },
            append = { appendRoamingSongs(player, it) },
            reportError = { reportPlaybackFailure("补充私人漫游", it) },
        )
        musicRoaming = roaming
        bookQueue = BookPlaybackQueue(
            player, scope, TrackRegistry::get, ::buildItem,
            ::loadBookWindow,
            changed = { chapters ->
                pendingContainerHistory?.takeIf { it.container.queueId == bookQueue?.album?.queueId }
                    ?.addChapters(chapters)
                saveQueue(force = true)
                publish()
            },
            reportError = { showMessage(it) },
        )
        var positionDiscontinuity = false
        var observedWindow = player.currentPlaybackWindow()
        var projectedQueue: Any? = null
        var presentationQueue: Any? = null
        player.addListener(
            object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (controller !== player || !player.isConnected) return
                    // Media3 包装控制器时间线，但同进程保留本次写入的 MediaItem 引用。
                    presentationQueue = presentationTimeline?.run {
                        val change = written
                        written = null
                        queueIdentity.takeIf { change?.matches(timeline, verifyWindows = false) == true }
                    }
                    if (presentationQueue == null) {
                        projectedQueue = null
                        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) invalidateQueueConfirmation()
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (controller !== player || !player.isConnected) return
                    val previous = observedWindow
                    val current = player.currentPlaybackWindow()
                    observedWindow = current
                    // MediaController 会把当前项的展示字段替换也报告为切歌。
                    if (!positionDiscontinuity && previous?.isSameItem(current) == true &&
                        previous.item.mediaMetadata != current?.item?.mediaMetadata) return
                    if (currentQueueId == Recommender.ROAM_QUEUE_ID && reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                        roaming.onRepeatedItem()
                    }
                    interruptRecovery()
                    AudioCacheStore.cancelPrefetch()
                    if (urlPrefetchUid != mediaItem?.mediaId) urlPrefetchJob?.cancel()
                    errorRecovery.reset()
                    confirmedAudio = null
                    publish(resetPosition = true)
                    saveQueue()
                }

                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (controller !== player || !player.isConnected) return
                    positionDiscontinuity = true
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        bookQueue?.cancelAdvance()
                        if (!waitingForNetwork || oldPosition.mediaItemIndex != newPosition.mediaItemIndex) interruptRecovery()
                    }
                }

                override fun onEvents(eventsPlayer: Player, events: Player.Events) {
                    if (controller !== player || !player.isConnected) return
                    bookQueue?.check()
                    if ((recoveryJob != null && !player.isRecoverableBuffering) ||
                        (waitingForNetwork && (!player.playWhenReady || player.playerError == null))) {
                        interruptRecovery()
                    }
                    if (player.playbackState == Player.STATE_READY &&
                        (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED))
                    ) confirmAudioQuality(player)
                    val timelineChanged = events.contains(Player.EVENT_TIMELINE_CHANGED)
                    if ((timelineChanged || positionDiscontinuity) && !events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                        observedWindow = player.currentPlaybackWindow()
                    }
                    val presentationOnly = timelineChanged && presentationQueue != null && presentationQueue === projectedQueue
                    val queueChanged = timelineChanged && !presentationOnly
                    publish(
                        resetPosition = positionDiscontinuity,
                        refreshQueue = queueChanged || (!presentationOnly && events.contains(Player.EVENT_MEDIA_METADATA_CHANGED)),
                        refreshOrder = queueChanged || events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED),
                    )
                    if (timelineChanged) projectedQueue = presentationQueue.takeUnless { editingQueue }
                    presentationQueue = null
                    positionDiscontinuity = false
                    updateRecentPlayback(player)
                    if (queueChanged || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                        saveQueue(force = queueChanged && player.mediaItemCount == 0, publishedQueue = _state.value.queue)
                    } else if (timelineChanged) {
                        checkpointQueuePosition(player)
                    }
                    if (currentQueueId == Recommender.ROAM_QUEUE_ID && !editingQueue) roaming.check()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (controller !== player || !player.isConnected) return
                    Log.w(TAG, "播放错误: ${error.errorCodeName}", error)
                    handlePlayerError(error)
                }
            },
        )
        // init在恢复队列/处理待播请求后统一发布，不先暴露一个临时空队列。
        updateRecentPlayback(player)
        positionJob?.cancel()
        positionJob = scope.launch {
            runPlaybackMaintenance("刷新播放进度") {
                while (controller === player && player.isConnected) {
                    refreshPosition()
                    delay(500)
                }
            }
        }
    }

    /** 只展示实际选中的音频轨，不误把未选中的第一个格式当成播放规格。 */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun readAudioSpec(player: Player, resolution: TrackRegistry.Resolution?): AudioSpecification? {
        val group = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?: return null
        val index = (0 until group.length).firstOrNull(group::isTrackSelected) ?: return null
        val trackFormat = group.getTrackFormat(index)
        val selected = AudioSpecification.fromFormat(trackFormat)
        // 扩展解码器给 Media3 的是 PCM 或内部 MDSD，文件音质必须来自实际打开的源音轨。
        return if (selected.mimeType == "audio/raw" ||
            trackFormat.sampleMimeType == com.leyu.melora.playback.local.MELORA_DSD_MIME_TYPE
        ) resolution?.decodedSource ?: selected else selected
    }

    /** 多音轨文件的文件级规格不能归到其中任何一条，播放器仍展示选中音轨自身的字段。 */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun hasSingleFileAudioTrack(player: Player): Boolean {
        val groups = player.currentTracks.groups
        return groups.none { it.type == C.TRACK_TYPE_VIDEO } &&
            groups.singleOrNull { it.type == C.TRACK_TYPE_AUDIO }?.length == 1
    }

    /** onEvents位于Media3状态批处理之后，避免切歌回调中把上一首格式写到新资源。 */
    private fun confirmAudioQuality(player: Player) {
        val item = player.currentMediaItem ?: return
        val uid = item.mediaId
        val resolution = TrackRegistry.resolved(uid, item.localConfiguration?.uri)
        val audioSpec = readAudioSpec(player, resolution)
        val resourceId = resolution?.resourceId
        if (resourceId in TrackRegistry.LOCAL_RESOURCE_IDS && audioSpec != null) {
            if (!hasSingleFileAudioTrack(player)) return
            resolution?.localFile?.let { LocalMediaStore.recordAudioSpecification(it, audioSpec) }
            resolution?.downloadUri?.let { uri ->
                // 旧下载记录按本次真正打开的URI补齐，下载换新文件后旧音轨不能回写到新记录。
                DownloadCenter.savedFile(uid, uri)?.let { saved ->
                    scope.launch(Dispatchers.IO) { DownloadCenter.rememberSavedResource(saved, uri, audioSpec) }
                }
            }
            return
        }
        val verified = audioSpec?.verifiedStreamQuality(resolution?.sourceQuality ?: resolution?.quality)
        if (resourceId != null && verified != null &&
            resourceId.startsWith("lx:") &&
            confirmedAudio != (resourceId to verified)
        ) {
            confirmedAudio = resourceId to verified
            SourceResolver.confirmQuality(resourceId, verified)
            if (resolution.cacheResource?.bypassesCache == true) return
            appContext?.let { context ->
                scope.launch(Dispatchers.IO) {
                    recoverableOrNull {
                        AudioCacheStore.recordObservedQuality(context, resourceId, verified)
                        val request = resolution.qualityRequest
                        val key = resolution.cacheResource?.key
                        val quality = SourceResolver.effectiveQuality(verified, resolution.sourceQuality)
                        if (key != null && request != null && !SourceResolver.qualitySatisfies(request.preferred, quality)) {
                            AudioCacheStore.rememberDowngrade(context, key, request, resolution.upgradeTimedOut)
                        }
                    }
                }
            }
        }
    }

    internal fun onPlaybackTimelineChanged(player: Player, timeline: Timeline): Boolean {
        val presentation = presentationTimeline?.takeIf { it.owner.get() === player }
            ?: PresentationTimeline(player).also { presentationTimeline = it }
        val change = presentation.writing
        presentation.writing = null
        presentation.written = change?.takeIf { it.matches(timeline, verifyWindows = true) }
        val queueChanged = presentation.written == null
        if (queueChanged) {
            presentation.queueIdentity = Any()
            if (player is ExoPlayer) pinnedNext?.restoreOn(player)
        }
        return queueChanged
    }

    internal fun clearPresentationMetadata(player: Player) {
        if (presentationTimeline?.owner?.get() === player) presentationTimeline = null
    }

    internal fun appendRoamingMediaItems(player: Player, items: List<MediaItem>) {
        if (items.isEmpty()) return
        val append = RoamingAppend(++roamingAppendId, items)
        pendingRoamingAppend = append
        val markedItems = items.map { item ->
            val extras = Bundle(item.requestMetadata.extras ?: Bundle.EMPTY).apply {
                putLong(ROAMING_QUEUE_APPEND, append.id)
            }
            val metadata = item.requestMetadata.buildUpon().setExtras(extras).build()
            item.buildUpon().setRequestMetadata(metadata).build()
        }
        player.addMediaItems(markedItems)
    }

    /** 同进程会话从实际播放器读取顺序，随后由同一条添加命令一次公布新队列。 */
    @androidx.annotation.OptIn(UnstableApi::class)
    internal fun resolveRoamingAppend(player: ExoPlayer, items: List<MediaItem>): List<MediaItem> {
        val id = items.firstOrNull()?.requestMetadata?.extras?.getLong(ROAMING_QUEUE_APPEND)
            ?.takeIf { it != 0L } ?: return items
        val append = pendingRoamingAppend?.takeIf { it.id == id } ?: return emptyList()
        pendingRoamingAppend = null
        if (currentQueueId != Recommender.ROAM_QUEUE_ID) return emptyList()
        if (player.shuffleModeEnabled) {
            player.setShuffleOrder(shuffleWithRoamingTail(
                player.shuffleOrder, append.items.size, pinnedNext?.indexIn(player),
            ))
        }
        return append.items
    }

    /** 标记真实播放窗口中的展示更新，收到队列更换或部分应用时重新投影。 */
    internal fun replacePresentationMetadata(player: Player, fromIndex: Int, items: List<MediaItem>) {
        val toIndex = fromIndex + items.size
        val presentation = presentationTimeline?.takeIf { it.owner.get() === player }
        if (presentation != null) {
            val timeline = player.currentTimeline
            if (toIndex <= timeline.windowCount) {
                val window = Timeline.Window()
                val previous = (fromIndex until toIndex).map { index ->
                    timeline.getWindow(index, window)
                    PlaybackWindow(window.uid, window.mediaItem)
                }
                presentation.writing = PresentationChange(fromIndex, items, previous, timeline.windowCount)
            }
        }
        try {
            player.replaceMediaItems(fromIndex, toIndex, items)
        } finally {
            presentation?.writing = null
        }
    }

    private fun Player.matchesQueue(queue: List<UiTrack>, checkTracks: Boolean = true): Boolean =
        queue.size == mediaItemCount && (!checkTracks || queue.indices.all { index ->
            val current = TrackRegistry.get(getMediaItemAt(index))
            current === queue[index] || (current?.downloadUri != null && current == queue[index])
        })

    internal fun publish(resetPosition: Boolean = false, refreshQueue: Boolean = true, refreshOrder: Boolean = true) {
        if (editingQueue) return
        val player = controller?.takeIf { it.isConnected } ?: return
        val previous = _state.value
        val reuseQueue = previous.ready && player.matchesQueue(previous.queue, refreshQueue)
        val queue = if (reuseQueue) previous.queue else (0 until player.mediaItemCount).map { index ->
            val item = player.getMediaItemAt(index)
            TrackRegistry.get(item) ?: UiTrack(
                uid = item.mediaId,
                title = item.mediaMetadata.title?.toString().orEmpty(),
                artist = item.mediaMetadata.artist?.toString().orEmpty(),
                album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
            )
        }
        val index = player.currentMediaItemIndex
        val hasItems = player.mediaItemCount > 0
        val currentTrack = queue.getOrNull(index)
        val currentItem = player.currentMediaItem?.takeIf { it.mediaId == currentTrack?.audioUid }
        val resolution = currentTrack?.let { TrackRegistry.resolved(it.audioUid, currentItem?.localConfiguration?.uri) }
        val localPlaybackFile = currentTrack?.let { track ->
            val uri = resolution?.localUri ?: track.explicitLocalResourceUri()
            uri?.let {
                val opened = resolution?.localFile
                if (track.source == LocalSong.SOURCE) {
                    val local = opened ?: LocalMediaStore.matchTrack(track)
                    // 旧收藏可能仍有分轨边界，不能按共用 URI 把整轨关联为可写文件。
                    LocalPlaybackFile(it, local, local?.cue ?: CueTrack.fromJson(track.raw))
                } else LocalPlaybackFile(it, opened ?: LocalMediaStore.findByUri(it))
            }
        }
        val presentedTrack = currentTrack?.let { track ->
            TrackRegistry.localArtwork(track.audioUid, localPlaybackFile?.uri)
                ?.takeIf { it != track.artwork }?.let { track.copy(artwork = it) } ?: track
        }
        val selectedSpec = readAudioSpec(player, resolution)
        val fileSpec = when {
            selectedSpec == null || resolution?.resourceId !in TrackRegistry.LOCAL_RESOURCE_IDS ||
                !hasSingleFileAudioTrack(player) -> null
            resolution?.localFile != null -> {
                val opened = resolution.localFile
                LocalMediaStore.find(opened.id)?.takeIf(opened::sameFileVersion)?.audioSpecification
            }
            resolution?.downloadUri != null -> DownloadCenter.savedFile(currentTrack.audioUid, resolution.downloadUri)?.audioSpec
            else -> null
        }
        val audioSpec = selectedSpec?.withKnownFileFields(fileSpec)
        val playWhenReady = player.playWhenReady
        val playbackState = player.playbackState
        val activeResource = resolution?.cacheResource
            ?.takeIf { playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY }
        AudioCacheStore.protectPlayingResource(
            activeResource?.takeUnless { it.bypassesCache }?.key, activeResource?.upgradeFallbackKey,
        )
        val buffering = playbackState == Player.STATE_BUFFERING || (waitingForNetwork && playWhenReady)
        val isPlayingIntent = playWhenReady && (playbackState == Player.STATE_READY || buffering)
        val sameTrack = currentTrack != null && previous.current?.audioUid == currentTrack.audioUid
        val failed = sameTrack && player.playerError != null && !playWhenReady
        val recovering = sameTrack && playWhenReady && !player.isPlaying && playbackState != Player.STATE_ENDED
        val sampledSpeed = player.playbackParameters.speed
        _state.value = previous.samplePosition(
            positionMs = player.currentPosition.coerceAtLeast(0),
            nowMs = SystemClock.elapsedRealtime(),
            advancing = player.isPlaying,
            durationMs = player.duration.takeIf { it > 0 } ?: 0,
            reset = resetPosition || previous.current?.audioUid != currentTrack?.audioUid || previous.currentIndex != index,
            sampledSpeed = sampledSpeed,
        ).copy(
            ready = true,
            current = presentedTrack,
            playbackFailure = previous.playbackFailure.takeIf { failed },
            notice = when (previous.notice?.kind) {
                Kind.Recovery -> previous.notice.takeIf { recovering }
                Kind.Failure -> previous.notice.takeIf { failed }
                else -> previous.notice
            },
            queue = queue,
            queueOrder = if (refreshOrder || !reuseQueue) player.playbackQueueOrder() else previous.queueOrder,
            currentIndex = if (index in queue.indices) index else -1,
            playing = isPlayingIntent && hasItems,
            buffering = hasItems && buffering,
            // 在线曲目缓冲中且尚未拿到解析结果 = 正在解析音源
            resolving = currentTrack?.isOnline == true &&
                resolution == null && DownloadCenter.saved(currentTrack.audioUid) == null &&
                buffering,
            mode = player.playMode(),
            speed = PlaybackService.pendingSpeed(currentTrack?.isBookChapter == true) ?: sampledSpeed,
            quality = resolution?.quality,
            resolvedPlatform = resolution?.platform,
            resolvedBy = resolution?.resourceId,
            fromCompleteCache = resolution?.fromCompleteCache == true,
            audioSpec = audioSpec,
            signalKey = currentItem?.signalKey(resolution),
            queueId = currentQueueId.takeIf { hasItems },
            queueRevision = queueRevision,
            localPlaybackFile = localPlaybackFile,
        )
        if (currentTrack == null) {
            if (detailLocalUri != null) appContext?.let { LocalTagFiller.consider(it, null) }
            clearCurrentTrackLyrics()
            ensureCurrentArtwork()
            return
        }
        val changed = currentTrack.audioUid != detailUid || localPlaybackFile?.uri != detailLocalUri ||
            previous.localPlaybackFile?.cue != localPlaybackFile?.cue
        // 恢复暂停队列或仍在缓冲时只处理上一首待写请求，实际起播后再开始补全。
        if (changed || (localPlaybackFile?.song != null && previous.positionAdvancing != player.isPlaying)) {
            appContext?.let {
                LocalTagFiller.consider(it, currentTrack.takeIf { player.isPlaying }, localPlaybackFile?.song)
            }
        }
        if (changed) {
            detailUid = currentTrack.audioUid
            detailLocalUri = localPlaybackFile?.uri
            ensureCurrentArtwork()
            _lyric.value = null
            refreshLyrics(currentTrack.audioUid)
        }
        // 恢复后尚未准备的暂停队列只需当前歌词。发起播放即预取，不等待音频缓冲结束。
        if (!playWhenReady && playbackState == Player.STATE_IDLE) {
            prefetchLyrics(null)
            return
        }
        // 自然连播使用引擎实序，且尊重单曲循环。队列编辑或播放模式变化也会更新后继。
        val next = player.currentTimeline.getNextWindowIndex(index, player.repeatMode, player.shuffleModeEnabled)
        prefetchLyrics(queue.getOrNull(next)?.takeUnless { it.audioUid == currentTrack.audioUid })
    }

    private fun refreshPosition() {
        val player = controller ?: return
        val snapshot = _state.value
        if (!snapshot.ready || snapshot.current?.audioUid != player.currentMediaItem?.mediaId ||
            snapshot.currentIndex != player.currentMediaItemIndex) return
        val position = player.currentPosition.coerceAtLeast(0)
        val duration = player.duration.takeIf { it > 0 } ?: snapshot.durationMs
        val sampledSpeed = player.playbackParameters.speed
        if (position != snapshot.positionMs || duration != snapshot.durationMs ||
            sampledSpeed != snapshot.positionSampleSpeed || player.isPlaying
        ) {
            _state.value = snapshot.samplePosition(
                position, SystemClock.elapsedRealtime(), player.isPlaying, duration, sampledSpeed = sampledSpeed,
            )
        }
        updateRecentPlayback(player)
        if (recoveryJob != null && !MeloraSettings.autoSwitchSource.value) interruptRecovery()
        observeRebuffering(player)
    }

    private fun interruptRecovery() {
        recoveryGeneration++
        waitingForNetwork = false
        recoveryJob?.cancel()
        recoveryJob = null
        rebufferRecovery.interrupted()
        bookQueue?.cancelErrorAdvance()
    }

    private fun observeRebuffering(player: Player) {
        val currentItem = player.currentMediaItem
        val slot = currentItem?.let { TrackRegistry.slot(it.mediaId, it.localConfiguration?.uri) }
        val resolution = slot?.resolution
        val networkResource = resolution?.fromCompleteCache != true &&
            resolution?.resourceId?.let { it.startsWith("lx:") } == true
        when (rebufferRecovery.update(currentItem?.localConfiguration?.uri?.toString(), player.isPlaying, player.wantsPlayback,
            player.playbackState == Player.STATE_BUFFERING, networkResource,
            MeloraSettings.autoSwitchSource.value && player.isCurrentMediaItemSeekable, SystemClock.elapsedRealtime())) {
            RebufferRecovery.Action.NONE -> Unit
            RebufferRecovery.Action.YIELD_PREFETCH -> AudioCacheStore.cancelPrefetch()
            RebufferRecovery.Action.FIND_ALTERNATIVE -> {
                val context = appContext ?: return
                if (!NetworkState.isConnected(context)) return
                val window = player.currentPlaybackWindow() ?: return
                val item = window.item
                val song = TrackRegistry.get(item.mediaId)?.raw?.let(OnlineSong::from) ?: return
                val previousResource = resolution?.resourceId ?: return
                val actual = readAudioSpec(player, resolution)?.verifiedStreamQuality(resolution.sourceQuality ?: resolution.quality) ?: resolution.quality
                val quality = SourceResolver.effectiveQuality(actual, resolution.sourceQuality)
                val preference = NetworkState.playQuality(context)
                val generation = recoveryGeneration
                val resolverGeneration = SourceResolver.cacheGeneration
                val key = item.playbackSlotKey()
                fun isCurrentAttempt(): Boolean =
                    generation == recoveryGeneration && controller === player && controller?.isConnected == true &&
                        resolverGeneration == SourceResolver.cacheGeneration &&
                        TrackRegistry.slot(key) === slot && slot.resolution === resolution &&
                        player.canUseRebufferSource(MeloraSettings.autoSwitchSource.value, preference) {
                            NetworkState.playQuality(context)
                        }

                rebufferRecovery.attemptStarted(previousResource)
                val excludedResources = rebufferRecovery.excludedResources
                recoveryJob = scope.launch(start = CoroutineStart.LAZY) {
                    var completed = false
                    try {
                        val alternative = withContext(Dispatchers.IO) {
                            SourceResolver.resolve(context, song, quality, allowSwitch = true,
                                purpose = SourceResolver.Purpose.REBUFFER, excludedResources = excludedResources)
                        }
                        if (isCurrentAttempt() && restartBufferedMediaItem(player, window) {
                            slot.reselect(
                                resolution, TrackRegistry.NextSource.Alternative(preference, alternative, resolverGeneration),
                            )
                        }) {
                            completed = true
                            showMessage("当前音源较慢，已尝试同音质备用资源", Kind.Recovery)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (isCurrentAttempt() && player.isBufferingWindow(window)) {
                            completed = true
                            showMessage("当前音源较慢，可继续缓存或手动降低音质", Kind.Recovery)
                        }
                    } finally {
                        // 接管自身的seek也会触发中断回调，成功仍计次；旧取消任务不能覆盖新任务的状态。
                        if (completed || generation == recoveryGeneration) {
                            if (completed || player.isRecoverableBuffering) {
                                rebufferRecovery.attemptFinished(completed, SystemClock.elapsedRealtime())
                            } else rebufferRecovery.interrupted()
                        }
                        if (generation == recoveryGeneration) recoveryJob = null
                    }
                }
                recoveryJob?.start()
            }
        }
    }

    private fun confirmContainerSelection(player: MediaController, container: UserLibrary.PlayContainer?, audioUid: String) {
        if (container == null || !player.isConnected) return
        val item = player.currentMediaItem?.takeIf { it.mediaId == audioUid } ?: return
        val sourceUids = collectionSource?.knownUids?.takeIf { currentQueueId == container.queueId }.orEmpty()
        pendingContainerHistory = PendingContainerHistory(container, audioUid, item.manualInsertion, sourceUids)
        recordPlayingContainer(player, item)
    }

    private fun recordPlayingContainer(player: Player, item: MediaItem?) {
        val pending = pendingContainerHistory ?: return
        if (item == null) {
            pendingContainerHistory = null
            return
        }
        // 手动切曲与失败后自动跳过都可在同一来源起播；队列中手工附加的曲目不属于该来源。
        if (player.playerError != null || !player.isPlaying || !pending.includes(item.mediaId, item.manualInsertion)) return
        pendingContainerHistory = null
        UserLibrary.enqueueWrite { UserLibrary.markContainerPlayed(pending.container) }
    }

    private fun updateRecentPlayback(player: Player) {
        val item = player.currentMediaItem
        recordPlayingContainer(player, item)
        val track = item?.mediaId?.let(TrackRegistry::get)
        val song = OnlineSong.from(track?.raw)
        val event = recentPlaybackTracker.update(
            uid = track?.audioUid.takeIf { song != null },
            isPlaying = player.isPlaying,
            isBookChapter = song?.isBookChapter == true,
            nowMs = SystemClock.elapsedRealtime(),
        )
        if (event != null && song != null && track != null) {
            UserLibrary.enqueueWrite {
                when (event) {
                    RecentPlaybackTracker.Event.Played -> UserLibrary.markPlayed(song)
                    RecentPlaybackTracker.Event.PlayedAndListened -> UserLibrary.markPlayed(song, bookListened = true)
                    RecentPlaybackTracker.Event.Listened -> UserLibrary.markBookListened(song)
                }
            }
            if (!song.isBookChapter) {
                val resource = TrackRegistry.cacheResourceFor(track.audioUid, item.localConfiguration?.uri)
                val context = appContext
                if (context != null && resource != null) AudioCacheStore.prefetchCurrent(context, resource)
            }
        }
    }

    /** 来源选择只刷新歌词，不重启音频、清空当前歌词或改播放进度。 */
    fun refreshLyrics(uid: String) {
        val state = _state.value
        val track = state.current?.takeIf { it.audioUid == uid } ?: return
        val localFile = state.localPlaybackFile
        val context = appContext ?: return
        lyricJob?.cancel()
        _lyricPublication.value = null
        lyricJob = scope.launch {
            val preferences = if (localFile != null && !track.isBookChapter) MeloraSettings.localFillWordLyrics else flowOf(false)
            preferences.collectLatest { preferWords ->
                _lyricPublication.value = null
                val choice = if (localFile == null) LyricChoice() else withContext(Dispatchers.IO) {
                    LyricRepository.sourceChoice(context, uid)
                }
                fun publishLyric(value: PlayerLyric?) {
                    val current = _state.value
                    if (current.current?.audioUid != uid || current.localPlaybackFile?.uri != localFile?.uri ||
                        current.localPlaybackFile?.cue != localFile?.cue
                    ) return
                    _lyric.value = value
                    _lyricPublication.value = LyricPublication(uid, localFile, choice, value)
                }
                recoverableOrNull {
                    var previous: PlayerLyric? = null
                    LyricRepository.observe(context, track, localFile, source = choice)
                        .onEmpty { emit(null) }
                        .onEach { incoming ->
                            val old = previous
                            if (preferWords && old != null && incoming != null) {
                                _state.awaitLyricHandoff(old, incoming, SystemClock::elapsedRealtime)
                            }
                            previous = incoming
                        }
                        .forPlayback(track, _state.map { it.durationMs })
                        .distinctUntilChanged()
                        .collect(::publishLyric)
                } ?: publishLyric(null)
            }
        }
    }

    /** 当前曲目消失时统一结束歌词读取并清空身份，重复调用安全。 */
    private fun clearCurrentTrackLyrics() {
        lyricJob?.cancel()
        lyricJob = null
        _lyricPublication.value = null
        detailUid = null
        detailLocalUri = null
        _lyric.value = null
        prefetchLyrics(null)
    }

    private fun prefetchLyrics(track: UiTrack?) {
        if (lyricPrefetchUid == track?.audioUid) return
        lyricPrefetchUid = track?.audioUid
        lyricPrefetchJob?.cancel()
        val context = appContext
        lyricPrefetchJob = if (context != null && track != null) {
            scope.launch { LyricRepository.prefetch(context, track) }
        } else null
    }

    /** 列表或播放器先发现坏图都可触发。只更新仍在播放这张坏图的曲目，保留独立的本地文件封面。 */
    internal suspend fun recoverArtwork(context: Context, song: OnlineSong?, failedUrl: String?) {
        if (song == null || song.source == LocalSong.SOURCE || failedUrl == null) return
        val url = CoverLoader.recover(context, song, failedUrl) ?: return
        val current = _state.value.current ?: return
        if (current.audioUid == song.audioUid && current.artwork == failedUrl) {
            TrackRegistry.updateArtwork(current, url)
        }
    }

    /** 解析策略由调用方提供，使用 track.audioUid 保留原始曲目身份。 */
    internal suspend fun resolveAndUpdateArtwork(
        track: UiTrack,
        resolve: suspend (OnlineSong) -> String?,
    ): String? {
        val song = OnlineSong.from(track.raw) ?: return null
        val url = resolve(song) ?: return null
        return TrackRegistry.updateArtwork(track, url)
    }

    internal fun refreshFilledLyrics(uid: String, file: LocalSong) {
        scope.launch {
            if (_state.value.localPlaybackFile?.uri == file.uri) refreshLyrics(uid)
        }
    }

    internal fun refreshEditedSong(song: LocalSong) {
        scope.launch {
            val previous = TrackRegistry.get(song.localUid()) ?: return@launch
            if (previous.source != LocalSong.SOURCE || previous.raw?.optString("localUri") != song.uri) return@launch
            TrackRegistry.register(UiTrack.fromOnline(song.toOnlineSong()))
            if (song.coverUri != null || song.manualFields and LocalFillFields.COVER != 0) {
                TrackRegistry.updateLocalArtwork(song.localUid(), song.uri, null)
            }
            publish()
            saveQueue(force = true)
        }
    }

    internal fun publishFilledArtwork(uid: String, file: LocalSong, cover: String) {
        if (uid == file.localUid()) {
            TrackRegistry.get(uid)?.let { TrackRegistry.updateArtwork(it, cover) }
            return
        }
        scope.launch {
            val snapshot = _state.value
            if (snapshot.current?.audioUid == uid && snapshot.localPlaybackFile?.uri == file.uri) {
                TrackRegistry.updateLocalArtwork(uid, file.uri, cover)
            }
        }
    }

    /** READY只能证明准备完成；真正持续输出后才清除连续失败，避免静音章节耗尽整个队列。 */
    internal fun onAudioOutputProgress(slot: PlaybackSlotKey) {
        if (controller?.currentMediaItem?.playbackSlotKey() == slot) {
            consecutiveErrors = 0
            errorRecovery.onOutputProgress(SystemClock.elapsedRealtime())
        }
    }

    internal fun handlePlayerError(
        error: PlaybackException,
        playbackLink: (Context) -> NetworkState.PlaybackLink = NetworkState::playbackLink,
    ) {
        val player = controller ?: return
        val item = player.currentMediaItem ?: return
        val expectedIndex = player.currentMediaItemIndex
        val expectedSlot = item.playbackSlotKey()
        val slot = TrackRegistry.slot(expectedSlot)
        val resolution = slot?.resolution
        val monitored = error.cause as? MonitoredPlaybackFailure
        if (monitored != null && (!monitored.matches(expectedSlot, expectedIndex, resolution?.resourceId) ||
                player.playbackState != Player.STATE_IDLE || player.playerError?.timestampMs != error.timestampMs)) return
        val stall = monitored as? MonitoredPlaybackFailure.Stalled
        val resumeAt = stall?.takeIf { it.recoveryGeneration == recoveryGeneration }?.resumePositionMs
        interruptRecovery()
        val generation = recoveryGeneration
        fun isCurrent(): Boolean =
            controller === player && generation == recoveryGeneration &&
                player.currentMediaItemIndex == expectedIndex && player.currentMediaItem?.playbackSlotKey() == expectedSlot &&
                TrackRegistry.slot(expectedSlot) === slot && slot?.resolution === resolution
        fun prepare(message: String) {
            showMessage(message, Kind.Recovery)
            if (resumeAt != null && player.isCurrentMediaItemSeekable && resumeAt < player.currentPosition) {
                player.seekTo(resumeAt)
            }
            player.prepare()
        }
        scope.launch {
            val failedTrack = TrackRegistry.get(item)
            // 系统建轨、写轨失败应重建输出，不能因此隔离输入文件。
            if (player.playWhenReady && error.isOutputFailure()) {
                if (errorRecovery.allowOutputRestart()) return@launch prepare("音频输出中断，正在恢复播放…")
                if (stall == null) return@launch player.pauseAfterFailure("音频输出失败，点击播放重试")
            }
            val local = failedTrack?.let { localQueueResource(it, resolution) }
            val context = appContext
            if (local != null && context != null) {
                val presence = withContext(Dispatchers.IO) { localFilePresence(context, local.uri, local.folder) }
                if (!isCurrent()) return@launch
                if (presence == LocalFilePresence.Missing) {
                    onLocalFilesDeleted(context, setOfNotNull(local.id), setOf(local.uri)).join()
                    return@launch
                }
                if (presence == LocalFilePresence.Unknown && local.track.requiresLocalFile) {
                    return@launch player.pauseAfterFailure("本地文件暂时无法访问，请检查文件或目录权限")
                }
            }
            // 已暂停时仍可能收到在途读取的错误；不能因重试/跳曲覆盖用户刚发出的暂停。
            if (!player.playWhenReady) {
                showMessage("加载失败，点击播放重试", Kind.Failure)
                return@launch
            }
            val track = failedTrack ?: _state.value.current?.takeIf { it.audioUid == expectedSlot.uid } ?: return@launch
            if (track.requiresLocalFile || resolution?.resourceId in TrackRegistry.LOCAL_RESOURCE_IDS) {
                if (track.requiresLocalFile || resolution?.localUri == null ||
                    !errorRecovery.allowLocalRetry(resolution.localUri, SystemClock.elapsedRealtime())
                ) return@launch player.pauseAfterFailure("本地文件无法播放，请检查文件和下载目录权限")
                if (slot.reselect(resolution, TrackRegistry.NextSource.SkipLocal)) {
                    prepare("本地文件无法播放，正在尝试其它可用资源…")
                }
                return@launch
            }
            // 高档地址通过了前缀探测，但正式开流或解码仍可能失败。已有整曲时无需先等网络恢复。
            val fallback = resolution?.upgradeFallbackKey
            if (fallback != null && context != null && !error.isOutputFailure()) {
                val available = withContext(Dispatchers.IO) { AudioCacheStore.isComplete(context, fallback) }
                if (!isCurrent() || !player.playWhenReady) return@launch
                if (available && error.retryNetworkSource(slot, resolution) != null) {
                    resolution.qualityRequest?.let { request ->
                        launch(Dispatchers.IO) {
                            AudioCacheStore.rememberDowngrade(context, fallback, request, resolution.upgradeTimedOut)
                        }
                    }
                    return@launch prepare("高音质暂不可用，正在播放缓存…")
                }
            }
            val link = context?.takeIf { error.needsPlaybackNetwork(resolution) }?.let(playbackLink)
            // 没有可用链路时保留原先的换源计划和播放进度。
            if (context != null && link == NetworkState.PlaybackLink.Offline) {
                val deadline = SystemClock.elapsedRealtime() + 30_000L
                showMessage("网络已断开，正在等待恢复…", Kind.Recovery)
                waitingForNetwork = true
                try {
                    do {
                        delay(1000)
                        if (!isCurrent() || !player.playWhenReady || player.playbackState != Player.STATE_IDLE ||
                            player.playerError?.timestampMs != error.timestampMs) return@launch
                        if (SystemClock.elapsedRealtime() >= deadline) {
                            return@launch player.pauseAfterFailure("网络未恢复，点击播放重试")
                        }
                    } while (playbackLink(context) == NetworkState.PlaybackLink.Offline)
                } finally {
                    if (generation == recoveryGeneration) waitingForNetwork = false
                }
                val alternativeQuality = NetworkState.playQuality(context).takeIf { MeloraSettings.autoSwitchSource.value }
                if (slot?.resumeSourcePlan(resolution, alternativeQuality) == false) return@launch
                return@launch prepare("网络已恢复，正在继续播放…")
            }
            if (resolution != null) {
                error.retryNetworkSource(slot, resolution)?.let { return@launch prepare(it) }
            }
            if (!isCurrent()) return@launch
            if (link == NetworkState.PlaybackLink.Unvalidated) {
                player.pauseAfterFailure("当前网络无法连接音源，点击播放重试")
            } else player.advanceAfterFailure(error)
        }
    }

    private fun PlaybackException.retryNetworkSource(
        slot: TrackRegistry.Slot,
        resolution: TrackRegistry.Resolution,
    ): String? {
        val resourceId = resolution.resourceId ?: return null
        if (rejectsAudioFile()) SourceResolver.rejectResource(resourceId)
        val expiredUrl = expiredPlaybackUrl()
        if (expiredUrl != null) SourceResolver.invalidateUrl(expiredUrl)
        val retry = errorRecovery.networkRetry(
            resourceId, expiredUrl, SystemClock.elapsedRealtime(), MeloraSettings.autoSwitchSource.value,
        ) ?: return null
        if (!slot.reselect(resolution, retry)) return null
        return when {
            errorCode == ERROR_CODE_AUDIO_PREVIEW -> "当前音源只有试听片段，正在尝试其它可用资源…"
            expiredUrl != null -> "播放链接失效，正在尝试其它可用资源…"
            else -> "当前音源无法播放，正在尝试其它可用资源…"
        }
    }

    private fun Player.pauseAfterFailure(message: String) {
        pause()
        showMessage(message, Kind.Failure)
    }

    private fun Player.advanceAfterFailure(error: PlaybackException) {
        // 按已耗尽恢复机会的曲目计数，而不是把同曲第二次换源当成第三首失败。
        if (++consecutiveErrors >= 3) {
            consecutiveErrors = 0
            return pauseAfterFailure("多个播放链接解析失败，已停止播放")
        }
        val code = error.errorCodeName
        val reason = when {
            error.errorCode == ERROR_CODE_AUDIO_PREVIEW -> "音源只有试听片段"
            code.contains("TIMEOUT", ignoreCase = true) -> "网络连接超时"
            code.contains("NETWORK", ignoreCase = true) -> "网络连接失败"
            code.contains("IO", ignoreCase = true) -> "音源无法访问"
            code.contains("PARSING", ignoreCase = true) || code.contains("DECODER", ignoreCase = true) -> "音频解码失败"
            else -> "音源不可用"
        }
        val failure = "播放失败（$reason）"
        val stop = { pauseAfterFailure("$failure，点击播放重试") }
        if (advanceToNext(this, stop)) showMessage("$failure，已尝试跳过", Kind.Recovery) else stop()
    }

    internal fun buildItem(
        track: UiTrack,
        requestMetadata: MediaItem.RequestMetadata = MediaItem.RequestMetadata.EMPTY,
    ): MediaItem {
        val raw = track.raw
        val isLocal = track.source == LocalSong.SOURCE
        val local = if (isLocal) LocalMediaStore.matchTrack(track) else null
        val savedCue = if (isLocal) CueTrack.fromJson(raw) else null
        val cue = if (local == null) savedCue else local.cue
        if (local != null && (raw?.optString("localUri") != local.uri ||
                raw.optString("localFolder") != local.folder || savedCue != cue)) {
            TrackRegistry.register(track.copy(raw = JSONObject(raw?.toString() ?: "{}")
                .put("localUri", local.uri).put("localFolder", local.folder).put("cue", cue?.toJson())))
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .apply {
                if (MeloraSettings.showNotificationCover.value) {
                    playableArtworkUri(track.artwork)?.let { setArtworkUri(it.toUri()) }
                }
            }
            .build()
        // 队列只保存歌曲身份；真实打开时统一读取当前网络/偏好，不把旧音质冻结在队列里。
        val uri = if (track.isOnline) TrackRegistry.songUri(track.audioUid, track.downloadUri) else track.audioUid.toUri()
        return MediaItem.Builder()
            .setMediaId(track.audioUid)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .setRequestMetadata(requestMetadata)
            .apply {
                cue?.let { clip ->
                    val spec = local?.audioSpecification ?: AudioSpecification.fromLocal(
                        raw?.optString("mimeType"), raw?.optString("localUri").orEmpty(), 0, 0)
                    // 按样本裁剪的音频在渲染器内处理分轨边界，无需在每个分轨起点重置音轨。
                    val pcmClip = when (spec.mimeType) {
                        "audio/mpeg", "audio/mp4a-latm", "audio/aac", "audio/mp4", "audio/x-m4a",
                        "audio/opus", "audio/ogg", "application/ogg", "audio/vorbis",
                        "audio/x-ms-wma", "audio/wma" -> true
                        else -> spec.isLossless && !spec.isDsd
                    }
                    val range = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.startMs)
                        .setStartsAtKeyFrame(pcmClip)
                    clip.endMs?.let { range.setEndPositionMs(it) }
                    setClippingConfiguration(range.build())
                }
            }
            .build()
    }

    // 为手动加入的队列项保留独立身份；同一 UID 可在删除后再次加入。
    private fun buildManualQueueItem(track: UiTrack): MediaItem {
        val insertion = ++manualQueueInsertion
        val metadata = MediaItem.RequestMetadata.Builder()
            .setExtras(Bundle().apply { putLong(MANUAL_QUEUE_INSERTION, insertion) })
            .build()
        return buildItem(track, metadata)
    }

    private fun Player.switchSelectedFile(index: Int, track: UiTrack) {
        val chosenFile = track.downloadUri ?: return
        val item = getMediaItemAt(index)
        if (item.downloadedAudioUri() == chosenFile) return
        val position = currentPosition.takeIf { index == currentMediaItemIndex && playbackState != Player.STATE_ENDED }
        replaceMediaItem(index, buildItem(track, item.requestMetadata))
        if (position != null) seekTo(index, position)
    }

    private fun playQueueNow(
        tracks: List<UiTrack>,
        startIndex: Int,
        queueId: String?,
        startPositionMs: Long? = null,
        sourceUids: List<String>? = null,
    ) {
        interruptRecovery()
        if (tracks.isEmpty()) return
        val player = controller
        if (player == null) {
            pendingPlayback = PendingPlaybackSelection(tracks, startIndex, queueId, startPositionMs = startPositionMs)
            _state.value = _state.value.copy(pendingQueueId = queueId)
            return
        }
        val index = startIndex.coerceIn(tracks.indices)
        bookQueue?.stop()
        errorRecovery.reset()
        consecutiveErrors = 0
        currentQueueId = queueId
        if (queueId != null) collectionSource = CollectionQueueSource(sourceUids ?: tracks.map(UiTrack::audioUid))
        _state.value = _state.value.copy(pendingQueueId = null, notice = null)
        TrackRegistry.registerAll(tracks)
        val items = tracks.mapIndexed { slot, track ->
            val item = buildItem(track)
            if (slot == index) PlaybackService.markQueueReplacementFromSelection(item) else item
        }
        prefetchTrack(tracks[index])
        if (startPositionMs == 0L) {
            // 相同章节重建队列前先归零，避免离场事件把旧位置写回刚清除的断点。
            if (player.currentMediaItem?.mediaId == tracks[index].audioUid) player.seekTo(0L)
            OnlineSong.from(tracks[index].raw)?.takeIf { it.isBookChapter }?.let { song ->
                appContext?.let { BookListeningProgress.restart(it, song) }
            }
        }
        player.setMediaItems(items, index, startPositionMs ?: C.TIME_UNSET)
        val book = OnlineSong.from(tracks[index].raw)?.bookAlbumRef()
        if (book != null && queueId == book.queueId &&
            tracks.all { OnlineSong.from(it.raw)?.bookAlbumRef() == book }
        ) bookQueue?.start(book)
        player.prepareAndPlay()
        saveQueue(force = true)
        publish()
        appContext?.let(::checkLocalQueue)
    }

    private fun appendRoamingSongs(player: Player, songs: List<OnlineSong>) {
        val source = collectionSource ?: return
        // 到过此漫游队列的曲目即使被手动移除，也不再次加入。
        val additions = songs.filterNot { it.audioUid in source.knownCounts }.map(UiTrack::fromOnline)
        if (additions.isEmpty()) return
        val uids = additions.map(UiTrack::audioUid)
        collectionSource = source.copy(visibleUids = source.visibleUids + uids, knownUids = source.knownUids + uids)
        TrackRegistry.registerAll(additions)
        appendRoamingMediaItems(player, additions.map(::buildItem))
    }

    /** 单曲/整队列共享预热入口，保留本地优先与解析 single-flight。 */
    private fun prefetchTrack(track: UiTrack) {
        urlPrefetchJob?.cancel()
        urlPrefetchUid = track.audioUid
        val context = appContext ?: return
        if (!needsNetworkPrefetch(track)) return
        urlPrefetchJob = scope.launch(Dispatchers.IO) {
            val song = OnlineSong.from(track.raw) ?: return@launch
            recoverableOrNull { prefetchPlaybackUrl(context, song) }
        }
    }

    /**
     * 卡片队列唯一入口：缓存快照即播，过期后台单飞刷新，不改变当前队列/进度。
     * 无缓存时发布 pending，切换卡片取消旧等待者，网络结果不抢播。
     * 推荐器负责缓存时可直接加载，不再写一份队列目录缓存。
     */
    internal fun <T : Any> requestQueue(
        context: Context,
        queueId: String,
        cacheKey: String?,
        songs: (T) -> List<OnlineSong>,
        container: ((List<OnlineSong>) -> UserLibrary.PlayContainer)? = null,
        cacheTtlMs: Long = OnlineCache.CATALOG_TTL_MS,
        codec: PageCodec<T>? = null,
        acceptCached: (T) -> Boolean = { true },
        load: suspend () -> T,
    ) {
        val valid: (T) -> Boolean = { songs(it).isNotEmpty() && acceptCached(it) }
        suspend fun fetch(): T = when {
            cacheKey == null -> load()
            codec == null -> OnlineCache.refresh(cacheKey, cacheTtlMs, acceptCached = valid, cacheResult = valid, load = load)
            else -> OnlineCache.refreshPage(
                context, cacheKey, cacheTtlMs, codec,
                acceptCached = valid, cacheResult = { songs(it).isNotEmpty() }, load = load,
            )
        }
        fun playSnapshot(value: T) {
            val snapshot = songs(value)
            check(snapshot.isNotEmpty()) { "暂无可播放内容" }
            playQueue(context, snapshot.map(UiTrack::fromOnline), 0, queueId, container?.invoke(snapshot))
            if (cacheKey != null && OnlineCache.get<T>(cacheKey, cacheTtlMs)?.let(valid) != true) {
                scope.launch(Dispatchers.IO) { recoverableOrNull { fetch() } }
            }
        }
        val cached = cacheKey?.let { OnlineCache.peek<T>(it) }
        if (cached != null && songs(cached).isNotEmpty()) {
            playSnapshot(cached)
            return
        }
        if (_state.value.pendingQueueId == queueId) return
        // 目录未返回前只登记意图，不启动服务或恢复旧队列自动播放。
        beginQueueSelection()
        _state.value = _state.value.copy(pendingQueueId = queueId, notice = null)
        // 先登记任务身份，再启动，避免同步缓存完成或旧请求取消回调抢占新请求。
        queueLoadJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val restored = if (cacheKey != null && codec != null) OnlineCache.hydrate(context, cacheKey, codec) else null
                if (queueLoadJob !== coroutineContext[Job]) return@launch
                val fetched = restored?.takeIf { songs(it).isNotEmpty() } ?: fetch()
                check(songs(fetched).isNotEmpty()) { "暂无可播放内容" }
                if (queueLoadJob === coroutineContext[Job]) {
                    queueLoadJob = null
                    // 冷/热目录都必须经过同一个本地资源与音源检查入口。
                    playSnapshot(fetched)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (queueLoadJob === coroutineContext[Job]) {
                    showMessage(error.catalogMessage("播放失败"))
                }
            } finally {
                if (queueLoadJob === coroutineContext[Job]) {
                    queueLoadJob = null
                    _state.value = _state.value.copy(pendingQueueId = null)
                }
            }
        }
        queueLoadJob?.start()
    }

    /** 听书卡片“播放全部”：保留完整目录快照的分页信息，后续章节由播放层续页。 */
    fun playBook(context: Context, playlist: OnlinePlaylist) {
        val book = bookAlbumRef(playlist.source, playlist.id) ?: return
        try {
            BookChapterCache.checkAvailable(book)
        } catch (error: KwBookUnavailableException) {
            cancelPendingPlayback()
            showMessage(error.message)
            return
        }
        val key = BookChapterCache.key(book, 1)
        val container = UserLibrary.PlayContainer("book", book.playlistId, playlist.name, playlist.img,
            book.source, book.queueId, artist = playlist.author)
        requestQueue<KwBookApi.BookChapters>(
            context, book.queueId, key, { it.items },
            container = { chapters -> container.copy(img = container.img ?: chapters.firstOrNull()?.img) },
            cacheTtlMs = Long.MAX_VALUE,
            codec = BookChapterCache.codec(book, 1),
            acceptCached = { OnlineCache.get<KwBookApi.BookChapters>(key, BookChapterCache.ttlMs(it)) === it },
        ) {
            OnlineRepository.bookChapters(context, book.source, book.id, 1).also {
                check(BookChapterCache.accepts(book, 1, it)) { "听书目录加载失败，请重试" }
            }
        }
    }

    /** 任意单章入口都在这里接入同书目录；不会把听书语义散落到各个页面。 */
    private fun playBookChapterNow(track: UiTrack, book: BookAlbumRef, restart: Boolean = false) {
        val player = controller
        if (player != null && bookQueue?.album == book) {
            val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == track.audioUid }
            if (index != null) {
                bookQueue?.cancelAdvance()
                TrackRegistry.register(track)
                player.switchSelectedFile(index, track)
                if (player.playerError != null) { errorRecovery.reset(); consecutiveErrors = 0 }
                if (restart) {
                    OnlineSong.from(track.raw)?.let { song -> appContext?.let { BookListeningProgress.restart(it, song) } }
                    player.seekTo(index, 0L)
                } else if (player.currentMediaItemIndex != index || player.playbackState == Player.STATE_ENDED) {
                    player.seekToDefaultPosition(index)
                }
                bookQueue?.retry()
                player.prepareAndPlay()
                saveQueue(force = true)
                publish()
                return
            }
        }
        val page = OnlineSong.from(track.raw)?.raw?.optInt("bookPage", 0)?.takeIf { it > 0 } ?: 1
        val cached = BookChapterCache.peek(book, page)?.items.orEmpty()
        val index = cached.indexOfFirst { it.audioUid == track.audioUid }
        val tracks = if (index >= 0) cached.mapIndexed { i, song -> if (i == index) track else UiTrack.fromOnline(song) }
            else listOf(track)
        playQueueNow(tracks, index.coerceAtLeast(0), book.queueId, if (restart) 0L else null)
    }

    /** 最近节目按书续听；正在播放同一本书时保留当前章节和实时位置。 */
    fun resumeBook(context: Context, song: OnlineSong) {
        val book = song.bookAlbumRef()
        if (book == null) {
            // 旧记录或其它平台没有可用目录身份，只续听此章节，不猜测专辑或下一章。
            playTrack(context, UiTrack.fromOnline(song))
            return
        }
        val active = controller?.takeIf { it.isConnected }
        val current = active?.currentMediaItem?.let(TrackRegistry::get)
        val currentSong = OnlineSong.from(current?.raw)?.takeIf { it.bookAlbumRef() == book }
        if (active != null && currentSong != null) {
            if (!active.resumeIfCompleted(context, currentSong)) playTrack(context, checkNotNull(current))
            return
        }
        requestBookResume(context, book, song, ended = false)
    }

    /** 冷启动装载的已完播章处于 IDLE，和自然播完一样优先接队列中的下一集。 */
    private fun Player.resumeIfCompleted(context: Context, chapter: OnlineSong): Boolean {
        val book = chapter.bookAlbumRef() ?: return false
        if (playbackState != Player.STATE_ENDED) {
            if (playbackState != Player.STATE_IDLE || playWhenReady || playerError != null || currentPosition != 0L ||
                bookQueue?.album != book || !MeloraSettings.rememberProgress.value) return false
            val point = BookListeningProgress.readQueuePoint(context, book)
            if (point?.completed != true || point.song.audioUid != chapter.audioUid) return false
        }
        continueAfterChapter(context, book, chapter)
        return true
    }

    private fun Player.continueAfterChapter(context: Context, book: BookAlbumRef, chapter: OnlineSong) {
        if (bookQueue?.album == book && hasNextMediaItem()) {
            // 刚装载的控制器可能尚未收到下一集命令，顺序队列直接定位已知下标。
            jumpTo(currentMediaItemIndex + 1)
            publish()
        } else {
            requestBookResume(context, book, chapter, ended = true)
        }
    }

    private fun requestBookResume(context: Context, book: BookAlbumRef, song: OnlineSong, ended: Boolean) {
        // 断点和后续目录都可取消，恢复期间保留当前音频。
        appContext = context.applicationContext
        beginQueueSelection()
        _state.value = _state.value.copy(pendingQueueId = book.queueId, notice = null)
        queueLoadJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val saved = if (ended) null else withContext(Dispatchers.IO) { BookListeningProgress.read(context, song) }
                val chapter = saved?.song ?: song
                val completed = ended || saved?.completed == true
                val following = if (completed) withContext(Dispatchers.IO) {
                    followingBookChapters(chapter, ::loadBookWindow)
                } else emptyList()
                if (queueLoadJob !== coroutineContext[Job]) return@launch
                queueLoadJob = null
                _state.value = _state.value.copy(pendingQueueId = null)
                if (!completed) playTrack(context, UiTrack.fromOnline(chapter))
                else if (following.isEmpty()) postMessage(context, "这本书已听完")
                else {
                    val next = following.first()
                    playQueue(context, following.map(UiTrack::fromOnline), 0, book.queueId,
                        UserLibrary.PlayContainer("book", book.playlistId, next.albumName.ifBlank { chapter.albumName.ifBlank { chapter.name } },
                            next.img ?: chapter.img, book.source, book.queueId, artist = next.singer.ifBlank { chapter.singer }))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (queueLoadJob === coroutineContext[Job]) postMessage(context, error.message ?: "续听失败，请打开专辑选择章节")
            } finally {
                if (queueLoadJob === coroutineContext[Job]) {
                    queueLoadJob = null
                    _state.value = _state.value.copy(pendingQueueId = null)
                }
            }
        }
        queueLoadJob?.start()
    }

    fun restartBookChapter(context: Context, song: OnlineSong) {
        val book = song.bookAlbumRef()
        val track = UiTrack.fromOnline(song)
        val container = book?.let { UserLibrary.PlayContainer(
            "book", it.playlistId, song.albumName.ifBlank { song.name }, song.img, it.source, it.queueId,
            artist = song.singer,
        ) }
        requestPlayback(context, track, container) {
            if (book != null) playBookChapterNow(track, book, restart = true)
            else playQueueNow(listOf(track), 0, null, startPositionMs = 0L)
        }
    }

    /** 播放全部、随机或批量播放，始终使用调用方给出的完整顺序。 */
    fun playQueue(
        context: Context,
        tracks: List<UiTrack>,
        startIndex: Int = 0,
        queueId: String? = null,
        container: UserLibrary.PlayContainer? = null,
    ) {
        if (tracks.isEmpty()) return
        requestPlayback(context, tracks[startIndex.coerceIn(tracks.indices)], container) {
            playQueueNow(tracks, startIndex, queueId ?: container?.queueId)
        }
    }

    /** 整理大歌单与本地文件检查共用点播任务，后一次点歌或清空队列会撤销前一次。 */
    internal fun playLibrarySong(context: Context, source: LibraryPlaybackSource, startIndex: Int, queueId: String) {
        val song = source.songs.getOrNull(startIndex) ?: return
        beginQueueSelection()
        playbackPreflight = scope.launch(start = CoroutineStart.LAZY) {
            val uids = source.orderedUids()
            playbackPreflight = null
            playFromCollection(context, UiTrack.fromOnline(song), startIndex, queueId, sourceUids = uids) {
                UiTrack.fromOnline(source.songs[it])
            }
        }
        playbackPreflight?.start()
    }

    /** 主线程比对可见的来源批次，保留用户在播放队列里的插入、移除和调整顺序。 */
    internal fun isCurrentCollection(queueId: String, songs: List<OnlineSong>): Boolean {
        val visible = collectionSource?.visibleUids ?: return false
        return currentQueueId == queueId && songs.isNotEmpty() && visible.size == songs.size &&
            songs.indices.all { visible[it] == songs[it].audioUid }
    }

    /**
     * 点选集合中的一行。UID 和取曲函数必须来自同一份快照。
     * 固定推荐按来源顺序识别批次，每日推荐补齐后可继续使用同一队列。
     */
    fun playFromCollection(
        context: Context,
        selected: UiTrack,
        startIndex: Int,
        queueId: String? = null,
        container: UserLibrary.PlayContainer? = null,
        sourceUids: List<String>,
        sourceMayGrow: Boolean = true,
        trackAt: (Int) -> UiTrack,
    ) {
        if (sourceUids.getOrNull(startIndex) != selected.audioUid) return
        if (OnlineSong.from(selected.raw)?.isBookChapter == true) {
            playTrack(context, selected)
            return
        }
        requestPlayback(context, selected, container) {
            playCollectionNow(selected, startIndex, queueId ?: container?.queueId, sourceUids, sourceMayGrow, trackAt)
        }
    }

    private fun playCollectionNow(
        selected: UiTrack,
        startIndex: Int,
        queueId: String?,
        sourceUids: List<String>,
        sourceMayGrow: Boolean,
        trackAt: (Int) -> UiTrack,
    ) {
        val player = controller
        if (player == null) {
            // 连接就绪后才知道能否复用已保存的队列。列表仍可按索引检查和裁剪。
            val pendingTracks = object : AbstractList<UiTrack>() {
                override val size = sourceUids.size
                override fun get(index: Int) = if (index == startIndex) selected else trackAt(index)
            }
            pendingPlayback = PendingPlaybackSelection(
                pendingTracks, startIndex, queueId, collectionUids = sourceUids, sourceMayGrow = sourceMayGrow,
            )
            _state.value = _state.value.copy(pendingQueueId = queueId)
            return
        }
        restoreQueue(player, autoPlay = false)
        val source = collectionSource
        val dailyWasExtended = queueId == DAILY_RECOMMENDATION_QUEUE_ID && source?.hasOriginalOrder == true &&
            source.visibleUids.size < sourceUids.size &&
            sourceUids.subList(0, source.visibleUids.size) == source.visibleUids
        if (source == null || queueId == null || queueId != currentQueueId || bookQueue?.album != null ||
            player.mediaItemCount == 0 || (!sourceMayGrow && source.visibleUids != sourceUids && !dailyWasExtended)
        ) {
            playQueueNow(sourceUids.indices.map(trackAt), startIndex, queueId, sourceUids = sourceUids)
            return
        }
        interruptRecovery()
        val update = collectionQueueUpdate(source, sourceUids, startIndex, player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
        collectionSource = update.source
        for (insertion in update.insertions.asReversed()) {
            val additions = insertion.sourceIndices.map(trackAt)
            TrackRegistry.registerAll(additions)
            player.addMediaItems(insertion.index, additions.map(::buildItem))
        }
        _state.value = _state.value.copy(pendingQueueId = null, notice = null)
        TrackRegistry.register(selected)
        player.switchSelectedFile(update.targetIndex, selected)
        if (player.playerError != null) { errorRecovery.reset(); consecutiveErrors = 0 }
        if (player.currentMediaItemIndex != update.targetIndex || player.playbackState == Player.STATE_IDLE) prefetchTrack(selected)
        if (player.currentMediaItemIndex != update.targetIndex || player.playbackState == Player.STATE_ENDED) {
            player.seekToDefaultPosition(update.targetIndex)
        }
        player.prepareAndPlay()
        val sourceChanged = update.source !== source || update.insertions.isNotEmpty()
        if (!sourceChanged && lastSavedQueue?.matches(player) == true) checkpointQueuePosition(player)
        else saveQueue(force = sourceChanged, player = player)
        publish()
        if (update.insertions.isNotEmpty()) appContext?.let(::checkLocalQueue)
    }

    /** 无源只拦截新网络解析；离线资源先检查，失败时不改队列、不打断当前音乐。 */
    private fun requestPlayback(
        context: Context, track: UiTrack, container: UserLibrary.PlayContainer?,
        download: DownloadCenter.Record? = null, play: (UiTrack) -> Unit,
    ) {
        // 新点歌立即撤销旧目录请求；不能等离线缓存检查结束后才取消，导致旧结果抢播。
        beginQueueSelection()
        fun select(available: UiTrack) {
            appContext = context.applicationContext
            consumeMessage()
            if (controllerFuture == null) connect(context, allowAutoPlay = false)
            // 本地文件或音源检查通过后，新选择才接管当前播放。
            pendingContainerHistory = null
            play(available)
            if (container != null) {
                val pending = pendingPlayback
                if (pending != null) pendingPlayback = pending.copy(container = container)
                else controller?.let { confirmContainerSelection(it, container, available.audioUid) }
            }
        }
        val localUri = track.explicitLocalResourceUri()?.toUri()
        val localTrack = localUri != null || track.source == LocalSong.SOURCE || download != null
        if (!localTrack && (controller?.currentMediaItem?.mediaId == track.audioUid ||
            com.leyu.melora.playback.sdk.LxScriptPool.hasEnabledScripts(context) ||
            LocalMediaStore.matchTrack(track) != null || DownloadCenter.saved(track.audioUid) != null)) {
            select(track)
            return
        }
        playbackPreflight = scope.launch {
            val available = withContext(Dispatchers.IO) {
                when {
                    download != null -> Downloader.downloadedUri(context, download)
                        ?.let { track.copy(downloadUri = it.toString()) }
                    localTrack -> track.takeIf { localUri != null && canReadLocalAudio(context, localUri) }
                    else -> OnlineSong.from(track.raw)?.let { song ->
                        AudioCacheStore.cachedPlaybackResource(context, song, NetworkState.playQuality(context))
                    }?.let { track }
                }
            }
            playbackPreflight = null
            if (available == null && (localTrack || !com.leyu.melora.playback.sdk.LxScriptPool.hasEnabledScripts(context))) {
                postMessage(context, if (localTrack) LOCAL_AUDIO_UNAVAILABLE_MESSAGE else SourceResolver.NO_SOURCE_MESSAGE)
                return@launch
            }
            select(available ?: track)
        }
    }

    /** 单曲与听书章节入口（搜索结果、榜单卡片预览、零散单曲及听书章节）：保留现有队列，已有曲目直接跳转，否则在当前曲目后插入一首；听书章节进入目录续播。 */
    fun playTrack(
        context: Context, track: UiTrack, container: UserLibrary.PlayContainer? = null,
        download: DownloadCenter.Record? = null,
    ) {
        val book = OnlineSong.from(track.raw)?.bookAlbumRef()
        val origin = container ?: book?.let {
            UserLibrary.PlayContainer("book", it.playlistId, track.album.ifBlank { track.title }, track.artwork,
                it.source, it.queueId, artist = track.artist)
        }
        requestPlayback(context, track, origin, download = download) { selected ->
            if (book != null) playBookChapterNow(selected, book) else playTrackNow(selected)
        }
    }

    internal fun playDownloaded(context: Context, record: DownloadCenter.Record) {
        if (_state.value.isCurrentDownload(record)) return toggle()
        val song = record.song ?: return
        if (!record.hasSavedResource) return postMessage(context, LOCAL_AUDIO_UNAVAILABLE_MESSAGE)
        playTrack(context, UiTrack.fromOnline(song), download = record)
    }

    private fun playTrackNow(track: UiTrack) {
        interruptRecovery()
        val player = controller
        if (player == null) {
            pendingPlayback = PendingPlaybackSelection(listOf(track), insertSingle = true)
            return
        }
        // 冷启动直接点歌曲也保留上次队列，但不能先触发旧歌自动播放/解析。
        restoreQueue(player, autoPlay = false)
        bookQueue?.stop()
        val target = singleTrackQueueTarget(player.mediaItemCount, player.currentMediaItemIndex, track.audioUid) {
            player.getMediaItemAt(it).mediaId
        }
        TrackRegistry.register(track)
        val changingTrack = player.currentMediaItem?.mediaId != track.audioUid
        if (player.playerError != null) { errorRecovery.reset(); consecutiveErrors = 0 }
        if (changingTrack || player.playbackState == Player.STATE_IDLE) prefetchTrack(track)
        if (target.insert) {
            currentQueueId = null
            player.addMediaItem(target.index, buildItem(track))
        } else player.switchSelectedFile(target.index, track)
        if (player.currentMediaItemIndex != target.index || player.playbackState == Player.STATE_ENDED) {
            player.seekToDefaultPosition(target.index)
        }
        player.prepareAndPlay()
        saveQueue(force = true)
        publish()
        appContext?.let(::checkLocalQueue)
    }

    /** 批量追加只修改队尾，不解析音源、不打断当前播放；同一UID只加入一次。 */
    fun addToQueue(context: Context, tracks: List<UiTrack>) {
        appContext = context.applicationContext
        if (tracks.isEmpty()) {
            showMessage("没有可加入的歌曲")
            return
        }
        val player = controller
        if (player == null) {
            showMessage("播放服务尚未就绪，请稍后重试")
            return
        }
        restoreQueue(player, autoPlay = false)
        val queued = (0 until player.mediaItemCount).mapTo(hashSetOf()) { player.getMediaItemAt(it).mediaId }
        val additions = tracks.filter { queued.add(it.audioUid) }
        if (additions.isEmpty()) {
            showMessage("歌曲已在播放队列中")
            return
        }
        bookQueue?.stop()
        TrackRegistry.registerAll(additions)
        player.addMediaItems(additions.map(::buildManualQueueItem))
        saveQueue(force = true)
        showMessage("已加入播放队列 ${additions.size} 首")
        publish()
    }

    fun addToQueueNext(context: Context, track: UiTrack) {
        appContext = context.applicationContext
        val player = controller
        if (player == null || !player.isSessionCommandAvailable(PlaybackSessionCallback.QueueNext)) {
            showMessage("播放服务尚未就绪，请稍后重试")
            return
        }
        val uid = track.audioUid
        if (TrackRegistry.get(uid) == null) TrackRegistry.register(track)
        val request = Any()
        pendingNextTracks[request] = uid
        val from = player.currentMediaItem?.playbackSlotKey()
        val handler = Handler(player.applicationLooper)
        fun finish(response: SessionResult?) {
            if (pendingNextTracks.remove(request) == null || controller !== player) return
            showMessage(
                if (response?.resultCode == SessionResult.RESULT_SUCCESS) response.extras.getString(PlaybackSessionCallback.MESSAGE)
                else "设置下一首失败，请重试",
            )
            publish()
        }
        // Media3 在本轮主线程消息末尾统一提交播放器操作。自定义指令也排在该次提交之后。
        handler.post {
            if (request !in pendingNextTracks) return@post
            if (controller !== player || player.currentMediaItem?.playbackSlotKey() != from) {
                pendingNextTracks.remove(request)
                return@post
            }
            val result = try {
                player.sendCustomCommand(PlaybackSessionCallback.QueueNext, Bundle().apply { putString(PlaybackSessionCallback.TRACK_UID, uid) })
            } catch (error: Exception) {
                reportPlaybackFailure("设置下一首", error)
                return@post finish(null)
            }
            result.addListener({ finish(runCatching { result.get() }.getOrNull()) }, { handler.post(it) })
        }
    }

    /** 服务退役的条目仍可能存在于控制器刚提交的新队列中。 */
    internal fun forgetRetiredTracks(uids: Set<String>) {
        if (uids.isEmpty()) return
        val protected = controller?.let { player ->
            (0 until player.mediaItemCount).mapTo(hashSetOf()) { player.getMediaItemAt(it).mediaId }
        }.orEmpty()
        TrackRegistry.forget(uids.filterNot { it in protected || pendingNextTracks.containsValue(it) })
    }

    /** 只由本应用的会话命令调用；原始队列与随机后继必须在同一个实际播放器上同步修改。 */
    @androidx.annotation.OptIn(UnstableApi::class)
    internal fun applyQueueNext(player: ExoPlayer, uid: String): String? {
        if (TrackRegistry.get(uid) == null) return null
        // 控制器没有装载过队列时，在实际播放器上同步恢复，避免再发一批异步指令。
        restoreQueue(player, autoPlay = false)
        if (player.currentMediaItem?.mediaId == uid) return "歌曲已在当前播放位置"
        val target = nextTrackQueueTarget(
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
            player.currentMediaItemIndex,
            uid,
        )
        if (target.fromIndex == target.toIndex && !player.shuffleModeEnabled) return "已设为下一首播放"
        // 听书退出时也直接恢复实际播放器的音乐模式，不能等异步控制器命令回来才开启随机。
        bookQueue?.stop(player)
        val shuffleOrder = if (player.shuffleModeEnabled) {
            nextTrackShuffleOrder(player.playbackQueueOrder(), player.currentMediaItemIndex, target)
        } else null
        if (target.fromIndex < 0) player.addMediaItem(target.toIndex, buildManualQueueItem(checkNotNull(TrackRegistry.get(uid))))
        else if (target.fromIndex != target.toIndex) player.moveMediaItem(target.fromIndex, target.toIndex)
        pinnedNext = shuffleOrder?.let { order ->
            player.setShuffleOrder(shuffleWithNextTrack(order.toIntArray(), target.toIndex))
            player.currentMediaItem?.takeIf { player.currentMediaItemIndex != target.toIndex }
                ?.let { NextTrackPin(it, player.getMediaItemAt(target.toIndex)) }
        }
        saveQueue(force = true, player = player)
        return "已设为下一首播放"
    }

    /** 删除确认后的唯一收尾入口；不启动播放服务，冷态队列也同步清理。 */
    fun onLocalFilesDeleted(context: Context, ids: Set<String>, uris: Set<String>): Job = scope.launch {
        runPlaybackMaintenance("清理失效的本地队列") {
            if (ids.isEmpty() && uris.isEmpty()) return@launch
            appContext = context.applicationContext
            val deleted = withContext(Dispatchers.IO) {
                val addresses = uris.withMediaStoreAliases()
                val references = LocalMediaStore.songs.value.filter { it.id in ids || it.uri in addresses }
                val files = DeletedLocalFiles(ids + references.map { it.id }, addresses + references.map { it.uri })
                try {
                    LocalMediaStore.removeDeleted(files)
                } catch (error: IOException) {
                    // 文件已经物理删除，资料落盘失败不能阻断队列收尾或使应用崩溃。
                    Log.e(TAG, "删除后的本地歌曲资料保存失败", error)
                }
                DownloadCenter.records.value.filter { it.hasSavedResource && it.savedUri in files.uris }.distinctBy { it.savedUri }.forEach {
                    DownloadCenter.clearSaved(it.id, "本地文件已删除", expectedUri = it.savedUri)
                }
                files
            }
            pendingPlayback = pendingPlayback?.without(deleted)
            if (pendingPlayback?.tracks?.isEmpty() == true) _state.value = _state.value.copy(pendingQueueId = null)
            queuePrefs()?.let { pruneSavedLocalQueue(it, deleted) }
            lastSavedQueue = null
            val player = controller ?: return@launch
            val currentItem = player.currentMediaItem
            val current = currentItem?.let(TrackRegistry::get)
            val restartOnline = currentItem != null && current != null &&
                current.downloadUri == null && current.source != LocalSong.SOURCE &&
                TrackRegistry.resolved(currentItem.mediaId, currentItem.localConfiguration?.uri)?.localUri in deleted.uris
            if (current?.let(deleted::matches) == true || restartOnline) interruptRecovery()
            editingQueue = true
            try {
                // 只清本地解析结果，不清其它歌曲的网络地址缓存。
                for (index in 0 until player.mediaItemCount) {
                    val item = player.getMediaItemAt(index)
                    val slot = TrackRegistry.slot(item.mediaId, item.localConfiguration?.uri) ?: continue
                    val resolution = slot.resolution ?: continue
                    if (resolution.localFile?.id in deleted.ids || resolution.localUri in deleted.uris) {
                        slot.reselect(resolution)
                    }
                }
                player.removeDeletedLocalItems(deleted)
                if (player.mediaItemCount == 0) {
                    currentQueueId = null
                    clearCurrentTrackLyrics()
                } else if (restartOnline && player.currentMediaItem?.playbackSlotKey() == currentItem.playbackSlotKey()) {
                    val position = player.currentPosition.coerceAtLeast(0L)
                    val index = player.currentMediaItemIndex
                    player.stop()
                    player.seekTo(index, position)
                    // 暂停时只失效旧读取，等用户恢复再解析；不替用户按播放键。
                    if (player.playWhenReady) player.prepare()
                }
            } finally { editingQueue = false }
            saveQueue(force = true)
            publish()
        }
    }

    /** 重扫可能只改 INDEX 01，分轨 UID 没变。逐项核对真实裁剪区间，覆盖队列里的重复曲目。 */
    internal fun refreshCueClips(player: Player): Boolean {
        var changed = false
        for (index in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            val track = TrackRegistry.get(item) ?: continue
            if (track.source != LocalSong.SOURCE) continue
            val song = LocalMediaStore.matchTrack(track) ?: continue
            val cue = song.cue ?: continue
            val clip = item.clippingConfiguration
            if (clip.startPositionMs == cue.startMs && clip.endPositionMs == (cue.endMs ?: C.TIME_END_OF_SOURCE)) continue

            val updated = UiTrack.fromOnline(song.toOnlineSong())
            val position = if (index == player.currentMediaItemIndex && player.playbackState != Player.STATE_ENDED) {
                val last = cue.endMs?.let { it - cue.startMs - 1 } ?: Long.MAX_VALUE
                player.currentPosition.coerceIn(0L, last)
            } else null
            TrackRegistry.register(updated)
            player.replaceMediaItem(index, buildItem(updated, item.requestMetadata))
            if (position != null) player.seekTo(index, position)
            changed = true
        }
        return changed
    }

    /** 只核验队列引用的文件。媒体库通知/前台恢复触发，IO异步且合并，不扫描全库。 */
    fun checkLocalQueue(context: Context): Job {
        localQueueCheck?.cancel()
        return scope.launch {
            runPlaybackMaintenance("检查本地队列") {
                delay(250)
                val player = controller
                val resources = if (player != null && player.mediaItemCount > 0) {
                    editingQueue = true
                    val changed = try { refreshCueClips(player) } finally { editingQueue = false }
                    if (changed) {
                        saveQueue(force = true)
                        publish(resetPosition = true)
                    }
                    (0 until player.mediaItemCount).mapNotNull { index ->
                        val item = player.getMediaItemAt(index)
                        TrackRegistry.get(item)?.let { track ->
                            localQueueResource(track, TrackRegistry.resolved(item.mediaId, item.localConfiguration?.uri))
                        }
                    }
                } else {
                    val prefs = context.getSharedPreferences(PREFS_QUEUE, Context.MODE_PRIVATE)
                    val array = savedQueueArray(prefs.all[KEY_QUEUE]) ?: JSONArray()
                    (0 until array.length()).mapNotNull {
                        array.optJSONObject(it)?.let(::trackFromJson)?.let { track -> localQueueResource(track) }
                    }
                }
                if (resources.isEmpty()) return@launch
                val missing = withContext(Dispatchers.IO) {
                    resources.distinctBy(LocalQueueResource::uri).filter { (_, uri, folder) ->
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        localFilePresence(context.applicationContext, uri, folder) == LocalFilePresence.Missing
                    }.mapTo(hashSetOf(), LocalQueueResource::uri)
                }
                if (missing.isNotEmpty()) {
                    val ids = resources.mapNotNullTo(hashSetOf()) { if (it.uri in missing) it.id else null }
                    onLocalFilesDeleted(context, ids, missing).join()
                }
            }
        }.also { localQueueCheck = it }
    }

    private val UiTrack.requiresLocalFile: Boolean
        get() = downloadUri != null || !isOnline || source == LocalSong.SOURCE

    private data class LocalQueueResource(val track: UiTrack, val uri: String, val folder: String?) {
        val id: String? get() = if (track.source == LocalSong.SOURCE) track.uid.removePrefix("${LocalSong.SOURCE}_") else null
    }

    private fun localQueueResource(track: UiTrack, resolution: TrackRegistry.Resolution? = null): LocalQueueResource? {
        val uri = resolution?.localUri ?: track.explicitLocalResourceUri() ?: return null
        val folder = resolution?.localFile?.folder?.takeIf(String::isNotBlank) ?: track.raw?.optString("localFolder")
        return LocalQueueResource(track, uri, folder)
    }

    fun removeFromQueue(index: Int) {
        val player = controller ?: return
        if (index !in 0 until player.mediaItemCount) return
        if (currentQueueId == Recommender.ROAM_QUEUE_ID) {
            // 手动加入的歌曲也要记入已见曲目，移除后随漫游队列一起保存。
            val uid = player.getMediaItemAt(index).mediaId
            val source = collectionSource
            if (source != null && uid !in source.knownCounts) {
                collectionSource = source.copy(knownUids = source.knownUids + uid)
            }
        }
        player.removeQueueItems(index..index)
        saveQueue(force = true)
        publish()
    }

    /** 各播放入口都可接管冷启动恢复出的未准备队列，不依赖是否曾按过播放键。 */
    private fun Player.prepareAndPlay() {
        if (playerError != null) currentMediaItem?.let { item ->
            TrackRegistry.slot(item.mediaId, item.localConfiguration?.uri)?.resetLocalFailures()
        }
        if (playbackState == Player.STATE_IDLE) prepare()
        play()
    }

    fun toggle() {
        interruptRecovery()
        val player = controller ?: return
        // ENDED仍可能保留playWhenReady=true；继续收听必须查下一章，而不是误执行pause。
        if (player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE) {
            val chapter = OnlineSong.from(player.currentMediaItem?.let(TrackRegistry::get)?.raw)
            val context = appContext
            if (chapter != null && context != null && player.resumeIfCompleted(context, chapter)) return
        }
        // 缓冲/解析/音频焦点暂时受限时isPlaying为false，但用户仍能暂停等待播放。
        cancelPendingPlayback()
        if (player.playWhenReady) {
            player.pause()
        } else {
            if (player.playerError != null) { errorRecovery.reset(); consecutiveErrors = 0 }
            bookQueue?.retry()
            player.prepareAndPlay()
        }
    }

    fun next() {
        interruptRecovery()
        val player = controller?.takeIf { it.mediaItemCount > 0 } ?: return
        cancelPendingPlayback()
        advanceToNext(player)
    }

    private fun advanceToNext(player: Player, onUnavailable: (() -> Unit)? = null): Boolean {
        val successor = player.nextMediaItemIndex
        if (successor == C.INDEX_UNSET && bookQueue?.requestContinuation(onUnavailable) == true) {
            player.play() // 等待续页，不 prepare 重播当前章节。
        } else {
            if (onUnavailable != null && (successor == C.INDEX_UNSET || successor == player.currentMediaItemIndex)) return false
            player.seekToNextMediaItem()
            player.prepareAndPlay()
        }
        return true
    }

    fun previous() {
        interruptRecovery()
        val player = controller ?: return
        if (player.mediaItemCount == 0) return
        cancelPendingPlayback()
        if (player.currentPosition > 3_000) {
            player.seekTo(0)
        } else {
            player.seekToPreviousMediaItem()
        }
        player.prepareAndPlay()
    }

    fun seekTo(positionMs: Long, play: Boolean = false) {
        // 等待网络时同曲定位仍由当前窗口接管，恢复时使用播放器最新位置。
        if (!waitingForNetwork) interruptRecovery()
        val player = controller ?: return
        if (play) cancelPendingPlayback() else bookQueue?.cancelAdvance()
        // 新队列先发布下标，单参数定位命令此时可能还不可用。按当前槽定位也能区分同曲的多次出现。
        if (player.mediaItemCount > 0 && (player.playbackState != Player.STATE_READY || player.isCurrentMediaItemSeekable)) {
            player.seekTo(player.currentMediaItemIndex, positionMs)
        }
        // 播放出错后仍可能保留播放意图，但处于 IDLE 时仅定位不会重新准备。
        if (play && !waitingForNetwork && (player.playbackState == Player.STATE_IDLE || !player.playWhenReady)) {
            if (player.playerError != null) { errorRecovery.reset(); consecutiveErrors = 0 }
            player.prepareAndPlay()
        }
    }

    fun jumpTo(index: Int) {
        interruptRecovery()
        val player = controller ?: return
        if (index !in 0 until player.mediaItemCount) return
        cancelPendingPlayback()
        player.seekToDefaultPosition(index)
        saveQueue(force = true)
        player.prepareAndPlay()
    }

    fun setSpeed(speed: Float): Boolean {
        val player = controller ?: return false
        if (!player.isConnected || !player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return false
        val desired = normalizePlaybackSpeed(speed)
        if (desired == _state.value.speed) return false
        val book = player.currentMediaItem?.mediaId?.let(TrackRegistry::get)?.isBookChapter == true
        if (!PlaybackService.requestSpeed(book, desired)) return false
        // 数字跟手；位置采样仍用播放器实际生效的速度。
        _state.value = _state.value.copy(speed = desired)
        return true
    }

    fun cycleMode() {
        val player = controller ?: return
        if (bookQueue?.album != null) {
            showMessage("听书按章节顺序播放")
            return
        }
        MeloraSettings.updateMusicPlayMode(player.playMode().next())
        applyMusicPlayMode()
    }

    /** 备份恢复复用同一路径；听书期间只更新待恢复的音乐模式，不打乱章节顺序。 */
    internal fun applyMusicPlayMode() {
        if (controller?.isConnected != true) return
        bookQueue?.applyMusicMode(MeloraSettings.musicPlayMode.value)
        publish()
    }

    private fun invalidateQueueConfirmation() {
        queueRevision++
    }

    private fun beginQueueSelection() {
        invalidateQueueConfirmation()
        cancelPendingPlayback()
    }

    /** 撤销尚未接管播放的请求，暂停和队列内切歌保留已接管的播放来源。 */
    internal fun cancelPendingPlayback() {
        startupPlayback.cancelAutoPlay()
        bookQueue?.cancelAdvance()
        playbackPreflight?.cancel()
        playbackPreflight = null
        // 撤销播放意图必须独立于MediaController是否已经连接。
        _state.value = _state.value.copy(pendingQueueId = null, queueRevision = queueRevision)
        queueLoadJob?.cancel()
        queueLoadJob = null
        pendingPlayback = null
    }

    internal fun onSessionStopped(player: Player) {
        interruptRecovery()
        cancelPendingPlayback()
        // STOP 保留 Media3 的 playWhenReady。清除它，避免输出接管完成后再次起播。
        player.pause()
    }

    internal fun clearQueueIfCurrent(expectedId: String?, expectedRevision: Long) {
        val current = _state.value
        if (expectedRevision == queueRevision && expectedRevision == current.queueRevision && expectedId == current.queueId) {
            clearQueue()
        }
    }

    /** 主动清空才删除持久化队列；不能与通知退出共用删除路径。 */
    fun clearQueue() {
        pendingNextTracks.clear()
        cancelSleepTimer()
        localQueueCheck?.cancel()
        localQueueCheck = null
        interruptRecovery()
        cancelPendingPlayback()
        pendingContainerHistory = null
        urlPrefetchJob?.cancel()
        urlPrefetchUid = null
        AudioCacheStore.cancelPrefetch()
        editingQueue = true
        try {
            bookQueue?.stop()
            controller?.let {
                it.pause()
                it.clearMediaItems()
            }
        } finally {
            editingQueue = false
            clearSavedQueue()
        }
        errorRecovery.reset()
        consecutiveErrors = 0
        clearCurrentTrackLyrics()
        artworkJob?.cancel()
        val previous = _state.value
        _state.value = PlayerUiState(
            ready = controller?.isConnected == true, mode = previous.mode, speed = previous.speed, queueRevision = queueRevision,
        )
        appContext?.let { LocalTagFiller.consider(it, null) }
    }

    /** 通知退出使用服务端实际位置；保存后解除绑定，不能把退出当作清空。 */
    fun exitPlayback(player: Player? = controller) {
        player?.pause()
        saveQueue(player = player)
        player?.stop()
        releaseController()
    }

    /** 与通知统一由实际服务保存断点并退出；连接尚未完成时也必须退役在途播放。 */
    @androidx.annotation.MainThread
    @androidx.annotation.OptIn(UnstableApi::class)
    fun requestExit() {
        if (!PlaybackService.exitIfRunning()) exitPlayback(player = null)
    }

    private fun releaseController() {
        invalidateQueueConfirmation()
        pendingNextTracks.clear()
        pendingRoamingAppend = null
        cancelSleepTimer()
        val previousController = controller
        val previousFuture = controllerFuture
        controller = null
        controllerFuture = null
        presentationTimeline = null
        positionJob?.cancel()
        positionJob = null
        localQueueCheck?.cancel()
        localQueueCheck = null
        musicRoaming?.reset()
        musicRoaming = null
        bookQueue?.stop()
        bookQueue = null
        interruptRecovery()
        errorRecovery.reset()
        consecutiveErrors = 0
        cancelPendingPlayback()
        pendingContainerHistory = null
        urlPrefetchJob?.cancel()
        urlPrefetchUid = null
        AudioCacheStore.cancelPrefetch()
        clearCurrentTrackLyrics()
        artworkJob?.cancel()
        val previous = _state.value
        _state.value = PlayerUiState(mode = previous.mode, speed = previous.speed, queueRevision = queueRevision)
        if (previousFuture != null) MediaController.releaseFuture(previousFuture)
        else previousController?.release()
    }

    /** 提示寿命由发送端管理，不依赖 Activity 是否正在收集播放状态。 */
    private fun showMessage(text: String?, kind: Kind = Kind.General) {
        if (text.isNullOrBlank()) return consumeMessage()
        val notice = PlaybackNotice(text, kind)
        val previous = _state.value
        _state.value = previous.copy(
            notice = notice,
            playbackFailure = when (kind) {
                Kind.Failure -> text
                Kind.Recovery -> null
                Kind.General -> previous.playbackFailure
            },
        )
        scope.launch {
            delay(notice.remainingMs)
            consumeMessage(notice)
        }
    }

    fun consumeMessage(expected: PlaybackNotice? = _state.value.notice) {
        if (expected != null && _state.value.notice === expected) _state.value = _state.value.copy(notice = null)
    }

    /** 睡眠定时：倒计时结束后暂停播放；可选等待当前曲目播完。 */
    fun setSleepTimer(minutes: Int, extendToFinishTrack: Boolean) {
        sleepTimer.start(minutes, extendToFinishTrack)
    }

    fun cancelSleepTimer() {
        sleepTimer.cancel()
    }

    /** 供下载/歌单等外围操作向全局提示通道投递消息。 */
    fun postMessage(context: Context?, text: String) {
        scope.launch { showMessage(text) }
    }

    private const val PREFS_QUEUE = "melora-queue"
    internal const val PREFS_QUEUE_POSITION = "melora-queue-position"
    internal const val KEY_QUEUE = "queue"
    internal const val KEY_QUEUE_INDEX = "index"
    private const val KEY_REMOVED_SOURCE_UIDS = "removedSourceUids"
    private const val KEY_RECOMMENDATION_SOURCE_UIDS = "recommendationSourceUids"
    internal const val KEY_QUEUE_POSITION = "positionMs"
    internal const val KEY_QUEUE_CHECKPOINT = "checkpointId"
    internal const val KEY_QUEUE_NEXT = "nextIndex"
    private const val MAX_SAVED_QUEUE = 200
    private const val DAILY_RECOMMENDATION_QUEUE_ID = "discover.daily"
    private val recommendationQueueIds = setOf(DAILY_RECOMMENDATION_QUEUE_ID, "discover.guess", "discover.new")

    private fun queuePrefs(): android.content.SharedPreferences? =
        appContext?.getSharedPreferences(PREFS_QUEUE, Context.MODE_PRIVATE)

    private fun queuePositionPrefs(): android.content.SharedPreferences? =
        appContext?.getSharedPreferences(PREFS_QUEUE_POSITION, Context.MODE_PRIVATE)

    private fun savedRecommendationSource(value: Any?): List<String>? {
        val array = savedQueueArray(value) ?: return null
        if (array.length() !in 1..MAX_SAVED_QUEUE) return null
        return (0 until array.length()).map { index ->
            (array.opt(index) as? String)?.takeIf(String::isNotBlank) ?: return null
        }
    }

    private fun trackToJson(track: UiTrack): JSONObject = JSONObject().apply {
        // 快照保留原始目录编号，恢复时从 raw 的章节标记重建播放编号。
        put("uid", track.uid)
        put("title", track.title)
        put("artist", track.artist)
        put("album", track.album)
        put("source", track.source)
        put("artwork", track.artwork)
        put("raw", track.raw)
        put("downloadUri", track.downloadUri)
    }

    private fun trackFromJson(obj: JSONObject): UiTrack? {
        val uid = obj.optString("uid").takeIf { it.isNotBlank() } ?: return null
        val source = obj.optString("source")
        val raw = obj.optJSONObject("raw")
        val artwork = obj.optString("artwork").takeIf { it.isNotBlank() }
        // 旧队列可能把某份本地副本的封面写进在线曲目，恢复时只能从目录取默认封面。
        val restoredArtwork = if (raw != null && source != LocalSong.SOURCE &&
            (artwork?.startsWith("file:") == true || artwork?.startsWith("content:") == true)
        ) OnlineSong(raw).img else artwork
        return UiTrack(
            uid = uid,
            title = obj.optString("title"),
            artist = obj.optString("artist"),
            album = obj.optString("album"),
            source = source,
            artwork = restoredArtwork,
            raw = raw,
            downloadUri = obj.optString("downloadUri").takeIf { it.startsWith("file:") || it.startsWith("content:") },
        )
    }

    /** 持久化当前队列（超长队列只保存当前位置附近的窗口），供冷启动恢复 mini 播放条。 */
    internal fun saveQueue(
        force: Boolean = false, player: Player? = controller?.takeIf { it.isConnected }, publishedQueue: List<UiTrack>? = null,
    ) {
        if (editingQueue || player == null) return
        val prefs = queuePrefs() ?: return
        val count = player.mediaItemCount
        if (count == 0) {
            if (force) clearSavedQueue()
            return
        }
        val index = player.currentMediaItemIndex
        val queueId = currentQueueId
        val bookId = (bookQueue?.album ?: player.bookAlbumRef(queueId, TrackRegistry::get))?.id
        val next = pinnedNext?.indexIn(player)
        if (next == null) pinnedNext = null
        val owner = QueueOwner(bookId, queueId, next)
        val saved = lastSavedQueue?.takeIf { !force && it.owner == owner && it.matches(player) }
        if (publishedQueue != null && saved?.published === publishedQueue) return checkpointQueuePosition(player)
        val published = publishedQueue?.takeIf { player.matchesQueue(it) }
        val all = published ?: List(count) { TrackRegistry.get(player.getMediaItemAt(it)) ?: return }
        if (saved != null && saved.keys.matches(all)) {
            lastSavedQueue = saved.copy(published = published)
            return checkpointQueuePosition(player)
        }
        val slot = player.currentMediaItem?.playbackSlotKey() ?: return
        val position = player.currentPosition.coerceAtLeast(0L)
        val start = (index - 50).coerceIn(0, (count - MAX_SAVED_QUEUE).coerceAtLeast(0))
        val window = start until minOf(count, start + MAX_SAVED_QUEUE)
        val array = JSONArray()
        for (i in window) {
            val savedTrack = trackToJson(all[i])
            if (queueId != null && manualQueueInsertion != 0L && player.getMediaItemAt(i).manualInsertion != 0L) {
                savedTrack.put(KEY_MANUAL_QUEUE_ITEM, true)
            }
            array.put(savedTrack)
        }
        // 只保存用户从来源曲目中移除的部分。冷恢复后，200 首落盘窗口以外的曲目仍可从页面补回。
        val known = collectionSource?.knownUids.orEmpty()
        val removed = if (known.size == all.size && all.indices.all { known[it] == all[it].audioUid }) {
            emptyList()
        } else missingCollectionUids(known, all.asSequence().map(UiTrack::audioUid))
        // 用户可编辑正在播放的队列。固定推荐额外保存源列表顺序，用来区分重进同批和点播新批。
        val recommendationSource = collectionSource
            ?.takeIf { queueId != null && queueId in recommendationQueueIds && it.hasOriginalOrder }
            ?.visibleUids?.takeIf { it.size in 1..MAX_SAVED_QUEUE }
        val checkpointId = java.util.UUID.randomUUID().toString()
        prefs.edit {
            if (removed.isEmpty()) remove(KEY_REMOVED_SOURCE_UIDS)
            else putString(KEY_REMOVED_SOURCE_UIDS, JSONArray(removed).toString())
            putString(KEY_RECOMMENDATION_SOURCE_UIDS, recommendationSource?.let { JSONArray(it).toString() })
            putString(KEY_QUEUE, array.toString())
            putInt(KEY_QUEUE_INDEX, index - start)
            if (next != null && next in window) putInt(KEY_QUEUE_NEXT, next - start)
            else remove(KEY_QUEUE_NEXT)
            putLong(KEY_QUEUE_POSITION, position)
            putString(KEY_QUEUE_CHECKPOINT, checkpointId)
            putString("bookId", bookId)
            putString("queueId", queueId)
        }
        lastSavedQueue = SavedQueueSelection(PlaybackQueueKeys(all), slot, index, checkpointId, owner, published)
    }

    /** 服务定时只更新现有快照的位置；曲目/索引不一致时等待结构保存，绝不把B的断点写给A。 */
    internal fun checkpointQueuePosition(player: Player) {
        if (editingQueue) return
        val saved = lastSavedQueue?.takeIf { it.matches(player) } ?: return
        val prefs = queuePositionPrefs() ?: return
        val position = player.currentPosition.coerceAtLeast(0L)
        val values = prefs.all
        if (values[KEY_QUEUE_CHECKPOINT] != saved.checkpointId || values[KEY_QUEUE_POSITION] != position) {
            prefs.edit {
                putString(KEY_QUEUE_CHECKPOINT, saved.checkpointId)
                putLong(KEY_QUEUE_POSITION, position)
            }
        }
    }

    private fun clearSavedQueue() {
        // 队列真正移空后，后续追加内容不能继承已不存在的集合来源。
        currentQueueId = null
        queuePrefs()?.edit { clear() }
        queuePositionPrefs()?.edit { clear() }
        lastSavedQueue = null
    }

    private fun restoredCollectionSource(queueId: String, tracks: List<UiTrack>, values: Map<String, *>): CollectionQueueSource {
        if (queueId in recommendationQueueIds) {
            savedRecommendationSource(values[KEY_RECOMMENDATION_SOURCE_UIDS])?.let { return CollectionQueueSource(it) }
        }
        val uids = tracks.map(UiTrack::audioUid)
        val removed = savedQueueArray(values[KEY_REMOVED_SOURCE_UIDS])
        val known = if (removed == null) uids else uids +
            (0 until removed.length()).mapNotNull { removed.opt(it) as? String }
        return CollectionQueueSource(uids, known, hasOriginalOrder = false)
    }

    /** 冷启动恢复上次队列（不自动播放时保持暂停，仅让 mini 播放条出现）。 */
    private fun restoreQueue(player: Player, autoPlay: Boolean = MeloraSettings.autoPlayOnStart.value): QueueRestoreResult {
        if (player.mediaItemCount > 0) {
            // 重连仍存活的服务时先恢复听书上下文，再应用音乐偏好，不能把章节改为随机播放。
            if (bookQueue?.album == null) player.bookAlbumRef(currentQueueId, TrackRegistry::get)?.let { bookQueue?.start(it, player) }
            return QueueRestoreResult.Restored
        }
        val prefs = queuePrefs() ?: return QueueRestoreResult.Unavailable
        val values = prefs.all
        val savedQueue = values[KEY_QUEUE] ?: return QueueRestoreResult.Empty
        val array = savedQueueArray(savedQueue) ?: return QueueRestoreResult.Unavailable
        if (array.length() == 0) return QueueRestoreResult.Empty
        val kept = ArrayList<Int>(array.length())
        val savedTracks = (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let(::trackFromJson)?.also { kept.add(i) }
        }
        if (savedTracks.isEmpty()) return QueueRestoreResult.Unavailable
        val cursor = SavedQueueCursor(values, kept, afterLast = kept.lastIndex)
        val queueIndex = cursor.index
        val savedQueueId = values["queueId"] as? String
        val savedBookId = values["bookId"] as? String
        val book = OnlineSong.from(savedTracks[queueIndex].raw)?.bookAlbumRef()?.takeIf { album ->
            album.id == savedBookId && (savedQueueId == null || savedQueueId == album.queueId) &&
                savedTracks.all { OnlineSong.from(it.raw)?.bookAlbumRef() == album }
        }
        // 无效条目过滤后按原位置映射（不能按uid去重）；替代曲目不继承失效条目的断点。
        val useSavedPosition = cursor.sameSelection && MeloraSettings.rememberProgress.value
        val queuePosition = savedQueuePosition(values, queuePositionPrefs()?.all.orEmpty()).takeIf { useSavedPosition } ?: C.TIME_UNSET
        // 先对齐整书断点，再装载媒体项。即便保持暂停，装载旧章也会触发服务重写章节指针。
        val point = if (book != null && useSavedPosition) appContext?.let { BookListeningProgress.readQueuePoint(it, book) } else null
        val target = point?.song?.takeUnless { it.audioUid == savedTracks[queueIndex].audioUid }
        val targetIndex = target?.let { song -> savedTracks.indexOfFirst { it.audioUid == song.audioUid } } ?: queueIndex
        // 断点在落盘窗口外时，从目标章节重新接集，不能把旧窗口拼在它后面。
        val tracks = if (target != null && targetIndex < 0) listOf(UiTrack.fromOnline(target)) else savedTracks
        val index = targetIndex.coerceAtLeast(0)
        val position = point?.positionMs ?: queuePosition
        TrackRegistry.registerAll(tracks)
        currentQueueId = savedQueueId ?: book?.queueId
        currentQueueId?.let { queueId ->
            // 旧听书快照缺少来源，只补这个字段，保留原队列、索引和断点。
            if (savedQueueId == null) prefs.edit { putString("queueId", currentQueueId) }
            collectionSource = restoredCollectionSource(queueId, tracks, values)
        }
        val items = tracks.mapIndexed { i, track ->
            val manual = tracks === savedTracks && array.optJSONObject(kept[i])?.optBoolean(KEY_MANUAL_QUEUE_ITEM) == true
            if (manual) buildManualQueueItem(track) else buildItem(track)
        }
        val next = if (book == null) cursor.next else null
        pinnedNext = next?.let { NextTrackPin(items[index], items[it], restoring = true) }
        player.setMediaItems(items, index, position)
        if (book != null) bookQueue?.start(book, player)
        // 设定媒体项时可能同步触发队列保存。此处沿用最新快照的身份，避免检查点仍引用旧快照。
        val stored = prefs.all
        val existingCheckpointId = stored[KEY_QUEUE_CHECKPOINT] as? String
        val checkpointId = existingCheckpointId ?: java.util.UUID.randomUUID().toString()
        val storedPosition = stored[KEY_QUEUE_POSITION]
        prefs.edit {
            if (existingCheckpointId == null) putString(KEY_QUEUE_CHECKPOINT, checkpointId)
            if (useSavedPosition && storedPosition != null && storedPosition !is Long) {
                val originalPosition = savedQueuePosition(stored, emptyMap<String, Any>())
                if (originalPosition == null) remove(KEY_QUEUE_POSITION) else putLong(KEY_QUEUE_POSITION, originalPosition)
            }
        }
        lastSavedQueue = SavedQueueSelection(
            PlaybackQueueKeys(tracks), items[index].playbackSlotKey(), index, checkpointId,
            QueueOwner(bookQueue?.album?.id, currentQueueId, next),
        )
        // 同步修复磁盘坐标，后续检查点和再次冷启动必须继续指向同一项。
        if (kept.size != array.length() || !cursor.sameSelection || target != null || position != queuePosition || values[KEY_QUEUE_NEXT] != next) {
            saveQueue(force = true, player = player)
        }
        Log.d(TAG, "已恢复上次播放队列：${tracks.size} 首，当前第 ${index + 1} 首")
        if (autoPlay) {
            val context = appContext
            if (point?.completed == true && book != null && context != null) {
                player.continueAfterChapter(context, book, point.song)
            } else player.prepareAndPlay()
        }
        return QueueRestoreResult.Restored
    }

    private fun Player.playMode(): PlayMode = when {
        shuffleModeEnabled -> PlayMode.Shuffle
        repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.Single
        else -> PlayMode.List
    }
}

/** 跨文件写入中断时只使用和已提交队列一致的断点。 */
internal fun savedQueuePosition(queue: Map<String, *>, checkpoint: Map<String, *>): Long? {
    val checkpointId = queue[PlaybackController.KEY_QUEUE_CHECKPOINT] as? String
    val position = if (checkpointId != null && checkpoint[PlaybackController.KEY_QUEUE_CHECKPOINT] == checkpointId) {
        (checkpoint[PlaybackController.KEY_QUEUE_POSITION] as? Long)?.takeIf { it >= 0L }
    } else null
    return position ?: when (val stored = queue[PlaybackController.KEY_QUEUE_POSITION]) {
        is Long -> stored
        is Int -> stored.toLong()
        is String -> stored.toLongOrNull()
        else -> null
    }?.takeIf { it >= 0L }
}


internal inline fun runPlaybackMaintenance(operation: String, action: () -> Unit) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        reportPlaybackFailure(operation, error)
    }
}

internal fun reportPlaybackFailure(operation: String, error: Exception) {
    Log.e("MeloraPlayback", "${operation}失败", error)
}

internal class RecentPlaybackTracker(
    private val musicThresholdMs: Long = 5_000,
    private val bookThresholdMs: Long = 10_000,
) {
    enum class Event { Played, PlayedAndListened, Listened }

    private var activeUid: String? = null
    private var accumulatedMs = 0L
    private var lastPlayingAtMs: Long? = null
    private var recorded = false
    private var bookListened = false

    fun update(uid: String?, isPlaying: Boolean, isBookChapter: Boolean, nowMs: Long): Event? {
        if (uid != activeUid) {
            activeUid = uid
            accumulatedMs = 0
            lastPlayingAtMs = null
            recorded = false
            bookListened = false
        }
        if (uid == null || !isPlaying) {
            lastPlayingAtMs = null
            return null
        }
        val previous = lastPlayingAtMs
        lastPlayingAtMs = nowMs
        if (previous == null || bookListened || (recorded && !isBookChapter)) return null
        accumulatedMs += (nowMs - previous).coerceAtLeast(0)
        // 只累加实际播放期间的时间，快进和恢复断点不增加实听时长。
        bookListened = isBookChapter && accumulatedMs >= 120_000L
        val threshold = if (isBookChapter) bookThresholdMs else musicThresholdMs
        if (!recorded && accumulatedMs >= threshold) {
            recorded = true
            return if (bookListened) Event.PlayedAndListened else Event.Played
        }
        return Event.Listened.takeIf { bookListened }
    }
}

/** 完整缓存由实际播放期决定是否升级，预热不另跑一轮降档或跨平台匹配。 */
internal suspend fun prefetchPlaybackUrl(context: Context, song: OnlineSong) {
    if (AudioCacheStore.hasPlaybackCandidate(context, song)) return
    SourceResolver.resolve(context, song, NetworkState.playQuality(context),
        allowSwitch = MeloraSettings.autoSwitchSource.value)
}

internal fun needsNetworkPrefetch(track: UiTrack): Boolean =
    track.isOnline &&
        track.downloadUri == null &&
        track.source != com.leyu.melora.playback.local.LocalSong.SOURCE &&
        DownloadCenter.saved(track.audioUid) == null &&
        LocalMediaStore.matchTrack(track) == null

/** 当前位置由 SavedQueueSelection 检查。按槽位保留原字符串引用，避免拼接整条队列的下载地址。 */
internal class PlaybackQueueKeys(tracks: List<UiTrack>) {
    private val keys = arrayOfNulls<String>(tracks.size * 2).apply {
        tracks.forEachIndexed { i, track ->
            this[2 * i] = track.audioUid
            this[2 * i + 1] = track.downloadUri
        }
    }

    fun matches(tracks: List<UiTrack>): Boolean = keys.size == tracks.size * 2 && tracks.indices.all { i ->
        val track = tracks[i]
        keys[2 * i] == track.audioUid && keys[2 * i + 1] == track.downloadUri
    }
}

internal data class NotificationLyricCue(val text: String?, val nextBoundaryMs: Long?)

/** 只使用当前歌曲的歌词；切歌时旧歌词尚未清空也不能写入新歌曲。 */
internal fun notificationLyricCue(
    enabled: Boolean,
    currentUid: String?,
    positionMs: Long,
    lyric: PlayerLyric?,
    cachedTimeline: LyricTimeline? = null,
): NotificationLyricCue? {
    if (!enabled || currentUid == null || lyric?.uid != currentUid) return null
    val timeline = cachedTimeline?.takeIf { it.lines === lyric.lines } ?: LyricTimeline(lyric.lines)
    val text = timeline.foregroundLineAt(positionMs)?.text?.takeIf { it.isNotBlank() }
    return NotificationLyricCue(text, timeline.nextBoundaryAfter(positionMs))
}

/** 单曲队列策略：按 uid 去重，不把来源列表隐式变成播放队列。 */
internal data class SingleTrackQueueTarget(val index: Int, val insert: Boolean)

internal fun singleTrackQueueTarget(
    currentSize: Int, currentIndex: Int, uid: String, currentUidAt: (Int) -> String,
): SingleTrackQueueTarget {
    val existing = currentIndex.takeIf { it in 0 until currentSize && currentUidAt(it) == uid }
        ?: (0 until currentSize).firstOrNull { currentUidAt(it) == uid }
    return if (existing != null) SingleTrackQueueTarget(existing, insert = false)
    else SingleTrackQueueTarget((currentIndex + 1).coerceIn(0, currentSize), insert = true)
}

/** fromIndex=-1 表示新增；已有项只移动，不重建当前曲目或清理队列中原有的重复项。 */
internal data class NextTrackQueueTarget(val fromIndex: Int, val toIndex: Int)

internal fun nextTrackQueueTarget(queueUids: List<String>, currentIndex: Int, uid: String): NextTrackQueueTarget {
    val next = (currentIndex + 1).coerceIn(0, queueUids.size)
    val existing = when {
        queueUids.getOrNull(currentIndex) == uid -> currentIndex
        queueUids.getOrNull(next) == uid -> next
        else -> queueUids.indexOf(uid)
    }
    // 将前面的歌曲移走后，当前项会左移一位；目标须使用移除后的索引。
    val target = if (existing >= 0 && existing <= currentIndex) next - 1 else next
    return NextTrackQueueTarget(existing, target)
}

/** 先映射原始索引移动，再指定后继；不能把Media3移动后的索引次序当作原歌曲次序。 */
internal fun nextTrackShuffleOrder(order: List<Int>, currentIndex: Int, target: NextTrackQueueTarget): List<Int> {
    fun remap(index: Int): Int = when {
        index == target.fromIndex -> target.toIndex
        target.fromIndex < 0 && index >= target.toIndex -> index + 1
        target.fromIndex >= 0 && index in (target.fromIndex + 1)..target.toIndex -> index - 1
        target.fromIndex >= 0 && index in target.toIndex until target.fromIndex -> index + 1
        else -> index
    }
    val mapped = order.map(::remap).toMutableList()
    val current = if (currentIndex >= 0) remap(currentIndex) else -1
    if (current == target.toIndex && target.fromIndex >= 0) return mapped
    mapped.remove(target.toIndex)
    mapped.add(mapped.indexOf(current) + 1, target.toIndex)
    return mapped
}
