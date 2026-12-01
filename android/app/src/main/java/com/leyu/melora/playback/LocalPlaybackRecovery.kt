package com.leyu.melora.playback

import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.local.LocalSong
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 清除失效的本地匹配后才允许重试；失败或用户已接管播放时停止本次恢复。 */
internal suspend fun discardFailedLocalMatch(
    local: LocalSong,
    isCurrent: () -> Boolean,
    onPersistenceFailure: (IOException) -> Unit,
): Boolean {
    val failure = withContext(Dispatchers.IO) {
        try {
            LocalMediaStore.discardIndexEntry(local)
            null
        } catch (error: IOException) {
            error
        }
    }
    // IO 期间允许切歌、暂停或重新选择同一首；迟到结果不能操作之后的播放代次。
    if (!isCurrent()) return false
    if (failure != null) {
        onPersistenceFailure(failure)
        return false
    }
    return true
}
