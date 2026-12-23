package com.leyu.melora.ui.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EqEditorInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val picker = TxtPicker()
    private val dialog = hasAnyAncestor(isDialog())
    private var result: ParametricEq? = null
    private var audition: ParametricEq? = null

    private fun show(profile: ParametricEq) {
        val visible = mutableStateOf(true)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides picker,
                LocalDensity provides Density(density.density, 1.8f),
            ) {
                MeloraTheme {
                    if (visible.value) ParametricEqEditor(profile, { visible.value = false },
                        listen = { eq, _ -> audition = eq }) {
                        result = it
                        visible.value = false
                    }
                }
            }
        }
        compose.awaitStable(compose.onNode(isDialog()))
    }

    private fun action(id: Int) = compose.onNode(dialog and hasClickAction() and hasText(context.getString(id)))

    private fun press(id: Int) {
        val button = action(id)
        compose.awaitStable(button.performScrollTo())
        button.performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test
    fun txtPickerCancellationAndFailedReadsLeaveTheDraftAndSavingAppliesTheFile() {
        val text = "Preamp: -4 dB\nFilter 1: ON PK Fc 800 Hz Gain 2 dB Q 1"
        val document = File.createTempFile("AutoEq", ".txt", context.cacheDir)
        try {
            show(ParametricEq())
            press(R.string.dsp_parametric)
            press(R.string.dsp_eq_import)
            compose.awaitStable(compose.onNode(isDialog()))
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                val input = compose.onNode(dialog and hasSetTextAction())
                input.performScrollTo().performTextReplacement("Preamp: -8 dB")
                // 独立测试视口仅 220dp，真机输入法可能比整个视口更高。
                Espresso.closeSoftKeyboard()
                compose.awaitStable(input.performScrollTo())
                press(R.string.dsp_eq_choose_file)
                compose.runOnIdle {
                    val intent = checkNotNull(picker.intent)
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                    assertTrue(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES).orEmpty().contains("text/plain") ||
                        intent.type == "text/plain")
                    picker.finish(null)
                }
                compose.onNode(dialog and hasSetTextAction() and hasText("Preamp: -8 dB"))
                    .performScrollTo().assertIsDisplayed()

                document.writeText("#" + "字".repeat(ParametricEq.MAX_AUTO_EQ_TEXT))
                press(R.string.dsp_eq_choose_file)
                compose.runOnIdle { picker.finish(Uri.fromFile(document)) }
                val error = dialog and hasText(context.getString(R.string.dsp_eq_import_file_error))
                compose.waitUntil(5_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(error).performScrollTo().assertIsDisplayed()
                compose.onNode(dialog and hasSetTextAction() and hasText("Preamp: -8 dB"))
                    .performScrollTo().assertIsDisplayed()

                document.writeText(text)
                press(R.string.dsp_eq_choose_file)
                compose.runOnIdle { picker.finish(Uri.fromFile(document)) }
                val loaded = dialog and hasSetTextAction() and hasText(text)
                compose.waitUntil(5_000) { compose.onAllNodes(loaded).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(loaded).performScrollTo().assertIsDisplayed()
                press(R.string.dsp_import)
            }
            compose.runOnIdle { assertNull(result) }
            press(R.string.dsp_save)
            compose.runOnIdle { assertEquals(ParametricEq.parseAutoEq(text), result) }
        } finally {
            document.delete()
        }
    }

    @Test
    fun responseTracksTheDraftAndBandEditInShortDialogsWithLargeText() {
        fun response(minDb: Double, maxDb: Double) {
            val rate = MeloraSettings.pcmSampleRate.value.takeIf { it > 0 } ?: 48_000
            val description = context.getString(R.string.dsp_eq_response_summary, minDb, maxDb,
                (rate / 1000f).toString().removeSuffix(".0"))
            compose.awaitStable(compose.onNode(dialog and hasContentDescription(description)).performScrollTo())
        }
        show(ParametricEq(enabled = true, preampDb = -4f))
        press(R.string.dsp_parametric)
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            response(-4.0, -4.0)
            val preamp = compose.onNode(dialog and hasSetTextAction())
            preamp.performScrollTo().performTextReplacement("99")
            preamp.performImeAction()
            compose.awaitStable(preamp)
            action(R.string.dsp_save).performScrollTo().assertIsNotEnabled()
            action(R.string.dsp_graphic).performScrollTo().assertIsNotEnabled()
            action(R.string.dsp_parametric).assertIsSelected()
            val invalid = context.getString(R.string.dsp_eq_response_invalid)
            compose.onNode(dialog and hasContentDescription(invalid)).performScrollTo().assertIsDisplayed()
            preamp.performScrollTo().performTextReplacement("-2")
            preamp.performImeAction()
            compose.awaitStable(preamp)
            response(-2.0, -2.0)
            val switch = compose.onNode(dialog and hasClickAction() and
                hasContentDescription(context.getString(R.string.dsp_eq_enabled)))
            switch.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            response(0.0, 0.0)
            switch.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            press(R.string.dsp_eq_add_band)
        }
        compose.awaitStable(compose.onNode(isDialog()))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val fields = compose.onAllNodes(dialog and hasSetTextAction())
            fields[1].performScrollTo().performTextReplacement("6")
            fields[1].performImeAction()
            compose.awaitStable(fields[1])
            response(-2.0, 4.0)
            compose.runOnIdle {
                assertEquals(6f, audition?.bands?.single()?.gainDb)
                assertNull(result)
            }
            press(R.string.dsp_done)
        }
        response(-2.0, 4.0)
        press(R.string.dsp_save)
        compose.runOnIdle { assertEquals(6f, result?.bands?.single()?.gainDb) }
    }

    @Test fun preampAloneCanBeAuditionedAndExplicitlyBypassed() {
        show(ParametricEq())
        press(R.string.dsp_parametric)
        press(R.string.dsp_eq_add_band)
        compose.runOnIdle { assertEquals(ParametricEq(), audition) }
        press(R.string.dsp_cancel)
        val input = compose.onNode(dialog and hasSetTextAction())
        compose.awaitStable(input.performScrollTo())
        input.performTextReplacement("-3")
        input.performImeAction()
        compose.waitUntil(5_000) { audition == ParametricEq(true, -3f) }
        compose.onNode(dialog and hasContentDescription(context.getString(R.string.dsp_eq_enabled)))
            .performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(ParametricEq(false, -3f), audition) }
        press(R.string.dsp_save)
        assertEquals(ParametricEq(false, -3f), result)
    }

    @Test fun graphicChangesTheOriginalBandAndSurvivesSwitchingEditorModes() {
        val original = ParametricEq(true, -2f, listOf(
            ParametricEq.Band(frequencyHz = 8000f, gainDb = 2.125f),
            ParametricEq.Band(ParametricEq.Type.LowShelf, 120f, -1f, 1.25f),
        ))
        show(original)
        val slider = compose.onNodeWithTag("eq-graphic-band-1")
        compose.awaitStable(slider.performScrollTo())
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1.1f)) }
        action(R.string.dsp_graphic).assertIsSelected()
        action(R.string.dsp_parametric).assertIsNotSelected()
        press(R.string.dsp_parametric)
        action(R.string.dsp_parametric).assertIsSelected()
        action(R.string.dsp_graphic).assertIsNotSelected()
        press(R.string.dsp_graphic)
        action(R.string.dsp_graphic).assertIsSelected()
        press(R.string.dsp_save)
        compose.runOnIdle {
            assertEquals(original.copy(bands = listOf(original.bands[0], original.bands[1].copy(gainDb = 1.1f))), result)
        }
    }

    @Test fun preciseGainPreviewsBeforeConfirmationAndDoubleTapClearsOnlyThatBand() {
        val original = com.leyu.melora.playback.AudioEffects.preset("pop").equalizer
        show(original)
        val button = compose.onNodeWithTag("eq-graphic-gain-1")
        compose.awaitStable(button.performScrollTo())
        button.performSemanticsAction(SemanticsActions.OnClick)
        val input = compose.onNode(dialog and hasSetTextAction())
        compose.awaitStable(input.performScrollTo())
        input.performTextReplacement("3.125")
        input.performImeAction()
        compose.waitUntil(5_000) { audition?.bands?.get(1)?.gainDb == 3.125f }
        press(R.string.graphic_eq_apply_gain)
        compose.awaitStable(button.performScrollTo())
        button.performTouchInput { click(); advanceEventTime(85); click() }
        compose.waitUntil(5_000) { audition?.bands?.get(1)?.gainDb == 0f }
        press(R.string.dsp_save)
        assertEquals(original.copy(bands = original.bands.mapIndexed { index, band ->
            if (index == 1) band.copy(gainDb = 0f) else band
        }), result)
    }

    private inner class TxtPicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        private var requestCode: Int? = null
        var intent: Intent? = null
            private set

        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
        ) {
            this.requestCode = requestCode
            intent = contract.createIntent(context, input)
        }

        fun finish(uri: Uri?) {
            val code = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            check(dispatchResult(checkNotNull(requestCode), code, Intent().setData(uri)))
            requestCode = null
        }
    }
}
