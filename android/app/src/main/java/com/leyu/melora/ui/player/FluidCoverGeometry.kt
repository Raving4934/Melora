package com.leyu.melora.ui.player

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

// 单位圆上的等角取样。轮廓、折射网格和所有层的高光共用同一圈半径。
internal const val FluidSegments = 128
internal const val GlowCore = 0.715f
private const val InnerRibbonRadius = 0.746f
internal const val FluidPeriodSeconds = 28.8f
// Android 画布顺时针计角。进度从左下 153° 走到右下 27°，中点固定在六点钟。
internal const val FluidArcStart = FluidSegments * (153f / 360f)
internal const val FluidArcEnd = FluidSegments * (27f / 360f)
private const val Tau = (PI * 2).toFloat()
internal val fluidX = FloatArray(FluidSegments) { cos(it * Tau / FluidSegments) }
internal val fluidY = FloatArray(FluidSegments) { sin(it * Tau / FluidSegments) }

/** 鼓点抬升波峰，中高频只带动偏短的波纹。软限幅避免强拍时在封面边界出现平切。 */
internal class FluidContours(private val glow: Boolean) {
    val outer = FloatArray(FluidSegments)
    val ribbons = Array(if (glow) 3 else 0) { FloatArray(FluidSegments) }

    private fun radius(r: Float): Float =
        if (r <= 0.91f) r else 0.91f + 0.075f * (1f - exp((0.91f - r) / 0.075f))

    // 星球沿折射带内侧走，光晕只借用最内丝带四成的起伏，避免指示点被外圈甩动。
    fun progressRadius(index: Int): Float = if (glow) {
        GlowCore + 0.01f + (ribbons[2][index] - InnerRibbonRadius) * 0.4f
    } else outer[index] * 0.956f

    fun update(seconds: Float, energy: FloatArray) {
        val (bass, mid, high, hit) = energy
        val beat = bass * 0.56f + hit * 0.44f
        val phase = seconds * (Tau / FluidPeriodSeconds)
        val t = phase + 0.035f * sin(4f * phase)
        val lag = 0.37f * sin(9f * t)
        for (i in outer.indices) {
            val a = i * Tau / FluidSegments
            val s2 = sin(2f * a + 2f * t + 1.1f)
            val s3 = sin(3f * a - 4f * t - 0.51f * mid)
            val s4 = sin(4f * a + 6f * t + lag)
            val s5 = cos(5f * a - 7f * t + 0.33f * s2 + 0.56f)
            val s7 = sin(7f * a + 8f * t + 0.63f * s3)
            if (glow) {
                outer[i] = radius(0.81f + 0.06f * beat + (0.055f + 0.04f * bass) * s3 +
                    0.038f * s2 + 0.026f * s5 + 0.018f * s4)
                ribbons[0][i] = radius(0.80f + 0.04f * beat + (0.07f + 0.034f * mid) *
                    sin(2f * a - 3f * t - 0.24f) + 0.052f * s4 - 0.02f * s7 + 0.01f * s3)
                ribbons[1][i] = radius(0.785f + 0.06f * hit + (0.069f + 0.026f * high) *
                    cos(3f * a + 3f * t - 0.54f) + 0.043f * s5 - 0.019f * s4 + 0.035f * s2)
                ribbons[2][i] = radius(InnerRibbonRadius + 0.03f * bass + (0.032f + 0.035f * hit) *
                    cos(4f * a - 8f * t + 0.5f * s3) + 0.028f * s2 + 0.022f * s7)
            } else {
                outer[i] = radius(0.834f + 0.03f * beat + (0.011f + 0.012f * beat) * s2 +
                    (0.018f + 0.021f * bass) * s3 + (0.011f + 0.009f * mid) * s4 +
                    (0.007f + 0.011f * hit) * s5 + (0.004f + 0.003f * high) * s7)
            }
        }
    }
}

/**
 * 保持 ContentScale.Crop 的取景中心。顶点在解码图上等距分布，内半径只做等比缩放；
 * 外圈向流体边缘折射。索引和插值系数随原图计算一次，绘制时只更新现有数组。
 */
internal class PlanetMesh(width: Int, height: Int) {
    private val shorter = min(width, height).toFloat()
    private fun cells(side: Int) = 2 * (20 * (side / shorter).coerceAtMost(2f)).toInt()
    val columns = cells(width)
    val rows = cells(height)
    private val count = (columns + 1) * (rows + 1)
    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val bend = FloatArray(count)
    private val angle = FloatArray(count)
    val vertices = FloatArray(count * 2)

    init {
        for (i in x.indices) {
            x[i] = (i % (columns + 1) * 2f / columns - 1f) * width / shorter
            y[i] = (i / (columns + 1) * 2f / rows - 1f) * height / shorter
            val r = hypot(x[i], y[i])
            if (r > 0.60f) {
                val t = ((r - 0.60f) / 0.32f).coerceAtMost(1f)
                bend[i] = t * t * (3f - 2f * t) / r
                angle[i] = (atan2(y[i], x[i]) / Tau + 1f) * FluidSegments % FluidSegments
            }
        }
    }

    fun project(radius: Float, amount: Float, contour: FloatArray) {
        for (i in x.indices) {
            val a = angle[i].toInt()
            val r = contour[a]
            val edge = r + (contour[(a + 1) % FluidSegments] - r) * (angle[i] - a)
            // 保持中心平直，外侧随曲面放大，边缘纹理延伸到裁切线以外。
            val scale = radius * (1f + amount * (-0.11f + bend[i] * (edge - 0.765f)))
            vertices[2 * i] = radius + x[i] * scale
            vertices[2 * i + 1] = radius + y[i] * scale
        }
    }
}
