package com.leyu.melora.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraSurfaceDark
import com.leyu.melora.ui.theme.MeloraSurfaceLight
import com.leyu.melora.ui.theme.MeloraTheme
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeModeTransitionTest {
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        },
    ))

    @Test fun themeSelectionCanvasSettingsAndMaterialSwitchInTheSameFrame() {
        val previousMode = MeloraSettings.themeMode.value
        val previousEInk = MeloraSettings.eInkMode.value
        val previousAppearance = MeloraAppearance.mode
        val mounted = mutableStateOf(true)
        try {
            MeloraSettings.themeMode.value = ThemeMode.Light
            MeloraSettings.eInkMode.value = false
            compose.setContent {
                val window = LocalWindowInfo.current.containerSize
                val scale = minOf(window.width / 360f, window.height / 720f)
                if (mounted.value) CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                    MeloraTheme {
                        Box(Modifier.size(360.dp, 720.dp).testTag("settings-page")) {
                            SettingsPageContent(SettingsSubPage.Basic, onBack = {})
                            // 代表播放栏等直接使用 Material 配色的区域。
                            Box(Modifier.align(Alignment.BottomCenter).size(16.dp).background(MaterialTheme.colorScheme.surface))
                        }
                    }
                }
            }

            val parent = compose.onNodeWithTag("settings-page")
            val auto = compose.onNodeWithText("跟随系统")
            val light = compose.onNodeWithText("浅色模式").assertIsSelected()
            val dark = compose.onNodeWithText("深色模式")
            val (page, autoBounds, lightBounds, darkBounds, row) = compose.boundsInSameFrame(
                parent, auto, light, dark, compose.onNodeWithText("隐藏状态栏"),
            )
            val width = page.width.roundToInt()
            val height = page.height.roundToInt()
            fun checkTransition(target: SemanticsNodeInteraction, darkTheme: Boolean) {
                target.performSemanticsAction(SemanticsActions.OnClick)
                var sawNewBackground = false
                repeat(8) {
                    compose.mainClock.advanceTimeByFrame()
                    // 部分设备在重绘时只返回脏区。保持测试时钟暂停，只对尺寸异常的截图重取同一帧。
                    val image = parent.captureToImage().takeIf { it.width == width && it.height == height }
                        ?: parent.captureToImage()
                    assertEquals(width, image.width)
                    assertEquals(height, image.height)
                    val pixels = image.toPixelMap()
                    fun pixel(point: Offset) = pixels[
                        (point.x - page.left).roundToInt(),
                        (point.y - page.top).roundToInt(),
                    ].toArgb()
                    val surface = pixel(Offset(page.center.x, page.bottom - page.width / 45))
                    val isDark = surface == MeloraSurfaceDark.toArgb()
                    if (!isDark) assertEquals(MeloraSurfaceLight.toArgb(), surface)
                    val palette = MeloraAppearance.palette(isDark, eInk = false)
                    (if (isDark) dark else light).assertIsSelected()
                    val y = autoBounds.center.y
                    assertEquals("画布", palette.canvas.toArgb(), pixel(Offset(page.left + page.width / 50, y)))
                    assertEquals("主题卡片", palette.card.toArgb(), pixel(Offset((autoBounds.right + lightBounds.left) / 2, y)))
                    assertEquals("下方设置", palette.card.toArgb(), pixel(Offset(page.left + page.width / 15, row.center.y)))
                    for (option in listOf(autoBounds, lightBounds, darkBounds)) {
                        val selected = option == (if (isDark) darkBounds else lightBounds)
                        val expected = if (selected) palette.tintBlue else palette.softFill
                        assertEquals("主题选项", expected.toArgb(), pixel(Offset(option.center.x, option.top + option.height * 0.10f)))
                    }
                    if (isDark == darkTheme) sawNewBackground = true
                }
                assertTrue("应在八帧内切换到目标主题", sawNewBackground)
                target.assertIsSelected()
            }

            // 逐帧检查，避免自动推进时钟跳过混色帧。
            compose.mainClock.autoAdvance = false
            checkTransition(dark, darkTheme = true)
            checkTransition(light, darkTheme = false)
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle {
                mounted.value = false
                MeloraSettings.updateThemeMode(previousMode)
                MeloraSettings.eInkMode.value = previousEInk
            }
            compose.runOnIdle { MeloraAppearance.mode = previousAppearance }
        }
    }
}
