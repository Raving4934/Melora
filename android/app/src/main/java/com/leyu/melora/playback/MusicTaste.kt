package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

/** 只在本机保留聚合值。不保存播放轨迹、文件路径、搜索词或音源响应。 */
internal data class MusicSignal(
    val uid: String,
    val artist: String = "",
    val started: Long = 0,
    val longTerm: Double = 0.0,
    val shortTerm: Double = 0.0,
    val seen: Long = 0,
) {
    fun longAt(now: Long) = longTerm * decay(now, started, 45)
    fun shortAt(now: Long) = shortTerm * decay(now, started, 2)
    fun exposure(now: Long) = if (seen == 0L) 0.0 else decay(now, seen, 3)

    private fun decay(now: Long, then: Long, days: Int) =
        0.5.pow((now - then).coerceAtLeast(0L) / (days * 86_400_000.0))

    fun toJson(): JSONObject = JSONObject().put("id", uid).put("artist", artist)
        .put("start", started).put("long", longTerm).put("short", shortTerm).put("seen", seen)
}

internal object MusicTaste {
    private const val LIMIT = 512
    private const val IMPRESSION_LIMIT = 180

    fun decode(rows: JSONArray?): List<MusicSignal> = buildList {
        if (rows == null) return@buildList
        repeat(minOf(rows.length(), LIMIT + IMPRESSION_LIMIT)) { i ->
            val row = rows.optJSONObject(i) ?: return@repeat
            val id = row.optString("id").takeIf(String::isNotBlank) ?: return@repeat
            add(MusicSignal(id, row.optString("artist"), row.optLong("start"),
                row.optDouble("long", 0.0), row.optDouble("short", 0.0), row.optLong("seen")))
        }
    }

    fun record(song: OnlineSong, listenedMs: Long, durationMs: Long, skipped: Boolean, startedAt: Long) {
        if (song.isBookChapter || listenedMs <= 0) return
        val fraction = if (durationMs > 0) listenedMs.toDouble() / durationMs else 0.0
        val weight = when {
            fraction >= 0.90 -> 3.0
            fraction >= 0.50 -> 1.0
            skipped && listenedMs < 10_000 -> -4.0
            listenedMs >= 30_000 -> 0.5
            else -> return
        }
        UserLibrary.recordMusic(startedAt) { update(it, song, startedAt, weight) }
    }

    fun update(rows: List<MusicSignal>, song: OnlineSong, start: Long, weight: Double): List<MusicSignal> {
        val uid = song.audioUid
        val old = rows.firstOrNull { it.uid == uid } ?: MusicSignal(uid)
        if (old.started >= start) return rows
        // 同曲连听只累积到有限权重，刚刚跳过时短期偏好可以迅速转向。
        val next = old.copy(artist = song.singer, started = start,
            longTerm = (old.longAt(start) + weight).coerceIn(-8.0, 10.0),
            shortTerm = (old.shortAt(start) + weight).coerceIn(-6.0, 6.0))
        return bounded(listOf(next), rows, setOf(uid))
    }

    fun shown(songs: List<OnlineSong>) {
        val ids = songs.filterNot(OnlineSong::isBookChapter).mapTo(linkedSetOf(), OnlineSong::audioUid)
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        UserLibrary.recordMusic(now) { rows ->
            val known = rows.associateBy(MusicSignal::uid)
            ids.removeAll { id -> known[id]?.let { now - it.seen < 3_600_000 } == true }
            if (ids.isEmpty()) rows
            else bounded(ids.map { (known[it] ?: MusicSignal(it)).copy(seen = now) }, rows, ids)
        }
    }

    // 浏览不能挤掉收听记录。新条目置顶，未变的尾段复用原 SQLite 块。
    private fun bounded(head: List<MusicSignal>, rows: List<MusicSignal>, replaced: Set<String>): List<MusicSignal> {
        var listens = 0
        var impressions = 0
        return (head.asSequence() + rows.asSequence().filterNot { it.uid in replaced })
            .filter { if (it.started > 0) ++listens <= LIMIT else ++impressions <= IMPRESSION_LIMIT }.toList()
    }
}
