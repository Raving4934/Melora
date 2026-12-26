package com.leyu.melora.playback.usb

import com.leyu.melora.playback.PCM_PROCESSING_RATES
import com.leyu.melora.playback.canDecimatePcm
import com.leyu.melora.playback.local.isValidDsdByteRate
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class UsbSyncType(val code: Int) {
    NONE(0),
    ASYNC(1),
    ADAPTIVE(2),
    SYNC(3);

    companion object {
        fun fromCode(code: Int): UsbSyncType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

internal object UsbFormatFlags {
    const val PCM = 1 shl 0
    const val FLOAT = 1 shl 1
    const val RAW_DATA = 1 shl 2
}

internal data class UsbAudioAltSetting(
    val ifaceNum: Int,
    val altSetting: Int,
    val uacVersion: Int,
    val formatFlags: Int,
    val channels: Int,
    val subslotSize: Int,
    val bitResolution: Int,
    val epAddr: Int,
    val syncType: UsbSyncType,
    val maxPacketSize: Int,
    val interval: Int,
    val fbEpAddr: Int = 0,
    val fbMaxPacketSize: Int = 0,
    val discreteRates: IntArray = IntArray(0),
) {
    val isPcm: Boolean get() = (formatFlags and UsbFormatFlags.PCM) != 0
    val isIntegerPcm: Boolean get() = isPcm && subslotSize in 2..4 && bitResolution in 1..subslotSize * 8

    fun declaredRates(clockRates: IntArray) = if (uacVersion == 2) clockRates else discreteRates

    /** Exact peak packet size check without spurious +1 for rates divisible by pps (e.g. 384k / 8k = 48). */
    fun supportsPacketRate(sampleRate: Int, isHighSpeed: Boolean): Boolean {
        if (sampleRate <= 0 || channels <= 0 || subslotSize <= 0 || maxPacketSize <= 0) return false
        val safeInterval = interval.coerceIn(1, 4)
        val pps = (if (isHighSpeed) 8000 else 1000) ushr (safeInterval - 1)
        if (pps <= 0) return false
        val peakFrames = (sampleRate / pps) + if (sampleRate % pps != 0) 1 else 0
        val peakBytes = peakFrames.toLong() * channels.toLong() * subslotSize.toLong()
        return peakBytes <= maxPacketSize.toLong()
    }

    override fun equals(other: Any?): Boolean = other is UsbAudioAltSetting &&
        ifaceNum == other.ifaceNum && altSetting == other.altSetting && uacVersion == other.uacVersion &&
        formatFlags == other.formatFlags && channels == other.channels && subslotSize == other.subslotSize &&
        bitResolution == other.bitResolution && epAddr == other.epAddr && syncType == other.syncType &&
        maxPacketSize == other.maxPacketSize && interval == other.interval && fbEpAddr == other.fbEpAddr &&
        fbMaxPacketSize == other.fbMaxPacketSize && discreteRates.contentEquals(other.discreteRates)

    override fun hashCode(): Int {
        var result = ifaceNum
        result = 31 * result + altSetting
        result = 31 * result + epAddr
        result = 31 * result + maxPacketSize
        result = 31 * result + discreteRates.contentHashCode()
        return result
    }
}

internal data class UsbAudioDescriptor(
    val uacVersion: Int,
    val vendorId: Int,
    val productId: Int,
    val acIface: Int,
    val asOutIface: Int,
    val clockId: Int,
    val featureId: Int,
    val masterFeatureFlags: Int,
    val ch1FeatureFlags: Int,
    val alts: List<UsbAudioAltSetting>,
) {
    /** Exact depth first, then minimal lossless widening, then highest supported <= preferred. */
    fun selectBestPcmAlt(
        clockRates: IntArray,
        sampleRate: Int,
        preferredBits: Int,
        channels: Int,
        isHighSpeed: Boolean,
    ): UsbAudioAltSetting? {
        if (sampleRate <= 0 || channels <= 0) return null
        var exact: UsbAudioAltSetting? = null
        var widen: UsbAudioAltSetting? = null
        var fallback: UsbAudioAltSetting? = null
        for (alt in alts) {
            if (!alt.isIntegerPcm || alt.channels != channels) continue
            if (sampleRate !in alt.declaredRates(clockRates) || !alt.supportsPacketRate(sampleRate, isHighSpeed)) continue
            when {
                alt.bitResolution == preferredBits -> {
                    if (exact == null || alt.subslotSize < exact.subslotSize) exact = alt
                }
                alt.bitResolution > preferredBits -> {
                    if (widen == null || alt.bitResolution < widen.bitResolution) widen = alt
                }
                else -> {
                    if (fallback == null || alt.bitResolution > fallback.bitResolution) fallback = alt
                }
            }
        }
        return exact ?: widen ?: fallback
    }

    /** 先保持声道数和源采样率，再尝试同族整数变换，最后跨族重采样。 */
    fun pcmCandidates(
        clockRates: IntArray,
        isHighSpeed: Boolean,
        sourceRate: Int,
        preferredBits: Int,
        channels: Int,
    ): Sequence<Pair<UsbAudioAltSetting, Int>> = sequence {
        if (sourceRate <= 0 || channels !in 1..8) return@sequence
        val channelOptions = if (channels == 1) intArrayOf(1, 2) else intArrayOf(channels)
        for (count in channelOptions) {
            val rates = supportedPcmRates(clockRates, isHighSpeed, count)
                .filter { it in PCM_PROCESSING_RATES }
                .sortedWith(compareBy<Int> {
                    when {
                        it == sourceRate -> 0
                        it >= 44_100 && canDecimatePcm(sourceRate, it) -> 1
                        it % sourceRate == 0 -> 2
                        sourceRate % it == 0 -> 3
                        it > sourceRate -> 4
                        else -> 5
                    }
                }.thenBy { if (it < sourceRate) -it else it })
            for (rate in rates) {
                val alt = selectBestPcmAlt(clockRates, rate, preferredBits, count, isHighSpeed) ?: continue
                yield(alt to rate)
            }
        }
    }

    fun supportedPcmRates(clockRates: IntArray, isHighSpeed: Boolean, channels: Int? = null): IntArray {
        val result = sortedSetOf<Int>()
        for (alt in alts) {
            if (!alt.isIntegerPcm || (channels != null && alt.channels != channels)) continue
            for (rate in alt.declaredRates(clockRates)) {
                if (rate > 0 && alt.supportsPacketRate(rate, isHighSpeed)) {
                    result.add(rate)
                }
            }
        }
        return result.toIntArray()
    }

    fun supportedPcmBitDepths(): IntArray = alts
        .asSequence()
        .filter { it.isIntegerPcm }
        .map { it.bitResolution }
        .distinct()
        .sorted()
        .toList()
        .toIntArray()

    // 这里只验证传输容量。PCM 载波和 RAW_DATA 均不能证明接收端会按特定 DSD 布局解包。
    fun dsdCandidates(bitRate: Int, clockRates: IntArray, isHighSpeed: Boolean): List<DsdCarrier> {
        if (bitRate % 8 != 0 || !isValidDsdByteRate(bitRate / 8)) return emptyList()
        fun UsbAudioAltSetting.fits(rate: Int) = channels == 2 && rate in declaredRates(clockRates) &&
            supportsPacketRate(rate, isHighSpeed)
        val dopRate = bitRate / 16
        val nativeRate = bitRate / 32
        val pcm = alts.filter {
            it.formatFlags == UsbFormatFlags.PCM && it.isIntegerPcm && it.bitResolution >= 24 && it.fits(dopRate)
        }.minByOrNull { it.subslotSize }
        val raw = alts.firstOrNull {
            it.formatFlags == UsbFormatFlags.RAW_DATA && it.subslotSize == 4 && it.bitResolution == 32 && it.fits(nativeRate)
        }
        return buildList {
            if (pcm != null) {
                val mode = if (pcm.subslotSize == 3) DsdOutputMode.DOP_S24_3LE else DsdOutputMode.DOP_S32_LE
                add(DsdCarrier(mode, pcm, dopRate))
            }
            if (raw != null) {
                add(DsdCarrier(DsdOutputMode.NATIVE_U32_BE, raw, nativeRate))
                add(DsdCarrier(DsdOutputMode.NATIVE_U32_LE, raw, nativeRate))
            }
        }
    }
}

internal data class SystemVolume(val step: Int, val min: Int, val max: Int, val muted: Boolean) {
    val fraction get() = (step - min).toFloat() / (max - min)

    // 接管时系统音量可能跳到扬声器档位。只更新参照档，静音必须立即生效。
    fun usbFraction(user: Float, previous: Int?, rebase: Boolean): Float? = when {
        muted -> user
        rebase -> null
        previous == null -> fraction
        step == previous && user > 0f -> user
        step < previous && fraction > user -> (user - 1f / (max - min)).coerceAtLeast(0f)
        step > previous && fraction < user -> (user + 1f / (max - min)).coerceAtMost(1f)
        else -> fraction
    }
}

internal data class UsbVolumeRequest(val fraction: Float, val muted: Boolean, val playerGain: Float) {
    val silent get() = muted || fraction <= 0f || playerGain <= 0f
    val gainQ15 get() = perceptualVolumeToGainQ15(fraction, muted, playerGain)
}

internal data class UsbAppliedVolume(
    val hardware: UsbHardwareVolume = UsbHardwareVolume.UNSUPPORTED,
    val gainQ15: Int = 0,
) {
    // 硬件命令尚在排队时，新流和已缓存帧也必须遵守静音及音频焦点降幅。
    fun pendingGain(request: UsbVolumeRequest): Int = when {
        request.silent -> 0
        !hardware.supported -> request.gainQ15
        else -> minOf(gainQ15, (request.playerGain * UNITY_GAIN_Q15).roundToInt())
    }

    val allowsDirectDsd get() = hardware.supported || gainQ15 == UNITY_GAIN_Q15
    val softwareDb get() = if (gainQ15 > 0) 20.0 * log10(gainQ15.toDouble() / UNITY_GAIN_Q15) else null

    companion object {
        const val UNITY_GAIN_Q15 = 32_768
    }
}

internal data class UsbHardwareVolume(
    val supported: Boolean,
    val channel: Int,
    val currentDbQ8: Int,
    val minDbQ8: Int,
    val maxDbQ8: Int,
    val stepDbQ8: Int,
    val muteChannel: Int = -1,
) {
    val muted get() = muteChannel >= 0

    fun fractionToDbQ8(fraction: Float, playerGain: Float = 1f): Int {
        if (!supported || maxDbQ8 <= minDbQ8) return currentDbQ8
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped <= 0f || playerGain <= 0f) return minDbQ8
        val maxDb = maxDbQ8 / 256.0
        val minDb = minDbQ8 / 256.0
        val effectiveSpanDb = minOf(64.0, maxDb - minDb)
        val baseDb = if (clamped >= 1f) maxDb else maxDb - effectiveSpanDb * (1.0 - clamped.toDouble())
        val duckDb = if (playerGain >= 1f) 0.0 else 20.0 * log10(playerGain.toDouble())
        val raw = (baseDb + duckDb) * 256.0
        val bounded = raw.coerceIn(minDbQ8.toDouble(), maxDbQ8.toDouble())
        val step = stepDbQ8.coerceAtLeast(1)
        val steps = ((bounded - minDbQ8) / step).roundToInt()
        return (minDbQ8 + steps * step).coerceIn(minDbQ8, maxDbQ8)
    }

    companion object {
        val UNSUPPORTED = UsbHardwareVolume(
            supported = false,
            channel = 0,
            currentDbQ8 = 0,
            minDbQ8 = 0,
            maxDbQ8 = 0,
            stepDbQ8 = 0,
        )
    }
}

internal enum class DsdOutputMode(val code: Int, val layout: String) {
    PCM_FALLBACK(0, "PCM"),
    DOP_S24_3LE(1, "DoP"),
    DOP_S32_LE(2, "DoP"),
    NATIVE_U32_BE(3, "Native DSD · U32 BE"),
    NATIVE_U32_LE(4, "Native DSD · U32 LE");

    val isDirect: Boolean get() = this != PCM_FALLBACK
    val isNative: Boolean get() = this == NATIVE_U32_BE || this == NATIVE_U32_LE
    val isDoP: Boolean get() = this == DOP_S24_3LE || this == DOP_S32_LE
}

// 只在本次会话内持有用户确认的那一个接口与字节布局。回退原因不携带可开流参数。
internal sealed interface DsdModeDecision

internal class DsdCarrier(
    val mode: DsdOutputMode,
    val alt: UsbAudioAltSetting,
    val usbSampleRate: Int,
) : DsdModeDecision {
    val bitRate get() = usbSampleRate * if (mode.isNative) 32 else 16
}

internal enum class DsdBlockReason : DsdModeDecision {
    NOT_EXCLUSIVE_USB, DSP_ACTIVE, SPEED_NOT_UNITY, SW_VOLUME, UNSUPPORTED_CHANNELS, INVALID_RATE,
    UNCONFIRMED, OPEN_FAILED,
}

internal fun perceptualVolumeToGainQ15(
    userFraction: Float,
    muted: Boolean,
    playerGain: Float = 1f,
): Int {
    val clamped = userFraction.coerceIn(0f, 1f)
    val gain = playerGain.coerceIn(0f, 1f)
    if (muted || clamped <= 0f || gain <= 0f) return 0
    if (clamped == 1f && gain == 1f) return UsbAppliedVolume.UNITY_GAIN_Q15
    val linear = 10.0.pow(-3.0 * (1.0 - clamped)) * gain
    return (linear * UsbAppliedVolume.UNITY_GAIN_Q15).roundToInt().coerceIn(0, UsbAppliedVolume.UNITY_GAIN_Q15)
}

internal fun dsdRateLabel(dsdBitRate: Int): String = when {
    dsdBitRate > 0 && dsdBitRate % 44_100 == 0 -> "DSD${dsdBitRate / 44_100}"
    dsdBitRate > 0 && dsdBitRate % 48_000 == 0 -> "DSD${dsdBitRate / 48_000} (48k)"
    else -> "DSD"
}

internal fun selectDsdOutputMode(
    dsdBitRate: Int,
    channels: Int,
    exclusiveUsbActive: Boolean,
    dspOrEqActive: Boolean,
    speedIsUnity: Boolean,
    swVolumeIsUnity: Boolean,
    confirmed: DsdCarrier?,
): DsdModeDecision = when {
    !exclusiveUsbActive -> DsdBlockReason.NOT_EXCLUSIVE_USB
    channels != 2 -> DsdBlockReason.UNSUPPORTED_CHANNELS
    dsdBitRate % 8 != 0 || !isValidDsdByteRate(dsdBitRate / 8) -> DsdBlockReason.INVALID_RATE
    confirmed == null || confirmed.bitRate != dsdBitRate -> DsdBlockReason.UNCONFIRMED
    dspOrEqActive -> DsdBlockReason.DSP_ACTIVE
    !speedIsUnity -> DsdBlockReason.SPEED_NOT_UNITY
    !swVolumeIsUnity -> DsdBlockReason.SW_VOLUME
    else -> confirmed
}

internal data class UsbStreamStats(
    val framesWritten: Long,
    val framesPlayed: Long,
    val urbCompleted: Long,
    val urbErrors: Long,
    val pktErrors: Long,
    val underruns: Long,
    val readbackRate: Int,
    val lastErrno: Int,
    val bufferCapacityFrames: Long,
    val bufferedFrames: Long,
)
