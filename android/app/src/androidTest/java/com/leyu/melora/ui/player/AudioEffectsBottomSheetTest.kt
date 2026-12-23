package com.leyu.melora.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.espresso.Espresso
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.EqProfiles
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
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
    private val original = MeloraSettings.eqProfiles.value
    private val mode = MeloraSettings.audioOutputMode.value

    @Before fun reset() {
        MeloraSettings.audioOutputMode.value = AudioOutputMode.Auto
        MeloraSettings.updateEqProfiles(EqProfiles())
    }

    @After fun restore() {
        MeloraSettings.audioOutputMode.value = mode
        MeloraSettings.updateEqProfiles(original)
    }

    @Test fun dragCompareAndDismissNeverOverwriteTheSavedCurve() {
        val saved = EqProfiles(concert = true).toggle("vocal", null)
        MeloraSettings.updateEqProfiles(saved)
        compose.setContent { AudioEffectsBottomSheet(playing = true, onDismiss = {}) }
        val editor = compose.onNode(hasContentDescription(context.getString(R.string.dsp_eq)) and hasClickAction())
        compose.awaitStable(editor.performScrollTo())
        editor.performSemanticsAction(SemanticsActions.OnClick)
        val slider = compose.onNodeWithTag("eq-graphic-band-0")
        compose.awaitStable(slider.performScrollTo())
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(2f)) }
        compose.waitUntil(5_000) { AudioEffects.preview.value?.draft?.bands?.first()?.gainDb == 2f }
        assertEquals(saved, MeloraSettings.eqProfiles.value)
        val compare = compose.onNodeWithTag("eq-compare")
        compose.awaitStable(compare.performScrollTo())
        val idleBounds = compare.fetchSemanticsNode().boundsInRoot
        compare.performTouchInput { down(center) }
        compose.waitUntil(5_000) { AudioEffects.preview.value?.original == true }
        assertEquals(idleBounds, compare.fetchSemanticsNode().boundsInRoot)
        compare.performTouchInput { up() }
        compose.waitUntil(5_000) { AudioEffects.preview.value?.original == false }
        assertEquals(idleBounds, compare.fetchSemanticsNode().boundsInRoot)
        assertTrue(saved.output(null, AudioEffects.preview.value).concert)
        Espresso.pressBack()
        compose.waitUntil(5_000) { AudioEffects.preview.value == null }
        compose.awaitStable(editor)
        assertEquals(saved, MeloraSettings.eqProfiles.value)
    }

    @Test fun quickAdjustmentsOnlyCreateANamedCurveWhenSavedAs() {
        val curve = AudioEffects.tones[1].equalizer
        val saved = EqProfiles().create("Studio", curve).choose("Studio", null)
        MeloraSettings.updateEqProfiles(saved)
        compose.setContent { AudioEffectsBottomSheet(playing = true, onDismiss = {}) }
        fun open() {
            val editor = compose.onNode(hasContentDescription(context.getString(R.string.dsp_eq)) and hasClickAction())
            compose.awaitStable(editor.performScrollTo())
            editor.performSemanticsAction(SemanticsActions.OnClick)
            compose.awaitStable(compose.onNodeWithTag("eq-graphic-band-0").performScrollTo())
            compose.onNodeWithText(context.getString(R.string.dsp_parametric)).assertDoesNotExist()
        }
        fun click(label: Int) {
            val button = compose.onNode(hasText(context.getString(label)) and hasClickAction())
            compose.awaitStable(button.performScrollTo())
            button.performSemanticsAction(SemanticsActions.OnClick)
        }
        open()
        compose.onNodeWithTag("eq-graphic-band-0").performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(-5f))
        }
        click(R.string.eq_apply)
        compose.waitUntil(5_000) { MeloraSettings.eqProfiles.value.hasQuickAdjustment(null) && AudioEffects.preview.value == null }
        val adjusted = MeloraSettings.eqProfiles.value.forDevice(null)
        assertEquals(-5f, adjusted.bands.first().gainDb)
        assertEquals(saved.profiles, MeloraSettings.eqProfiles.value.profiles)
        open()
        click(R.string.eq_save_as)
        compose.onNode(hasSetTextAction()).performTextReplacement("Studio 2")
        click(R.string.eq_duplicate)
        compose.waitUntil(5_000) { MeloraSettings.eqProfiles.value.isProfileActive("Studio 2", null) }
        assertEquals(curve, MeloraSettings.eqProfiles.value.profiles["Studio"])
        assertEquals(adjusted, MeloraSettings.eqProfiles.value.profiles["Studio 2"])
    }

    @Test fun hallDoesNotReplaceToneAndBothSurviveClosingTheEditor() {
        compose.setContent {
            CompositionLocalProvider(LocalPlayerColors provides DarkPlayerColors) {
                AudioEffectsBottomSheet(playing = false, onDismiss = {})
            }
        }
        val vocal = compose.onNode(hasText(context.getString(R.string.dsp_tone_vocal)) and hasClickAction())
        compose.awaitStable(vocal)
        vocal.performClick()
        compose.onNode(hasContentDescription(context.getString(R.string.dsp_hall)))
            .performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        vocal.assertIsSelected()
        compose.onNode(hasContentDescription(context.getString(R.string.dsp_eq)) and hasClickAction())
            .performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_cancel)))
        compose.onNodeWithText(context.getString(R.string.dsp_cancel)).performClick()
        compose.awaitStable(vocal)
        vocal.assertIsSelected()
        assertTrue(MeloraSettings.eqProfiles.value.concert)
        assertEquals(AudioEffects.preset("vocal").equalizer, MeloraSettings.eqProfiles.value.forDevice(null))

        val editor = compose.onNode(hasContentDescription(context.getString(R.string.dsp_eq)) and hasClickAction())
        editor.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        val restore = compose.onNodeWithText(context.getString(R.string.dsp_restore))
        compose.awaitStable(restore.performScrollTo())
        restore.performSemanticsAction(SemanticsActions.OnClick)
        compose.awaitStable(vocal)
        vocal.assertIsNotSelected()
        assertEquals(EqProfiles(concert = true), MeloraSettings.eqProfiles.value)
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
            val cards = AudioEffects.tones.map { preset ->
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

            cards.last().assertIsNotSelected().performClick()
            cards.last().assertIsSelected().performClick()
            cards.last().assertIsNotSelected()
        }
    }

    @Test
    fun shortDialogReachesTheLastPresetAndTogglesItOffAgain() {
        val directOutput = mutableStateOf(false)
        val message = context.getString(R.string.audio_output_effects_paused)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 1.8f),
                LocalPlayerColors provides LightPlayerColors,
            ) {
                AudioEffectsBottomSheet(
                    playing = false,
                    onDismiss = {},
                    directOutput = directOutput.value,
                )
            }
        }
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_tone_title)))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val lastPreset = compose.onNode(hasText(context.getString(R.string.dsp_tone_speech)) and hasClickAction())
            lastPreset.performScrollTo().assertIsDisplayed().assertIsNotSelected().performClick()
            lastPreset.assertIsSelected().performClick()
            lastPreset.assertIsNotSelected()

            lastPreset.performScrollTo().performClick().assertIsSelected()
            compose.runOnIdle { directOutput.value = true }
            compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            lastPreset.performScrollTo().assertIsSelected().assertIsNotEnabled().performTouchInput { click() }
            assertEquals("speech", MeloraSettings.eqProfiles.value.output(null).id)
            val editor = compose.onNode(hasContentDescription(context.getString(R.string.dsp_eq)) and hasClickAction())
            val hall = compose.onNode(hasContentDescription(context.getString(R.string.dsp_hall)))
            editor.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            hall.performScrollTo().assertIsDisplayed().assertIsNotEnabled()

            compose.runOnIdle { directOutput.value = false }
            editor.performScrollTo().assertIsEnabled()
            hall.performScrollTo().assertIsEnabled()
            lastPreset.performScrollTo().assertIsSelected().assertIsEnabled()
        }
    }

    @Test
    fun savedEffectsAreSelectableWithoutReplacingTheirCurve() {
        val directOutput = mutableStateOf(false)
        val name = "夜间听歌"
        val heading = context.getString(R.string.audio_my_effects)
        val savedCurve = AudioEffects.preset("soft").equalizer
        compose.setContent {
            AudioEffectsBottomSheet(playing = true, onDismiss = {}, directOutput = directOutput.value)
        }
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_tone_title)))
        compose.onNodeWithText(heading).assertDoesNotExist()
        compose.runOnIdle {
            MeloraSettings.updateEqProfiles(EqProfiles(profiles = mapOf("" to ParametricEq(), name to savedCurve)))
        }
        val saved = compose.onNode(hasText(name) and hasClickAction())
        val soft = compose.onNode(hasText(context.getString(R.string.dsp_tone_soft)) and hasClickAction())
        val pop = compose.onNode(hasText(context.getString(R.string.dsp_tone_pop)) and hasClickAction())

        saved.performScrollTo().assertIsNotSelected().performClick().assertIsSelected()
        soft.assertIsNotSelected()
        assertEquals(savedCurve, MeloraSettings.eqProfiles.value.forDevice(null))

        pop.performScrollTo().performClick().assertIsSelected()
        saved.assertIsNotSelected()
        assertEquals(savedCurve, MeloraSettings.eqProfiles.value.profiles[name])
        saved.performScrollTo().performClick().assertIsSelected()
        pop.assertIsNotSelected()
        assertEquals(savedCurve, MeloraSettings.eqProfiles.value.forDevice(null))

        compose.runOnIdle { directOutput.value = true }
        saved.performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun selectedPresetShowsActualApplicationStatus() {
        val prior = AudioEffects.state.value
        try {
            MeloraSettings.toggleTone("speech", null)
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
