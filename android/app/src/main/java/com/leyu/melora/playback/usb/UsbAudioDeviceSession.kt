package com.leyu.melora.playback.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer

internal class UsbAudioStream internal constructor(
    private val owner: UsbAudioDeviceSession,
    private val handle: Long,
    val alt: UsbAudioAltSetting,
    val sampleRate: Int,
    val dsdMode: DsdOutputMode = DsdOutputMode.PCM_FALLBACK,
) : Closeable {
    // 先拒绝新操作，关流等待已经进入 JNI 的调用返回。主线程只设标记。
    @Volatile var isClosed = false
        private set
    val frameBytes: Int get() = alt.channels * alt.subslotSize

    fun abort() { isClosed = true }

    @Synchronized
    fun start(): Boolean = !isClosed && NativeUsbAudio.nativeStartStream(handle)

    @Synchronized
    fun pause() {
        if (!isClosed) NativeUsbAudio.nativePauseStream(handle)
    }

    @Synchronized
    fun setSoftwareGainQ15(gainQ15: Int) {
        if (!isClosed) NativeUsbAudio.nativeSetSoftwareGain(handle, gainQ15)
    }

    @Synchronized
    fun write(buffer: ByteBuffer): Int {
        if (isClosed) return -1
        if (!buffer.hasRemaining()) return 0
        val offset = buffer.position()
        val wrote = NativeUsbAudio.nativeWrite(handle, buffer, offset, buffer.remaining())
        if (wrote > 0) buffer.position(offset + wrote)
        return wrote
    }

    @Synchronized
    fun signalEndOfStream() {
        if (!isClosed) NativeUsbAudio.nativeSignalEndOfStream(handle)
    }

    @Synchronized
    fun flush() {
        if (!isClosed) NativeUsbAudio.nativeFlush(handle)
    }

    @Synchronized
    fun stats(): UsbStreamStats? = if (isClosed) null else NativeUsbAudio.getStats(handle)

    fun positionUs(): Long {
        val played = stats()?.framesPlayed ?: return 0L
        return if (sampleRate > 0) played * 1_000_000L / sampleRate else 0L
    }

    override fun close() {
        abort()
        owner.closeStream(this)
    }

    // 只从持有会话锁的所有者进入，统一按会话、流的顺序加锁。
    @Synchronized
    internal fun releaseNative(closeConnection: () -> Unit) {
        if (!NativeUsbAudio.nativeCloseStream(handle, false)) {
            closeConnection()
            NativeUsbAudio.nativeCloseStream(handle, true)
        }
    }
}

internal class UsbAudioDeviceSession internal constructor(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val claimedInterfaces: List<UsbInterface>,
    val descriptor: UsbAudioDescriptor,
    val busSpeed: Int,
    val clockRates: IntArray,
    initialVolume: UsbHardwareVolume,
) : Closeable {
    private var closed = false
    @Volatile private var activeStream: UsbAudioStream? = null
    private var userVolumeFraction: Float = 0.5f
    private var userMuted: Boolean = false
    private var playerGain: Float = 1f
    private var volumeAppliedOnce: Boolean = false

    @Volatile var isClosing = false
        private set
    val isHighSpeed: Boolean get() = if (busSpeed > 0) busSpeed >= 3 else descriptor.uacVersion == 2
    var hardwareVolume: UsbHardwareVolume = initialVolume
        private set

    fun beginClose() {
        isClosing = true
        activeStream?.abort()
    }

    fun openStream(sampleRate: Int, preferredBits: Int, channels: Int): UsbAudioStream? {
        val alt = descriptor.selectBestPcmAlt(clockRates, sampleRate, preferredBits, channels, isHighSpeed)
            ?: return null
        return openStream(alt, sampleRate, DsdOutputMode.PCM_FALLBACK)
    }

    fun openDsdStream(decision: DsdModeDecision): UsbAudioStream? {
        val alt = descriptor.alts.getOrNull(decision.altIndex) ?: return null
        if (!decision.mode.isDirect || decision.usbSampleRate <= 0 || alt.channels != 2 ||
            alt.subslotSize != decision.mode.subslotSize
        ) return null
        return openStream(alt, decision.usbSampleRate, decision.mode)
    }

    @Synchronized
    private fun openStream(alt: UsbAudioAltSetting, sampleRate: Int, mode: DsdOutputMode): UsbAudioStream? {
        if (isClosing) return null
        activeStream?.close()
        activeStream = null
        if (isClosing) return null
        val ringBytes = if (mode.isDirect) {
            val byteRate = sampleRate * if (mode.isNative) 4 else 2
            (byteRate / 5) * 2
        } else (sampleRate / 3) * alt.channels * alt.subslotSize
        val handle = NativeUsbAudio.nativeOpenStream(
            fd = connection.fileDescriptor,
            uacVersion = descriptor.uacVersion,
            acIface = descriptor.acIface,
            asIface = alt.ifaceNum,
            altSetting = alt.altSetting,
            clockId = descriptor.clockId,
            epAddr = alt.epAddr,
            epMps = alt.maxPacketSize,
            epInterval = alt.interval,
            fbEpAddr = alt.fbEpAddr,
            fbMps = alt.fbMaxPacketSize,
            channels = alt.channels,
            subslotSize = alt.subslotSize,
            sampleRate = sampleRate,
            ringBytes = ringBytes.coerceIn(MIN_RING_BYTES, MAX_RING_BYTES),
            dsdMode = mode.code,
        )
        if (handle == 0L) return null
        val stream = UsbAudioStream(this, handle, alt, sampleRate, mode)
        activeStream = stream
        if (isClosing) {
            stream.close()
            return null
        }
        stream.setSoftwareGainQ15(
            if (mode.isDirect || hardwareVolume.supported) 32_768
            else perceptualVolumeToGainQ15(userVolumeFraction, userMuted, playerGain),
        )
        return stream
    }

    @Synchronized
    fun applyVolume(userFraction: Float, userMuted: Boolean, playerGain: Float): UsbHardwareVolume {
        this.userVolumeFraction = userFraction.coerceIn(0f, 1f)
        this.userMuted = userMuted
        this.playerGain = playerGain.coerceIn(0f, 1f)
        val vol = hardwareVolume
        if (isClosing) return vol
        if (vol.supported) {
            val shouldMute = this.userMuted || this.userVolumeFraction <= 0f || this.playerGain <= 0f
            val targetQ8 = vol.fractionToDbQ8(this.userVolumeFraction, this.playerGain)
            var updated = vol
            if (!volumeAppliedOnce || targetQ8 != vol.currentDbQ8) {
                val ok = NativeUsbAudio.nativeSetVolume(
                    fd = connection.fileDescriptor,
                    uacVersion = descriptor.uacVersion,
                    acIface = descriptor.acIface,
                    featureId = descriptor.featureId,
                    channel = vol.channel,
                    volQ8 = targetQ8,
                    stereo = vol.channel == 1,
                )
                if (ok) updated = updated.copy(currentDbQ8 = targetQ8)
            }
            if (!volumeAppliedOnce || shouldMute != vol.muted) {
                val muteOk = NativeUsbAudio.nativeSetMute(
                    fd = connection.fileDescriptor,
                    uacVersion = descriptor.uacVersion,
                    acIface = descriptor.acIface,
                    featureId = descriptor.featureId,
                    channel = 0,
                    muted = shouldMute,
                    stereo = false,
                ) || (vol.channel != 0 && NativeUsbAudio.nativeSetMute(
                    fd = connection.fileDescriptor,
                    uacVersion = descriptor.uacVersion,
                    acIface = descriptor.acIface,
                    featureId = descriptor.featureId,
                    channel = vol.channel,
                    muted = shouldMute,
                    stereo = vol.channel == 1,
                ))
                if (muteOk) updated = updated.copy(muted = shouldMute)
            }
            volumeAppliedOnce = true
            activeStream?.setSoftwareGainQ15(32_768)
            hardwareVolume = updated
            return updated
        } else {
            val stream = activeStream
            if (stream != null && !stream.dsdMode.isDirect) {
                stream.setSoftwareGainQ15(
                    perceptualVolumeToGainQ15(this.userVolumeFraction, this.userMuted, this.playerGain),
                )
            }
            return vol
        }
    }

    @Synchronized
    internal fun closeStream(stream: UsbAudioStream) {
        if (activeStream !== stream) return
        activeStream = null
        stream.releaseNative(::closeConnection)
    }

    @Synchronized
    override fun close() {
        beginClose()
        activeStream?.close()
        closeConnection()
    }

    private fun closeConnection() {
        if (closed) return
        isClosing = true
        closed = true
        val fd = connection.fileDescriptor
        for (usbIf in claimedInterfaces.asReversed()) {
            try {
                connection.releaseInterface(usbIf)
            } catch (error: RuntimeException) {
                Log.w(TAG, "释放 USB 接口失败 if=${usbIf.id}", error)
            }
        }
        for (usbIf in claimedInterfaces) {
            val rc = NativeUsbAudio.nativeRebindKernelDriver(fd, usbIf.id)
            if (rc != 0 && rc != -EBUSY) Log.w(TAG, "重绑内核驱动失败 if=${usbIf.id} rc=$rc")
        }
        connection.close()
    }

    private companion object {
        const val TAG = "MeloraUsbAudio"
        const val EBUSY = 16
        const val MIN_RING_BYTES = 65_536
        const val MAX_RING_BYTES = 2_097_152
    }
}
