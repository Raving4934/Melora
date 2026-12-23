package com.leyu.melora.playback.local

import android.content.Context
import android.net.Uri
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.ReplayGain
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** 只尝试本地候选文件。容器扩展名只用于初筛，最终编码由解封装器确认。 */
internal fun needsNativeProbe(uri: Uri, mime: String?, name: String? = null): Boolean {
    if (uri.scheme != "content" && uri.scheme != "file") return false
    val extension = (name ?: uri.lastPathSegment.orEmpty()).substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension in nativeExtensions) return true
    return when (mime?.lowercase(Locale.ROOT)) {
        "audio/ape", "audio/x-ape", "audio/monkeys-audio", "audio/alac", "audio/mp4", "audio/x-m4a",
        "audio/x-ms-wma", "audio/wma", "audio/wma-lossless", "audio/dsd", "audio/x-dsd", "audio/vnd.dsd",
        "audio/dsf", "audio/dff" -> true
        else -> false
    }
}

private val nativeExtensions = setOf("ape", "alac", "m4a", "mp4", "wma", "dsf", "dff")

/** 打开的 native 实例只持有独立的只读 fd，调用方负责在本地文件读租约内关闭。 */
internal class DecodedAudio private constructor(private var handle: Long, info: LongArray) : Closeable {
    private val rate = info[0].toInt()
    private val channels = info[1].toInt()
    private val frames = info[2]
    private val sampleSize = info[8].toInt()
    private val frameSize = channels * sampleSize
    val metadata = LocalAudioFileMetadata(
        AudioSpecification(
            when (info[7].toInt()) {
                1 -> "audio/ape"
                2 -> "audio/alac"
                3 -> "audio/x-ms-wma"
                4 -> "audio/dsf"
                5 -> "audio/wma-lossless"
                6 -> "audio/dff"
                else -> error("未知扩展音频编码")
            },
            sampleRate = info[3].toInt(), bitrate = info[6].toInt().takeIf { it > 0 } ?: -1,
            bitDepth = info[4].toInt().takeIf { it > 0 } ?: -1, channelCount = info[5].toInt(),
        ),
        frames * 1000L / rate,
    )

    // 用标准 WAV/RF64 描述 PCM，复用 Media3 的寻址、缓冲、倍速和音效链，不落盘。
    private val header by lazy { pcmHeader(rate, channels, sampleSize, frames) }
    val length: Long get() = header.size + frames * frameSize
    private var position = 0L

    @Synchronized
    @androidx.annotation.OptIn(UnstableApi::class)
    fun replayGainMetadata(): Metadata? {
        if (handle == 0L) return null
        val values = arrayOfNulls<String>(replayGainKeys.size * 2)
        NativeAudio.replayGainTags(handle, replayGainKeys, values)
        val entries = values.mapIndexedNotNull { index, value ->
            value?.let { VorbisComment(replayGainKeys[index % replayGainKeys.size], it) }
        }
        return if (entries.isEmpty()) null else Metadata(entries)
    }

    @Synchronized
    fun seek(bytes: Long) {
        if (bytes !in 0..length || handle == 0L) throw IOException("本地音频位置超出范围")
        val payload = (bytes - header.size).coerceAtLeast(0)
        if (bytes < length && (position > header.size || payload >= frameSize) &&
            !NativeAudio.seek(handle, payload / frameSize)
        ) throw IOException("本地音频跳转失败")
        val skip = (payload % frameSize).toInt()
        if (skip > 0) {
            val read = NativeAudio.read(handle, ByteArray(skip), 0, skip)
            if (read != 0 && read != skip) throw IOException("音频帧不完整")
        }
        position = bytes
    }

    @Synchronized
    fun read(buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (handle == 0L || position >= length) return -1
        val count = if (position < header.size) {
            val start = position.toInt()
            val n = minOf(size, header.size - start)
            header.copyInto(buffer, offset, start, start + n)
            n
        } else {
            NativeAudio.read(handle, buffer, offset, minOf(size.toLong(), length - position).toInt())
        }
        if (count < 0) throw IOException("本地音频解码失败")
        if (count == 0) return -1
        position += count
        return count
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) NativeAudio.close(handle)
        handle = 0L
    }

    companion object {
        private val replayGainKeys = ReplayGain.nativeTagKeys.toTypedArray()

        fun open(context: Context, uri: Uri, playback: Boolean): DecodedAudio? {
            if (uri.scheme != "file" && uri.scheme != "content") return null
            val info = LongArray(9)
            val handle = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                    NativeAudio.open(fd.parcelFileDescriptor.fd, fd.startOffset, fd.length, info, playback)
                } ?: return null
            } catch (_: IOException) {
                return null
            } catch (_: SecurityException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (handle == 0L) return null
            if (info[0] !in 1L..768_000L || info[1] !in 1L..2L || info[2] !in 1L..Long.MAX_VALUE / 1000 ||
                info[7] !in 1L..6L || (info[8] != 2L && info[8] != 4L)
            ) {
                NativeAudio.close(handle)
                return null
            }
            return DecodedAudio(handle, info)
        }
    }
}

private object NativeAudio {
    init { System.loadLibrary("melora_audio") }
    external fun open(fd: Int, startOffset: Long, length: Long, info: LongArray, playback: Boolean): Long
    external fun replayGainTags(handle: Long, keys: Array<String>, values: Array<String?>)
    external fun read(handle: Long, target: ByteArray, offset: Int, size: Int): Int
    external fun seek(handle: Long, sample: Long): Boolean
    external fun close(handle: Long)
}

internal fun pcmHeader(rate: Int, channels: Int, sampleSize: Int, frames: Long): ByteArray {
    val frameSize = channels * sampleSize
    val bytes = frames * frameSize
    val large = bytes + 36 > 0xffff_ffffL
    return ByteBuffer.allocate(if (large) 80 else 44).order(ByteOrder.LITTLE_ENDIAN).apply {
        if (large) {
            put("RF64".toByteArray()).putInt(-1).put("WAVEds64".toByteArray()).putInt(28)
            putLong(bytes + 72).putLong(bytes).putLong(frames).putInt(0)
        } else {
            put("RIFF".toByteArray()).putInt((bytes + 36).toInt()).put("WAVE".toByteArray())
        }
        put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
        putInt(rate).putInt(rate * frameSize).putShort(frameSize.toShort()).putShort((sampleSize * 8).toShort())
        put("data".toByteArray()).putInt(if (large) -1 else bytes.toInt())
    }.array()
}
