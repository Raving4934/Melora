package com.leyu.melora.ui.settings

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp

/** 声波沿设备轮廓延伸，整个图案使用同一组细线和渐变。 */
internal fun Modifier.playbackDeviceArt(artwork: PlaybackArtwork, dark: Boolean) = drawWithCache {
    if (size.width < 64.dp.toPx()) return@drawWithCache onDrawBehind {}

    val width = 180f
    val height = 104f
    val scale = minOf(1.dp.toPx(), size.width / width, size.height / height)
    val x = size.width - width * scale
    val y = (size.height - height * scale) / 2f
    val blue = if (dark) Color(0xFF8CB4EA) else Color(0xFF5383CF)
    val violet = if (dark) Color(0xFF959DEA) else Color(0xFF7887D2)
    val ink = Brush.horizontalGradient(
        0f to blue.copy(alpha = 0f),
        0.22f to blue.copy(alpha = 0.54f),
        0.56f to blue,
        0.83f to violet.copy(alpha = 0.88f),
        1f to violet.copy(alpha = 0.16f),
        endX = width,
    )
    val contours = List(9) { index ->
        val offset = index - 4f
        Path().apply {
            when (artwork) {
                PlaybackArtwork.BluetoothHeadset -> earbuds(offset)
                PlaybackArtwork.BluetoothSpeaker -> speaker(offset)
                PlaybackArtwork.UsbAudio -> usbAudio(offset)
                PlaybackArtwork.WiredHeadphones -> headphones(offset)
                PlaybackArtwork.Bluetooth -> bluetooth(offset)
                PlaybackArtwork.Wave -> Unit
            }
        }
    }
    val contour = Stroke(0.76f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val lead = Stroke(1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val details = Path().apply {
        when (artwork) {
            PlaybackArtwork.BluetoothHeadset -> {
                moveTo(68f, 33f)
                lineTo(73f, 31f)
                moveTo(118f, 29f)
                lineTo(123f, 31f)
            }
            PlaybackArtwork.UsbAudio -> {
                for ((index, length) in listOf(4f, 9f, 14f, 9f, 5f).withIndex()) {
                    val cx = 79f + index * 4f
                    val cy = 60f - index * 1.1f
                    moveTo(cx - length * 0.11f, cy - length / 2f)
                    lineTo(cx + length * 0.11f, cy + length / 2f)
                }
            }
            else -> Unit
        }
    }

    onDrawBehind {
        clipRect {
            withTransform({
                translate(x, y)
                scale(scale, scale, pivot = Offset.Zero)
            }) {
                contours.forEachIndexed { index, path ->
                    val center = index == 4
                    drawPath(path, ink, alpha = if (center) 0.64f else 0.27f, style = if (center) lead else contour)
                }
                drawPath(details, ink, alpha = 0.68f, style = lead)
            }
        }
    }
}

private fun Path.earbuds(offset: Float) {
    val d = offset * 0.54f
    moveTo(0f, 62f + offset * 2f)
    cubicTo(30f, 82f - offset * 2f, 51f, 66f + offset, 64f + d, 43f)
    cubicTo(48f + d, 20f + d, 77f, 10f + d, 92f - d, 34f)
    cubicTo(98f - d, 50f - d, 86f, 49f - d, 79f, 47f - d)
    lineTo(68f - d, 76f)
    cubicTo(64f, 87f - d, 52f + d, 81f - d, 56f + d, 72f)
    lineTo(67f + d, 42f)
    lineTo(64f + d, 43f)

    moveTo(199f, 49f + offset * 2f)
    cubicTo(159f, 76f + offset, 140f, 64f - offset, 127f - d, 38f)
    cubicTo(147f - d, 17f + d, 118f, 5f + d, 103f + d, 29f)
    cubicTo(97f + d, 44f - d, 107f, 45f - d, 116f, 42f - d)
    lineTo(127f + d, 71f)
    cubicTo(130f, 82f - d, 143f - d, 76f - d, 139f - d, 67f)
    lineTo(128f - d, 37f)
    lineTo(127f - d, 38f)
}

private fun Path.speaker(offset: Float) {
    val d = offset * 0.65f
    val left = 78f + d
    val right = 126f - d
    val top = 17f + d
    val bottom = 87f - d
    moveTo(0f, 70f + offset * 2f)
    cubicTo(28f, 78f - offset, 60f, 66f + offset, left, 51f)
    lineTo(left, 30f)
    cubicTo(left, top + 4f, 82f, top, 92f, top)
    lineTo(112f, top)
    cubicTo(121f, top, right, top + 4f, right, 30f)
    lineTo(right, 74f)
    cubicTo(right, bottom - 4f, 121f, bottom, 112f, bottom)
    lineTo(92f, bottom)
    cubicTo(82f, bottom, left, bottom - 4f, left, 74f)
    lineTo(left, 51f)
    moveTo(right, 55f)
    cubicTo(158f, 31f + offset * 2f, 175f, 27f + offset * 2f, 198f, 46f + offset * 2f)
    ring(102f, 34f, 4.5f + d * 0.6f)
    ring(102f, 61f, 11.5f + d * 1.3f)
}

private fun Path.usbAudio(offset: Float) {
    val d = offset * 0.66f
    moveTo(0f, 48f + offset * 2f)
    cubicTo(20f, 43f + offset, 45f, 50f - offset, 61f + d, 73f)
    lineTo(56f + d, 50f)
    cubicTo(54f + d, 42f + d, 58f + d, 38f + d, 65f, 35f + d)
    lineTo(125f, 22f + d)
    cubicTo(135f, 20f + d, 138f - d, 22f + d, 140f - d, 32f)
    lineTo(146f - d, 59f)
    cubicTo(148f - d, 67f - d, 144f - d, 71f - d, 138f, 73f - d)
    lineTo(76f, 86f - d)
    cubicTo(67f, 88f - d, 62f + d, 85f - d, 61f + d, 73f)
    moveTo(143f - d, 45f)
    cubicTo(163f, 29f + offset * 2f, 175f, 48f + offset * 2f, 191f, 60f + offset * 2f)
    ring(122f, 49f, 9f + d * 1.32f)
}

private fun Path.headphones(offset: Float) {
    val d = offset * 0.72f
    moveTo(0f, 59f + offset)
    cubicTo(29f, 67f + offset * 2f, 41f, 95f - offset, 61f + d, 61f)
    cubicTo(60f + d, 7f + offset * 2f, 142f - d, 7f + offset * 2f, 141f - d, 61f)
    cubicTo(137f - d, 81f + offset, 152f, 86f - offset, 172f, 73f - offset)
    cubicTo(182f, 65f - offset, 188f, 54f + offset, 200f, 50f + offset * 3f)
    earCup(69f, 1f, d)
    earCup(133f, -1f, d)
}

private fun Path.earCup(center: Float, direction: Float, d: Float) {
    moveTo(center - (6f - d) * direction, 52f + d)
    cubicTo(center, 48f + d, center + (6f - d) * direction, 52f + d, center + (7f - d) * direction, 57f)
    lineTo(center + (12f - d) * direction, 72f)
    cubicTo(center + (14f - d) * direction, 80f - d, center - d * direction, 84f - d, center - (3f - d) * direction, 78f - d)
    lineTo(center - (10f - d) * direction, 61f)
    cubicTo(center - (12f - d) * direction, 56f + d, center - (9f - d) * direction, 53f + d, center - (6f - d) * direction, 52f + d)
    close()
}

private fun Path.bluetooth(offset: Float) {
    val d = offset * 0.48f
    moveTo(0f, 57f + offset * 2f)
    cubicTo(39f, 91f - offset, 66f, 64f + offset, 84f + d, 39f)
    lineTo(119f + d, 69f)
    lineTo(99f + d, 84f - d)
    lineTo(99f + d, 19f + d)
    lineTo(119f + d, 35f)
    lineTo(84f + d, 65f)
    moveTo(119f + d, 35f)
    cubicTo(135f, 58f, 153f, 78f - offset * 2f, 193f, 56f + offset * 3f)
}

private fun Path.ring(x: Float, y: Float, radius: Float) {
    addOval(Rect(x - radius, y - radius, x + radius, y + radius))
}
