package com.leyu.melora.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.LongArrayQueue
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.OpusUtil
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import com.leyu.melora.playback.local.IndexedMp3
import com.leyu.melora.playback.local.NativeFlacDecoder
import com.leyu.melora.playback.local.PcmTrackEnd
import com.leyu.melora.playback.local.nearestPcmFrame
import com.leyu.melora.playback.local.outputFormat
import com.leyu.melora.playback.local.sourceMimeType
import com.leyu.melora.playback.local.trimPcm
import com.leyu.melora.playback.usb.UsbDirectAudioOutput
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 定位时按解码时钟裁掉预热采样。一次输出可能需要多次写入，直到 Media3 确认处理完才换包。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class DecoderOutputTimeline {
    private val times = LongArrayQueue()
    private var firstInputUs = C.TIME_UNSET
    private var seekUs = C.TIME_UNSET
    var packetUs = C.TIME_UNSET
        private set
    var outputUs = C.TIME_UNSET
        private set
    var skip = false
        private set

    fun queue(timeUs: Long) {
        if (firstInputUs == C.TIME_UNSET) firstInputUs = timeUs
        times.add(timeUs)
    }

    fun prepare(
        decodedUs: Long, preSkipUs: Long, decodeOnly: Boolean,
        buffer: ByteBuffer?, sink: PcmOutputSink,
    ) {
        if (packetUs != C.TIME_UNSET) return
        // 有些解码器保留原时间戳，有些已将后续包前移 preSkip。没有匹配的入队包时沿用解码时间。
        while (!times.isEmpty && times.element() < decodedUs) times.remove()
        val matched = !times.isEmpty && times.element() - decodedUs <= preSkipUs
        packetUs = if (matched) times.remove() else decodedUs
        outputUs = packetUs
        skip = decodeOnly
        if (preSkipUs <= 0 || seekUs == C.TIME_UNSET) return

        // 定位后首包已移除预跳过帧，可听起点不会早于本次解码的首个输入。
        val startUs = if (matched) maxOf(firstInputUs, packetUs - preSkipUs) else decodedUs
        // 恰好从目标包开始解码时无需裁首，但末点仍按含预跳过帧的 Ogg 时间计算。
        if (seekUs >= startUs) outputUs = seekUs + preSkipUs
        if (seekUs > startUs) trim(nearestPcmFrame(seekUs - startUs, OpusUtil.SAMPLE_RATE), buffer, sink)
    }

    fun prepareMp3(
        decodedUs: Long, offsetUs: Long, format: Format, decodeOnly: Boolean, buffer: ByteBuffer?, sink: PcmOutputSink,
    ) {
        if (packetUs != C.TIME_UNSET) return
        packetUs = decodedUs
        outputUs = decodedUs
        skip = decodeOnly
        // 前一轨的定位不能改变下一轨的首包和自然起播裁剪。
        if (seekUs <= offsetUs) return
        // 在曲内采样坐标上相减。先把编码延迟截成微秒，会让 44.1 kHz 的半帧定位提前一帧。
        val rate = format.sampleRate
        val target = nearestPcmFrame(seekUs - offsetUs, rate)
        val start = nearestPcmFrame(decodedUs - offsetUs, rate) - format.encoderDelay
        outputUs = if (start <= target) seekUs else offsetUs + Util.sampleCountToDurationUs(start, rate)
        if (target >= start) trim(target - start, buffer, sink)
        if (!skip) seekUs = C.TIME_UNSET
    }

    private fun trim(frames: Long, buffer: ByteBuffer?, sink: PcmOutputSink) {
        sink.trimSeekPrefix(checkNotNull(buffer), frames)
        // 输出短写时即使输入已耗尽，仍要让 sink 写完暂存的 PCM。
        skip = !buffer.hasRemaining()
    }

    fun processed() {
        packetUs = C.TIME_UNSET
    }

    fun reset(seekUs: Long = C.TIME_UNSET) {
        times.clear()
        firstInputUs = C.TIME_UNSET
        this.seekUs = seekUs
        processed()
    }
}

/** 即时解码唤醒与位置采样共用一条播放循环，不以关闭动态调度换取歌词刷新。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackRenderersFactory(
    context: Context,
    private val effects: PcmEffectsAudioProcessor,
    private val publish: (OutputSignal?) -> Unit = {},
) : DefaultRenderersFactory(context) {
    val outputProbe = AudioOutputProbe()
    private val outputRoute = AudioOutputRoute(ActiveAudioHandle::outputTypes)
    val bluetoothOutput = outputRoute.bluetoothOutput

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        // 只为API30音频补充异步队列，不改变可能存在的视频轨或其他API的SDK兼容策略。
        val audioCodecFactory = if (Build.VERSION.SDK_INT == 30) {
            DefaultMediaCodecAdapterFactory(context).forceEnableAsynchronous()
        } else getCodecAdapterFactory()
        val renderer = object : MediaCodecAudioRenderer(
            context, audioCodecFactory, mediaCodecSelector, enableDecoderFallback,
            eventHandler, eventListener, audioSink,
        ) {
            private val decoded = DecoderOutputTimeline()
            private var flac: NativeFlacDecoder? = null
            private var clipStartUs = C.TIME_UNSET
            private var clipEndUs = C.TIME_UNSET

            // 在解封装后接收完整 FLAC 帧。本地、缓存和在线共用同一时间线与输出轨。
            override fun supportsFormat(selector: MediaCodecSelector, format: Format): Int {
                if (format.sourceMimeType != MimeTypes.AUDIO_FLAC) {
                    return super.supportsFormat(selector, format.outputFormat())
                }
                val support = when {
                    format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
                    format.playableFlacStreamInfo() == null -> C.FORMAT_UNSUPPORTED_SUBTYPE
                    else -> C.FORMAT_HANDLED
                }
                return RendererCapabilities.create(support)
            }

            override fun shouldUseBypass(format: Format) =
                format.sourceMimeType == MimeTypes.AUDIO_FLAC || super.shouldUseBypass(format.outputFormat())

            override fun onDisabled() {
                decoded.reset()
                flac?.close()
                flac = null
                // 停用和跳转都会触发 flush，停用时需要一并释放设备路由。
                try {
                    (audioSink as PcmOutputSink).releaseStream()
                } finally {
                    super.onDisabled()
                }
            }

            override fun onStreamChanged(formats: Array<Format>, startPositionUs: Long, offsetUs: Long,
                mediaPeriodId: MediaSource.MediaPeriodId) {
                outputProbe.reset(mediaPeriodId.periodUid)
                super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
            }

            override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
                flac?.close()
                // 首包锁定分轨边界，避免下一轨预读改变正在短写的旧帧。
                val clip = timeline.mediaItemForPeriod(mediaPeriodId?.periodUid)?.clippingConfiguration
                clipStartUs = if (clip != null && clip.startPositionUs > 0) {
                    streamOffsetUs + clip.startPositionUs
                } else C.TIME_UNSET
                clipEndUs = if (clip != null && clip.endPositionUs >= 0) {
                    streamOffsetUs + clip.endPositionUs
                } else C.TIME_UNSET
                flac = if (format.sourceMimeType == MimeTypes.AUDIO_FLAC) {
                    try {
                        NativeFlacDecoder(format)
                    } catch (error: IOException) {
                        throw createRendererException(error, format, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
                    }
                } else null
                val rate = if (mediaFormat?.containsKey(MediaFormat.KEY_SAMPLE_RATE) == true) {
                    mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else format.sampleRate
                super.onOutputFormatChanged(flac?.pcmFormat ?: format.outputFormat(rate), mediaFormat)
            }

            override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
                decoded.reset(if (positionUs > streamOffsetUs) positionUs else C.TIME_UNSET)
                flac?.flush()
                super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
            }

            override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
                super.onQueueInputBuffer(buffer)
                if (codecInputFormat?.sampleMimeType == MimeTypes.AUDIO_OPUS) decoded.queue(buffer.timeUs)
            }

            override fun onProcessedOutputBuffer(presentationTimeUs: Long) {
                super.onProcessedOutputBuffer(maxOf(presentationTimeUs, decoded.packetUs))
                decoded.processed()
            }

            override fun processOutputBuffer(
                positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?,
                bufferIndex: Int, bufferFlags: Int, sampleCount: Int, bufferPresentationTimeUs: Long,
                isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean, format: Format,
            ): Boolean {
                if (format.customData === IndexedMp3 || format.sampleMimeType == MimeTypes.AUDIO_OPUS) {
                    val sink = audioSink as PcmOutputSink
                    if (format.customData === IndexedMp3) {
                        decoded.prepareMp3(bufferPresentationTimeUs, outputStreamOffsetUs, format, isDecodeOnlyBuffer, buffer, sink)
                    } else {
                        val preSkipUs = (format.customData as? PcmTrackEnd)?.preSkipUs ?: 0L
                        decoded.prepare(bufferPresentationTimeUs, preSkipUs, isDecodeOnlyBuffer, buffer, sink)
                    }
                    return super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex,
                        bufferFlags, sampleCount, decoded.outputUs, decoded.skip, isLastBuffer, format)
                }
                val decoder = flac
                val pcm = decoder != null || (codec == null && format.sourceMimeType == MimeTypes.AUDIO_RAW)
                val timeUs = if (pcm) maxOf(bufferPresentationTimeUs, lastResetPositionUs, clipStartUs) else bufferPresentationTimeUs
                val trimUs = timeUs - bufferPresentationTimeUs
                val endUs = if (clipEndUs == C.TIME_UNSET) Long.MAX_VALUE else clipEndUs - bufferPresentationTimeUs
                val output = if (decoder == null) {
                    if (pcm) buffer?.trimPcm(format, trimUs, endUs)
                    buffer
                } else try {
                    decoder.decode(checkNotNull(buffer), trimUs, endUs)
                } catch (error: IOException) {
                    throw createRendererException(error, format, PlaybackException.ERROR_CODE_DECODING_FAILED)
                }
                val skip = if (pcm) output?.limit() == 0 else isDecodeOnlyBuffer
                return super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, output, bufferIndex,
                    bufferFlags, sampleCount, timeUs, skip, isLastBuffer, format)
            }

            override fun handleMessage(messageType: Int, message: Any?) {
                if (messageType != AudioOutputProbe.CHECK_OUTPUT) {
                    super.handleMessage(messageType, message)
                    return
                }
                val active = outputRoute.track
                outputProbe.sample(
                    active?.headPositionFrames,
                    active?.let { (it.sampleRate / 20).coerceAtLeast(1) } ?: 1,
                    inputEnded = active != null && hasReadStreamToEnd(),
                )
                val failure = message as? MonitoredPlaybackFailure.Stalled ?: return
                // 有效播放令牌由主线程暂停/切项时取消；renderer提前disabled本身可能就是故障，不能永久排除。
                if (outputProbe.stillStalled(failure)) {
                    // 这是当前播放项的健康错误；TYPE_RENDERER会被SDK归因到预读项并强制跳集。
                    throw ExoPlaybackException.createForUnexpected(
                        failure,
                        ERROR_CODE_AUDIO_OUTPUT_STALLED,
                    )
                }
            }

            override fun getDurationToProgressUs(
                positionUs: Long,
                elapsedRealtimeUs: Long,
                isOnBufferAvailableListenerRegistered: Boolean,
            ): Long = audioProgressIntervalUs(
                suggestedUs = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs, isOnBufferAvailableListenerRegistered),
                started = state == Renderer.STATE_STARTED,
                ended = isEnded,
            )
        }
        outputProbe.renderer = renderer
        out.add(renderer)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink {
        val route = PcmOutputRoute(context, effects, publish)
        val playbackHandler by lazy(LazyThreadSafetyMode.NONE) { Handler(checkNotNull(Looper.myLooper())) }
        var usesWiredBuffer = false
        val tracks = AudioTrackAudioOutputProvider.Builder(context).apply {
            if (route.hasHisenseHifi) {
                setAudioTrackBufferSizeProvider { min, encoding, mode, frameSize, rate, bitrate, speed ->
                    usesWiredBuffer = route.prefersWiredHifi(rate)
                    if (usesWiredBuffer) min
                    else DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT
                        .getBufferSizeInBytes(min, encoding, mode, frameSize, rate, bitrate, speed)
                }
            }
        }.build()
        fun observe(output: AudioOutput, handle: ActiveAudioHandle, wiredBuffer: Boolean = false): AudioOutput {
            outputRoute.attach(handle)
            outputProbe.reset()
            route.attach(handle, wiredBuffer)
            fun refresh() {
                if (outputRoute.track !== handle) return
                outputRoute.refresh(handle)
                route.refresh()
            }
            val track = (handle as? AudioTrackHandle)?.track
            val listener = AudioRouting.OnRoutingChangedListener { refresh() }
            track?.addOnRoutingChangedListener(listener, playbackHandler)
            AudioOutputSignal.registerRefresh { playbackHandler.post { refresh() } }
            return object : ForwardingAudioOutput(output) {
                override fun play() {
                    super.play()
                    refresh()
                }

                override fun pause() {
                    super.pause()
                    refresh()
                }

                override fun stop() {
                    super.stop()
                    refresh()
                }

                override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                    val before = buffer.position()
                    val handled = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                    outputProbe.wrote(buffer.position() - before)
                    return handled
                }

                override fun release() {
                    if (outputRoute.track === handle) {
                        AudioOutputSignal.registerRefresh(null)
                        outputRoute.detach(handle)
                        route.detach()
                    }
                    track?.removeOnRoutingChangedListener(listener)
                    super.release()
                }
            }
        }

        val outputs = object : ForwardingAudioOutputProvider(tracks) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                route.watchAndroidOutput(playbackHandler)
                val output = route.openAndroid(config) { tracks.getAudioOutput(config) }
                return observe(output, AudioTrackHandle(output.audioTrack), usesWiredBuffer)
            }

            override fun release() {
                try {
                    route.release()
                } finally {
                    super.release()
                }
            }
        }
        val wiredRelease = if (route.hasHisenseHifi) {
            WiredTrackRelease(route::waitsForWiredRelease, route::wiredHifiConnected) { task, delay ->
                playbackHandler.postDelayed(task, delay)
            }
        } else null
        return PcmOutputSink(outputs, effects, outputProbe, route, tracks::getAudioCapabilities, wiredRelease) {
            observe(it, UsbAudioHandle(it))
        }
    }
}

/** 持有播放线程当前的输出。旧轨释放或已入队的重路由回调不得覆盖新轨状态。 */
internal class AudioOutputRoute<T : Any>(private val readOutputTypes: (T) -> List<Int>) {
    var track: T? = null
        private set
    private val mutableBluetoothOutput = MutableStateFlow(false)
    val bluetoothOutput = mutableBluetoothOutput.asStateFlow()

    fun attach(track: T) {
        this.track = track
        mutableBluetoothOutput.value = false
    }

    fun refresh(track: T) {
        if (this.track === track) {
            mutableBluetoothOutput.value = readOutputTypes(track).any(::isBluetoothAudioOutputDevice)
        }
    }

    fun detach(track: T) {
        if (this.track === track) {
            this.track = null
            mutableBluetoothOutput.value = false
        }
    }
}

internal fun isBluetoothAudioOutputDevice(type: Int): Boolean = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_BLE_HEARING_AID,
    AudioDeviceInfo.TYPE_HEARING_AID -> true
    else -> false
}

internal sealed interface ActiveAudioHandle {
    val outputTypes: List<Int>
    val sampleRate: Int
    val headPositionFrames: Int
}

internal class AudioTrackHandle(val track: AudioTrack) : ActiveAudioHandle {
    override val outputTypes: List<Int> get() = track.routedOutputTypes()
    override val sampleRate: Int get() = track.sampleRate
    override val headPositionFrames: Int get() = track.playbackHeadPosition
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class UsbAudioHandle(val output: UsbDirectAudioOutput) : ActiveAudioHandle {
    override val outputTypes: List<Int> get() = listOf(AudioDeviceInfo.TYPE_USB_DEVICE)
    override val sampleRate: Int get() = output.sampleRate
    override val headPositionFrames: Int get() = output.headPositionFrames
}

private fun AudioTrack.routedOutputTypes() = activeRoutes().map { it.type }

internal fun AudioTrack.activeRoutes(): List<AudioDeviceInfo> = when {
    playState != AudioTrack.PLAYSTATE_PLAYING -> emptyList()
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA -> routedDevices
    else -> routedDevice?.let { listOf(it) }.orEmpty()
}

/** 保留更早的即时工作；暂停/结束遵循SDK休眠策略，只有播放中限制位置采样间隔。 */
internal fun audioProgressIntervalUs(suggestedUs: Long, started: Boolean, ended: Boolean): Long =
    if (started && !ended) minOf(suggestedUs, 10_000L) else suggestedUs
