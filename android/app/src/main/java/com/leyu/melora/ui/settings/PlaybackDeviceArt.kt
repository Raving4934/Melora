package com.leyu.melora.ui.settings

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp

/** 播放设置卡片的装饰插画，绘制范围与声波一致。 */
internal fun DrawScope.drawPlaybackDevice(artwork: PlaybackArtwork, dark: Boolean) {
    if (artwork == PlaybackArtwork.Wave || size.isEmpty()) return

    val canvas = drawContext.canvas.nativeCanvas
    val scale = minOf(1.dp.toPx(), size.width / 120f, size.height / 104f)
    val saveCount = canvas.save()
    try {
        canvas.clipRect(0f, 0f, size.width, size.height)
        canvas.translate(size.width * .59f, size.height * .5f)
        canvas.scale(scale, scale)
        PlaybackDeviceDrawing(canvas, dark).draw(artwork)
    } finally {
        canvas.restoreToCount(saveCount)
    }
}

private class PlaybackDeviceDrawing(private val canvas: Canvas, dark: Boolean) {
    private val edge = if (dark) 0xFF9CB6EF.toInt() else 0xFF688ED1.toInt()
    private val ink = if (dark) 0xFFB7D7FF.toInt() else 0xFF4268AD.toInt()
    private val dim = if (dark) 0xFF4A6395.toInt() else 0xFFA6C1EA.toInt()
    private val shine = if (dark) 0xFF708FC1.toInt() else 0xFFF9FDFF.toInt()
    private val pearl = if (dark) 0xFF364C78.toInt() else 0xFFE4F0FF.toInt()
    private val violet = if (dark) 0xFF5A639C.toInt() else 0xFFB2BBED.toInt()
    private val glow = if (dark) 0xFF212936.toInt() else 0xFFF6F9FF.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    fun draw(artwork: PlaybackArtwork) {
        paint.shader = RadialGradient(0f, 0f, 51f, glow, 0x00CDE6FF, Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, 52f, paint)
        when (artwork) {
            PlaybackArtwork.BluetoothHeadset -> drawBluetoothHeadset()
            PlaybackArtwork.BluetoothSpeaker -> drawSpeaker()
            PlaybackArtwork.UsbAudio -> drawUsbAudio()
            PlaybackArtwork.WiredHeadphones -> drawWiredHeadphones()
            PlaybackArtwork.Bluetooth -> drawBluetooth()
            PlaybackArtwork.Wave -> Unit
        }
    }

    private fun drawBluetoothHeadset() {
        drawEarbud(x = -18f, y = -13f, angle = 23f, mirror = 1f)
        drawEarbud(x = 18f, y = -20f, angle = -22f, mirror = -1f)
    }

    private fun drawEarbud(x: Float, y: Float, angle: Float, mirror: Float) {
        val saveCount = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle)
        canvas.scale(mirror, 1f)
        drawSurface(-19f, -7f, 15f, 16f, 6f)
        fill(dim)
        canvas.drawOval(-18f, -4.5f, -14f, 6f, paint)
        drawSurface(0f, 0f, 10f, 42f, 5f)
        gradient(0f, 0f, 10f, 0f, dim, shine, pearl, violet)
        canvas.drawRoundRect(.5f, 8f, 9.5f, 40f, 4f, 4f, paint)
        stroke(edge, 1.3f)
        canvas.drawLine(2f, 38f, 8f, 38f, paint)
        drawSurface(-11f, -13f, 27f, 27f, 13f)
        fill(ink, 194)
        canvas.drawRoundRect(-5f, -7f, 5f, -4f, 2f, 2f, paint)
        dot(8f, 1f, 1.5f, edge)
        stroke(shine, 1.3f)
        canvas.drawArc(-9f, -11f, 14f, 12f, -168f, 59f, false, paint)
        canvas.restoreToCount(saveCount)
    }

    private fun drawSpeaker() {
        canvas.rotate(10f)
        drawSurface(-18f, -33f, 43f, 68f, 10f)
        drawSurface(-24f, -33f, 43f, 68f, 10f)
        fill(edge, 95)
        for (column in -5..5) {
            for (row in -8..8) {
                canvas.drawCircle(column * 3f - 2.5f, row * 3.3f, .56f, paint)
            }
        }
        dot(-2.5f, -17f, 7f, dim)
        ring(-2.5f, -17f, 7f, edge)
        dot(-2.5f, -17f, 4f, ink, 200)
        dot(-3.5f, -18f, 1.6f, shine, 186)
        gradient(-15f, -4f, 24f, 29f, violet, edge, dim)
        canvas.drawCircle(-2.5f, 10f, 14.8f, paint)
        ring(-2.5f, 10f, 15.5f, shine, 1.2f)
        ring(-2.5f, 10f, 12.5f, ink, .9f)
        dot(-2.5f, 10f, 6.3f, pearl)
        ring(-2.5f, 10f, 6.5f, dim)
    }

    private fun drawUsbAudio() {
        canvas.rotate(-24f)
        drawCable(-11f, -21f, -10f, -36f, -38f, -26f, -42f, -65f)
        drawSurface(-16f, -28f, 10f, 13f, 2.7f)
        drawSurface(-34f, -16f, 68f, 41f, 8f)
        drawSurface(-34f, -19f, 68f, 38f, 8f)
        fill(ink, 173)
        canvas.drawRoundRect(-25f, -10f, -1f, 10f, 3f, 3f, paint)
        stroke(0xFFEEFBFF.toInt(), 1.6f)
        usbDisplayBars.forEachIndexed { index, height ->
            val x = -20f + 3.5f * index
            canvas.drawLine(x, height, x, -height, paint)
        }
        dot(16f, .8f, 11.8f, edge)
        gradient(6f, -10f, 18f, 19f, shine, pearl, violet)
        canvas.drawCircle(16f, -1f, 10.8f, paint)
        ring(16f, -1f, 8.1f, dim)
        stroke(ink, 1.6f)
        canvas.drawLine(19f, -5f, 21f, -8f, paint)
        dot(3f, 9f, 1.3f, ink)
    }

    private fun drawWiredHeadphones() {
        drawCable(26f, 18f, 31f, 53f, 56f, 12f, 102f, 37f)
        canvas.rotate(-12f)
        stroke(dim, 6.6f)
        drawCurve(-29f, 7f, -35f, -45f, 35f, -45f, 29f, 7f)
        stroke(shine, 2f)
        drawCurve(-30f, 6f, -36f, -47f, 36f, -47f, 30f, 6f)
        stroke(edge, 1.4f)
        drawCurve(-26f, 7f, -32f, -41f, 32f, -41f, 26f, 7f)
        drawEarcup(-1f)
        drawEarcup(1f)
    }

    private fun drawEarcup(mirror: Float) {
        val saveCount = canvas.save()
        canvas.scale(mirror, 1f)
        canvas.rotate(13f, 28f, 14f)
        drawSurface(21f, -2f, 15f, 30f, 7f)
        drawSurface(14f, -4f, 12f, 34f, 6f)
        gradient(15f, 1f, 10f, 3f, dim, edge, violet)
        canvas.drawRoundRect(15f, -3f, 25f, 29f, 5f, 5f, paint)
        stroke(shine, 1.8f)
        canvas.drawLine(30f, 5f, 30f, 19f, paint)
        canvas.restoreToCount(saveCount)
    }

    private fun drawBluetooth() {
        drawSurface(-23f, -31f, 46f, 62f, 22f)
        stroke(edge, 3.5f)
        path.rewind()
        path.moveTo(-11f, -11f)
        path.lineTo(12f, 10f)
        path.lineTo(-1f, 21f)
        path.lineTo(-1f, -21f)
        path.lineTo(12f, -10f)
        path.lineTo(-11f, 11f)
        canvas.drawPath(path, paint)
    }

    private fun drawSurface(x: Float, y: Float, width: Float, height: Float, radius: Float) {
        gradient(x, y, width * .86f, height, shine, pearl, dim)
        canvas.drawRoundRect(x, y, x + width, y + height, radius, radius, paint)
        stroke(edge, .9f, 170)
        canvas.drawRoundRect(x, y, x + width, y + height, radius, radius, paint)
    }

    private fun drawCable(
        x: Float, y: Float, controlX1: Float, controlY1: Float,
        controlX2: Float, controlY2: Float, endX: Float, endY: Float,
    ) {
        stroke(edge, 1.8f, 220)
        drawCurve(x, y, controlX1, controlY1, controlX2, controlY2, endX, endY)
        stroke(shine, .65f, 200)
        val saveCount = canvas.save()
        canvas.translate(0f, -.4f)
        canvas.drawPath(path, paint)
        canvas.restoreToCount(saveCount)
    }

    private fun drawCurve(
        x: Float, y: Float, controlX1: Float, controlY1: Float,
        controlX2: Float, controlY2: Float, endX: Float, endY: Float,
    ) {
        path.rewind()
        path.moveTo(x, y)
        path.cubicTo(controlX1, controlY1, controlX2, controlY2, endX, endY)
        canvas.drawPath(path, paint)
    }

    private fun dot(x: Float, y: Float, radius: Float, color: Int, alpha: Int = 255) {
        fill(color, alpha)
        canvas.drawCircle(x, y, radius, paint)
    }

    private fun ring(x: Float, y: Float, radius: Float, color: Int, width: Float = 1f) {
        stroke(color, width)
        canvas.drawCircle(x, y, radius, paint)
    }

    private fun gradient(x: Float, y: Float, width: Float, height: Float, vararg colors: Int) {
        fill(shine)
        paint.shader = LinearGradient(x, y, x + width, y + height, colors, null, Shader.TileMode.CLAMP)
    }

    private fun stroke(color: Int, width: Float, alpha: Int = 255) {
        fill(color, alpha)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
    }

    private fun fill(color: Int, alpha: Int = 255) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.alpha = alpha
    }
}

private val usbDisplayBars = floatArrayOf(2f, 5f, 3.5f, 6f, 2f)
