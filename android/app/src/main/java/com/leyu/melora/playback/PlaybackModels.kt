package com.leyu.melora.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.leyu.melora.playback.local.CueTrack
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.local.sourceMimeType
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONObject

internal const val MIN_PLAYBACK_SPEED = 0.5f
internal const val MAX_PLAYBACK_SPEED = 2f
private const val SPEED_TICKS = 10f
internal const val PLAYBACK_SPEED_STEP = 1f / SPEED_TICKS

internal fun boundedPlaybackSpeed(speed: Float): Float =
    if (speed.isFinite()) speed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED) else 1f

internal fun normalizePlaybackSpeed(speed: Float): Float =
    (boundedPlaybackSpeed(speed) * SPEED_TICKS).roundToInt() / SPEED_TICKS

internal fun pitchCorrectedPlaybackParameters(speed: Float) = PlaybackParameters(normalizePlaybackSpeed(speed), 1f)

enum class PlayMode(val storageValue: String, @get:Player.RepeatMode internal val repeat: Int, internal val shuffled: Boolean) {
    List("list", Player.REPEAT_MODE_ALL, false),
    Single("single", Player.REPEAT_MODE_ONE, false),
    Shuffle("shuffle", Player.REPEAT_MODE_ALL, true);

    internal fun next(): PlayMode = entries[(ordinal + 1) % entries.size]

    companion object {
        internal fun restore(value: String?, fallback: PlayMode = List): PlayMode =
            entries.firstOrNull { it.storageValue == value } ?: fallback
    }
}

/** 初始化、切换及备份恢复共用模式映射，不触碰倍速、进度或队列。 */
internal fun Player.applyPlayMode(mode: PlayMode) {
    repeatMode = mode.repeat
    shuffleModeEnabled = mode.shuffled
}

/** 从播放器导出的时间线读取当前引擎顺序；固定关闭重复，避免单曲循环造成遍历不终止。 */
internal fun Player.playbackQueueOrder(shuffled: Boolean = shuffleModeEnabled): List<Int> {
    val timeline = currentTimeline
    val windowCount = timeline.windowCount
    if (windowCount == 0) return emptyList()

    val order = ArrayList<Int>(windowCount)
    var index = timeline.getFirstWindowIndex(shuffled)
    while (index != C.INDEX_UNSET && order.size < windowCount) {
        order += index
        index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffled)
    }
    return order
}

/** 播放层统一曲目模型：在线与本地索引歌曲都可携带归一化 raw；raw=null 仅用于外部直链兜底。 */
data class UiTrack(
    val uid: String,
    val title: String,
    val artist: String,
    val album: String,
    val source: String = "",
    val artwork: String? = null,
    val raw: JSONObject? = null,
    internal val downloadUri: String? = null,
) {
    val isOnline: Boolean get() = raw != null
    internal val isBookChapter = raw?.optBoolean("isBookChapter") == true
    /** Media3 与播放缓存使用此编号。uid 保留给目录及旧队列快照。 */
    internal val audioUid = if (isBookChapter) OnlineSong.from(raw)?.takeIf { it.uid == uid }?.audioUid ?: uid else uid

    companion object {
        fun fromOnline(song: OnlineSong): UiTrack = UiTrack(
            uid = song.uid,
            title = song.name,
            artist = song.singer,
            album = song.albumName,
            source = song.source,
            artwork = if (song.source == LocalSong.SOURCE) song.img else CoverLoader.cachedUrl(song),
            raw = song.raw,
        )

        fun fromRaw(raw: JSONObject?): UiTrack? {
            val song = OnlineSong.from(raw) ?: return null
            return fromOnline(song)
        }
    }
}

/** 本地点播、队列检查和数据源都以原曲目保存的文件身份为准。 */
internal fun UiTrack.explicitLocalResourceUri(
    indexed: LocalSong? = if (source == LocalSong.SOURCE) LocalMediaStore.matchTrack(this) else null,
): String? = when {
    downloadUri != null -> downloadUri
    source == LocalSong.SOURCE -> indexed?.uri ?: raw?.optString("localUri")
    !isOnline -> uid
    else -> null
}?.takeIf { it.startsWith("file:") || it.startsWith("content:") }

/** Media3/Coil 可直接读取的封面地址；本地 file/content 与网络封面走同一元数据链路。 */
internal fun playableArtworkUri(value: String?, enabled: Boolean = true): String? = value
    ?.takeIf { enabled }
    ?.takeIf { artwork -> artwork.substringBefore(':', missingDelimiterValue = "").lowercase() in ARTWORK_SCHEMES }

private val ARTWORK_SCHEMES = setOf("http", "https", "file", "content")

data class LocalPlaybackFile(val uri: String, val song: LocalSong?, val cue: CueTrack? = song?.cue)

internal fun PlayerUiState.isCurrentDownload(record: DownloadCenter.Record): Boolean =
    record.savedUri != null && localPlaybackFile?.uri == record.savedUri

/** 同文案连续出现也属于两次投递。有效期包含界面在后台和设备休眠的时间。 */
class PlaybackNotice(private val text: String, val kind: Kind = Kind.General) {
    enum class Kind { General, Recovery, Failure }

    private val expiresAtMs = SystemClock.elapsedRealtime() + 2_400L
    val remainingMs: Long get() = expiresAtMs - SystemClock.elapsedRealtime()
    val visibleText: String? get() = text.takeIf { remainingMs > 0 }
}

data class PlayerUiState(
    val ready: Boolean = false,
    val current: UiTrack? = null,
    val queue: List<UiTrack> = emptyList(),
    /** 展示播放顺序对应的原始 mediaItem 索引；queue 本身始终按原始顺序保存。 */
    val queueOrder: List<Int> = queue.indices.toList(),
    val currentIndex: Int = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val positionSampleRealtimeMs: Long = 0,
    /** 采样位置时播放器报告的倍速。 */
    val positionSampleSpeed: Float = 1f,
    val positionAdvancing: Boolean = false,
    val durationMs: Long = 0,
    val mode: PlayMode = PlayMode.List,
    /** 倍速控件的当前值，包含尚未提交给播放器的操作。 */
    val speed: Float = 1f,
    val resolving: Boolean = false,
    val notice: PlaybackNotice? = null,
    /** 当前曲目最终停播的原因，独立于可关闭、可过期的提示。 */
    val playbackFailure: String? = null,
    val quality: String? = null,
    val resolvedPlatform: String? = null,
    // 实际播放来源（resourceId）：lx:<scriptId>:<hash>（脚本）或内置
    val resolvedBy: String? = null,
    // 当前解析确实命中完整音频缓存；边播边写入缓存不算命中。
    val fromCompleteCache: Boolean = false,
    // 实际选中输入音轨的规格，用于展示徽标和校验缓存音质，不取请求档位。
    val audioSpec: AudioSpecification? = null,
    // 当前播放队列的来源标识（如 board.kw.93 / playlist.kw.xxx），供卡片播放按钮跟随状态
    val queueId: String? = null,
    val pendingQueueId: String? = null,
    /** 连续采样校正时的显示下界；实际positionMs和保存断点始终保留播放器原值。 */
    val lyricPositionFloorMs: Long = 0,
    val localPlaybackFile: LocalPlaybackFile? = null,
    internal val signalKey: PlaybackSignalKey? = null,
    /** 队列确认操作只作用于打开时的内容版本，同一来源也可能重新生成队列。 */
    internal val queueRevision: Long = 0,
) {
    val message: String? get() = notice?.visibleText
}

/** 全屏歌词外观；由设置中心持久化，mini与桌面悬浮歌词保持各自字号。 */
data class LyricsUiConfig(
    val fontSizeSp: Float = DEFAULT_FONT_SIZE_SP,
    val isCentered: Boolean = false,
    val isBold: Boolean = false,
    val isBlurEnabled: Boolean = false,
    val isWordLiftEnabled: Boolean = true,
) {
    fun resizeBy(steps: Int): LyricsUiConfig =
        copy(fontSizeSp = (fontSizeSp + steps * 2f).coerceIn(FONT_SIZE_MIN_SP, FONT_SIZE_MAX_SP))

    fun resetFontSize(): LyricsUiConfig = copy(fontSizeSp = DEFAULT_FONT_SIZE_SP)

    internal fun normalized(): LyricsUiConfig = copy(
        fontSizeSp = if (fontSizeSp.isFinite()) fontSizeSp.coerceIn(FONT_SIZE_MIN_SP, FONT_SIZE_MAX_SP) else DEFAULT_FONT_SIZE_SP,
    )

    internal fun toJson(): JSONObject = JSONObject()
        .put("fontSizeSp", fontSizeSp).put("isCentered", isCentered)
        .put("isBold", isBold).put("isBlurEnabled", isBlurEnabled)
        .put("isWordLiftEnabled", isWordLiftEnabled)

    companion object {
        const val DEFAULT_FONT_SIZE_SP = 22f
        const val FONT_SIZE_MIN_SP = 16f
        const val FONT_SIZE_MAX_SP = 30f

        internal fun fromJson(value: JSONObject): LyricsUiConfig = LyricsUiConfig(
            fontSizeSp = value.optDouble("fontSizeSp", DEFAULT_FONT_SIZE_SP.toDouble()).toFloat(),
            isCentered = value.optBoolean("isCentered", false),
            isBold = value.optBoolean("isBold", false),
            isBlurEnabled = value.optBoolean("isBlurEnabled", false),
            isWordLiftEnabled = value.optBoolean("isWordLiftEnabled", true),
        ).normalized()
    }
}

/** 横向保存对齐锚点、纵向保存窗口顶部相对屏幕的坐标（可为负）；空轴使用对齐默认位置。 */
internal data class DesktopLyricPosition(
    val xFraction: Float? = null,
    val yFraction: Float? = null,
) {
    internal fun normalized() = copy(
        xFraction = xFraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
        yFraction = yFraction?.takeIf { it.isFinite() }?.coerceIn(-1f, 1f),
    )

    internal fun toJson(): JSONObject {
        val position = normalized()
        return JSONObject().apply {
            position.xFraction?.let { put("xFraction", it) }
            position.yFraction?.let { put("yFraction", it) }
        }
    }

    companion object {
        internal fun fromJson(value: JSONObject): DesktopLyricPosition {
            fun fraction(key: String): Float? {
                val number = (value.opt(key) as? Number)?.toDouble() ?: return null
                return number.takeIf { it.isFinite() }?.coerceIn(-1.0, 1.0)?.toFloat()
            }
            return DesktopLyricPosition(fraction("xFraction"), fraction("yFraction")).normalized()
        }
    }
}

private val credit = Regex(
    """^[【\[(（]?\s*(?:纯音乐|此歌曲为纯音乐|暂无歌词|版权|未经|本歌曲|instrumental\b|[©℗]""" +
        """|(?:作[词詞曲]|[词詞曲]|[编編]曲|演唱|原唱|歌手|歌名|制作人?|混音|录音|母带|和声|监制|配唱|吉他|贝斯|钢琴|鼓""" +
        """|(?:联合)?出品(?:人|厂牌|方|公司)?|发行(?:人|方|公司)?|词曲|统筹|策划|发行统筹)(?:\s*[:：/／]|\s+)""" +
        """|(?:lyrics?|music|written|produced|arranged|composed|producer|composer|OP|SP)(?:\s+by\b|\s*[:：]))""",
    RegexOption.IGNORE_CASE,
)

/** 所有格式共用一份时序模型；words 为空意味着只有行级时间，不能假定逐词进度。 */
data class LyricWord(val text: String, val startMs: Long, val endMs: Long)

enum class LyricAlignment { Start, End }

data class LyricLine(
    val startMs: Long,
    val text: String,
    val translation: String? = null,
    val endMs: Long? = null,
    val words: List<LyricWord> = emptyList(),
    val romanization: String? = null,
    val alignment: LyricAlignment = LyricAlignment.Start,
    val isBackground: Boolean = false,
    // 仅在播放展示时生成。解析、匹配、缓存和标签始终只认 words。
    internal val simulatedWords: List<LyricWord> = emptyList(),
) {
    internal val displayWords: List<LyricWord> get() = words.ifEmpty { simulatedWords }

    internal fun isLyricText() = !isBackground && text.length in 1..512 && '\n' !in text &&
        text.indices.any { Character.isLetterOrDigit(text.codePointAt(it)) } && !credit.containsMatchIn(text.trimStart())
}

data class PlayerLyric(
    val uid: String,
    val title: String,
    val artist: String,
    val lines: List<LyricLine>,
    val source: String,
) {
    internal fun isTimedText(index: Int): Boolean {
        val line = lines[index]
        return line.isLyricText() && (index != 0 || line.text != "$title - $artist" && line.text != "$artist - $title")
    }
}

/** 来自Media3选中输入音轨，而不是用户设置、目录能力或音源请求参数；bitrate是平均码率，未知为-1。 */
data class AudioSpecification(
    val mimeType: String?,
    val sampleRate: Int,
    val bitrate: Int,
    val bitDepth: Int = -1,
    val channelCount: Int = -1,
) {
    private val normalizedMimeType: String? get() = mimeType?.trim()?.lowercase(Locale.ROOT)

    /** 只有真实 DSD 容器才是母带级；高采样率 PCM/FLAC 仍按位深归入 HR/SQ。 */
    val isDsd: Boolean get() = normalizedMimeType in DSD_MIME_TYPES

    val isLossless: Boolean get() = normalizedMimeType in LOSSLESS_MIME_TYPES

    /** 未知位深的无损文件不能冒充16bit；有足够证据时才纠正缓存的音质身份。 */
    val verifiedQuality: String? get() = when {
        isDsd -> "master"
        isLossless -> if (bitDepth >= 24) "flac24bit" else if (bitDepth > 0) "flac" else null
        normalizedMimeType == "audio/mpeg" -> bitrate.takeIf { it > 0 }?.let { "${(it.toLong() + 500) / 1000}k" }
        normalizedMimeType == "audio/mp4a-latm" -> bitrate.takeIf { it > 0 }?.let { "aac${it / 1000}k" }
        normalizedMimeType == "audio/vorbis" -> bitrate.takeIf { it > 0 }?.let { "ogg${it / 1000}k" }
        else -> null
    }

    /** 即使流没有平均码率，已识别的有损编码也足以否决无损声明。 */
    internal fun verifiedStreamQuality(claimedQuality: String?): String? = verifiedQuality
        ?: if (claimedQuality != null && SourceResolver.qualityRank(claimedQuality) >= SourceResolver.qualityRank("flac")) when (codecLabel) {
            "MP3" -> "mp3"
            "AAC" -> "aac"
            "Vorbis" -> "ogg"
            "Opus" -> "opus"
            else -> null
        } else null

    val codecLabel: String? get() = codecLabelForMime(mimeType)

    internal val displayBitrateKbps: Int? get() =
        bitrate.takeIf { it >= 1_000 }?.let { ((it + 500L) / 1_000).toInt() }

    val sampleRateLabel: String? get() = if (sampleRate <= 0) null else {
        val mhz = isDsd && sampleRate >= 1_000_000
        val rate = java.math.BigDecimal.valueOf(sampleRate.toLong(), if (mhz) 6 else 3).stripTrailingZeros()
        "${rate.toPlainString()} ${if (mhz) "MHz" else "kHz"}"
    }

    val qualityBadge: AudioQualityBadge? get() = when {
        isDsd -> {
            val multiplier = (sampleRate / 44_100).takeIf {
                sampleRate % 44_100 == 0 && it in DSD_MULTIPLIERS
            }
            AudioQualityBadge(AudioQualityTier.Dsd, shortSpec = multiplier?.toString() ?: sampleRateLabel)
        }
        isLossless && bitDepth >= 24 ->
            AudioQualityBadge(AudioQualityTier.HiRes, shortSpec = sampleRateLabel ?: "${bitDepth}-bit")
        isLossless && bitDepth > 0 -> AudioQualityBadge(
            AudioQualityTier.Lossless,
            shortSpec = sampleRateLabel?.removeSuffix(" kHz")?.let { "$bitDepth/$it" } ?: "${bitDepth}-bit",
            splitLabel = codecLabel ?: AudioQualityTier.Lossless.label,
        )
        isLossless -> null
        normalizedMimeType == "audio/eac3-joc" -> AudioQualityBadge(AudioQualityTier.Atmos, shortSpec = "DOLBY")
        else -> compressedAudioBadge(displayBitrateKbps ?: 0, codecLabel, channelCount)
    }

    /** 只用同一文件的已知字段补齐所选轨道。规格冲突时可能是另一条音轨。 */
    internal fun withKnownFileFields(file: AudioSpecification?): AudioSpecification {
        if (file == null || codecLabel == null || codecLabel != file.codecLabel ||
            (normalizedMimeType != file.normalizedMimeType && codecLabel == "E-AC-3")) return this
        fun conflicts(a: Int, b: Int) = a > 0 && b > 0 && a != b
        if (conflicts(sampleRate, file.sampleRate) || conflicts(bitDepth, file.bitDepth) ||
            conflicts(channelCount, file.channelCount) || conflicts(bitrate, file.bitrate)) return this
        return copy(
            sampleRate = sampleRate.takeIf { it > 0 } ?: file.sampleRate,
            bitrate = bitrate.takeIf { it > 0 } ?: file.bitrate,
            bitDepth = bitDepth.takeIf { it > 0 } ?: file.bitDepth,
            channelCount = channelCount.takeIf { it > 0 } ?: file.channelCount,
        )
    }

    companion object {
        internal fun codecLabelForMime(mime: String?): String? = when (mime?.trim()?.lowercase(Locale.ROOT)) {
            "audio/flac", "audio/x-flac" -> "FLAC"
            "audio/alac" -> "ALAC"
            "audio/x-ms-wma", "audio/wma" -> "WMA"
            "audio/wma-lossless" -> "WMA Lossless"
            "audio/ape", "audio/x-ape" -> "APE"
            "audio/raw" -> "PCM"
            "audio/wav", "audio/x-wav" -> "WAV"
            in DSD_MIME_TYPES -> "DSD"
            "audio/mpeg" -> "MP3"
            "audio/mpeg-l1" -> "MP1"
            "audio/mpeg-l2" -> "MP2"
            "audio/mp4a-latm", "audio/aac", "audio/aac-adts" -> "AAC"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/ac3" -> "AC-3"
            "audio/eac3", "audio/eac3-joc" -> "E-AC-3"
            "audio/ac4" -> "AC-4"
            "audio/vnd.dts" -> "DTS"
            "audio/vnd.dts.hd" -> "DTS-HD"
            "audio/true-hd" -> "TrueHD"
            "audio/iamf" -> "IAMF"
            "audio/mha1", "audio/mhm1" -> "MPEG-H"
            "audio/amr-wb" -> "AMR-WB"
            "audio/3gpp", "audio/amr" -> "AMR"
            else -> null
        }

        /** 将当前选中音轨的Media3格式映射为实测规格；不使用Format.bitrate的峰值优先语义。 */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun fromFormat(format: Format): AudioSpecification {
            if (format.sampleMimeType == com.leyu.melora.playback.local.MELORA_DSD_MIME_TYPE) {
                return AudioSpecification("audio/dsd", format.sampleRate * 8, format.averageBitrate, bitDepth = 1, channelCount = format.channelCount)
            }
            val bitDepth = format.flacStreamInfo()?.bitsPerSample ?: pcmDepth(format.pcmEncoding)
            return AudioSpecification(format.sourceMimeType, format.sampleRate, format.averageBitrate, bitDepth, format.channelCount)
        }

        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        internal fun pcmDepth(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_8BIT -> 8
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
            else -> -1
        }

        /**
         * 将本地索引的容器/扩展名映射为与播放页相同的实测规格模型。
         * 扩展名只用于识别本地索引中 MediaStore 未提供的容器，不用于猜测采样率或位深。
         */
        fun fromLocal(
            mimeType: String?,
            uri: String,
            sampleRate: Int,
            bitrate: Int,
            bitDepth: Int = -1,
            channelCount: Int = -1,
        ): AudioSpecification {
            val mime = mimeType?.trim()?.lowercase(Locale.ROOT)
            val declared = AudioSpecification(mime, sampleRate, bitrate, bitDepth, channelCount)
            if (declared.codecLabel != null) return declared
            val extension = uri.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
            return FILE_AUDIO_MIME_TYPES[extension]?.let { declared.copy(mimeType = it) } ?: declared
        }

        private val DSD_MIME_TYPES = setOf("audio/dsd", "audio/x-dsd", "audio/vnd.dsd", "audio/dsf", "audio/dff")
        private val DSD_MULTIPLIERS = setOf(64, 128, 256, 512, 1024)
        private val FILE_AUDIO_MIME_TYPES = mapOf(
            "dsd" to "audio/dsd", "dsf" to "audio/dsd", "dff" to "audio/dsd",
            "flac" to "audio/flac", "alac" to "audio/alac", "ape" to "audio/ape",
            "wav" to "audio/wav", "wave" to "audio/wav", "mp3" to "audio/mpeg",
            "m4a" to "audio/mp4", "ogg" to "audio/ogg",
            "aac" to "audio/aac", "opus" to "audio/opus", "wma" to "audio/x-ms-wma",
        )
        private val LOSSLESS_MIME_TYPES = setOf(
            "audio/flac", "audio/x-flac", "audio/alac", "audio/ape", "audio/x-ape", "audio/raw", "audio/wav", "audio/x-wav",
            "audio/wma-lossless", *DSD_MIME_TYPES.toTypedArray(),
        )
    }
}
