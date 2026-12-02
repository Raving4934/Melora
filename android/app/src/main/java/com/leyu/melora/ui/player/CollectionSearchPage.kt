package com.leyu.melora.ui.player

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SongPage

internal data class CollectionSearchPage(val songs: List<OnlineSong>, val nextPage: Int?)

/** Unrelated search results are common. Bound each load while retaining the real next cursor. */
internal suspend fun collectMatchingSongPage(
    firstPage: Int,
    matches: (OnlineSong) -> Boolean,
    fetch: suspend (Int) -> SongPage,
): CollectionSearchPage {
    for (page in firstPage until firstPage + 3) {
        val result = fetch(page).copy(page = page)
        val songs = result.entries.filter(matches)
        val consumed = (page - 1) * result.pageSize + result.rawCount
        val next = (page + 1).takeIf { result.hasMore(consumed) }
        if (songs.isNotEmpty() || next == null) return CollectionSearchPage(songs, next)
    }
    return CollectionSearchPage(emptyList(), firstPage + 3)
}
