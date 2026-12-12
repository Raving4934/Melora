package com.leyu.melora.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackSpeedRowTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun fastTapsReachBothLimitsAndTheMiddleResetsSpeed() {
        val speed = mutableFloatStateOf(1f)
        val changed = mutableListOf<Float>()
        compose.setContent {
            WithMeloraSheetTheme(darkTheme = false) {
                PlaybackSpeedRow(speed.floatValue) { update ->
                    val next = update(speed.floatValue)
                    val changedSpeed = next != speed.floatValue
                    if (changedSpeed) {
                        speed.floatValue = next
                        changed += next
                    }
                    changedSpeed
                }
            }
        }
        val decrease = compose.onNodeWithContentDescription("降低 0.1 倍速")
        val increase = compose.onNodeWithContentDescription("提高 0.1 倍速")

        decrease.performTouchInput { repeat(6) { click(center) } }
        compose.onNodeWithText("0.5×").assertIsDisplayed()
        decrease.assertIsNotEnabled()
        compose.onNodeWithText("0.5×").performTouchInput { click(center) }
        compose.onNodeWithText("1×").assertIsDisplayed()
        decrease.assertIsEnabled()

        compose.mainClock.autoAdvance = false
        try {
            increase.performTouchInput { repeat(11) { click(center) } }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("2×").assertIsDisplayed()
        increase.assertIsNotEnabled()
        increase.performTouchInput { click(center) }
        compose.onNodeWithText("2×").performTouchInput { click(center) }
        compose.onNodeWithText("1×").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(
                (9 downTo 5).map { it / 10f } + (10..20).map { it / 10f } + 1f,
                changed,
            )
        }
    }

    @Test
    fun holdRepeatsUntilReleaseOrCancelWithoutAnExtraStep() {
        val speed = mutableFloatStateOf(1f)
        compose.setContent {
            WithMeloraSheetTheme(darkTheme = false) {
                PlaybackSpeedRow(speed.floatValue) { update ->
                    val next = update(speed.floatValue)
                    (next != speed.floatValue).also { speed.floatValue = next }
                }
            }
        }
        val increase = compose.onNodeWithContentDescription("提高 0.1 倍速")
        val decrease = compose.onNodeWithContentDescription("降低 0.1 倍速")
        compose.mainClock.autoAdvance = false
        try {
            increase.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(320)
            compose.runOnIdle { assertEquals(1f, speed.floatValue, 0f) }
            compose.mainClock.advanceTimeBy(480)
            compose.runOnIdle { assertEquals(1.3f, speed.floatValue, 0f) }
            increase.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(500)
            compose.runOnIdle { assertEquals(1.3f, speed.floatValue, 0f) }
            decrease.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(640)
            decrease.performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(500)
            compose.runOnIdle { assertEquals(1.1f, speed.floatValue, 0f) }
            increase.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(2300)
            increase.performTouchInput { up() }
            compose.mainClock.advanceTimeByFrame()
            increase.assertIsNotEnabled()
            compose.runOnIdle { assertEquals(2f, speed.floatValue, 0f) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun onlyDispatchedSpeedStepsRequestHapticFeedback() {
        val speed = mutableFloatStateOf(0.6f)
        var canDispatch = false
        val haptics = mutableListOf<HapticFeedbackType>()
        val feedback = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                haptics += hapticFeedbackType
            }
        }
        compose.setContent {
            WithMeloraSheetTheme(darkTheme = false) {
                CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                    PlaybackSpeedRow(speed.floatValue) { update ->
                        val next = update(speed.floatValue)
                        val dispatched = canDispatch && next != speed.floatValue
                        if (dispatched) speed.floatValue = next
                        dispatched
                    }
                }
            }
        }
        val decrease = compose.onNodeWithContentDescription("降低 0.1 倍速")
        val increase = compose.onNodeWithContentDescription("提高 0.1 倍速")
        val tick = HapticFeedbackType.TextHandleMove

        decrease.performTouchInput { click(center) }
        compose.onNodeWithText("0.6×").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue("控制器拒绝请求时不应震动", haptics.isEmpty())
            canDispatch = true
        }

        decrease.performTouchInput { click(center) }
        decrease.assertIsNotEnabled().performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(listOf(tick), haptics)
            speed.floatValue = 1.9f
        }

        compose.onNodeWithText("1.9×").assertIsDisplayed()
        // 同一帧投入两次点击。第二次触发时已到上限，即使按钮还未来得及显示禁用，也只震一次。
        compose.mainClock.autoAdvance = false
        try {
            increase.performTouchInput { repeat(2) { click(center) } }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        increase.assertIsNotEnabled().performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(listOf(tick, tick), haptics) }

        compose.onNodeWithText("2×").performTouchInput { click(center) }
        compose.onNodeWithText("1×").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(tick, tick), haptics) }
    }

    @Test
    fun valueAndButtonsKeepTheirBoundsInNarrowLayoutsAcrossThemes() {
        val speed = mutableFloatStateOf(1f)
        val dark = mutableStateOf(false)
        val originalEInk = MeloraAppearance.isEInk
        try {
            compose.setContent {
                WithMeloraSheetTheme(darkTheme = dark.value) {
                    Box(Modifier.width(232.dp)) { PlaybackSpeedRow(speed.floatValue) { false } }
                }
            }
            val decrease = compose.onNodeWithContentDescription("降低 0.1 倍速")
            val increase = compose.onNodeWithContentDescription("提高 0.1 倍速")
            for ((darkMode, eInk) in listOf(false to false, true to false, false to true)) {
                compose.runOnIdle {
                    dark.value = darkMode
                    MeloraAppearance.isEInk = eInk
                    speed.floatValue = 1f
                }
                val left = decrease.getUnclippedBoundsInRoot()
                val middle = compose.onNodeWithText("1×").getUnclippedBoundsInRoot()
                val right = increase.getUnclippedBoundsInRoot()
                for (bounds in listOf(left, middle, right)) {
                    assertTrue(bounds.right - bounds.left >= 47.5.dp)
                    assertTrue(bounds.bottom - bounds.top >= 47.5.dp)
                }
                compose.runOnIdle { speed.floatValue = 1.7f }
                compose.onNodeWithText("1.7×").assertIsDisplayed()
                assertEquals(left, decrease.getUnclippedBoundsInRoot())
                assertEquals(middle, compose.onNodeWithText("1.7×").getUnclippedBoundsInRoot())
                assertEquals(right, increase.getUnclippedBoundsInRoot())
            }
        } finally {
            compose.runOnIdle { MeloraAppearance.isEInk = originalEInk }
        }
    }
}
