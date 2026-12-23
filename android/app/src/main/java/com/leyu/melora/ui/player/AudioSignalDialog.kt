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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlinx.coroutines.flow.StateFlow

private val SignalIconSize = 36.dp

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
    val close = rememberSheetDismiss(sheet)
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SheetActionTitle(null, stringResource(R.string.audio_signal_title), Modifier.weight(1f))
                    IconButton(onClick = { close(onDismiss) }) {
                        Icon(
                            MeloraIcons.Close, stringResource(R.string.audio_signal_close),
                            Modifier.size(32.dp).background(palette.softFill, CircleShape).padding(7.dp),
                            tint = palette.textSub,
                        )
                    }
                }
                AudioSignalStatus(signal)
                AudioSignalChain(specification, signal, sourceName)
                signal?.notice?.takeIf(String::isNotBlank)?.let { notice ->
                    Text(
                        notice, Modifier.fillMaxWidth().background(palette.softFill, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        color = palette.textSub, style = MaterialTheme.typography.bodySmall,
                    )
                }
                AudioSignalDetails(trackUid, signal)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSignalStatus(signal: OutputSignal?) {
    val palette = currentMeloraSheetPalette()
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            signal?.status?.takeIf(String::isNotBlank) ?: stringResource(R.string.audio_signal_pending),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }.background(palette.tintBlue, CircleShape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            color = palette.textMain, style = MaterialTheme.typography.labelMedium,
        )
        signal?.mode?.let { mode ->
            val label = stringResource(mode.title)
            val modeLabel = stringResource(R.string.audio_signal_mode)
            Row(
                Modifier.padding(start = 8.dp).clearAndSetSemantics { contentDescription = "$modeLabel · $label" },
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, color = palette.textSub, style = MaterialTheme.typography.labelMedium)
                Icon(DuotoneIcons.Tune, null, Modifier.size(16.dp), tint = palette.textSub)
            }
        }
    }
}

@Composable
private fun AudioSignalChain(specification: AudioSpecification?, signal: OutputSignal?, sourceName: String?) {
    val palette = currentMeloraSheetPalette()
    val unknown = stringResource(R.string.audio_signal_unknown)
    val format = specification?.run { listOfNotNull(codecLabel, bitDepth.takeIf { it > 0 }?.let { "$it bit" }, sampleRateLabel).joinToString(" · ") }
    val origin = listOfNotNull(sourceName, specification?.bitrateLabel()).joinToString(" · ")
    val nodes = listOf(
        Triple(DuotoneIcons.Vinyl, R.string.audio_signal_source, format),
        Triple(DuotoneIcons.Rock, R.string.audio_signal_processing, signal?.processing),
        Triple(MeloraIcons.PlaybackDevice, R.string.audio_signal_output, signal?.output),
        Triple(DuotoneIcons.Headphones, R.string.audio_signal_device, signal?.device),
    )
    nodes.forEachIndexed { index, (icon, label, value) ->
        Row(
            Modifier.fillMaxWidth().drawBehind {
                if (index == nodes.lastIndex) return@drawBehind
                val center = SignalIconSize.toPx() / 2
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - center else center
                drawLine(
                    palette.textSub.copy(alpha = if (palette.isEInk) 0.50f else 0.25f),
                    Offset(x, SignalIconSize.toPx()), Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
            }.padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(SignalIconSize).background(palette.tintBlue, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = palette.brand)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(label), color = palette.textSub, style = MaterialTheme.typography.labelMedium)
                Text(
                    value?.takeIf(String::isNotBlank) ?: unknown,
                    color = palette.textMain,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.Medium,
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
