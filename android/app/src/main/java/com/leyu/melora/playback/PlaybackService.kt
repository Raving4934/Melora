package com.leyu.melora.playback

import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.ListenableFuture
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger
import com.leyu.melora.MainActivity
import com.leyu.melora.R
import com.leyu.melora.playback.local.playbackSources
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var sessionCreated = false
    private var playbackProgress: PlaybackProgress? = null
    private var musicPlayback: MusicPlaybackTracker? = null
    private var playbackSpeeds: PlaybackSpeedSettings? = null
    private var bluetoothCodecWatch: java.io.Closeable? = null
    private var usbExclusiveWatch: java.io.Closeable? = null
    private var audioOutputMonitor: AudioOutputMonitor? = null
    private var registeredQueue = emptySet<PlaybackSlotKey>()
    private lateinit var bluetoothOutput: StateFlow<Boolean>
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val notificationId = notificationIds.incrementAndGet()
    private var notificationLyricTimeline: LyricTimeline? = null
    private var notificationLyricWakeup: Job? = null

    private val artworkListener: (String, String) -> Unit = { _, _ ->
        serviceScope.launch { refreshNotificationMetadata() }
    }

    override fun onCreate() {
        super.onCreate()
        initializeSession()
    }

    private fun initializeSession() {
        if (sessionCreated) return
        if ((application as? com.leyu.melora.MeloraApplication)?.playbackStartupBlocked == true) return
        sessionCreated = true
        // 旧版通知默认只读 title；与新版系统媒体卡片的 displayTitle 优先规则保持一致。
        // SystemUI 会异步清理媒体通知；新会话不能复用旧通知键，否则迟到的清理可能 Stop 新播放器。
        // 同一服务实例始终使用同一个ID，元数据、播放状态和曲目更新仍原位刷新。
        setMediaNotificationProvider(object : DefaultMediaNotificationProvider(
            this,
            { notificationId },
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID,
        ) {
            override fun getNotificationContentTitle(mediaMetadata: MediaMetadata): CharSequence? =
                notificationContentTitle(mediaMetadata)
        })
        // 播放与下载共享唯一音频缓存，避免同一首歌重复联网与缓存目录多实例冲突。
        activeService = this
        val cacheDataSourceFactory = AudioCacheStore.playbackDataSourceFactory(this)

        val effects = PcmEffectsAudioProcessor(
            initialPreset = MeloraSettings.soundTuning.value.preset,
            report = AudioEffects::report,
        )
        val renderers = PlaybackRenderersFactory(this, effects, publish = AudioOutputSignal::publish)
        bluetoothOutput = renderers.bluetoothOutput
        bluetoothCodecWatch = BluetoothPlaybackCodecs.watch(this)
        val player = ExoPlayer.Builder(this, renderers)
            // 接收解码就绪的即时唤醒；renderer同时保留10ms进度采样，避免逐字歌词抢跑/回退。
            .experimentalSetDynamicSchedulingEnabled(true)
            .setLoadControl(playbackLoadControl())
            .setMediaSourceFactory(playbackSources(cacheDataSourceFactory))
            .setHandleAudioBecomingNoisy(true)
            .build()
        musicPlayback = MusicPlaybackTracker(player)
        usbExclusiveWatch = UsbExclusiveAudio.attach(this, player) { interrupted ->
            PlaybackController.cancelPendingPlayback()
            if (interrupted) PlaybackController.postMessage(this, getString(R.string.usb_exclusive_interrupted))
        }
        audioOutputMonitor = AudioOutputMonitor(player, renderers.outputProbe)
        serviceScope.launch {
            while (isActive) {
                delay(500)
                audioOutputMonitor?.check()
            }
        }
        player.followAudioFocusSettings(serviceScope)
        playbackSpeeds = PlaybackSpeedSettings(player, serviceScope)
        PlaybackController.sleepTimer.attach(player)
        player.applyPlayMode(MeloraSettings.musicPlayMode.value)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                    .build(),
            ).build()

        val progress = PlaybackProgress(player, getSharedPreferences(BookListeningProgress.PREFS, Context.MODE_PRIVATE))
        playbackProgress = progress
        serviceScope.launch {
            while (isActive) {
                delay(5_000)
                musicPlayback?.checkpoint()
                runPlaybackMaintenance("保存曲目断点") { progress.checkpoint() }
                runPlaybackMaintenance("保存播放队列断点") { PlaybackController.checkpointQueuePosition(player) }
            }
        }

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        displayedFavorite = null
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .setCallback(PlaybackSessionCallback(
                onFavorite = ::toggleFavorite,
                // 先答复命令再释放session，避免在途命令等待绑定超时。
                onExit = { serviceScope.launch { exitPlayback() } },
            ))
            .build()

        player.addListener(object : Player.Listener {
            private var playlistChanged = false

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
                ) {
                    PlaybackController.cancelPendingPlayback()
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val queueChanged = PlaybackController.onPlaybackTimelineChanged(player, timeline)
                if (queueChanged && reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) playlistChanged = true
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (playlistChanged) {
                    playlistChanged = false
                    updateRegisteredQueue((0 until player.mediaItemCount).mapTo(hashSetOf()) {
                        player.getMediaItemAt(it).playbackSlotKey()
                    })
                }
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED)) refreshCustomLayout()
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    refreshNotificationMetadata()
                } else if (events.containsAny(
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                    )
                ) {
                    refreshNotificationMetadata(currentOnly = true)
                }
            }
        })
        serviceScope.launch { UserLibrary.favoriteUids.collectLatest { refreshCustomLayout() } }
        serviceScope.launch {
            MeloraSettings.soundTuning.collect { effects.select(it.preset) }
        }
        // 目录或设置变动时同步整队；时钟只更新实际播放器当前窗口的歌词。
        TrackRegistry.onArtwork(artworkListener)
        serviceScope.launch {
            combine(
                PlaybackController.state.map { Triple(it.queue, it.currentIndex, it.current?.artwork) }.distinctUntilChanged(),
                PlaybackController.lyric,
                MeloraSettings.notificationLyrics,
                combine(MeloraSettings.bluetoothLyrics, bluetoothOutput) { enabled, routed ->
                    enabled && routed
                }.distinctUntilChanged(),
                MeloraSettings.showNotificationCover,
            ) { _, _, _, _, _ -> Unit }.collect { refreshNotificationMetadata() }
        }
        refreshCustomLayout()
    }

    private fun updateRegisteredQueue(current: Set<PlaybackSlotKey>) {
        val retired = registeredQueue - current
        if (retired.isNotEmpty()) {
            TrackRegistry.forgetSlots(retired)
            val liveUids = current.mapTo(hashSetOf(), PlaybackSlotKey::uid)
            val retiredUids = retired.mapNotNullTo(hashSetOf()) { it.uid.takeUnless(liveUids::contains) }
            PlaybackController.forgetRetiredTracks(retiredUids)
        }
        registeredQueue = current
    }

    private fun refreshNotificationMetadata(currentOnly: Boolean = false) {
        val player = mediaSession?.player ?: return
        val lyricsEnabled = MeloraSettings.notificationLyrics.value
        val bluetoothLyricsActive = MeloraSettings.bluetoothLyrics.value && bluetoothOutput.value
        val lyric = PlaybackController.lyric.value.takeIf { lyricsEnabled || bluetoothLyricsActive }
        val timeline = notificationLyricTimeline?.takeIf { it.lines === lyric?.lines }
            ?: lyric?.lines?.let(::LyricTimeline)
        notificationLyricTimeline = timeline
        val boundaryMs = syncNotificationMetadata(
            player,
            lyric,
            lyricsEnabled,
            MeloraSettings.showNotificationCover.value,
            currentOnly,
            bluetoothLyricsActive = bluetoothLyricsActive,
            cachedTimeline = timeline,
        )
        notificationLyricWakeup?.cancel()
        notificationLyricWakeup = boundaryMs?.takeIf { player.isPlaying }?.let { boundary ->
            val delayMs = lyricBoundaryDelayMs(boundary, player.currentPosition, player.playbackParameters.speed)
            serviceScope.launch {
                delay(delayMs)
                notificationLyricWakeup = null
                refreshNotificationMetadata(currentOnly = true)
            }
        }
    }

    // ---------- 系统控制中心按钮 ----------

    private fun currentSong(): OnlineSong? {
        val uid = mediaSession?.player?.currentMediaItem?.mediaId ?: return null
        val track = TrackRegistry.get(uid) ?: return null
        return OnlineSong.from(track.raw)
    }

    private fun toggleFavorite(): ListenableFuture<SessionResult> {
        val song = currentSong() ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        val result = SettableFuture.create<SessionResult>()
        UserLibrary.enqueueWrite { UserLibrary.toggleFavorite(song) }.invokeOnCompletion { error ->
            result.set(SessionResult(if (error == null) SessionResult.RESULT_SUCCESS else SessionError.ERROR_IO))
        }
        return result
    }

    private fun exitPlayback() {
        val session = mediaSession ?: return
        // 在stop/release之前记录真实断点，退出不删除队列。
        playbackProgress?.checkpoint()
        PlaybackController.exitPlayback(session.player)
        releaseSession()
        stopSelf()
    }

    private var displayedFavorite: Boolean? = null

    private fun refreshCustomLayout() {
        val session = mediaSession ?: return
        val song = currentSong()
        val favorite = song != null && UserLibrary.isFavorite(song.audioUid)
        if (displayedFavorite == favorite) return
        displayedFavorite = favorite
        session.setCustomLayout(
            listOf(
                CommandButton.Builder(
                    if (favorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
                )
                    .setSessionCommand(PlaybackSessionCallback.Favorite)
                    .setDisplayName("收藏")
                    .setCustomIconResId(if (favorite) R.drawable.ic_media_fav_on else R.drawable.ic_media_fav)
                    .setSlots(CommandButton.SLOT_BACK_SECONDARY)
                    .build(),
                CommandButton.Builder(CommandButton.ICON_STOP)
                    .setSessionCommand(PlaybackSessionCallback.Exit)
                    .setDisplayName("退出")
                    .setCustomIconResId(R.drawable.ic_media_exit)
                    .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
                    .build(),
            ),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if ((application as? com.leyu.melora.MeloraApplication)?.finishBlockedServiceStart(this, startId) == true) {
            return START_NOT_STICKY
        }
        initializeSession()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        initializeSession()
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        playbackProgress?.checkpoint()
        val player = mediaSession?.player
        PlaybackController.saveQueue(player = player)
        if (player == null || !player.canContinuePlaybackAfterTaskRemoved()) {
            exitPlayback()
        }
    }

    override fun onDestroy() {
        TrackRegistry.removeArtworkListener(artworkListener)
        AudioCacheStore.cancelPrefetch()
        serviceScope.cancel()
        PlaybackController.saveQueue(player = mediaSession?.player)
        releaseSession()
        AudioEffects.resetState()
        activeService = null
        super.onDestroy()
    }

    private fun releaseSession() {
        musicPlayback?.close()
        musicPlayback = null
        playbackSpeeds?.close()
        playbackSpeeds = null
        usbExclusiveWatch?.close()
        usbExclusiveWatch = null
        bluetoothCodecWatch?.close()
        bluetoothCodecWatch = null
        audioOutputMonitor?.close()
        audioOutputMonitor = null
        PlaybackController.sleepTimer.attach(null)
        playbackProgress?.close()
        playbackProgress = null
        mediaSession?.run {
            release()
            PlaybackController.clearPresentationMetadata(player)
            player.release()
        }
        mediaSession = null
        AudioOutputSignal.reset()
        AudioCacheStore.protectPlayingResource(null)
        updateRegisteredQueue(emptySet())
    }

    companion object {
        private val notificationIds = AtomicInteger(SystemClock.elapsedRealtime().toInt() and Int.MAX_VALUE)

        @Volatile
        private var activeService: PlaybackService? = null

        val isRunning: Boolean get() = activeService != null

        @androidx.annotation.MainThread
        internal fun requestSpeed(book: Boolean, speed: Float): Boolean =
            activeService?.playbackSpeeds?.request(book, speed) ?: false

        @androidx.annotation.MainThread
        internal fun pendingSpeed(book: Boolean): Float? = activeService?.playbackSpeeds?.pendingSpeed(book)

        @androidx.annotation.MainThread
        internal fun markQueueReplacementFromSelection(item: MediaItem): MediaItem =
            activeService?.musicPlayback?.markQueueReplacementFromSelection(item) ?: item

        /** 同进程调用不依赖MediaController握手；没有服务时绝不为退出重新启动服务。 */
        @androidx.annotation.MainThread
        internal fun exitIfRunning(): Boolean {
            val service = activeService?.takeIf { it.mediaSession != null } ?: return false
            service.exitPlayback()
            return true
        }
    }
}

/** 队列编辑在会话的实际播放器上串行完成，不能用控制器的异步投影编辑随机后继。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackSessionCallback(
    private val onFavorite: () -> ListenableFuture<SessionResult>,
    private val onExit: () -> Unit,
) : MediaSession.Callback {
    override fun onPlayerInteractionFinished(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        playerCommands: Player.Commands,
    ) {
        // 应用内的 stop/seek/prepare 用于重新打开同一资源。通知控制器也可能与应用同 UID。
        if (controller.uid == android.os.Process.myUid() && controller.connectionHints.getBoolean(APP_CONTROLLER)) return
        val player = session.player
        if (playerCommands.contains(Player.COMMAND_STOP) && player.playbackState == Player.STATE_IDLE) {
            PlaybackController.onSessionStopped(player)
            return
        }
        val selectsItem = playerCommands.containsAny(
            Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )
        if (selectsItem || playerCommands.contains(Player.COMMAND_PLAY_PAUSE)) PlaybackController.cancelPendingPlayback()
        if (selectsItem) UsbExclusiveAudio.onSessionSelection(player)
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val result = super.onConnect(session, controller)
        if (!canUsePrivateMediaCommands(controller.uid, android.os.Process.myUid(), controller.isTrusted)) return result
        val commands = result.availableSessionCommands.buildUpon().add(Favorite).add(Exit)
        // UID对应本进程的TrackRegistry，不向外部媒体控制器开放此编辑入口。
        if (controller.uid == android.os.Process.myUid()) commands.add(QueueNext)
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailableSessionCommands(commands.build())
            .build()
    }

    override fun onAddMediaItems(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> {
        val player = session.player as? ExoPlayer
        val items = if (player != null && controller.uid == android.os.Process.myUid() &&
            controller.connectionHints.getBoolean(APP_CONTROLLER)
        ) PlaybackController.resolveRoamingAppend(player, mediaItems) else mediaItems
        return super.onAddMediaItems(session, controller, items)
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        if (!canUsePrivateMediaCommands(controller.uid, android.os.Process.myUid(), controller.isTrusted)) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
        }
        val result = when (customCommand.customAction) {
            Favorite.customAction -> return onFavorite()
            Exit.customAction -> {
                onExit()
                SessionResult(SessionResult.RESULT_SUCCESS)
            }
            QueueNext.customAction -> {
                if (controller.uid != android.os.Process.myUid()) {
                    SessionResult(SessionError.ERROR_PERMISSION_DENIED)
                } else {
                    val player = session.player as? ExoPlayer
                    val uid = args.getString(TRACK_UID)
                    val message = if (player != null && !uid.isNullOrBlank()) {
                        PlaybackController.applyQueueNext(player, uid)
                    } else null
                    if (message == null) SessionResult(SessionError.ERROR_BAD_VALUE)
                    else SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply { putString(MESSAGE, message) })
                }
            }
            else -> return super.onCustomCommand(session, controller, customCommand, args)
        }
        return Futures.immediateFuture(result)
    }

    companion object {
        private const val APP_CONTROLLER = "com.leyu.melora.playback.appController"
        fun appControllerHints() = Bundle().apply { putBoolean(APP_CONTROLLER, true) }

        val Favorite = SessionCommand("com.leyu.melora.action.FAVORITE", Bundle.EMPTY)
        val Exit = SessionCommand("com.leyu.melora.action.EXIT", Bundle.EMPTY)
        val QueueNext = SessionCommand("com.leyu.melora.action.QUEUE_NEXT", Bundle.EMPTY)
        const val TRACK_UID = "uid"
        const val MESSAGE = "message"
    }
}

/** 同一播放器统一合并按钮操作、分类记忆和系统调速。 */
internal class PlaybackSpeedSettings(private val player: Player, private val scope: CoroutineScope) : Closeable {
    private class SpeedChange(val book: Boolean, val speed: Float)
    private val writes = mutableMapOf<Boolean, SpeedChange>()
    private var requested: SpeedChange? = null
    private var adjustment: Job? = null
    private val settingsWatch: Job

    private fun isBook() = player.currentMediaItem?.mediaId?.let(TrackRegistry::get)?.isBookChapter == true

    private fun preferredSpeed(book: Boolean) = writes[book]?.speed ?:
        if (book) MeloraSettings.bookPlaybackSpeed.value else MeloraSettings.musicPlaybackSpeed.value

    fun pendingSpeed(book: Boolean): Float? = requested?.takeIf { it.book == book }?.speed ?: writes[book]?.speed

    private fun applySavedSpeed() {
        val desired = pitchCorrectedPlaybackParameters(preferredSpeed(isBook()))
        if (player.playbackParameters != desired) player.playbackParameters = desired
    }

    private fun remember(change: SpeedChange) {
        if (change.speed == preferredSpeed(change.book)) return
        writes[change.book] = change
        // 已确认的意图按备份和用户库的写入顺序落盘，退出服务也不会取消。
        val saved = UserLibrary.enqueueWrite {
            runPlaybackMaintenance("保存播放倍速") { MeloraSettings.updatePlaybackSpeed(change.book, change.speed) }
        }
        scope.launch(Dispatchers.Main.immediate) {
            saved.await()
            if (writes[change.book] === change) {
                writes.remove(change.book)
                if (settingsWatch.isActive) applySavedSpeed()
            }
        }
    }

    private fun takeRequest(): SpeedChange? {
        adjustment?.cancel()
        adjustment = null
        return requested.also { requested = null }
    }

    fun request(book: Boolean, speed: Float): Boolean {
        if (!settingsWatch.isActive) return false
        // 跨分类交接应保存前一类，连点同一类只留下最后一次。
        takeRequest()?.takeUnless { it.book == book }?.let(::remember)
        requested = SpeedChange(book, speed)
        if (book == isBook() && player.isPlaying && player.playbackParameters != pitchCorrectedPlaybackParameters(speed)) {
            adjustment = scope.launch(Dispatchers.Main.immediate) {
                delay(200)
                adjustment = null
                applyRequest()
            }
        } else applyRequest()
        return true
    }

    private fun applyRequest() {
        takeRequest()?.let(::remember)
        applySavedSpeed()
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = applyRequest()

        override fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
            if (parameters != player.playbackParameters) return
            val book = isBook()
            if (requested?.book == book) takeRequest()
            val speed = normalizePlaybackSpeed(parameters.speed)
            remember(SpeedChange(book, speed))
            if (parameters.pitch != 1f || parameters.speed != speed) applySavedSpeed()
        }
    }

    init {
        player.addListener(listener)
        applySavedSpeed()
        // 整包备份可以在播放中恢复。
        settingsWatch = scope.launch(Dispatchers.Main.immediate) {
            combine(MeloraSettings.musicPlaybackSpeed, MeloraSettings.bookPlaybackSpeed) { _, _ -> Unit }
                .collect { applySavedSpeed() }
        }
    }

    override fun close() {
        player.removeListener(listener)
        settingsWatch.cancel()
        takeRequest()?.let(::remember)
    }
}

/** 实际播放器随服务生命周期接收设置；不依赖UI控制器，首值重放也覆盖服务重建。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun ExoPlayer.followAudioFocusSettings(scope: CoroutineScope) = scope.launch(Dispatchers.Main.immediate) {
    val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    MeloraSettings.pauseOnOtherAudio.collect { setAudioAttributes(attributes, it) }
}

/** 手机通知优先读取展示标题，标准 title 可供蓝牙接收端显示歌词。 */
internal fun notificationContentTitle(metadata: MediaMetadata): CharSequence? =
    metadata.displayTitle ?: metadata.title

/**
 * 仅由播放服务传入实际ExoPlayer。按播放器的当前索引和位置生成通知字段，
 * 不采用UI快照中的当前曲目，也不重建URI、缓存key、音质或裁剪配置。
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun syncNotificationMetadata(
    player: Player,
    lyric: PlayerLyric?,
    lyricsEnabled: Boolean,
    coverEnabled: Boolean,
    currentOnly: Boolean = false,
    bluetoothLyricsActive: Boolean = false,
    cachedTimeline: LyricTimeline? = null,
): Long? {
    val currentIndex = player.currentMediaItemIndex
    val positionMs = player.currentPosition
    val indices = 0 until player.mediaItemCount
    if (currentOnly && currentIndex !in indices) return null
    var nextBoundary: Long? = null
    val changes = mutableListOf<Pair<Int, MutableList<MediaItem>>>()
    for (index in if (currentOnly) currentIndex..currentIndex else indices) {
        val item = player.getMediaItemAt(index)
        val track = TrackRegistry.get(item.mediaId) ?: continue
        val current = index == currentIndex
        val lyricLine = if (current) {
            val cue = notificationLyricCue(lyricsEnabled || bluetoothLyricsActive, track.audioUid, positionMs, lyric, cachedTimeline)
            nextBoundary = cue?.nextBoundaryMs
            cue?.text
        } else null
        val bluetoothTitle = lyricLine.takeIf { bluetoothLyricsActive }
        val title = bluetoothTitle ?: track.title
        val displayTitle = when {
            current && lyricsEnabled && track.artist.isNotBlank() -> "${track.title} - ${track.artist}"
            bluetoothTitle != null -> track.title
            else -> null
        }
        val artist = if (lyricsEnabled) lyricLine ?: track.artist else track.artist
        val localUri = if (current) TrackRegistry.resolved(track.audioUid, item.localConfiguration?.uri)?.localUri else null
        val artwork = playableArtworkUri(TrackRegistry.localArtwork(track.audioUid, localUri) ?: track.artwork, coverEnabled)
        val metadata = item.mediaMetadata
        if (metadata.title?.toString() == title &&
            metadata.displayTitle?.toString() == displayTitle &&
            metadata.artist?.toString() == artist &&
            metadata.albumTitle?.toString() == track.album &&
            metadata.artworkUri?.toString() == artwork
        ) continue
        val batch = changes.lastOrNull()?.takeIf { (start, items) -> index == start + items.size }?.second
            ?: mutableListOf<MediaItem>().also { changes.add(index to it) }
        batch.add(
            item.buildUpon().setMediaMetadata(
                metadata.buildUpon()
                    .setTitle(title)
                    .setDisplayTitle(displayTitle)
                    .setArtist(artist)
                    .setAlbumTitle(track.album)
                    .setArtworkUri(artwork?.toUri())
                    .build(),
            ).build(),
        )
    }
    for ((fromIndex, items) in changes) PlaybackController.replacePresentationMetadata(player, fromIndex, items)
    return nextBoundary
}

/** 对外提供标准媒体控制；用户库修改和退出等私有命令只允许本应用/系统信任的控制器。 */
internal fun canUsePrivateMediaCommands(controllerUid: Int, appUid: Int, trusted: Boolean): Boolean =
    controllerUid == appUid || trusted

/** 移除任务后只保留有播放意图且处于可播放/缓冲状态的会话。 */
internal fun Player.canContinuePlaybackAfterTaskRemoved(): Boolean =
    playWhenReady && mediaItemCount > 0 &&
        (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)
