package com.leyu.melora.playback

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import com.leyu.melora.playback.local.LocalSong
import org.json.JSONArray

private val externalAudio = Regex("content://media/external(_primary)?/audio/media/([0-9]+)")

/** 默认下载目录和全库扫描对同一 MediaStore 音频使用不同卷名，只补这一对已知别名。 */
internal fun Set<String>.withMediaStoreAliases(): Set<String> = buildSet {
    for (uri in this@withMediaStoreAliases) {
        add(uri)
        val match = externalAudio.matchEntire(uri) ?: continue
        val volume = if (match.groups[1] == null) "external_primary" else "external"
        add("content://media/$volume/audio/media/${match.groupValues[2]}")
    }
}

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

internal fun Player.removeDeletedLocalItems(deleted: DeletedLocalFiles, trackFor: (String) -> UiTrack? = TrackRegistry::get) {
    val removedCurrent = removeQueueItems(0 until mediaItemCount) { index ->
        val item = getMediaItemAt(index)
        item.downloadedAudioUri() in deleted.uris || trackFor(item.mediaId)?.let(deleted::matches) == true
    }
    // 删除无关文件不能重试当前已失败的曲目。仅在删除当前槽位后准备后继。
    if (removedCurrent && mediaItemCount > 0 && playWhenReady && playbackState == Player.STATE_IDLE) prepare()
}

/** 单项与本地批量删除共用后继定位。只遍历目标区间，倒序合并相邻命中项。 */
internal fun Player.removeQueueItems(indices: IntRange, matches: (Int) -> Boolean = { true }): Boolean {
    val current = currentMediaItemIndex
    var removedCurrent = false
    var end = indices.last + 1
    while (end > indices.first) {
        if (!matches(end - 1)) { end--; continue }
        var start = end - 1
        while (start > indices.first && matches(start - 1)) start--
        if (current in start until end) removedCurrent = true
        removeMediaItems(start, end)
        end = start
    }
    if (mediaItemCount == 0) pause() else if (removedCurrent && repeatMode == Player.REPEAT_MODE_ONE) {
        // Media3在单曲循环中移除当前项会将幸存项置为ENDED；显式定位解除终止态，不改播放意图/循环模式。
        seekToDefaultPosition(currentMediaItemIndex)
    }
    return removedCurrent
}

internal fun savedQueueArray(value: Any?): JSONArray? = (value as? String)?.let {
    runCatching { JSONArray(it) }.getOrNull()
}

/** 只按原槽位映射断点和下一首。旧快照没有 index 时可沿用首曲进度，不能推断后来才有的插队关系。 */
internal class SavedQueueCursor(values: Map<String, *>, kept: List<Int>, afterLast: Int) {
    private val stored = values[PlaybackController.KEY_QUEUE_INDEX]
    val index = kept.replacementIndex(stored as? Int ?: 0, afterLast)
    val sameSelection = (stored ?: 0) == kept[index]
    val next = (values[PlaybackController.KEY_QUEUE_NEXT] as? Int)
        ?.takeIf { sameSelection && stored != null && it != stored }
        ?.let(kept::indexOf)?.takeIf { it >= 0 }
}

/** 服务未连接时也清理落盘窗口；当前项未删除保持原项，删除则选择之后的第一首幸存项。 */
internal fun pruneSavedLocalQueue(prefs: SharedPreferences, deleted: DeletedLocalFiles): Boolean {
    val values = prefs.all
    val array = savedQueueArray(values[PlaybackController.KEY_QUEUE]) ?: return false
    val kept = (0 until array.length()).filter { index ->
        val item = array.optJSONObject(index) ?: return@filter true
        item.optString("downloadUri") !in deleted.uris &&
            !deleted.matches(item.optString("source"), item.optString("uid"), item.optJSONObject("raw")?.optString("localUri"))
    }
    if (kept.size == array.length()) return false
    prefs.edit {
        if (kept.isEmpty()) clear() else {
            // 删除尾曲回到队首；若尾曲仍在，越界索引最多定位到尾曲，不继承其进度。
            val cursor = SavedQueueCursor(values, kept, afterLast = if (kept.last() == array.length() - 1) kept.lastIndex else 0)
            putString(PlaybackController.KEY_QUEUE, JSONArray().apply { kept.forEach { put(array.get(it)) } }.toString())
            putInt(PlaybackController.KEY_QUEUE_INDEX, cursor.index)
            if (cursor.next != null) putInt(PlaybackController.KEY_QUEUE_NEXT, cursor.next)
            else remove(PlaybackController.KEY_QUEUE_NEXT)
            if (!cursor.sameSelection) {
                remove(PlaybackController.KEY_QUEUE_POSITION)
                remove(PlaybackController.KEY_QUEUE_CHECKPOINT)
            }
        }
    }
    return true
}

private fun List<Int>.replacementIndex(selectedIndex: Int, afterLast: Int = 0): Int =
    indexOfFirst { it >= selectedIndex }.takeIf { it >= 0 } ?: afterLast

/** 未连接服务的播放意图保存为数据，删除可直接剪掉其中的条目，不能留不可检查的闭包。 */
internal data class PendingPlaybackSelection(
    val tracks: List<UiTrack>,
    val index: Int = 0,
    val queueId: String? = null,
    val insertSingle: Boolean = false,
    val startPositionMs: Long? = null,
    val collectionUids: List<String>? = null,
    val sourceMayGrow: Boolean = true,
    val container: UserLibrary.PlayContainer? = null,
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
