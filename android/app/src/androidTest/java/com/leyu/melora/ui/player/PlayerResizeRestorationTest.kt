package com.leyu.melora.ui.player

import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.MainActivity
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.awaitStable
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 沿用 ImmersivePlayerInstrumentedTest 的内容夹具。仅改变父级空间，不请求系统隐藏导航栏。 */
@RunWith(AndroidJUnit4::class)
class PlayerResizeRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun playerHostHandlesWindowResizesWithoutRecreatingTheArtwork() {
        // 隔离运行器不启动真实主界面，直接检查安装包合并后的 Activity 配置。
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = ComponentName(context, MainActivity::class.java)
        val handled = context.packageManager.getActivityInfo(name, 0).configChanges
        val sizeChanges = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT
        assertEquals(sizeChanges, handled and sizeChanges)
    }

    @Test fun portraitControl() = runCase(false)
    @Test fun portraitAfterLandscapeImmersion() = runCase(true)

    private fun runCase(resize: Boolean) {
        val restore = StateRestorationTester(compose)
        val portrait = DpSize(360.dp, 640.dp)
        val landscape = DpSize(760.dp, 360.dp)
        val viewport = mutableStateOf(if (resize) landscape else portrait)
        val immersive = mutableStateOf(true)
        val position = mutableLongStateOf(1_000L)
        val lines = listOf(LyricLine(0, "第一行样本"), LyricLine(5_000, "第二行样本"))
        val track = UiTrack("player-resize-fixture", "切换测试", "", "", artwork = null)
        restore.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(800.dp, 720.dp))) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.size(viewport.value)) {
                        PlayerAppearanceProvider(dark = true) {
                            FullPlayerPageContent(
                                miniLyricsEnabled = true,
                                state = PlayerUiState(current = track, playing = false, durationMs = 80_000),
                                sampledPosition = position, immersive = immersive.value,
                                onImmersiveChange = { immersive.value = it },
                                lyricPosition = position, motionEnabled = false,
                                lyricFrame = rememberLyricFrame(lines, position), lyricLines = lines,
                                onOpenQueue = {}, onCloseQueue = {}, queuePagerState = rememberPagerState { 2 },
                                onArtworkPositioned = {}, artworkAlpha = { 1f },
                                playerArtwork = testPlayerArtwork(), coverStyle = PlayerCoverStyle.Default,
                                artworkRotation = { 0f }, detailTarget = null, onDetailChange = {},
                                onPageVisualChanged = {}, modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
        if (resize) {
            compose.awaitStable("player-phone-landscape")
            compose.runOnIdle { viewport.value = portrait }
        }
        compose.awaitStable("player-page-1")
        compose.onNodeWithTag("player-phone-landscape").assertDoesNotExist()
        compose.onNodeWithTag("player-pages").performTouchInput { swipeLeft() }
        compose.awaitStable("player-page-2")
        compose.runOnIdle { immersive.value = false }
        compose.awaitStable("player-transport")
        compose.awaitStable("player-page-2")
        restore.emulateSavedInstanceStateRestore()
        compose.awaitStable("player-transport")
        compose.onNodeWithTag("player-page-2").assertIsDisplayed()
    }
}
