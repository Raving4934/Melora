package com.leyu.melora.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioSignalDialogTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val current = "signal-fixture"
    private val source = AudioSpecification("audio/flac", 96_000, 1_056_000, bitDepth = 24)
    private val output = OutputSignal(
        mode = AudioOutputMode.BitPerfect,
        decoded = "24 bit · 96 kHz · Stereo",
        processing = "DSP bypass fixture",
        output = "32 bit · 96 kHz · Stereo",
        device = "USB DAC · Desktop Audio Interface With Extended Device Name",
        status = "USB fallback fixture",
        detail = "Android has reported the output route.",
        trackUid = current,
        notice = "Fallback to system output fixture",
    )

    @Test
    fun ignoresAPreviousTrackAndUpdatesWithCurrentOutput() {
        val signals = MutableStateFlow<OutputSignal?>(output.copy(trackUid = "previous-window"))
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                AudioSignalDialog(current, source, onDismiss = {}, signals = signals, sourceName = "Local file")
            }
        }
        val pending = context.getString(R.string.audio_signal_pending)
        val status = compose.onNodeWithText(pending)
        compose.awaitStable(status)
        status.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("FLAC · 24 bit · 96 kHz").assertIsDisplayed()
        compose.onNodeWithText("Local file · 1,056 kbps").assertIsDisplayed()
        compose.onNodeWithText(output.status).assertDoesNotExist()
        compose.onNodeWithText(output.decoded).assertDoesNotExist()

        compose.runOnIdle { signals.value = output }
        compose.awaitStable(compose.onNodeWithText(output.status))
        val mode = context.getString(R.string.audio_signal_mode_value, context.getString(output.mode.title))
        compose.onNodeWithText(mode).assertIsDisplayed()
        compose.onNodeWithText(output.output).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(output.decoded).assertDoesNotExist()
        compose.onNodeWithText(output.detail).assertDoesNotExist()
        compose.awaitStable(compose.onNodeWithText(output.notice).performScrollTo())
        compose.onNodeWithText(context.getString(R.string.audio_signal_details)).performScrollTo().performClick()
        compose.awaitStable(compose.onNodeWithText(output.decoded).performScrollTo())
        compose.onNodeWithText(pending).assertDoesNotExist()
    }

    @Test
    fun shortWindowKeepsLongRouteAndHandleDismissalReachableWithLargeText() {
        val shown = mutableStateOf(true)
        val signals = MutableStateFlow<OutputSignal?>(output)
        val originalInk = MeloraSettings.eInkMode.value
        val originalAppearance = MeloraAppearance.mode
        try {
            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.setContent {
                MeloraTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                        PlayerAppearanceProvider(dark = false) {
                            if (shown.value) AudioSignalDialog(
                                current, source, onDismiss = { shown.value = false }, signals = signals,
                            )
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            val title = compose.onNodeWithText(context.getString(R.string.audio_signal_title))
            compose.awaitStable(title)
            compose.withDialogViewport(widthDp = 300, heightDp = 220) {
                title.performScrollTo().assertIsDisplayed()
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                val handle = compose.onNodeWithContentDescription(context.getString(R.string.bottom_sheet_drag_handle))
                handle.assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
                compose.onNodeWithText(output.processing).performScrollTo().assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(output.device).performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                assertTrue(layouts.single().lineCount > 1)
                assertFalse(layouts.single().hasVisualOverflow)
                val details = compose.onNodeWithText(context.getString(R.string.audio_signal_details))
                compose.awaitStable(details.performScrollTo())
                details.assertHasClickAction().performClick()
                compose.awaitStable(compose.onNodeWithText(output.detail).performScrollTo())
                handle.assertIsDisplayed().performSemanticsAction(SemanticsActions.Dismiss)
                compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            }
        } finally {
            compose.runOnIdle {
                shown.value = false
                MeloraSettings.eInkMode.value = originalInk
                MeloraAppearance.mode = originalAppearance
            }
        }
    }
}
