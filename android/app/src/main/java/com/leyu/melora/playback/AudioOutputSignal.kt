package com.leyu.melora.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioProfile
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import com.leyu.melora.R
import com.leyu.melora.playback.usb.DsdBlockReason
import com.leyu.melora.playback.usb.DsdModeDecision
import com.leyu.melora.playback.usb.DsdOutputMode
import com.leyu.melora.playback.usb.UsbDirectAudioOutput
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import com.leyu.melora.playback.usb.UsbSyncType
import com.leyu.melora.playback.usb.dsdRateLabel
import java.util.Locale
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
    val usbExclusive: Boolean = false,
    val deviceDetail: String = "",
)

internal object AudioOutputSignal {
    private val current = MutableStateFlow<OutputSignal?>(null)
    val state = current.asStateFlow()
    @Volatile private var refreshCallback: (() -> Unit)? = null

    fun publish(signal: OutputSignal?) { current.value = signal }

    fun registerRefresh(callback: (() -> Unit)?) { refreshCallback = callback }

    fun requestRefresh() { refreshCallback?.invoke() }

    fun reset() {
        refreshCallback = null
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

private fun mhz(rate: Int): String =
    java.math.BigDecimal.valueOf(rate.toLong(), 6).stripTrailingZeros().toPlainString()

private fun Context.channelLayoutLabel(channels: Int): String = when (channels) {
    1 -> getString(R.string.audio_pcm_mono)
    2 -> getString(R.string.audio_pcm_stereo)
    else -> getString(R.string.audio_pcm_channels, channels)
}

internal fun formatRateSummary(rates: IntArray): String {
    val sorted = rates.asSequence().filter { it > 0 }.distinct().sorted().toList()
    return when {
        sorted.isEmpty() -> ""
        sorted.size == 1 -> "${khz(sorted[0])} kHz"
        sorted.size <= 3 -> sorted.joinToString(" / ") { khz(it) } + " kHz"
        else -> "${khz(sorted.first())}–${khz(sorted.last())} kHz"
    }
}

internal fun formatBitDepthSummary(bitDepths: IntArray, hasFloat: Boolean = false): String {
    val sorted = bitDepths.asSequence().filter { it > 0 }.distinct().sorted().toList()
    return when {
        sorted.isNotEmpty() -> sorted.joinToString("/") + " bit"
        hasFloat -> "Float32"
        else -> ""
    }
}

internal fun formatChannelSummary(context: Context, channelCounts: IntArray): String {
    val sorted = channelCounts.asSequence().filter { it > 0 }.distinct().sorted().toList()
    return when {
        sorted.isEmpty() -> ""
        sorted.size == 1 -> context.channelLayoutLabel(sorted[0])
        sorted.size == 2 -> "${context.channelLayoutLabel(sorted[0])}/${context.channelLayoutLabel(sorted[1])}"
        else -> context.channelLayoutLabel(sorted.last())
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun formatAndroidEndpointDetail(
    context: Context,
    deviceType: Int,
    bitDepths: IntArray,
    hasFloat: Boolean,
    sampleRates: IntArray,
    channelCounts: IntArray,
    systemOutputRate: Int,
    negotiatedEncoding: Int = C.ENCODING_INVALID,
    negotiatedRate: Int = 0,
    negotiatedChannels: Int = 0,
    negotiatedBitPerfect: Boolean? = null,
): String {
    val uniqueRates = sampleRates.asSequence().filter { it > 0 }.distinct().sorted().toList().toIntArray()
    val uniqueDepths = bitDepths.asSequence().filter { it > 0 }.distinct().sorted().toList().toIntArray()
    val lines = ArrayList<String>(2)
    if (negotiatedRate > 0 && negotiatedChannels > 0 && negotiatedBitPerfect != null) {
        val mode = context.getString(
            if (negotiatedBitPerfect) R.string.audio_device_mixer_bit_perfect
            else R.string.audio_device_mixer_system,
        )
        lines.add(
            "${context.getString(R.string.audio_device_negotiated)} · " +
                "${context.pcmDescription(negotiatedEncoding, negotiatedRate, negotiatedChannels)} · $mode",
        )
    } else if (
        deviceType in setOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
        ) && systemOutputRate > 0 && (uniqueRates.isEmpty() || uniqueRates.size > 1 || uniqueRates[0] != systemOutputRate)
    ) {
        lines.add("${context.getString(R.string.audio_device_system_hal)} · ${khz(systemOutputRate)} kHz")
    }
    val depthsStr = formatBitDepthSummary(uniqueDepths, hasFloat)
    val ratesStr = formatRateSummary(uniqueRates)
    val channelsStr = formatChannelSummary(context, channelCounts)
    val specParts = listOf(depthsStr, ratesStr, channelsStr).filter { it.isNotEmpty() }
    if (specParts.isNotEmpty()) {
        val labelRes = if (uniqueRates.size == 1 && uniqueDepths.size <= 1) {
            R.string.audio_device_spec
        } else {
            R.string.audio_device_supported
        }
        lines.add("${context.getString(labelRes)} · ${specParts.joinToString(" · ")}")
    }
    return lines.joinToString("\n")
}

internal fun formatUsbExclusiveEndpointDetail(
    context: Context,
    uacVersion: Int,
    dsdMode: DsdOutputMode,
    dsdLabel: String?,
    bitResolution: Int,
    subslotSize: Int,
    activeRate: Int,
    syncType: UsbSyncType,
    supportedBitDepths: IntArray,
    supportedRates: IntArray,
    supportsDsd: Boolean,
): String {
    val lines = ArrayList<String>(2)
    val uac = "UAC$uacVersion"
    val fmt = when {
        dsdMode.isNative && dsdLabel != null -> "Native $dsdLabel ($bitResolution bit RAW)"
        dsdMode.isDoP && dsdLabel != null -> "DoP v1.1 ($dsdLabel) · $bitResolution bit"
        subslotSize > 0 && bitResolution != subslotSize * 8 -> "$bitResolution/${subslotSize * 8} bit"
        else -> "$bitResolution bit"
    }
    val rate = if (activeRate > 0) "${khz(activeRate)} kHz" else null
    val sync = when (syncType) {
        UsbSyncType.ASYNC -> context.getString(R.string.audio_usb_sync_async)
        UsbSyncType.ADAPTIVE -> context.getString(R.string.audio_usb_sync_adaptive)
        UsbSyncType.SYNC -> context.getString(R.string.audio_usb_sync_sync)
        UsbSyncType.NONE -> null
    }
    lines.add("${context.getString(R.string.audio_device_active)} · ${listOfNotNull(uac, fmt, rate, sync).joinToString(" · ")}")
    val capParts = listOfNotNull(
        formatBitDepthSummary(supportedBitDepths).takeIf(String::isNotEmpty),
        formatRateSummary(supportedRates).takeIf(String::isNotEmpty),
        if (supportsDsd) "DSD" else null,
    )
    if (capParts.isNotEmpty()) {
        lines.add("${context.getString(R.string.audio_device_supported)} · ${capParts.joinToString(" · ")}")
    }
    return lines.joinToString("\n")
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun audioFormatToMedia3Encoding(encoding: Int): Int = when {
    encoding == AudioFormat.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
    encoding == AudioFormat.ENCODING_PCM_32BIT -> C.ENCODING_PCM_32BIT
    encoding == AudioFormat.ENCODING_PCM_FLOAT -> C.ENCODING_PCM_FLOAT
    Build.VERSION.SDK_INT >= 31 && encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> C.ENCODING_PCM_24BIT
    else -> C.ENCODING_INVALID
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun AudioTrack.endpointDeviceDetail(
    context: Context,
    device: AudioDeviceInfo?,
    usb: UsbPcmMixer.Selection?,
): String {
    if (device == null) return ""
    val depths = linkedSetOf<Int>()
    var hasFloat = false
    val rates = linkedSetOf<Int>()
    val channels = linkedSetOf<Int>()

    fun recordEncoding(encoding: Int) {
        when {
            encoding == AudioFormat.ENCODING_PCM_16BIT -> depths.add(16)
            encoding == AudioFormat.ENCODING_PCM_32BIT -> depths.add(32)
            encoding == AudioFormat.ENCODING_PCM_FLOAT -> hasFloat = true
            Build.VERSION.SDK_INT >= 31 && encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> depths.add(24)
        }
    }

    if (Build.VERSION.SDK_INT >= 31) {
        for (profile in device.audioProfiles) {
            if (profile.encapsulationType != AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE) continue
            val enc = profile.format
            val isLinearPcm = enc == AudioFormat.ENCODING_PCM_16BIT ||
                enc == AudioFormat.ENCODING_PCM_32BIT ||
                enc == AudioFormat.ENCODING_PCM_FLOAT ||
                enc == AudioFormat.ENCODING_PCM_24BIT_PACKED
            if (!isLinearPcm) continue
            recordEncoding(enc)
            profile.sampleRates.forEach { if (it > 0) rates.add(it) }
            profile.channelMasks.forEach { mask ->
                val count = Integer.bitCount(mask)
                if (count > 0) channels.add(count)
            }
        }
    }
    device.encodings.forEach(::recordEncoding)
    device.sampleRates.forEach { if (it > 0) rates.add(it) }
    device.channelCounts.forEach { if (it > 0) channels.add(it) }

    val am = context.getSystemService(AudioManager::class.java)
    val systemOutputRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0

    var negotiatedEncoding = C.ENCODING_INVALID
    var negotiatedRate = 0
    var negotiatedChannels = 0
    var negotiatedBitPerfect: Boolean? = null
    if (usb != null) {
        negotiatedEncoding = audioFormatToMedia3Encoding(usb.format.encoding)
        negotiatedRate = usb.format.sampleRate
        negotiatedChannels = usb.format.channelCount
        negotiatedBitPerfect = usb.bitPerfect
    } else if (Build.VERSION.SDK_INT >= 34 && am != null) {
        val mixer = runCatching { am.getPreferredMixerAttributes(audioAttributes, device) }.getOrNull()
        if (mixer != null) {
            negotiatedEncoding = audioFormatToMedia3Encoding(mixer.format.encoding)
            negotiatedRate = mixer.format.sampleRate
            negotiatedChannels = mixer.format.channelCount
            negotiatedBitPerfect = mixer.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
        }
    }

    return formatAndroidEndpointDetail(
        context = context,
        deviceType = device.type,
        bitDepths = depths.toIntArray(),
        hasFloat = hasFloat,
        sampleRates = rates.toIntArray(),
        channelCounts = channels.toIntArray(),
        systemOutputRate = systemOutputRate,
        negotiatedEncoding = negotiatedEncoding,
        negotiatedRate = negotiatedRate,
        negotiatedChannels = negotiatedChannels,
        negotiatedBitPerfect = negotiatedBitPerfect,
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.dsdFallbackReasonText(reason: DsdBlockReason?): String = when (reason) {
    DsdBlockReason.DSP_ACTIVE -> getString(R.string.audio_dsd_fallback_dsp)
    DsdBlockReason.SPEED_NOT_UNITY -> getString(R.string.audio_dsd_fallback_speed)
    DsdBlockReason.SW_VOLUME -> getString(R.string.audio_dsd_fallback_volume)
    DsdBlockReason.NO_DAC_SUPPORT -> getString(R.string.audio_dsd_fallback_no_dac)
    else -> getString(R.string.audio_dsd_fallback_generic)
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.pcmDescription(encoding: Int, rate: Int, channels: Int): String =
    "${pcmLabel(encoding) ?: "PCM"} · ${khz(rate)} kHz · ${channelLayoutLabel(channels)}"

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
    dsdBitRate: Int = 0,
    routed: Boolean = routes.isNotEmpty(),
): OutputSignal {
    val dsdLabel = if (dsdBitRate > 0) dsdRateLabel(dsdBitRate) else null
    val processing = buildList {
        if (dsdLabel != null) add(context.getString(R.string.audio_dsd_to_pcm, dsdLabel))
        else if (decoded.sampleRate != sampleRate) add("${khz(decoded.sampleRate)} → ${khz(sampleRate)} kHz")
        if (preset == null) add(context.getString(R.string.audio_pcm_effects_pending))
        if (preset != null && preset.equalizer.active) add(
            if (preset.id == SoundTuning.MANUAL) context.getString(R.string.dsp_eq)
            else context.getString(R.string.audio_pcm_eq_preset, context.getString(preset.label)),
        )
        if (preset?.concert == true) add(context.getString(R.string.dsp_hall))
        if (speed != 1f) add("${speed}×")
        if (volume != 1f) add("${context.getString(R.string.audio_pcm_gain)} ${(volume * 100).toInt()}%")
    }
    val matched = dsdLabel == null && usb?.bitPerfect == true && processing.isEmpty()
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
    val decodedText = if (dsdLabel != null) {
        "$dsdLabel · 1 bit · ${mhz(dsdBitRate)} MHz · ${context.channelLayoutLabel(decoded.channelCount)}"
    } else context.pcmDescription(decoded.pcmEncoding, decoded.sampleRate, decoded.channelCount)
    val labels = routes.map { it.label(context) }
    val device = routes.singleOrNull()
    return OutputSignal(
        decoded = decodedText,
        processing = processing.joinToString(" · ").ifEmpty { context.getString(R.string.audio_pcm_bypass) },
        output = context.pcmDescription(audioFormat, sampleRate, channelCount),
        device = labels.joinToString(" + ").ifEmpty { context.getString(R.string.audio_pcm_waiting) },
        status = status,
        trackUid = uid,
        bluetoothDeviceKey = BluetoothPlaybackCodecs.keyForRoute(device),
        routed = routed,
        routeType = device?.type,
        usbDeviceId = device?.takeIf { it.isUsbOutput() && playState == AudioTrack.PLAYSTATE_PLAYING }?.id,
        notice = notice,
        deviceDetail = endpointDeviceDetail(context, device, usb),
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
    @Volatile private var usbOutput: UsbDirectAudioOutput? = null
    private var usbVolumeListener: (() -> Unit)? = null
    private var usbExclusiveGeneration = UsbExclusiveAudio.state.value.generation
    private var selection: UsbPcmMixer.Selection? = null
    private var lastRoutes: List<AudioDeviceInfo> = emptyList()
    private var lastActiveSelection: UsbPcmMixer.Selection? = null
    val hasUsbPreference get() = selection != null
    val usbExclusiveEnabled get() = usbOutput != null || UsbExclusiveAudio.state.value.activeSession != null
    private var usbId: Int? = null
    private var observedRoute = false
    private val bypassedEffects = AudioEffects.preset(AudioEffects.OFF)
    @Volatile private var appliedEffects: AudioEffects.Preset? = bypassedEffects
    @Volatile private var decodedFormat: Format? = null
    @Volatile private var uid = ""
    private var canBypass = false
    private var sourceEncoding = C.ENCODING_INVALID
    @Volatile private var dsdBitRate = 0
    @Volatile private var dsdDecision: DsdModeDecision? = null
    private var routeChanged = false
    val direct get() = selection?.bitPerfect == true
    @Volatile var volume = 1f
        set(value) {
            if (value == field) return
            field = value
            usbOutput?.let(::refreshUsbExclusive) ?: track?.let(::refresh)
        }
    @Volatile private var speed = 1f
    fun updateProcessing() {
        if (direct || dsdDecision?.mode?.isDirect == true) return
        val preset = effects.renderedPreset
        if (appliedEffects !== preset) {
            appliedEffects = preset
            usbOutput?.let(::refreshUsbExclusive) ?: track?.let(::refresh)
        }
    }

    fun updateDsdState(bitRate: Int, decision: DsdModeDecision?) {
        dsdBitRate = bitRate
        dsdDecision = decision
        usbOutput?.let(::refreshUsbExclusive) ?: track?.let(::refresh)
    }

    fun needsReopen(canBypass: Boolean, encoding: Int) =
        routeChanged ||
            usbExclusiveGeneration != UsbExclusiveAudio.state.value.generation ||
            mixer.needsReopen(canBypass, encoding)

    fun configure(
        config: AudioSink.AudioSinkConfig,
        speed: Float,
        canBypass: Boolean,
        sourceEncoding: Int,
        dsdBitRate: Int = 0,
        dsdDecision: DsdModeDecision? = null,
    ) {
        this.speed = speed
        this.canBypass = canBypass
        this.sourceEncoding = sourceEncoding
        this.dsdBitRate = dsdBitRate
        this.dsdDecision = dsdDecision
        routeChanged = false
        usbExclusiveGeneration = UsbExclusiveAudio.state.value.generation
        decodedFormat = config.format
        uid = config.trackUid()
        appliedEffects = if (direct || dsdDecision?.mode?.isDirect == true) bypassedEffects else null
        usbOutput?.let(::refreshUsbExclusive) ?: track?.let(::refresh)
    }

    fun prepare(config: AudioOutputProvider.OutputConfig): UsbPcmMixer.Selection? {
        val decoded = decodedFormat ?: return null
        val exact = decoded.sampleRate == config.sampleRate && decoded.channelCount == Integer.bitCount(config.channelMask)
        selection = mixer.prepare(config, exact, canBypass && sourceEncoding == config.encoding)
        if (direct) appliedEffects = bypassedEffects
        return selection
    }

    fun clearPreference() {
        mixer.clear(selection ?: return)
        selection = null
        lastActiveSelection = null
    }

    fun attach(value: AudioTrack) {
        track = value
        lastRoutes = emptyList()
        lastActiveSelection = null
        usbId = selection?.deviceId
        observedRoute = selection != null
        refresh(value)
    }

    fun refresh(value: AudioTrack) {
        if (track !== value) return
        val decoded = decodedFormat ?: return
        val liveDevices = value.activeRoutes()
        val displayDevices: List<AudioDeviceInfo>
        val displayActive: UsbPcmMixer.Selection?
        if (liveDevices.isNotEmpty()) {
            val usb = liveDevices.singleOrNull()?.takeIf { it.isUsbOutput() }?.id
            if (observedRoute && usb != usbId) routeChanged = true
            if (UsbDirectOutput.request.value?.deviceId != usb) UsbDirectOutput.reset()
            usbId = usb
            observedRoute = true
            lastRoutes = liveDevices
            val liveActive = selection?.takeIf { mixer.isActive(value, it) }
            lastActiveSelection = liveActive
            displayDevices = liveDevices
            displayActive = liveActive
        } else if (value.playState == AudioTrack.PLAYSTATE_PAUSED && lastRoutes.isNotEmpty()) {
            displayDevices = lastRoutes
            displayActive = lastActiveSelection
        } else {
            displayDevices = liveDevices
            displayActive = null
        }
        publish(
            value.outputSignal(
                context, decoded, uid, displayDevices, displayActive,
                appliedEffects, speed, volume, dsdBitRate,
                routed = liveDevices.isNotEmpty(),
            ),
        )
    }

    fun detach(value: AudioTrack) {
        if (track !== value) return
        clearPreference()
        track = null
        lastRoutes = emptyList()
        lastActiveSelection = null
        publish(null)
    }

    fun attachUsbExclusive(output: UsbDirectAudioOutput) {
        clearPreference()
        track = null
        lastRoutes = emptyList()
        lastActiveSelection = null
        usbVolumeListener?.let(UsbExclusiveAudio::removeVolumeListener)
        usbOutput = output
        usbExclusiveGeneration = UsbExclusiveAudio.state.value.generation
        val listener = { refreshUsbExclusive(output) }
        usbVolumeListener = listener
        UsbExclusiveAudio.addVolumeListener(listener)
        refreshUsbExclusive(output)
    }

    fun refreshUsbExclusive(output: UsbDirectAudioOutput) {
        if (usbOutput !== output) return
        val decoded = decodedFormat ?: return
        val bridge = output.bridge
        val activeRate = bridge.readbackRate.takeIf { it > 0 } ?: bridge.sampleRate
        val usbSnapshot = UsbExclusiveAudio.state.value
        val hwVol = if (usbSnapshot.hardwareVolume.supported) usbSnapshot.hardwareVolume else bridge.hardwareVolume
        val muted = hwVol.muted || usbSnapshot.userMuted || usbSnapshot.userVolumeFraction <= 0f
        val dsdLabel = if (dsdBitRate > 0) dsdRateLabel(dsdBitRate) else null
        val stereo = context.channelLayoutLabel(bridge.alt.channels)
        val decodedText = if (dsdLabel != null) {
            "$dsdLabel · 1 bit · ${mhz(dsdBitRate)} MHz · ${context.channelLayoutLabel(decoded.channelCount)}"
        } else context.pcmDescription(decoded.pcmEncoding, decoded.sampleRate, decoded.channelCount)
        val deviceDetail = formatUsbExclusiveEndpointDetail(
            context = context,
            uacVersion = bridge.uacVersion,
            dsdMode = bridge.dsdMode,
            dsdLabel = dsdLabel,
            bitResolution = bridge.alt.bitResolution,
            subslotSize = bridge.alt.subslotSize,
            activeRate = activeRate,
            syncType = bridge.alt.syncType,
            supportedBitDepths = bridge.supportedBitDepths,
            supportedRates = bridge.supportedRates,
            supportsDsd = bridge.supportsDsd,
        )

        if (bridge.dsdMode.isNative && dsdLabel != null) {
            val notice = if (hwVol.supported) {
                if (muted) context.getString(R.string.audio_pcm_usb_exclusive_hw_vol_muted)
                else {
                    val db = String.format(Locale.ROOT, "%.1f", hwVol.currentDbQ8 / 256.0)
                    context.getString(R.string.audio_dsd_usb_native_hw_vol, db)
                }
            } else context.getString(R.string.audio_dsd_usb_native_no_hw_vol)
            publish(
                OutputSignal(
                    decoded = decodedText,
                    processing = context.getString(R.string.audio_dsd_bypass),
                    output = context.getString(R.string.audio_dsd_output_native, dsdLabel, mhz(dsdBitRate), stereo),
                    device = "USB · ${bridge.deviceName}",
                    status = context.getString(R.string.audio_dsd_usb_native, dsdLabel, bridge.uacVersion),
                    trackUid = uid,
                    routed = true,
                    notice = notice,
                    routeType = AudioDeviceInfo.TYPE_USB_DEVICE,
                    usbExclusive = true,
                    deviceDetail = deviceDetail,
                ),
            )
            return
        }

        if (bridge.dsdMode.isDoP && dsdLabel != null) {
            val notice = if (hwVol.supported) {
                if (muted) context.getString(R.string.audio_pcm_usb_exclusive_hw_vol_muted)
                else {
                    val db = String.format(Locale.ROOT, "%.1f", hwVol.currentDbQ8 / 256.0)
                    context.getString(R.string.audio_dsd_usb_dop_hw_vol, db)
                }
            } else context.getString(R.string.audio_dsd_usb_dop_no_hw_vol)
            publish(
                OutputSignal(
                    decoded = decodedText,
                    processing = context.getString(R.string.audio_dsd_dop_pack),
                    output = context.getString(
                        R.string.audio_dsd_output_dop,
                        bridge.alt.bitResolution,
                        khz(activeRate),
                        dsdLabel,
                        stereo,
                    ),
                    device = "USB · ${bridge.deviceName}",
                    status = context.getString(R.string.audio_dsd_usb_dop, dsdLabel, bridge.uacVersion),
                    trackUid = uid,
                    routed = true,
                    notice = notice,
                    routeType = AudioDeviceInfo.TYPE_USB_DEVICE,
                    usbExclusive = true,
                    deviceDetail = deviceDetail,
                ),
            )
            return
        }

        val processing = buildList {
            if (dsdLabel != null) add(context.getString(R.string.audio_dsd_to_pcm, dsdLabel))
            else {
                if (decoded.sampleRate != activeRate) add("${khz(decoded.sampleRate)} → ${khz(activeRate)} kHz")
                if (decoded.channelCount != bridge.alt.channels) {
                    add("${context.channelLayoutLabel(decoded.channelCount)} → $stereo")
                }
            }
            val preset = appliedEffects
            if (preset == null) add(context.getString(R.string.audio_pcm_effects_pending))
            if (preset != null && preset.equalizer.active) add(
                if (preset.id == SoundTuning.MANUAL) context.getString(R.string.dsp_eq)
                else context.getString(R.string.audio_pcm_eq_preset, context.getString(preset.label)),
            )
            if (preset?.concert == true) add(context.getString(R.string.dsp_hall))
            if (speed != 1f) add("${speed}×")
            if (!hwVol.supported && (muted || usbSnapshot.userVolumeFraction < 0.999f || volume != 1f)) {
                val pct = if (muted) 0 else (usbSnapshot.userVolumeFraction * volume * 100).toInt()
                add("${context.getString(R.string.audio_pcm_gain)} $pct%")
            }
        }
        val baseNotice = if (hwVol.supported) {
            if (muted) context.getString(R.string.audio_pcm_usb_exclusive_hw_vol_muted)
            else {
                val db = String.format(Locale.ROOT, "%.1f", hwVol.currentDbQ8 / 256.0)
                context.getString(R.string.audio_pcm_usb_exclusive_hw_vol, db)
            }
        } else {
            context.getString(R.string.audio_pcm_usb_exclusive_no_hw_vol)
        }
        val notice = if (dsdLabel != null) {
            "$baseNotice · ${context.dsdFallbackReasonText(dsdDecision?.reason)}"
        } else baseNotice
        val encoding = when (bridge.alt.subslotSize) {
            2 -> C.ENCODING_PCM_16BIT
            3 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_32BIT
        }
        val outputText = if (bridge.alt.bitResolution > 0 && bridge.alt.bitResolution != bridge.alt.subslotSize * 8) {
            "${bridge.alt.bitResolution}/${bridge.alt.subslotSize * 8} bit · ${khz(activeRate)} kHz · $stereo"
        } else {
            context.pcmDescription(encoding, activeRate, bridge.alt.channels)
        }
        publish(
            OutputSignal(
                decoded = decodedText,
                processing = processing.joinToString(" · ").ifEmpty { context.getString(R.string.audio_pcm_bypass) },
                output = outputText,
                device = "USB · ${bridge.deviceName}",
                status = context.getString(R.string.audio_pcm_usb_exclusive, bridge.uacVersion),
                trackUid = uid,
                routed = true,
                notice = notice,
                routeType = AudioDeviceInfo.TYPE_USB_DEVICE,
                usbExclusive = true,
                deviceDetail = deviceDetail,
            ),
        )
    }

    fun detachUsbExclusive(output: UsbDirectAudioOutput) {
        if (usbOutput !== output) return
        usbVolumeListener?.let(UsbExclusiveAudio::removeVolumeListener)
        usbVolumeListener = null
        usbOutput = null
        publish(null)
    }
}
