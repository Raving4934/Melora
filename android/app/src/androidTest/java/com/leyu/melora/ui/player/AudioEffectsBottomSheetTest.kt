package com.leyu.melora.ui.player

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.GraphicEq
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.PlaybackSignalKey
import com.leyu.melora.playback.PlaybackSlotKey
import com.leyu.melora.playback.SoundTuning
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.util.Locale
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

    private fun openEditor() {
        option(R.string.dsp_equalizer).performScrollTo().performClick()
        compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_eq)))
        option(R.string.dsp_tone_pop).assertDoesNotExist()
    }

    private fun backToPresets() {
        compose.onNode(hasContentDescription(context.getString(R.string.dsp_back))).performScrollTo().performClick()
        compose.awaitStable(option(R.string.dsp_equalizer))
    }

    @Test fun editingPresetImmediatelyUsesManualCurveAndRemembersItAfterSwitching() {
        val originalTone = SoundTuning(tone = "vocal", concert = true)
        MeloraSettings.updateSoundTuning(originalTone)
        compose.setContent { AudioEffectsBottomSheet(onDismiss = {}) }

        openEditor()
        val slider = compose.onNodeWithTag("eq-graphic-band-0")
        compose.awaitStable(slider.performScrollTo())
        compose.runOnIdle { assertEquals(originalTone, MeloraSettings.soundTuning.value) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(2f)) }
        val expected = originalTone.curve.gains.toMutableList().apply { this[0] = 2f }
        compose.runOnIdle {
            val tuning = MeloraSettings.soundTuning.value
            assertEquals(SoundTuning.MANUAL, tuning.tone)
            assertEquals(expected, tuning.curve.gains)
            assertTrue(tuning.concert)
        }

        backToPresets()
        option(R.string.dsp_equalizer).assertIsSelected()
        option(R.string.dsp_tone_pop).performScrollTo().performClick().assertIsSelected()
        option(R.string.dsp_equalizer).assertIsNotSelected()
        openEditor()
        option(R.string.dsp_restore).performClick()
        compose.runOnIdle {
            assertEquals(expected, MeloraSettings.soundTuning.value.curve.gains)
        }

        resetManualCurve(originalTone)
        backToPresets()
        option(R.string.dsp_tone_vocal).assertIsSelected()
        option(R.string.dsp_equalizer).assertIsNotSelected()
    }

    private fun resetManualCurve(expected: SoundTuning) {
        val reset = option(R.string.dsp_reset)
        compose.awaitStable(reset.performScrollTo())
        reset.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(expected, MeloraSettings.soundTuning.value) }
        reset.assertDoesNotExist()
        option(R.string.dsp_restore).assertDoesNotExist()
    }

    @Test fun draggingChangesOnlyTheTouchedBandBeforeRelease() {
        compose.setContent { AudioEffectsBottomSheet(onDismiss = {}) }
        openEditor()
        compose.onNodeWithText("平直").assertDoesNotExist()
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
        Espresso.pressBack()
        compose.awaitStable(option(R.string.dsp_equalizer))
        option(R.string.dsp_equalizer).assertIsSelected()
    }

    @Test fun tapsDoNotChangeGainAndCancellationEndsTheDrag() {
        val initial = SoundTuning(tone = "pop")
        MeloraSettings.updateSoundTuning(initial)
        compose.setContent { AudioEffectsBottomSheet(onDismiss = {}) }
        openEditor()
        val slider = compose.onNodeWithTag("eq-graphic-band-0")
        compose.awaitStable(slider.performScrollTo())
        slider.performTouchInput { click(percentOffset(.5f, .9f)) }
        compose.runOnIdle { assertEquals(initial, MeloraSettings.soundTuning.value) }
        slider.performTouchInput {
            down(center)
            moveTo(percentOffset(.5f, .25f), 60)
            cancel()
        }
        option(R.string.dsp_reset).assertIsEnabled()
        val second = compose.onNodeWithTag("eq-graphic-band-1")
        second.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(6f)) }
        slider.performTouchInput { doubleClick() }
        compose.runOnIdle { assertEquals(initial.withGain(1, 6f), MeloraSettings.soundTuning.value) }
        val reset = second.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        compose.runOnIdle { assertTrue(reset.action()) }
        compose.runOnIdle { assertEquals(initial, MeloraSettings.soundTuning.value) }
    }

    @Test fun keyboardAndAccessibilityUseRealDecibelsInTheActivePage() {
        compose.setContent { AudioEffectsBottomSheet(onDismiss = {}) }
        val entry = option(R.string.dsp_equalizer)
        compose.awaitStable(entry)
        entry.performSemanticsAction(SemanticsActions.RequestFocus)
        entry.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        val band = compose.onNodeWithTag("eq-graphic-band-2")
        compose.awaitStable(band)
        band.performSemanticsAction(SemanticsActions.RequestFocus)
        band.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.runOnIdle { assertEquals(.1f, MeloraSettings.soundTuning.value.curve.gains[2]) }
        band.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(-18.7f)) }
        compose.runOnIdle { assertEquals(-18.7f, MeloraSettings.soundTuning.value.curve.gains[2]) }
        val reset = band.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals(context.getString(R.string.graphic_eq_reset_gain), reset.label)
        compose.runOnIdle { assertTrue(reset.action()) }
        compose.runOnIdle { assertEquals(GraphicEq(), MeloraSettings.soundTuning.value.curve) }
    }

    @Test fun standardPhoneWidthsKeepTenBandsOnOneBaselineAtExtremeGains() {
        // 固定真实 Dialog 在窄屏内，通过内容密度改变可用宽度，避免目标宽度超过宿主窗口。
        val dialogWidth = 300
        val contentWidth = mutableIntStateOf(320)
        compose.setContent {
            val density = LocalDensity.current.density * dialogWidth / contentWidth.intValue
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1f)) {
                AudioEffectsBottomSheet(onDismiss = {}, colors = DarkPlayerColors)
            }
        }
        compose.awaitStable(option(R.string.dsp_equalizer))
        val sliders = GraphicEq.frequencies.indices.map { compose.onNodeWithTag("eq-graphic-band-$it") }.toTypedArray()
        compose.withDialogViewport(widthDp = dialogWidth, heightDp = 460) {
            for (width in listOf(320, 360, 393)) {
                compose.runOnIdle { contentWidth.intValue = width }
                openEditor()
                compose.awaitStable(sliders.first())
                sliders.forEach { it.assertIsDisplayed() }
                val before = compose.boundsInSameFrame(*sliders)
                before.zipWithNext().forEach { (left, right) ->
                    assertTrue("${width}dp 下滑杆应从左到右顺序排列", left.right <= right.left + 1f)
                    assertEquals("${width}dp 下滑杆应共用零增益基准线", left.center.y, right.center.y, 1f)
                }

                sliders[0].performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(29.9f)) }
                sliders[1].performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(-29.9f)) }
                compose.runOnIdle {
                    assertEquals(listOf(29.9f, -29.9f), MeloraSettings.soundTuning.value.curve.gains.take(2))
                }
                assertEquals("${width}dp 下增益标签变化不能移动滑杆", before, compose.boundsInSameFrame(*sliders))
                backToPresets()
                compose.runOnIdle { MeloraSettings.updateSoundTuning(SoundTuning()) }
            }
        }
    }

    @Test fun englishLargeTextKeepsBandsStillWhenHeaderActionChanges() {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val english = context.createConfigurationContext(config).resources
        val saved = AudioEffects.preset("pop").equalizer
        MeloraSettings.updateSoundTuning(SoundTuning(tone = "rock", manual = saved))
        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides english,
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.8f),
            ) {
                AudioEffectsBottomSheet(onDismiss = {})
            }
        }
        val entry = compose.onNodeWithText(english.getString(R.string.dsp_equalizer))
        compose.awaitStable(entry)
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            entry.performScrollTo().performClick()
            val restore = compose.onNodeWithText(english.getString(R.string.dsp_restore))
            compose.awaitStable(restore)
            val slider = compose.onNodeWithTag("eq-graphic-band-0")
            val initial = compose.boundsInSameFrame(slider).single()
            restore.performClick()
            compose.runOnIdle { assertEquals(saved, MeloraSettings.soundTuning.value.curve) }
            assertEquals(initial, compose.boundsInSameFrame(slider).single())
            compose.onNodeWithText(english.getString(R.string.dsp_reset)).performClick()
            compose.onNodeWithText("Flat").assertDoesNotExist()
            compose.runOnIdle { assertEquals(SoundTuning(), MeloraSettings.soundTuning.value) }
            assertEquals(initial, compose.boundsInSameFrame(slider).single())
        }
    }

    @Test fun explicitlyTurningOffRestoresOriginalAndDisablesHall() {
        compose.setContent {
            CompositionLocalProvider(LocalPlayerColors provides DarkPlayerColors) {
                AudioEffectsBottomSheet(onDismiss = {})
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
                AudioEffectsBottomSheet(onDismiss = {})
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
                        AudioEffectsBottomSheet(onDismiss = {})
                    }
                }
            }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            compose.awaitStable(compose.onNodeWithText(context.getString(R.string.dsp_tone_title)))
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                option(R.string.dsp_tone_speech).performScrollTo().assertIsDisplayed().performClick()
                openEditor()
                compose.onNodeWithTag("eq-graphic-band-0").performScrollTo().assertIsDisplayed()
                val lastBand = compose.onNodeWithTag("eq-graphic-band-9")
                lastBand.assertIsNotDisplayed()
                val visibleBand = lastBand.performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                compose.runOnIdle {
                    assertEquals("滚动后应完整显示最末滑杆", visibleBand.size.height.toFloat(), visibleBand.boundsInRoot.height, 1f)
                }
                lastBand.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(3f)) }
                compose.runOnIdle {
                    assertEquals(SoundTuning.MANUAL, MeloraSettings.soundTuning.value.tone)
                    assertEquals(3f, MeloraSettings.soundTuning.value.curve.gains.last())
                }
                resetManualCurve(SoundTuning("speech"))
                backToPresets()
                val off = option(R.string.dsp_tone_off)
                compose.awaitStable(off.performScrollTo())
                off.performClick().assertIsSelected()
            }
        } finally {
            MeloraSettings.eInkMode.value = originalInk
            MeloraAppearance.mode = originalAppearance
        }
    }

    @Test fun onlyCurrentFailuresShowWithoutMovingTheControls() {
        val prior = AudioEffects.state.value
        val tone = SoundTuning(tone = "speech")
        val failed = AudioEffects.State(tone.preset, AudioEffects.Phase.Failed, "不支持的PCM格式")
        try {
            MeloraSettings.updateSoundTuning(tone)
            AudioEffects.report(failed.copy(preset = tone.preset.copy(concert = true)))
            compose.setContent { AudioEffectsBottomSheet(onDismiss = {}, colors = DarkPlayerColors) }
            val title = compose.onNodeWithText(context.getString(R.string.dsp_tone_title))
            val hall = compose.onNode(hasContentDescription(context.getString(R.string.dsp_hall)))
            val speech = option(R.string.dsp_tone_speech)
            compose.awaitStable(title)
            fun bounds() = compose.boundsInSameFrame(title, speech, hall)
            val initial = bounds()
            val error = compose.onNodeWithText(failed.message!!)
            error.assertDoesNotExist()
            for (phase in listOf(AudioEffects.Phase.Applying, AudioEffects.Phase.Applied, AudioEffects.Phase.Idle)) {
                compose.runOnIdle { AudioEffects.report(failed.copy(phase = phase)) }
                error.assertDoesNotExist()
                assertEquals(initial, bounds())
            }
            compose.runOnIdle { AudioEffects.report(failed) }
            compose.awaitStable(error)
            assertEquals(initial, bounds())
            option(R.string.dsp_tone_pop).performClick().assertIsSelected()
            error.assertDoesNotExist()
            assertEquals(initial, bounds())
        } finally {
            AudioEffects.report(prior)
        }
    }

    @Test fun directOutputNoticeRequiresCurrentPlayingRouteAndClearsOnItsOwn() {
        val prior = AudioOutputSignal.state.value
        val key = PlaybackSignalKey(PlaybackSlotKey("tuning", "window"), "current")
        val output = OutputSignal("", "", "", "", "", key, routed = true, tuningNotice = "direct output")
        try {
            compose.setContent { AudioEffectsBottomSheet(onDismiss = {}, signalKey = key) }
            val off = option(R.string.dsp_tone_off)
            val pop = option(R.string.dsp_tone_pop)
            val hint = compose.onNodeWithText("direct output")
            compose.awaitStable(pop)
            for (stale in listOf(output.copy(routed = false), output.copy(key = key.copy(resource = "old")),
                output.copy(usbExclusive = true))) {
                compose.runOnIdle { AudioOutputSignal.publish(stale) }
                pop.performClick()
                hint.assertDoesNotExist()
                off.performClick()
            }
            compose.runOnIdle { AudioOutputSignal.publish(output) }
            pop.performClick().assertIsSelected()
            compose.awaitStable(hint)
            compose.mainClock.advanceTimeBy(2600)
            compose.waitUntil(5_000) { compose.onAllNodesWithText("direct output").fetchSemanticsNodes().isEmpty() }
            option(R.string.dsp_tone_rock).performClick().assertIsSelected()
            hint.assertDoesNotExist()
        } finally {
            AudioOutputSignal.publish(prior)
        }
    }
}
