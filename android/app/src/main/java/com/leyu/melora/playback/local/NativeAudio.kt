package com.leyu.melora.playback.local

import android.content.Context
import android.media.AudioFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.FLAC_STREAM_INFO_HEADER_BYTES
import com.leyu.melora.playback.playableFlacStreamInfo
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

internal const val MELORA_DSD_MIME_TYPE = "audio/x-melora-dsd"
internal const val MELORA_DSD_HEADER_SIZE = 32

/** 只尝试本地候选文件。容器扩展名只用于初筛，最终编码由解封装器确认。 */
internal fun needsNativeProbe(uri: Uri, mime: String?, name: String? = null, cue: Boolean = false): Boolean {
    if (uri.scheme != "content" && uri.scheme != "file") return false
    val extension = (name ?: uri.lastPathSegment.orEmpty()).substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension in nativeExtensions || (cue && extension in cueExtensions)) return true
    return when (mime?.lowercase(Locale.ROOT)) {
        "audio/mpeg", "audio/mp4a-latm", "audio/aac", "audio/opus", "audio/ogg", "application/ogg" -> cue
        "audio/ape", "audio/x-ape", "audio/monkeys-audio", "audio/alac", "audio/mp4", "audio/x-m4a",
        "audio/x-ms-wma", "audio/wma", "audio/wma-lossless", "audio/dsd", "audio/x-dsd", "audio/vnd.dsd",
        "audio/dsf", "audio/dff" -> true
        else -> false
    }
}

private val cueExtensions = setOf("mp3", "opus", "ogg")
private val nativeExtensions = setOf("ape", "alac", "m4a", "mp4", "wma", "dsf", "dff")

/** 打开的 native 实例只持有独立的只读 fd，调用方负责在本地文件读租约内关闭。 */
internal class DecodedAudio private constructor(private var handle: Long, info: LongArray) : Closeable {
    data class Layout(
        val rate: Int, val channels: Int, val frames: Long, val codec: Int, val sampleSize: Int, val sourceLength: Long,
    )

    val layout = Layout(info[0].toInt(), info[1].toInt(), info[2], info[7].toInt(), info[8].toInt(), info[9])
    private val isRawDsd = layout.sampleSize == 1 && (layout.codec == 4 || layout.codec == 6) && layout.channels == 2
    private val frameSize = layout.channels * layout.sampleSize
    val metadata = LocalAudioFileMetadata(
        AudioSpecification(
            when (layout.codec) {
                1 -> "audio/ape"
                2 -> "audio/alac"
                3 -> "audio/x-ms-wma"
                4 -> "audio/dsf"
                5 -> "audio/wma-lossless"
                6 -> "audio/dff"
                7 -> MimeTypes.AUDIO_MPEG
                8 -> MimeTypes.AUDIO_AAC
                9 -> MimeTypes.AUDIO_OPUS
                else -> error("未知扩展音频编码")
            },
            sampleRate = info[3].toInt(), bitrate = info[6].toInt().takeIf { it > 0 } ?: -1,
            bitDepth = info[4].toInt().takeIf { it > 0 } ?: -1, channelCount = info[5].toInt(),
        ),
        layout.frames * 1000L / layout.rate,
    )

    // PCM 使用标准 WAV/RF64；立体声 DSD 使用内部 MDSD 原始帧头，绝不伪装成普通 WAV PCM。
    private val header by lazy {
        if (isRawDsd) dsdHeader(layout.rate, layout.channels, layout.frames, layout.codec)
        else pcmHeader(layout.rate, layout.channels, layout.sampleSize, layout.frames)
    }
    val length: Long get() = header.size + layout.frames * frameSize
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

        fun open(
            context: Context, uri: Uri, playback: Boolean, cue: Boolean = false, knownLayout: Layout? = null,
        ): DecodedAudio? {
            if (uri.scheme != "file" && uri.scheme != "content") return null
            val info = LongArray(10)
            val handle = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                    NativeAudio.open(fd.parcelFileDescriptor.fd, fd.startOffset, fd.length, info, playback, cue,
                        knownLayout?.frames ?: 0L)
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
                info[7] !in 1L..9L || !sampleSizeValid
            ) {
                NativeAudio.close(handle)
                return null
            }
            val audio = DecodedAudio(handle, info)
            if (knownLayout != null && audio.layout != knownLayout) {
                audio.close()
                return null
            }
            return audio
        }
    }
}

private object NativeAudio {
    init { System.loadLibrary("melora_audio") }
    external fun open(
        fd: Int, startOffset: Long, length: Long, info: LongArray, playback: Boolean, cue: Boolean, knownFrames: Long,
    ): Long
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

internal fun nearestPcmFrame(timeUs: Long, rate: Int): Long =
    (timeUs * rate + 500_000L).floorDiv(1_000_000L)

// 两端均相对原始包起点取最近采样帧。短写重试只能继续向前，不能重新裁掉一段。
@androidx.annotation.OptIn(UnstableApi::class)
internal fun ByteBuffer.trimPcm(format: Format, startUs: Long, endUs: Long, origin: Int = 0) {
    if (startUs <= 0 && endUs == Long.MAX_VALUE) return
    val frameBytes = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
    val rate = format.sampleRate
    val durationUs = (limit() - origin) / frameBytes * 1_000_000L / rate
    if (startUs <= 0 && endUs >= durationUs) return
    fun offset(timeUs: Long): Int = when {
        timeUs <= 0 -> origin
        timeUs > durationUs -> limit()
        else -> origin + nearestPcmFrame(timeUs, rate).toInt() * frameBytes
    }
    val start = offset(startUs)
    val end = offset(endUs)
    if (start >= end) limit(origin) else limit(end).position(maxOf(position(), start))
}

/** Media3 为 FLAC 每次提交一个完整帧。压缩包消费后，短写重试沿用同一个 PCM 缓冲。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class NativeFlacDecoder(format: Format) : Closeable {
    val pcmFormat: Format
    private val pcm: ByteBuffer
    private val maxBlockDurationUs: Long
    private var handle: Long

    init {
        val info = format.playableFlacStreamInfo() ?: throw IOException("FLAC 音频规格无效")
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
        val frameBytes = info.channels * width
        maxBlockDurationUs = info.maxBlockSizeSamples * 1_000_000L / info.sampleRate
        pcm = ByteBuffer.allocateDirect(info.maxBlockSizeSamples * frameBytes).order(ByteOrder.nativeOrder())
        pcm.limit(0)
        handle = NativeAudio.flacOpen(format.initializationData.first().copyOfRange(8, FLAC_STREAM_INFO_HEADER_BYTES))
        if (handle == 0L) throw IOException("FLAC 解码器初始化失败")
    }

    fun decode(input: ByteBuffer, trimUs: Long = 0, endUs: Long = Long.MAX_VALUE): ByteBuffer {
        if (!input.hasRemaining()) return pcm
        if (trimUs > maxBlockDurationUs || trimUs >= endUs) {
            pcm.limit(0)
        } else {
            val size = NativeAudio.flacDecode(handle, input, input.position(), input.remaining(), pcm)
            if (size <= 0) throw IOException("FLAC 帧解码失败 ($size)")
            pcm.clear().limit(size)
            pcm.trimPcm(pcmFormat, trimUs, endUs)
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
