package com.leyu.melora.playback

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.leyu.melora.playback.sdk.OnlineSong
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicPlaybackTrackerTest {
    @Test fun pausedTimeAndSeekingToTheEndDoNotCountAsListened() {
        val session = Session()
        session.walk(7_000)
        session.playing = false
        session.tracker.checkpoint()
        session.now += 120_000
        session.playing = true
        session.tracker.checkpoint()
        session.jump(0, 29_000, Player.DISCONTINUITY_REASON_SEEK)
        session.walk(1_000)
        session.end()
        assertEquals(listOf(Record("kw_a", 8_000, 30_000, false, EPOCH)), session.records)
        session.tracker.close()
        assertEquals(1, session.records.size)
    }

    @Test fun seekingBackAndPlayingTheSameRangeDoesNotInflateCompletion() {
        val session = Session()
        session.walk(12_000)
        session.jump(0, 6_000, Player.DISCONTINUITY_REASON_SEEK)
        session.walk(14_000)
        session.jump(0, 25_000, Player.DISCONTINUITY_REASON_SEEK)
        session.walk(5_000)
        session.end()
        assertEquals(listOf(Record("kw_a", 25_000, 30_000, false, EPOCH)), session.records)
    }

    @Test fun shortManualNextIsDistinguishedFromPlaybackFailureAndQueueRemoval() {
        val skip = Session()
        skip.walk(3_000)
        skip.jump(1, 0, Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(listOf(Record("kw_a", 3_000, 30_000, true, EPOCH)), skip.records)

        val failure = Session()
        failure.walk(3_000)
        failure.tracker.onPlayerError(networkError())
        failure.jump(1, 0, Player.DISCONTINUITY_REASON_SEEK)
        assertTrue(failure.records.isEmpty())

        val simultaneous = Session()
        simultaneous.walk(3_000)
        simultaneous.playerError = networkError()
        simultaneous.jump(1, 0, Player.DISCONTINUITY_REASON_SEEK)
        simultaneous.tracker.onPlayerError(checkNotNull(simultaneous.playerError))
        assertTrue(simultaneous.records.isEmpty())

        val edit = Session()
        edit.walk(3_000)
        edit.jump(1, 0, Player.DISCONTINUITY_REASON_REMOVE)
        assertTrue(edit.records.isEmpty())
    }

    @Test fun consecutiveSlotsWithTheSameSongAndRepeatOneHaveSeparateAttempts() {
        val session = Session(sameSong = true)
        session.walk(30_000)
        session.jump(1, 0, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        session.walk(30_000)
        session.jump(1, 0, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        session.walk(30_000)
        session.end()
        assertEquals((0..2).map { Record("kw_a", 30_000, 30_000, false, EPOCH + it * 30_000) }, session.records)
    }

    @Test fun twiceSpeedCountsContentAndExcludesBooks() {
        val session = Session(bookSecond = true)
        session.speed = 2f
        session.tracker.checkpoint()
        session.walk(15_000, 30_000)
        session.jump(1, 0, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        session.walk(15_000, 30_000)
        session.end()
        assertEquals(listOf(Record("kw_a", 30_000, 30_000, false, EPOCH)), session.records)
    }

    @Test fun noAdvanceDoesNotCountAsSkipAndClosingAccruesTheCurrentPosition() {
        val session = Session()
        session.now += 10_000
        session.jump(1, 0, Player.DISCONTINUITY_REASON_SEEK)
        assertTrue(session.records.isEmpty())
        session.walk(6_000)
        session.tracker.close()
        assertEquals(listOf(Record("kw_b", 6_000, 30_000, false, EPOCH + 10_000)), session.records)
        assertFalse(session.listeners.contains(session.tracker))
    }

    private data class Record(
        val uid: String,
        val listened: Long,
        val duration: Long,
        val skip: Boolean,
        val started: Long,
    )

    private class Session(sameSong: Boolean = false, bookSecond: Boolean = false) {
        val listeners = mutableListOf<Player.Listener>()
        val records = mutableListOf<Record>()
        var now = 0L
        var playerError: PlaybackException? = null
        var playing = true
        var speed = 1f
        private var position = 0L
        private var slot = 0
        private var ended = false
        private val songs = listOf(song("a"), song(if (sameSong) "a" else "b", bookSecond))
        private val items = songs.map { MediaItem.Builder().setMediaId(it.audioUid).build() }
        private val timeline = object : Timeline() {
            override fun getWindowCount() = items.size
            override fun getPeriodCount() = items.size
            override fun getWindow(index: Int, result: Window, defaultPositionProjectionUs: Long): Window =
                result.apply {
                    uid = index
                    mediaItem = items[index]
                }
            override fun getPeriod(index: Int, period: Period, setIds: Boolean): Period =
                error("Tracker does not use periods")
            override fun getIndexOfPeriod(uid: Any): Int = error("Tracker does not use periods")
            override fun getUidOfPeriod(index: Int): Any = error("Tracker does not use periods")
        }
        private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "addListener" -> { listeners += args!![0] as Player.Listener; null }
                "removeListener" -> { listeners -= args!![0] as Player.Listener; null }
                "getCurrentTimeline" -> timeline
                "getCurrentMediaItemIndex" -> slot
                "getCurrentPosition" -> position
                "getDuration" -> 30_000L
                "getPlaybackParameters" -> PlaybackParameters(speed)
                "getPlaybackState" -> if (ended) Player.STATE_ENDED else Player.STATE_READY
                "getPlayerError" -> playerError
                "isPlaying" -> playing && !ended
                else -> error("Unexpected Player method ${method.name}")
            }
        } as Player
        val tracker = MusicPlaybackTracker(
            player,
            songFor = { uid -> songs.firstOrNull { it.audioUid == uid } },
            elapsedClock = { now },
            wallClock = { EPOCH + now },
            record = { song, listened, duration, skip, started ->
                records += Record(song.uid, listened, duration, skip, started)
            },
        )

        init { tracker.checkpoint() }

        fun walk(realMs: Long, positionDelta: Long = realMs) {
            now += realMs
            position += positionDelta
        }

        fun jump(newSlot: Int, newPosition: Long, reason: Int) {
            val old = slotPosition()
            val repeat = newSlot == slot && reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            slot = newSlot
            position = newPosition
            tracker.onPositionDiscontinuity(old, slotPosition(), reason)
            if (repeat) tracker.onMediaItemTransition(items[slot], Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            tracker.checkpoint()
        }

        fun end() {
            ended = true
            tracker.checkpoint()
        }

        private fun slotPosition() = Player.PositionInfo(
            slot, slot, items[slot], slot, slot, position, position, C.INDEX_UNSET, C.INDEX_UNSET,
        )
    }

    private companion object {
        const val EPOCH = 1_000_000L

        fun networkError(): PlaybackException = object : PlaybackException(
            "网络超时", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, Bundle.EMPTY, 3_000,
        ) {}

        fun song(id: String, book: Boolean = false) = OnlineSong(
            JSONObject().put("source", "kw").put("songmid", id).put("isBookChapter", book),
        )
    }
}
