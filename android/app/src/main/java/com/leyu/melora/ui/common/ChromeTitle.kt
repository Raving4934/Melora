package com.leyu.melora.ui.common

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.currentWindowLayout

@Composable
internal fun isPhonePortrait(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return size.height > size.width && currentWindowLayout() == WindowLayout.Compact
}

@Composable
internal fun chromeActionTint(): Color =
    if (isPhonePortrait()) MeloraAppearance.titleAction else TextMain

/** 手机竖屏按导航层级排版，横屏与平板保留各自的标题规格。 */
@Composable
internal fun ChromeTitle(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    color: Color = TextMain,
    fontSize: TextUnit = if (primary) 19.sp else 17.sp,
    fontWeight: FontWeight = FontWeight.Medium,
) {
    val portrait = isPhonePortrait()
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        color = color,
        fontSize = when {
            !portrait -> fontSize
            primary -> 19.sp
            else -> 18.sp
        },
        fontWeight = if (portrait) FontWeight.Medium else fontWeight,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 自绘栏和系统标题栏对齐，按钮两侧各留 4dp，不缩减触控区域。 */
@Composable
internal fun ChromeBackButton(onBack: () -> Unit, description: String = "返回") {
    IconButton(
        onClick = onBack,
        modifier = if (isPhonePortrait()) Modifier.padding(end = 4.dp) else Modifier,
    ) {
        Icon(MeloraIcons.Back, contentDescription = description, tint = TextMain)
    }
}
