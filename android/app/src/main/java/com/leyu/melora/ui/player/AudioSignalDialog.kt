package com.leyu.melora.ui.player

import android.Manifest
import android.media.AudioDeviceInfo
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import java.util.Locale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.BluetoothPlaybackCodecs
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.PlaybackSignalKey
import com.leyu.melora.playback.UsbDirectOutput
import com.leyu.melora.playback.isBluetoothAudioOutputDevice
import com.leyu.melora.playback.usb.DsdOutputMode
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import com.leyu.melora.playback.usb.UsbExclusiveAudio.Phase
import com.leyu.melora.playback.usb.dsdRateLabel
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraConfirmSheet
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
    key: PlaybackSignalKey?,
    specification: AudioSpecification?,
    onDismiss: () -> Unit,
    signals: StateFlow<OutputSignal?> = AudioOutputSignal.state,
    sourceName: String? = null,
    codecs: StateFlow<Map<String, String>> = BluetoothPlaybackCodecs.state,
    usbExclusive: StateFlow<UsbExclusiveAudio.Snapshot> = UsbExclusiveAudio.state,
) {
    val snapshot by signals.collectAsStateWithLifecycle()
    val codecByDevice by codecs.collectAsStateWithLifecycle()
    val usbSnapshot by usbExclusive.collectAsStateWithLifecycle()
    val signal = snapshot?.takeIf { it.matches(key, usbSnapshot) }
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
                AudioSignalChain(
                    specification, signal, sourceName,
                    signal?.bluetoothDeviceKey?.let(codecByDevice::get),
                )
                if (usbSnapshot.connectedDevice != null || usbSnapshot.phase != Phase.SYSTEM) {
                    UsbExclusiveControls(signal, usbSnapshot)
                }
                signal?.notice?.takeIf(String::isNotBlank)?.let { notice ->
                    Text(
                        notice, Modifier.fillMaxWidth().background(palette.softFill, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        color = palette.textSub, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioSignalStatus(signal: OutputSignal?) {
    val palette = currentMeloraSheetPalette()
    val statusFill = if (palette.isEInk) palette.softFill else palette.textMain.copy(alpha = 0.06f)
    Text(
        signal?.status?.takeIf(String::isNotBlank) ?: stringResource(R.string.audio_signal_pending),
        Modifier.padding(top = 2.dp, bottom = 18.dp).semantics { liveRegion = LiveRegionMode.Polite }
            .background(statusFill, SignalIconShape).padding(horizontal = 10.dp, vertical = 5.dp),
        color = palette.textMain, style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
private fun AudioSignalChain(
    specification: AudioSpecification?,
    signal: OutputSignal?,
    sourceName: String?,
    bluetoothCodec: String?,
) {
    val palette = currentMeloraSheetPalette()
    val unknown = stringResource(R.string.audio_signal_unknown)
    val format = specification?.sourceFormatParts()?.joinToString(" · ")
    val origin = listOfNotNull(sourceName, specification?.bitrateLabel()).joinToString(" · ")
    val iconFill = if (palette.isEInk) palette.softFill else palette.textMain.copy(alpha = 0.055f)
    val connector = if (palette.isEInk) palette.divider else palette.textMain.copy(alpha = 0.13f)
    val outputLabel = if (signal?.usbExclusive == true) R.string.audio_signal_output_usb else R.string.audio_signal_output
    val nodes = listOf(
        Triple(DuotoneIcons.Vinyl, R.string.audio_signal_source, format),
        Triple(DuotoneIcons.Rock, R.string.audio_signal_processing, signal?.processing),
        Triple(DuotoneIcons.Concert, outputLabel, signal?.output),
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
                if (label == R.string.audio_signal_device && signal?.deviceDetail?.isNotBlank() == true) {
                    Text(
                        signal.deviceDetail,
                        modifier = Modifier.fillMaxWidth(),
                        color = palette.textSub,
                        softWrap = true,
                        maxLines = Int.MAX_VALUE,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum",
                            lineBreak = LineBreak.Paragraph,
                        ),
                    )
                }
                val route = signal?.routeType
                if (label == R.string.audio_signal_device && route != null && isBluetoothAudioOutputDevice(route)) {
                    BluetoothCodecLine(route, bluetoothCodec)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsbExclusiveControls(signal: OutputSignal?, usb: UsbExclusiveAudio.Snapshot) {
    val context = LocalContext.current
    val palette = currentMeloraSheetPalette()
    val textRes = when (usb.phase) {
        Phase.SYSTEM -> R.string.usb_exclusive_enable
        Phase.PERMISSION -> R.string.usb_exclusive_permission
        Phase.CLAIMING -> R.string.usb_exclusive_claiming
        Phase.EXCLUSIVE -> R.string.usb_exclusive_disable
        Phase.RELEASING -> R.string.usb_exclusive_releasing
    }
    if (signal?.usbExclusive == true) {
        SheetActionDivider()
        UsbVolume(usb)
        val session = usb.activeSession
        val bitRate = signal.dsdBitRate
        val key = signal.key
        if (session != null && bitRate > 0 && key != null) {
            val modes = remember(session, bitRate) { session.dsdCandidates(bitRate).map { it.mode } }
            if (modes.isNotEmpty()) {
                val confirmed by session.confirmedDsd.collectAsStateWithLifecycle()
                val selected = confirmed?.takeIf { it.bitRate == bitRate }?.mode ?: DsdOutputMode.PCM_FALLBACK
                var choosing by remember(session, bitRate, key) { mutableStateOf(false) }
                val label = dsdRateLabel(bitRate)
                UsbAction(stringResource(R.string.audio_dsd_output_choice, label, selected.layout)) { choosing = true }
                if (choosing) DsdOutputSheet(label, modes, selected, onDismiss = { choosing = false }) { mode ->
                    choosing = false
                    UsbExclusiveAudio.selectDsd(session, key, bitRate, mode)
                }
            }
        }
    }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (signal?.usbExclusive == true) {
            Text(
                stringResource(R.string.usb_exclusive_mixer_bypassed), Modifier.padding(end = 12.dp),
                color = palette.textSub, style = MaterialTheme.typography.bodySmall,
            )
        }
        UsbAction(stringResource(textRes), enabled = usb.canChange) {
            if (usb.enabled) UsbExclusiveAudio.disable() else UsbExclusiveAudio.requestEnable(context)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsbVolume(usb: UsbExclusiveAudio.Snapshot) {
    val palette = currentMeloraSheetPalette()
    val hardware = usb.volume.hardware
    val label = stringResource(
        if (hardware.supported) R.string.usb_exclusive_hardware_volume else R.string.usb_exclusive_software_volume,
    )
    val fraction = if (usb.userMuted) 0f else usb.userVolumeFraction.coerceIn(0f, 1f)
    val value = when {
        fraction == 0f || hardware.muted || usb.volume.gainQ15 == 0 -> stringResource(R.string.usb_exclusive_volume_muted)
        hardware.supported -> String.format(Locale.ROOT, "%.1f dB", hardware.currentDbQ8 / 256.0)
        else -> "${(fraction * 100).toInt()}%"
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = palette.textMain, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(
            value, Modifier.weight(1f), color = palette.textMain, textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        )
    }
    val slider = remember { SliderState(value = fraction) }
    SideEffect { slider.value = fraction }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val rail = palette.textMain.copy(alpha = if (palette.isEInk) 0.44f else 0.24f)
    Slider(
        state = slider,
        onValueChange = { UsbExclusiveAudio.setUserVolume(it) },
        interactionSource = interactions,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = label
            stateDescription = value
        },
        thumb = {
            // 保留滑杆的触控和读屏范围，圆点只占中间 14 dp。
            Box(Modifier.size(14.dp, 48.dp).drawBehind {
                if (focused) drawCircle(palette.brand, 10.dp.toPx(), style = Stroke(1.25.dp.toPx()))
                drawCircle(palette.brand)
            })
        },
        track = {
            Box(Modifier.fillMaxWidth().height(3.dp).background(rail, CircleShape)) {
                Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(palette.brand, CircleShape))
            }
        },
    )
}

@Composable
private fun UsbAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        enabled = enabled,
        onClick = onClick,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 4.dp),
        shape = SignalIconShape,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            label, Modifier.width(IntrinsicSize.Max),
            color = if (enabled) currentMeloraSheetPalette().titleAction else Color.Unspecified,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium, lineBreak = LineBreak.Paragraph),
        )
    }
}

@Composable
internal fun UsbDirectOutputSheet() {
    val request by UsbDirectOutput.request.collectAsStateWithLifecycle()
    val pending = request?.takeIf { it.granted == null } ?: return
    val output by AudioOutputSignal.state.collectAsStateWithLifecycle()
    if (pending.deviceId != output?.usbDeviceId) return

    // 即使重连后复用同一个端口号，也不能继承上次请求的退场动作。
    key(pending) {
        MeloraConfirmSheet(
            title = stringResource(R.string.usb_direct_title),
            message = stringResource(R.string.usb_direct_warning),
            cancelText = stringResource(R.string.usb_direct_skip),
            confirmText = stringResource(R.string.usb_direct_allow),
            destructive = false,
            onDismiss = { UsbDirectOutput.answer(pending, false) },
            onConfirm = { UsbDirectOutput.answer(pending, true) },
        )
    }
}

@Composable
internal fun DsdOutputSheet(
    label: String,
    modes: List<DsdOutputMode>,
    selected: DsdOutputMode,
    onDismiss: () -> Unit,
    onConfirm: (DsdOutputMode) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val (choice, choose) = remember(selected, modes, label) { mutableStateOf(selected) }
    MeloraConfirmSheet(
        title = stringResource(R.string.audio_dsd_output_title, label),
        message = stringResource(R.string.audio_dsd_output_warning),
        cancelText = stringResource(android.R.string.cancel),
        confirmText = stringResource(android.R.string.ok),
        destructive = false,
        confirmEnabled = choice != selected,
        onDismiss = onDismiss,
        onConfirm = { onConfirm(choice) },
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).selectableGroup()) {
            for (mode in listOf(DsdOutputMode.PCM_FALLBACK) + modes) {
                val checked = choice == mode
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(if (checked) palette.tintBlue else Color.Transparent)
                        .selectable(checked, role = Role.RadioButton) { choose(mode) }
                        .heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(mode.layout, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp,
                        fontWeight = FontWeight.Medium, color = if (checked) palette.brand else palette.textMain)
                    Box(Modifier.size(20.dp)) {
                        if (checked) Icon(MeloraIcons.Check, null, tint = palette.brand)
                    }
                }
            }
        }
    }
}

@Composable
private fun BluetoothCodecLine(type: Int, codec: String?) {
    val palette = currentMeloraSheetPalette()
    val a2dp = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    if (Build.VERSION.SDK_INT >= 33 && a2dp && codec == null) {
        val context = LocalContext.current
        val permission = Manifest.permission.BLUETOOTH_CONNECT
        var granted by remember(context) {
            mutableStateOf(ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED)
        }
        val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            granted = ok
            if (ok) AudioOutputSignal.requestRefresh()
        }
        if (!granted) {
            TextButton(onClick = { request.launch(permission) }) {
                Text(stringResource(R.string.audio_signal_codec_access), color = palette.titleAction)
            }
            return
        }
    }
    Text(
        codec?.takeIf { a2dp } ?: stringResource(R.string.audio_signal_codec_pending),
        color = palette.textSub, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
