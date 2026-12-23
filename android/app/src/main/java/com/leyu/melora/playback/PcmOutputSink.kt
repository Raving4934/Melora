package com.leyu.melora.playback

import android.os.Build
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import java.nio.ByteBuffer

/** Media3 的普通处理链统一转为 16 位。只在无需处理的高位深或 USB 原始模式下直接向同一个输出提供器交帧。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmOutputSink(
    sink: AudioSink,
    private val outputs: AudioOutputProvider,
    private val processors: PlaybackAudioProcessorChain,
    private val effects: PcmEffectsAudioProcessor,
    private val probe: AudioOutputProbe,
    private val route: PcmOutputRoute,
    private val mode: () -> AudioOutputMode,
    private val tracks: AudioTrackAudioOutputProvider,
) : ForwardingAudioSink(sink) {
    var flacBits = 0
    private var config: AudioSink.AudioSinkConfig? = null
    private var directStream: DirectPcm? = null
    private var playing = false
    private var listener: AudioSink.Listener? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var parameters = PlaybackParameters.DEFAULT
    private var reconfigure = false
    private var draining = false
    private var writing = false
    private var requestedDirect = false

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        super.setListener(listener)
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        config = audioSinkConfig
        reconfigure = true
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val request = checkNotNull(config)
        val format = request.format
        val target = mode()
        route.updateProcessing()
        val direct = !effects.enabled && parameters == PlaybackParameters.DEFAULT &&
            (Util.isEncodingHighResolutionPcm(format.pcmEncoding) ||
                target == AudioOutputMode.BitPerfect && format.pcmEncoding == C.ENCODING_PCM_16BIT) &&
            format.encoderDelay == 0 && format.encoderPadding == 0 && request.outputChannelMapping == null
        // Media3 异步排空期间必须反复提交同一缓冲，不能中途换轨或二次转换。
        val changed = target != route.mode || route.reopen
        if (!writing && (draining || reconfigure || direct != requestedDirect || changed)) {
            if (draining || directStream != null || direct || changed) {
                // 即使用户在排空期间切回原模式，也不能把下一包写进已 stop 的旧轨。
                draining = true
                playToEndOfStream()
                if (!isEnded) return false
                flush()
            }
            route.configure(target, request)
            requestedDirect = direct
            if (direct) directStream = openDirect(format)
            if (directStream == null) {
                route.unprocessed = false
                super.configure(request)
            }
            reconfigure = false
        }
        val handled = directStream?.write(buffer, presentationTimeUs)
            ?: super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (directStream?.output?.isStalled == true) {
            flush()
            return true
        }
        writing = !handled
        return handled
    }

    private fun openDirect(format: Format): DirectPcm? {
        val encoding = format.pcmEncoding
        val integer = Build.VERSION.SDK_INT >= 31 &&
            (encoding == C.ENCODING_PCM_24BIT || encoding == C.ENCODING_PCM_32BIT)
        val encodings = when {
            encoding == C.ENCODING_PCM_16BIT -> intArrayOf(encoding)
            integer -> intArrayOf(encoding, C.ENCODING_PCM_FLOAT)
            Build.VERSION.SDK_INT >= 31 && route.mode != AudioOutputMode.Auto &&
                encoding == C.ENCODING_PCM_FLOAT && flacBits == 24 ->
                intArrayOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT)
            else -> intArrayOf(C.ENCODING_PCM_FLOAT)
        }
        for (outputEncoding in encodings) {
            val target = format.buildUpon().setPcmEncoding(outputEncoding).build()
            val spec = AudioOutputProvider.FormatConfig.Builder(target).setAudioAttributes(audioAttributes ?: AudioAttributes.DEFAULT)
                .setAudioSessionId(sessionId).setEnableHighResolutionPcmOutput(true).build()
            route.unprocessed = outputEncoding == encoding
            val config = try {
                outputs.getOutputConfig(spec)
            } catch (_: AudioOutputProvider.ConfigurationException) {
                continue
            } catch (_: IllegalStateException) {
                // 部分设备 getMinBufferSize 对系统声明支持的编码仍返回 ERROR_BAD_VALUE。
                continue
            }
            val output = try {
                outputs.getAudioOutput(config)
            } catch (_: AudioOutputProvider.InitializationException) {
                continue
            }
            val stream = DirectPcm(output, format, target, config)
            output.setVolume(route.volume)
            if (playing) output.play()
            return stream
        }
        return null
    }

    override fun play() {
        playing = true
        super.play()
        directStream?.output?.play()
    }

    override fun pause() {
        playing = false
        directStream?.output?.pause()
        super.pause()
    }

    override fun playToEndOfStream() {
        val stream = directStream
        if (stream == null) super.playToEndOfStream() else if (!stream.stopped) {
            stream.stopped = true
            stream.output.stop()
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean) = directStream?.positionUs ?: super.getCurrentPositionUs(sourceEnded)
    override fun getAudioTrackBufferSizeUs() = directStream?.output?.let {
        Util.sampleCountToDurationUs(it.bufferSizeInFrames, it.sampleRate)
    } ?: super.getAudioTrackBufferSizeUs()
    override fun hasPendingData() = directStream?.pending ?: super.hasPendingData()
    override fun isEnded(): Boolean {
        val ended = directStream?.let { it.stopped && !it.pending } ?: super.isEnded()
        if (ended) route.clearPreference()
        return ended
    }

    override fun setAudioSessionId(audioSessionId: Int) {
        if (sessionId != audioSessionId && directStream != null) reconfigure = true
        sessionId = audioSessionId
        super.setAudioSessionId(audioSessionId)
    }

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        if (this.audioAttributes != audioAttributes && directStream != null) reconfigure = true
        super.setAudioAttributes(audioAttributes)
    }

    override fun setVolume(volume: Float) {
        directStream?.output?.setVolume(volume)
        super.setVolume(volume)
        route.volume = volume
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        parameters = if (mode() == AudioOutputMode.BitPerfect) PlaybackParameters.DEFAULT else playbackParameters
        processors.onSpeedChangeRequested(parameters)
        super.setPlaybackParameters(parameters)
        route.speed = parameters.speed
    }

    override fun getPlaybackParameters(): PlaybackParameters = parameters

    override fun handleDiscontinuity() {
        processors.onDiscontinuity()
        directStream?.discontinuity = true
        super.handleDiscontinuity()
    }

    override fun flush() {
        processors.onDiscontinuity()
        probe.reset()
        directStream?.output?.release()
        directStream = null
        writing = false
        draining = false
        reconfigure = true
        super.flush()
    }

    override fun reset() {
        flush()
        playing = false
        config = null
        super.reset()
    }

    override fun release() {
        flush()
        super.release()
    }

    override fun getAudioCapabilities() = tracks.audioCapabilities
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
        else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport = AudioOffloadSupport.DEFAULT_UNSUPPORTED
    override fun setOffloadMode(offloadMode: Int) = super.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED)

    /** 时钟取 Media3 输出头，帧数只用于限制尾部位置。转换仅在输入输出编码不同时发生。 */
    private inner class DirectPcm(
        val output: AudioOutput, val input: Format, target: Format, config: AudioOutputProvider.OutputConfig,
    ) : AudioOutput.Listener {
        private val track = AudioSink.AudioTrackConfig(config.encoding, config.sampleRate, config.channelMask,
            false, false, config.bufferSize)
        private var lastWriteMs = 0L
        init {
            output.addListener(this)
            listener?.onAudioTrackInitialized(track)
            if (sessionId != output.audioSessionId) {
                sessionId = output.audioSessionId
                listener?.onAudioSessionIdChanged(sessionId)
            }
        }

        override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) {
            if (directStream === this) listener?.onPositionAdvancing(playoutStartSystemTimeMs)
        }

        override fun onUnderrun() {
            if (directStream === this) listener?.onUnderrun(track.bufferSize,
                Util.usToMs(audioTrackBufferSizeUs), SystemClock.elapsedRealtime() - lastWriteMs)
        }

        override fun onReleased() { listener?.onAudioTrackReleased(track) }
        override fun onOffloadDataRequest() = Unit
        override fun onOffloadPresentationEnded() = Unit

        private val frameSize = Util.getPcmFrameSize(target.pcmEncoding, target.channelCount)
        private val converter = when {
            target.pcmEncoding == input.pcmEncoding -> null
            target.pcmEncoding == C.ENCODING_PCM_24BIT -> FlacPcm24Processor()
            else -> ToFloatPcmAudioProcessor()
        }?.apply {
            configure(AudioProcessor.AudioFormat(input))
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }
        private var converted: ByteBuffer? = null
        private var written = 0L
        private var origin = AudioSink.CURRENT_POSITION_NOT_SET
        var discontinuity = true
        var stopped = false
        private val durationUs get() = Util.sampleCountToDurationUs(written / frameSize, input.sampleRate)
        val positionUs get() = if (origin == AudioSink.CURRENT_POSITION_NOT_SET) origin
            else origin + minOf(output.positionUs, durationUs)
        val pending get() = output.positionUs < durationUs

        fun write(buffer: ByteBuffer, timeUs: Long): Boolean {
            if (!buffer.hasRemaining()) return true
            if (discontinuity) {
                origin = timeUs - durationUs
                discontinuity = false
            }
            val bytes = converter?.let {
                converted ?: run {
                    it.queueInput(buffer.duplicate().order(buffer.order()))
                    it.output.also { data -> converted = data }
                }
            } ?: buffer
            val start = bytes.position()
            val handled = try {
                output.write(bytes, 1, timeUs)
            } catch (failure: AudioOutput.WriteException) {
                throw AudioSink.WriteException(failure.errorCode, input, failure.isRecoverable)
            }
            lastWriteMs = SystemClock.elapsedRealtime()
            written += bytes.position() - start
            if (handled) {
                buffer.position(buffer.limit())
                converted = null
            }
            return handled
        }
    }
}

/** 仅还原 STREAMINFO 确认的 24 位 FLAC。Float32 可精确表示所有 n / 2²³，不经过 16 位中间值。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FlacPcm24Processor : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) = AudioProcessor.AudioFormat(
        inputAudioFormat.sampleRate, inputAudioFormat.channelCount, C.ENCODING_PCM_24BIT,
    )

    override fun queueInput(inputBuffer: ByteBuffer) {
        val output = replaceOutputBuffer(inputBuffer.remaining() / 4 * 3)
        while (inputBuffer.hasRemaining()) {
            val value = (inputBuffer.float * 8_388_608f).toInt().coerceIn(-8_388_608, 8_388_607)
            output.putShort(value.toShort()).put((value shr 16).toByte())
        }
        output.flip()
    }
}
