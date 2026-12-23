package com.leyu.melora.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import com.leyu.melora.ui.common.rememberListEdgeEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MenuIcon
import com.leyu.melora.ui.common.MenuTone
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.BuildConfig
import com.leyu.melora.playback.QualityBadgeMode
import com.leyu.melora.playback.sdk.qualityBadgeForCapabilities
import com.leyu.melora.ui.common.BadgePill
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.meloraSwitchColors

internal val SettingsTextMain: Color get() = MeloraAppearance.textMain
internal val SettingsTextSub: Color get() = MeloraAppearance.textSub
internal val SettingsCardBg: Color get() = MeloraAppearance.card
internal val SettingsBrandBlue: Color get() = MeloraAppearance.brand
internal val SettingsDividerSoft: Color get() = MeloraAppearance.divider

internal val LocalCompactSettingsForm = compositionLocalOf { false }
internal val SettingsCompactRowHeight = 54.dp

internal inline fun Context.launchSystemFilePicker(onUnavailable: () -> Unit = {}, launch: () -> Unit) {
    try {
        launch()
    } catch (_: ActivityNotFoundException) {
        onUnavailable()
        Toast.makeText(this, "系统文件选择器不可用，请启用系统的文件应用后重试", Toast.LENGTH_LONG).show()
    }
}

private val AudioQualityOptions = mapOf(
    "128k" to "128k 标清",
    "320k" to "320k 高品",
    "flac" to "FLAC 无损",
    "flac24bit" to "Hi-Res 24bit",
    "master" to "母带优先",
)

@Composable
internal fun AudioQualitySetting(
    title: String,
    subtitle: String,
    value: String,
    onSelect: (String) -> Unit,
    edgePadding: PaddingValues,
) {
    SettingsChoiceMenu(
        title = title,
        subtitle = subtitle,
        value = value,
        options = AudioQualityOptions.keys.toList(),
        label = { AudioQualityOptions[it] ?: it },
        onSelect = onSelect,
        edgePadding = edgePadding,
        optionPreview = { quality ->
            remember(quality) { qualityBadgeForCapabilities(listOf(quality)) }?.let { badge ->
                BadgePill(badge, mode = QualityBadgeMode.Compact)
            }
        },
    )
}

/** 按手机阅读顺序声明，宽屏时整组移到指定列。标题和同组控件始终一起排。 */
internal class SettingsFormScope(private val compact: Boolean) {
    class Entry(val key: String?, val trailing: Boolean, val content: @Composable () -> Unit)
    internal val entries = mutableListOf<Entry>()
    private var trailing = false

    fun section(title: String, trailing: Boolean = false) {
        this.trailing = trailing
        item { SectionCaption(title) }
    }

    fun item(key: String? = null, content: @Composable () -> Unit) {
        entries += Entry(key, trailing, content)
    }

    fun groupedCards(vararg sections: @Composable () -> Unit) {
        if (compact) {
            item {
                SettingsCard(contentPadding = PaddingValues(0.dp)) {
                    sections.forEachIndexed { index, content ->
                        if (index > 0) SettingsDivider(Modifier.padding(horizontal = 16.dp))
                        content()
                    }
                }
            }
        } else {
            sections.forEach { content ->
                item { SettingsCard(contentPadding = PaddingValues(0.dp)) { content() } }
            }
        }
    }
}

@Composable
internal fun SettingsForm(split: Boolean, content: SettingsFormScope.() -> Unit) {
    val compact = LocalCompactSettingsForm.current
    val entries = SettingsFormScope(compact).apply(content).entries
    val spacing = Arrangement.spacedBy(if (compact) 6.dp else 14.dp)
    LazyColumn(
        overscrollEffect = rememberListEdgeEffect(),
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = spacing,
        contentPadding = chromeContentPadding(PaddingValues(
            top = if (compact) 4.dp else 8.dp,
            bottom = if (compact) 16.dp else 32.dp,
        )),
    ) {
        if (split) {
            // 一次纵向滚动，两列按各自内容自然排列，避免按行对齐造成大块空白。
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    for (trailing in listOf(false, true)) {
                        Column(Modifier.weight(1f), verticalArrangement = spacing) {
                            entries.forEach { if (it.trailing == trailing) it.content() }
                        }
                    }
                }
            }
        } else {
            entries.forEach { entry -> item(key = entry.key) { entry.content() } }
        }
    }
}

@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SettingsCardBg,
        shadowElevation = 0.dp,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
internal fun SettingsDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(color = SettingsDividerSoft, thickness = 0.6.dp, modifier = modifier)
}

@Composable
internal fun SectionCaption(text: String, modifier: Modifier = Modifier) {
    val compact = LocalCompactSettingsForm.current
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = SettingsTextSub,
        lineHeight = if (compact) 18.sp else TextUnit.Unspecified,
        modifier = modifier.padding(start = 6.dp, top = if (compact) 2.dp else 4.dp),
    )
}

private data class SettingsMenuEntry(
    val icon: ImageVector,
    val tone: MenuTone,
    val title: String,
    val description: String,
    val summary: String,
    val destination: SettingsSubPage,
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
    val entries = remember {
        listOf(
            SettingsMenuEntry(DuotoneIcons.Tune, MenuTone.Royal, "基本设置", "主题、音质徽标、播放界面与行为", "主题、外观与界面行为", SettingsSubPage.Basic),
            SettingsMenuEntry(DuotoneIcons.AudioSource, MenuTone.Mint, "自定义源", "管理音源脚本、离线源导入与导出", "音源管理、导入与导出", SettingsSubPage.CustomSource),
            SettingsMenuEntry(DuotoneIcons.Playback, MenuTone.Amber, "播放设置", "启动播放、播放进度、音质偏好", "启动播放、进度与音质", SettingsSubPage.Playback),
            SettingsMenuEntry(DuotoneIcons.Download, MenuTone.Teal, "下载设置", "下载路径、音质、命名与嵌入标签", "路径、音质与文件命名", SettingsSubPage.Download),
            SettingsMenuEntry(DuotoneIcons.Lyrics, MenuTone.Purple, "桌面歌词", "悬浮窗歌词、字体、透明度与排版", "悬浮窗、字体与排版", SettingsSubPage.DesktopLyrics),
            SettingsMenuEntry(DuotoneIcons.Local, MenuTone.Green, "本地歌曲", "媒体库扫描、自定义文件夹与排除规则", "扫描、目录与排除规则", SettingsSubPage.LocalMusic),
            SettingsMenuEntry(DuotoneIcons.Sync, MenuTone.Royal, "同步与备份", "本地与网络备份、恢复与多设备记录同步", "同步、备份与恢复", SettingsSubPage.Sync),
            SettingsMenuEntry(DuotoneIcons.MoreSettings, MenuTone.Sky, "其他设置", "墨水屏模式、自动更新与缓存管理", "墨水屏、更新与缓存", SettingsSubPage.Others),
            SettingsMenuEntry(DuotoneIcons.Info, MenuTone.Slate, "关于乐屿", "版本 v${BuildConfig.VERSION_NAME} · Media3 播放引擎", "版本 v${BuildConfig.VERSION_NAME} · 常见问题", SettingsSubPage.About),
        )
    }

    ChromeScaffold(expectedTopBarHeight = 64.dp, topBar = {
        TopAppBar(
            windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            navigationIcon = { SettingsNavigationIcon(onBackToLibrary, onOpenDrawer) },
            title = {
                Text(
                    text = "设置",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    color = SettingsTextMain,
                )
            },
        )
    }) {
        LazyColumn(
            overscrollEffect = rememberListEdgeEffect(),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = chromeContentPadding(PaddingValues(top = 0.dp, bottom = 24.dp)),
        ) {
            if (columns > 1) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubPageTopBar(title: String, onBack: () -> Unit) {
    TopAppBar(
        windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(MeloraIcons.Back, contentDescription = "返回", tint = SettingsTextMain)
            }
        },
        title = { Text(title, fontSize = 19.sp, fontWeight = FontWeight.Medium, color = SettingsTextMain) },
    )
}

@Composable
internal fun SettingsEntryItem(
    icon: ImageVector? = null,
    title: String,
    desc: String? = null,
    enabled: Boolean = true,
    status: String? = null,
    menuTone: MenuTone? = null,
    compactMenu: Boolean = false,
    onClick: () -> Unit,
) {
    val compact = menuTone != null
    val condensed = compactMenu || LocalCompactSettingsForm.current
    val chevronTint = when {
        MeloraAppearance.isDark || (compact && MeloraAppearance.isEInk) -> MeloraAppearance.textMuted
        compact -> SettingsTextSub.copy(alpha = 0.80f)
        else -> SettingsTextSub
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = when {
                compactMenu -> 60.dp
                condensed -> SettingsCompactRowHeight
                else -> 48.dp
            })
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = when {
                compactMenu -> 8.dp
                condensed -> 4.dp
                compact -> 12.dp
                else -> 14.dp
            }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            if (menuTone != null) MenuIcon(icon, menuTone) else SettingsRowIcon(icon, enabled = enabled)
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            val maxLines = if (compactMenu) 1 else Int.MAX_VALUE
            Text(
                title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = SettingsTextMain,
                maxLines = maxLines, overflow = TextOverflow.Ellipsis,
                lineHeight = if (condensed) 20.sp else TextUnit.Unspecified,
            )
            if (!desc.isNullOrBlank()) {
                Text(
                    desc, fontSize = 12.sp, color = SettingsTextSub, modifier = Modifier.padding(top = 2.dp),
                    maxLines = maxLines, overflow = TextOverflow.Ellipsis,
                    lineHeight = if (condensed) 17.sp else TextUnit.Unspecified,
                )
            }
        }
        if (status != null) {
            Text(
                status,
                modifier = Modifier.padding(horizontal = 8.dp),
                fontSize = 12.sp,
                color = SettingsTextSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(MeloraIcons.ChevronRight, contentDescription = null, tint = chevronTint, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun SettingsRowIcon(icon: ImageVector, slot: Dp = 32.dp, enabled: Boolean = true) {
    Box(modifier = Modifier.size(slot), contentAlignment = Alignment.Center) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) lerp(SettingsTextSub, SettingsTextMain, 0.25f) else MeloraAppearance.textMuted,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
internal fun SettingsPreferenceLabel(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    subtitleSize: TextUnit = 11.sp,
) {
    val compact = LocalCompactSettingsForm.current
    Column(modifier) {
        Text(
            title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = SettingsTextMain,
            lineHeight = if (compact) 20.sp else TextUnit.Unspecified,
        )
        if (subtitle != null) {
            Text(
                subtitle, fontSize = subtitleSize, color = SettingsTextSub, modifier = Modifier.padding(top = 2.dp),
                lineHeight = if (compact) (subtitleSize.value + 5).sp else TextUnit.Unspecified,
            )
        }
    }
}

@Composable
internal fun SwitchItem(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    subtitleSize: TextUnit = 11.sp,
    labelEndPadding: Dp = 0.dp,
    onCheckedChange: (Boolean) -> Unit,
) {
    val compact = LocalCompactSettingsForm.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) SettingsCompactRowHeight else 0.dp)
            .padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SettingsPreferenceLabel(title, subtitle, Modifier.weight(1f).padding(end = labelEndPadding), subtitleSize)
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = title },
            colors = meloraSwitchColors(),
        )
    }
}

@Composable
internal fun SettingsChoiceRow(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        options.forEach { (value, label) ->
            val isSelected = selected == value
            Surface(
                selected = isSelected,
                onClick = { onSelect(value) },
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) colors.primary else MeloraAppearance.softFill,
                contentColor = if (isSelected) colors.onPrimary else SettingsTextMain,
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CacheClearRow(
    icon: ImageVector,
    label: String,
    sizeText: String,
    enabled: Boolean = true,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsRowIcon(icon, slot = 30.dp, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = SettingsTextMain,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = sizeText,
            fontSize = 12.sp,
            color = SettingsTextSub,
            modifier = Modifier.padding(end = 10.dp),
        )
        Surface(
            onClick = onClear,
            shape = RoundedCornerShape(8.dp),
            color = MeloraAppearance.softFill,
            enabled = enabled,
        ) {
            Text(
                text = "清除",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) SettingsBrandBlue else SettingsTextSub.copy(alpha = 0.4f),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingSliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChangeFinished: () -> Unit = {},
    onValueChange: (Float) -> Unit,
) {
    val sliderState = remember(steps, range) { SliderState(steps = steps, trackRange = range) }
    sliderState.value = value
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, fontSize = 13.sp, color = SettingsTextMain)
            Text(valueText, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = SettingsBrandBlue)
        }
        Slider(
            state = sliderState,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            thumb = {
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(SettingsBrandBlue),
                )
            },
            colors = SliderDefaults.colors(
                activeTrackColor = SettingsBrandBlue,
                inactiveTrackColor = MeloraAppearance.segmentTrack,
            ),
        )
    }
}
