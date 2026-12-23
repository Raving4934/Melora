package com.leyu.melora.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.media.AudioManager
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
    val mode: AudioOutputMode,
    val decoded: String,
    val processing: String,
    val output: String,
    val device: String,
    val status: String,
    val detail: String,
    val trackUid: String = "",
    val eqDevice: EqDevice? = null,
    val routed: Boolean = false,
    val notice: String = "",
    val routeType: Int? = null,
)

internal object AudioOutputSignal {
    private val current = MutableStateFlow<OutputSignal?>(null)
    val state = current.asStateFlow()
    private val device = MutableStateFlow<EqDevice?>(null)
    val eqDevice = device.asStateFlow()

    fun publish(signal: OutputSignal?) {
        // 开关 EQ 可能重建 AudioTrack。等待新路由期间保持上次选择，避免反复切换格式。
        if (signal?.routed == true) device.value = signal.eqDevice
        current.value = signal
    }

    fun reset() {
        current.value = null
        device.value = null
    }
}

internal data class EqDevice(val key: String, val label: String)

internal fun eqDeviceKey(type: Int, product: String, address: String): String? {
    val identity = when {
        isBluetoothAudioOutputDevice(type) -> {
            val mac = address.trim().uppercase().takeUnless {
                it.isBlank() || it == "02:00:00:00:00:00" || it == "00:00:00:00:00:00"
            }
            "bt/${mac ?: product.trim().ifEmpty { return null }}"
        }
        type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        // USB 地址包含动态声卡编号，重新插入后可能变化。
        type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET ->
            "usb/${product.trim().ifEmpty { return null }}"
        else -> return null
    }
    return identity.sha256Hex(16)
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun AudioSink.AudioSinkConfig.trackUid(): String {
    val period = mediaPeriodId ?: return ""
    val index = timeline.getIndexOfPeriod(period.periodUid)
    if (index == C.INDEX_UNSET) return ""
    val window = timeline.getPeriod(index, Timeline.Period()).windowIndex
    return timeline.getWindow(window, Timeline.Window()).mediaItem.mediaId
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.pcmDescription(encoding: Int, rate: Int, channels: Int): String {
    val layout = when (channels) {
        1 -> getString(R.string.audio_pcm_mono)
        2 -> getString(R.string.audio_pcm_stereo)
        else -> getString(R.string.audio_pcm_channels, channels)
    }
    val khz = (rate / 1000f).toString().removeSuffix(".0")
    return "${pcmLabel(encoding) ?: "PCM"} · $khz kHz · $layout"
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun pcmLabel(encoding: Int): String? = if (encoding == C.ENCODING_PCM_FLOAT) "Float32"
    else AudioSpecification.pcmDepth(encoding).takeIf { it > 0 }?.let { "$it bit" }

/** 设备上报的是独立的能力列表，不能把最高位深与最高采样率拼成一个已验证的输出格式。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun pcmCapabilities(rates: IntArray, encodings: IntArray): String = buildList {
    val hz = rates.filter { it > 0 }.toSortedSet()
    if (hz.isNotEmpty()) add(hz.joinToString("/") { (it / 1000f).toString().removeSuffix(".0") } + " kHz")
    val pcm = encodings.asList().mapNotNull { pcmLabel(it) }.distinct()
    if (pcm.isNotEmpty()) add(pcm.joinToString("/"))
}.joinToString(" · ")

@androidx.annotation.OptIn(UnstableApi::class)
private fun AudioTrack.outputSignal(
    context: Context,
    mode: AudioOutputMode,
    decoded: Format,
    preferred: Format,
    uid: String,
    routes: List<AudioDeviceInfo>,
    usb: UsbPcmMixer.Selection?,
    preset: AudioEffects.Preset?,
    unprocessed: Boolean,
    speed: Float,
    volume: Float,
): OutputSignal {
    val processing = buildList {
        if (preset == null) add(context.getString(R.string.audio_pcm_effects_pending))
        if (preset != null && preset.equalizer.active) add(
            if (preset.id == AudioEffects.OFF) context.getString(R.string.audio_pcm_eq)
            else context.getString(R.string.audio_pcm_eq_preset, context.getString(preset.label)),
        )
        if (preset?.concert == true) add(context.getString(R.string.dsp_hall))
        if (preset != null && preset.normalizationGain != 1f) add("ReplayGain")
        if (decoded.sampleRate != sampleRate) add(context.getString(R.string.audio_pcm_resampled, sampleRate))
        if (speed != 1f) add("${speed}×")
        if (volume != 1f) add("${context.getString(R.string.audio_pcm_gain)} ${(volume * 100).toInt()}%")
    }
    val unchanged = decoded.pcmEncoding == audioFormat && decoded.sampleRate == sampleRate &&
        decoded.channelCount == channelCount && processing.isEmpty()
    val strict = mode == AudioOutputMode.BitPerfect
    val matched = usb?.bitPerfect == true && unchanged && unprocessed
    val bluetooth = routes.any { isBluetoothAudioOutputDevice(it.type) }
    val status = when {
        matched -> context.getString(R.string.audio_pcm_strict)
        strict && usb != null -> context.getString(R.string.audio_pcm_fallback_usb)
        strict -> context.getString(R.string.audio_pcm_fallback)
        usb != null -> context.getString(R.string.audio_pcm_usb)
        bluetooth -> context.getString(R.string.audio_pcm_bt_output)
        else -> context.getString(R.string.audio_pcm_system)
    }
    val notice = when {
        matched -> context.getString(R.string.audio_pcm_strict_detail)
        strict && usb != null -> context.getString(R.string.audio_pcm_fallback_usb_detail)
        strict && Build.VERSION.SDK_INT < 34 -> context.getString(R.string.audio_pcm_sdk)
        strict && !unchanged -> context.getString(R.string.audio_pcm_changed)
        strict && routes.isNotEmpty() && routes.none { it.isUsbOutput() } -> context.getString(R.string.audio_pcm_no_usb)
        strict -> context.getString(R.string.audio_pcm_fallback_detail)
        bluetooth -> context.getString(R.string.audio_pcm_bt_conversion)
        usb != null -> context.getString(R.string.audio_pcm_usb_detail)
        mode == AudioOutputMode.HiRes -> context.getString(R.string.audio_pcm_hires_detail)
        else -> ""
    }
    val labels = routes.map { it.label(context) }
    val device = routes.singleOrNull()
    val eqDevice = device?.let {
        val address = if (Build.VERSION.SDK_INT >= 28) it.address else ""
        eqDeviceKey(it.type, it.productName.toString(), address)?.let { key ->
            // 内置扬声器的产品名通常是手机型号，仅在信号链详情里保留。
            val label = if (it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                context.getString(R.string.audio_pcm_speaker)
            } else labels.single()
            EqDevice(key, label)
        }
    }
    return OutputSignal(
        mode = mode,
        decoded = context.pcmDescription(decoded.pcmEncoding, decoded.sampleRate, decoded.channelCount),
        processing = processing.joinToString(" · ").ifEmpty { context.getString(R.string.audio_pcm_bypass) },
        output = context.pcmDescription(audioFormat, sampleRate, channelCount),
        device = labels.joinToString(" + ").ifEmpty { context.getString(R.string.audio_pcm_waiting) },
        status = status,
        detail = buildList {
            if (preferred.sampleRate != sampleRate || preferred.pcmEncoding != audioFormat ||
                preferred.channelCount != channelCount) {
                add(context.getString(R.string.audio_pcm_format_fallback,
                    context.pcmDescription(preferred.pcmEncoding, preferred.sampleRate, preferred.channelCount)))
            }
            routes.forEachIndexed { index, route ->
                val capabilities = pcmCapabilities(route.sampleRates, route.encodings)
                if (capabilities.isNotEmpty()) {
                    add(context.getString(R.string.audio_pcm_declared, labels[index], capabilities))
                }
            }
            if (!matched && usb == null && !bluetooth && routes.any { it.sampleRates.excludesRate(sampleRate) }) {
                add(context.getString(R.string.audio_pcm_rate_unlisted, sampleRate))
            } else if (device?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                val primary = context.getSystemService(AudioManager::class.java)
                    ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
                if (primary != null && primary > 0 && primary != sampleRate) {
                    add(context.getString(R.string.audio_pcm_primary_rate, primary))
                }
            }
        }.joinToString("\n"),
        trackUid = uid,
        eqDevice = eqDevice,
        routed = routes.isNotEmpty(),
        routeType = device?.type,
        notice = notice,
    )
}

internal fun IntArray.excludesRate(hz: Int) = any { it > 0 } && hz !in this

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
    private val mixer = UsbPcmMixer(context)
    private var track: AudioTrack? = null
    private var selection: UsbPcmMixer.Selection? = null
    private var usbId: Int? = null
    private var observedRoute = false
    private val bypassedEffects = AudioEffects.preset(AudioEffects.OFF)
    private var appliedEffects: AudioEffects.Preset? = bypassedEffects
    private var usesEffects = false
    private lateinit var decoded: Format
    private lateinit var preferred: Format
    private var uid = ""
    var mode = AudioOutputMode.Auto
        private set
    private var unprocessed = false
    var reopen = false
        private set
    var volume = 1f
        set(value) {
            if (value == field) return
            if (mode == AudioOutputMode.BitPerfect && (value == 1f || field == 1f)) reopen = true
            field = value
            track?.let(::refresh)
        }
    private var speed = 1f
    fun updateProcessing() {
        val preset = if (usesEffects) effects.renderedPreset else bypassedEffects
        if (appliedEffects !== preset) {
            appliedEffects = preset
            track?.let(::refresh)
        }
    }

    fun configure(
        target: AudioOutputMode, config: AudioSink.AudioSinkConfig, preferred: Format,
        speed: Float, unprocessed: Boolean, usesEffects: Boolean,
    ) {
        mode = target
        this.speed = speed
        this.unprocessed = unprocessed
        this.usesEffects = usesEffects
        appliedEffects = if (usesEffects) null else bypassedEffects
        reopen = false
        decoded = config.format
        this.preferred = preferred
        uid = config.trackUid()
        track?.let(::refresh)
    }

    fun prepare(config: AudioOutputProvider.OutputConfig): UsbPcmMixer.Selection? {
        val exact = unprocessed && volume == 1f && speed == 1f && decoded.pcmEncoding == config.encoding &&
            decoded.sampleRate == config.sampleRate && decoded.channelCount == Integer.bitCount(config.channelMask)
        val request = when {
            mode != AudioOutputMode.BitPerfect || exact -> mode
            decoded.pcmEncoding == C.ENCODING_PCM_FLOAT && config.encoding == C.ENCODING_PCM_24BIT -> AudioOutputMode.HiRes
            else -> AudioOutputMode.Auto
        }
        selection = mixer.prepare(config, request)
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
        if (devices.isNotEmpty() && mode != AudioOutputMode.Auto) {
            val usb = devices.singleOrNull()?.takeIf { it.isUsbOutput() }?.id
            if (observedRoute && usb != usbId) reopen = true
            usbId = usb
            observedRoute = true
        }
        val active = selection?.takeIf { mixer.isActive(value, it) }
        publish(value.outputSignal(context, mode, decoded, preferred, uid, devices, active, appliedEffects, unprocessed, speed, volume))
    }

    fun detach(value: AudioTrack) {
        if (track !== value) return
        clearPreference()
        track = null
        publish(null)
    }
}
