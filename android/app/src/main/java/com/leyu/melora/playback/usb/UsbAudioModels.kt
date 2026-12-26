package com.leyu.melora.playback.usb

import com.leyu.melora.playback.PCM_PROCESSING_RATES
import com.leyu.melora.playback.canDecimatePcm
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
    val isRawData: Boolean get() = (formatFlags and UsbFormatFlags.RAW_DATA) != 0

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
            val rateOk = if (alt.uacVersion == 2) sampleRate in clockRates else sampleRate in alt.discreteRates
            if (!rateOk || !alt.supportsPacketRate(sampleRate, isHighSpeed)) continue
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
            val candidates = if (alt.uacVersion == 2) clockRates else alt.discreteRates
            for (rate in candidates) {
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

    fun supportsDirectDsd(clockRates: IntArray, isHighSpeed: Boolean): Boolean {
        val nativeRates = intArrayOf(88_200, 96_000, 176_400, 192_000, 352_800, 384_000)
        val dopRates = intArrayOf(176_400, 192_000, 352_800, 384_000)
        for (alt in alts) {
            if (alt.channels != 2) continue
            val candidates = if (alt.uacVersion == 2) clockRates else alt.discreteRates
            if (alt.isRawData && alt.subslotSize == 4) {
                if (nativeRates.any { it in candidates && alt.supportsPacketRate(it, isHighSpeed) }) return true
            }
            if (alt.isPcm && alt.bitResolution >= 24 && alt.subslotSize in 3..4) {
                if (dopRates.any { it in candidates && alt.supportsPacketRate(it, isHighSpeed) }) return true
            }
        }
        return false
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
    val muted: Boolean,
) {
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
            muted = false,
        )
    }
}

internal enum class DsdOutputMode(val code: Int) {
    PCM_FALLBACK(0),
    DOP_S24_3LE(1),
    DOP_S32_LE(2),
    NATIVE_U32_BE(3),
    NATIVE_U32_LE(4);

    val isDirect: Boolean get() = this != PCM_FALLBACK
    val isNative: Boolean get() = this == NATIVE_U32_BE || this == NATIVE_U32_LE
    val isDoP: Boolean get() = this == DOP_S24_3LE || this == DOP_S32_LE
    val subslotSize: Int
        get() = when (this) {
            DOP_S24_3LE -> 3
            DOP_S32_LE, NATIVE_U32_BE, NATIVE_U32_LE -> 4
            PCM_FALLBACK -> 0
        }

    companion object {
        fun fromCode(code: Int): DsdOutputMode = entries.firstOrNull { it.code == code } ?: PCM_FALLBACK
    }
}

internal enum class DsdBlockReason(val code: Int) {
    OK(0),
    NOT_EXCLUSIVE_USB(1),
    DSP_ACTIVE(2),
    SPEED_NOT_UNITY(3),
    SW_VOLUME(4),
    UNSUPPORTED_CHANNELS(5),
    INVALID_RATE(6),
    NO_DAC_SUPPORT(7);

    companion object {
        fun fromCode(code: Int): DsdBlockReason = entries.firstOrNull { it.code == code } ?: NO_DAC_SUPPORT
    }
}

internal data class DsdModeDecision(
    val mode: DsdOutputMode,
    val reason: DsdBlockReason,
    val altIndex: Int = -1,
    val usbSampleRate: Int = 0,
    val subslotSize: Int = 0,
)

internal fun isValidDsdBitRate(rate: Int): Boolean {
    if (rate <= 0) return false
    for (base in intArrayOf(44_100, 48_000)) {
        var mult = 64
        while (mult <= 1024) {
            if (rate == base * mult) return true
            mult *= 2
        }
    }
    return false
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

/** 1:1 mirror of native dsd_select_output_mode: hard safety gate + Native DSD / DoP v1.1 selection. */
internal fun selectDsdOutputMode(
    dsdBitRate: Int,
    channels: Int,
    exclusiveUsbActive: Boolean,
    dspOrEqActive: Boolean,
    speedIsUnity: Boolean,
    swVolumeIsUnity: Boolean,
    dac: UsbAudioDescriptor?,
    clockRates: IntArray,
    isHighSpeed: Boolean,
    allowNativeDsd: Boolean = true,
    preferU32Le: Boolean = false,
): DsdModeDecision {
    fun blocked(reason: DsdBlockReason) = DsdModeDecision(DsdOutputMode.PCM_FALLBACK, reason)
    if (dac == null) return blocked(DsdBlockReason.NO_DAC_SUPPORT)
    if (!exclusiveUsbActive) return blocked(DsdBlockReason.NOT_EXCLUSIVE_USB)
    if (dspOrEqActive) return blocked(DsdBlockReason.DSP_ACTIVE)
    if (!speedIsUnity) return blocked(DsdBlockReason.SPEED_NOT_UNITY)
    if (!swVolumeIsUnity) return blocked(DsdBlockReason.SW_VOLUME)
    if (channels != 2) return blocked(DsdBlockReason.UNSUPPORTED_CHANNELS)
    if (!isValidDsdBitRate(dsdBitRate)) return blocked(DsdBlockReason.INVALID_RATE)

    fun rateSupported(alt: UsbAudioAltSetting, target: Int): Boolean =
        if (alt.uacVersion == 2) target in clockRates else target in alt.discreteRates

    if (allowNativeDsd) {
        val nativeRate = dsdBitRate / 32
        dac.alts.forEachIndexed { index, alt ->
            if (alt.isRawData && alt.channels == 2 && alt.subslotSize == 4 &&
                rateSupported(alt, nativeRate) && alt.supportsPacketRate(nativeRate, isHighSpeed)
            ) {
                val mode = if (preferU32Le) DsdOutputMode.NATIVE_U32_LE else DsdOutputMode.NATIVE_U32_BE
                return DsdModeDecision(mode, DsdBlockReason.OK, index, nativeRate, 4)
            }
        }
    }

    val dopRate = dsdBitRate / 16
    var bestS24 = -1
    var bestS32 = -1
    dac.alts.forEachIndexed { index, alt ->
        if (alt.isPcm && alt.channels == 2 && alt.bitResolution >= 24 &&
            alt.subslotSize in 3..4 &&
            rateSupported(alt, dopRate) && alt.supportsPacketRate(dopRate, isHighSpeed)
        ) {
            if (alt.subslotSize == 3 && bestS24 < 0) bestS24 = index
            if (alt.subslotSize == 4 && bestS32 < 0) bestS32 = index
        }
    }
    if (bestS24 >= 0) {
        return DsdModeDecision(DsdOutputMode.DOP_S24_3LE, DsdBlockReason.OK, bestS24, dopRate, 3)
    }
    if (bestS32 >= 0) {
        return DsdModeDecision(DsdOutputMode.DOP_S32_LE, DsdBlockReason.OK, bestS32, dopRate, 4)
    }
    return blocked(DsdBlockReason.NO_DAC_SUPPORT)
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
