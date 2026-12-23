package com.leyu.melora.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.withDialogViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimerSettingsBottomSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun shortDialogKeepsLargeSpeedValueAndBothSwitchRowsReachable() {
        val directOutput = mutableStateOf(false)
        val message = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.audio_output_speed_paused)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 1.8f),
                LocalPlayerColors provides LightPlayerColors,
            ) {
                TimerSettingsBottomSheet(
                    speedRow = { PlaybackSpeedRow(1.5f, directOutput = directOutput.value) { false } },
                    onDismiss = {},
                )
            }
        }
        compose.awaitStable(compose.onNodeWithText("睡眠与播放设置"))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            compose.onNodeWithText("播放倍速").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("1.5×").performScrollTo().assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertHasClickAction()
            for (label in listOf("降低 0.1 倍速", "提高 0.1 倍速")) {
                compose.onNodeWithContentDescription(label).assertIsDisplayed().assertHasClickAction()
            }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("1.5×", useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            assertEquals(1, layout.lineCount)
            assertFalse(layout.isLineEllipsized(0))
            assertFalse(layout.didOverflowHeight)
            assertEquals("1.5×".length, layout.getLineEnd(0, visibleEnd = true))
            assertTrue(layout.getLineRight(0) <= layout.size.width + 1f)

            val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
            compose.onAllNodes(switchRole).assertCountEquals(2)
            compose.runOnIdle { directOutput.value = true }
            compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("1×").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            for (label in listOf("降低 0.1 倍速", "提高 0.1 倍速")) {
                compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsNotEnabled()
            }
            for (label in listOf("睡眠定时", "播完当前歌曲后再停止")) {
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
                    .assert(switchRole).assertIsEnabled().assertHasClickAction()
            }
            compose.runOnIdle { directOutput.value = false }
            compose.onNodeWithText("1.5×").performScrollTo().assertIsDisplayed().assertIsEnabled()
        }
    }
}
