package com.leyu.melora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.MeloraAppearance

/** 侧栏、设置与我的列表共用分类入口，操作按钮沿用单色。 */
internal enum class MenuTone(val light: Color, val dark: Color, val navigationLight: Color = light) {
    Blue(Color(0xFF1E88E5), Color(0xFF79BAFF)),
    Coral(Color(0xFFE53935), Color(0xFFFF9090)),
    Amber(Color(0xFFC46A00), Color(0xFFFFB454), navigationLight = Color(0xFFFB8C00)),
    Teal(Color(0xFF00897B), Color(0xFF59D5C7)),
    Violet(Color(0xFF8E24AA), Color(0xFFDB96F4)),
    Green(Color(0xFF149447), Color(0xFF70D995), navigationLight = Color(0xFF16A34A)),
    Indigo(Color(0xFF3949AB), Color(0xFFA5B2FF)),
    Slate(Color(0xFF546E7A), Color(0xFFACBDCC)),
    Royal(Color(0xFF2563EB), Color(0xFF8FABFF)),
    Mint(Color(0xFF05865E), Color(0xFF58D5A5)),
    Purple(Color(0xFF7C3AED), Color(0xFFBEA1FF)),
    Sky(Color(0xFF027EBE), Color(0xFF74CEFA)),
}

@Composable
internal fun MenuIcon(
    icon: ImageVector,
    tone: MenuTone,
    emphasis: Float = 0f,
    navigation: Boolean = false,
    diameter: Dp = if (navigation) 34.dp else 32.dp,
) {
    val ink = MeloraAppearance.isEInk
    val dark = MeloraAppearance.isDark
    val tint = when {
        ink -> MeloraAppearance.textSub
        dark -> tone.dark
        navigation -> tone.navigationLight
        else -> tone.light
    }
    // 浅色侧栏沿用正式版的图标尺寸与底托，选中反馈由所在的行提供。
    val iconEmphasis = if (navigation && !dark && !ink) 0f else emphasis
    val fill = if (ink) Color.Transparent else tint.copy(alpha = (if (dark) 0.16f else 0.12f) + 0.02f * iconEmphasis)
    val iconSize = when {
        diameter >= 38.dp -> 23.dp
        ink -> 22.dp
        navigation -> 18.dp
        else -> 20.dp
    }
    Box(Modifier.size(diameter).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        Icon(
            icon, contentDescription = null, tint = tint,
            modifier = Modifier.size(iconSize).graphicsLayer {
                scaleX = 1f + 0.1f * iconEmphasis
                scaleY = scaleX
            },
        )
    }
}
