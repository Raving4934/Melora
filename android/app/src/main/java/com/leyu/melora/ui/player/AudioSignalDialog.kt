package com.leyu.melora.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.SheetActionDivider
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioSignalDialog(
    trackUid: String?,
    specification: AudioSpecification?,
    onDismiss: () -> Unit,
    signals: StateFlow<OutputSignal?> = AudioOutputSignal.state,
) {
    val snapshot by signals.collectAsStateWithLifecycle()
    val signal = snapshot?.takeIf { trackUid != null && it.trackUid == trackUid }
    val colors = LocalPlayerColors.current
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    val mode = signal?.mode?.let { stringResource(it.title) }

    WithMeloraSheetTheme(darkTheme = colors.isDark) {
        val palette = currentMeloraSheetPalette()
        MeloraBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = colors.sheetBackground,
            lightFrostTint = if (palette.isDark) Color.Unspecified else LightSheetFrost.tint,
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 8.dp, end = 8.dp, bottom = 16.dp),
            ) {
                SheetActionTitle(
                    DuotoneIcons.AudioSource,
                    stringResource(R.string.audio_signal_title),
                    Modifier.padding(horizontal = 12.dp),
                )
                Text(
                    signal?.status?.takeIf { it.isNotBlank() } ?: stringResource(R.string.audio_signal_pending),
                    Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = palette.textMain,
                    style = MaterialTheme.typography.titleSmall,
                )
                AudioSignalValue(R.string.audio_signal_source, specification?.playerSpecificationLabel())
                AudioSignalValue(R.string.audio_signal_decoder, signal?.decoded)
                SheetActionDivider()
                AudioSignalValue(R.string.audio_signal_processing, signal?.processing)
                AudioSignalValue(R.string.audio_signal_output, signal?.output)
                AudioSignalValue(R.string.audio_signal_mode, mode)
                AudioSignalValue(R.string.audio_signal_device, signal?.device)
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
                    val notes = listOfNotNull(
                        signal?.detail?.takeIf { it.isNotBlank() },
                        stringResource(R.string.audio_signal_output_note),
                    )
                    notes.forEach {
                        Text(it, Modifier.padding(bottom = 6.dp), color = palette.textSub,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { closeSheet(onDismiss) }, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.audio_signal_close), color = palette.textMain)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSignalValue(label: Int, value: String?) {
    val palette = currentMeloraSheetPalette()
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(label),
            Modifier.padding(end = 12.dp),
            color = palette.textSub,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            value?.takeIf { it.isNotBlank() } ?: stringResource(R.string.audio_signal_unknown),
            color = palette.textMain,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
                lineBreak = LineBreak.Paragraph,
            ),
        )
    }
}
