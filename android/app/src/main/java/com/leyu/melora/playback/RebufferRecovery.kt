package com.leyu.melora.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DefaultLoadControl

/** 只观察已经出声后的重缓冲；不测速、不参与首播，不把暂停/拖动进度算作慢源。 */
internal class RebufferRecovery {
    enum class Action { NONE, YIELD_PREFETCH, FIND_ALTERNATIVE }

    private var uid: String? = null
    private var hasPlayed = false
    private var bufferStartedAt: Long? = null
    private var attemptInFlight = false
    private val slowResources = mutableSetOf<String>()
    val excludedResources: Set<String> get() = slowResources.toSet()
    private var finishedAttempts = 0
    private var retryAtMs = 0L
    private var updatedAtMs = 0L
    private var windowStartedAt = 0L
    private var stalls = 0
    private var waitedMs = 0L
    private var waitForPlayback = false

    fun reset(trackUid: String? = null) {
        uid = trackUid
        hasPlayed = false
        bufferStartedAt = null
        attemptInFlight = false
        slowResources.clear()
        finishedAttempts = 0
        retryAtMs = 0L
        waitForPlayback = false
        stalls = 0
        waitedMs = 0L
    }

    fun attemptStarted(resourceId: String? = null) {
        resourceId?.let(slowResources::add)
        attemptInFlight = true
        retryAtMs = updatedAtMs + 30_000
    }

    /** 仅真正结束的搜索/接管计次；用户暂停、切歌或拖动取消不永久耗尽该曲机会。 */
    fun attemptFinished(completed: Boolean, nowMs: Long) {
        attemptInFlight = false
        if (completed) finishedAttempts++
        retryAtMs = nowMs + 30_000
    }

    fun interrupted() {
        attemptInFlight = false
        bufferStartedAt = null
        waitForPlayback = true
        stalls = 0
        waitedMs = 0L
    }

    fun update(
        trackUid: String?,
        isPlaying: Boolean,
        playWhenReady: Boolean,
        buffering: Boolean,
        networkResource: Boolean,
        allowSwitch: Boolean,
        nowMs: Long,
    ): Action {
        if (uid != trackUid) reset(trackUid)
        updatedAtMs = nowMs
        if (isPlaying) {
            hasPlayed = true
            waitForPlayback = false
        }
        if (trackUid == null || !networkResource || !playWhenReady) {
            interrupted()
            return Action.NONE
        }
        if (!buffering || !hasPlayed || waitForPlayback) {
            bufferStartedAt?.let { waitedMs += (nowMs - it).coerceAtLeast(0) }
            bufferStartedAt = null
            return Action.NONE
        }
        val started = bufferStartedAt
        if (started == null) {
            if (stalls == 0 || nowMs - windowStartedAt > 30_000) {
                windowStartedAt = nowMs
                stalls = 0
                waitedMs = 0L
            }
            stalls++
            bufferStartedAt = nowMs
            return Action.YIELD_PREFETCH
        }
        // 单首最多两次完整恢复，间隔至少30秒；连续8秒或30秒内三次累计6秒才启动。
        val ongoing = (nowMs - started).coerceAtLeast(0)
        val repeated = nowMs - windowStartedAt <= 30_000 && stalls >= 3 && waitedMs + ongoing >= 6_000
        if (!attemptInFlight && finishedAttempts < 2 && nowMs >= retryAtMs &&
            allowSwitch && (ongoing >= 8_000 || repeated)) {
            return Action.FIND_ALTERNATIVE
        }
        return Action.NONE
    }
}

/** 同曲错误恢复只尝试不同的失败资源；时间窗口仅限制再次发起，不中断已经正常出声的歌曲。 */
internal class PlaybackErrorRecovery {
    private companion object { const val WINDOW_MS = 30_000L }
    private val localFailures = mutableSetOf<String>()
    private val networkFailures = mutableSetOf<String>()
    private val expiredUrls = mutableSetOf<String>()
    private var startedAtMs: Long? = null
    private var outputRestarted = false

    fun reset() {
        localFailures.clear()
        networkFailures.clear()
        expiredUrls.clear()
        startedAtMs = null
        outputRestarted = false
    }

    /** 首次无输出先重建同一资源，不能凭缺少输出就认定磁盘缓存损坏。 */
    fun allowOutputRestart(): Boolean = if (outputRestarted) false else {
        outputRestarted = true
        true
    }

    fun onOutputProgress(nowMs: Long) {
        outputRestarted = false
        // 只有窗口过后仍在稳定出声，才把下一次故障当成新的一轮。单纯等待不能刷新额度。
        val started = startedAtMs ?: return
        if (nowMs - started > WINDOW_MS) reset()
    }

    fun allowLocalRetry(uri: String, nowMs: Long): Boolean =
        withinWindow(nowMs) && localFailures.size < 2 && localFailures.add(uri)

    fun networkRetry(resourceId: String, expiredUrl: String?, nowMs: Long, autoSwitch: Boolean): TrackRegistry.NextSource.Retry? {
        if (!withinWindow(nowMs) || networkFailures.size + expiredUrls.size >= (if (autoSwitch) 2 else 1)) return null
        val added = if (expiredUrl == null) networkFailures.add(resourceId) else expiredUrls.add(expiredUrl)
        return if (added) TrackRegistry.NextSource.Retry(networkFailures.toSet(), expiredUrls.toSet()) else null
    }

    private fun withinWindow(nowMs: Long): Boolean {
        val started = startedAtMs ?: nowMs.also { startedAtMs = it }
        return nowMs - started in 0L..WINDOW_MS
    }
}

internal fun PlaybackException.isOutputFailure() =
    errorCode == ERROR_CODE_AUDIO_OUTPUT_STALLED ||
        errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED

internal fun PlaybackException.rejectsAudioFile() =
    errorCode == ERROR_CODE_AUDIO_PREVIEW || errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED

internal fun PlaybackException.needsPlaybackNetwork(resolution: TrackRegistry.Resolution?): Boolean =
    resolution?.fromCompleteCache != true && when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> true
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> resolution?.resourceId?.startsWith("lx:") == true
        else -> false
    }

/** 时间线窗口区分相同曲目的不同队列位置；展示元数据不参与播放身份。 */
internal class PlaybackWindow(val uid: Any, val item: MediaItem) {
    fun isSameItem(other: PlaybackWindow?): Boolean =
        other != null && uid == other.uid && item.mediaId == other.item.mediaId &&
            item.localConfiguration == other.item.localConfiguration &&
            item.clippingConfiguration == other.item.clippingConfiguration &&
            item.liveConfiguration == other.item.liveConfiguration &&
            item.requestMetadata == other.item.requestMetadata
}

internal fun Player.currentPlaybackWindow(): PlaybackWindow? {
    val timeline = currentTimeline
    val index = currentMediaItemIndex
    if (index !in 0 until timeline.windowCount) return null
    val window = timeline.getWindow(index, Timeline.Window())
    return PlaybackWindow(window.uid, window.mediaItem)
}

internal val Player.wantsPlayback: Boolean
    get() = playWhenReady && playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

internal val Player.isRecoverableBuffering: Boolean
    get() = wantsPlayback && playbackState == Player.STATE_BUFFERING

internal fun Player.isBufferingWindow(expected: PlaybackWindow): Boolean =
    isRecoverableBuffering && expected.isSameItem(currentPlaybackWindow())

internal inline fun Player.canUseRebufferSource(
    autoSwitch: Boolean, expectedQuality: String, currentQuality: () -> String,
): Boolean = autoSwitch && isCurrentMediaItemSeekable && expectedQuality == currentQuality()

/** 换资源而非换歌曲：保留队列/当前位置，不调用play覆盖暂停；只在仍重缓冲时接管。 */
internal fun restartBufferedMediaItem(player: Player, expected: PlaybackWindow, selectSource: () -> Boolean): Boolean {
    if (!player.isBufferingWindow(expected) || !selectSource()) return false
    val index = player.currentMediaItemIndex
    val position = player.currentPosition.coerceAtLeast(0)
    player.stop() // 清掉旧读取/缓冲，但保留队列与playWhenReady；不在URI中塞入第二条资源路由。
    player.seekTo(index, position)
    player.prepare()
    return true
}

/** 保留首播/拖动门槛与缓存上限，仅网络耗尽后的恢复门槛从默认2秒增到3秒。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun playbackLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
    .setBufferDurationsMsForStreaming(
        DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
        DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
        3_000,
    ).build()
