package com.leyu.melora.playback.sdk

import android.content.Context
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal const val PLAYLIST_SEARCH_PAGE_SIZE = 20

/** 在线目录仓库：把 MusicSdkEngine 的 JSON 结果转为强类型模型。 */
object OnlineRepository {
    suspend fun search(
        context: Context,
        source: String,
        text: String,
        page: Int = 1,
        limit: Int = 30,
        background: Boolean = false,
        timeoutMs: Long = 25_000,
    ): SongPage {
        val data = MusicSdkEngine.call(
            context = context,
            action = "search",
            source = source,
            params = JSONObject().put("text", text).put("page", page).put("limit", limit),
            timeoutMs = timeoutMs,
            background = background,
        )
        return songPage(data)
    }

    suspend fun collectionSongs(context: Context, source: String, id: String, isAlbum: Boolean, page: Int): SongPage {
        val params = JSONObject().put("kind", if (isAlbum) "album" else "artist")
            .put("id", id).put("page", page).put("limit", 30)
        return songPage(MusicSdkEngine.call(context, "collectionSongs", source, params))
    }

    suspend fun songlistSearch(
        context: Context,
        source: String,
        text: String,
        page: Int = 1,
        background: Boolean = false,
    ): PlaylistPage {
        val data = MusicSdkEngine.call(context, "songlistSearch", source, JSONObject()
            .put("text", text).put("page", page).put("limit", PLAYLIST_SEARCH_PAGE_SIZE), background = background)
        return playlistPage(data)
    }

    suspend fun hotSearch(context: Context, source: String, background: Boolean = false): List<String> {
        val data = MusicSdkEngine.call(context, "hotSearch", source, background = background)
        return data.optJSONArray("list")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { word -> word.isNotBlank() } }
        }.orEmpty()
    }

    suspend fun tipSearch(context: Context, source: String, text: String): List<String> {
        val data = MusicSdkEngine.call(context, "tipSearch", source, JSONObject().put("text", text))
        return data.optJSONArray("list")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { word -> word.isNotBlank() } }
        }.orEmpty()
    }

    suspend fun boards(context: Context, source: String, background: Boolean = false): List<BoardItem> {
        val data = MusicSdkEngine.call(context, "boards", source, background = background)
        return data.optJSONArray("list")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { item ->
                    BoardItem(
                        id = item.optString("id"),
                        name = item.optString("name"),
                        bangid = item.optString("bangid"),
                        img = item.optString("img").takeIf { it.isNotBlank() && it != "null" },
                    )
                }?.takeIf { it.name.isNotBlank() }
            }
        }.orEmpty()
    }

    suspend fun boardSongs(
        context: Context,
        source: String,
        bangId: String,
        page: Int = 1,
        background: Boolean = false,
        limit: Int? = null,
    ): SongPage {
        val params = JSONObject()
            .put("bangId", bangId)
            .put("page", page)
        limit?.let { params.put("limit", it) }
        val data = MusicSdkEngine.call(context, "boardSongs", source, params, background = background)
        return songPage(data)
    }

    suspend fun boardBooks(context: Context, source: String, bangId: String, page: Int = 1, limit: Int? = null): PlaylistPage {
        val params = JSONObject().put("bangId", bangId).put("page", page)
        limit?.let { params.put("limit", it) }
        return playlistPage(MusicSdkEngine.call(context, "boardBooks", source, params))
    }

    suspend fun bookChapters(context: Context, source: String, albumId: String, page: Int): KwBookApi.BookChapters {
        if (source == "kw") return KwBookApi.album(albumId, page)
        require(source == "tx") { "此平台暂不支持听书目录" }
        val params = JSONObject().put("id", albumId).put("page", page).put("limit", BOOK_CATALOG_PAGE_SIZE)
        val data = MusicSdkEngine.call(context, "bookChapters", source, params)
        val rows = data.getJSONArray("list")
        val items = List(rows.length()) { index -> OnlineSong(rows.getJSONObject(index)) }
        val first = items.firstOrNull()
        return KwBookApi.BookChapters(
            items, data.getBoolean("hasMore"),
            KwBookApi.BookMetadata(total = data.getInt("total"), author = first?.singer.orEmpty(), artwork = first?.img),
            data.getInt("page"),
        )
    }

    suspend fun playlistTags(context: Context, source: String, background: Boolean = false): TagInfo {
        val data = MusicSdkEngine.call(context, "playlistTags", source, background = background)
        val hot = data.optJSONArray("hotTag")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { Tag(it.optString("id"), it.optString("name")) }
            }
        }.orEmpty()
        val groups = data.optJSONArray("tags")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val group = array.optJSONObject(index) ?: return@mapNotNull null
                val items = group.optJSONArray("list")?.let { list ->
                    (0 until list.length()).mapNotNull { itemIndex ->
                        list.optJSONObject(itemIndex)?.let { Tag(it.optString("id"), it.optString("name")) }
                    }
                }.orEmpty()
                TagGroup(group.optString("name"), items)
            }
        }.orEmpty()
        return TagInfo(hot, groups)
    }

    suspend fun playlists(
        context: Context,
        source: String,
        sortId: String,
        tagId: String,
        page: Int = 1,
        background: Boolean = false,
    ): PlaylistPage {
        val data = MusicSdkEngine.call(context, "playlists", source, JSONObject()
            .put("sortId", sortId).put("tagId", tagId).put("page", page), background = background)
        return playlistPage(data)
    }

    suspend fun playlistSongs(context: Context, source: String, id: String, page: Int = 1, background: Boolean = false): SongPage {
        val data = MusicSdkEngine.call(context, "playlistSongs", source, JSONObject()
            .put("id", id).put("page", page), background = background)
        return songPage(data)
    }

    internal fun playlistEntryPageKey(playlist: OnlinePlaylist): String =
        "playlistSongs.${playlist.source}.${playlist.id}"

    internal class NoPlayablePlaylist(val snapshot: SongPage) : IllegalStateException("暂无可播放内容")

    /** 卡片播放和详情共用首个有歌曲的页。空目录不写入首屏缓存，恢复后可以立即重试。 */
    internal suspend fun playlistEntryPage(context: Context, playlist: OnlinePlaylist): SongPage =
        playlistSongs(context, playlist.source, playlist.id, 1).forRequestedPage(1).loadUntilPlayable { page ->
            playlistSongs(context, playlist.source, playlist.id, page)
        }.also { if (it.list.isEmpty()) throw NoPlayablePlaylist(it) }

    suspend fun lyric(context: Context, source: String, song: OnlineSong, background: Boolean = false): OnlineLyric {
        val data = MusicSdkEngine.call(context, "lyric", source, JSONObject().put("song", song.raw), background = background)
        return OnlineLyric.from(data, source, song)
    }

    suspend fun pic(
        context: Context,
        source: String,
        song: OnlineSong,
        timeoutMs: Long = 12_000,
        background: Boolean = false,
    ): String? = try {
        val data = MusicSdkEngine.call(
            context,
            "pic",
            source,
            JSONObject().put("song", song.raw),
            timeoutMs,
            background,
        )
        data.optString("url").takeIf { it.isNotBlank() && it != "null" }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    private fun songPage(data: JSONObject): SongPage {
        val list = data.optJSONArray("list")?.let { array ->
            (0 until array.length())
                .mapNotNull { index -> OnlineSong.from(array.optJSONObject(index)) }
                .musicOnly()
        }.orEmpty()
        val memberIds = data.optJSONArray("memberIds")
        val source = data.optString("source").takeIf { it.isNotBlank() && it != "null" }
        val memberUids = when {
            !data.has("memberIds") -> null
            memberIds == null -> listOf(null)
            else -> List(memberIds.length()) { index ->
                (memberIds.opt(index) as? String)
                    ?.takeIf { it.isNotBlank() && it != "null" && source != null }
                    ?.let { "${source}_$it" }
            }
        }
        return SongPage(
            entries = list,
            total = data.optInt("total"),
            page = data.optInt("page", 1),
            allPage = data.optInt("allPage"),
            playlistName = data.optString("playlistName").takeIf { it.isNotBlank() && it != "null" },
            playlistCover = data.optString("playlistCover").takeIf { it.isNotBlank() && it != "null" },
            pageSize = data.optInt("limit", 30),
            rawCount = data.optInt("rawCount", data.optJSONArray("list")?.length() ?: 0),
            memberUids = memberUids,
        )
    }

    private fun playlistPage(data: JSONObject): PlaylistPage {
        val raw = data.optJSONArray("list")
        val list = raw?.let { array ->
            (0 until array.length()).mapNotNull { index -> OnlinePlaylist.from(array.optJSONObject(index)) }
        }.orEmpty()
        return PlaylistPage(list, data.optInt("total"), data.optInt("page", 1),
            pageSize = data.optInt("limit"), rawCount = data.optInt("rawCount", raw?.length() ?: 0),
            hasMore = data.opt("hasMore") as? Boolean)
    }
}
