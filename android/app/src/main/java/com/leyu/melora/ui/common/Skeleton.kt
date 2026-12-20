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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay

internal const val COVER_SKELETON_DELAY_MS = 180L

internal suspend fun finishSkeleton(since: Long) {
    delay((300L - (SystemClock.uptimeMillis() - since)).coerceAtLeast(0L))
}

/** 封面命中缓存时直接出图；仅慢请求显示占位。 */
@Composable
internal fun rememberCoverSkeleton(url: String?, loading: Boolean): Boolean {
    var since by remember(url) { mutableStateOf<Long?>(null) }
    LaunchedEffect(url, loading) {
        if (loading && since == null) {
            delay(COVER_SKELETON_DELAY_MS)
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

/** 骨架↔内容切换：统一短淡入淡出，消除硬切造成的视觉跳动。 */
@Composable
fun SkeletonCrossfade(
    visible: Boolean,
    modifier: Modifier = Modifier,
    skeleton: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Crossfade(
        targetState = visible,
        animationSpec = if (MeloraAppearance.isEInk) snap() else tween(durationMillis = 220),
        label = "skeletonSwap",
        modifier = modifier,
    ) { showSkeleton ->
        if (showSkeleton) WithSkeletonPulse(skeleton) else content()
    }
}

/**
 * 歌曲列表骨架：与 OnlineSongRow 同构。
 * 封面 42dp、文字两行、右侧更多按钮的触控位都保留，避免加载完布局跳动。
 */
@Composable
fun SkeletonSongList(
    modifier: Modifier = Modifier,
    rows: Int = 6,
    showMore: Boolean = true,
    rowSpacing: Dp = 0.dp,
    showDividers: Boolean = false,
    chapters: Boolean = false,
) = WithSkeletonPulse {
    val showCovers by LocalSongListState.current.showCovers
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        repeat(rows) { index ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 10.5.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showCovers) {
                    ShimmerBox(Modifier.size(42.dp), cornerRadius = 10.dp)
                    Spacer(Modifier.width(12.dp))
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    ShimmerTextLine(
                        placeholder = "歌曲标题占位",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        shimmerFraction = 0.52f,
                        shimmerHeight = 14.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ShimmerTextLine(
                        placeholder = "歌手名称占位",
                        fontSize = 12.sp,
                        shimmerFraction = 0.30f,
                        shimmerHeight = 11.dp,
                        cornerRadius = 5.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                    )
                }
                if (showMore) {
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
            if (showDividers && index < rows - 1) {
                HorizontalDivider(
                    color = DividerSoft,
                    thickness = 0.6.dp,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
        }
    }
}

/** 网格骨架：自适应列数，镜像 PlaylistGridCard / AudiobookGridCard。 */
@Composable
fun SkeletonGrid(
    modifier: Modifier = Modifier,
    columns: Int = 2,
    cards: Int = columns * 2,
    spacing: Dp = 12.dp,
) = WithSkeletonPulse {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        val rows = (cards + columns - 1) / columns
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                repeat(columns) { SkeletonGridCard(Modifier.weight(1f)) }
            }
        }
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
