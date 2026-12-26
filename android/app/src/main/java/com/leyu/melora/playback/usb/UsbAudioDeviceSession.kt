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

    fun abort() = synchronized(owner.gainLock) { isClosed = true }

    @Synchronized
    fun start(): Boolean = !isClosed && NativeUsbAudio.nativeStartStream(handle)

    @Synchronized
    fun pause() {
        if (!isClosed) NativeUsbAudio.nativePauseStream(handle)
    }

    fun setSoftwareGainQ15(gainQ15: Int) = synchronized(owner.gainLock) {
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
    // 这里只保护增益的原子写入与关流标记，不在持锁期间进行设备控制、停流或等待。
    internal val gainLock = Any()
    private var requested = UsbVolumeRequest(0f, true, 1f)
    private var control = initialVolume
    @Volatile var volume = UsbAppliedVolume()
        private set

    @Volatile var isClosing = false
        private set
    val isHighSpeed: Boolean get() = if (busSpeed > 0) busSpeed >= 3 else descriptor.uacVersion == 2

    fun beginClose() {
        isClosing = true
        activeStream?.abort()
    }

    fun openPcmStream(sampleRate: Int, preferredBits: Int, channels: Int): UsbAudioStream? =
        descriptor.pcmCandidates(clockRates, isHighSpeed, sampleRate, preferredBits, channels)
            .firstNotNullOfOrNull { (alt, rate) -> openStream(alt, rate, DsdOutputMode.PCM_FALLBACK) }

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
        if (isClosing || (mode.isDirect && !volume.allowsDirectDsd)) return null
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
        synchronized(gainLock) {
            activeStream = stream
            stream.setSoftwareGainQ15(if (requested.silent) 0 else volume.gainQ15)
        }
        if (isClosing) {
            stream.close()
            return null
        }
        return stream
    }

    fun requestVolume(request: UsbVolumeRequest) = synchronized(gainLock) {
        requested = request
        // 正在等待旧硬件命令时也能立即静音。过期命令不得恢复增益。
        if (request.silent) activeStream?.setSoftwareGainQ15(0)
    }

    @Synchronized
    fun applyRequestedVolume(): UsbAppliedVolume {
        if (isClosing) return volume
        val request = synchronized(gainLock) { requested }
        if (control.supported) control = applyHardwareVolume(request)
        val gain = when {
            request.silent -> 0
            control.supported -> UsbAppliedVolume.UNITY_GAIN_Q15
            else -> request.gainQ15
        }
        synchronized(gainLock) {
            if (!isClosing && requested === request) {
                activeStream?.setSoftwareGainQ15(gain)
                volume = UsbAppliedVolume(control, gain)
            }
            return volume
        }
    }

    private fun applyHardwareVolume(request: UsbVolumeRequest): UsbHardwareVolume {
        val fd = connection.fileDescriptor
        val version = descriptor.uacVersion
        val iface = descriptor.acIface
        val feature = descriptor.featureId
        val channel = control.channel
        val first = !volume.hardware.supported
        // 静音保留上次增益，避免不支持 MUTE 的设备被永久留在最小硬件音量。
        val db = if (request.silent) control.currentDbQ8 else control.fractionToDbQ8(request.fraction, request.playerGain)
        if ((first || db != control.currentDbQ8) &&
            !NativeUsbAudio.nativeSetVolume(fd, version, iface, feature, channel, db)
        ) return UsbHardwareVolume.UNSUPPORTED
        if (first || request.silent != control.muted) {
            fun setMute(target: Int) = NativeUsbAudio.nativeSetMute(fd, version, iface, feature, target, request.silent)
            if (!setMute(0) && (channel == 0 || !setMute(channel))) return UsbHardwareVolume.UNSUPPORTED
        }
        return control.copy(currentDbQ8 = db, muted = request.silent)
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
