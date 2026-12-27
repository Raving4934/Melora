package com.leyu.melora.ui.player

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.core.graphics.get
import com.leyu.melora.playback.CoverPulse
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.isActive
import kotlin.math.exp

private const val RestSeconds = 0.32f
private val Silence = FloatArray(4)

/** 播放页与收起转场共用同一帧。只在绘制阶段读取时间，暂停时保留当前轮廓。 */
@Stable
internal class FluidMotion {
    var seconds by mutableFloatStateOf(RestSeconds)
        private set
    val levels = FloatArray(4)
    private val sample = FloatArray(4)

    fun advance(dt: Float) {
        CoverPulse.sample(sample)
        val attack = 1f - exp(-dt / 0.035f)
        val release = 1f - exp(-dt / 0.115f)
        for (i in levels.indices) {
            val delta = sample[i] - levels[i]
            levels[i] += delta * if (delta > 0) attack else release
        }
        seconds = (seconds + dt) % FluidPeriodSeconds
    }
}

@Composable
internal fun rememberFluidMotion(active: Boolean): FluidMotion {
    val motion = remember { FluidMotion() }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        val unsubscribe = CoverPulse.subscribe()
        try {
            var last = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                val delta = now - last
                // 高刷新率屏幕限制绘制频率，掉帧/恢复时不补转。
                if (delta < 12_000_000L) continue
                motion.advance(delta.coerceAtMost(50_000_000L) / 1_000_000_000f)
                last = now
            }
        } finally {
            unsubscribe()
        }
    }
    return motion
}

// 用播放背景已解码的小图取一深一浅两个色相，不读取硬件封面或另发图片请求。
private fun glowColors(entry: PlayerBackdropCacheEntry?): Pair<Color, Color> {
    val bitmap = entry?.bitmap ?: return Color(0xff4c94b6) to Color(0xffffb481)
    var dark = entry.representativeColor ?: Color(bitmap[bitmap.width / 2, bitmap.height / 2])
    var light = dark
    var low = dark.luminance()
    var high = low
    for (i in 0 until 5) for (j in 0 until 5) {
        val color = Color(bitmap[(i * 2 + 1) * bitmap.width / 10, (j * 2 + 1) * bitmap.height / 10])
        val luminance = color.luminance()
        if (luminance < low) { dark = color; low = luminance }
        if (luminance > high) { light = color; high = luminance }
    }
    // 背景已经模糊，直接混合明暗两端很容易变成灰色。在保留色相的同时拉开色阶。
    fun tone(color: Color, peak: Float, fallback: Color): Color {
        val max = maxOf(color.red, color.green, color.blue)
        val contrast = max - minOf(color.red, color.green, color.blue)
        val gain = 0.46f / contrast.coerceAtLeast(0.08f)
        fun channel(value: Float) = peak - (max - value) * gain
        val pigment = Color(channel(color.red), channel(color.green), channel(color.blue))
        return lerp(fallback, pigment, (contrast * 4f).coerceAtMost(0.85f))
    }
    return tone(dark, 0.81f, Color(0xff6995b3)) to tone(light, 1f, Color(0xffffb281))
}

private fun Path.contour(radius: Float, edge: FloatArray, amount: Float = 1f, base: Float = 1f, blend: FloatArray? = null) {
    rewind()
    for (i in edge.indices) {
        val r = radius * if (blend == null) base + amount * (edge[i] - base)
            else edge[i] * 0.67f + blend[i] * 0.33f
        val x = radius + fluidX[i] * r
        val y = radius + fluidY[i] * r
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** 相互穿插的透明色层只在照片外侧律动，中心的封面保持清晰。 */
@Composable
internal fun FluidGlow(
    artwork: PlayerArtwork,
    lens: FluidLens,
) {
    val ink = MeloraAppearance.isEInk
    val backdrop = if (ink) null else artwork.backdrop()
    val colors = remember(backdrop) { glowColors(backdrop) }
    val cool = animateColorAsState(colors.first, tween(300), label = "glowCool")
    val warm = animateColorAsState(colors.second, tween(300), label = "glowWarm")
    Box(Modifier.fillMaxSize().drawWithCache {
        val radius = size.minDimension / 2f
        val ocean = cool.value
        val peach = warm.value
        val sky = lerp(ocean, Color.White, 0.36f)
        val pearl = lerp(peach, Color.White, 0.5f)
        val bands = arrayOf(
            Brush.sweepGradient(listOf(peach, peach, ocean, sky, ocean, peach)),
            Brush.sweepGradient(listOf(sky, peach, sky, ocean, sky)),
            Brush.sweepGradient(listOf(peach, ocean, sky, ocean, peach)),
            Brush.sweepGradient(listOf(pearl, pearl, ocean, sky, pearl)),
        )
        val haze = Brush.radialGradient(
            0.66f to ocean.copy(alpha = 0f), 0.79f to ocean.copy(alpha = 0.20f),
            0.97f to sky.copy(alpha = 0f), radius = radius.coerceAtLeast(1f),
        )
        val shade = Brush.radialGradient(
            GlowCore to Color.Black.copy(alpha = 0.22f), (GlowCore + 0.08f) to Color.Transparent,
            radius = radius.coerceAtLeast(1f),
        )
        val path = Path()
        val core = Path().apply { addOval(Rect(size.center, radius * GlowCore)) }
        val silk = Stroke((radius * 0.0045f).coerceAtLeast(1f))
        val opacity = floatArrayOf(0.40f, 0.39f, 0.36f, 0.52f)
        onDrawBehind {
            val alpha = lens.amount()
            if (radius <= 0f || alpha <= 0f) return@onDrawBehind
            val contours = lens.frame()
            clipPath(core, ClipOp.Difference) {
                if (!ink) drawRect(haze, alpha = alpha)
                for (i in bands.indices) {
                    path.contour(radius, if (i == 0) contours.outer else contours.ribbons[i - 1])
                    if (ink) {
                        drawPath(path, Color.Black, style = silk)
                    } else {
                        drawPath(path, bands[i], alpha = alpha * opacity[i])
                    }
                }
                if (ink) drawCircle(Color.Black, radius * GlowCore, style = silk)
                else {
                    path.contour(radius, contours.outer, blend = contours.ribbons[2])
                    drawPath(path, Color.White, alpha = alpha * 0.55f, style = silk)
                    path.contour(radius, contours.ribbons[0], blend = contours.ribbons[1])
                    drawPath(path, Color.White, alpha = alpha * 0.38f, style = silk)
                    drawRect(shade, alpha = alpha)
                }
            }
        }
    })
}

/** 每帧只算一次轮廓。图片交接、折射、高光与进度读取相同的取样点。 */
internal class FluidLens(
    private val motion: FluidMotion?,
    glow: Boolean,
    val amount: () -> Float,
) {
    private val contours = FluidContours(glow)
    private var rendered = Float.NaN

    fun frame(): FluidContours {
        val time = motion?.seconds ?: RestSeconds
        if (rendered != time) {
            contours.update(time, motion?.levels ?: Silence)
            rendered = time
        }
        return contours
    }
}

@Composable
internal fun PlanetImage(bitmap: Bitmap, lens: FluidLens, modifier: Modifier) {
    val mesh = remember(bitmap.width, bitmap.height) { PlanetMesh(bitmap.width, bitmap.height) }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    Box(modifier.drawWithCache {
        onDrawBehind {
            mesh.project(size.minDimension / 2f, lens.amount(), lens.frame().outer)
            drawIntoCanvas {
                it.nativeCanvas.drawBitmapMesh(bitmap, mesh.columns, mesh.rows, mesh.vertices, 0, null, 0, paint)
            }
        }
    })
}

// 透明水沿的断面只生成一次。水沿内侧从透明渐入，亮斑沿着曲面变化，避免几条固定的同心描边。
private val waterLight by lazy {
    val height = 96
    val pixels = IntArray(FluidSegments * height)
    fun bell(x: Float) = exp(-x * x)
    // 角度和半径分开计算，首次显示时每条曲线只采样一遍。
    fun angles(center: Float, width: Float) = FloatArray(FluidSegments) {
        bell((it.toFloat() / FluidSegments - center) / width)
    }
    val top = angles(0.635f, 0.065f)
    val sun = angles(0.166f, 0.058f)
    val side = angles(0.916f, 0.037f)
    for (y in 0 until height) {
        val r = 0.6f + 0.405f * y / (height - 1)
        val dark = 0.32f * bell((r - 0.893f) / 0.048f) + 0.28f * bell((r - 0.984f) / 0.017f)
        val base = 0.57f * bell((r - 0.95f) / 0.061f)
        val mist = 0.22f * bell((r - 0.81f) / 0.135f)
        val inner = 0.65f * bell((r - 0.867f) / 0.036f) + 0.63f * bell((r - 0.875f) / 0.012f)
        val highlight = bell((r - 0.916f) / 0.011f)
        val reflection = 0.58f * bell((r - 0.949f) / 0.027f) + 0.7f * bell((r - 0.937f) / 0.01f)
        val rim = bell((r - 0.988f) / 0.012f)
        for (x in 0 until FluidSegments) {
            val t = top[x]
            val cool = 1f - sun[x]
            val haze = base + mist * t
            val shine = (t * inner + (0.82f * t * t + 0.66f * side[x]) * highlight +
                sun[x] * reflection + (0.2f + 0.17f * t) * rim).coerceAtMost(1f)
            val diffuse = (1f - shine) * haze
            val alpha = shine + diffuse + (1f - shine - diffuse) * dark
            if (alpha < 1f / 255f) continue
            fun channel(value: Float) = (255f * (shine + diffuse * value) / alpha).toInt().coerceIn(0, 255)
            pixels[y * FluidSegments + x] = android.graphics.Color.argb(
                (255f * alpha).toInt(), channel(0.92f - 0.31f * cool), channel(0.78f), channel(0.63f + 0.26f * cool),
            )
        }
    }
    Bitmap.createBitmap(pixels, FluidSegments, height, Bitmap.Config.ARGB_8888)
}

internal fun Modifier.planetSurface(lens: FluidLens, ink: Boolean, roundness: () -> Float) = drawWithCache {
    val radius = size.minDimension / 2f
    val outer = Path()
    val rim = Stroke((radius * 0.014f).coerceAtLeast(1f))
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val vertices = FloatArray(4 * (FluidSegments + 1))
    onDrawWithContent {
        val alpha = lens.amount()
        if (radius <= 0f || alpha <= 0f) {
            drawContent()
            return@onDrawWithContent
        }
        val edge = lens.frame().outer
        val start = 1f + 0.415f * (1f - roundness())
        outer.contour(radius, edge, alpha, start)
        clipPath(outer) {
            this@onDrawWithContent.drawContent()
            if (ink) {
                drawPath(outer, Color.Black, style = rim)
            } else {
                for (col in 0..FluidSegments) {
                    val i = col % FluidSegments
                    val r = radius * (start + alpha * (edge[i] - start))
                    val inner = 0.6f + (edge[(i + 12) % FluidSegments] - edge[i]) * 0.26f
                    val opposite = 2 * (col + FluidSegments + 1)
                    vertices[col * 2] = radius + fluidX[i] * r * inner
                    vertices[col * 2 + 1] = radius + fluidY[i] * r * inner
                    vertices[opposite] = radius + fluidX[i] * r * 1.005f
                    vertices[opposite + 1] = radius + fluidY[i] * r * 1.005f
                }
                paint.alpha = (255f * alpha).toInt()
                drawIntoCanvas {
                    it.nativeCanvas.drawBitmapMesh(waterLight, FluidSegments, 1, vertices, 0, null, 0, paint)
                }
            }
        }
    }
}
