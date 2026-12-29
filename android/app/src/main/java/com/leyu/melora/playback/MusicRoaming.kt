package com.leyu.melora.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 私人漫游只补充当前队列，不接管播放位置和循环模式。 */
@OptIn(UnstableApi::class)
internal class MusicRoaming(
    private val player: Player,
    private val scope: CoroutineScope,
    private val load: suspend (List<OnlineSong>, Set<String>, List<Recommender.RoamPage>) -> Recommender.RoamBatch,
    private val append: (List<OnlineSong>) -> Unit,
    private val reportError: (Exception) -> Unit,
    private val knownUids: () -> List<String>,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Watermark(val current: PlaybackSlotKey, val tail: PlaybackSlotKey, val count: Int)

    private var request: Job? = null
    private var attempted: Watermark? = null
    private var nextRequestMs = 0L
    private var pages = Recommender.firstRoamPages

    fun reset() {
        val previous = request
        request = null
        attempted = null
        nextRequestMs = 0L
        pages = Recommender.firstRoamPages
        previous?.cancel()
    }

    // 单曲目列表循环也有播放进展，目录暂空时仍可在下一轮再试。
    fun onRepeatedItem() {
        attempted = null
    }

    fun check() {
        if (request != null || !player.playWhenReady) return
        val watermark = watermark() ?: return
        val now = nowMs()
        if (attempted == watermark || now < nextRequestMs) return

        val queued = HashSet<String>(watermark.count)
        val previous = (0 until watermark.count).mapNotNull { index ->
            val uid = player.getMediaItemAt(index).mediaId
            queued.add(uid)
            OnlineSong.from(TrackRegistry.get(uid)?.raw)?.takeUnless(OnlineSong::isBookChapter)
        }
        queued.addAll(knownUids())
        attempted = watermark
        nextRequestMs = now + RETRY_INTERVAL_MS
        request = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            try {
                val batch = load(previous, queued, pages)
                if (request !== owner) return@launch
                if (watermark() == null) {
                    attempted = null
                    return@launch
                }

                // 请求期间手动加入又移除的歌不在前后两份队列里，需同时核对最新移除记录。
                repeat(player.mediaItemCount) { queued.add(player.getMediaItemAt(it).mediaId) }
                queued.addAll(knownUids())
                val additions = batch.songs.asSequence()
                    .filterNot(OnlineSong::isBookChapter)
                    .filter { queued.add(it.audioUid) }
                    .take(Recommender.ROAM_BATCH)
                    .toList()
                if (additions.isNotEmpty()) {
                    append(additions)
                    // 队尾变化引发的时间线刷新不算一次新的播放进展。
                    attempted = watermark()
                }
                pages = batch.remaining
                batch.failure?.let { throw it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request === owner) reportError(error)
            } finally {
                if (request === owner) request = null
            }
        }
        request?.start()
    }

    private fun watermark(): Watermark? {
        if (player.playerError != null || player.repeatMode == Player.REPEAT_MODE_ONE) return null
        val count = player.mediaItemCount
        val index = player.currentMediaItemIndex
        if (index !in 0 until count || !nearTail(index, count)) return null
        val current = player.currentMediaItem ?: return null
        if (TrackRegistry.get(current.mediaId)?.isBookChapter == true) return null
        return Watermark(current.playbackSlotKey(), player.getMediaItemAt(count - 1).playbackSlotKey(), count)
    }

    private fun nearTail(index: Int, count: Int): Boolean {
        if (!player.shuffleModeEnabled) return count - index <= LOW_WATERMARK
        val timeline = player.currentTimeline
        if (timeline.windowCount != count) return false
        // 不把列表循环回到队首计为当前批次尚余的歌曲。
        var next = index
        repeat(LOW_WATERMARK) {
            next = timeline.getNextWindowIndex(next, Player.REPEAT_MODE_OFF, true)
            if (next == C.INDEX_UNSET) return true
        }
        return false
    }

    private companion object {
        const val LOW_WATERMARK = 4
        const val RETRY_INTERVAL_MS = 10_000L
    }
}
