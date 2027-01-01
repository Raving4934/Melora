package com.leyu.melora.ui.player

import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.windowLayout
import android.animation.ValueAnimator
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.MotionDurationScale
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** 音乐节奏按真实时间推进。只有启用动效时才在自动跟随、旋转等局部使用。 */
internal object MusicMotionScale : MotionDurationScale {
    override val scaleFactor = 1f
}

@Composable
internal fun rememberPlayerMotionScale(): Float =
    rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor
        ?: if (ValueAnimator.areAnimatorsEnabled()) 1f else 0f

/** 播放面板、翻页与队列共用吸附节奏，保留手势速度但避免硬弹簧的急冲。 */
internal val PlayerPageSnapSpec = spring<Float>(
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = 1f,
)

// Pager 的手势吸附使用固定时间轴，点击翻页已跟随系统时钟，只给手势换算一次。
@Composable
internal fun rememberPlayerPagerSnapSpec(): AnimationSpec<Float> {
    val scale = rememberPlayerMotionScale()
    val eInk = MeloraAppearance.isEInk
    return remember(scale, eInk) {
        when {
            eInk || scale <= 0f -> snap()
            scale == 1f -> PlayerPageSnapSpec
            else -> spring(
                stiffness = Spring.StiffnessMediumLow / (scale * scale),
                visibilityThreshold = 1f,
            )
        }
    }
}

/** 全屏正文在收起前20%行程内退出，避免控件随封面滑进迷你条。 */
internal const val PlayerContentFadeStart = 0.8f

/** 迷你控件只在靠近收起端时显示。 */
internal const val PlayerMiniFadeEnd = 0.16f
internal val MiniPlayerContentHeight = 64.dp
internal val DesktopMiniPlayerHeight = 72.dp
internal val BottomBarCorner = 18.dp

// 上探区域属于播放层的触控范围，页面内容可延伸到它下方的底色边缘。
internal fun miniPlayerCoverInset(bottomMode: Boolean, desktopMiniBar: Boolean): Dp =
    if (bottomMode && !desktopMiniBar) 10.dp else 0.dp

@Composable
internal fun miniPlayerHeight(width: Dp, height: Dp, bottomMode: Boolean): Dp = when {
    playerUsesDesktopMiniBar(width.value, height.value) -> DesktopMiniPlayerHeight
    !bottomMode -> MiniPlayerContentHeight
    else -> with(LocalDensity.current) {
        maxOf(MiniPlayerContentHeight, 22.sp.toDp() + 18.sp.toDp() + 22.dp)
    }
}

internal enum class PlayerSheetAnchor { Collapsed, Expanded }

internal enum class PlayerSheetBackAction { PassThrough, Consume, ReturnToPlayer, Collapse }

internal enum class PlayerSheetTransition { Expand, OpenQueue, ReturnToPlayer, Collapse }

/** 只有迷你条完全归位才把返回交还底页，不能复用视觉上的展开/收起阈值。 */
internal fun playerSheetBackAction(
    settled: PlayerSheetAnchor,
    target: PlayerSheetAnchor,
    progress: Float,
    animationRunning: Boolean = false,
    transition: PlayerSheetTransition? = null,
    queueReturnTarget: PlayerSheetAnchor? = null,
): PlayerSheetBackAction = when {
    transition == PlayerSheetTransition.Collapse || transition == PlayerSheetTransition.ReturnToPlayer ->
        PlayerSheetBackAction.Consume
    transition == PlayerSheetTransition.OpenQueue && queueReturnTarget == PlayerSheetAnchor.Expanded ->
        PlayerSheetBackAction.ReturnToPlayer
    transition != null -> PlayerSheetBackAction.Collapse
    animationRunning && target == PlayerSheetAnchor.Collapsed -> PlayerSheetBackAction.Consume
    settled == PlayerSheetAnchor.Collapsed && target == PlayerSheetAnchor.Collapsed && progress <= 0f ->
        PlayerSheetBackAction.PassThrough
    progress >= 0.99f && queueReturnTarget == PlayerSheetAnchor.Expanded -> PlayerSheetBackAction.ReturnToPlayer
    else -> PlayerSheetBackAction.Collapse
}

/** 到达收起终点才释放详情，轻拖回弹或队列翻页都不是退出。 */
internal fun playerSheetIsCollapsed(settled: PlayerSheetAnchor, target: PlayerSheetAnchor, progress: Float): Boolean =
    settled == PlayerSheetAnchor.Collapsed && target == PlayerSheetAnchor.Collapsed && progress <= 0.001f

internal fun playerSheetProgress(offset: Float, travel: Float): Float =
    if (!offset.isFinite() || travel <= 0f) 0f else (1f - offset / travel).coerceIn(0f, 1f)

internal fun playerSheetTarget(
    offset: Float,
    travel: Float,
    velocity: Float,
    velocityThreshold: Float,
    settled: PlayerSheetAnchor,
): PlayerSheetAnchor = when {
    velocity > velocityThreshold -> PlayerSheetAnchor.Collapsed
    velocity < -velocityThreshold -> PlayerSheetAnchor.Expanded
    settled == PlayerSheetAnchor.Expanded && offset > travel * 0.35f -> PlayerSheetAnchor.Collapsed
    settled == PlayerSheetAnchor.Collapsed && offset < travel * 0.65f -> PlayerSheetAnchor.Expanded
    else -> settled
}

internal fun playerMotionPhase(progress: Float, start: Float, end: Float): Float {
    val value = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    return value * value * (3f - 2f * value)
}

/** 浅色迷你条展开为深色播放页时，底色从起步就跟随面板变暗，避免先放大一块白底。 */
internal fun playerBackdropAlpha(progress: Float, lightToDark: Boolean): Float =
    if (lightToDark) playerMotionPhase(progress, 0f, 0.5f)
    else playerMotionPhase(progress, PlayerMiniFadeEnd, PlayerContentFadeStart)

/** 收起最后两成行程内落下投影，反向拖动沿同一条曲线退场。 */
internal fun playerMiniShadowAlpha(progress: Float): Float = 1f - playerMotionPhase(progress, 0f, 0.2f)

/** 底部圆角始终位于屏幕外：保持可见轮廓，同时让通常尺寸走规则圆角裁切。 */
internal fun playerSheetShape(progress: Float, offset: Dp): RoundedCornerShape {
    val radius = 22.dp * playerMotionPhase(progress, 0f, 0.04f) * (1f - playerMotionPhase(progress, 0.85f, 1f))
    val bottom = minOf(radius, offset.coerceAtLeast(0.dp))
    return RoundedCornerShape(topStart = radius, topEnd = radius, bottomStart = bottom, bottomEnd = bottom)
}

internal fun playerUsesDesktopMiniBar(widthDp: Float, heightDp: Float): Boolean =
    windowLayout(widthDp.dp, heightDp.dp).wideContent

/** 两个端点都在Sheet局部坐标中；整层位移与封面插值合成一条连续轨迹。 */
internal fun playerArtworkBounds(mini: Rect, full: Rect, progress: Float): Rect =
    lerp(mini, full, progress.coerceIn(0f, 1f))

/** 展开窗口给歌词独立阅读栏；紧凑横屏仍保留原有手机布局。 */
internal fun playerUsesExpandedLayout(widthDp: Float, heightDp: Float): Boolean =
    widthDp >= 840f && heightDp >= 480f

/** 高度受限的矮宽横屏窗口（手机横屏、平板上下分屏、矮宽小窗与车机）统一使用紧凑横屏双栏。 */
internal fun playerUsesCompactLandscape(widthDp: Float, heightDp: Float): Boolean =
    !playerUsesExpandedLayout(widthDp, heightDp) && widthDp > heightDp && heightDp < 480f

/** 近方形小横屏把进度与控制移到两栏下方。按整窗判断，系统栏临时出现不切换布局。 */
internal fun playerUsesSharedTransport(widthDp: Float, heightDp: Float): Boolean =
    playerUsesCompactLandscape(widthDp, heightDp) && widthDp in 300f..<600f && widthDp <= heightDp * 1.55f

/** 展开大屏与紧凑横屏均使用双栏结构；中等宽度竖屏/方屏分屏仍保留单栏纵向布局。 */
internal fun playerUsesTwoPanes(widthDp: Float, heightDp: Float): Boolean =
    playerUsesExpandedLayout(widthDp, heightDp) || playerUsesCompactLandscape(widthDp, heightDp)

internal val ExpandedPlayerPanePadding = 24.dp
internal val ExpandedPlayerPaneGap = 32.dp
internal const val ExpandedPlayerArtworkWeight = 0.44f
internal val ExpandedPlayerArtworkMaxSide = 460.dp
internal val CompactLandscapeArtworkMaxSide = 152.dp
internal val LargePortraitPlayerStageWidth = 560.dp
internal val PlayerArtworkPreviewSide = 112.dp
private val PlayerPaneHorizontalInset = 22.dp

/** 按方形封面预留空间，切换样式只缩放框内的图。 */
internal fun playerCoverSlot(width: Dp, height: Dp, reserved: Dp): Dp =
    minOf(if (width >= 600.dp) 480.dp else width, (height - reserved).coerceAtLeast(0.dp))

/** 预览行高随字号变化，分屏按五、三、一整行收起，给封面和段间距留位。 */
internal fun portraitMiniLyricsHeight(paneHeight: Dp, line: Dp): Dp {
    val preferred = line * 5 + MiniLyricGap * 4
    val three = line * 3 + MiniLyricGap * 2
    return when {
        paneHeight >= preferred + 160.dp -> preferred
        paneHeight >= three + 120.dp -> three
        paneHeight >= line -> line
        else -> 0.dp
    }
}

/** 海报页先给两行曲目信息留位。短窗口仍需容纳五个按钮，足够宽时再让文字和进度条对齐封面。 */
internal data class PlayerPosterLayout(val side: Dp, val column: Dp, val gap: Dp, val reservedHeight: Dp)

internal fun Density.playerPosterLayout(width: Dp, height: Dp, heading: Dp): PlayerPosterLayout {
    // 五个 48dp 触控区之间各留 8dp。大字号再给曲名和时间留出更多宽度。
    val controlsWidth = 48.dp * 5 + 8.dp * 4
    val minimumColumn = (controlsWidth * fontScale).coerceIn(controlsWidth, 320.dp)
    val available = (height - heading).coerceAtLeast(0.dp)
    val reduction = ((width + 36.dp - available) / 2).coerceIn(0.dp, 8.dp)
    val gap = 20.dp - reduction + (available - minimumColumn - 20.dp).coerceIn(0.dp, reduction)
    val reserved = heading + gap + (16.dp - reduction)
    val side = playerCoverSlot(width, height, reserved)
    val column = side.coerceAtLeast(minimumColumn).coerceAtMost(width)
    return PlayerPosterLayout(side, column, gap, reserved)
}

internal fun playerCoverRadius(side: Dp): Int = (side.value * 0.052f).roundToInt().coerceIn(18, 26)

/** 按同一窗口普通和沉浸布局可展示的最大尺寸取样，切换面板状态不重启请求。 */
internal fun playerArtworkRequestSidePx(width: Dp, height: Dp, density: Density): Int {
    val coverSide = when {
        playerUsesExpandedLayout(width.value, height.value) -> minOf(
            (width - ExpandedPlayerPanePadding * 2 - ExpandedPlayerPaneGap) * ExpandedPlayerArtworkWeight,
            ExpandedPlayerArtworkMaxSide,
            height,
        )
        playerUsesCompactLandscape(width.value, height.value) -> maxOf(
            CompactLandscapeArtworkMaxSide,
            landscapeImmersiveLayout(width.value, height.value).coverSideDp.dp,
        )
        else -> {
            val stageWidth = if (width >= 600.dp) LargePortraitPlayerStageWidth else width
            minOf(stageWidth - PlayerPaneHorizontalInset * 2, height)
        }
    }
    val side = maxOf(coverSide, 48.dp, minOf(width / 3, PlayerArtworkPreviewSide))
    // 像素向上取整，窗口小幅调整能复用已有采样。
    val stepPx = 128
    return with(density) { ceil(side.toPx() / stepPx).toInt() * stepPx }
}

/** 翻页视口和单页始终等宽，内距只用于页内内容；横屏内侧由两栏间距负责。 */
internal fun playerPaneContentPadding(twoPanes: Boolean, controls: Boolean): PaddingValues = PaddingValues(
    start = if (twoPanes && controls) 0.dp else PlayerPaneHorizontalInset,
    end = if (twoPanes && !controls) 0.dp else PlayerPaneHorizontalInset,
)

/** 手机横屏隐藏状态栏后保留最低顶部呼吸留白，避免封面与歌词顶栏贴死屏幕上沿。 */
internal fun compactLandscapeTopInsetDp(systemTopInsetDp: Float, windowHeightDp: Float): Float {
    val minimum = if (windowHeightDp >= 350f) 16f else 8f
    return maxOf(systemTopInsetDp, minimum)
}

internal val CompactLandscapeHeadingGap = 16.dp

/** 设备入口与标题共用一列。保留至少半栏、五个完整汉字和字距，窄窗放不下小封面时再上下排列。 */
internal fun compactLandscapeInlineCoverLimit(paneWidth: Dp, titleSize: Dp): Dp? {
    val available = paneWidth - CompactLandscapeHeadingGap
    return minOf(available / 2, available - titleSize * 5.5f).takeIf { it >= 72.dp }
}

/**
 * 为手动上一首/下一首提供一个共享的、懒惰恢复的短时点击预算。
 * 时间只由调用方在真实点击时传入，因此不会排队、补发或启动计时任务。
 */
internal class PlayerSkipBurstGate(
    private val burstSize: Int = 3,
    private val cooldownMillis: Long = 600L,
) {
    private var remaining = burstSize
    private var lastTapAt: Long? = null

    init {
        require(burstSize > 0) { "burstSize must be positive" }
        require(cooldownMillis >= 0L) { "cooldownMillis must not be negative" }
    }

    internal fun tryAcquire(now: Long): Boolean {
        val previousTapAt = lastTapAt
        if (previousTapAt != null && now - previousTapAt >= cooldownMillis) {
            remaining = burstSize
        }

        // 拒绝点击也会更新时间戳，避免连续点击绕过冷却窗口。
        lastTapAt = now
        if (remaining == 0) return false

        remaining -= 1
        return true
    }
}

internal val LocalPlayerVerticalViewConfiguration = staticCompositionLocalOf<PlayerVerticalViewConfiguration?> { null }

/** 面板、队列和正文的纵向容器共用起手轨迹，子按钮仍使用系统阈值。 */
internal class PlayerVerticalViewConfiguration(private val base: ViewConfiguration) : ViewConfiguration by base {
    private var touchMotion = Offset.Zero

    override val touchSlop: Float
        get() {
            val slop = base.touchSlop
            // 保持明确竖滑的原阈值。横向分量接近纵向时，给翻页留最多 1.5 倍系统触摸容差。
            val ratio = abs(touchMotion.x) / maxOf(slop, abs(touchMotion.y))
            val extra = ((ratio - 0.6f) / 0.4f).coerceIn(0f, 1f)
            return slop * (3f + 1.5f * extra)
        }

    fun updateTouchMotion(motion: Offset) {
        touchMotion = motion
    }
}

@Composable
internal fun rememberPlayerVerticalViewConfiguration(): PlayerVerticalViewConfiguration {
    LocalPlayerVerticalViewConfiguration.current?.let { return it }
    val base = LocalViewConfiguration.current
    return remember(base) { PlayerVerticalViewConfiguration(base) }
}
