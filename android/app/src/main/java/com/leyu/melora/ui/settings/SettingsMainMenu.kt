package com.leyu.melora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.BuildConfig
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.playback.lx.LxScriptStore
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.ChromeTitle
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MenuTone
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.isPhonePortrait
import com.leyu.melora.ui.common.rememberListEdgeEffect
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class SettingsMenuEntry(
    val destination: SettingsSubPage,
    val icon: ImageVector,
    val tone: MenuTone,
    val description: String,
    val summary: String,
    val title: String = destination.title,
) {
    Basic(SettingsSubPage.Basic, DuotoneIcons.Tune, MenuTone.Royal,
        "主题、音质徽标、播放界面与行为", "主题、外观与界面行为"),
    CustomSource(SettingsSubPage.CustomSource, DuotoneIcons.AudioSource, MenuTone.Mint,
        "管理音源脚本、离线源导入与导出", "音源管理、导入与导出", "自定义源"),
    Playback(SettingsSubPage.Playback, DuotoneIcons.Playback, MenuTone.Amber,
        "启动播放、播放进度、音质偏好", "启动播放、进度与音质"),
    Download(SettingsSubPage.Download, DuotoneIcons.Download, MenuTone.Teal,
        "下载路径、音质、命名与嵌入标签", "路径、音质与文件命名"),
    DesktopLyrics(SettingsSubPage.DesktopLyrics, DuotoneIcons.Lyrics, MenuTone.Purple,
        "悬浮窗歌词、字体、透明度与排版", "悬浮窗、字体与排版"),
    LocalMusic(SettingsSubPage.LocalMusic, DuotoneIcons.Local, MenuTone.Green,
        "媒体库扫描、自定义文件夹与排除规则", "扫描、目录与排除规则"),
    Sync(SettingsSubPage.Sync, DuotoneIcons.Sync, MenuTone.Royal,
        "本地与网络备份、恢复与多设备记录同步", "同步、备份与恢复"),
    Others(SettingsSubPage.Others, DuotoneIcons.MoreSettings, MenuTone.Sky,
        "墨水屏模式、自动更新与缓存管理", "墨水屏、更新与缓存"),
    About(SettingsSubPage.About, DuotoneIcons.Info, MenuTone.Slate,
        "版本 v${BuildConfig.VERSION_NAME} · Media3 播放引擎", "版本 v${BuildConfig.VERSION_NAME} · 常见问题"),
}

private val portraitGroups = listOf(
    "界面与歌词" to listOf(SettingsMenuEntry.Basic, SettingsMenuEntry.DesktopLyrics),
    "音乐管理" to listOf(SettingsMenuEntry.CustomSource, SettingsMenuEntry.LocalMusic, SettingsMenuEntry.Download),
    "应用与数据" to listOf(SettingsMenuEntry.Sync, SettingsMenuEntry.Others, SettingsMenuEntry.About),
)

internal fun landscapeSettingsMenuColumns(width: Dp, fontScale: Float): Int {
    val cellWidth = 100.dp + 140.dp * fontScale
    val available = width - 32.dp
    return when {
        available >= cellWidth * 3 -> 3
        available >= cellWidth * 2 -> 2
        else -> 1
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsMainMenu(
    onBackToLibrary: (() -> Unit)? = null,
    onOpenDrawer: (() -> Unit)?,
    onNavigate: (SettingsSubPage) -> Unit,
    columns: Int = 1,
) {
    val portrait = isPhonePortrait()
    val titleHeight = chromeTitleHeight()
    ChromeScaffold(expectedTopBarHeight = titleHeight, topBar = {
        TopAppBar(
            modifier = Modifier.height(titleHeight),
            windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            navigationIcon = { SettingsNavigationIcon(onBackToLibrary, onOpenDrawer) },
            title = {
                ChromeTitle("设置", primary = onBackToLibrary == null, color = SettingsTextMain, fontSize = 19.sp)
            },
        )
    }) {
        LazyColumn(
            overscrollEffect = rememberListEdgeEffect(),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = chromeContentPadding(PaddingValues(top = if (portrait) 24.dp else 0.dp, bottom = 24.dp)),
        ) {
            val entries = SettingsMenuEntry.entries
            if (portrait) {
                item { PlaybackSettingsCard { onNavigate(SettingsSubPage.Playback) } }
                portraitGroups.forEach { (label, group) ->
                    item { PortraitSettingsGroup(label, group, onNavigate) }
                }
            } else if (columns > 1) {
                item { SettingsMenuGroup(entries, onNavigate, columns) }
            } else {
                item { SettingsMenuGroup(entries.take(5), onNavigate) }
                item { SettingsMenuGroup(entries.drop(5), onNavigate) }
            }
        }
    }
}

@Composable
private fun SettingsMenuGroup(
    entries: List<SettingsMenuEntry>,
    onNavigate: (SettingsSubPage) -> Unit,
    columns: Int = 1,
) {
    val compact = columns > 1
    val rows = entries.chunked(columns)
    SettingsCard(contentPadding = PaddingValues(0.dp)) {
        rows.forEachIndexed { index, row ->
            Row {
                row.forEach { entry ->
                    Column(Modifier.weight(1f)) {
                        if (index > 0) SettingsDivider(Modifier.padding(start = 60.dp, end = if (compact) 16.dp else 0.dp))
                        SettingsEntryItem(
                            icon = entry.icon,
                            title = entry.title,
                            desc = if (compact) entry.summary else entry.description,
                            menuTone = entry.tone,
                            compactMenu = compact,
                            onClick = { onNavigate(entry.destination) },
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}


@Composable
private fun PortraitSettingsGroup(
    label: String,
    entries: List<SettingsMenuEntry>,
    onNavigate: (SettingsSubPage) -> Unit,
) {
    Column {
        Text(
            label,
            modifier = Modifier.padding(start = 10.dp, top = 2.dp, bottom = 8.dp).semantics { heading() },
            fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = SettingsTextSub,
        )
        SettingsCard(contentPadding = PaddingValues(vertical = 2.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // 图标、边距和箭头之外，给标题和状态各留一行文字的宽度。
                val stacked = maxWidth < 96.dp + 156.dp * LocalDensity.current.fontScale
                Column {
                    entries.forEachIndexed { index, entry ->
                        if (index > 0) SettingsDivider(Modifier.padding(start = 54.dp, end = 16.dp))
                        PortraitSettingsRow(entry, stacked) { onNavigate(entry.destination) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PortraitSettingsRow(entry: SettingsMenuEntry, stacked: Boolean, onClick: () -> Unit) {
    val tone = if (MeloraAppearance.isDark) entry.tone.dark else entry.tone.light
    val status = menuStatus(entry.destination)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 51.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Icon(
                entry.icon, null, Modifier.size(22.dp),
                tint = if (MeloraAppearance.isEInk) SettingsTextSub else lerp(tone, MeloraAppearance.titleAction, 0.15f),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = SettingsTextMain)
            if (stacked && status != null) Text(status, fontSize = 13.sp, color = SettingsTextSub)
        }
        if (!stacked && status != null) {
            Text(status, Modifier.padding(end = 6.dp), fontSize = 13.sp, color = SettingsTextSub)
        }
        Icon(MeloraIcons.ChevronRight, null, Modifier.size(16.dp), tint = MeloraAppearance.textMuted)
    }
}

@Composable
private fun menuStatus(page: SettingsSubPage): String? = when (page) {
    SettingsSubPage.Basic -> if (MeloraAppearance.isEInk) "墨水屏" else MeloraAppearance.mode.themeMode.settingsLabel
    SettingsSubPage.DesktopLyrics -> {
        val enabled by MeloraSettings.showDesktopLyrics.collectAsStateWithLifecycle()
        if (enabled) "已开启" else "已关闭"
    }
    SettingsSubPage.CustomSource -> {
        val context = LocalContext.current
        val active = LocalPageActive.current
        val count by produceState<Int?>(null, context, active) {
            if (active) {
                value = withContext(Dispatchers.IO) {
                    runCatchingCancellable { LxScriptStore(context).installedCount() }.getOrNull()
                }
            }
        }
        count?.let { "$it 个音源" } ?: "—"
    }
    SettingsSubPage.LocalMusic -> {
        val songs by LocalMediaStore.songs.collectAsStateWithLifecycle()
        "${songs.size} 首"
    }
    SettingsSubPage.About -> "v${BuildConfig.VERSION_NAME}"
    else -> null
}
