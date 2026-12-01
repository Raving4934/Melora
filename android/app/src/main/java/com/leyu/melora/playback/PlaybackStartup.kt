package com.leyu.melora.playback

/** 没有保存内容与快照不可读必须区分；后者不能被最近播放覆盖。 */
internal enum class QueueRestoreResult { Empty, Restored, Unavailable }

/** 自动播放属于本次连接；用户点歌、清空或退出后不能再恢复这个自动意图。主线程使用。 */
internal class PlaybackStartup {
    private var cancelled = false

    fun beginConnection(allowAutoPlay: Boolean = true) { cancelled = !allowAutoPlay }

    fun cancelAutoPlay() { cancelled = true }

    fun restore(
        autoPlay: Boolean,
        hasPendingPlayback: () -> Boolean,
        restoreQueue: (autoPlay: Boolean) -> QueueRestoreResult,
        playRecents: () -> Unit,
    ): QueueRestoreResult {
        fun mayAutoPlay() = autoPlay && !cancelled && !hasPendingPlayback()
        val result = restoreQueue(mayAutoPlay())
        // 只由真实恢复结果决定兜底；连接耗时和界面暂时显示的空队列不构成依据。
        if (result == QueueRestoreResult.Empty && mayAutoPlay()) playRecents()
        return result
    }
}
