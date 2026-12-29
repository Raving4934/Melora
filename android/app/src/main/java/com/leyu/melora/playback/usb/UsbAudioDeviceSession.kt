package com.leyu.melora.playback.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class UsbAudioStream internal constructor(
    private val owner: UsbAudioDeviceSession,
    private var handle: Long,
    val alt: UsbAudioAltSetting,
    val sampleRate: Int,
    val dsdMode: DsdOutputMode = DsdOutputMode.PCM_FALLBACK,
) : Closeable {
    // 先拒绝新操作，关流等待已经进入 JNI 的调用返回。主线程只设标记。
    @Volatile var isClosed = false
        private set
    val frameBytes: Int get() = alt.channels * alt.subslotSize

    fun abort() = synchronized(owner.stateLock) {
        if (!isClosed) {
            isClosed = true
            NativeUsbAudio.nativeAbortStream(handle)
        }
    }

    @Synchronized
    fun start(): Boolean = !isClosed && NativeUsbAudio.nativeStartStream(handle)

    @Synchronized
    fun pause() {
        if (!isClosed) NativeUsbAudio.nativePauseStream(handle)
    }

    fun setSoftwareGainQ15(gainQ15: Int) = synchronized(owner.stateLock) {
        if (!isClosed) NativeUsbAudio.nativeSetSoftwareGain(handle, gainQ15)
    }

    @Synchronized
    fun write(buffer: ByteBuffer): Int {
        if (isClosed) return -1
        if (!buffer.hasRemaining()) return 0
        val offset = buffer.position()
        val array = if (buffer.hasArray()) buffer.array() else null
        val start = if (array == null) offset else buffer.arrayOffset() + offset
        val wrote = NativeUsbAudio.nativeWrite(handle, buffer, array, start, buffer.remaining())
        if (wrote > 0) buffer.position(offset + wrote)
        return wrote
    }

    // 取消载波只封住提交，仍可在物理释放前取回未完成的原始数据。
    @Synchronized
    fun takePendingDsd(): ByteArray? = if (owner.isClosing) null else NativeUsbAudio.nativeTakePendingDsd(handle)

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

    // 关流失败时内核可能仍引用缓冲区，保留句柄直到连接关闭。
    @Synchronized
    internal fun releaseNative(connectionClosed: Boolean): Boolean {
        if (!NativeUsbAudio.nativeCloseStream(handle, connectionClosed)) return false
        handle = 0L
        return true
    }
}

internal class UsbAudioDeviceSession internal constructor(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val claimedInterfaces: List<UsbInterface>,
    val descriptor: UsbAudioDescriptor,
    val busSpeed: Int,
    private val initialVolume: UsbHardwareVolume,
) : Closeable {
    private val dsdChoice = MutableStateFlow<DsdCarrier?>(null)
    val confirmedDsd = dsdChoice.asStateFlow()
    private var closed = false
    private var pendingDisconnect: UsbAudioStream? = null
    @Volatile private var activeStream: UsbAudioStream? = null
    // 只串行化会话标记、直出确认和原子增益写入。阻塞的设备操作不持这把锁。
    internal val stateLock = Any()
    private var requested = UsbVolumeRequest(0f, true, 1f)
    private var control = initialVolume
    // 控制请求超时时设备仍可能已执行，按尝试过的控件恢复，不依赖 UI 最后一次更新。
    private var volumeChannel = -1
    private var unmuteMask = 0
    // 查询只确认静音通道，音量写入成功后才能放行硬件增益路径。
    @Volatile var volume = UsbAppliedVolume(initialVolume.copy(supported = false))
        private set

    @Volatile var isClosing = false
        private set
    val isHighSpeed: Boolean get() = if (busSpeed > 0) busSpeed >= 3 else descriptor.uacVersion == 2

    fun beginClose() {
        synchronized(stateLock) {
            isClosing = true
            dsdChoice.value = null
            activeStream?.abort()
        }
    }

    fun openPcmStream(sampleRate: Int, preferredBits: Int, channels: Int): UsbAudioStream? =
        descriptor.pcmCandidates(isHighSpeed, sampleRate, preferredBits, channels)
            .firstNotNullOfOrNull { (alt, rate) -> openStream(alt, rate, DsdOutputMode.PCM_FALLBACK) }

    fun dsdCandidates(bitRate: Int) = descriptor.dsdCandidates(bitRate, isHighSpeed)

    fun confirmDsd(bitRate: Int, mode: DsdOutputMode) {
        val carrier = if (mode.isDirect) dsdCandidates(bitRate).firstOrNull { it.mode == mode } ?: return else null
        synchronized(stateLock) {
            val old = dsdChoice.value
            if (isClosing || (old?.mode == carrier?.mode && old?.bitRate == carrier?.bitRate)) return
            activeStream?.takeIf { it.dsdMode.isDirect }?.abort()
            dsdChoice.value = carrier
        }
    }

    fun openDsdStream(carrier: DsdCarrier): UsbAudioStream? {
        if (carrier !== dsdChoice.value) return null
        val stream = openStream(carrier.alt, carrier.usbSampleRate, carrier.mode) ?: return null
        if (carrier === dsdChoice.value) return stream
        stream.close()
        return null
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
        val fixedEndpointRate = if (alt.uacVersion == 1 && !alt.endpointRateControl) {
            alt.sampleRates.singleOrNull() ?: return null
        } else 0
        val handle = NativeUsbAudio.nativeOpenStream(
            fd = connection.fileDescriptor,
            uacVersion = alt.uacVersion,
            acIface = descriptor.acIface,
            asIface = alt.ifaceNum,
            altSetting = alt.altSetting,
            clockId = alt.clockId,
            selectorId = alt.selector?.id ?: 0,
            selectorPins = alt.selector?.sources?.foldIndexed(0) { index, pins, source ->
                if (source == alt.clockId) pins or (1 shl index) else pins
            } ?: 0,
            epAddr = alt.epAddr,
            epMps = alt.maxPacketSize,
            epInterval = alt.interval,
            fixedEndpointRate = fixedEndpointRate,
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
        synchronized(stateLock) {
            activeStream = stream
            stream.setSoftwareGainQ15(volume.gainQ15)
        }
        if (isClosing) {
            stream.close()
            return null
        }
        return stream
    }

    fun requestVolume(request: UsbVolumeRequest) = synchronized(stateLock) {
        requested = request
        updateVolume(volume.hardware, volume.pendingGain(request))
    }

    @Synchronized
    fun applyRequestedVolume(): UsbAppliedVolume {
        val request = synchronized(stateLock) { requested }
        // 只在提交前将 PCM 置零或生成 DSD 静音。不要给 DAC 留下跨会话的静音开关。
        if (isClosing || request.silent) return volume
        var hardware = if (control.supported) {
            applyHardwareVolume(request)?.also { control = it } ?: control.copy(supported = false)
        } else control
        val gain = if (hardware.supported) UsbAppliedVolume.UNITY_GAIN_Q15 else request.gainQ15

        if (hardware.muted && (hardware.supported || !control.supported)) {
            synchronized(stateLock) {
                if (isClosing || requested !== request) return volume
                updateVolume(hardware, gain)
            }
            // 先设置软件增益，之后才解除设备静音，支持只有 MUTE 控件的设备。
            unmuteMask = unmuteMask or control.mutedChannels
            val remaining = NativeUsbAudio.nativeClearMutedChannels(
                connection.fileDescriptor, descriptor.uacVersion, descriptor.acIface, descriptor.featureId, control.mutedChannels,
            )
            control = control.copy(mutedChannels = remaining)
            hardware = hardware.copy(mutedChannels = remaining)
        }
        synchronized(stateLock) {
            if (isClosing) return volume
            if (requested === request) {
                updateVolume(hardware, if (hardware.muted) 0 else gain)
            } else if (volume.hardware.mutedChannels != hardware.mutedChannels) {
                volume = volume.copy(hardware = volume.hardware.copy(mutedChannels = hardware.mutedChannels))
            }
            return volume
        }
    }

    private fun updateVolume(hardware: UsbHardwareVolume, gain: Int) {
        if (gain != volume.gainQ15) activeStream?.setSoftwareGainQ15(gain)
        volume = UsbAppliedVolume(hardware, gain)
    }

    private fun applyHardwareVolume(request: UsbVolumeRequest): UsbHardwareVolume? {
        val db = control.fractionToDbQ8(request.fraction, request.playerGain)
        if (volume.hardware.supported && db == control.currentDbQ8) return control
        volumeChannel = control.channel
        val applied = NativeUsbAudio.nativeSetVolume(
            connection.fileDescriptor, descriptor.uacVersion, descriptor.acIface, descriptor.featureId,
            volumeChannel, db, control.currentDbQ8,
        )
        return if (applied) control.copy(currentDbQ8 = db, rightDbQ8 = db) else null
    }

    @Synchronized
    internal fun closeStream(stream: UsbAudioStream) {
        // 退出独占时，最后一条流随会话交给 USB 线程处理。
        if (isClosing || activeStream !== stream) return
        activeStream = null
        if (!stream.releaseNative(connectionClosed = false)) {
            pendingDisconnect = stream
            beginClose()
            UsbExclusiveAudio.onStreamFailure(this)
        }
    }

    override fun close() {
        beginClose()
        // 锁内只移交所有权。慢速控制请求不能让同时释放音轨的播放线程等锁。
        val lastStream = synchronized(this) {
            if (closed) return
            closed = true
            activeStream.also { activeStream = null }
        }
        val pending = pendingDisconnect ?: lastStream?.takeUnless { it.releaseNative(connectionClosed = false) }
        try {
            if (volumeChannel < 0 && unmuteMask == 0) return
            val restored = NativeUsbAudio.nativeRestoreVolume(
                connection.fileDescriptor, descriptor.uacVersion, descriptor.acIface, descriptor.featureId,
                volumeChannel, initialVolume.currentDbQ8, initialVolume.rightDbQ8, unmuteMask,
                attenuationOnly = pending != null,
            )
            if (!restored) Log.w("UsbAudioDeviceSession", "USB 音量或静音状态未能确认恢复")
        } finally {
            if (pending == null) {
                UsbAudioDeviceManager.releaseConnection(connection, claimedInterfaces)
            } else {
                // 连接仍有效时已尝试静音和衰减。直接断开以撤销未回收的请求，再释放原生内存。
                connection.close()
                pending.releaseNative(connectionClosed = true)
            }
        }
    }

    private companion object {
        const val MIN_RING_BYTES = 65_536
        const val MAX_RING_BYTES = 2_097_152
    }
}
