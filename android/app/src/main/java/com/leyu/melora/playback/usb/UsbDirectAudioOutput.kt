package com.leyu.melora.playback.usb

import android.media.AudioDeviceInfo
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Util
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

internal interface UsbStreamBridge : Closeable {
    val sampleRate: Int
    val alt: UsbAudioAltSetting
    val deviceName: String
    val uacVersion: Int
    val readbackRate: Int
    val dsdMode: DsdOutputMode get() = DsdOutputMode.PCM_FALLBACK
    val isClosed: Boolean get() = false
    val supportedRates: IntArray get() = IntArray(0)
    val supportedBitDepths: IntArray get() = IntArray(0)
    fun start(): Boolean
    fun pause()
    fun write(buffer: ByteBuffer): Int
    fun takePendingDsd(): ByteArray?
    fun signalEndOfStream() = Unit
    fun flush()
    fun stats(): UsbStreamStats?
    fun setPlayerGain(gain: Float)
}

internal class RealUsbStreamBridge(
    private val session: UsbAudioDeviceSession,
    private val stream: UsbAudioStream,
) : UsbStreamBridge {
    override val sampleRate: Int get() = stream.sampleRate
    override val alt: UsbAudioAltSetting get() = stream.alt
    override val deviceName: String
        get() = session.device.productName?.trim()?.takeIf(String::isNotEmpty)
            ?: session.device.manufacturerName?.trim()?.takeIf(String::isNotEmpty)
            ?: "DAC"
    override val uacVersion: Int get() = alt.uacVersion
    override val readbackRate: Int = stream.stats()?.readbackRate ?: 0
    override val dsdMode: DsdOutputMode get() = stream.dsdMode
    override val isClosed: Boolean get() = stream.isClosed || session.isClosing
    override val supportedRates = session.descriptor.supportedPcmRates(session.isHighSpeed)
    override val supportedBitDepths = session.descriptor.supportedPcmBitDepths()

    override fun start(): Boolean = stream.start()
    override fun pause() = stream.pause()
    override fun write(buffer: ByteBuffer): Int = stream.write(buffer)
    override fun takePendingDsd() = stream.takePendingDsd()
    override fun signalEndOfStream() = stream.signalEndOfStream()
    override fun flush() = stream.flush()
    override fun stats(): UsbStreamStats? = stream.stats()

    override fun setPlayerGain(gain: Float) {
        UsbExclusiveAudio.setPlayerGain(session, gain)
    }

    override fun close() = stream.close()
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class UsbDirectAudioOutput(
    val bridge: UsbStreamBridge,
    private val sessionId: Int,
    private val onFailure: () -> Unit,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) : AudioOutput {
    private val listeners = CopyOnWriteArrayList<AudioOutput.Listener>()
    @Volatile var failed = false
        private set
    private var lastHead = 0L
    @Volatile private var playing = false
    @Volatile private var released = false
    private var params = PlaybackParameters.DEFAULT

    val headPositionFrames: Int get() = playedFrames().toInt()
    val isPlaying: Boolean get() = playing && !released

    // 从已经打开的接口构造 Media3 格式。有效位数不等于 USB 容器字宽。
    fun outputConfig(attributes: AudioAttributes): AudioOutputProvider.OutputConfig {
        val alt = bridge.alt
        val encoding = when (alt.subslotSize) {
            2 -> C.ENCODING_PCM_16BIT
            3 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_32BIT
        }
        return AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(bridge.sampleRate)
            .setChannelMask(Util.getAudioTrackChannelConfig(alt.channels))
            .setBufferSize(bufferSizeInFrames.toInt() * alt.channels * alt.subslotSize)
            .setAudioAttributes(attributes)
            .setAudioSessionId(sessionId)
            .build()
    }

    // 致命错误交给设备所有者。不能让 Media3 当成坏音源恢复、跳曲或换到扬声器。
    private fun fail() {
        if (failed || released || bridge.isClosed) return
        failed = true
        playing = false
        onFailure()
    }

    private fun currentStats(): UsbStreamStats? {
        if (failed || released || bridge.isClosed) return null
        val stats = bridge.stats()
        if (stats == null || stats.lastErrno != 0) {
            fail()
            return null
        }
        return stats
    }

    private fun playedFrames(): Long {
        currentStats()?.let { lastHead = it.framesPlayed }
        return lastHead
    }

    override fun play() {
        if (released || failed || bridge.isClosed || playing) return
        if (!bridge.start()) return fail()
        playing = true
        val ts = nowMs()
        listeners.forEach { it.onPositionAdvancing(ts) }
    }

    override fun pause() {
        playing = false
        if (released || failed) return
        bridge.pause()
        currentStats()
    }

    fun takePendingDsd(): ByteArray? {
        val bytes = bridge.takePendingDsd()
        if (bytes == null) currentStats() // 排空超时仍走设备故障处理。
        return bytes
    }

    override fun stop() {
        if (!released && !failed) bridge.signalEndOfStream()
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        if (released || failed || bridge.isClosed) return false
        if (bridge.write(buffer) < 0) {
            fail()
            return false
        }
        return !buffer.hasRemaining()
    }

    override fun flush() {
        if (released || failed) return
        bridge.flush()
        lastHead = 0L
        currentStats()
    }

    override fun release() {
        if (released) return
        released = true
        playing = false
        bridge.close()
        listeners.forEach { it.onReleased() }
    }

    override fun setVolume(volume: Float) {
        if (!released && !failed && !bridge.isClosed) bridge.setPlayerGain(volume)
    }

    override fun isOffloadedPlayback(): Boolean = false
    override fun getAudioSessionId(): Int = sessionId
    override fun getSampleRate(): Int = bridge.sampleRate
    override fun getBufferSizeInFrames(): Long =
        bridge.stats()?.bufferCapacityFrames ?: (bridge.sampleRate / 3L)

    override fun getPositionUs(): Long = playedFrames() * 1_000_000L / bridge.sampleRate
    override fun getPlaybackParameters(): PlaybackParameters = params
    override fun isStalled(): Boolean = currentStats() == null
    override fun addListener(listener: AudioOutput.Listener) { listeners.add(listener) }
    override fun removeListener(listener: AudioOutput.Listener) { listeners.remove(listener) }
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { params = playbackParameters }
    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
    override fun setOffloadEndOfStream() = Unit
    override fun attachAuxEffect(effectId: Int) = Unit
    override fun setAuxEffectSendLevel(level: Float) = Unit
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit
}
