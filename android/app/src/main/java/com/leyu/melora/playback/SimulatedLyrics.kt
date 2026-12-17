package com.leyu.melora.playback

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlin.math.roundToLong

internal const val PLAIN_LRC_INTERLUDE_MIN_SPAN_MS = 10_000L
internal const val PLAIN_LRC_INTERLUDE_LEAD_MS = 5_000L

/** 只订阅一遍原歌词。开关与时长变化不重新查词，不跟随播放进度重算。 */
internal fun Flow<PlayerLyric?>.forPlayback(
    track: UiTrack,
    durationMs: Flow<Long>,
): Flow<PlayerLyric?> {
    if (track.isBookChapter) return this
    return combine(this, durationMs.distinctUntilChanged(), MeloraSettings.simulateWordLyrics, MeloraSettings.eInkMode) {
        lyric, duration, enabled, eInk ->
        if (enabled && !eInk) lyric?.withSimulatedWords(duration) else lyric
    }.flowOn(Dispatchers.Default)
}

private val credit = Regex(
    """^[【\[(（]?\s*(?:纯音乐|此歌曲为纯音乐|暂无歌词|版权|未经|本歌曲|instrumental\b|[©℗]""" +
        """|(?:作[词詞曲]|[词詞曲]|[编編]曲|演唱|原唱|歌手|歌名|制作人?|混音|录音|母带|和声|监制|配唱|吉他|贝斯|钢琴|鼓""" +
        """|(?:联合)?出品(?:人|厂牌|方|公司)?|发行(?:人|方|公司)?|词曲|统筹|策划|发行统筹)(?:\s*[:：/／]|\s+)""" +
        """|(?:lyrics?|music|written|produced|arranged|composed|producer|composer|OP|SP)(?:\s+by\b|\s*[:：]))""",
    RegexOption.IGNORE_CASE,
)

private data class Beat(val text: String, val weight: Double, val pause: Double)

/** 记录切点而不重拼正文，标点和空格随前一个字保留，英文缩写按一个词处理。 */
private fun beats(text: String): List<Beat> {
    val starts = mutableListOf<Int>()
    var inWord = false
    var index = 0
    while (index < text.length) {
        val code = text.codePointAt(index)
        if (Character.isLetterOrDigit(code)) {
            val single = Character.isIdeographic(code) || code in 0x3040..0x30ff || code in 0xac00..0xd7a3
            if (single || !inWord) starts += index
            inWord = !single
        } else if (code != '\''.code && code != '’'.code && Character.getType(code) != Character.NON_SPACING_MARK.toInt()) {
            inWord = false
        }
        index += Character.charCount(code)
    }
    return starts.mapIndexed { i, start ->
        val end = starts.getOrNull(i + 1) ?: text.length
        val part = text.substring(if (i == 0) 0 else start, end)
        val weight = when {
            text[start] in "的了着得地吗呢" -> 0.75
            Character.isIdeographic(text.codePointAt(start)) -> 1.0
            else -> 1.0 + 0.18 * (part.count { it.isLetterOrDigit() } - 2).coerceIn(0, 7)
        }
        val last = i == starts.lastIndex
        val pause = when {
            last -> 0.0
            part.any { it in "。！？!?…；;" } -> 0.65
            part.any { it in "，、,:：." } -> 0.35
            else -> 0.0
        }
        Beat(part, if (last) weight + 0.65 else weight, pause)
    }
}

/** 只给缺时间的正文估算显示进度，不改变真实句界、翻译或原始词轨。 */
internal fun PlayerLyric.withSimulatedWords(durationMs: Long): PlayerLyric {
    if (lines.none { it.words.isEmpty() } || lines.sumOf { it.text.length.toLong() } > 65_536L) return this
    val spans = LongArray(lines.size)
    var next = durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
    for (i in lines.indices.reversed()) {
        val line = lines[i]
        if (line.isBackground || line.text.isBlank() || line.startMs < 0L) continue
        val boundary = minOf(line.endMs ?: Long.MAX_VALUE, next)
        if (boundary > line.startMs) spans[i] = boundary - line.startMs
        next = minOf(next, line.startMs)
    }
    val parts = lines.mapIndexed { i, line ->
        val text = line.text
        if (line.words.isNotEmpty() || spans[i] < 160L || text.length !in 1..512 ||
            '\n' in text || credit.containsMatchIn(text.trimStart()) ||
            (i == 0 && (text == "$title - $artist" || text == "$artist - $title"))
        ) emptyList() else beats(text)
    }
    val units = parts.map { row -> row.sumOf { it.weight + it.pause } }
    var changed = false
    val result = lines.mapIndexed { i, line ->
        val row = parts[i]
        if (row.isEmpty() || spans[i] < row.size * 45L) return@mapIndexed line
        // 邻近句的典型速度只限制过长的时间窗，短句不拖到间奏或尾奏结束。
        val nearby = (maxOf(0, i - 3)..minOf(lines.lastIndex, i + 3)).mapNotNull { j ->
            if (j != i && units[j] > 0 && spans[j] in 500 until PLAIN_LRC_INTERLUDE_MIN_SPAN_MS)
                spans[j] / units[j] else null
        }.sorted()
        val pace = nearby.getOrNull(nearby.size / 2)?.coerceIn(160.0, 650.0) ?: 380.0
        val window = if (line.endMs == null && spans[i] >= PLAIN_LRC_INTERLUDE_MIN_SPAN_MS)
            PLAIN_LRC_INTERLUDE_LEAD_MS else spans[i]
        val cap = (pace * units[i] * 1.45).roundToLong().coerceAtLeast(1_200L)
        val span = minOf(window - minOf(180L, window / 20), cap)
        val scale = span / units[i]
        var cursor = 0.0
        val words = row.map { beat ->
            val start = line.startMs + (cursor * scale).roundToLong()
            cursor += beat.weight
            val end = line.startMs + (cursor * scale).roundToLong()
            cursor += beat.pause
            LyricWord(beat.text, start, end)
        }
        changed = true
        line.copy(simulatedWords = words)
    }
    return if (changed) copy(lines = result) else this
}
