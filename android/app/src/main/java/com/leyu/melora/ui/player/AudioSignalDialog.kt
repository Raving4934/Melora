package com.leyu.melora.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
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
import com.leyu.melora.ui.common.MeloraAlertDialog
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import kotlinx.coroutines.flow.StateFlow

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
    val unknown = stringResource(R.string.audio_signal_unknown)
    val mode = signal?.mode?.let { stringResource(it.title) }
    WithMeloraSheetTheme(darkTheme = colors.isDark) {
        MeloraAlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    stringResource(R.string.audio_signal_title),
                    modifier = Modifier.semantics { heading() },
                    color = colors.sheetText,
                )
            },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        signal?.status?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.audio_signal_pending),
                        color = colors.sheetText,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    AudioSignalValue(R.string.audio_signal_mode, mode ?: unknown)
                    AudioSignalValue(
                        R.string.audio_signal_source,
                        specification?.playerSpecificationLabel().orEmpty().ifBlank { unknown },
                    )
                    AudioSignalValue(R.string.audio_signal_decoder, signal?.decoded.orEmpty().ifBlank { unknown })
                    AudioSignalValue(R.string.audio_signal_processing, signal?.processing.orEmpty().ifBlank { unknown })
                    AudioSignalValue(R.string.audio_signal_output, signal?.output.orEmpty().ifBlank { unknown })
                    AudioSignalValue(R.string.audio_signal_device, signal?.device.orEmpty().ifBlank { unknown })
                    signal?.detail?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = colors.sheetTextMuted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        stringResource(R.string.audio_signal_output_note),
                        color = colors.sheetTextMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.audio_signal_close), color = colors.sheetText)
                }
            },
            dismissButton = {},
            containerColor = colors.sheetBackground,
        )
    }
}

@Composable
private fun AudioSignalValue(label: Int, value: String) {
    val colors = LocalPlayerColors.current
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(label), color = colors.sheetTextMuted, style = MaterialTheme.typography.labelMedium)
        Text(
            value,
            color = colors.sheetText,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
                lineBreak = LineBreak.Paragraph,
            ),
        )
    }
}
