package com.leyu.melora.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.leyu.melora.R
import com.leyu.melora.ui.theme.SheetFrost
import com.leyu.melora.ui.theme.currentMeloraSheetPalette

private val ArtworkSize = 48.dp
private val TextGap = 14.dp
private val RowInset = 12.dp

/** 标题与操作共用列宽。整张菜单一起滚动，短窗口下仍能触及最后一项。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaActionSheet(
    title: String,
    subtitle: String,
    cover: String?,
    fallback: ImageVector,
    onDismiss: () -> Unit,
    playing: Boolean = false,
    failed: Boolean = false,
    share: SongShare? = null,
    actions: @Composable (closeSheet: (() -> Unit) -> Unit) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        frost = SheetFrost.Standard,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 8.dp, bottom = 22.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = RowInset, end = RowInset, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TextGap),
            ) {
                if (cover != null && isLoadableArtworkUri(cover)) {
                    SongArtwork(cover, Modifier.size(ArtworkSize), cornerRadius = 12)
                } else {
                    Box(Modifier.size(ArtworkSize), contentAlignment = Alignment.Center) {
                        Icon(fallback, null, Modifier.size(26.dp), tint = palette.textSub)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(Modifier.semantics { heading() }, verticalAlignment = Alignment.CenterVertically) {
                        SongPlaybackPrefix(playing)
                        Text(
                            title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = palette.textMain,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (subtitle.isNotBlank()) Text(
                        subtitle, fontSize = 12.sp, color = if (failed) palette.accent else palette.textSub,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (share != null) {
                    Box(
                        Modifier.size(48.dp).pageLink {
                            closeSheet {
                                onDismiss()
                                share.open(context, owner)
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            DuotoneIcons.Share,
                            stringResource(if (share is SongShare.Audio) R.string.share_song_file else R.string.share_song_link),
                            Modifier.size(22.dp),
                            tint = if (palette.isEInk) palette.textMain else palette.textSub,
                        )
                    }
                }
            }
            SheetActionDivider()
            actions(closeSheet)
        }
    }
}

@Composable
internal fun SheetActionTitle(icon: ImageVector?, title: String, modifier: Modifier = Modifier) {
    val palette = currentMeloraSheetPalette()
    Row(
        modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(23.dp), tint = palette.textSub)
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textMain)
    }
}

@Composable
internal fun SheetActionDivider() {
    val palette = currentMeloraSheetPalette()
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = RowInset, vertical = 6.dp),
        color = if (palette.isEInk) palette.divider else palette.textMain.copy(alpha = 0.09f),
        thickness = if (palette.isEInk) 1.dp else 0.6.dp,
    )
}

@Composable
internal fun SheetAction(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    showArrow: Boolean = false,
    active: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val tint = when {
        destructive || active -> palette.accent
        palette.isEInk -> palette.textMain
        else -> palette.textMain.copy(alpha = if (palette.isDark) 0.82f else 0.70f)
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = if (subtitle == null) 54.dp else 68.dp)
                .padding(horizontal = RowInset, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(ArtworkSize), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(23.dp), tint = tint)
            }
            Spacer(Modifier.width(TextGap))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    label, modifier = Modifier.fillMaxWidth(), fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    color = if (destructive) MaterialTheme.colorScheme.error else palette.textMain,
                )
                // 只展示影响操作结果的说明，风险文案在大字号下允许自然换行。
                if (subtitle != null) {
                    Text(subtitle, Modifier.fillMaxWidth(), fontSize = 12.sp, lineHeight = 18.sp, color = palette.textSub)
                }
            }
            if (showArrow) {
                Icon(
                    MeloraIcons.ChevronRight, null, Modifier.size(17.dp),
                    tint = if (palette.isEInk) palette.textMain else palette.textSub.copy(alpha = 0.68f),
                )
            }
        }
    }
}
