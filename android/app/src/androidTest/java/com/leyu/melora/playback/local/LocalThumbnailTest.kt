package com.leyu.melora.playback.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
class LocalThumbnailTest {
    @Test
    fun squareJpegIsReducedTo160Pixels() {
        val cover = image(960, 960, Bitmap.CompressFormat.JPEG) { it.drawColor(Color.BLUE) }
        val thumbnail = requireNotNull(localThumbnail(cover))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(thumbnail, 0, thumbnail.size, bounds)
        assertEquals(160, bounds.outWidth)
        assertEquals(160, bounds.outHeight)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertTrue(thumbnail.size < cover.size)
    }

    @Test
    fun proportionalThumbnailPreservesTransparentPixels() {
        val cover = image(300, 600, Bitmap.CompressFormat.PNG) { canvas ->
            val paint = Paint().apply { color = Color.argb(128, 30, 180, 80) }
            canvas.drawRect(0f, 0f, 150f, 600f, paint)
        }

        withDecodedThumbnail(cover) { thumbnail ->
            assertEquals(80, thumbnail.width)
            assertEquals(160, thumbnail.height)
            assertTrue(thumbnail.hasAlpha())
            assertTrue(Color.alpha(thumbnail.getPixel(20, 80)) in 126..130)
            assertEquals(0, Color.alpha(thumbnail.getPixel(60, 80)))
        }
    }

    @Test
    fun exifRotationIsAppliedBeforeEncoding() {
        val landscape = image(480, 240, Bitmap.CompressFormat.JPEG) { canvas ->
            canvas.drawColor(Color.BLUE)
            canvas.drawRect(0f, 0f, 240f, 240f, Paint().apply { color = Color.RED })
        }

        withDecodedThumbnail(withExifOrientation(landscape, 6)) { thumbnail ->
            assertEquals(80, thumbnail.width)
            assertEquals(160, thumbnail.height)
            val top = thumbnail.getPixel(40, 40)
            val bottom = thumbnail.getPixel(40, 120)
            assertTrue(Color.red(top) > 200 && Color.blue(top) < 40)
            assertTrue(Color.blue(bottom) > 200 && Color.red(bottom) < 40)
        }
    }

    @Test
    fun unsuitableImagesKeepTheOriginal() {
        assertNull(localThumbnail(ByteArray(0)))
        assertNull(localThumbnail(byteArrayOf(0x12, 0x34)))
        assertNull(localThumbnail(image(160, 100, Bitmap.CompressFormat.PNG) { it.drawColor(Color.RED) }))
        assertNull(localThumbnail(image(800, 120, Bitmap.CompressFormat.JPEG) { it.drawColor(Color.RED) }))
    }

    private fun image(
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat,
        draw: (Canvas) -> Unit,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            draw(Canvas(bitmap))
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(format, 98, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun withDecodedThumbnail(cover: ByteArray, verify: (Bitmap) -> Unit) {
        val bytes = requireNotNull(localThumbnail(cover))
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            verify(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun withExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val body = ByteBuffer.allocate(32)
            .put("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            .putShort(0x4d4d).putShort(42).putInt(8)
            .putShort(1)
            .putShort(0x0112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0)
            .putInt(0)
            .array()
        val segment = ByteBuffer.allocate(body.size + 4)
            .putShort(0xffe1.toShort()).putShort((body.size + 2).toShort()).put(body).array()
        return jpeg.copyOfRange(0, 2) + segment + jpeg.copyOfRange(2, jpeg.size)
    }
}
