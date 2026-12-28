package com.leyu.melora.playback.local

import android.content.Context
import android.media.AudioFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.FlacStreamMetadata
import com.leyu.melora.playback.AudioSpecification
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

internal const val MELORA_DSD_MIME_TYPE = "audio/x-melora-dsd"
internal const val MELORA_DSD_HEADER_SIZE = 32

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
    private val codec = info[7].toInt()
    private val sampleSize = info[8].toInt()
    private val isRawDsd = sampleSize == 1 && (codec == 4 || codec == 6) && channels == 2
    private val frameSize = channels * sampleSize
    val metadata = LocalAudioFileMetadata(
        AudioSpecification(
            when (codec) {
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

    // PCM 使用标准 WAV/RF64；立体声 DSD 使用内部 MDSD 原始帧头，绝不伪装成普通 WAV PCM。
    private val header by lazy {
        if (isRawDsd) dsdHeader(rate, channels, frames, codec)
        else pcmHeader(rate, channels, sampleSize, frames)
    }
    val length: Long get() = header.size + frames * frameSize
    private var position = 0L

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
            if (read != skip && (isRawDsd || read != 0)) throw IOException("音频帧不完整")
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
        if (count < 0 || (count == 0 && isRawDsd)) throw IOException("本地音频解码失败")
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
            val rawDsd = info[8] == 1L && (info[7] == 4L || info[7] == 6L) && info[1] == 2L
            val rateValid = if (rawDsd) info[0] in 352_800L..6_144_000L else info[0] in 1L..768_000L
            val sampleSizeValid = rawDsd || info[8] == 2L || info[8] == 4L
            if (!rateValid || info[1] !in 1L..2L || info[2] !in 1L..Long.MAX_VALUE / 1000 ||
                info[7] !in 1L..6L || !sampleSizeValid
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
    external fun read(handle: Long, target: ByteArray, offset: Int, size: Int): Int
    external fun seek(handle: Long, sample: Long): Boolean
    external fun close(handle: Long)
    external fun flacOpen(streamInfo: ByteArray): Long
    external fun flacDecode(handle: Long, input: ByteBuffer, offset: Int, size: Int, output: ByteBuffer): Int
    external fun flacFlush(handle: Long)
    external fun flacClose(handle: Long)
    external fun dsdToPcmOpen(dsdByteRate: Int, channels: Int, pcmRate: Int): Long
    external fun dsdToPcmConvert(
        handle: Long,
        src: ByteBuffer?,
        srcOffset: Int,
        srcBytes: Int,
        dst: ByteBuffer,
        dstOffset: Int,
        dstCap: Int,
    ): Int
    external fun dsdToPcmClose(handle: Long)
}

/** Media3 为 FLAC 每次提交一个完整帧。压缩包消费后，短写重试沿用同一个 PCM 缓冲。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class NativeFlacDecoder(format: Format) : Closeable {
    val pcmFormat: Format
    private val pcm: ByteBuffer
    private val frameBytes: Int
    private var handle: Long

    init {
        val header = format.initializationData.firstOrNull() ?: throw IOException("FLAC 缺少初始化数据")
        val prefix = ByteBuffer.wrap(header)
        // fLaC 标识后紧跟 34 字节 STREAMINFO，忽略最后一个元数据块标志。
        if (header.size < 42 || prefix.getInt(0) != 0x664c6143 || (prefix.getInt(4) and Int.MAX_VALUE) != 34) {
            throw IOException("FLAC 缺少 STREAMINFO")
        }
        val info = FlacStreamMetadata(header, 8)
        if (info.bitsPerSample !in 4..32 || info.sampleRate !in 4_000..768_000 || info.maxBlockSizeSamples < 16) {
            throw IOException("FLAC 音频规格无效")
        }
        val width = ((info.bitsPerSample + 7) / 8).coerceAtLeast(2)
        val encoding = when (width) {
            2 -> C.ENCODING_PCM_16BIT
            3 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_32BIT
        }
        // FLAC 6.1 的末三路是后中、侧左、侧右，Android 默认 6.1 则是后左、后右、后中。
        val mask = if (info.channels == 7 && format.channelMask == Format.NO_VALUE) {
            AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER or
                AudioFormat.CHANNEL_OUT_LOW_FREQUENCY or AudioFormat.CHANNEL_OUT_BACK_CENTER or
                AudioFormat.CHANNEL_OUT_SIDE_LEFT or AudioFormat.CHANNEL_OUT_SIDE_RIGHT
        } else format.channelMask
        pcmFormat = format.buildUpon().setSampleMimeType(MimeTypes.AUDIO_RAW).setCodecs(null)
            .setInitializationData(emptyList()).setSampleRate(info.sampleRate).setChannelCount(info.channels)
            .setChannelMask(mask).setPcmEncoding(encoding).build()
        frameBytes = info.channels * width
        pcm = ByteBuffer.allocateDirect(info.maxBlockSizeSamples * frameBytes).order(ByteOrder.nativeOrder())
        pcm.limit(0)
        handle = NativeAudio.flacOpen(header.copyOfRange(8, 42))
        if (handle == 0L) throw IOException("FLAC 解码器初始化失败")
    }

    fun decode(input: ByteBuffer, trimUs: Long = 0): ByteBuffer {
        if (!input.hasRemaining()) return pcm
        // 帧时间戳按微秒取整。只有新包能裁剪，短写重试须保留已消费的位置。
        val skip = (trimUs * pcmFormat.sampleRate + 500_000) / 1_000_000
        if (skip >= pcm.capacity() / frameBytes) {
            pcm.limit(0)
        } else {
            val size = NativeAudio.flacDecode(handle, input, input.position(), input.remaining(), pcm)
            if (size <= 0) throw IOException("FLAC 帧解码失败 ($size)")
            val offset = skip.toInt() * frameBytes
            if (offset >= size) pcm.limit(0) else pcm.limit(size).position(offset)
        }
        input.position(input.limit())
        return pcm
    }

    fun flush() {
        pcm.limit(0)
        NativeAudio.flacFlush(handle)
    }

    override fun close() {
        NativeAudio.flacClose(handle)
        handle = 0
    }
}

internal class NativeDsdToPcm(
    val dsdByteRate: Int,
    val channels: Int,
    val pcmRate: Int,
) : Closeable {
    private var handle: Long = NativeAudio.dsdToPcmOpen(dsdByteRate, channels, pcmRate)

    val isOpen: Boolean @Synchronized get() = handle != 0L

    @Synchronized
    fun convert(src: ByteBuffer?, srcBytes: Int, dst: ByteBuffer): Int {
        val h = handle
        if (h == 0L) return -1
        val srcOffset = src?.position() ?: 0
        val dstOffset = dst.position()
        val dstCap = dst.remaining()
        val wrote = NativeAudio.dsdToPcmConvert(h, src, srcOffset, srcBytes, dst, dstOffset, dstCap)
        if (wrote > 0) {
            dst.position(dstOffset + wrote)
        }
        if (src != null && wrote >= 0 && srcBytes > 0) {
            src.position(srcOffset + srcBytes)
        }
        return wrote
    }

    @Synchronized
    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) NativeAudio.dsdToPcmClose(h)
    }
}

internal fun dsdHeader(dsdByteRate: Int, channels: Int, totalByteFrames: Long, codec: Int): ByteArray =
    ByteBuffer.allocate(MELORA_DSD_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("MDSD".toByteArray(Charsets.US_ASCII))
        putInt(1)
        putInt(dsdByteRate)
        putInt(channels)
        putLong(totalByteFrames)
        putInt(codec)
        putInt(0)
    }.array()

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
