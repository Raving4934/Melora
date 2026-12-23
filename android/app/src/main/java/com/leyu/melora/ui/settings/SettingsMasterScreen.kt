package com.leyu.melora.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.PageBackHandler
import com.leyu.melora.ui.common.TextTabs
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.isShortWindow

internal enum class SettingsSubPage(val title: String, val tab: String = title) {
    None("设置"),
    Basic("基本设置", "基本"),
    CustomSource("自定义源管理", "音源"),
    Playback("播放设置", "播放"),
    Download("下载设置", "下载"),
    DesktopLyrics("桌面歌词"),
    LocalMusic("本地歌曲", "本地"),
    Sync("同步与备份", "同步"),
    Others("其他设置", "其他"),
    About("关于乐屿", "关于"),
}

private val categories = SettingsSubPage.entries.filterNot { it == SettingsSubPage.None }
private val labels = categories.map { it.tab }

internal enum class SettingsLayout(val tabbed: Boolean = false, val split: Boolean = false) {
    Phone,
    PhoneLandscape(split = true),
    StackedTabs(tabbed = true),
    InlineTabs(tabbed = true),
    Split(tabbed = true, split = true),
}

@Composable
fun SettingsMasterScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    requestSeq: Int = 0,
    onBackToLibrary: (() -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val scale = density.fontScale.coerceAtLeast(1f)
        // 宽度已扣除侧栏。用窗口高度判断短窗，避免输入法弹起时切换导航。
        val window = LocalWindowInfo.current.containerSize
        val phone = with(density) { isShortWindow(window.height.toDp()) } || maxWidth < 600.dp
        val landscapePhone = phone && window.width > window.height
        val menuColumns = if (landscapePhone) landscapeSettingsMenuColumns(maxWidth, scale) else 1
        val layout = when {
            // 两列各自需容纳标签及带图标的三段选择器。
            landscapePhone && maxWidth >= 326.dp + 400.dp * scale -> SettingsLayout.PhoneLandscape
            phone -> SettingsLayout.Phone
            // 标题与页签先分行。表单另留出两列卡片、间距和放大后的辅助说明宽度。
            maxWidth < 398.dp + 320.dp * scale -> SettingsLayout.StackedTabs
            maxWidth < 320.dp + 520.dp * scale -> SettingsLayout.InlineTabs
            else -> SettingsLayout.Split
        }
        val tablet = layout.tabbed
        var current by rememberSaveable(requestSeq, stateSaver = enumNameSaver(SettingsSubPage.entries)) {
            mutableStateOf(SettingsSubPage.None)
        }
        val selected = current.takeUnless { it == SettingsSubPage.None } ?: if (tablet) SettingsSubPage.Basic else null
        val navigate: (SettingsSubPage) -> Unit = { current = it }
        DetailPageHost(
            target = selected,
            contentKey = { if (tablet) Unit else it },
            animateTransition = !tablet,
            detail = { page ->
                SettingsPageContent(
                    subPage = page,
                    layout = layout,
                    onOpenDrawer = onOpenDrawer,
                    onBackToLibrary = onBackToLibrary,
                    onNavigate = navigate,
                    onBack = { current = SettingsSubPage.None },
                )
            },
        ) {
            if (!tablet) SettingsMainMenu(onBackToLibrary, onOpenDrawer, navigate, columns = menuColumns)
        }
    }
}

@Composable
internal fun SettingsPageContent(
    subPage: SettingsSubPage,
    onOpenDrawer: (() -> Unit)? = null,
    onNavigate: (SettingsSubPage) -> Unit = {},
    onBack: () -> Unit,
    layout: SettingsLayout = SettingsLayout.Phone,
    onBackToLibrary: (() -> Unit)? = null,
) {
    if (subPage == SettingsSubPage.None) {
        SettingsMainMenu(onBackToLibrary, onOpenDrawer, onNavigate)
        return
    }
    if (subPage != SettingsSubPage.Playback) {
        SettingsFormPage(subPage, onOpenDrawer, onNavigate, onBack, layout, onBackToLibrary) {}
        return
    }
    var managing by rememberSaveable { mutableStateOf(false) }
    DetailPageHost(
        target = Unit.takeIf { managing },
        detail = { EqProfilePage { managing = false } },
    ) {
        SettingsFormPage(subPage, onOpenDrawer, onNavigate, onBack, layout, onBackToLibrary) { managing = true }
    }
}

@Composable
private fun SettingsFormPage(
    subPage: SettingsSubPage,
    onOpenDrawer: (() -> Unit)?,
    onNavigate: (SettingsSubPage) -> Unit,
    onBack: () -> Unit,
    layout: SettingsLayout,
    onBackToLibrary: (() -> Unit)?,
    onProfiles: () -> Unit,
) {
    val tablet = layout.tabbed
    val split = layout.split
    val stacked = layout == SettingsLayout.StackedTabs
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val tabsHeight = 32.dp + 26.dp * scale
    val titleHeight = when {
        !tablet -> chromeTitleHeight()
        stacked -> 52.dp
        else -> maxOf(64.dp, tabsHeight)
    }
    PageBackHandler(enabled = !tablet, onBack = onBack)
    ChromeScaffold(
        expectedTopBarHeight = if (stacked) titleHeight + tabsHeight else titleHeight,
        hasSecondaryRow = stacked,
        topBar = {
            if (!tablet) {
                SubPageTopBar(subPage.title, titleHeight, onBack)
            } else {
                val tabs = @Composable {
                    TextTabs(
                        labels = labels,
                        selected = categories.indexOf(subPage),
                        onSelect = { onNavigate(categories[it]) },
                        modifier = Modifier.testTag("settings-tabs"),
                        itemPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp),
                    )
                }
                Column {
                    Row(Modifier.height(titleHeight), verticalAlignment = Alignment.CenterVertically) {
                        SettingsNavigationIcon(onBackToLibrary, onOpenDrawer)
                        Text(
                            "设置",
                            modifier = Modifier.padding(start = if (onBackToLibrary == null && onOpenDrawer == null) 20.dp else 6.dp, end = 12.dp),
                            color = SettingsTextMain, fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
                        )
                        if (!stacked) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                Box(Modifier.widthIn(max = 680.dp * scale)) { tabs() }
                            }
                        }
                    }
                    if (stacked) Box(Modifier.height(tabsHeight), contentAlignment = Alignment.Center) { tabs() }
                }
            }
        },
    ) {
        // 同级切换只淡入新表单，保持标题栏常驻，不同时挂载两套文件选择器。
        val animate = tablet && !MeloraAppearance.isEInk
        key(subPage) {
            val fade = if (animate) {
                val opacity = remember { Animatable(0.82f) }
                LaunchedEffect(Unit) { opacity.animateTo(1f, tween(150)) }
                Modifier.graphicsLayer { alpha = opacity.value }
            } else Modifier
            val compact = layout == SettingsLayout.PhoneLandscape && subPage != SettingsSubPage.About
            CompositionLocalProvider(LocalCompactSettingsForm provides compact) {
                Box(Modifier.fillMaxSize().then(fade)) {
                    when (subPage) {
                        SettingsSubPage.Basic -> BasicSettingsSubPage(split)
                        SettingsSubPage.CustomSource -> LxSourceScreen()
                        SettingsSubPage.Playback -> PlaybackSettingsSubPage(split, onProfiles)
                        SettingsSubPage.Download -> DownloadSettingsSubPage(split)
                        SettingsSubPage.DesktopLyrics -> DesktopLyricsSubPage(split)
                        SettingsSubPage.LocalMusic -> LocalMusicSettingsSubPage(split)
                        SettingsSubPage.Sync -> SyncSettingsSubPage(split)
                        SettingsSubPage.Others -> OtherSettingsSubPage(split)
                        SettingsSubPage.About -> AboutSubPage()
                        SettingsSubPage.None -> Unit
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsNavigationIcon(onBackToLibrary: (() -> Unit)?, onOpenDrawer: (() -> Unit)?) {
    if (onBackToLibrary != null) {
        IconButton(onClick = onBackToLibrary) {
            Icon(MeloraIcons.Back, contentDescription = "返回我的", tint = SettingsTextMain)
        }
    } else if (onOpenDrawer != null) {
        IconButton(onClick = onOpenDrawer) {
            Icon(MeloraIcons.Menu, contentDescription = "打开侧栏", tint = SettingsTextMain)
        }
    }
}
