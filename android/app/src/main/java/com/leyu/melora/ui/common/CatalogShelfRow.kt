package com.leyu.melora.ui.common

import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.sdk.OnlinePlaylist

internal val ShelfGutter = 8.dp

/** 发现与听书共用推荐栏。滑动时两侧留出渐隐区，停稳后封面和标题对齐。 */
@Composable
internal fun CatalogShelfRow(
    entries: List<OnlinePlaylist>?,
    columns: Int,
    modifier: Modifier = Modifier,
    gutter: Dp = ShelfGutter,
    card: @Composable (OnlinePlaylist?, Modifier) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = Modifier.width((maxWidth - gutter * 2 - CatalogGridSpacing * (columns - 1)) / columns)
        val spacing = Arrangement.spacedBy(CatalogGridSpacing)
        if (entries != null && entries.size > columns) {
            val state = rememberLazyListState()
            LazyRow(
                modifier = modifier.fillMaxWidth().horizontalEdgeFade(state, 24.dp),
                state = state,
                contentPadding = PaddingValues(horizontal = gutter),
                horizontalArrangement = spacing,
                flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
            ) {
                items(entries, key = { "${it.source}:${it.id}" }) { card(it, cell) }
            }
        } else {
            Row(modifier.fillMaxWidth().padding(horizontal = gutter), horizontalArrangement = spacing) {
                if (entries == null) {
                    WithSkeletonPulse { repeat(columns) { card(null, cell) } }
                } else {
                    entries.forEach { entry -> key(entry.source, entry.id) { card(entry, cell) } }
                }
            }
        }
    }
}
