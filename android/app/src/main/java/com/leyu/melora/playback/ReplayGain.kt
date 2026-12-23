package com.leyu.melora.playback

import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.util.Locale
import kotlin.math.pow

internal enum class ReplayGainMode(val storageValue: String) {
    Off("off"),
    Track("track"),
    Album("album");

    companion object {
        fun restore(value: String?, fallback: ReplayGainMode = Off): ReplayGainMode =
            entries.firstOrNull { it.storageValue == value } ?: fallback
    }
}

/** 从选中音轨的容器元数据读取一次，切换音轨时自然得到新值。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class ReplayGain private constructor(
    private val trackDb: Double?,
    private val trackPeak: Double?,
    private val albumDb: Double?,
    private val albumPeak: Double?,
) {
    fun linearGain(mode: ReplayGainMode): Float {
        val useAlbum = mode == ReplayGainMode.Album && albumDb != null
        val db = when (mode) {
            ReplayGainMode.Off -> return 1f
            ReplayGainMode.Track -> trackDb
            ReplayGainMode.Album -> albumDb ?: trackDb
        } ?: return 1f
        // 专辑峰值用于保持各曲间的相对电平，同时避开小于曲目峰值的过时标签。
        val peak = if (useAlbum) maxOf(albumPeak ?: 0.0, trackPeak ?: 0.0)
            else trackPeak ?: albumPeak ?: 0.0
        val gain = 10.0.pow(db / 20)
        return (if (peak > 0.0) minOf(gain, 1.0 / peak) else gain).toFloat()
    }

    companion object {
        val None = ReplayGain(null, null, null, null)

        fun fromMetadata(metadata: Metadata?, sampleMimeType: String? = null): ReplayGain {
            if (metadata == null) return None
            val opus = sampleMimeType == MimeTypes.AUDIO_OPUS
            val tags = mutableMapOf<String, Double>()

            fun read(key: String?, value: () -> String) {
                val name = key?.uppercase(Locale.ROOT) ?: return
                val parsed = when (name) {
                    TRACK_GAIN, ALBUM_GAIN -> parseDb(value())
                    TRACK_PEAK, ALBUM_PEAK -> value().trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                    OPUS_TRACK_GAIN, OPUS_ALBUM_GAIN -> if (opus) parseOpusGain(value()) else null
                    else -> null
                } ?: return
                tags.putIfAbsent(name, parsed)
            }

            repeat(metadata.length()) { index ->
                when (val entry = metadata[index]) {
                    is VorbisComment -> read(entry.key) { entry.value }
                    is TextInformationFrame -> if (entry.id == "TXXX") {
                        entry.values.forEach { read(entry.description) { it } }
                    }
                    is InternalFrame -> if (entry.domain.equals("com.apple.iTunes", ignoreCase = true)) {
                        read(entry.description) { entry.text }
                    }
                    is MdtaMetadataEntry -> if (entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING) {
                        read(entry.key) { entry.value.decodeToString() }
                    }
                }
            }
            if (tags.isEmpty()) return None
            return ReplayGain(
                tags[OPUS_TRACK_GAIN] ?: tags[TRACK_GAIN], tags[TRACK_PEAK],
                tags[OPUS_ALBUM_GAIN] ?: tags[ALBUM_GAIN], tags[ALBUM_PEAK],
            )
        }

        private fun parseDb(value: String): Double? {
            val text = value.trim()
            val number = if (text.endsWith("dB", ignoreCase = true)) text.dropLast(2).trimEnd() else text
            // 有限范围涵盖常规标签，避免损坏的指数值把播放推到静音或满幅。
            return number.toDoubleOrNull()?.takeIf { it in -128.0..128.0 }
        }

        // Opus 解码器已应用头部增益。额外标签是相对它的 Q7.8 dB 值，参考电平从 -23 调到 -18 LUFS。
        private fun parseOpusGain(value: String): Double? =
            value.takeIf { it.length <= 6 }?.toShortOrNull()?.let { it / 256.0 + 5.0 }

        private const val TRACK_GAIN = "REPLAYGAIN_TRACK_GAIN"
        private const val TRACK_PEAK = "REPLAYGAIN_TRACK_PEAK"
        private const val ALBUM_GAIN = "REPLAYGAIN_ALBUM_GAIN"
        private const val ALBUM_PEAK = "REPLAYGAIN_ALBUM_PEAK"
        private const val OPUS_TRACK_GAIN = "R128_TRACK_GAIN"
        private const val OPUS_ALBUM_GAIN = "R128_ALBUM_GAIN"

        val nativeTagKeys = listOf(TRACK_GAIN, TRACK_PEAK, ALBUM_GAIN, ALBUM_PEAK)
    }
}
