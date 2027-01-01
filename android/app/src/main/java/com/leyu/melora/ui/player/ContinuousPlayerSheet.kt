package com.leyu.melora.ui.player

import androidx.compose.ui.graphics.Color
import com.leyu.melora.ui.common.LocalListEdgeEnabled
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.PageBackHandler as BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.LyricTimeline
import com.leyu.melora.playback.nextLeadStart
import com.leyu.melora.playback.readingEndMs
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.AccentRed
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraCardDark
import com.leyu.melora.ui.theme.SystemBarsAppearance
import com.leyu.melora.ui.theme.LocalForceHideStatusBar
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ContinuousPlayerSheet(
    playback: State<PlayerUiState>,
    modifier: Modifier = Modifier,
    backState: PlayerSheetBackState = rememberPlayerSheetBackState(),
    navigationHeight: Dp = 0.dp,
    onSeek: (Long) -> Unit = { PlaybackController.seekTo(it) },
    onPrevious: () -> Unit = { PlaybackController.previous() },
    onNext: () -> Unit = { PlaybackController.next() },
) {
    val sampledPosition = remember(playback) { derivedStateOf { playback.value.positionMs } }
    val state by remember(playback) {
        derivedStateOf {
            playback.value.copy(positionMs = 0, positionSampleRealtimeMs = 0, lyricPositionFloorMs = 0)
        }
    }
    // 迷你条、过渡封面和全屏共用当前曲目；空队列不能保留已失效的旧封面。
    val track = state.current ?: return
    // loading 保留上一幅环境背景；loader 统一发布新图+色调，失败/无封面才清空。
    var playerBackdropEntry by remember { mutableStateOf<PlayerBackdropCacheEntry?>(null) }
    var immersive by rememberSaveable { mutableStateOf(false) }
    val playerThemeMode by MeloraSettings.playerThemeMode.collectAsStateWithLifecycle()
    val eInkMode = MeloraAppearance.isEInk
    val miniLyricsEnabled by MeloraSettings.miniLyricsEnabled.collectAsStateWithLifecycle()
    val keepScreenAwake by MeloraSettings.keepScreenAwake.collectAsStateWithLifecycle()
    val screenProtection by MeloraSettings.screenProtection.collectAsStateWithLifecycle()
    val playerCoverStyle by MeloraSettings.playerCoverStyle.collectAsStateWithLifecycle()
    val coverDiffusion by MeloraSettings.playerCoverDiffusion.collectAsStateWithLifecycle()
    val sheetState = backState.sheet
    val collapsed by remember(sheetState) {
        derivedStateOf {
            val progress = playerSheetProgress(sheetState.offset, sheetState.anchors.positionOf(PlayerSheetAnchor.Collapsed))
            playerSheetIsCollapsed(sheetState.settledValue, sheetState.targetValue, progress)
        }
    }
    // 收起才结束当前浏览；详情里切歌仍保留详情，过期的保存状态不能恢复到另一首歌上。
    val detailSaver = remember(track.audioUid, collapsed) { playerDetailSaver(track.audioUid, collapsed) }
    var detailTarget by rememberSaveable(collapsed, stateSaver = detailSaver) {
        mutableStateOf<FullPlayerDetailTarget?>(null)
    }
    val hasDetail = detailTarget != null
    var detailCovered by remember { mutableStateOf(hasDetail) }
    val playerMotionEnabled = rememberPlayerMotionEnabled(isVisible = !detailCovered)
    val playerIsDark = !eInkMode && playerThemeMode.isDark(MeloraAppearance.isDark)
    // 迷你条属于普通页面，全屏页面主题不能改变其底色、前景和系统栏。
    val miniColors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val playerLyric by PlaybackController.lyric.collectAsStateWithLifecycle()
    val currentLyric = currentPlayerLyric(track.audioUid, playerLyric)
    val lyricLines = currentLyric?.lines.orEmpty()
    val displayLyricLines = remember(track, lyricLines) { fullPlayerLyricsOrFallback(track, lyricLines) }
    val timeline = remember(displayLyricLines) { LyricTimeline(displayLyricLines) }
    val swipeOffset = remember(track.audioUid) { mutableFloatStateOf(0f) }
    val verticalPagerState = rememberPagerState(pageCount = { 2 })
    var queueReturnTarget by rememberSaveable(stateSaver = enumNameSaver(PlayerSheetAnchor.entries)) {
        mutableStateOf(PlayerSheetAnchor.Expanded)
    }
    LaunchedEffect(verticalPagerState.settledPage) {
        if (verticalPagerState.settledPage == 0) queueReturnTarget = PlayerSheetAnchor.Expanded
    }
    var pageVisual by remember {
        mutableStateOf(PlayerPageVisual(isLight = playerPageIsLight(hasDetail, playerIsDark, MeloraAppearance.isDark)))
    }
    var sheetCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var miniBounds by remember { mutableStateOf<Rect?>(null) }
    var fullBounds by remember { mutableStateOf<Rect?>(null) }
    // 扩散跟随分页和沉浸中的实际位置，不能覆盖收起动画的静止端点。
    var diffusionBounds by remember { mutableStateOf<Rect?>(null) }
    val animationsOn by rememberUpdatedState(rememberPlayerMotionScale() > 0f && !eInkMode)
    // 没有动效时直接提交端点，不依赖下一帧完成返回或释放手势。
    suspend fun moveSheet(target: PlayerSheetAnchor) {
        if (animationsOn) sheetState.animateTo(target, PlayerPageSnapSpec) else sheetState.snapTo(target)
    }

    suspend fun moveQueue(page: Int) {
        if (animationsOn) verticalPagerState.animateScrollToPage(page, animationSpec = PlayerPageSnapSpec)
        else verticalPagerState.scrollToPage(page)
    }

    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val twoPanes = playerUsesTwoPanes(maxWidth.value, maxHeight.value)
        val expandedLayout = playerUsesExpandedLayout(maxWidth.value, maxHeight.value)
        val desktopMiniBar = playerUsesDesktopMiniBar(maxWidth.value, maxHeight.value)
        val desktopCenterControlsWidth = (maxWidth * 0.38f).coerceAtMost(420.dp)
        val bottomMode = navigationHeight > 0.dp
        val miniBarHeight = miniPlayerHeight(maxWidth, maxHeight, bottomMode)
        val screenHeightPx = with(density) { maxHeight.toPx() }
        val screenWidthPx = with(density) { maxWidth.toPx() }
        val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // 直接拖动的节点会复用松手处理器。底栏、系统边距或窗口变化后，拖动和分页必须读同一套实时边界。
        val travel by rememberUpdatedState(
            with(density) { (maxHeight - miniBarHeight - navigationHeight - bottomInset).toPx() }.coerceAtLeast(1f)
        )
        val topInset = WindowInsets.statusBars.getTop(density).toFloat()
        val velocityThreshold by rememberUpdatedState(with(density) { 125.dp.toPx() })
        val anchors = remember(travel) {
            DraggableAnchors {
                PlayerSheetAnchor.Expanded at 0f
                PlayerSheetAnchor.Collapsed at travel
            }
        }
        SideEffect { sheetState.updateAnchors(anchors, newTarget = sheetState.targetValue) }
        // Read animated values in drawing/gesture lambdas, not throughout the player composition.
        fun expandPlayer() {
            backState.transitionTo(scope, PlayerSheetTransition.Expand) {
                verticalPagerState.scrollToPage(0)
                moveSheet(PlayerSheetAnchor.Expanded)
            }
        }
        LaunchedEffect(backState.expandRequest) {
            if (backState.expandRequest != 0) expandPlayer()
        }
        val offset = remember(sheetState) {
            { sheetState.offset.takeIf(Float::isFinite)?.coerceIn(0f, travel) ?: travel }
        }
        val progress = remember(offset) { { playerSheetProgress(offset(), travel) } }
        val miniShadowAlpha: (() -> Float)? = if (bottomMode && !desktopMiniBar) {
            { playerMiniShadowAlpha(progress()) }
        } else null
        val coverPersistsAcrossQueue = twoPanes && !expandedLayout
        val playbackPage = remember(verticalPagerState, coverPersistsAcrossQueue) {
            {
                // 紧凑横屏的队列只替换右栏，其他布局要等封面归位后才能拖动整张播放页。
                coverPersistsAcrossQueue ||
                    (verticalPagerState.currentPage == 0 && abs(verticalPagerState.currentPageOffsetFraction) < 0.001f)
            }
        }
        // 视觉上刚离开展开位置时，队列仍在向外层传递手指位移。不能以淡出进度取消它。
        val queueGestureActive = LocalPageActive.current && backState.transition == null &&
            sheetState.settledValue == PlayerSheetAnchor.Expanded
        val expanded by remember(progress) { derivedStateOf { progress() >= 0.99f } }
        val showMini by remember(progress) { derivedStateOf { progress() < 0.22f } }
        // 只在单栏队列完全盖住歌词后停帧。手势起步、分栏和回到迷你条时继续跟随播放。
        val queueAtRest by remember(verticalPagerState) {
            derivedStateOf {
                !verticalPagerState.isScrollInProgress && verticalPagerState.settledPage == 1 &&
                    verticalPagerState.currentPageOffsetFraction == 0f
            }
        }
        val lyricsCovered = !twoPanes && expanded && backState.transition == null && queueAtRest
        val lyricPosition = rememberLyricPosition(
            playback,
            visible = !detailCovered && !lyricsCovered && (eInkMode || lyricLines.isNotEmpty()),
            eInkTimeline = timeline.takeIf { eInkMode },
        )
        val lyricFrameState = rememberLyricFrame(displayLyricLines, lyricPosition, timeline)
        LaunchedEffect(collapsed) {
            if (collapsed) immersive = false
            // 全屏接管交互时结束底层搜索输入；只在展开边界执行，不干扰播放器内的输入弹窗。
            else focusManager.clearFocus(force = true)
        }
        // 只有完整收起才丢弃队列来源。打开迷你队列会先翻页再展开，不能在此期间复位。
        val atRestInMini = collapsed && backState.transition == null
        LaunchedEffect(atRestInMini) {
            if (atRestInMini && backState.transition == null) {
                queueReturnTarget = PlayerSheetAnchor.Expanded
                if (verticalPagerState.currentPage != 0 || verticalPagerState.currentPageOffsetFraction != 0f) {
                    verticalPagerState.scrollToPage(0)
                }
            }
        }
        val canCollapse = remember(playbackPage, backState) {
            { backState.transition == null && playbackPage() && !pageVisual.blocksCollapse && !immersive }
        }
        val canDrag by remember(offset, canCollapse, backState) {
            derivedStateOf { backState.transition == null && (offset() > 0.5f || canCollapse()) }
        }
        val morphing = remember(progress, playbackPage) {
            {
                val p = progress()
                p > 0f && p < 1f && playbackPage() && pageVisual.canShareArtwork && miniBounds != null && fullBounds != null
            }
        }
        val artworkAlpha = remember(morphing) { { if (morphing()) 0f else 1f } }
        val sharedBounds by remember(swipeOffset, progress) {
            derivedStateOf {
                val mini = miniBounds
                val full = fullBounds
                if (mini == null || full == null) Rect.Zero
                else playerArtworkBounds(mini.translate(Offset(swipeOffset.floatValue, 0f)), full, progress())
            }
        }
        val artworkVisible by remember(verticalPagerState, coverPersistsAcrossQueue) {
            derivedStateOf {
                pageVisual.artworkVisible && (coverPersistsAcrossQueue ||
                    verticalPagerState.currentPage + verticalPagerState.currentPageOffsetFraction < 1f)
            }
        }
        val vinylRotation = rememberVinylRotation(
            state.playing && playerMotionEnabled && (showMini || artworkVisible), playerCoverStyle,
        )
        val vinylMotionEnabled = playerCoverStyle == PlayerCoverStyle.Vinyl && playerMotionEnabled &&
            !collapsed && artworkVisible
        val recordChange = if (playerCoverStyle == PlayerCoverStyle.Vinyl) {
            rememberVinylRecordChange(track.audioUid, track.artwork, enabled = vinylMotionEnabled)
        } else null
        val baseIsLight = miniColors.surface.luminance() > 0.5f
        val lightToDark = baseIsLight && playerIsDark
        val backdropAlpha = remember(progress, lightToDark) {
            { playerBackdropAlpha(progress(), lightToDark) }
        }
        val playerArtwork = rememberPlayerArtwork(
            track.artwork, track.audioUid, playerArtworkRequestSidePx(maxWidth, maxHeight, density),
            retryOnError = expanded && (pageVisual.canShareArtwork || immersive) && (twoPanes || verticalPagerState.currentPage == 0),
            motionEnabled = playerMotionEnabled,
            darkness = {
                when {
                    lightToDark -> backdropAlpha()
                    !baseIsLight && !playerIsDark -> 1f - backdropAlpha()
                    playerIsDark -> 1f
                    else -> 0f
                }
            },
            recordChange = recordChange,
            backdrop = playerBackdropEntry,
            onLoadFailure = { failed ->
                if (track.artwork == failed) PlaybackController.recoverArtwork(context, OnlineSong.from(track.raw), failed)
            },
        )

        val fluidMotion = rememberFluidMotion(
            active = playerCoverStyle.isFluid && playerMotionEnabled && expanded && artworkVisible &&
                state.positionAdvancing && playerArtwork.hasImage,
        )

        // 直接拖动与内层分页传来的拖动共用判定和收尾。直接拖动已持有滚动锁，不能再次申请。
        val fling = remember(sheetState) {
            object : FlingBehavior {
                // 抬手事件可能携带最后一段位移，分页只传递 MOVE，且松手速度可能为零。
                // 只在已接管的拖动中计入一次，不消费事件，也不改变页面的点击和翻页判定。
                var releaseDelta = 0f

                fun target(velocity: Float): PlayerSheetAnchor {
                    val position = (offset() + releaseDelta).coerceIn(0f, travel)
                    releaseDelta = 0f
                    return playerSheetTarget(position, travel, velocity, velocityThreshold, sheetState.settledValue)
                }

                suspend fun moveTo(end: Float, velocity: Float, place: (Float) -> Unit) {
                    if (animationsOn && offset() != end) {
                        animate(offset(), end, velocity, PlayerPageSnapSpec) { value, _ ->
                            place(value.coerceIn(0f, travel))
                        }
                    }
                    place(end)
                }

                override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                    val end = sheetState.anchors.positionOf(target(initialVelocity))
                    moveTo(end, initialVelocity) { scrollBy(it - offset()) }
                    return 0f
                }
            }
        }
        val nestedScroll = remember(fling, canCollapse, offset) {
            object : NestedScrollConnection {
                suspend fun settle(velocity: Float): Velocity {
                    sheetState.anchoredDrag(fling.target(velocity)) { anchors, target ->
                        fling.moveTo(anchors.positionOf(target), velocity) { dragTo(it) }
                    }
                    return Velocity(0f, velocity)
                }
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (source == NestedScrollSource.UserInput && backState.transition == null && offset() > 0.5f) {
                        Offset(0f, sheetState.dispatchRawDelta(available.y))
                    } else Offset.Zero

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (source == NestedScrollSource.UserInput && available.y > 0f && canCollapse()) {
                        Offset(0f, sheetState.dispatchRawDelta(available.y))
                    } else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity =
                    if (backState.transition == null && offset() > 0.5f && offset() < travel) settle(available.y) else Velocity.Zero

                // 只接续播放器实际发生的位移；详情页遗留的惯性不能在返回后突然收起播放器。
                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                    if (!collapsed && canCollapse() && offset() > 0.5f) settle(available.y)
                    else Velocity.Zero
            }
        }
        // 返回所有权覆盖整个可见转场，不跟随用于渲染的 expanded 阈值开关。
        val backAction = remember(backState, verticalPagerState) {
            {
                backState.action(
                    queueReturnTarget = queueReturnTarget.takeIf {
                        backState.transition == PlayerSheetTransition.OpenQueue ||
                            verticalPagerState.currentPage != 0 || verticalPagerState.targetPage != 0 ||
                            verticalPagerState.currentPageOffsetFraction != 0f
                    },
                )
            }
        }
        val currentBackAction by remember(backAction) { derivedStateOf { backAction() } }
        val handleBack = {
            // 首次返回可以反转进入/队列翻页；只有同一退出过程的重复返回被合并。
            val action = backAction()
            when (action) {
                PlayerSheetBackAction.Collapse -> backState.transitionTo(scope, PlayerSheetTransition.Collapse) {
                    moveSheet(PlayerSheetAnchor.Collapsed)
                }
                PlayerSheetBackAction.ReturnToPlayer -> backState.transitionTo(scope, PlayerSheetTransition.ReturnToPlayer) {
                    moveQueue(0)
                }
                else -> Unit
            }
        }

        BackHandler(enabled = currentBackAction != PlayerSheetBackAction.PassThrough, onBack = handleBack)

        val miniSurface = when {
            bottomMode -> MeloraAppearance.card
            baseIsLight -> miniColors.surface
            else -> MeloraCardDark
        }
        val topInsetForCover = miniPlayerCoverInset(bottomMode, desktopMiniBar)
        val pageIsLight = pageVisual.isLight
        val darkStatusIcons by remember(offset, topInset, baseIsLight, pageIsLight) {
            derivedStateOf { if (offset() > topInset * 0.5f) baseIsLight else pageIsLight }
        }
        val darkNavIcons by remember(backdropAlpha, baseIsLight, pageIsLight) {
            derivedStateOf { if (backdropAlpha() < 0.5f) baseIsLight else pageIsLight }
        }
        // 详情覆盖播放器时面板仍处于展开态，常亮与护屏只属于实际可见的播放页。
        val protection = rememberPlayerScreenProtection(
            keepAwake = keepScreenAwake && expanded && !hasDetail && !detailCovered &&
                (coverPersistsAcrossQueue || verticalPagerState.currentPage == 0),
            dimWhenIdle = screenProtection && !eInkMode,
        )
        // 详情覆盖期间只交还系统栏，保留沉浸模式和所在分页。返回开始时同步恢复隐藏。
        val immersiveBars = immersive && expanded && !detailCovered
        SystemBarsAppearance(
            darkStatusIcons = darkStatusIcons,
            darkNavigationIcons = darkNavIcons,
            forceHideStatusBar = immersiveBars,
            hideStatusBarOnly = protection?.dimmed == true,
        )

        // 临时操作提示与播放无关，只有播放器自身的状态可以替换歌词。
        val loading = state.resolving || state.buffering
        var showLoading by remember(track.audioUid, loading) { mutableStateOf(false) }
        if (loading) LaunchedEffect(track.audioUid) {
            kotlinx.coroutines.delay(MiniLyricStatusDelayMs)
            showLoading = true
        }
        val playbackStatus = state.playbackFailure ?: when {
            showLoading && state.resolving -> "正在解析音源…"
            showLoading && state.buffering -> "缓冲中…"
            else -> null
        }

        val viewConfiguration = LocalViewConfiguration.current
        val verticalViewConfiguration = rememberPlayerVerticalViewConfiguration()
        CompositionLocalProvider(
            LocalViewConfiguration provides verticalViewConfiguration,
            LocalPlayerVerticalViewConfiguration provides verticalViewConfiguration,
        ) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        val p = progress()
                        translationY = offset()
                        shape = playerSheetShape(p, translationY.toDp())
                        clip = true
                    }
                    // 端点坐标位于位移层内部，不能把容器 translationY 再算入封面轨迹。
                    .onPlaced { sheetCoordinates = it }
                    .pointerInput(fling, verticalViewConfiguration) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            // 上次的 fling 可能在抬手事件分发完成后才执行。
                            fling.releaseDelta = 0f
                            var displacement = Offset.Zero
                            try {
                                while (true) {
                                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                                    if (change.id != down.id) break
                                    val delta = change.position - change.previousPosition
                                    if (!change.pressed) {
                                        fling.releaseDelta = delta.y
                                        break
                                    }
                                    if (change.type == PointerType.Touch) {
                                        displacement += delta
                                        verticalViewConfiguration.updateTouchMotion(displacement)
                                    }
                                }
                            } finally {
                                verticalViewConfiguration.updateTouchMotion(Offset.Zero)
                            }
                        }
                    }
                    .nestedScroll(nestedScroll)
                    .anchoredDraggable(sheetState, Orientation.Vertical, enabled = canDrag, flingBehavior = fling)
                    .playerScreenProtection(protection)
                    .drawBehind {
                        // 折叠时封面越过底栏上沿。拖动时底板始终不透明，全屏背景叠在其上。
                        val collapsedFraction = if (bottomMode) 1f - playerMotionPhase(progress(), 0f, 0.04f) else 0f
                        if (collapsedFraction == 0f) {
                            drawRect(miniSurface)
                        } else {
                            drawRoundRect(
                                color = miniSurface,
                                topLeft = Offset(0f, topInsetForCover.toPx() * collapsedFraction),
                                cornerRadius = CornerRadius(BottomBarCorner.toPx() * collapsedFraction),
                            )
                        }
                    },
            ) {
                CompositionLocalProvider(LocalViewConfiguration provides viewConfiguration) {
                    CompositionLocalProvider(
                        LocalListEdgeEnabled provides false,
                        LocalForceHideStatusBar provides immersiveBars,
                        // 静止展开时保留内部弹窗/歌词/详情的返回优先级；转场时只由外层消费。
                        LocalPageActive provides (LocalPageActive.current && expanded &&
                            backState.transition == null),
                    ) {
                    PlayerAppearanceProvider(
                        dark = playerIsDark,
                        artworkColor = playerBackdropEntry?.representativeColor,
                        eInk = eInkMode,
                    ) {
                        val backdropTime = rememberPlayerBackdropTime(
                            playing = state.positionAdvancing,
                            hasArtwork = playerBackdropEntry != null,
                            motionEnabled = playerMotionEnabled && expanded && !eInkMode,
                            diffusionEnabled = coverDiffusion,
                        )
                        PlayerBackdrop(
                            artwork = track.artwork,
                            isVisible = expanded,
                            timeSeconds = backdropTime,
                            entry = playerBackdropEntry,
                            onEntryReady = { playerBackdropEntry = it },
                            modifier = Modifier.fillMaxSize().graphicsLayer {
                                alpha = backdropAlpha()
                            },
                        )
                        if (!eInkMode && !collapsed) {
                            PlayerCoverDiffusion(
                                enabled = coverDiffusion,
                                style = playerCoverStyle,
                                entry = playerBackdropEntry,
                                motionEnabled = playerMotionEnabled,
                                timeSeconds = backdropTime,
                                bounds = { if (!artworkVisible) null else if (morphing()) sharedBounds else diffusionBounds },
                                opacity = { playerMotionPhase(progress(), 0.4f, 1f) },
                            )
                        }
                        // 只提前退出正文；背景始终由根面板承接，不能让底页从播放器内部透出。
                        Box(Modifier.fillMaxSize().graphicsLayer {
                            alpha = playerMotionPhase(progress(), PlayerContentFadeStart, 1f)
                            // 护屏只平移全屏正文，背景和迷你条始终留在原位。
                            val shift = protection?.contentShift?.value ?: Offset.Zero
                            translationX = shift.x
                            translationY = shift.y
                        }) {
                            FullPlayerPageContent(
                                miniLyricsEnabled = miniLyricsEnabled,
                                state = state,
                                sampledPosition = sampledPosition,
                                immersive = immersive,
                                onImmersiveChange = { immersive = it },
                                detailTarget = detailTarget,
                                onDetailChange = { detailTarget = it },
                                onCollapse = { backState.transitionTo(scope, PlayerSheetTransition.Collapse) {
                                    verticalPagerState.scrollToPage(0)
                                    moveSheet(PlayerSheetAnchor.Collapsed)
                                } },
                                lyricPosition = lyricPosition,
                                motionEnabled = playerMotionEnabled && expanded && (twoPanes || verticalPagerState.currentPage == 0),
                                // 在底栏与正文都透明时交接长句跟随，避免正文淡入淡出时切回句首和省略号。
                                miniLyricMotionEnabled = playerMotionEnabled && !showMini && !lyricsCovered,
                                queueMotionEnabled = playerMotionEnabled && expanded,
                                queueGestureActive = queueGestureActive,
                                lyricFrame = lyricFrameState,
                                lyricLines = lyricLines,
                                lyricSource = currentLyric?.source,
                                isCollapsed = collapsed,
                                isVisible = expanded && (twoPanes || verticalPagerState.currentPage == 0),
                                queuePagerState = verticalPagerState,
                                onOpenQueue = {
                                    queueReturnTarget = PlayerSheetAnchor.Expanded
                                    backState.transitionTo(scope, PlayerSheetTransition.OpenQueue) {
                                        moveQueue(1)
                                    }
                                },
                                onCloseQueue = handleBack,
                                onArtworkPositioned = { child ->
                                    val parent = sheetCoordinates
                                    if (parent != null && parent.isAttached && child.isAttached) {
                                        val rect = parent.localBoundingBoxOf(child, clipBounds = false)
                                        diffusionBounds = rect
                                        if (pageVisual.canShareArtwork && !rect.isEmpty && rect.left >= 0f &&
                                            rect.right <= screenWidthPx + 1f && rect.bottom <= screenHeightPx + 1f
                                        ) {
                                            fullBounds = rect
                                        }
                                    }
                                },
                                artworkAlpha = artworkAlpha,
                                playerArtwork = playerArtwork,
                                coverStyle = playerCoverStyle,
                                diffusionEnabled = coverDiffusion,
                                artworkRotation = vinylRotation,
                                recordChange = recordChange,
                                fluidMotion = fluidMotion,
                                onPageVisualChanged = { pageVisual = it },
                                onDetailCoveredChange = { detailCovered = it },
                                onSeek = onSeek,
                                onPrevious = onPrevious,
                                onNext = onNext,
                            )
                        }
                    }
                    }
                    val miniTrackModifier = Modifier
                        .graphicsLayer { translationX = swipeOffset.floatValue }
                        .testTag("player-mini-track")
                        .clickable(
                            enabled = showMini,
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                        ) {
                            expandPlayer()
                        }
                        .miniTrackSwipe(showMini, swipeOffset, onPrevious, onNext)
                    val miniTrackArtwork: @Composable (Dp, Int, Modifier) -> Unit = { artworkSize, cornerRadius, extraModifier ->
                        NowPlayingArtwork(
                            style = if (playerCoverStyle.isFluid) PlayerCoverStyle.Circle else playerCoverStyle,
                            artwork = playerArtwork,
                            rotationDegrees = vinylRotation,
                            motionEnabled = playerMotionEnabled,
                            miniShadowAlpha = miniShadowAlpha,
                            modifier = Modifier
                                .size(artworkSize)
                                .then(extraModifier)
                                .onGloballyPositioned { child ->
                                    val parent = sheetCoordinates
                                    if (parent != null && parent.isAttached && child.isAttached) {
                                        miniBounds = parent.localBoundingBoxOf(child, clipBounds = false)
                                            .translate(Offset(-swipeOffset.floatValue, 0f))
                                    }
                                }
                                .graphicsLayer { alpha = if (morphing()) 0f else 1f },
                            cornerRadius = cornerRadius,
                        )
                    }
                    // 宽窄布局复用同一次切歌过渡，窗口调整不应让当前歌词重新淡入。
                    val opacity = rememberMiniLyricOpacity(
                        track.audioUid, lyricLines.isEmpty() && state.playbackFailure == null,
                        showMini && playerMotionEnabled && state.playbackFailure == null,
                    )
                    val miniSubtitle: @Composable (Modifier) -> Unit = { subtitleModifier ->
                        val lyricFrame = lyricFrameState.value
                        val currentLine = lyricLines.getOrNull(lyricFrame.focusIndex)
                        val slot = subtitleModifier.height(with(density) { 18.sp.toDp() })
                        if (opacity == null) {
                            Spacer(slot)
                        } else if (playbackStatus == null && currentLine != null) {
                            val nextStart = nextLeadStart(lyricLines, lyricFrame.focusIndex)
                            val follow = showMini && playerMotionEnabled
                            val advancing = follow && state.positionAdvancing
                            val transition = Modifier.graphicsLayer {
                                alpha = opacity.value
                                if (!advancing) return@graphicsLayer
                                // 与播放共用时钟。换句只短暂减淡，不叠字，也不改变底栏尺寸。
                                val now = lyricPosition.value
                                val edge = minOf(now - currentLine.startMs, (nextStart ?: Long.MAX_VALUE) - now)
                                alpha *= 0.55f + 0.45f * (edge / 90f).coerceIn(0f, 1f)
                            }
                            TimedLyricText(
                                line = currentLine,
                                position = lyricPosition,
                                active = lyricFrame.focusIndex in lyricFrame.activeIndices,
                                color = miniColors.onSurfaceVariant,
                                style = LocalTextStyle.current.copy(fontSize = 12.sp, lineHeight = 18.sp),
                                modifier = slot.testTag("player-mini-lyric").then(transition),
                                maxLines = 1,
                                inactiveAlpha = 1f,
                                scrollEndMs = if (follow) currentLine.readingEndMs(nextStart, state.durationMs) else null,
                            )
                        } else {
                            Text(
                                text = playbackStatus ?: if (lyricLines.isEmpty()) "暂无歌词" else "♪",
                                fontSize = 12.sp,
                                color = miniColors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 18.sp,
                                modifier = slot.graphicsLayer { alpha = opacity.value },
                            )
                        }
                    }
                    val openMiniQueue = {
                        queueReturnTarget = PlayerSheetAnchor.Collapsed
                        backState.transitionTo(scope, PlayerSheetTransition.OpenQueue) {
                            verticalPagerState.scrollToPage(1)
                            moveSheet(PlayerSheetAnchor.Expanded)
                        }
                    }
                    val miniTitle: @Composable () -> Unit = {
                        Text(
                            modifier = Modifier.height(with(density) { 22.sp.toDp() }),
                            lineHeight = 22.sp,
                            text = buildAnnotatedString {
                                if (!desktopMiniBar && !bottomMode) {
                                    append(listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" - "))
                                    return@buildAnnotatedString
                                }
                                withStyle(SpanStyle(color = miniColors.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)) {
                                    append(track.title)
                                }
                                if (track.artist.isNotBlank()) {
                                    withStyle(SpanStyle(color = miniColors.onSurfaceVariant, fontWeight = FontWeight.Normal, fontSize = 12.5.sp)) {
                                        append(" · ")
                                        append(track.artist)
                                    }
                                }
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = miniColors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (desktopMiniBar) {
                        val actionTint = if (eInkMode) miniColors.onSurface
                            else lerp(miniColors.onSurfaceVariant, miniColors.onSurface, 0.36f)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopStart)
                                .zIndex(if (showMini) 1f else -1f)
                                .then(if (showMini) Modifier else Modifier.clearAndSetSemantics {})
                                .graphicsLayer { alpha = 1f - playerMotionPhase(progress(), 0f, PlayerMiniFadeEnd) }
                                .testTag("player-mini-bar")
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                .navigationBarsPadding(),
                        ) {
                            if (!bottomMode) HorizontalDivider(
                                thickness = if (eInkMode) 1.dp else 0.8.dp,
                                color = if (eInkMode) MeloraAppearance.cardBorderColor else miniColors.outlineVariant.copy(alpha = 0.45f),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(DesktopMiniPlayerHeight)
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                // 左段：封面 + 歌名 · 歌手 + 实时逐字歌词
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(miniTrackModifier),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val desktopArtworkBorder = if (playerCoverStyle == PlayerCoverStyle.Default && playerArtwork.hasImage) {
                                        Modifier.border(
                                            0.5.dp,
                                            miniColors.outlineVariant.copy(alpha = 0.25f),
                                            RoundedCornerShape(10.dp),
                                        )
                                    } else {
                                        Modifier
                                    }
                                    miniTrackArtwork(48.dp, 10, desktopArtworkBorder)
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 12.dp),
                                    ) {
                                        miniTitle()
                                        miniSubtitle(Modifier.fillMaxWidth().padding(top = 3.dp))
                                    }
                                }

                                // 中段：视觉居中上一首 · 播放/暂停 · 下一首 + 可拖细进度条
                                Column(
                                    modifier = Modifier.width(desktopCenterControlsWidth),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    WideMiniTransport(
                                        playing = state.playing,
                                        enabled = showMini,
                                        onPrevious = onPrevious,
                                        onNext = onNext,
                                        onToggle = { PlaybackController.toggle() },
                                    )
                                    PlayerSeekBar(
                                        trackUid = track.audioUid,
                                        position = sampledPosition,
                                        durationMs = state.durationMs,
                                        onSeek = onSeek,
                                        activeColor = miniColors.onSurface.copy(alpha = 0.88f),
                                        inactiveColor = miniColors.onSurface.copy(alpha = 0.12f),
                                        clockColor = miniColors.onSurfaceVariant,
                                        clockSize = 11.sp,
                                        enabled = showMini,
                                        layout = PlayerSeekLayout.Mini,
                                    )
                                }

                                // 右段：克制留白的收藏、循环模式与播放队列
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()
                                    val favoriteSong = remember(track.audioUid, track.raw) { track.raw?.let(OnlineSong::from) }
                                    val isFavorite = favoriteSong != null && favoriteSong.audioUid in favoriteUids
                                    if (favoriteSong != null) {
                                        IconButton(
                                            enabled = showMini,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                submitLibraryWrite { UserLibrary.toggleFavorite(favoriteSong) }
                                            },
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(
                                                imageVector = MeloraIcons.favorite(isFavorite),
                                                contentDescription = if (isFavorite) "取消收藏" else "收藏",
                                                tint = if (isFavorite && !eInkMode) AccentRed else actionTint,
                                                modifier = Modifier.size(21.dp),
                                            )
                                        }
                                    }
                                    IconButton(enabled = showMini, onClick = { PlaybackController.cycleMode() }, modifier = Modifier.size(48.dp)) {
                                        Icon(
                                            imageVector = state.mode.controlIcon,
                                            contentDescription = "循环模式",
                                            tint = actionTint,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    IconButton(enabled = showMini, onClick = openMiniQueue, modifier = Modifier.size(48.dp)) {
                                        Icon(
                                            MeloraIcons.Queue,
                                            contentDescription = "播放队列",
                                            tint = actionTint,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Box(
                            Modifier.fillMaxWidth().align(Alignment.TopStart)
                                // 始终测量迷你端点，旋转后直接恢复展开态也能连续收起。
                                .zIndex(if (showMini) 1f else -1f)
                                .then(if (showMini) Modifier else Modifier.clearAndSetSemantics {})
                                .graphicsLayer { alpha = 1f - playerMotionPhase(progress(), 0f, PlayerMiniFadeEnd) }
                                .testTag("player-mini-bar")
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                .navigationBarsPadding(),
                        ) {
                            if (!bottomMode) {
                                HorizontalDivider(
                                    thickness = if (eInkMode) 1.dp else Dp.Hairline,
                                    color = if (eInkMode) MeloraAppearance.cardBorderColor else miniColors.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().height(miniBarHeight)
                                    .padding(start = if (bottomMode) 20.dp else 14.dp, end = if (bottomMode) 10.dp else 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // 封面 + 双行信息：整块左右滑切歌、点击展开全屏播放页
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(if (bottomMode) Modifier.height(miniBarHeight) else Modifier)
                                        .then(miniTrackModifier)
                                        .padding(top = topInsetForCover, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (bottomMode) {
                                        // 上探区域在播放层内部，onGloballyPositioned 直接拿到展开动效的真实起点。
                                        val raised = Modifier.align(Alignment.Top).offset(y = (-8).dp).testTag("player-mini-cover")
                                        miniTrackArtwork(54.dp, 11, raised)
                                    } else miniTrackArtwork(46.dp, 10, Modifier)
                                    Column(Modifier.weight(1f).padding(start = if (bottomMode) 10.dp else 12.dp)) {
                                        miniTitle()
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            miniSubtitle(Modifier.weight(1f))
                                            if (!bottomMode) {
                                                Spacer(Modifier.width(8.dp))
                                                MiniPlayerClock(sampledPosition, state.durationMs, miniColors.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                                IconButton(modifier = Modifier.padding(top = topInsetForCover), enabled = showMini, onClick = { PlaybackController.toggle() }) {
                                    if (bottomMode) {
                                        CircularProgressIndicator(
                                            progress = {
                                                if (state.durationMs > 0) (sampledPosition.value.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
                                            },
                                            modifier = Modifier.size(32.dp),
                                            color = miniColors.onSurface,
                                            trackColor = miniColors.onSurface.copy(alpha = 0.16f),
                                            strokeWidth = 1.8.dp,
                                        )
                                    }
                                    Icon(
                                        imageVector = if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (state.playing) "暂停" else "播放",
                                        tint = miniColors.onSurface,
                                        modifier = Modifier.size(if (bottomMode) 23.dp else 32.dp),
                                    )
                                }
                                IconButton(modifier = Modifier.padding(top = topInsetForCover), enabled = showMini, onClick = openMiniQueue) {
                                    Icon(
                                        MeloraIcons.Queue,
                                        contentDescription = "播放队列",
                                        tint = miniColors.onSurface,
                                        modifier = Modifier.size(25.dp),
                                    )
                                }
                            }
                        }
                    }
                    // 两端让出绘制，过渡层沿测得的位置绘制同一份封面。
                    val full = fullBounds
                    val mini = miniBounds
                    if (full != null && mini != null) {
                        val fullSide = with(density) { full.width.toDp() }
                        val fullRadius = if (!twoPanes && !miniLyricsEnabled) playerCoverRadius(fullSide).dp else 18.dp
                        fun scaleFor(rect: Rect) = (rect.width / full.width).coerceAtLeast(0.001f)
                        NowPlayingArtwork(
                            style = playerCoverStyle,
                            artwork = playerArtwork,
                            rotationDegrees = vinylRotation, motionEnabled = playerMotionEnabled,
                            miniShadowAlpha = miniShadowAlpha,
                            recordChange = recordChange,
                            fluidMotion = fluidMotion,
                            fluidReveal = progress,
                            frameCornerRadius = {
                                val start = if (bottomMode && !desktopMiniBar) 11.dp else 10.dp
                                (start + (fullRadius - start) * progress()) / scaleFor(sharedBounds)
                            },
                            modifier = Modifier.size(fullSide).zIndex(2f).graphicsLayer {
                                val rect = sharedBounds
                                val scale = scaleFor(rect)
                                transformOrigin = TransformOrigin(0f, 0f)
                                translationX = rect.left
                                translationY = rect.top
                                scaleX = scale
                                scaleY = scale
                                alpha = if (morphing()) 1f else 0f
                            },
                            cornerRadius = 0,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.miniTrackSwipe(
    enabled: Boolean,
    swipeOffset: MutableFloatState,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
): Modifier {
    val currentPrevious by rememberUpdatedState(onPrevious)
    val currentNext by rememberUpdatedState(onNext)
    val haptics = LocalHapticFeedback.current
    // swipeOffset 按曲目创建，换歌、退场时同时取消旧手势与回弹。
    return pointerInput(enabled, swipeOffset) {
        if (!enabled) return@pointerInput
        val slop = viewConfiguration.touchSlop
        val horizontalSlop = maxOf(16.dp.toPx(), 2f * slop)
        val maxSwipe = 88.dp.toPx()
        val threshold = 56.dp.toPx()
        val flingThreshold = 300.dp.toPx()
        val tracker = VelocityTracker()
        coroutineScope {
            var resetJob: Job? = null
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    tracker.resetTracking()
                    tracker.addPointerInputChange(down)
                    var motion = Offset.Zero
                    var dragging = false
                    var distance = 0f
                    while (true) {
                        val change = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (change.id != down.id || change.isConsumed) break
                        tracker.addPointerInputChange(change)
                        val delta = change.position - change.previousPosition
                        motion += delta
                        if (!change.pressed) {
                            if (!dragging) {
                                if (abs(motion.x) > slop) change.consume()
                                break
                            }
                            if (abs(motion.x) <= abs(motion.y)) break
                            val velocity = tracker.calculateVelocity().x
                            val skip = when {
                                velocity < -flingThreshold || distance < -threshold -> currentNext
                                velocity > flingThreshold || distance > threshold -> currentPrevious
                                else -> break
                            }
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            skip()
                            break
                        }
                        val dx = if (dragging) delta.x else {
                            // 拇指起手常先横移一小段。方向明确前不消费位移，让面板接管斜向上滑。
                            val x = abs(motion.x)
                            val y = abs(motion.y)
                            if (y >= slop && y >= x) break
                            if (x <= horizontalSlop || x <= slop + 1.5f * y) continue
                            dragging = true
                            resetJob?.cancel()
                            motion.x - sign(motion.x) * slop
                        }
                        change.consume()
                        // 预览可以接住回弹，但提交只计算本次手势。
                        distance += dx
                        swipeOffset.floatValue = (swipeOffset.floatValue + dx).coerceIn(-maxSwipe, maxSwipe)
                    }
                    if (dragging) resetJob = launch {
                        animate(swipeOffset.floatValue, 0f, animationSpec = spring(
                            dampingRatio = 1f, stiffness = Spring.StiffnessMedium,
                        )) { value, _ -> swipeOffset.floatValue = value }
                    }
                }
            } finally {
                resetJob?.cancel()
                swipeOffset.floatValue = 0f
            }
        }
    }
}

@Composable
private fun WideMiniTransport(
    playing: Boolean,
    enabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // 统一按钮的水平热区，给下方可拖动的进度条留出空间。
    val button = Modifier.size(width = 48.dp, height = 40.dp)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious, modifier = button, enabled = enabled) {
            Icon(Icons.Rounded.SkipPrevious, "上一首", Modifier.size(30.dp), tint = colors.onSurface)
        }
        IconButton(onClick = onToggle, modifier = button, enabled = enabled) {
            Box(
                modifier = Modifier.size(34.dp).background(colors.onSurface, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "暂停" else "播放",
                    modifier = Modifier.size(25.dp),
                    tint = colors.surface,
                )
            }
        }
        IconButton(onClick = onNext, modifier = button, enabled = enabled) {
            Icon(Icons.Rounded.SkipNext, "下一首", Modifier.size(30.dp), tint = colors.onSurface)
        }
    }
}

@Composable
private fun MiniPlayerClock(position: State<Long>, durationMs: Long, color: Color) {
    val current = formatClock(position.value, padMinutes = false)
    Text(
        text = if (durationMs > 0) "$current / ${formatClock(durationMs, padMinutes = false)}" else current,
        modifier = Modifier.widthIn(min = with(LocalDensity.current) { 62.sp.toDp() }),
        textAlign = TextAlign.End,
        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
        fontSize = 11.sp,
        lineHeight = 18.sp,
        color = color,
        maxLines = 1,
    )
}
