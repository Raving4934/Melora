package com.leyu.melora.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.theme.MeloraAppearance

private data class VisualChoiceItem<T>(
    val value: T,
    val label: String,
    val icon: ImageVector,
)

@Composable
internal fun SettingsVisualChoice(
    label: String,
    subtitle: String,
    content: @Composable (Modifier) -> Unit,
) {
    if (LocalCompactSettingsForm.current) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = SettingsCompactRowHeight).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsPreferenceLabel(label, subtitle = null)
            content(Modifier.weight(1f))
        }
    } else {
        Column(Modifier.padding(16.dp)) {
            SettingsPreferenceLabel(label, subtitle, subtitleSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            content(Modifier)
        }
    }
}

@Composable
private fun <T> VisualChoiceCards(
    options: List<VisualChoiceItem<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val compact = LocalCompactSettingsForm.current
    val shape = if (compact) CircleShape else RoundedCornerShape(14.dp)
    val segmentHeight = with(LocalDensity.current) { maxOf(30.dp, 16.sp.toDp() + 4.dp) }
    Box(modifier.fillMaxWidth().selectableGroup(), contentAlignment = Alignment.Center) {
        if (compact) {
            Spacer(
                Modifier.fillMaxWidth().height(segmentHeight + 6.dp)
                    .background(MeloraAppearance.segmentTrack, CircleShape),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (compact) 3.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 10.dp),
        ) {
            options.forEach { item ->
                val isSelected = selected == item.value
                // 只对选中进度做动画，换主题时所有颜色与外层 SettingsCard 同帧切换。
                val selection by key(MeloraAppearance.mode) {
                    animateFloatAsState(
                        targetValue = if (isSelected) 1f else 0f,
                        animationSpec = if (MeloraAppearance.isEInk) snap() else tween(180),
                        label = "choiceSelection",
                    )
                }
                val accent = MeloraAppearance.brand
                val start = if (compact) Color.Transparent else MeloraAppearance.softFill
                val end = if (compact) MeloraAppearance.segmentThumb else MeloraAppearance.tintBlue
                val background = lerp(start, end, selection)
                val tint = lerp(MeloraAppearance.textSub, MeloraAppearance.textMain, selection)
                val textColor = lerp(MeloraAppearance.textMain, accent, selection)
                val border = if (isSelected) BorderStroke(1.5.dp, accent) else MeloraAppearance.chipBorder
                val caption: @Composable () -> Unit = {
                    Text(
                        text = item.label,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        lineHeight = if (compact) 16.sp else TextUnit.Unspecified,
                    )
                }
                val treatment = Modifier.clip(shape).background(background)
                    .then(if (!compact || isSelected && MeloraAppearance.isEInk) Modifier.border(border, shape) else Modifier)
                Box(
                    modifier = Modifier.weight(1f)
                        .then(if (compact) Modifier.heightIn(min = 48.dp) else treatment)
                        .selectable(
                            selected = isSelected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onSelect(item.value) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (compact) {
                        Row(
                            modifier = Modifier.fillMaxWidth().height(segmentHeight).then(treatment).padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                            caption()
                        }
                    } else {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
                                Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(25.dp))
                            }
                            Spacer(Modifier.height(6.dp))
                            caption()
                        }
                    }
                }
            }
        }
    }
}

internal val ThemeMode.settingsLabel: String
    get() = when (this) {
        ThemeMode.Auto -> "跟随系统"
        ThemeMode.Light -> "浅色模式"
        ThemeMode.Dark -> "深色模式"
    }

@Composable
internal fun ThemeModeVisualSelector(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = remember {
        listOf(
            VisualChoiceItem(ThemeMode.Auto, ThemeMode.Auto.settingsLabel, SettingsIcons.SystemTheme),
            VisualChoiceItem(ThemeMode.Light, ThemeMode.Light.settingsLabel, SettingsIcons.Sun),
            VisualChoiceItem(ThemeMode.Dark, ThemeMode.Dark.settingsLabel, SettingsIcons.Moon),
        )
    }
    VisualChoiceCards(
        options = items,
        selected = selected,
        onSelect = onSelect,
        modifier = modifier,
    )
}

@Composable
internal fun CoverStyleVisualSelector(
    selected: PlayerCoverStyle,
    onSelect: (PlayerCoverStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = remember {
        listOf(
            VisualChoiceItem(PlayerCoverStyle.Default, "默认方形", SettingsIcons.SquareCover),
            VisualChoiceItem(PlayerCoverStyle.Circle, "圆形裁切", SettingsIcons.CircleCover),
            VisualChoiceItem(PlayerCoverStyle.Vinyl, "黑胶唱片", DuotoneIcons.Vinyl),
        )
    }
    VisualChoiceCards(
        options = items,
        selected = selected,
        onSelect = onSelect,
        modifier = modifier,
    )
}
