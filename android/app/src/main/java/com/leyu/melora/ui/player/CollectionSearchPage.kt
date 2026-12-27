package com.leyu.melora.ui.player

import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage

internal data class CollectionSearchPage(val songs: List<OnlineSong>, val nextPage: Int?)

private fun String.musicAlbumId(): String? =
    trim().takeUnless { it.isEmpty() || it == "0" || it == "null" || it == "空" }

private val qqAlbumMid = Regex("[0-9A-Za-z]{14}")

internal fun UiTrack.musicAlbumId(): String? {
    if (source.isBlank() || source == "local" || raw?.optBoolean("isBookChapter") == true) return null
    if (source == "tx") return sequenceOf(raw?.optString("albumMid"), raw?.optString("albumId"))
        .filterNotNull().firstOrNull(qqAlbumMid::matches)
    return raw?.optString("albumId")?.musicAlbumId()
}

internal fun SongsCollection.albumCatalogId(): String? {
    if (preferBook || albumName == null) return null
    return when (source) {
        "wy", "kw" -> albumId?.toLongOrNull()?.takeIf { it > 0 }?.toString()
        "tx" -> albumId?.takeIf(qqAlbumMid::matches)
        else -> null
    }
}

/** 同平台专辑 ID 可以覆盖合辑中的其他歌手。缺 ID 时不能用子串把《依然范特西》归到《范特西》。 */
internal fun SongsCollection.searchMatcher(): (OnlineSong) -> Boolean {
    val album = albumName?.trim()
    val artists = artistName.orEmpty().split('、', '/', ',', '，', '&').map(String::trim).filter(String::isNotEmpty)
    return { song ->
        val id = if (albumId != null) song.albumId.musicAlbumId() else null
        if (id != null) id == albumId
        else (album == null || song.albumName.trim().equals(album, ignoreCase = true)) &&
            (artists.isEmpty() || artists.any { song.singer.contains(it, ignoreCase = true) })
    }
}

/** 每批默认最多读三页，按上游原始条数推进游标，已显示的重复行不算新的命中。 */
internal suspend fun collectMatchingSongPage(
    firstPage: Int,
    matches: (OnlineSong) -> Boolean,
    shown: List<OnlineSong> = emptyList(),
    pageBudget: Int = 3,
    fetch: suspend (Int) -> SongPage,
): CollectionSearchPage {
    val seen = shown.mapTo(HashSet(), OnlineSong::audioUid)
    for (page in firstPage until firstPage + pageBudget) {
        val result = fetch(page).copy(page = page)
        val songs = result.entries.filter { matches(it) && seen.add(it.audioUid) }
        val consumed = (page - 1) * result.pageSize + result.rawCount
        val next = (page + 1).takeIf { result.hasMore(consumed) }
        if (songs.isNotEmpty() || next == null) return CollectionSearchPage(songs, next)
    }
    return CollectionSearchPage(emptyList(), firstPage + pageBudget)
}

/** 搜索总页数不代表专辑曲数。先展示当前批，再保留一批确实有新歌的结果。 */
internal class CollectionSearch(private val collection: SongsCollection) {
    private val matches = collection.searchMatcher()
    private var pending: CollectionSearchPage? = null

    suspend fun load(
        page: Int,
        shown: List<OnlineSong>,
        onResult: (CollectionSearchPage) -> Unit,
        fetch: suspend (Int) -> SongPage,
    ): Int? {
        // 专辑首批为空时把预查预算用于找第一首，避免已经命中却仍显示空页。
        val album = collection.albumName != null
        val budget = if (album && shown.isEmpty()) 6 else 3
        val result = pending ?: collectMatchingSongPage(page, matches, shown, budget, fetch)
        pending = null
        val visible = shown + result.songs
        onResult(CollectionSearchPage(visible, result.nextPage))
        val next = result.nextPage ?: return null
        if (!album) return next
        if (result.songs.isEmpty()) return null

        val probe = collectMatchingSongPage(next, matches, visible, fetch = fetch)
        if (probe.songs.isEmpty()) return null
        pending = probe
        return next
    }
}
