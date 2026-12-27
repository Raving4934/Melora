package com.leyu.melora.ui.common

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay

private const val SKELETON_DELAY_MS = 180L

internal suspend fun finishSkeleton(since: Long) {
    delay((300L - (SystemClock.uptimeMillis() - since)).coerceAtLeast(0L))
}

/** 缓存或快速请求直接显示内容，慢请求的骨架一旦出现，至少保留 300ms。 */
@Composable
internal fun rememberSkeletonVisible(key: Any?, loading: Boolean): Boolean {
    var since by remember(key) { mutableStateOf<Long?>(null) }
    if (!loading && since == null) return false
    LaunchedEffect(key, loading) {
        if (loading && since == null) {
            delay(SKELETON_DELAY_MS)
            since = SystemClock.uptimeMillis()
        } else if (!loading) {
            since?.let { finishSkeleton(it) }
            since = null
        }
    }
    return since != null
}

@Composable
internal fun CoverSkeleton(modifier: Modifier, radius: Dp = 12.dp) {
    // 封面直接铺在画布上，呼吸到最亮时也要和底色有区分。
    ShimmerBox(modifier, radius, highlightColor = lerp(MeloraAppearance.skeleton, MeloraAppearance.canvas, 0.42f))
}

@Composable
internal fun CoverSkeletonOverlay(visible: Boolean, modifier: Modifier, radius: Dp = 12.dp) {
    AnimatedVisibility(
        visible = visible,
        enter = EnterTransition.None,
        exit = if (MeloraAppearance.isEInk) ExitTransition.None else fadeOut(tween(140)),
    ) {
        CoverSkeleton(modifier, radius)
    }
}

private val LocalSkeletonPulse = compositionLocalOf<State<Float>?> { null }

@Composable
internal fun WithSkeletonPulse(content: @Composable () -> Unit) {
    if (MeloraAppearance.isEInk || LocalSkeletonPulse.current != null) {
        content()
    } else {
        CompositionLocalProvider(LocalSkeletonPulse provides rememberSkeletonPulse(), content = content)
    }
}

@Composable
private fun rememberSkeletonPulse(): State<Float> =
    rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )

// 骨架屏微光块：浅灰底 + 无方向的柔和呼吸，避免定向扫光的"张开"错觉
@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 8.dp,
    baseColor: Color? = null,
    highlightColor: Color? = null,
) {
    val base = baseColor ?: MeloraAppearance.skeleton
    val pulse = if (MeloraAppearance.isEInk) null else LocalSkeletonPulse.current ?: rememberSkeletonPulse()
    val highlight = highlightColor ?: lerp(base, MeloraAppearance.card, 0.55f)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .drawBehind { drawRect(lerp(base, highlight, pulse?.value ?: 0f)) },
    )
}

/** 以真实字体度量占位，仅将可见部分绘制为微光条，兼容系统字体缩放。 */
@Composable
fun ShimmerTextLine(
    placeholder: String,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Normal,
    shimmerFraction: Float = 1f,
    shimmerHeight: Dp = 12.dp,
    cornerRadius: Dp = 6.dp,
) {
    Box(modifier = modifier.clearAndSetSemantics {}) {
        Text(
            text = placeholder,
            fontSize = fontSize,
            fontWeight = fontWeight,
            color = Color.Transparent,
            maxLines = 1,
        )
        ShimmerBox(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(shimmerFraction)
                .height(shimmerHeight),
            cornerRadius = cornerRadius,
        )
    }
}

/** 快速请求只测量占位，避免闪现空态或骨架。慢请求与其他列表共用延迟及最短显示时间。 */
@Composable
fun SkeletonCrossfade(
    loading: Boolean,
    modifier: Modifier = Modifier,
    skeleton: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val visible = rememberSkeletonVisible(Unit, loading)
    if (loading && !visible) {
        Box(modifier.clearAndSetSemantics {}.drawWithContent {}) {
            CompositionLocalProvider(LocalSkeletonPulse provides remember { mutableFloatStateOf(0f) }, content = skeleton)
        }
        return
    }
    Crossfade(
        targetState = visible,
        animationSpec = if (MeloraAppearance.isEInk) snap() else tween(durationMillis = 220),
        label = "skeletonSwap",
        modifier = modifier,
    ) { showSkeleton ->
        if (showSkeleton) WithSkeletonPulse(skeleton) else content()
    }
}

private const val TrackSkeletonKey = "track-skeleton"

/** 按实际行高铺到可视区末端。最后一行照常测量再裁切，短窗口不压缩封面和文字。 */
@Composable
internal fun SkeletonRows(
    modifier: Modifier = Modifier,
    spacing: Dp = 0.dp,
    listState: LazyListState? = null,
    row: @Composable (Int) -> Unit,
) = WithSkeletonPulse {
    val edge = if (MeloraAppearance.isEInk) Modifier.clipToBounds() else Modifier
        .graphicsLayer(clip = true, compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            // 详情页的头部和工具栏是独立列表项。只在绘制时扣掉它们的实测占位，不参与重排。
            val start = listState?.layoutInfo?.visibleItemsInfo?.firstOrNull { it.key == TrackSkeletonKey }?.offset ?: 0
            val bottom = (size.height - start).coerceIn(0f, size.height)
            val mask = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), bottom * 0.85f, bottom)
            onDrawWithContent {
                if (bottom > 0f) {
                    drawContent()
                    drawRect(mask, blendMode = BlendMode.DstIn)
                }
            }
        }
    SubcomposeLayout(modifier.fillMaxWidth().clearAndSetSemantics {}.then(edge)) { constraints ->
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
        val gap = spacing.roundToPx()
        val rowConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val rows = buildList {
            var top = 0
            while (top < height) {
                val index = size
                val item = subcompose(index) { row(index) }.single().measure(rowConstraints)
                if (item.height == 0) break
                add(item)
                top += item.height + gap
            }
        }
        layout(constraints.maxWidth, height) {
            var top = 0
            for (item in rows) {
                item.placeRelative(0, top)
                top += item.height + gap
            }
        }
    }
}

/** 详情页首载时保留原头部和工具条，仅曲目区域使用骨架。 */
internal fun LazyListScope.trackSkeleton(
    state: LazyListState,
    modifier: Modifier = Modifier,
    rowSpacing: Dp = 0.dp,
    chapters: Boolean = false,
    numbered: Boolean = false,
    columns: Int = 1,
) {
    item(key = TrackSkeletonKey) {
        SkeletonSongList(
            modifier = Modifier.fillParentMaxHeight().testTag(TrackSkeletonKey).then(modifier),
            rowSpacing = rowSpacing, chapters = chapters, numbered = numbered, columns = columns, listState = state,
        )
    }
}

@Composable
internal fun SkeletonSongList(
    modifier: Modifier = Modifier,
    rowSpacing: Dp = 0.dp,
    chapters: Boolean = false,
    numbered: Boolean = false,
    columns: Int = 1,
    listState: LazyListState? = null,
) = SkeletonRows(modifier, rowSpacing, listState) { row ->
    Row(Modifier.fillMaxWidth()) {
        repeat(columns) { column ->
            SkeletonSongRow(row * columns + column, Modifier.weight(1f), chapters, numbered)
        }
    }
}

// 固定序列让相邻标题错落，重组和刷新时不会随机跳变。
private val TitleWidths = floatArrayOf(0.56f, 0.72f, 0.47f, 0.64f, 0.51f, 0.68f)

@Composable
internal fun SkeletonSongRow(
    index: Int,
    modifier: Modifier = Modifier,
    chapters: Boolean = false,
    numbered: Boolean = false,
) {
    val showCovers by LocalSongListState.current.showCovers
    val chapter = chapters && numbered
    Row(
        modifier = modifier.fillMaxWidth()
            .padding(start = 16.dp, end = 10.5.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (numbered) {
            Box(Modifier.width(if (chapter) 44.dp else 36.dp).padding(end = 8.dp), contentAlignment = Alignment.Center) {
                ShimmerBox(Modifier.size(16.dp, 10.dp))
            }
        }
        if (showCovers && !chapter) {
            ShimmerBox(Modifier.size(if (numbered) 48.dp else 42.dp), cornerRadius = 10.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f).padding(end = if (chapter) 10.dp else 12.dp)) {
            ShimmerTextLine(
                placeholder = "歌曲标题占位",
                fontSize = if (chapter) 14.sp else 15.sp,
                fontWeight = FontWeight.Medium,
                shimmerFraction = TitleWidths[index % TitleWidths.size],
                shimmerHeight = 14.dp,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!chapter) ShimmerTextLine(
                placeholder = "歌手名称占位",
                fontSize = 12.sp,
                shimmerFraction = 0.30f,
                shimmerHeight = 11.dp,
                cornerRadius = 5.dp,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp).heightIn(min = QualityBadgeHeight),
            )
        }
        val more: @Composable () -> Unit = {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                ShimmerBox(Modifier.size(5.dp, 20.dp), cornerRadius = 2.5.dp)
            }
        }
        if (chapters && !isWideSongListWindow()) more() else SongActionSlot(more, moreOnly = chapters) { durationWidth ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (durationWidth > 0.dp) {
                    Box(Modifier.width(durationWidth), contentAlignment = Alignment.Center) {
                        ShimmerBox(Modifier.size(34.dp, 10.dp), cornerRadius = 5.dp)
                    }
                }
                repeat(if (chapters) 1 else 3) { action ->
                    Box(Modifier.size(SongActionWidth, 42.dp), contentAlignment = Alignment.Center) {
                        if (chapters || action == 2) more() else ShimmerBox(Modifier.size(16.dp), cornerRadius = 8.dp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SkeletonGrid(
    modifier: Modifier = Modifier,
    columns: Int = 2,
    spacing: Dp = 12.dp,
) = SkeletonRows(modifier, spacing) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
        repeat(columns) { SkeletonGridCard(Modifier.weight(1f)) }
    }
}

@Composable
private fun SkeletonGridCard(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = CardWhite,
        modifier = modifier.fillMaxWidth(),
    ) {
        // 全幅封面卡骨架：整卡一张方形微光，与内容同构
        ShimmerBox(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            cornerRadius = 18.dp,
        )
    }
}
