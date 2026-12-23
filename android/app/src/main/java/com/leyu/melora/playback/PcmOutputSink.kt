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
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import java.nio.ByteBuffer

/** 原始 PCM 和浮点处理共用同一个硬件输出、排空协议与播放头。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmOutputSink(
    private val outputs: AudioOutputProvider,
    private val effects: PcmEffectsAudioProcessor,
    private val probe: AudioOutputProbe,
    private val route: PcmOutputRoute,
    private val mode: () -> AudioOutputMode,
    private val tracks: AudioTrackAudioOutputProvider,
    private val sampleRate: () -> Int,
    private val gainMode: () -> ReplayGainMode,
) : AudioSink {
    var flacBits = 0
    var replayGain = ReplayGain.None
    private val processors = PlaybackAudioProcessorChain(effects)
    private var config: AudioSink.AudioSinkConfig? = null
    private var stream: Stream? = null
    private var pipeline: PcmPipeline? = null
    private var playing = false
    private var listener: AudioSink.Listener? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var attributes = AudioAttributes.DEFAULT
    private var parameters = PlaybackParameters.DEFAULT
    private var applied = PlaybackParameters.DEFAULT
    private var rate = 0
    private var gain = ReplayGainMode.Off
    private var newTrack = false
    private var reopen = false
    private var draining = false
    private var writing = false
    private var discontinuity = false
    private var offsetUs = C.TIME_UNSET

    override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
    override fun setClock(clock: Clock) = outputs.setClock(clock)
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offsetUs = outputStreamOffsetUs }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        config = audioSinkConfig
        newTrack = true
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!writing && !prepare(presentationTimeUs)) return false
        val current = checkNotNull(stream)
        if (discontinuity && !writing) {
            current.mark(presentationTimeUs, applied.speed)
            listener?.onPositionDiscontinuity()
            discontinuity = false
        }
        current.timeUs = presentationTimeUs
        writing = !checkNotNull(pipeline).write(buffer, current::write)
        if (!writing) route.updateProcessing()
        if (current.output.isStalled) {
            releaseStream()
            flush()
            return true
        }
        return !writing
    }

    private fun prepare(presentationTimeUs: Long): Boolean {
        val request = checkNotNull(config)
        val target = mode()
        val strict = target == AudioOutputMode.BitPerfect
        val desiredRate = if (strict) 0 else sampleRate()
        val desiredGain = if (strict) ReplayGainMode.Off else gainMode()
        val speed = if (strict) PlaybackParameters.DEFAULT else parameters
        val format = request.format
        val outputRate = desiredRate.takeIf { it > 0 } ?: format.sampleRate
        // 非阻塞短写必须先用原配置续写，排空一旦开始即使新请求撤回也要完成。
        val changeOutput = reopen || route.reopen || target != route.mode
        if (!newTrack && !draining && !changeOutput &&
            applied == speed && rate == desiredRate && gain == desiredGain) return true
        draining = true
        if (!drain(newTrack)) return false
        if (newTrack || strict) processors.onDiscontinuity()
        val encoding = when {
            outputRate != format.sampleRate -> C.ENCODING_PCM_FLOAT
            format.pcmEncoding == C.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
            Build.VERSION.SDK_INT >= 31 && format.pcmEncoding in
                intArrayOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT) -> format.pcmEncoding
            Build.VERSION.SDK_INT >= 31 && target != AudioOutputMode.Auto &&
                format.pcmEncoding == C.ENCODING_PCM_FLOAT && flacBits == 24 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_FLOAT
        }
        val channels = request.outputChannelMapping?.length() ?: format.channelCount
        val outputFormat = format.buildUpon().setSampleRate(outputRate).setChannelCount(channels)
            .setChannelMask(if (request.outputChannelMapping == null) format.channelMask else Format.NO_VALUE)
            .setPcmEncoding(encoding).build()
        val previous = stream
        if (previous != null && (changeOutput || previous.stopped || !previous.matches(outputFormat))) {
            previous.stop()
            if (previous.pending) return false
            releaseStream()
        }
        // stop() 会同步发布旧曲目的输出信息。只在旧流排空后切换增益和曲目标识。
        effects.setReplayGain(replayGain.linearGain(desiredGain))
        val exact = strict && encoding == format.pcmEncoding && request.outputChannelMapping == null
        route.configure(target, request, outputFormat, speed.speed, exact)
        val current = stream ?: open(outputFormat, format).also { stream = it }
        val start = newTrack && (offsetUs == C.TIME_UNSET || presentationTimeUs <= offsetUs)
        if (strict && effects.isActive) effects.reset()
        pipeline = PcmPipeline(request, current.format.pcmEncoding, current.format.sampleRate, start,
            effectsEnabled = !strict, speed = speed, chain = processors)
        current.mark(presentationTimeUs, speed.speed)
        rate = desiredRate
        gain = desiredGain
        applied = speed
        newTrack = false
        discontinuity = false
        draining = false
        reopen = false
        return true
    }

    private fun open(preferred: Format, input: Format): Stream {
        var failure: Exception? = null
        val encodings = when (preferred.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> listOf(C.ENCODING_PCM_16BIT)
            C.ENCODING_PCM_FLOAT -> listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
            else -> listOf(preferred.pcmEncoding, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        }
        for (hz in setOf(preferred.sampleRate, input.sampleRate)) for (encoding in encodings) {
            val format = preferred.buildUpon().setSampleRate(hz).setPcmEncoding(encoding).build()
            val spec = AudioOutputProvider.FormatConfig.Builder(format).setAudioAttributes(attributes)
                .setAudioSessionId(sessionId).setEnableHighResolutionPcmOutput(true).build()
            try {
                val config = outputs.getOutputConfig(spec)
                val output = outputs.getAudioOutput(config)
                val result = Stream(output, format, config)
                output.setVolume(route.volume)
                if (playing) output.play()
                return result
            } catch (error: AudioOutputProvider.ConfigurationException) {
                failure = error
            } catch (error: AudioOutputProvider.InitializationException) {
                failure = error
                route.clearPreference()
            } catch (error: IllegalStateException) {
                // 个别设备的 getMinBufferSize 拒绝了声明支持的格式。
                failure = error
            }
        }
        throw AudioSink.InitializationException("PCM output unavailable", 0, input, false, failure)
    }

    override fun play() {
        playing = true
        stream?.output?.play()
    }

    override fun pause() {
        playing = false
        stream?.output?.pause()
    }

    private fun drain(end: Boolean): Boolean {
        val current = stream ?: return true
        return pipeline?.drain(end, current::write) != false
    }

    override fun playToEndOfStream() {
        if (drain(true)) stream?.stop()
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean) = stream?.positionUs ?: AudioSink.CURRENT_POSITION_NOT_SET
    override fun getAudioTrackBufferSizeUs() = stream?.output?.let {
        Util.sampleCountToDurationUs(it.bufferSizeInFrames, it.sampleRate)
    } ?: C.TIME_UNSET
    override fun hasPendingData() = stream?.pending == true
    override fun isEnded(): Boolean {
        val ended = stream?.let { it.stopped && !it.pending } ?: true
        if (ended) route.clearPreference()
        return ended
    }

    override fun setAudioSessionId(audioSessionId: Int) {
        if (sessionId != audioSessionId) reopen = true
        sessionId = audioSessionId
    }

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        if (attributes != audioAttributes) reopen = true
        attributes = audioAttributes
    }

    override fun getAudioAttributes() = attributes
    override fun setVolume(volume: Float) {
        stream?.output?.setVolume(volume)
        route.volume = volume
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        parameters = if (mode() == AudioOutputMode.BitPerfect) PlaybackParameters.DEFAULT else playbackParameters
        processors.onSpeedChangeRequested(parameters)
    }

    override fun getPlaybackParameters(): PlaybackParameters = parameters
    override fun handleDiscontinuity() {
        processors.onDiscontinuity()
        discontinuity = true
    }

    fun releaseStream() {
        stream?.output?.release()
        stream = null
    }

    override fun flush() {
        processors.onDiscontinuity()
        pipeline?.reset()
        pipeline = null
        probe.reset()
        // 同曲跳转时渲染器已暂停。保留已协商的 USB 输出，避免清除、重新申请混音格式。
        if (route.hasUsbPreference && !playing && stream?.stopped == false) stream?.flush() else releaseStream()
        writing = false
        draining = false
        newTrack = true
    }

    override fun reset() {
        releaseStream()
        flush()
        playing = false
        config = null
        offsetUs = C.TIME_UNSET
    }

    override fun release() {
        reset()
        outputs.release()
    }

    override fun getAudioCapabilities() = tracks.audioCapabilities
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatSupport(format: Format): Int = when {
        format.sampleMimeType != MimeTypes.AUDIO_RAW || !Util.isEncodingLinearPcm(format.pcmEncoding) ->
            AudioSink.SINK_FORMAT_UNSUPPORTED
        format.pcmEncoding == C.ENCODING_PCM_16BIT -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else -> AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
    }

    // 音乐播放器不启用视频隧道、静音跳过或平台附加效果。
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
    override fun getSkipSilenceEnabled() = false
    override fun enableTunnelingV21() = throw UnsupportedOperationException()
    override fun disableTunneling() = Unit
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit

    private data class Point(val startUs: Long, val mediaUs: Long, val speed: Float)

    private inner class Stream(
        val output: AudioOutput, val format: Format, config: AudioOutputProvider.OutputConfig,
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
            if (stream === this) listener?.onPositionAdvancing(playoutStartSystemTimeMs)
        }

        override fun onUnderrun() {
            if (stream === this) listener?.onUnderrun(track.bufferSize,
                Util.usToMs(audioTrackBufferSizeUs), SystemClock.elapsedRealtime() - lastWriteMs)
        }

        override fun onReleased() { listener?.onAudioTrackReleased(track) }
        override fun onOffloadDataRequest() = Unit
        override fun onOffloadPresentationEnded() = Unit

        private val frameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
        private val points = ArrayDeque<Point>()
        private var written = 0L
        var stopped = false
            private set
        var timeUs = 0L
        private val durationUs get() = Util.sampleCountToDurationUs(written / frameSize, format.sampleRate)
        val pending get() = output.positionUs < durationUs
        val positionUs: Long get() {
            val head = minOf(output.positionUs, durationUs)
            while (points.size > 1 && points[1].startUs <= head) points.removeFirst()
            val point = points.firstOrNull() ?: return AudioSink.CURRENT_POSITION_NOT_SET
            return point.mediaUs + ((head - point.startUs) * point.speed.toDouble()).toLong()
        }

        fun matches(target: Format) = format.sampleRate == target.sampleRate && format.pcmEncoding == target.pcmEncoding &&
            format.channelCount == target.channelCount && format.channelMask == target.channelMask

        fun mark(timeUs: Long, speed: Float) {
            points.addLast(Point(durationUs, timeUs, speed))
        }

        // 跳转丢弃旧 PCM 和倍速时间锚点。下一帧仍由 prepare 校验格式和路由。
        fun flush() {
            output.flush()
            written = 0
            points.clear()
        }

        fun stop() {
            if (!stopped) output.stop()
            stopped = true
        }

        fun write(bytes: ByteBuffer): Boolean {
            if (!bytes.hasRemaining()) return true
            val start = bytes.position()
            val handled = try {
                output.write(bytes, 1, timeUs)
            } catch (failure: AudioOutput.WriteException) {
                throw AudioSink.WriteException(failure.errorCode, format, failure.isRecoverable)
            }
            lastWriteMs = SystemClock.elapsedRealtime()
            written += bytes.position() - start
            return handled
        }
    }
}

/** 将 Sonic 输出或解码器提供的浮点 PCM 写回宽整数音轨，24 位 FLAC 可逐样本精确还原。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FloatToWidePcmProcessor(private val encoding: Int) : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) = AudioProcessor.AudioFormat(
        inputAudioFormat.sampleRate, inputAudioFormat.channelCount, encoding,
    )

    override fun queueInput(inputBuffer: ByteBuffer) {
        val stride = outputAudioFormat.bytesPerFrame / outputAudioFormat.channelCount
        val output = replaceOutputBuffer(inputBuffer.remaining() / Float.SIZE_BYTES * stride)
        while (inputBuffer.hasRemaining()) {
            output.putPcmSample(output.position(), encoding, inputBuffer.float.toDouble())
            output.position(output.position() + stride)
        }
        output.flip()
    }
}
