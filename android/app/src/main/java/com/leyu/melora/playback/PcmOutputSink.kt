package com.leyu.melora.playback

import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Timeline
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
import com.leyu.melora.playback.local.PcmTrackEnd
import com.leyu.melora.playback.local.isValidDsdByteRate
import com.leyu.melora.playback.local.trimPcm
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

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Timeline.mediaItemForPeriod(uid: Any?): MediaItem? {
    val index = getIndexOfPeriod(uid ?: return null)
    if (index == C.INDEX_UNSET) return null
    val window = getPeriod(index, Timeline.Period()).windowIndex
    return getWindow(window, Timeline.Window()).mediaItem
}

/** 在 Media3 配置输入时固定文件身份，后续排空、换设备及 DSD 交接都沿用该输入。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackInput(config: AudioSink.AudioSinkConfig) {
    val format = config.format
    private val mapping = config.outputChannelMapping
    val dsdBitRate = if (format.sampleMimeType == MELORA_DSD_MIME_TYPE) format.sampleRate * 8 else 0
    val sourceEncoding = if (dsdBitRate > 0) C.ENCODING_PCM_32BIT else format.pcmEncoding
    val exact = dsdBitRate == 0 && mapping == null
    val pcm = if (dsdBitRate == 0) format else format.buildUpon()
        .setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(sourceEncoding)
        .setSampleRate(if (format.sampleRate % 44_100 == 0) 88_200 else 96_000).build()
    private val channels = mapping?.length() ?: pcm.channelCount
    private val period = config.mediaPeriodId
    val key = config.timeline.mediaItemForPeriod(period?.periodUid)?.signalKey()

    fun samePcm(other: PlaybackInput): Boolean = period != null && period == other.period &&
        format.sampleMimeType == MimeTypes.AUDIO_RAW && format == other.format && mapping == other.mapping && key == other.key

    fun preferredPcm(wide: Boolean): Format {
        val encoding = when (sourceEncoding) {
            C.ENCODING_PCM_16BIT -> sourceEncoding
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT -> if (wide) sourceEncoding else C.ENCODING_PCM_FLOAT
            else -> C.ENCODING_PCM_FLOAT
        }
        if (mapping == null && encoding == pcm.pcmEncoding) return pcm
        return pcm.buildUpon().setChannelCount(channels)
            .setChannelMask(if (mapping == null) pcm.channelMask else Format.NO_VALUE)
            .setPcmEncoding(encoding).build()
    }

    fun mappingFor(outputChannels: Int): ImmutableIntArray? {
        if (channels != 1 || outputChannels != 2) return mapping
        val mono = mapping?.get(0) ?: 0
        return ImmutableIntArray.of(mono, mono)
    }
}

// 交接与建轨共用候选顺序。705.6/768 kHz 先折半到同族可处理档。
private fun androidPcmRates(sourceRate: Int): IntArray {
    if (sourceRate < 352_800) return intArrayOf(sourceRate)
    val rate = if (sourceRate > PCM_PROCESSING_RATES.last) sourceRate / 2 else sourceRate
    return intArrayOf(rate, rate / 2, rate / 4, rate / 8)
}

/** 仅海信有线高采样率输出需要在播放线程分阶段释放。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class WiredTrackRelease(
    private val selected: () -> Boolean,
    private val target: (Int) -> Boolean,
    private val post: (Runnable, Long) -> Boolean,
) {
    val pauseDelayMs get() = if (selected()) 90L else 0L
    private var waiting: AudioOutput? = null
    private var deferred: AudioOutput? = null
    private var readyAtMs = 0L

    fun ready(androidRate: Int?, nowMs: Long): Boolean {
        if (waiting == null && nowMs >= readyAtMs) return true
        if (androidRate != null && androidPcmRates(androidRate).any(target)) return false
        // 切出有线高采样率时只等常规释放回调，不延长交接。
        close()
        return waiting == null
    }

    fun release(output: AudioOutput, paused: Boolean, onError: (RuntimeException) -> Unit) {
        val delay = pauseDelayMs
        if (delay == 0L) return output.release()
        waiting = output
        if (!paused) return releaseNow(output)

        // 手动切歌时先让暂停跨过一个硬件周期（约 80 ms），避免立即 flush 占用直出约 300 ms。
        deferred = output
        val task = Runnable {
            if (deferred !== output) return@Runnable
            try {
                releaseNow(output)
            } catch (failure: RuntimeException) {
                onError(failure)
            }
        }
        if (!post(task, delay)) releaseNow(output)
    }

    private fun releaseNow(output: AudioOutput) {
        deferred = null
        try {
            output.release()
        } catch (failure: RuntimeException) {
            waiting = null
            throw failure
        }
    }

    fun onReleased(output: AudioOutput, stopped: Boolean, nowMs: Long) {
        if (waiting !== output) return
        waiting = null
        // 客户端回调后驱动仍可能占用直出约 26 ms。自然排空的音轨无需等待。
        readyAtMs = if (stopped) 0L else nowMs + 32L
    }

    // 播放线程退出时不能依赖队列中尚未执行的任务。
    fun close() { deferred?.let(::releaseNow) }
}

/** 原始 PCM、DSD 直通与浮点处理共用同一个硬件输出、排空协议与播放头。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PcmOutputSink(
    private val outputs: AudioOutputProvider,
    private val effects: PcmEffectsAudioProcessor,
    private val probe: AudioOutputProbe,
    private val route: PcmOutputRoute,
    private val audioCapabilities: () -> AudioCapabilities?,
    private val wiredRelease: WiredTrackRelease? = null,
    private val attachUsb: (UsbDirectAudioOutput) -> AudioOutput = { it },
) : AudioSink {
    private val processors = PlaybackAudioProcessorChain(effects)
    private var clock = Clock.DEFAULT
    private var config: PlaybackInput? = null
    private var stream: Stream? = null
    private var pipeline: AudioPipeline? = null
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
    private var changingSpeed = false
    private var writing = false
    private var discontinuity = false
    private var sourceStartUs = C.TIME_UNSET
    private var expectedInputUs = C.TIME_UNSET
    private var offsetUs = C.TIME_UNSET

    override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
    override fun setClock(clock: Clock) {
        this.clock = clock
        outputs.setClock(clock)
    }
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offsetUs = outputStreamOffsetUs }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val next = PlaybackInput(audioSinkConfig)
        // 同一播放段可能在首帧后再次上报相同格式。重建会丢掉尚未裁完的编码器延迟。
        if (!newTrack && config?.samePcm(next) == true) return
        config = next
        newTrack = true
        failedDsd = null
    }

    // 载波撤销时按已完成的 USB 帧交接。等待下一次 render 再开流，暂停期间不启动设备。
    private fun retireInvalidUsb() {
        val current = stream ?: return
        val bridge = current.usb?.bridge ?: return
        if (!bridge.isClosed && (!bridge.dsdMode.isDirect ||
                evaluateDsdDecision(current.format, parameters, UsbExclusiveAudio.state.value) === route.dsdDecision)
        ) return
        if (bridge.dsdMode.isDirect) current.usb.takePendingDsd()?.let { current.timeline.prependDsd(it, pendingDsd) }
        resetPipeline()
    }

    private fun resumeDsd(): Boolean {
        retireInvalidUsb()
        while (pendingDsd.isNotEmpty()) {
            val tail = pendingDsd.first()
            if (!write(tail.bytes, tail.timeUs)) return false
            pendingDsd.removeFirst()
            val next = pendingDsd.firstOrNull()
            newTrack = tail.request !== (next?.request ?: config)
            if (next?.jump == true) discontinuity = true
        }
        return true
    }

    fun trimSeekPrefix(buffer: ByteBuffer, frames: Long) {
        val format = checkNotNull(config).format
        val frameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
        val bytes = minOf(buffer.remaining().toLong(), frames * frameSize).toInt()
        buffer.position(buffer.position() + bytes)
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
                // MediaCodec 输出可能带非零偏移。只在首次写入时裁剪，短写续传沿用同一个 limit。
                val end = format.customData as? PcmTrackEnd
                if (end != null && offsetUs != C.TIME_UNSET) {
                    // Opus 首包已经去掉预跳过帧，后续包仍用原时间戳。末点及之后的整包也要丢弃。
                    val packetUs = maxOf(presentationTimeUs - offsetUs, end.preSkipUs)
                    buffer.trimPcm(format, 0, end.timeUs - packetUs, buffer.position())
                }
                val frames = buffer.remaining() / Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
                presentationTimeUs + Util.sampleCountToDurationUs(frames.toLong(), format.sampleRate)
            } else C.TIME_UNSET
        }
        val current = checkNotNull(stream)
        if (current.usb?.failed == true) return false
        current.timeUs = presentationTimeUs
        writing = !(pipeline?.write(buffer, current::write) ?: current.write(buffer))
        if (!writing) route.updateProcessing()
        return current.checkWrite(!writing, draining = false)
    }

    // 失速的 Android 音轨仍可能收下全部尾帧。排空时先释放旧轨，保留下一包供渲染器重试。
    private fun Stream.checkWrite(complete: Boolean, draining: Boolean): Boolean {
        if ((usb != null && draining && complete) || !output.isStalled) return complete
        if (usb != null) return false
        resetPipeline()
        return !draining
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

    private fun prepare(request: PlaybackInput, presentationTimeUs: Long): Boolean {
        val usb = UsbExclusiveAudio.state.value
        if (usb.switching) return false
        val session = usb.activeSession
        if (session?.isClosing == true) {
            UsbExclusiveAudio.onStreamFailure(session)
            return false
        }
        val speed = parameters
        val bypass = request.exact && speed == PlaybackParameters.DEFAULT && !effects.requestedPreset.enabled && route.volume == 1f
        val decision = if (request.dsdBitRate > 0) evaluateDsdDecision(request.format, speed, usb) else null
        val carrier = decision as? DsdCarrier
        val previous = route.dsdDecision
        val changeOutput = reopen || carrier !== (previous as? DsdCarrier) || (decision == null) != (previous == null) ||
            route.needsReopen(bypass, request.sourceEncoding)
        val continuous = !newTrack && !discontinuity
        val reuseSource = continuous && !changeOutput
        if (reuseSource && !draining && !changingSpeed && applied == speed) {
            if (previous != decision) route.updateDsdState(decision)
            return true
        }
        val activePipeline = pipeline
        if (activePipeline != null && (changingSpeed || (reuseSource && !draining))) {
            val current = checkNotNull(stream)
            changingSpeed = true
            // 排空期间若要换轨，先以旧倍速接回源处理器剩余的帧，再结束旧流。
            val changed = activePipeline.changeSpeed(if (reuseSource) speed else applied, current::write)
            if (!current.checkWrite(changed, draining = true)) return false
            changingSpeed = false
            if (reuseSource) {
                route.configure(request, speed.speed, bypass, decision, usb.generation)
                val timeUs = if (sourceStartUs == C.TIME_UNSET) presentationTimeUs
                else sourceStartUs + activePipeline.sourceDurationUs
                current.timeline.mark(timeUs, speed.speed, false)
                applied = speed
                return true
            }
        }
        // 非阻塞短写必须用原配置续写。开始排空后即使撤回请求也要完成。
        if (continuous) processors.onSpeedChangeRequested(speed)
        draining = true
        if (!drain(newTrack)) return false
        if (!continuous) processors.onDiscontinuity()
        val pcm = request.preferredPcm(Build.VERSION.SDK_INT >= 31 || session != null)
        val target = if (carrier == null) pcm else request.format
        if (!readyForOutput(target, carrier, changeOutput, usb)) return false

        // stop() 会同步发布旧曲的输出信息。旧流排空后再切换曲目标识和处理链。
        route.configure(request, speed.speed, bypass, decision, usb.generation)
        pipeline?.close()
        pipeline = null
        val current = stream ?: openOutput(session, request, pcm, carrier) ?: return false
        val directDsd = route.dsdDecision is DsdCarrier
        if ((directDsd || route.direct) && effects.isActive) effects.reset()
        // 原生 DSD 完全绕过 PCM 管线，上一段的淡入不能留到以后切回 PCM 时再执行。
        if (directDsd) processors.onDiscontinuity()
        else pipeline = buildPipeline(request, current.format, speed, presentationTimeUs)
        sourceStartUs = presentationTimeUs
        current.timeline.mark(presentationTimeUs, speed.speed, discontinuity && !newTrack, request.takeIf { directDsd })
        applied = speed
        newTrack = false
        discontinuity = false
        draining = false
        reopen = false
        return true
    }

    private fun readyForOutput(format: Format, carrier: DsdCarrier?, reopen: Boolean, usb: UsbExclusiveAudio.Snapshot): Boolean {
        val previous = stream
        if (previous?.finishFlush() == false) return false
        if (previous != null && (reopen || previous.stopped || !previous.matches(format, carrier))) {
            previous.stop()
            if (previous.pending) return false
            releaseStream()
        }
        // 海信需等待旧轨释放。排空期间更换了设备则在下一轮重新协商。
        val androidRate = if (usb.activeSession == null) format.sampleRate else null
        return wiredRelease?.ready(androidRate, clock.elapsedRealtime()) != false &&
            usb.generation == UsbExclusiveAudio.state.value.generation
    }

    private fun openOutput(session: UsbAudioDeviceSession?, input: PlaybackInput, pcm: Format, carrier: DsdCarrier?): Stream? {
        val current = if (session == null) openAndroid(pcm, input.pcm) else {
            val direct = carrier?.let { openUsb(session, input.format, it) }
            if (carrier != null && direct == null) {
                failedDsd = carrier
                route.updateDsdState(DsdBlockReason.OPEN_FAILED)
            }
            direct ?: openUsb(session, pcm) ?: run {
                UsbExclusiveAudio.onStreamFailure(session)
                return null
            }
        }
        stream = current
        current.attachCoverPulse()
        current.output.setVolume(route.volume)
        if (playing) current.output.play()
        return current
    }

    private fun buildPipeline(request: PlaybackInput, output: Format, speed: PlaybackParameters, timeUs: Long): AudioPipeline {
        val start = newTrack && (offsetUs == C.TIME_UNSET || timeUs <= offsetUs)
        val pcm = PcmPipeline(request.pcm, request.mappingFor(output.channelCount), output.pcmEncoding, start,
            effectsEnabled = !route.direct, speed = speed, chain = processors, outputRate = output.sampleRate)
        val format = request.format
        return if (request.dsdBitRate == 0) pcm
        else DsdToPcmPipeline(format.sampleRate, format.channelCount, request.pcm.sampleRate, pcm)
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
        for (sampleRate in androidPcmRates(preferred.sampleRate)) for (encoding in encodings) {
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
        stream?.play()
    }

    override fun pause() {
        playing = false
        stream?.pause()
    }

    private fun drain(end: Boolean): Boolean {
        val current = stream ?: return true
        val complete = pipeline?.drain(end, current::write) ?: return true
        return current.checkWrite(complete, draining = true)
    }

    override fun playToEndOfStream() {
        if (resumeDsd() && drain(true) && stream?.finishFlush() != false) stream?.stop()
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
        if (route.dsdDecision != null && (previous == 1f) != (volume == 1f)) reopen = true
        stream?.output?.setVolume(volume)
        route.volume = volume
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        // 外部会话的原始请求可能先于服务回调抵达播放线程。合法的分数倍速按原值计时。
        parameters = PlaybackParameters(boundedPlaybackSpeed(playbackParameters.speed))
        retireInvalidUsb()
    }

    override fun getPlaybackParameters(): PlaybackParameters = parameters
    override fun handleDiscontinuity() { discontinuity = true }

    fun releaseStream() {
        val current = stream ?: return
        stream = null
        current.detachCoverPulse()
        val wired = wiredRelease ?: return current.output.release()
        wired.release(current.output, !playing && !current.stopped) { listener?.onAudioSinkError(it) }
    }

    override fun flush() {
        pendingDsd.clear()
        resetPipeline(reuseOutput = !playing)
    }

    private fun resetPipeline(reuseOutput: Boolean = false) {
        processors.onDiscontinuity()
        pipeline?.reset()
        if (effects.isActive) effects.reset()
        pipeline = null
        probe.reset()
        writing = false
        draining = false
        changingSpeed = false
        newTrack = true
        // 先归还 DSP，再操作可能抛错的硬件。只有暂停定位允许复用旧轨。
        val current = stream
        if (reuseOutput && current?.canFlush == true) current.flush() else releaseStream()
    }

    override fun reset() {
        playing = false
        config = null
        offsetUs = C.TIME_UNSET
        failedDsd = null
        pendingDsd.clear()
        resetPipeline()
    }

    override fun release() {
        try {
            reset()
            wiredRelease?.close()
        } finally {
            outputs.release()
        }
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
            wiredRelease?.onReleased(output, stopped, clock.elapsedRealtime())
            listener?.onAudioTrackReleased(track)
        }
        override fun onOffloadDataRequest() = Unit
        override fun onOffloadPresentationEnded() = Unit

        private val frameSize = if (dsdDecision != null) format.channelCount
        else Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
        val timeline = OutputTimeline(format.sampleRate, frameSize) { listener?.onPositionDiscontinuity() }
        // Android 与 USB PCM 在这里共用实际写入字节和播放头。原生 DSD/DoP 载波不能按 PCM 解析。
        private val coverPulse = if (dsdDecision == null) when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT ->
                CoverPulseOutput(format.sampleRate, format.channelCount, format.pcmEncoding, frameSize)
            else -> null
        } else null
        var stopped = false
            private set
        var timeUs = 0L
        val canFlush get() = !stopped && (usb == null || !usb.failed && !usb.bridge.isClosed)
        val pending get(): Boolean {
            if (usb?.bridge?.isClosed == true) return false
            val head = output.positionUs
            return usb?.failed == true || head < timeline.durationUs
        }
        val positionUs: Long get() {
            val head = output.positionUs
            if (playing && coverPulse != null) CoverPulse.audience?.let { reader ->
                coverPulse.position(minOf(head, timeline.durationUs), reader)
            }
            return timeline.mediaTime(head)
        }

        fun attachCoverPulse() {
            coverPulse?.let(CoverPulse::attach)
        }

        fun detachCoverPulse() {
            coverPulse?.let(CoverPulse::detach)
        }

        private var flushAtMs = 0L
        fun play() {
            if (flushAtMs == 0L) output.play()
        }

        fun pause() {
            coverPulse?.pause()
            output.pause()
        }

        // 同规格的下一段沿用本次协商结果。时钟和帧长仍以实际输出为准。
        fun matches(target: Format, targetDsdDecision: DsdCarrier?) =
            dsdDecision == targetDsdDecision &&
                requested.sampleMimeType == target.sampleMimeType &&
                requested.sampleRate == target.sampleRate &&
                requested.pcmEncoding == target.pcmEncoding &&
                requested.channelCount == target.channelCount &&
                Util.getAudioTrackChannelConfig(requested) == Util.getAudioTrackChannelConfig(target)

        // 跳转丢弃旧 PCM 和倍速时间锚点。下一帧仍由 prepare 校验格式和路由。
        fun flush() {
            coverPulse?.discard()
            timeline.clear()
            // 海信直出在暂停未生效时清空会卡住播放头，等下一包再清空，期间不可播放旧数据。
            val delay = wiredRelease?.pauseDelayMs ?: 0L
            flushAtMs = if (delay == 0L) 0L else clock.elapsedRealtime() + delay
            if (flushAtMs == 0L) output.flush()
        }

        fun finishFlush(): Boolean {
            if (flushAtMs == 0L) return true
            if (clock.elapsedRealtime() < flushAtMs) return false
            output.flush()
            flushAtMs = 0L
            if (playing) output.play()
            return true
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
            coverPulse?.wrote(bytes, start, timeline.written, CoverPulse.audience)
            timeline.written += bytes.position() - start
            return handled
        }
    }
}

internal class DsdTail(val request: PlaybackInput, val timeUs: Long, val bytes: ByteBuffer, val jump: Boolean)

/** 按实际写入字节定位每段输入。跨曲复用同一输出时，未播放数据也必须按这些边界交接。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class OutputTimeline(private val rate: Int, private val frameSize: Int, private val onJump: () -> Unit) {
    private class Point(
        val start: Long, val startUs: Long, val mediaUs: Long, val speed: Float,
        val jump: Boolean, val dsd: PlaybackInput?,
    )
    private val points = ArrayDeque<Point>()
    private var playing: Point? = null
    var written = 0L
    private fun duration(bytes: Long) = Util.sampleCountToDurationUs(bytes / frameSize, rate)
    val durationUs get() = duration(written)

    fun mark(timeUs: Long, speed: Float, jump: Boolean, dsd: PlaybackInput? = null) {
        points.addLast(Point(written, durationUs, timeUs, speed, jump, dsd))
    }

    fun mediaTime(positionUs: Long): Long {
        val head = minOf(positionUs, durationUs)
        // Media3 仅允许下一次读数回退，在播放头实际抵达边界时才通知。
        while (points.isNotEmpty() && points.first().startUs <= head) {
            val next = points.removeFirst()
            playing = next
            if (next.jump) onJump()
        }
        val point = playing ?: return AudioSink.CURRENT_POSITION_NOT_SET
        return point.mediaUs + ((head - point.startUs) * point.speed.toDouble()).toLong()
    }

    fun prependDsd(bytes: ByteArray, pending: ArrayDeque<DsdTail>) {
        val first = written - bytes.size
        var end = bytes.size
        // 原生环形缓冲一次取回，倒序切片插回未写完的数据之前，不复制音频。
        fun prepend(point: Point, start: Int) {
            if (start == end) return
            val timeUs = point.mediaUs + duration((first - point.start).coerceAtLeast(0))
            val slice = ByteBuffer.wrap(bytes, start, end - start).slice()
            pending.addFirst(DsdTail(checkNotNull(point.dsd), timeUs, slice, point.jump))
            end = start
        }
        while (points.isNotEmpty() && points.last().start > first) {
            val point = points.removeLast()
            prepend(point, (point.start - first).toInt())
        }
        if (end > 0) prepend(points.lastOrNull() ?: checkNotNull(playing), 0)
    }

    fun clear() {
        written = 0
        points.clear()
        playing = null
    }
}
