package com.leyu.melora.playback.local

import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.readBoundedBytes
import com.leyu.melora.playback.recoverableOrNull
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** 以 INDEX 01 为起点。末轨一直播放到源文件结束，不用容器估算时长裁尾。 */
data class CueTrack(val number: Int, val startMs: Long, val endMs: Long?) {
    internal fun toJson() = JSONObject().put("number", number).put("start", startMs).put("end", endMs)

    internal fun relativeLyrics(lines: List<LyricLine>): List<LyricLine> {
        val limit = endMs ?: Long.MAX_VALUE
        return lines.filter { it.startMs in startMs until limit }.map { line ->
            line.copy(
                startMs = line.startMs - startMs,
                endMs = line.endMs?.coerceAtMost(limit)?.minus(startMs),
                words = line.words.filter { it.startMs in startMs until limit }.map {
                    it.copy(startMs = it.startMs - startMs, endMs = minOf(it.endMs, limit) - startMs)
                },
            )
        }
    }

    companion object {
        internal fun fromJson(raw: JSONObject?): CueTrack? {
            val value = raw?.optJSONObject("cue") ?: return null
            val number = value.optInt("number")
            val start = value.optLong("start", -1)
            val end = if (value.has("end")) value.optLong("end", -1) else null
            if (number !in 1..99 || start !in 0..MAX_MS || end != null && end !in (start + 1)..MAX_MS) return null
            return CueTrack(number, start, end)
        }

        private const val MAX_MS = 600_000_000L
    }
}

private data class CueEntry(
    val number: Int,
    val file: String,
    var title: String = "",
    var artist: String = "",
    var start: Long? = null,
)

private val fileCommand = Regex("""(?:"([^"]+)"|(.+))\s+\S+""")
private val trackCommand = Regex("""(\d{1,2})\s+AUDIO""", RegexOption.IGNORE_CASE)
private val indexCommand = Regex("""(\d{1,2})\s+(\d{1,4}):([0-5]\d):(\d{2})""")

/** 只引用已枚举的同目录音频，不按外部 CUE 内容直接拼接或打开路径。 */
internal fun parseCueSheet(text: String, files: Map<String, LocalSong>): Map<String, List<LocalSong>>? {
    var album = ""
    var performer = ""
    var file = ""
    var track: CueEntry? = null
    val entries = mutableListOf<CueEntry>()
    val seen = mutableSetOf<String>()
    for (line in text.removePrefix("\uFEFF").lineSequence()) {
        val row = line.trim()
        val split = row.indexOfFirst(Char::isWhitespace)
        if (split <= 0) continue
        val value = row.substring(split).trim()
        when (row.substring(0, split).uppercase(Locale.ROOT)) {
            "FILE" -> {
                if (file.isNotEmpty() && track == null) return null
                val match = fileCommand.matchEntire(value) ?: return null
                file = match.groupValues[1].ifEmpty { match.groupValues[2] }.trim()
                    .removePrefix("./").removePrefix(".\\").lowercase(Locale.ROOT)
                if (file !in files || !seen.add(file)) return null
                track = null
            }
            "TRACK" -> {
                val number = trackCommand.matchEntire(value)?.groupValues?.get(1)?.toInt() ?: return null
                if (file.isEmpty() || number <= (entries.lastOrNull()?.number ?: 0)) return null
                track = CueEntry(number, file)
                entries += track
            }
            "TITLE" -> if (track == null) album = value.removeSurrounding("\"") else track.title = value.removeSurrounding("\"")
            "PERFORMER" -> if (track == null) performer = value.removeSurrounding("\"") else track.artist = value.removeSurrounding("\"")
            "INDEX" -> {
                val entry = track ?: return null
                val match = indexCommand.matchEntire(value) ?: return null
                val (index, minutes, seconds, frame) = match.destructured
                if (frame.toInt() >= 75) return null
                if (index.toInt() != 1) continue
                if (entry.start != null) return null
                entry.start = (minutes.toLong() * 60 + seconds.toLong()) * 1000 + frame.toLong() * 1000 / 75
            }
        }
    }
    if (track == null || entries.any { it.start == null }) return null
    return entries.groupBy { it.file }.mapValues { (name, tracks) ->
        val source = files.getValue(name)
        tracks.mapIndexed { index, item ->
            val start = requireNotNull(item.start)
            val next = tracks.getOrNull(index + 1)?.start
            if (next != null && next <= start || source.durationMs > 0 && start >= source.durationMs) return null
            source.copy(
                id = "cue_${item.number}_${source.id}",
                title = item.title.ifBlank { "音轨 " + item.number.toString().padStart(2, '0') },
                artist = item.artist.ifBlank { performer.ifBlank { source.artist } },
                album = album.ifBlank { source.album.ifBlank { source.title } },
                durationMs = ((next ?: source.durationMs) - start).coerceAtLeast(0),
                cue = CueTrack(item.number, start, next),
            )
        }
    }
}

/** 同名文件或多份 CUE 同时引用同一音频时不猜测。解析失败保留原整轨。 */
internal suspend fun expandCueSheets(
    songs: List<LocalSong>,
    names: List<String>,
    sheets: List<String>,
    open: (String) -> InputStream?,
): List<LocalSong> {
    if (sheets.isEmpty() || songs.isEmpty()) return songs
    val keys = names.map { it.lowercase(Locale.ROOT) }
    val files = keys.indices.groupBy { keys[it] }.mapNotNull { (key, indices) ->
        indices.singleOrNull()?.let { key to songs[it] }
    }.toMap()
    val replacements = mutableMapOf<String, List<LocalSong>?>()
    for (sheet in sheets) {
        currentCoroutineContext().ensureActive()
        val parsed = recoverableOrNull {
            val bytes = open(sheet)?.use { it.readBoundedBytes(1024 * 1024) } ?: return@recoverableOrNull null
            parseCueSheet(decodeLocalText(bytes) ?: return@recoverableOrNull null, files)
        } ?: continue
        parsed.forEach { (name, tracks) -> replacements[name] = if (name in replacements) null else tracks }
    }
    return songs.flatMapIndexed { index, song -> replacements[keys[index]] ?: listOf(song) }
}
