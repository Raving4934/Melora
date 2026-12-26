package com.leyu.melora.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioProfile
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import com.leyu.melora.R
import com.leyu.melora.playback.usb.DsdBlockReason
import com.leyu.melora.playback.usb.DsdCarrier
import com.leyu.melora.playback.usb.DsdModeDecision
import com.leyu.melora.playback.usb.UsbDirectAudioOutput
import com.leyu.melora.playback.usb.UsbAppliedVolume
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
    val key: PlaybackSignalKey?,
    val routed: Boolean = false,
    val notice: String = "",
    val routeType: Int? = null,
    val usbDeviceId: Int? = null,
    val bluetoothDeviceKey: String? = null,
    val usbExclusive: Boolean = false,
    val usbGeneration: Long = 0,
    val dsdBitRate: Int = 0,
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

/** 同一播放槽可以重新选文件。临时签名变化不改变实际缓存文件的身份。 */
@ConsistentCopyVisibility
data class PlaybackSignalKey internal constructor(internal val slot: PlaybackSlotKey, internal val resource: String?)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun MediaItem.signalKey(
    resolution: TrackRegistry.Resolution? = TrackRegistry.resolved(mediaId, localConfiguration?.uri),
): PlaybackSignalKey? {
    if (resolution == null && localConfiguration?.uri?.scheme == "melora") return null
    return PlaybackSignalKey(playbackSlotKey(), resolution?.cacheResource?.key ?: resolution?.localUri ?: resolution?.resourceId)
}

/** 在 Media3 配置输入时固定文件身份，后续排空、换设备及 DSD 交接都沿用该输入。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackInput(config: AudioSink.AudioSinkConfig) {
    val format = config.format
    val outputChannelMapping = config.outputChannelMapping
    val key = config.mediaPeriodId?.let { period ->
        val timeline = config.timeline
        val index = timeline.getIndexOfPeriod(period.periodUid)
        if (index == C.INDEX_UNSET) return@let null
        val window = timeline.getPeriod(index, Timeline.Period()).windowIndex
        timeline.getWindow(window, Timeline.Window()).mediaItem.signalKey()
    }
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
    bitDepths: IntArray,
    hasFloat: Boolean,
    sampleRates: IntArray,
    channelCounts: IntArray,
    systemDefaultRate: Int = 0,
    activeUsb: UsbPcmMixer.Selection? = null,
): String = buildList {
    val rates = formatRateSummary(sampleRates)
    if (activeUsb != null) {
        val format = activeUsb.format
        val pcm = context.pcmDescription(audioFormatToMedia3Encoding(format.encoding), format.sampleRate, format.channelCount)
        val mode = context.getString(
            if (activeUsb.bitPerfect) R.string.audio_device_mixer_bit_perfect else R.string.audio_device_mixer_system,
        )
        add("${context.getString(R.string.audio_device_negotiated)} · $pcm · $mode")
    } else if (systemDefaultRate > 0) {
        val defaultRate = "${khz(systemDefaultRate)} kHz"
        if (rates != defaultRate) add("${context.getString(R.string.audio_device_system_default)} · $defaultRate")
    }
    val capabilities = listOf(
        formatBitDepthSummary(bitDepths, hasFloat), rates, formatChannelSummary(context, channelCounts),
    ).filter(String::isNotEmpty)
    if (capabilities.isNotEmpty()) {
        add("${context.getString(R.string.audio_device_supported)} · ${capabilities.joinToString(" · ")}")
    }
}.joinToString("\n")

internal fun formatUsbExclusiveEndpointDetail(
    context: Context,
    uacVersion: Int,
    requestedRate: Int,
    readbackRate: Int,
    syncType: UsbSyncType,
    supportedBitDepths: IntArray,
    supportedRates: IntArray,
): String = buildList {
    val clock = if (readbackRate > 0) {
        context.getString(R.string.audio_usb_clock_readback, khz(readbackRate))
    } else context.getString(R.string.audio_usb_clock_requested, khz(requestedRate))
    val sync = when (syncType) {
        UsbSyncType.ASYNC -> context.getString(R.string.audio_usb_sync_async)
        UsbSyncType.ADAPTIVE -> context.getString(R.string.audio_usb_sync_adaptive)
        UsbSyncType.SYNC -> context.getString(R.string.audio_usb_sync_sync)
        UsbSyncType.NONE -> null
    }
    add(listOfNotNull("UAC$uacVersion", sync, clock).joinToString(" · "))
    val caps = listOf(formatBitDepthSummary(supportedBitDepths), formatRateSummary(supportedRates))
        .filter(String::isNotEmpty)
    if (caps.isNotEmpty()) add(context.getString(R.string.audio_usb_pcm_capabilities, caps.joinToString(" · ")))
}.joinToString("\n")

@androidx.annotation.OptIn(UnstableApi::class)
private fun audioFormatToMedia3Encoding(encoding: Int): Int = when {
    encoding == AudioFormat.ENCODING_PCM_8BIT -> C.ENCODING_PCM_8BIT
    encoding == AudioFormat.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
    encoding == AudioFormat.ENCODING_PCM_32BIT -> C.ENCODING_PCM_32BIT
    encoding == AudioFormat.ENCODING_PCM_FLOAT -> C.ENCODING_PCM_FLOAT
    Build.VERSION.SDK_INT >= 31 && encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> C.ENCODING_PCM_24BIT
    else -> C.ENCODING_INVALID
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun endpointDeviceDetail(
    context: Context,
    device: AudioDeviceInfo?,
    activeUsb: UsbPcmMixer.Selection?,
): String {
    if (device == null) return ""
    val encodings = device.encodings.mapTo(linkedSetOf(), ::audioFormatToMedia3Encoding)
    val rates = device.sampleRates.toMutableSet()
    val channels = device.channelCounts.toMutableSet()
    if (Build.VERSION.SDK_INT >= 31) {
        for (profile in device.audioProfiles) {
            if (profile.encapsulationType != AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE) continue
            val encoding = audioFormatToMedia3Encoding(profile.format)
            if (encoding == C.ENCODING_INVALID) continue
            encodings.add(encoding)
            rates.addAll(profile.sampleRates.asList())
            profile.channelMasks.mapTo(channels, Integer::bitCount)
        }
    }

    // Android 为内置或有线输出提供低延迟音频的默认值。
    val defaultRate = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> context.getSystemService(AudioManager::class.java)
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0
        else -> 0
    }
    return formatAndroidEndpointDetail(
        context = context,
        bitDepths = encodings.map(AudioSpecification::pcmDepth).toIntArray(),
        hasFloat = C.ENCODING_PCM_FLOAT in encodings,
        sampleRates = rates.toIntArray(),
        channelCounts = channels.toIntArray(),
        systemDefaultRate = defaultRate,
        activeUsb = activeUsb,
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.dsdFallbackReasonText(reason: DsdModeDecision?): String = when (reason) {
    DsdBlockReason.DSP_ACTIVE -> getString(R.string.audio_dsd_fallback_dsp)
    DsdBlockReason.SPEED_NOT_UNITY -> getString(R.string.audio_dsd_fallback_speed)
    DsdBlockReason.SW_VOLUME -> getString(R.string.audio_dsd_fallback_volume)
    DsdBlockReason.UNCONFIRMED -> getString(R.string.audio_dsd_unconfirmed)
    DsdBlockReason.OPEN_FAILED -> getString(R.string.audio_dsd_open_failed)
    else -> getString(R.string.audio_dsd_fallback_generic)
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.pcmDescription(encoding: Int, rate: Int, channels: Int): String =
    "${pcmLabel(encoding) ?: "PCM"} · ${khz(rate)} kHz · ${channelLayoutLabel(channels)}"

@androidx.annotation.OptIn(UnstableApi::class)
private fun pcmLabel(encoding: Int): String? = if (encoding == C.ENCODING_PCM_FLOAT) "Float32"
    else AudioSpecification.pcmDepth(encoding).takeIf { it > 0 }?.let { "$it bit" }

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.decodedDescription(decoded: Format, bitRate: Int): String =
    if (bitRate > 0) {
        "${dsdRateLabel(bitRate)} · 1 bit · ${mhz(bitRate)} MHz · ${channelLayoutLabel(decoded.channelCount)}"
    } else pcmDescription(decoded.pcmEncoding, decoded.sampleRate, decoded.channelCount)

@androidx.annotation.OptIn(UnstableApi::class)
private fun Context.pcmProcessing(
    decoded: Format,
    dsdLabel: String?,
    rate: Int,
    channels: Int,
    preset: AudioEffects.Preset?,
    speed: Float,
    gain: String?,
) = buildList {
    if (dsdLabel != null) add(getString(R.string.audio_dsd_to_pcm, dsdLabel))
    else if (decoded.sampleRate != rate) add("${khz(decoded.sampleRate)} → ${khz(rate)} kHz")
    if (decoded.channelCount != channels) add("${channelLayoutLabel(decoded.channelCount)} → ${channelLayoutLabel(channels)}")
    if (preset == null) add(getString(R.string.audio_pcm_effects_pending))
    if (preset != null && preset.equalizer.active) add(
        if (preset.id == SoundTuning.MANUAL) getString(R.string.dsp_eq)
        else getString(R.string.audio_pcm_eq_preset, getString(preset.label)),
    )
    if (preset?.concert == true) add(getString(R.string.dsp_hall))
    if (speed != 1f) add("${speed}×")
    if (gain != null) add(gain)
}.joinToString(" · ")

@androidx.annotation.OptIn(UnstableApi::class)
private fun AudioTrack.outputSignal(
    context: Context,
    decoded: Format,
    key: PlaybackSignalKey?,
    routes: List<AudioDeviceInfo>,
    activeUsb: UsbPcmMixer.Selection?,
    preset: AudioEffects.Preset?,
    speed: Float,
    volume: Float,
    dsdBitRate: Int = 0,
    routed: Boolean = routes.isNotEmpty(),
): OutputSignal {
    val dsdLabel = if (dsdBitRate > 0) dsdRateLabel(dsdBitRate) else null
    val gain = if (volume != 1f) "${context.getString(R.string.audio_pcm_gain)} ${(volume * 100).toInt()}%" else null
    val processing = context.pcmProcessing(decoded, dsdLabel, sampleRate, channelCount, preset, speed, gain)
    val matched = dsdLabel == null && activeUsb?.bitPerfect == true && processing.isEmpty()
    val bluetooth = routes.any { isBluetoothAudioOutputDevice(it.type) }
    val status = when {
        matched -> context.getString(R.string.audio_pcm_strict)
        activeUsb != null -> context.getString(R.string.audio_pcm_usb)
        bluetooth -> context.getString(R.string.audio_pcm_bt_output)
        else -> context.getString(R.string.audio_pcm_system)
    }
    val notice = when {
        bluetooth -> context.getString(R.string.audio_pcm_bt_conversion)
        activeUsb != null && !matched -> context.getString(R.string.audio_pcm_usb_detail)
        else -> ""
    }
    val labels = routes.map { it.label(context) }
    val device = routes.singleOrNull()
    return OutputSignal(
        decoded = context.decodedDescription(decoded, dsdBitRate),
        processing = processing.ifEmpty { context.getString(R.string.audio_pcm_bypass) },
        output = context.pcmDescription(audioFormat, sampleRate, channelCount),
        device = labels.joinToString(" + ").ifEmpty { context.getString(R.string.audio_pcm_waiting) },
        status = status,
        key = key,
        bluetoothDeviceKey = BluetoothPlaybackCodecs.keyForRoute(device),
        routed = routed,
        routeType = device?.type,
        usbDeviceId = device?.takeIf { it.isUsbOutput() && playState == AudioTrack.PLAYSTATE_PLAYING }?.id,
        notice = notice,
        deviceDetail = endpointDeviceDetail(context, device, activeUsb),
    )
}

internal fun AudioDeviceInfo.isUsbOutput() =
    type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET

private fun AudioDeviceInfo.isWiredOutput() =
    type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_WIRED_HEADSET

private fun AudioDeviceInfo.label(context: Context): String {
    val category = when {
        isBluetoothAudioOutputDevice(type) -> context.getString(R.string.audio_pcm_bt)
        isWiredOutput() -> context.getString(R.string.audio_pcm_wired)
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> context.getString(R.string.audio_pcm_speaker)
        isUsbOutput() -> "USB"
        else -> context.getString(R.string.audio_pcm_other)
    }
    val name = productName.toString().trim()
    return if (name.isEmpty() || name.equals(category, ignoreCase = true)) category else "$category · $name"
}

/** 记录 AudioTrack 实际输出。新建音轨时的系统偏好不能替代观察结果。 */
internal class AndroidTrackRoute {
    private class Observation(val deviceId: Int?, val connection: UsbDirectOutput.Endpoint?)

    private var observed: Observation? = null
    private var configured: Observation? = null
    val changed get() = observed?.deviceId != configured?.deviceId ||
        observed?.connection?.let { it !== configured?.connection } == true
    var wired: Boolean? = null
        private set

    fun observe(deviceId: Int?, wired: Boolean, connection: UsbDirectOutput.Endpoint? = null) {
        this.wired = wired
        val routed = Observation(deviceId, connection)
        if (observed == null) configured = routed
        observed = routed
    }

    fun configure() { configured = observed }

    fun reset() {
        observed = null
        configured = null
        wired = null
    }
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
    private fun supportsWiredHifi(rate: Int) = hasHisenseHifi && rate in 88_200..192_000

    fun prefersWiredHifi(rate: Int): Boolean {
        if (!supportsWiredHifi(rate)) return false
        androidRoute.wired?.let { return it }
        val devices = context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?: return false
        return devices.any(AudioDeviceInfo::isWiredOutput) &&
            devices.none { it.isUsbOutput() || isBluetoothAudioOutputDevice(it.type) }
    }

    fun waitsForWiredRelease(): Boolean = (handle as? AudioTrackHandle)?.let {
        usesWiredBuffer || prefersWiredHifi(it.sampleRate)
    } == true

    private fun wiredBufferChanged(): Boolean {
        if (!hasHisenseHifi) return false
        val track = handle as? AudioTrackHandle ?: return false
        val wired = androidRoute.wired ?: return false
        return supportsWiredHifi(track.sampleRate) && usesWiredBuffer != wired
    }

    private val mixer = UsbPcmMixer(context)
    private var handle: ActiveAudioHandle? = null
    private var usbExclusiveGeneration = UsbExclusiveAudio.state.value.generation
    private val selection get() = mixer.selection
    private var lastRoutes: List<AudioDeviceInfo> = emptyList()
    val hasUsbPreference get() = selection != null
    private val androidRoute = AndroidTrackRoute()
    private var usesWiredBuffer = false
    private val bypassedEffects = AudioEffects.preset(AudioEffects.OFF)
    private var appliedEffects: AudioEffects.Preset? = bypassedEffects
    private var decodedFormat: Format? = null
    private var key: PlaybackSignalKey? = null
    private var canBypass = false
    private var sourceEncoding = C.ENCODING_INVALID
    private var dsdBitRate = 0
    private var dsdDecision: DsdModeDecision? = null
    val direct get() = selection?.bitPerfect == true
    var volume = 1f
        set(value) {
            if (value == field) return
            field = value
            refresh()
        }
    private var speed = 1f
    fun updateProcessing() {
        if (direct || dsdDecision is DsdCarrier) return
        val preset = effects.renderedPreset
        if (appliedEffects !== preset) {
            appliedEffects = preset
            refresh()
        }
    }

    fun updateDsdState(bitRate: Int, decision: DsdModeDecision?) {
        dsdBitRate = bitRate
        dsdDecision = decision
        refresh()
    }

    fun needsReopen(canBypass: Boolean, encoding: Int) =
        androidRoute.changed || wiredBufferChanged() ||
            usbExclusiveGeneration != UsbExclusiveAudio.state.value.generation ||
            (handle is AudioTrackHandle && mixer.needsReopen(canBypass, encoding))

    fun configure(
        config: PlaybackInput,
        speed: Float,
        canBypass: Boolean,
        sourceEncoding: Int,
        dsdBitRate: Int = 0,
        dsdDecision: DsdModeDecision?,
        usbGeneration: Long,
    ) {
        this.speed = speed
        this.canBypass = canBypass
        this.sourceEncoding = sourceEncoding
        this.dsdBitRate = dsdBitRate
        this.dsdDecision = dsdDecision
        androidRoute.configure()
        usbExclusiveGeneration = usbGeneration
        decodedFormat = config.format
        key = config.key
        appliedEffects = if (direct || dsdDecision is DsdCarrier) bypassedEffects else null
        refresh()
    }

    fun <T : Any> openAndroid(config: AudioOutputProvider.OutputConfig, create: () -> T): T {
        val decoded = checkNotNull(decodedFormat)
        val exact = decoded.sampleRate == config.sampleRate && decoded.channelCount == Integer.bitCount(config.channelMask)
        return mixer.open(config, exact, canBypass && sourceEncoding == config.encoding, create).also {
            if (direct) appliedEffects = bypassedEffects
        }
    }

    fun watchAndroidOutput(handler: Handler) = mixer.watchOutput(handler, ::refresh)

    fun clearPreference() = mixer.clear()

    fun release() = mixer.release()

    fun attach(handle: ActiveAudioHandle, usesWiredBuffer: Boolean = false) {
        if (handle is UsbAudioHandle) {
            clearPreference()
            androidRoute.reset()
        }
        this.usesWiredBuffer = usesWiredBuffer
        this.handle = handle
        lastRoutes = emptyList()
        refresh()
    }

    fun detach() {
        clearPreference()
        handle = null
        lastRoutes = emptyList()
        publish(null)
    }

    fun refresh() {
        when (val active = handle) {
            is AudioTrackHandle -> refreshAndroid(active.track)
            is UsbAudioHandle -> refreshUsbExclusive(active.output)
            null -> Unit
        }
    }

    private fun refreshAndroid(value: AudioTrack) {
        val decoded = decodedFormat ?: return
        val liveDevices = value.activeRoutes()
        val device = liveDevices.singleOrNull()
        val liveUsb = device?.takeIf { it.isUsbOutput() }
        if (liveDevices.isNotEmpty()) {
            androidRoute.observe(liveUsb?.id, device?.isWiredOutput() == true, liveUsb?.let(mixer::observedConnection))
            lastRoutes = liveDevices
        }
        val displayDevices = if (value.playState == AudioTrack.PLAYSTATE_PAUSED) lastRoutes else liveDevices
        val activeUsb = selection?.takeIf { it.deviceId == liveUsb?.id && mixer.isActive(value, it) }
        publish(
            value.outputSignal(
                context, decoded, key, displayDevices, activeUsb,
                appliedEffects, speed, volume, dsdBitRate,
                routed = liveDevices.isNotEmpty(),
            ),
        )
    }

    private fun refreshUsbExclusive(output: UsbDirectAudioOutput) {
        val decoded = decodedFormat ?: return
        val bridge = output.bridge
        val state = UsbExclusiveAudio.state.value
        if (!state.enabled || state.generation != usbExclusiveGeneration || bridge.isClosed || output.failed) return
        val rate = bridge.sampleRate
        val alt = bridge.alt
        val mode = bridge.dsdMode
        val channels = context.channelLayoutLabel(alt.channels)
        val bitRate = dsdBitRate
        val label = if (bitRate > 0) dsdRateLabel(bitRate) else null
        val volume = state.volume
        val hw = volume.hardware
        val volumeNotice = when {
            hw.muted -> context.getString(R.string.audio_pcm_usb_exclusive_hw_vol_muted)
            volume.gainQ15 == 0 -> context.getString(R.string.usb_exclusive_volume_muted)
            !hw.supported -> context.getString(R.string.audio_pcm_usb_exclusive_no_hw_vol)
            else -> context.getString(R.string.audio_pcm_usb_exclusive_hw_vol, String.format(Locale.ROOT, "%.1f", hw.currentDbQ8 / 256.0))
        }
        val status: String
        val processing: String
        val format: String
        when {
            mode.isNative && label != null -> {
                status = context.getString(R.string.audio_dsd_usb_native, label, bridge.uacVersion)
                processing = context.getString(R.string.audio_dsd_bypass)
                format = context.getString(R.string.audio_dsd_output_native, label, mhz(bitRate), mode.layout, channels)
            }
            mode.isDoP && label != null -> {
                status = context.getString(R.string.audio_dsd_usb_dop, label, bridge.uacVersion)
                processing = context.getString(R.string.audio_dsd_dop_pack)
                format = context.getString(R.string.audio_dsd_output_dop, alt.bitResolution, khz(rate), label, channels)
            }
            else -> {
                val gain = if (volume.gainQ15 == UsbAppliedVolume.UNITY_GAIN_Q15) null else volume.softwareDb?.let {
                    context.getString(R.string.audio_usb_software_gain, String.format(Locale.ROOT, "%.1f", it))
                }
                status = context.getString(R.string.audio_pcm_usb_exclusive, bridge.uacVersion)
                processing = context.pcmProcessing(decoded, label, rate, alt.channels, appliedEffects, speed, gain)
                    .ifEmpty { context.getString(R.string.audio_pcm_bypass) }
                val bits = if (alt.bitResolution == alt.subslotSize * 8) alt.bitResolution.toString()
                    else "${alt.bitResolution}/${alt.subslotSize * 8}"
                format = "$bits bit · ${khz(rate)} kHz · $channels"
            }
        }
        val notice = if (label != null && !mode.isDirect) {
            "$volumeNotice · ${context.dsdFallbackReasonText(dsdDecision)}"
        } else volumeNotice
        val playing = output.isPlaying
        val signal = OutputSignal(
            decoded = context.decodedDescription(decoded, bitRate),
            processing = processing,
            output = format,
            device = "USB · ${bridge.deviceName}",
            status = status,
            key = key,
            routed = playing,
            notice = notice,
            routeType = AudioDeviceInfo.TYPE_USB_DEVICE,
            usbExclusive = true,
            usbGeneration = state.generation,
            dsdBitRate = bitRate,
            deviceDetail = formatUsbExclusiveEndpointDetail(
                context, bridge.uacVersion, rate, if (playing) bridge.readbackRate else 0, alt.syncType,
                bridge.supportedBitDepths, bridge.supportedRates,
            ),
        )
        publish(signal)
    }
}
