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
    var groupStart = Long.MAX_VALUE
    for (i in lines.indices.reversed()) {
        val line = lines[i]
        if (line.isBackground || line.text.isBlank() || line.startMs < 0L) continue
        if (line.startMs < groupStart) {
            next = minOf(next, groupStart)
            groupStart = line.startMs
        }
        val boundary = minOf(line.endMs ?: Long.MAX_VALUE, next)
        if (boundary > line.startMs) spans[i] = boundary - line.startMs
    }
    val parts = lines.mapIndexed { i, line ->
        if (spans[i] >= 160L && isTimedText(i)) beats(line.text) else emptyList()
    }
    val units = DoubleArray(lines.size) { i -> parts[i].sumOf { it.weight + it.pause } }
    // 按文本权重而非平台的分词数统计语速，真实逐字只计演唱时段。
    val rates = DoubleArray(lines.size) { i ->
        val line = lines[i]
        val span = if (line.words.isEmpty()) spans[i] else {
            val start = maxOf(line.startMs, line.words.first().startMs)
            val end = minOf(line.startMs + spans[i], line.words.maxOf { it.endMs })
            end.coerceAtLeast(start) - start
        }
        if (units[i] > 0 && span in 500 until PLAIN_LRC_INTERLUDE_MIN_SPAN_MS) span / units[i] else 0.0
    }
    var changed = false
    val result = lines.mapIndexed { i, line ->
        val row = parts[i]
        val words = if (line.words.isNotEmpty() || row.isEmpty() || spans[i] < row.size * 45L) emptyList()
            else row.timedWords(line.startMs, singingSpan(i, spans[i], units[i], rates), units[i])
        if (words == line.simulatedWords) line else {
            changed = true
            line.copy(simulatedWords = words)
        }
    }
    return if (changed) copy(lines = result) else this
}

private fun PlayerLyric.singingSpan(index: Int, span: Long, units: Double, rates: DoubleArray): Long {
    // 有明确句尾时使用已受下一句与歌曲时长约束的窗口，拖音不按平均语速截短。
    fun available(window: Long) = window - minOf(180L, window / 20)
    if (lines[index].endMs != null) return available(span)
    val nearby = (maxOf(0, index - 3)..minOf(lines.lastIndex, index + 3)).filter { it != index && rates[it] > 0 }
    val sample = nearby.filter { lines[it].words.isNotEmpty() }.ifEmpty { nearby }.map { rates[it] }.sorted()
    val pace = sample.getOrNull(sample.size / 2)?.coerceIn(160.0, 650.0) ?: 380.0
    val cap = (pace * units * 1.45).roundToLong().coerceAtLeast(1_200L)
    // 靠近长间奏阈值时连续收紧，避免 9999ms 和 10000ms 的句子高亮时间突变。
    val untilInterlude = (PLAIN_LRC_INTERLUDE_MIN_SPAN_MS - span).coerceAtLeast(0L)
    return minOf(available(minOf(span, PLAIN_LRC_INTERLUDE_LEAD_MS + untilInterlude)), cap)
}

private fun List<Beat>.timedWords(startMs: Long, span: Long, units: Double): List<LyricWord> {
    val scale = span / units
    var cursor = 0.0
    fun time() = startMs + (cursor * scale).roundToLong().coerceAtMost(span)
    return map { beat ->
        val start = time()
        cursor += beat.weight
        val end = time()
        cursor += beat.pause
        LyricWord(beat.text, start, end)
    }
}
