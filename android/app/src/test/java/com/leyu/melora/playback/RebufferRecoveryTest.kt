package com.leyu.melora.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import com.leyu.melora.playback.RebufferRecovery.Action.*

class RebufferRecoveryTest {
    @Test fun missingOutputGetsOneSameResourceRestartBeforeUsingTheExistingResourceBudget() {
        val errors = PlaybackErrorRecovery()
        assertTrue(errors.allowOutputRestart())
        assertFalse(errors.allowOutputRestart())
        assertNotNull(errors.networkRetry("A", null, 0, true))
        assertNull(errors.networkRetry("A", null, 100, true))
        assertNotNull(errors.networkRetry("B", null, 200, true))
        assertNull(errors.networkRetry("C", null, 300, true))
        errors.reset()
        assertTrue(errors.allowOutputRestart())
    }

    private val policy = RebufferRecovery()
    private fun tick(time: Long, uid: String? = "song", playing: Boolean = false,
        intent: Boolean = true, buffering: Boolean = true, online: Boolean = true, switch: Boolean = true) =
        policy.update(uid, playing, intent, buffering, online, switch, time)
    private fun played(time: Long = 0) = tick(time, playing = true, buffering = false)

    @Test fun initialResolutionOrBufferingNeverStartsExtraRequests() {
        for (time in 0L..60_000L step 500) assertEquals(NONE, tick(time))
    }
    @Test fun offlineOrMissingPrerequisitesDoNotSpendAttemptBeforeDispatch() {
        played(); tick(1000)
        assertEquals(FIND_ALTERNATIVE, tick(9000))
        assertEquals(FIND_ALTERNATIVE, tick(10_000))
        policy.attemptStarted()
        assertEquals(NONE, tick(11_000))
    }
    @Test fun briefStallOnlyYieldsBackgroundCacheAndNeverSwitches() {
        played()
        assertEquals(YIELD_PREFETCH, tick(1000))
        assertEquals(NONE, tick(3000))
        assertEquals(NONE, played(3500))
        assertEquals(NONE, played(60_000))
    }
    @Test fun pendingAttemptNeverStartsAParallelRecovery() {
        played()
        assertEquals(YIELD_PREFETCH, tick(1000))
        assertEquals(NONE, tick(8999))
        assertEquals(FIND_ALTERNATIVE, tick(9000))
        policy.attemptStarted()
        for (time in 9500L..50_000L step 500) assertEquals(NONE, tick(time))
        played(51_000)
        assertEquals(YIELD_PREFETCH, tick(52_000))
        assertEquals(NONE, tick(70_000))
    }
    @Test fun frequentStuttersAccumulateOnlyInsideWindow() {
        played()
        tick(1000); played(3000)
        tick(5000); played(7000)
        tick(9000)
        assertEquals(NONE, tick(10_999))
        assertEquals(FIND_ALTERNATIVE, tick(11_000))
    }
    @Test fun oldStuttersDoNotAccumulateForever() {
        played()
        tick(1000); played(3000)
        tick(5000); played(7000)
        tick(40_000)
        assertEquals(NONE, tick(42_000))
    }
    @Test fun pauseAndSeekMustNotBecomeSlowSourceEvidence() {
        played(); tick(1000)
        assertEquals(NONE, tick(9000, intent = false))
        assertEquals(NONE, tick(100_000))
        played(101_000); tick(102_000)
        policy.interrupted()
        assertEquals(NONE, tick(200_000))
    }

    @Test fun losingAudioFocusWhileBufferingCannotApplyAResolvedSource() {
        var suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        var playWhenReady = true
        var playbackState = Player.STATE_BUFFERING
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getPlaybackSuppressionReason" -> suppression
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                else -> error("意外读取 ${method.name}")
            }
        } as Player
        assertTrue(player.isRecoverableBuffering)

        suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        assertFalse(player.isRecoverableBuffering)
        assertFalse(restartBufferedMediaItem(player, PlaybackWindow(Any(), MediaItem.EMPTY)) {
            error("失去焦点时不能提交已解析的音源")
        })

        suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        assertTrue(player.isRecoverableBuffering)
        playWhenReady = false
        assertFalse(player.isRecoverableBuffering)
        playWhenReady = true
        playbackState = Player.STATE_READY
        assertFalse(player.isRecoverableBuffering)
    }

    @Test fun audioFocusRecoveryRequiresOutputBeforeAnotherSlowSourceAttempt() {
        played(); tick(1000)
        assertEquals(FIND_ALTERNATIVE, tick(9000))
        policy.attemptStarted("resource-A")
        policy.interrupted()

        // 焦点回来时仍处于缓冲，旧查找取消后不能立即安排另一轮。
        assertEquals(NONE, tick(40_000))
        played(41_000)
        assertEquals(YIELD_PREFETCH, tick(42_000))
        assertEquals(FIND_ALTERNATIVE, tick(50_000))
        policy.attemptStarted("resource-B")
        policy.attemptFinished(true, 51_000)
        assertEquals(FIND_ALTERNATIVE, tick(81_000))
    }

    @Test fun settingsAndSeekabilityAreRecheckedWhenARecoveryResultArrives() {
        var seekable = true
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "isCurrentMediaItemSeekable" -> seekable
                else -> error("意外读取 ${method.name}")
            }
        } as Player
        assertTrue(player.canUseRebufferSource(true, "flac") { "flac" })
        assertFalse(player.canUseRebufferSource(true, "flac") { "128k" })
        assertFalse(player.canUseRebufferSource(false, "flac") { "flac" })
        seekable = false
        assertFalse(player.canUseRebufferSource(true, "flac") { "flac" })
    }

    @Test fun localTracksNeverStartNetworkRecovery() {
        played()
        for (time in 1000L..60_000L step 500) assertEquals(NONE, tick(time, online = false))
    }
    @Test fun disabledAutomaticSwitchStillYieldsCompetingPrefetchOnly() {
        played()
        assertEquals(YIELD_PREFETCH, tick(1000, switch = false))
        for (time in 1500L..60_000L step 500) assertEquals(NONE, tick(time, switch = false))
    }
    @Test fun nextSongDoesNotInheritPreviousStalls() {
        played(); tick(1000)
        assertEquals(NONE, tick(10_000, uid = "next"))
        assertEquals(NONE, tick(100_000, uid = "next"))
    }

    @Test fun pausedRecoveryDoesNotPermanentlySpendTheTracksOpportunity() {
        played(); tick(1000)
        assertEquals(FIND_ALTERNATIVE, tick(9000))
        policy.attemptStarted()
        policy.interrupted()
        played(10_000); tick(11_000)
        assertEquals(NONE, tick(20_000)) // 取消也保留冷却，不因反复暂停触发请求风暴。
        assertEquals(FIND_ALTERNATIVE, tick(39_000))
    }

    @Test fun finishedRecoveriesHaveCooldownAndTwoAttemptCap() {
        played(); tick(1000); tick(9000); policy.attemptStarted()
        policy.attemptFinished(completed = true, nowMs = 9_500)
        assertEquals(NONE, tick(39_499))
        assertEquals(FIND_ALTERNATIVE, tick(39_500))
        policy.attemptStarted()
        policy.attemptFinished(completed = true, nowMs = 40_000)
        for (time in 70_000L..120_000L step 1000) assertEquals(NONE, tick(time))
    }

    @Test fun cancelledSearchRetainsBudgetButCannotRetryImmediately() {
        played(); tick(1000); tick(9000); policy.attemptStarted()
        policy.attemptFinished(completed = false, nowMs = 10_000)
        assertEquals(NONE, tick(39_999))
        assertEquals(FIND_ALTERNATIVE, tick(40_000))
        policy.attemptStarted()
        policy.attemptFinished(completed = true, nowMs = 41_000)
        assertEquals(FIND_ALTERNATIVE, tick(71_000))
    }

    @Test fun nextSongGetsNewRecoveryBudgetAfterPreviousWasExhausted() {
        played(); tick(1000); tick(9000); policy.attemptStarted()
        policy.attemptFinished(true, 10_000)
        tick(40_000); policy.attemptStarted(); policy.attemptFinished(true, 41_000)
        tick(42_000, uid = "next", playing = true, buffering = false)
        tick(43_000, uid = "next")
        assertEquals(FIND_ALTERNATIVE, tick(51_000, uid = "next"))
    }

    @Test fun hardFailureRetriesDifferentResourcesAndNeverLoopsOneUrl() {
        val errors = PlaybackErrorRecovery()
        assertNotNull(errors.networkRetry("A", null, 0, true))
        assertNull(errors.networkRetry("A", null, 100, true))
        assertNotNull(errors.networkRetry("B", null, 200, true))
        assertNull(errors.networkRetry("C", null, 300, true))
    }

    @Test fun expiredAddressCannotExcludeItsPhysicalFileFromCache() {
        val errors = PlaybackErrorRecovery()
        val oldUrl = "https://example.test/audio?attempt=1"
        val retry = errors.networkRetry("stable-file", oldUrl, 0, true)
        assertEquals(TrackRegistry.NextSource.Retry(emptySet(), setOf(oldUrl)), retry)
        assertNull(errors.networkRetry("stable-file", oldUrl, 1, true))
        assertEquals(TrackRegistry.NextSource.Retry(setOf("other-file"), setOf(oldUrl)),
            errors.networkRetry("other-file", null, 2, true))
    }

    @Test fun hardFailureWindowAndDisabledSwitchStayBounded() {
        val errors = PlaybackErrorRecovery()
        assertNotNull(errors.networkRetry("A", null, 0, true))
        assertNull(errors.networkRetry("B", null, 30_001, true))
        errors.reset()
        assertNotNull(errors.networkRetry("A", null, 40_000, false))
        assertNull(errors.networkRetry("B", null, 40_001, false))
        errors.reset()
        assertNotNull(errors.networkRetry("B", null, 40_002, true))
    }

    @Test fun sustainedOutputBeyondTheWindowMakesLaterFailuresIndependent() {
        val errors = PlaybackErrorRecovery()
        assertNotNull(errors.networkRetry("A", null, 1000, true))
        errors.onOutputProgress(2500)
        assertNull(errors.networkRetry("A", null, 3000, true))
        assertNotNull(errors.networkRetry("B", null, 4000, true))
        errors.onOutputProgress(29_000)
        assertNull(errors.networkRetry("C", null, 30_000, true))
        errors.onOutputProgress(32_000)
        assertEquals(TrackRegistry.NextSource.Retry(setOf("C"), emptySet()),
            errors.networkRetry("C", null, 40_000, true))
    }

    @Test fun localBackupsCannotExhaustNetworkRetriesButShareTheTimeLimit() {
        val errors = PlaybackErrorRecovery()
        assertTrue(errors.allowLocalRetry("file:///higher-quality.flac", 0))
        assertFalse(errors.allowLocalRetry("file:///higher-quality.flac", 100))
        assertTrue(errors.allowLocalRetry("content://download/1", 200))
        assertFalse(errors.allowLocalRetry("content://download/2", 300))
        assertNotNull(errors.networkRetry("first-source", null, 400, true))
        assertNotNull(errors.networkRetry("second-source", null, 500, true))
        assertNull(errors.networkRetry("third-source", null, 600, true))

        errors.reset()
        assertTrue(errors.allowLocalRetry("content://download/1", 1000))
        assertNull(errors.networkRetry("first-source", null, 31_001, true))
    }

    @Test fun slowResourcesStayExcludedForThisTrackOnly() {
        played(); tick(1000); tick(9000)
        policy.attemptStarted("resource-A")
        policy.attemptFinished(true, 10_000)
        assertEquals(setOf("resource-A"), policy.excludedResources)
        tick(40_000); policy.attemptStarted("resource-B")
        assertEquals(setOf("resource-A", "resource-B"), policy.excludedResources)
        tick(41_000, uid = "other", playing = true, buffering = false)
        assertTrue(policy.excludedResources.isEmpty())
    }
}
