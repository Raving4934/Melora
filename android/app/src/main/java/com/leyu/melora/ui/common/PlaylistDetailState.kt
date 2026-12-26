package com.leyu.melora.ui.common

import androidx.compose.runtime.saveable.Saver
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import org.json.JSONObject

private val OnlinePlaylist.headerKey get() = "playlistHeader.$source.$isBookAlbum.$id"
private val OnlinePlaylist.headerDescription get() =
    (raw.opt("description") as? String)?.takeIf { it.isNotBlank() && it != "null" }

private fun OnlinePlaylist.matchesDetailIdentity(target: OnlinePlaylist): Boolean =
    source == target.source && id == target.id && isBookAlbum == target.isBookAlbum

private fun OnlinePlaylist.fillMissingHeader(cached: OnlinePlaylist): OnlinePlaylist {
    val missingImage = cached.img.takeIf { img == null }
    val missingDescription = cached.headerDescription.takeIf { headerDescription == null }
    if (missingImage == null && missingDescription == null) return this
    return OnlinePlaylist(JSONObject(raw.toString()).apply {
        missingImage?.let { put("img", it) }
        missingDescription?.let { put("description", it) }
    })
}

/** 保存详情的身份和短标题。完整头部优先从原页面的数据恢复，曲目仍由详情页加载。 */
internal fun playlistDetailSaver(
    findPlaylist: (OnlinePlaylist) -> OnlinePlaylist?,
): Saver<OnlinePlaylist?, String> = Saver(
    save = { selected ->
        selected?.let {
            val identity = it.savePlaylistDetail()
            val payload = identity.toString()
            // 旋转后搜索、歌单列表可能只恢复第一页。只在进程缓存里保留选中项的头图和简介。
            if (it.img != null || it.headerDescription != null) {
                val header = identity.put("img", it.img).put("description", it.headerDescription)
                OnlineCache.put(it.headerKey, OnlinePlaylist(header))
            }
            payload
        }
    },
    restore = { saved ->
        runCatching {
            restorePlaylistDetail(JSONObject(saved))?.let { route ->
                val current = findPlaylist(route)?.takeIf { it.matchesDetailIdentity(route) }
                val cached = OnlineCache.get<OnlinePlaylist>(route.headerKey, OnlineCache.CATALOG_TTL_MS)
                    ?.takeIf { it.matchesDetailIdentity(route) }
                when {
                    current == null -> cached ?: route
                    cached == null -> current
                    else -> current.fillMissingHeader(cached)
                }
            }
        }.getOrNull()
    },
)

internal fun OnlinePlaylist.savePlaylistDetail(): JSONObject =
    JSONObject()
        .put("source", source)
        .put("id", id)
        .put("name", name.take(256))
        .put("kind", if (isBookAlbum) "book" else "playlist")
        .put("author", author.take(128))
        .put("total", total)
        .put("play_num", playNum)
        .put("play_count", playCount.take(32))

internal fun restorePlaylistDetail(saved: JSONObject): OnlinePlaylist? {
    val kind = saved.optString("kind")
    if (kind != "book" && kind != "playlist") return null
    return OnlinePlaylist.from(saved)?.takeIf {
        it.source.isNotBlank() && (kind == "book") == it.isBookAlbum
    }
}

internal fun Iterable<OnlinePlaylist>.findPlaylistDetail(target: OnlinePlaylist): OnlinePlaylist? =
    firstOrNull { it.matchesDetailIdentity(target) }?.fillMissingHeader(target)
