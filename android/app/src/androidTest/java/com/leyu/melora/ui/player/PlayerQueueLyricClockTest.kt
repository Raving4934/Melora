package com.leyu.melora.ui.player

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricWord
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.common.SongListState
import com.leyu.melora.ui.theme.MeloraTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerQueueLyricClockTest {
    @get:Rule val compose = createComposeRule()
    private val restoration = StateRestorationTester(compose)
    private lateinit var backState: PlayerSheetBackState
    private val track = UiTrack("player-queue-lyrics", "离线测试曲目", "", "")
    private val playback = mutableStateOf(
        PlayerUiState(ready = true, current = track, currentIndex = 0, queue = listOf(track), durationMs = 60_000),
    )
    private val playbackReads = AtomicInteger()
    private val measuredPlayback = object : State<PlayerUiState> {
        override val value: PlayerUiState
            get() {
                playbackReads.incrementAndGet()
                return playback.value
            }
    }

    @Suppress("UNCHECKED_CAST")
    private val lyricFlow = PlaybackController.javaClass.getDeclaredField("_lyric").let { field ->
        field.isAccessible = true
        field.get(PlaybackController) as MutableStateFlow<PlayerLyric?>
    }
    private val previousLyric = lyricFlow.value
    private val previousEInk = MeloraSettings.eInkMode.value
    private val previousMiniLyrics = MeloraSettings.miniLyricsEnabled.value

    @After fun restoreFixtures() {
        lyricFlow.value = previousLyric
        MeloraSettings.eInkMode.value = previousEInk
        MeloraSettings.miniLyricsEnabled.value = previousMiniLyrics
    }

    @Test fun sleepAndPlaybackSheetSurvivesSavedStateRecreation() {
        showPortraitPlayer()
        compose.onNodeWithContentDescription("定时与播放设置").performClick()
        val sheetTitle = compose.onNodeWithText("睡眠与播放设置")
        compose.awaitStable(sheetTitle)

        restoration.emulateSavedInstanceStateRestore()

        compose.runOnIdle { assertEquals(PlayerSheetAnchor.Expanded, backState.sheet.settledValue) }
        compose.awaitStable(sheetTitle)
    }

    @Test fun coveredPortraitQueueDoesNotReadPlaybackOnEveryLyricFrame() {
        val words = listOf(LyricWord("逐字测试", 0, 5_000))
        lyricFlow.value = PlayerLyric(track.uid, track.title, "", listOf(LyricLine(0, "逐字测试", words = words)), "test")
        showPortraitPlayer()

        val whilePlayerVisible = countPlaybackReadsWhileAdvancing()
        assertTrue("可见播放器应启用逐帧歌词时钟，读取次数 $whilePlayerVisible", whilePlayerVisible >= 6)

        compose.onNodeWithContentDescription("播放队列").performClick()
        compose.awaitStable(compose.onNodeWithText("收起播放队列"))
        val whileQueueVisible = countPlaybackReadsWhileAdvancing()

        assertTrue(
            "竖屏队列占满播放页后应释放逐帧歌词读取。播放页 $whilePlayerVisible 次，队列页 $whileQueueVisible 次",
            whileQueueVisible <= 2,
        )
        compose.onNodeWithText("收起播放队列").performClick()
        compose.awaitStable("player-heading")
        assertTrue("从队列返回要恢复歌词时钟", countPlaybackReadsWhileAdvancing() >= 6)
    }

    private fun showPortraitPlayer() {
        MeloraSettings.eInkMode.value = false
        MeloraSettings.miniLyricsEnabled.value = true
        val shared = SongListState(mutableStateOf(emptyList()), mutableStateOf(false), mutableStateOf(null))
        restoration.setContent {
            CompositionLocalProvider(LocalSongListState provides shared) {
                MeloraTheme {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        Box(Modifier.size(minOf(maxWidth, 440.dp, maxHeight * 0.65f), minOf(maxHeight, 820.dp))) {
                            backState = rememberPlayerSheetBackState()
                            ContinuousPlayerSheet(measuredPlayback, Modifier.fillMaxSize(), backState = backState)
                        }
                    }
                }
            }
        }
        val miniPlayer = compose.onNodeWithTag("player-mini-track")
        compose.awaitStable(miniPlayer)
        miniPlayer.performClick()
        compose.awaitStable("player-heading")
    }

    private fun countPlaybackReadsWhileAdvancing(): Int {
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle {
                playback.value = playback.value.copy(
                    playing = true,
                    positionAdvancing = true,
                    positionSampleRealtimeMs = SystemClock.elapsedRealtime(),
                )
            }
            compose.mainClock.advanceTimeBy(96)
            playbackReads.set(0)
            compose.mainClock.advanceTimeBy(192)
            return playbackReads.get()
        } finally {
            compose.runOnIdle { playback.value = playback.value.copy(playing = false, positionAdvancing = false) }
            compose.mainClock.advanceTimeBy(96)
            compose.mainClock.autoAdvance = true
        }
    }
}
