package com.leyu.melora.ui.player

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.leyu.melora.playback.PlayerCoverStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val DiffusionSide = 80
private const val DiffusionSpan = 2.25f
private const val FieldWidth = 64
private const val FieldHeight = 96

private class CoverLight(
    val field: Bitmap,
    val square: ImageBitmap,
    val circle: ImageBitmap,
    val fieldAlpha: Float,
)

private fun IntArray.bitmap(width: Int, height: Int) =
    Bitmap.createBitmap(this, width, height, Bitmap.Config.ARGB_8888)

/** 横纵两次错位，向屏幕边缘收束。每帧只移动底色的采样位置，封面和局部柔光保持原位。 */
internal class DiffusionMesh {
    val columns = 16
    val rows = 24
    val vertices = FloatArray((columns + 1) * (rows + 1) * 2)

    fun update(width: Float, height: Float, seconds: Float) {
        val phase = (seconds % 48f) * (2f * Math.PI.toFloat() / 48f)
        val amount = playerMotionPhase(seconds, 0f, 2f)
        var i = 0
        for (row in 0..rows) {
            val y = row.toFloat() / rows
            val drift = amount * (0.73f * sin(4.8f * y + phase * 4f) + 0.13f * cos(7f * y - phase * 3f))
            for (column in 0..columns) {
                val x = column.toFloat() / columns
                // 位移系数小于 1，x + x(1-x)k 始终单调且固定两端。纵向使用移动后的横坐标。
                val u = x + x * (1f - x) * drift
                val lift = amount * (0.68f * cos(4.4f * u - phase * 3f) + 0.14f * sin(6f * u + phase * 5f))
                vertices[i++] = u * width
                vertices[i++] = (y + y * (1f - y) * lift) * height
            }
        }
    }
}

internal val PlayerCoverStyle.diffusionStrength: Float
    get() = when (this) {
        PlayerCoverStyle.Default -> 0.75f
        PlayerCoverStyle.Circle -> 0.85f
        PlayerCoverStyle.Vinyl -> 0.65f
        PlayerCoverStyle.FluidGlow -> 0.45f
        PlayerCoverStyle.LiquidPlanet -> 0.50f
    }

/** 只借用背景已有的小图。唱片转动、流体律动、滑动与收起都不重新取色。 */
@Composable
internal fun PlayerCoverDiffusion(
    enabled: Boolean,
    style: PlayerCoverStyle,
    entry: PlayerBackdropCacheEntry?,
    motionEnabled: Boolean,
    timeSeconds: () -> Float,
    bounds: () -> Rect?,
    opacity: () -> Float,
) {
    val spec = if (motionEnabled) PlayerCoverMorphSpec else snap()
    val reveal = animateFloatAsState(if (enabled) 1f else 0f, spec, label = "coverDiffusion")
    val visible by remember { derivedStateOf { reveal.value > 0f } }
    if (!enabled && !visible) return

    val dark = LocalPlayerColors.current.isDark
    val strength by animateFloatAsState(style.diffusionStrength, spec, label = "coverHalo")
    val roundness by animateFloatAsState(
        if (style == PlayerCoverStyle.Default) 0f else 1f, spec, label = "coverHaloShape",
    )
    val bitmap = entry?.bitmap
    // 同一张封面的五种样式共用一套底色与轮廓，切换时只改变局部柔光。
    val glow by produceState<CoverLight?>(null, bitmap, dark, enabled) {
        if (!enabled) return@produceState // 轻点其它封面时，沿用旧光晕淡出。
        value = if (bitmap == null) null else withContext(Dispatchers.Default) {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val colors = coverDiffusionPixels(w, h, pixels, dark)
            CoverLight(
                colors.field.bitmap(FieldWidth, FieldHeight),
                colors.square.bitmap(DiffusionSide, DiffusionSide).asImageBitmap(),
                colors.circle.bitmap(DiffusionSide, DiffusionSide).asImageBitmap(),
                fieldAlpha = if (dark) 0.82f else 0.53f,
            )
        }
    }
    val mesh = remember { DiffusionMesh() }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    Crossfade(
        targetState = glow,
        animationSpec = if (motionEnabled) tween(PlayerBackdropTransitionMillis) else snap(),
        label = "coverDiffusionLight",
    ) { light ->
        if (light != null) Spacer(Modifier.fillMaxSize().drawBehind {
            val alpha = reveal.value * opacity()
            if (alpha <= 0f) return@drawBehind
            // 标题、歌词和操作区始终共享同一整屏底色，不随封面分页退场。
            mesh.update(size.width, size.height, timeSeconds())
            paint.alpha = (alpha * light.fieldAlpha * 255f).roundToInt()
            drawIntoCanvas {
                it.nativeCanvas.drawBitmapMesh(light.field, mesh.columns, mesh.rows, mesh.vertices, 0, null, 0, paint)
            }
            val rect = bounds() ?: return@drawBehind
            if (rect.isEmpty) return@drawBehind
            // 翻去信息页或歌词页时，跟随封面一起离场，避免最后一小截光晕突然消失。
            val visibleRect = rect.intersect(Rect(0f, 0f, size.width, size.height))
            if (visibleRect.isEmpty) return@drawBehind
            val visiblePart = visibleRect.minDimension / rect.minDimension
            val side = (rect.minDimension * DiffusionSpan).roundToInt()
            val offset = IntOffset((rect.center.x - side * 0.5f).roundToInt(), (rect.center.y - side * 0.5f).roundToInt())
            val halo = alpha * strength * (0.34f + 0.22f * light.fieldAlpha) * playerMotionPhase(visiblePart, 0f, 0.65f)
            if (roundness < 1f) drawImage(light.square, dstOffset = offset, dstSize = IntSize(side, side), alpha = halo * (1f - roundness))
            if (roundness > 0f) drawImage(light.circle, dstOffset = offset, dstSize = IntSize(side, side), alpha = halo * roundness)
        })
    }
}

internal class CoverDiffusionPixels(val field: IntArray, val square: IntArray, val circle: IntArray)

/** 以封面边长为单位向外延展邻近区域的色相。模糊颜色后再衰减透明度，避免半透明边缘发黑。 */
internal fun coverDiffusionPixels(
    width: Int, height: Int, pixels: IntArray, dark: Boolean,
): CoverDiffusionPixels {
    val side = minOf(width, height)
    val axis = FloatArray(DiffusionSide) { (it.toFloat() / (DiffusionSide - 1) - 0.5f) * DiffusionSpan }
    fun samples(scale: Float) = IntArray(DiffusionSide) {
        ((0.5f + axis[it] * scale) * (side - 1)).roundToInt().coerceIn(0, side - 1)
    }
    // 两侧保留空间色差，上下向主体收一点，减弱封面顶底文字、边框的影响。
    val columns = samples(0.62f)
    val rows = samples(0.46f)
    val crop = (height - side) / 2 * width + (width - side) / 2
    val halo = IntArray(DiffusionSide * DiffusionSide) { i ->
        val pixel = pixels[crop + rows[i / DiffusionSide] * width + columns[i % DiffusionSide]]
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        val high = maxOf(r, g, b)
        val chroma = high - minOf(r, g, b)
        // 恢复模糊时损失的色彩，限制高饱和封面亮度，黑白封面仍然保持中性。
        val gain = (if (dark) 222f else 184f) / (chroma + 25f)
        val peak = if (dark) 95f + high * 0.33f + chroma * gain * 0.37f else 254f
        fun channel(c: Int) = (peak - (high - c) * gain).roundToInt().coerceIn(0, 255)
        (pixel and -0x1000000) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }
    val light = blurBackdropPixels(DiffusionSide, DiffusionSide, halo, radius = 4)
    fun mask(square: Boolean) = IntArray(light.size) { i ->
        val x = abs(axis[i % DiffusionSide])
        val y = abs(axis[i / DiffusionSide])
        val radius = sqrt(x * x + y * y)
        val distance = if (square) 0.8f * maxOf(x, y) + 0.2f * radius else radius
        val fade = 1f - playerMotionPhase(distance, 0.34f, DiffusionSpan / 2f)
        val alpha = ((light[i] ushr 24) * fade * fade).roundToInt()
        (alpha shl 24) or (light[i] and 0xFFFFFF)
    }
    return CoverDiffusionPixels(diffuseField(pixels, width, crop, side, dark), mask(true), mask(false))
}

/** 用封面上半部的颜色托住标题，两侧的颜色延伸到歌词，底部混入中心色。 */
private fun diffuseField(pixels: IntArray, stride: Int, crop: Int, side: Int, dark: Boolean): IntArray {
    var coverage = 0
    for (y in 0 until side) for (x in 0 until side) coverage += pixels[crop + y * stride + x] ushr 24
    val alpha = coverage / (side * side)
    if (alpha == 0) return IntArray(FieldWidth * FieldHeight)

    // 在已经模糊的小图中按离采样点的距离、色差与透明度加权，减少边框和文字的影响。
    fun sample(u: Float, v: Float): FloatArray {
        val cx = (u * (side - 1)).roundToInt()
        val cy = (v * (side - 1)).roundToInt()
        val radius = (side / 8f).roundToInt()
        val rgb = FloatArray(3)
        var total = 0f
        for (y in maxOf(0, cy - radius)..minOf(side - 1, cy + radius)) {
            for (x in maxOf(0, cx - radius)..minOf(side - 1, cx + radius)) {
                val color = pixels[crop + y * stride + x]
                val r = color ushr 16 and 255
                val g = color ushr 8 and 255
                val b = color and 255
                val dx = (x - cx).toFloat() / side
                val dy = (y - cy).toFloat() / side
                val chroma = maxOf(r, g, b) - minOf(r, g, b)
                val weight = (chroma + 3f) * (color ushr 24) * exp(-95f * (dx * dx + dy * dy))
                rgb[0] += r * weight
                rgb[1] += g * weight
                rgb[2] += b * weight
                total += weight
            }
        }
        if (total == 0f) return rgb
        for (c in rgb.indices) rgb[c] /= total
        val high = rgb.max()
        val chroma = high - rgb.min()
        for (c in rgb.indices) {
            val tint = (high - rgb[c]) / (chroma + 7f)
            rgb[c] = if (dark) 0.42f + 0.58f * chroma / (chroma + 7f) - 0.90f * tint else -tint
        }
        return rgb
    }

    val upperLeft = sample(0.18f, 0.31f)
    val upperRight = sample(0.88f, 0.30f)
    val right = sample(0.70f, 0.61f)
    val left = sample(0.12f, 0.61f)
    val lowerLeft = sample(0.12f, 0.88f)
    val center = sample(0.44f, 0.42f)
    return IntArray(FieldWidth * FieldHeight) { i ->
        val x = (i % FieldWidth).toFloat() / (FieldWidth - 1)
        val y = (i / FieldWidth).toFloat() / (FieldHeight - 1)
        fun weight(cx: Float, cy: Float, rx: Float, ry: Float): Float {
            val dx = (x - cx) / rx
            val dy = (y - cy) / ry
            return exp(-0.5f * (dx * dx + dy * dy))
        }
        val tl = weight(0.02f, 0.10f, 0.44f, 0.265f) * 103f
        val tr = weight(1.03f, 0.22f, 0.45f, 0.245f) * 109f
        val r = weight(0.98f, 0.51f, 0.33f, 0.17f) * 87f
        val l = weight(0.19f, 0.53f, 0.38f, 0.185f) * 68f
        val bl = weight(-0.04f, 0.93f, 0.36f, 0.27f) * 63f
        val bottom = weight(0.71f, 1.04f, 0.52f, 0.26f) * 68f
        // 控制重叠区域的明暗，保持标题和播放键可读。
        val scale = minOf(1f, (if (dark) 113f else 121f) / (tl + tr + r + l + bl + bottom))
        fun channel(c: Int): Int {
            val mix = tl * upperLeft[c] + tr * upperRight[c] + r * right[c] + l * left[c] +
                bl * lowerLeft[c] + bottom * (0.45f * center[c] + 0.55f * upperRight[c])
            val base = if (dark) 10 + 2 * c else 255 - c
            return (base + mix * scale).roundToInt().coerceIn(0, 255)
        }
        (alpha shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
    }
}
