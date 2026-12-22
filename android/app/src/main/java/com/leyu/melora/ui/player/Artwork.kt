package com.leyu.melora.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.Stable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.Image as CoilImage
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.CoverRefresh
import coil3.size.Precision
import coil3.size.Scale
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.common.artworkRetryDelayMs
import com.leyu.melora.ui.common.isLoadableArtworkUri

// 沟槽与环境反光固定，中心标签随唱片转动，避免整层亮斑像贴纸一样旋转。
@Composable
fun VinylDisc(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val outerRadius = size.minDimension / 2f
        if (outerRadius <= 0f) return@Canvas
        val discRadius = outerRadius * 0.96f
        // 柔和环境投影，避免黑胶在浅色/深色背景上像平面贴纸
        drawCircle(
            Brush.radialGradient(
                0.84f to Color.Black.copy(alpha = 0.34f),
                0.95f to Color.Black.copy(alpha = 0.14f),
                1f to Color.Transparent,
                center = center,
                radius = outerRadius,
            ),
            outerRadius,
        )
        // 黑胶本体
        drawCircle(
            Brush.radialGradient(
                0f to Color(0xFF181A1F),
                0.55f to Color(0xFF111216),
                0.86f to Color(0xFF191B20),
                0.97f to Color(0xFF0E0F13),
                1f to Color(0xFF23252B),
                center = center,
                radius = discRadius,
            ),
            discRadius,
        )
        // 细密微沟槽：压低透明度并微调疏密，模拟真实音轨
        for (step in 46..93) {
            val alpha = when {
                step % 7 == 0 -> 0.042f
                step % 3 == 0 -> 0.028f
                else -> 0.015f
            }
            drawCircle(
                Color.White.copy(alpha = alpha),
                discRadius * step / 100f,
                style = Stroke(width = 0.45.dp.toPx()),
            )
        }
        // 只落在音轨环带上的柔和镜面反光（不盖住外缘与中心纸标）
        val grooveMidRadius = discRadius * 0.695f
        val grooveBandWidth = discRadius * 0.50f
        drawCircle(
            Brush.sweepGradient(
                0f to Color.Transparent,
                0.08f to Color.White.copy(alpha = 0.07f),
                0.18f to Color.Transparent,
                0.50f to Color.Transparent,
                0.58f to Color.White.copy(alpha = 0.055f),
                0.68f to Color.Transparent,
                1f to Color.Transparent,
            ),
            grooveMidRadius,
            style = Stroke(width = grooveBandWidth),
        )
        // 外圈微弱高光描边
        drawCircle(Color.White.copy(alpha = 0.12f), discRadius * 0.992f, style = Stroke(0.7.dp.toPx()))
        // 中心纸标卡口与内凹阴影（匹配 42% 中心封面比例）
        drawCircle(Color(0xFF0A0B0E), discRadius * 0.445f)
        drawCircle(Color.White.copy(alpha = 0.09f), discRadius * 0.432f, style = Stroke(0.8.dp.toPx()))
        drawCircle(Color(0xFF26282E), discRadius * 0.422f)
        drawCircle(Color(0xFF0C0D10), discRadius * 0.036f)
    }
}

private const val VinylRevolutionMillis = 24_000

internal fun vinylRotationRemainingMillis(angle: Float): Int =
    ((360f - angle.coerceIn(0f, 360f)) / 360f * VinylRevolutionMillis).roundToInt().coerceAtLeast(1)

/** 一个时钟供迷你封面、全屏封面和共享过渡层使用；暂停/后台保留角度，不做补转。 */
@Composable
internal fun rememberVinylRotation(playing: Boolean, style: PlayerCoverStyle): () -> Float {
    val angle = remember { Animatable(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val rotating = playing && rememberPlayerMotionScale() > 0f
    LaunchedEffect(rotating, style, lifecycle) {
        if (!rotating || style != PlayerCoverStyle.Vinyl) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(MusicMotionScale) {
                while (currentCoroutineContext().isActive) {
                    angle.animateTo(360f, tween(vinylRotationRemainingMillis(angle.value), easing = LinearEasing))
                    angle.snapTo(0f)
                }
            }
        }
    }
    return remember(angle) { { angle.value } }
}

private const val VinylTonearmParkedAngle = -45f
private val VinylTonearmSwingSpec = tween<Float>(520, easing = FastOutSlowInEasing)

/** 封面交接时两层从同一角度绘制。收起或关闭动画后直接同步停靠位置。 */
@Composable
internal fun rememberVinylTonearmAngle(
    playing: Boolean,
    motionEnabled: Boolean,
    recordChange: VinylRecordChange? = null,
): () -> Float {
    val target = if (playing) 4f else VinylTonearmParkedAngle
    val angle = remember { Animatable(target) }
    LaunchedEffect(target, motionEnabled) {
        if (angle.value == target) return@LaunchedEffect
        if (motionEnabled) angle.animateTo(target, VinylTonearmSwingSpec) else angle.snapTo(target)
    }
    return remember(angle, recordChange) {
        {
            val playbackAngle = angle.value
            playbackAngle + (VinylTonearmParkedAngle - playbackAngle) * (recordChange?.armLift ?: 0f)
        }
    }
}

/** 封面几何、标签和歌词共享节奏，快速换目标时从当前显示值继续。 */
internal val PlayerCoverMorphSpec = tween<Float>(280, easing = FastOutSlowInEasing)

internal fun artworkRestingRotation(angle: Float): Float = -((angle + 180f) % 360f - 180f)

internal enum class NowPlayingArtworkShape {
    Rounded,
    Circle,
}

internal fun nowPlayingArtworkShape(style: PlayerCoverStyle): NowPlayingArtworkShape = when (style) {
    PlayerCoverStyle.Default -> NowPlayingArtworkShape.Rounded
    PlayerCoverStyle.Circle,
    PlayerCoverStyle.Vinyl -> NowPlayingArtworkShape.Circle
}

/**
 * Player artwork renderer shared by the mini bar, full cover page and the shared morph layer.
 * Vinyl reuses the same disc background and keeps the same circular clip at both endpoints.
 */
@Composable
internal fun NowPlayingArtwork(
    artwork: PlayerArtwork,
    style: PlayerCoverStyle,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 18,
    rotationDegrees: () -> Float = { 0f },
    motionEnabled: Boolean = true,
    tonearmAngle: (() -> Float)? = null,
    tonearmAlpha: () -> Float = { 1f },
    frameCornerRadius: (() -> Dp)? = null,
    recordChange: VinylRecordChange? = null,
    miniShadowAlpha: (() -> Float)? = null,
) {
    val roundness = animateFloatAsState(
        if (nowPlayingArtworkShape(style) == NowPlayingArtworkShape.Circle) 1f else 0f,
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverRoundness",
    )
    val vinyl = animateFloatAsState(if (style == PlayerCoverStyle.Vinyl) 1f else 0f,
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverVinyl")
    val rotationAlignment = animateFloatAsState(
        if (style == PlayerCoverStyle.Vinyl) 0f else artworkRestingRotation(rotationDegrees()),
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverRotationAlignment",
    )
    val record = recordChange?.takeIf { style == PlayerCoverStyle.Vinyl }
    val discMotion = if (record == null) Modifier else Modifier.graphicsLayer {
        val scale = record.scale
        scaleX = scale
        scaleY = scale
    }
    fun GraphicsLayerScope.coverShape(radius: Dp = cornerRadius.dp) = RoundedCornerShape(
        radius * (1f - roundness.value) + (size.minDimension / (2f * density)).dp * roundness.value,
    )
    // 投影与转场裁切共用外轮廓，黑胶盘面自带柔光，外阴影再减弱一级。
    val shadow = if (miniShadowAlpha != null && artwork.hasImage && !MeloraAppearance.isEInk) Modifier.graphicsLayer {
        val strength = miniShadowAlpha()
        shadowElevation = (3f - vinyl.value).dp.toPx() * strength
        ambientShadowColor = Color.Black.copy(alpha = strength * (0.75f + 0.25f * roundness.value))
        spotShadowColor = ambientShadowColor
        shape = coverShape(frameCornerRadius?.invoke() ?: cornerRadius.dp)
    } else Modifier
    Box(modifier.then(shadow)) {
        val showVinyl = style == PlayerCoverStyle.Vinyl || vinyl.value > 0f
        Box(Modifier.fillMaxSize().then(discMotion), contentAlignment = Alignment.Center) {
            if (showVinyl) {
                VinylDisc(Modifier.fillMaxSize().graphicsLayer { alpha = vinyl.value })
            }
            // 封面的外轮廓裁切只作用于图片；盘面和唱臂各有自己的绘制范围。
            val frameClip = if (frameCornerRadius == null) Modifier else Modifier.graphicsLayer {
                shape = coverShape(frameCornerRadius())
                clip = true
            }
            // 同一张已加载图片只改变裁切和变换，切换封面样式时继续使用原图。
            val artworkModifier = Modifier.fillMaxSize().then(frameClip).graphicsLayer {
                val scale = 1f - vinyl.value * 0.595f
                scaleX = scale
                scaleY = scale
                rotationZ = rotationDegrees() + rotationAlignment.value
                shape = coverShape()
                clip = true
            }
            artwork.Draw(artworkModifier, style)
            if (showVinyl) {
                Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = vinyl.value }) {
                    val radius = size.minDimension / 2f
                    drawCircle(Color.Black.copy(alpha = 0.42f), radius * 0.052f)
                    drawCircle(Color(0xFFD6D8DD).copy(alpha = 0.82f), radius * 0.036f, style = Stroke(1.1.dp.toPx()))
                    drawCircle(Color(0xFF121317), radius * 0.031f)
                }
            }
        }
        if (showVinyl && tonearmAngle != null) {
            Canvas(Modifier.matchParentSize().graphicsLayer { alpha = vinyl.value * tonearmAlpha() }) {
                drawVinylTonearm(tonearmAngle())
            }
        }
    }
}

private fun DrawScope.drawVinylTonearm(angle: Float) {
    val side = size.minDimension
    if (side <= 0f) return

    // 盘片、臂杆、描边与阴影均按同一边长缩放。停靠针尖越过唱片边缘，整条摆动仍留在封面范围内。
    val pivot = center + Offset(0.30f, -0.436f) * side
    val armRadians = angle * PI / 180.0
    val sine = sin(armRadians).toFloat()
    val cosine = cos(armRadians).toFloat()
    fun point(x: Float, y: Float) = pivot + Offset(x * cosine - y * sine, x * sine + y * cosine) * side

    val elbow = point(0.02f, 0.176f)
    val tip = point(0.006f, 0.235f)
    val shadowOffset = Offset(0.003f, 0.009f) * side
    val shadow = Color.Black.copy(alpha = 0.22f)
    drawLine(shadow, pivot + shadowOffset, elbow + shadowOffset, 0.013f * side, StrokeCap.Round)
    drawLine(shadow, elbow + shadowOffset, tip + shadowOffset, 0.017f * side, StrokeCap.Round)
    drawLine(Color(0xFFE2E4E9), pivot, elbow, 0.0105f * side, StrokeCap.Round)
    drawLine(Color(0xFF9EA4AE), pivot, elbow, 0.004f * side, StrokeCap.Round)
    drawLine(Color(0xFF2B2E35), elbow, tip, 0.020f * side, StrokeCap.Round)
    drawLine(
        color = Color(0xFFD5D8DF),
        start = (elbow + tip) / 2f,
        end = tip,
        strokeWidth = 0.006f * side,
        cap = StrokeCap.Round,
    )

    // 固定轴座
    val baseRadius = side * 0.044f
    drawCircle(Color.Black.copy(alpha = 0.24f), baseRadius * 1.12f, center = pivot)
    drawCircle(Color(0xFFD8DBE2), baseRadius, center = pivot)
    drawCircle(Color(0xFF2A2D34), baseRadius * 0.62f, center = pivot)
    drawCircle(Color(0xFFAEB4BE), baseRadius * 0.24f, center = pivot)
}

private const val PreviousTrackArtworkHoldMs = 450L
private const val ArtworkReleaseMs = 120

private data class ArtworkResult(val image: CoilImage?)

private sealed interface ArtworkLayer {
    val opacity: () -> Float

    data class Cover(val image: CoilImage, override val opacity: () -> Float) : ArtworkLayer
    data class Group(val layers: List<ArtworkLayer>, override val opacity: () -> Float) : ArtworkLayer

    fun withOpacity(alpha: Float): ArtworkLayer = when (this) {
        is Cover -> copy(opacity = { alpha })
        is Group -> copy(opacity = { alpha })
    }
}

private const val MaxArtworkLayers = 6
private const val MinArtworkAlpha = 1f / 255f

private fun List<ArtworkLayer>.imageAlpha(): Float = 1f - fold(1f) { remaining, layer ->
    val content = if (layer is ArtworkLayer.Group) layer.layers.imageAlpha() else 1f
    remaining * (1f - content * layer.opacity())
}

private fun freezeArtworkLayers(layers: List<ArtworkLayer>, limit: Int): List<ArtworkLayer> {
    // 超出预算时保留下方底图和当前贡献最大的几层；普通交接完整保留画面。
    val weights = linkedMapOf<ArtworkLayer.Cover, Float>()
    fun collectWeights(layers: List<ArtworkLayer>, weight: Float): Float {
        var uncovered = 1f
        for (layer in layers.asReversed()) {
            val alpha = layer.opacity()
            val contribution = weight * uncovered * alpha
            val coverage = when (layer) {
                is ArtworkLayer.Cover -> {
                    if (alpha >= MinArtworkAlpha) weights[layer] = contribution
                    1f
                }
                is ArtworkLayer.Group -> collectWeights(layer.layers, contribution)
            }
            uncovered *= 1f - coverage * alpha
        }
        return 1f - uncovered
    }
    collectWeights(layers, 1f)
    val retained = if (weights.size <= limit) weights.keys else {
        val bottom = weights.keys.last()
        weights.entries.filter { it.key != bottom }.sortedByDescending { it.value }
            .take(limit - 1).mapTo(mutableSetOf(bottom)) { it.key }
    }
    fun freeze(layers: List<ArtworkLayer>): List<ArtworkLayer> = layers.mapNotNull { layer ->
        val alpha = layer.opacity()
        if (alpha < MinArtworkAlpha) return@mapNotNull null
        when (layer) {
            is ArtworkLayer.Cover -> layer.takeIf { it in retained }?.withOpacity(alpha)
            is ArtworkLayer.Group -> {
                val children = freeze(layer.layers)
                when (children.size) {
                    0 -> null
                    1 -> children.single().let { it.withOpacity(it.opacity() * alpha) }
                    else -> layer.copy(layers = children, opacity = { alpha })
                }
            }
        }
    }
    return freeze(layers)
}

@Stable
internal class PlayerArtwork(val darkness: () -> Float) {
    private data class Frame(
        val layers: List<ArtworkLayer> = emptyList(),
        val showsPlaceholder: Boolean = true,
        val showsNote: Boolean = false,
    )

    private var frame by mutableStateOf(Frame())
    val hasImage: Boolean get() = frame.layers.isNotEmpty()
    val imageAlpha: Float get() = frame.layers.imageAlpha()
    val showsNote: Boolean get() = frame.showsNote

    fun show(image: CoilImage?, showsNote: Boolean = false) {
        frame = if (image == null) Frame(showsNote = showsNote)
        else Frame(listOf(ArtworkLayer.Cover(image) { 1f }), showsPlaceholder = false)
    }

    suspend fun fadeTo(image: CoilImage, isCurrent: () -> Boolean) {
        val previous = frame.layers.lastOrNull() as? ArtworkLayer.Cover
        val sameCover = previous?.takeIf { it.image === image }
        val start = sameCover?.opacity?.invoke() ?: 0f
        if (start == 1f) {
            show(image)
            return
        }
        val opacity = Animatable(start)
        // 快速切歌保留屏上已混合的画面，并立即交给新图继续淡入。
        val base = if (sameCover != null) frame.layers.dropLast(1) else frame.layers
        val transition = frame.copy(
            layers = freezeArtworkLayers(base, MaxArtworkLayers - 1) + ArtworkLayer.Cover(image) { opacity.value },
        )
        frame = transition
        opacity.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
        if (frame === transition && isCurrent()) show(image)
    }

    suspend fun fadeOut(duration: Int, showsNote: Boolean) {
        val opacity = Animatable(1f)
        // 淡出的是整组混合后的封面，避免露出原来被上层遮住的颜色。
        frame = Frame(
            layers = listOf(ArtworkLayer.Group(freezeArtworkLayers(frame.layers, MaxArtworkLayers)) { opacity.value }),
            showsNote = showsNote,
        )
        withTimeoutOrNull(duration.toLong()) {
            withContext(MusicMotionScale) { opacity.animateTo(0f, tween(duration)) }
        }
    }

    @Composable
    fun Draw(modifier: Modifier, style: PlayerCoverStyle) {
        Box(modifier, contentAlignment = Alignment.Center) {
            if (frame.showsPlaceholder) {
                if (style == PlayerCoverStyle.Vinyl) {
                    Box(
                        Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF1E2128), Color(0xFF14161A)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        VinylDisc(Modifier.fillMaxWidth(0.88f).aspectRatio(1f))
                    }
                } else if (frame.showsNote) {
                    val ink = MeloraAppearance.isEInk
                    Icon(rememberVectorPainter(DuotoneIcons.Song), {
                        if (ink) EInkPlayerColors.textSecondary
                        else lerp(LightPlayerColors.textPrimary, DarkPlayerColors.textPrimary, darkness()).copy(alpha = 0.56f)
                    }, null, Modifier.fillMaxSize(0.28f))
                }
            }
            frame.layers.forEach { it.Draw(Modifier.matchParentSize()) }
        }
    }
}

@Composable
private fun ArtworkLayer.Draw(modifier: Modifier) {
    val layer = modifier.graphicsLayer { alpha = opacity() }
    when (this) {
        is ArtworkLayer.Cover -> {
            val context = LocalContext.current
            Image(remember(image, context) { image.asPainter(context) }, null, layer, contentScale = ContentScale.Crop)
        }
        is ArtworkLayer.Group -> Box(layer) {
            layers.forEach { it.Draw(Modifier.matchParentSize()) }
        }
    }
}

@Composable
internal fun rememberPlayerArtwork(
    url: String?,
    uid: String,
    sizePx: Int,
    retryOnError: Boolean,
    motionEnabled: Boolean,
    darkness: () -> Float,
    recordChange: VinylRecordChange? = null,
): PlayerArtwork {
    val context = LocalContext.current
    val currentDarkness by rememberUpdatedState(darkness)
    val artwork = remember { PlayerArtwork { currentDarkness() } }
    val source = url?.takeIf(::isLoadableArtworkUri)
    val request = remember(context, source, sizePx) {
        source?.takeIf { sizePx > 0 }?.let {
            ImageRequest.Builder(context).data(it).size(sizePx).scale(Scale.FILL)
                .precision(Precision.INEXACT).build()
        }
    }
    val result = remember(source, request) {
        mutableStateOf(if (source == null) ArtworkResult(null) else null)
    }
    var attempt by remember(request) { mutableIntStateOf(0) }
    val retryDelay = artworkRetryDelayMs(attempt)
    LaunchedEffect(request, attempt) {
        if (request == null) return@LaunchedEffect
        val loader = SingletonImageLoader.get(context)
        val loaded = loader.execute(request) as? SuccessResult
        result.value = ArtworkResult(loaded?.image)
        if (loaded != null && CoverRefresh.shared.refreshIfStale(loader, loaded, CoverKind.Song)) {
            val fresh = loader.execute(request) as? SuccessResult ?: return@LaunchedEffect
            result.value = ArtworkResult(fresh.image)
        }
    }
    if (retryOnError && request != null) {
        LaunchedEffect(request, uid) {
            // 重新展开后允许已耗尽预算的封面重新请求。
            if (artworkRetryDelayMs(attempt) == null && result.value?.let { it.image == null } == true) {
                result.value = null
                attempt = 0
            }
        }
        if (retryDelay != null && result.value?.let { it.image == null } == true) {
            LaunchedEffect(request, attempt) {
                delay(retryDelay)
                result.value = null
                attempt++
            }
        }
    }

    val motionScale = rememberPlayerMotionScale()
    val animate = motionEnabled && motionScale > 0f
    val currentUid by rememberUpdatedState(uid)
    val activeResult = result.value?.takeIf {
        (recordChange == null || recordChange.displayedArtwork == url) &&
            (it.image != null || request == null || !retryOnError || retryDelay == null)
    }
    var coverUid by remember { mutableStateOf<String?>(null) }
    // 空地址可能只是内嵌封面尚未回填。连续跳过缺图曲目共用一个等待窗口。
    val missing by rememberUpdatedState(activeResult != null && activeResult.image == null)
    val holding = coverUid != null && (coverUid != uid || missing)
    val releasePending = holding || (missing && !artwork.showsNote)
    val releaseDuration by rememberUpdatedState(
        if (animate && recordChange == null) (ArtworkReleaseMs * motionScale.coerceAtMost(1f)).roundToInt() else 0,
    )
    val target by rememberUpdatedState(activeResult?.image)
    LaunchedEffect(releasePending) {
        if (!releasePending) return@LaunchedEffect
        val fadeMillis = if (artwork.hasImage) releaseDuration else 0
        delay(PreviousTrackArtworkHoldMs - fadeMillis)
        if (target != null) return@LaunchedEffect
        if (fadeMillis > 0 && releaseDuration > 0) artwork.fadeOut(fadeMillis, missing)
        else delay(fadeMillis.toLong())
        if (target != null || (coverUid == currentUid && !missing)) return@LaunchedEffect
        artwork.show(null, showsNote = missing)
        coverUid = null
    }

    LaunchedEffect(animate) {
        // 同曲换地址时继续显示正在淡入的封面，下一首或确认缺图时取消旧淡入。
        snapshotFlow { Triple(currentUid, target, missing) }
            .filter { (owner, image, isMissing) -> image != null || owner != coverUid || isMissing }
            .collectLatest { (owner, image) ->
                if (image == null || currentUid != owner || target !== image) return@collectLatest
                coverUid = owner
                if (animate) artwork.fadeTo(image) { currentUid == owner && (target == null || target === image) }
                else artwork.show(image)
            }
    }
    return artwork
}
