package com.leyu.melora.ui.common

import com.leyu.melora.ui.theme.currentWindowLayout
import com.leyu.melora.ui.theme.WindowLayout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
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
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.sdk.AlbumProfile
import com.leyu.melora.playback.sdk.ArtistProfile
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.theme.MeloraAppearance
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val CollectionDetailMaxWidth = 1160.dp
internal val CollectionDetailSidePadding = 16.dp

/** 使用扣除导航栏后的正文约束，为长标题和放大的文字预留空间。 */
@Composable
internal fun usesWideCollectionDetail(width: Dp, height: Dp, fontScale: Float): Boolean {
    val extraScale = fontScale.coerceAtLeast(1f) - 1f
    return currentWindowLayout().wideContent &&
        width >= 600.dp + 224.dp * extraScale && height >= 420.dp + 112.dp * extraScale
}

@Composable
internal fun SongSearchInput(
    queryState: TextFieldState,
    placeholder: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MeloraAppearance.softFill,
    onClear: () -> Unit = { queryState.clearText() },
) {
    val empty = queryState.text.isEmpty()
    val inputStyle = LocalTextStyle.current.copy(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = TextMain,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
    Row(
        modifier = modifier.height(42.dp)
            .clip(RoundedCornerShape(21.dp)).background(containerColor)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MeloraIcons.Search, contentDescription = null, tint = TextSub, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            state = queryState,
            enabled = LocalPageActive.current,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = inputStyle,
            cursorBrush = SolidColor(BrandBlue),
            modifier = Modifier.weight(1f).semantics { contentDescription = placeholder },
            decorator = { field ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (empty) Text(
                        placeholder,
                        style = inputStyle.copy(color = TextSub),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    field()
                }
            },
        )
        if (!empty) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(MeloraAppearance.chipBorderColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onClear,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MeloraIcons.Close, contentDescription = "清空", tint = TextSub, modifier = Modifier.size(12.dp))
            }
        }
    }
}

@Composable
internal fun CollectionSongSearch(
    query: TextFieldState,
    modifier: Modifier = Modifier,
    scrollingHeader: LazyListState? = null,
) {
    // 文本框聚焦时 LazyColumn 会保留离屏的整项，吸顶后释放输入，保留筛选词。
    var focused by remember { mutableStateOf(false) }
    if (focused && scrollingHeader != null) {
        val focus = LocalFocusManager.current
        LaunchedEffect(scrollingHeader, focus) {
            snapshotFlow { scrollingHeader.firstVisibleItemIndex > 0 }.first { it }
            focus.clearFocus()
        }
    }
    SongSearchInput(query, "搜索歌曲、歌手", modifier.width(204.dp).height(38.dp)
        .onFocusChanged { focused = it.hasFocus })
}

/** 同一份筛选结果驱动列表、批量操作和原队列定位，允许自建歌单内的重复曲目。 */
internal class FilteredSongs(songs: List<OnlineSong>, query: String) {
    private val indices = if (query.isBlank()) null else songs.indices.filter { index ->
        val song = songs[index]
        song.name.contains(query, ignoreCase = true) || song.singer.contains(query, ignoreCase = true)
    }
    val items = indices?.map(songs::get) ?: songs
    fun sourceIndex(index: Int): Int = indices?.get(index) ?: index
}

@Composable
internal fun Modifier.collectionPanel(): Modifier =
    clip(RoundedCornerShape(20.dp)).background(MeloraAppearance.card)

@Composable
internal fun CollectionDetailBanner(
    image: String?,
    title: String,
    section: String,
    contextLine: String,
    summary: String,
    description: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    reserveDescription: Boolean = false,
    coverKind: CoverKind = CoverKind.Song,
    compact: Boolean = false,
    artwork: (@Composable (Dp) -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val tint = when {
        compact -> Color(0xFFEB5862)
        artwork != null -> Color(0xFF39A898)
        coverKind == CoverKind.Book -> BrandBlue
        else -> Color(0xFFE39457)
    }
    val wash = if (MeloraAppearance.isEInk) Modifier else Modifier.background(
        Brush.verticalGradient(listOf(tint.copy(alpha = if (MeloraAppearance.isDark) 0.12f else 0.095f), Color.Transparent)),
    )
    BoxWithConstraints(modifier.fillMaxWidth().then(wash).padding(horizontal = 24.dp)) {
        val artworkSize = if (compact) 124.dp else (maxWidth * 0.17f).coerceIn(128.dp, 150.dp)
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = if (compact) 16.dp else 20.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (artwork != null) artwork(artworkSize)
            else CollectionHeroArtwork(image, artist = false, size = artworkSize, cornerRadius = 16, coverKind = coverKind)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onBack)
                            .heightIn(min = 36.dp).padding(end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(MeloraIcons.ChevronRight, "返回", tint = TextSub,
                            modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = 180f })
                        Text(section, color = TextSub, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    if (contextLine.isNotBlank()) {
                        Text("·   $contextLine", color = TextSub, fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                }
                Text(
                    title,
                    fontSize = 24.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextMain,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                // 数量异步返回时保留一行，不让播放按钮和首行歌曲向下跳。
                Text(
                    summary,
                    lineHeight = 18.sp,
                    fontSize = 12.5.sp,
                    color = TextSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (description.isNotBlank() || reserveDescription) {
                    Text(
                        description,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = TextSub,
                        maxLines = if (reserveDescription) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp).then(
                            if (reserveDescription) Modifier.height(with(LocalDensity.current) { 20.sp.toDp() })
                            else Modifier,
                        ),
                    )
                }
                Box(Modifier.padding(top = 10.dp), contentAlignment = Alignment.CenterStart) {
                    actions()
                }
            }
        }
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = 0.6.dp, color = DividerSoft)
    }
}

@Composable
internal fun CollectionDetailListHeader(
    title: String,
    count: String,
    onScrollToTop: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // 最长的书名也要给选集、排序、定位和多选留出空间。
        val titleWidth = maxWidth * 0.44f
        Row(
            modifier = Modifier.fillMaxSize().padding(start = if (onBack != null) 0.dp else 18.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(MeloraIcons.Back, "返回", tint = TextMain, modifier = Modifier.size(20.dp))
                }
            }
            Row(
                Modifier.widthIn(max = titleWidth).fillMaxHeight().titleScrollToTop(onScrollToTop),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextMain,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (count.isNotBlank()) {
                    Text(
                        count, fontSize = 12.sp, color = TextSub, maxLines = 1,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            actions()
        }
    }
}

/** 榜单和推荐详情使用与歌单相同的系统栏、吸顶材质及滚动坐标。 */
internal val CollectionPinnedControlsHeight = 54.dp

@Composable
internal fun CollectionTrackList(
    overscrollEffect: OverscrollEffect?,
    state: LazyListState,
    wide: Boolean,
    title: String,
    count: String,
    loading: Boolean,
    source: HazeState,
    onBack: () -> Unit,
    onScrollToTop: () -> Unit,
    onPlay: (() -> Unit)?,
    modifier: Modifier = Modifier,
    numbered: Boolean = false,
    playLabel: String = "播放全部",
    playPause: Boolean = false,
    banner: @Composable () -> Unit,
    tracks: LazyListScope.() -> Unit,
) {
    val inset = LocalChromeTopInset.current
    val pinned by remember(state, wide) {
        derivedStateOf { wide && state.firstVisibleItemIndex > 0 }
    }
    val sample = if (wide && componentHeadersBlurred()) Modifier.hazeSource(source) else Modifier
    val panel = if (wide) Modifier.padding(top = inset + 10.dp, bottom = 12.dp).collectionPanel() else Modifier
    val skeleton = rememberSkeletonVisible(state, loading)
    Box(modifier.then(panel)) {
        LazyColumn(
            overscrollEffect = overscrollEffect,
            state = state, modifier = Modifier.fillMaxSize().then(sample),
            userScrollEnabled = !loading && !skeleton,
            contentPadding = PaddingValues(top = if (wide) 0.dp else inset, bottom = 24.dp),
        ) {
            if (wide) {
                item(key = "detailHeader") { banner() }
                item(key = "panelTop") { Spacer(Modifier.height(8.dp)) }
            }
            if (skeleton) trackSkeleton(state, numbered = numbered) else if (!loading) tracks()
        }
        if (pinned) {
            ChromeFloatingBar(
                state = source,
                topOffset = inset + 10.dp,
                height = CollectionPinnedControlsHeight,
                pinned = true,
                modifier = Modifier.fillMaxWidth().testTag("track-pinned-controls"),
            ) {
                CollectionDetailListHeader(title, count, onScrollToTop, onBack = onBack) {
                    Spacer(Modifier.weight(1f))
                    if (onPlay != null) PlayAllPill(onClick = onPlay, filled = true, label = playLabel, pause = playPause)
                }
            }
        }
    }
}

internal val LocatePlayingButtonSize = 44.dp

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
        modifier = modifier.size(LocatePlayingButtonSize),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                MeloraIcons.Locate,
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
    enabled: Boolean = true,
    filled: Boolean = false,
    label: String = "播放全部",
    pause: Boolean = false,
    onClick: () -> Unit,
) {
    if (filled) {
        val colors = MaterialTheme.colorScheme
        val foreground = if (enabled) colors.onPrimary else TextMuted
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            color = if (enabled) colors.primary else MeloraAppearance.softFill,
            modifier = modifier.heightIn(min = 40.dp),
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null,
                    tint = foreground, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = foreground, maxLines = 1)
            }
        }
        return
    }
    val color = if (enabled) BrandBlue else TextMuted
    ChromeActionSurface(onClick = onClick, shape = RoundedCornerShape(16.dp), modifier = modifier, enabled = enabled) {
        Row(Modifier.padding(contentPadding), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = color, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(3.dp))
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
        }
    }
}

/** 用窗口方向判断横屏，避免输入法或播放条压低竖屏正文后误切布局。 */
@Composable
internal fun useLandscapeDetailActions(width: Dp): Boolean {
    val window = LocalWindowInfo.current.containerSize
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    return window.width > window.height && currentWindowLayout() == WindowLayout.Compact &&
        width >= 360.dp + 156.dp * (scale - 1f)
}

@Composable
internal fun LandscapeDetailActions(
    canPlay: Boolean,
    favorite: Boolean,
    onFavorite: (() -> Unit)?,
    onSelect: () -> Unit,
    onPlay: () -> Unit,
    playLabel: String = "播放全部",
    pause: Boolean = false,
    loading: Boolean = false,
    selectionEnabled: Boolean = canPlay,
) {
    IconButton(
        onClick = { onFavorite?.invoke() }, enabled = onFavorite != null && !loading,
        modifier = Modifier.size(44.dp),
    ) {
        Icon(
            MeloraIcons.favorite(favorite), if (favorite) "取消收藏" else "收藏",
            tint = when {
                onFavorite == null || loading -> TextMuted
                favorite -> MeloraAppearance.accent
                else -> TextSub
            },
            modifier = Modifier.size(19.dp),
        )
    }
    SongSelectionButton(onSelect, Modifier.size(44.dp), enabled = selectionEnabled && !loading)
    PlayAllPill(
        modifier = Modifier.padding(start = 4.dp, end = 8.dp),
        enabled = canPlay && !loading, label = playLabel, pause = pause, onClick = onPlay,
    )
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
    coverKind: CoverKind = CoverKind.Song,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 76.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (artist) {
            var failed by remember(image) { mutableStateOf(false) }
            Box(Modifier.size(64.dp).clip(CircleShape).background(MeloraAppearance.softFill), contentAlignment = Alignment.Center) {
                if (image.isNullOrBlank() || failed) {
                    Icon(DuotoneIcons.Account, null, tint = MeloraAppearance.textMuted, modifier = Modifier.size(32.dp))
                } else {
                    AsyncImage(
                        model = image, contentDescription = null, contentScale = ContentScale.Crop,
                        onError = { failed = true }, modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else SongArtwork(image, Modifier.size(64.dp), cornerRadius = 12, kind = coverKind)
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
    coverKind: CoverKind = CoverKind.Song,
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
                Icon(DuotoneIcons.Account, null, tint = MeloraAppearance.textMuted, modifier = Modifier.size(size * 0.44f))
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
            SongArtwork(image, Modifier.fillMaxSize(), cornerRadius = cornerRadius, kind = coverKind)
        }
    }
}

@Composable
internal fun CollectionBannerActions(
    enabled: Boolean,
    playLabel: String,
    pause: Boolean,
    onPlay: () -> Unit,
    favorite: Boolean,
    favoriteLabel: String,
    allowFavorite: Boolean,
    onFavorite: () -> Unit,
    book: Boolean,
    tools: @Composable RowScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val withLabel = !book && maxWidth >= 490.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayAllPill(enabled = enabled, filled = true, label = playLabel, pause = pause, onClick = onPlay)
            Surface(
                onClick = onFavorite, enabled = allowFavorite, shape = CircleShape,
                color = if (book) Color.Transparent else MeloraAppearance.softFill,
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                val tint = when {
                    !allowFavorite -> TextMuted
                    favorite -> MeloraAppearance.accent
                    else -> TextSub
                }
                Row(
                    Modifier.padding(horizontal = if (withLabel) 14.dp else 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(MeloraIcons.favorite(favorite),
                        if (favorite) "取消收藏" else "收藏", tint = tint, modifier = Modifier.size(18.dp))
                    if (withLabel) {
                        Spacer(Modifier.width(5.dp))
                        Text(if (favorite) "已收藏" else favoriteLabel, fontSize = 14.sp,
                            fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
                    }
                }
            }
            tools()
        }
    }
}

/** 集合信息区共用的播放和收藏动作，批量选择可放在列表工具栏上。 */
@Composable
internal fun CollectionShowcaseActions(
    canPlay: Boolean,
    favorite: Boolean,
    favoriteEnabled: Boolean,
    selectionActive: Boolean,
    onPlay: () -> Unit,
    onFavorite: (() -> Unit)?,
    onSelect: (() -> Unit)? = null,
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
                    MeloraIcons.favorite(favorite),
                    if (favorite) "取消收藏" else "收藏",
                    tint = if (favorite) MeloraAppearance.accent else MeloraAppearance.textSub,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        if (onSelect != null) {
            Surface(
                onClick = onSelect,
                enabled = activeBatch,
                shape = CircleShape,
                color = MeloraAppearance.softFill,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        MeloraIcons.MultiSelect,
                        "批量管理",
                        tint = if (activeBatch) MeloraAppearance.textSub else MeloraAppearance.textMuted,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }
    }
}

/** 详情页的队列身份必须与卡片/playBook 一致，否则无法识别“本集合正在播放”。 */
internal fun collectionQueueId(source: String, id: String, isBook: Boolean): String =
    (if (isBook) bookAlbumRef(source, id)?.queueId else null) ?: "playlist.$source.$id"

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

internal data class QueuePlayback(
    val active: Boolean,
    val playing: Boolean,
    val loading: Boolean,
    val tracks: List<UiTrack>,
)

/** 只订阅当前卡片或详情页所用的队列状态。 */
@Composable
internal fun rememberQueuePlayback(queueId: String, includeTracks: Boolean = false): QueuePlayback {
    fun project(state: PlayerUiState): QueuePlayback {
        val active = state.queueId == queueId
        return QueuePlayback(
            active, active && state.playing, !active && state.pendingQueueId == queueId,
            if (active && includeTracks) state.queue else emptyList(),
        )
    }
    val initial = remember(queueId, includeTracks) { project(PlaybackController.state.value) }
    val flow = remember(queueId, includeTracks) { PlaybackController.state.map(::project).distinctUntilChanged() }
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
                        MeloraIcons.favorite(favorite),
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
