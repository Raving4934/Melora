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

/** 一份备份共用同一分配表。来源编号、普通歌曲和归属不明的旧记录优先。 */
internal class PortableChapterIds {
    private val assigned = mutableMapOf<String, String>()
    private val occupied = mutableMapOf<String, String>()
    private val preferredChapterUids = mutableMapOf<String, String>()
    private val movablePlaylistUids = mutableMapOf<JSONObject, Set<String>>()

    fun reserve(uid: String, identity: String = uid) {
        require(occupied.putIfAbsent(uid, identity).let { it == null || it == identity } &&
            assigned.putIfAbsent(identity, uid).let { it == null || it == uid }) { CHAPTER_CONFLICT }
    }

    fun assign(uid: String, identity: String): String {
        assigned[identity]?.let { return it }
        val preferred = preferredChapterUids[identity]
        val selected = when {
            preferred != null && preferred !in occupied -> preferred
            uid !in occupied -> uid
            else -> {
                require(identity.startsWith("book:kw:")) { CHAPTER_CONFLICT }
                requireNotNull(alternateChapterUid(uid)) { CHAPTER_CONFLICT }
            }
        }
        reserve(selected, identity)
        return selected
    }

    private fun JSONArray.songs() = (0 until length()).asSequence().mapNotNull { OnlineSong.from(optJSONObject(it)) }

    private fun reserveMusic(song: OnlineSong) {
        if (!song.isBookChapter) reserve(song.uid)
    }

    fun reserveLibrary(library: JSONObject) {
        for ((rows, playlist) in library.songLists()) {
            // 收藏、最近和未绑定歌单只需顺序扫描，不为整张大列表额外留存歌曲对象。
            val metadata = playlist?.let(::playlistSyncMetadata)
            if (playlist == null || metadata == null) {
                rows.songs().forEach(::reserveMusic)
                continue
            }
            val members = rows.songs().onEach(::reserveMusic).toList()
            val movable = reservePlaylist(metadata, members, normalizeLocalChapters = true)
            if (movable.isNotEmpty()) movablePlaylistUids[playlist] = movable
        }
    }

    fun reservePlaylist(
        metadata: PlaylistSyncMetadata,
        songs: List<OnlineSong>,
        normalizeLocalChapters: Boolean = false,
    ): Set<String> {
        val members = songs.associateBy(OnlineSong::uid)
        val ambiguous = if (normalizeLocalChapters && members.size != songs.size) {
            songs.groupingBy(OnlineSong::uid).eachCount().filterValues { it > 1 }.keys
        } else emptySet()
        val sourceUids = metadata.baseline.orEmpty() + metadata.exclusions.orEmpty()
        return buildSet {
            for (id in sourceUids + metadata.localAdditions.orEmpty()) {
                val identity = members[id]?.audioUid ?: id
                // 归档需要跨歌单统一别名，手动添加且归属明确的章节可以随副本换号。
                if (normalizeLocalChapters && id !in sourceUids && id !in ambiguous &&
                    identity.startsWith("book:kw:") && alternateChapterUid(id) != null
                ) {
                    preferredChapterUids.putIfAbsent(identity, id)
                    add(id)
                } else reserve(id, identity)
            }
        }
    }

    fun project(library: JSONObject) {
        for ((rows, playlist) in library.songLists()) {
            val movable = movablePlaylistUids[playlist].orEmpty()
            if (playlist == null || movable.isEmpty()) {
                projectRows(rows)
                continue
            }
            val moves = mutableMapOf<String, String>()
            projectRows(rows) { old, new -> if (old in movable) moves[old] = new }
            val additions = playlist.getJSONArray("locallyAddedUids")
            // 使用原编号一次性替换，避免两个章节对换别名时误改同一个标记。
            for (index in 0 until additions.length()) {
                moves[additions.getString(index)]?.let { additions.put(index, it) }
            }
        }
    }

    fun projectRows(rows: JSONArray, onRenumbered: (String, String) -> Unit = { _, _ -> }) {
        rows.songs().forEach(::reserveMusic)
        for (index in 0 until rows.length()) {
            val song = OnlineSong.from(rows.optJSONObject(index)) ?: continue
            if (!song.isBookChapter) continue
            val uid = assign(song.uid, song.audioUid)
            if (uid != song.uid) {
                rows.put(index, song.withChapterUid(uid).raw)
                onRenumbered(song.uid, uid)
            }
        }
    }

    private fun JSONObject.songLists(): Sequence<Pair<JSONArray, JSONObject?>> = sequence {
        optJSONArray("favorites")?.let { yield(it to null) }
        optJSONArray("recents")?.let { yield(it to null) }
        val lists = optJSONArray("playlists") ?: return@sequence
        for (index in 0 until lists.length()) {
            val playlist = lists.getJSONObject(index)
            yield(playlist.getJSONArray("songs") to playlist)
        }
    }
}
