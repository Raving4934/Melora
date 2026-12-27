package com.leyu.melora.ui.common

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.theme.MeloraAppearance

/** 推页时只淡化按住的内容，松手或开始滚动后不留水波纹。 */
@Composable
internal fun Modifier.pageLink(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier {
    if (MeloraAppearance.isEInk) {
        return clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
    }
    val interactions = remember { MutableInteractionSource() }
    return clickable(
        interactionSource = interactions, indication = null,
        enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick,
    ).contentPressFeedback(interactions)
}

/** 与无涟漪的点击或选择控件共用交互源，只改变内容透明度，保留键盘焦点。 */
@Composable
internal fun Modifier.contentPressFeedback(interactions: MutableInteractionSource): Modifier {
    val pressed by interactions.collectIsPressedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val focused by interactions.collectIsFocusedAsState()
    return then(if (focused) Modifier.border(1.dp, MeloraAppearance.brand, RoundedCornerShape(12.dp)) else Modifier)
        .graphicsLayer {
            alpha = when {
                pressed -> 0.78f
                hovered -> 0.90f
                else -> 1f
            }
        }
}
