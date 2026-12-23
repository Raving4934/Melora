package com.leyu.melora.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.GraphicEq
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.SoundTuning
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioEffectsBottomSheetTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val original = MeloraSettings.soundTuning.value

    @Before fun reset() {
        MeloraSettings.updateSoundTuning(SoundTuning())
    }

    @After fun restore() {
        MeloraSettings.updateSoundTuning(original)
    }

    private fun option(label: Int) = compose.onNode(hasText(context.getString(label)) and hasClickAction())

    @Test fun editingPresetImmediatelyUsesManualCurveAndRemembersItAfterSwitching() {
        val originalTone = SoundTuning(tone = "vocal", concert = true)
        MeloraSettings.updateSoundTuning(originalTone)
        compose.setContent { AudioEffectsBottomSheet(playing = true, onDismiss = {}) }

        val slider = compose.onNodeWithTag("eq-graphic-band-0")
        compose.awaitStable(slider.performScrollTo())
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(2f)) }
        val expected = originalTone.curve.gains.toMutableList().apply { this[0] = 2f }
        compose.runOnIdle {
            val tuning = MeloraSettings.soundTuning.value
            assertEquals(SoundTuning.MANUAL, tuning.tone)
            assertEquals(expected, tuning.curve.gains)
            assertTrue(tuning.concert)
        }

        option(R.string.dsp_tone_pop).performScrollTo().performClick().assertIsSelected()
        option(R.string.dsp_eq).performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals(expected, MeloraSettings.soundTuning.value.curve.gains)
        }

        resetManualCurve()
    }

    private fun resetManualCurve() {
        val reset = option(R.string.dsp_reset)
        compose.awaitStable(reset.performScrollTo())
        reset.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(GraphicEq(), MeloraSettings.soundTuning.value.curve) }
        compose.awaitStable(reset)
        reset.assertIsNotEnabled()
    }

    @Test fun draggingChangesOnlyTheTouchedBandBeforeRelease() {
        compose.setContent { AudioEffectsBottomSheet(playing = true, onDismiss = {}) }
        val slider = compose.onNodeWithTag("eq-graphic-band-0")
        compose.awaitStable(slider.performScrollTo())
        slider.performTouchInput {
            down(center)
            moveTo(percentOffset(0.5f, 0.35f), 50)
            moveTo(percentOffset(0.5f, 0.20f), 50)
        }
        try {
            compose.runOnIdle {
                val tuning = MeloraSettings.soundTuning.value
                assertEquals(SoundTuning.MANUAL, tuning.tone)
                assertTrue(tuning.curve.gains.first() > 0f)
                assertTrue(tuning.curve.gains.drop(1).all { it == 0f })
            }
        } finally {
            slider.performTouchInput { up() }
        }
        option(R.string.dsp_eq).assertIsSelected()
    }

    @Test fun explicitlyTurningOffRestoresOriginalAndDisablesHall() {
        compose.setContent {
            CompositionLocalProvider(LocalPlayerColors provides DarkPlayerColors) {
                AudioEffectsBottomSheet(playing = false, onDismiss = {})
            }
        }
        option(R.string.dsp_tone_vocal).performScrollTo().performClick()
        val hall = compose.onNode(hasContentDescription(context.getString(R.string.dsp_hall)))
        hall.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        option(R.string.dsp_tone_vocal).assertIsSelected()
        hall.assertIsOn()
        option(R.string.dsp_tone_off).performScrollTo().performClick().assertIsSelected()
        option(R.string.dsp_tone_vocal).assertIsNotSelected()
        hall.assertIsOff()
        compose.runOnIdle { assertEquals(SoundTuning(), MeloraSettings.soundTuning.value) }
    }

    @Test
    fun wideDialogFitsAllPresetsInTwoRowsAndKeepsTheirClickActions() {
        compose.setContent {
            val density = LocalDensity.current
            // 在真机测试窗口内提供约 600dp 内容宽度，不依赖测试设备的旋转策略。
            CompositionLocalProvider(
                LocalDensity provides Density(density.density * 0.5f, fontScale = 1f),
                LocalPlayerColors provides DarkPlayerColors,
            ) {
                AudioEffectsBottomSheet(
                    playing = false,
                    onDismiss = {},
                )
            }
        }
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_tone_title)))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val cards = (listOf(AudioEffects.preset(AudioEffects.OFF)) + AudioEffects.tones).map { preset ->
                compose.onNode(hasText(context.getString(preset.label)) and hasClickAction()).assertIsDisplayed()
            }
            val bounds = compose.boundsInSameFrame(*cards.toTypedArray())
            val firstRow = bounds.take(4)
            val secondRow = bounds.drop(4)
            assertTrue(firstRow.first().bottom < secondRow.first().top)
            firstRow.zip(secondRow).forEach { (first, second) ->
                assertEquals(firstRow.first().top, first.top, 1f)
                assertEquals(secondRow.first().top, second.top, 1f)
                assertEquals(first.left, second.left, 1f)
                assertEquals(first.width, second.width, 1f)
            }
            firstRow.zipWithNext().forEach { (left, right) -> assertTrue(left.right < right.left) }

            cards.last().assertIsNotSelected().performClick().assertIsSelected()
            cards.first().performClick().assertIsSelected()
            cards.last().assertIsNotSelected()
        }
    }

    @Test
    fun shortEInkDialogReachesAllControlsAtLargeFontScale() {
        val originalInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        try {
            MeloraSettings.eInkMode.value = true
            compose.setContent {
                MeloraTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(density.density, fontScale = 1.8f),
                        LocalPlayerColors provides LightPlayerColors,
                    ) {
                        AudioEffectsBottomSheet(playing = false, onDismiss = {})
                    }
                }
            }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_tone_title)))
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                option(R.string.dsp_tone_speech).performScrollTo().assertIsDisplayed().performClick()
                option(R.string.dsp_eq).performScrollTo().assertIsDisplayed().assertIsEnabled()
                val lastBand = compose.onNodeWithTag("eq-graphic-band-9")
                lastBand.performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(3f)) }
                compose.runOnIdle {
                    assertEquals(SoundTuning.MANUAL, MeloraSettings.soundTuning.value.tone)
                    assertEquals(3f, MeloraSettings.soundTuning.value.curve.gains.last())
                }
                resetManualCurve()
                val off = option(R.string.dsp_tone_off)
                compose.awaitStable(off.performScrollTo())
                off.performClick().assertIsSelected()
            }
        } finally {
            MeloraSettings.eInkMode.value = originalInk
            MeloraAppearance.mode = originalAppearance
        }
    }

    @Test
    fun selectedPresetShowsActualApplicationStatus() {
        val prior = AudioEffects.state.value
        try {
            MeloraSettings.updateSoundTuning(SoundTuning(tone = "speech"))
            AudioEffects.report(AudioEffects.State("pop", AudioEffects.Phase.Failed, "旧预设启用失败"))
            compose.setContent {
                CompositionLocalProvider(LocalPlayerColors provides DarkPlayerColors) {
                    AudioEffectsBottomSheet(playing = false, onDismiss = {})
                }
            }
            compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_tone_title)))
            compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_waiting)))
            compose.onNodeWithText("旧预设启用失败").assertDoesNotExist()

            // 播放引擎通过 StateFlow 发布状态，等抽屉收到并显示这一阶段再发送下一条。
            compose.runOnIdle { AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Applying)) }
            compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_applying)))

            compose.runOnIdle {
                AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Failed, "不支持的PCM格式"))
            }
            compose.awaitStable(compose.onNodeWithText("不支持的PCM格式"))

            compose.runOnIdle {
                AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Applied, "当前格式使用兼容模式"))
            }
            val detail = context.getString(R.string.dsp_applied_detail, "当前格式使用兼容模式")
            compose.awaitStable(compose.onNodeWithText(detail))
            compose.runOnIdle { AudioEffects.report(AudioEffects.State("speech", AudioEffects.Phase.Applied)) }
            compose.waitUntil(5_000) { compose.onAllNodesWithText(detail).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(context.getString(R.string.dsp_ready)).assertDoesNotExist()
            compose.onNode(hasText(context.getString(R.string.dsp_tone_speech)) and hasClickAction()).assertIsSelected()
        } finally {
            AudioEffects.report(prior)
        }
    }
}
