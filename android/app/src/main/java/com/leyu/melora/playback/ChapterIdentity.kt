package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.kuwoChapterNumber
import org.json.JSONArray
import org.json.JSONObject

/** 旧 Android 和 Web 备份仅支持这两种酷我 RID。只在输出副本中改写，不碰播放器原始对象。 */
internal fun alternateChapterUid(uid: String): String? {
    if (!uid.startsWith("kw_")) return null
    val mid = uid.substring(3)
    val number = kuwoChapterNumber(mid) ?: return null
    return if (mid == number) "kw_MUSIC_$number" else "kw_$number"
}

internal fun OnlineSong.withChapterUid(target: String): OnlineSong {
    if (uid == target) return this
    require(isBookChapter && alternateChapterUid(uid) == target) { CHAPTER_CONFLICT }
    return OnlineSong(JSONObject(raw.toString()).put("songmid", target.removePrefix("kw_")))
}

internal const val CHAPTER_CONFLICT = "同号曲目无法无损合并，请保留原资料并检查同号歌曲和听书章节"

/** 一份备份共用同一分配表。已绑定的歌单编号、普通歌曲、没有章节信息的旧记录优先。 */
internal class PortableChapterIds {
    private val assigned = mutableMapOf<String, String>()
    private val occupied = mutableMapOf<String, String>()

    fun reserve(uid: String, identity: String = uid) {
        require(occupied.putIfAbsent(uid, identity).let { it == null || it == identity } &&
            assigned.putIfAbsent(identity, uid).let { it == null || it == uid }) { CHAPTER_CONFLICT }
    }

    fun assign(uid: String, identity: String): String {
        assigned[identity]?.let { return it }
        val selected = if (uid !in occupied) uid else {
            require(identity.startsWith("book:kw:")) { CHAPTER_CONFLICT }
            requireNotNull(alternateChapterUid(uid)) { CHAPTER_CONFLICT }
        }
        reserve(selected, identity)
        return selected
    }

    private fun JSONArray.songs() = (0 until length()).asSequence().mapNotNull { OnlineSong.from(optJSONObject(it)) }

    fun reserveLibrary(library: JSONObject) {
        val lists = library.optJSONArray("playlists") ?: JSONArray()
        for (index in 0 until lists.length()) {
            val list = lists.getJSONObject(index)
            val metadata = playlistSyncMetadata(list) ?: continue
            reservePlaylist(metadata, list.getJSONArray("songs").songs().toList())
        }
        for (rows in library.songLists()) {
            for (song in rows.songs()) if (!song.isBookChapter) reserve(song.uid)
        }
    }

    fun reservePlaylist(metadata: PlaylistSyncMetadata, songs: List<OnlineSong>) {
        val members = songs.associateBy(OnlineSong::uid)
        for (id in metadata.baseline.orEmpty() + metadata.exclusions.orEmpty() + metadata.localAdditions.orEmpty()) {
            reserve(id, members[id]?.audioUid ?: id)
        }
    }

    fun project(library: JSONObject) = library.songLists().forEach(::projectRows)

    fun projectRows(rows: JSONArray) {
        for (song in rows.songs()) if (!song.isBookChapter) reserve(song.uid)
        for (index in 0 until rows.length()) {
            val song = OnlineSong.from(rows.optJSONObject(index)) ?: continue
            if (!song.isBookChapter) continue
            val uid = assign(song.uid, song.audioUid)
            if (uid != song.uid) rows.put(index, song.withChapterUid(uid).raw)
        }
    }

    private fun JSONObject.songLists(): Sequence<JSONArray> = sequence {
        optJSONArray("favorites")?.let { yield(it) }
        optJSONArray("recents")?.let { yield(it) }
        val lists = optJSONArray("playlists") ?: return@sequence
        for (index in 0 until lists.length()) yield(lists.getJSONObject(index).getJSONArray("songs"))
    }
}
