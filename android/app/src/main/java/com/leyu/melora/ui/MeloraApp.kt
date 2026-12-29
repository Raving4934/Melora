package com.leyu.melora.ui

import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.usesBottomNavigation
import com.leyu.melora.ui.theme.windowLayout
import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.startup.StartupPage
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.chromeActionTint
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.OnBottomTabReselect
import com.leyu.melora.ui.common.PageBackHandler
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.common.LocalPaneNavigation
import com.leyu.melora.ui.common.LocalResetRootBack
import com.leyu.melora.ui.common.catalogPlatformsFit
import com.leyu.melora.ui.common.PlatformUnderlineRow
import com.leyu.melora.ui.common.SourceAliasProvider
import com.leyu.melora.ui.common.dotColor
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.common.titleScrollToTop
import com.leyu.melora.ui.audiobook.AudiobooksScreen
import com.leyu.melora.ui.discover.DiscoverScreen
import com.leyu.melora.ui.leaderboard.LeaderboardScreen
import com.leyu.melora.ui.local.rememberLocalSongsContent
import com.leyu.melora.ui.common.LocalSongListState
import com.leyu.melora.ui.local.LocalSongsPage
import com.leyu.melora.ui.local.rememberLocalSongDeletion
import com.leyu.melora.ui.my.MyLibraryScreen
import com.leyu.melora.ui.playlist.PlaylistTopBarFilter
import com.leyu.melora.ui.playlist.PlaylistsScreen
import com.leyu.melora.ui.settings.SettingsMasterScreen
import com.leyu.melora.ui.common.ChromeActionSurface
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.LocalChromeStartBleed
import com.leyu.melora.ui.common.LocalChromeSystemTopInset
import com.leyu.melora.ui.common.stableSystemTopInset
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.player.ContinuousPlayerSheet
import com.leyu.melora.ui.player.BottomBarCorner
import com.leyu.melora.ui.player.miniPlayerCoverInset
import com.leyu.melora.ui.player.miniPlayerHeight
import com.leyu.melora.ui.player.PlayerSheetAnchor
import com.leyu.melora.ui.player.rememberPlayerSheetBackState
import com.leyu.melora.ui.theme.SystemBarsAppearance
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.SearchScreen
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MenuIcon
import com.leyu.melora.ui.common.MenuTone
import com.leyu.melora.ui.common.DuotoneIcons

// 统一全局背景底色：高端暖灰画布 (0xFFF4F5F7)
private val CanvasBackground: Color get() = MeloraAppearance.canvas
private val TextDark: Color get() = MeloraAppearance.textMain
private val TextGray: Color get() = MeloraAppearance.textSub

@Composable
private fun DrawerSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MeloraAppearance.card,
        shadowElevation = 0.dp,
        border = MeloraAppearance.cardBorder,
        modifier = modifier,
        content = content,
    )
}

private val DrawerItemInset = 8.dp
private val DrawerIconGap = 11.dp

private data class MainTabItem(
    val label: String,
    val icon: ImageVector,
    val tone: MenuTone,
)

private val tabs = listOf(
    MainTabItem("搜索", DuotoneIcons.Search, MenuTone.Blue),
    MainTabItem("排行榜", DuotoneIcons.Chart, MenuTone.Coral),
    MainTabItem("发现", DuotoneIcons.Compass, MenuTone.Amber),
    MainTabItem("歌单", DuotoneIcons.Playlist, MenuTone.Teal),
    MainTabItem("听书", DuotoneIcons.Headphones, MenuTone.Violet),
    MainTabItem("本地歌曲", DuotoneIcons.Local, MenuTone.Green),
    MainTabItem("我的列表", DuotoneIcons.Heart, MenuTone.Indigo),
    MainTabItem("设置", DuotoneIcons.Settings, MenuTone.Slate),
)

private val bottomTabs = listOf(2 to "发现", 1 to "排行", 4 to "听书", 5 to "本地", 6 to "我的")

private fun bottomParent(tab: Int) = when (tab) {
    0, 3 -> 2
    7 -> 6
    else -> tab
}

@Composable
private fun MainTabHost(
    rootTab: Int,
    pushedTab: Int?,
    bottomMode: Boolean,
    content: @Composable (Int) -> Unit,
) {
    // 首页列表和子页都属于当前标签。切换标签首帧从顶部开始，旋转或普通返回仍保留原位。
    key(rootTab) {
        if (rootTab == 2 || rootTab == 6) {
            DetailPageHost(target = pushedTab, animateTransition = bottomMode, detail = content) { content(rootTab) }
        } else {
            content(rootTab)
        }
    }
}

@Composable
private fun BottomNavigation(
    selected: Int,
    height: Dp,
    hasPlayer: Boolean,
    animateSelection: Boolean,
    modifier: Modifier,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    // 播放层已铺到底部，导航仅绘制内容，避免盖住上探封面的投影。
    val surface = if (hasPlayer) modifier else modifier.background(
        MeloraAppearance.card, RoundedCornerShape(topStart = BottomBarCorner, topEnd = BottomBarCorner),
    )
    Row(
        surface
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .fillMaxWidth().height(height)
            .then(if (enabled) Modifier else Modifier.clearAndSetSemantics {})
            .testTag("main-bottom-navigation")
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        bottomTabs.forEach { (index, label) ->
            val active = index == selected
            val interactions = remember { MutableInteractionSource() }
            val pressed by interactions.collectIsPressedAsState()
            val focused by interactions.collectIsFocusedAsState()
            val target = if (active) 1f else 0f
            val emphasis = if (animateSelection) animateFloatAsState(
                targetValue = target,
                animationSpec = tween(150),
                label = "bottomTabSelection",
            ).value else target
            val inactive = if (MeloraAppearance.isEInk) MeloraAppearance.textMuted else TextGray
            val color = lerp(inactive, MeloraAppearance.brand, emphasis)
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .testTag("bottom-navigation-item-$index")
                    .selectable(
                        selected = active, enabled = enabled, role = Role.Tab,
                        interactionSource = interactions, indication = null,
                    ) { onSelect(index) }
                    .then(if (focused) Modifier.border(1.dp, MeloraAppearance.brand, RoundedCornerShape(14.dp)) else Modifier)
                    .graphicsLayer { alpha = if (pressed) 0.62f else 1f },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            ) {
                Icon(tabs[index].icon, null, Modifier.size(24.dp), tint = color)
                Text(
                    label, color = color, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

internal val StartupPage.navigationIcon: ImageVector get() = tabs[tab].icon

internal enum class DiscoverCatalog(val tab: Int) {
    Playlists(3), Leaderboards(1), Audiobooks(4);

    companion object {
        fun fromTab(tab: Int): DiscoverCatalog? = entries.firstOrNull { it.tab == tab }
    }
}

/** 同一套目录标题/筛选；入口只决定导航按钮，不复制歌单或排行榜页面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainPageHeader(
    tab: Int,
    onTitleClick: () -> Unit,
    navigationIcon: @Composable () -> Unit,
    onSearch: (() -> Unit)? = null,
    titleContent: (@Composable () -> Unit)? = null,
    wide: Boolean = false,
    isDetail: Boolean = false,
) {
    val catalog = tab == 1 || tab == 3
    val inline = wide && catalog
    var picking by remember(tab, inline) { mutableStateOf(false) }
    PageBackHandler(enabled = picking) { picking = false }
    val openPicker: (() -> Unit)? = if (inline) null else ({ picking = true })
    val titleHeight = chromeTitleHeight()
    val containerColor = chromeHeaderColor()

    @Composable
    fun Header(showPicker: Boolean, containerColor: Color) {
        TopAppBar(
            modifier = Modifier.height(titleHeight),
            windowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
            // 栏内材质由共享框架统一处理，文字和按钮始终保持清晰。
            colors = TopAppBarDefaults.topAppBarColors(containerColor = containerColor),
            title = {
                Row(
                    Modifier.fillMaxWidth().fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!showPicker) {
                        val title = if (tab == 3) Modifier else Modifier.weight(1f)
                        Row(
                            title.fillMaxHeight().titleScrollToTop(onTitleClick),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (titleContent != null) titleContent() else ChromeTitle(
                                if (inline && tab == 3) "歌单广场" else tabs[tab].label,
                                primary = !isDetail,
                                fontWeight = if (inline) FontWeight.SemiBold else FontWeight.Medium,
                                fontSize = 19.sp,
                                color = TextDark,
                            )
                            if (tab == 1) {
                                BoxWithConstraints {
                                    if (maxWidth >= with(LocalDensity.current) { 44.sp.toDp() } + 10.dp) {
                                        Text(
                                            "每日更新", Modifier.padding(start = 8.dp),
                                            color = TextGray, fontSize = if (inline) 13.sp else 11.sp, maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (showPicker) {
                        PlatformUnderlineRow(leaderboard = tab == 1, inline = false, onDismiss = { picking = false })
                    }
                    if (!showPicker && tab == 3) {
                        PlaylistTopBarFilter(onOpenPlatformPicker = openPicker)
                    }
                }
            },
            navigationIcon = { if (!showPicker) navigationIcon() },
            actions = {
                if (inline) {
                    if (tab == 3) {
                        Spacer(Modifier.padding(horizontal = 8.dp).width(1.dp).height(16.dp).background(MeloraAppearance.divider))
                    }
                    PlatformUnderlineRow(leaderboard = tab == 1, inline = true, onDismiss = {})
                } else if (!showPicker) when (tab) {
                    1 -> LeaderboardPlatformFilter { picking = true }
                    2, 4 -> if (onSearch != null) {
                        if (tab == 4 && wide) {
                            Surface(
                                onClick = onSearch,
                                modifier = Modifier.padding(end = 12.dp).width(204.dp),
                                color = MeloraAppearance.card,
                                border = MeloraAppearance.cardBorder,
                                shape = CircleShape,
                            ) {
                                Row(
                                    Modifier.heightIn(min = 44.dp).padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(MeloraIcons.Search, null, Modifier.size(18.dp), tint = TextGray)
                                    Text("搜索听书", fontSize = 14.sp, color = TextGray, maxLines = 1)
                                }
                            }
                        } else {
                            IconButton(onClick = onSearch) {
                                Icon(MeloraIcons.Search, if (tab == 4) "搜索听书" else "搜索", tint = chromeActionTint())
                            }
                        }
                    }
                    else -> Unit
                }
            },
        )
    }

    if (!catalog || inline || MeloraAppearance.isEInk || !ValueAnimator.areAnimatorsEnabled()) {
        Header(picking, containerColor)
        return
    }

    // 底板和高度由外层固定，两个状态各自保留原有导航和标题排版。
    Box(Modifier.fillMaxWidth().height(titleHeight).background(containerColor)) {
        for (showPicker in listOf(false, true)) {
            val active = showPicker == picking
            AnimatedVisibility(
                visible = active,
                modifier = Modifier
                    .zIndex(if (active) 1f else 0f)
                    .then(
                        if (active) Modifier else Modifier
                            .clearAndSetSemantics {}
                            .focusProperties { canFocus = false },
                    )
                    // 监听在手势开始前已安装，返回时也能取消仍按在旧平台选项上的手势。
                    .pointerInput(showPicker) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (showPicker != picking) event.changes.forEach { it.consume() }
                            }
                        }
                    },
                // 两行文字的位置不同，错开淡入和淡出，避免标题与平台名重影。
                enter = fadeIn(tween(115, delayMillis = 35)),
                exit = fadeOut(tween(90)),
            ) {
                Header(showPicker, Color.Transparent)
            }
        }
    }
}

internal fun drawerTarget(offset: Float, width: Float, velocity: Float): Float = when {
    velocity > 500f -> width
    velocity < -500f -> 0f
    offset > width * 0.4f -> width
    else -> 0f
}

// 拖动和松手共用同一 Animatable；接手时先停旧动画，事件不得排队到松手之后。
@Composable
private fun Modifier.drawerSwipeable(
    drawerOffset: Animatable<Float, AnimationVector1D>,
    drawerWidthPx: Float,
    drawerMotion: AnimationSpec<Float>,
    scope: CoroutineScope,
): Modifier = draggable(
    state = rememberDraggableState { delta ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            drawerOffset.snapTo((drawerOffset.value + delta).coerceIn(0f, drawerWidthPx))
        }
    },
    orientation = Orientation.Horizontal,
    startDragImmediately = drawerOffset.isRunning,
    onDragStarted = { drawerOffset.stop() },
    onDragStopped = { velocity ->
        drawerOffset.animateTo(
            drawerTarget(drawerOffset.value, drawerWidthPx, velocity),
            drawerMotion,
            initialVelocity = velocity,
        )
    },
)


@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MeloraApp(modifier: Modifier = Modifier, initialTab: Int = 5) {
    val localDeletion = rememberLocalSongDeletion()
    val localSongsContent = rememberLocalSongsContent(
        songs = LocalSongListState.current.localSongs.value,
        sortField = MeloraSettings.localSortField.collectAsStateWithLifecycle().value,
        ascending = MeloraSettings.localSortAscending.collectAsStateWithLifecycle().value,
    )
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resetRootBack = LocalResetRootBack.current
    val imeVisible = WindowInsets.isImeVisible
    androidx.compose.runtime.SideEffect { if (imeVisible) resetRootBack() }
    val showExitButton by MeloraSettings.showExitButton.collectAsStateWithLifecycle()
    val exitApp = {
        PlaybackController.requestExit()
        // 先退役播放和在途连接，再离开最近任务，避免页面关闭后晚到回调恢复播放。
        (context as? android.app.Activity)?.finishAndRemoveTask()
        Unit
    }

    // 同一页面可以从侧栏直接打开，也可以从底栏的标题按钮推入。旋转和切换导航模式时保留进入方式。
    var rootTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, tabs.lastIndex)) }
    var pushedTab by rememberSaveable { mutableStateOf<Int?>(null) }
    val currentTab = pushedTab ?: rootTab
    // 搜索页分类状态 (歌曲/歌单/听书)
    var searchCategory by rememberSaveable(stateSaver = enumNameSaver(SearchCategory.entries)) {
        mutableStateOf(SearchCategory.Song)
    }

    // 侧栏跳转设置主菜单；设置页的“关于乐屿”仍从设置内部进入。
    var settingsNavSeq by remember { mutableIntStateOf(0) }
    var primaryScrollToTopRequest by remember(rootTab) { mutableIntStateOf(0) }
    var reselectRequest by remember(rootTab) { mutableIntStateOf(0) }
    val useBottomNavigation by MeloraSettings.useBottomNavigation.collectAsStateWithLifecycle()
    OnBottomTabReselect(reselectRequest) {
        pushedTab = null
    }

    fun pushPage(target: Int) {
        resetRootBack()
        pushedTab = target
    }
    fun navigateToTab(target: Int) {
        resetRootBack()
        val next = target.coerceIn(0, tabs.lastIndex)
        if (next == currentTab) return
        pushedTab = null
        rootTab = next
    }

    val density = LocalDensity.current
    // 侧栏宽度调至紧凑精致的 208dp
    val drawerWidth = 208.dp
    val chromeStartBleed = 8.dp // 小于侧栏12dp留白，不覆盖卡片。
    val chromeOutsets = remember { LayerOutsets(horizontal = chromeStartBleed, vertical = 0.dp) }
    val drawerWidthPx = with(density) { drawerWidth.toPx() }
    val windowSize = LocalWindowInfo.current.containerSize
    val windowWidth = with(density) { windowSize.width.toDp() }
    val windowHeight = with(density) { windowSize.height.toDp() }
    val layout = windowLayout(windowWidth, windowHeight)
    val isPersistentDrawer = layout.hasSidebar
    val bottomMode = windowSize.usesBottomNavigation(useBottomNavigation)
    val tabFade = if (bottomMode && !MeloraAppearance.isEInk && ValueAnimator.areAnimatorsEnabled()) {
        remember { Animatable(1f) }
    } else null
    val canOpenDrawer = !bottomMode && !isPersistentDrawer
    val navigationHeight = if (bottomMode) maxOf(56.dp, 36.dp + with(density) { 15.sp.toDp() }) else 0.dp
    // 横屏短窗和大字号优先保留可滚动的导航区域。
    val smallPane = layout == WindowLayout.SmallLandscape
    val compactHeader = smallPane || windowHeight < 600.dp || density.fontScale > 1.3f

    // 侧栏横向位移：0f=关闭，drawerWidthPx=完全拉出
    val drawerOffset = remember { Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(drawerWidthPx) {
        val previousWidth = drawerOffset.upperBound
        val fraction = previousWidth?.takeIf { it > 0f }?.let { drawerOffset.value / it }
        drawerOffset.updateBounds(0f, drawerWidthPx)
        if (fraction != null) drawerOffset.snapTo(fraction * drawerWidthPx)
    }
    // 位移每帧改变；交互域只在开/关边界改变，不能带动整个导航树逐帧重组。
    val drawerOpen by remember(canOpenDrawer) {
        derivedStateOf { canOpenDrawer && drawerOffset.value > 0.5f }
    }
    // 临界阻尼：侧栏推页不来回弹（0.85 会过冲，表现为页面左右"皮筋"）
    val drawerMotion: AnimationSpec<Float> = if (MeloraAppearance.isEInk) snap()
        else spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)
    var pendingDrawerTab by remember { mutableStateOf<Int?>(null) }
    fun closeDrawer() {
        pendingDrawerTab = null
        scope.launch { drawerOffset.animateTo(0f, drawerMotion) }
    }
    androidx.compose.runtime.LaunchedEffect(canOpenDrawer) {
        if (!canOpenDrawer) {
            pendingDrawerTab = null
            drawerOffset.snapTo(0f)
        }
    }
    fun prepareTabNavigation(index: Int) {
        if (index == 7) {
            settingsNavSeq++
        } else if (isPersistentDrawer && index == currentTab && index in 1..4) {
            // 发现与听书在宽屏不再单独显示标题，重新点击当前入口即可回顶。
            primaryScrollToTopRequest++
        }
    }
    val openDrawer: (() -> Unit)? = if (!canOpenDrawer) null else {
        { scope.launch { drawerOffset.animateTo(drawerWidthPx, drawerMotion) } }
    }

    // 与播放层使用同一状态，清空后同时撤销底栏占位和所有旧曲目展示。
    val playback = PlaybackController.state.collectAsStateWithLifecycle()
    val hasActivePlayback by remember(playback) { derivedStateOf { playback.value.current != null } }
    val playerNavigationInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val playerSheetBackState = if (hasActivePlayback) rememberPlayerSheetBackState() else null
    val playerOwnsBack = playerSheetBackState?.ownsBack == true
    val miniBarHeight = miniPlayerHeight(windowWidth, windowHeight, bottomMode)
    val bottomHeight = navigationHeight + if (hasActivePlayback) miniBarHeight else 0.dp
    val coverInset = if (hasActivePlayback) miniPlayerCoverInset(bottomMode, layout.wideContent) else 0.dp
    val systemTop = stableSystemTopInset()
    val drawerTop = systemTop + 10.dp
    val drawerBottom = if (hasActivePlayback) miniBarHeight + 20.dp else 10.dp
    // 放不下标题、退出卡片和至少两行导航时，整个侧栏共用一个滚动区域。
    val scrollWholeDrawer = smallPane || windowHeight - drawerTop - drawerBottom - playerNavigationInset < 224.dp

    // 记住停留页面：下次启动回到上次的 Tab（搜索/发现/歌单…）
    androidx.compose.runtime.LaunchedEffect(currentTab) {
        resetRootBack()
        MeloraSettings.updateLastTab(currentTab)
    }

    // 侧栏打开时的系统返回拦截
    if (drawerOpen) {
        PageBackHandler(enabled = !playerOwnsBack) { closeDrawer() }
    }

    SourceAliasProvider {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(CanvasBackground),
        ) {
        // 抽屉与宽屏常驻栏共用同一套导航。
        if (!bottomMode) Column(
            modifier = Modifier
                .width(drawerWidth)
                .then(if (isPersistentDrawer) Modifier.testTag("main-navigation-drawer") else Modifier)
                .fillMaxHeight()
                .graphicsLayer {
                    translationX = if (isPersistentDrawer) 0f else drawerOffset.value - drawerWidthPx
                }
                .then(
                    if (!canOpenDrawer) Modifier else Modifier.drawerSwipeable(
                        drawerOffset = drawerOffset,
                        drawerWidthPx = drawerWidthPx,
                        drawerMotion = drawerMotion,
                        scope = scope,
                    ),
                )
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    top = drawerTop,
                )
                .navigationBarsPadding()
                .padding(bottom = drawerBottom)
                .then(if (scrollWholeDrawer) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(if (compactHeader) 8.dp else 12.dp),
        ) {
            DrawerSurface(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = if (compactHeader) 48.dp else 82.dp)
                        .padding(horizontal = 10.dp, vertical = if (compactHeader) 6.dp else 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painterResource(R.drawable.ic_melora_logo),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            colorFilter = if (MeloraAppearance.isEInk) {
                                ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
                            } else null,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = buildAnnotatedString {
                                append("乐屿 ")
                                withStyle(SpanStyle(color = TextGray, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)) {
                                    append("Melora")
                                }
                            },
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextDark,
                        )
                    }
                    if (!compactHeader) {
                        Text(
                            text = "沉浸式音乐 & 听书",
                            modifier = Modifier.padding(top = 5.dp),
                            fontSize = 12.sp,
                            color = TextGray,
                        )
                    }
                }
            }

            // 整栏滚动时让菜单自然展开，避免在无限高度内嵌套纵向滚动。
            val menuBounds = if (scrollWholeDrawer) Modifier else Modifier.weight(1f)
            val menuScroll = if (scrollWholeDrawer) Modifier else Modifier.verticalScroll(rememberScrollState())
            Box(menuBounds.fillMaxWidth()) {
                DrawerSurface(Modifier.fillMaxWidth()) {
                    Column(menuScroll.padding(vertical = 6.dp)) {
                        tabs.forEachIndexed { index, item ->
                            DrawerItemEntry(
                                item = item,
                                modifier = Modifier.testTag("main-navigation-item-$index"),
                                compact = smallPane,
                                selected = currentTab == index,
                                onClick = {
                                    prepareTabNavigation(index)
                                    if (isPersistentDrawer) {
                                        navigateToTab(index)
                                    } else if (index == currentTab) {
                                        closeDrawer()
                                    } else {
                                        // 页面首次组合/布局先完成，不能让耗时吃掉收回动画的开头。
                                        pendingDrawerTab = index
                                        navigateToTab(index)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (showExitButton) {
                DrawerSurface(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("main-navigation-exit")
                            .clickable(role = Role.Button, onClick = exitApp)
                            .heightIn(min = 48.dp)
                            .padding(horizontal = DrawerItemInset * 2, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MenuIcon(DuotoneIcons.Exit, MenuTone.Coral, navigation = true)
                        Spacer(Modifier.width(DrawerIconGap))
                        Text(
                            text = "退出乐屿",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextDark,
                        )
                    }
                }
            }
        }

        // --- 2. 主页面；仅横向大窗口常驻导航，切换布局时保留同一内容树 ---
        CompositionLocalProvider(
            LocalPageActive provides (!drawerOpen && !playerOwnsBack),
            LocalPaneNavigation provides isPersistentDrawer,
            LocalChromeStartBleed provides chromeStartBleed,
            LocalChromeSystemTopInset provides systemTop,
        ) {
            ChromeScaffold(
                containerColor = Color.Transparent,
                expectedTopBarHeight = 0.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = if (isPersistentDrawer) drawerWidth else 0.dp)
                    .graphicsLayer {
                        translationX = if (canOpenDrawer) drawerOffset.value else 0f
                        outsets = chromeOutsets
                        // 播放器移动时复用静止底页的纹理，避免每帧重放整屏列表绘制。
                        // 在layer阶段判断，不逐帧重组；停稳即恢复正常绘制并释放缓存层。
                        val sheet = playerSheetBackState?.sheet
                        val moving = sheet != null && sheet.offset > 0f &&
                            sheet.offset < sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
                        compositingStrategy = if (moving) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    }
                    .then(
                        if (!canOpenDrawer) Modifier else Modifier.drawerSwipeable(
                            drawerOffset = drawerOffset,
                            drawerWidthPx = drawerWidthPx,
                            drawerMotion = drawerMotion,
                            scope = scope,
                        ),
                    ),
                bottomBar = if (bottomHeight > 0.dp) {
                    // 键盘可见标志会先于高度变化。系统导航区只扣一次，键盘超过底栏后才接管占位。
                    { Spacer(Modifier.navigationBarsPadding().heightIn(min = bottomHeight - coverInset).imePadding()) }
                } else null,
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = tabFade?.value ?: 1f }
                        .testTag("main-navigation-content"),
                ) {
                    // 以扣除常驻侧栏后的可用空间计算，分屏和大字号仍保留完整操作入口。
                    val wideRoot = layout == WindowLayout.Expanded && maxWidth >= 640.dp * density.fontScale.coerceAtLeast(1f)
                    val wideCatalog = layout.wideContent && catalogPlatformsFit(maxWidth, density.fontScale)
                    MainTabHost(rootTab, pushedTab, bottomMode) { visibleTab ->
                        Box(Modifier.fillMaxSize().onGloballyPositioned {
                            if (pendingDrawerTab == visibleTab && currentTab == visibleTab) closeDrawer()
                        }) {
                            // 推入的页面随窗口重排，返回仍走原来的入口。底栏中的独立页沿用对应标签。
                            val pushed = visibleTab != rootTab
                            val parent = if (pushed) rootTab else bottomParent(visibleTab)
                            val showBack = pushed || (bottomMode && parent != visibleTab)
                            val returnToParent = { navigateToTab(parent) }
                            PageBackHandler(enabled = showBack, onBack = returnToParent)
                            val menuIcon: @Composable () -> Unit = {
                                if (showBack) {
                                    IconButton(onClick = returnToParent) {
                                        Icon(MeloraIcons.Back, "返回发现", tint = TextDark)
                                    }
                                } else if (openDrawer != null) {
                                    IconButton(onClick = openDrawer) {
                                        Icon(MeloraIcons.Menu, "打开侧栏", tint = TextDark)
                                    }
                                }
                            }
                            val discoverSearch: (() -> Unit)? =
                                if (bottomMode && visibleTab == 2) ({ pushPage(0) }) else null
                            val primaryHeader: @Composable () -> Unit = {
                                MainPageHeader(
                                    tab = visibleTab,
                                    isDetail = showBack,
                                    wide = if (visibleTab == 3) wideCatalog else wideRoot,
                                    onTitleClick = { primaryScrollToTopRequest++ },
                                    navigationIcon = menuIcon,
                                    onSearch = discoverSearch,
                                )
                            }
                            when (visibleTab) {
                                0 -> SearchScreen(
                                    category = searchCategory,
                                    onCategoryChange = { searchCategory = it },
                                    navigationIcon = menuIcon,
                                    isDetail = showBack,
                                )
                                1 -> LeaderboardScreen(
                                    scrollToTopRequest = primaryScrollToTopRequest,
                                    reselectRequest = reselectRequest,
                                ) { title ->
                                    MainPageHeader(1, { primaryScrollToTopRequest++ }, menuIcon, titleContent = title, wide = wideCatalog)
                                }
                                2 -> {
                                    var catalog by rememberSaveable(
                                        stateSaver = enumNameSaver<DiscoverCatalog?>(DiscoverCatalog.entries),
                                    ) { mutableStateOf<DiscoverCatalog?>(null) }
                                    OnBottomTabReselect(reselectRequest) { catalog = null }
                                    DetailPageHost(
                                        target = catalog,
                                        contentKey = DiscoverCatalog::name,
                                        detail = { destination ->
                                            // 先登记目录层返回，内部歌单详情和平台选择仍优先消费Back。
                                            PageBackHandler { catalog = null }
                                            var scrollRequest by remember { mutableIntStateOf(0) }
                                            val backIcon: @Composable () -> Unit = {
                                                IconButton(onClick = { catalog = null }) {
                                                    Icon(MeloraIcons.Back, contentDescription = "返回发现", tint = TextDark)
                                                }
                                            }
                                            val header: @Composable () -> Unit = {
                                                MainPageHeader(
                                                    tab = destination.tab,
                                                    isDetail = true,
                                                    wide = wideCatalog,
                                                    onTitleClick = { scrollRequest++ },
                                                    navigationIcon = backIcon,
                                                )
                                            }
                                            when (destination) {
                                                DiscoverCatalog.Playlists -> PlaylistsScreen(primaryHeader = header, scrollToTopRequest = scrollRequest)
                                                DiscoverCatalog.Leaderboards -> LeaderboardScreen(scrollToTopRequest = scrollRequest, isDetail = true) { title ->
                                                    MainPageHeader(destination.tab, { scrollRequest++ }, backIcon, titleContent = title, wide = wideCatalog)
                                                }
                                                DiscoverCatalog.Audiobooks -> AudiobooksScreen(
                                                    scrollToTopRequest = scrollRequest,
                                                    primaryHeader = { onSearch ->
                                                        MainPageHeader(4, { scrollRequest++ }, backIcon, onSearch, wide = wideRoot, isDetail = true)
                                                    },
                                                )
                                            }
                                        },
                                    ) {
                                        DiscoverScreen(
                                            navigationIcon = menuIcon,
                                            onSearch = discoverSearch,
                                            reselectRequest = reselectRequest,
                                            wideRoot = wideRoot,
                                            primaryHeader = primaryHeader,
                                            onNavigateToTab = { target ->
                                                val destination = DiscoverCatalog.fromTab(target)
                                                if (destination != null) catalog = destination else navigateToTab(target)
                                            },
                                            scrollToTopRequest = primaryScrollToTopRequest,
                                        )
                                    }
                                }
                                3 -> PlaylistsScreen(primaryHeader = primaryHeader, scrollToTopRequest = primaryScrollToTopRequest)
                                4 -> AudiobooksScreen(
                                    reselectRequest = reselectRequest,
                                    scrollToTopRequest = primaryScrollToTopRequest,
                                    primaryHeader = { onSearch ->
                                        MainPageHeader(4, { primaryScrollToTopRequest++ }, menuIcon, onSearch, wide = wideRoot)
                                    },
                                )
                                5 -> LocalSongsPage(
                                    reselectRequest = reselectRequest,
                                    content = localSongsContent,
                                    deletion = localDeletion,
                                    onOpenDrawer = openDrawer,
                                )
                                6 -> MyLibraryScreen(
                                    reselectRequest = reselectRequest,
                                    onOpenDrawer = openDrawer,
                                    onOpenPlayer = { playerSheetBackState?.requestExpand() },
                                    onSettings = if (bottomMode) ({ pushPage(7) }) else null,
                                )
                                7 -> SettingsMasterScreen(
                                    onOpenDrawer = openDrawer,
                                    requestSeq = settingsNavSeq,
                                    onBackToLibrary = if (showBack) returnToParent else null,
                                )
                            }
                        }
                    }
                }
            }
        }

        // --- 3. 抽屉展开时覆盖在主页面上的点击遮罩 ---
        if (drawerOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = drawerOffset.value
                    }
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                    ) {
                        closeDrawer()
                    }
                    .drawerSwipeable(
                        drawerOffset = drawerOffset,
                        drawerWidthPx = drawerWidthPx,
                        drawerMotion = drawerMotion,
                        scope = scope,
                    ),
            )
        }

        PlaybackMessage(
            playback = playback,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (bottomHeight > 0.dp) bottomHeight + maxOf(24.dp, playerNavigationInset + 8.dp) else 32.dp)
                .padding(horizontal = 24.dp),
        )

        // --- 5. 一体化持久播放层 ---
        if (playerSheetBackState != null) {
            ContinuousPlayerSheet(
                playback = playback,
                modifier = Modifier.align(Alignment.BottomCenter),
                backState = playerSheetBackState,
                navigationHeight = navigationHeight,
            )
        } else {
            SystemBarsAppearance(darkStatusIcons = androidx.compose.material3.MaterialTheme.colorScheme.surface.luminance() > 0.5f)
        }
        if (bottomMode && !imeVisible) {
            BottomNavigation(
                selected = bottomParent(currentTab),
                height = navigationHeight,
                hasPlayer = hasActivePlayback,
                animateSelection = tabFade != null,
                enabled = !playerOwnsBack,
                modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer {
                    // 导航跟随面板拖动退出，播放条到全屏的封面坐标始终按同一窗口计算。
                    val sheet = playerSheetBackState?.sheet
                    val distance = if (sheet == null) 0f else sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed) - sheet.offset
                    translationY = if (distance.isFinite()) distance.coerceIn(0f, size.height) else 0f
                },
            ) { index ->
                if (index == rootTab) {
                    resetRootBack()
                    reselectRequest++
                } else {
                    navigateToTab(index)
                    // 只淡入新首页，不保留上一页。连点时从头开始，播放条与底栏不参与淡入。
                    if (tabFade != null && index != bottomParent(currentTab)) {
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            tabFade.snapTo(0.85f)
                            tabFade.animateTo(1f, tween(120, easing = LinearOutSlowInEasing))
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun PlaybackMessage(playback: State<PlayerUiState>, modifier: Modifier) {
    val notice = remember(playback) { derivedStateOf { playback.value.notice } }.value
    val message = notice?.visibleText
    val eInk = MeloraAppearance.isEInk
    var displayedMessage by remember { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(message) {
        if (message != null) displayedMessage = message
    }
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = if (eInk) androidx.compose.animation.EnterTransition.None
            else fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
        exit = if (eInk) androidx.compose.animation.ExitTransition.None
            else fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 2 },
        modifier = modifier,
    ) {
        val text = message ?: displayedMessage
        if (text.isNotBlank()) {
            val isDark = MeloraAppearance.isDark
            val isError = text.contains("失败") || text.contains("不可用") || text.contains("错误") || text.contains("无法")
            val isSuccess = text.contains("已") || text.contains("成功") || text.contains("完成")
            val isWarning = text.contains("超时") || text.contains("未获得") ||
                text.contains("未找到") || text.contains("限制") || text.contains("失效")

            val icon = when {
                isError -> DuotoneIcons.Error
                isWarning -> DuotoneIcons.Warning
                isSuccess -> DuotoneIcons.Success
                text.contains("下载") -> DuotoneIcons.Download
                else -> DuotoneIcons.Info
            }
            val iconTint = when {
                eInk -> Color.Black
                isError -> if (isDark) Color(0xFFF87171) else Color(0xFFDC2626)
                isWarning -> if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
                isSuccess -> if (isDark) Color(0xFF34D399) else Color(0xFF059669)
                else -> if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
            }

            val capsuleBg = when {
                eInk -> Color.White
                isDark -> Color(0xFF18181B)
                else -> Color(0xF2FFFFFF)
            }
            val capsuleBorder = if (isDark) Color(0x1AFFFFFF) else Color(0x14000000)
            val textColor = MeloraAppearance.textMain

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = capsuleBg,
                shadowElevation = 0.dp,
                border = if (eInk) MeloraAppearance.cardBorder else BorderStroke(1.dp, capsuleBorder),
                modifier = Modifier.clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                ) { PlaybackController.consumeMessage(notice) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = text,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = textColor,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun LeaderboardPlatformFilter(onOpenPlatformPicker: () -> Unit) {
    val currentId by MeloraSettings.leaderboardPlatform.collectAsStateWithLifecycle()
    val platform = PlatformSource.musicPlatform(currentId) ?: PlatformSource.Kuwo

    Box(modifier = Modifier.padding(end = 8.dp)) {
        ChromeActionSurface(
            onClick = onOpenPlatformPicker,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(start = 10.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (MeloraAppearance.isEInk) TextGray else platform.dotColor.copy(alpha = 0.55f)),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    sourceAliasDisplay(platform.id, platform.boardLabel),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 104.dp),
                )
                Spacer(Modifier.width(2.dp))
                Icon(
                    MeloraIcons.ChevronDown,
                    contentDescription = "切换平台",
                    tint = TextGray,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun DrawerItemEntry(
    item: MainTabItem,
    selected: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val target = if (selected) 1f else 0f
    val emphasis = if (eInk) target else animateFloatAsState(
        targetValue = target,
        animationSpec = tween(180),
        label = "drawerSelection",
    ).value
    val accent = MeloraAppearance.brand
    val selectedFill = when {
        eInk -> MeloraAppearance.segmentTrack
        MeloraAppearance.isDark -> MeloraAppearance.tintBlue
        else -> MeloraAppearance.softFill
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = DrawerItemInset, vertical = if (compact) 0.dp else 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(lerp(MeloraAppearance.card, selectedFill, emphasis))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = DrawerItemInset, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuIcon(item.icon, item.tone, emphasis, navigation = true)
        Spacer(Modifier.width(DrawerIconGap))
        Text(
            text = item.label,
            modifier = Modifier.graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0.5f)
                scaleX = 1f + emphasis / 14f
                scaleY = scaleX
            },
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = lerp(TextDark, accent, emphasis),
        )
    }
}
