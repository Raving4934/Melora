package com.leyu.melora.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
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
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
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

private const val VinylDiscFraction = 0.96f
private const val VinylLabelFraction = 0.62f

// 反光和沟槽固定在盘面，只有中央封面随播放旋转。
@Composable
private fun VinylDisc(modifier: Modifier) {
    val ink = MeloraAppearance.isEInk
    Canvas(modifier) {
        val outer = size.minDimension / 2f
        if (outer <= 0f) return@Canvas
        val radius = outer * VinylDiscFraction
        val label = radius * VinylLabelFraction
        if (ink) {
            drawCircle(Color.Black, radius)
            drawCircle(Color.DarkGray, label)
            return@Canvas
        }

        drawCircle(
            Brush.radialGradient(
                0.94f to Color.Black.copy(alpha = 0.22f),
                1f to Color.Transparent,
                center = center, radius = outer,
            ),
            outer,
        )
        drawCircle(
            Brush.radialGradient(
                VinylLabelFraction to Color(0xFF111216),
                0.84f to Color(0xFF1B1D21),
                0.96f to Color(0xFF15171B),
                0.98f to Color(0xFF0D0E11),
                1f to Color(0xFF26282C),
                center = center, radius = radius,
            ),
            radius,
        )

        val inner = label + radius * 0.036f
        val width = radius * 0.96f - inner
        val clear = Color.White.copy(alpha = 0f)
        val soft = Color.White.copy(alpha = 0.06f)
        drawCircle(
            Brush.sweepGradient(
                0f to clear, 0.065f to soft, 0.10f to Color.White.copy(alpha = 0.14f),
                0.135f to soft, 0.205f to clear,
                0.5f to clear, 0.565f to soft, 0.60f to Color.White.copy(alpha = 0.18f),
                0.635f to soft, 0.705f to clear, 1f to clear,
            ),
            inner + width / 2f, style = Stroke(width),
        )
        // 小封面降低沟槽密度，避免缩小后纹路粘连。
        val grooves = (width / 2.5f).toInt().coerceIn(1, 48)
        val step = width / grooves
        val stroke = Stroke((step * 0.36f).coerceAtMost(0.6.dp.toPx()))
        for (i in 1 until grooves) {
            val color = if (i % 11 == 0) Color.Black.copy(alpha = 0.38f)
                else Color.White.copy(alpha = 0.055f)
            drawCircle(color, inner + i * step, style = stroke)
        }
        val rim = Stroke((radius * 0.004f).coerceAtMost(0.8.dp.toPx()))
        drawCircle(Color.White.copy(alpha = 0.15f), radius * 0.992f, style = rim)
        drawCircle(Color(0xFF0B0C0F), inner)
        drawCircle(Color.White.copy(alpha = 0.11f), label + radius * 0.022f, style = rim)
        drawCircle(Color(0xFF24262B), label)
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
    PlayerCoverStyle.FluidGlow,
    PlayerCoverStyle.LiquidPlanet,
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
    frameCornerRadius: (() -> Dp)? = null,
    recordChange: VinylRecordChange? = null,
    miniShadowAlpha: (() -> Float)? = null,
    fluidMotion: FluidMotion? = null,
    fluidOverlay: (@Composable (FluidLens) -> Unit)? = null,
    fluidReveal: () -> Float = { 1f },
) {
    val roundness = animateFloatAsState(
        if (nowPlayingArtworkShape(style) == NowPlayingArtworkShape.Circle) 1f else 0f,
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverRoundness",
    )
    val vinyl = animateFloatAsState(if (style == PlayerCoverStyle.Vinyl) 1f else 0f,
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverVinyl")
    val glow = animateFloatAsState(if (style == PlayerCoverStyle.FluidGlow) 1f else 0f,
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverGlow")
    val planet = animateFloatAsState(if (style == PlayerCoverStyle.LiquidPlanet) 1f else 0f,
        if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverPlanet")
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
    Box(modifier.then(shadow).then(discMotion), contentAlignment = Alignment.Center) {
        if (style == PlayerCoverStyle.Vinyl || vinyl.value > 0f) {
            VinylDisc(Modifier.fillMaxSize().graphicsLayer { alpha = vinyl.value })
        }
        val glowLens = if (style == PlayerCoverStyle.FluidGlow || glow.value > 0f) {
            remember(fluidMotion, fluidReveal) { FluidLens(fluidMotion, glow = true) { glow.value * fluidReveal() } }
        } else null
        if (glowLens != null) FluidGlow(artwork, glowLens)
        val planetLens = if (style == PlayerCoverStyle.LiquidPlanet || planet.value > 0f) {
            remember(fluidMotion, fluidReveal) { FluidLens(fluidMotion, glow = false) { planet.value * fluidReveal() } }
        } else null
        // 转场裁切只作用于封面，保留盘面外缘的柔光。
        val frameClip = if (frameCornerRadius == null) Modifier else Modifier.graphicsLayer {
            shape = coverShape(frameCornerRadius())
            clip = true
        }
        // 同一张已加载图片只改变裁切和变换，切换封面样式时继续使用原图。
        val artworkModifier = Modifier.fillMaxSize().then(frameClip).graphicsLayer {
            val scale = 1f - vinyl.value * (1f - VinylDiscFraction * VinylLabelFraction) -
                glow.value * fluidReveal() * (1f - GlowCore)
            scaleX = scale
            scaleY = scale
            rotationZ = rotationDegrees() + rotationAlignment.value
            shape = coverShape()
            clip = true
        }
        val surface = if (planetLens == null) artworkModifier else {
            artworkModifier.planetSurface(planetLens, MeloraAppearance.isEInk) { roundness.value }
        }
        artwork.Draw(surface, style, planetLens)
        // 光晕的丝带在照片后面，进度需跨过照片与丝带的交界，不能一起被裁切。
        if (fluidOverlay != null && style.isFluid) {
            val lens = if (style == PlayerCoverStyle.FluidGlow) glowLens else planetLens
            if (lens != null) fluidOverlay(lens)
        }
    }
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
internal class PlayerArtwork(
    val backdrop: () -> PlayerBackdropCacheEntry? = { null },
    val darkness: () -> Float,
) {
    private data class Frame(
        val layers: List<ArtworkLayer> = emptyList(),
        val showsNote: Boolean = false,
    )

    private var frame by mutableStateOf(Frame())
    val hasImage: Boolean get() = frame.layers.isNotEmpty()
    val imageAlpha: Float get() = frame.layers.imageAlpha()
    val showsNote: Boolean get() = frame.showsNote

    fun show(image: CoilImage?, showsNote: Boolean = false) {
        frame = if (image == null) Frame(showsNote = showsNote)
        else Frame(listOf(ArtworkLayer.Cover(image) { 1f }))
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
    fun Draw(modifier: Modifier, style: PlayerCoverStyle, lens: FluidLens? = null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            if (frame.showsNote) {
                val ink = MeloraAppearance.isEInk
                Icon(rememberVectorPainter(DuotoneIcons.Song), {
                    when {
                        style == PlayerCoverStyle.Vinyl -> Color.White.copy(alpha = 0.72f)
                        ink -> EInkPlayerColors.textSecondary
                        else -> lerp(LightPlayerColors.textPrimary, DarkPlayerColors.textPrimary, darkness()).copy(alpha = 0.56f)
                    }
                }, null, Modifier.fillMaxSize(0.28f))
            }
            frame.layers.forEach { it.Draw(Modifier.matchParentSize(), lens) }
        }
    }
}

@Composable
private fun ArtworkLayer.Draw(modifier: Modifier, lens: FluidLens?) {
    val layer = modifier.graphicsLayer { alpha = opacity() }
    when (this) {
        is ArtworkLayer.Cover -> {
            if (lens != null && image is BitmapImage) {
                PlanetImage(image.bitmap, lens, layer)
            } else {
                val context = LocalContext.current
                Image(remember(image, context) { image.asPainter(context) }, null, layer, contentScale = ContentScale.Crop)
            }
        }
        is ArtworkLayer.Group -> Box(layer) {
            layers.forEach { it.Draw(Modifier.matchParentSize(), lens) }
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
    backdrop: PlayerBackdropCacheEntry? = null,
    onLoadFailure: suspend (String) -> Unit = {},
): PlayerArtwork {
    val context = LocalContext.current
    val currentDarkness by rememberUpdatedState(darkness)
    val currentBackdrop by rememberUpdatedState(backdrop)
    val onFailed by rememberUpdatedState(onLoadFailure)
    val retryAllowed by rememberUpdatedState(retryOnError)
    val artwork = remember { PlayerArtwork({ currentBackdrop }) { currentDarkness() } }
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
        if (loaded == null && (!retryAllowed || retryDelay == null)) onFailed(request.data.toString())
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
