package com.leyu.melora.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import com.leyu.melora.ui.theme.MeloraAppearance

/** 沿用 Web 关于页的唱片日出与岛屿。用等比裁切把日出和帆船留在文字右侧。 */
@Composable
internal fun AboutLandscape(modifier: Modifier = Modifier, compact: Boolean) {
    if (MeloraAppearance.isEInk) {
        Spacer(modifier.background(MeloraAppearance.card))
        return
    }

    val palette = if (MeloraAppearance.isDark) DarkLandscape else LightLandscape
    Spacer(modifier.drawWithCache {
        val width = size.width
        val height = size.height
        // 按钮换行时，把日出移到右下方，让大字号版本信息仍落在纯色上。
        val tall = height > width * 0.62f
        val sceneScale = minOf(height / 260f, width / if (tall) 500f else 405f)
        if (sceneScale <= 0f) return@drawWithCache onDrawBehind {}

        val sunX = if (compact && !tall) 0.80f else 0.78f
        val sceneLeft = maxOf(width * sunX - SunCenter.x * sceneScale, width - 720f * sceneScale)
        val sceneTop = (height - 260f * sceneScale) * if (tall) 1f else 0.4f
        val visibleLeft = -sceneLeft / sceneScale
        val sceneWidth = width / sceneScale
        val skyTop = -sceneTop / sceneScale
        val seaBottom = (height - sceneTop) / sceneScale
        val sky = Brush.verticalGradient(0f to palette.sky, 0.62f to palette.haze, endY = 165f)
        val sea = Brush.verticalGradient(
            0f to palette.haze, 0.28f to palette.water, 1f to palette.deep,
            startY = 154f, endY = 260f,
        )
        val sun = Brush.verticalGradient(
            listOf(Color(0xFFFFFBEA), Color(0xFFFFBC83)),
            startY = SunCenter.y - SunRadius, endY = SunCenter.y + SunRadius,
        )
        val glow = Brush.radialGradient(
            listOf(Color(0xA8FFDFB4), Color(0x00FFDFB4)),
            center = SunCenter, radius = 190f,
        )
        // 短横屏的版本记录更靠近水面，延长纯色区域来保持文字对比度。
        val textEdge = if (compact) 0.58f else 0.49f
        val fade = Brush.horizontalGradient(
            listOf(palette.shore, palette.shore.copy(alpha = 0f)),
            startX = maxOf(width * textEdge, sceneLeft + 115f * sceneScale),
            endX = maxOf(width * 0.75f, sceneLeft + 350f * sceneScale),
        )
        val topFade = if (tall) Brush.verticalGradient(
            listOf(palette.shore, palette.shore.copy(alpha = 0f)),
            startY = sceneTop, endY = sceneTop + 80f * sceneScale,
        ) else null
        val grooves = Stroke(width = 0.85f)
        val ripples = Stroke(width = 1.4f, cap = StrokeCap.Round)

        onDrawBehind {
            clipRect {
                withTransform({
                    translate(sceneLeft, sceneTop)
                    scale(sceneScale, sceneScale, pivot = Offset.Zero)
                }) {
                    drawRect(sky, Offset(visibleLeft, skyTop), Size(sceneWidth, 165f - skyTop))
                    drawCircle(glow, radius = 190f, center = SunCenter)
                    drawCircle(sun, radius = SunRadius, center = SunCenter)
                    for (radius in RecordGrooves) {
                        drawCircle(Color.White.copy(alpha = 0.55f), radius, SunCenter, style = grooves)
                    }
                    drawCircle(Color.White.copy(alpha = 0.33f), 71f, SunCenter, style = grooves)
                    drawCircle(Color.White.copy(alpha = 0.23f), 82f, SunCenter, style = grooves)
                    drawCircle(Color(0xD4FFFCF1), 19f, SunCenter)
                    drawCircle(Color(0xFFFFBF88), 4f, SunCenter)
                    drawPath(LandscapePaths.birds, palette.ridge, alpha = 0.72f)
                    drawPath(LandscapePaths.mist, palette.mist)
                    drawPath(LandscapePaths.hill, palette.hill)
                    drawRect(sea, Offset(visibleLeft, 154f), Size(sceneWidth, seaBottom - 154f))
                    drawPath(LandscapePaths.ridge, palette.ridge)
                    drawPath(LandscapePaths.coast, palette.coast)
                    drawPath(LandscapePaths.shore, palette.near)
                    drawPath(LandscapePaths.reflection, Color(0xD6FFF5D3))
                    drawPath(LandscapePaths.ripples, Color(0x8CECF7FF), style = ripples)
                    drawLine(Color(0xFF52638B), Offset(503f, 167f), Offset(503f, 204f), strokeWidth = 1.3f)
                    drawPath(LandscapePaths.foreSail, Color(0xFFFFFDF2))
                    drawPath(LandscapePaths.aftSail, Color(0xFFFFDFAF))
                    drawPath(LandscapePaths.boat, Color(0xFF334B80))
                }
                drawRect(fade)
                if (topFade != null) drawRect(topFade)
            }
        }
    })
}

private val SunCenter = Offset(432f, 102f)
private const val SunRadius = 63f
private val RecordGrooves = floatArrayOf(25f, 31f, 36f, 40f, 46f, 51f, 56f, 60f)

private class LandscapePalette(
    val shore: Color,
    val sky: Color,
    val haze: Color,
    val mist: Color,
    val hill: Color,
    val ridge: Color,
    val coast: Color,
    val near: Color,
    val water: Color,
    val deep: Color,
)

private val LightLandscape = LandscapePalette(
    shore = Color(0xFFEAF3FF), sky = Color(0xFF99C9FF), haze = Color(0xFFFFF1DC),
    mist = Color(0xFFC8CCE9), hill = Color(0xFFA6B7E1), ridge = Color(0xFF7C9ED4),
    coast = Color(0xFF527BBB), near = Color(0xFF305698), water = Color(0xFFB6DBFB), deep = Color(0xFF78ACE6),
)
private val DarkLandscape = LandscapePalette(
    shore = Color(0xFF203052), sky = Color(0xFF172A58), haze = Color(0xFFA4A5CD),
    mist = Color(0xFF767EAD), hill = Color(0xFF525E91), ridge = Color(0xFF364A7B),
    coast = Color(0xFF273C67), near = Color(0xFF111F3E), water = Color(0xFF708DBD), deep = Color(0xFF345281),
)

// 轮廓来自 apps/web/src/pages/AboutLandscape.tsx，使用相同的 720 × 260 坐标。
private object LandscapePaths {
    private fun path(data: String) = PathParser().parsePathString(data).toPath()

    val birds = path(
        "M296 73q5-1 8 3 3-4 9-5-6 3-8 8-4-4-9-6Z " +
            "M320 50q7 1 9 6 5-5 13-5-8 2-13 8-3-6-9-9Z M352 68q4 0 5 3 3-3 7-4-4 2-7 5-3-3-5-4Z",
    )
    val mist = path(
        "M0 82L128 70 184 96 202 93 262 119 277 116 318 124 350 114 374 120 392 128 " +
            "421 138 454 131 487 116 510 119 564 87 593 98 645 65 720 64V162H0Z",
    )
    val hill = path(
        "M0 110L129 97 207 118 249 113 277 125 318 134 350 129 371 135 399 142 442 155H0Z " +
            "M720 155V54L681 72 656 78 635 92 613 99 590 113 568 109 528 127 514 125 468 147 434 155Z",
    )
    val ridge = path(
        "M0 125L89 101 128 117 165 114 189 123 213 122 238 135 264 138 282 146 318 151 " +
            "332 156 366 164 395 168Q229 174 0 167Z " +
            "M720 87L668 102 650 113 621 121 594 136 568 138 549 148 524 151 510 159 476 163Q575 171 720 166Z",
    )
    val coast = path("M720 111L692 124 678 129 664 140 629 148 615 158 584 165 556 170 535 177Q628 182 720 181Z")
    val shore = path("M720 187L703 192 676 199 655 210 643 211 623 223 609 224 591 235 561 241 539 252 487 260H720Z")
    val reflection = path(
        "M401 158h59l-29 2zM409 163h46l-19 2zM392 170h73l-23 2zM416 176h53l-18 2zM397 182h51l-25 2z" +
            "M412 190h69l-40 2zM387 201h58l-21 2zM410 214h55l-31 2zM395 231h72l-39 2z",
    )
    val ripples = path(
        "M266 181h60m4 0h19m-146 26h125m15 -11h45m-146 43h99m5 0h9m136-65h14m22 15h61m25 0h40" +
            "m-76 24h123m-244 34h100m40-11h53M359 222h28M494 213h17m-21 5h10",
    )
    val foreSail = path("M501 170Q498 187 485 203H501Z")
    val aftSail = path("M505 178L517 203H505Z")
    val boat = path("M488 207H517L512 211H494Z")
}
