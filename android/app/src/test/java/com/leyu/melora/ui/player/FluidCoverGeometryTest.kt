package com.leyu.melora.ui.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FluidCoverGeometryTest {
    @Test fun innerProgressFollowsTheContourWithoutShiftingThePlaybackAngle() {
        for (glow in listOf(false, true)) {
            val shape = FluidContours(glow)
            for (frame in 0..16) {
                shape.update(FluidPeriodSeconds * frame / 16f, FloatArray(4) { (frame shr it and 1).toFloat() })
                for (step in 0..100) {
                    val sample = FluidArcStart + (FluidArcEnd - FluidArcStart) * (step / 100f)
                    val point = shape.progressPoint(sample, 1f)
                    val angle = atan2(point.y - 1f, point.x - 1f)
                    assertEquals((153 - 1.26 * step) * PI / 180, angle.toDouble(), 0.001)
                    assertTrue(hypot(point.x - 1f, point.y - 1f) in 0.65f..0.95f)
                }
            }
        }
    }

    @Test fun softEdgesStayInsideTheArtworkEvenOnSimultaneousPeaks() {
        for (glow in listOf(false, true)) {
            val shape = FluidContours(glow)
            val bands = FloatArray(4)
            for (mask in 0 until 16) {
                for (i in bands.indices) bands[i] = ((mask shr i) and 1).toFloat()
                repeat(40) { frame ->
                    shape.update(frame * FluidPeriodSeconds / 40f, bands)
                    assertTrue(shape.outer.all { it in 0.5f..0.986f })
                    assertTrue(shape.ribbons.all { layer -> layer.all { it in 0.5f..0.986f } })
                }
            }
        }
    }

    @Test fun everyBandChangesTheShapeAndTimeWrapIsContinuous() {
        for (glow in listOf(false, true)) {
            val shape = FluidContours(glow)
            val layers = listOf(shape.outer) + shape.ribbons
            shape.update(0f, FloatArray(4))
            val rest = layers.map { it.clone() }
            for (band in 0..3) {
                shape.update(0f, FloatArray(4) { if (it == band) 1f else 0f })
                assertTrue("glow=$glow band=$band", layers.indices.any { layer ->
                    rest[layer].indices.any { abs(rest[layer][it] - layers[layer][it]) > 0.002f }
                })
            }
            shape.update(FluidPeriodSeconds, FloatArray(4))
            for (layer in layers.indices) assertArrayEquals(rest[layer], layers[layer], 0.00001f)
        }
    }

    @Test fun refractionKeepsCenterFixedAndUsesUnwarpedCenterCropAtMiniEndpoint() {
        val shape = FluidContours(false)
        shape.update(12f, floatArrayOf(1f, 0.7f, 0.8f, 1f))
        for ((w, h) in listOf(600 to 600, 601 to 900, 1600 to 720)) {
            val mesh = PlanetMesh(w, h)
            val points = mesh.vertices
            mesh.project(100f, 0f, shape.outer)
            assertEquals(100f - 100f * w / minOf(w, h), points[0], 0.001f)
            assertEquals(100f - 100f * h / minOf(w, h), points[1], 0.001f)
            for (progress in listOf(0f, 0.3f, 0.7f, 1f)) {
                mesh.project(100f, progress, shape.outer)
                assertTrue(mesh.vertices === points)
                assertTrue(points.all { it.isFinite() })
                val center = points.size / 2 - 1
                assertEquals(100f, points[center], 0.001f)
                assertEquals(100f, points[center + 1], 0.001f)
                // 横纵坐标单调，避免向内翻折或纹理穿帮。
                for (row in 0..mesh.rows) for (col in 0..mesh.columns) {
                    val i = (row * (mesh.columns + 1) + col) * 2
                    if (col > 0) assertTrue(points[i] > points[i - 2])
                    if (row > 0) assertTrue(points[i + 1] > points[i + 1 - (mesh.columns + 1) * 2])
                }
            }
        }
    }
}
