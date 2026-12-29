package com.leyu.melora.playback

import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.leyu.melora.playback.sdk.OnlineSong
import java.io.Closeable

/** 从服务播放器结算单次收听。在一次播放内回听相同区间时只计算一次完成度。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MusicPlaybackTracker(
    private val player: Player,
    private val songFor: (String) -> OnlineSong? = { OnlineSong.from(TrackRegistry.get(it)?.raw) },
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val record: (OnlineSong, Long, Long, Boolean, Long) -> Unit = MusicTaste::record,
) : Player.Listener, Closeable {
    private val window = Timeline.Window()
    private var attempt: Attempt? = null
    private var attemptId = 0L

    init { player.addListener(this) }

    /** Media3 将应用内整队列点播报告为 REMOVE。只标记用户选中的目标项。 */
    fun markQueueReplacementFromSelection(item: MediaItem): MediaItem {
        val active = attempt ?: return item
        if (active.song.audioUid == item.mediaId) return item
        val extras = Bundle(item.requestMetadata.extras ?: Bundle.EMPTY).apply {
            putLong(REPLACED_MUSIC_ATTEMPT, active.id)
        }
        return item.buildUpon()
            .setRequestMetadata(item.requestMetadata.buildUpon().setExtras(extras).build())
            .build()
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val active = attempt ?: return
        if (!active.matches(oldPosition.windowUid, oldPosition.mediaItem?.mediaId)) return
        val now = elapsedClock()
        active.sample(oldPosition.positionMs, now)
        val automatic = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        val nextSong = newPosition.mediaItem?.mediaId
        val sameSong = oldPosition.mediaItem?.mediaId == nextSong
        if (oldPosition.windowUid != newPosition.windowUid || !sameSong) {
            // 同一批状态里，跳转回调可能先于错误回调。
            val selectedReplacement = reason == Player.DISCONTINUITY_REASON_REMOVE &&
                newPosition.mediaItem?.requestMetadata?.extras?.getLong(REPLACED_MUSIC_ATTEMPT) == active.id
            val skip = (reason == Player.DISCONTINUITY_REASON_SEEK || selectedReplacement) &&
                nextSong != null && !sameSong &&
                active.speed > 0f && player.playerError == null
            finish(automatic, skip)
        } else {
            // 跳转前的进度已经结算，目标位置只作为下一段的起点。
            active.positionMs = newPosition.positionMs
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) finish(naturalEnd = true)
    }

    override fun onPlayerError(error: PlaybackException) {
        attempt?.failed = true
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
            observe()
            finish(naturalEnd = true)
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
            )
        ) return
        checkpoint()
    }

    fun checkpoint() {
        observe()
        if (player.playbackState == Player.STATE_ENDED) finish(naturalEnd = true)
    }

    private fun observe() {
        val timeline = player.currentTimeline
        val index = player.currentMediaItemIndex
        if (index !in 0 until timeline.windowCount) return finish()
        timeline.getWindow(index, window)
        val uid = window.mediaItem.mediaId
        val now = elapsedClock()
        val speed = if (player.isPlaying) player.playbackParameters.speed else 0f
        val position = player.currentPosition
        var active = attempt
        if (active?.matches(window.uid, uid) != true) {
            finish()
            if (speed == 0f) return
            val song = songFor(uid)?.takeUnless(OnlineSong::isBookChapter) ?: return
            active = Attempt(++attemptId, window.uid, song, wallClock(), position, now)
            attempt = active
        }
        active.sample(position, now)
        active.speed = speed
        val duration = player.duration
        if (duration > 0) active.durationMs = duration
    }

    private fun finish(naturalEnd: Boolean = false, userSkipped: Boolean = false) {
        val active = attempt ?: return
        attempt = null
        val duration = active.durationMs
        val listened = if (duration > 0) active.listenedMs.coerceAtMost(duration) else active.listenedMs
        if (listened <= 0) return
        val complete = duration > 0 && listened >= duration - duration / 10
        val skipped = userSkipped && !active.failed && listened < 10_000 && !complete
        if (skipped || listened >= 5_000 || (naturalEnd && complete)) {
            record(active.song, listened, duration, skipped, active.startedAt)
        }
    }

    override fun close() {
        observe()
        finish()
        player.removeListener(this)
    }

    private class Attempt(
        val id: Long,
        private val windowUid: Any,
        val song: OnlineSong,
        val startedAt: Long,
        var positionMs: Long,
        private var sampledAt: Long,
    ) {
        var durationMs = 0L
        var speed = 0f
        var failed = false
        var listenedMs = 0L
            private set
        private val ranges = mutableListOf<HeardRange>()

        fun matches(uid: Any?, mediaId: String?): Boolean = windowUid == uid && song.audioUid == mediaId

        fun sample(position: Long, now: Long) {
            val elapsed = now - sampledAt
            if (speed > 0f && elapsed > 0 && position > positionMs && positionMs >= 0) {
                // 播放时钟给出连续收听的上限，容纳回调与位置采样间的小幅偏差。
                val budget = (elapsed * speed).toLong() + 100
                addRange(positionMs, positionMs + minOf(position - positionMs, budget))
            }
            positionMs = position
            sampledAt = now
        }

        private fun addRange(from: Long, to: Long) {
            var start = from
            var end = to
            var slot = 0
            while (slot < ranges.size && ranges[slot].end < start) slot++
            while (slot < ranges.size && ranges[slot].start <= end) {
                val previous = ranges.removeAt(slot)
                start = minOf(start, previous.start)
                end = maxOf(end, previous.end)
                listenedMs -= previous.end - previous.start
            }
            ranges.add(slot, HeardRange(start, end))
            listenedMs += end - start
        }
    }

    private data class HeardRange(val start: Long, val end: Long)

    private companion object {
        const val REPLACED_MUSIC_ATTEMPT = "com.leyu.melora.playback.replacedMusicAttempt"
    }
}
