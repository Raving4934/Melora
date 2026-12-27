package com.leyu.melora.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.asImage
import com.leyu.melora.playback.CoverPulse
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.ui.theme.MeloraAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FluidArtworkInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun immersiveProgressPaintsOnlyThePlayedPartOfTheLowerRim() {
        val art = PlayerArtwork { 0f }
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color(0xff455664).toArgb())
        art.show(bitmap.asImage())
        val style = mutableStateOf(PlayerCoverStyle.FluidGlow)
        val progress = mutableStateOf(0f)
        val immersion = mutableStateOf(1f)
        val originalInk = MeloraAppearance.isEInk
        try {
            compose.setContent {
                NowPlayingArtwork(
                    art, style.value, Modifier.size(160.dp).background(Color.White).testTag("rim"),
                    motionEnabled = false,
                    fluidOverlay = { ImmersiveFluidProgress(it, progress, immersion) },
                )
            }
            fun capture(fraction: Float) = compose.onNodeWithTag("rim").run {
                compose.runOnIdle { progress.value = fraction }
                captureToImage().toPixelMap()
            }
            for (ink in listOf(false, true)) for (mode in listOf(PlayerCoverStyle.FluidGlow, PlayerCoverStyle.LiquidPlanet)) {
                compose.runOnIdle { style.value = mode; MeloraAppearance.isEInk = ink }
                val empty = capture(0f)
                val half = capture(0.5f)
                val full = capture(1f)
                var left = 0
                var right = 0
                for (y in 0 until empty.height) for (x in 0 until empty.width) {
                    if (empty[x, y] != half[x, y]) {
                        assertTrue("前半段越界 $mode ($x, $y)", y > empty.height / 2 && x < empty.width * 0.6f)
                        if (x < empty.width * 0.4f) left++
                    }
                    if (half[x, y] != full[x, y]) {
                        assertTrue("后半段越界 $mode ($x, $y)", y > empty.height / 2 && x > empty.width * 0.4f)
                        if (x > empty.width * 0.6f) right++
                    }
                }
                assertTrue("内沿进度缺失 $mode ink=$ink", left > 0 && right > 0)
            }
        } finally {
            compose.runOnIdle { MeloraAppearance.isEInk = originalInk }
        }
    }

    @Test fun bothSurfacesHoldOnPauseKeepAnUprightCenterAndReturnToTheMiniCircle() {
        val art = PlayerArtwork { 0f }
        val bitmap = Bitmap.createBitmap(144, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.Red.toArgb())
        for (y in 0..47) for (x in 0..143) bitmap.setPixel(x, y, Color.Blue.toArgb())
        art.show(bitmap.asImage())
        val style = mutableStateOf(PlayerCoverStyle.FluidGlow)
        val visible = mutableStateOf(false)
        val reveal = mutableStateOf(1f)
        compose.setContent {
            val motion = rememberFluidMotion(visible.value)
            NowPlayingArtwork(
                art, style.value, Modifier.size(152.dp).background(Color.White).testTag("fluid"),
                motionEnabled = false, fluidMotion = motion, fluidReveal = { reveal.value },
            )
        }
        val node = compose.onNodeWithTag("fluid")
        fun snapshot(): IntArray {
            val image = node.captureToImage().toPixelMap()
            val x = image.width / 2
            val y = image.height / 2
            assertEquals(Color.Blue.toArgb(), image[x, y * 3 / 4].toArgb())
            assertEquals(Color.Red.toArgb(), image[x, y * 5 / 4].toArgb())
            return IntArray(41 * 41) { i ->
                image[(i % 41) * (image.width - 1) / 40, (i / 41) * (image.height - 1) / 40].toArgb()
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        for (mode in listOf(PlayerCoverStyle.FluidGlow, PlayerCoverStyle.LiquidPlanet)) {
            compose.runOnIdle { style.value = mode; reveal.value = 1f; visible.value = true }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { assertNotNull(CoverPulse.audience) }
            val start = snapshot()
            compose.mainClock.advanceTimeBy(900)
            compose.runOnIdle { visible.value = false }
            compose.mainClock.advanceTimeBy(50)
            compose.runOnIdle { assertNull(CoverPulse.audience) }
            val stopped = snapshot()
            assertFalse("$mode 的外轮廓应随播放变化", start.contentEquals(stopped))
            compose.mainClock.advanceTimeBy(500)
            assertTrue("$mode 暂停应定格", snapshot().contentEquals(stopped))
            compose.runOnIdle { reveal.value = 0f }
            compose.mainClock.advanceTimeBy(32)
            val mini = snapshot()
            assertEquals(Color.Blue.toArgb(), mini[2 * 41 + 20])
            assertEquals(Color.Red.toArgb(), mini[38 * 41 + 20])
            assertEquals(Color.White.toArgb(), mini.first())
        }
    }
}
