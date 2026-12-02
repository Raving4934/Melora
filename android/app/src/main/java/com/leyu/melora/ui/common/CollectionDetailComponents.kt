package com.leyu.melora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.bookQueueId
import com.leyu.melora.playback.canonicalBookId
import com.leyu.melora.playback.sdk.AlbumProfile
import com.leyu.melora.playback.sdk.ArtistProfile
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.theme.MeloraAppearance
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun LocatePlayingButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = MeloraAppearance.card.copy(alpha = 0.82f),
        border = MeloraAppearance.cardBorder,
        modifier = modifier.size(44.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                Icons.Rounded.MyLocation,
                contentDescription = "定位当前播放",
                tint = if (enabled) TextSub else TextMuted,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/** 歌单、歌手和专辑在宽屏共用展示栏、分隔线与曲目栏。 */
@Composable
internal fun CollectionTwoPane(
    topInset: Dp,
    tagPrefix: String,
    showcaseHaze: HazeState?,
    showcase: @Composable ColumnScope.() -> Unit,
    tracks: @Composable RowScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().testTag("$tagPrefix-two-pane"), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier.widthIn(max = 1160.dp).fillMaxSize().padding(horizontal = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            Column(
                Modifier.width(300.dp).fillMaxHeight()
                    .then(if (showcaseHaze != null) Modifier.hazeSource(showcaseHaze) else Modifier)
                    .verticalScroll(rememberScrollState())
                    .padding(top = topInset + 16.dp, bottom = 28.dp).testTag("$tagPrefix-showcase-pane"),
                content = showcase,
            )
            Box(
                Modifier.padding(top = topInset + 16.dp, bottom = 28.dp).width(0.6.dp).fillMaxHeight()
                    .background(DividerSoft.copy(alpha = 0.65f)),
            )
            tracks()
        }
    }
}

@Composable
internal fun PlayAllPill(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
    onClick: () -> Unit,
) {
    ChromeActionSurface(onClick = onClick, shape = RoundedCornerShape(16.dp), modifier = modifier) {
        Row(Modifier.padding(contentPadding), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.PlayArrow, null, tint = BrandBlue, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(3.dp))
            Text("播放全部", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BrandBlue)
        }
    }
}

/** 歌单、专辑和艺术家共用信息区；头像没有真实结果时用人物占位，不冒用歌曲封面。 */
@Composable
internal fun CollectionInfoHeader(
    image: String?,
    primary: String,
    secondary: String,
    modifier: Modifier = Modifier,
    artist: Boolean = false,
    primaryMaxLines: Int = 1,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 76.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (artist) {
            var failed by remember(image) { mutableStateOf(false) }
            Box(Modifier.size(64.dp).clip(CircleShape).background(MeloraAppearance.softFill), contentAlignment = Alignment.Center) {
                if (image.isNullOrBlank() || failed) {
                    Icon(Icons.Outlined.Person, null, tint = MeloraAppearance.textMuted, modifier = Modifier.size(32.dp))
                } else {
                    AsyncImage(
                        model = image, contentDescription = null, contentScale = ContentScale.Crop,
                        onError = { failed = true }, modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else SongArtwork(image, Modifier.size(64.dp), cornerRadius = 12)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(primary, fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium,
                color = MeloraAppearance.textMain, minLines = primaryMaxLines, maxLines = primaryMaxLines,
                overflow = TextOverflow.Ellipsis)
            Text(secondary.ifBlank { " " }, fontSize = 12.sp, lineHeight = 16.sp, color = MeloraAppearance.textSub,
                minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

/** 大屏双栏与居中横幅共用的圆润封面/歌手头像。 */
@Composable
internal fun CollectionHeroArtwork(
    image: String?,
    artist: Boolean,
    size: Dp,
    cornerRadius: Int,
) {
    if (artist) {
        var failed by remember(image) { mutableStateOf(false) }
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(MeloraAppearance.softFill)
                .border(0.6.dp, MeloraAppearance.divider.copy(alpha = 0.7f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (image.isNullOrBlank() || failed) {
                Icon(Icons.Outlined.Person, null, tint = MeloraAppearance.textMuted, modifier = Modifier.size(size * 0.44f))
            } else {
                AsyncImage(
                    model = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { failed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    } else {
        val shape = RoundedCornerShape(cornerRadius.dp)
        Box(
            Modifier
                .size(size)
                .clip(shape)
                .border(0.6.dp, MeloraAppearance.divider.copy(alpha = 0.7f), shape),
        ) {
            SongArtwork(image, Modifier.fillMaxSize(), cornerRadius = cornerRadius)
        }
    }
}

/** 大屏双栏左展示区共用的操作按钮组：播放全部 + 收藏 + 批量管理。 */
@Composable
internal fun CollectionShowcaseActions(
    canPlay: Boolean,
    favorite: Boolean,
    favoriteEnabled: Boolean,
    selectionActive: Boolean,
    onPlay: () -> Unit,
    onFavorite: (() -> Unit)?,
    onSelect: () -> Unit,
    loading: Boolean = false,
    playLabel: String = "播放全部",
    playPause: Boolean = false,
    canSelect: Boolean = canPlay,
) {
    val activePlay = canPlay && !loading && !selectionActive
    val playTint = if (activePlay) MeloraAppearance.brand else MeloraAppearance.textMuted
    val playBg = if (activePlay) MeloraAppearance.tintBlue else MeloraAppearance.softFill
    val activeBatch = canSelect && !loading && !selectionActive
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.alpha(if (selectionActive) 0.4f else 1f),
    ) {
        Surface(
            onClick = onPlay,
            enabled = activePlay,
            shape = RoundedCornerShape(20.dp),
            color = playBg,
            modifier = Modifier.height(40.dp),
        ) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (playPause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    null,
                    tint = playTint,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(playLabel, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = playTint)
            }
        }
        Surface(
            onClick = { onFavorite?.invoke() },
            enabled = favoriteEnabled && onFavorite != null && !loading && !selectionActive,
            shape = CircleShape,
            color = MeloraAppearance.softFill,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                    if (favorite) "取消收藏" else "收藏",
                    tint = if (favorite) MeloraAppearance.accent else MeloraAppearance.textSub,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        Surface(
            onClick = onSelect,
            enabled = activeBatch,
            shape = CircleShape,
            color = MeloraAppearance.softFill,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Checklist,
                    "批量管理",
                    tint = if (activeBatch) MeloraAppearance.textSub else MeloraAppearance.textMuted,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

/** 详情页的队列身份必须与卡片/playBook 一致，否则无法识别“本集合正在播放”。 */
internal fun collectionQueueId(source: String, id: String, isBook: Boolean): String =
    canonicalBookId(source, id)?.takeIf { isBook }?.let(::bookQueueId) ?: "playlist.$source.$id"

internal enum class CollectionPlayIntent { PlayAll, Resume, Toggle }

internal data class CollectionPlayButton(val label: String, val pause: Boolean, val intent: CollectionPlayIntent)

/** 详情页主按钮与卡片播放钮同义：本队列已在播放器中只继续/暂停，不从头重建队列。 */
internal fun collectionPlayButton(
    active: Boolean,
    playing: Boolean,
    canResume: Boolean,
    resumeLabel: String,
): CollectionPlayButton = when {
    active && playing -> CollectionPlayButton("暂停播放", pause = true, CollectionPlayIntent.Toggle)
    active -> CollectionPlayButton(resumeLabel, pause = false, CollectionPlayIntent.Toggle)
    canResume -> CollectionPlayButton(resumeLabel, pause = false, CollectionPlayIntent.Resume)
    else -> CollectionPlayButton("播放全部", pause = false, CollectionPlayIntent.PlayAll)
}

internal data class QueuePlayback(val active: Boolean, val playing: Boolean, val loading: Boolean)

/** 只订阅当前卡片或详情页所用的队列状态。 */
@Composable
internal fun rememberQueuePlayback(queueId: String): QueuePlayback {
    fun project(state: PlayerUiState): QueuePlayback {
        val active = state.queueId == queueId
        return QueuePlayback(active, active && state.playing, !active && state.pendingQueueId == queueId)
    }
    val initial = remember(queueId) { project(PlaybackController.state.value) }
    val flow = remember(queueId) { PlaybackController.state.map(::project).distinctUntilChanged() }
    return flow.collectAsStateWithLifecycle(initialValue = initial).value
}

private val CollectionPlayLabelSize = 12.5.sp
private val CollectionBatchButtonWidth = 34.dp

internal enum class CollectionActionSpacing(
    val start: Dp,
    val end: Dp,
    val playInset: Dp,
    val playIcon: Dp,
    val playGap: Dp,
    val iconButton: Dp,
    val selectionGap: Dp,
    val chapterGap: Dp,
    val chapterStart: Dp,
    val chapterEnd: Dp,
    val arrowGap: Dp,
) {
    Regular(
        start = 16.dp, end = 11.5.dp,
        playInset = 12.dp, playIcon = 16.dp, playGap = 4.dp,
        iconButton = 34.dp, selectionGap = 8.dp,
        chapterGap = 8.dp, chapterStart = 10.dp, chapterEnd = 6.dp, arrowGap = 2.dp,
    ),
    Compact(
        start = 12.dp, end = 8.dp,
        playInset = 9.dp, playIcon = 15.dp, playGap = 3.dp,
        iconButton = 30.dp, selectionGap = 2.dp,
        chapterGap = 4.dp, chapterStart = 7.dp, chapterEnd = 4.dp, arrowGap = 1.dp,
    );

    fun minimumBookRowWidth(density: Density, playLabelPx: Int, chapterLabelPx: Int): Int = with(density) {
        val play = playInset.roundToPx() * 2 + playIcon.roundToPx() +
            if (playLabelPx > 0) playGap.roundToPx() + playLabelPx else 0
        val chapter = chapterStart.roundToPx() + chapterEnd.roundToPx() +
            BookChapterArrowSize.roundToPx() + arrowGap.roundToPx() + chapterLabelPx
        start.roundToPx() + end.roundToPx() + play + chapterGap.roundToPx() + chapter +
            iconButton.roundToPx() * 2 + selectionGap.roundToPx() + CollectionBatchButtonWidth.roundToPx()
    }
}

/** 只负责统一布局；收藏对象、队列与分页由调用页持有，不另建数据链路。 */
@Composable
internal fun CollectionActionsRow(
    canPlay: Boolean,
    favorite: Boolean,
    onPlay: () -> Unit,
    onFavorite: (() -> Unit)?,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    playLabel: String = "播放全部",
    playPause: Boolean = false,
    bookChapters: BookChapterControls? = null,
) {
    val blurred = chromeHeaderBlurred()
    val playColor = if (canPlay) MeloraAppearance.brand else MeloraAppearance.textMuted
    val playBg = when {
        blurred && canPlay && !loading -> MeloraAppearance.brand.copy(alpha = if (MeloraAppearance.isDark) 0.22f else 0.14f)
        blurred -> MeloraAppearance.textMain.copy(alpha = 0.08f)
        canPlay && !loading -> MeloraAppearance.tintBlue
        else -> MeloraAppearance.softFill
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val regular = CollectionActionSpacing.Regular
        val compact = CollectionActionSpacing.Compact
        var spacing = if (maxWidth < 355.dp) compact else regular
        var showPlayLabel = true
        var chapterLabel = bookChapters?.label.orEmpty()
        if (bookChapters != null) {
            val density = LocalDensity.current
            val textStyle = LocalTextStyle.current
            val measurer = rememberTextMeasurer()
            val playWidth = measurer.measure(playLabel, textStyle.copy(
                fontSize = CollectionPlayLabelSize, fontWeight = FontWeight.SemiBold,
            ), softWrap = false, maxLines = 1).size.width
            val chapterStyle = textStyle.copy(fontSize = BookChapterLabelSize, fontWeight = FontWeight.Medium)
            val fullWidth = measurer.measure(bookChapters.label, chapterStyle, softWrap = false, maxLines = 1).size.width
            val rangeWidth = measurer.measure(bookChapters.range, chapterStyle, softWrap = false, maxLines = 1).size.width
            val available = constraints.maxWidth
            if (available < regular.minimumBookRowWidth(density, playWidth, fullWidth)) spacing = compact
            showPlayLabel = available >= spacing.minimumBookRowWidth(density, playWidth, rangeWidth)
            val visiblePlayWidth = if (showPlayLabel) playWidth else 0
            if (available < spacing.minimumBookRowWidth(density, visiblePlayWidth, fullWidth)) {
                chapterLabel = bookChapters.range
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = spacing.start, end = spacing.end, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onPlay,
                enabled = canPlay && !loading,
                shape = RoundedCornerShape(17.dp),
                color = playBg,
                modifier = Modifier.height(34.dp).then(
                    if (showPlayLabel) Modifier else Modifier.width(spacing.playIcon + spacing.playInset * 2),
                ),
            ) {
                Row(Modifier.padding(horizontal = spacing.playInset), verticalAlignment = Alignment.CenterVertically) {
                    if (loading) ShimmerBox(Modifier.size(spacing.playIcon), cornerRadius = 4.dp)
                    else Icon(if (playPause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (showPlayLabel) null else playLabel,
                        tint = playColor, modifier = Modifier.size(spacing.playIcon))
                    if (showPlayLabel) {
                        Spacer(Modifier.width(spacing.playGap))
                        if (loading) ShimmerTextLine(playLabel, fontSize = CollectionPlayLabelSize,
                            modifier = Modifier.width(IntrinsicSize.Max), fontWeight = FontWeight.SemiBold)
                        else Text(playLabel, fontSize = CollectionPlayLabelSize, fontWeight = FontWeight.SemiBold, color = playColor)
                    }
                }
            }
            if (bookChapters != null) BookChapterActions(bookChapters, chapterLabel, spacing, placeholder = loading)
            else Spacer(Modifier.weight(1f))
            ChromeActionSurface(
                onClick = { onFavorite?.invoke() }, enabled = onFavorite != null && !loading,
                shape = RoundedCornerShape(17.dp), modifier = Modifier.size(spacing.iconButton),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (loading) ShimmerBox(Modifier.size(18.dp), cornerRadius = 9.dp)
                    else Icon(
                        if (favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                        if (favorite) "取消收藏" else "收藏",
                        tint = if (favorite) MeloraAppearance.accent else MeloraAppearance.textSub,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(spacing.selectionGap))
            if (loading) {
                Box(Modifier.size(CollectionBatchButtonWidth), contentAlignment = Alignment.Center) {
                    ShimmerBox(Modifier.size(18.dp), cornerRadius = 5.dp)
                }
            } else SongSelectionButton(onClick = onSelect, enabled = canPlay)
        }
    }
}

internal data class CollectionHeaderCopy(
    val primary: String,
    val secondary: String,
    val primaryMaxLines: Int = 2,
)

internal fun albumHeaderCopy(
    profile: AlbumProfile?,
    fallbackArtist: String,
    songs: List<OnlineSong>,
): CollectionHeaderCopy {
    val artist = profile?.artist?.takeIf(String::isNotBlank) ?: fallbackArtist.takeIf(String::isNotBlank).orEmpty()
    val primary = profile?.description?.takeIf(String::isNotBlank)
        ?: artist.takeIf(String::isNotBlank)
        ?: "暂无专辑简介"
    val facts = listOfNotNull(
        profile?.releaseDate?.takeIf(String::isNotBlank)?.let { "发行 $it" },
        profile?.type?.takeIf(String::isNotBlank)?.let(::localizedAlbumType),
        profile?.trackCount?.takeIf { it > 0 }?.let { "$it 首" },
        profile?.company?.takeIf(String::isNotBlank),
    )
    val tracks = songs.asSequence().map(OnlineSong::name).filter(String::isNotBlank).distinct().take(3).toList()
    val fallback = if (tracks.isNotEmpty()) tracks.joinToString("、", prefix = "收录：") else ""
    return CollectionHeaderCopy(primary, facts.joinToString(" · ").ifBlank { fallback })
}

internal fun artistHeaderCopy(profile: ArtistProfile?, songs: List<OnlineSong>): CollectionHeaderCopy {
    val works = songs.asSequence().map(OnlineSong::name).filter(String::isNotBlank).distinct().take(3).toList()
    val aliases = profile?.aliases.orEmpty().take(3)
    val primary = when {
        aliases.isNotEmpty() -> aliases.joinToString("、", prefix = "别名：")
        works.isNotEmpty() -> works.joinToString("、", prefix = "代表作：")
        else -> "暂无公开简介"
    }
    val counts = listOfNotNull(
        profile?.songCount?.takeIf { it > 0 }?.let { "$it 首作品" },
        profile?.albumCount?.takeIf { it > 0 }?.let { "$it 张专辑" },
    ).joinToString(" · ")
    val secondary = counts.ifBlank {
        if (aliases.isNotEmpty() && works.isNotEmpty()) works.joinToString("、", prefix = "代表作：") else ""
    }
    return CollectionHeaderCopy(primary, secondary)
}

internal fun bookHeaderCopy(intro: String, author: String, heat: String): CollectionHeaderCopy =
    CollectionHeaderCopy(
        primary = intro.takeIf(String::isNotBlank) ?: author.takeIf(String::isNotBlank) ?: "暂无节目简介",
        secondary = "热度 ${heat.takeIf(String::isNotBlank) ?: "—"}",
    )

private fun localizedAlbumType(type: String): String = when (type.lowercase()) {
    "single", "单曲" -> "单曲"
    "ep" -> "EP"
    "compilation" -> "合辑"
    else -> type
}
