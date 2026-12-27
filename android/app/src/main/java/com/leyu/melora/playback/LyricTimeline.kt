package com.leyu.melora.playback

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal val PlayerUiState.lyricClockRunning: Boolean
    get() = positionAdvancing && !buffering && !resolving && positionSampleSpeed.isFinite() && positionSampleSpeed > 0f

private fun PlayerUiState.projectedPositionAt(nowMs: Long): Long =
    positionMs + ((nowMs - positionSampleRealtimeMs).coerceAtLeast(0L) * positionSampleSpeed).toLong()

/** 只在采样间插值；校正落后时短暂停住直到真实时间线追上，不累积永久超前量。 */
internal fun lyricPositionAt(state: PlayerUiState, nowMs: Long): Long {
    val position = if (state.lyricClockRunning) maxOf(state.projectedPositionAt(nowMs), state.lyricPositionFloorMs)
        else state.positionMs
    return position.coerceIn(0L, state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
}

/** 显示下界可能暂时领先；按采样位置等待真实时钟到达句界。 */
internal fun PlayerUiState.lyricDelayUntil(boundaryMs: Long, nowMs: Long): Long =
    lyricBoundaryDelayMs(boundaryMs, projectedPositionAt(nowMs), positionSampleSpeed)

internal fun lyricBoundaryDelayMs(boundaryMs: Long, positionMs: Long, speed: Float): Long =
    kotlin.math.ceil((boundaryMs - positionMs) / speed.toDouble()).toLong().coerceAtLeast(1L)

/** 发布事件和周期采样共用同一校时规则；Seek/切歌等真正不连续事件必须立即重锚。 */
internal fun PlayerUiState.samplePosition(
    positionMs: Long,
    nowMs: Long,
    advancing: Boolean,
    durationMs: Long = this.durationMs,
    reset: Boolean = false,
    sampledSpeed: Float = positionSampleSpeed,
): PlayerUiState = copy(
    positionMs = positionMs,
    positionSampleRealtimeMs = nowMs,
    positionSampleSpeed = sampledSpeed,
    positionAdvancing = advancing,
    durationMs = durationMs,
    lyricPositionFloorMs = if (!reset && advancing && lyricClockRunning) {
        lyricPositionAt(this, nowMs)
    } else positionMs,
)

/** 换句和底栏滚动只跟随主唱。和声、同时间戳的译文不能提前截断当前句。 */
internal fun nextLeadStart(lines: List<LyricLine>, index: Int): Long? {
    for (i in index + 1..lines.lastIndex) {
        if (!lines[i].isBackground && lines[i].text.isNotBlank() && lines[i].startMs > lines[index].startMs) return lines[i].startMs
    }
    return null
}

internal fun LyricLine.readingEndMs(nextStart: Long?, durationMs: Long = 0): Long {
    val boundary = minOf(nextStart ?: Long.MAX_VALUE, durationMs.takeIf { it > startMs } ?: Long.MAX_VALUE)
    val timedEnd = simulatedWords.lastOrNull()?.endMs
        ?: endMs?.takeIf { it > startMs } ?: words.lastOrNull()?.endMs?.takeIf { it > startMs }
    if (timedEnd != null) return minOf(timedEnd, boundary)
    // 普通 LRC 的长间奏和末句没有演唱结束时间，沿用间奏判断的阅读窗口。
    return if (boundary - startMs >= PLAIN_LRC_INTERLUDE_MIN_SPAN_MS) startMs + PLAIN_LRC_INTERLUDE_LEAD_MS
        else boundary
}

/** 只推迟同一次自动加载的二次补词。暂停、拖出当前句或取消订阅立即结束等待。 */
internal suspend fun StateFlow<PlayerUiState>.awaitLyricHandoff(
    old: PlayerLyric, incoming: PlayerLyric, clock: () -> Long,
) {
    var sample = value
    val index = lyricIndexAt(old.lines, lyricPositionAt(sample, clock()))
    val line = old.lines.getOrNull(index) ?: return
    val next = incoming.lines.getOrNull(index) ?: return
    if (line.startMs != next.startMs || line.text != next.text || line.words.isNotEmpty() && line == next) return
    val nextStart = nextLeadStart(old.lines, index)
    while (sample.lyricClockRunning && sample.current?.audioUid == old.uid) {
        val now = clock()
        val boundary = line.readingEndMs(nextStart, sample.durationMs)
        if (lyricPositionAt(sample, now) !in line.startMs until boundary) return
        sample = withTimeoutOrNull(sample.lyricDelayUntil(boundary, now)) { first { it !== sample } } ?: return
    }
}

internal fun lyricIndexAt(lines: List<LyricLine>, positionMs: Long, includeBackground: Boolean = false): Int {
    var low = 0
    var high = lines.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (lines[middle].startMs <= positionMs) low = middle + 1 else high = middle
    }
    var index = low - 1
    if (!includeBackground) while (index >= 0 && lines[index].isBackground) index--
    return index
}

internal data class LyricFrame(val focusIndex: Int = -1, val activeIndices: Set<Int> = emptySet())

/** 预建事件表，正常播放仅越过边界时更新；支持重叠/背景行，倒退或 Seek 时二分重建。 */
internal class LyricTimeline(val lines: List<LyricLine>) {
    private data class Event(val time: Long, val index: Int, val start: Boolean)
    private val ends = LongArray(lines.size).also { ends ->
        var nextStart = Long.MAX_VALUE
        for (index in lines.indices.reversed()) {
            if (index < lines.lastIndex && lines[index + 1].startMs > lines[index].startMs) nextStart = lines[index + 1].startMs
            ends[index] = lines[index].endMs ?: nextStart
        }
    }
    private val prefixEnd = LongArray(lines.size).also { prefix ->
        for (index in lines.indices) prefix[index] = maxOf(ends[index], prefix.getOrElse(index - 1) { Long.MIN_VALUE })
    }
    private val events = lines.indices.flatMap { index ->
        if (ends[index] <= lines[index].startMs) listOf(Event(lines[index].startMs, index, true))
        else listOf(Event(lines[index].startMs, index, true), Event(ends[index], index, false))
    }.sortedWith(compareBy<Event> { it.time }.thenBy { it.start })
    private val active = linkedSetOf<Int>()
    private var cursor = 0
    private var lastTime = Long.MIN_VALUE
    private var frame = LyricFrame()

    fun at(timeMs: Long): LyricFrame {
        if (timeMs < lastTime || lastTime == Long.MIN_VALUE || timeMs - lastTime > 1_000) {
            active.clear()
            val last = lyricIndexAt(lines, timeMs, includeBackground = true)
            var index = last
            val matches = mutableListOf<Int>()
            while (index >= 0 && prefixEnd[index] > timeMs) {
                if (timeMs < ends[index]) matches.add(index)
                index--
            }
            matches.asReversed().forEach(active::add)
            cursor = eventIndexAfter(timeMs)
            frame = snapshot(timeMs)
        } else if (cursor < events.size && events[cursor].time <= timeMs) {
            while (cursor < events.size && events[cursor].time <= timeMs) {
                val event = events[cursor++]
                if (event.start && timeMs < ends[event.index]) active.add(event.index) else active.remove(event.index)
            }
            frame = snapshot(timeMs)
        }
        lastTime = timeMs
        return frame
    }

    fun foregroundLineAt(timeMs: Long): LyricLine? =
        at(timeMs).activeIndices.asSequence().filterNot { lines[it].isBackground }.maxOrNull()?.let(lines::get)

    fun nextBoundaryAfter(timeMs: Long): Long? =
        events.getOrNull(eventIndexAfter(timeMs))?.time?.takeUnless { it == Long.MAX_VALUE }

    private fun eventIndexAfter(timeMs: Long): Int {
        var low = 0
        var high = events.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (events[middle].time <= timeMs) low = middle + 1 else high = middle
        }
        return low
    }

    private fun snapshot(timeMs: Long): LyricFrame {
        val focus = lyricIndexAt(lines, timeMs)
        return LyricFrame(focus, active.toSet())
    }
}

internal fun lyricWordProgress(word: LyricWord, positionMs: Long): Float =
    if (word.endMs <= word.startMs) { if (positionMs >= word.startMs) 1f else 0f }
    else ((positionMs - word.startMs).toDouble() / (word.endMs - word.startMs)).toFloat().coerceIn(0f, 1f)
