package com.leyu.melora.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import com.leyu.melora.playback.OutputSignal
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
    private val source = AudioSpecification("audio/flac", 96_000, -1, bitDepth = 24)
    private val output = OutputSignal(
        mode = AudioOutputMode.BitPerfect,
        decoded = "24 bit · 96000 Hz · 2 ch",
        processing = "DSP bypass fixture",
        output = "32 bit · 96000 Hz · 2 ch",
        device = "USB DAC · Desktop Audio Interface With Extended Device Name",
        status = "USB fallback fixture",
        detail = "Android has reported the output route.",
        trackUid = current,
    )

    @Test
    fun ignoresAPreviousTrackAndUpdatesWithCurrentOutput() {
        val signals = MutableStateFlow<OutputSignal?>(output.copy(trackUid = "previous-window"))
        compose.setContent {
            PlayerAppearanceProvider(dark = true) {
                AudioSignalDialog(current, source, onDismiss = {}, signals = signals)
            }
        }
        val pending = context.getString(R.string.audio_signal_pending)
        compose.onNodeWithText(pending).assertIsDisplayed()
        compose.onNodeWithText("24-bit · 96 kHz · FLAC").assertIsDisplayed()
        compose.onNodeWithText(output.status).assertDoesNotExist()
        compose.onNodeWithText(output.decoded).assertDoesNotExist()

        compose.runOnIdle { signals.value = output }
        compose.onNodeWithText(output.status).assertIsDisplayed()
        compose.onNodeWithText(output.decoded).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(output.output).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(pending).assertDoesNotExist()
    }

    @Test
    fun shortWindowKeepsLongRouteAndCloseReachableWithLargeText() {
        val shown = mutableStateOf(true)
        val signals = MutableStateFlow<OutputSignal?>(output)
        compose.setContent {
            MeloraTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                    PlayerAppearanceProvider(dark = false, eInk = true) {
                        if (shown.value) AudioSignalDialog(current, source, onDismiss = { shown.value = false }, signals = signals)
                    }
                }
            }
        }
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            val title = context.getString(R.string.audio_signal_title)
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(output.processing).performScrollTo().assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(output.device).performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            assertTrue(layouts.single().lineCount > 1)
            assertFalse(layouts.single().hasVisualOverflow)
            compose.onNodeWithText(output.detail).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.audio_signal_close)).performScrollTo()
                .assertIsDisplayed().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
        }
    }
}
