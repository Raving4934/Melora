package com.leyu.melora.ui.discover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.audiobook.BookBento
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

    @Test fun bookRankTitlesWrapWithoutTruncationOnNarrowPhones() {
        val width = mutableStateOf(328.dp)
        val fontScale = mutableStateOf(1f)
        compose.setContent {
            MeloraTheme {
                val widthPx = LocalWindowInfo.current.containerSize.width.toFloat()
                CompositionLocalProvider(LocalDensity provides Density(widthPx / 390f, fontScale.value)) {
                    Box(Modifier.requiredWidth(width.value)) {
                        BookBento(
                            recent = null,
                            chapter = null,
                            onRecent = {},
                            onRecentPlay = {},
                            onLibrary = {},
                            onRank = {},
                        )
                    }
                }
            }
        }

        fun checkTitle(title: String, maxLines: Int) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(title, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            assertTrue(title, layout.lineCount in 1..maxLines)
            assertTrue("$title ${width.value} / ${fontScale.value} ${layout.size} ${layout.multiParagraph.width} x ${layout.multiParagraph.height}", !layout.hasVisualOverflow)
            assertTrue(title, (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
        }

        val titles = listOf("热播榜", "VIP会员榜", "有声小说榜", "口碑榜", "畅销榜", "分类书库")
        listOf(246 to 1f, 288 to 1f, 300 to 1.8f, 390 to 1f).forEach { (paneWidth, scale) ->
            compose.runOnIdle {
                width.value = paneWidth.dp
                fontScale.value = scale
            }
            val maxLines = if (paneWidth >= 288 && scale == 1f) 1 else 2
            titles.forEach { checkTitle(it, maxLines) }
        }
    }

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
