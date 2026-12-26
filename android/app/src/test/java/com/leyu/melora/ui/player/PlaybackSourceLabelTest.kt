package com.leyu.melora.ui.player

import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSourceLabelTest {
    @Test fun completeCacheDoesNotExposeScriptPlatformOrAutoSwitchHint() {
        listOf(null, "legacy", "lx:example.js:hash").forEach { id ->
            listOf(false, true).forEach { autoSwitch ->
                val state = state(id, "tx").copy(fromCompleteCache = true)
                assertEquals("播放源：缓存", playbackSourceInfo(state, autoSwitch).summary)
            }
        }
    }

    @Test fun missingOrLegacyIdentityRetainsTheUnknownFallbackUnlessCacheHitIsConfirmed() {
        listOf(null, "legacy", "unverified").forEach { id ->
            assertEquals("播放源：未知/缓存", playbackSourceInfo(state(id), false).summary)
        }
    }

    @Test fun unknownResolversDoNotClaimAScriptOrConfirmedCacheHit() {
        listOf("retired-provider:cached-file", "resolver-without-display-name", "lx::hash").forEach { id ->
            assertEquals("播放源：未知音源", playbackSourceInfo(state(id), false).summary)
        }
    }

    @Test fun localPlaybackKeepsItsLabelWithoutTheAutoSwitchHint() {
        assertEquals("播放源：本地下载", playbackSourceInfo(state("local"), true).summary)
        assertEquals("播放源：本地媒体", playbackSourceInfo(state("localmedia"), true).summary)
    }

    @Test fun networkPlaybackRetainsActualPlatformAndAutoSwitchHint() {
        val state = state("lx:label-test.js:hash", "tx")
        assertEquals("播放源：label-test · QQ 音乐 · 已启用自动换源", playbackSourceInfo(state, true).summary)
        assertEquals("播放源：label-test · QQ 音乐", playbackSourceInfo(state, false).summary)
        assertEquals("播放源：label-test", playbackSourceInfo(state.copy(resolvedPlatform = "kw"), false).summary)
    }

    @Test fun pendingResolutionDoesNotClaimACacheHitOrAPreviousSource() {
        val pending = state("lx:label-test.js:old", "tx").copy(fromCompleteCache = true, resolving = true)
        listOf(false, true).forEach { autoSwitch ->
            assertEquals("播放源：正在解析…", playbackSourceInfo(pending, autoSwitch).summary)
            assertEquals("播放源：正在解析…", playbackSourceInfo(PlayerUiState(resolving = true), autoSwitch).summary)
        }
        assertEquals("播放源：缓存", playbackSourceInfo(pending.copy(resolving = false), false).summary)
    }

    @Test fun signalOriginDescribesTheSelectedFileAndKeepsPlatformSeparate() {
        val song = UiTrack("tx_track", "歌曲", "歌手", "专辑", source = "tx")
        val local = state("local").copy(current = song)
        assertEquals("QQ 音乐", platformLabel(song.source))
        assertEquals("本地下载", playbackSourceInfo(local, true).name)
        assertEquals("缓存", playbackSourceInfo(local.copy(fromCompleteCache = true), true).name)
        val network = local.copy(resolvedBy = "lx:fixture.js:hash")
        assertEquals("fixture", playbackSourceInfo(network, true).name)
    }

    @Test fun switchingBackToNetworkDoesNotKeepTheCacheLabel() {
        val cached = state("lx:label-test.js:hash", "tx").copy(fromCompleteCache = true)
        assertEquals("播放源：缓存", playbackSourceInfo(cached, true).summary)
        val network = cached.copy(fromCompleteCache = false)
        assertEquals("播放源：label-test · QQ 音乐 · 已启用自动换源", playbackSourceInfo(network, true).summary)
        assertEquals("播放源：未知/缓存", playbackSourceInfo(PlayerUiState(), false).summary)
    }

    private fun state(id: String?, platform: String? = null) = PlayerUiState(
        current = UiTrack("kw_track", "歌曲", "歌手", "专辑", source = "kw"),
        resolvedBy = id,
        resolvedPlatform = platform,
    )
}
