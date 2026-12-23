package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.onNodeWithContentDescription
import com.leyu.melora.playback.AudioEffects
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.EqDevice
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.ComponentBlurMode
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.EqProfiles
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.playback.ReplayGainMode
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PlaybackDspSettingsInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val mode = mutableStateOf(AudioOutputMode.Auto)
    private val inDialog = hasAnyAncestor(isDialog())
    private fun text(id: Int) = context.getString(id)
    private fun action(id: Int) = compose.onNode(inDialog and hasText(text(id)) and hasClickAction())

    private fun show() {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.8f)) {
                MeloraTheme {
                    val manage = remember { mutableStateOf(false) }
                    if (manage.value) {
                        EqProfilePage { manage.value = false }
                    } else {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaybackOutputSettings(mode.value)
                            PlaybackDspSettings(mode.value) { manage.value = true }
                        }
                    }
                }
            }
        }
    }

    private fun library() {
        val row = compose.onNode(hasText(text(R.string.eq_library)) and hasClickAction())
        compose.awaitStable(row.performScrollTo().assertIsEnabled())
        row.performSemanticsAction(SemanticsActions.OnClick)
        compose.awaitStable(compose.onNodeWithContentDescription(text(R.string.eq_add)))
    }

    private fun editEq() {
        library()
        compose.onNodeWithText("DAC").performClick()
        val button = action(R.string.dsp_parametric)
        compose.awaitStable(button.performScrollTo())
        button.performSemanticsAction(SemanticsActions.OnClick)
        compose.awaitStable(action(R.string.dsp_eq_import).performScrollTo())
    }

    private fun closeTuning() {
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.awaitStable(compose.onNode(hasText(text(R.string.eq_library)) and hasClickAction()))
        assertEquals(null, AudioEffects.preview.value)
    }

    @Test fun profilesCanBeLinkedRenamedAndDeletedInAShortWindow() {
        val original = MeloraSettings.eqProfiles.value
        val device = EqDevice("c".repeat(32), "USB")
        fun click(id: Int) {
            val row = action(id)
            compose.awaitStable(row.performScrollTo())
            row.performSemanticsAction(SemanticsActions.OnClick)
        }
        fun manage(name: String, block: () -> Unit) {
            compose.onNodeWithContentDescription(context.getString(R.string.eq_more, name)).performClick()
            compose.awaitStable(compose.onNode(isDialog()))
            compose.withDialogViewport(widthDp = 300, heightDp = 220) { block() }
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        }
        fun saveAs(label: String, id: Int) {
            val input = compose.onNode(inDialog and hasSetTextAction())
            input.performScrollTo().performTextReplacement(label)
            input.performImeAction()
            click(id)
        }
        try {
            val curve = AudioEffects.tones[1].equalizer
            MeloraSettings.updateEqProfiles(EqProfiles().create("DAC", curve).choose("DAC", null))
            AudioOutputSignal.publish(OutputSignal(AudioOutputMode.Auto, "", "", "", "", "", "",
                eqDevice = device, routed = true))
            show()
            val toggle = compose.onNode(hasContentDescription(text(R.string.eq_bind)) and hasClickAction())
            compose.awaitStable(toggle.performScrollTo())
            toggle.performSemanticsAction(SemanticsActions.OnClick)
            library()
            manage("DAC") {
                click(R.string.eq_copy)
                saveAs("Copy", R.string.eq_copy)
            }
            assertEquals(curve, MeloraSettings.eqProfiles.value.profiles["Copy"])
            assertEquals("DAC", MeloraSettings.eqProfiles.value.nameFor(device.key))
            manage("DAC") {
                click(R.string.eq_rename)
                saveAs("Desk", R.string.eq_rename)
            }
            assertEquals("Desk", MeloraSettings.eqProfiles.value.nameFor(device.key))
            manage("Desk") {
                click(R.string.eq_delete)
                click(R.string.eq_delete)
            }
            assertEquals(EqProfiles().create("Copy", curve), MeloraSettings.eqProfiles.value)
            closeTuning()
        } finally {
            AudioOutputSignal.reset()
            MeloraSettings.updateEqProfiles(original)
        }
    }

    @Test fun creatingAProfileDoesNotReplaceTheCurrentSound() {
        val original = MeloraSettings.eqProfiles.value
        try {
            val playing = EqProfiles().toggle("pop", null)
            MeloraSettings.updateEqProfiles(playing)
            show()
            library()
            compose.onNodeWithContentDescription(text(R.string.eq_add)).performClick()
            action(R.string.eq_new).performScrollTo().performClick()
            action(R.string.dsp_save).performScrollTo().performClick()
            val input = compose.onNode(inDialog and hasSetTextAction())
            input.performScrollTo().performTextReplacement("Desk")
            input.performImeAction()
            action(R.string.dsp_save).performScrollTo().performClick()
            closeTuning()
            assertEquals(playing.create("Desk", AudioEffects.flat.equalizer), MeloraSettings.eqProfiles.value)
        } finally {
            MeloraSettings.updateEqProfiles(original)
        }
    }

    @Test
    fun preampAndSaveRemainReachableInShortWindowsAcrossAppearances() {
        val original = MeloraSettings.eqProfiles.value
        val originalAppearance = MeloraAppearance.mode
        val originalTheme = MeloraSettings.themeMode.value
        val originalEInk = MeloraSettings.eInkMode.value
        val originalBlur = MeloraSettings.componentBlurMode.value
        try {
            var profile = ParametricEq(enabled = true, preampDb = -3f)
            MeloraSettings.updateEqProfiles(EqProfiles().create("DAC", profile).choose("DAC", null))
            show()
            val appearances = listOf(ThemeMode.Light to false, ThemeMode.Dark to false, ThemeMode.Light to true)
            for ((theme, ink) in appearances) {
                compose.runOnIdle {
                    MeloraSettings.updateThemeMode(theme)
                    MeloraSettings.updateEInkMode(ink)
                    MeloraSettings.updateComponentBlurMode(
                        if (theme == ThemeMode.Dark) ComponentBlurMode.All else ComponentBlurMode.Off,
                    )
                }
                compose.waitUntil(5_000) {
                    MeloraAppearance.isEInk == ink && MeloraAppearance.isDark == (theme == ThemeMode.Dark)
                }
                editEq()
                val previous = profile
                profile = previous.copy(preampDb = previous.preampDb - 1f)
                compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                    val field = compose.onNode(inDialog and hasSetTextAction())
                    val save = action(R.string.dsp_save)
                    field.performScrollTo().assertIsDisplayed().performTextReplacement("99")
                    field.performImeAction()
                    compose.awaitStable(field)
                    save.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                    field.performScrollTo().performTextReplacement(profile.preampDb.toString())
                    field.performImeAction()
                    compose.awaitStable(field)
                    compose.runOnIdle { assertEquals(previous, MeloraSettings.eqProfiles.value.forDevice(null)) }
                    action(R.string.dsp_cancel).performScrollTo().assertIsDisplayed()
                    save.performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                }
                closeTuning()
                assertEquals(profile, MeloraSettings.eqProfiles.value.forDevice(null))
            }
        } finally {
            compose.runOnIdle {
                MeloraSettings.updateEqProfiles(original)
                MeloraSettings.updateThemeMode(originalTheme)
                MeloraSettings.updateEInkMode(originalEInk)
                MeloraSettings.updateComponentBlurMode(originalBlur)
            }
            // 主题流异步更新，退出短窗测试后不能让后续组件继承墨水屏配色。
            compose.runOnIdle { MeloraAppearance.mode = originalAppearance }
        }
    }

    @Test
    fun sampleRateAndReplayGainMenusApplyIndependentChoices() {
        val originalRate = MeloraSettings.pcmSampleRate.value
        val originalMode = MeloraSettings.replayGainMode.value
        try {
            MeloraSettings.updatePcmSampleRate(0)
            MeloraSettings.updateReplayGainMode(ReplayGainMode.Off)
            show()

            val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            fun choose(setting: Int, label: String) {
                val row = compose.onNode(hasText(text(setting)) and hasClickAction())
                compose.awaitStable(row.performScrollTo())
                row.performSemanticsAction(SemanticsActions.OnClick)
                val choice = compose.onNode(radio and hasText(label))
                compose.waitUntil(5_000) { compose.onAllNodes(radio).fetchSemanticsNodes().isNotEmpty() }
                if (setting == R.string.dsp_replay_gain) {
                    compose.onNode(radio and hasText(label) and hasText(text(R.string.dsp_gain_album_hint))).assertExists()
                }
                compose.awaitStable(choice.performScrollTo().assertIsEnabled())
                choice.performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(5_000) { compose.onAllNodes(radio).fetchSemanticsNodes().isEmpty() }
                row.performScrollTo().assertIsDisplayed()
            }

            choose(R.string.dsp_sample_rate, context.getString(R.string.dsp_khz, "96"))
            assertEquals(96_000, MeloraSettings.pcmSampleRate.value)
            assertEquals(ReplayGainMode.Off, MeloraSettings.replayGainMode.value)
            choose(R.string.dsp_replay_gain, text(R.string.dsp_replay_gain_album))
            assertEquals(96_000, MeloraSettings.pcmSampleRate.value)
            assertEquals(ReplayGainMode.Album, MeloraSettings.replayGainMode.value)
        } finally {
            MeloraSettings.updatePcmSampleRate(originalRate)
            MeloraSettings.updateReplayGainMode(originalMode)
        }
    }

    @Test
    fun autoEqImportAndFilterEditingStayInDraftUntilSaved() {
        val original = MeloraSettings.eqProfiles.value
        val baseline = ParametricEq()
        try {
            MeloraSettings.updateEqProfiles(EqProfiles().create("DAC", baseline).choose("DAC", null))
            show()
            editEq()
            action(R.string.dsp_eq_import).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            val input = compose.onNode(inDialog and hasSetTextAction())
            compose.awaitStable(input.performScrollTo())
            input.performTextReplacement("Preamp: 99 dB")
            action(R.string.dsp_import).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            compose.onNode(inDialog and hasText(text(R.string.dsp_eq_import_error))).performScrollTo().assertIsDisplayed()
            input.performScrollTo().performTextReplacement("Preamp: -4 dB\nFilter 1: ON PK Fc 500 Hz Gain -1.5 dB Q 1.2")
            action(R.string.dsp_import).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            val band = context.getString(R.string.dsp_eq_band, 1, text(R.string.dsp_eq_peak))
            compose.onNode(inDialog and hasText(band) and hasClickAction()).performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            action(R.string.dsp_eq_high_shelf).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            action(R.string.dsp_done).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(baseline, MeloraSettings.eqProfiles.value.forDevice(null))
            action(R.string.dsp_save).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

            val expected = ParametricEq(true, -4f, listOf(ParametricEq.Band(
                ParametricEq.Type.HighShelf, 500f, -1.5f, 1.2f,
            )))
            assertEquals(expected, MeloraSettings.eqProfiles.value.forDevice(null))
            closeTuning()

            compose.runOnIdle { mode.value = AudioOutputMode.BitPerfect }
            for (setting in listOf(R.string.dsp_sample_rate, R.string.dsp_replay_gain, R.string.eq_library)) {
                compose.onNode(hasText(text(setting))).performScrollTo().assertIsNotEnabled()
            }
            assertEquals(expected, MeloraSettings.eqProfiles.value.forDevice(null))

            compose.runOnIdle { mode.value = AudioOutputMode.Auto }
            editEq()
            action(R.string.dsp_eq_add_band).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            action(R.string.dsp_done).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            action(R.string.dsp_cancel).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            closeTuning()
            assertEquals(expected, MeloraSettings.eqProfiles.value.forDevice(null))
        } finally {
            MeloraSettings.updateEqProfiles(original)
        }
    }
}
