package com.leyu.melora.ui.common

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// 只观察候选网格自己发出的请求，不预取第二份图，也不等待屏外行。
internal val LocalCatalogCoverReady = compositionLocalOf<((String) -> Unit)?> { null }

private class GridReveal {
    val opacity = Animatable(0f)
    private val settled = mutableStateMapOf<String, Unit>()
    val onCoverReady: (String) -> Unit = { settled[it] = Unit }

    suspend fun awaitCovers(state: LazyListState, items: List<OnlinePlaylist>, columns: Int) {
        if (items.isEmpty()) return
        withTimeoutOrNull(350L) {
            snapshotFlow {
                val rows = state.layoutInfo.visibleItemsInfo
                rows.isNotEmpty() && rows.all { row ->
                    val start = row.index * columns
                    (start until minOf(start + columns, items.size)).all { index ->
                        val url = items[index].img
                        url == null || !isLoadableArtworkUri(url) || url in settled
                    }
                }
            }.first { it }
        }
    }
}

/** 首进才显示骨架。换分类时旧网格保持不透明，新网格在原位解码，整层只淡入一次。 */
@Composable
internal fun <T : Any> CatalogGridTransition(
    grid: T,
    listState: LazyListState,
    items: List<OnlinePlaylist>,
    loading: Boolean,
    pullEnabled: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(0.dp),
    content: @Composable (T, Boolean, Int, PaddingValues) -> Unit,
) {
    var displayed by remember { mutableStateOf<T?>(null) }
    val previous = displayed?.takeUnless { it === grid }
    val skeleton = rememberSkeletonVisible(Unit, loading && previous == null)
    val motion = !MeloraAppearance.isEInk && ValueAnimator.areAnimatorsEnabled()
    val active = !loading && !skeleton && previous == null
    if (active) SideEffect { displayed = grid }

    PullRefreshContainer(listState, pullEnabled && active, refreshing, onRefresh, Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier.fillMaxSize()) {
            val direction = LocalLayoutDirection.current
            val width = maxWidth - padding.calculateLeftPadding(direction) - padding.calculateRightPadding(direction)
            val columns = responsiveGridColumns(width, horizontalSpacing = CatalogGridSpacing)
            val insets = chromeContentPadding(padding)
            val reveal = if (previous != null && !loading) remember(grid) { GridReveal() } else null
            if (reveal != null) {
                LaunchedEffect(reveal, items, columns, motion) {
                    reveal.awaitCovers(listState, items, columns)
                    if (motion) reveal.opacity.animateTo(1f, tween(180))
                    displayed = grid
                }
            }

            // 保留相同 key，切换完成时直接沿用已解码的图片和列表位置。
            for (shown in listOfNotNull(previous, grid.takeUnless { loading })) key(shown) {
                val incoming = reveal.takeIf { shown === grid }
                val enabled = active && shown === grid
                val layer = if (incoming == null) Modifier else Modifier
                    .graphicsLayer { alpha = incoming.opacity.value }
                    .background(MeloraAppearance.canvas)
                Box(Modifier.fillMaxSize().then(layer).pageInput(enabled)) {
                    CompositionLocalProvider(LocalCatalogCoverReady provides incoming?.onCoverReady) {
                        content(shown, enabled, columns, insets)
                    }
                }
            }
            AnimatedVisibility(
                visible = skeleton,
                enter = if (motion) fadeIn(tween(140)) else EnterTransition.None,
                exit = if (motion) fadeOut(tween(150)) else ExitTransition.None,
            ) {
                SkeletonGrid(
                    columns = columns, spacing = CatalogGridSpacing,
                    modifier = Modifier.fillMaxSize().background(MeloraAppearance.canvas).padding(insets),
                )
            }
            if (previous != null && loading) {
                var waiting by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(500L)
                    waiting = true
                }
                if (waiting) MeloraWaitingIndicator(
                    Modifier.align(Alignment.TopCenter).padding(top = insets.calculateTopPadding() + 8.dp)
                        .background(CardWhite, CircleShape).padding(7.dp).size(18.dp),
                    BrandBlue, 2.dp,
                )
            }
        }
    }
}
