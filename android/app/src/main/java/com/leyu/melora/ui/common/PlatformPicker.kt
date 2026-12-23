package com.leyu.melora.ui.common

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraThemePalette

// 两页按相同的最宽组合预留：导航和边距、标题、五个四字别名、排序与分类。
// 切换平台或选到长分类时不重新决定展开状态。
private val CatalogTitleWidth = 82.dp
private val PlatformTabWidth = 70.dp

internal fun catalogPlatformsFit(width: Dp, fontScale: Float): Boolean {
    val labels = CatalogTitleWidth + PlatformTabWidth * PlatformSource.boardOrder.size + 112.dp
    return width >= 208.dp + labels * fontScale.coerceAtLeast(1f)
}

// 色点用于识别平台，选中文字和下划线采用适合当前底色的同色系。
internal fun PlatformSource.tabAccent(palette: MeloraThemePalette): Color {
    if (palette.isEInk) return palette.brand
    return when (this) {
        PlatformSource.Kuwo -> if (palette.isDark) Color(0xFFFFC040) else Color(0xFF956100)
        PlatformSource.Kugou -> if (palette.isDark) Color(0xFF53B7FF) else Color(0xFF006FB7)
        PlatformSource.Tencent -> if (palette.isDark) Color(0xFF46D589) else Color(0xFF007A42)
        PlatformSource.Netease -> if (palette.isDark) Color(0xFFFF7876) else Color(0xFFC82F37)
        PlatformSource.Migu -> if (palette.isDark) Color(0xFFD492F2) else dotColor
        PlatformSource.All -> palette.brand
    }
}

@Composable
internal fun PlatformUnderlineRow(
    leaderboard: Boolean,
    inline: Boolean,
    onDismiss: () -> Unit,
) {
    val selectedId by (if (leaderboard) MeloraSettings.leaderboardPlatform else MeloraSettings.playlistPlatform)
        .collectAsStateWithLifecycle()
    val palette = MeloraAppearance.palette(MeloraAppearance.isDark)
    val boardOrder = inline || leaderboard
    val platforms = if (boardOrder) PlatformSource.boardOrder else PlatformSource.musicPlatforms
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val row = if (inline) {
        Modifier.padding(end = 10.dp).width(PlatformTabWidth * platforms.size * scale + 8.dp)
    } else Modifier.fillMaxWidth()
    Row(
        modifier = row.testTag("catalog-platforms")
            .selectableGroup()
            .height(48.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        platforms.forEach { choice ->
            val label = sourceAliasDisplay(choice.id, if (boardOrder) choice.boardLabel else choice.label)
            val selected = choice.id == selectedId
            val color = if (selected) choice.tabAccent(palette) else palette.textSub
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .selectable(
                        selected = selected,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.RadioButton,
                        onClick = {
                            if (!selected) {
                                if (leaderboard) MeloraSettings.updateLeaderboardPlatform(choice.id) else {
                                    MeloraSettings.updatePlaylistPlatform(choice.id)
                                    MeloraSettings.updatePlaylistTag("", "全部歌单")
                                }
                            }
                            if (!inline) onDismiss()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                UnderlinedTabLabel(
                    indicatorColor = if (selected) color else Color.Transparent,
                    indicatorWidth = if (inline) 18.dp else 14.dp,
                    indicatorHeight = if (inline) 3.dp else 2.dp,
                ) {
                    Text(
                        text = label,
                        fontSize = if (inline) 14.sp else 12.sp,
                        lineHeight = if (inline) 20.sp else 18.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
