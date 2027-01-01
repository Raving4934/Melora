package com.leyu.melora.ui.player

import com.leyu.melora.ui.common.contentPressFeedback
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.ChromeBackButton
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.LocalPageActive

import com.leyu.melora.playback.LyricsUiConfig

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import com.leyu.melora.ui.audiobook.BookAuthorPage
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.SheetActionDivider
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.R
import com.leyu.melora.playback.AudioSpecification

import org.json.JSONObject
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.ExperimentalHazeApi
import androidx.compose.ui.draw.alpha
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.AlbumProfile
import com.leyu.melora.playback.sdk.ArtistProfile
import com.leyu.melora.playback.sdk.CatalogMetadata
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.common.ChromeFloatingBar
import com.leyu.melora.ui.common.playlistControlsPinned
import com.leyu.melora.ui.common.LoadMoreFooter
import com.leyu.melora.ui.common.loadMoreOnScroll
import com.leyu.melora.ui.common.PlaylistControlsHeight
import com.leyu.melora.ui.common.SongBatchActionsBar
import com.leyu.melora.ui.common.SongSelectionTopBar
import com.leyu.melora.ui.common.SongSelectionState
import com.leyu.melora.ui.common.CollectionActionsRow
import com.leyu.melora.ui.common.LandscapeDetailActions
import com.leyu.melora.ui.common.useLandscapeDetailActions
import com.leyu.melora.ui.common.CollectionInfoHeader
import com.leyu.melora.ui.common.MeloraSheetHandle
import com.leyu.melora.ui.common.albumHeaderCopy
import com.leyu.melora.ui.common.artistHeaderCopy
import com.leyu.melora.ui.common.componentHeadersBlurred
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.theme.DarkGlass
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.SheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import com.leyu.melora.ui.theme.meloraSwitchColors
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.stableSystemTopInset
import com.leyu.melora.ui.common.chromeContentPadding
import androidx.compose.runtime.State
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import com.leyu.melora.ui.common.rememberDesktopLyricsToggle
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.GraphicEq
import com.leyu.melora.playback.SoundTuning
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.PlaybackSignalKey
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import com.leyu.melora.ui.settings.GraphicEqualizer
import com.leyu.melora.ui.settings.GraphicEqualizerInset
import com.leyu.melora.ui.settings.GraphicEqualizerLayout
import com.leyu.melora.ui.settings.graphicEqualizerLayout
import com.leyu.melora.ui.settings.graphicEqGainLabel
import com.leyu.melora.playback.bookAlbumRef
import com.leyu.melora.playback.MAX_PLAYBACK_SPEED
import com.leyu.melora.playback.MIN_PLAYBACK_SPEED
import com.leyu.melora.playback.PLAYBACK_SPEED_STEP
import com.leyu.melora.playback.normalizePlaybackSpeed
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.EmptyState
import com.leyu.melora.ui.common.ErrorState
import com.leyu.melora.ui.common.OnlineSongRow
import com.leyu.melora.ui.common.rememberFastScrollToTop
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.common.CollectionHeroArtwork
import com.leyu.melora.ui.common.CollectionTwoPane
import com.leyu.melora.ui.common.CollectionShowcaseActions
import com.leyu.melora.ui.common.rememberSkeletonVisible
import com.leyu.melora.ui.common.trackSkeleton
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.UnderlinedTabLabel
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.toUiTracks
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.common.PlaylistDetailContent
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch


/** 盘面仍有一部分可见时继续换碟，只有停稳的封面才能参与收起转场。 */
internal data class PlayerPageVisual(
    val isLight: Boolean,
    val artworkVisible: Boolean = true,
    val canShareArtwork: Boolean = true,
    val blocksCollapse: Boolean = false,
)

// VerticalPager Page 0: 全屏播放页
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullPlayerPageContent(
    miniLyricsEnabled: Boolean,
    state: PlayerUiState,
    sampledPosition: State<Long>,
    immersive: Boolean,
    onImmersiveChange: (Boolean) -> Unit,
    detailTarget: FullPlayerDetailTarget?,
    onDetailChange: (FullPlayerDetailTarget?) -> Unit,
    lyricPosition: androidx.compose.runtime.State<Long>,
    motionEnabled: Boolean,
    lyricFrame: androidx.compose.runtime.State<com.leyu.melora.playback.LyricFrame>,
    lyricLines: List<LyricLine>,
    onOpenQueue: () -> Unit,
    onCloseQueue: () -> Unit,
    queuePagerState: PagerState,
    onArtworkPositioned: (LayoutCoordinates) -> Unit,
    artworkAlpha: () -> Float,
    playerArtwork: PlayerArtwork,
    coverStyle: PlayerCoverStyle,
    artworkRotation: () -> Float,
    onPageVisualChanged: (PlayerPageVisual) -> Unit,
    modifier: Modifier = Modifier,
    diffusionEnabled: Boolean = false,
    onDetailCoveredChange: (Boolean) -> Unit = {},
    lyricSource: String? = null,
    recordChange: VinylRecordChange? = null,
    fluidMotion: FluidMotion? = null,
    isVisible: Boolean = true,
    isCollapsed: Boolean = false,
    onCollapse: () -> Unit = {},
    miniLyricMotionEnabled: Boolean = motionEnabled,
    queueMotionEnabled: Boolean = motionEnabled,
    queueGestureActive: Boolean = LocalPageActive.current,
    onSeek: (Long) -> Unit = { PlaybackController.seekTo(it) },
    onPrevious: () -> Unit = { PlaybackController.previous() },
    onNext: () -> Unit = { PlaybackController.next() },
) {
    val track = state.current
    val autoSwitch by MeloraSettings.autoSwitchSource.collectAsStateWithLifecycle()
    val playbackSource = playbackSourceInfo(state, autoSwitch)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val playerColors = LocalPlayerColors.current
    val immersion = animateFloatAsState(
        if (immersive) 1f else 0f,
        if (motionEnabled) spring(dampingRatio = 1f, stiffness = 220f) else snap(),
        label = "playerImmersion",
    )

    // 保存业务页面而非Pager位置：宽屏只显示歌词、信息，窄屏保留原来的三页。
    var selectedPage by rememberSaveable { mutableIntStateOf(1) }

    // 弹窗状态管理
    val lyricsConfig by MeloraSettings.playerLyrics.collectAsStateWithLifecycle()
    var showTimerSettings by rememberSaveable { mutableStateOf(false) }
    // 操作面向点击更多时的歌曲，换曲不替换已打开的歌单选择目标。
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }
    var showAudioEffects by remember { mutableStateOf(false) }
    var showAudioSignal by remember(track?.audioUid, state.currentIndex) { mutableStateOf(false) }
    var showCoverPicker by remember { mutableStateOf(false) }
    var showLyricsSource by remember(track?.audioUid, isVisible, isCollapsed) { mutableStateOf(false) }
    LaunchedEffect(isVisible, isCollapsed) {
        if (!isVisible || isCollapsed) {
            showCoverPicker = false
            showAudioSignal = false
        }
    }
    // 音乐聚合页保留旧详情；听书专辑统一进入公共目录页。
    var pendingBookCollection by remember(isCollapsed, immersive, track?.audioUid) { mutableStateOf<SongsCollection?>(null) }
    LaunchedEffect(pendingBookCollection) {
        val pending = pendingBookCollection ?: return@LaunchedEffect
        val destination = runCatchingCancellable {
            playerAlbumDestination(pending, emptyList()) ?: if (pending.source == "kw") {
                playerAlbumDestination(pending, KwBookApi.search(pending.albumName ?: pending.keyword, 1).items)
            } else null
        }.getOrNull()
        if (pendingBookCollection == pending) {
            pendingBookCollection = null
            if (destination != null) onDetailChange(destination)
            else Toast.makeText(context, "未能找到对应的有声专辑", Toast.LENGTH_SHORT).show()
        }
    }

    // 音效预设与歌词由全局设置/播放层统一提供，切换歌曲不会丢失。
    val audioEffectState by AudioEffects.state.collectAsStateWithLifecycle()

    LaunchedEffect(immersive) { if (immersive) queuePagerState.scrollToPage(0) }

    // 聚合页与“我的列表”复用，跟随App主题；返回后恢复播放器自己的主题。
    val hasDetail = detailTarget != null
    val pageIsLight = playerPageIsLight(hasDetail, playerColors.isDark, MeloraAppearance.isDark)
    DetailPageHost(
        target = detailTarget,
        modifier = modifier,
        onCoveredChange = onDetailCoveredChange,
        contentKey = { target -> when (target) {
            is FullPlayerDetailTarget.Collection -> "collection:${target.value.source}:${target.value.keyword}:${target.value.title}"
            is FullPlayerDetailTarget.Playlist -> "playlist:${target.value.source}:${target.value.id}"
        } },
        detail = { target ->
            val onBack = { onDetailChange(null) }
            when (target) {
                is FullPlayerDetailTarget.Collection -> SongsCollectionPage(
                    collection = target.value,
                    onBack = onBack,
                    standalone = true,
                )
                is FullPlayerDetailTarget.Playlist -> PlaylistDetailContent(
                    playlist = target.value,
                    onBack = onBack,
                    emptyHint = "该有声专辑暂无可播放音频",
                    standalone = true,
                )
            }
        },
    ) {
    val anchors = remember { LandscapeArtworkAnchors() }
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().onPlaced { anchors.root = it },
    ) {
        val expandedLayout = playerUsesExpandedLayout(maxWidth.value, maxHeight.value)
        val compactLandscape = playerUsesCompactLandscape(maxWidth.value, maxHeight.value)
        val twoPanes = expandedLayout || compactLandscape
        val compactControlsScroll = rememberScrollState()
        val compactLandscapeNormal = compactLandscape && !immersive
        val expandedNormal = expandedLayout && !immersive
        val landscapeImmersivePager = twoPanes && immersive
        val splitTwoPages = expandedNormal || compactLandscapeNormal
        val pages = remember(splitTwoPages) { if (splitTwoPages) listOf(2, 0) else listOf(0, 1, 2) }
        // 只保存 selectedPage；分页索引与页数只在当前布局中有效。
        val coverPagerState = remember(pages) {
            val targetPage = when {
                hasDetail -> 0
                landscapeImmersivePager -> 1
                else -> selectedPage
            }
            PagerState(currentPage = pages.indexOf(targetPage).coerceAtLeast(0), pageCount = { pages.size })
        }
        val currentPage = pages[coverPagerState.currentPage]
        val compactQueueOpen = compactLandscape && queuePagerState.targetPage == 1
        val coverPageVisible = expandedNormal || compactLandscapeNormal || currentPage == 1
        val largePortrait = !twoPanes && maxWidth >= 600.dp
        val portraitStageModifier = if (largePortrait) Modifier.widthIn(max = LargePortraitPlayerStageWidth) else Modifier
        val coverPageIndex = pages.indexOf(1)
        val awayFromCover by remember(coverPagerState, coverPageIndex) {
            derivedStateOf {
                if (coverPageIndex < 0) 1f
                else abs((coverPagerState.currentPage + coverPagerState.currentPageOffsetFraction) - coverPageIndex)
                    .coerceIn(0f, 1f)
            }
        }
        LaunchedEffect(coverPagerState, isCollapsed, landscapeImmersivePager) {
            if (isCollapsed) {
                // 信息页只保留到完全收起。双栏左侧已有封面，右侧回到歌词，仍按封面页记忆。
                if (selectedPage == 0 || pages[coverPagerState.targetPage] == 0) {
                    selectedPage = 1
                    coverPagerState.scrollToPage(coverPageIndex.coerceAtLeast(0))
                }
                return@LaunchedEffect
            }
            // 横屏用歌词补齐缺失的封面页，沉浸态也有自己的初始页。只记住后续实际停稳的分页。
            if (!landscapeImmersivePager) snapshotFlow { coverPagerState.settledPage }.drop(1).collect { selectedPage = pages[it] }
        }
        val eInk = MeloraAppearance.isEInk
        val animatePaging = !eInk && rememberPlayerMotionScale() > 0f
        fun selectReadingTab(index: Int) {
            if (coverPagerState.settledPage == index) selectedPage = pages[index]
            scope.launch {
                if (animatePaging) coverPagerState.animateScrollToPage(index, animationSpec = PlayerPageSnapSpec)
                else coverPagerState.scrollToPage(index)
            }
        }
        LaunchedEffect(track?.audioUid, currentPage, expandedNormal, compactLandscapeNormal, isVisible) {
            if (isVisible && coverPageVisible) PlaybackController.ensureCurrentArtwork()
        }
        // 播放分页是同级视图，不消费返回；仅沉浸态先退出，再由外层收起播放器。
        BackHandler(enabled = isVisible && immersive) { onImmersiveChange(false) }
        val artworkVisible by remember(coverPagerState) {
            derivedStateOf { splitTwoPages || awayFromCover < 1f }
        }
        val visual = PlayerPageVisual(
            isLight = pageIsLight,
            artworkVisible = artworkVisible,
            canShareArtwork = !immersive && !hasDetail && coverPageVisible &&
                (splitTwoPages || !coverPagerState.isScrollInProgress),
            // 宽屏封面区允许下拉；右侧阅读区在自己的边界消费剩余滚动。
            blocksCollapse = hasDetail || (!splitTwoPages && currentPage == 2),
        )
        LaunchedEffect(visual) { onPageVisualChanged(visual) }
        val stageLyricsMode = immersive && twoPanes
        val lyricsPageIndex = pages.indexOf(2)
        val stagePageFraction by remember(coverPagerState, lyricsPageIndex) {
            derivedStateOf {
                if (lyricsPageIndex < 0) 0f
                else (1f - abs((coverPagerState.currentPage + coverPagerState.currentPageOffsetFraction) - lyricsPageIndex))
                    .coerceIn(0f, 1f)
            }
        }
        val showWatermark by remember(immersion) { derivedStateOf { immersion.value > 0f } }
        // 播放画布没有输入框。键盘由编辑页/弹窗避让，不能把上一个窗口的 IME 高度带回播放器。
        val hideStatusBar by MeloraSettings.hideStatusBar.collectAsStateWithLifecycle()
        val permanentInsets = WindowInsets.displayCutout.union(WindowInsets.captionBar)
        val withNavigation = permanentInsets.union(WindowInsets.navigationBarsIgnoringVisibility)
        val normalInsets = if (hideStatusBar) withNavigation else withNavigation.union(WindowInsets(top = stableSystemTopInset()))
        val normalPadding = normalInsets.asPaddingValues()
        // 单栏按普通态安全高度决定是否合并两排播放键，保持进入沉浸和切换预览时的控制区端点不变。
        // 标题与海报均需两行，空间不足时曲名只在顶部保留一次，三页仍共享同一可滑动区域。
        val normalHeight = maxHeight - normalPadding.calculateTopPadding() - normalPadding.calculateBottomPadding()
        val direction = LocalLayoutDirection.current
        val normalWidth = maxWidth - normalPadding.calculateLeftPadding(direction) - normalPadding.calculateRightPadding(direction)
        val compactPortrait = !twoPanes && with(LocalDensity.current) {
            val header = 26.dp + maxOf(48.dp, 44.sp.toDp() + 2.dp)
            val transport = 150.dp + 24.sp.toDp()
            // 海报至少留一个预览封面和两行文字。大字号可借用部分封面空间。
            val posterMinimum = maxOf(120.dp + 47.dp, 88.dp + 47.sp.toDp()) + 24.dp
            normalHeight < header + transport + posterMinimum
        }
        val compactControls = compactLandscapeNormal || compactPortrait
        // 窄窗优先保留两排易点按的控件，矮窗才把播放键合并到一排。
        val sharedTransport = if (compactPortrait) {
            val minHeight = if (normalWidth < 300.dp) 290.dp else 390.dp
            normalHeight < minHeight + with(LocalDensity.current) { 44.sp.toDp() - 44.dp }
        } else !immersive && playerUsesSharedTransport(maxWidth.value, maxHeight.value)
        val compactChrome = compactPortrait || sharedTransport
        val posterMode = !miniLyricsEnabled && !twoPanes && !compactPortrait
        val poster = if (posterMode) rememberHeadingLayout(poster = true) else null
        // 系统栏临时浮现不改变版心。边距只跟随主动进出沉浸的同一个进度。
        val playerInsets = (if (immersive) permanentInsets else withNavigation)
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        val playerTopInset = normalPadding.calculateTopPadding() * (1f - immersion.value)
        val immersiveBottom = permanentInsets.asPaddingValues().calculateBottomPadding()
        // 竖屏保持纯净；横屏普通页和封面沉浸展示歌名纹理，滑到第3页剧场歌词时平滑让位给两侧流动大字。
        if (!MeloraAppearance.isEInk && maxWidth > maxHeight && showWatermark) ImmersiveTitleWatermark(
            title = track?.title.orEmpty(), immersion = immersion,
            playing = state.positionAdvancing, motionEnabled = motionEnabled && isVisible,
            modifier = Modifier.fillMaxSize()
                .graphicsLayer { alpha = if (stageLyricsMode) 1f - stagePageFraction else 1f }
                .testTag("immersive-title-watermark"),
        )
        val compactPaneGap = if (sharedTransport) 0.dp else 20.dp
        val compactReadingInset = if (sharedTransport) 14.dp else 18.dp
        val compactTopInset = compactLandscapeTopInsetDp(playerTopInset.value, maxHeight.value).dp
        val compactHeading = if (compactControls) rememberHeadingLayout(compact = true, shared = compactChrome) else null
        // 时间是单行小字。保留常规行高，大字号按时间文字自身缩放，避免继承正文的额外留白。
        val compactClockHeight = if (compactControls) with(LocalDensity.current) {
            maxOf(24.dp, 15.sp.toDp())
        } else 0.dp
        // 先给双行标题、设备按钮、控制区和间隔留位。矮窗和大字号优先让出外边距。
        val extraHeight = if (compactHeading != null && !compactChrome) {
            val minimumHeight = compactHeading.height + 48.dp + 8.dp + 116.dp + compactClockHeight
            (maxHeight - compactTopInset - normalPadding.calculateBottomPadding() - minimumHeight).coerceAtLeast(0.dp)
        } else 0.dp
        // 剩余高度最多用一半做外边距，给实际字形和控件之间的间距留出余量。
        val compactPadding = (extraHeight / 2).coerceAtMost(20.dp)
        val transportGap = if (compactControls) {
            ((extraHeight - compactPadding) / 6).coerceIn(2.dp, 8.dp)
        } else 4.dp
        val compactWidth = if (compactLandscapeNormal) with(LocalDensity.current) {
            val systemPadding = (playerInsets.getLeft(this, direction) + playerInsets.getRight(this, direction)).toDp()
            maxWidth - systemPadding - compactPaneGap
        } else 0.dp
        // 窄窗尽量让五个 40dp 按钮保持一行，阅读栏仍留出一半以上的宽度。
        val compactControlsWeight = when {
            sharedTransport -> 0.40f
            compactWidth > 0.dp -> (228.dp / compactWidth).coerceIn(0.44f, 0.48f)
            else -> 0.44f
        }
        val compactReadingWidth = compactWidth * (1f - compactControlsWeight)
        val compactEndInset = (compactReadingWidth - 320.dp).coerceIn(0.dp, compactPaneGap)
        val compactToolsInHeader = compactLandscapeNormal && with(LocalDensity.current) {
            val tabWidth = maxOf(CompactReadingTabMinWidth, CompactReadingTabSize.toDp() * 2)
            // 近方屏展开歌词工具时复用标签区域，普通横屏另外预留至少一个工具的宽度。
            val toolSpace = compactReadingWidth - compactEndInset - compactReadingInset * 2 -
                tabWidth * 2 - CompactReadingTabGap - CompactReadingBarHeight
            toolSpace >= (if (sharedTransport) 0.dp else 40.dp)
        }
        val pagePadding = when {
            compactLandscapeNormal -> PaddingValues(horizontal = compactReadingInset)
            compactLandscape -> PaddingValues(horizontal = 16.dp)
            expandedLayout -> PaddingValues(horizontal = 20.dp)
            else -> playerPaneContentPadding(twoPanes = false, controls = false)
        }
        val controlsPadding = if (compactPortrait && sharedTransport) {
            PaddingValues(horizontal = ((normalWidth - 48.dp * 7) / 2).coerceIn(6.dp, 22.dp))
        } else playerPaneContentPadding(twoPanes, controls = true)
        val heading: @Composable (Modifier) -> Unit = { headingModifier ->
            val title: @Composable (Modifier) -> Unit = { titleModifier ->
                PlayerHeading(
                    track = track,
                    layout = compactHeading ?: rememberHeadingLayout(),
                    animate = motionEnabled && !eInk,
                    modifier = titleModifier,
                )
            }
            val openDevice = { showSystemOutputSwitcher(context) }
            if (compactChrome) {
                Box(headingModifier.fillMaxWidth()) {
                    title(Modifier.fillMaxWidth())
                    Box(Modifier.align(Alignment.TopEnd)) {
                        CompactPlaybackDevice(onClick = openDevice, iconOnly = true)
                    }
                }
            } else if (compactLandscapeNormal) {
                Column(headingModifier.fillMaxWidth()) {
                    title(Modifier.fillMaxWidth())
                    CompactPlaybackDevice(onClick = openDevice)
                }
            } else {
                Row(
                    modifier = headingModifier.fillMaxWidth().padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val topTitleAlpha = if (posterMode) awayFromCover else 1f
                    title(
                        Modifier.weight(1f).graphicsLayer { alpha = topTitleAlpha }
                            .then(if (posterMode && awayFromCover < 0.5f) Modifier.clearAndSetSemantics {} else Modifier),
                    )
                    IconButton(onClick = openDevice, modifier = Modifier.offset(x = 13.dp)) {
                        Icon(
                            MeloraIcons.PlaybackDevice, contentDescription = "播放设备",
                            modifier = Modifier.size(22.dp), tint = FullPlayerTextMuted.copy(alpha = 1f),
                        )
                    }
                }
            }
        }
        var headingHeightPx by remember { mutableIntStateOf(0) }
        var transportHeightPx by remember { mutableIntStateOf(0) }
        val portraitCoverSpace = if (twoPanes) null else {
            val chromeHeight = with(LocalDensity.current) { (headingHeightPx + transportHeightPx).toDp() }
            PortraitCoverSpace(
                normal = (normalHeight - chromeHeight).coerceAtLeast(0.dp),
                immersive = (maxHeight - immersiveBottom).coerceAtLeast(0.dp),
                normalOrigin = normalPadding.calculateTopPadding() + with(LocalDensity.current) { headingHeightPx.toDp() },
            )
        }
        val centered = nowPlayingArtworkShape(coverStyle) == NowPlayingArtworkShape.Circle
        val roundness = animateFloatAsState(if (centered) 1f else 0f,
            if (motionEnabled) PlayerCoverMorphSpec else snap(), label = "coverLayout")
        var controlsVisible by remember(immersive) { mutableStateOf(false) }
        var controlInteraction by remember { mutableIntStateOf(0) }
        LaunchedEffect(immersive, isVisible, coverPageVisible, controlsVisible, controlInteraction, track?.audioUid) {
            if (!immersive || !isVisible || !coverPageVisible) controlsVisible = false
            else if (controlsVisible) { delay(3_000); controlsVisible = false }
        }
        val interact: () -> Unit = { controlsVisible = true; controlInteraction++ }
        val tapArtwork: () -> Unit = { if (immersive) interact() }
        val artworkActions = Modifier.combinedClickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
            onLongClickLabel = "选择封面类型", onLongClick = { showCoverPicker = true }, onClick = tapArtwork,
        )
        val artwork: @Composable BoxScope.(Int) -> Unit = { radius ->
            Box(Modifier.fillMaxSize().graphicsLayer {
                alpha = artworkAlpha()
                rotationX = -2f * immersion.value
                rotationY = 3f * immersion.value
                rotationZ = -0.5f * immersion.value
                cameraDistance = 16f * density
            }, contentAlignment = Alignment.Center) {
                val t = immersion.value
                val progress = rememberImmersiveProgress(lyricPosition, state.durationMs)
                if (!coverStyle.isFluid) {
                    ImmersiveCoverProgress(progress, immersion, roundness, Modifier.matchParentSize())
                }
                NowPlayingArtwork(
                    style = coverStyle,
                    modifier = Modifier.fillMaxSize().padding(6.dp * t)
                        .testTag("player-artwork")
                        .semantics { contentDescription = "${track?.title.orEmpty()}，${track?.artist.orEmpty()}" }
                        .onGloballyPositioned(onArtworkPositioned)
                        .graphicsLayer {
                            // 黑胶和流体外缘透明，不在整张画布叠加圆形投影。
                            val imageAlpha = playerArtwork.imageAlpha
                            val shadowAlpha = if (coverStyle == PlayerCoverStyle.Vinyl || coverStyle.isFluid || MeloraAppearance.isEInk) 0f else immersion.value.coerceIn(0f, 1f) * imageAlpha
                            shadowElevation = if (shadowAlpha > 0.005f) 14.dp.toPx() * (0.35f + 0.65f * shadowAlpha) else 0f
                            ambientShadowColor = Color.Black.copy(alpha = shadowAlpha)
                            spotShadowColor = Color.Black.copy(alpha = shadowAlpha)
                            shape = if (roundness.value >= 0.999f) CircleShape
                                else RoundedCornerShape((radius * (1f - roundness.value) + size.minDimension / (2f * density) * roundness.value).dp)
                        }
                        .then(
                            if (!playerArtwork.hasImage) {
                                Modifier
                            } else if (compactLandscape && !immersive && coverStyle == PlayerCoverStyle.Default) {
                                Modifier.border(0.6.dp, FullPlayerTextPrimary.copy(alpha = 0.08f * (1f - t)), RoundedCornerShape(16.dp))
                            } else if (MeloraAppearance.isEInk && coverStyle != PlayerCoverStyle.Vinyl && !coverStyle.isFluid) {
                                Modifier.border(1.dp, Color.Black, if (centered) CircleShape else RoundedCornerShape(radius.dp))
                            } else {
                                Modifier
                            },
                        )
                        .then(if (twoPanes) Modifier.semantics {
                            onClick { tapArtwork(); true }
                            onLongClick("选择封面类型") { showCoverPicker = true; true }
                        } else artworkActions),
                    cornerRadius = radius,
                    artwork = playerArtwork,
                    rotationDegrees = artworkRotation, motionEnabled = motionEnabled,
                    recordChange = recordChange,
                    fluidMotion = fluidMotion,
                    fluidOverlay = { lens ->
                        if (t > 0f) ImmersiveFluidProgress(lens, progress, immersion)
                    },
                )
            }
            val eInk = MeloraAppearance.isEInk
            AnimatedVisibility(
                visible = controlsVisible && immersive && isVisible && coverPageVisible,
                enter = if (eInk) EnterTransition.None else fadeIn(tween(120)),
                exit = if (eInk) ExitTransition.None else fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.Center).wrapContentWidth(unbounded = true),
            ) {
                ImmersivePlaybackControls(
                    playing = state.playing,
                    onPrevious = { interact(); PlaybackController.previous() },
                    onToggle = { interact(); PlaybackController.toggle() },
                    onNext = { interact(); PlaybackController.next() },
                    onExit = { onImmersiveChange(false) },
                )
            }
        }
        // 横屏分页承接手势，封面在分页外持续绘制，切换布局时保留已解码的图片和黑胶状态。
        val artworkAnchor = Modifier.onGloballyPositioned { anchors.update(it, immersive) }
            .clearAndSetSemantics {}.then(artworkActions)
        val currentCover by rememberUpdatedState<@Composable () -> Unit> {
            PlayerCoverPage(
                state = state, immersive = immersive, immersion = immersion,
                showTrackTime = !coverStyle.isFluid || !state.playing || controlsVisible,
                track = track, lyrics = lyricLines, compact = compactLandscape, lyricsInCover = !expandedLayout,
                largePortrait = largePortrait, compactPortrait = compactPortrait, portraitSpace = portraitCoverSpace,
                miniLyricsEnabled = miniLyricsEnabled, wordLiftEnabled = lyricsConfig.isWordLiftEnabled,
                poster = poster, roundness = roundness, centered = centered, twoPanes = twoPanes,
                artwork = { radius -> if (twoPanes) Spacer(Modifier.fillMaxSize().then(artworkAnchor)) else artwork(radius) },
                position = lyricPosition, frame = lyricFrame, motionEnabled = motionEnabled,
                miniLyricMotionEnabled = miniLyricMotionEnabled,
                onNavigateToLyrics = { selectReadingTab(pages.indexOf(2)) },
            )
        }
        val cover = remember { movableContentOf { currentCover() } }
        val drawPage by rememberUpdatedState<@Composable (Int) -> Unit> { pageIndex ->
            val selfInsetPage = (pageIndex == 2 && stageLyricsMode) || (pageIndex == 1 && expandedLayout && immersive)
            val pageInsetsModifier = if (landscapeImmersivePager && !selfInsetPage) {
                Modifier.windowInsetsPadding(playerInsets)
            } else Modifier
            // 先按整页边界裁切，再留正文内距：不串页，也不在屏幕内侧提前硬切。
            Box(
                Modifier.fillMaxSize().testTag("player-page-$pageIndex").clipToBounds()
                    .then(if (landscapeImmersivePager && pageIndex == 1) Modifier.onPlaced { anchors.page = it } else Modifier),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    Modifier.fillMaxHeight().then(portraitStageModifier).fillMaxWidth()
                        .then(pageInsetsModifier)
                        .padding(if (selfInsetPage) PaddingValues(0.dp) else pagePadding),
                ) {
                    when (pageIndex) {
                        0 -> AudioInfoPage(
                            artwork = playerArtwork,
                            immersive = immersive,
                            compact = compactControls,
                            twoPanes = twoPanes,
                            track = track,
                            audioSpec = state.audioSpec,
                            source = playbackSource,
                            lyricSource = lyricSource,
                            onOpenAudioSignal = { showAudioSignal = true },
                            onOpenAlbum = { album ->
                                val raw = track?.raw
                                val isBookChapter = raw?.optBoolean("isBookChapter") == true
                                val bookAlbumId = raw?.optString("albumId")
                                    .orEmpty()
                                    .takeIf { isBookChapter && it.isNotBlank() }
                                val onlineSource = track?.source
                                    ?.takeIf { it.isNotBlank() && it != "local" } ?: "kw"
                                val collection = SongsCollection(
                                    title = album,
                                    subtitle = if (isBookChapter) "有声专辑 · 按集数顺序" else "专辑 · 收录歌曲",
                                    keyword = album,
                                    source = onlineSource,
                                    albumName = album,
                                    artistName = track?.artist?.takeIf { it.isNotBlank() },
                                    bookAlbumId = bookAlbumId,
                                    albumId = track?.musicAlbumId(),
                                    preferBook = isBookChapter,
                                    artwork = track?.artwork,
                                    description = raw?.optString("description").orEmpty(),
                                    playCountLabel = raw?.optString("play_count").orEmpty(),
                                )
                                pendingBookCollection = null
                                if (isBookChapter) {
                                    playerAlbumDestination(collection, emptyList())?.let(onDetailChange)
                                        ?: run { pendingBookCollection = collection }
                                } else {
                                    onDetailChange(FullPlayerDetailTarget.Collection(collection))
                                }
                            },
                            onOpenArtist = if (track?.source == "tx" && track.raw?.optBoolean("isBookChapter") == true) null else { artist ->
                                pendingBookCollection = null
                                onDetailChange(FullPlayerDetailTarget.Collection(artistCollection(track, artist)))
                            },
                        )
                        1 -> if (expandedLayout && immersive) {
                            val hasLyrics = lyricLines.isNotEmpty()
                            val immersiveLines = remember(track?.audioUid, track?.title, track?.artist, lyricLines) {
                                fullPlayerLyricsOrFallback(track, lyricLines)
                            }
                            Row(
                                Modifier.fillMaxSize().windowInsetsPadding(playerInsets)
                                    .padding(horizontal = ExpandedPlayerPanePadding, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(ExpandedPlayerPaneGap),
                            ) {
                                Box(Modifier.weight(ExpandedPlayerArtworkWeight).fillMaxHeight()) { cover() }
                                Box(Modifier.weight(1f - ExpandedPlayerArtworkWeight).fillMaxHeight()) {
                                    key(track?.audioUid, lyricContentKey(immersiveLines)) {
                                        LyricsViewport(
                                            lines = immersiveLines,
                                            position = lyricPosition,
                                            config = lyricsConfig,
                                            frameState = lyricFrame,
                                            motionEnabled = motionEnabled,
                                            immersive = true,
                                            modifier = Modifier.fillMaxSize().testTag("player-full-lyrics")
                                                .graphicsLayer { alpha = immersion.value }.lyricViewportFade(),
                                            onLineClick = if (hasLyrics) seekToLyric else null,
                                            onPlayLine = if (hasLyrics) playFromLyric else null,
                                            onTogglePlayback = if (hasLyrics) PlaybackController::toggle else null,
                                        )
                                    }
                                }
                            }
                        } else {
                            cover()
                        }
                        2 -> LyricsPage(
                            toolsPadding = when {
                                expandedLayout -> PaddingValues(top = 6.dp, bottom = 10.dp)
                                compactLandscapeNormal -> PaddingValues(top = 4.dp, bottom = 6.dp)
                                else -> PaddingValues(0.dp)
                            },
                            track = track,
                            durationMs = state.durationMs,
                            lyrics = lyricLines,
                            position = lyricPosition,
                            frame = lyricFrame,
                            motionEnabled = motionEnabled,
                            config = lyricsConfig,
                            immersive = immersive, immersion = immersion,
                            onConfigChange = MeloraSettings::updatePlayerLyrics,
                            onOpenSource = { showLyricsSource = true },
                            stageMode = stageLyricsMode,
                            playing = state.playing,
                            isVisible = isVisible && currentPage == 2,
                            onImmersiveChange = onImmersiveChange,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            largeDisplay = largePortrait || expandedLayout,
                            compactLandscape = compactLandscapeNormal,
                            sharedTransport = sharedTransport,
                            toolsInHeader = compactToolsInHeader,
                            lyricsTestTag = if (expandedLayout && immersive) "player-stage-lyrics" else "player-full-lyrics",
                        )
                    }
                }
            }
        }
        val readingEdge = if (splitTwoPages && !eInk && coverPagerState.isScrollInProgress) {
            Modifier.readingEdgeFade(coverPagerState)
        } else Modifier
        // 同一分页实例始终使用自己的页数和索引映射；页面正文按业务 ID 更新。
        val pane = remember(coverPagerState) {
            movableContentOf<Modifier> { paneModifier ->
                HorizontalPager(
                    state = coverPagerState,
                    flingBehavior = PagerDefaults.flingBehavior(coverPagerState, snapAnimationSpec = rememberPlayerPagerSnapSpec()),
                    modifier = paneModifier.testTag("player-pages"),
                ) { index -> drawPage(pages[index]) }
            }
        }
        // 极矮分屏扣除挖孔和任务栏后，共用控制区约 92dp，阅读栏含间距 56dp。
        // 给歌词至少留出一行，其余空间不足时只把进度移到可滚动的曲目信息下。
        val seekInDetails = compactLandscapeNormal && sharedTransport && normalHeight < 196.dp
        val seekBar: @Composable () -> Unit = {
            PlayerSeekBar(
                trackUid = track?.audioUid,
                position = sampledPosition,
                durationMs = state.durationMs,
                onSeek = onSeek,
                activeColor = FullPlayerProgressActive,
                inactiveColor = FullPlayerProgressInactive,
                clockColor = FullPlayerTextMuted.copy(alpha = if (compactControls) 0.78f else 1f),
                clockSize = if (compactControls) 11.sp else 12.sp,
                layout = if (compactChrome) PlayerSeekLayout.Shared else PlayerSeekLayout.Standard,
                clockLineHeight = if (compactControls) with(LocalDensity.current) { compactClockHeight.toSp() }
                    else LocalTextStyle.current.lineHeight,
            )
        }
        val transport: @Composable () -> Unit = {
            if (!seekInDetails) {
                seekBar()
                Spacer(Modifier.height(transportGap))
            }
            FullPlayerControls(
                playing = state.playing,
                onPrevious = onPrevious,
                onToggle = { PlaybackController.toggle() },
                onNext = onNext,
                mode = state.mode,
                effectActive = audioEffectState.active,
                onCycleMode = { PlaybackController.cycleMode() },
                onShowTimer = { showTimerSettings = true },
                onOpenEffects = { showAudioEffects = true },
                onOpenQueue = if (compactQueueOpen) onCloseQueue else onOpenQueue,
                queueOpen = compactQueueOpen,
                onShowMore = {
                    if (sharedTransport && track?.raw == null) showTimerSettings = true
                    else moreSong = OnlineSong.from(track?.raw)
                },
                compact = compactControls,
                shared = sharedTransport,
                compactLandscape = compactLandscapeNormal,
                gap = transportGap,
            )
        }
        // 手机横屏的队列和阅读内容共用右栏，歌词和信息优先消费自己的纵向滚动。
        val viewConfiguration = LocalViewConfiguration.current
        val verticalViewConfiguration = rememberPlayerVerticalViewConfiguration()
        val queueGestureEnabled by rememberUpdatedState(
            queueGestureActive && !immersive && !expandedLayout && !hasDetail &&
                (!compactLandscape || queuePagerState.currentPage == 1 || queuePagerState.isScrollInProgress),
        )
        val queueFling = PagerDefaults.flingBehavior(queuePagerState, snapAnimationSpec = rememberPlayerPagerSnapSpec())
        val defaultQueueScroll = PagerDefaults.pageNestedScrollConnection(queuePagerState, Orientation.Vertical)
        val queueNestedScroll = remember(defaultQueueScroll, queueFling) {
            object : NestedScrollConnection by defaultQueueScroll {
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!queueGestureEnabled || queuePagerState.currentPageOffsetFraction == 0f) return Velocity.Zero
                    // 页面已离开端点：释放速度属于翻页，不能先让内层列表惯性滚动再等余速。
                    // 与直接拖动共用原生吸附；新手势/返回仍可通过Pager的滚动互斥取消它。
                    queuePagerState.scroll {
                        with(queueFling) {
                            performFling(-available.y) { remaining ->
                                val pageSize = queuePagerState.layoutInfo.let { it.pageSize + it.pageSpacing }
                                if (pageSize > 0) with(queuePagerState) {
                                    updateTargetPage(queuePagerState.currentPage + (remaining / pageSize).roundToInt())
                                }
                            }
                        }
                        // 在同一滚动事务内提交终点，避免小数余量让下一次Back误判仍在队列。
                        with(queuePagerState) { updateCurrentPage(queuePagerState.currentPage) }
                    }
                    return Velocity(0f, available.y)
                }
            }
        }
        val queuePaneContent: @Composable (Modifier, @Composable () -> Unit) -> Unit = { pagerModifier, playerContent ->
            CompositionLocalProvider(LocalViewConfiguration provides verticalViewConfiguration) {
                VerticalPager(
                    state = queuePagerState,
                    pageNestedScrollConnection = queueNestedScroll,
                    flingBehavior = queueFling,
                    userScrollEnabled = queueGestureEnabled,
                    modifier = pagerModifier,
                ) { page ->
                    CompositionLocalProvider(LocalViewConfiguration provides viewConfiguration) {
                        if (page == 0) {
                            playerContent()
                        } else {
                            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                QueuePageContent(
                                    state = state,
                                    onClose = onCloseQueue,
                                    isVisible = !isCollapsed && (queuePagerState.currentPage == 1 || queuePagerState.targetPage == 1),
                                    motionEnabled = queueMotionEnabled,
                                    horizontalPadding = if (twoPanes) 0.dp else 18.dp,
                                    modifier = when {
                                        compactLandscape && sharedTransport -> Modifier.padding(horizontal = 6.dp)
                                        compactLandscape -> Modifier
                                            .padding(start = 12.dp, end = 24.dp, top = 12.dp, bottom = 8.dp)
                                        expandedLayout -> Modifier.padding(controlsPadding)
                                        else -> portraitStageModifier.windowInsetsPadding(normalInsets.only(WindowInsetsSides.Top))
                                    },
                                    besideTransport = compactLandscape,
                                    compactHeader = sharedTransport,
                                    dockActions = compactLandscape && sharedTransport && maxHeight < 120.dp,
                                    expanded = expandedNormal,
                                )
                            }
                        }
                    }
                }
            }
        }
        val currentQueuePane by rememberUpdatedState(queuePaneContent)
        val playerAndQueue = remember {
            movableContentOf<Modifier, @Composable () -> Unit> { paneModifier, content -> currentQueuePane(paneModifier, content) }
        }
        val readingScroll = remember {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(0f, available.y)
                override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(0f, available.y)
            }
        }
        if (expandedNormal) {
            Row(
                Modifier.fillMaxSize().windowInsetsPadding(playerInsets).padding(top = playerTopInset)
                    .padding(horizontal = ExpandedPlayerPanePadding, vertical = 12.dp).testTag("player-expanded-layout"),
                horizontalArrangement = Arrangement.spacedBy(ExpandedPlayerPaneGap),
            ) {
                Box(
                    Modifier.weight(ExpandedPlayerArtworkWeight).fillMaxHeight().testTag("player-artwork-pane"),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(Modifier.widthIn(max = ExpandedPlayerArtworkMaxSide).fillMaxSize()) {
                        Box(Modifier.graphicsLayer { alpha = 1f - immersion.value }.testTag("player-heading")) { heading(Modifier) }
                        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp)) { cover() }
                        Column(Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - immersion.value }.testTag("player-transport")) { transport() }
                    }
                }
                Box(Modifier.weight(1f - ExpandedPlayerArtworkWeight).fillMaxHeight().testTag("player-reading-pane")) {
                    playerAndQueue(Modifier.fillMaxSize().nestedScroll(readingScroll)) {
                        Column(Modifier.fillMaxSize()) {
                            PlayerReadingTabs(
                                pages = pages,
                                selectedPage = currentPage,
                                modifier = Modifier.graphicsLayer { alpha = 1f - immersion.value }.padding(vertical = 8.dp),
                                tabTagPrefix = "player-page-tab-",
                                compact = false,
                                onSelect = ::selectReadingTab,
                            )
                            pane(Modifier.fillMaxWidth().weight(1f).then(readingEdge))
                        }
                    }
                    // 固定在翻页区外，切换歌词、信息或队列时都不挤占标题或移动标签。
                    IconButton(
                        onClick = onCollapse,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp)
                            .size(48.dp).graphicsLayer { alpha = 1f - immersion.value }.testTag("player-collapse"),
                    ) {
                        Icon(MeloraIcons.ChevronDown, "收起播放页", tint = FullPlayerTextMuted)
                    }
                }
            }
        } else if (compactLandscapeNormal) {
            val topPadding = if (sharedTransport) 4.dp else compactPadding * 0.6f
            val bottomPadding = if (sharedTransport) 4.dp else compactPadding - topPadding
            // 标题和进度共用起点。优先给七个按钮每个留 48dp，300dp 窄窗仍各有 40dp。
            val gutter = if (sharedTransport) ((compactWidth - 48.dp * 7) / 2).coerceIn(10.dp, 20.dp) else 20.dp
            Column(
                Modifier.fillMaxSize().padding(top = compactTopInset)
                    .testTag("player-phone-landscape").windowInsetsPadding(playerInsets),
            ) {
                Row(
                    Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(compactPaneGap),
                ) {
                    Box(
                        Modifier.weight(compactControlsWeight).fillMaxHeight().clipToBounds()
                            .testTag("player-compact-controls")
                            .padding(start = gutter, end = 4.dp, top = topPadding, bottom = bottomPadding)
                            .onGloballyPositioned { viewport ->
                                anchors.normalViewport = anchors.root?.localBoundingBoxOf(viewport)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        CompactLandscapeControls(
                            scrollState = compactControlsScroll,
                            heading = {
                                if (seekInDetails) {
                                    Column {
                                        heading(Modifier.testTag("player-heading"))
                                        seekBar()
                                    }
                                } else heading(Modifier.testTag("player-heading"))
                            },
                            transport = if (sharedTransport) null else {
                                { Column(Modifier.fillMaxWidth().testTag("player-transport")) { transport() } }
                            },
                        ) {
                            Spacer(Modifier.fillMaxSize().then(artworkAnchor))
                        }
                    }
                    playerAndQueue(
                        Modifier.weight(1f - compactControlsWeight).fillMaxHeight()
                            .nestedScroll(readingScroll).testTag("player-compact-content"),
                    ) {
                        Column(
                            Modifier.fillMaxSize()
                                .then(if (seekInDetails) Modifier else Modifier.padding(
                                    top = topPadding, bottom = bottomPadding + PlayerSecondaryControlsBottomPadding,
                                )),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(start = compactReadingInset, end = compactReadingInset + compactEndInset)
                                    .heightIn(min = CompactReadingBarHeight),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val tabs: @Composable () -> Unit = {
                                    PlayerReadingTabs(
                                        pages = pages,
                                        selectedPage = currentPage,
                                        modifier = Modifier,
                                        tabTagPrefix = "player-compact-tab-",
                                        compact = true,
                                        onSelect = ::selectReadingTab,
                                    )
                                }
                                val showTools = compactToolsInHeader && pages[coverPagerState.settledPage] == 2
                                if (!sharedTransport || !showTools) tabs()
                                if (showTools) {
                                    LyricsSettingsTools(
                                        lyrics = lyricLines,
                                        config = lyricsConfig,
                                        onConfigChange = MeloraSettings::updatePlayerLyrics,
                                        onOpenSource = { showLyricsSource = true },
                                        modifier = Modifier.weight(1f),
                                        trailing = true,
                                        collapsedTabs = if (sharedTransport) tabs else null,
                                    )
                                }
                            }
                            pane(Modifier.fillMaxWidth().weight(1f).then(readingEdge))
                        }
                    }
                }
                if (sharedTransport) {
                    Column(Modifier.fillMaxWidth().testTag("player-transport")
                        .padding(start = gutter, end = gutter, bottom = 4.dp)) { transport() }
                }
            }
        } else if (landscapeImmersivePager) {
            Box(
                Modifier.fillMaxSize()
                    .testTag(if (expandedLayout) "player-expanded-layout" else "player-phone-landscape"),
            ) {
                pane(Modifier.fillMaxSize())
            }
        } else {
            val bottomInset = lerp(normalPadding.calculateBottomPadding(), immersiveBottom, immersion.value)
            val portraitInsets = playerInsets.only(WindowInsetsSides.Horizontal).union(WindowInsets(bottom = bottomInset))
            playerAndQueue(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxSize().windowInsetsPadding(portraitInsets).padding(top = playerTopInset),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(Modifier.then(portraitStageModifier).fillMaxWidth().immersionChrome(immersion)
                        .onSizeChanged { headingHeightPx = it.height }.testTag("player-heading")) {
                        heading(Modifier.padding(if (compactPortrait) pagePadding else controlsPadding))
                        if (!compactPortrait) Spacer(Modifier.height(16.dp))
                    }
                    pane(Modifier.fillMaxWidth().weight(1f))
                    Column(Modifier.then(portraitStageModifier).fillMaxWidth().immersionChrome(immersion)
                        .onSizeChanged { transportHeightPx = it.height }.testTag("player-transport")) {
                        Spacer(Modifier.height(2.dp))
                        val column = if (poster != null && portraitCoverSpace != null) {
                            Modifier.layout { measurable, constraints ->
                                // 复用普通态实测栏高。拖向歌词或信息页时，控制区随分页连续恢复原宽。
                                val width = constraints.maxWidth
                                val album = playerPosterLayout(width.toDp(), portraitCoverSpace.normal, poster.height)
                                val target = lerp(album.column, width.toDp(), awayFromCover).roundToPx()
                                val child = measurable.measure(constraints.copy(minWidth = target, maxWidth = target))
                                layout(width, child.height) { child.placeRelative((width - target + 1) / 2, 0) }
                            }
                        } else Modifier
                        Column(Modifier.padding(controlsPadding).then(column).testTag("player-transport-content")) { transport() }
                    }
                }
            }
        }
        if (twoPanes) LandscapeArtworkLayer(
            anchors, immersion, if (landscapeImmersivePager) coverPagerState else null, compactLandscape,
        ) { artwork(if (compactLandscape && !immersive) 16 else 18) }

        moreSong?.let { song ->
            WithMeloraSheetTheme(darkTheme = LocalPlayerColors.current.isDark) {
                SongMoreSheet(
                    song = song,
                    onTimerSettings = if (sharedTransport) ({ showTimerSettings = true }) else null,
                    onDismiss = { moreSong = null },
                )
            }
        }
    }

    if (showAudioSignal && isVisible && !isCollapsed) {
        AudioSignalDialog(state.signalKey, state.audioSpec, onDismiss = { showAudioSignal = false },
            sourceName = playbackSource.name.takeIf { track != null })
    }

    if (showCoverPicker) {
        val playerThemeMode by MeloraSettings.playerThemeMode.collectAsStateWithLifecycle()
        PlayerCoverPicker(
            selected = coverStyle, artwork = playerArtwork, immersive = immersive, motionEnabled = motionEnabled,
            themeMode = playerThemeMode, onThemeModeChange = MeloraSettings::updatePlayerThemeMode,
            diffusionEnabled = diffusionEnabled,
            onSelectDiffusion = { style -> MeloraSettings.updatePlayerCoverStyle(style, diffusion = true); showCoverPicker = false },
            onSelect = { style -> MeloraSettings.updatePlayerCoverStyle(style); showCoverPicker = false },
            onToggleImmersive = { showCoverPicker = false; onImmersiveChange(!immersive) },
            onDismiss = { showCoverPicker = false },
        )
    }

    if (showLyricsSource && track != null) {
        val localFile = state.localPlaybackFile
        key(track.audioUid, localFile?.uri, localFile?.cue) { LyricsSourceSheet(track, localFile, onDismiss = { showLyricsSource = false }) }
    }

    // 1. 定时与倍速设置底部抽屉
    if (showTimerSettings) {
        TimerSettingsBottomSheet(
            speedRow = {
                key(track?.audioUid, state.ready) {
                    PlaybackSpeedRow(state.speed) { update ->
                        val latest = PlaybackController.state.value
                        latest.current?.audioUid == track?.audioUid &&
                            PlaybackController.setSpeed(update(latest.speed))
                    }
                }
            },
            onDismiss = { showTimerSettings = false },
        )
    }

    // 音效设置底部抽屉（软件均衡/混响预设）
    if (showAudioEffects) {
        AudioEffectsBottomSheet(
            signalKey = state.signalKey,
            onDismiss = { showAudioEffects = false },
        )
    }
    }
}

// 系统原生媒体输出面板（Android 14+）；不可用时退回系统蓝牙设置
private fun showSystemOutputSwitcher(context: Context) {
    val shown = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && runCatchingCancellable {
        MediaRouter2.getInstance(context).showSystemOutputSwitcher()
    }.getOrDefault(false)
    if (!shown) {
        runCatchingCancellable {
            context.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

@Composable
internal fun AudioInfoPage(
    artwork: PlayerArtwork,
    immersive: Boolean,
    track: UiTrack?,
    audioSpec: AudioSpecification?,
    source: PlaybackSourceInfo,
    lyricSource: String?,
    onOpenAudioSignal: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: ((String) -> Unit)?,
    compact: Boolean,
    twoPanes: Boolean,
) {
    val platformName = sourceAliasDisplay(track?.source.orEmpty(), platformLabel(track?.source))
    if (immersive) {
        ImmersiveTrackNotes(track, platformName, audioSpec, source.summary, onOpenAlbum, onOpenArtist, onOpenAudioSignal)
        return
    }
    val lyricLabel = when {
        lyricSource == null -> "—"
        lyricSource.isBlank() -> "未知"
        else -> sourceAliasDisplay(lyricSource, platformLabel(lyricSource, fallback = lyricSource))
    }
    val viewConfiguration = LocalViewConfiguration.current
    val verticalViewConfiguration = rememberPlayerVerticalViewConfiguration()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val viewport = maxHeight
        val inlineHint = twoPanes && maxWidth >= 300.dp * LocalDensity.current.fontScale
        CompositionLocalProvider(LocalViewConfiguration provides verticalViewConfiguration) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = viewport).padding(horizontal = 4.dp, vertical = if (compact) 4.dp else 12.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                CompositionLocalProvider(LocalViewConfiguration provides viewConfiguration) {
                    TrackCredits(track, artwork, onOpenAlbum, onOpenArtist, compact)
                    AudioInfoSection(platformName, audioSpec, source, lyricLabel, inlineHint, onOpenAudioSignal, compact)
                }
            }
        }
    }
}

@Composable
internal fun ImmersiveTrackNotes(
    track: UiTrack?,
    platformName: String,
    audioSpec: AudioSpecification?,
    sourceLabel: String,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: ((String) -> Unit)?,
    onOpenAudioSignal: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("immersive-track-notes")) {
        val viewportHeight = maxHeight
        val twoColumn = maxWidth >= 600.dp && (maxHeight < 500.dp || maxWidth >= 840.dp)
        val artist = track?.artist?.takeIf { it.isNotBlank() }
        val canOpenArtist = artist != null && onOpenArtist != null
        val album = track?.album?.takeIf { it.isNotBlank() }
        val identityBlock: @Composable () -> Unit = {
            Text("唱片内页", fontSize = 11.sp, letterSpacing = 3.sp,
                color = FullPlayerTextMuted.copy(alpha = 0.60f))
            Spacer(Modifier.height(if (twoColumn) 16.dp else 24.dp))
            Text(track?.title?.takeIf { it.isNotBlank() } ?: "未选择歌曲",
                fontSize = if (twoColumn) 30.sp else 32.sp,
                lineHeight = if (twoColumn) 38.sp else 40.sp,
                fontWeight = FontWeight.Bold,
                color = FullPlayerTextPrimary)
            Row(Modifier.fillMaxWidth().testTag("immersive-artist")
                .clip(PlayerInfoLinkShape).pageLink(enabled = canOpenArtist, onClickLabel = "查看歌手歌曲") {
                    if (artist != null) onOpenArtist?.invoke(artist)
                }.padding(vertical = if (twoColumn) 10.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(artist ?: "未知艺术家", fontSize = 18.sp, lineHeight = 26.sp,
                    color = FullPlayerTextMuted, modifier = Modifier.weight(1f))
                if (canOpenArtist) Icon(MeloraIcons.ChevronRight, null,
                    tint = FullPlayerTextMuted.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
            }
            if (twoColumn) {
                Spacer(Modifier.height(14.dp))
                Box(Modifier.width(32.dp).height(1.dp).background(FullPlayerTextPrimary.copy(alpha = 0.25f)))
            }
        }
        val metadataBlock: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().testTag("immersive-album")
                .clip(PlayerInfoLinkShape).pageLink(enabled = album != null, onClickLabel = "查看专辑歌曲") {
                    album?.let(onOpenAlbum)
                }.padding(vertical = 8.dp)) {
                Text("收录专辑", fontSize = 11.sp, color = FullPlayerTextMuted.copy(alpha = 0.65f))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(album ?: "未知专辑", fontSize = 20.sp, lineHeight = 28.sp,
                        fontWeight = FontWeight.Medium, color = FullPlayerTextPrimary, modifier = Modifier.weight(1f))
                    if (album != null) Icon(MeloraIcons.ChevronRight, null,
                        tint = FullPlayerTextMuted.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.height(if (twoColumn) 20.dp else 32.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(PlayerInfoLinkShape).pageLink(
                        onClickLabel = stringResource(R.string.audio_signal_open),
                        onClick = onOpenAudioSignal,
                    ),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("实际音质", Modifier.weight(1f), fontSize = 11.sp,
                            color = FullPlayerTextMuted.copy(alpha = 0.65f))
                        Icon(MeloraIcons.ChevronRight, null, Modifier.size(18.dp), tint = FullPlayerTextMuted)
                    }
                    Text(
                        audioSpec?.qualityBadge?.label ?: "未识别",
                        fontSize = 16.sp,
                        color = FullPlayerTextPrimary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text("音乐平台", fontSize = 11.sp, color = FullPlayerTextMuted.copy(alpha = 0.65f))
                    Text(platformName, fontSize = 16.sp, color = FullPlayerTextPrimary,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
            AudioSpecificationLine(audioSpec, Modifier.padding(top = 12.dp, bottom = 6.dp))
            Text(sourceLabel, fontSize = 11.sp, lineHeight = 18.sp,
                color = FullPlayerTextMuted.copy(alpha = 0.65f))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            if (twoColumn) {
                Row(
                    Modifier.widthIn(max = 880.dp).fillMaxWidth().heightIn(min = viewportHeight).padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(0.46f)) { identityBlock() }
                    Box(Modifier.width(1.dp).height(112.dp).background(FullPlayerTextPrimary.copy(alpha = 0.12f)))
                    Column(Modifier.weight(0.54f)) { metadataBlock() }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = viewportHeight).padding(horizontal = 12.dp, vertical = 32.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    identityBlock()
                    Spacer(Modifier.height(24.dp))
                    Box(Modifier.width(32.dp).height(1.dp).background(FullPlayerTextPrimary.copy(alpha = 0.25f)))
                    Spacer(Modifier.height(24.dp))
                    metadataBlock()
                }
            }
        }
    }
}

// 专辑/歌手聚合页请求描述
data class SongsCollection(
    val title: String,
    val subtitle: String,
    val keyword: String,
    val source: String,
    val albumName: String? = null,
    val artistName: String? = null,
    // 播放页听书专辑入口使用真实专辑 ID 导航到公共听书目录。
    val bookAlbumId: String? = null,
    // 听书专辑进入章节；听书创作者进入作品目录，不走音乐单曲搜索。
    val preferBook: Boolean = false,
    val artwork: String? = null,
    val description: String = "",
    val playCountLabel: String = "",
    val albumId: String? = null,
) {
    val isBookAuthor: Boolean get() = preferBook && albumName == null && bookAlbumId == null
}

internal sealed interface FullPlayerDetailTarget {
    data class Collection(val value: SongsCollection) : FullPlayerDetailTarget
    data class Playlist(val value: OnlinePlaylist) : FullPlayerDetailTarget
}

/** 将全屏页的听书专辑入口转换成共享目录需要的真实专辑实体。 */
internal fun playerAlbumDestination(
    collection: SongsCollection,
    searchResults: List<OnlinePlaylist>,
): FullPlayerDetailTarget? {
    if (collection.isBookAuthor) return null
    if (!collection.preferBook && collection.bookAlbumId == null) {
        return FullPlayerDetailTarget.Collection(collection)
    }

    val title = (collection.albumName ?: collection.keyword).trim()
    if (title.isBlank()) return null
    val known = collection.bookAlbumId?.let { bookAlbumRef(collection.source, it) }
    val matched = if (known == null) {
        val candidates = searchResults.filter { it.source == collection.source && it.isBookAlbum }
        candidates.firstOrNull { it.name.trim().equals(title, ignoreCase = true) }
            ?: candidates.firstOrNull {
                it.name.contains(title, ignoreCase = true) || title.contains(it.name, ignoreCase = true)
            }
    } else null
    val book = known ?: matched?.let { bookAlbumRef(it.source, it.id) } ?: return null

    return FullPlayerDetailTarget.Playlist(
        OnlinePlaylist(JSONObject()
            .put("id", book.playlistId)
            .put("name", matched?.name?.takeIf(String::isNotBlank) ?: collection.title)
            .put("source", book.source)
            .put("kind", "book")
            .put("img", collection.artwork ?: matched?.img.orEmpty())
            .put("author", collection.artistName ?: matched?.author.orEmpty())
            .put("description", collection.description.ifBlank { matched?.description.orEmpty() })
            .put("play_count", collection.playCountLabel.ifBlank { matched?.playCount.orEmpty() })),
    )
}

internal fun artistCollection(track: UiTrack?, artist: String): SongsCollection {
    val book = track?.raw?.optBoolean("isBookChapter") == true
    return SongsCollection(
        title = artist,
        subtitle = if (book) "作者 / 主播 · 听书作品" else "歌手 · 全部歌曲",
        keyword = artist,
        source = track?.source?.takeIf { it.isNotBlank() && it != "local" } ?: "kw",
        artistName = artist,
        preferBook = book,
    )
}

/**
 * 专辑/歌手全部歌曲页：优先按来源目录翻页，无目录身份时使用同源搜索。
 * 搜索专辑时先展示命中的曲目，再探查下一批；歌手和真实目录按原始游标续页。
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun SongsCollectionPage(
    collection: SongsCollection,
    onBack: () -> Unit,
    standalone: Boolean = false,
    loadPage: suspend (Context, SongsCollection, String?, Int) -> SongPage = { context, target, id, page ->
        if (id == null) OnlineRepository.search(context, target.source, target.keyword, page)
        else OnlineRepository.collectionSongs(context, target.source, id, target.albumName != null, page)
    },
) {
    if (collection.isBookAuthor) {
        BookAuthorPage(collection.artistName ?: collection.title, onBack, standalone = standalone)
        return
    }
    val context = LocalContext.current
    val listState = key(
        collection.source,
        collection.keyword,
        collection.title,
        collection.albumName,
        collection.artistName,
    ) { rememberLazyListState() }
    val scrollToTop = rememberFastScrollToTop(listState)
    val selection = remember(collection) { SongSelectionState() }
    BackHandler { if (selection.active) selection.finish() else onBack() }
    val controlBarHazeState = rememberHazeState()
    val blurEnabled = componentHeadersBlurred()
    val bodyHazeModifier = if (blurEnabled) Modifier.hazeSource(controlBarHazeState) else Modifier
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
    val favoriteAlbums by UserLibrary.favoriteAlbums.collectAsStateWithLifecycle()
    val favoriteArtists by UserLibrary.favoriteArtists.collectAsStateWithLifecycle()
    val isArtist = collection.albumName == null
    val artistName = collection.artistName?.takeIf { it.isNotBlank() } ?: collection.title
    val artistKey = "${collection.source}_$artistName"
    var artwork by remember(collection) { mutableStateOf(collection.artwork?.takeIf(String::isNotBlank)) }
    var albumProfile by remember(collection) { mutableStateOf<AlbumProfile?>(null) }
    var artistProfile by remember(collection) { mutableStateOf<ArtistProfile?>(null) }
    val albumKey = collection.albumName
        ?.let { "${collection.source}_${it}_${collection.artistName.orEmpty()}" }

    var songs by remember(collection) { mutableStateOf<List<OnlineSong>>(emptyList()) }
    var nextPage by remember(collection) { mutableStateOf<Int?>(1) }
    var loading by remember(collection) { mutableStateOf(true) }
    var loadingMore by remember(collection) { mutableStateOf(false) }
    var loadMoreFailed by remember(collection) { mutableStateOf(false) }
    var error by remember(collection) { mutableStateOf<String?>(null) }
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }

    val firstSong = songs.firstOrNull()
    val useNeteaseCatalog = collection.source == "wy" && !collection.preferBook
    var catalogId by remember(collection) { mutableStateOf(collection.albumCatalogId()) }

    // 专辑资料和首曲可并行返回，只接收当前页面的第一张有效封面。
    fun offerArtwork(image: String?) {
        if (artwork == null && !image.isNullOrBlank()) artwork = image
    }

    suspend fun loadProfile(): String? {
        val album = collection.albumName
        return if (album == null) {
            val profile = CatalogMetadata.artist(artistName)
            artistProfile = profile
            offerArtwork(profile?.image)
            profile?.id
        } else {
            val profile = CatalogMetadata.album(album, collection.artistName)
            albumProfile = profile
            offerArtwork(profile?.image)
            profile?.id
        }
    }

    LaunchedEffect(collection) {
        // 已有专辑 ID 时，曲目无需等待封面和发行资料。
        if (!useNeteaseCatalog || catalogId != null) loadProfile()
    }
    LaunchedEffect(collection, firstSong?.audioUid) {
        if (isArtist || artwork != null || firstSong == null) return@LaunchedEffect
        val image = CoverLoader.resolve(context, firstSong)
        if (isActive && songs.firstOrNull()?.audioUid == firstSong.audioUid) offerArtwork(image)
    }

    val search = remember(collection) { CollectionSearch(collection) }
    val hasMore = nextPage != null
    val edgeEffect = rememberListEdgeEffect(
        enabled = songs.isNotEmpty() && !loading && error == null,
        hasMore = nextPage != null || loadingMore,
    )

    // 播放来源容器：音乐专辑/歌手，登记到「我的 → 最近播放」并可回跳。
    fun playContainer(snapshot: List<OnlineSong>): UserLibrary.PlayContainer? {
        val album = collection.albumName?.trim().orEmpty()
        val img = artwork ?: if (isArtist) null else snapshot.firstOrNull()?.let { CoverLoader.cachedUrl(it) }
        return when {
            albumKey != null && album.isNotEmpty() -> UserLibrary.PlayContainer(
                kind = "album",
                id = "album_${collection.source}_$album",
                name = album,
                img = img,
                source = collection.source,
                queueId = "album.$albumKey",
                artist = collection.artistName.orEmpty(),
                albumId = catalogId,
            )
            collection.artistName != null -> UserLibrary.PlayContainer(
                kind = "artist",
                id = "artist_${collection.source}_${collection.artistName}",
                name = collection.artistName,
                img = img,
                source = collection.source,
                queueId = "artist.${collection.source}.${collection.artistName}",
                artist = collection.artistName,
            )
            else -> null
        }
    }

    class PageRequest(val page: Int)
    var request by remember(collection) { mutableStateOf(PageRequest(1)) }

    fun load(targetPage: Int) {
        if (loadingMore) return
        loadingMore = true
        request = PageRequest(targetPage)
    }

    LaunchedEffect(collection, request) {
        val targetPage = request.page
        loadingMore = true
        loadMoreFailed = false
        if (targetPage == 1 && songs.isEmpty()) loading = true
        try {
            error = null
            runCatchingCancellable {
                // 旧收藏通常只有名称。首屏解析一次身份，后续页沿用同一目录或搜索。
                if (useNeteaseCatalog && targetPage == 1 && catalogId == null) catalogId = loadProfile()
                val id = catalogId
                suspend fun fetch(page: Int) = loadPage(context, collection, id, page)
                if (id != null) {
                    val result = collectMatchingSongPage(targetPage, { true }, songs, fetch = ::fetch)
                    songs = songs + result.songs
                    nextPage = result.nextPage
                } else {
                    nextPage = search.load(targetPage, songs, fetch = ::fetch, onResult = { result ->
                        songs = result.songs
                        nextPage = result.nextPage
                        loading = false
                    })
                }
            }.onFailure {
                if (targetPage == 1 && songs.isEmpty()) error = it.catalogMessage("加载失败") else loadMoreFailed = true
            }
        } finally {
            loading = false
            loadingMore = false
        }
    }

    val skeleton = rememberSkeletonVisible(collection, loading)
    val initialLoading = loading || skeleton
    val canContinue = !initialLoading && error == null && hasMore
    val footerKey = "collection-load-more:${songs.size}"
    val pagination = Modifier.loadMoreOnScroll(
        listState = listState,
        enabled = canContinue,
        loading = loadingMore,
        contentCount = songs.size,
        footerKey = footerKey,
        retryOnly = loadMoreFailed,
        onLoadMore = { nextPage?.let(::load) },
    )

    val isFavorite = when {
        isArtist -> favoriteArtists.any { it.key == artistKey }
        albumKey != null -> favoriteAlbums.any { it.key == albumKey }
        else -> false
    }
    val onFavorite: (() -> Unit)? = when {
        isArtist -> {
            {
                val artist = UserLibrary.FavoriteArtist(artistName, collection.source, artwork)
                submitLibraryWrite { UserLibrary.toggleFavoriteArtist(artist) }
            }
        }
        albumKey != null -> {
            {
                val album = UserLibrary.FavoriteAlbum(
                    collection.albumName, collection.artistName.orEmpty(), collection.source, artwork, catalogId,
                )
                submitLibraryWrite { UserLibrary.toggleFavoriteAlbum(album) }
            }
        }
        else -> null
    }
    val header = remember(isArtist, artistProfile, albumProfile, artistName, songs) {
        if (isArtist) artistHeaderCopy(artistProfile, songs)
        else albumHeaderCopy(albumProfile, artistName, songs)
    }
    val showCollapsedTitle by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 }
    }
    val playAll = {
        val snapshot = songs
        PlaybackController.playQueue(context, snapshot.toUiTracks(), 0, container = playContainer(snapshot))
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val paneWidth = maxWidth
        val paneHeight = maxHeight
        val twoPane = paneWidth >= 840.dp && paneHeight >= 480.dp
        val largeSinglePane = !twoPane && paneWidth >= 600.dp && paneHeight >= 480.dp
        val isLargeScreen = twoPane || largeSinglePane
        val titleActions = !isLargeScreen && useLandscapeDetailActions(paneWidth)
        val selectionBarModifier = when {
            twoPane -> Modifier.widthIn(max = 1160.dp).padding(horizontal = 16.dp)
            largeSinglePane -> Modifier.widthIn(max = 720.dp)
            else -> Modifier
        }

        ChromeScaffold(
            modifier = Modifier.fillMaxSize(),
            contentSource = controlBarHazeState,
            expectedTopBarHeight = chromeTitleHeight(),
            topBar = {
                SongSelectionTopBar(selection, songs, modifier = selectionBarModifier) {
                    val topBarContent: @Composable (Modifier, String, Color, FontWeight) -> Unit = { barModifier, titleText, titleTint, titleWeight ->
                        Row(
                            modifier = barModifier.height(chromeTitleHeight()),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ChromeBackButton(onBack)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .padding(end = 16.dp)
                                    .titleScrollToTop(scrollToTop),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                ChromeTitle(
                                    titleText,
                                    fontSize = if (twoPane) 15.sp else 17.sp,
                                    fontWeight = titleWeight,
                                    color = titleTint,
                                )
                            }
                            if (titleActions) {
                                LandscapeDetailActions(
                                    canPlay = songs.isNotEmpty(), favorite = isFavorite, onFavorite = onFavorite,
                                    onSelect = selection::start, onPlay = playAll, loading = initialLoading,
                                )
                            }
                        }
                    }
                    when {
                        twoPane -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            topBarContent(
                                Modifier.widthIn(max = 1160.dp).fillMaxWidth().padding(horizontal = 16.dp),
                                if (isArtist) "歌手" else "专辑",
                                MeloraAppearance.textSub,
                                FontWeight.Medium,
                            )
                        }
                        largeSinglePane -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            topBarContent(
                                Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 4.dp),
                                if (showCollapsedTitle) collection.title else if (isArtist) "歌手" else "专辑",
                                if (showCollapsedTitle) MeloraAppearance.textMain else MeloraAppearance.textSub,
                                if (showCollapsedTitle) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                        else -> topBarContent(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            collection.title,
                            MeloraAppearance.textMain,
                            FontWeight.SemiBold,
                        )
                    }
                }
            },
            bottomBar = { SongBatchActionsBar(selection, songs) },
        ) {
            val topInset = LocalChromeTopInset.current
            val snapshot = songs
            val sourceUids = remember(snapshot) { snapshot.map(OnlineSong::audioUid) }
            fun LazyListScope.collectionTrackItems() {
                when {
                    initialLoading -> if (skeleton) trackSkeleton(listState, bodyHazeModifier, rowSpacing = 2.dp)
                    error != null -> item(key = "error") {
                        ErrorState(error!!, onRetry = { load(request.page) }, modifier = Modifier.fillParentMaxHeight(.65f).then(bodyHazeModifier))
                    }
                    snapshot.isEmpty() -> item(key = if (hasMore) footerKey else "empty") {
                        val area = Modifier.fillParentMaxHeight(.65f).then(bodyHazeModifier)
                        if (!hasMore) {
                            EmptyState("没有找到相关歌曲", area)
                        } else {
                            // 搜索或屏蔽过滤后仍有下一批。保留上滑手势，点击只作用于居中的提示行。
                            val prompt = "暂未找到相关歌曲，点击继续查找"
                            LoadMoreFooter(
                                loading = loadingMore,
                                modifier = area.wrapContentHeight(),
                                label = if (loadMoreFailed) "查找失败，点击重试" else prompt,
                                loadingLabel = "正在查找…",
                                reservationLabel = prompt,
                                onClickLabel = if (loadMoreFailed) "重试" else "继续查找",
                                onLoadMore = { nextPage?.let(::load) },
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(snapshot, key = { index, song -> "${song.audioUid}:$index" }) { index, song ->
                            Box(Modifier.fillMaxWidth().then(bodyHazeModifier)) {
                                OnlineSongRow(
                                    song = song,
                                    showAlbum = isArtist,
                                    isFavorite = song.audioUid in favoriteUids,
                                    onMore = { moreSong = song },
                                    selectionMode = selection.active,
                                    selected = song.audioUid in selection.selectedUids,
                                    leadingIndex = if (isLargeScreen && !isArtist) index + 1 else null,
                                    highlightContainer = isLargeScreen,
                                    onClick = {
                                        if (selection.active) selection.toggle(song.audioUid)
                                        else PlaybackController.playFromCollection(
                                            context,
                                            selected = UiTrack.fromOnline(song),
                                            startIndex = index,
                                            container = playContainer(snapshot),
                                            sourceUids = sourceUids,
                                        ) { trackIndex -> UiTrack.fromOnline(snapshot[trackIndex]) }
                                    },
                                )
                            }
                        }
                    }
                }
                if (canContinue && snapshot.isNotEmpty()) {
                    item(key = footerKey) {
                        val retryLabel = "加载更多失败，点击重试"
                        LoadMoreFooter(
                            loading = loadingMore,
                            modifier = bodyHazeModifier,
                            label = if (loadMoreFailed) retryLabel else "上滑加载更多",
                            reservationLabel = retryLabel,
                            onLoadMore = { nextPage?.let(::load) },
                        )
                    }
                }
            }

            if (twoPane) {
                CollectionTwoPane(
                    topInset = topInset,
                    tagPrefix = "collection",
                    showcaseHaze = controlBarHazeState.takeIf { blurEnabled },
                    showcase = {
                        CollectionHeroArtwork(
                            image = artwork,
                            artist = isArtist,
                            size = 196.dp,
                            cornerRadius = 18,
                        )
                        Spacer(Modifier.height(20.dp))
                        Text(
                            text = collection.title,
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                            color = MeloraAppearance.textMain,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = header.primary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                            color = MeloraAppearance.textSub,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (header.secondary.isNotBlank()) {
                            Text(
                                text = header.secondary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = MeloraAppearance.textMuted,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        Spacer(Modifier.height(22.dp))
                        CollectionShowcaseActions(
                            canPlay = songs.isNotEmpty(),
                            favorite = isFavorite,
                            favoriteEnabled = onFavorite != null,
                            selectionActive = selection.active,
                            loading = initialLoading,
                            onPlay = playAll,
                            onFavorite = onFavorite,
                            onSelect = selection::start,
                        )
                    },
                ) {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = !initialLoading,
                        overscrollEffect = edgeEffect,
                        modifier = Modifier.weight(1f).fillMaxHeight().then(pagination).testTag("collection-tracklist-pane"),
                        contentPadding = chromeContentPadding(PaddingValues(top = 10.dp, bottom = 28.dp)),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (!initialLoading && error == null && songs.isNotEmpty()) {
                            item(key = "tracklistHeader") {
                                Row(
                                    Modifier.fillMaxWidth().then(bodyHazeModifier).padding(horizontal = 16.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (isArtist) "热门作品" else "专辑曲目",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MeloraAppearance.textSub,
                                    )
                                    Text(
                                        text = "${songs.size}${if (hasMore) "+" else ""} 首",
                                        fontSize = 12.sp,
                                        color = MeloraAppearance.textMuted,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                    )
                                }
                            }
                        }
                        collectionTrackItems()
                    }
                }
            } else {
                val headerBottom = with(LocalDensity.current) { topInset.roundToPx() }
                val pinned by remember(listState, headerBottom, titleActions) {
                    derivedStateOf {
                        !titleActions && !selection.active && listState.playlistControlsPinned(headerBottom)
                    }
                }
                val dividerAlpha by animateFloatAsState(if (pinned && !blurEnabled) 1f else 0f, tween(200), label = "collectionDivider")
                val stageModifier = if (largeSinglePane) {
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().testTag("collection-large-single-pane")
                } else {
                    Modifier.fillMaxWidth()
                }
                val controls: @Composable (Boolean) -> Unit = { stuck ->
                    ChromeFloatingBar(
                        state = controlBarHazeState, topOffset = topInset, height = PlaylistControlsHeight,
                        pinned = stuck, modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth().background(chromeHeaderColor())) {
                            CollectionActionsRow(
                                canPlay = songs.isNotEmpty(), favorite = isFavorite,
                                onPlay = playAll, onFavorite = onFavorite, onSelect = selection::start,
                            )
                            Box(Modifier.fillMaxWidth().height(.6.dp).alpha(dividerAlpha).background(MeloraAppearance.divider))
                        }
                    }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = !initialLoading,
                        overscrollEffect = edgeEffect,
                        modifier = stageModifier.fillMaxHeight().then(pagination),
                        contentPadding = chromeContentPadding(PaddingValues(bottom = 24.dp)),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (!selection.active) {
                            item(key = "detailHeader") {
                                if (largeSinglePane) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().then(bodyHazeModifier)
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CollectionHeroArtwork(
                                            image = artwork,
                                            artist = isArtist,
                                            size = 120.dp,
                                            cornerRadius = 16,
                                        )
                                        Spacer(Modifier.width(20.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = collection.title,
                                                fontSize = 22.sp,
                                                lineHeight = 28.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MeloraAppearance.textMain,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                text = header.primary,
                                                fontSize = 13.5.sp,
                                                lineHeight = 19.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MeloraAppearance.textSub,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (header.secondary.isNotBlank()) {
                                                Text(
                                                    text = header.secondary,
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 17.sp,
                                                    color = MeloraAppearance.textMuted,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(top = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    CollectionInfoHeader(
                                        image = artwork, artist = isArtist,
                                        primary = header.primary,
                                        secondary = header.secondary,
                                        primaryMaxLines = header.primaryMaxLines,
                                        modifier = bodyHazeModifier,
                                    )
                                }
                            }
                            if (!titleActions) item(key = "controlBar", contentType = "controls") {
                                Box(Modifier.fillMaxWidth().height(PlaylistControlsHeight)) { if (!pinned) controls(false) }
                            }
                        }
                        collectionTrackItems()
                    }
                    if (pinned && !selection.active) {
                        Box(Modifier.then(stageModifier).align(Alignment.TopCenter).padding(top = topInset)) { controls(true) }
                    }
                }
            }
        }
    }
    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}

/** 分栏交界只在翻页时渐隐，透出下方随封面变化的背景。 */
private fun Modifier.readingEdgeFade(pager: PagerState): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithCache {
        val width = minOf(28.dp.toPx(), size.width / 4f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val left = if (rtl) size.width - width else 0f
        val colors = listOf(Color.Black, Color.Black.copy(alpha = 0.45f), Color.Transparent)
        val fade = Brush.horizontalGradient(if (rtl) colors.reversed() else colors, left, left + width)
        onDrawWithContent {
            drawContent()
            val distance = abs(pager.currentPageOffsetFraction) * size.width
            if (distance > 0f && width > 0f) {
                drawRect(
                    fade, Offset(left, 0f), Size(width, size.height),
                    alpha = (distance / width).coerceAtMost(1f), blendMode = BlendMode.DstOut,
                )
            }
        }
    }

private val CompactReadingTabMinWidth = 48.dp
private val CompactReadingTabSize = 13.5.sp
private val CompactReadingTabGap = 10.dp
private val CompactReadingBarHeight = 44.dp

@Composable
private fun PlayerReadingTabs(
    pages: List<Int>,
    selectedPage: Int,
    modifier: Modifier,
    tabTagPrefix: String,
    compact: Boolean,
    onSelect: (Int) -> Unit,
) {
    val ink = FullPlayerTextPrimary
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = (if (compact) modifier else modifier.fillMaxWidth()).selectableGroup(),
        horizontalArrangement = if (compact) Arrangement.spacedBy(CompactReadingTabGap)
            else Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        pages.forEachIndexed { index, page ->
            val active = selectedPage == page
            val title = when (page) { 0 -> "信息"; 1 -> "封面"; else -> "歌词" }
            val interactions = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .widthIn(min = if (compact) CompactReadingTabMinWidth else 56.dp)
                    .heightIn(min = if (compact) CompactReadingBarHeight else 48.dp)
                    .testTag("$tabTagPrefix$page")
                    .selectable(
                        selected = active, role = Role.Tab,
                        interactionSource = interactions, indication = null,
                    ) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(index)
                    }
                    .contentPressFeedback(interactions),
                contentAlignment = if (compact) Alignment.CenterStart else Alignment.Center,
            ) {
                UnderlinedTabLabel(
                    indicatorColor = if (active) ink.copy(alpha = 0.72f) else Color.Transparent,
                    indicatorWidth = if (compact) 14.dp else 16.dp,
                    indicatorHeight = 2.dp,
                    verticalInset = if (compact) 3.dp else 6.dp,
                ) {
                    Text(
                        text = title,
                        fontSize = if (compact) CompactReadingTabSize else 14.5.sp,
                        maxLines = 1,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) ink else FullPlayerTextMuted.copy(alpha = 0.62f),
                    )
                }
            }
        }
    }
}

internal data class LandscapeImmersiveLayout(
    val leftPaneWidthDp: Float,
    val coverSideDp: Float,
    val coverXDp: Float,
    val coverYDp: Float,
    val lyricsXDp: Float,
    val lyricsYDp: Float,
    val lyricsWidthDp: Float,
    val lyricsHeightDp: Float,
)

internal fun landscapeImmersiveLayout(widthDp: Float, heightDp: Float): LandscapeImmersiveLayout {
    val leftPaneWidth = widthDp * 0.42f
    val gap = 20f
    val coverSide = minOf(leftPaneWidth * 0.82f, (heightDp - 58f).coerceAtLeast(0f) * 0.82f, 280f)
    val coverX = ((leftPaneWidth - coverSide) / 2f).coerceAtLeast(0f)
    val coverY = ((heightDp - coverSide - 26f) / 2f).coerceAtLeast(12f)
    val lyricsX = leftPaneWidth + gap
    val lyricsWidth = (widthDp - lyricsX).coerceAtLeast(0f)
    val lyricsHeight = (heightDp - 24f).coerceAtLeast(0f)
    return LandscapeImmersiveLayout(
        leftPaneWidthDp = leftPaneWidth,
        coverSideDp = coverSide,
        coverXDp = coverX,
        coverYDp = coverY,
        lyricsXDp = lyricsX,
        lyricsYDp = 12f,
        lyricsWidthDp = lyricsWidth,
        lyricsHeightDp = lyricsHeight,
    )
}

private data class HeadingLayout(
    val title: TextStyle,
    val subtitle: TextStyle,
    val titleLines: Int,
    val versionInSubtitle: Boolean,
    val gap: Dp,
    val height: Dp,
)

@Composable
private fun rememberHeadingLayout(poster: Boolean = false, compact: Boolean = false, shared: Boolean = false): HeadingLayout {
    val base = LocalTextStyle.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 2)
    return remember(base, density, measurer, poster, compact, shared) {
        val title = when {
            shared -> base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            poster -> base.copy(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
            compact -> base.copy(
                fontSize = CompactLandscapeTitleSize, lineHeight = 25.sp,
                fontWeight = FontWeight.Bold, lineBreak = LineBreak.Heading,
            )
            else -> base.copy(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
        }
        val subtitle = when {
            shared -> base.copy(fontSize = 10.5.sp, lineHeight = 17.sp, letterSpacing = 0.sp)
            poster -> base.copy(fontSize = 13.5.sp, lineHeight = 19.sp)
            else -> base.copy(fontSize = 12.sp, lineHeight = 20.sp)
        }
        val gap = if (poster) 4.dp else 2.dp
        // 用同一组混排字形预留字体回退的高度。两行分别按整像素测量，切歌不重新分配封面空间。
        val sample = "国あ한Ágj·♫"
        val lines = if (compact && !shared) 2 else 1
        val height = with(density) {
            val titlePx = measurer.measure(if (lines == 2) "$sample\n$sample" else sample, title).size.height
            val subtitlePx = measurer.measure(sample, subtitle).size.height
            (maxOf(titlePx, title.lineHeight.roundToPx() * lines) +
                maxOf(subtitlePx, subtitle.lineHeight.roundToPx()) + gap.roundToPx()).toDp()
        }
        HeadingLayout(title, subtitle, lines, shared, gap, height)
    }
}

private val compactPlayerVersionSuffix = Regex(
    """[(（](?:DJ[^()（）]*|Live(?:[ -][^()（）]+)?|(?:[^()（）]+\s)?Remix|Demo|[^()（）]+版)[)）]\s*$""",
    RegexOption.IGNORE_CASE,
)

private val radioVersionSuffix = Regex("""[(（][^()（）]*Radio(?: Edit)?[)）]$""", RegexOption.IGNORE_CASE)

@Composable
private fun PlayerHeading(
    track: UiTrack?,
    layout: HeadingLayout,
    animate: Boolean,
    modifier: Modifier,
    centered: Boolean = false,
) {
    val scale = rememberPlayerMotionScale()
    AnimatedContent(
        targetState = track,
        contentKey = { it?.audioUid },
        modifier = modifier.height(layout.height).clipToBounds(),
        transitionSpec = { playerHeadingTransition(if (animate) scale else 0f) },
        label = "playerHeading",
    ) { item ->
        val align = if (centered) TextAlign.Center else TextAlign.Start
        val rawTitle = item?.title ?: "未在播放"
        // 近方屏把版本移到歌手旁，给设备图标让位。曲名无障碍描述仍保留完整版本。
        val shared = layout.versionInSubtitle
        val versionSuffix = if (shared) remember(rawTitle) {
            (compactPlayerVersionSuffix.find(rawTitle) ?: radioVersionSuffix.find(rawTitle))
                ?.takeIf { rawTitle.take(it.range.first).isNotBlank() }
        } else null
        val versionColor = FullPlayerTextMuted
        val title = remember(rawTitle, layout.titleLines, versionColor, shared) {
            if (versionSuffix != null) return@remember AnnotatedString(rawTitle.take(versionSuffix.range.first).trimEnd())
            val versionStart = if (layout.titleLines == 2) compactPlayerVersionSuffix.find(rawTitle)?.range?.first else null
            buildAnnotatedString {
                append(rawTitle)
                if (versionStart != null && rawTitle.take(versionStart).isNotBlank()) {
                    // 文案与无障碍名称仍是完整歌名。版本后缀共用原有两行高度预算。
                    addStyle(
                        SpanStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = versionColor),
                        versionStart, rawTitle.length,
                    )
                }
            }
        }
        @Composable
        fun Title(text: AnnotatedString) {
            Text(
                text = text,
                modifier = if (shared) Modifier.padding(end = 30.dp).semantics {
                    if (versionSuffix != null) contentDescription = rawTitle
                } else Modifier,
                style = layout.title,
                color = FullPlayerTextPrimary,
                textAlign = align,
                maxLines = layout.titleLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            val version = title.spanStyles.singleOrNull()
            if (version == null) {
                Title(title)
            } else BoxWithConstraints {
                // 仅在单行放不下、主标题和版本各能放下一行时分段。保持原始文字与无障碍名称。
                val measurer = rememberTextMeasurer(cacheSize = 2)
                val width = constraints.maxWidth
                val fitted = remember(title, layout.title, width, measurer) {
                    if (measurer.measure(title, layout.title).size.width <= width) return@remember title
                    val separated = buildAnnotatedString {
                        append(title)
                        addStyle(ParagraphStyle(), version.start, title.length)
                    }
                    if (measurer.measure(separated, layout.title).size.width <= width) separated else title
                }
                Title(fitted)
            }
            val secondary = versionSuffix?.value?.trimEnd()?.drop(1)?.dropLast(1) ?: item?.album?.takeIf { it.isNotBlank() }
            Text(
                text = listOfNotNull(item?.artist, secondary).joinToString(" · "),
                style = layout.subtitle,
                color = FullPlayerTextMuted,
                textAlign = align,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = layout.gap),
            )
        }
    }
}

private fun AnimatedContentTransitionScope<UiTrack?>.playerHeadingTransition(scale: Float): ContentTransform {
    if (scale <= 0f) return (EnterTransition.None togetherWith ExitTransition.None).using(null)
    if (scale < 0.5f) return (fadeIn(tween(300)) togetherWith fadeOut(tween(200))).using(null)
    val distance = scale.coerceAtMost(1f) * scale.coerceAtMost(1f)
    val enter = slideInHorizontally(tween(300, easing = LinearOutSlowInEasing)) { (it * distance).toInt() } + fadeIn(tween(160))
    val exit = slideOutHorizontally(tween(200, easing = LinearOutSlowInEasing)) { -(it * distance).toInt() } + fadeOut(tween(120))
    return (enter togetherWith exit).using(null)
}

private data class PortraitCoverSpace(val normal: Dp, val immersive: Dp, val normalOrigin: Dp)

// 端点均为播放器视口内的像素。沉浸端点相对第 1 页测量，翻页偏移仅在放置时计入。
private class LandscapeArtworkAnchors {
    var root: LayoutCoordinates? = null
    var page: LayoutCoordinates? = null
    var lastPageOffset = 0f
    var normalViewport by mutableStateOf<Rect?>(null)
    private var normal by mutableStateOf<Rect?>(null)
    private var full by mutableStateOf<Rect?>(null)

    fun update(slot: LayoutCoordinates, immersive: Boolean) {
        val parent = (if (immersive) page else root)?.takeIf { it.isAttached } ?: return
        val bounds = parent.localBoundingBoxOf(slot, clipBounds = false)
        if (immersive) full = bounds else normal = bounds
    }

    fun bounds(progress: Float): Rect {
        val from = normal ?: full ?: return Rect.Zero
        return lerp(from, full ?: from, progress)
    }
}

@Composable
private fun LandscapeArtworkLayer(
    anchors: LandscapeArtworkAnchors,
    immersion: State<Float>,
    immersivePager: PagerState?,
    compact: Boolean,
    content: @Composable BoxScope.() -> Unit,
) {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    fun pageOffset() = if (immersivePager == null) anchors.lastPageOffset else
        (1 - immersivePager.currentPage - immersivePager.currentPageOffsetFraction) * direction
    val modifier = Modifier.fillMaxSize().clipToBounds().drawWithContent {
        val viewport = anchors.normalViewport
        val window = Rect(Offset.Zero, size)
        val clip = when {
            immersivePager != null -> window.translate(pageOffset() * size.width, 0f)
            compact && viewport != null -> lerp(viewport, window, immersion.value)
            else -> window
        }
        clipRect(clip.left, clip.top, clip.right, clip.bottom) { this@drawWithContent.drawContent() }
    }.layout { measurable, constraints ->
        val progress = immersion.value
        // 从不可见的相邻页退出时，在普通位置淡入，避免先画出整张沉浸封面。
        val fromOtherPage = immersivePager == null && abs(anchors.lastPageOffset) >= 1f
        val bounds = anchors.bounds(if (fromOtherPage) 0f else progress)
        val side = bounds.width.roundToInt().coerceAtLeast(0)
        val face = measurable.measure(Constraints.fixed(side, side))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val offset = when {
                immersivePager != null -> pageOffset().also { anchors.lastPageOffset = it }
                fromOtherPage -> 0f
                else -> anchors.lastPageOffset * progress
            }
            val inViewport = !compact || progress > 0f || anchors.normalViewport?.overlaps(bounds) != false
            if (side > 0 && abs(offset) < 1f && inViewport) {
                face.placeWithLayer((bounds.left + constraints.maxWidth * offset).roundToInt(), bounds.top.roundToInt()) {
                    alpha = if (fromOtherPage) 1f - progress else 1f
                }
            }
        }
    }
    Box(modifier, contentAlignment = Alignment.Center, content = content)
}

private val seekToLyric: (LyricLine) -> Unit = { PlaybackController.seekTo(it.startMs) }
private val playFromLyric: (LyricLine) -> Unit = { PlaybackController.seekTo(it.startMs, play = true) }

// 单独更新逐字时间时保留浏览位置，更换曲目或歌词行时重置。
@Composable
private fun lyricContentKey(lines: List<LyricLine>) = remember(lines) { lines.map { it.startMs to it.text } }

// 播放页 Page 1：默认封面歌词对齐左边沿，圆形/黑胶歌词居中。
@Composable
private fun PlayerCoverPage(
    state: PlayerUiState,
    immersive: Boolean,
    immersion: State<Float>,
    showTrackTime: Boolean,
    track: UiTrack?,
    lyrics: List<LyricLine>,
    compact: Boolean,
    miniLyricsEnabled: Boolean,
    wordLiftEnabled: Boolean,
    lyricsInCover: Boolean,
    largePortrait: Boolean,
    compactPortrait: Boolean,
    poster: HeadingLayout?,
    portraitSpace: PortraitCoverSpace?,
    centered: Boolean,
    twoPanes: Boolean,
    roundness: State<Float>,
    artwork: @Composable BoxScope.(Int) -> Unit,
    position: State<Long>,
    motionEnabled: Boolean,
    miniLyricMotionEnabled: Boolean,
    frame: State<com.leyu.melora.playback.LyricFrame>,
    onNavigateToLyrics: () -> Unit,
) {
    val lines = remember(track?.audioUid, track?.title, track?.artist, lyrics) { fullPlayerLyricsOrFallback(track, lyrics) }
    val canPlayLyrics = immersive && lyrics.isNotEmpty()
    val miniFontSize = if (largePortrait) 24f else if (compact) 12f else 16f
    val lineHeight = with(LocalDensity.current) { miniLyricLineHeight(miniFontSize).toDp() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // 横屏的两个独立布局只报告各自端点；连续插值由共有的封面完成。
        val t = if (twoPanes) (if (immersive) 1f else 0f) else immersion.value
        val paneWidth = maxWidth
        val targetLandscape = if (compact) landscapeImmersiveLayout(paneWidth.value, maxHeight.value) else null
        // 进出时用完整控件和系统栏的端点，避免从变化中的剩余空间重复推算封面大小。
        val normalPaneHeight = if (!immersive && t == 0f) maxHeight else portraitSpace?.normal ?: maxHeight
        val immersivePaneHeight = portraitSpace?.immersive ?: maxHeight
        val previewHeight = when {
            compact -> 28.dp
            twoPanes -> lineHeight * 5 + MiniLyricGap * 4
            else -> portraitMiniLyricsHeight(normalPaneHeight, lineHeight)
        }
        val normalLyricsVisible = miniLyricsEnabled && lyricsInCover && previewHeight > 0.dp
        // 极矮分屏将封面与当前句并排，避免把两者各裁到不足一行。
        val beside = compactPortrait && normalLyricsVisible && normalPaneHeight < previewHeight + 96.dp
        val reservedHeight = when {
            beside -> 4.dp
            compactPortrait -> if (normalLyricsVisible) previewHeight + 24.dp else 16.dp
            normalLyricsVisible -> previewHeight + 16.dp
            else -> 0.dp
        }
        val album = poster?.let { LocalDensity.current.playerPosterLayout(maxWidth, normalPaneHeight, it.height) }
        val normalSlot = album?.side ?: playerCoverSlot(if (beside) maxWidth * 0.34f else maxWidth, normalPaneHeight, reservedHeight)
        val floatingSide = when {
            targetLandscape != null -> targetLandscape.coverSideDp.dp
            lyricsInCover -> minOf(maxWidth * 0.75f, immersivePaneHeight * 0.40f)
            else -> minOf(maxWidth * 0.85f, maxHeight * 0.70f, 420.dp)
        }
        // 只有沉浸进度改变占位。三种样式共享中心和上下边界，缩小封面不会挤动下面的文字。
        // 并排时先让歌词移到封面下方，再展开；反向退出沿同一条路径。
        val coverTravel = if (beside) ((t - 0.25f) / 0.75f).coerceIn(0f, 1f) else t
        val slot = lerp(normalSlot, floatingSide, coverTravel)
        val normalBelowCover = if (normalLyricsVisible) previewHeight + 24.dp else 12.dp
        val remaining = (normalPaneHeight - normalSlot - (album?.reservedHeight ?: normalBelowCover)).coerceAtLeast(0.dp)
        val extraCoverToTitle = if (album != null) (remaining * 0.25f).coerceAtMost(4.dp) else 0.dp
        val roomyLyrics = largePortrait && !compactPortrait && normalLyricsVisible
        val normalTop = when {
            poster != null -> (remaining - extraCoverToTitle).coerceAtLeast(0.dp) * 0.55f
            compactPortrait -> {
                val below = if (normalLyricsVisible && !beside) previewHeight + 12.dp else 0.dp
                (normalPaneHeight - normalSlot - below).coerceAtLeast(0.dp) / 2
            }
            roomyLyrics -> minOf(12.dp, remaining)
            normalLyricsVisible && !compact -> remaining
            else -> remaining / 2
        }
        val immersiveTop = immersivePaneHeight * 0.04f
        val immersiveTimeHeight = 26.dp
        val timeHeight = immersiveTimeHeight * t
        val topSpace = if (lyricsInCover) lerp(normalTop, immersiveTop, t)
            else ((maxHeight - slot - timeHeight) / 2f).coerceAtLeast(0.dp)
        val immersiveLyricHeight = (immersivePaneHeight - immersiveTop - floatingSide - immersiveTimeHeight - 24.dp).coerceAtLeast(0.dp)
        val previewSlot = when {
            roomyLyrics -> (normalPaneHeight - normalSlot - normalTop - 20.dp).coerceAtLeast(0.dp)
            normalLyricsVisible -> previewHeight
            else -> 0.dp
        }
        val lyricHeight = lerp(previewSlot, immersiveLyricHeight, coverTravel)
        // 在屏幕坐标中定位当前句。海报直接在最终焦点淡入，预览提前靠近终点，退回时原路返回。
        val focusShift = if (!beside && portraitSpace != null && t > 0f && t < 1f) {
            val from = portraitSpace.normalOrigin + normalTop + normalSlot + previewSlot / 2
            val to = immersiveTop + floatingSide + immersiveTimeHeight + immersiveLyricHeight / 2
            (to - from) * (1f - t) * (if (normalLyricsVisible) t else 1f)
        } else 0.dp
        // 固定歌词列宽为 maxWidth，避免圆形/黑胶在沉浸多行阶段逐帧改变宽度引发反复换行与跳动。
        val lyricWidth = maxWidth
        // 切歌淡入只由歌曲和歌词状态驱动，沉浸进出不重置它。
        val opacity = if (normalLyricsVisible) rememberMiniLyricOpacity(
            track?.audioUid, lyrics.isEmpty(), motionEnabled && !MeloraAppearance.isEInk,
        ) else null
        val posterFadeEnd = 0.4f
        val previewMode = normalLyricsVisible && t < 0.5f
        val roundCover by remember(roundness) { derivedStateOf { roundness.value > 0f } }
        val lyricsContent: @Composable (Modifier) -> Unit = { lyricsModifier ->
            val preview = lyricsModifier.testTag("player-mini-lyrics")
            if (previewMode && opacity == null) {
                // 保留原有热区，等待期间不渲染或朗读「暂无歌词」。
                val interactions = remember { MutableInteractionSource() }
                Spacer(preview.clickable(
                    interactionSource = interactions, indication = null,
                    onClickLabel = "查看歌词", onClick = onNavigateToLyrics,
                ).contentPressFeedback(interactions))
            } else key(track?.audioUid, lyricContentKey(lines)) {
                LyricsViewport(
                    lines = lines, position = position,
                    config = LyricsUiConfig(fontSizeSp = miniFontSize, isWordLiftEnabled = wordLiftEnabled),
                    mini = previewMode, immersive = !previewMode,
                    previewProgress = if (normalLyricsVisible && !twoPanes) t else 0f,
                    frameState = frame, motionEnabled = if (previewMode) miniLyricMotionEnabled else motionEnabled,
                    centered = (centered && (!compact || immersive)) || largePortrait || compactPortrait,
                    miniCoverRoundness = if (previewMode && !twoPanes && roundCover) roundness else null,
                    modifier = preview
                        .then(
                            when {
                                !previewMode || roomyLyrics -> Modifier.lyricViewportFade()
                                !compact && previewHeight > lineHeight -> Modifier.lyricViewportFade(0.14f)
                                else -> Modifier
                            },
                        )
                        .graphicsLayer {
                            alpha = when {
                                poster != null -> (t - posterFadeEnd) / (1f - posterFadeEnd)
                                previewMode -> opacity?.value ?: 0f
                                else -> 1f
                            }
                        }
                        .then(if (!immersive && !previewMode) Modifier.clearAndSetSemantics {} else Modifier),
                    onLineClick = when {
                        !immersive && previewMode -> { _ -> onNavigateToLyrics() }
                        canPlayLyrics -> seekToLyric
                        else -> null
                    },
                    onPlayLine = if (canPlayLyrics) playFromLyric else null,
                    onTogglePlayback = if (canPlayLyrics) PlaybackController::toggle else null,
                )
            }
        }
        // 时间显隐只影响文字，保留原来的高度和歌词焦点。
        val trackTime: @Composable () -> Unit = {
            if (t > 0f) {
                val animate = motionEnabled && !MeloraAppearance.isEInk
                Box(Modifier.height(timeHeight).graphicsLayer { alpha = immersion.value }) {
                    AnimatedVisibility(
                        visible = showTrackTime,
                        enter = if (animate) fadeIn(tween(180, easing = LinearOutSlowInEasing)) else EnterTransition.None,
                        exit = if (animate) fadeOut(tween(220)) else ExitTransition.None,
                    ) {
                        ImmersiveTrackTime(position, state.durationMs, Modifier.fillMaxHeight())
                    }
                }
            }
        }
        if (targetLandscape != null || beside) {
            val coverX = targetLandscape?.coverXDp?.dp ?: (maxWidth - slot) / 2 * coverTravel
            val coverY = targetLandscape?.coverYDp?.dp ?: topSpace
            Box(Modifier.fillMaxSize()) {
                Column(
                    Modifier.offset(x = coverX, y = coverY).width(slot),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(slot), contentAlignment = Alignment.Center) { artwork(18) }
                    trackTime()
                }
                if (targetLandscape != null) {
                    lyricsContent(Modifier.offset(x = targetLandscape.lyricsXDp.dp, y = targetLandscape.lyricsYDp.dp)
                        .size(targetLandscape.lyricsWidthDp.dp, targetLandscape.lyricsHeightDp.dp)
                        .graphicsLayer { alpha = immersion.value })
                } else {
                    // 与预览转正文同步，正文开始换行时已是完整列宽。
                    val x = (normalSlot + 12.dp) * (2f - 4f * t).coerceIn(0f, 1f)
                    val y = lerp((normalPaneHeight - previewSlot) / 2, coverY + slot + timeHeight + 12.dp, (4f * t).coerceAtMost(1f))
                    lyricsContent(Modifier.offset(x, y).size((paneWidth - x).coerceAtLeast(0.dp), lyricHeight))
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(topSpace))
                Box(Modifier.fillMaxWidth().height(slot), contentAlignment = Alignment.Center) {
                    val shrink = if (album == null) 0.08f else 0.04f
                    val side = slot - normalSlot * (shrink * roundness.value * (1f - t))
                    Box(Modifier.size(side), contentAlignment = Alignment.Center) {
                        artwork(if (album != null) playerCoverRadius(side) else 18)
                    }
                }
                trackTime()
                // 海报标题和沉浸歌词依次使用封面下方的空间，避免隐形标题挤动歌词焦点。
                if (album != null && t < posterFadeEnd) {
                    Spacer(Modifier.height((album.gap + extraCoverToTitle) * (1f - t)))
                    PlayerHeading(
                        track = track,
                        layout = poster,
                        animate = motionEnabled && !MeloraAppearance.isEInk,
                        centered = centered,
                        modifier = Modifier.width(album.column)
                            .graphicsLayer { alpha = 1f - t / posterFadeEnd }
                            .then(if (immersive) Modifier.clearAndSetSemantics {} else Modifier)
                            .testTag("player-poster-heading"),
                    )
                } else if (normalLyricsVisible || (lyricsInCover && t >= posterFadeEnd)) {
                    // 视口中心就是歌词焦点。只收窄上下边缘，歌词不会盖住封面或操作栏。
                    val trim = minOf(lyricHeight, abs(focusShift.value).dp * 2)
                    Spacer(Modifier.height(12.dp + if (focusShift > 0.dp) trim else 0.dp))
                    lyricsContent(Modifier.width(lyricWidth).height(lyricHeight - trim))
                }
            }
        }
    }
}

// 全屏和 mini 只使用同一渲染核心，外层保留字号/对齐工具与视口遮罩。
@Composable
private fun LyricsPage(
    track: UiTrack?,
    lyrics: List<LyricLine>,
    position: androidx.compose.runtime.State<Long>,
    motionEnabled: Boolean,
    frame: androidx.compose.runtime.State<com.leyu.melora.playback.LyricFrame>,
    config: LyricsUiConfig,
    immersive: Boolean,
    immersion: androidx.compose.runtime.State<Float>,
    onConfigChange: (LyricsUiConfig) -> Unit,
    onOpenSource: () -> Unit,
    toolsPadding: PaddingValues = PaddingValues(0.dp),
    durationMs: Long = 0L,
    stageMode: Boolean = false,
    playing: Boolean = false,
    isVisible: Boolean = true,
    onImmersiveChange: (Boolean) -> Unit = {},
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    largeDisplay: Boolean = false,
    compactLandscape: Boolean = false,
    sharedTransport: Boolean = false,
    toolsInHeader: Boolean = false,
    lyricsTestTag: String = "player-full-lyrics",
) {
    val hasLyrics = lyrics.isNotEmpty()
    val lines = remember(track?.audioUid, track?.title, track?.artist, lyrics) { fullPlayerLyricsOrFallback(track, lyrics) }
    val contentKey = lyricContentKey(lines)
    if (stageMode) {
        val eInk = MeloraAppearance.isEInk
        var controlsVisible by remember(stageMode) { mutableStateOf(false) }
        var controlInteraction by remember { mutableIntStateOf(0) }
        LaunchedEffect(stageMode, isVisible, controlsVisible, controlInteraction, track?.audioUid) {
            if (!stageMode || !isVisible) controlsVisible = false
            else if (controlsVisible) { delay(3_000); controlsVisible = false }
        }
        val interact: () -> Unit = { controlsVisible = true; controlInteraction++ }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { interact() },
        ) {
            key(track?.audioUid, contentKey) {
                ImmersiveStageLyrics(
                    track = track,
                    durationMs = durationMs,
                    playing = playing,
                    isVisible = isVisible,
                    lines = lines,
                    position = position,
                    frameState = frame,
                    config = config,
                    motionEnabled = motionEnabled,
                    modifier = Modifier.fillMaxSize().testTag(lyricsTestTag),
                )
            }
            AnimatedVisibility(
                visible = controlsVisible && isVisible,
                enter = if (eInk) EnterTransition.None else fadeIn(tween(120)),
                exit = if (eInk) ExitTransition.None else fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
            ) {
                ImmersivePlaybackControls(
                    playing = playing,
                    onPrevious = { interact(); onPrevious() },
                    onToggle = { interact(); PlaybackController.toggle() },
                    onNext = { interact(); onNext() },
                    onExit = { onImmersiveChange(false) },
                )
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        val effectiveConfig = when {
            largeDisplay && !immersive -> config.copy(fontSizeSp = (config.fontSizeSp + 4f).coerceAtMost(34f))
            compactLandscape && !immersive && !sharedTransport -> config.copy(fontSizeSp = (config.fontSizeSp + 2f).coerceAtMost(30f))
            else -> config
        }
        key(track?.audioUid, contentKey) {
            LyricsViewport(
                lines = lines,
                position = position,
                config = effectiveConfig,
                frameState = frame,
                motionEnabled = motionEnabled,
                immersive = immersive,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag(lyricsTestTag)
                    .lyricViewportFade(if (compactLandscape) 0.12f else 0.16f),
                onLineClick = if (hasLyrics) seekToLyric else null,
                onPlayLine = if (hasLyrics) playFromLyric else null,
                onTogglePlayback = if (hasLyrics) PlaybackController::toggle else null,
            )
        }
        if (!toolsInHeader) {
            Box(Modifier.immersionChrome(immersion).padding(toolsPadding), contentAlignment = Alignment.CenterStart) {
                LyricsSettingsTools(lyrics, config, onConfigChange, onOpenSource)
            }
        }
    }
}

/** 工具在同一行内展开。窄栏可以横向滚动选项，歌词视口高度不变。 */
@Composable
private fun LyricsSettingsTools(
    lyrics: List<LyricLine>,
    config: LyricsUiConfig,
    onConfigChange: (LyricsUiConfig) -> Unit,
    onOpenSource: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: Boolean = false,
    collapsedTabs: (@Composable () -> Unit)? = null,
) {
    val desktopLyricsEnabled by MeloraSettings.showDesktopLyrics.collectAsStateWithLifecycle()
    val onDesktopLyricsChanged = rememberDesktopLyricsToggle()
    var expanded by remember { mutableStateOf(false) }
    val accent = FullPlayerSheetPrimaryBlue
    val ink = FullPlayerTextPrimary
    val chipInteraction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val panel: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        Box(
            Modifier.weight(1f).height(36.dp).padding(start = if (trailing) 8.dp else 2.dp),
            contentAlignment = if (trailing) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            LyricsToolsPanel(expanded, lyrics, config, onConfigChange, onOpenSource, desktopLyricsEnabled, onDesktopLyricsChanged)
        }
    }
    Row(
        modifier = modifier.fillMaxWidth().height(if (trailing) CompactReadingBarHeight else 36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 近方屏展开工具时占用标签原位，不压缩歌词，也不挤出右侧的收起按钮。
        if (collapsedTabs != null && !expanded) {
            Box(Modifier.weight(1f)) { collapsedTabs() }
        } else if (trailing) panel()
        Box(
            modifier = Modifier
                .size(if (trailing) CompactReadingBarHeight else 36.dp)
                .clickable(
                    interactionSource = chipInteraction,
                    indication = null,
                    role = Role.Button,
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    expanded = !expanded
                }
                .semantics { contentDescription = if (expanded) "收起歌词设置" else "展开歌词设置" },
            contentAlignment = if (trailing) Alignment.Center else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .width(26.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (expanded) accent.copy(alpha = 0.16f) else ink.copy(alpha = 0.10f))
                    .border(
                        width = 0.5.dp,
                        color = if (expanded) accent.copy(alpha = 0.36f) else ink.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(11.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val labelSize = with(LocalDensity.current) { 11.sp.toDp().coerceAtMost(15.dp).toSp() }
                Text(
                    text = "词",
                    fontSize = labelSize,
                    lineHeight = labelSize,
                    fontWeight = FontWeight.Bold,
                    color = if (expanded) ink else ink.copy(alpha = 0.85f),
                    style = LocalTextStyle.current.copy(
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both,
                        ),
                    ),
                    modifier = Modifier.offset(y = (-0.5).dp),
                )
            }
        }
        if (!trailing) panel()
    }
}

@Composable
internal fun LyricsToolsPanel(
    expanded: Boolean,
    lyrics: List<LyricLine>,
    config: LyricsUiConfig,
    onConfigChange: (LyricsUiConfig) -> Unit,
    onOpenSource: () -> Unit,
    desktopLyricsEnabled: Boolean,
    onDesktopLyricsChanged: (Boolean) -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val disabledEffects = "墨水屏模式下关闭".takeIf { eInk }
    AnimatedVisibility(
        visible = expanded,
        enter = if (eInk) EnterTransition.None
            else expandHorizontally(tween(220, easing = LinearOutSlowInEasing), expandFrom = Alignment.Start) + fadeIn(tween(140)),
        exit = if (eInk) ExitTransition.None
            else shrinkHorizontally(tween(180), shrinkTowards = Alignment.Start) + fadeOut(tween(120)),
    ) {
        // 按整首判断，混合歌词换行时按钮不闪动，也不改写用户偏好。
        val canLift = remember(lyrics) { lyrics.any { it.supportsWordLift } }
        val liftDisabledReason = disabledEffects ?: "需要原始逐字时间".takeUnless { canLift }
        Row(
            Modifier.height(36.dp).horizontalScroll(rememberScrollState()).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LyricsToolButton(
                DuotoneIcons.Lyrics,
                if (desktopLyricsEnabled) "关闭桌面歌词" else "开启桌面歌词",
                isSelected = desktopLyricsEnabled,
            ) { onDesktopLyricsChanged(!desktopLyricsEnabled) }
            LyricsToolButton(DuotoneIcons.Song, "歌词来源与写入", onClick = onOpenSource)
            LyricsToolDivider()
            LyricsToolButton(
                DuotoneIcons.Undo,
                "重置字号，恢复${LyricsUiConfig.DEFAULT_FONT_SIZE_SP.toInt()}sp",
                iconSize = 19.dp,
                enabled = config.fontSizeSp != LyricsUiConfig.DEFAULT_FONT_SIZE_SP,
            ) { onConfigChange(config.resetFontSize()) }
            LyricsToolButton(Icons.Rounded.FormatSize, "减小字号，当前${config.fontSizeSp.toInt()}sp", iconSize = 19.dp, enabled = config.fontSizeSp > LyricsUiConfig.FONT_SIZE_MIN_SP) {
                onConfigChange(config.resizeBy(-1))
            }
            LyricsToolButton(Icons.Rounded.FormatSize, "增大字号，当前${config.fontSizeSp.toInt()}sp", iconSize = 24.dp, enabled = config.fontSizeSp < LyricsUiConfig.FONT_SIZE_MAX_SP) {
                onConfigChange(config.resizeBy(1))
            }
            LyricsToolDivider()
            LyricsToolButton(
                if (config.isCentered) Icons.Rounded.FormatAlignCenter else Icons.AutoMirrored.Rounded.FormatAlignLeft,
                "居中对齐", iconSize = 20.dp, isSelected = config.isCentered,
            ) { onConfigChange(config.copy(isCentered = !config.isCentered)) }
            LyricsToolButton(MeloraIcons.LyricsBold, "加粗歌词", isSelected = config.isBold) {
                onConfigChange(config.copy(isBold = !config.isBold))
            }
            LyricsToolDivider()
            LyricsToolButton(
                DuotoneIcons.LyricsBlur, "虚化非当前歌词",
                isSelected = !eInk && config.isBlurEnabled, disabledReason = disabledEffects,
            ) {
                onConfigChange(config.copy(isBlurEnabled = !config.isBlurEnabled))
            }
            LyricsToolButton(
                DuotoneIcons.WordLift, "逐字微浮起",
                isSelected = liftDisabledReason == null && config.isWordLiftEnabled, disabledReason = liftDisabledReason,
            ) {
                onConfigChange(config.copy(isWordLiftEnabled = !config.isWordLiftEnabled))
            }
        }
    }
}

@Composable
private fun LyricsToolDivider() {
    Box(Modifier.padding(horizontal = 3.dp).width(1.dp).height(16.dp).background(FullPlayerTextMuted.copy(alpha = 0.22f)))
}

@Composable
private fun LyricsToolButton(
    icon: ImageVector,
    label: String,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
    isSelected: Boolean? = null,
    disabledReason: String? = null,
    onClick: () -> Unit,
) {
    val accent = FullPlayerSheetPrimaryBlue
    val haptics = LocalHapticFeedback.current
    val canClick = enabled && disabledReason == null
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .clickable(enabled = canClick, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .semantics {
                contentDescription = label
                isSelected?.let { selected = it }
                disabledReason?.let { stateDescription = it }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, contentDescription = null,
            tint = when {
                !canClick -> FullPlayerTextMuted.copy(alpha = 0.35f)
                isSelected == true -> accent
                else -> FullPlayerTextMuted
            },
            modifier = Modifier.size(iconSize),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimerSettingsBottomSheet(
    speedRow: @Composable () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val sleepTimer = PlaybackController.sleepTimer
    val timerState = remember { SliderState(value = sleepTimer.configuredMinutes.toFloat(), steps = 16, trackRange = 5f..90f) }
    var extendToFinishTrack by remember { mutableStateOf(sleepTimer.extendToFinishTrack) }
    val sleepRemaining by PlaybackController.sleepRemaining.collectAsStateWithLifecycle()

    val colors = LocalPlayerColors.current

    WithMeloraSheetTheme(darkTheme = colors.isDark) {
        val palette = currentMeloraSheetPalette()
        MeloraBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = colors.sheetBackground,
            frost = SheetFrost.Standard,
            dragHandle = { MeloraSheetHandle(color = colors.sheetTextMuted.copy(alpha = 0.25f)) },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 8.dp, end = 8.dp, bottom = 20.dp),
            ) {
                SheetActionTitle(DuotoneIcons.Timer, "睡眠与播放设置", Modifier.padding(horizontal = 12.dp))
                SheetActionDivider()
                Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) { speedRow() }
                TimerSwitchRow(
                    title = "睡眠定时",
                    description = when (val remaining = sleepRemaining) {
                        null -> "到期自动暂停播放"
                        0 -> "播完当前歌曲后停止"
                        else -> "剩余 " + formatClock(remaining * 1_000L)
                    },
                    checked = sleepRemaining != null,
                ) { enabled ->
                    if (enabled) PlaybackController.setSleepTimer(timerState.value.toInt(), extendToFinishTrack)
                    else PlaybackController.cancelSleepTimer()
                }
                if (sleepRemaining != null) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        val duration = timerState.value.toInt().toString() + " 分钟"
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("定时时长", Modifier.weight(1f), fontSize = 14.sp,
                                fontWeight = FontWeight.Medium, color = palette.textMain)
                            Text(duration, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.brand)
                        }
                        Slider(
                            state = timerState,
                            modifier = Modifier.semantics {
                                contentDescription = "定时时长"
                                stateDescription = duration
                            },
                            onValueChange = { timerState.value = it },
                            onValueChangeFinished = {
                                PlaybackController.setSleepTimer(timerState.value.toInt(), extendToFinishTrack)
                            },
                            thumb = {
                                Box(Modifier.size(16.dp).clip(CircleShape).background(palette.brand))
                            },
                            colors = SliderDefaults.colors(
                                activeTrackColor = palette.brand,
                                inactiveTrackColor = palette.softFill,
                            ),
                        )
                    }
                }
                TimerSwitchRow(
                    title = "播完当前歌曲后再停止",
                    description = "倒计时结束后，等当前歌曲播完再暂停",
                    checked = extendToFinishTrack,
                ) { value ->
                    extendToFinishTrack = value
                    sleepTimer.updateExtendToFinishTrack(value)
                }
            }
        }
    }
}

@Composable
private fun TimerSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 68.dp).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textMain)
            Text(description, fontSize = 12.sp, lineHeight = 18.sp, color = palette.textSub,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
        }
        Switch(checked = checked, onCheckedChange = null, colors = meloraSwitchColors())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackSpeedRow(
    currentSpeed: Float,
    onSpeedChange: ((Float) -> Float) -> Boolean,
) {
    val palette = currentMeloraSheetPalette()
    val haptics = LocalHapticFeedback.current
    val speed = currentSpeed
    val speedText = speed.toString().removeSuffix(".0") + "×"
    fun step(delta: Float): Boolean {
        val changed = onSpeedChange { normalizePlaybackSpeed(it + delta) }
        if (changed) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        return changed
    }
    // 给小数倍速预留相同宽度，窄窗大字号下整组换行，连按时保持触点不动。
    val speedWidth = maxOf(54.dp, with(LocalDensity.current) { 44.sp.toDp() })
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("播放倍速", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textMain)
        Row(
            Modifier.clip(CircleShape)
                .background(if (palette.isEInk) palette.card else palette.textMain.copy(alpha = 0.055f))
                .then(if (palette.isEInk) Modifier.border(1.dp, palette.textSub, CircleShape) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SpeedStepButton(MeloraIcons.Minus, "降低 $PLAYBACK_SPEED_STEP 倍速", speed > MIN_PLAYBACK_SPEED) {
                step(-PLAYBACK_SPEED_STEP)
            }
            Box(
                modifier = Modifier.width(speedWidth).heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClickLabel = "恢复 1 倍速") {
                        val _ = onSpeedChange { 1f }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(speedText, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    color = palette.textMain,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"), maxLines = 1)
            }
            SpeedStepButton(MeloraIcons.Add, "提高 $PLAYBACK_SPEED_STEP 倍速", speed < MAX_PLAYBACK_SPEED) {
                step(PLAYBACK_SPEED_STEP)
            }
        }
    }
}

@Composable
private fun SpeedStepButton(icon: ImageVector, label: String, enabled: Boolean, onStep: () -> Boolean) {
    val palette = currentMeloraSheetPalette()
    val interactions = remember { MutableInteractionSource() }
    val step by rememberUpdatedState(onStep)
    var repeated by remember(enabled) { mutableStateOf(false) }
    // 复用按钮的按压和取消信号，滚动抽屉时停止连调，长按抬手不多走一档。
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        interactions.interactions.collectLatest { event ->
            when (event) {
                is PressInteraction.Press -> {
                    repeated = false
                    delay(400)
                    repeated = true
                    while (step()) delay(150)
                }
                is PressInteraction.Cancel -> repeated = false
            }
        }
    }
    IconButton(
        onClick = {
            if (!repeated) { val _ = step() }
            repeated = false
        },
        enabled = enabled, interactionSource = interactions, modifier = Modifier.size(48.dp),
    ) {
        Icon(icon, label, Modifier.size(21.dp), tint = if (enabled) palette.textMain else palette.textMuted)
    }
}

private val audioEffectIcons by lazy {
    mapOf(
        AudioEffects.OFF to DuotoneIcons.Vinyl,
        "soft" to DuotoneIcons.Headphones,
        "pop" to DuotoneIcons.Song,
        "vocal" to DuotoneIcons.Vocal,
        "speech" to DuotoneIcons.Book,
        "rock" to DuotoneIcons.Rock,
        "warm" to DuotoneIcons.Flame,
        "bass" to DuotoneIcons.Bass,
    )
}

private val ToneIconSize = 42.dp
private val EqualizerPageSpacing = 12.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioEffectsBottomSheet(
    onDismiss: () -> Unit,
    colors: PlayerColors = LocalPlayerColors.current,
    signalKey: PlaybackSignalKey? = null,
) {
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val tuning by MeloraSettings.soundTuning.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    var notice by remember(signalKey) { mutableStateOf<String?>(null) }
    fun update(next: SoundTuning) {
        val enabling = !MeloraSettings.soundTuning.value.preset.enabled && next.preset.enabled
        val output = if (enabling) AudioOutputSignal.state.value else null
        MeloraSettings.updateSoundTuning(next)
        if (!next.preset.enabled) notice = null
        if (enabling && MeloraSettings.soundTuning.value == next) {
            notice = output?.takeIf { it.routed && it.matches(signalKey, UsbExclusiveAudio.state.value) }?.tuningNotice
        }
    }
    WithMeloraSheetTheme(darkTheme = colors.isDark) {
        val palette = currentMeloraSheetPalette()
        MeloraBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = colors.sheetBackground,
            frost = SheetFrost.Standard,
        ) {
            BackHandler(enabled = editing) { editing = false }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val presets = remember { listOf(AudioEffects.preset(AudioEffects.OFF)) + AudioEffects.tones }
                val label = LocalTextStyle.current.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium)
                val measurer = rememberTextMeasurer(cacheSize = presets.size)
                val widest = presets.maxOf {
                    measurer.measure(stringResource(it.label), style = label, softWrap = false).size.width
                }
                val cell = maxOf(48.dp, with(LocalDensity.current) { widest.toDp() } + 4.dp)
                val columns = when {
                    maxWidth >= cell * 4 + 44.dp -> 4
                    maxWidth >= cell * 2 + 36.dp -> 2
                    else -> 1
                }
                val equalizer = graphicEqualizerLayout(maxWidth - GraphicEqualizerInset * 2, maxHeight)
                // 为两页中较高的一页预留空间，短窗口内整页滚动，推入或返回时把手不跳动。
                val extraRows = presets.size / columns - 2
                val presetHeight = 324.dp + 84.dp * extraRows
                val editorHeight = 48.dp + EqualizerPageSpacing * 2 + equalizer.height
                val fontGrowth = with(LocalDensity.current) { (54.sp.toDp() - 54.dp).coerceAtLeast(0.dp) }
                DetailPageHost(
                    target = Unit.takeIf { editing },
                    modifier = Modifier.height(maxOf(presetHeight, editorHeight) + fontGrowth),
                    detailBackground = Color.Transparent,
                    detail = { EqualizerPage(tuning, equalizer, onBack = { editing = false }, onChange = ::update) },
                ) {
                    TuningPresets(tuning, presets.chunked(columns), onOpen = { editing = true }, onChange = ::update)
                }
                TuningFeedback(tuning.preset, notice) { notice = null }
            }
        }
    }
}

@Composable
private fun TuningPresets(
    tuning: SoundTuning,
    rows: List<List<AudioEffects.Preset>>,
    onOpen: () -> Unit,
    onChange: (SoundTuning) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val manual = tuning.isManual
    val tint = if (manual) palette.brand else palette.titleAction
    val pageActive = LocalPageActive.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .focusProperties { canFocus = pageActive }.padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SheetActionTitle(null, stringResource(R.string.dsp_tone_title), Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(12.dp))
                    .selectable(manual, role = Role.Button, onClick = onOpen)
                    .heightIn(min = 48.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DuotoneIcons.Tune, null, Modifier.size(19.dp), tint = tint)
                Text(stringResource(R.string.dsp_equalizer), color = tint, fontSize = 14.sp,
                    fontWeight = if (manual && palette.isEInk) FontWeight.Bold else FontWeight.Medium)
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { item ->
                        val off = item.id == AudioEffects.OFF
                        AudioToneTile(
                            preset = item,
                            selected = tuning.tone == item.id && !(off && tuning.concert),
                            onClick = {
                                val latest = MeloraSettings.soundTuning.value
                                onChange(latest.copy(tone = item.id, concert = !off && latest.concert))
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        SheetActionDivider()
        val hall = stringResource(R.string.dsp_hall)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(DuotoneIcons.Concert, null, Modifier.size(20.dp), tint = palette.titleAction)
            Text(hall, Modifier.weight(1f), color = palette.textMain, fontSize = 15.sp)
            Switch(
                checked = tuning.concert,
                onCheckedChange = { onChange(MeloraSettings.soundTuning.value.copy(concert = it)) },
                modifier = Modifier.semantics { contentDescription = hall },
                colors = meloraSwitchColors(),
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun EqualizerPage(
    tuning: SoundTuning,
    layout: GraphicEqualizerLayout,
    onBack: () -> Unit,
    onChange: (SoundTuning) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val manual = tuning.isManual
    var band by remember { mutableStateOf<Int?>(null) }
    val pageActive = LocalPageActive.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .focusProperties { canFocus = pageActive }.padding(horizontal = GraphicEqualizerInset)) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(MeloraIcons.Back, stringResource(R.string.dsp_back), tint = palette.textMain)
            }
            SheetActionTitle(null, stringResource(R.string.dsp_eq), Modifier.weight(1f))
            BoxWithConstraints(Modifier.weight(0.95f), contentAlignment = Alignment.CenterEnd) {
                val active = band
                val restore = stringResource(R.string.dsp_restore)
                val style = LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
                // 换行高度按最长操作预留，避免首次拖动或恢复时推杆移出指尖。
                val measured = rememberTextMeasurer().measure(restore, style, constraints = constraints)
                val slot = Modifier.heightIn(min = with(LocalDensity.current) { measured.size.height.toDp() })
                if (active != null && maxWidth >= with(LocalDensity.current) { 133.sp.toDp() }) {
                    val hz = GraphicEq.frequencies[active]
                    val gain = graphicEqGainLabel(tuning.curve.gains[active])
                    Text("$hz Hz  $gain dB", color = palette.brand, fontSize = 13.sp,
                        style = style.copy(fontFeatureSettings = "tnum"), maxLines = 1)
                } else if (manual || tuning.hasManualCurve) {
                    TextButton(
                        modifier = slot,
                        contentPadding = PaddingValues(0.dp),
                        enabled = active == null,
                        onClick = {
                            val latest = MeloraSettings.soundTuning.value
                            onChange(if (manual) latest.resetManual() else latest.copy(tone = SoundTuning.MANUAL))
                        },
                    ) { Text(if (manual) stringResource(R.string.dsp_reset) else restore, style = style) }
                } else if (tuning.tone != AudioEffects.OFF) {
                    Text(stringResource(tuning.preset.label), slot.wrapContentHeight(),
                        color = palette.textSub, fontSize = 13.sp, style = style)
                } else Spacer(slot)
            }
        }
        Spacer(Modifier.height(EqualizerPageSpacing))
        GraphicEqualizer(layout, tuning.curve, tuning.baseCurve, band, onActiveBandChange = { band = it }) { index, gain ->
            onChange(MeloraSettings.soundTuning.value.withGain(index, gain))
        }
        Spacer(Modifier.height(EqualizerPageSpacing))
    }
}

@Composable
private fun TuningFeedback(preset: AudioEffects.Preset, notice: String?, clearNotice: () -> Unit) {
    val result by AudioEffects.state.collectAsStateWithLifecycle()
    val failed = result.phase == AudioEffects.Phase.Failed && result.preset == preset && preset.enabled
    val message = if (failed) result.message ?: stringResource(R.string.dsp_failed) else notice
    if (message == null) return
    var visible by remember(message) { mutableStateOf(true) }
    LaunchedEffect(message) {
        if (failed) clearNotice()
        delay(2400)
        visible = false
        clearNotice()
    }
    if (!visible) return
    val palette = currentMeloraSheetPalette()
    val gap = with(LocalDensity.current) { 36.dp.roundToPx() }
    val position = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
            ) = IntOffset(anchorBounds.center.x - popupContentSize.width / 2,
                (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(gap))
        }
    }
    Popup(
        popupPositionProvider = position,
        properties = PopupProperties(
            flags = FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE,
            excludeFromSystemGesture = false,
        ),
    ) {
        Text(
            message,
            Modifier.padding(horizontal = 16.dp).background(palette.textMain, RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.sheet, fontSize = 14.sp,
        )
    }
}

@Composable
private fun AudioToneTile(
    preset: AudioEffects.Preset,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val palette = currentMeloraSheetPalette()
    val target = if (selected) 1f else 0f
    val progress = if (palette.isEInk) target else animateFloatAsState(target, tween(150), label = "tone").value
    val fill = when {
        palette.isEInk -> palette.textMain
        palette.isDark -> DarkGlass.selectedFill
        else -> LightSheetFrost.activeCard
    }
    val active = when {
        palette.isEInk -> palette.textMain
        palette.isDark -> DarkGlass.selectedText
        else -> LightSheetFrost.activeText
    }
    Column(
        modifier.clip(RoundedCornerShape(12.dp))
            .selectable(selected, role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.size(ToneIconSize).background(fill.copy(alpha = fill.alpha * progress), CircleShape)
                .testTag("tone-icon-${preset.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(audioEffectIcons.getValue(preset.id), null, Modifier.size(24.dp),
                tint = lerp(palette.titleAction, if (palette.isEInk) palette.sheet else active, progress))
        }
        Text(
            stringResource(preset.label), textAlign = TextAlign.Center,
            fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium,
            color = lerp(palette.textMain, active, progress),
        )
    }
}

/** 保留同一组控件与测量，缩短其占位同时向下淡出；退出从当前进度反向恢复。 */
private fun Modifier.immersionChrome(progress: androidx.compose.runtime.State<Float>): Modifier =
    this.clipToBounds().then(if (progress.value > 0.99f) Modifier.clearAndSetSemantics {} else Modifier)
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val visible = 1f - progress.value
            layout(placeable.width, (placeable.height * visible).roundToInt()) {
                placeable.placeRelativeWithLayer(0, (placeable.height * (1f - visible) * 0.3f).roundToInt()) {
                    alpha = visible
                }
            }
        }

@Composable
private fun ImmersiveTrackTime(position: androidx.compose.runtime.State<Long>, durationMs: Long, modifier: Modifier) {
    val seconds by remember(position) { derivedStateOf { position.value / 1_000L } }
    Text("${formatClock(seconds * 1_000L)} / ${formatClock(durationMs)}", modifier = modifier,
        color = FullPlayerTextMuted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
}

@Composable
internal fun ImmersivePlaybackControls(
    playing: Boolean,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onExit: () -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    Row(Modifier.clip(RoundedCornerShape(24.dp))
        .background(if (eInk) Color.White else LocalPlayerColors.current.cardSurface.copy(alpha = 0.92f))
        .then(if (eInk) Modifier.border(1.dp, Color.Black, RoundedCornerShape(24.dp)) else Modifier)
        .padding(horizontal = 4.dp).testTag("immersive-playback-controls"),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious) { Icon(Icons.Rounded.SkipPrevious, "上一首", tint = FullPlayerTextPrimary) }
        IconButton(onClick = onToggle) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            if (playing) "暂停" else "播放", tint = FullPlayerTextPrimary) }
        IconButton(onClick = onNext) { Icon(Icons.Rounded.SkipNext, "下一首", tint = FullPlayerTextPrimary) }
        IconButton(onClick = onExit) { Icon(MeloraIcons.Close, "退出沉浸播放", tint = FullPlayerTextPrimary) }
    }
}
