package com.leyu.melora.ui.local

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.local.LocalSongIndexLabels
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.TextMuted
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlin.math.ceil

internal val LocalSongIndexWidth = 18.dp

/** 短窗减少可见字母，拖动坐标与无障碍动作仍覆盖所有分组。 */
@Composable
internal fun LocalSongIndex(
    sections: Map<String, Int>,
    currentSection: String?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val select by rememberUpdatedState(onSelect)
    var pressed by remember(sections) { mutableStateOf<String?>(null) }
    val choose: (String) -> Unit = { label ->
        // 包括空分组：触摸每个字母都有反馈，但空分组不让列表跳到无关歌曲。
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        sections[label]?.let(select)
    }
    val chooseLatest by rememberUpdatedState(choose)

    val labelCount = LocalSongIndexLabels.size
    val density = LocalDensity.current
    val preferredFont = with(density) { minOf(11.sp.toDp(), 14.dp) }
    // 常规字号保持原来的长度，大字号有空间时允许索引随之伸长。
    val railLimit = maxOf(448.dp, (preferredFont + 4.dp) * labelCount)
    BoxWithConstraints(
        modifier.width(76.dp).heightIn(max = railLimit).fillMaxHeight(),
    ) {
        if (maxHeight <= 0.dp) return@BoxWithConstraints
        val lastIndex = LocalSongIndexLabels.lastIndex
        // 先收紧间距，再缩小文字。连 9dp 字形和 2dp 留白都放不下时才间隔显示。
        val slotHeight = maxHeight / labelCount
        val fitsAll = slotHeight >= 11.dp
        val fontHeight = if (fitsAll) minOf(preferredFont, slotHeight - 2.dp) else preferredFont
        val fontSize = with(density) { fontHeight.toSp() }
        val labelHeight = fontHeight + 2.dp
        val markerSpacing = labelHeight + 2.dp
        val fitsEndpoints = maxHeight >= labelHeight + markerSpacing
        // 让首尾的文字完整显示，拖动刻度和无障碍槽都使用同一组内边距。
        val edgeInset = if (fitsEndpoints) {
            (labelHeight - slotHeight).coerceAtLeast(0.dp) * (labelCount / (2f * lastIndex))
        } else 0.dp
        val cellHeight = (maxHeight - edgeInset * 2) / labelCount
        val labelStride = if (fitsAll) 1 else ceil(markerSpacing / cellHeight).toInt()
        Box(
            Modifier.align(Alignment.CenterEnd).width(LocalSongIndexWidth).fillMaxHeight()
                .testTag("local-song-index")
                .pointerInput(sections, edgeInset) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val insetPx = edgeInset.toPx()
                        val trackHeight = size.height - insetPx * 2
                        fun moveTo(y: Float) {
                            val slot = ((y - insetPx) / trackHeight * labelCount).toInt()
                                .coerceIn(LocalSongIndexLabels.indices)
                            val label = LocalSongIndexLabels[slot]
                            if (label != pressed) {
                                pressed = label
                                chooseLatest(label)
                            }
                        }
                        try {
                            moveTo(down.position.y)
                            do {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                moveTo(change.position.y)
                                change.consume()
                            } while (true)
                        } finally {
                            pressed = null
                        }
                    }
                },
        ) {
            LocalSongIndexLabels.forEachIndexed { index, label ->
                val highlighted = label == (pressed ?: currentSection)
                // 相邻格共用取整后的边界，避免半像素行高导致重叠或末尾越界。
                val top = edgeInset + cellHeight * index
                val rowHeight = with(density) {
                    val bottom = edgeInset + cellHeight * (index + 1)
                    (bottom.roundToPx() - top.roundToPx()).toDp()
                }
                Box(
                    Modifier.offset(y = top)
                        .fillMaxWidth().height(rowHeight).semantics(mergeDescendants = true) {
                            contentDescription = "跳转到 $label"
                            role = Role.Button
                            selected = highlighted
                            onClick {
                                chooseLatest(label)
                                true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val visible = when {
                        this@BoxWithConstraints.maxHeight < labelHeight -> false
                        !fitsEndpoints -> index == labelCount / 2
                        index == 0 || index == lastIndex -> true
                        else -> index % labelStride == 0 && lastIndex - index >= labelStride
                    }
                    if (visible) {
                        Box(
                            Modifier.requiredHeight(if (fitsAll) rowHeight else labelHeight),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                fontSize = fontSize,
                                lineHeight = fontSize,
                                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
                                color = when {
                                    highlighted -> BrandBlue
                                    label in sections -> TextSub
                                    else -> TextMuted
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        pressed?.let { label ->
            val center = edgeInset + cellHeight * (LocalSongIndexLabels.indexOf(label) + 0.5f)
            val bubbleSize = minOf(44.dp, maxHeight)
            Box(
                Modifier.offset(y = (center - bubbleSize / 2).coerceIn(0.dp, maxHeight - bubbleSize))
                    .size(bubbleSize).background(MeloraAppearance.card.copy(alpha = 0.82f), CircleShape)
                    .testTag("local-song-index-preview"),
                contentAlignment = Alignment.Center,
            ) {
                val previewSize = with(density) { minOf(24.sp.toDp(), bubbleSize * 0.7f).toSp() }
                Text(label, color = BrandBlue, fontSize = previewSize, lineHeight = previewSize, fontWeight = FontWeight.Medium)
            }
        }
    }
}
