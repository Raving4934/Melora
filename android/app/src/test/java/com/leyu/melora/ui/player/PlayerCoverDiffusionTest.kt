package com.leyu.melora.ui.player

import com.leyu.melora.playback.PlayerCoverStyle
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerCoverDiffusionTest {
    @Test fun flowCoversTheViewportWithoutFoldingAndLoopsContinuously() {
        val mesh = DiffusionMesh()
        val v = mesh.vertices
        val stride = (mesh.columns + 1) * 2
        fun area(a: Int, b: Int, c: Int) =
            (v[b] - v[a]) * (v[c + 1] - v[a + 1]) - (v[b + 1] - v[a + 1]) * (v[c] - v[a])
        for (step in 0..480) {
            mesh.update(1f, 1f, step / 10f)
            for (row in 0..mesh.rows) for (column in 0..mesh.columns) {
                val i = row * stride + column * 2
                if (column == 0 || column == mesh.columns || step == 0) {
                    assertEquals(column.toFloat() / mesh.columns, v[i], 0.00001f)
                }
                if (row == 0 || row == mesh.rows || step == 0) {
                    assertEquals(row.toFloat() / mesh.rows, v[i + 1], 0.00001f)
                }
                if (column < mesh.columns && row < mesh.rows) {
                    val j = i + stride
                    assertTrue(area(i, i + 2, j) > 0f && area(j + 2, j, i + 2) > 0f)
                    assertTrue(area(i, i + 2, j + 2) > 0f && area(i, j + 2, j) > 0f)
                }
            }
        }
        val atWrap = v.copyOf()
        mesh.update(1f, 1f, 47.999f)
        assertTrue(v.indices.all { kotlin.math.abs(v[it] - atWrap[it]) < 0.001f })
        mesh.update(1f, 1f, 52f)
        assertTrue(v.indices.any { kotlin.math.abs(v[it] - atWrap[it]) > 0.10f })
    }

    @Test fun lightFollowsTheCroppedArtAndPreservesTheTwoSidesInBothThemes() {
        // 居中裁切应排除绿色边框，红蓝两侧不能串色。
        val source = IntArray(24 * 12) {
            when (it % 24) {
                in 6..11 -> 0xffff0000.toInt()
                in 12..17 -> 0xff0000ff.toInt()
                else -> 0xff00ff00.toInt()
            }
        }
        for (dark in listOf(true, false)) {
            val colors = coverDiffusionPixels(24, 12, source, dark)
            val field = colors.field
            val rowWidth = 64
            fun blueMinusRed(color: Int) = (color and 255) - (color ushr 16 and 255)
            // 顶部保留左右色差，操作栏混入中心色，色差降低但方向不变。
            val topLeft = blueMinusRed(field.first())
            val topRight = blueMinusRed(field[rowWidth - 1])
            assertTrue(topLeft < -50 && topRight > 50)
            assertTrue(blueMinusRed(field[field.size - rowWidth]) in (topLeft + 1)..-1)
            assertTrue(blueMinusRed(field.last()) in 1 until topRight)
            val light = colors.circle
            val side = sqrt(light.size.toDouble()).toInt()
            val left = light[side / 2 * side + side / 4]
            val right = light[side / 2 * side + side * 3 / 4]
            assertTrue((left ushr 16 and 255) > (left and 255) + 60)
            assertTrue((right and 255) > (right ushr 16 and 255) + 60)
            assertEquals(left ushr 8 and 255, left and 255)
            assertEquals(right ushr 8 and 255, right ushr 16 and 255)
        }
    }

    @Test fun cornersFollowTheSilhouetteAndEdgesFadeCompletely() {
        val pixel = intArrayOf(0xff909090.toInt())
        val colors = coverDiffusionPixels(1, 1, pixel, dark = true)
        val square = colors.square
        val circle = colors.circle
        val side = sqrt(square.size.toDouble()).toInt()
        val corner = (side + 1) * side / 4
        assertTrue((square[corner] ushr 24) > (circle[corner] ushr 24))
        for (image in listOf(square, circle)) {
            for (i in image.indices) {
                if (i % side == 0 || i % side == side - 1 || i / side == 0 || i / side == side - 1) {
                    assertEquals(0, image[i] ushr 24)
                }
                assertEquals(image[i] ushr 16 and 255, image[i] and 255)
            }
            val row = side / 2 * side
            assertTrue((1 until side / 2).all { (image[row + it] ushr 24) >= (image[row + it - 1] ushr 24) })
        }
    }

    @Test fun fieldPreservesContrastAndNeutralCoversInBothThemes() {
        for (dark in listOf(true, false)) {
            val range = if (dark) 0..127 else 132..255
            for (color in listOf(0xff000000.toInt(), -1, 0xffffff00.toInt(), 0xff0000ff.toInt())) {
                val field = coverDiffusionPixels(1, 1, intArrayOf(color), dark).field
                for (pixel in field) {
                    assertEquals(255, pixel ushr 24)
                    val r = pixel ushr 16 and 255
                    val g = pixel ushr 8 and 255
                    val b = pixel and 255
                    assertTrue(r in range && g in range && b in range)
                    if (color == -1 || color == 0xff000000.toInt()) {
                        assertTrue(maxOf(r, g, b) - minOf(r, g, b) <= 4)
                    }
                }
            }
        }
    }

    @Test fun transparentArtAddsNoLight() {
        for (dark in listOf(true, false)) {
            val colors = coverDiffusionPixels(1, 1, intArrayOf(0x00ff0077), dark)
            for (image in listOf(colors.field, colors.square, colors.circle)) {
                assertTrue(image.all { it ushr 24 == 0 })
            }
        }
    }

    @Test fun fluidStylesKeepSubtlerLighting() {
        val styles = PlayerCoverStyle.entries
        assertTrue(styles.all { it.diffusionStrength > 0f && it.diffusionStrength < 1f })
        assertTrue(styles.filter { it.isFluid }.maxOf { it.diffusionStrength } <
            styles.filterNot { it.isFluid }.minOf { it.diffusionStrength })
    }
}
