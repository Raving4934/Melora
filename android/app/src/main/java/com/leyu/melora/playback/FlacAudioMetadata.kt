package com.leyu.melora.playback

import androidx.media3.extractor.FlacStreamMetadata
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
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun parseFlacAudioMetadata(header: ByteArray): FlacAudioMetadata? {
    if (header.size < FLAC_STREAM_INFO_HEADER_BYTES ||
        header[0] != 102.toByte() || header[1] != 76.toByte() ||
        header[2] != 97.toByte() || header[3] != 67.toByte() ||
        header[4].toInt() and 0x7f != 0 || header[5] != 0.toByte() ||
        header[6] != 0.toByte() || header[7] != 34.toByte()
    ) return null
    val metadata = FlacStreamMetadata(header, 8)
    if (metadata.sampleRate <= 0 || metadata.bitsPerSample !in 4..32) return null
    val checksum = header.copyOfRange(26, 42)
        .takeIf { bytes -> bytes.any { it != 0.toByte() } }?.toHexString()
    return FlacAudioMetadata(
        AudioSpecification("audio/flac", metadata.sampleRate, -1, metadata.bitsPerSample, metadata.channels),
        metadata.totalSamples * 1000 / metadata.sampleRate,
        checksum,
    )
}
