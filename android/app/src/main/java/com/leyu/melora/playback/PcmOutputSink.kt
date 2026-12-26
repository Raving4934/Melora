package com.leyu.melora.playback

import android.os.Build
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
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import com.google.common.primitives.ImmutableIntArray
import com.leyu.melora.playback.local.MELORA_DSD_MIME_TYPE
import com.leyu.melora.playback.local.isValidDsdByteRate
import com.leyu.melora.playback.usb.DsdBlockReason
import com.leyu.melora.playback.usb.DsdCarrier
import com.leyu.melora.playback.usb.DsdModeDecision
import com.leyu.melora.playback.usb.RealUsbStreamBridge
import com.leyu.melora.playback.usb.UsbAudioDeviceSession
import com.leyu.melora.playback.usb.UsbDirectAudioOutput
import com.leyu.melora.playback.usb.UsbExclusiveAudio
import com.leyu.melora.playback.usb.selectDsdOutputMode
import java.nio.ByteBuffer
import kotlin.math.abs

/** 原始 PCM、DSD 直通与浮点处理共用同一个硬件输出、排空协议与播放头。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmOutputSink(
    private val outputs: AudioOutputProvider,
    private val effects: PcmEffectsAudioProcessor,
    private val probe: AudioOutputProbe,
    private val route: PcmOutputRoute,
    private val audioCapabilities: () -> AudioCapabilities?,
    private val attachUsb: (UsbDirectAudioOutput) -> AudioOutput = { it },
) : AudioSink {
    var flacBits = 0
    private val processors = PlaybackAudioProcessorChain(effects)
    private var clock = Clock.DEFAULT
    private var config: AudioSink.AudioSinkConfig? = null
    private var stream: Stream? = null
    private var releasing: Stream? = null
    private var pipeline: AudioPipeline? = null
    private var activeDsdDecision: DsdModeDecision? = null
    private val pendingDsd = ArrayDeque<DsdTail>()
    private var failedDsd: DsdCarrier? = null
    private var playing = false
    private var listener: AudioSink.Listener? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var attributes = AudioAttributes.DEFAULT
    private var parameters = PlaybackParameters.DEFAULT
    private var applied = PlaybackParameters.DEFAULT
    private var newTrack = false
    private var reopen = false
    private var draining = false
    private var writing = false
    private var discontinuity = false
    private var expectedInputUs = C.TIME_UNSET
    private var offsetUs = C.TIME_UNSET

    override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
    override fun setClock(clock: Clock) {
        this.clock = clock
        outputs.setClock(clock)
    }
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offsetUs = outputStreamOffsetUs }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        config = audioSinkConfig
        newTrack = true
        failedDsd = null
    }

    // 载波撤销时按已完成的 USB 帧交接。等待下一次 render 再开流，暂停期间不启动设备。
    private fun retireInvalidUsb() {
        val current = stream ?: return
        val bridge = current.usb?.bridge ?: return
        if (!bridge.isClosed && (!bridge.dsdMode.isDirect ||
                evaluateDsdDecision(current.format, parameters, UsbExclusiveAudio.state.value) === activeDsdDecision)
        ) return
        current.takeDsdTail()?.let(pendingDsd::addFirst)
        releaseStream()
        resetPipeline()
    }

    private fun resumeDsd(): Boolean {
        retireInvalidUsb()
        while (pendingDsd.isNotEmpty()) {
            val tail = pendingDsd.first()
            if (!write(tail.bytes, tail.timeUs)) return false
            pendingDsd.removeFirst()
            newTrack = tail.request !== (pendingDsd.firstOrNull()?.request ?: config)
        }
        return true
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean =
        resumeDsd() && write(buffer, presentationTimeUs)

    private fun write(buffer: ByteBuffer, presentationTimeUs: Long): Boolean {
        if (!writing) {
            val request = pendingDsd.firstOrNull()?.request ?: checkNotNull(config)
            val format = request.format
            // 对照相邻输入包，排除裁剪、变速、重采样及输出短写对帧数的影响。
            if (!newTrack && expectedInputUs != C.TIME_UNSET && presentationTimeUs != C.TIME_UNSET &&
                abs(presentationTimeUs - expectedInputUs) > 200_000L
            ) discontinuity = true
            if (!prepare(request, presentationTimeUs)) return false
            expectedInputUs = if (format.sampleMimeType == MimeTypes.AUDIO_RAW && presentationTimeUs != C.TIME_UNSET) {
                val frames = buffer.remaining() / Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
                presentationTimeUs + Util.sampleCountToDurationUs(frames.toLong(), format.sampleRate)
            } else C.TIME_UNSET
        }
        val current = checkNotNull(stream)
        if (current.usb?.failed == true) return false
        current.timeUs = presentationTimeUs
        writing = !(pipeline?.write(buffer, current::write) ?: current.write(buffer))
        if (!writing) route.updateProcessing()
        if (current.output.isStalled) {
            if (current.usb != null) return false
            releaseStream()
            flush()
            return true
        }
        return !writing
    }

    private fun evaluateDsdDecision(
        format: Format, speed: PlaybackParameters, usbState: UsbExclusiveAudio.Snapshot,
    ): DsdModeDecision {
        val session = usbState.activeSession
        val confirmed = session?.confirmedDsd?.value
        if (confirmed != null && failedDsd === confirmed) return DsdBlockReason.OPEN_FAILED
        val volume = usbState.volume
        val swVolumeUnity = volume.hardware.supported || (volume.allowsDirectDsd &&
            !usbState.userMuted && usbState.userVolumeFraction == 1f && route.volume == 1f)
        return selectDsdOutputMode(
            dsdBitRate = format.sampleRate * 8,
            channels = format.channelCount,
            exclusiveUsbActive = session != null,
            dspOrEqActive = effects.requestedPreset.enabled,
            speedIsUnity = speed == PlaybackParameters.DEFAULT,
            swVolumeIsUnity = swVolumeUnity,
            confirmed = confirmed,
        )
    }

    private fun prepare(request: AudioSink.AudioSinkConfig, presentationTimeUs: Long): Boolean {
        val format = request.format
        val isDsd = format.sampleMimeType == MELORA_DSD_MIME_TYPE
        val speed = parameters
        val clean = speed == PlaybackParameters.DEFAULT && !effects.requestedPreset.enabled && route.volume == 1f
        val usb = UsbExclusiveAudio.state.value
        val session = usb.activeSession
        if (usb.switching) return false
        if (session?.isClosing == true) {
            UsbExclusiveAudio.onStreamFailure(session)
            return false
        }
        val dsdDecision = if (isDsd) evaluateDsdDecision(format, speed, usb) else null
        val prevDecision = activeDsdDecision
        val targetDirectDsd = dsdDecision as? DsdCarrier
        val dsdModeChanged = (prevDecision as? DsdCarrier) !== targetDirectDsd
        if (dsdDecision != null && !newTrack && !draining && !dsdModeChanged && prevDecision != dsdDecision) {
            activeDsdDecision = dsdDecision
            route.updateDsdState(format.sampleRate * 8, dsdDecision)
        }
        // 非阻塞短写必须先用原配置续写，排空一旦开始即使新请求撤回也要完成。
        // Float32 可精确承载 24 位 FLAC，但无法恢复解码器已丢失的 32 位整数精度。
        val sourceEncoding = when {
            isDsd -> C.ENCODING_PCM_32BIT
            format.pcmEncoding == C.ENCODING_PCM_FLOAT && flacBits == 24 -> C.ENCODING_PCM_24BIT
            else -> format.pcmEncoding
        }
        val exact = !isDsd && request.outputChannelMapping == null &&
            !(format.pcmEncoding == C.ENCODING_PCM_FLOAT && flacBits > 24)
        val changeOutput = reopen || dsdModeChanged ||
            (isDsd != (prevDecision != null)) ||
            route.needsReopen(clean && exact, sourceEncoding)
        val continuous = !newTrack && !discontinuity
        if (continuous && !draining && !changeOutput && applied == speed) return true
        // 下一块输入才确定切速。此前撤回请求时不能把自然曲尾当作变速尾包。
        if (continuous) processors.onSpeedChangeRequested(speed)
        draining = true
        if (!drain(newTrack)) return false
        if (!continuous) processors.onDiscontinuity()
        val effectiveFormat = if (isDsd) {
            format.buildUpon().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(sourceEncoding)
                .setSampleRate(if (format.sampleRate % 44_100 == 0) 88_200 else 96_000)
                .build()
        } else format
        val encoding = when (sourceEncoding) {
            C.ENCODING_PCM_16BIT -> sourceEncoding
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT ->
                if (Build.VERSION.SDK_INT >= 31 || session != null) sourceEncoding else C.ENCODING_PCM_FLOAT
            else -> C.ENCODING_PCM_FLOAT
        }
        val channels = request.outputChannelMapping?.length() ?: effectiveFormat.channelCount
        val outputFormat = effectiveFormat.buildUpon().setChannelCount(channels)
            .setChannelMask(if (request.outputChannelMapping == null) effectiveFormat.channelMask else Format.NO_VALUE)
            .setPcmEncoding(encoding).build()
        val previous = stream
        val targetFormat = if (targetDirectDsd != null) format else outputFormat
        if (previous != null && (changeOutput || previous.stopped || !previous.matches(targetFormat, targetDirectDsd))) {
            previous.stop()
            if (previous.pending) return false
            releaseStream()
        }
        // 海信旧音轨异步释放完成前建轨会退回系统混音，由下一轮渲染继续。
        if (releasing != null) return false
        // 排空期间若设备已经更换，下一次按新会话重新协商。
        if (usb.generation != UsbExclusiveAudio.state.value.generation) return false
        // stop() 会同步发布旧曲目的输出信息。只在旧流排空后切换曲目标识。
        val dsdBitRate = if (isDsd) format.sampleRate * 8 else 0
        route.configure(request, speed.speed, clean && exact, sourceEncoding, dsdBitRate, dsdDecision, usb.generation)
        pipeline?.close()
        pipeline = null
        val directStream = if (targetDirectDsd != null && session != null) {
            stream ?: openUsb(session, format, targetDirectDsd)?.also(::startStream)
        } else null
        if (directStream != null && targetDirectDsd != null) {
            activeDsdDecision = targetDirectDsd
            directStream.dsdRequest = request
            directStream.mark(presentationTimeUs, speed.speed)
        } else {
            val fallbackDecision = if (targetDirectDsd != null) {
                failedDsd = targetDirectDsd
                DsdBlockReason.OPEN_FAILED
            } else dsdDecision
            if (fallbackDecision != dsdDecision) {
                route.updateDsdState(dsdBitRate, fallbackDecision)
            }
            val current = stream ?: if (session != null) {
                openUsb(session, outputFormat) ?: run {
                    UsbExclusiveAudio.onStreamFailure(session)
                    return false
                }
            } else openAndroid(outputFormat, effectiveFormat)
            if (stream == null) startStream(current)
            val start = newTrack && (offsetUs == C.TIME_UNSET || presentationTimeUs <= offsetUs)
            if (route.direct && effects.isActive) effects.reset()
            val requestedMap = request.outputChannelMapping
            val channelMapping = when {
                requestedMap == null && effectiveFormat.channelCount == 1 && current.format.channelCount == 2 ->
                    ImmutableIntArray.of(0, 0)
                requestedMap?.length() == 1 && current.format.channelCount == 2 ->
                    ImmutableIntArray.of(requestedMap[0], requestedMap[0])
                else -> requestedMap
            }
            val pcmPipe = PcmPipeline(effectiveFormat, channelMapping, current.format.pcmEncoding, start,
                effectsEnabled = !route.direct, speed = speed, chain = processors, outputRate = current.format.sampleRate)
            pipeline = if (isDsd) {
                DsdToPcmPipeline(format.sampleRate, format.channelCount, effectiveFormat.sampleRate, pcmPipe)
            } else pcmPipe
            activeDsdDecision = fallbackDecision
            current.mark(presentationTimeUs, speed.speed)
        }
        applied = speed
        newTrack = false
        discontinuity = false
        draining = false
        reopen = false
        return true
    }

    private fun startStream(current: Stream) {
        stream = current
        current.output.setVolume(route.volume)
        if (playing) current.output.play()
    }

    private fun openUsb(session: UsbAudioDeviceSession, preferred: Format, dsd: DsdCarrier? = null): Stream? {
        val opened = if (dsd != null) session.openDsdStream(dsd) else {
            val bits = Util.getPcmFrameSize(preferred.pcmEncoding, 1) * 8
            session.openPcmStream(preferred.sampleRate, bits, preferred.channelCount)
        } ?: return null
        val usb = UsbDirectAudioOutput(RealUsbStreamBridge(session, opened), sessionId,
            onFailure = { UsbExclusiveAudio.onStreamFailure(session) }, nowMs = clock::elapsedRealtime)
        val config = usb.outputConfig(attributes)
        val actual = if (dsd != null) preferred else preferred.buildUpon()
            .setPcmEncoding(config.encoding).setSampleRate(opened.sampleRate)
            .setChannelCount(opened.alt.channels)
            .setChannelMask(if (opened.alt.channels == preferred.channelCount) preferred.channelMask else Format.NO_VALUE)
            .build()
        return Stream(usb, preferred, actual, config, dsd)
    }

    private fun openAndroid(preferred: Format, input: Format): Stream {
        var failure: Exception? = null
        val encodings = when (preferred.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> listOf(C.ENCODING_PCM_16BIT)
            C.ENCODING_PCM_FLOAT -> listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
            else -> listOf(preferred.pcmEncoding, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        }
        // 705.6/768 kHz 先折半到同族可处理档，再逐档尝试所有字宽。
        val sourceRate = preferred.sampleRate
        val rate = if (sourceRate > PCM_PROCESSING_RATES.last) sourceRate / 2 else sourceRate
        val rates = if (sourceRate >= 352_800)
            intArrayOf(rate, rate / 2, rate / 4, rate / 8) else intArrayOf(rate)
        for (sampleRate in rates) for (encoding in encodings) {
            val format = preferred.buildUpon().setSampleRate(sampleRate).setPcmEncoding(encoding).build()
            val spec = AudioOutputProvider.FormatConfig.Builder(format).setAudioAttributes(attributes)
                .setAudioSessionId(sessionId).setEnableHighResolutionPcmOutput(true).build()
            val outConfig: AudioOutputProvider.OutputConfig
            val output = try {
                outConfig = outputs.getOutputConfig(spec)
                if (outConfig.sampleRate !in PCM_PROCESSING_RATES) continue
                outputs.getAudioOutput(outConfig)
            } catch (error: AudioOutputProvider.ConfigurationException) {
                failure = error
                continue
            } catch (error: AudioOutputProvider.InitializationException) {
                failure = error
                continue
            } catch (error: IllegalStateException) {
                // 个别设备的 getMinBufferSize 拒绝了声明支持的格式。
                failure = error
                continue
            }
            val actualFormat = format.buildUpon()
                .setPcmEncoding(outConfig.encoding)
                .setSampleRate(outConfig.sampleRate)
                .build()
            return Stream(output, preferred, actualFormat, outConfig)
        }
        throw AudioSink.InitializationException("PCM output unavailable", 0, input, false, failure)
    }

    override fun play() {
        retireInvalidUsb()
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
        if (resumeDsd() && drain(true)) stream?.stop()
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean) =
        stream?.positionUs ?: pendingDsd.firstOrNull()?.timeUs ?: AudioSink.CURRENT_POSITION_NOT_SET
    override fun getAudioTrackBufferSizeUs() = stream?.output?.let {
        Util.sampleCountToDurationUs(it.bufferSizeInFrames, it.sampleRate)
    } ?: C.TIME_UNSET
    override fun hasPendingData() = pendingDsd.isNotEmpty() || stream?.pending == true
    override fun isEnded(): Boolean {
        val usb = UsbExclusiveAudio.state.value
        if (usb.switching || usb.activeSession?.isClosing == true) return false
        retireInvalidUsb()
        if (pendingDsd.isNotEmpty()) return false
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
        val previous = route.volume
        if (activeDsdDecision != null && (previous == 1f) != (volume == 1f)) reopen = true
        stream?.output?.setVolume(volume)
        route.volume = volume
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        parameters = playbackParameters
        retireInvalidUsb()
    }

    override fun getPlaybackParameters(): PlaybackParameters = parameters
    override fun handleDiscontinuity() { discontinuity = true }

    fun releaseStream() {
        val current = stream ?: return
        if (route.waitsForWiredRelease()) releasing = current
        current.output.release()
        stream = null
    }

    override fun flush() {
        pendingDsd.clear()
        resetPipeline()
    }

    private fun resetPipeline() {
        processors.onDiscontinuity()
        pipeline?.reset()
        pipeline = null
        probe.reset()
        // 同曲跳转时渲染器已暂停。保留已协商的 USB 输出，避免清除、重新申请混音格式。
        val current = stream
        val reusable = current?.usb?.let { !it.failed && !it.bridge.isClosed } ?: route.hasUsbPreference
        if (reusable && !playing && current?.stopped == false) current.flush()
        else {
            releaseStream()
            activeDsdDecision = null
        }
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
        failedDsd = null
    }

    override fun release() {
        reset()
        outputs.release()
    }

    override fun getAudioCapabilities() = audioCapabilities()
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatSupport(format: Format): Int = when {
        format.sampleMimeType == MELORA_DSD_MIME_TYPE && format.channelCount == 2 && isValidDsdByteRate(format.sampleRate) ->
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        format.sampleMimeType != MimeTypes.AUDIO_RAW || !Util.isEncodingLinearPcm(format.pcmEncoding) ->
            AudioSink.SINK_FORMAT_UNSUPPORTED
        format.sampleRate != Format.NO_VALUE && format.sampleRate !in PCM_PROCESSING_RATES.first..768_000 ->
            AudioSink.SINK_FORMAT_UNSUPPORTED
        format.pcmEncoding == C.ENCODING_PCM_16BIT && format.sampleRate <= PCM_PROCESSING_RATES.last ->
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else -> AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
    }

    // 音乐播放器不启用视频隧道、静音跳过或平台附加效果。
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
    override fun getSkipSilenceEnabled() = false
    override fun enableTunnelingV21() = throw UnsupportedOperationException()
    override fun disableTunneling() = Unit
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit

    private data class DsdTail(val request: AudioSink.AudioSinkConfig, val timeUs: Long, val bytes: ByteBuffer)
    private data class Point(val startUs: Long, val mediaUs: Long, val speed: Float, val jump: Boolean)

    private inner class Stream(
        rawOutput: AudioOutput,
        private val requested: Format,
        val format: Format,
        config: AudioOutputProvider.OutputConfig,
        private val dsdDecision: DsdCarrier? = null,
    ) : AudioOutput.Listener {
        val usb = rawOutput as? UsbDirectAudioOutput
        val output = usb?.let(attachUsb) ?: rawOutput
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
                Util.usToMs(audioTrackBufferSizeUs), clock.elapsedRealtime() - lastWriteMs)
        }

        override fun onReleased() {
            if (releasing === this) releasing = null
            listener?.onAudioTrackReleased(track)
        }
        override fun onOffloadDataRequest() = Unit
        override fun onOffloadPresentationEnded() = Unit

        private val frameSize = if (dsdDecision != null) format.channelCount
        else Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
        private val points = ArrayDeque<Point>()
        private var playingPoint: Point? = null
        private var written = 0L
        var dsdRequest: AudioSink.AudioSinkConfig? = null
        var stopped = false
            private set
        var timeUs = 0L
        private val durationUs get() = Util.sampleCountToDurationUs(written / frameSize, format.sampleRate)
        val pending get(): Boolean {
            if (usb?.bridge?.isClosed == true) return false
            val head = output.positionUs
            return usb?.failed == true || head < durationUs
        }
        val positionUs: Long get() = mediaTime(minOf(output.positionUs, durationUs))

        fun takeDsdTail(): DsdTail? {
            val request = dsdRequest ?: return null
            val bytes = usb?.takePendingDsd() ?: return null
            val played = (written - bytes.size) / frameSize
            return DsdTail(request, mediaTime(Util.sampleCountToDurationUs(played, format.sampleRate)), ByteBuffer.wrap(bytes))
        }

        private fun mediaTime(head: Long): Long {
            // Media3 仅允许下一次位置读数回退。提前在写入时通知会被旧缓冲的读数消费。
            while (points.isNotEmpty() && points.first().startUs <= head) {
                val next = points.removeFirst()
                playingPoint = next
                if (next.jump) listener?.onPositionDiscontinuity()
            }
            val point = playingPoint ?: return AudioSink.CURRENT_POSITION_NOT_SET
            return point.mediaUs + ((head - point.startUs) * point.speed.toDouble()).toLong()
        }

        // 同规格的下一段沿用本次协商结果。时钟和帧长仍以实际输出为准。
        fun matches(target: Format, targetDsdDecision: DsdCarrier?) =
            dsdDecision == targetDsdDecision &&
                requested.sampleMimeType == target.sampleMimeType &&
                requested.sampleRate == target.sampleRate &&
                requested.pcmEncoding == target.pcmEncoding &&
                requested.channelCount == target.channelCount &&
                requested.channelMask == target.channelMask

        fun mark(timeUs: Long, speed: Float) {
            points.addLast(Point(durationUs, timeUs, speed, discontinuity && !newTrack))
        }

        // 跳转丢弃旧 PCM 和倍速时间锚点。下一帧仍由 prepare 校验格式和路由。
        fun flush() {
            output.flush()
            written = 0
            points.clear()
            playingPoint = null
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
            lastWriteMs = clock.elapsedRealtime()
            written += bytes.position() - start
            return handled
        }
    }
}

/** 将 Sonic 输出或解码器提供的浮点 PCM 写回宽整数音轨，24 位 FLAC 可逐样本精确还原。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FloatToWidePcmProcessor(private val encoding: Int) : BaseAudioProcessor() {
    private var floats = FloatArray(0)
    private var bytes = ByteArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat) = AudioProcessor.AudioFormat(
        inputAudioFormat.sampleRate, inputAudioFormat.channelCount, encoding,
    )

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val count = inputBuffer.remaining() / Float.SIZE_BYTES
        val stride = outputAudioFormat.bytesPerFrame / outputAudioFormat.channelCount
        val outBytes = count * stride
        if (floats.size < count) floats = FloatArray(count)
        if (bytes.size < outBytes) bytes = ByteArray(outBytes)
        inputBuffer.asFloatBuffer().get(floats, 0, count)
        inputBuffer.position(inputBuffer.limit())
        val fArr = floats
        val bArr = bytes
        when (encoding) {
            C.ENCODING_PCM_24BIT -> {
                var bi = 0
                for (i in 0 until count) {
                    val f = fArr[i]
                    val v = if (f >= -1f && f < 1f) {
                        val scaled = f * 8388608.0
                        (if (scaled >= 0.0) (scaled + 0.5).toInt() else (scaled - 0.5).toInt())
                            .coerceIn(-8388608, 8388607)
                    } else if (f.isFinite()) {
                        if (f >= 1f) 8388607 else -8388608
                    } else {
                        0
                    }
                    bArr[bi] = v.toByte()
                    bArr[bi + 1] = (v shr 8).toByte()
                    bArr[bi + 2] = (v shr 16).toByte()
                    bi += 3
                }
            }
            C.ENCODING_PCM_32BIT -> {
                var bi = 0
                for (i in 0 until count) {
                    val f = fArr[i]
                    val v = if (f >= -1f && f < 1f) {
                        val scaled = f * 2147483648.0
                        (if (scaled >= 0.0) (scaled + 0.5).toLong() else (scaled - 0.5).toLong())
                            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                    } else if (f.isFinite()) {
                        if (f >= 1f) Int.MAX_VALUE else Int.MIN_VALUE
                    } else {
                        0
                    }
                    bArr[bi] = v.toByte()
                    bArr[bi + 1] = (v shr 8).toByte()
                    bArr[bi + 2] = (v shr 16).toByte()
                    bArr[bi + 3] = (v shr 24).toByte()
                    bi += 4
                }
            }
            else -> {
                val output = replaceOutputBuffer(outBytes)
                for (i in 0 until count) {
                    output.putPcmSample(i * stride, encoding, fArr[i].toDouble())
                }
                output.position(outBytes)
                output.flip()
                return
            }
        }
        val output = replaceOutputBuffer(outBytes)
        output.put(bArr, 0, outBytes)
        output.flip()
    }

    override fun onReset() {
        floats = FloatArray(0)
        bytes = ByteArray(0)
    }
}
