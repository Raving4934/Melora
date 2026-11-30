package com.leyu.melora.playback.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.FLAC_STREAM_INFO_HEADER_BYTES
import com.leyu.melora.playback.FlacAudioMetadata
import com.leyu.melora.playback.parseFlacAudioMetadata
import com.leyu.melora.playback.readId3Prefix
import com.leyu.melora.playback.skipId3Bytes
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException

// 可以跳过带封面的 ID3，但损坏或恶意前缀不能让一次列表补全遍历整个文件。
internal const val LOCAL_AUDIO_MAX_ID3_PREFIX_BYTES = 16 * 1024 * 1024
private const val MAX_ID3_PREFIX_TAGS = 8

internal data class LocalAudioFileMetadata(val spec: AudioSpecification, val durationMs: Long)

internal fun needsLocalAudioSpecification(
    specification: AudioSpecification?,
    requireSampleRate: Boolean = true,
): Boolean = specification == null || specification.codecLabel == null ||
    (requireSampleRate && specification.sampleRate <= 0) ||
    (specification.isLossless && !specification.isDsd && specification.bitDepth <= 0) ||
    (!specification.isLossless && specification.qualityBadge == null)

/** 仅在 IO 线程补全文件规格，不创建播放器，不重复读取 MMR，也不做整曲下载校验。 */
internal object LocalAudioSpecificationProbe {
    fun read(context: Context, uri: Uri, known: AudioSpecification? = null): AudioSpecification? =
        readMetadata(context, uri, known)?.spec

    internal fun readMetadata(
        context: Context,
        uri: Uri,
        known: AudioSpecification? = null,
    ): LocalAudioFileMetadata? = runCatching {
        LocalMediaIoCoordinator.withRead(context, uri) {
            val flac = runCatching {
                context.contentResolver.openInputStream(uri)?.buffered()?.use(::readLocalFlacMetadata)
            }.getOrNull()
            if (flac != null) {
                return@withRead LocalAudioFileMetadata(
                    mergeLocalAudioSpecification(flac.spec, known), flac.durationMs,
                )
            }
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                // 文件级 MMR 字段无法确定属于哪条音轨，不能把首轨规格拼到多音轨文件上。
                val trackCount = extractor.trackCount.takeIf { it in 1..64 } ?: return@withRead null
                val tracks = (0 until trackCount).map(extractor::getTrackFormat)
                    .filter { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                val format = tracks.singleOrNull() ?: return@withRead null
                val measured = format.localAudioSpecification()
                // 某些 extractor 对 FLAC 只返回解码输出 PCM，不能把源编码改成 PCM。
                if (known?.codecLabel == "FLAC" && measured.codecLabel == "PCM") return@withRead null
                LocalAudioFileMetadata(
                    mergeLocalAudioSpecification(measured, known),
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        format.getLong(MediaFormat.KEY_DURATION).div(1_000).coerceAtLeast(0L)
                    } else 0L,
                )
            } finally {
                runCatching { extractor.release() }
            }
        }
    }.getOrNull()
}

/** 只读固定 STREAMINFO；ID3 逐段跳过，不把封面或音频主体读入内存。 */
internal fun readLocalFlacMetadata(input: BufferedInputStream): FlacAudioMetadata? {
    var prefixBytes = 0L
    var prefixTags = 0
    while (true) {
        val id3 = input.readId3Prefix() ?: break
        prefixTags++
        prefixBytes += id3.header.size.toLong() + id3.bodySize + id3.footerSize
        if (prefixTags > MAX_ID3_PREFIX_TAGS || prefixBytes > LOCAL_AUDIO_MAX_ID3_PREFIX_BYTES) return null
        input.skipId3Bytes(id3.bodySize + id3.footerSize)
    }
    val header = ByteArray(FLAC_STREAM_INFO_HEADER_BYTES)
    try {
        DataInputStream(input).readFully(header)
    } catch (_: EOFException) {
        return null
    }
    return parseFlacAudioMetadata(header)
}

/** 实测值优先；只从相容的文件元数据补空值，未知位深始终保持未知。 */
internal fun mergeLocalAudioSpecification(
    measured: AudioSpecification,
    known: AudioSpecification?,
): AudioSpecification {
    val compatible = when {
        known == null -> null
        known.codecLabel == null -> known.copy(mimeType = measured.mimeType)
        known.codecLabel in setOf("WAV", "PCM") && measured.codecLabel in setOf("WAV", "PCM") ->
            known.copy(mimeType = measured.mimeType)
        else -> known
    }
    return measured.withKnownFileFields(compatible)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun MediaFormat.localAudioSpecification(): AudioSpecification {
    fun number(key: String): Int = if (containsKey(key)) getInteger(key).takeIf { it > 0 } ?: -1 else -1
    val depth = when (number(MediaFormat.KEY_PCM_ENCODING)) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        else -> -1
    }
    return AudioSpecification(
        getString(MediaFormat.KEY_MIME), number(MediaFormat.KEY_SAMPLE_RATE),
        number(MediaFormat.KEY_BIT_RATE), depth, number(MediaFormat.KEY_CHANNEL_COUNT),
    )
}
