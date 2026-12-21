package com.leyu.melora.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.theme.DarkGlass
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance

@Composable
internal fun SettingsSheetCheckCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val dark = MeloraAppearance.isDark
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = when {
            eInk -> MeloraAppearance.card
            dark -> DarkGlass.card
            else -> LightSheetFrost.card
        },
        border = when {
            eInk -> MeloraAppearance.cardBorder
            dark -> BorderStroke(0.5.dp, DarkGlass.border)
            else -> LightSheetFrost.cardBorder
        },
        shadowElevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun SettingsSheetCheckRow(
    label: String,
    icon: ImageVector,
    checked: Boolean,
    dividerBefore: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val eInk = MeloraAppearance.isEInk
    val keyboardInput = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    var focused by remember { mutableStateOf(false) }
    val focusOutline = if (enabled && focused && keyboardInput) {
        Modifier.border(1.dp, SettingsBrandBlue.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
    } else Modifier

    if (dividerBefore) {
        val divider = SettingsDividerSoft
        HorizontalDivider(
            modifier = Modifier.padding(start = 56.dp, end = 14.dp),
            thickness = 0.6.dp,
            color = if (eInk) divider else divider.copy(alpha = divider.alpha * 0.65f),
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(focusOutline)
            .onFocusChanged { focused = it.isFocused }
            .toggleable(
                value = checked,
                interactionSource = remember { MutableInteractionSource() },
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .heightIn(min = 50.dp)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsRowIcon(icon, slot = 30.dp, enabled = enabled)
        val textColor = if (enabled) SettingsTextMain else SettingsTextSub
        Text(
            label,
            modifier = Modifier.weight(1f),
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
        )
        val mark = Modifier.size(22.dp)
        if (checked) {
            Icon(
                MeloraIcons.Check,
                contentDescription = null,
                tint = if (enabled) SettingsBrandBlue else SettingsTextSub,
                modifier = mark,
            )
        } else {
            Spacer(mark)
        }
    }
}
