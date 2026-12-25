package com.leyu.melora.playback.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

internal class UsbAudioStream internal constructor(
    private var handle: Long,
    val alt: UsbAudioAltSetting,
    val sampleRate: Int,
    val dsdMode: DsdOutputMode = DsdOutputMode.PCM_FALLBACK,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val aborted = AtomicBoolean(false)
    val frameBytes: Int get() = alt.channels * alt.subslotSize
    val isClosed: Boolean get() = closed.get() || aborted.get() || handle == 0L

    fun abort() {
        aborted.set(true)
    }

    fun start(): Boolean = !isClosed && NativeUsbAudio.nativeStartStream(handle)

    fun pause() {
        if (!isClosed) NativeUsbAudio.nativePauseStream(handle)
    }

    fun setSoftwareGainQ15(gainQ15: Int) {
        if (!isClosed) NativeUsbAudio.nativeSetSoftwareGain(handle, gainQ15)
    }

    fun write(buffer: ByteBuffer): Int {
        if (isClosed) return -1
        if (!buffer.hasRemaining()) return 0
        val offset = buffer.position()
        val wrote = NativeUsbAudio.nativeWrite(handle, buffer, offset, buffer.remaining())
        if (wrote > 0) buffer.position(offset + wrote)
        return wrote
    }

    fun signalEndOfStream() {
        if (!isClosed) NativeUsbAudio.nativeSignalEndOfStream(handle)
    }

    fun flush() {
        if (!isClosed) NativeUsbAudio.nativeFlush(handle)
    }

    fun stats(): UsbStreamStats? = if (isClosed) null else NativeUsbAudio.getStats(handle)

    fun positionUs(): Long {
        val played = stats()?.framesPlayed ?: return 0L
        return if (sampleRate > 0) played * 1_000_000L / sampleRate else 0L
    }

    override fun close() {
        aborted.set(true)
        if (!closed.compareAndSet(false, true)) return
        val h = handle
        handle = 0L
        if (h != 0L) NativeUsbAudio.nativeCloseStream(h)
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
    private val closed = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    @Volatile private var activeStream: UsbAudioStream? = null
    private var userVolumeFraction: Float = 0.5f
    private var userMuted: Boolean = false
    private var playerGain: Float = 1f
    private var volumeAppliedOnce: Boolean = false

    val isClosing: Boolean get() = closing.get() || closed.get()
    val isHighSpeed: Boolean get() = if (busSpeed > 0) busSpeed >= 3 else descriptor.uacVersion == 2
    var hardwareVolume: UsbHardwareVolume = initialVolume
        private set

    fun beginClose() {
        closing.set(true)
        activeStream?.abort()
    }

    @Synchronized
    fun openStream(sampleRate: Int, preferredBits: Int, channels: Int): UsbAudioStream? {
        if (isClosing) return null
        val alt = descriptor.selectBestPcmAlt(clockRates, sampleRate, preferredBits, channels, isHighSpeed)
            ?: return null
        activeStream?.close()
        activeStream = null
        val approxRingBytes = (sampleRate / 3) * alt.channels * alt.subslotSize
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
            ringBytes = approxRingBytes.coerceIn(MIN_RING_BYTES, MAX_RING_BYTES),
            dsdMode = DsdOutputMode.PCM_FALLBACK.code,
        )
        if (handle == 0L) return null
        return UsbAudioStream(handle, alt, sampleRate, DsdOutputMode.PCM_FALLBACK).also { stream ->
            val gainQ15 = if (hardwareVolume.supported) {
                32_768
            } else {
                perceptualVolumeToGainQ15(userVolumeFraction, userMuted, playerGain)
            }
            stream.setSoftwareGainQ15(gainQ15)
            activeStream = stream
        }
    }

    @Synchronized
    fun openDsdStream(decision: DsdModeDecision): UsbAudioStream? {
        if (isClosing || !decision.mode.isDirect) return null
        val alt = descriptor.alts.getOrNull(decision.altIndex) ?: return null
        if (decision.usbSampleRate <= 0 || alt.channels != 2 || alt.subslotSize != decision.mode.subslotSize) {
            return null
        }
        activeStream?.close()
        activeStream = null
        val dsdByteRate = if (decision.mode.isNative) decision.usbSampleRate * 4 else decision.usbSampleRate * 2
        val approxRingBytes = (dsdByteRate / 5) * 2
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
            sampleRate = decision.usbSampleRate,
            ringBytes = approxRingBytes.coerceIn(MIN_RING_BYTES, MAX_RING_BYTES),
            dsdMode = decision.mode.code,
        )
        if (handle == 0L) return null
        return UsbAudioStream(handle, alt, decision.usbSampleRate, decision.mode).also { stream ->
            stream.setSoftwareGainQ15(32_768)
            activeStream = stream
        }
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
                ) || (vol.channel != 0 && NativeUsbAudio.nativeSetMute(
                    fd = connection.fileDescriptor,
                    uacVersion = descriptor.uacVersion,
                    acIface = descriptor.acIface,
                    featureId = descriptor.featureId,
                    channel = vol.channel,
                    muted = shouldMute,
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
    fun setHardwareMute(muted: Boolean): Boolean {
        val vol = hardwareVolume
        if (isClosing || !vol.supported) return false
        val ok = NativeUsbAudio.nativeSetMute(
            fd = connection.fileDescriptor,
            uacVersion = descriptor.uacVersion,
            acIface = descriptor.acIface,
            featureId = descriptor.featureId,
            channel = 0,
            muted = muted,
        ) || (vol.channel != 0 && NativeUsbAudio.nativeSetMute(
            fd = connection.fileDescriptor,
            uacVersion = descriptor.uacVersion,
            acIface = descriptor.acIface,
            featureId = descriptor.featureId,
            channel = vol.channel,
            muted = muted,
        ))
        if (ok) hardwareVolume = vol.copy(muted = muted)
        return ok
    }

    @Synchronized
    override fun close() {
        closing.set(true)
        if (!closed.compareAndSet(false, true)) return
        activeStream?.close()
        activeStream = null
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
