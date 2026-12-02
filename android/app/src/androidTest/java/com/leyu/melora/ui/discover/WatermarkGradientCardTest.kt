package com.leyu.melora.ui.discover

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatermarkGradientCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun shortcutUsesInkPaletteAndPreservesItsClickAction() {
        val previousTheme = MeloraSettings.themeMode.value
        val previousEInk = MeloraSettings.eInkMode.value
        var clicks = 0
        val card = compose.onNodeWithText("分类书库")

        fun expectGradient() {
            compose.awaitStable(card)
            val pixels = card.captureToImage().toPixelMap()
            val center = pixels[pixels.width / 2, pixels.height / 2]
            assertTrue("卡片应保留蓝紫渐变", center.blue - center.red > 0.1f)
        }

        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            compose.setContent {
                MeloraTheme {
                    WatermarkGradientCard(
                        title = "分类书库",
                        icon = Icons.Filled.Favorite,
                        gradient = Brush.linearGradient(listOf(Color(0xFF5E6EAD), Color(0xFF46558E))),
                        onClick = { clicks++ },
                        modifier = Modifier.size(138.dp, 96.dp),
                    )
                }
            }
            expectGradient()
            compose.runOnIdle { MeloraSettings.themeMode.value = ThemeMode.Dark }
            compose.waitUntil(5_000) { MeloraAppearance.isDark }
            expectGradient()

            compose.runOnIdle { MeloraSettings.eInkMode.value = true }
            compose.waitUntil(5_000) { MeloraAppearance.isEInk }
            compose.awaitStable(card)
            val pixels = card.captureToImage().toPixelMap()
            val centerX = pixels.width / 2
            assertTrue("墨水屏卡片应有深色描边", pixels[centerX, 0].red < 0.5f)
            for (y in pixels.height / 2 until pixels.height * 7 / 8) {
                for (x in pixels.width / 4 until pixels.width * 7 / 8) {
                    assertEquals("卡片下半部应为纯白，包含原水印区域", Color.White, pixels[x, y])
                }
            }
            card.performClick()
            compose.runOnIdle { assertEquals(1, clicks) }
        } finally {
            compose.runOnIdle {
                MeloraSettings.eInkMode.value = previousEInk
                MeloraSettings.themeMode.value = previousTheme
            }
        }
    }
}
