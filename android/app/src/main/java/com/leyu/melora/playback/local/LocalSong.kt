package com.leyu.melora.playback.local

import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.AudioQualityBadge
import com.leyu.melora.playback.sdk.OnlineSong
import java.text.Normalizer
import java.util.BitSet
import java.util.Locale
import java.util.concurrent.atomic.AtomicReferenceArray
import org.json.JSONArray
import org.json.JSONObject

/** 一份搜索只对应一个有序曲库快照。查询收窄时沿用上次命中的位置。 */
internal class LocalSongSearch(private val songs: List<LocalSong>) {
    private val fields = arrayOf<(LocalSong) -> String>(
        LocalSong::title, LocalSong::artist, LocalSong::album, { it.uri.substringAfterLast('/') },
    )
    private val keys by lazy { AtomicReferenceArray<String>(songs.size * fields.size) }
    private val cacheLock = Any()
    private var latestQuery: Any? = null
    private var last: Match? = null

    private class Match(val query: String, val slots: BitSet, val songs: List<LocalSong>)

    fun filter(query: String): List<LocalSong> {
        val request = Any()
        val previous = synchronized(cacheLock) {
            latestQuery = request
            last
        }
        val text = query.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return songs
        if (previous?.query == text) return previous.songs
        val candidates = previous?.slots?.takeIf { text.contains(previous.query) }
        val matches = BitSet()
        val result = ArrayList<LocalSong>()
        val cache = keys
        // 新词包含旧词时，旧词首次命中之前的字段也不可能命中新词。
        var slot = candidates?.nextSetBit(0) ?: 0
        while (slot in 0 until cache.length()) {
            val position = slot / fields.size
            val song = songs[position]
            val end = (position + 1) * fields.size
            for (i in slot until end) {
                val key = cache[i] ?: fields[i % fields.size](song).lowercase(Locale.ROOT).also { cache.lazySet(i, it) }
                if (text in key) {
                    matches.set(i)
                    result.add(song)
                    break
                }
            }
            slot = candidates?.nextSetBit(end) ?: end
        }
        synchronized(cacheLock) {
            // 较早的搜索即使晚完成，也只能返回自己的结果。
            if (latestQuery === request) last = Match(text, matches, result)
        }
        return result
    }
}

/** 本地媒体歌曲：索引自 MediaStore 或自定义文件夹，播放时由本地文件直接接管。 */
data class LocalSong(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mimeType: String,
    val sampleRate: Int,
    val bitrate: Int,
    val modifiedAt: Long,
    val addedAt: Long,
    val year: Int = 0,
    val folder: String,
    val coverUri: String? = null,
    val infoFilled: Boolean = false,
    /** MediaMetadataRetriever/Media3 未识别时为 -1；旧索引读取同样默认为未知。 */
    val bitDepth: Int = -1,
    val channelCount: Int = -1,
    /** SAF 探测成功时的原始文件名，用来判断目录条目的标签结果能否复用。 */
    internal val probedDocumentName: String? = null,
    /** 仅保存在设备曲库中，使用音频所在的 SAF 授权树打开同目录歌词。 */
    internal val lyricDocumentIds: List<String> = emptyList(),
    val cue: CueTrack? = null,
    /** 同一文件版本内以用户写入为准，避免自动补全重新填入刚清空的字段。 */
    internal val tagEditId: String? = null,
    internal val manualFields: Int = if (tagEditId == null) 0 else LocalFillFields.ALL,
    internal val fillProfile: Int = 0,
    internal val libraryLyrics: String? = null,
) {
    // 同一曲目可跨多次建索引复用。复制修改标签时重新计算，匹配到同名候选才需要歌手键。
    @Volatile private var normalizedTitle: String? = null
    @Volatile private var normalizedArtist: String? = null
    internal val titleKey get() = normalizedTitle ?: titleKeyOf(title).also { normalizedTitle = it }
    internal val artistKey get() = normalizedArtist ?: artistKeyOf(artist).also { normalizedArtist = it }

    internal fun localUid(): String = "${SOURCE}_$id"

    /** 异步结果只属于读取时的那一版文件；描述信息和播放测得规格不参与版本判断。 */
    internal fun sameFileVersion(other: LocalSong?): Boolean = other != null &&
        id == other.id && uri == other.uri && modifiedAt == other.modifiedAt && sizeBytes == other.sizeBytes && cue == other.cue

    // 媒体库的修改时间只有秒精度，等长标签编辑可能不改变系统文件版本。
    internal fun sameTagVersion(other: LocalSong?): Boolean =
        sameFileVersion(other) && tagEditId == other?.tagEditId

    /** 本地索引与播放页共用同一实际音频规格映射。 */
    val audioSpecification: AudioSpecification
        get() = AudioSpecification.fromLocal(mimeType, uri, sampleRate, bitrate, bitDepth, channelCount)

    val isLossless: Boolean
        get() = audioSpecification.isLossless

    /** 使用索引中已确认的本地音频规格。 */
    val qualityBadge: AudioQualityBadge?
        get() = audioSpecification.qualityBadge

    /** 只有真实 DSD 文件是母带级；高采样率本身不能推出 MASTER。 */
    val isMaster: Boolean
        get() = audioSpecification.isDsd

    /** 本地资源通知播放注册表时使用的实际质量标识，不用目录能力猜测未知位深。 */
    val playbackQuality: String
        get() = audioSpecification.verifiedQuality ?: if (isLossless) "flac" else "local"

    /** 映射为在线歌曲壳（source=local）：收藏、入队、队列持久化统一走既有链路。 */
    fun toOnlineSong(): OnlineSong = OnlineSong(JSONObject().apply {
        put("source", SOURCE)
        put("songmid", id)
        put("localUri", uri)
        put("localFolder", folder)
        cue?.let { put("cue", it.toJson()) }
        put("name", title)
        put("singer", artist)
        put("albumName", album)
        put("interval", formatDuration(durationMs / 1000))
        coverUri?.let { put("img", it) }
    })

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("uri", uri)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("durationMs", durationMs)
        put("sizeBytes", sizeBytes)
        put("mimeType", mimeType)
        put("sampleRate", sampleRate)
        put("bitrate", bitrate)
        put("modifiedAt", modifiedAt)
        put("addedAt", addedAt)
        put("year", year)
        put("folder", folder)
        put("bitDepth", bitDepth)
        put("channelCount", channelCount)
        cue?.let { put("cue", it.toJson()) }
        coverUri?.let { put("coverUri", it) }
        probedDocumentName?.let { put("probedDocumentName", it) }
        if (lyricDocumentIds.isNotEmpty()) put("lyricDocumentIds", JSONArray(lyricDocumentIds))
        tagEditId?.let { put("tagEditId", it) }
        if (tagEditId != null || manualFields != 0) put("manualFields", manualFields)
        if (fillProfile != 0) put("fillProfile", fillProfile)
        libraryLyrics?.let { put("libraryLyrics", it) }
        if (infoFilled) put("infoFilled", true)
    }

    companion object {
        const val SOURCE = "local"
        fun fromJson(json: JSONObject): LocalSong? {
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            val uri = json.optString("uri").takeIf { it.isNotBlank() } ?: return null
            val cue = CueTrack.fromJson(json)
            if (id.startsWith("cue_") && cue == null) return null
            val edit = json.optString("tagEditId").takeIf { it.length == 16 && it.all { c -> c in "0123456789abcdef" } }
            return LocalSong(
                cue = cue,
                id = id,
                uri = uri,
                title = json.optString("title").ifBlank { "未知歌曲" },
                artist = json.optString("artist"),
                album = json.optString("album"),
                durationMs = json.optLong("durationMs"),
                sizeBytes = json.optLong("sizeBytes"),
                mimeType = json.optString("mimeType"),
                sampleRate = json.optInt("sampleRate"),
                bitrate = json.optInt("bitrate"),
                modifiedAt = json.optLong("modifiedAt"),
                addedAt = json.optLong("addedAt"),
                year = json.optInt("year"),
                folder = json.optString("folder"),
                coverUri = json.optString("coverUri").takeIf { it.isNotBlank() },
                infoFilled = json.optBoolean("infoFilled"),
                tagEditId = edit,
                manualFields = json.optInt("manualFields", if (edit == null) 0 else LocalFillFields.ALL) and LocalFillFields.ALL,
                fillProfile = json.optInt("fillProfile") and 64.inv(), // 旧索引中的逐字偏好不再触发补全
                libraryLyrics = json.optString("libraryLyrics").takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } },
                bitDepth = json.optInt("bitDepth", -1).takeIf { it > 0 } ?: -1,
                channelCount = json.optInt("channelCount", -1).takeIf { it > 0 } ?: -1,
                probedDocumentName = json.optString("probedDocumentName").takeIf(String::isNotBlank),
                lyricDocumentIds = json.optJSONArray("lyricDocumentIds")?.let { ids ->
                    List(minOf(ids.length(), LYRIC_EXTENSIONS.size)) { ids.optString(it) }.filter(String::isNotBlank)
                }.orEmpty(),
            )
        }

        private val titleDecoration = Regex("(?i)\\((feat|ft|live|remix|伴奏|和声)[^)]*\\)")
        private val punctuation = Regex("[\\s·・、,，.。!！?？'\"“”‘’\\-—_()（）\\[\\]【】《》<>]+")

        /** 网络歌曲与本地文件的匹配键：忽略大小写、空白、标点与常见装饰后缀。 */
        fun titleKeyOf(title: String): String = normalize(title)

        fun artistKeyOf(artist: String): String = normalize(artist)

        private fun normalize(raw: String): String =
            Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
                .replace(titleDecoration, "")
                .replace(punctuation, "")

        fun formatDuration(seconds: Long): String {
            val safe = seconds.coerceAtLeast(0)
            return "%02d:%02d".format(safe / 60, safe % 60)
        }
    }
}
