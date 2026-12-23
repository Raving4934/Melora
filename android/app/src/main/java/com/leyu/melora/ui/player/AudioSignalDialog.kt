package com.leyu.melora.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.SheetActionDivider
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlinx.coroutines.flow.StateFlow

private val SignalIconSize = 32.dp
private val SignalIconShape = RoundedCornerShape(9.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioSignalDialog(
    trackUid: String?,
    specification: AudioSpecification?,
    onDismiss: () -> Unit,
    signals: StateFlow<OutputSignal?> = AudioOutputSignal.state,
    sourceName: String? = null,
) {
    val snapshot by signals.collectAsStateWithLifecycle()
    val signal = snapshot?.takeIf { trackUid != null && it.trackUid == trackUid }
    val colors = LocalPlayerColors.current
    val sheet = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    WithMeloraSheetTheme(darkTheme = colors.isDark) {
        val palette = currentMeloraSheetPalette()
        MeloraBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheet,
            containerColor = colors.sheetBackground,
            lightFrostTint = if (palette.isDark) Color.Unspecified else LightSheetFrost.tint,
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            ) {
                SheetActionTitle(null, stringResource(R.string.audio_signal_title))
                AudioSignalStatus(signal)
                AudioSignalChain(specification, signal, sourceName)
                signal?.notice?.takeIf(String::isNotBlank)?.let { notice ->
                    Text(
                        notice, Modifier.fillMaxWidth().background(palette.softFill, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        color = palette.textSub, style = MaterialTheme.typography.bodySmall,
                    )
                }
                SheetActionDivider()
                AudioSignalDetails(trackUid, signal)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSignalStatus(signal: OutputSignal?) {
    val palette = currentMeloraSheetPalette()
    val statusFill = if (palette.isEInk) palette.softFill else palette.textMain.copy(alpha = 0.06f)
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            signal?.status?.takeIf(String::isNotBlank) ?: stringResource(R.string.audio_signal_pending),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }.background(statusFill, SignalIconShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            color = palette.textMain, style = MaterialTheme.typography.labelMedium,
        )
        signal?.mode?.let { mode ->
            Text(
                stringResource(R.string.audio_signal_mode_value, stringResource(mode.title)),
                color = palette.textSub, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun AudioSignalChain(specification: AudioSpecification?, signal: OutputSignal?, sourceName: String?) {
    val palette = currentMeloraSheetPalette()
    val unknown = stringResource(R.string.audio_signal_unknown)
    val format = specification?.sourceFormatParts()?.joinToString(" · ")
    val origin = listOfNotNull(sourceName, specification?.bitrateLabel()).joinToString(" · ")
    val iconFill = if (palette.isEInk) palette.softFill else palette.textMain.copy(alpha = 0.055f)
    val connector = if (palette.isEInk) palette.divider else palette.textMain.copy(alpha = 0.13f)
    val nodes = listOf(
        Triple(DuotoneIcons.Vinyl, R.string.audio_signal_source, format),
        Triple(DuotoneIcons.Rock, R.string.audio_signal_processing, signal?.processing),
        Triple(DuotoneIcons.Concert, R.string.audio_signal_output, signal?.output),
        Triple(DuotoneIcons.Headphones, R.string.audio_signal_device, signal?.device),
    )
    nodes.forEachIndexed { index, (icon, label, value) ->
        Row(
            Modifier.fillMaxWidth().drawBehind {
                if (index == nodes.lastIndex) return@drawBehind
                val center = SignalIconSize.toPx() / 2
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - center else center
                drawLine(
                    connector,
                    Offset(x, SignalIconSize.toPx() + 2.dp.toPx()), Offset(x, size.height - 2.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )
            }.padding(bottom = if (index == nodes.lastIndex) 8.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(SignalIconSize).background(iconFill, SignalIconShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, Modifier.size(19.dp), tint = palette.titleAction)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(label), color = palette.textSub, style = MaterialTheme.typography.labelMedium)
                Text(
                    value?.takeIf(String::isNotBlank) ?: unknown,
                    color = palette.textMain,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.Medium,
                        lineHeight = 22.sp,
                        fontFeatureSettings = "tnum",
                        lineBreak = LineBreak.Paragraph,
                    ),
                )
                if (index == 0 && origin.isNotBlank()) {
                    Text(origin, color = palette.textSub, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun AudioSignalDetails(trackUid: String?, signal: OutputSignal?) {
    val palette = currentMeloraSheetPalette()
    var open by rememberSaveable(trackUid) { mutableStateOf(false) }
    val state = stringResource(if (open) R.string.audio_signal_details_expanded else R.string.audio_signal_details_collapsed)
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }
            .heightIn(min = 48.dp).semantics { stateDescription = state },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.audio_signal_details), Modifier.weight(1f),
            color = palette.textMain, style = MaterialTheme.typography.titleSmall,
        )
        Icon(MeloraIcons.ChevronDown, null, Modifier.size(18.dp).rotate(if (open) 180f else 0f), tint = palette.textSub)
    }
    if (open) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.audio_signal_decoder), color = palette.textSub, style = MaterialTheme.typography.labelMedium)
            Text(
                signal?.decoded?.takeIf(String::isNotBlank) ?: stringResource(R.string.audio_signal_unknown),
                color = palette.textMain, style = MaterialTheme.typography.bodyMedium,
            )
            listOfNotNull(
                signal?.detail?.takeIf(String::isNotBlank),
                stringResource(R.string.audio_signal_output_note),
            ).forEach { Text(it, color = palette.textSub, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
