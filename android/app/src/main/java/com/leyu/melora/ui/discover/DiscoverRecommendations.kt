package com.leyu.melora.ui.discover

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import com.leyu.melora.ui.common.MeloraWaitingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.CatalogShortcut
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.RecommendationSongs
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.playCardQueue
import com.leyu.melora.ui.common.rememberQueuePlayback
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlin.math.roundToInt

private val RecommendationShape = RoundedCornerShape(20.dp)

internal fun usesTabletDiscoverHeader(width: Dp, windowHeight: Dp, fontScale: Float): Boolean =
    windowHeight.value.roundToInt() >= 640 &&
        width.value.roundToInt() >= (624 * fontScale.coerceAtLeast(1f)).roundToInt()

internal enum class DiscoverShortcut(val label: String, val icon: ImageVector, val tint: Color) {
    Million("百万热播", DuotoneIcons.Flame, Color(0xFFEA6257)),
    New("新歌推荐", DuotoneIcons.Song, Color(0xFFDE902D)),
    Playlists("歌单广场", DuotoneIcons.Playlist, Color(0xFF179B90)),
    Charts("官方榜单", DuotoneIcons.Chart, Color(0xFF5976E3)),
}

internal data class DiscoverRecommendation(
    val type: RecommendationSongs,
    val songs: List<OnlineSong>,
    val artwork: String?,
    val loading: Boolean,
    val failed: Boolean,
    val date: DiscoverDateInfo? = null,
) {
    val description: String
        get() = when (val song = songs.firstOrNull()) {
            null -> when {
                loading -> "加载中…"
                failed -> "加载失败，点开重试"
                else -> "暂无推荐，点开重试"
            }
            else -> listOf(song.name, song.singer).filter(String::isNotBlank).joinToString(" · ")
        }
}

@Composable
internal fun DiscoverTabletBar(
    navigationIcon: @Composable () -> Unit,
    onSearch: (() -> Unit)?,
    onShortcut: (DiscoverShortcut) -> Unit,
    onScrollToTop: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(chromeTitleHeight())
            .background(chromeHeaderColor()).testTag("discover-tablet-bar")
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        navigationIcon()
        Box(
            Modifier.weight(1f).fillMaxHeight().titleScrollToTop(onScrollToTop),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text("发现", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = TextMain,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DiscoverShortcut.entries.forEach { shortcut ->
            Row(
                modifier = Modifier.height(48.dp).clip(RoundedCornerShape(12.dp))
                    .pageLink { onShortcut(shortcut) }
                    .padding(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    shortcut.icon, contentDescription = null, modifier = Modifier.size(18.dp),
                    tint = if (MeloraAppearance.isEInk) TextMain else shortcut.tint,
                )
                Text(shortcut.label, fontSize = 13.sp, color = TextMain, maxLines = 1)
            }
        }
        if (onSearch != null) {
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = onSearch, modifier = Modifier.size(48.dp)) {
                Icon(MeloraIcons.Search, "搜索", tint = TextMain, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
internal fun DiscoverHeader(
    availableWidth: Dp,
    daily: DiscoverRecommendation,
    guess: DiscoverRecommendation,
    onOpen: (RecommendationSongs) -> Unit,
    onPlay: (DiscoverRecommendation) -> Unit,
    onShortcut: (DiscoverShortcut) -> Unit,
) {
    val density = LocalDensity.current
    val readableWidth = availableWidth / density.fontScale.coerceAtLeast(1f)
    val split = readableWidth >= 720.dp
    val stack = readableWidth < 240.dp
    // 大字号下系统非线性缩放，按日期与两行文字实际行高留空。
    val height = with(density) {
        val stamp = 19.sp.toDp() + 11.sp.toDp() + 8.dp
        val caption = 22.sp.toDp() + 18.sp.toDp() + 3.dp
        maxOf(if (split) 152.dp else 135.dp, stamp + caption + 36.dp)
    }
    val recommendations = @Composable { modifier: Modifier ->
        val cards = @Composable { cell: Modifier ->
            RecommendationCard(daily, onOpen, onPlay, cell)
            RecommendationCard(guess, onOpen, onPlay, cell)
        }
        if (stack) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cards(Modifier.fillMaxWidth().height(height))
            }
        } else {
            Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                cards(Modifier.weight(1f).height(height))
            }
        }
    }
    val shortcuts = @Composable { modifier: Modifier ->
        val row = @Composable { entries: List<DiscoverShortcut> ->
            Row(Modifier.fillMaxWidth()) {
                entries.forEach {
                    CatalogShortcut(it.label, it.icon, it.tint, split, Modifier.weight(1f)) { onShortcut(it) }
                }
            }
        }
        Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
            if (split || stack) DiscoverShortcut.entries.chunked(2).forEach { row(it) }
            else row(DiscoverShortcut.entries)
        }
    }
    val top = Modifier.fillMaxWidth().testTag("discover-top-cards").padding(top = 4.dp)
    if (split) {
        Row(top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            recommendations(Modifier.weight(1.35f))
            Surface(
                modifier = Modifier.weight(1f).height(height),
                shape = RoundedCornerShape(18.dp), color = CardBg, border = MeloraAppearance.cardBorder,
            ) { shortcuts(Modifier.padding(horizontal = 8.dp)) }
        }
    } else {
        Column(top, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            recommendations(Modifier.fillMaxWidth())
            shortcuts(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun RoamDiscoveryEntry(modifier: Modifier = Modifier, onOpen: () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RecommendationShape,
        color = CardBg,
        border = MeloraAppearance.cardBorder,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .testTag("discover-private-mix")
                .pageLink(onClick = onOpen)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(DuotoneIcons.Playback, null, Modifier.size(24.dp), tint = MeloraAppearance.brand)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.recommendation_roam_title),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextMain,
                )
                Text(
                    text = stringResource(R.string.recommendation_roam_summary),
                    fontSize = 12.sp,
                    color = TextSub,
                )
            }
            Icon(MeloraIcons.ChevronRight, null, Modifier.size(18.dp), tint = TextSub)
        }
    }
}

@Composable
internal fun DiscoverTabletRecommendations(
    daily: DiscoverRecommendation,
    guess: DiscoverRecommendation,
    onOpen: (RecommendationSongs) -> Unit,
    onPlay: (DiscoverRecommendation) -> Unit,
    onPlayGuessSong: (OnlineSong) -> Unit,
    onToggleFavorite: (OnlineSong) -> Unit,
) {
    val density = LocalDensity.current
    val rowHeight = 48.dp
    val panelHeight = with(density) {
        maxOf(174.dp, 27.sp.toDp() + 19.sp.toDp() + 80.dp)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().height(panelHeight).testTag("discover-top-cards"),
        shape = RecommendationShape, color = CardBg, border = MeloraAppearance.cardBorder,
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            DailyRecommendationPanel(
                daily, Modifier.weight(1f).fillMaxHeight(), onOpen, onPlay,
            )
            VerticalDivider(
                modifier = Modifier.fillMaxHeight().padding(vertical = 20.dp),
                color = DividerSoft,
            )
            val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val showDuration = maxWidth >= 350.dp * density.fontScale.coerceAtLeast(1f)
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            guess.type.title,
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                .pageLink { onOpen(guess.type) }
                                .heightIn(min = 48.dp).wrapContentSize(Alignment.CenterStart),
                            color = TextMain, fontSize = 16.sp, lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        RecommendationPlayAction(guess, emphasized = false, onPlay = onPlay)
                    }
                    if (guess.songs.isEmpty()) {
                        // 空、失败和加载态保留两行高度，首次取数和刷新时下面的歌单不跳位。
                        Box(
                            Modifier.fillMaxWidth().height(rowHeight * 2).clip(RoundedCornerShape(10.dp))
                                .pageLink(enabled = !guess.loading) { onOpen(guess.type) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(guess.description, color = TextSub, fontSize = 13.sp, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        guess.songs.take(2).forEach { song ->
                            key(song.audioUid) {
                                GuessSongRow(
                                    song,
                                    favorite = song.audioUid in favoriteUids,
                                    showDuration = showDuration,
                                    height = rowHeight,
                                    onPlay = { onPlayGuessSong(song) },
                                    onFavorite = { onToggleFavorite(song) },
                                )
                            }
                        }
                        if (guess.songs.size == 1) Spacer(Modifier.height(rowHeight))
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyRecommendationPanel(
    daily: DiscoverRecommendation,
    modifier: Modifier,
    onOpen: (RecommendationSongs) -> Unit,
    onPlay: (DiscoverRecommendation) -> Unit,
) {
    val tint = when {
        MeloraAppearance.isEInk -> Color.Transparent
        MeloraAppearance.isDark -> Color(0x26DFAC58)
        else -> Color(0xFFFFF2D4)
    }
    BoxWithConstraints(
        modifier.background(Brush.horizontalGradient(listOf(tint, Color.Transparent)))
            .pageLink { onOpen(daily.type) },
    ) {
        val sleeveSize = (maxWidth * 0.29f).coerceIn(82.dp, 130.dp)
        Row(
            Modifier.fillMaxSize().padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(
                        daily.type.title, fontSize = 21.sp, lineHeight = 27.sp,
                        fontWeight = FontWeight.SemiBold, color = TextMain,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        daily.description, fontSize = 13.sp, lineHeight = 19.sp, color = TextSub,
                        modifier = Modifier.padding(top = 2.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                RecommendationPlayAction(daily, emphasized = true, onPlay = onPlay)
            }
            DailyRecord(daily.artwork, sleeveSize)
        }
    }
}

@Composable
private fun DailyRecord(artwork: String?, sleeveSize: Dp) {
    val ink = MeloraAppearance.isEInk
    Box(Modifier.size(sleeveSize * 1.36f, sleeveSize)) {
        Canvas(Modifier.align(Alignment.CenterEnd).size(sleeveSize * 0.94f)) {
            val radius = size.minDimension / 2f
            if (ink) {
                drawCircle(Color.Black)
                drawCircle(Color.DarkGray, radius * 0.37f)
            } else {
                drawCircle(
                    Brush.sweepGradient(
                        listOf(Color(0xFF13151B), Color(0xFF373943), Color(0xFF15171D), Color(0xFF13151B)),
                    ),
                )
                for (index in 4..13) {
                    drawCircle(Color.White.copy(alpha = 0.08f), radius * index / 14,
                        style = Stroke(0.6.dp.toPx()))
                }
                drawCircle(Color(0xFFD2964F), radius * 0.38f)
                drawCircle(Color(0xFF1C1E24), radius * 0.06f)
            }
        }
        SongArtwork(
            artwork,
            Modifier.size(sleeveSize).then(
                if (ink) Modifier else Modifier.shadow(5.dp, RoundedCornerShape(12.dp)),
            ),
            cornerRadius = 12,
        )
    }
}

@Composable
private fun RecommendationPlayAction(
    card: DiscoverRecommendation,
    emphasized: Boolean,
    onPlay: (DiscoverRecommendation) -> Unit,
) {
    val type = card.type
    val (_, playing, loading) = rememberQueuePlayback(type.queueId)
    val color = if (emphasized && !MeloraAppearance.isDark) Color.White else TextMain
    val background = if (emphasized) {
        if (MeloraAppearance.isDark) MeloraAppearance.softFill else TextMain
    } else Color.Transparent
    Surface(
        onClick = { playCardQueue(type.queueId, card.songs) { onPlay(card) } },
        enabled = !loading,
        shape = CircleShape,
        color = background,
    ) {
        Row(
            modifier = Modifier.heightIn(min = 32.dp).padding(horizontal = if (emphasized) 13.dp else 7.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                MeloraWaitingIndicator(Modifier.size(15.dp), strokeWidth = 1.5.dp, color = color)
            } else {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null,
                    modifier = Modifier.size(15.dp), tint = color)
            }
            Text(
                if (playing) "暂停播放" else "播放全部", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = color, maxLines = 1,
            )
        }
    }
}

@Composable
private fun GuessSongRow(
    song: OnlineSong,
    favorite: Boolean,
    showDuration: Boolean,
    height: Dp,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
) {
    val artwork = rememberOnlineSongCover(song, enabled = true)
    val playLabel = stringResource(R.string.play_track)
    Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClickLabel = playLabel, onClick = onPlay),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            SongArtwork(artwork, Modifier.size(40.dp), cornerRadius = 8)
            val title = buildAnnotatedString {
                withStyle(SpanStyle(color = TextMain, fontWeight = FontWeight.Medium)) { append(song.name) }
                if (song.singer.isNotBlank()) {
                    withStyle(SpanStyle(color = TextSub, fontSize = 12.sp)) {
                        append(" · ")
                        append(song.singer)
                    }
                }
            }
            Text(title, Modifier.weight(1f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showDuration) {
                Text(song.interval, color = TextSub, fontSize = 12.sp, maxLines = 1,
                    modifier = Modifier.padding(end = 2.dp))
            }
        }
        IconButton(onClick = onFavorite, modifier = Modifier.size(48.dp)) {
            Icon(
                MeloraIcons.favorite(favorite), if (favorite) "取消收藏" else "收藏到我的列表",
                tint = if (favorite) MeloraAppearance.accent else TextSub, modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun RecommendationCard(
    card: DiscoverRecommendation,
    onOpen: (RecommendationSongs) -> Unit,
    onPlay: (DiscoverRecommendation) -> Unit,
    modifier: Modifier,
) {
    val (recommendation, _, artwork, _, _, date) = card
    val ink = MeloraAppearance.isEInk
    Surface(
        shape = RoundedCornerShape(17.dp),
        color = Color(0xFF232936),
        border = MeloraAppearance.cardBorder,
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxSize().pageLink { onOpen(recommendation) }) {
            if (artwork != null) SongArtwork(artwork, Modifier.fillMaxSize(), cornerRadius = 17)
            if (date != null) {
                Column(
                    modifier = Modifier.padding(10.dp)
                        .background(Color.White.copy(alpha = if (ink) 1f else 0.91f), RoundedCornerShape(10.dp))
                        .width(with(LocalDensity.current) { 28.sp.toDp() } + 12.dp).padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(date.day, fontSize = 17.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = Color(0xFF172030))
                    Text(date.month, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF172030))
                }
            }
            val scrim = if (ink) Modifier.background(Color.Black) else Modifier.background(
                Brush.verticalGradient(0f to Color.Transparent, 0.52f to Color(0x870A101B), 1f to Color(0xDB080C16)),
            )
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().then(scrim)
                    .padding(start = 11.dp, end = 10.dp, top = if (ink) 4.dp else 32.dp, bottom = 9.dp),
            ) {
                Text(recommendation.title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold,
                    color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    card.description,
                    Modifier.fillMaxWidth().padding(end = 32.dp, top = 3.dp),
                    fontSize = 12.sp, lineHeight = 18.sp, color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            CardPlayButton(
                queueId = recommendation.queueId, songs = card.songs, onPlay = { onPlay(card) },
                modifier = Modifier.align(Alignment.BottomEnd),
                faceModifier = Modifier.size(48.dp).wrapContentSize(Alignment.BottomEnd).padding(10.dp),
                size = 26.dp, iconSize = 16.dp, background = Color.White.copy(alpha = 0.22f),
            )
        }
    }
}
