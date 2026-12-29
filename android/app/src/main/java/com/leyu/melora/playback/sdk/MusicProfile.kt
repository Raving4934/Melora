package com.leyu.melora.playback.sdk

import com.leyu.melora.playback.MusicSignal
import com.leyu.melora.playback.UserLibrary

/** 一次选曲固定一份快照。检索仍只发原有的歌手词，行为分数和搜索匹配留在本机。 */
internal class MusicProfile(
    daily: Boolean,
    signals: List<MusicSignal> = UserLibrary.musicSignals,
    searches: List<String> = UserLibrary.searchHistory.value,
    private val now: Long = System.currentTimeMillis(),
) {
    private val feedback = signals.associateBy(MusicSignal::uid)
    private val artists = linkedMapOf<String, Double>()
    private val credits = mutableMapOf<String, String>()
    private val queries = searches.take(3).map(SourceResolver::recordingTextKey).filter(String::isNotEmpty)

    init {
        for (signal in signals) {
            if (signal.started == 0L) continue
            val long = signal.longAt(now)
            val short = signal.shortAt(now)
            val score = if (daily) long * 0.8 + short * 0.2 else long * 0.2 + short * 0.8
            for (name in SourceResolver.splitArtists(signal.artist)) {
                val key = SourceResolver.recordingTextKey(name)
                if (key.isEmpty() || key in SourceResolver.unknownArtists) continue
                credits.putIfAbsent(key, name)
                artists[key] = (artists[key] ?: 0.0) + score
            }
        }
    }

    fun adjustSeeds(scores: MutableMap<String, Double>, names: MutableMap<String, String>) {
        for ((key, score) in artists) {
            val weight = (scores[key] ?: 0.0) + score.coerceIn(-12.0, 12.0)
            if (weight < 0.25) scores.remove(key) else {
                scores[key] = weight
                names.putIfAbsent(key, credits.getValue(key))
            }
        }
    }

    /** 同分延续原有轮询顺序，保留每五个位置中的一个给尚未接触过的歌手。 */
    fun rank(pool: List<OnlineSong>): List<OnlineSong> {
        if (pool.size < 2 || feedback.isEmpty() && queries.isEmpty()) return pool
        val scored = pool.map { song ->
            val keys = SourceResolver.splitArtists(song.singer).map(SourceResolver::recordingTextKey)
            val affinity = keys.mapNotNull(artists::get).maxOrNull()?.coerceIn(-6.0, 6.0) ?: 0.0
            val match = queries.isNotEmpty() && (keys.any { it in queries } ||
                SourceResolver.recordingTextKey(song.name) in queries)
            val signal = feedback[song.audioUid]
            val penalty = if (signal == null) 0.0 else 9.0 * signal.exposure(now) - signal.shortAt(now).coerceAtMost(0.0)
            song to (affinity + (if (match) 2.0 else 0.0) - penalty)
        }
        val (unfamiliar, familiar) = scored.partition { it.second == 0.0 }
        val ordered = familiar.sortedByDescending { it.second }
        val explore = unfamiliar.iterator()
        return buildList(pool.size) {
            for ((song, score) in ordered) {
                if (score < 0) while (explore.hasNext()) add(explore.next().first)
                if (size % 5 == 4 && explore.hasNext()) add(explore.next().first)
                add(song)
            }
            while (explore.hasNext()) add(explore.next().first)
        }
    }
}
