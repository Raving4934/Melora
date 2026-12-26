package com.leyu.melora.playback.usb

import java.nio.ByteBuffer

internal object NativeUsbAudio {
    private const val ALT_ENTRY_INTS = 13
    private const val STATS_LONGS = 10

    init {
        System.loadLibrary("melora_usb_audio")
    }

    external fun nativeParseHeader(rawDesc: ByteArray): IntArray?
    external fun nativeParseAlts(rawDesc: ByteArray): IntArray?
    external fun nativeParseAltRates(rawDesc: ByteArray, altIndex: Int): IntArray
    external fun nativeGetBusSpeed(fd: Int): Int
    external fun nativeQueryClockRates(fd: Int, acIface: Int, clockId: Int): IntArray
    external fun nativeQueryVolume(fd: Int, uacVersion: Int, acIface: Int, featureId: Int): IntArray
    external fun nativeSetVolume(
        fd: Int,
        uacVersion: Int,
        acIface: Int,
        featureId: Int,
        channel: Int,
        volQ8: Int,
        stereo: Boolean,
    ): Boolean

    external fun nativeSetMute(
        fd: Int,
        uacVersion: Int,
        acIface: Int,
        featureId: Int,
        channel: Int,
        muted: Boolean,
        stereo: Boolean = false,
    ): Boolean

    external fun nativeRebindKernelDriver(fd: Int, iface: Int): Int

    external fun nativeOpenStream(
        fd: Int,
        uacVersion: Int,
        acIface: Int,
        asIface: Int,
        altSetting: Int,
        clockId: Int,
        epAddr: Int,
        epMps: Int,
        epInterval: Int,
        fbEpAddr: Int,
        fbMps: Int,
        channels: Int,
        subslotSize: Int,
        sampleRate: Int,
        ringBytes: Int,
        dsdMode: Int = 0,
    ): Long

    external fun nativeStartStream(handle: Long): Boolean
    external fun nativePauseStream(handle: Long)
    external fun nativeSetSoftwareGain(handle: Long, gainQ15: Int)
    external fun nativeWrite(handle: Long, buffer: ByteBuffer, offset: Int, length: Int): Int
    external fun nativeSignalEndOfStream(handle: Long)
    external fun nativeFlush(handle: Long)
    external fun nativeGetStats(handle: Long, out: LongArray): Boolean
    // false 表示仍有内核持有的请求，必须关闭连接后才能释放。
    external fun nativeCloseStream(handle: Long, connectionClosed: Boolean): Boolean

    external fun nativeSelectDsdMode(
        rawDesc: ByteArray,
        clockRates: IntArray,
        isHighSpeed: Boolean,
        dsdBitRate: Int,
        channels: Int,
        exclusiveUsbActive: Boolean,
        dspActive: Boolean,
        speedIsUnity: Boolean,
        swVolumeIsUnity: Boolean,
        allowNativeDsd: Boolean,
        preferU32Le: Boolean,
    ): IntArray?

    fun parseDescriptor(rawDesc: ByteArray): UsbAudioDescriptor? {
        val header = nativeParseHeader(rawDesc) ?: return null
        if (header.size < 10) return null
        val rawAlts = nativeParseAlts(rawDesc) ?: return null
        val altCount = header[7].coerceAtLeast(0)
        if (rawAlts.size < altCount * ALT_ENTRY_INTS) return null
        val alts = List(altCount) { index ->
            val base = index * ALT_ENTRY_INTS
            val rates = if (rawAlts[base + 2] == 1) nativeParseAltRates(rawDesc, index) else IntArray(0)
            UsbAudioAltSetting(
                ifaceNum = rawAlts[base],
                altSetting = rawAlts[base + 1],
                uacVersion = rawAlts[base + 2],
                formatFlags = rawAlts[base + 3],
                channels = rawAlts[base + 4],
                subslotSize = rawAlts[base + 5],
                bitResolution = rawAlts[base + 6],
                epAddr = rawAlts[base + 7],
                syncType = UsbSyncType.fromCode(rawAlts[base + 8]),
                maxPacketSize = rawAlts[base + 9],
                interval = rawAlts[base + 10],
                fbEpAddr = rawAlts[base + 11],
                fbMaxPacketSize = rawAlts[base + 12],
                discreteRates = rates,
            )
        }
        return UsbAudioDescriptor(
            uacVersion = header[0],
            vendorId = header[1],
            productId = header[2],
            acIface = header[3],
            asOutIface = header[4],
            clockId = header[5],
            featureId = header[6],
            masterFeatureFlags = header[8],
            ch1FeatureFlags = header[9],
            alts = alts,
        )
    }

    fun queryVolume(fd: Int, uacVersion: Int, acIface: Int, featureId: Int): UsbHardwareVolume {
        val raw = nativeQueryVolume(fd, uacVersion, acIface, featureId)
        if (raw.size < 7 || raw[0] == 0) return UsbHardwareVolume.UNSUPPORTED
        return UsbHardwareVolume(
            supported = true,
            channel = raw[1],
            currentDbQ8 = raw[2],
            minDbQ8 = raw[3],
            maxDbQ8 = raw[4],
            stepDbQ8 = raw[5],
            muted = raw[6] != 0,
        )
    }

    fun getStats(handle: Long): UsbStreamStats? {
        val out = LongArray(STATS_LONGS)
        if (!nativeGetStats(handle, out)) return null
        return UsbStreamStats(
            framesWritten = out[0],
            framesPlayed = out[1],
            urbCompleted = out[2],
            urbErrors = out[3],
            pktErrors = out[4],
            underruns = out[5],
            readbackRate = out[6].toInt(),
            lastErrno = out[7].toInt(),
            bufferCapacityFrames = out[8],
            bufferedFrames = out[9],
        )
    }
}
