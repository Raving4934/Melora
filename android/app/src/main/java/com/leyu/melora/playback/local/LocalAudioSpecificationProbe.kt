package com.leyu.melora.playback.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.FlacAudioMetadata
import com.leyu.melora.playback.readFlacStreamInfo
import com.leyu.melora.playback.skipAudioProbeId3
import com.leyu.melora.playback.toAudioSpecification
import java.io.BufferedInputStream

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
        runCatching {
            LocalMediaIoCoordinator.withRead(context, uri) { readMetadataUnderReadLease(context, uri, known)?.spec }
        }.getOrNull()

    internal fun readMetadataUnderReadLease(
        context: Context,
        uri: Uri,
        known: AudioSpecification? = null,
    ): LocalAudioFileMetadata? = runCatching {
        val flac = runCatching {
            context.contentResolver.openInputStream(uri)?.buffered()?.use(::readLocalFlacMetadata)
        }.getOrNull()
        if (flac != null) {
            return@runCatching LocalAudioFileMetadata(
                mergeLocalAudioSpecification(flac.spec, known), flac.durationMs,
            )
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            // 文件级 MMR 字段无法确定属于哪条音轨，不能把首轨规格拼到多音轨文件上。
            val trackCount = extractor.trackCount.takeIf { it in 1..64 } ?: return@runCatching null
            val tracks = (0 until trackCount).map(extractor::getTrackFormat)
                .filter { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val format = tracks.singleOrNull() ?: return@runCatching null
            val measured = format.toAudioSpecification()
            // 某些 extractor 对 FLAC 只返回解码输出 PCM，不能把源编码改成 PCM。
            if (known?.codecLabel == "FLAC" && measured.codecLabel == "PCM") return@runCatching null
            LocalAudioFileMetadata(
                mergeLocalAudioSpecification(measured, known),
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).div(1_000).coerceAtLeast(0L)
                } else 0L,
            )
        } finally {
            runCatching { extractor.release() }
        }
    }.getOrNull()
}

/** 只读固定 STREAMINFO；ID3 逐段跳过，不把封面或音频主体读入内存。 */
internal fun readLocalFlacMetadata(input: BufferedInputStream): FlacAudioMetadata? {
    if (input.skipAudioProbeId3() == null) return null
    return input.readFlacStreamInfo()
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
