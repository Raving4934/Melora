package com.leyu.melora.ui.discover

import com.leyu.melora.ui.common.playlistGridItems
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.responsiveGridColumns
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.common.LoadMoreOnScroll
import com.leyu.melora.ui.common.ShimmerBox
import com.leyu.melora.ui.common.LoadingState
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val TextMain: Color get() = MeloraAppearance.textMain
internal val TextSub: Color get() = MeloraAppearance.textSub
internal val CardBg: Color get() = MeloraAppearance.card
internal val BrandBlue: Color get() = MeloraAppearance.brand
internal val DividerSoft: Color get() = MeloraAppearance.divider

// 窄屏推荐条的卡片尺寸与横向滚动间距。
internal const val DISCOVER_TOP_CARD_HEIGHT_DP = 175
internal const val DISCOVER_TOP_PRIMARY_CARD_WIDTH_DP = 138
internal const val DISCOVER_TOP_STACK_WIDTH_DP = 116
internal const val DISCOVER_TOP_HORIZONTAL_GAP_DP = 10
internal const val DISCOVER_TOP_STACK_GAP_DP = 9

internal fun discoverStackCardHeightDp(): Int =
    (DISCOVER_TOP_CARD_HEIGHT_DP - DISCOVER_TOP_STACK_GAP_DP) / 2

internal const val DISCOVER_PLAYLIST_COLUMNS = 6
internal val DiscoverPlaylistCardWidth = 136.dp
internal val DiscoverPlaylistGap = 12.dp

internal fun usesWideDiscoverLayout(contentWidth: Dp, windowWidth: Dp, windowHeight: Dp): Boolean =
    windowWidth > windowHeight && windowHeight >= 600.dp &&
        contentWidth >= DiscoverPlaylistCardWidth * DISCOVER_PLAYLIST_COLUMNS +
            DiscoverPlaylistGap * (DISCOVER_PLAYLIST_COLUMNS - 1)

// 推荐歌单加载占位和成品卡片共用宽度及方形比例。
@Composable
internal fun SkeletonDiscoverPlaylistCard(width: Dp) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = CardBg,
        modifier = Modifier.width(width),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(18.dp)),
        ) {
            ShimmerBox(Modifier.fillMaxSize(), cornerRadius = 18.dp)
        }
    }
}

// 发现页推荐位详情页描述（每日推荐/猜你喜欢/新歌推荐 30 首）
internal data class DiscoverSongs(
    val title: String,
    val subtitle: String,
    val source: String,
    val queueId: String,
    val cacheKey: String,
)

internal const val MILLION_PLAYLISTS_CACHE_KEY = "discover.million.playlists"

/** 一份快照同时保存内容与游标，重入后不能拿第N页的列表配第1页游标。 */
internal data class MillionPlaylistsSnapshot(
    val items: List<OnlinePlaylist>,
    val page: Int,
    val hasMore: Boolean,
)

internal fun millionPlaylistsSnapshot(
    previous: MillionPlaylistsSnapshot?,
    received: List<OnlinePlaylist>,
    page: Int,
): MillionPlaylistsSnapshot {
    val eligible = received.filter { it.playNum >= 1_000_000L }
    return MillionPlaylistsSnapshot(
        items = if (previous == null) eligible else (previous.items + eligible).distinctBy { "${it.source}_${it.id}" },
        page = page,
        hasMore = eligible.isNotEmpty() && page < 6,
    )
}

// 百万热播：保留原百万门槛及6页上限；热重入不清空，过期时保留内容刷新。
@Composable
internal fun MillionPlaylistsPage(
    onBack: () -> Unit,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val scrollToTop = rememberFastScrollToTop(listState)
    BackHandler(onBack = onBack)
    var snapshot by remember {
        mutableStateOf(OnlineCache.peek<MillionPlaylistsSnapshot>(MILLION_PLAYLISTS_CACHE_KEY))
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val items = snapshot?.items.orEmpty()
    val hasMore = snapshot?.hasMore == true

    fun load(targetPage: Int, append: Boolean) {
        if (loading || (append && (!hasMore || targetPage > 6))) return
        loading = true
        error = null
        scope.launch {
            try {
                runCatchingCancellable {
                    OnlineRepository.playlists(context, "kw", "hot", "", targetPage).list
                }.onSuccess { list ->
                    snapshot = millionPlaylistsSnapshot(if (append) snapshot else null, list, targetPage)
                    OnlineCache.put(MILLION_PLAYLISTS_CACHE_KEY, checkNotNull(snapshot))
                    error = null
                }.onFailure { if (items.isEmpty()) error = it.message ?: "加载失败" }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        val fresh = OnlineCache.get<MillionPlaylistsSnapshot>(MILLION_PLAYLISTS_CACHE_KEY, OnlineCache.CATALOG_TTL_MS)
        if (fresh != null) snapshot = fresh else load(1, append = false)
    }
    // 不让短请求在推页途中闪出整屏骨架；慢请求才出现反馈，不延迟网络与内容交付。
    var showLoading by remember { mutableStateOf(false) }
    val waitingForFirstPage = snapshot == null && error == null
    LaunchedEffect(waitingForFirstPage) {
        showLoading = false
        if (waitingForFirstPage) {
            delay(300)
            showLoading = true
        }
    }
    val contentAlpha = animateFloatAsState(
        targetValue = if (snapshot == null) 0f else 1f,
        animationSpec = tween(180),
        label = "millionFirstContent",
    )

    ChromeScaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MeloraAppearance.canvas,
        expectedTopBarHeight = 64.dp,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .background(chromeHeaderColor())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "返回",
                        tint = MeloraAppearance.textMain,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(64.dp)
                        .titleScrollToTop(scrollToTop),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("百万热播", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("真实播放量 ≥ 100 万的平台歌单", fontSize = 11.sp, color = TextSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            val columns = responsiveGridColumns(maxWidth)
            when {
                waitingForFirstPage -> if (showLoading) LoadingState(
                    text = "正在加载歌单…",
                    modifier = Modifier.fillMaxSize().padding(top = LocalChromeTopInset.current),
                )
                error != null && items.isEmpty() -> ErrorState(
                    error!!,
                    onRetry = { load(1, append = false) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = LocalChromeTopInset.current),
                )
                items.isEmpty() -> EmptyState(
                    "暂时没有百万播放量级歌单",
                    Modifier
                        .fillMaxSize()
                        .padding(top = LocalChromeTopInset.current),
                )
                else -> {
                    val footerKey = "more:${items.size}"
                    LoadMoreOnScroll(
                        listState = listState,
                        enabled = hasMore,
                        loading = loading,
                        contentCount = items.size,
                        footerKey = footerKey,
                        onLoadMore = { load(checkNotNull(snapshot).page + 1, append = true) },
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha.value },
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                    ) {
                        playlistGridItems(items, columns, onOpen = onOpen)
                        if (hasMore) {
                            item(key = footerKey) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (loading) "正在加载…" else "上滑加载更多",
                                        fontSize = 13.sp,
                                        color = BrandBlue,
                                        modifier = Modifier.clickable(enabled = !loading) {
                                            load(checkNotNull(snapshot).page + 1, append = true)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// 每日推荐卡片 (对齐参考图：醒目金黄日期角标 + 封面图 + 底部暗影遮罩 + 播放小三角)
@Composable
internal fun DailyRecommendCard(
    day: String,
    month: String,
    subtitle: String,
    loading: Boolean,
    artwork: String?,
    queueId: String,
    onPlay: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF1C1C20),
        shadowElevation = 0.dp,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.height(DISCOVER_TOP_CARD_HEIGHT_DP.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 背景封面底图（关闭单曲封面或未加载时不显示占位图）
            if (artwork != null) {
                SongArtwork(
                    url = artwork,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 18,
                )
            }

            // 底部暗色渐变遮罩
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(116.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.40f to Color(0x730B0B0D),
                            0.75f to Color(0xC80B0B0D),
                            1f to Color(0xEB0B0B0D),
                        ),
                    ),
            )

            // 左上角醒目金黄色日历胶囊 (严格对齐参考图)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFFFFD600), // Vibrant Golden Yellow
                modifier = Modifier
                    .padding(10.dp)
                    // 字号变化可以扩展，日/月内容变化不能改变徽块宽度。
                    .width(with(LocalDensity.current) { 26.sp.toDp() } + 16.dp)
                    .heightIn(min = with(LocalDensity.current) { 28.sp.toDp() } + 6.dp)
                    .align(Alignment.TopStart),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = day,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Black,
                        color = Color(0xFF111827),
                        lineHeight = 18.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = month,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF111827),
                        lineHeight = 10.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // 底部文字与播放钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "每日推荐",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RecommendationSubtitle(subtitle, loading)
                }

                // 右下角纯白播放钮：直放该推荐队列，播放中自动切暂停
                CardPlayButton(
                    queueId = queueId,
                    onPlay = onPlay,
                    size = 24.dp,
                    iconSize = 22.dp,
                    background = Color.Transparent,
                )
            }
        }
    }
}

// 猜你喜欢卡片 (对齐参考图：封面图 + 底部暗影遮罩 + 标题与副标 + 播放小三角)
@Composable
internal fun GuessYouLikeCard(
    subtitle: String,
    loading: Boolean,
    artwork: String?,
    queueId: String,
    onPlay: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF1C1C20),
        shadowElevation = 0.dp,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.height(DISCOVER_TOP_CARD_HEIGHT_DP.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 背景封面底图（关闭单曲封面或未加载时不显示占位图）
            if (artwork != null) {
                SongArtwork(
                    url = artwork,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 18,
                )
            }

            // 底部暗色渐变遮罩
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(116.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.40f to Color(0x730B0B0D),
                            0.75f to Color(0xC80B0B0D),
                            1f to Color(0xEB0B0B0D),
                        ),
                    ),
            )

            // 底部文字与播放钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "猜你喜欢",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RecommendationSubtitle(subtitle, loading)
                }

                // 右下角纯白播放钮：直放该推荐队列，播放中自动切暂停
                CardPlayButton(
                    queueId = queueId,
                    onPlay = onPlay,
                    size = 24.dp,
                    iconSize = 22.dp,
                    background = Color.Transparent,
                )
            }
        }
    }
}

@Composable
internal fun WatermarkGradientCard(
    title: String,
    icon: ImageVector,
    gradient: Brush,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    titleMaxLines: Int = 1,
    titleBreakAfter: Int? = null,
) {
    val eInk = MeloraAppearance.isEInk
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (eInk) MeloraAppearance.card else Color.Transparent,
        border = if (eInk) MeloraAppearance.cardBorder else null,
        modifier = modifier.fillMaxWidth(),
    ) {
        val background = if (eInk) Modifier else Modifier.background(gradient)
        Box(Modifier.fillMaxSize().then(background)) {
            if (!eInk) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.20f),
                    modifier = Modifier
                        .size(72.dp)
                        .align(Alignment.BottomEnd)
                        .offset(x = 12.dp, y = 12.dp),
                )
            }
            val titleStyle = LocalTextStyle.current.copy(
                fontSize = if (compact) 13.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                color = if (eInk) MeloraAppearance.textMain else Color.White,
            ).let { if (titleMaxLines > 1) it.copy(lineBreak = LineBreak.Heading, lineHeight = 20.sp) else it }
            val titleModifier = Modifier.fillMaxWidth()
                .align(if (compact) Alignment.CenterStart else Alignment.TopStart)
                .then(if (compact) Modifier.padding(horizontal = 8.dp) else Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp))
            val label = remember(title) { AnnotatedString(title) }
            val drawTitle: @Composable (AnnotatedString, Modifier) -> Unit = { text, modifier ->
                Text(text, modifier, style = titleStyle, maxLines = titleMaxLines,
                    softWrap = titleMaxLines > 1, overflow = TextOverflow.Ellipsis)
            }
            if (titleBreakAfter == null) {
                drawTitle(label, titleModifier)
            } else {
                BoxWithConstraints(titleModifier) {
                    val textMeasurer = rememberTextMeasurer()
                    val singleLineWidth = textMeasurer.measure(label, titleStyle, softWrap = false, maxLines = 1).size.width
                    val resolved = if (singleLineWidth <= constraints.maxWidth) label else {
                        // 段落边界控制视觉断行，同时保留完整的无障碍标题。
                        val split = remember(title, titleBreakAfter) {
                            buildAnnotatedString {
                                append(title)
                                addStyle(ParagraphStyle(), 0, titleBreakAfter)
                            }
                        }
                        val layout = textMeasurer.measure(split, titleStyle, maxLines = titleMaxLines,
                            constraints = Constraints(maxWidth = constraints.maxWidth))
                        if (layout.hasVisualOverflow) label else split
                    }
                    drawTitle(resolved, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** loading/成功/失败共用同一文字行槽，先返回的推荐内容不会使标题和播放按钮跳位。 */
@Composable
private fun RecommendationSubtitle(text: String, loading: Boolean) {
    val lineHeight = with(LocalDensity.current) { 24.sp.toDp() }
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 1.dp).height(lineHeight),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = if (loading) "加载中…" else text,
            fontSize = 11.sp,
            lineHeight = 24.sp,
            color = Color.White.copy(alpha = if (loading) 0.58f else 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}
