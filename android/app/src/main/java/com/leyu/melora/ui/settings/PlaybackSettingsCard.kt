package com.leyu.melora.ui.settings

import android.media.AudioDeviceInfo
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.OutputSignal
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.isBluetoothAudioOutputDevice
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class PlaybackArtwork { Wave, BluetoothHeadset, BluetoothSpeaker, UsbAudio, WiredHeadphones, Bluetooth }

internal fun playbackArtwork(player: PlayerUiState, signal: OutputSignal?): PlaybackArtwork {
    // EQ 绑定会保留上一个设备，插画只跟随当前曲目正在使用的单一路由。
    if (!player.positionAdvancing || signal?.routed != true ||
        player.current == null || player.signalKey == null || signal.key != player.signalKey
    ) return PlaybackArtwork.Wave
    return when (val type = signal.routeType) {
        null -> PlaybackArtwork.Wave
        AudioDeviceInfo.TYPE_BLE_HEADSET -> PlaybackArtwork.BluetoothHeadset
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> PlaybackArtwork.BluetoothSpeaker
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> PlaybackArtwork.UsbAudio
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET -> PlaybackArtwork.WiredHeadphones
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> PlaybackArtwork.Bluetooth
        else -> if (isBluetoothAudioOutputDevice(type)) PlaybackArtwork.Bluetooth else PlaybackArtwork.Wave
    }
}

@Composable
private fun currentPlaybackArtwork(): PlaybackArtwork {
    if (MeloraAppearance.isEInk) return PlaybackArtwork.Wave
    val player = PlaybackController.state
    val signal = AudioOutputSignal.state
    val artwork = remember { combine(player, signal, ::playbackArtwork).distinctUntilChanged() }
    val initial = remember { playbackArtwork(player.value, signal.value) }
    return artwork.collectAsStateWithLifecycle(initialValue = initial).value
}

@Composable
internal fun PlaybackSettingsCard(
    artwork: PlaybackArtwork = currentPlaybackArtwork(),
    onClick: () -> Unit,
) {
    val dark = MeloraAppearance.isDark
    val eInk = MeloraAppearance.isEInk
    // 文字区沿用分组卡片底色，仅在右侧声波下方叠加淡色。
    val background = if (eInk) Modifier else Modifier.background(
        Brush.horizontalGradient(
            .55f to Color.Transparent,
            1f to if (dark) Color(0xFF939DFF).copy(alpha = .06f) else Color(0xFF467AE7).copy(alpha = .05f),
        ),
    )
    SettingsCard(contentPadding = PaddingValues(0.dp)) {
        Row(
            Modifier.fillMaxWidth().then(background).pageLink(onClick = onClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(SettingsSubPage.Playback.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = SettingsTextMain)
                    Spacer(Modifier.width(5.dp))
                    Icon(MeloraIcons.ChevronRight, null, Modifier.size(17.dp), tint = MeloraAppearance.titleAction)
                }
                Text("音质偏好与播放行为", fontSize = 13.sp, color = SettingsTextSub)
            }
            // 文字先测量，声波只用剩余宽度，墨水屏保留相同高度。
            val wave = Modifier.weight(1f).height(104.dp)
            if (eInk) {
                Spacer(wave)
            } else {
                Crossfade(
                    targetState = artwork,
                    modifier = wave,
                    animationSpec = tween(260),
                    label = "PlaybackArtwork",
                ) { device ->
                    val art = Modifier.fillMaxSize()
                    Spacer(
                        if (device == PlaybackArtwork.Wave) art.soundWave(dark)
                        else art.playbackDeviceArt(device, dark),
                    )
                }
            }
        }
    }
}

private fun Modifier.soundWave(dark: Boolean) = drawWithCache {
    val w = size.width
    val h = size.height
    if (w < 64.dp.toPx()) return@drawWithCache onDrawBehind {}
    val blue = if (dark) Color(0xFF91BFFF) else Color(0xFF467AE7)
    val violet = if (dark) Color(0xFF988EFF) else Color(0xFF768AEA)
    val aqua = if (dark) Color(0xFF65D4EA) else Color(0xFF4AADD5)
    val strength = if (dark) .70f else .80f
    fun ink(a: Color, b: Color, intensity: Float): Brush {
        val opacity = intensity * strength
        return Brush.horizontalGradient(
            0f to a.copy(alpha = 0f), .10f to a.copy(alpha = 0f), .25f to a.copy(alpha = opacity * .33f),
            .55f to a.copy(alpha = opacity), .83f to b.copy(alpha = opacity * .94f), 1f to b.copy(alpha = opacity * .57f),
        )
    }

    val bands = List(12) { i ->
        val t = i / 11f
        val path = Path().apply {
            moveTo(0f, h * (.63f + .07f * t))
            cubicTo(w * .22f, h * (.72f - .34f * t), w * .29f, h * (.84f - .12f * t), w * .44f, h * (.48f + .14f * t))
            cubicTo(w * .53f, h * (.22f + .16f * t), w * .57f, h * (.13f + .70f * t), w * .66f, h * (.44f + .19f * t))
            cubicTo(w * .79f, h * (.90f - .64f * t), w * .84f, h * (.69f - .68f * t), w * 1.07f, h * (.21f + .28f * t))
        }
        path to ink(blue, violet, if (i == 0) .66f else .35f - t * .18f)
    }
    val threads = List(7) { i ->
        val t = i / 6f
        val path = Path().apply {
            moveTo(0f, h * .48f)
            cubicTo(w * .22f, h * (.39f + .4f * t), w * .31f, h * (.76f + .18f * t), w * .49f, h * (.70f - .15f * t))
            cubicTo(w * .66f, h * (.62f - .32f * t), w * .72f, h * (.08f + .29f * t), w * .82f, h * (.36f + .27f * t))
            cubicTo(w * .92f, h * (.63f + .26f * t), w * .94f, h * (.84f - .19f * t), w * 1.1f, h * (.57f - .04f * t))
        }
        path to ink(aqua, blue, if (i == 0) .55f else .21f)
    }
    val lead = Stroke(1.15.dp.toPx())
    val fine = Stroke(.75.dp.toPx())
    val thread = Stroke(.76.dp.toPx())
    onDrawBehind {
        bands.forEachIndexed { i, (path, brush) -> drawPath(path, brush, style = if (i == 0) lead else fine) }
        threads.forEach { (path, brush) -> drawPath(path, brush, style = thread) }
    }
}
