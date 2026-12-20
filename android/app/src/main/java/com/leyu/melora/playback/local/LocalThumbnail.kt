package com.leyu.melora.playback.local

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val THUMBNAIL_EDGE = 160
private const val MAX_THUMBNAIL_SOURCE_EDGE = 8192
private const val MAX_THUMBNAIL_SOURCE_PIXELS = 16L * 1024 * 1024
private const val MAX_THUMBNAIL_SOURCE_BYTES = 16 * 1024 * 1024
private val thumbnailSourceTypes = setOf("image/jpeg", "image/png", "image/webp")

// 仅在线程内编码时使用，封面工作线程空闲退出后自动释放。
private val buffers = ThreadLocal<ByteArrayOutputStream>()

/** 为本地歌曲列表生成缩略图。返回 null 时由调用方继续使用原图。 */
@WorkerThread
internal fun localThumbnail(bytes: ByteArray): ByteArray? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || bytes.size !in 1..MAX_THUMBNAIL_SOURCE_BYTES) return null
    return try {
        encodeLocalThumbnail(bytes)
    } catch (_: SkipThumbnail) {
        null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

@RequiresApi(Build.VERSION_CODES.P)
private fun encodeLocalThumbnail(bytes: ByteArray): ByteArray? {
    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val width = info.size.width
        val height = info.size.height
        val longest = maxOf(width, height)
        val shortest = minOf(width, height)
        if (info.mimeType !in thumbnailSourceTypes || info.isAnimated ||
            longest !in THUMBNAIL_EDGE + 1..MAX_THUMBNAIL_SOURCE_EDGE ||
            width.toLong() * height > MAX_THUMBNAIL_SOURCE_PIXELS || longest > shortest.toLong() * 3
        ) throw SkipThumbnail

        // 由解码器按目标尺寸采样，并应用 EXIF 方向。
        val scale = THUMBNAIL_EDGE.toDouble() / longest
        decoder.setTargetSize((width * scale).roundToInt(), (height * scale).roundToInt())
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    return try {
        val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val output = buffers.get() ?: ByteArrayOutputStream(24 * 1024).also(buffers::set)
        output.reset()
        if (bitmap.compress(format, 92, output)) output.toByteArray() else null
    } finally {
        bitmap.recycle()
    }
}

private object SkipThumbnail : RuntimeException(null, null, false, false)
