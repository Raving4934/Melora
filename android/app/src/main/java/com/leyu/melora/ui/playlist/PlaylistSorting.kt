package com.leyu.melora.ui.playlist

internal enum class PlaylistSort(val id: String, val label: String, val cacheTtlMs: Long) {
    Hot("hot", "最热", 3 * 60 * 60 * 1_000L),
    New("new", "最新", 30 * 60 * 1_000L),
    Recommended("recommend", "推荐", 3 * 60 * 60 * 1_000L),
}

internal data class PlaylistSorting(
    val options: List<PlaylistSort>,
    val selected: PlaylistSort,
)

/** 顶栏与请求共用已验证的排序能力；不支持时保留用户偏好，仅使用当前列表的默认顺序。 */
internal fun playlistSorting(source: String, tagId: String, preference: Int): PlaylistSorting {
    val options = when {
        source == "kg" || source == "kw" && tagId.isEmpty() -> listOf(PlaylistSort.Hot, PlaylistSort.New)
        source == "mg" -> listOf(PlaylistSort.Recommended)
        else -> listOf(PlaylistSort.Hot)
    }
    return PlaylistSorting(options, options.getOrElse(preference) { options.first() })
}
