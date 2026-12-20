package com.leyu.melora.ui

import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.windowLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Leaderboard
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.clip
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.startup.StartupPage
import com.leyu.melora.ui.common.PageBackHandler
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.common.LocalPaneNavigation
import com.leyu.melora.ui.common.LocalResetRootBack
import com.leyu.melora.ui.common.PlatformChoice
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
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.chromeHeaderColor
import com.leyu.melora.ui.player.ContinuousPlayerSheet
import com.leyu.melora.ui.player.DesktopMiniPlayerHeight
import com.leyu.melora.ui.player.MiniPlayerContentHeight
import com.leyu.melora.ui.player.playerUsesDesktopMiniBar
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

private val PrimaryTopBarHeight = 64.dp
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

private data class MainTabItem(
    val label: String,
    val icon: ImageVector,
    val tone: MenuTone,
)

private val tabs = listOf(
    MainTabItem("搜索", Icons.Outlined.Search, MenuTone.Blue),
    MainTabItem("排行榜", Icons.Outlined.Leaderboard, MenuTone.Coral),
    MainTabItem("发现", Icons.Outlined.Explore, MenuTone.Amber),
    MainTabItem("歌单", Icons.AutoMirrored.Outlined.QueueMusic, MenuTone.Teal),
    MainTabItem("听书", Icons.Outlined.Headphones, MenuTone.Violet),
    MainTabItem("本地歌曲", Icons.Outlined.MusicNote, MenuTone.Green),
    MainTabItem("我的列表", Icons.Outlined.FavoriteBorder, MenuTone.Indigo),
    MainTabItem("设置", Icons.Outlined.Settings, MenuTone.Slate),
)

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
private fun MainPageHeader(
    tab: Int,
    onTitleClick: () -> Unit,
    navigationIcon: @Composable () -> Unit,
    onSearch: () -> Unit = {},
    titleContent: (@Composable () -> Unit)? = null,
    wide: Boolean = false,
) {
    var platformPickerOpen by remember(tab) { mutableStateOf(false) }
    // 顶栏：普通态（侧栏 + 标题 + 平台）⇄ 平台选择态（取消 + 五个平台下划线）
    // 平台选择在栏内切换；整条主栏随所属页面一起参与导航过渡。
    val isPlatformTab = tab == 1 || tab == 3
    val picking = platformPickerOpen && isPlatformTab
    PageBackHandler(enabled = picking) { platformPickerOpen = false }
    TopAppBar(
        windowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        // 栏内材质由共享框架统一处理，文字和按钮始终保持清晰。
        colors = TopAppBarDefaults.topAppBarColors(containerColor = chromeHeaderColor()),
        title = {
            if (picking) {
                val selectedId by (if (tab == 1) MeloraSettings.leaderboardPlatform else MeloraSettings.playlistPlatform).collectAsStateWithLifecycle()
                val platforms = if (tab == 1) PlatformSource.boardOrder else PlatformSource.musicPlatforms
                val choices = platforms.map { platform ->
                    val label = if (tab == 1) platform.boardLabel else platform.label
                    PlatformChoice(platform.id, sourceAliasDisplay(platform.id, label), platform.dotColor)
                }
                PlatformUnderlineRow(
                    choices = choices,
                    selectedId = selectedId,
                    onSelect = { choice ->
                        if (choice.id == selectedId) {
                            platformPickerOpen = false
                        } else if (tab == 1) {
                            MeloraSettings.updateLeaderboardPlatform(choice.id)
                            platformPickerOpen = false
                        } else {
                            MeloraSettings.updatePlaylistPlatform(choice.id)
                            MeloraSettings.updatePlaylistTag("", "全部歌单")
                            platformPickerOpen = false
                        }
                    },
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PrimaryTopBarHeight)
                        .titleScrollToTop(onTitleClick),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (titleContent != null) titleContent() else if (wide && tab == 3) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(MeloraIcons.Playlist, null, tint = MeloraAppearance.brand, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("歌单广场", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = TextDark)
                        }
                    } else Text(
                        tabs[tab].label,
                        fontWeight = FontWeight.Medium,
                        fontSize = 19.sp,
                        color = TextDark,
                    )
                }
            }
        },
        navigationIcon = { if (!picking) navigationIcon() },
        actions = {
            if (!picking) when (tab) {
                1 -> LeaderboardPlatformFilter(wide, onOpenPlatformPicker = { platformPickerOpen = true })
                3 -> PlaylistTopBarFilter(wide = wide, onOpenPlatformPicker = { platformPickerOpen = true })
                4 -> IconButton(onClick = onSearch) {
                    Icon(MeloraIcons.Search, contentDescription = "搜索听书", tint = TextDark)
                }
                else -> Unit
            }
        },
    )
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
    drawerSpring: AnimationSpec<Float>,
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
            drawerSpring,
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

    // 当前选中的 Tab，默认停留在“本地歌曲” (索引 5)
    var currentTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, tabs.lastIndex)) }
    // 搜索页分类状态 (歌曲/歌单/听书)
    var searchCategory by rememberSaveable(stateSaver = enumNameSaver(SearchCategory.entries)) {
        mutableStateOf(SearchCategory.Song)
    }

    // 侧栏跳转设置主菜单；设置页的“关于乐屿”仍从设置内部进入。
    var settingsNavSeq by remember { mutableIntStateOf(0) }
    var primaryScrollToTopRequest by remember { mutableIntStateOf(0) }
    fun navigateToTab(target: Int) {
        resetRootBack()
        val next = target.coerceIn(0, tabs.lastIndex)
        currentTab = next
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
    val drawerOpen by remember(isPersistentDrawer) {
        derivedStateOf { !isPersistentDrawer && drawerOffset.value > 0.5f }
    }
    // 临界阻尼：侧栏推页不来回弹（0.85 会过冲，表现为页面左右"皮筋"）
    val drawerSpring = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)
    var pendingDrawerTab by remember { mutableStateOf<Int?>(null) }
    fun closeDrawer() {
        pendingDrawerTab = null
        scope.launch { drawerOffset.animateTo(0f, drawerSpring) }
    }
    androidx.compose.runtime.LaunchedEffect(isPersistentDrawer) {
        if (isPersistentDrawer) {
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
    val openDrawer: (() -> Unit)? = if (isPersistentDrawer) null else {
        { scope.launch { drawerOffset.animateTo(drawerWidthPx, drawerSpring) } }
    }

    // 与播放层使用同一状态，清空后同时撤销底栏占位和所有旧曲目展示。
    val playback = PlaybackController.state.collectAsStateWithLifecycle()
    val hasActivePlayback by remember(playback) { derivedStateOf { playback.value.current != null } }
    val playerNavigationInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val playerSheetBackState = if (hasActivePlayback) rememberPlayerSheetBackState() else null
    val playerOwnsBack = playerSheetBackState?.ownsBack == true
    // 平板竖屏只收起导航，底栏占位仍与播放器的实际布局一致。
    val miniBarHeight = if (playerUsesDesktopMiniBar(windowWidth.value, windowHeight.value)) {
        DesktopMiniPlayerHeight
    } else MiniPlayerContentHeight
    val drawerTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 10.dp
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
        Column(
            modifier = Modifier
                .width(drawerWidth)
                .then(if (isPersistentDrawer) Modifier.testTag("main-navigation-drawer") else Modifier)
                .fillMaxHeight()
                .graphicsLayer {
                    translationX = if (isPersistentDrawer) 0f else drawerOffset.value - drawerWidthPx
                }
                .then(
                    if (isPersistentDrawer) Modifier else Modifier.drawerSwipeable(
                        drawerOffset = drawerOffset,
                        drawerWidthPx = drawerWidthPx,
                        drawerSpring = drawerSpring,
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
                            .padding(horizontal = 22.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            MeloraIcons.Exit,
                            contentDescription = null,
                            tint = MeloraAppearance.accent,
                            modifier = Modifier.size(21.dp),
                        )
                        Spacer(Modifier.width(16.dp))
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
        ) {
            ChromeScaffold(
                containerColor = Color.Transparent,
                expectedTopBarHeight = 0.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = if (isPersistentDrawer) drawerWidth else 0.dp)
                    .graphicsLayer {
                        translationX = if (isPersistentDrawer) 0f else drawerOffset.value
                        outsets = chromeOutsets
                        // 播放器移动时复用静止底页的纹理，避免每帧重放整屏列表绘制。
                        // 在layer阶段判断，不逐帧重组；停稳即恢复正常绘制并释放缓存层。
                        val sheet = playerSheetBackState?.sheet
                        val moving = sheet != null && sheet.offset > 0f &&
                            sheet.offset < sheet.anchors.positionOf(PlayerSheetAnchor.Collapsed)
                        compositingStrategy = if (moving) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    }
                    .then(
                        if (isPersistentDrawer) Modifier else Modifier.drawerSwipeable(
                            drawerOffset = drawerOffset,
                            drawerWidthPx = drawerWidthPx,
                            drawerSpring = drawerSpring,
                            scope = scope,
                        ),
                    ),
                bottomBar = if (hasActivePlayback && !imeVisible) {
                    { Spacer(Modifier.navigationBarsPadding().height(miniBarHeight)) }
                } else null,
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("main-navigation-content"),
                ) {
                    // 以扣除常驻侧栏后的可用空间计算，分屏和大字号仍保留完整操作入口。
                    val wideRoot = layout == WindowLayout.Expanded && maxWidth >= 640.dp * density.fontScale.coerceAtLeast(1f)
                    // 底页可能晚于 mini 播放器注册返回，不能依赖 dispatcher 的注册顺序。
                    // 同级切换由抽屉收回提供唯一运动，不再叠加横移/交叉淡化。
                    key(currentTab) {
                        val visibleTab = currentTab
                        Box(Modifier.fillMaxSize().onGloballyPositioned {
                            if (pendingDrawerTab == visibleTab && currentTab == visibleTab) closeDrawer()
                        }) {
                            val menuIcon: @Composable () -> Unit = {
                                if (!isPersistentDrawer) {
                                    IconButton(onClick = {
                                        scope.launch {
                                            drawerOffset.animateTo(if (drawerOffset.value > 10f) 0f else drawerWidthPx, drawerSpring)
                                        }
                                    }) { Icon(MeloraIcons.Menu, contentDescription = "打开侧栏", tint = TextDark) }
                                }
                            }
                            val primaryHeader: @Composable () -> Unit = {
                                MainPageHeader(
                                    tab = visibleTab,
                                    wide = wideRoot,
                                    onTitleClick = { primaryScrollToTopRequest++ },
                                    navigationIcon = menuIcon,
                                )
                            }
                            when (visibleTab) {
                                0 -> SearchScreen(
                                    wideRoot = wideRoot,
                                    category = searchCategory,
                                    onCategoryChange = { searchCategory = it },
                                    navigationIcon = menuIcon,
                                )
                                1 -> LeaderboardScreen(scrollToTopRequest = primaryScrollToTopRequest) { title ->
                                    MainPageHeader(1, { primaryScrollToTopRequest++ }, menuIcon, titleContent = title, wide = wideRoot)
                                }
                                2 -> {
                                    var catalog by rememberSaveable(
                                        stateSaver = enumNameSaver<DiscoverCatalog?>(DiscoverCatalog.entries),
                                    ) { mutableStateOf<DiscoverCatalog?>(null) }
                                    DetailPageHost(
                                        target = catalog,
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
                                                    wide = wideRoot,
                                                    onTitleClick = { scrollRequest++ },
                                                    navigationIcon = backIcon,
                                                )
                                            }
                                            when (destination) {
                                                DiscoverCatalog.Playlists -> PlaylistsScreen(primaryHeader = header, scrollToTopRequest = scrollRequest)
                                                DiscoverCatalog.Leaderboards -> LeaderboardScreen(scrollToTopRequest = scrollRequest) { title ->
                                                    MainPageHeader(destination.tab, { scrollRequest++ }, backIcon, titleContent = title, wide = wideRoot)
                                                }
                                                DiscoverCatalog.Audiobooks -> AudiobooksScreen(
                                                    scrollToTopRequest = scrollRequest,
                                                    primaryHeader = { onSearch ->
                                                        MainPageHeader(4, { scrollRequest++ }, backIcon, onSearch)
                                                    },
                                                )
                                            }
                                        },
                                    ) {
                                        DiscoverScreen(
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
                                    wideRoot = wideRoot,
                                    scrollToTopRequest = primaryScrollToTopRequest,
                                    primaryHeader = { onSearch ->
                                        MainPageHeader(4, { primaryScrollToTopRequest++ }, menuIcon, onSearch)
                                    },
                                )
                                5 -> LocalSongsPage(
                                    content = localSongsContent,
                                    deletion = localDeletion,
                                    onOpenDrawer = openDrawer,
                                )
                                6 -> MyLibraryScreen(
                                    onOpenDrawer = openDrawer,
                                    onOpenPlayer = { playerSheetBackState?.requestExpand() },
                                )
                                7 -> SettingsMasterScreen(
                                    onOpenDrawer = openDrawer,
                                    requestSeq = settingsNavSeq,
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
                        drawerSpring = drawerSpring,
                        scope = scope,
                    ),
            )
        }

        PlaybackMessage(
            playback = playback,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (hasActivePlayback) miniBarHeight + maxOf(24.dp, playerNavigationInset + 8.dp) else 32.dp)
                .padding(horizontal = 24.dp),
        )

        // --- 5. 一体化持久播放层 ---
        if (playerSheetBackState != null) {
            ContinuousPlayerSheet(
                playback = playback,
                modifier = Modifier.align(Alignment.BottomCenter),
                backState = playerSheetBackState,
            )
        } else {
            SystemBarsAppearance(darkStatusIcons = androidx.compose.material3.MaterialTheme.colorScheme.surface.luminance() > 0.5f)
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
                isError -> Icons.Rounded.ErrorOutline
                isWarning -> Icons.Rounded.WarningAmber
                isSuccess -> Icons.Rounded.CheckCircle
                text.contains("下载") -> Icons.Outlined.Download
                else -> Icons.Outlined.Info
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
private fun LeaderboardPlatformFilter(wide: Boolean, onOpenPlatformPicker: () -> Unit) {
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
                    fontSize = if (wide) 14.sp else 12.sp,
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
            .padding(horizontal = 8.dp, vertical = if (compact) 0.dp else 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(lerp(MeloraAppearance.card, selectedFill, emphasis))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuIcon(item.icon, item.tone, emphasis, navigation = true)
        Spacer(Modifier.width(11.dp))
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
