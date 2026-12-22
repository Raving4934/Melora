package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.MeloraAppearance

/** 底色由 SettingsCard 统一提供，剪纸只占右下角。 */
@Composable
internal fun AboutLandscape(modifier: Modifier, actionsWidth: () -> Int) {
    if (MeloraAppearance.isEInk) return
    val dark = MeloraAppearance.isDark
    Spacer(modifier.drawWithCache {
        // 按实际按钮行宽度给岛屿留空间。按钮换行后重新计算，仅读取绘制尺寸，不改变布局。
        val space = size.width - actionsWidth()
        val factor = minOf(size.width / 378f, size.height / 164f, space / 160f)
        if (space < 56.dp.toPx()) return@drawWithCache onDrawBehind {}
        val stroke = Stroke(1.1f)
        onDrawBehind {
            clipRect {
                withTransform({
                    translate(size.width - 378f * factor, size.height - 164f * factor)
                    scale(factor, factor, pivot = Offset.Zero)
                }) {
                    drawPath(Islands.far, if (dark) Color(0xFF1E2531) else Color(0xFFEEF4FF))
                    drawPath(Islands.middle, if (dark) Color(0xFF28354B) else Color(0xFFDCE9FF))
                    drawPath(Islands.near, if (dark) Color(0xFF324564) else Color(0xFFC5DBFC))
                    drawPath(Islands.line, Color.White.copy(alpha = if (dark) 0.22f else 0.96f), style = stroke)
                }
            }
        }
    })
}

private object Islands {
    private fun path(data: String) = PathParser().parsePathString(data).toPath()

    val far = path("M167 165 Q214 147 248 114 C269 94 274 91 291 100 C312 112 317 103 333 87 Q361 58 386 57V173H167Z")
    val middle = path("M190 176 Q234 140 269 135 C304 131 330 87 354 98 Q363 102 388 116L390 170Z")
    val near = path("M256 165 C285 136 314 152 341 130 Q357 115 384 116V171Z")
    val line = path("M200 167 C231 127 250 116 282 118 C317 121 327 74 379 76")
}
