package com.leyu.melora.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.ui.theme.MeloraThemePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAccentTest {
    @Test fun platformLabelsRemainDistinctAndReadableOnBothThemes() {
        for (dark in listOf(false, true)) {
            val palette = MeloraThemePalette(isDark = dark)
            val colors = PlatformSource.musicPlatforms.associateWith { it.tabAccent(palette) }
            assertEquals(colors.size, colors.values.toSet().size)
            for ((source, color) in colors) {
                val text = color.luminance()
                for (base in listOf(palette.canvas, palette.card)) {
                    val background = base.luminance()
                    val contrast = (maxOf(text, background) + 0.05f) / (minOf(text, background) + 0.05f)
                    assertTrue("$source dark=$dark contrast=$contrast", contrast >= 4.5f)
                }
            }
        }
    }

    @Test fun inkModeUsesBlackForEveryPlatform() {
        val ink = MeloraThemePalette(isDark = false, isEInk = true)
        PlatformSource.musicPlatforms.forEach { assertEquals(Color.Black, it.tabAccent(ink)) }
    }
}
