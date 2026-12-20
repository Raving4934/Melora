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
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.MeloraAppearance

/** 仅用于侧栏与设置首页的分类入口，操作按钮沿用单色。 */
internal enum class MenuTone(val light: Color, val dark: Color) {
    Blue(Color(0xFF4185D8), Color(0xFF83B6FA)),
    Coral(Color(0xFFDC6269), Color(0xFFFF949B)),
    Amber(Color(0xFFBF7721), Color(0xFFF5B867)),
    Teal(Color(0xFF28938E), Color(0xFF67D0C5)),
    Violet(Color(0xFF9264CC), Color(0xFFC19BFF)),
    Green(Color(0xFF379465), Color(0xFF79D19F)),
    Indigo(Color(0xFF6479CB), Color(0xFFA1B2FF)),
    Slate(Color(0xFF738396), Color(0xFFA7B7CD)),
}

@Composable
internal fun MenuIcon(icon: ImageVector, tone: MenuTone, emphasis: Float = 0f) {
    val ink = MeloraAppearance.isEInk
    val dark = MeloraAppearance.isDark
    val tint = when {
        ink -> MeloraAppearance.textSub
        dark -> tone.dark
        else -> tone.light
    }
    val fill = if (ink) Color.Transparent else tint.copy(alpha = (if (dark) 0.15f else 0.10f) + 0.02f * emphasis)
    // 固定底托和文字位置，切换选中项时只缩放线稿。
    Box(Modifier.size(32.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        Icon(
            icon, contentDescription = null, tint = tint,
            modifier = Modifier.size(if (ink) 22.dp else 20.dp).graphicsLayer {
                scaleX = 1f + 0.1f * emphasis
                scaleY = scaleX
            },
        )
    }
}
