package com.leyu.melora.playback

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import com.leyu.melora.playback.local.LocalSong
import org.json.JSONArray

/** 按文件身份清理纯本地条目，绝不按歌名删除在线歌曲或另一份音质文件。 */
internal data class DeletedLocalFiles(val ids: Set<String>, val uris: Set<String>) {
    fun matches(source: String, uid: String, localUri: String?): Boolean = when {
        source == LocalSong.SOURCE -> uid.removePrefix("${LocalSong.SOURCE}_") in ids || localUri in uris
        source.isBlank() -> uid in uris
        else -> false
    }

    fun matches(track: UiTrack): Boolean =
        track.downloadUri in uris || matches(track.source, track.uid, track.raw?.optString("localUri"))
}

internal fun Player.removeDeletedLocalItems(deleted: DeletedLocalFiles, trackFor: (String) -> UiTrack? = TrackRegistry::get) =
    removeQueueItems(0 until mediaItemCount) { index ->
        val item = getMediaItemAt(index)
        item.downloadedAudioUri() in deleted.uris || trackFor(item.mediaId)?.let(deleted::matches) == true
    }

/** 单项与本地批量删除共用后继定位。只遍历目标区间，倒序合并相邻命中项。 */
internal fun Player.removeQueueItems(indices: IntRange, matches: (Int) -> Boolean = { true }) {
    val current = currentMediaItemIndex
    val restartSingle = repeatMode == Player.REPEAT_MODE_ONE && current in indices && matches(current)
    var end = indices.last + 1
    while (end > indices.first) {
        if (!matches(end - 1)) { end--; continue }
        var start = end - 1
        while (start > indices.first && matches(start - 1)) start--
        removeMediaItems(start, end)
        end = start
    }
    if (mediaItemCount == 0) pause() else if (restartSingle) {
        // Media3在单曲循环中移除当前项会将幸存项置为ENDED；显式定位解除终止态，不改播放意图/循环模式。
        seekToDefaultPosition(currentMediaItemIndex)
    }
}

/** 服务未连接时也清理落盘窗口；当前项未删除保持原项，删除则选择之后的第一首幸存项。 */
internal fun pruneSavedLocalQueue(prefs: SharedPreferences, deleted: DeletedLocalFiles): Boolean {
    val values = prefs.all
    val json = values["queue"] as? String ?: return false
    val array = runCatching { JSONArray(json) }.getOrNull() ?: return false
    val storedIndex = values["index"]
    val oldIndex = (storedIndex as? Int ?: 0).coerceIn(0, (array.length() - 1).coerceAtLeast(0))
    val kept = (0 until array.length()).filter { index ->
        val item = array.optJSONObject(index) ?: return@filter true
        item.optString("downloadUri") !in deleted.uris &&
            !deleted.matches(item.optString("source"), item.optString("uid"), item.optJSONObject("raw")?.optString("localUri"))
    }
    if (kept.size == array.length()) return false
    val newIndex = kept.replacementIndex(oldIndex)
    prefs.edit {
        if (kept.isEmpty()) clear() else {
            putString("queue", JSONArray().apply { kept.forEach { put(array.get(it)) } }.toString())
            putInt("index", newIndex)
            val sameSelection = kept[newIndex] == oldIndex && (storedIndex == null || storedIndex is Int)
            val next = remapNextTrack(values[PlaybackController.KEY_QUEUE_NEXT], newIndex.takeIf { sameSelection }, kept::indexOf)
            if (next != null) putInt(PlaybackController.KEY_QUEUE_NEXT, next)
            else remove(PlaybackController.KEY_QUEUE_NEXT)
            if (!sameSelection) {
                remove(PlaybackController.KEY_QUEUE_POSITION)
                remove(PlaybackController.KEY_QUEUE_CHECKPOINT)
            }
        }
    }
    return true
}

private fun List<Int>.replacementIndex(selectedIndex: Int): Int =
    indexOfFirst { it >= selectedIndex }.coerceAtLeast(0)

/** 未连接服务的播放意图保存为数据，删除可直接剪掉其中的条目，不能留不可检查的闭包。 */
internal data class PendingPlaybackSelection(
    val tracks: List<UiTrack>,
    val index: Int = 0,
    val queueId: String? = null,
    val insertSingle: Boolean = false,
    val startPositionMs: Long? = null,
    val collectionUids: List<String>? = null,
    val sourceMayGrow: Boolean = true,
) {
    fun without(deleted: DeletedLocalFiles): PendingPlaybackSelection {
        val kept = tracks.indices.filterNot { deleted.matches(tracks[it]) }
        if (kept.size == tracks.size) return this
        val replacement = kept.replacementIndex(index)
        return copy(
            tracks = kept.map(tracks::get),
            index = replacement,
            startPositionMs = startPositionMs.takeIf { kept.getOrNull(replacement) == index },
            collectionUids = collectionUids?.let { kept.map(it::get) },
        )
    }
}
