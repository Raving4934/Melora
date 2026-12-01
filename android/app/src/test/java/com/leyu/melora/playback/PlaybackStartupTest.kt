package com.leyu.melora.playback

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackStartupTest {
    @Test(timeout = 8_000)
    fun connectionLongerThanTheFormerUiTimeoutStillRestoresTheSavedSelection() = runBlocking {
        val startup = PlaybackStartup().apply { beginConnection() }
        val connected = CompletableDeferred<Unit>()
        val savedQueue = listOf("saved-first", "saved-selected", "saved-last")
        var displayedQueue = emptyList<String>()
        var selected = -1
        var restoreCalls = 0
        val connection = launch {
            connected.await()
            startup.restore(true, { false }, { autoPlay ->
                assertTrue(autoPlay)
                restoreCalls++
                displayedQueue = savedQueue
                selected = 1
                QueueRestoreResult.Restored
            }, { displayedQueue = listOf("recent"); selected = 0 })
        }

        delay(2_650)
        assertEquals(0, restoreCalls)
        assertTrue(displayedQueue.isEmpty())
        connected.complete(Unit)
        connection.join()
        assertEquals(savedQueue, displayedQueue)
        assertEquals(1, selected)
        assertEquals(1, restoreCalls)
    }

    @Test fun recentsStartOnlyAfterAnEmptySnapshotHasBeenReadSuccessfully() {
        val events = mutableListOf<String>()
        val result = PlaybackStartup().restore(true, { false }, { autoPlay ->
            assertTrue(autoPlay)
            events += "restore-empty"
            QueueRestoreResult.Empty
        }, { events += "play-recents" })

        assertEquals(QueueRestoreResult.Empty, result)
        assertEquals(listOf("restore-empty", "play-recents"), events)
    }

    @Test fun unreadableSnapshotAndReadFailureCannotBeReplacedByRecents() {
        val startup = PlaybackStartup()
        var recentRequests = 0
        val result = startup.restore(true, { false }, { QueueRestoreResult.Unavailable }, { recentRequests++ })
        assertEquals(QueueRestoreResult.Unavailable, result)
        val failure = IOException("saved queue cannot be read")
        val thrown = assertThrows(IOException::class.java) {
            startup.restore(true, { false }, { throw failure }, { recentRequests++ })
        }
        assertSame(failure, thrown)
        assertEquals(0, recentRequests)
    }

    @Test fun disabledAutoPlayRestoresPausedWithoutStartingRecents() {
        PlaybackStartup().restore(false, { false }, { autoPlay ->
            assertFalse(autoPlay)
            QueueRestoreResult.Empty
        }, { fail("关闭自动播放后不能兜底播放最近歌曲") })
    }

    @Test fun userPlaybackStillInPreflightKeepsPriorityOverBothAutomaticPaths() {
        val pendingSelection = listOf("user-selected")
        var selection = pendingSelection
        PlaybackStartup().restore(true, { selection === pendingSelection }, { autoPlay ->
            assertFalse("预检尚未成为 pendingPlayback 也不能先播旧歌", autoPlay)
            QueueRestoreResult.Empty
        }, { selection = listOf("recent") })
        assertSame(pendingSelection, selection)
    }

    @Test fun clearingDuringConnectionCancelsAutoPlayEvenWhenThereIsNoPendingSong() {
        val startup = PlaybackStartup().apply { beginConnection(); cancelAutoPlay() }
        startup.restore(true, { false }, { autoPlay ->
            assertFalse(autoPlay)
            QueueRestoreResult.Empty
        }, { fail("用户清空后不能由稍后完成的连接重新入队") })
    }

    @Test fun connectionStartedByAUserSelectionCannotAutoPlayBeforeThatSelectionIsQueued() {
        val startup = PlaybackStartup().apply { beginConnection(allowAutoPlay = false) }
        startup.restore(true, { false }, { autoPlay ->
            assertFalse("连接回调即使同步完成也不能先播旧歌", autoPlay)
            QueueRestoreResult.Empty
        }, { fail("用户触发的新连接不能抢先播最近歌曲") })
    }

    @Test fun userRequestDuringRestorationPreventsTheEmptyQueueFallback() {
        val startup = PlaybackStartup().apply { beginConnection() }
        startup.restore(true, { false }, {
            startup.cancelAutoPlay()
            QueueRestoreResult.Empty
        }, { fail("恢复回调期间的新用户操作应优先") })
    }

    @Test fun aLaterExplicitConnectionCanHonorAutoPlayAgain() {
        val startup = PlaybackStartup().apply { beginConnection(); cancelAutoPlay(); beginConnection() }
        var recentRequests = 0
        startup.restore(true, { false }, { autoPlay ->
            assertTrue(autoPlay)
            QueueRestoreResult.Empty
        }, { recentRequests++ })
        assertEquals(1, recentRequests)
    }
}
