package com.leyu.melora.playback

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.FlacStreamMetadata
import com.leyu.melora.playback.local.sourceMimeType
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

internal const val FLAC_STREAM_INFO_HEADER_BYTES = 42

internal data class FlacAudioMetadata(
    val spec: AudioSpecification,
    val durationMs: Long,
    val pcmChecksum: String?,
)

/** 输入流已经位于音频容器起点，只读固定长度的 STREAMINFO。 */
internal fun InputStream.readFlacStreamInfo(): FlacAudioMetadata? {
    val header = ByteArray(FLAC_STREAM_INFO_HEADER_BYTES)
    try {
        DataInputStream(this).readFully(header)
    } catch (_: EOFException) {
        return null
    }
    return parseFlacAudioMetadata(header)
}

/** 下载验真与本地索引共用真实 STREAMINFO；解析本身不依赖播放器或系统媒体 API。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun parseFlacAudioMetadata(header: ByteArray): FlacAudioMetadata? {
    val metadata = parseFlacStreamInfo(header) ?: return null
    val checksum = header.copyOfRange(26, FLAC_STREAM_INFO_HEADER_BYTES)
        .takeIf { bytes -> bytes.any { it != 0.toByte() } }?.toHexString()
    return FlacAudioMetadata(
        AudioSpecification(MimeTypes.AUDIO_FLAC, metadata.sampleRate, -1, metadata.bitsPerSample, metadata.channels),
        metadata.totalSamples * 1000 / metadata.sampleRate,
        checksum,
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.flacStreamInfo(): FlacStreamMetadata? =
    if (sourceMimeType == MimeTypes.AUDIO_FLAC) initializationData.firstOrNull()?.let(::parseFlacStreamInfo) else null

/** 渲染器选轨与解码器初始化共用播放能力检查。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.playableFlacStreamInfo(): FlacStreamMetadata? = flacStreamInfo()?.takeIf {
    it.sampleRate in PCM_PROCESSING_RATES.first..768_000 && it.maxBlockSizeSamples >= 16
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun parseFlacStreamInfo(header: ByteArray): FlacStreamMetadata? {
    if (header.size < FLAC_STREAM_INFO_HEADER_BYTES ||
        header[0] != 'f'.code.toByte() || header[1] != 'L'.code.toByte() ||
        header[2] != 'a'.code.toByte() || header[3] != 'C'.code.toByte() ||
        header[4].toInt() and 0x7f != 0 || header[5] != 0.toByte() ||
        header[6] != 0.toByte() || header[7] != 34.toByte()
    ) return null
    return FlacStreamMetadata(header, 8).takeIf { it.sampleRate > 0 && it.bitsPerSample in 4..32 }
}
