package com.leyu.melora.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.withDialogViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioEffectsBottomSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun wideDialogFitsAllPresetsInTwoRowsAndKeepsTheirClickActions() {
        val current = mutableStateOf(AudioEffects.OFF)
        compose.setContent {
            val density = LocalDensity.current
            // 在真机测试窗口内提供约 600dp 内容宽度，不依赖测试设备的旋转策略。
            CompositionLocalProvider(
                LocalDensity provides Density(density.density * 0.5f, fontScale = 1f),
                LocalPlayerColors provides DarkPlayerColors,
            ) {
                AudioEffectsBottomSheet(
                    current = current.value,
                    playing = false,
                    onToggle = { id -> current.value = if (current.value == id) AudioEffects.OFF else id },
                    onDismiss = {},
                )
            }
        }
        compose.awaitStable(compose.onNodeWithText("声学调音"))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val cards = AudioEffects.effectPresets.map { preset ->
                compose.onNode(hasText(preset.label) and hasClickAction()).assertIsDisplayed()
            }
            val bounds = compose.boundsInSameFrame(*cards.toTypedArray())
            val firstRow = bounds.take(3)
            val secondRow = bounds.drop(3)
            assertTrue(firstRow.first().bottom < secondRow.first().top)
            firstRow.zip(secondRow).forEach { (first, second) ->
                assertEquals(firstRow.first().top, first.top, 1f)
                assertEquals(secondRow.first().top, second.top, 1f)
                assertEquals(first.left, second.left, 1f)
                assertEquals(first.width, second.width, 1f)
            }
            firstRow.zipWithNext().forEach { (left, right) -> assertTrue(left.right < right.left) }

            cards.last().assertIsNotSelected().performClick()
            cards.last().assertIsSelected().performClick()
            cards.last().assertIsNotSelected()
        }
    }

    @Test
    fun shortDialogReachesTheLastPresetAndTogglesItOffAgain() {
        val current = mutableStateOf(AudioEffects.OFF)
        val directOutput = mutableStateOf(false)
        val message = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.audio_output_effects_paused)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 1.8f),
                LocalPlayerColors provides LightPlayerColors,
            ) {
                AudioEffectsBottomSheet(
                    current = current.value,
                    playing = false,
                    onToggle = { id -> current.value = if (current.value == id) AudioEffects.OFF else id },
                    onDismiss = {},
                    directOutput = directOutput.value,
                )
            }
        }
        compose.awaitStable(compose.onNodeWithText("声学调音"))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val lastPreset = compose.onNode(hasText("震撼重低音") and hasClickAction())
            lastPreset.performScrollTo().assertIsDisplayed().assertIsNotSelected().performClick()
            lastPreset.assertIsSelected().performClick()
            lastPreset.assertIsNotSelected()
            compose.onNodeWithText("音效关闭").assertExists()

            lastPreset.performScrollTo().performClick().assertIsSelected()
            compose.runOnIdle { directOutput.value = true }
            compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            lastPreset.performScrollTo().assertIsSelected().assertIsNotEnabled().performTouchInput { click() }
            assertEquals("bass", current.value)

            compose.runOnIdle { directOutput.value = false }
            lastPreset.performScrollTo().assertIsSelected().assertIsEnabled()
        }
    }

    @Test
    fun selectedPresetShowsActualApplicationStatus() {
        val prior = AudioEffects.state.value
        try {
            AudioEffects.report(AudioEffects.State("pop", AudioEffects.Phase.Failed, "旧预设启用失败"))
            compose.setContent {
                CompositionLocalProvider(LocalPlayerColors provides DarkPlayerColors) {
                    AudioEffectsBottomSheet("speech", playing = false, onToggle = {}, onDismiss = {})
                }
            }
            compose.awaitStable(compose.onNodeWithText("声学调音"))
            compose.awaitStable(compose.onNodeWithText("等待应用所选预设"))
            compose.onNodeWithText("旧预设启用失败").assertDoesNotExist()

            // 播放引擎通过 StateFlow 发布状态，等抽屉收到并显示这一阶段再发送下一条。
            compose.runOnIdle { AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Applying)) }
            compose.awaitStable(compose.onNodeWithText("正在应用…"))

            compose.runOnIdle {
                AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Failed, "不支持的PCM格式"))
            }
            compose.awaitStable(compose.onNodeWithText("不支持的PCM格式"))

            compose.runOnIdle {
                AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Applied, "当前格式使用兼容模式"))
            }
            compose.awaitStable(compose.onNodeWithText("已启用 · 当前格式使用兼容模式"))
            compose.onNode(hasText("听书增强") and hasClickAction()).assertIsSelected()
        } finally {
            AudioEffects.report(prior)
        }
    }
}
