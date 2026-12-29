package com.leyu.melora.ui.player

import androidx.compose.runtime.saveable.Saver
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.ui.common.restoreBookAlbumDetail
import org.json.JSONObject

/** 只保存路由参数。详情里的列表仍由各自的数据源加载。 */
internal fun playerDetailSaver(trackUid: String, collapsed: Boolean): Saver<FullPlayerDetailTarget?, String> =
    Saver(
        save = { target ->
            if (collapsed || target == null) null else JSONObject().apply {
                put("track", trackUid)
                when (target) {
                    is FullPlayerDetailTarget.Collection -> put("collection", target.value.toSavedDetail())
                    is FullPlayerDetailTarget.Playlist -> put("book", target.value.raw)
                }
            }.toString()
        },
        restore = { state ->
            if (collapsed) null else runCatching {
                val saved = JSONObject(state)
                if (saved.optString("track") != trackUid) return@runCatching null
                // 旧快照可能含多级页面，只恢复播放器直接打开的详情。
                (saved.optJSONArray("pages")?.optJSONObject(0) ?: saved).toDetailTarget()
            }.getOrNull()
        },
    )

private fun JSONObject.toDetailTarget(): FullPlayerDetailTarget? {
    optJSONObject("book")?.let { page ->
        return restoreBookAlbumDetail(page)?.let { FullPlayerDetailTarget.Playlist(it) }
    }
    return optJSONObject("collection")?.toSongsCollection()?.let { FullPlayerDetailTarget.Collection(it) }
}

private fun SongsCollection.toSavedDetail() = JSONObject()
    .put("title", title)
    .put("subtitle", subtitle)
    .put("keyword", keyword)
    .put("source", source)
    .put("albumName", albumName)
    .put("artistName", artistName)
    .put("bookAlbumId", bookAlbumId)
    .put("preferBook", preferBook)
    .put("artwork", artwork)
    .put("description", description)
    .put("playCountLabel", playCountLabel)
    .put("albumId", albumId)

private fun JSONObject.toSongsCollection(): SongsCollection? {
    fun optional(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }
    val title = optional("title") ?: return null
    val keyword = optional("keyword") ?: return null
    val source = optional("source") ?: return null
    val bookAlbumId = optional("bookAlbumId")
    if (bookAlbumId != null && bookAlbumRef(source, bookAlbumId) == null) return null
    return SongsCollection(
        title = title,
        subtitle = optString("subtitle"),
        keyword = keyword,
        source = source,
        albumName = optional("albumName"),
        artistName = optional("artistName"),
        bookAlbumId = bookAlbumId,
        preferBook = optBoolean("preferBook"),
        artwork = optional("artwork"),
        description = optString("description"),
        playCountLabel = optString("playCountLabel"),
        albumId = optional("albumId"),
    )
}
