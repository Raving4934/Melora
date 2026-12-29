package com.leyu.melora.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.sdk.SongPage
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class MusicRoamingTest {
    private val registered = mutableSetOf<String>()
    private var now = 0L

    @After fun forgetSongs() = TrackRegistry.forget(registered)

    @Test fun appendsOnlyUniqueMusicAtLowWatermarkWithoutReplacingOrStartingPlayback() = runBlocking {
        val songs = (1..6).map(::song)
        val queue = Queue(songs)
        val response = CompletableDeferred<List<OnlineSong>>()
        val loads = mutableListOf<List<OnlineSong>>()
        val roaming = roaming(queue) { previous ->
            loads.add(previous)
            response.await()
        }

        roaming.check()
        yield()
        assertTrue(loads.isEmpty())
        queue.index = 3
        val current = queue.current
        roaming.check()
        roaming.check()
        yield()
        assertEquals(listOf(songs.map(OnlineSong::audioUid)), loads.map { it.map(OnlineSong::audioUid) })

        // 暂停和手动增删只改变当前队列，异步结果不能把删除项放回，也不能重启播放。
        queue.removeFirst()
        val manual = song(7)
        queue.append(listOf(manual))
        queue.playWhenReady = false
        val new = song(8)
        response.complete(listOf(songs.first(), songs.last(), manual, song(9, book = true), new, new))
        yield()

        assertEquals((songs.drop(1) + listOf(manual, new)).map(OnlineSong::audioUid), queue.uids)
        assertEquals(current, queue.current)
        assertFalse(queue.playWhenReady)
        assertEquals(Player.REPEAT_MODE_ALL, queue.repeatMode)
    }

    @Test fun queueReplacementInvalidatesInFlightResultEvenIfLoaderIgnoresCancellation() = runBlocking {
        val original = song(10)
        val replacement = song(11)
        val stale = CompletableDeferred<List<OnlineSong>>()
        val queue = Queue(listOf(original))
        val roaming = roaming(queue) { previous ->
            if (previous.single().audioUid == original.audioUid) withContext(NonCancellable) { stale.await() }
            else listOf(song(12))
        }

        roaming.check()
        yield()
        roaming.reset()
        queue.replace(listOf(replacement))
        roaming.check()
        yield()
        stale.complete(listOf(song(13)))
        yield()
        assertEquals(listOf(replacement.audioUid, song(12).audioUid), queue.uids)
    }

    @Test fun emptyAndFailedRequestsWaitForProgressAndCooldownBeforeRetry() = runBlocking {
        val queue = Queue((14..17).map(::song))
        var calls = 0
        val errors = mutableListOf<Exception>()
        val roaming = roaming(queue, reportError = { errors.add(it) }) {
            when (++calls) {
                1 -> emptyList()
                2 -> error("临时目录异常")
                else -> listOf(song(18))
            }
        }

        roaming.check()
        yield()
        now = 10_000
        roaming.check()
        yield()
        assertEquals(1, calls)
        queue.index = 1
        roaming.check()
        yield()
        assertEquals(2, calls)
        queue.index = 2
        roaming.check()
        yield()
        assertEquals(2, calls)
        assertEquals(1, errors.size)

        now = 20_000
        roaming.check()
        yield()
        assertEquals(3, calls)
        assertEquals(song(18).audioUid, queue.uids.last())
    }

    @Test fun oneSongQueueRetriesAfterCooldownAndResetRestartsPaging() = runBlocking {
        val only = song(20)
        val queue = Queue(listOf(only))
        val requests = mutableListOf<String>()
        val roaming = pagedRoaming(queue) { cursor ->
            requests += cursor.board
            if (cursor.board == "17") SongPage(listOf(song(21)), 1, 1, 1)
            else SongPage(emptyList(), 0, 1, 1)
        }

        roaming.check()
        yield()
        assertEquals(listOf("93", "17"), requests)
        assertEquals(listOf(only.audioUid, song(21).audioUid), queue.uids)
        now = 9_000
        roaming.onRepeatedItem()
        roaming.check()
        yield()
        assertEquals(listOf("93", "17"), requests)

        now = 10_000
        roaming.onRepeatedItem()
        roaming.check()
        yield()
        assertEquals(listOf("93", "17", "16"), requests)
        roaming.reset()
        queue.replace(listOf(song(22)))
        roaming.check()
        yield()
        assertEquals(listOf("93", "17", "16", "93", "17"), requests)
    }

    @Test fun fullBatchesConsumeTheSamePageBeforeAdvancing() = runBlocking {
        val queue = Queue(listOf(song(0)))
        val requests = mutableListOf<String>()
        val roaming = pagedRoaming(queue) { cursor ->
            requests += cursor.board
            val first = if (cursor.board == "93") 1 else 30
            SongPage((first until first + 29).map(::song), 29, 1, 1)
        }
        repeat(4) {
            queue.index = queue.uids.lastIndex
            now += 10_000
            roaming.check()
            yield()
        }
        assertEquals(listOf("93", "93", "93", "17"), requests)
        assertEquals(42, queue.uids.size)
        assertTrue(queue.uids.containsAll((0..29).map { song(it).audioUid }))
        assertEquals(queue.uids.size, queue.uids.distinct().size)
    }

    @Test fun removedTracksDoNotOccupyTheBatchBeforeFiltering() = runBlocking {
        val queue = Queue(listOf(song(0)))
        val removed = (1..12).map(::song)
        val fresh = (13..24).map(::song)
        val roaming = pagedRoaming(queue, removed, removed.map(OnlineSong::audioUid)) {
            SongPage(removed + fresh, 24, 1, 1)
        }
        roaming.check()
        yield()
        assertEquals((fresh + song(0)).map(OnlineSong::audioUid).toSet(), queue.uids.toSet())
    }

    @Test fun manualAdditionRemovedWhileLoadingIsNotReinserted() = runBlocking {
        val playing = song(0)
        val manual = song(1)
        val fresh = song(2)
        val queue = Queue(listOf(playing))
        val removed = mutableListOf<String>()
        val response = CompletableDeferred<SongPage>()
        val roaming = pagedRoaming(queue, known = removed) { response.await() }
        roaming.check()
        yield()
        queue.append(listOf(manual))
        queue.replace(listOf(playing))
        removed += manual.audioUid
        response.complete(SongPage(listOf(manual, fresh), 2, 1, 1))
        yield()
        assertEquals(listOf(playing.audioUid, fresh.audioUid), queue.uids)
    }

    @Test fun failedBoardDoesNotRollBackAnotherBoardsProgress() = runBlocking {
        val playing = song(0)
        val fresh = song(1)
        val queue = Queue(listOf(playing))
        val calls = mutableListOf<String>()
        val failures = mutableListOf<Exception>()
        val roaming = pagedRoaming(queue, onError = { failures += it }) { cursor ->
            calls += "${cursor.board}/${cursor.page}"
            when (cursor.board) {
                "93" -> SongPage(listOf(if (cursor.page == 3) fresh else playing), 3, cursor.page, 3)
                "17" -> error("offline")
                else -> SongPage(emptyList(), 0, 1, 1)
            }
        }
        roaming.check()
        yield()
        assertEquals(listOf("offline"), failures.map { it.message })
        assertEquals(listOf(playing.audioUid), queue.uids)
        now = 10_000
        roaming.onRepeatedItem()
        roaming.check()
        yield()
        assertEquals(listOf("93/1", "17/1", "16/1", "93/2", "93/3"), calls)
        assertEquals(listOf(playing.audioUid, fresh.audioUid), queue.uids)
        assertEquals(1, failures.size)
    }

    @Test fun networkFailuresDoNotAdvancePageNumbers() = runBlocking {
        val queue = Queue(listOf(song(0)))
        val requests = mutableListOf<Recommender.RoamPage>()
        val failures = mutableListOf<Exception>()
        val roaming = pagedRoaming(queue, onError = { failures += it }) { cursor ->
            requests += cursor
            if (failures.size < 3) error("offline")
            SongPage(listOf(song(1)), 1, 1, 1)
        }
        repeat(4) {
            now += 10_000
            roaming.onRepeatedItem()
            roaming.check()
            yield()
        }
        assertEquals(3, failures.size)
        assertTrue(requests.all { it.page == 1 && it.received == 0 })
        assertEquals(listOf(song(0).audioUid, song(1).audioUid), queue.uids)
    }

    @Test fun ignoresPausedAndSingleRepeatAndRespectsShuffleOrder() = runBlocking {
        val queue = Queue((30..36).map(::song)).apply {
            shuffleOrder = listOf(6, 2, 1, 4, 5, 0, 3)
            index = 6
            playWhenReady = false
        }
        var calls = 0
        val roaming = roaming(queue) {
            calls++
            (40..100).map(::song)
        }
        roaming.check()
        yield()
        assertEquals(0, calls)
        queue.playWhenReady = true
        queue.repeatMode = Player.REPEAT_MODE_ONE
        roaming.check()
        yield()
        assertEquals(0, calls)
        queue.repeatMode = Player.REPEAT_MODE_ALL
        roaming.check()
        yield()
        assertEquals(0, calls)

        queue.index = 3
        roaming.check()
        yield()
        assertEquals(1, calls)
        assertEquals(7 + Recommender.ROAM_BATCH, queue.uids.size)
        assertEquals(Player.REPEAT_MODE_ALL, queue.repeatMode)
        assertTrue(queue.player.shuffleModeEnabled)
    }

    @Test fun rewindingBeforeCandidatesArriveLeavesQueueUntouched() = runBlocking {
        val songs = (100..106).map(::song)
        val queue = Queue(songs)
        val response = CompletableDeferred<List<OnlineSong>>()
        val roaming = roaming(queue) { response.await() }
        queue.index = 5
        roaming.check()
        yield()
        queue.index = 0
        response.complete(listOf(song(110)))
        yield()
        assertEquals(songs.map(OnlineSong::audioUid), queue.uids)
    }

    private fun CoroutineScope.roaming(
        queue: Queue,
        reportError: (Exception) -> Unit = { throw it },
        load: suspend (List<OnlineSong>) -> List<OnlineSong>,
    ) = MusicRoaming(queue.player, this, { previous, _, pages ->
        Recommender.RoamBatch(load(previous), pages)
    }, queue::append, reportError, { emptyList() }, { now })

    private fun CoroutineScope.pagedRoaming(
        queue: Queue,
        pool: List<OnlineSong> = emptyList(),
        known: List<String> = emptyList(),
        onError: (Exception) -> Unit = { throw it },
        load: suspend (Recommender.RoamPage) -> SongPage,
    ) = MusicRoaming(queue.player, this, { previous, blocked, pages ->
        Recommender.buildRoam(pool, previous, Recommender.RecordingIndex(), blocked, pages, loadMore = load)
    }, queue::append, onError, { known }, { now })

    private fun song(id: Int, book: Boolean = false) = OnlineSong(
        JSONObject().put("source", "kw").put("songmid", "roaming-fixture-$id")
            .put("name", "合成曲目 $id").put("singer", "歌手 $id").put("isBookChapter", book),
    )

    private inner class Queue(songs: List<OnlineSong>) {
        private val items = mutableListOf<MediaItem>()
        var index = 0
        var playWhenReady = true
        var repeatMode = Player.REPEAT_MODE_ALL
        var shuffleOrder: List<Int>? = null
        val current get() = items[index]
        val uids get() = items.map(MediaItem::mediaId)

        init { append(songs) }

        fun replace(songs: List<OnlineSong>) {
            items.clear()
            index = 0
            append(songs)
        }

        fun append(songs: List<OnlineSong>) {
            for (song in songs) {
                TrackRegistry.register(UiTrack.fromOnline(song))
                registered.add(song.audioUid)
                items.add(MediaItem.Builder().setMediaId(song.audioUid).build())
            }
        }

        fun removeFirst() {
            check(index > 0)
            items.removeAt(0)
            index--
        }

        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> items.size
                "getCurrentMediaItemIndex" -> index
                "getCurrentMediaItem" -> items.getOrNull(index)
                "getMediaItemAt" -> items[args!![0] as Int]
                "getPlayWhenReady" -> playWhenReady
                "getPlayerError" -> null
                "getRepeatMode" -> repeatMode
                "getShuffleModeEnabled" -> shuffleOrder != null
                "getCurrentTimeline" -> ShuffledTimeline(items.size, checkNotNull(shuffleOrder))
                else -> error("Unexpected playback command ${method.name}")
            }
        } as Player
    }

    private class ShuffledTimeline(private val size: Int, private val order: List<Int>) : Timeline() {
        override fun getWindowCount() = size
        override fun getPeriodCount() = size
        override fun getIndexOfPeriod(uid: Any) = C.INDEX_UNSET
        override fun getUidOfPeriod(periodIndex: Int): Any = error("Unexpected timeline lookup")
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
            error("Unexpected timeline lookup")
        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            error("Unexpected timeline lookup")

        override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
            check(repeatMode == Player.REPEAT_MODE_OFF && shuffleModeEnabled)
            return order.getOrNull(order.indexOf(windowIndex) + 1) ?: C.INDEX_UNSET
        }
    }
}
