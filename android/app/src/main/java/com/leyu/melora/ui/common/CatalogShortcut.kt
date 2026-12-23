package com.leyu.melora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.ui.theme.MeloraAppearance

@Composable
internal fun CatalogShortcut(
    title: String,
    icon: ImageVector,
    color: Color,
    split: Boolean,
    modifier: Modifier,
    shortTitle: String = title,
    showIconBackground: Boolean = true,
    onClick: () -> Unit,
) {
    val ink = MeloraAppearance.isEInk
    val tint = if (ink) MeloraAppearance.textMain else color
    val button = modifier
        .clip(RoundedCornerShape(14.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { if (!split && shortTitle != title) contentDescription = title }
    val glyph = @Composable {
        val backdrop = if (showIconBackground) {
            Modifier.size(if (split) 40.dp else 38.dp)
                .background(tint.copy(alpha = if (ink) 0f else if (MeloraAppearance.isDark) 0.18f else 0.10f), RoundedCornerShape(14.dp))
                .wrapContentSize()
        } else Modifier
        Icon(icon, contentDescription = null, tint = tint, modifier = backdrop.size(22.dp))
    }
    if (split) {
        Row(button.heightIn(min = 56.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            glyph()
            Text(title, Modifier.fillMaxWidth(), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MeloraAppearance.textMain)
        }
    } else {
        Column(button.heightIn(min = 48.dp).padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
            glyph()
            Text(
                shortTitle, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = MeloraAppearance.textMain,
            )
        }
    }
}
