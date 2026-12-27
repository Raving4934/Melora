package com.leyu.melora.ui.search

import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.chromeContentPadding

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.AccentRed
import com.leyu.melora.ui.common.BrandBlue
import com.leyu.melora.ui.common.CardWhite
import com.leyu.melora.ui.common.DividerSoft
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.OnlineSongRow
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.SkeletonCrossfade
import com.leyu.melora.ui.common.SkeletonSongRow
import com.leyu.melora.ui.common.TextMain
import com.leyu.melora.ui.common.TextSub
import com.leyu.melora.ui.common.horizontalEdgeFade
import com.leyu.melora.ui.common.lineIcon
import com.leyu.melora.ui.common.responsiveGridColumns
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.theme.MeloraAppearance

private val RecommendationIcon = lineIcon(
    "Recommendation",
    "M10 3 Q10 11 2 12 Q10 13 10 21 Q11 13 18 12 Q11 11 10 3Z M19 2V8 M16 5H22",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchIdleContent(
    listState: LazyListState,
    category: SearchCategory,
    selectedPlatform: PlatformSource,
    searchHistory: List<String>,
    hotWords: List<String>,
    panel: Boolean = false,
    split: Boolean = false,
    hotLoading: Boolean,
    hotPlaylists: List<OnlinePlaylist>,
    hotPlaylistsLoading: Boolean,
    recommendSongs: List<OnlineSong>,
    recommendLoading: Boolean,
    recommendedCollections: List<OnlinePlaylist>,
    favoriteUids: Set<String>,
    onSubmit: (String) -> Unit,
    onOpenPlaylist: (OnlinePlaylist) -> Unit,
    onMoreSong: (OnlineSong) -> Unit,
    onPlaySong: (OnlineSong) -> Unit,
) {
    val hasHistory = searchHistory.isNotEmpty()
    val hasTrending = if (category == SearchCategory.Playlist) {
        hotPlaylists.isNotEmpty() || hotPlaylistsLoading
    } else hotWords.isNotEmpty() || hotLoading
    val hasRecommendations = if (category == SearchCategory.Song) {
        recommendSongs.isNotEmpty() || recommendLoading
    } else recommendedCollections.isNotEmpty()

    val history: @Composable () -> Unit = { SearchHistory(searchHistory, panel, onSubmit) }
    val trending: @Composable () -> Unit = {
        Column {
            SearchSectionHeader(
                title = when (category) {
                    SearchCategory.Song -> if (selectedPlatform == PlatformSource.All) {
                        "多平台实时热搜"
                    } else {
                        "${sourceAliasDisplay(selectedPlatform.id, selectedPlatform.label)}实时热搜"
                    }
                    SearchCategory.Playlist -> "热门歌单探索"
                    SearchCategory.Audiobook -> "听书分类导航"
                },
                icon = if (category == SearchCategory.Audiobook) MeloraIcons.Search else MeloraIcons.Hot,
                iconTint = if (category == SearchCategory.Audiobook) TextSub else AccentRed,
            )
            if (category == SearchCategory.Playlist) {
                PlaylistStripRow(hotPlaylists, onOpenPlaylist)
            } else {
                HotSearchGrid(hotWords, hotLoading, panel, expanded = panel && !split, onSubmit = onSubmit)
            }
        }
    }
    val recommendations: @Composable () -> Unit = {
        Column {
            when (category) {
                SearchCategory.Song -> {
                    GuessYouLikeHeader(trailing = recommendSongs.takeIf { it.isNotEmpty() }?.let { "${it.size} 首" })
                    RecommendedSongList(recommendSongs, recommendLoading, panel, favoriteUids, onPlaySong, onMoreSong)
                }
                SearchCategory.Playlist, SearchCategory.Audiobook -> {
                    GuessYouLikeHeader(trailing = if (category == SearchCategory.Playlist) "${recommendedCollections.size} 个" else null)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = responsiveGridColumns(maxWidth, horizontalSpacing = 10.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            recommendedCollections.chunked(columns).forEach { row ->
                                SearchPlaylistRow(row, columns, onOpenPlaylist)
                            }
                        }
                    }
                }
            }
        }
    }

    LazyColumn(
        overscrollEffect = rememberListEdgeEffect(),
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = chromeContentPadding(
            PaddingValues(
                start = if (panel) SearchPanelContentInset else 0.dp,
                end = if (panel) SearchPanelContentInset else 0.dp,
                top = if (panel) 18.dp else 0.dp,
                bottom = 24.dp,
            ),
        ),
    ) {
        if (split) {
            item(key = "search-columns") {
                val divider = MeloraAppearance.divider
                val gap = 36.dp
                val leftFraction = 0.42f
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Row(
                    modifier = Modifier.fillMaxWidth().drawBehind {
                        if ((hasHistory || hasTrending) && hasRecommendations) {
                            val start = (size.width - gap.toPx()) * leftFraction + gap.toPx() / 2f
                            val x = if (rtl) size.width - start else start
                            drawLine(divider, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                    },
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    Column(Modifier.weight(leftFraction)) {
                        if (hasHistory) history()
                        if (hasHistory && hasTrending) {
                            HorizontalDivider(Modifier.padding(vertical = 18.dp), color = divider)
                        }
                        if (hasTrending) trending()
                    }
                    Column(Modifier.weight(1f - leftFraction)) {
                        if (hasRecommendations) recommendations()
                    }
                }
            }
        } else {
            if (hasHistory) item(key = "history") { history() }
            if (hasTrending) item(key = "trending") {
                Column {
                    if (panel && hasHistory) SearchSectionDivider()
                    trending()
                }
            }
            if (hasRecommendations) item(key = "recommendations") {
                Column {
                    if (panel && (hasHistory || hasTrending)) SearchSectionDivider()
                    recommendations()
                }
            }
        }
    }
}

@Composable
private fun SearchSectionDivider() {
    HorizontalDivider(Modifier.padding(bottom = 16.dp), color = MeloraAppearance.divider)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchHistory(history: List<String>, panel: Boolean, onSubmit: (String) -> Unit) {
    Column {
        SearchSectionHeader(title = "搜索历史", icon = MeloraIcons.History) {
            Text(
                text = "清空",
                fontSize = 12.sp,
                color = TextSub,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button) { submitLibraryWrite { UserLibrary.clearSearchHistory() } }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            history.forEach { tag ->
                Box(
                    modifier = Modifier
                        .widthIn(min = 44.dp)
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .background(if (panel) MeloraAppearance.softFill else CardWhite)
                        .border(MeloraAppearance.chipBorder, CircleShape)
                        .clickable(role = Role.Button) { onSubmit(tag) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tag,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendedSongList(
    songs: List<OnlineSong>,
    loading: Boolean,
    panel: Boolean,
    favoriteUids: Set<String>,
    onPlaySong: (OnlineSong) -> Unit,
    onMoreSong: (OnlineSong) -> Unit,
) {
    val spacing = if (panel) 4.dp else 0.dp
    SearchSectionSurface(panel) {
        SkeletonCrossfade(
            loading = songs.isEmpty() && loading,
            skeleton = {
                Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                    repeat(6) { index ->
                        if (index > 0 && !panel) {
                            HorizontalDivider(color = DividerSoft, thickness = 0.6.dp, modifier = Modifier.padding(horizontal = 14.dp))
                        }
                        SkeletonSongRow(index)
                    }
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                songs.forEachIndexed { index, song ->
                    key(song.audioUid) {
                        OnlineSongRow(
                            song = song,
                            onClick = { onPlaySong(song) },
                            onMore = { onMoreSong(song) },
                            isFavorite = song.audioUid in favoriteUids,
                            inCard = !panel,
                            highlightContainer = panel,
                        )
                        if (!panel && index < songs.lastIndex) {
                            HorizontalDivider(
                                color = DividerSoft,
                                thickness = 0.6.dp,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchSectionSurface(
    panel: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (panel) {
        Box(Modifier.fillMaxWidth().then(modifier)) { content() }
    } else {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = CardWhite,
            border = MeloraAppearance.cardBorder,
            modifier = Modifier.fillMaxWidth().then(modifier),
            content = content,
        )
    }
}

@Composable
private fun HotSearchGrid(
    words: List<String>,
    loading: Boolean,
    panel: Boolean,
    expanded: Boolean,
    onSubmit: (String) -> Unit,
) {
    val resize = if (panel || MeloraAppearance.isEInk) Modifier else Modifier.animateContentSize(tween(180))
    SearchSectionSurface(panel, resize) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val readableWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = when {
                expanded && readableWidth >= 480.dp -> 3
                readableWidth >= 260.dp -> 2
                else -> 1
            }
            SkeletonCrossfade(
                loading = words.isEmpty() && loading,
                skeleton = { HotSearchColumns(count = 6, columnLimit = columns, rowMajor = panel) { SkeletonHotRow() } },
            ) {
                HotSearchColumns(count = words.size, columnLimit = columns, rowMajor = panel) { index ->
                    val word = words[index]
                    HotSearchRowItem(index + 1, word, if (index == 0) "热" else "") { onSubmit(word) }
                }
            }
        }
    }
}

@Composable
private fun HotSearchColumns(count: Int, columnLimit: Int, rowMajor: Boolean, item: @Composable (Int) -> Unit) {
    val columns = minOf(count, columnLimit)
    if (columns == 0) return
    val rows = count / columns
    val remainder = count % columns
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = if (rowMajor) 0.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(columns) { column ->
            Column(Modifier.weight(1f)) {
                val startIndex = column * rows + minOf(column, remainder)
                repeat(rows + if (column < remainder) 1 else 0) { row ->
                    item(if (rowMajor) row * columns + column else startIndex + row)
                }
            }
        }
    }
}

@Composable
private fun SearchSectionHeader(
    title: String,
    icon: ImageVector,
    iconTint: Color = TextSub,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .heightIn(min = 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(17.dp))
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
private fun GuessYouLikeHeader(trailing: String? = null) {
    SearchSectionHeader("猜你喜欢", RecommendationIcon, BrandBlue) {
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = TextSub,
            )
        }
    }
}

@Composable
private fun PlaylistStripRow(
    playlists: List<OnlinePlaylist>,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    val state = rememberLazyListState()
    LazyRow(
        modifier = Modifier.testTag("search-hot-playlists").horizontalEdgeFade(state, 16.dp),
        state = state,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (playlists.isEmpty()) {
            items(6) {
                ShimmerBox(Modifier.width(236.dp).height(PlaylistStripMinHeight), cornerRadius = 16.dp)
            }
        } else {
            items(playlists.take(6), key = { "${it.source}_${it.id}" }) { playlist ->
                PlaylistStripCard(playlist = playlist, onClick = { onOpen(playlist) })
            }
        }
    }
}
