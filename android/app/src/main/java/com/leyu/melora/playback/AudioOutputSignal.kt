package com.leyu.melora.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import com.leyu.melora.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class OutputSignal(
    val decoded: String,
    val processing: String,
    val output: String,
    val device: String,
    val status: String,
    val trackUid: String = "",
    val routed: Boolean = false,
    val notice: String = "",
    val routeType: Int? = null,
    val usbDeviceId: Int? = null,
    val bluetoothDeviceKey: String? = null,
)

internal object AudioOutputSignal {
    private val current = MutableStateFlow<OutputSignal?>(null)
    val state = current.asStateFlow()

    fun publish(signal: OutputSignal?) { current.value = signal }

    fun reset() {
        current.value = null
        UsbDirectOutput.reset()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun AudioSink.AudioSinkConfig.trackUid(): String {
    val period = mediaPeriodId ?: return ""
    val index = timeline.getIndexOfPeriod(period.periodUid)
    if (index == C.INDEX_UNSET) return ""
    val window = timeline.getPeriod(index, Timeline.Period()).windowIndex
    return timeline.getWindow(window, Timeline.Window()).mediaItem.mediaId
}

private fun khz(rate: Int) = (rate / 1000f).toString().removeSuffix(".0")

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.pcmDescription(encoding: Int, rate: Int, channels: Int): String {
    val layout = when (channels) {
        1 -> getString(R.string.audio_pcm_mono)
        2 -> getString(R.string.audio_pcm_stereo)
        else -> getString(R.string.audio_pcm_channels, channels)
    }
    return "${pcmLabel(encoding) ?: "PCM"} · ${khz(rate)} kHz · $layout"
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun pcmLabel(encoding: Int): String? = if (encoding == C.ENCODING_PCM_FLOAT) "Float32"
    else AudioSpecification.pcmDepth(encoding).takeIf { it > 0 }?.let { "$it bit" }

@androidx.annotation.OptIn(UnstableApi::class)
private fun AudioTrack.outputSignal(
    context: Context,
    decoded: Format,
    uid: String,
    routes: List<AudioDeviceInfo>,
    usb: UsbPcmMixer.Selection?,
    preset: AudioEffects.Preset?,
    speed: Float,
    volume: Float,
): OutputSignal {
    val processing = buildList {
        if (decoded.sampleRate != sampleRate) add("${khz(decoded.sampleRate)} → ${khz(sampleRate)} kHz")
        if (preset == null) add(context.getString(R.string.audio_pcm_effects_pending))
        if (preset != null && preset.equalizer.active) add(
            if (preset.id == SoundTuning.MANUAL) context.getString(R.string.dsp_eq)
            else context.getString(R.string.audio_pcm_eq_preset, context.getString(preset.label)),
        )
        if (preset?.concert == true) add(context.getString(R.string.dsp_hall))
        if (speed != 1f) add("${speed}×")
        if (volume != 1f) add("${context.getString(R.string.audio_pcm_gain)} ${(volume * 100).toInt()}%")
    }
    val matched = usb?.bitPerfect == true && processing.isEmpty()
    val bluetooth = routes.any { isBluetoothAudioOutputDevice(it.type) }
    val status = when {
        matched -> context.getString(R.string.audio_pcm_strict)
        usb != null -> context.getString(R.string.audio_pcm_usb)
        bluetooth -> context.getString(R.string.audio_pcm_bt_output)
        else -> context.getString(R.string.audio_pcm_system)
    }
    val notice = when {
        bluetooth -> context.getString(R.string.audio_pcm_bt_conversion)
        usb != null && !matched -> context.getString(R.string.audio_pcm_usb_detail)
        else -> ""
    }
    val labels = routes.map { it.label(context) }
    val device = routes.singleOrNull()
    return OutputSignal(
        decoded = context.pcmDescription(decoded.pcmEncoding, decoded.sampleRate, decoded.channelCount),
        processing = processing.joinToString(" · ").ifEmpty { context.getString(R.string.audio_pcm_bypass) },
        output = context.pcmDescription(audioFormat, sampleRate, channelCount),
        device = labels.joinToString(" + ").ifEmpty { context.getString(R.string.audio_pcm_waiting) },
        status = status,
        trackUid = uid,
        bluetoothDeviceKey = BluetoothPlaybackCodecs.keyForRoute(device),
        routed = routes.isNotEmpty(),
        routeType = device?.type,
        usbDeviceId = device?.takeIf { it.isUsbOutput() && playState == AudioTrack.PLAYSTATE_PLAYING }?.id,
        notice = notice,
    )
}

private fun AudioDeviceInfo.isUsbOutput() =
    type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET

private fun AudioDeviceInfo.label(context: Context): String {
    val category = when {
        isBluetoothAudioOutputDevice(type) -> context.getString(R.string.audio_pcm_bt)
        type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_WIRED_HEADSET ->
            context.getString(R.string.audio_pcm_wired)
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> context.getString(R.string.audio_pcm_speaker)
        isUsbOutput() -> "USB"
        else -> context.getString(R.string.audio_pcm_other)
    }
    val name = productName.toString().trim()
    return if (name.isEmpty() || name.equals(category, ignoreCase = true)) category else "$category · $name"
}

/** 所有状态仅由播放线程及该线程绑定的路由回调更新。重用同一条 AudioTrack 时也要换曲目标识。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmOutputRoute(
    private val context: Context,
    private val effects: PcmEffectsAudioProcessor,
    private val publish: (OutputSignal?) -> Unit,
) {
    // 海信这版系统会将大缓冲音轨送入 48 kHz 混音。只为 3.5 mm 高采样率请求最小缓冲。
    val hasHisenseHifi = Build.MODEL == "HITV205N" && Build.VERSION.SDK_INT == 30
    fun prefersWiredHifi(rate: Int): Boolean {
        if (!hasHisenseHifi || rate !in 88_200..192_000) return false
        val devices = context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?: return false
        return devices.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET } &&
            devices.none { it.isUsbOutput() || isBluetoothAudioOutputDevice(it.type) }
    }

    private val mixer = UsbPcmMixer(context)
    private var track: AudioTrack? = null
    private var selection: UsbPcmMixer.Selection? = null
    val hasUsbPreference get() = selection != null
    private var usbId: Int? = null
    private var observedRoute = false
    private val bypassedEffects = AudioEffects.preset(AudioEffects.OFF)
    private var appliedEffects: AudioEffects.Preset? = bypassedEffects
    private lateinit var decoded: Format
    private var uid = ""
    private var canBypass = false
    private var sourceEncoding = C.ENCODING_INVALID
    private var routeChanged = false
    val direct get() = selection?.bitPerfect == true
    var volume = 1f
        set(value) {
            if (value == field) return
            field = value
            track?.let(::refresh)
        }
    private var speed = 1f
    fun updateProcessing() {
        if (direct) return
        val preset = effects.renderedPreset
        if (appliedEffects !== preset) {
            appliedEffects = preset
            track?.let(::refresh)
        }
    }

    fun needsReopen(canBypass: Boolean, encoding: Int) =
        routeChanged || mixer.needsReopen(canBypass, encoding)

    fun configure(config: AudioSink.AudioSinkConfig, speed: Float, canBypass: Boolean, sourceEncoding: Int) {
        this.speed = speed
        this.canBypass = canBypass
        this.sourceEncoding = sourceEncoding
        routeChanged = false
        decoded = config.format
        uid = config.trackUid()
        appliedEffects = if (direct) bypassedEffects else null
        track?.let(::refresh)
    }

    fun prepare(config: AudioOutputProvider.OutputConfig): UsbPcmMixer.Selection? {
        val exact = decoded.sampleRate == config.sampleRate && decoded.channelCount == Integer.bitCount(config.channelMask)
        selection = mixer.prepare(config, exact, canBypass && sourceEncoding == config.encoding)
        if (direct) appliedEffects = bypassedEffects
        return selection
    }

    fun clearPreference() {
        mixer.clear(selection ?: return)
        selection = null
    }

    fun attach(value: AudioTrack) {
        track = value
        usbId = selection?.deviceId
        observedRoute = selection != null
        refresh(value)
    }

    fun refresh(value: AudioTrack) {
        if (track !== value) return
        val devices = value.activeRoutes()
        if (devices.isNotEmpty()) {
            val usb = devices.singleOrNull()?.takeIf { it.isUsbOutput() }?.id
            if (observedRoute && usb != usbId) routeChanged = true
            if (UsbDirectOutput.request.value?.deviceId != usb) UsbDirectOutput.reset()
            usbId = usb
            observedRoute = true
        }
        val active = selection?.takeIf { mixer.isActive(value, it) }
        publish(value.outputSignal(context, decoded, uid, devices, active, appliedEffects, speed, volume))
    }

    fun detach(value: AudioTrack) {
        if (track !== value) return
        clearPreference()
        track = null
        publish(null)
    }
}
