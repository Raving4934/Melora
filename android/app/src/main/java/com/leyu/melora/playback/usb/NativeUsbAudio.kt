package com.leyu.melora.playback.usb

import java.nio.ByteBuffer

internal object NativeUsbAudio {
    private const val HEADER_INTS = 5
    private const val ALT_ENTRY_INTS = 33
    private const val STATS_LONGS = 10

    init {
        System.loadLibrary("melora_usb_audio")
    }

    private external fun nativeParseDescriptor(rawDesc: ByteArray): IntArray?
    external fun nativeClockPin(fd: Int, acIface: Int, selectorId: Int): Int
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
        previousQ8: Int,
    ): Boolean

    external fun nativeClearMutedChannels(
        fd: Int,
        uacVersion: Int,
        acIface: Int,
        featureId: Int,
        mutedChannels: Int,
    ): Int

    external fun nativeRestoreVolume(
        fd: Int, uacVersion: Int, acIface: Int, featureId: Int,
        channel: Int, leftDbQ8: Int, rightDbQ8: Int, mutedChannels: Int,
        attenuationOnly: Boolean,
    ): Boolean

    external fun nativeOpenStream(
        fd: Int,
        uacVersion: Int,
        acIface: Int,
        asIface: Int,
        altSetting: Int,
        clockId: Int,
        selectorId: Int,
        selectorPins: Int,
        epAddr: Int,
        epMps: Int,
        epInterval: Int,
        fixedEndpointRate: Int,
        fbEpAddr: Int,
        fbMps: Int,
        channels: Int,
        subslotSize: Int,
        sampleRate: Int,
        ringBytes: Int,
        dsdMode: Int = 0,
    ): Long

    external fun nativeStartStream(handle: Long): Boolean
    external fun nativeAbortStream(handle: Long)
    external fun nativePauseStream(handle: Long)
    external fun nativeSetSoftwareGain(handle: Long, gainQ15: Int)
    external fun nativeWrite(handle: Long, buffer: ByteBuffer, array: ByteArray?, offset: Int, length: Int): Int
    external fun nativeTakePendingDsd(handle: Long): ByteArray?
    external fun nativeSignalEndOfStream(handle: Long)
    external fun nativeFlush(handle: Long)
    external fun nativeGetStats(handle: Long, out: LongArray): Boolean
    // 接口未归零或请求仍由内核持有时返回 false，关闭连接后再释放。
    external fun nativeCloseStream(handle: Long, connectionClosed: Boolean): Boolean

    fun parseDescriptor(rawDesc: ByteArray): UsbAudioDescriptor? {
        val data = nativeParseDescriptor(rawDesc) ?: return null
        val alts = List((data.size - HEADER_INTS) / ALT_ENTRY_INTS) { index ->
            val base = HEADER_INTS + index * ALT_ENTRY_INTS
            val extra = List(data[base + 15]) { data[base + 16 + it] }
            val selectorId = data[base + 14]
            val uacVersion = data[base + 2]
            val endpointRateControl = data[base + ALT_ENTRY_INTS - 1] != 0
            UsbAudioAltSetting(
                ifaceNum = data[base],
                altSetting = data[base + 1],
                uacVersion = uacVersion,
                formatFlags = data[base + 3],
                channels = data[base + 4],
                subslotSize = data[base + 5],
                bitResolution = data[base + 6],
                epAddr = data[base + 7],
                syncType = UsbSyncType.fromCode(data[base + 8]),
                maxPacketSize = data[base + 9],
                interval = data[base + 10],
                fbEpAddr = data[base + 11],
                fbMaxPacketSize = data[base + 12],
                clockId = data[base + 13],
                selector = if (selectorId > 0) UsbClockSelector(selectorId, extra) else null,
                sampleRates = if (uacVersion == 1 && (endpointRateControl || extra.size == 1)) extra else emptyList(),
                endpointRateControl = endpointRateControl,
            )
        }
        return UsbAudioDescriptor(
            uacVersion = data[0], vendorId = data[1], productId = data[2],
            acIface = data[3], featureId = data[4], alts = alts,
        )
    }

    fun queryVolume(fd: Int, uacVersion: Int, acIface: Int, featureId: Int): UsbHardwareVolume {
        val raw = nativeQueryVolume(fd, uacVersion, acIface, featureId)
        if (raw.size != 8) return UsbHardwareVolume.UNSUPPORTED
        return UsbHardwareVolume(
            supported = raw[0] != 0,
            channel = raw[1],
            currentDbQ8 = raw[2],
            minDbQ8 = raw[3],
            maxDbQ8 = raw[4],
            stepDbQ8 = raw[5],
            mutedChannels = raw[6],
            rightDbQ8 = raw[7],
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
