package com.leyu.melora.ui.player

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.LyricsUiConfig
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsMotionScaleInstrumentedTest {
    private val scale = mutableFloatStateOf(1f)
    private val durationScale = object : MotionDurationScale {
        override val scaleFactor: Float get() = scale.floatValue
    }

    @get:Rule
    val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    @Test fun fullLyricsKeepTheirFollowSpeedAcrossPositiveScales() = verifyFollow()

    @Test fun miniLyricsKeepTheirFollowSpeedAcrossPositiveScales() = verifyFollow(mini = true)

    @Test fun immersiveLyricsKeepTheirFollowSpeedAcrossPositiveScales() = verifyFollow(immersive = true)

    private fun verifyFollow(mini: Boolean = false, immersive: Boolean = false) {
        val position = mutableLongStateOf(2_000L)
        val lines = List(7) { LyricLine(it * 2_000L, "歌词第 ${it + 1} 句") }
        val target = compose.onNodeWithText(lines[2].text, useUnmergedTree = true)
        compose.setContent {
            PlayerAppearanceProvider(dark = false) {
                LyricsViewport(
                    lines = lines,
                    position = position,
                    config = LyricsUiConfig(fontSizeSp = 18f),
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    mini = mini,
                    immersive = immersive,
                    onLineClick = null,
                )
            }
        }

        fun follow(factor: Float): List<Rect> {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle {
                scale.floatValue = factor
                position.longValue = 2_000L
            }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            val start = target.fetchSemanticsNode().boundsInRoot
            compose.runOnIdle { position.longValue = 4_000L }
            return listOf(start) + List(12) {
                compose.mainClock.advanceTimeByFrame()
                target.fetchSemanticsNode().boundsInRoot
            }
        }

        try {
            val normal = follow(1f)
            val instant = follow(0f)
            assertTrue("自动跟随应经过中间帧", normal.any {
                abs(it.center.y - normal.first().center.y) > 2f &&
                    abs(it.center.y - instant.last().center.y) > 2f
            })
            assertTrue("关闭动效后，下一句应立即归位", instant.drop(3).all {
                abs(it.center.y - instant.last().center.y) <= 1f
            })
            for (factor in listOf(0.5f, 0.25f)) {
                normal.zip(follow(factor)).forEach { (expected, actual) ->
                    assertEquals("系统倍率 $factor 下的歌词位置", expected.center.y, actual.center.y, 1f)
                    assertEquals("系统倍率 $factor 下的视觉字号", expected.width, actual.width, 1f)
                }
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
