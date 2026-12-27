package com.leyu.melora.ui.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.MeloraAppearance

/** 只在绘制阶段读取横向列表的位置，未被裁切的卡片始终保留原色。 */
internal fun Modifier.horizontalEdgeFade(
    state: LazyListState,
    width: Dp,
    canvas: Color = MeloraAppearance.canvas,
): Modifier {
    return drawWithCache {
        val edge = minOf(width.toPx(), size.width / 4)
        val ramp = 8.dp.toPx()
        val colors = listOf(canvas, canvas.copy(alpha = 0.34f), canvas.copy(alpha = 0f))
        val left = Brush.horizontalGradient(colors, 0f, edge)
        val right = Brush.horizontalGradient(colors.reversed(), size.width - edge, size.width)
        val rtl = layoutDirection == LayoutDirection.Rtl
        onDrawWithContent {
            drawContent()
            if (!state.canScrollBackward && !state.canScrollForward) return@onDrawWithContent
            val info = state.layoutInfo
            val items = info.visibleItemsInfo
            if (items.isEmpty()) return@onDrawWithContent
            val before = info.viewportStartOffset - items.first().offset
            val last = items.last()
            val after = last.offset + last.size - info.viewportEndOffset
            if (state.canScrollBackward && before > 0) {
                drawRect(if (rtl) right else left, alpha = minOf(1f, before / ramp))
            }
            if (state.canScrollForward && after > 0) {
                drawRect(if (rtl) left else right, alpha = minOf(1f, after / ramp))
            }
        }
    }
}
