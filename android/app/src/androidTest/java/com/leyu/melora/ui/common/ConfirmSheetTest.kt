package com.leyu.melora.ui.common

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.ui.theme.LocalComponentBlurMode
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfirmSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun clearQueueStaysInPlaceAfterResumeWithGlass() = verifyResume(ComponentBlurMode.All, true)
    @Test fun clearQueueStaysInPlaceAfterResumeWithoutGlass() = verifyResume(ComponentBlurMode.Off, false)

    private fun verifyResume(blur: ComponentBlurMode, dark: Boolean) {
        val open = mutableStateOf(true)
        var confirms = 0
        compose.setContent {
            MeloraTheme {
                val source = rememberHazeState()
                Box(Modifier.fillMaxSize().hazeSource(source).background(Color.Gray))
                CompositionLocalProvider(LocalGlassBackdrop provides source, LocalComponentBlurMode provides blur) {
                    WithMeloraSheetTheme(darkTheme = dark) {
                        if (open.value) MeloraConfirmSheet(
                            "清空播放队列", "清空后将移除队列中的全部歌曲并停止当前播放。", "清空",
                            onDismiss = { open.value = false }, onConfirm = { confirms++ },
                        )
                    }
                }
            }
        }
        val title = compose.onNodeWithText("清空播放队列")
        compose.waitForIdle()
        val before = title.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.mainClock.autoAdvance = false
        try {
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            repeat(12) {
                compose.mainClock.advanceTimeByFrame()
                assertEquals(before, title.fetchSemanticsNode().boundsInWindow)
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("取消").performScrollTo().performClick()
        compose.waitForIdle()
        title.assertDoesNotExist()
        assertEquals(0, confirms)
    }

    @Test fun largeTextCacheClearNeedsConfirmationAndCommitsOnlyOnce() {
        var clears = 0
        val open = mutableStateOf(true)
        compose.setContent {
            MeloraTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                    if (open.value) MeloraConfirmSheet(
                        "清空所有缓存", "当前缓存约 1.5 GB。将清理音频、封面、歌词及页面缓存，保留正在使用的音频、下载和歌单记录。",
                        "全部清空", onDismiss = { open.value = false }, onConfirm = { clears++; open.value = false },
                    )
                }
            }
        }
        compose.onNodeWithText("全部清空").performScrollTo().assertIsDisplayed()
        assertEquals(0, clears)
        compose.onNodeWithText("全部清空").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("全部清空").assertDoesNotExist()
        assertEquals(1, clears)
    }
}
